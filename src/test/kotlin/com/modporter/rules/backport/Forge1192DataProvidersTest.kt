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

    @Test fun `an unbound recipe category blocks both files and the adjacent model`() {
        val (launcher, recipes, models) = fixture()
        for (key in listOf("TOOLS", "MISC")) {
            recipes.writeText(recipes.readText().replace("RecipeCategory.TOOLS", "RecipeCategory.$key"))
            val before = listOf(launcher, recipes, models).associateWith { it.readText() }
            val analysis = Forge1192DataProviders.analyze(root)
            assertEquals(analysis, Forge1192DataProviders.apply(root))
            assertTrue(analysis.changes.isEmpty())
            assertTrue(analysis.fallbacks.isEmpty())
            val refused = analysis.refusals.single()
            assertEquals("forge1192-datagen-provider", refused.ruleId)
            assertEquals(recipes, refused.file)
            assertTrue(recipes.readText().lines()[refused.line - 1].contains("RecipeCategory.$key"))
            assertTrue(refused.reason.contains("RecipeCategory.$key"))
            before.forEach { (p, bytes) -> assertEquals(bytes, p.readText()) }
        }
    }

    @Test fun `a missing or rejected runtime cannot fall back to a bare shaped factory`() {
        val (launcher, recipes, models) = fixture()
        val before = listOf(launcher, recipes, models).associateWith { it.readText() }
        val failed = Forge1192CategorizedDatagen.reviewed(root, true,
            root.resolve("missing.jar").toString(), "0".repeat(64))
        assertTrue(failed.errors.isNotEmpty())
        val pending = Forge1192DataProviders.analyze(root, listOf(failed))
        assertEquals(1, pending.refusals.size)
        assertEquals(pending, Forge1192DataProviders.apply(root))
        assertTrue(!Files.exists(root.resolve(".modporter")))
        before.forEach { (p, bytes) -> assertEquals(bytes, p.readText()) }
    }

    @Test fun `the dedicated factory keeps the category, authored definitions and consumer`() {
        val (_, recipes) = fixture()
        val before = recipes.readText()
        val plan = requireNotNull(Forge1192CategorizedCraftingRule.rewrite(before, emptySet()))
        assertEquals(1, plan.shaped)
        assertTrue("CategorizedCrafting.shaped(CategorizedCrafting.Category.TOOLS, wand)" in plan.java)
        assertTrue(".define('X', material).save(consumer);" in plan.java)
        assertEquals(before, recipes.readText())
    }

    private fun modelPair(): Pair<Path, Path> {
        val jarRoot = Files.createDirectories(root.resolve("src/main/java/example"))
        val launcher = jarRoot.resolve("Collect.java")
        launcher.writeText("""
            package example;
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.PackOutput;
            import net.minecraftforge.common.data.ExistingFileHelper;
            import net.minecraftforge.data.event.GatherDataEvent;
            final class Collect {
                static void gather(GatherDataEvent event) {
                    DataGenerator gen = event.getGenerator();
                    PackOutput output = gen.getPackOutput();
                    ExistingFileHelper files = event.getExistingFileHelper();
                    if (event.includeClient()) gen.addProvider(true, new Models(output, files));
                }
            }
        """.trimIndent())
        val models = jarRoot.resolve("Models.java")
        models.writeText("""
            package example;
            import net.minecraft.data.PackOutput;
            import net.minecraftforge.common.data.ExistingFileHelper;
            import net.minecraftforge.client.model.generators.ItemModelProvider;
            final class Models extends ItemModelProvider {
                Models(PackOutput output, ExistingFileHelper files) { super(output, "example", files); }
                @Override protected void registerModels() { withExistingParent("owned", "item/generated"); }
            }
        """.trimIndent())
        return launcher to models
    }

    @Test fun `a certified native model keeps its helper and gate without duplicate analysis`() {
        val (launcher, models) = modelPair()
        val direct = Forge1192ModelProvidersDatagen.analyze(root)
        assertEquals(2, direct.changes.size)
        assertTrue(Forge1192DataProviders.analyze(root, listOf(direct)).changes.isEmpty())
        val result = Forge1192DataProviders.apply(root)
        assertEquals(0, result.errorCount)
        assertEquals(2, result.changes.size)
        assertTrue("if (event.includeClient()) gen.addProvider(true, new Models(gen, files));" in launcher.readText())
        assertTrue("Models(DataGenerator output, ExistingFileHelper files)" in models.readText())
        assertTrue("withExistingParent(\"owned\", \"item/generated\")" in models.readText())
        assertTrue(Forge1192DataProviders.apply(root).changes.isEmpty())
    }

    @Test fun `open model or foreign launcher stays unchanged even after earlier refusal`() {
        val (launcher, models) = modelPair()
        val original = launcher.readText() to models.readText()
        for ((a, b) in listOf(
            original.first to original.second.replace("final class Models", "class Models"),
            original.first to original.second.replace("@Override protected", "@Override public String getName() { return \"custom\"; } @Override protected"),
            original.first.replace("new Models(output,", "new Unbound(output,") to original.second,
        )) {
            launcher.writeText(a)
            models.writeText(b)
            val earlier = Forge1192ModelProvidersDatagen.analyze(root)
            assertTrue(earlier.errorCount > 0)
            val held = Forge1192DataProviders.apply(root)
            assertTrue(held.changes.isEmpty())
            assertTrue(held.errors.isNotEmpty())
            assertEquals(a, launcher.readText())
            assertEquals(b, models.readText())
        }
    }
}
