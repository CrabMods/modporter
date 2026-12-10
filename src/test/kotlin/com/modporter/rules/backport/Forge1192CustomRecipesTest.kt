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

class Forge1192CustomRecipesTest {
    @TempDir lateinit var root: Path

    private val reviewed = """
        package test;
        import net.minecraft.core.RegistryAccess;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.inventory.CraftingContainer;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.world.item.crafting.CraftingBookCategory;
        import net.minecraft.world.item.crafting.CustomRecipe;
        import net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer;

        class WandRecipe extends CustomRecipe {
            static final SimpleCraftingRecipeSerializer<WandRecipe> SERIALIZER = new SimpleCraftingRecipeSerializer<>(WandRecipe::new);
            WandRecipe(ResourceLocation id, CraftingBookCategory category) {
                super(id, category);
            }
            @Override public ItemStack assemble(CraftingContainer inv, RegistryAccess access) {
                return inv.getItem(0).copy();
            }
        }
    """.trimIndent()

    @Test fun `adapts target callback but keeps implementation and constructor reference`() {
        val java = root.resolve("src/main/java/test").createDirectories().resolve("WandRecipe.java")
        java.writeText(reviewed)
        val dry = Forge1192CustomRecipes.analyze(root)
        assertTrue(dry.errors.isEmpty(), dry.toString())
        assertEquals(3, dry.changes.size)
        assertEquals(reviewed, java.readText())
        assertEquals(dry, Forge1192CustomRecipes.apply(root))
        val result = java.readText()
        for (token in listOf("super(id);", "assemble(CraftingContainer inv)", "inv.getItem(0).copy()",
            "SimpleRecipeSerializer<WandRecipe>", "new SimpleRecipeSerializer<>(WandRecipe::new)")) assertContains(result, token)
        for (token in listOf("RegistryAccess", "CraftingBookCategory", "SimpleCraftingRecipeSerializer")) assertFalse(result.contains(token))
        val next = Forge1192CustomRecipes.analyze(root)
        assertTrue(next.errors.isEmpty() && next.changes.isEmpty(), next.toString())
    }

    @Test fun `does not drop used category or registry access or unidentified constructor`() {
        val dir = root.resolve("src/main/java/test").createDirectories()
        val good = dir.resolve("A.java")
        val bad = dir.resolve("Z.java")
        good.writeText(reviewed)
        for (variant in listOf(reviewed.replace("super(id, category);", "super(id, category); audit(category);"),
            reviewed.replace("return inv", "audit(access); return inv"),
            reviewed.replace("WandRecipe::new", "OtherRecipe::new"))) {
            bad.writeText(variant)
            val result = Forge1192CustomRecipes.apply(root)
            assertTrue(result.errors.isNotEmpty() && result.changes.isEmpty(), result.toString())
            assertEquals(reviewed, good.readText())
            assertEquals(variant, bad.readText())
        }
    }
}
