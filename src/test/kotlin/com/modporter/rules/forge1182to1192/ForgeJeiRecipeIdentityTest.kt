package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

class ForgeJeiRecipeIdentityTest {
    @TempDir lateinit var project: Path
    private val root get() = project.resolve("src/main/java")
    private val route = "forge-typed-jei-closed-recipe-identity"
    private val source = """
        package sample;
        import mezz.jei.api.recipe.category.IRecipeCategory;
        import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
        import mezz.jei.api.recipe.IFocusGroup;
        import mezz.jei.api.gui.drawable.IDrawable;
        import net.minecraft.network.chat.Component;
        import net.minecraft.resources.ResourceLocation;

        @SuppressWarnings({"deprecation","removal"})
        public final class Pages implements IRecipeCategory<String> {
            public int sequence;
            public ResourceLocation key;
            public IDrawable icon, background;
            public Component title;
            @Override /* first */ public ResourceLocation getUid() { sequence=sequence*10+1; return key; }
            @java.lang.Override /* second */ public Class<? extends String> getRecipeClass() {
                sequence=sequence*10+2;
                return String.class;
            }
            @Override public Component getTitle() { return title; }
            @Override public IDrawable getBackground() { return background; }
            @Override public IDrawable getIcon() { return icon; }
            @Override public void setRecipe(IRecipeLayoutBuilder builder, String s, IFocusGroup group) {
                sequence+=s.length();
            }
        }
    """.trimIndent().replace("\n","\r\n")
    private fun write(text: String, name: String = "Pages.java"): Path {
        val p = root.resolve("sample").resolve(name)
        Files.createDirectories(p.parent)
        return Files.writeString(p,text)
    }
    private fun sha(p: Path) =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)))
    private fun roles(): Pair<Path,Path> {
        val old = System.getProperty("modporter.test.jeiIdentityOldManifest")
        val target = System.getProperty("modporter.test.jeiIdentityTargetManifest")
        assumeTrue(old != null && target != null, "Supply exact JEI 9.7 and 11.81 manifests")
        return Path.of(old) to Path.of(target)
    }
    private fun pass(): ForgeJeiRecipeIdentity {
        val (old,target) = roles()
        return ForgeJeiRecipeIdentity(listOf(sha(old),old,sha(target),target).joinToString("\t"))
    }
    @Test fun invalidManifestCannotEnableAnyEdit() {
        val p = write(source)
        val result = ForgeJeiRecipeIdentity("guess").apply(project)
        assertTrue(result.changes.isEmpty())
        assertEquals(route,result.refusals.single().ruleId)
        assertEquals(source,Files.readString(p))
    }
    @Test fun directGettersRemainPublicAndInOrderAndOnlyTheirMarkersRetire() {
        val bridge = pass()
        val p = write(source)
        val dry = bridge.analyze(project)
        assertTrue(dry.refusals.isEmpty())
        assertEquals(listOf(route),dry.acceptedMatches)
        assertEquals(source,Files.readString(p))
        val actual = bridge.apply(project)
        assertEquals(dry.changes.single().after,actual.changes.single().after)
        val post = Files.readString(p)
        assertTrue(post.contains("public mezz.jei.api.recipe.RecipeType<java.lang.String> getRecipeType()"))
        assertTrue(post.contains("return new mezz.jei.api.recipe.RecipeType<>(this.getUid(), this.getRecipeClass());"))
        assertFalse(post.replace("\r\n","").contains('\n'))
        val retained = source.replaceFirst("@Override","").replaceFirst("@java.lang.Override","").dropLast(1)
        assertTrue(post.startsWith(retained))
        assertTrue(post.endsWith("\r\n    }\r\n}"))
    }
    @Test fun openDispatchLegacyLayoutAndAuthoredIdentityDoNotTouchTheOtherCategory() {
        val bridge = pass()
        val good = source.replace("class Pages","class Closed")
        val peer = write(good,"Closed.java")
        for (unsupported in listOf(
            source.replace("final class","class"),
            source.replace("public int sequence;", "public int sequence; public ResourceLocation getUid(int n){ return key; }"),
            source.replace("IRecipeLayoutBuilder builder, String s, IFocusGroup group",
                "mezz.jei.api.gui.IRecipeLayout builder, String s, mezz.jei.api.ingredients.IIngredients group"),
            source.replace("public int sequence;", "public int sequence; @Override public mezz.jei.api.recipe.RecipeType<String> getRecipeType() { return new mezz.jei.api.recipe.RecipeType<>(key, String.class); }"),
            source.replace("@Override /* first */", "@java.lang./* note */Override /* first */"))) {
            val p = write(unsupported)
            val held = bridge.apply(project)
            assertTrue(held.changes.isEmpty() && held.refusals.isNotEmpty())
            assertEquals(unsupported,Files.readString(p))
            assertEquals(good,Files.readString(peer))
        }
    }
    @Test fun oldInterfaceCallerMustCompileInTheCompleteTargetGraph() {
        val bridge = pass()
        val p = write(source)
        write("package sample; class Legacy { Object read(mezz.jei.api.recipe.category.IRecipeCategory<String> r) { return r.getUid(); } }","Legacy.java")
        val result = bridge.apply(project)
        assertEquals(0,result.changes.size)
        assertTrue(result.refusals.single().reason.contains("Target graph"))
        assertEquals(source,Files.readString(p))
    }
    @Test fun targetVerifierRejectsReplacementByEquivalentLookingFieldsAndCachedObjects() {
        val (old,target) = roles()
        val p = write(source)
        val proposed = pass().analyze(project).changes.single().after
        val graph = HistoricJavaAttribution.freezeAnchored(root)
        val cp = HistoricRegistryAndTickClasspath.admitJeiRecipeIdentity(target,sha(target),false)
        val historical = HistoricRegistryAndTickClasspath.admitJeiRecipeIdentity(old,sha(old),true)
        assertTrue(historical != cp)
        for (wrong in listOf(proposed.replace("this.getUid(),","this.key,"),
            proposed.replace("this.getRecipeClass());","String.class);"),
            proposed.replace("return new mezz.jei.api.recipe.RecipeType<>(this.getUid(), this.getRecipeClass());",
                "return cached;").replace("public int sequence;","public int sequence; mezz.jei.api.recipe.RecipeType<String> cached;"))) {
            val inspected = HistoricJavaAttribution.compilePostimage(root,cp,graph,
                mapOf("sample/Pages.java" to HistoricJavaAttribution.Postimage(sha(p),wrong)), "target fixture did not bind") {
                TypedJeiRecipeIdentity.inspect(it,true)
            }
            assertTrue(inspected.refusals().isNotEmpty() && inspected.claims().isEmpty())
        }
        assertEquals(source,Files.readString(p))
    }

    @Test fun implicitOverridesRetainTheirExactMethodText() {
        val pre = source.replaceFirst("@Override","").replaceFirst("@java.lang.Override","")
        val p = write(pre)
        val result = pass().apply(project)
        assertEquals(listOf(route),result.acceptedMatches)
        assertTrue(Files.readString(p).startsWith(pre.dropLast(1)))
    }
    @Test fun generatedCompanionsAndSwappedAuthorityFailBeforeAnyWrites() {
        val (old,target) = roles()
        val p = write(source)
        val swapped = ForgeJeiRecipeIdentity(listOf(sha(target),target,sha(old),old).joinToString("\t"))
        assertTrue(swapped.apply(project).refusals.isNotEmpty())
        Files.createDirectories(project.resolve("src/generated/java"))
        assertTrue(pass().apply(project).refusals.isNotEmpty())
        assertEquals(source, Files.readString(p))
    }
}

