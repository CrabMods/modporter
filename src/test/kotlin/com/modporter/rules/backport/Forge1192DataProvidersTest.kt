package com.modporter.rules.backport

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1192DataProvidersTest {
    @TempDir lateinit var root: Path

    private fun fixture(): Triple<Path,Path,Path> {
        val folder = Files.createDirectories(root.resolve("src/main/java/example"))
        val launcher = folder.resolve("Data.java")
        launcher.writeText("""
            package example;
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.PackOutput;
            import net.minecraftforge.data.event.GatherDataEvent;
            class Data {
                void gather(GatherDataEvent event) {
                    DataGenerator gen = event.getGenerator();
                    PackOutput output = gen.getPackOutput();
                    if (event.includeServer()) gen.addProvider(true, new Recipes(output));
                    if (event.includeClient()) gen.addProvider(true, new Models(output, fileHelper));
                }
            }
        """.trimIndent())
        val recipes = folder.resolve("Recipes.java")
        recipes.writeText("""
            package example;
            import net.minecraft.data.PackOutput;
            import net.minecraft.data.recipes.RecipeCategory;
            import net.minecraft.data.recipes.RecipeProvider;
            import net.minecraft.data.recipes.ShapedRecipeBuilder;
            import net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer;
            class Recipes extends RecipeProvider {
                Recipes(PackOutput output) { super(output); }
                @Override
                protected void buildRecipes(Consumer<FinishedRecipe> consumer) {
                    ShapedRecipeBuilder.shaped(RecipeCategory.TOOLS, wand)
                        .define('X', material).save(consumer);
                }
                void special(SimpleCraftingRecipeSerializer<?> serializer) {}
            }
        """.trimIndent())
        val models = folder.resolve("Models.java")
        models.writeText("""
            package example;
            import net.minecraft.data.PackOutput;
            import net.minecraftforge.client.model.generators.ItemModelProvider;
            class Models extends ItemModelProvider {
                Models(PackOutput output, ExistingFileHelper helper) { super(output, MODID, helper); }
            }
        """.trimIndent())
        return Triple(launcher, recipes, models)
    }

    @Test fun `returns actual generator to providers with untouched gates and builder data`() {
        val (launcher, recipes, models) = fixture()
        val before = listOf(launcher, recipes, models).associateWith { it.readText() }
        assertEquals(3, Forge1192DataProviders.analyze(root).changes.size)
        before.forEach { (p,s) -> assertEquals(s,p.readText()) }
        val actual = Forge1192DataProviders.apply(root)
        assertTrue(actual.errors.isEmpty(), actual.errors.toString())
        assertEquals(3, actual.changes.size)
        assertTrue("if (event.includeServer()) gen.addProvider(true, new Recipes(gen));" in launcher.readText())
        assertTrue("if (event.includeClient()) gen.addProvider(true, new Models(gen, fileHelper));" in launcher.readText())
        assertTrue("shaped(wand)" in recipes.readText())
        assertTrue(".define('X', material).save(consumer);" in recipes.readText())
        assertTrue("void buildCraftingRecipes(" in recipes.readText())
        assertTrue("SimpleRecipeSerializer<?>" in recipes.readText())
        assertTrue("Models(DataGenerator output, ExistingFileHelper helper) { super(output, MODID, helper); }" in models.readText())
        assertTrue(Forge1192DataProviders.apply(root).changes.isEmpty())
    }

    @Test fun `fails atomically when the closed provider graph is not proved`() {
        val (launcher, recipes, models) = fixture()
        launcher.writeText(launcher.readText().replace("new Models(output,", "new Unbound(output,"))
        val before = listOf(launcher,recipes,models).associateWith { it.readText() }
        val result = Forge1192DataProviders.apply(root)
        assertTrue(result.errors.isNotEmpty())
        assertTrue(result.changes.isEmpty())
        before.forEach { (p,s) -> assertEquals(s,p.readText()) }
    }
}
