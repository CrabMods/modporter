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

    @Test fun `links a unique external Forge registration without rewriting unrelated owners`() {
        val recipe = root.resolve("src/main/java/example/craft").createDirectories().resolve("WandRecipe.java")
        val owner = root.resolve("src/main/java/example/setup").createDirectories().resolve("Serializers.java")
        val recipeText = """
            package example.craft;
            import example.setup.Serializers;
            import net.minecraft.core.RegistryAccess;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.inventory.CraftingContainer;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.CraftingBookCategory;
            import net.minecraft.world.item.crafting.CustomRecipe;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            public class WandRecipe extends CustomRecipe {
                public WandRecipe(ResourceLocation id, CraftingBookCategory category) { super(id, category); }
                public ItemStack assemble(CraftingContainer inv, RegistryAccess access) { return inv.getItem(0).copy(); }
                @Override public RecipeSerializer<?> getSerializer() { return Serializers.WAND.get(); }
            }
        """.trimIndent()
        val ownerText = """
            package example.setup;
            import example.craft.WandRecipe;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            import net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegistryObject;
            public class Serializers {
                public static final DeferredRegister<RecipeSerializer<?>> RECIPES = DeferredRegister.create(ForgeRegistries.RECIPE_SERIALIZERS, "example");
                public static final RegistryObject<RecipeSerializer<WandRecipe>> WAND = RECIPES.register("wand", () -> new SimpleCraftingRecipeSerializer<>(WandRecipe::new));
            }
        """.trimIndent()
        recipe.writeText(recipeText)
        for (bad in listOf(ownerText.replace("WandRecipe::new", "OtherRecipe::new"),
            ownerText.replace("ForgeRegistries.RECIPE_SERIALIZERS", "ForgeRegistries.BLOCKS"))) {
            owner.writeText(bad)
            val refusal = Forge1192CustomRecipes.apply(root)
            assertTrue(refusal.changes.isEmpty() && refusal.errors.isNotEmpty(), refusal.toString())
            assertEquals(recipeText, recipe.readText())
            assertEquals(bad, owner.readText())
        }
        owner.writeText(ownerText)
        val preview = Forge1192CustomRecipes.analyze(root)
        assertEquals(3, preview.changes.size)
        assertTrue(preview.errors.isEmpty(), preview.toString())
        assertEquals(recipeText, recipe.readText())
        assertEquals(ownerText, owner.readText())
        assertEquals(preview, Forge1192CustomRecipes.apply(root))
        assertContains(recipe.readText(), "public WandRecipe(ResourceLocation id)")
        assertContains(recipe.readText(), "inv.getItem(0).copy()")
        assertContains(recipe.readText(), "return Serializers.WAND.get()")
        assertContains(owner.readText(), "RECIPES.register(\"wand\", () -> new SimpleRecipeSerializer<>(WandRecipe::new))")
        val again = Forge1192CustomRecipes.apply(root)
        assertTrue(again.changes.isEmpty() && again.errors.isEmpty(), again.toString())
    }
}
