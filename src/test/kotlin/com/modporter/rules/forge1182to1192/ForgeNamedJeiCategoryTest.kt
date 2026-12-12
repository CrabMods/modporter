package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

class ForgeNamedJeiCategoryTest {
    @TempDir lateinit var project: Path
    private val root get() = project.resolve("src/main/java")
    private val text = """
        package example;
        import mezz.jei.api.recipe.category.IRecipeCategory;
        import mezz.jei.api.gui.drawable.IDrawable;
        import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
        import mezz.jei.api.recipe.IFocusGroup;
        import mezz.jei.api.constants.VanillaTypes;
        import mezz.jei.api.forge.ForgeTypes;
        import net.minecraft.network.chat.Component;
        import net.minecraft.resources.ResourceLocation;
        class Group implements IRecipeCategory<String> {
            @Override /* keep */ public ResourceLocation getUid() {
                return new ResourceLocation("sample", "test");
            }
            @java.lang.Override public Class<String> getRecipeClass() { return String.class; }
            @Override public IDrawable getBackground() { return null; }
            @Override public IDrawable getIcon() { return null; }
            @Override public Component getTitle() { return null; }
            public int getWidth() { return 50; }
            public int getHeight() { return 20; }
            @Override public void setRecipe(IRecipeLayoutBuilder b, String r, IFocusGroup f) {
                var first = VanillaTypes.ITEM;
                var second = ForgeTypes.FLUID;
            }
        }
    """.trimIndent().replace("\n", "\r\n")
    private val legacy = text.replace(
        "IRecipeLayoutBuilder b, String r, IFocusGroup f",
        "mezz.jei.api.gui.IRecipeLayout b, String r, mezz.jei.api.ingredients.IIngredients f"
    ).replace(
        "@Override public void setRecipe",
        "@Override public void setIngredients(String r, mezz.jei.api.ingredients.IIngredients i) {}\r\n    " +
            "@Override public void setRecipe"
    )
    private fun write(body: String, path: String = "example/Group.java"): Path {
        val p = root.resolve(path)
        Files.createDirectories(p.parent)
        return Files.writeString(p, body)
    }
    private fun pass(profile: String = "namedJeiCategory"): ForgeNamedResourceContracts {
        val evidence = listOf("Old", "Target").flatMap { side ->
            val path = System.getProperty("modporter.test." + profile + side + "Manifest")
            assumeTrue(path != null, "Both exact named compiler manifests are required")
            val bytes = Files.readAllBytes(Path.of(requireNotNull(path)))
            listOf(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)), path)
        }.joinToString("\t")
        return ForgeNamedResourceContracts(evidence, categories = true)
    }
    private fun hold(source: String = text, profile: String = "namedJeiCategory") {
        val file = write(source)
        val result = pass(profile).apply(project)
        assertTrue(result.changes.isEmpty() && result.refusals.isNotEmpty(), result.toString())
        assertEquals(source, Files.readString(file))
    }
    @Test fun modernCrossReleaseMembersAreOneAtomicImage() {
        val p = write(text)
        val pass = pass()
        val analyze = pass.analyze(project)
        assertTrue(analyze.refusals.isEmpty() && analyze.skipped.isEmpty(), analyze.toString())
        assertEquals(text, Files.readString(p))
        val result = pass.apply(project)
        assertEquals(analyze.changes, result.changes)
        assertEquals(6, result.changes.size)
        assertEquals(result.acceptedMatches, result.changes.map { it.ruleId })
        val out = Files.readString(p)
        assertTrue(out.contains("/* keep */ public ResourceLocation getUid()"))
        assertTrue(out.contains("new mezz.jei.api.recipe.RecipeType<>(this.getUid(), this.getRecipeClass())"))
        assertTrue(out.contains("IIngredientType<net.minecraft.world.item.ItemStack>) VanillaTypes.ITEM_STACK"))
        assertTrue(out.contains("IIngredientType<net.minecraftforge.fluids.FluidStack>) ForgeTypes.FLUID_STACK"))
        assertFalse(out.replace("\r\n", "").contains('\n'))
    }
    @Test fun legacyCallbackIsHeldRatherThanInventedOrDropped() {
        val p = write(legacy)
        val result = pass().apply(project)
        assertTrue(result.refusals.isEmpty(), result.toString())
        assertTrue(result.skipped.single().contains("Legacy layout"))
        assertEquals(6, result.changes.size)
        val out = Files.readString(p)
        assertTrue(out.contains("@Override public void setRecipe(mezz.jei.api.gui.IRecipeLayout b"))
        assertTrue(out.contains("@Override public void setIngredients(String r, mezz.jei.api.ingredients.IIngredients i)"))
    }
    @Test fun openExportIsNotInternal() = hold(text.replace("class Group", "public class Group"))
    @Test fun inferredSubclassInAnotherUnitStopsBothEdits() {
        val extra = "package example; class Extension extends Group {}"
        val p = write(extra, "example/Extension.java")
        hold()
        assertEquals(extra, Files.readString(p))
    }
    @Test fun noShadowedOrEvaluatedFieldTarget() = hold(text.replace("VanillaTypes.ITEM", "((VanillaTypes)null).ITEM"))
    @Test fun inheritedRetiredGetterAccessBlocksTheCohort() = hold(text +
        "\r\nclass Q { ResourceLocation key(IRecipeCategory<?> x) { return x.getUid(); } }")
    @Test fun authoredBridgeAndItsBodyAreNeverReplaced() = hold(text.replace(
        "public int getWidth()", "public mezz.jei.api.recipe.RecipeType<String> getRecipeType(){throw new Error();} public int getWidth()"
    ))
    @Test fun evenAnUnrelatedModernTargetErrorMustBeResolved() = hold(text +
        "\r\nclass Q { void accept(net.minecraft.network.chat.TextComponent value) {} }")
    @Test fun pairedNamedCoreIsNotAnImplicitJeiRole() = hold(profile = "namedResource")
}

