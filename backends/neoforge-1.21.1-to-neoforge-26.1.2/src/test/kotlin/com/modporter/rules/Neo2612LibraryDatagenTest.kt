package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.core.pipeline.PassResult
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.DatagenContractEntry
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612Datagen
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** Library datagen contracts (round 5A lead decisions 1-4): Registrate-shaped recipe and loot provider re-exports. */
class Neo2612LibraryDatagenTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, path: String, value: String) = root.resolve(path).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    private fun run(source: Path, api: Path): PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    @Test fun `anonymous recipe outputs adapt both accept overloads even with an existing root method`() {
        val source = temp.resolve("anonymous").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val stubs = temp.resolve("api")
        api.forEach { (path, value) -> put(stubs, path, value) }
        val file = put(source, "src/main/java/example/Outputs.java", """
            package example;
            import net.minecraft.data.recipes.RecipeOutput;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.crafting.Recipe;
            import net.minecraft.advancements.AdvancementHolder;
            import net.neoforged.neoforge.common.conditions.ICondition;
            class Outputs {
                static RecipeOutput wrap(RecipeOutput output) {
                    return new RecipeOutput() {
                        // Keep the wrapper's chosen id, advancement and conditions.
                        @Override public void accept(final ResourceLocation id, Recipe<?> recipe, AdvancementHolder advancement) {
                            output.accept(id, recipe, advancement);
                        }
                        @Override public void accept(ResourceLocation id, Recipe<?> recipe, AdvancementHolder advancement, ICondition... conditions) {
                            output.accept(id, recipe, advancement, conditions);
                        }
                        public void includeRootAdvancement() { throw new IllegalStateException("owned"); }
                    };
                }
            }
        """)
        val result = run(source, stubs)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = file.readText()
        val printed = com.github.javaparser.StaticJavaParser.parse(text)
        val body = printed.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).single { it.anonymousClassBody.isPresent }.anonymousClassBody.orElseThrow()
        val accepts = body.filterIsInstance<com.github.javaparser.ast.body.MethodDeclaration>().filter { it.nameAsString == "accept" }
        assertEquals(2, accepts.size)
        for (method in accepts) {
            assertEquals("net.minecraft.resources.ResourceKey<net.minecraft.world.item.crafting.Recipe<?>>", method.getParameter(0).typeAsString)
            assertEquals("modporterKey", method.getParameter(0).nameAsString)
            assertTrue(method.body.orElseThrow().getStatement(0).toString().contains("id = modporterKey.identifier();"), text)
        }
        assertTrue(text.contains("final net.minecraft.resources.Identifier id = modporterKey.identifier();"), text)
        assertTrue(text.contains("output.accept(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.RECIPE, id), recipe, advancement, conditions);"), text)
        assertEquals(1, body.filterIsInstance<com.github.javaparser.ast.body.MethodDeclaration>().count { it.nameAsString == "includeRootAdvancement" })
        assertTrue(text.contains("IllegalStateException(\"owned\")"), text)
        assertTrue(text.contains("// Keep the wrapper's chosen id, advancement and conditions."), text)
    }

    private val api = mapOf(
        "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation {}",
        "net/minecraft/core/HolderGetter.java" to "package net.minecraft.core; public interface HolderGetter<T> {}",
        "net/minecraft/core/HolderLookup.java" to "package net.minecraft.core; public interface HolderLookup { interface Provider { <T> HolderGetter<T> lookupOrThrow(Object registry); } }",
        "net/minecraft/core/registries/Registries.java" to "package net.minecraft.core.registries; public class Registries { public static final Object ITEM = null; }",
        "net/minecraft/data/PackOutput.java" to "package net.minecraft.data; public class PackOutput {}",
        "net/minecraft/data/DataProvider.java" to "package net.minecraft.data; public interface DataProvider {}",
        "net/minecraft/data/CachedOutput.java" to "package net.minecraft.data; public interface CachedOutput {}",
        "net/minecraft/world/level/ItemLike.java" to "package net.minecraft.world.level; public interface ItemLike {}",
        "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item implements net.minecraft.world.level.ItemLike {}",
        "net/minecraft/world/item/Items.java" to "package net.minecraft.world.item; public class Items { public static final Item EGG = null; }",
        "net/minecraft/advancements/Criterion.java" to "package net.minecraft.advancements; public interface Criterion<T> {}",
        "net/minecraft/advancements/critereon/InventoryChangeTrigger.java" to "package net.minecraft.advancements.critereon; public class InventoryChangeTrigger { public static class TriggerInstance {} }",
        "net/minecraft/advancements/criterion/ItemPredicate.java" to "package net.minecraft.advancements.criterion; public class ItemPredicate { public static class Builder { public static Builder item() { return null; } public Builder of(net.minecraft.core.HolderGetter<net.minecraft.world.item.Item> items, net.minecraft.world.level.ItemLike item) { return this; } } }",
        "net/minecraft/advancements/criterion/InventoryChangeTrigger.java" to "package net.minecraft.advancements.criterion; public class InventoryChangeTrigger { public static class TriggerInstance { public static net.minecraft.advancements.Criterion<TriggerInstance> hasItems(ItemPredicate.Builder... items) { return null; } } }",
        "net/minecraft/world/item/crafting/Ingredient.java" to "package net.minecraft.world.item.crafting; public class Ingredient {}",
        "net/minecraft/world/item/crafting/Recipe.java" to "package net.minecraft.world.item.crafting; public interface Recipe<T> {}",
        "net/minecraft/advancements/AdvancementHolder.java" to "package net.minecraft.advancements; public class AdvancementHolder {}",
        "net/neoforged/neoforge/common/conditions/ICondition.java" to "package net.neoforged.neoforge.common.conditions; public interface ICondition {}",
        "net/minecraft/data/recipes/RecipeOutput.java" to """
            package net.minecraft.data.recipes;
            public interface RecipeOutput {
                void accept(net.minecraft.resources.ResourceLocation id, net.minecraft.world.item.crafting.Recipe<?> recipe,
                    net.minecraft.advancements.AdvancementHolder advancement, net.neoforged.neoforge.common.conditions.ICondition... conditions);
            }
        """,
        "net/minecraft/data/recipes/RecipeCategory.java" to "package net.minecraft.data.recipes; public enum RecipeCategory { MISC }",
        "net/minecraft/data/recipes/RecipeBuilder.java" to "package net.minecraft.data.recipes; public interface RecipeBuilder {}",
        "net/minecraft/data/recipes/RecipeProvider.java" to """
            package net.minecraft.data.recipes;
            import net.minecraft.world.level.ItemLike;
            public abstract class RecipeProvider implements net.minecraft.data.DataProvider {
                public RecipeProvider(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> registry) {}
                protected void buildRecipes(RecipeOutput output) {}
                protected void buildRecipes(RecipeOutput output, net.minecraft.core.HolderLookup.Provider registries) { buildRecipes(output); }
                protected java.util.concurrent.CompletableFuture<?> run(net.minecraft.data.CachedOutput cache, net.minecraft.core.HolderLookup.Provider registries) { return null; }
                public String getName() { return "Recipes"; }
                protected static void twoByTwoPacker(RecipeOutput output, RecipeCategory category, ItemLike result, ItemLike ingredient) {}
                protected static RecipeBuilder buttonBuilder(ItemLike result, net.minecraft.world.item.crafting.Ingredient base) { return null; }
                protected static void netheriteSmithing(RecipeOutput output, net.minecraft.world.item.Item base, RecipeCategory category, net.minecraft.world.item.Item result) {}
                protected static void trimSmithing(RecipeOutput output, net.minecraft.world.item.Item template, net.minecraft.resources.ResourceLocation id) {}
                protected static net.minecraft.advancements.Criterion<net.minecraft.advancements.critereon.InventoryChangeTrigger.TriggerInstance> has(ItemLike item) { return null; }
            }
        """,
        "javax/annotation/Generated.java" to "package javax.annotation; public @interface Generated { String[] value(); String date() default \"\"; }",
    )

    @Test fun `a recipe provider that is a DataProvider keeps its identity and its static re-exports take the data run's registries`() {
        val library = temp.resolve("library").createDirectories()
        put(library, "settings.gradle", "rootProject.name = 'shared'\n")
        val stubs = temp.resolve("api")
        api.forEach { (path, value) -> put(stubs, path, value) }
        put(library, "src/main/java/example/LibProvider.java", "package example; public interface LibProvider extends net.minecraft.data.DataProvider {}")
        val provider = put(library, "src/main/java/example/LibRecipes.java", """
            package example;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.data.PackOutput;
            import net.minecraft.data.recipes.*;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.minecraft.world.level.ItemLike;
            public class LibRecipes extends RecipeProvider implements LibProvider, RecipeOutput {
                public LibRecipes(PackOutput output, CompletableFuture<HolderLookup.Provider> registry) { super(output, registry); }
                @Override protected void buildRecipes(RecipeOutput consumer) { }
                @Override public void accept(net.minecraft.resources.ResourceLocation id, net.minecraft.world.item.crafting.Recipe<?> recipe,
                        net.minecraft.advancements.AdvancementHolder advancement, net.neoforged.neoforge.common.conditions.ICondition... conditions) { }
                @javax.annotation.Generated("tool")
                public static void twoByTwoPacker(RecipeOutput out, RecipeCategory category, ItemLike result, ItemLike ingredient) { RecipeProvider.twoByTwoPacker(out, category, result, ingredient); }
                public static net.minecraft.advancements.Criterion<net.minecraft.advancements.critereon.InventoryChangeTrigger.TriggerInstance> has(ItemLike item) { return RecipeProvider.has(item); }
                @javax.annotation.Generated("tool")
                public static RecipeBuilder buttonBuilder(ItemLike result, Ingredient base) { return RecipeProvider.buttonBuilder(result, base); }
                public static void netheriteSmithing(RecipeOutput out, Item base, RecipeCategory category, Item result) { RecipeProvider.netheriteSmithing(out, base, category, result); }
                /** Generated override to expose protected method trimSmithing. */
                public static void trimSmithing(RecipeOutput out, Item template, net.minecraft.resources.ResourceLocation id) { RecipeProvider.trimSmithing(out, template, id); }
            }
        """)
        val result = run(library, stubs)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = provider.readText()
        val helpers = "com.modporter.generated.shared.v2612.datagen.LegacyRecipeHelpers"
        assertTrue(text.contains("public class LibRecipes extends com.modporter.generated.shared.v2612.datagen.LegacyRecipeProvider implements LibProvider, RecipeOutput"), text)
        assertTrue(text.contains("public LibRecipes(PackOutput output, CompletableFuture<HolderLookup.Provider> registry) { super(output, registry); }"), text)
        assertTrue(text.contains("@Override protected void buildRecipes(RecipeOutput consumer) { }"), text)
        assertTrue(text.contains("public void includeRootAdvancement()"), text)
        assertTrue(text.contains("public void accept(net.minecraft.resources.ResourceKey<net.minecraft.world.item.crafting.Recipe<?>> modporterKey,"), text)
        assertTrue(text.contains("net.minecraft.resources.Identifier id = modporterKey.identifier();"), text)
        assertFalse(text.contains("modporterRunner"), text)
        assertTrue(text.contains("public static void twoByTwoPacker(net.minecraft.core.HolderLookup.Provider modporterRegistries, RecipeOutput out, RecipeCategory category, " +
            "ItemLike result, ItemLike ingredient) { new $helpers(modporterRegistries, out).twoByTwoPacker(category, result, ingredient); }"), text)
        assertTrue(text.contains("public static RecipeBuilder legacyButtonBuilder(net.minecraft.core.HolderLookup.Provider modporterRegistries, ItemLike result, Ingredient base) " +
            "{ return new $helpers(modporterRegistries, null).buttonBuilder(result, base); }"), text)
        assertTrue(text.contains("new $helpers(modporterRegistries, out).legacyNetheriteSmithing(base, category, result);"), text)
        assertFalse(text.contains("trimSmithing"), text)
        val manifest = library.resolve("src/main/resources/META-INF/modporter/datagen-contracts.json").readText()
        assertTrue(Regex(""""method"\s*:\s*"buttonBuilder"[\s\S]*?"kind"\s*:\s*"registriesParameter"[\s\S]*?"target"\s*:\s*"legacyButtonBuilder"""").containsMatchIn(manifest), manifest)
        assertTrue(Regex(""""method"\s*:\s*"twoByTwoPacker"[\s\S]*?"kind"\s*:\s*"registriesParameter"""").containsMatchIn(manifest), manifest)
        val withheld = library.resolve("src/main/resources/META-INF/modporter/withheld-members.json").readText()
        assertTrue(withheld.contains("\"method\": \"trimSmithing\""), withheld)
        val generated = library.resolve("src/main/java/com/modporter/generated/shared/v2612/datagen")
        assertTrue(generated.resolve("LegacyRecipeProvider.java").exists())
        assertTrue(generated.resolve("LegacyRecipeHelpers.java").readText().contains("public void legacyNetheriteSmithing(Item base, RecipeCategory category, Item result)"))
    }

    @Test fun `a named provider hierarchy keeps construction and binds a custom run to its original output`() {
        val source = temp.resolve("mod").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val stubs = temp.resolve("api")
        api.forEach { (path, value) -> put(stubs, path, value) }
        val recipes = put(source, "src/main/java/example/NamedRecipes.java", """
            package example;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.data.CachedOutput;
            import net.minecraft.data.PackOutput;
            import net.minecraft.data.recipes.RecipeOutput;
            import net.minecraft.data.recipes.RecipeProvider;
            abstract class NamedRecipes extends RecipeProvider {
                String lastName;
                NamedRecipes(PackOutput out, CompletableFuture<HolderLookup.Provider> future) { super(out, future); }
                @Override protected void buildRecipes(RecipeOutput out) { lastName = getName(); }
            }
            final class CustomRecipes extends NamedRecipes {
                private final RecipeOutput custom;
                CustomRecipes(PackOutput out, CompletableFuture<HolderLookup.Provider> future, RecipeOutput custom) {
                    super(out, future);
                    this.custom = custom;
                }
                @Override public String getName() { return "Custom recipes"; }
                @Override protected CompletableFuture<?> run(CachedOutput cache, HolderLookup.Provider registries) {
                    this.buildRecipes(custom, registries);
                    return CompletableFuture.completedFuture(null);
                }
                static NamedRecipes collect(PackOutput out, CompletableFuture<HolderLookup.Provider> future, RecipeOutput custom) {
                    return new CustomRecipes(out, future, custom);
                }
            }
            class MenuOwner {
                class Menu {}
            }
            class MenuUser {
                Object open(MenuOwner owner) { return owner.new Menu(); }
            }
        """.trimIndent())
        val result = run(source, stubs)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = recipes.readText()
        assertTrue(text.contains("class NamedRecipes extends com.modporter.generated.example.v2612.datagen.LegacyRecipeProvider"), text)
        assertTrue(text.contains("lastName = getName();") && text.contains("return new CustomRecipes(out, future, custom);"), text)
        assertTrue(text.contains("return \"Custom recipes\";") && text.contains("this.modporterBuildRecipesInRun(custom, registries);"), text)
        assertContains(text, "return owner.new Menu();")
        assertFalse(text.contains("modporterRunner"), text)
        val adapter = source.resolve("src/main/java/com/modporter/generated/example/v2612/datagen/LegacyRecipeProvider.java").readText()
        assertTrue(adapter.contains("public String getName()") && adapter.contains("this.run.bind(registries, recipeOutput);"), adapter)
        assertTrue(adapter.contains("this.buildRecipes(recipeOutput, registries);") && adapter.contains("this.run.unbind();"), adapter)
    }

    @Test fun `data map gathering, loot validation and no-loot-table checks keep their 1_21_1 values`() {
        val source = temp.resolve("mod").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val stubs = temp.resolve("api2")
        api.forEach { (path, value) -> put(stubs, path, value) }
        mapOf(
            "net/neoforged/neoforge/common/data/DataMapProvider.java" to """
                package net.neoforged.neoforge.common.data;
                public abstract class DataMapProvider implements net.minecraft.data.DataProvider {
                    protected DataMapProvider(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> lookup) {}
                    @Deprecated protected void gather() {}
                    protected void gather(net.minecraft.core.HolderLookup.Provider provider) { gather(); }
                }
            """,
            "net/minecraft/resources/ResourceKey.java" to "package net.minecraft.resources; public class ResourceKey<T> {}",
            "net/minecraft/world/level/storage/loot/LootTable.java" to "package net.minecraft.world.level.storage.loot; public class LootTable {}",
            "net/minecraft/world/level/storage/loot/BuiltInLootTables.java" to """
                package net.minecraft.world.level.storage.loot;
                public class BuiltInLootTables { public static final net.minecraft.resources.ResourceKey<LootTable> EMPTY = null; }
            """,
            "net/minecraft/world/level/block/state/BlockBehaviour.java" to """
                package net.minecraft.world.level.block.state;
                public abstract class BlockBehaviour {
                    public final net.minecraft.resources.ResourceKey<net.minecraft.world.level.storage.loot.LootTable> getLootTable() { return null; }
                }
            """,
            "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block extends net.minecraft.world.level.block.state.BlockBehaviour {}",
        ).forEach { (path, value) -> put(stubs, path, value) }
        val maps = put(source, "src/main/java/example/Maps.java", """
            package example;
            public class Maps extends net.neoforged.neoforge.common.data.DataMapProvider {
                Maps(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> lookup) { super(output, lookup); }
                @Override protected void gather() { System.out.println("maps"); }
            }
        """)
        val loot = put(source, "src/main/java/example/Loot.java", """
            package example;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.storage.loot.BuiltInLootTables;
            class Loot {
                static boolean drops(Block block) { return !block.getLootTable().equals(BuiltInLootTables.EMPTY); }
                static boolean none(Block block) { return block.getLootTable() == BuiltInLootTables.EMPTY; }
            }
        """)
        val result = run(source, stubs)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(maps.readText().contains("@Override protected void gather(net.minecraft.core.HolderLookup.Provider registries) { System.out.println(\"maps\"); }"), maps.readText())
        val text = loot.readText()
        assertTrue(text.contains("return !block.getLootTable().isEmpty();"), text)
        assertTrue(text.contains("return block.getLootTable().isEmpty();"), text)
    }

    private fun runWithTests(source: Path, api: Path, extra: Path? = null,
        linked: List<DatagenContractEntry> = emptyList()): PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); extra?.let { solver.add(JavaParserTypeSolver(it, config)) }
        solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config))
        solver.add(JavaParserTypeSolver(source.resolve("src/test/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val datagen = Neo2612Datagen().also { it.linkedContracts = linked }
        return Neo2612ApiTypesPass(context, { config }, { solver }, datagen = datagen).apply(source)
    }

    private fun libraryWithTestMod(name: String, call: String): Pair<Path, Path> {
        val library = temp.resolve(name).createDirectories()
        put(library, "settings.gradle", "rootProject.name = 'shared'\n")
        val stubs = temp.resolve("$name-api")
        api.forEach { (path, value) -> put(stubs, path, value) }
        put(library, "src/main/java/example/LibProvider.java", "package example; public interface LibProvider extends net.minecraft.data.DataProvider {}")
        put(library, "src/main/java/example/LibRecipes.java", """
            package example;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.data.PackOutput;
            import net.minecraft.data.recipes.*;
            import net.minecraft.world.level.ItemLike;
            public class LibRecipes extends RecipeProvider implements LibProvider {
                public LibRecipes(PackOutput output, CompletableFuture<HolderLookup.Provider> registry) { super(output, registry); }
                @Override protected void buildRecipes(RecipeOutput consumer) { }
                public HolderLookup.Provider getProvider() { return null; }
                public static void twoByTwoPacker(RecipeOutput out, RecipeCategory category, ItemLike result, ItemLike ingredient) { RecipeProvider.twoByTwoPacker(out, category, result, ingredient); }
                public static net.minecraft.advancements.Criterion<net.minecraft.advancements.critereon.InventoryChangeTrigger.TriggerInstance> has(ItemLike item) { return RecipeProvider.has(item); }
            }
        """)
        put(library, "src/main/java/example/Builder.java", """
            package example;
            public class Builder<T> {
                public <O> Builder<T> recipe(java.util.function.BiConsumer<T, LibRecipes> cons) { return this; }
            }
        """)
        put(library, "src/test/resources/META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\n[[mods]]\nmodId=\"testmod\"\n")
        put(library, "src/test/java/example/test/TestMod.java", """
            package example.test;
            import net.minecraft.data.recipes.RecipeCategory;
            import net.minecraft.world.level.ItemLike;
            public class TestMod {
                public static net.minecraft.resources.ResourceLocation id;
                static void register(example.Builder<String> builder, ItemLike a, ItemLike b) {
                    builder.recipe((ctx, prov) -> $call);
                }
            }
        """)
        return library to stubs
    }

    @Test fun `a library's own test mod calls a member that takes the data run's registries as a consumer`() {
        val (library, stubs) = libraryWithTestMod("lib-consumer", "prov.twoByTwoPacker(null, RecipeCategory.MISC, a, b)")
        val result = runWithTests(library, stubs)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = library.resolve("src/test/java/example/test/TestMod.java").readText()
        assertTrue(text.contains("builder.recipe((ctx, prov) -> prov.twoByTwoPacker(prov.getProvider(), null, RecipeCategory.MISC, a, b));"), text)
    }

    @Test fun `a consumer call of such a member without a provable target fails closed`() {
        val (library, stubs) = libraryWithTestMod("lib-unknown", "example.missing.Thing.of(ctx).twoByTwoPacker(null, RecipeCategory.MISC, a, b)")
        val result = runWithTests(library, stubs)
        assertTrue(result.errors.any { "may call a member that takes the data run's registries now" in it }, result.errors.joinToString())
    }

    @Test fun `a public has re-export supplies its same-project test consumer with the provider item lookup`() {
        val (library, stubs) = libraryWithTestMod("lib-has", "prov.has(net.minecraft.world.item.Items.EGG)")
        val result = runWithTests(library, stubs)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())

        val provider = library.resolve("src/main/java/example/LibRecipes.java")
        val providerText = provider.readText()
        assertTrue(providerText.contains("has(net.minecraft.core.HolderGetter<net.minecraft.world.item.Item> modporterItems, ItemLike item)"), providerText)
        assertTrue(providerText.contains("return net.minecraft.advancements.criterion.InventoryChangeTrigger.TriggerInstance.hasItems(" +
            "net.minecraft.advancements.criterion.ItemPredicate.Builder.item().of(modporterItems, item));"), providerText)

        val test = library.resolve("src/test/java/example/test/TestMod.java")
        val testText = test.readText()
        assertTrue(testText.contains("prov.has(prov.getProvider().lookupOrThrow(net.minecraft.core.registries.Registries.ITEM), " +
            "net.minecraft.world.item.Items.EGG)"), testText)
        val printed = com.github.javaparser.StaticJavaParser.parse(testText)
        val call = printed.findAll(com.github.javaparser.ast.expr.MethodCallExpr::class.java).single { it.nameAsString == "has" }
        assertEquals(2, call.arguments.size)
        assertEquals("prov.getProvider().lookupOrThrow(net.minecraft.core.registries.Registries.ITEM)", call.getArgument(0).toString())
        assertEquals("net.minecraft.world.item.Items.EGG", call.getArgument(1).toString())

        val (replay, replayStubs) = libraryWithTestMod("lib-has-replay", "prov.has(net.minecraft.world.item.Items.EGG)")
        val second = runWithTests(replay, replayStubs)
        assertTrue(second.errors.isEmpty(), second.errors.joinToString())
        assertEquals(providerText, replay.resolve(library.relativize(provider)).readText())
        assertEquals(testText, replay.resolve(library.relativize(test)).readText())
    }

    @Test fun `linked lookup-parameter contracts bind exact old signatures and refuse missing or conflicting context`() {
        val source = temp.resolve("linked-lookup").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val stubs = temp.resolve("linked-lookup-api")
        api.forEach { (path, value) -> put(stubs, path, value) }
        val external = temp.resolve("linked-lookup-library")
        put(external, "lib/ExternalRecipes.java", """
            package lib;
            public class ExternalRecipes extends net.minecraft.data.recipes.RecipeProvider {
                public ExternalRecipes(net.minecraft.data.PackOutput output,
                    java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> registries) { super(output, registries); }
                @Override protected void buildRecipes(net.minecraft.data.recipes.RecipeOutput output) {}
                public net.minecraft.core.HolderLookup.Provider getProvider() { return null; }
                public static net.minecraft.advancements.Criterion<net.minecraft.advancements.critereon.InventoryChangeTrigger.TriggerInstance>
                    has(net.minecraft.world.level.ItemLike item) { return null; }
            }
        """)
        put(source, "src/main/java/example/Builder.java", """
            package example;
            public class Builder<T> {
                public Builder<T> recipe(java.util.function.BiConsumer<T, lib.ExternalRecipes> consumer) { return this; }
            }
        """)
        put(source, "src/test/resources/META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\n[[mods]]\nmodId=\"testmod\"\n")
        val test = put(source, "src/test/java/example/TestMod.java", """
            package example;
            public class TestMod {
                public static net.minecraft.resources.ResourceLocation id;
                static void register(Builder<String> builder) {
                    builder.recipe((ctx, prov) -> prov.has(net.minecraft.world.item.Items.EGG));
                }
            }
        """)
        val contract = DatagenContractEntry("lib.ExternalRecipes", "has",
            listOf("net.minecraft.world.level.ItemLike"), "lookupParameter")
        val accepted = runWithTests(source, stubs, external, listOf(contract))
        assertTrue(accepted.errors.isEmpty(), accepted.errors.joinToString())
        val acceptedText = test.readText()
        assertTrue(acceptedText.contains("prov.has(prov.getProvider().lookupOrThrow(net.minecraft.core.registries.Registries.ITEM), " +
            "net.minecraft.world.item.Items.EGG)"), acceptedText)

        put(source, "src/test/java/example/TestMod.java", """
            package example;
            public class TestMod {
                public static net.minecraft.resources.ResourceLocation id;
                static void runtime() { lib.ExternalRecipes.has(net.minecraft.world.item.Items.EGG); }
            }
        """)
        val refused = runWithTests(source, stubs, external, listOf(contract))
        assertTrue(refused.errors.any { "needs a data run's item lookup across its library boundary" in it }, refused.errors.joinToString())

        val conflicting = runWithTests(source, stubs, external, listOf(contract, contract.copy(kind = "registriesParameter")))
        assertTrue(conflicting.errors.any { "Conflicting datagen contracts for lib.ExternalRecipes#has(net.minecraft.world.level.ItemLike)" in it },
            conflicting.errors.joinToString())
    }

    private val lootApi = mapOf(
        "net/minecraft/resources/ResourceKey.java" to "package net.minecraft.resources; public class ResourceKey<T> {}",
        "net/minecraft/world/level/storage/loot/LootTable.java" to "package net.minecraft.world.level.storage.loot; public class LootTable {}",
        "net/minecraft/world/level/storage/loot/BuiltInLootTables.java" to """
            package net.minecraft.world.level.storage.loot;
            public class BuiltInLootTables { public static final net.minecraft.resources.ResourceKey<LootTable> EMPTY = null; }
        """,
        "net/minecraft/world/level/block/state/BlockBehaviour.java" to """
            package net.minecraft.world.level.block.state;
            public abstract class BlockBehaviour {
                public final net.minecraft.resources.ResourceKey<net.minecraft.world.level.storage.loot.LootTable> getLootTable() { return null; }
            }
        """,
        "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block extends net.minecraft.world.level.block.state.BlockBehaviour {}",
    )

    @Test fun `a block entry typed through the builder's type variable in a data callback keeps its no-loot-table check`() {
        // Registrate BlockBuilder#loot: an unqualified generic setData call inside BlockBuilder<T extends Block, P>, whose
        // callback's context parameter is DataGenContext<Block, T> only through `this` (JLS 15.12.1, 15.8.3).
        val source = temp.resolve("lib").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val stubs = temp.resolve("api3")
        (api + lootApi).forEach { (path, value) -> put(stubs, path, value) }
        // A migrated API name elsewhere in the project, so the typed pass runs (Neo2612ApiTypesPass#needsSymbols).
        put(source, "src/main/java/example/Ids.java", "package example; public class Ids { public static net.minecraft.resources.ResourceLocation id; }")
        put(source, "src/main/java/example/Context.java", "package example; public final class Context<R, E extends R> { public E getEntry() { return null; } }")
        put(source, "src/main/java/example/ProviderType.java", "package example; public final class ProviderType<T> { public static final ProviderType<Tables> LOOT = null; }")
        put(source, "src/main/java/example/Tables.java", "package example; public class Tables { public void add(java.util.function.Consumer<Tables> action) {} }")
        put(source, "src/main/java/example/Builder.java", """
            package example;
            public interface Builder<R, T extends R, S extends Builder<R, T, S>> {
                default <D> S setData(ProviderType<? extends D> type, java.util.function.BiConsumer<Context<R, T>, D> cons) { return null; }
            }
        """)
        put(source, "src/main/java/example/AbstractBuilder.java",
            "package example; public abstract class AbstractBuilder<R, T extends R, S extends AbstractBuilder<R, T, S>> implements Builder<R, T, S> {}")
        val builder = put(source, "src/main/java/example/BlockBuilder.java", """
            package example;
            import java.util.function.BiConsumer;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.storage.loot.BuiltInLootTables;
            public class BlockBuilder<T extends Block, P> extends AbstractBuilder<Block, T, BlockBuilder<T, P>> {
                public BlockBuilder<T, P> loot(BiConsumer<Tables, T> cons) {
                    return setData(ProviderType.LOOT, (ctx, prov) -> prov.add(tb -> {
                        if (!ctx.getEntry().getLootTable().equals(BuiltInLootTables.EMPTY)) {
                            cons.accept(tb, ctx.getEntry());
                        }
                    }));
                }
            }
        """)
        val result = run(source, stubs)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = builder.readText()
        assertTrue(text.contains("if (!ctx.getEntry().getLootTable().isEmpty()) {"), text)
        assertFalse(text.contains("EMPTY"), text)
    }

    @Test fun `a no-loot-table check on a receiver without a proven type fails closed`() {
        val source = temp.resolve("lib2").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val stubs = temp.resolve("api4")
        (api + lootApi).forEach { (path, value) -> put(stubs, path, value) }
        put(source, "src/main/java/example/Ids.java", "package example; public class Ids { public static net.minecraft.resources.ResourceLocation id; }")
        put(source, "src/main/java/example/Loot.java", """
            package example;
            import net.minecraft.world.level.storage.loot.BuiltInLootTables;
            class Loot {
                static boolean drops(example.missing.Entry entry) { return !entry.block().getLootTable().equals(BuiltInLootTables.EMPTY); }
            }
        """)
        val result = run(source, stubs)
        assertTrue(result.errors.any { "is compared with BuiltInLootTables.EMPTY (absent in 26.1.2) but its receiver has no proven type" in it }, result.errors.joinToString())
    }

    @Test fun `instance methods in external RecipeProvider subclasses rewrite static helpers with this registries`() {
        val source = temp.resolve("ext-sub").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val stubs = temp.resolve("ext-api")
        api.forEach { (path, value) -> put(stubs, path, value) }
        put(stubs, "lib/ExtRecipeBase.java", """
            package lib;
            public abstract class ExtRecipeBase extends net.minecraft.data.recipes.RecipeProvider {
                protected net.minecraft.data.recipes.RecipeOutput output;
                public ExtRecipeBase(net.minecraft.data.PackOutput out, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> reg) { super(out, reg); }
                protected static void woodFromLogs(net.minecraft.data.recipes.RecipeOutput out, net.minecraft.world.level.ItemLike wood, net.minecraft.world.level.ItemLike log) {}
            }
        """)
        val mod = put(source, "src/main/java/example/ModRecipes.java", """
            package example;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.data.PackOutput;
            import net.minecraft.data.recipes.RecipeOutput;
            import net.minecraft.world.level.ItemLike;
            class ModRecipes extends lib.ExtRecipeBase {
                ModRecipes(PackOutput out, CompletableFuture<HolderLookup.Provider> reg) { super(out, reg); }
                @Override protected void buildRecipes(RecipeOutput out) {
                    net.minecraft.data.recipes.RecipeProvider.twoByTwoPacker(out, net.minecraft.data.recipes.RecipeCategory.BUILDING_BLOCKS, (ItemLike) null, (ItemLike) null);
                }
            }
        """)
        val result = run(source, stubs)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = mod.readText()
        assertTrue(text.contains("new com.modporter.generated.example.v2612.datagen.LegacyRecipeHelpers(this.registries, out).twoByTwoPacker("), text)
        assertTrue(text.contains("protected void buildRecipes("), text)
    }
}
