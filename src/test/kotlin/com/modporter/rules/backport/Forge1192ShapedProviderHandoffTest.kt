package com.modporter.rules.backport

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Forge1192ShapedProviderHandoffTest {
    @TempDir lateinit var root: Path
    private val java get() = root.resolve("src/main/java")
    private val provider get() = java.resolve("sample/Sets.java")
    private val collector get() = java.resolve("sample/Register.java")
    private val leaf = """
        package sample;
        import java.util.function.Consumer;
        import net.minecraft.data.PackOutput;
        import net.minecraft.data.recipes.FinishedRecipe;
        import net.minecraft.data.recipes.RecipeCategory;
        import net.minecraft.data.recipes.RecipeProvider;
        import net.minecraft.data.recipes.ShapedRecipeBuilder;
        import net.minecraft.world.item.Items;
        import net.minecraft.world.level.ItemLike;

        final class Sets extends RecipeProvider {
            Sets(PackOutput output) { super(output); }

            @Override
            protected void buildRecipes(Consumer<FinishedRecipe> consumer) {
                ItemLike result = Items.STICK;
                ShapedRecipeBuilder.shaped(RecipeCategory.TOOLS, result)
                    .pattern("##")
                    .define('#', Items.PAPER)
                    .unlockedBy("has_paper", has(Items.PAPER))
                    .save(consumer, "sample:joint");
            }

        }
    """.trimIndent()
    private val launcher = """
        package sample;
        import net.minecraft.data.DataGenerator;
        import net.minecraft.data.PackOutput;
        import net.minecraftforge.data.event.GatherDataEvent;
        public final class Register {
            static void gather(GatherDataEvent event) {
                DataGenerator gen = event.getGenerator();
                PackOutput output = gen.getPackOutput();
                if (event.includeServer()) gen.addProvider(true, new Sets(output));
            }
        }
    """.trimIndent()

    private fun plan(source: String = leaf, event: String = launcher) =
        Forge1192ShapedProviderHandoff.plan(java, mapOf(provider to source, collector to event))

    @Test fun keepServerConstructionTimingAndAllAuthoredRecipeFields() {
        val scoped = "if (event.includeServer()) gen.addProvider(true, new Sets(output));"
        val direct = "gen.addProvider(event.includeServer(), new Sets(output));"
        for (registration in listOf(scoped, direct, "if (event.includeServer()) { gen.addProvider(true, new Sets(output)); }")) {
            for (key in listOf("BUILDING_BLOCKS", "DECORATIONS", "REDSTONE", "TRANSPORTATION", "TOOLS", "COMBAT", "FOOD", "BREWING", "MISC")) {
                val before = leaf.replace("RecipeCategory.TOOLS", "RecipeCategory.$key")
                val event = launcher.replace(scoped, registration)
                val result = assertNotNull(plan(before, event))
                assertEquals(provider, result.provider)
                assertEquals(Forge1192CategorizedCraftingRule.rewrite(before, emptySet())!!.java, result.factory)
                val after = result.output.getValue(provider)
                assertTrue("CategorizedCrafting.shaped(CategorizedCrafting.Category.$key, result)" in after)
                assertTrue("Sets(DataGenerator output) { super(output); }" in after)
                assertTrue("protected void buildCraftingRecipes(Consumer<FinishedRecipe> consumer)" in after)
                assertEquals(before.substringAfter(".pattern("), after.substringAfter(".pattern("))
                assertTrue("protected void saveAdvancement(net.minecraft.data.CachedOutput cache," in after)
                assertTrue("advancement.addProperty(\"sends_telemetry_event\", false);" in after)
                assertTrue("super.saveAdvancement(cache, advancement, path);" in after)
                val updated = result.output.getValue(collector)
                assertTrue(registration.replace("new Sets(output)", "new Sets(gen)") in updated)
                assertFalse("PackOutput" in updated || "PackOutput" in after)
                assertNull(Forge1192ShapedProviderHandoff.plan(java, result.output))
            }
        }
    }

    @Test fun rejectOpenAndExtraConsumersShadowTypesAndIncompleteFluentExpressions() {
        for (s in listOf(
            leaf.replace("final class Sets", "class Sets"),
            leaf.replace("final class Sets", "public final class Sets"),
            leaf.replace("net.minecraft.data.recipes.RecipeProvider", "foreign.RecipeProvider"),
            leaf.replace("import net.minecraft.world.item.Items;", "import foreign.Items;"),
            leaf.replace("super(output);", "super(output); inspect(output);"),
            leaf.replace("@Override", "void saveAdvancement() {} @Override"),
            leaf.replace("Consumer<FinishedRecipe>", "Consumer<Object>"),
            leaf.replace("ItemLike result", "ItemLike RecipeCategory"),
            leaf.replace("Items.STICK", "unproved()"),
            leaf.replace(".pattern(", ".showNotification(false).pattern("),
            leaf.replace(".save(consumer,", ".save(other,"),
            leaf.replace("RecipeCategory.TOOLS", "RecipeCategory.UNPROVED")
        )) assertNull(plan(s))
        for (s in listOf(
            launcher.replace("event.includeServer()", "event.includeClient()"),
            launcher.replace("true,", "false,"),
            launcher.replace("new Sets(output)", "new Other(output)"),
            launcher.replace("if (event", "output = another(); if (event"),
            launcher.replace("if (event", "gen = replacement; if (event"),
            launcher.replace("net.minecraftforge.data.event.GatherDataEvent", "foreign.GatherDataEvent"),
            launcher.replace("new Sets(output));", "new Sets(output)); else fallback();")
        )) assertNull(plan(event = s))
        assertNull(Forge1192ShapedProviderHandoff.plan(java, mapOf(provider to leaf, collector to launcher,
            java.resolve("sample/Other.java") to "package sample; class Other {}")))
        assertNull(Forge1192ShapedProviderHandoff.plan(java, mapOf(provider to leaf,
            java.resolve("elsewhere/Register.java") to launcher)))
    }

    @Test fun sourcePlanningNeverInstallsAnUnverifiedRuntimeOrErasesIncompleteCategories() {
        Files.createDirectories(provider.parent)
        provider.writeText(leaf)
        collector.writeText(launcher)
        val broken = root.resolve("not-a-release.jar")
        broken.writeText("not a release artifact")
        val pin = "896f20a47b1f665ccc2b703323e9aca2ae047f53bf6cdc30975c6618a6403a67"
        for (write in listOf(false, true)) {
            for (s in listOf(leaf, leaf.replace("final class Sets", "class Sets"))) {
                provider.writeText(s)
                val result = Forge1192CategorizedDatagen.reviewed(root, write, broken.toString(), pin)
                assertTrue(result.changes.isEmpty())
                val expected = if (s == leaf) "Unexpected canonical" else "cannot close"
                assertTrue(result.errors.single().contains(expected), result.toString())
                val dry = Forge1192DataProviders.analyze(root, listOf(result))
                assertEquals(1, dry.refusals.size)
                assertEquals(dry, Forge1192DataProviders.apply(root))
                assertEquals(s, provider.readText())
                assertEquals(launcher, collector.readText())
                assertFalse(Files.exists(root.resolve(".modporter")))
            }
        }
    }
}
