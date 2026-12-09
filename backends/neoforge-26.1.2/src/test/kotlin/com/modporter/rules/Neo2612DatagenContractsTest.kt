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

class Neo2612DatagenContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, path: String, value: String) = root.resolve(path).also { it.parent.createDirectories(); it.writeText(value) }

    @Test fun `ordinary constructions of inherited member records stay intact during recipe provider planning`() {
        val source = temp.resolve("inherited-records").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("record-api")
        put(api, "linked/Geometry.java", """
            package linked;
            public class Geometry { public record Point(int value) {} }
        """.trimIndent())
        val javaRoot = source.resolve("src/main/java")
        val file = put(javaRoot, "example/Mesh.java", """
            package example;
            public final class Mesh extends linked.Geometry {}
            class Builder {
                Object point() { return new Mesh.Point(3); }
            }
        """.trimIndent())
        val original = file.readText()
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(javaRoot, config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(
            PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val result = Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        assertEquals(original, file.readText())
    }

    @Test fun `all-mode datagen keeps client model provider and validates resource-backed generated adapters`() {
        val source = temp.resolve("models").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        put(source, "build.gradle", "neoForge { runs { data { programArguments.addAll '--all' } } }")
        val api = temp.resolve("model-api")
        mapOf(
            "net/minecraft/data/PackOutput.java" to "package net.minecraft.data; public class PackOutput {}",
            "net/neoforged/neoforge/common/data/ExistingFileHelper.java" to "package net.neoforged.neoforge.common.data; public class ExistingFileHelper {}",
            "net/neoforged/neoforge/data/event/GatherDataEvent.java" to """
                package net.neoforged.neoforge.data.event;
                public class GatherDataEvent {
                    public boolean includeClient() { return true; }
                    public boolean includeServer() { return true; }
                    public net.neoforged.neoforge.common.data.ExistingFileHelper getExistingFileHelper() { return null; }
                }
            """.trimIndent(),
            "net/neoforged/neoforge/client/model/generators/ItemModelProvider.java" to """
                package net.neoforged.neoforge.client.model.generators;
                public abstract class ItemModelProvider {
                    public ItemModelProvider(net.minecraft.data.PackOutput output, String modId, net.neoforged.neoforge.common.data.ExistingFileHelper helper) {}
                    protected abstract void registerModels();
                }
            """.trimIndent()
        ).forEach { (path, value) -> put(api, path, value) }
        val model = put(source, "src/main/java/example/Models.java", """
            package example;
            import net.neoforged.neoforge.client.model.generators.ItemModelProvider;
            import net.neoforged.neoforge.common.data.ExistingFileHelper;
            class Models extends ItemModelProvider {
                Models(net.minecraft.data.PackOutput output, ExistingFileHelper helper) { super(output, "example", helper); }
                protected void registerModels() {}
            }
        """.trimIndent())
        val setup = put(source, "src/main/java/example/Setup.java", """
            package example;
            import net.neoforged.neoforge.data.event.GatherDataEvent;
            import net.neoforged.neoforge.common.data.ExistingFileHelper;
            class Setup {
                static void data(GatherDataEvent event) {
                    ExistingFileHelper helper = event.getExistingFileHelper();
                    if (event.includeClient()) new Models(null, helper);
                }
            }
        """.trimIndent())
        fun run(): com.modporter.core.pipeline.PassResult {
            val solver = CombinedTypeSolver()
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
            solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
            val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
            return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
        }
        val before = setup.readText()
        put(source, "build.gradle", "neoForge { runs { data { programArguments.addAll '--client' } } }")
        val rejected = run()
        assertTrue(rejected.errors.any { "client/server run configuration" in it }, rejected.errors.joinToString())
        assertEquals(before, setup.readText())
        put(source, "build.gradle", "neoForge { runs { data { programArguments.addAll '--all' } } }")
        val result = run()
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(model.readText().contains("extends LegacyItemModelProvider"), model.readText())
        assertTrue(setup.readText().contains("import net.neoforged.neoforge.data.event.GatherDataEvent.Client;"), setup.readText())
        assertTrue(setup.readText().contains("data(Client event)"), setup.readText())
        assertTrue(setup.readText().contains("ResourceManager helper = event.getResourceManager(net.minecraft.server.packs.PackType.CLIENT_RESOURCES)"), setup.readText())
        assertTrue(setup.readText().contains("if (true)"), setup.readText())
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/datagen/LegacyItemModelProvider.java").readText()
        assertTrue(generated.contains("value.assertExistence()"))
        assertTrue(generated.contains("LegacyGeneratedResources.exists(resources, texture.withPrefix(\"textures/\").withSuffix(\".png\"))"))
        assertTrue(generated.contains("itemPaths.json("))
    }
    @Test fun `recipe provider runner defers construction and threads item lookup into static helpers`() {
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        mapOf(
            "net/minecraft/core/HolderLookup.java" to "package net.minecraft.core; public interface HolderLookup { interface Provider {} }",
            "net/minecraft/data/PackOutput.java" to "package net.minecraft.data; public class PackOutput {}",
            "net/minecraft/data/DataProvider.java" to "package net.minecraft.data; public interface DataProvider {}",
            "net/minecraft/data/DataGenerator.java" to "package net.minecraft.data; public class DataGenerator { public <T extends DataProvider> T addProvider(boolean enabled, T value) { return value; } }",
            "net/minecraft/data/recipes/RecipeOutput.java" to "package net.minecraft.data.recipes; public interface RecipeOutput {}",
            "net/minecraft/world/level/ItemLike.java" to "package net.minecraft.world.level; public interface ItemLike {}",
            "net/minecraft/advancements/critereon/ItemPredicate.java" to """
                package net.minecraft.advancements.critereon;
                public class ItemPredicate {
                    public static class Builder {
                        public static Builder item() { return new Builder(); }
                        public Builder of(net.minecraft.world.level.ItemLike value) { return this; }
                        public ItemPredicate build() { return new ItemPredicate(); }
                    }
                }
            """.trimIndent(),
            "net/minecraft/data/recipes/RecipeProvider.java" to """
                package net.minecraft.data.recipes;
                public abstract class RecipeProvider implements net.minecraft.data.DataProvider {
                    public RecipeProvider(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> registry) {}
                    protected abstract void buildRecipes(RecipeOutput output);
                }
            """.trimIndent()
        ).forEach { (path, value) -> put(api, path, value) }
        val helper = put(source, "src/main/java/example/Inputs.java", """
            package example;
            import net.minecraft.advancements.critereon.ItemPredicate;
            import net.minecraft.world.level.ItemLike;
            import java.util.List;
            class Inputs {
                static ItemPredicate from(ItemLike item) {
                    ItemPredicate.Builder List = ItemPredicate.Builder.item();
                    return List.of(item).build();
                }
            }
        """.trimIndent())
        val provider = put(source, "src/main/java/example/Recipes.java", """
            package example;
            import net.minecraft.data.PackOutput;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.data.recipes.*;
            import java.util.concurrent.CompletableFuture;
            class Recipes extends RecipeProvider {
                public Recipes(PackOutput output, CompletableFuture<HolderLookup.Provider> registry) { super(output, registry); }
                @Override protected void buildRecipes(RecipeOutput consumer) { Inputs.from(null); }
            }
        """.trimIndent())
        val registration = put(source, "src/main/java/example/Setup.java", """
            package example;
            class Setup {
                void register(net.minecraft.data.DataGenerator generator, net.minecraft.data.PackOutput output,
                        java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> registry) {
                    generator.addProvider(true, new Recipes(output, registry));
                }
            }
        """.trimIndent())
        val unrelated = put(source, "src/main/java/example/Unrelated.java", """
            package example;
            import java.util.List;
            import java.util.Map;
            class Unrelated {
                static boolean sealed;
                void record(Object value) {
                    if (sealed || !(value instanceof String screen)) { return; }
                    try { List.of(); Map.of("length", screen.length()); } catch (Throwable failure) {}
                }
            }
        """.trimIndent())
        val unrelatedBefore = unrelated.readText()
        // An unqualified call of a same-named method of an unrelated class is not the helper, even untypable.
        val sameName = put(source, "src/main/java/example/Tags.java", """
            package example;
            class Tags {
                Tags from(Object value) { return this; }
                Tags run() { return from(Missing.VALUE); }
            }
        """.trimIndent())
        val sameNameBefore = sameName.readText()
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val result = Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertEquals(unrelatedBefore, unrelated.readText())
        assertEquals(sameNameBefore, sameName.readText())
        assertTrue(helper.readText().contains("net.minecraft.core.HolderGetter<net.minecraft.world.item.Item> modporterItems"), helper.readText())
        assertTrue(helper.readText().contains(".of(modporterItems, item)"), helper.readText())
        assertTrue(provider.readText().contains("Inputs.from(this.items, null)"), provider.readText())
        assertTrue(provider.readText().contains("protected void buildRecipes()"), provider.readText())
        assertTrue(provider.readText().contains("RecipeOutput consumer = this.output"), provider.readText())
        assertTrue(provider.readText().contains("RecipeProvider.Runner(output, registry)"), provider.readText())
        assertTrue(registration.readText().contains("example.Recipes.modporterRunner(output, registry)"), registration.readText())
    }

    @Test fun `special recipe constructor reference becomes a supplier applying the same function to MISC at save`() {
        val source = temp.resolve("special").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("special-api")
        put(api, "net/minecraft/world/item/crafting/CraftingBookCategory.java", "package net.minecraft.world.item.crafting; public enum CraftingBookCategory { BUILDING, MISC }")
        put(api, "net/minecraft/world/item/crafting/Recipe.java", "package net.minecraft.world.item.crafting; public interface Recipe<T> {}")
        put(api, "net/minecraft/data/recipes/RecipeOutput.java", "package net.minecraft.data.recipes; public interface RecipeOutput { void accept(String id, net.minecraft.world.item.crafting.Recipe<?> recipe); }")
        put(api, "net/minecraft/resources/ResourceLocation.java", "package net.minecraft.resources; public class ResourceLocation {}")
        put(api, "net/minecraft/data/recipes/SpecialRecipeBuilder.java", """
            package net.minecraft.data.recipes;
            import net.minecraft.world.item.crafting.*;
            public class SpecialRecipeBuilder {
                private final java.util.function.Function<CraftingBookCategory, Recipe<?>> factory;
                SpecialRecipeBuilder(java.util.function.Function<CraftingBookCategory, Recipe<?>> factory) { this.factory = factory; }
                public static SpecialRecipeBuilder special(java.util.function.Function<CraftingBookCategory, Recipe<?>> factory) { return new SpecialRecipeBuilder(factory); }
                public void save(RecipeOutput output, String id) { output.accept(id, this.factory.apply(CraftingBookCategory.MISC)); }
            }
        """.trimIndent())
        put(source, "src/main/java/example/ExampleRecipe.java", """
            package example;
            public class ExampleRecipe implements net.minecraft.world.item.crafting.Recipe<Object> {
                public static int created;
                public final net.minecraft.world.item.crafting.CraftingBookCategory category;
                public ExampleRecipe(net.minecraft.world.item.crafting.CraftingBookCategory category) { this.category = category; created++; }
            }
        """.trimIndent())
        val recipes = put(source, "src/main/java/example/Recipes.java", """
            package example;
            import net.minecraft.data.recipes.RecipeOutput;
            import net.minecraft.data.recipes.SpecialRecipeBuilder;
            public class Recipes {
                static net.minecraft.resources.ResourceLocation unused;
                public static SpecialRecipeBuilder build() { return SpecialRecipeBuilder.special(example.ExampleRecipe::new); }
            }
        """.trimIndent())
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val result = Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(recipes.readText().contains("SpecialRecipeBuilder.special(() -> ((java.util.function.Function<net.minecraft.world.item.crafting.CraftingBookCategory, " +
            "net.minecraft.world.item.crafting.Recipe<?>>) example.ExampleRecipe::new).apply(net.minecraft.world.item.crafting.CraftingBookCategory.MISC))"), recipes.readText())
        // Against the 26.1.2 Supplier factory: one recipe, created at save time, with MISC.
        put(api, "net/minecraft/data/recipes/SpecialRecipeBuilder.java", """
            package net.minecraft.data.recipes;
            import net.minecraft.world.item.crafting.*;
            public class SpecialRecipeBuilder {
                private final java.util.function.Supplier<Recipe<?>> factory;
                SpecialRecipeBuilder(java.util.function.Supplier<Recipe<?>> factory) { this.factory = factory; }
                public static SpecialRecipeBuilder special(java.util.function.Supplier<Recipe<?>> factory) { return new SpecialRecipeBuilder(factory); }
                public void save(RecipeOutput output, String id) { output.accept(id, this.factory.get()); }
            }
        """.trimIndent())
        put(api, "net/minecraft/resources/Identifier.java", "package net.minecraft.resources; public class Identifier {}")
        put(source, "src/main/java/example/Probe.java", """
            package example;
            public class Probe {
                public static void verify() {
                    var builder = Recipes.build();
                    if (ExampleRecipe.created != 0) throw new AssertionError("eager factory");
                    Object[] saved = new Object[1];
                    builder.save((id, recipe) -> saved[0] = recipe, "example:special");
                    if (ExampleRecipe.created != 1 || ((ExampleRecipe) saved[0]).category != net.minecraft.world.item.crafting.CraftingBookCategory.MISC) throw new AssertionError("category");
                }
            }
        """.trimIndent())
        val classes = temp.resolve("special-classes").createDirectories()
        val files = listOf(source.resolve("src/main/java"), api).flatMap { dir -> java.nio.file.Files.walk(dir).use { it.filter { path -> path.extension == "java" }.toList() } }
        val diagnostics = java.io.ByteArrayOutputStream()
        val args = listOf("-encoding", "UTF-8", "-d", classes.toString()) + files.map { it.toString() }
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, diagnostics, diagnostics, *args.toTypedArray()), diagnostics.toString("UTF-8"))
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), javaClass.classLoader).use { loader ->
            loader.loadClass("example.Probe").getMethod("verify").invoke(null)
        }
    }
}
