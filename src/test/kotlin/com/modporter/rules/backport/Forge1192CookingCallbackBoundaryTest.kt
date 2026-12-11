package com.modporter.rules.backport

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1192CookingCallbackBoundaryTest {
    private fun source(method: String, result: String = "result", qualifier: String = "SimpleCookingRecipeBuilder") = """
        package sample.recipes;
        import net.minecraft.data.recipes.SimpleCookingRecipeBuilder;
        import net.minecraft.data.recipes.RecipeCategory;
        import net.minecraft.world.item.crafting.Ingredient;
        import net.minecraft.world.level.ItemLike;
        class Recipes {
            static void register(Ingredient input, ItemLike result) {
                $qualifier.$method(input, RecipeCategory.FOOD, $result, 0.2f, 200);
            }
        }
    """.trimIndent() + "\n"

    private val closedProvider = Forge1192RecipeProviderClosure.Evidence(
        "example.mod.UpstreamProvider", "example.mod.GeneratedProvider", emptySet(),
        emptySet(), emptySet(), "0".repeat(64), false
    )

    @Test fun `open output callback is refused in both cooking entry points`() {
        for (method in listOf("smelting", "blasting")) {
            for (output in listOf("result", "() -> null", "net.minecraft.world.item.Items.IRON_INGOT")) {
                val text = source(method, output)
                val old = assertThrows(IllegalArgumentException::class.java) {
                    Forge1192CategorizedCookingRule.rewrite(text, emptySet())
                }
                assertTrue(old.message!!.contains("HOLD for $method"))
                val combined = assertThrows(IllegalArgumentException::class.java) {
                    Forge1192RecipeProviderClosure.rewrite(text, closedProvider)
                }
                assertEquals(old.message, combined.message)
            }
        }
    }

    @Test fun `constant book-category producers keep their exact prior rewrite`() {
        for (method in listOf("smoking", "campfireCooking")) {
            val text = source(method)
            val direct = Forge1192CategorizedCookingRule.rewrite(text, emptySet())!!
            assertEquals(1, direct.count)
            assertTrue(direct.java.contains("CategorizedCooking.$method(input, CategorizedCrafting.Category.FOOD, result, 0.2f, 200)"))
            val combined = Forge1192RecipeProviderClosure.rewrite(text, closedProvider)!!
            assertEquals(1, combined.recognizedCalls)
            assertTrue(combined.java.contains("CategorizedCooking.$method(input, org.modporter.runtime.forge1192.data.CategorizedCrafting.Category.FOOD, result, 0.2f, 200)"))
        }
    }

    @Test fun `one unsafe call holds the opted-in pass before any source or runtime change`(@TempDir root: Path) {
        val dir = Files.createDirectories(root.resolve("src/main/java/sample/recipes"))
        val first = dir.resolve("A.java")
        val second = dir.resolve("B.java")
        Files.writeString(first, source("smoking"))
        Files.writeString(second, source("smelting"))
        val before = listOf(first, second).map(Files::readString)
        val defaultResult = Forge1192CategorizedDatagen.reviewed(root, true, null, null)
        assertTrue(defaultResult.errors.isEmpty())
        assertTrue(defaultResult.changes.isEmpty())
        for (write in listOf(false, true)) {
            val held = Forge1192CategorizedDatagen.reviewed(root, write,
                root.resolve("not-accepted-or-opened.jar").toString(),
                "896f20a47b1f665ccc2b703323e9aca2ae047f53bf6cdc30975c6618a6403a67")
            assertTrue(held.changes.isEmpty())
            assertTrue(held.errors.single().contains("HOLD for smelting"))
            assertEquals(before, listOf(first, second).map(Files::readString))
            assertFalse(Files.exists(root.resolve(".modporter")))
        }
    }
}
