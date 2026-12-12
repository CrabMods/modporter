package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192SpecialRecipeDataTest {
    @TempDir lateinit var root: Path
    private val pkg get() = root.resolve("src/main/java/other").createDirectories()
    private val provider get() = pkg.resolve("SpecialData.java")
    private val register get() = pkg.resolve("Data.java")
    private val call = """SpecialRecipeBuilder.special(RecipeSerializer.BOOK_CLONING).save(sink, "demo:write/book");"""
    private val source = """
        package other;
        import java.util.function.Consumer;
        import net.minecraft.data.PackOutput;
        import net.minecraft.data.recipes.FinishedRecipe;
        import net.minecraft.data.recipes.RecipeProvider;
        import net.minecraft.data.recipes.SpecialRecipeBuilder;
        import net.minecraft.world.item.crafting.RecipeSerializer;

        final class SpecialData extends RecipeProvider {
            SpecialData(PackOutput output) { super(output); }

            @Override
            protected void buildRecipes(Consumer<FinishedRecipe> sink) {
                $call
            }
        }
    """.trimIndent()
    private val gate = """
        package other;
        import net.minecraft.data.DataGenerator;
        import net.minecraft.data.PackOutput;
        import net.minecraftforge.data.event.GatherDataEvent;

        public class Data {
            public static void collect(GatherDataEvent event) {
                DataGenerator data = event.getGenerator();
                PackOutput root = data.getPackOutput();
                if (event.includeServer()) data.addProvider(true, new SpecialData(root));
            }
        }
    """.trimIndent()

    @Test fun preservesStockSerializerAndNativeResultWithMiscInBothGateForms() {
        for (input in listOf(gate, gate.replace("if (event.includeServer()) data.addProvider(true,",
            "data.addProvider(event.includeServer(),"))) {
            provider.writeText(source)
            register.writeText(input)
            val dry = Forge1192DataProviders.analyze(root)
            assertEquals(2, dry.changes.size, dry.toString())
            assertEquals(source, provider.readText())
            assertEquals(input, register.readText())
            assertEquals(dry, Forge1192DataProviders.apply(root))
            val target = provider.readText()
            for (part in listOf("new FinishedRecipe()", "original.serializeRecipeData(data);",
                """data.addProperty("category", "misc");""", "return original.getType();",
                "return original.getId();", "return original.serializeAdvancement();",
                "return original.getAdvancementId();", call.replace(".save(sink,", ".save(modporterSpecial(sink),"),
                "SpecialData(DataGenerator output)", "buildCraftingRecipes(Consumer<FinishedRecipe> sink)"))
                assertContains(target, part)
            for (part in listOf("PackOutput", "org.modporter.runtime", "java.lang.reflect", "Class.forName", "show_notification"))
                assertFalse(part in target)
            assertContains(register.readText(), "new SpecialData(data)")
            assertContains(register.readText(), "event.includeServer()")
            assertTrue(Forge1192DataProviders.apply(root).changes.isEmpty())
        }
    }

    @Test fun holdsExternalOwnersOpenWritersAndOtherRecipeKindsWithoutEitherWrite() {
        for ((leaf, event) in listOf(
            source.replace("net.minecraft.world.item.crafting.RecipeSerializer", "foreign.RecipeSerializer") to gate,
            source.replace("net.minecraft.data.recipes.SpecialRecipeBuilder", "foreign.SpecialRecipeBuilder") to gate,
            source.replace("BOOK_CLONING", "SHAPED_RECIPE") to gate,
            source.replace("BOOK_CLONING", "DECORATED_POT_RECIPE") to gate,
            source.replace("RecipeSerializer.BOOK_CLONING", "provide()") to gate,
            source.replace(".save(sink,", ".save(record -> sink.accept(record),") to gate,
            source.replace("demo:write/book", "demo:../oops") to gate,
            source.replace("final class", "public final class") to gate,
            source.replace("final class", "class") to gate,
            source.replace("SpecialRecipeBuilder.special(", "new SpecialRecipeBuilder(") to gate,
            source.replace(call, "$call\n        $call") to gate,
            source.replace("sink", "RecipeSerializer") to gate,
            source.replace("BOOK_CLONING", "\\u0042OOK_CLONING") to gate,
            source to gate.replace("event.includeServer()", "event.includeClient()"),
            source to gate.replace("if (event", "data = event.getGenerator(); if (event"),
            source to gate.replace("new SpecialData(root)", "create(root)"),
            source to gate.replace("event.getGenerator()", "borrow()")
        )) {
            provider.writeText(leaf)
            register.writeText(event)
            val result = Forge1192DataProviders.apply(root)
            assertTrue(result.changes.isEmpty() && result.errorCount > 0, "$leaf\n$event\n$result")
            assertEquals(leaf, provider.readText())
            assertEquals(event, register.readText())
        }
    }

    @Test fun refusesAnAdditionalOrUntrackedOwner() {
        provider.writeText(source)
        register.writeText(gate)
        root.resolve("src/main/kotlin").createDirectories()
        assertTrue(Forge1192DataProviders.apply(root).errorCount > 0)
        assertEquals(source, provider.readText())
        assertEquals(gate, register.readText())
    }
}
