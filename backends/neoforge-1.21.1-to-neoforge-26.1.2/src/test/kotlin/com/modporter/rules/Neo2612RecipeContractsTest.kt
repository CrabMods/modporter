package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612RecipeContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, content: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(content) }
    private fun fixture(): Pair<Path, Path> {
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\nminecraft_version=1.21.1\n")
        val api = temp.resolve("api")
        put(api, "net/minecraft/core/HolderLookup.java", "package net.minecraft.core; public interface HolderLookup { interface Provider {} }")
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack {}")
        put(api, "net/minecraft/world/item/crafting/CraftingInput.java", "package net.minecraft.world.item.crafting; public class CraftingInput {}")
        put(api, "net/minecraft/world/item/crafting/CraftingBookCategory.java", "package net.minecraft.world.item.crafting; public enum CraftingBookCategory { MISC, EQUIPMENT }")
        put(api, "net/minecraft/world/item/crafting/CraftingRecipe.java", "package net.minecraft.world.item.crafting; public interface CraftingRecipe { CraftingBookCategory category(); }")
        put(api, "net/minecraft/world/item/crafting/RecipeSerializer.java", "package net.minecraft.world.item.crafting; public interface RecipeSerializer<T> {}")
        put(api, "net/minecraft/world/item/crafting/CustomRecipe.java", """
            package net.minecraft.world.item.crafting;
            public abstract class CustomRecipe implements CraftingRecipe {
                private final CraftingBookCategory category;
                public CustomRecipe(CraftingBookCategory category) { this.category = category; }
                public CraftingBookCategory category() { return category; }
                public abstract net.minecraft.world.item.ItemStack assemble(CraftingInput input, net.minecraft.core.HolderLookup.Provider registry);
                public abstract RecipeSerializer<?> getSerializer();
                public abstract boolean canCraftInDimensions(int width, int height);
            }
        """.trimIndent())
        put(api, "net/minecraft/world/item/crafting/SimpleCraftingRecipeSerializer.java", """
            package net.minecraft.world.item.crafting;
            public class SimpleCraftingRecipeSerializer<T extends CraftingRecipe> implements RecipeSerializer<T> {
                public SimpleCraftingRecipeSerializer(Factory<T> factory) {}
                public interface Factory<T> { T create(CraftingBookCategory category); }
            }
        """.trimIndent())
        return source to api
    }

    private fun apply(source: Path, api: Path) = run {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    @Test fun `special recipes retain category codec metadata and both assembly entry points`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Upgrade.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.world.item.crafting.*;
            public class Upgrade extends CustomRecipe {
                public static final SimpleCraftingRecipeSerializer<Upgrade> SERIALIZER = new SimpleCraftingRecipeSerializer<>(Upgrade::new);
                public Upgrade(CraftingBookCategory category) { super(category); }
                @Override public ItemStack assemble(CraftingInput input, HolderLookup.Provider registry) { return new ItemStack(); }
                @Override public boolean canCraftInDimensions(int width, int height) { return width * height >= 2; }
                @Override public RecipeSerializer<?> getSerializer() { return SERIALIZER; }
            }
        """.trimIndent())
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("RecipeSerializer<Upgrade> SERIALIZER"), output)
        assertTrue(output.contains("LegacyRecipeSerializers.simple(Upgrade::new)"), output)
        assertTrue(output.contains("super();"), output)
        assertTrue(output.contains("this.modporterRecipeCategory = category;"), output)
        assertTrue(output.contains("return this.modporterRecipeCategory;"), output)
        assertTrue(output.contains("assemble(CraftingInput input, HolderLookup.Provider registry)"), output)
        assertTrue(output.contains("return assemble(input);"), output)
        assertTrue(output.contains("assemble(CraftingInput input)"), output)
        assertTrue(output.contains("return width * height >= 2;"), output)
        val helper = source.resolve("src/main/java/com/modporter/generated/example/v2612/recipes/LegacyRecipeSerializers.java")
        assertTrue(helper.exists())
    }

    @Test fun `assembly reading its registry context reads the 1_2_1_1 argument`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/NeedsRegistry.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.world.item.crafting.*;
            abstract class NeedsRegistry extends CustomRecipe {
                public NeedsRegistry(CraftingBookCategory category) { super(category); }
                @Override public ItemStack assemble(CraftingInput input, HolderLookup.Provider registry) { registry.toString(); return new ItemStack(); }
                static ItemStack call(CustomRecipe recipe, CraftingInput input, HolderLookup.Provider registries) { return recipe.assemble(input, registries); }
            }
        """.trimIndent())
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        val helper = "com.modporter.generated.example.v2612.recipes.LegacyRecipeRegistries"
        assertTrue("final net.minecraft.core.HolderLookup.Provider registry = $helper.current();" in output, output)
        assertTrue("return $helper.assemble(this, input, registry);" in output, output)
        assertTrue("return $helper.assemble(recipe, input, registries);" in output, output)
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/recipes/LegacyRecipeRegistries.java").readText()
        assertTrue("server != null && server.isSameThread()" in generated, generated)
    }

    @Test fun `assembly reassigning its registry context refuses`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/NeedsRegistry.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.world.item.crafting.*;
            abstract class NeedsRegistry extends CustomRecipe {
                public NeedsRegistry(CraftingBookCategory category) { super(category); }
                @Override public ItemStack assemble(CraftingInput input, HolderLookup.Provider registry) { registry = null; return new ItemStack(); }
            }
        """.trimIndent())
        val before = file.readText()
        val result = apply(source, api)
        assertTrue(result.errors.any { it.contains("reassigns its 1.21.1 registry context") }, result.errors.joinToString())
        assertEquals(before, file.readText())
    }

    @Test fun `CustomRecipe casts unresolved or wildcard getSerializer return with SuppressWarnings`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/DoughRecipe.java", """
            package example;
            import java.util.function.Supplier;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.*;
            class DoughRecipe extends CustomRecipe {
                static final Supplier<RecipeSerializer<?>> DOUGH = null;
                public DoughRecipe(CraftingBookCategory category) { super(category); }
                @Override public boolean matches(CraftingInput input, net.minecraft.world.level.Level level) { return false; }
                @Override public ItemStack assemble(CraftingInput input, HolderLookup.Provider registries) { return ItemStack.EMPTY; }
                @Override public boolean canCraftInDimensions(int width, int height) { return true; }
                @Override public RecipeSerializer<?> getSerializer() { return DOUGH.get(); }
            }
        """.trimIndent())
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue("@SuppressWarnings(\"unchecked\")" in output, output)
        assertTrue("(net.minecraft.world.item.crafting.RecipeSerializer<? extends net.minecraft.world.item.crafting.CustomRecipe>) (DOUGH.get())" in output, output)
    }
}
