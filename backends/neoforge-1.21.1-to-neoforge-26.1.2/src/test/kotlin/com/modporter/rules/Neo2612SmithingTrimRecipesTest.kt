package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612SmithingTrimRecipesTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, path: String, text: String) = root.resolve(path).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }
    private fun context() = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
    private fun pattern(root: Path, key: String, item: String) = put(root, "src/main/resources/data/example/trim_pattern/$key.json",
        """{"asset_id":"example:visual_$key","description":"$key","template_item":"$item"}""")
    private fun recipe(root: Path, template: String) = put(root, "src/main/resources/data/example/recipe/trim.json", """
        {"type":"minecraft:smithing_trim","template":$template,"base":{"tag":"minecraft:trimmable_armor"},"addition":{"tag":"minecraft:trim_materials"}}
    """)
    @Test fun `smithing trim JSON derives the registry file key rather than the visual asset identifier`() {
        val root = temp.resolve("json").createDirectories()
        val originalPattern = pattern(root, "nested/mechanical", "example:template").readText()
        val file = recipe(root, """{"item":"example:template"}""")
        val pass = Neo2612ResourcesPass(context())
        assertTrue(pass.analyze(root).errors.isEmpty())
        assertFalse("\"pattern\"" in file.readText())
        val result = pass.apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val json = Json.parseToJsonElement(file.readText()).jsonObject
        assertEquals(JsonPrimitive("example:nested/mechanical"), json["pattern"])
        assertEquals(JsonPrimitive("example:template"), json["template"])
        assertEquals(JsonPrimitive("#minecraft:trimmable_armor"), json["base"])
        assertEquals(JsonPrimitive("#minecraft:trim_materials"), json["addition"])
        assertEquals(originalPattern, root.resolve("src/main/resources/data/example/trim_pattern/nested/mechanical.json").readText())
        assertEquals(0, pass.apply(root).changeCount)
        val vanilla = recipe(root, """{"item":"minecraft:bolt_armor_trim_smithing_template"}""")
        assertTrue(pass.apply(root).errors.isEmpty())
        assertEquals(JsonPrimitive("minecraft:bolt"), Json.parseToJsonElement(vanilla.readText()).jsonObject["pattern"])
        val correct = vanilla.readText()
        vanilla.writeText(correct.replace("\"minecraft:bolt\"", "\"minecraft:coast\""))
        val contradicted = vanilla.readText()
        assertTrue(pass.apply(root).errors.any { "contradicts its source template" in it })
        assertEquals(contradicted, vanilla.readText())
    }
    @Test fun `ambiguous unknown tag and union template patterns refuse all resource writes`() {
        val templates = listOf("""{"item":"example:unknown"}""", """{"tag":"example:templates"}""",
            """[{"item":"example:template"},{"item":"example:other"}]""", """{"item":"example:template"}""")
        for ((index, template) in templates.withIndex()) {
            val root = temp.resolve("refused-$index").createDirectories()
            pattern(root, "one", "example:template")
            if (index == 3) pattern(root, "two", "example:template")
            val file = recipe(root, template)
            val before = file.readText()
            val result = Neo2612ResourcesPass(context()).apply(root)
            assertTrue(result.errors.any { "trim pattern" in it || "trim template" in it }, result.errors.joinToString())
            assertEquals(before, file.readText())
        }
    }

    @Test fun `smithing trim helpers receive the full data run context and save the same recipe registry key`() {
        val root = temp.resolve("source").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        pattern(root, "mechanical", "example:template")
        val api = temp.resolve("api")
        mapOf(
            "net/minecraft/core/HolderLookup.java" to "package net.minecraft.core; public interface HolderLookup { interface Provider {} }",
            "net/neoforged/neoforge/data/event/GatherDataEvent.java" to """
                package net.neoforged.neoforge.data.event;
                public class GatherDataEvent {
                    public java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> getLookupProvider() { return null; }
                    public static class Client extends GatherDataEvent {}
                    public static class Server extends GatherDataEvent {}
                }
            """,
            "net/minecraft/data/PackOutput.java" to "package net.minecraft.data; public class PackOutput {}",
            "net/minecraft/data/DataProvider.java" to "package net.minecraft.data; public interface DataProvider {}",
            "net/minecraft/data/recipes/RecipeOutput.java" to "package net.minecraft.data.recipes; public interface RecipeOutput {}",
            "net/minecraft/data/recipes/RecipeCategory.java" to "package net.minecraft.data.recipes; public enum RecipeCategory { TOOLS }",
            "net/minecraft/world/item/crafting/Ingredient.java" to "package net.minecraft.world.item.crafting; public class Ingredient {}",
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation {}",
            "net/minecraft/data/recipes/RecipeProvider.java" to """
                package net.minecraft.data.recipes;
                public abstract class RecipeProvider implements net.minecraft.data.DataProvider {
                    public RecipeProvider(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> registry) {}
                    protected abstract void buildRecipes(RecipeOutput output);
                }
            """,
            "net/minecraft/data/recipes/SmithingTrimRecipeBuilder.java" to """
                package net.minecraft.data.recipes;
                public class SmithingTrimRecipeBuilder {
                    public static SmithingTrimRecipeBuilder smithingTrim(net.minecraft.world.item.crafting.Ingredient template, net.minecraft.world.item.crafting.Ingredient base, net.minecraft.world.item.crafting.Ingredient addition, RecipeCategory category) { return null; }
                    public void save(RecipeOutput output, net.minecraft.resources.ResourceLocation id) {}
                }
            """
        ).forEach { (name, value) -> put(api, name, value) }
        val file = put(root, "src/main/java/example/Recipes.java", """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.data.PackOutput;
            import net.minecraft.data.recipes.*;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.minecraft.resources.ResourceLocation;
            import java.util.concurrent.CompletableFuture;
            class Recipes extends RecipeProvider {
                Recipes(PackOutput output, CompletableFuture<HolderLookup.Provider> registry) { super(output, registry); }
                static void gather(net.neoforged.neoforge.data.event.GatherDataEvent event) {
                    CompletableFuture<HolderLookup.Provider> shared = event.getLookupProvider();
                }
                @Override protected void buildRecipes(RecipeOutput output) { trim(null, null, null, output, null); }
                private static void trim(Ingredient template, Ingredient base, Ingredient addition, RecipeOutput output, ResourceLocation id) {
                    SmithingTrimRecipeBuilder.smithingTrim(template, base, addition, RecipeCategory.TOOLS).save(output, id);
                }
            }
        """)
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val result = Neo2612ApiTypesPass(context(), { config }, { solver }).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val printed = file.readText()
        assertTrue(printed.contains("HolderLookup.Provider modporterItems"), printed)
        assertTrue(printed.contains("trim(this.registries, null, null, null, output, null)"), printed)
        assertTrue(printed.contains("LegacySmithingTrimRecipes.smithingTrim(modporterItems, template, base, addition, RecipeCategory.TOOLS)"), printed)
        assertTrue(printed.contains("ResourceKey.create(net.minecraft.core.registries.Registries.RECIPE, id)"), printed)
        assertTrue(printed.contains("LegacyDatagenRegistries.enrich(event.getLookupProvider())"), printed)
        val generated = root.resolve("src/main/java/com/modporter/generated/example/v2612/datagen/LegacySmithingTrimRecipes.java").readText()
        assertTrue(generated.contains("Map.entry(\"example:template\", List.of(\"example:mechanical\"))"), generated)
        assertTrue(generated.contains("Holder<TrimPattern> pattern = lookup.getOrThrow(key);"), generated)
        assertFalse(generated.contains("createStandAlone"), generated)
        assertTrue(com.github.javaparser.JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)).parse(printed).isSuccessful)
        verifyBoundPatternLookup(root, generated)
    }

    private fun verifyBoundPatternLookup(root: Path, generated: String) {
        val sources = root.resolve("strict-holder-runtime/sources").createDirectories()
        put(sources, "com/modporter/generated/example/v2612/datagen/LegacySmithingTrimRecipes.java", generated)
        mapOf(
            "net/minecraft/resources/Identifier.java" to """
                package net.minecraft.resources;
                public record Identifier(String value) {
                    public static Identifier parse(String value) { return new Identifier(value); }
                    @Override public String toString() { return value; }
                }
            """,
            "net/minecraft/resources/ResourceKey.java" to """
                package net.minecraft.resources;
                public record ResourceKey<T>(Identifier identifier) {
                    public static <T> ResourceKey<T> create(net.minecraft.core.Registry<T> registry, Identifier identifier) {
                        return new ResourceKey<>(identifier);
                    }
                }
            """,
            "net/minecraft/core/Registry.java" to "package net.minecraft.core; public final class Registry<T> {}",
            "net/minecraft/core/Holder.java" to """
                package net.minecraft.core;
                public final class Holder<T> {
                    private final net.minecraft.resources.ResourceKey<T> key;
                    public Holder(net.minecraft.resources.ResourceKey<T> key) { this.key = key; }
                    public java.util.Optional<net.minecraft.resources.ResourceKey<T>> unwrapKey() { return java.util.Optional.of(key); }
                }
            """,
            "net/minecraft/core/HolderSet.java" to """
                package net.minecraft.core;
                public final class HolderSet<T> {
                    private final java.util.List<Holder<T>> values;
                    public HolderSet(java.util.List<Holder<T>> values) { this.values = values; }
                    public Either<Object, java.util.List<Holder<T>>> unwrap() { return new Either<>(values); }
                    public static final class Either<L, R> {
                        private final R right;
                        public Either(R right) { this.right = right; }
                        public java.util.Optional<R> right() { return java.util.Optional.of(right); }
                    }
                }
            """,
            "net/minecraft/core/HolderLookup.java" to """
                package net.minecraft.core;
                public interface HolderLookup {
                    interface Provider { <T> RegistryLookup<T> lookupOrThrow(Registry<T> registry); }
                    interface RegistryLookup<T> { Holder<T> getOrThrow(net.minecraft.resources.ResourceKey<T> key); }
                }
            """,
            "net/minecraft/core/registries/Registries.java" to """
                package net.minecraft.core.registries;
                public final class Registries {
                    public static final net.minecraft.core.Registry<net.minecraft.world.item.equipment.trim.TrimPattern> TRIM_PATTERN =
                        new net.minecraft.core.Registry<>();
                }
            """,
            "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public final class Item {}",
            "net/minecraft/world/item/crafting/Ingredient.java" to """
                package net.minecraft.world.item.crafting;
                public final class Ingredient {
                    private final net.minecraft.core.HolderSet<net.minecraft.world.item.Item> values;
                    private Ingredient(net.minecraft.core.HolderSet<net.minecraft.world.item.Item> values) { this.values = values; }
                    public static Ingredient singleton(net.minecraft.resources.ResourceKey<net.minecraft.world.item.Item> key) {
                        return new Ingredient(new net.minecraft.core.HolderSet<>(java.util.List.of(new net.minecraft.core.Holder<>(key))));
                    }
                    public static Ingredient empty() { return new Ingredient(new net.minecraft.core.HolderSet<>(java.util.List.of())); }
                    public boolean isCustom() { return false; }
                    public net.minecraft.core.HolderSet<net.minecraft.world.item.Item> getValues() { return values; }
                }
            """,
            "net/minecraft/world/item/equipment/trim/TrimPattern.java" to
                "package net.minecraft.world.item.equipment.trim; public final class TrimPattern {}",
            "net/minecraft/data/recipes/RecipeCategory.java" to
                "package net.minecraft.data.recipes; public enum RecipeCategory { TOOLS }",
            "net/minecraft/data/recipes/SmithingTrimRecipeBuilder.java" to """
                package net.minecraft.data.recipes;
                public final class SmithingTrimRecipeBuilder {
                    public final net.minecraft.core.Holder<net.minecraft.world.item.equipment.trim.TrimPattern> pattern;
                    private SmithingTrimRecipeBuilder(net.minecraft.core.Holder<net.minecraft.world.item.equipment.trim.TrimPattern> pattern) {
                        this.pattern = pattern;
                    }
                    public static SmithingTrimRecipeBuilder smithingTrim(
                            net.minecraft.world.item.crafting.Ingredient template,
                            net.minecraft.world.item.crafting.Ingredient base,
                            net.minecraft.world.item.crafting.Ingredient addition,
                            net.minecraft.core.Holder<net.minecraft.world.item.equipment.trim.TrimPattern> pattern,
                            RecipeCategory category) {
                        return new SmithingTrimRecipeBuilder(pattern);
                    }
                }
            """,
            "probe/StrictHolderProbe.java" to """
                package probe;
                public final class StrictHolderProbe {
                    public static String run(boolean bound) {
                        net.minecraft.resources.ResourceKey<net.minecraft.world.item.Item> templateKey =
                            net.minecraft.resources.ResourceKey.create(
                                new net.minecraft.core.Registry<>(), net.minecraft.resources.Identifier.parse("example:template"));
                        net.minecraft.core.HolderLookup.Provider registries = new net.minecraft.core.HolderLookup.Provider() {
                            @Override public <T> net.minecraft.core.HolderLookup.RegistryLookup<T> lookupOrThrow(
                                    net.minecraft.core.Registry<T> registry) {
                                return key -> {
                                    if (!bound) throw new IllegalArgumentException("missing bound trim pattern " + key.identifier());
                                    return new net.minecraft.core.Holder<>(key);
                                };
                            }
                        };
                        net.minecraft.data.recipes.SmithingTrimRecipeBuilder result =
                            com.modporter.generated.example.v2612.datagen.LegacySmithingTrimRecipes.smithingTrim(
                                registries,
                                net.minecraft.world.item.crafting.Ingredient.singleton(templateKey),
                                net.minecraft.world.item.crafting.Ingredient.empty(),
                                net.minecraft.world.item.crafting.Ingredient.empty(),
                                net.minecraft.data.recipes.RecipeCategory.TOOLS);
                        return result.pattern.unwrapKey().orElseThrow().identifier().toString();
                    }
                }
            """
        ).forEach { (name, source) -> put(sources, name, source) }
        val classes = root.resolve("strict-holder-runtime/classes").createDirectories()
        val diagnostics = java.io.ByteArrayOutputStream()
        val files = java.nio.file.Files.walk(sources).use { stream ->
            stream.filter { it.extension == "java" }.map { it.toString() }.sorted().toList()
        }
        val args = listOf("--release", "17", "-proc:none", "-d", classes.toString()) + files
        assertEquals(0, assertNotNull(javax.tools.ToolProvider.getSystemJavaCompiler()).run(
            null, diagnostics, diagnostics, *args.toTypedArray()), diagnostics.toString())
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader ->
            val run = loader.loadClass("probe.StrictHolderProbe").getMethod("run", java.lang.Boolean.TYPE)
            assertEquals("example:mechanical", run.invoke(null, true))
            val failure = assertFailsWith<java.lang.reflect.InvocationTargetException> { run.invoke(null, false) }
            assertIs<IllegalArgumentException>(failure.targetException)
            assertContains(failure.targetException.message.orEmpty(), "missing bound trim pattern example:mechanical")
        }
    }
}
