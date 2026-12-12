package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

class ForgeJeiIngredientAliasTest {
    @TempDir lateinit var project: Path
    private val root get() = project.resolve("src/main/java")
    private val identity="forge-typed-jei-closed-recipe-identity"
    private val token="forge-typed-jei-ingredient-base-token"
    private val source="""
        package sample;
        import mezz.jei.api.constants.VanillaTypes;
        import mezz.jei.api.forge.ForgeTypes;
        import mezz.jei.api.ingredients.IIngredientType;
        import mezz.jei.api.ingredients.IIngredientTypeWithSubtypes;
        @SuppressWarnings({"deprecation","removal"})
        final class Dispatch {
            static <T> String choice(IIngredientType<T> t) {
                Object type=t.getIngredientClass();
                return type==null ? "absent" : "base";
            }
            static <B,T> String choice(IIngredientTypeWithSubtypes<B,T> t) { return "different"; }
            static String route() {
                var a=VanillaTypes./* item */ ITEM;
                return choice(a)+choice(ForgeTypes.FLUID);
            }
        }
    """.trimIndent()
    private val category="""
        package sample;
        import mezz.jei.api.constants.VanillaTypes;
        import mezz.jei.api.forge.ForgeTypes;
        import mezz.jei.api.recipe.category.IRecipeCategory;
        import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
        import mezz.jei.api.recipe.IFocusGroup;
        import mezz.jei.api.gui.drawable.IDrawable;
        import net.minecraft.network.chat.Component;
        import net.minecraft.resources.ResourceLocation;
        @SuppressWarnings({"deprecation","removal"})
        final class Holder implements IRecipeCategory<Integer> {
            public String first=Dispatch.choice(ForgeTypes.FLUID);
            public IDrawable icon, background;
            public Component title;
            public ResourceLocation key;
            @Override public ResourceLocation getUid(){return key;}
            @Override public Class<Integer> getRecipeClass(){return Integer.class;}
            @Override public Component getTitle(){return title;}
            @Override public IDrawable getIcon(){return icon;}
            @Override public IDrawable getBackground(){return background;}
            @Override public void setRecipe(IRecipeLayoutBuilder builder,Integer recipe,IFocusGroup focus) {
                first+=Dispatch.choice(VanillaTypes.ITEM);
            }
        }
    """.trimIndent().replace("\n","\r\n")
    private fun write(text: String, name: String = "Dispatch.java"): Path {
        val path=root.resolve("sample").resolve(name)
        Files.createDirectories(path.parent)
        return Files.writeString(path,text)
    }
    private fun roles():Pair<Path,Path> {
        val old=System.getProperty("modporter.test.jeiIngredientsOldManifest")
        val target=System.getProperty("modporter.test.jeiIngredientsTargetManifest")
        assumeTrue(old!=null && target!=null,"JEI split API profiles are required")
        return Path.of(old) to Path.of(target)
    }
    private fun sha(p:Path) =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)))
    private fun pass():ForgeJeiRecipeIdentity {
        val (old,target)=roles()
        return ForgeJeiRecipeIdentity(listOf(sha(old),old,sha(target),target).joinToString("\t"),true)
    }

    @Test fun aNameOnlyManifestCannotExpandTheNarrowProfile() {
        val p=write(source)
        val engine=ForgeJeiRecipeIdentity("guess",true)
        assertEquals(setOf(identity,token),engine.registeredRuleIds)
        assertEquals(setOf(identity),ForgeJeiRecipeIdentity("guess").registeredRuleIds)
        assertEquals(token,engine.apply(project).refusals.single().ruleId)
        assertEquals(source,Files.readString(p))
    }
    @Test fun oneTransactionPreservesVarOverloadsAndBothSidesOfTheGetterEdits() {
        val engine=pass()
        val dispatch=write(source)
        val holder=write(category,"Holder.java")
        val dry=engine.analyze(project)
        assertTrue(dry.refusals.isEmpty(),dry.refusals.toString())
        assertEquals(listOf(identity,token,token,token,token).sorted(),dry.acceptedMatches.sorted())
        assertEquals(source,Files.readString(dispatch))
        assertEquals(category,Files.readString(holder))
        val actual=engine.apply(project)
        assertEquals(2,actual.changes.size)
        assertEquals(dry.acceptedMatches,actual.acceptedMatches)
        assertTrue(Files.readString(dispatch).contains("((mezz.jei.api.ingredients.IIngredientType<net.minecraft.world.item.ItemStack>) VanillaTypes./* item */ ITEM_STACK)"))
        val post=Files.readString(holder)
        assertTrue(post.contains("((mezz.jei.api.ingredients.IIngredientType<net.minecraftforge.fluids.FluidStack>) ForgeTypes.FLUID_STACK)"))
        assertTrue(post.contains("VanillaTypes.ITEM_STACK)"))
        assertTrue(post.contains("new mezz.jei.api.recipe.RecipeType<>(this.getUid(), this.getRecipeClass())"))
        assertFalse(post.replace("\r\n","").contains('\n'))
    }
    @Test fun unprovedAliasWithholdsTheOtherFileAndAllIdentityAdditions() {
        val engine=pass()
        val holder=write(category,"Holder.java")
        for (bad in listOf(
            source.replace("ForgeTypes.FLUID","VanillaTypes.FLUID"),
            source.replace("ForgeTypes.FLUID","((ForgeTypes)null).FLUID"),
            source.replace("ForgeTypes.FLUID","ForgeTypes.FL\\u0055ID"),
            source.replace("package sample;","package sample; import static mezz.jei.api.constants.VanillaTypes.ITEM;"),
            source.replace("package sample;","package sample; import static mezz.jei.api.forge.ForgeTypes.*;")
                .replace("ForgeTypes.FLUID","FLUID"))) {
            val dispatch=write(bad)
            val outcome=engine.apply(project)
            assertTrue(outcome.changes.isEmpty() && outcome.acceptedMatches.isEmpty())
            assertTrue(outcome.refusals.any { it.ruleId==token })
            assertEquals(category,Files.readString(holder))
            assertEquals(bad,Files.readString(dispatch))
        }
    }
    @Test fun aDirectRenameChangesExecutableAndLocalVariableBindings() {
        val (old,target)=roles()
        val path=write(source)
        val graph=HistoricJavaAttribution.freezeAnchored(root)
        val historical=HistoricRegistryAndTickClasspath.admitJeiIngredients(old,sha(old),true)
        val newer=HistoricRegistryAndTickClasspath.admitJeiIngredients(target,sha(target),false)
        val original=HistoricJavaAttribution.compile(root,historical,graph,true,"historical fixture") {
            TypedJeiIngredientAlias.inspect(it,false, emptySet())
        }
        fun review(text:String)= HistoricJavaAttribution.compilePostimage(root,newer,graph,
            mapOf("sample/Dispatch.java" to HistoricJavaAttribution.Postimage(sha(path),text)),"target fixture") {
            TypedJeiIngredientAlias.inspect(it,true, emptySet())
        }
        val naive=review(source.replace("*/ ITEM;","*/ ITEM_STACK;").replace("ForgeTypes.FLUID","ForgeTypes.FLUID_STACK"))
        assertNotEquals(original.bindings(),naive.bindings())
        assertTrue(naive.verified().isEmpty())
        val actual=review(pass().analyze(project).changes.single().after)
        assertEquals(original.bindings(),actual.bindings())
        assertEquals(2,actual.verified().size)
    }
    @Test fun aHeldLayoutOrCompetingProfileCannotCommitTokenOnlyChanges() {
        val engine=pass()
        val p=write(source)
        val open=category.replace("final class Holder", "class Holder")
        write(open,"Holder.java")
        val result=engine.apply(project)
        assertTrue(result.changes.isEmpty() && result.refusals.any { it.ruleId==identity })
        assertEquals(source,Files.readString(p))
        val conflict=ForgeJeiRecipeIdentity("guess",true,true).apply(project)
        assertTrue(conflict.refusals.single().reason.contains("single JEI compiler profile"))
    }
}

