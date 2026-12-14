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

    @Test fun `rejects serializer type capture before touching any recipe signature`() {
        val file = root.resolve("src/main/java/test").createDirectories().resolve("WandRecipe.java")
        val header = "class WandRecipe extends CustomRecipe {"
        for (declaration in listOf(
            "$header private interface SimpleRecipeSerializer<X> {}",
            "$header static final class SimpleCraftingRecipeSerializer<X> {}",
            "$header enum SimpleRecipeSerializer { VALUE }",
            "class WandRecipe<SimpleRecipeSerializer> extends CustomRecipe {",
            "class WandRecipe extends CustomRecipe implements AdditionalTypes {"
        )) {
            val source = reviewed.replace(header, declaration)
            file.writeText(source)
            val preview = Forge1192CustomRecipes.analyze(root)
            assertTrue(preview.errors.single().contains("serializer type conflict"), preview.toString())
            assertTrue(preview.changes.isEmpty())
            assertEquals(source, file.readText())
            assertEquals(preview, Forge1192CustomRecipes.apply(root))
            assertEquals(source, file.readText())
        }
        // A value name alone cannot capture a type in a field or constructor.
        val control = reviewed.replace(header, "$header static final int SimpleRecipeSerializer = 7;")
        file.writeText(control)
        val applied = Forge1192CustomRecipes.apply(root)
        assertTrue(applied.errors.isEmpty() && applied.changes.size == 3, applied.toString())
        assertContains(file.readText(), "static final int SimpleRecipeSerializer = 7;")
        assertContains(file.readText(), "new SimpleRecipeSerializer<>(WandRecipe::new)")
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

    @Test fun `holds additional local constructor calls and method references across sources`() {
        val dir = root.resolve("src/main/java/test").createDirectories()
        val backing = dir.resolve("WandRecipe.java")
        val caller = dir.resolve("Another.java")
        for (body in listOf(
            "return new WandRecipe(id, category);",
            "return new test.WandRecipe(id, category) {};",
            "return ((java.util.function.BiFunction<ResourceLocation, CraftingBookCategory, WandRecipe>) WandRecipe::new).apply(id, category);",
            "return new test.WandRe" + '\\' + "u0063ipe(id, category);"
        )) {
            backing.writeText(reviewed)
            val text = """
                package test;
                import net.minecraft.resources.ResourceLocation;
                import net.minecraft.world.item.crafting.CraftingBookCategory;
                class Another {
                    Object make(ResourceLocation id, CraftingBookCategory category) { $body }
                }
            """.trimIndent()
            caller.writeText(text)
            val preview = Forge1192CustomRecipes.analyze(root)
            assertTrue(preview.changes.isEmpty() && preview.errors.isNotEmpty(), preview.toString())
            assertContains(preview.errors.single(), "additional source recipe constructor use")
            assertEquals(preview, Forge1192CustomRecipes.apply(root))
            assertEquals(reviewed, backing.readText())
            assertEquals(text, caller.readText())
        }
        caller.writeText("package test; class Another {}")
        assertEquals(3, Forge1192CustomRecipes.apply(root).changes.size)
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
        val registrar = "public class Serializers {"
        for (bad in listOf(
            ownerText.replace(registrar, "$registrar private interface SimpleRecipeSerializer<T> {}"),
            ownerText.replace(registrar, "public class Serializers extends UnresolvedParent {"),
            ownerText.replace(registrar, "$registrar SimpleRecipeSerializer<?> existing;"),
            ownerText.replace("WandRecipe::new", "OtherRecipe::new"),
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
