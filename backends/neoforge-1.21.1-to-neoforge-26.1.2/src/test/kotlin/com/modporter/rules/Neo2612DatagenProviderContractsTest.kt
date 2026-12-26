package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.core.pipeline.PassResult
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612DatagenProviderContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, path: String, value: String) = root.resolve(path).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    private fun run(source: Path, api: Path): PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    private val common = mapOf(
        "net/minecraft/resources/ResourceLocation.java" to """
            package net.minecraft.resources;
            public class ResourceLocation { public static ResourceLocation parse(String value) { return null; } }
        """,
        "net/minecraft/core/HolderLookup.java" to "package net.minecraft.core; public interface HolderLookup { interface Provider {} }",
        "net/minecraft/data/PackOutput.java" to "package net.minecraft.data; public class PackOutput {}",
        "net/minecraft/data/DataProvider.java" to "package net.minecraft.data; public interface DataProvider {}",
        "net/minecraft/data/DataGenerator.java" to "package net.minecraft.data; public class DataGenerator { public <T extends DataProvider> T addProvider(boolean enabled, T value) { return value; } }",
        "net/minecraft/world/level/ItemLike.java" to "package net.minecraft.world.level; public interface ItemLike {}",
        "net/minecraft/world/item/crafting/Ingredient.java" to "package net.minecraft.world.item.crafting; public class Ingredient {}",
        "net/minecraft/world/item/crafting/Recipe.java" to "package net.minecraft.world.item.crafting; public interface Recipe<T> {}",
        "net/minecraft/advancements/AdvancementHolder.java" to "package net.minecraft.advancements; public class AdvancementHolder {}",
        "net/minecraft/advancements/Criterion.java" to "package net.minecraft.advancements; public class Criterion<T> {}",
        "net/neoforged/neoforge/common/conditions/ICondition.java" to "package net.neoforged.neoforge.common.conditions; public interface ICondition {}",
        "net/neoforged/neoforge/common/extensions/IRecipeOutputExtension.java" to """
            package net.neoforged.neoforge.common.extensions;
            public interface IRecipeOutputExtension {
                void accept(net.minecraft.resources.ResourceLocation id, net.minecraft.world.item.crafting.Recipe<?> recipe,
                    net.minecraft.advancements.AdvancementHolder advancement, net.neoforged.neoforge.common.conditions.ICondition... conditions);
            }
        """,
        "net/minecraft/data/recipes/RecipeOutput.java" to """
            package net.minecraft.data.recipes;
            public interface RecipeOutput extends net.neoforged.neoforge.common.extensions.IRecipeOutputExtension {
                default void accept(net.minecraft.resources.ResourceLocation id, net.minecraft.world.item.crafting.Recipe<?> recipe,
                    net.minecraft.advancements.AdvancementHolder advancement) {}
            }
        """,
        "net/minecraft/data/recipes/RecipeCategory.java" to "package net.minecraft.data.recipes; public enum RecipeCategory { MISC }",
        "net/minecraft/data/recipes/RecipeBuilder.java" to """
            package net.minecraft.data.recipes;
            public interface RecipeBuilder {
                RecipeBuilder unlockedBy(String name, net.minecraft.advancements.Criterion<?> criterion);
                void save(RecipeOutput output, net.minecraft.resources.ResourceLocation id);
                default void save(RecipeOutput output) {}
                default void save(RecipeOutput output, String id) {}
            }
        """,
        "net/minecraft/data/recipes/SimpleCookingRecipeBuilder.java" to """
            package net.minecraft.data.recipes;
            public class SimpleCookingRecipeBuilder implements RecipeBuilder {
                public static SimpleCookingRecipeBuilder smelting(net.minecraft.world.item.crafting.Ingredient ingredient, RecipeCategory category,
                    net.minecraft.world.level.ItemLike result, float experience, int time) { return null; }
                public static SimpleCookingRecipeBuilder smoking(net.minecraft.world.item.crafting.Ingredient ingredient, RecipeCategory category,
                    net.minecraft.world.level.ItemLike result, float experience, int time) { return null; }
                public SimpleCookingRecipeBuilder group(String group) { return this; }
                @Override public void save(RecipeOutput output, net.minecraft.resources.ResourceLocation id) {}
            }
        """,
        "net/minecraft/data/recipes/RecipeProvider.java" to """
            package net.minecraft.data.recipes;
            public abstract class RecipeProvider implements net.minecraft.data.DataProvider {
                public RecipeProvider(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> registry) {}
                protected abstract void buildRecipes(RecipeOutput output);
            }
        """,
        "net/minecraft/tags/TagKey.java" to "package net.minecraft.tags; public class TagKey<T> {}",
        "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
        "net/minecraft/data/tags/TagsProvider.java" to """
            package net.minecraft.data.tags;
            public abstract class TagsProvider<T> implements net.minecraft.data.DataProvider {
                public static class TagAppender<T> {
                    public TagAppender<T> addOptional(net.minecraft.resources.ResourceLocation id) { return this; }
                    public TagAppender<T> addOptionalTag(net.minecraft.resources.ResourceLocation id) { return this; }
                    public TagAppender<T> addOptionalTag(net.minecraft.tags.TagKey<T> tag) { return this; }
                }
                protected TagAppender<T> tag(net.minecraft.tags.TagKey<T> tag) { return null; }
            }
        """
    )

    @Test fun `recipe ids become recipe keys and cooking factories keep their source book category`() {
        val source = temp.resolve("recipes").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("recipe-api")
        common.forEach { (path, value) -> put(api, path, value) }
        val builder = put(source, "src/main/java/example/OwnBuilder.java", """
            package example;
            import net.minecraft.data.recipes.RecipeOutput;
            import net.minecraft.resources.ResourceLocation;
            class OwnBuilder {
                void save(RecipeOutput consumer, ResourceLocation id) { consumer.accept(id, null, null); }
            }
        """)
        val provider = put(source, "src/main/java/example/Recipes.java", """
            package example;
            import net.minecraft.data.PackOutput;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.data.recipes.*;
            import net.minecraft.resources.ResourceLocation;
            import java.util.concurrent.CompletableFuture;
            class Recipes extends RecipeProvider {
                public Recipes(PackOutput output, CompletableFuture<HolderLookup.Provider> registry) { super(output, registry); }
                @Override protected void buildRecipes(RecipeOutput consumer) {
                    SimpleCookingRecipeBuilder.smelting(null, RecipeCategory.MISC, null, 0.5F, 200).group("g").save(consumer, ResourceLocation.parse("example:a"));
                    SimpleCookingRecipeBuilder.smoking(null, RecipeCategory.MISC, null, 0.5F, 100).save(consumer);
                    new OwnBuilder().save(consumer, ResourceLocation.parse("example:b"));
                }
            }
        """)
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val recipes = provider.readText()
        assertTrue(recipes.contains("com.modporter.generated.example.v2612.datagen.LegacyCookingRecipes.smelting(this.registries, null, RecipeCategory.MISC, null, 0.5F, 200)"), recipes)
        assertTrue(recipes.contains("SimpleCookingRecipeBuilder.smoking(null, RecipeCategory.MISC, null, 0.5F, 100).save(consumer)"), recipes)
        assertTrue(recipes.contains(".save(consumer, net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.RECIPE, Identifier.parse(\"example:a\")))"), recipes)
        // A source builder's own save(...) keeps its source signature; only the platform output call moves.
        assertTrue(recipes.contains("new OwnBuilder().save(consumer, Identifier.parse(\"example:b\"))"), recipes)
        assertTrue(builder.readText().contains("consumer.accept(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.RECIPE, id), null, null)"), builder.readText())
        val helper = source.resolve("src/main/java/com/modporter/generated/example/v2612/datagen/LegacyCookingRecipes.java").readText()
        assertTrue(helper.contains("LegacyDatagenDefaults.components(registries, item)"), helper)
        val defaults = source.resolve("src/main/java/com/modporter/generated/example/v2612/datagen/LegacyDatagenDefaults.java").readText()
        assertTrue(defaults.contains("DATA_COMPONENT_INITIALIZERS.build(defaultsContext)"), defaults)
        assertFalse(defaults.contains("pending.apply()"), defaults)
        assertTrue(helper.contains("SimpleCookingRecipeBuilder.blasting(ingredient, category, blastingCategory(result), result, experience, cookingTime)"), helper)
    }

    @Test fun `optional tag entries keep their raw entry through the target appender extension`() {
        val source = temp.resolve("tags").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("tag-api")
        common.forEach { (path, value) -> put(api, path, value) }
        val tags = put(source, "src/main/java/example/Tags.java", """
            package example;
            import net.minecraft.data.tags.TagsProvider;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.item.Item;
            abstract class Tags extends TagsProvider<Item> {
                void addTags(TagKey<Item> key, TagKey<Item> other) {
                    tag(key).addOptional(ResourceLocation.parse("a:b")).addOptionalTag(ResourceLocation.parse("c:d")).addOptionalTag(other);
                }
            }
        """)
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = tags.readText()
        assertTrue(text.contains("tag(key).add(net.minecraft.tags.TagEntry.optionalElement(Identifier.parse(\"a:b\")))" +
            ".add(net.minecraft.tags.TagEntry.optionalTag(Identifier.parse(\"c:d\"))).addOptionalTag(other)"), text)
    }

    private fun stackProject(name: String, runtime: Boolean = false): Pair<Path, Path> {
        val source = temp.resolve(name).createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("$name-api")
        common.forEach { (path, value) -> put(api, path, value) }
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public class ItemStack {
                public ItemStack(net.minecraft.world.level.ItemLike item) {}
                public ItemStack(net.minecraft.world.level.ItemLike item, int count) {}
            }
        """)
        put(api, "external/Callback.java", "package external; public interface Callback { void run(); }")
        put(source, "src/main/java/example/Recipes.java", """
            package example;
            import net.minecraft.data.recipes.*;
            class Recipes extends RecipeProvider {
                Recipes(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> registries) { super(output, registries); }
                protected void buildRecipes(RecipeOutput output) { Builder.make(null).add(null).save(output); }
            }
        """)
        put(source, "src/main/java/example/Builder.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.ItemLike;
            import net.minecraft.data.recipes.RecipeOutput;
            import net.minecraft.resources.ResourceLocation;
            class Builder {
                private ItemStack result;
                private Builder(ItemLike item) { this(item, 2); }
                private Builder(ItemLike item, int count) { result = new ItemStack(item, count); }
                static Builder make(ItemLike item) { return new Builder(item); }
                static Builder make(ItemLike item, int count) { return new Builder(item, count); }
                Builder add(ItemLike item) { result = new ItemStack(item); return this; }
                void save(RecipeOutput output) { output.accept(ResourceLocation.parse("example:r"), null, null); }
            }
        """)
        if (runtime) put(source, "src/main/java/example/Runtime.java", """
            package example;
            public class Runtime implements external.Callback { @Override public void run() { Builder.make(null); } }
        """)
        return source to api
    }

    @Test fun `data-only custom builders thread registry context through constructors delegation factories and added outputs`() {
        val (source, api) = stackProject("data-stacks")
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val builder = source.resolve("src/main/java/example/Builder.java").readText()
        assertTrue(builder.contains("Builder(net.minecraft.core.HolderLookup.Provider modporterRegistries, ItemLike item)"), builder)
        assertTrue(builder.contains("this(modporterRegistries, item, 2)"), builder)
        assertTrue(builder.contains("LegacyDatagenDefaults.stack(modporterRegistries, item, count)"), builder)
        assertTrue(builder.contains("make(net.minecraft.core.HolderLookup.Provider modporterItems,"), builder)
        assertTrue(builder.contains("new Builder(modporterItems, item)"), builder)
        assertTrue(builder.contains("make(net.minecraft.core.HolderLookup.Provider modporterItems, ItemLike item, int count)"), builder)
        assertTrue(builder.contains("add(net.minecraft.core.HolderLookup.Provider modporterItems,"), builder)
        assertTrue(builder.contains("LegacyDatagenDefaults.stack(modporterItems, item, 1)"), builder)
        val recipes = source.resolve("src/main/java/example/Recipes.java").readText()
        assertTrue(recipes.contains("Builder.make(this.registries, null).add(this.registries, null)"), recipes)
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/datagen/LegacyDatagenDefaults.java").isRegularFile())
    }

    @Test fun `recipe ingredient migration keeps the datagen context of its original stack argument`() {
        val (source, api) = stackProject("ingredient-stack-context")
        put(api, "net/minecraft/world/item/crafting/Ingredient.java", """
            package net.minecraft.world.item.crafting;
            public class Ingredient {
                public static Ingredient of(net.minecraft.world.item.ItemStack... stacks) { return null; }
            }
        """)
        put(api, "net/neoforged/neoforge/data/event/GatherDataEvent.java", """
            package net.neoforged.neoforge.data.event;
            public class GatherDataEvent {
                public java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> getLookupProvider() { return null; }
                public static class Client extends GatherDataEvent {}
            }
        """)
        val gather = put(source, "src/main/java/example/Gather.java", """
            package example;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.HolderLookup;
            import net.neoforged.neoforge.data.event.GatherDataEvent.Client;
            class Gather {
                static void setup(Client event) {
                    CompletableFuture<HolderLookup.Provider> lookup = event.getLookupProvider();
                }
            }
        """)
        val provider = put(source, "src/main/java/example/Recipes.java", """
            package example;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.data.PackOutput;
            import net.minecraft.data.recipes.*;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.minecraft.world.level.ItemLike;
            class Recipes extends RecipeProvider {
                Recipes(PackOutput output, CompletableFuture<HolderLookup.Provider> registries) { super(output, registries); }
                protected Ingredient repair(ItemLike item) { return Ingredient.of(new ItemStack(item, 1)); }
                protected void buildRecipes(RecipeOutput output) { this.repair(null); }
            }
        """)
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val migrated = provider.readText()
        assertContains(migrated, "LegacyRecipeCompat.ingredientOfStacks(")
        assertContains(migrated, "LegacyDatagenDefaults.stack(this.registries, item, 1)")
        assertFalse(migrated.contains("new ItemStack(item, 1)"), migrated)
        assertContains(gather.readText(), "LegacyDatagenDefaults.registerFallback(lookup);")
    }

    @Test fun `a data builder also reached by an external runtime callback refuses before every source write`() {
        val (source, api) = stackProject("mixed-stacks", runtime = true)
        val files = listOf("Builder", "Recipes", "Runtime").associate { name -> source.resolve("src/main/java/example/$name.java").let { it to it.readText() } }
        val result = run(source, api)
        assertTrue(result.errors.any { "data run" in it || "overrides library" in it }, result.errors.joinToString())
        files.forEach { (file, text) -> assertEquals(text, file.readText()) }
    }

    @Test fun `data-run fluid allocations use isolated prototypes and preserve explicit component patches`() {
        val (source, api) = stackProject("fluid-data-stacks")
        put(api,"net/minecraft/world/level/material/Fluid.java","package net.minecraft.world.level.material; public class Fluid {}")
        put(api,"net/minecraft/core/component/DataComponentPatch.java","package net.minecraft.core.component; public class DataComponentPatch {}")
        put(api,"net/neoforged/neoforge/fluids/FluidStack.java","""
            package net.neoforged.neoforge.fluids;
            public class FluidStack {
                public FluidStack(net.minecraft.world.level.material.Fluid fluid,int amount) {}
                public FluidStack(net.minecraft.world.level.material.Fluid fluid,int amount,net.minecraft.core.component.DataComponentPatch patch) {}
            }
        """)
        val file=put(source,"src/main/java/example/Recipes.java","""
            package example;
            import net.minecraft.data.recipes.*;
            import net.minecraft.world.level.material.Fluid;
            import net.minecraft.core.component.DataComponentPatch;
            import net.neoforged.neoforge.fluids.FluidStack;
            class Recipes extends RecipeProvider {
                Recipes(net.minecraft.data.PackOutput output,java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> lookup){super(output,lookup);}
                protected void buildRecipes(RecipeOutput output) {}
                void fluids(Fluid fluid,DataComponentPatch patch) { FluidStack first=new FluidStack(fluid,250);FluidStack second=new FluidStack(fluid,400,patch); }
            }
        """)
        val result=run(source,api);assertTrue(result.errors.isEmpty(),result.errors.joinToString())
        val text=file.readText()
        assertTrue(text.contains("LegacyDatagenDefaults.fluid(this.registries, fluid, 250)"),text)
        assertTrue(text.contains("LegacyDatagenDefaults.fluid(this.registries, fluid, 400, patch)"),text)
    }

    @Test fun `unwrapped item holders keep the tag branch lazy and leave the direct branch intact`() {
        val api = temp.resolve("holder-api")
        common.forEach { (path, value) -> put(api, path, value) }
        put(api, "net/minecraft/world/item/crafting/Ingredient.java", """
            package net.minecraft.world.item.crafting;
            public class Ingredient { public static Ingredient of(net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag) { return null; } }
        """)
        put(api, "net/minecraft/core/HolderSet.java", """
            package net.minecraft.core;
            import net.minecraft.tags.TagKey;
            import java.util.List;
            public interface HolderSet<T> { com.mojang.datafixers.util.Either<TagKey<T>,List<T>> unwrap(); }
        """)
        put(api, "com/mojang/datafixers/util/Either.java", """
            package com.mojang.datafixers.util;
            import java.util.function.Function;
            public class Either<L,R> { public <U> U map(Function<L,U> left, Function<R,U> right) { return null; } }
        """)
        val source = temp.resolve("holder-branch").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val file = put(source, "src/main/java/example/TagUse.java", """
            package example;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.minecraft.core.HolderSet;
            class TagUse {
                static final net.minecraft.tags.TagKey<Item> KEY = new net.minecraft.tags.TagKey<>();
                static final Ingredient[] slots = new Ingredient[] { Ingredient.of(KEY) };
                Ingredient resolve(HolderSet<Item> input, Ingredient modporterTag0) {
                    return input.unwrap().map(Ingredient::of, values -> modporterTag0);
                }
            }
        """)
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertContains(file.readText(), "modporterTag1 -> net.minecraft.world.item.crafting.Ingredient.of(new com.modporter.generated.example.v2612.datagen.LegacyIngredientTag(modporterTag1))")
        assertContains(file.readText(), "values -> modporterTag0")
        assertContains(file.readText(), "Ingredient.of(new com.modporter.generated.example.v2612.datagen.LegacyIngredientTag(KEY))")
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/datagen/LegacyIngredientTag.java").isRegularFile())
    }

    @Test fun `private ingredient factories used only by static fields retain lazy tag membership`() {
        val api = temp.resolve("tag-api")
        common.forEach { (path, value) -> put(api, path, value) }
        put(api, "net/minecraft/world/item/crafting/Ingredient.java", """
            package net.minecraft.world.item.crafting;
            public class Ingredient { public static Ingredient of(net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag) { return null; } }
        """)
        val source = temp.resolve("lazy-tag").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val file = put(source, "src/main/java/example/Tags.java", """
            package example;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.crafting.Ingredient;
            class Tags {
                static final TagKey<Item> BLOCKS = new TagKey<>();
                static Ingredient FIRST = make(BLOCKS);
                static final Ingredient SECOND = make(BLOCKS);
                private static Ingredient make(TagKey<Item> key) { return Ingredient.of(key); }
            }
        """)
        val original = file.readText()
        file.writeText(original.replace("static Ingredient FIRST", "Ingredient FIRST"))
        val refused = run(source, api)
        assertTrue(refused.errors.any { "outside the data run" in it }, refused.errors.joinToString())
        file.writeText(original)
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue("Ingredient.of(new com.modporter.generated.example.v2612.datagen.LegacyIngredientTag(key))" in output, output)
        assertTrue("getOrThrow" !in output && "make(BLOCKS)" in output, output)
        val holder = source.resolve("src/main/java/com/modporter/generated/example/v2612/datagen/LegacyIngredientTag.java").readText()
        assertTrue("Either.left(key)" in holder && "snapshot = List.copyOf(values)" in holder, holder)
        assertTrue(result.notes.any { "empty-tag barrier" in it.text }, result.notes.joinToString())
    }

    @Test fun `cooking defaults thread full registry context through static helpers while ingredient tags use its item lookup`() {
        val source = temp.resolve("cooking-context").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("cooking-context-api")
        common.forEach { (path, value) -> put(api, path, value) }
        put(api, "net/minecraft/world/item/crafting/Ingredient.java", """
            package net.minecraft.world.item.crafting;
            public class Ingredient { public static Ingredient of(net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag) { return null; } }
        """)
        val file = put(source, "src/main/java/example/Recipes.java", """
            package example;
            import net.minecraft.data.recipes.*;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.minecraft.world.level.ItemLike;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.item.Item;
            class Recipes extends RecipeProvider {
                Recipes(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> lookup) { super(output, lookup); }
                protected void buildRecipes(RecipeOutput output) {
                    bridge(null, null).save(output);
                    java.util.function.Function<ItemLike, SimpleCookingRecipeBuilder> factory = Recipes::single;
                    factory.apply(null).save(output);
                }
                private static SimpleCookingRecipeBuilder bridge(TagKey<Item> tag, ItemLike result) { return smelt(tag, result); }
                private static SimpleCookingRecipeBuilder smelt(TagKey<Item> tag, ItemLike result) {
                    return SimpleCookingRecipeBuilder.smelting(Ingredient.of(tag), RecipeCategory.MISC, result, 0.1F, 200);
                }
                private static SimpleCookingRecipeBuilder single(ItemLike result) {
                    return SimpleCookingRecipeBuilder.smelting(null, RecipeCategory.MISC, result, 0.1F, 200);
                }
            }
        """)
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = file.readText()
        assertTrue(text.contains("bridge(this.registries, null, null)"), text)
        assertTrue(text.contains("bridge(net.minecraft.core.HolderLookup.Provider modporterItems,"), text)
        assertTrue(text.contains("smelt(net.minecraft.core.HolderLookup.Provider modporterItems,"), text)
        assertTrue(text.contains("return smelt(modporterItems, tag, result)"), text)
        assertTrue(text.contains("LegacyCookingRecipes.smelting(modporterItems,"), text)
        assertTrue(text.contains("modporterItems.lookupOrThrow(net.minecraft.core.registries.Registries.ITEM).getOrThrow(tag)"), text)
        assertTrue(text.contains("Recipes.single(this.registries, modporterArg0)"), text)
    }

    @Test fun `block state providers move to generated target shims and generated-resource tracking keeps its receiver`() {
        val source = temp.resolve("states").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("state-api")
        common.forEach { (path, value) -> put(api, path, value) }
        mapOf(
            "net/minecraft/server/packs/PackType.java" to "package net.minecraft.server.packs; public enum PackType { CLIENT_RESOURCES, SERVER_DATA }",
            "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block {}",
            "net/neoforged/neoforge/common/data/ExistingFileHelper.java" to """
                package net.neoforged.neoforge.common.data;
                public class ExistingFileHelper {
                    public void trackGenerated(net.minecraft.resources.ResourceLocation loc, net.minecraft.server.packs.PackType type, String suffix, String prefix) {}
                }
            """,
            "net/neoforged/neoforge/client/model/generators/ModelFile.java" to """
                package net.neoforged.neoforge.client.model.generators;
                public abstract class ModelFile {
                    public static class ExistingModelFile extends ModelFile {
                        public ExistingModelFile(net.minecraft.resources.ResourceLocation location, net.neoforged.neoforge.common.data.ExistingFileHelper helper) {}
                    }
                }
            """,
            "net/neoforged/neoforge/client/model/generators/BlockModelBuilder.java" to """
                package net.neoforged.neoforge.client.model.generators;
                public class BlockModelBuilder extends ModelFile { public BlockModelBuilder renderType(String type) { return this; } }
            """,
            "net/neoforged/neoforge/client/model/generators/BlockModelProvider.java" to """
                package net.neoforged.neoforge.client.model.generators;
                public abstract class BlockModelProvider {
                    public final net.neoforged.neoforge.common.data.ExistingFileHelper existingFileHelper = null;
                    public BlockModelBuilder cubeAll(String name, net.minecraft.resources.ResourceLocation texture) { return null; }
                }
            """,
            "net/neoforged/neoforge/client/model/generators/ConfiguredModel.java" to """
                package net.neoforged.neoforge.client.model.generators;
                public final class ConfiguredModel {
                    public ConfiguredModel(ModelFile model) {}
                    public static Builder<?> builder() { return null; }
                    public static class Builder<T> { public Builder<T> modelFile(ModelFile model) { return this; } public ConfiguredModel[] build() { return null; } }
                }
            """,
            "net/neoforged/neoforge/client/model/generators/BlockStateProvider.java" to """
                package net.neoforged.neoforge.client.model.generators;
                public abstract class BlockStateProvider implements net.minecraft.data.DataProvider {
                    public BlockStateProvider(net.minecraft.data.PackOutput output, String modid, net.neoforged.neoforge.common.data.ExistingFileHelper helper) {}
                    protected abstract void registerStatesAndModels();
                    public BlockModelProvider models() { return null; }
                    public net.minecraft.resources.ResourceLocation modLoc(String name) { return null; }
                    public void simpleBlock(net.minecraft.world.level.block.Block block, ConfiguredModel... models) {}
                }
            """
        ).forEach { (path, value) -> put(api, path, value) }
        val states = put(source, "src/main/java/example/States.java", """
            package example;
            import net.minecraft.data.PackOutput;
            import net.minecraft.server.packs.PackType;
            import net.minecraft.world.level.block.Block;
            import net.neoforged.neoforge.client.model.generators.BlockStateProvider;
            import net.neoforged.neoforge.client.model.generators.ConfiguredModel;
            import net.neoforged.neoforge.client.model.generators.ModelFile.ExistingModelFile;
            import net.neoforged.neoforge.common.data.ExistingFileHelper;
            class States extends BlockStateProvider {
                private final ExistingFileHelper helper;
                private final Block block = null;
                States(PackOutput output, ExistingFileHelper helper) { super(output, "example", helper); this.helper = helper; }
                @Override protected void registerStatesAndModels() {
                    ExistingModelFile idol = new ExistingModelFile(modLoc("block/idol"), models().existingFileHelper);
                    ConfiguredModel.Builder<?> builder = ConfiguredModel.builder().modelFile(models().cubeAll("a", modLoc("block/a")).renderType("cutout"));
                    simpleBlock(block, new ConfiguredModel(idol));
                    helper.trackGenerated(modLoc("block/x"), PackType.CLIENT_RESOURCES, ".png", "textures");
                }
            }
        """)
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = states.readText()
        assertTrue(text.contains("extends LegacyBlockStateProvider"), text)
        assertTrue(text.contains("import com.modporter.generated.example.v2612.datagen.ConfiguredModel;"), text)
        assertTrue(text.contains("import com.modporter.generated.example.v2612.datagen.ModelFile.ExistingModelFile;"), text)
        assertTrue(text.contains("private final ResourceManager helper;"), text)
        assertTrue(text.contains("com.modporter.generated.example.v2612.datagen.LegacyGeneratedResources.trackGenerated(helper, modLoc(\"block/x\"), PackType.CLIENT_RESOURCES, \".png\", \"textures\")"), text)
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/datagen")
        for (name in listOf("LegacyBlockStateProvider", "BlockModelProvider", "BlockModelBuilder", "ConfiguredModel", "VariantBlockStateBuilder",
                "MultiPartBlockStateBuilder", "ModelFile", "LegacyItemModelProvider", "LegacyGeneratedResources")) {
            assertTrue(generated.resolve("$name.java").exists(), "missing generated $name")
        }
        val builderText = generated.resolve("BlockModelBuilder.java").readText()
        assertTrue(builderText.contains("\"force_translucent\""), builderText)
        assertTrue(builderText.contains("image.computeTransparency()"), builderText)
        // 11-18 face light rule (shared with the client family): equal levels 0..15 become light_emission, unequal levels fail.
        val elementText = generated.resolve("ElementBuilder.java").readText()
        assertTrue(elementText.contains("only equal block and sky light has a 26.1.2 light_emission"), elementText)
        assertTrue(elementText.contains("data.addProperty(\"light_emission\", blockLight);"), elementText)
        assertFalse(elementText.contains("blockLight != 15"), elementText)
        // No generator calls emissivity here: no face light note.
        assertTrue(result.notes.none { it.section == "Model face light" }, result.notes.joinToString { it.section })
        // 1.21.1 VariantBlockStateBuilder#getModels holds BlockStateProvider.ConfiguredModelList values (Registrate's BlockBuilder reads toJSON).
        assertTrue(generated.resolve("VariantBlockStateBuilder.java").readText()
            .contains("public Map<PartialBlockstate, LegacyBlockStateProvider.ConfiguredModelList> getModels()"))
        val providerText = generated.resolve("LegacyBlockStateProvider.java").readText()
        assertTrue(providerText.contains("public static class ConfiguredModelList") && providerText.contains("public com.google.gson.JsonElement toJSON()"), providerText)
    }

    @Test fun `recipe factories in provider callbacks fail closed instead of capturing an unrelated lookup`() {
        val source = temp.resolve("callback").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("callback-api")
        common.forEach { (path, value) -> put(api, path, value) }
        put(api, "net/minecraft/data/recipes/ShapelessRecipeBuilder.java", """
            package net.minecraft.data.recipes;
            public class ShapelessRecipeBuilder implements RecipeBuilder {
                public static ShapelessRecipeBuilder shapeless(RecipeCategory category, net.minecraft.world.level.ItemLike result) { return null; }
                public static ShapelessRecipeBuilder shapeless(RecipeCategory category, net.minecraft.world.level.ItemLike result, int count) { return null; }
                @Override public void save(RecipeOutput output, net.minecraft.resources.ResourceLocation id) {}
            }
        """)
        put(api, "lib/Context.java", "package lib; public interface Context<T> { T get(); }")
        put(api, "lib/Provider.java", """
            package lib;
            public abstract class Provider extends net.minecraft.data.recipes.RecipeProvider implements net.minecraft.data.recipes.RecipeOutput {
                public Provider(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> registry) { super(output, registry); }
            }
        """)
        put(api, "lib/Entry.java", """
            package lib;
            public class Entry<T extends net.minecraft.world.level.ItemLike> {
                public Entry<T> recipe(java.util.function.BiConsumer<Context<T>, Provider> callback) { return this; }
            }
        """)
        val blocks = put(source, "src/main/java/example/Blocks.java", """
            package example;
            import net.minecraft.data.recipes.RecipeCategory;
            import net.minecraft.data.recipes.ShapelessRecipeBuilder;
            class Blocks {
                static <T extends net.minecraft.world.level.ItemLike> lib.Entry<T> register(lib.Entry<T> entry) {
                    return entry.recipe((lib.Context<T> ctx, lib.Provider prov) -> ShapelessRecipeBuilder.shapeless(RecipeCategory.MISC, ctx.get())
                        .save(prov, net.minecraft.resources.ResourceLocation.parse("example:a")));
                }
            }
        """)
        val before = blocks.readText()
        val result = run(source, api)
        assertTrue(result.errors.any { "provider callback" in it && "publishes no item lookup" in it }, result.errors.joinToString())
        assertEquals(before, blocks.readText())

        // A provider that publishes only its registries supplies the same item lookup RecipeProvider#items holds.
        put(api, "net/minecraft/core/registries/Registries.java", "package net.minecraft.core.registries; public class Registries { public static final Object ITEM = null; }")
        put(api, "lib/Provider.java", """
            package lib;
            public abstract class Provider extends net.minecraft.data.recipes.RecipeProvider implements net.minecraft.data.recipes.RecipeOutput {
                public Provider(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> registry) { super(output, registry); }
                public net.minecraft.core.HolderLookup.Provider getProvider() { return null; }
            }
        """)
        val registries = run(source, api)
        assertTrue(registries.errors.isEmpty(), registries.errors.joinToString())
        assertTrue(blocks.readText().contains("ShapelessRecipeBuilder.shapeless(prov.getProvider().lookupOrThrow(net.minecraft.core.registries.Registries.ITEM), RecipeCategory.MISC, ctx.get())"), blocks.readText())
        // A provider that publishes exactly one item lookup supplies the callback's lookup, also in field initializers.
        put(api, "lib/Provider.java", """
            package lib;
            public abstract class Provider extends net.minecraft.data.recipes.RecipeProvider implements net.minecraft.data.recipes.RecipeOutput {
                public Provider(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> registry) { super(output, registry); }
                public net.minecraft.core.HolderLookup<net.minecraft.world.item.Item> itemLookup() { return null; }
            }
        """)
        put(api, "net/minecraft/core/HolderGetter.java", "package net.minecraft.core; public interface HolderGetter<T> {}")
        put(api, "net/minecraft/core/HolderLookup.java", "package net.minecraft.core; public interface HolderLookup<T> extends HolderGetter<T> { interface Provider {} }")
        put(source, "src/main/java/example/Blocks.java", """
            package example;
            import net.minecraft.data.recipes.RecipeCategory;
            import net.minecraft.data.recipes.ShapelessRecipeBuilder;
            class Blocks {
                static final lib.Entry<net.minecraft.world.level.ItemLike> STONE = new lib.Entry<net.minecraft.world.level.ItemLike>()
                    .recipe((ctx, prov) -> ShapelessRecipeBuilder.shapeless(RecipeCategory.MISC, ctx.get())
                        .save(prov, net.minecraft.resources.ResourceLocation.parse("example:a")));
            }
        """)
        val accepted = run(source, api)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.joinToString())
        assertTrue(blocks.readText().contains("ShapelessRecipeBuilder.shapeless(prov.itemLookup(), RecipeCategory.MISC, ctx.get())"), blocks.readText())
    }

    /** A Registrate-shaped builder library: generic chains whose type arguments only javac's inference finds. */
    private fun builderLibrary(api: Path, secondRecipeOverload: Boolean = false) {
        common.forEach { (path, value) -> put(api, path, value) }
        put(api, "net/minecraft/core/registries/Registries.java", "package net.minecraft.core.registries; public class Registries { public static final Object ITEM = null; }")
        put(api, "net/minecraft/data/recipes/ShapelessRecipeBuilder.java", """
            package net.minecraft.data.recipes;
            public class ShapelessRecipeBuilder implements RecipeBuilder {
                public static ShapelessRecipeBuilder shapeless(RecipeCategory category, net.minecraft.world.level.ItemLike result) { return null; }
                @Override public RecipeBuilder unlockedBy(String name, net.minecraft.advancements.Criterion<?> criterion) { return this; }
                @Override public void save(RecipeOutput output, net.minecraft.resources.ResourceLocation id) {}
            }
        """)
        put(api, "lib/Context.java", "package lib; public final class Context<R, E extends R> { public E get() { return null; } public String getName() { return null; } }")
        put(api, "lib/Provider.java", """
            package lib;
            public abstract class Provider extends net.minecraft.data.recipes.RecipeProvider implements net.minecraft.data.recipes.RecipeOutput {
                public Provider(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> registry) { super(output, registry); }
                public net.minecraft.core.HolderLookup.Provider getProvider() { return null; }
            }
        """)
        put(api, "lib/Builder.java", """
            package lib;
            public interface Builder<T, S extends Builder<T, S>> {
                default <T2, S2 extends Builder<T2, S2>> S2 transform(java.util.function.Function<S, S2> func) { return null; }
            }
        """)
        put(api, "lib/BlockEntry.java", """
            package lib;
            public class BlockEntry<T extends net.minecraft.world.level.ItemLike, P> implements Builder<T, BlockEntry<T, P>> {
                public BlockEntry<T, P> properties(java.util.function.UnaryOperator<String> properties) { return this; }
                public BlockEntry<T, P> tag(String... tags) { return this; }
                public BlockEntry<T, P> recipe(java.util.function.BiConsumer<Context<net.minecraft.world.level.ItemLike, T>, Provider> callback) { return this; }
                ${if (secondRecipeOverload) "public BlockEntry<T, P> recipe(java.util.function.BiFunction<String, Provider, Object> callback) { return this; }" else ""}
            }
        """)
        put(api, "lib/Registry.java", """
            package lib;
            public class Registry<S> {
                public <T extends net.minecraft.world.level.ItemLike> BlockEntry<T, S> block(String name, java.util.function.Function<String, T> factory) { return null; }
                public <T extends net.minecraft.world.level.ItemLike, P> BlockEntry<T, P> block(P parent, java.util.function.Function<String, T> factory) { return null; }
            }
        """)
        put(api, "lib/Transforms.java", """
            package lib;
            public final class Transforms {
                public static <T extends net.minecraft.world.level.ItemLike, P> java.util.function.UnaryOperator<BlockEntry<T, P>> pickaxe() { return b -> b; }
            }
        """)
    }

    private val builderChain = """
        package example;
        import net.minecraft.data.recipes.RecipeCategory;
        import net.minecraft.data.recipes.ShapelessRecipeBuilder;
        import static lib.Transforms.pickaxe;
        class Blocks {
            static final lib.Registry<Blocks> REGISTRY = new lib.Registry<>();
            static Object handle(String colour) {
                return REGISTRY.block(colour + "_handle", Stone::new).properties(p -> p).transform(pickaxe()).tag("a", "b")
                    .recipe((c, p) -> ShapelessRecipeBuilder.shapeless(RecipeCategory.MISC, c.get()).save(p, net.minecraft.resources.ResourceLocation.parse("example:" + c.getName())));
            }
        }
    """

    @Test fun `builder callback parameters are typed by their erasure when only inference could give their type arguments`() {
        val source = temp.resolve("builder").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("builder-api")
        builderLibrary(api)
        put(source, "src/main/java/example/Stone.java", "package example; class Stone implements net.minecraft.world.level.ItemLike { Stone(String name) {} }")
        val blocks = put(source, "src/main/java/example/Blocks.java", builderChain)

        // The erasure of each callback parameter, through the generic chain (lambda, constructor reference, transform).
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val unit = com.github.javaparser.JavaParser(config).parse(blocks).result.orElseThrow()
        val callback = unit.findAll(com.github.javaparser.ast.expr.LambdaExpr::class.java).single { it.parameters.size == 2 }
        val resolution = com.modporter.rules.neoforge1211to2612.Neo2612Resolution
        assertEquals("lib.Context", resolution.lambdaParameterErasure(callback, 0, solver)?.asReferenceType()?.qualifiedName)
        assertEquals("lib.Provider", resolution.lambdaParameterErasure(callback, 1, solver)?.asReferenceType()?.qualifiedName)
        // An unqualified call searches the innermost enclosing type with a member of that name (here the outer class);
        // an anonymous class declaring that name itself is not resolved.
        val generators = put(source, "src/main/java/example/Gen.java", """
            package example;
            class Gen {
                interface Generated { void register(net.minecraft.data.recipes.RecipeOutput output); }
                Generated register(Generated recipe) { return recipe; }
                class Builder {
                    Generated via() { return register(consumer -> consumer.toString()); }
                    Object shadow() {
                        return new Object() {
                            Generated register(Generated recipe) { return recipe; }
                            Generated via() { return register(shadowed -> shadowed.toString()); }
                        };
                    }
                }
            }
        """)
        val generatorUnit = com.github.javaparser.JavaParser(config).parse(generators).result.orElseThrow()
        val lambdas = generatorUnit.findAll(com.github.javaparser.ast.expr.LambdaExpr::class.java)
        assertEquals("net.minecraft.data.recipes.RecipeOutput",
            resolution.lambdaParameterErasure(lambdas.single { it.getParameter(0).nameAsString == "consumer" }, 0, solver)?.asReferenceType()?.qualifiedName)
        assertNull(resolution.lambdaParameterErasure(lambdas.single { it.getParameter(0).nameAsString == "shadowed" }, 0, solver))

        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(blocks.readText().contains("ShapelessRecipeBuilder.shapeless(p.getProvider().lookupOrThrow(net.minecraft.core.registries.Registries.ITEM), RecipeCategory.MISC, c.get())"), blocks.readText())
    }

    @Test fun `provider instance initializers pass the provider's own item lookup and other initializers fail closed`() {
        val source = temp.resolve("initializer").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("initializer-api")
        builderLibrary(api)
        val gen = put(source, "src/main/java/example/Gen.java", """
            package example;
            import java.util.concurrent.CompletableFuture;
            import java.util.function.Supplier;
            import net.minecraft.data.recipes.RecipeCategory;
            import net.minecraft.data.recipes.RecipeOutput;
            import net.minecraft.data.recipes.ShapelessRecipeBuilder;
            import net.minecraft.world.level.ItemLike;
            class Gen extends net.minecraft.data.recipes.RecipeProvider {
                interface Generated { void register(RecipeOutput output); }
                final java.util.List<Generated> all = new java.util.ArrayList<>();
                Generated stone = new Builder(() -> null).viaShapeless();
                Gen(net.minecraft.data.PackOutput output, CompletableFuture<net.minecraft.core.HolderLookup.Provider> registry) { super(output, registry); }
                @Override protected void buildRecipes(RecipeOutput output) { all.forEach(g -> g.register(output)); }
                Generated register(Generated generated) { all.add(generated); return generated; }
                class Builder {
                    final Supplier<ItemLike> result;
                    Builder(Supplier<ItemLike> result) { this.result = result; }
                    Generated viaShapeless() {
                        return register(consumer -> ShapelessRecipeBuilder.shapeless(RecipeCategory.MISC, result.get())
                            .save(consumer, net.minecraft.resources.ResourceLocation.parse("example:a")));
                    }
                }
            }
        """)
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = gen.readText()
        assertTrue(text.contains("Generated stone = new Builder(() -> null).viaShapeless(this.items);"), text)
        assertTrue(text.contains("viaShapeless(net.minecraft.core.HolderGetter<net.minecraft.world.item.Item> modporterItems)"), text)
        assertTrue(text.contains("ShapelessRecipeBuilder.shapeless(modporterItems, RecipeCategory.MISC, result.get())"), text)

        // A field initializer of a class that is no recipe provider has no lookup to pass.
        val refusedSource = temp.resolve("initializer-refused").createDirectories()
        put(refusedSource, "gradle.properties", "mod_id=example\n")
        val holder = put(refusedSource, "src/main/java/example/Holder.java", """
            package example;
            import net.minecraft.data.recipes.RecipeCategory;
            import net.minecraft.data.recipes.ShapelessRecipeBuilder;
            class Holder {
                final Object recipe = make();
                static Object make() {
                    return ShapelessRecipeBuilder.shapeless(RecipeCategory.MISC, null);
                }
                static final net.minecraft.resources.ResourceLocation ID = net.minecraft.resources.ResourceLocation.parse("example:a");
            }
        """)
        val before = holder.readText()
        val refused = run(refusedSource, api)
        assertTrue(refused.errors.any { "Item lookup needed outside the data run" in it && "as in field Holder.recipe" in it }, refused.errors.joinToString())
        assertEquals(before, holder.readText())
    }

    @Test fun `builder callback parameters whose overloads disagree keep failing closed`() {
        val source = temp.resolve("builder-ambiguous").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("builder-ambiguous-api")
        builderLibrary(api, secondRecipeOverload = true)
        put(source, "src/main/java/example/Stone.java", "package example; class Stone implements net.minecraft.world.level.ItemLike { Stone(String name) {} }")
        val blocks = put(source, "src/main/java/example/Blocks.java", builderChain)
        val before = blocks.readText()
        val result = run(source, api)
        assertTrue(result.errors.any { "needs the type of callback parameter c" in it }, result.errors.joinToString())
        assertEquals(before, blocks.readText())
    }

    @Test fun `a generic stream callback keeps the enclosing provider lookup`() {
        val source = temp.resolve("stream-lookup").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("stream-lookup-api")
        builderLibrary(api)
        put(source, "src/main/java/example/Stone.java", "package example; class Stone implements net.minecraft.world.level.ItemLike { Stone(String name) {} }")
        val blocks = put(source, "src/main/java/example/Blocks.java", """
            package example;
            import java.util.List;
            import java.util.Optional;
            import java.util.stream.Stream;
            import net.minecraft.data.recipes.RecipeCategory;
            import net.minecraft.data.recipes.ShapelessRecipeBuilder;
            import net.minecraft.resources.ResourceLocation;
            class Blocks {
                record Entry<T>(T value) {}
                record Tag<T>(List<T> values) { Stream<T> stream() { return values.stream(); } }
                static Optional<Tag<Entry<Stone>>> tagged() { return Optional.empty(); }
                static Object recipe(lib.Registry<Blocks> registry) {
                    return registry.block("stone", Stone::new).recipe((ctx, provider) ->
                        tagged().stream().flatMap(Tag::stream).map(Entry::value).forEach(item ->
                            ShapelessRecipeBuilder.shapeless(RecipeCategory.MISC, item)
                                .save(provider, ResourceLocation.parse("example:stone"))));
                }
            }
        """)
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertContains(blocks.readText(), "ShapelessRecipeBuilder.shapeless(provider.getProvider().lookupOrThrow(net.minecraft.core.registries.Registries.ITEM), RecipeCategory.MISC, item)")
    }

    @Test fun `recipe providers created by a registered factory become runners and other factories fail closed`() {
        val source = temp.resolve("factory").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("factory-api")
        common.forEach { (path, value) -> put(api, path, value) }
        put(api, "net/minecraft/data/DataProvider.java", """
            package net.minecraft.data;
            public interface DataProvider { interface Factory<T extends DataProvider> { T create(PackOutput output); } }
        """)
        put(api, "net/minecraft/data/DataGenerator.java", """
            package net.minecraft.data;
            public class DataGenerator {
                public <T extends DataProvider> T addProvider(boolean enabled, DataProvider.Factory<T> factory) { return null; }
                public <T extends DataProvider> T addProvider(boolean enabled, T value) { return value; }
            }
        """)
        put(source, "src/main/java/example/Recipes.java", """
            package example;
            import java.util.concurrent.CompletableFuture;
            class Recipes extends net.minecraft.data.recipes.RecipeProvider {
                Recipes(net.minecraft.data.PackOutput output, CompletableFuture<net.minecraft.core.HolderLookup.Provider> registry) { super(output, registry); }
                @Override protected void buildRecipes(net.minecraft.data.recipes.RecipeOutput output) {}
            }
        """)
        // A name this backend migrates, so the pass binds the project.
        put(source, "src/main/java/example/Ids.java", "package example; class Ids { static final net.minecraft.resources.ResourceLocation ID = net.minecraft.resources.ResourceLocation.parse(\"example:a\"); }")
        val setup = put(source, "src/main/java/example/Setup.java", """
            package example;
            import net.minecraft.data.DataProvider;
            class Setup {
                void register(net.minecraft.data.DataGenerator generator, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> registry) {
                    generator.addProvider(true, (DataProvider.Factory<Recipes>) output -> new Recipes(output, registry));
                }
            }
        """)
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = setup.readText()
        assertTrue(text.contains("(DataProvider.Factory<net.minecraft.data.DataProvider>)") && text.contains("output -> example.Recipes.modporterRunner(output, registry)"), text)

        // A factory held in a variable, or a registration whose result is used, may observe the provider type.
        for ((name, body) in listOf(
            "held" to "DataProvider.Factory<Recipes> factory = output -> new Recipes(output, registry);\n        generator.addProvider(true, factory);",
            "used" to "Recipes recipes = generator.addProvider(true, (DataProvider.Factory<Recipes>) output -> new Recipes(output, registry));")) {
            put(source, "src/main/java/example/Ids.java", "package example; class Ids { static final net.minecraft.resources.ResourceLocation ID = net.minecraft.resources.ResourceLocation.parse(\"example:a\"); }")
            val variant = put(source, "src/main/java/example/Setup.java", """
                package example;
                import net.minecraft.data.DataProvider;
                class Setup {
                    void register(net.minecraft.data.DataGenerator generator, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> registry) {
                        $body
                    }
                }
            """)
            put(source, "src/main/java/example/Recipes.java", """
                package example;
                import java.util.concurrent.CompletableFuture;
                class Recipes extends net.minecraft.data.recipes.RecipeProvider {
                    Recipes(net.minecraft.data.PackOutput output, CompletableFuture<net.minecraft.core.HolderLookup.Provider> registry) { super(output, registry); }
                    @Override protected void buildRecipes(net.minecraft.data.recipes.RecipeOutput output) {}
                }
            """)
            val before = variant.readText()
            val refused = run(source, api)
            assertTrue(refused.errors.any { "escapes its DataProvider registration" in it }, "$name: ${refused.errors}")
            assertEquals(before, variant.readText(), name)
        }
    }

    @Test fun `recipe providers keep pass-through constructors across library intermediates and abstract bases`() {
        val source = temp.resolve("indirect").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("indirect-api")
        common.forEach { (path, value) -> put(api, path, value) }
        put(api, "net/neoforged/neoforge/common/conditions/IConditionBuilder.java", """
            package net.neoforged.neoforge.common.conditions;
            public interface IConditionBuilder { default ICondition modLoaded(String id) { return null; } }
        """)
        // A library base (ported by the same rule) whose constructor carries an extra stored argument.
        put(api, "lib/AbstractRecipes.java", """
            package lib;
            public abstract class AbstractRecipes extends net.minecraft.data.recipes.RecipeProvider {
                public AbstractRecipes(net.minecraft.data.PackOutput output, String modid, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> registry) { super(output, registry); }
            }
        """)
        val base = put(source, "src/main/java/example/Base.java", """
            package example;
            import net.neoforged.neoforge.common.conditions.IConditionBuilder;
            abstract class Base extends net.minecraft.data.recipes.RecipeProvider implements IConditionBuilder {
                private final String modid;
                Base(net.minecraft.data.PackOutput generator, String modid, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> lookup) {
                    super(generator, lookup);
                    this.modid = modid;
                }
            }
        """)
        val recipes = put(source, "src/main/java/example/Recipes.java", """
            package example;
            import java.util.concurrent.CompletableFuture;
            class Recipes extends lib.AbstractRecipes {
                static final String ID = "example";
                Recipes(net.minecraft.data.PackOutput output, CompletableFuture<net.minecraft.core.HolderLookup.Provider> registry) { super(output, ID, registry); }
                @Override protected void buildRecipes(net.minecraft.data.recipes.RecipeOutput output) {}
            }
        """)
        val setup = put(source, "src/main/java/example/Setup.java", """
            package example;
            class Setup {
                void register(net.minecraft.data.DataGenerator generator, net.minecraft.data.PackOutput output,
                        java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> registry) {
                    generator.addProvider(true, new Recipes(output, registry));
                }
            }
        """)
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(setup.readText().contains("example.Recipes.modporterRunner(output, registry)"), setup.readText())
        val recipesText = recipes.readText()
        assertTrue(recipesText.contains("Recipes(net.minecraft.core.HolderLookup.Provider modporterRegistries, net.minecraft.data.recipes.RecipeOutput modporterRecipeOutput) { super(modporterRegistries, ID, modporterRecipeOutput); }"), recipesText)
        assertTrue(recipesText.contains("return new Recipes(modporterLookup, modporterRecipes);"), recipesText)
        val baseText = base.readText()
        assertTrue(baseText.contains("Base(net.minecraft.core.HolderLookup.Provider modporterRegistries, String modid, net.minecraft.data.recipes.RecipeOutput modporterRecipeOutput)"), baseText)
        assertTrue(baseText.contains("super(modporterRegistries, modporterRecipeOutput);"), baseText)
        assertFalse(baseText.contains("modporterRunner"), baseText)
        assertTrue(baseText.contains("implements LegacyConditionBuilder"), baseText)
        val conditions = source.resolve("src/main/java/com/modporter/generated/example/v2612/datagen/LegacyConditionBuilder.java").readText()
        assertTrue(conditions.contains("new RegisteredCondition<>(ResourceKey.create(Registries.ITEM"), conditions)
    }

    @Test fun `recipe chains over wildcard suppliers keep a proven receiver type`() {
        val source = temp.resolve("wildcard").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("wildcard-api")
        common.forEach { (path, value) -> put(api, path, value) }
        put(api, "net/minecraft/advancements/Criterion.java", "package net.minecraft.advancements; public class Criterion<T> {}")
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack {}")
        put(api, "net/minecraft/world/item/crafting/Ingredient.java", """
            package net.minecraft.world.item.crafting;
            public class Ingredient {
                public static Ingredient of(net.minecraft.world.level.ItemLike... items) { return null; }
                public static Ingredient of(net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag) { return null; }
            }
        """)
        put(api, "net/minecraft/data/recipes/SimpleCookingRecipeBuilder.java", """
            package net.minecraft.data.recipes;
            public class SimpleCookingRecipeBuilder implements RecipeBuilder {
                public static SimpleCookingRecipeBuilder smelting(net.minecraft.world.item.crafting.Ingredient ingredient, RecipeCategory category,
                    net.minecraft.world.level.ItemLike result, float experience, int time) { return null; }
                public static SimpleCookingRecipeBuilder smelting(net.minecraft.world.item.crafting.Ingredient ingredient, RecipeCategory category,
                    net.minecraft.world.item.ItemStack result, float experience, int time) { return null; }
                public SimpleCookingRecipeBuilder unlockedBy(String name, net.minecraft.advancements.Criterion<?> criterion) { return this; }
                @Override public void save(RecipeOutput output, net.minecraft.resources.ResourceLocation id) {}
            }
        """)
        put(api, "net/minecraft/data/recipes/RecipeProvider.java", """
            package net.minecraft.data.recipes;
            public abstract class RecipeProvider implements net.minecraft.data.DataProvider {
                public RecipeProvider(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> registry) {}
                protected abstract void buildRecipes(RecipeOutput output);
                protected static net.minecraft.advancements.Criterion<?> has(net.minecraft.world.level.ItemLike item) { return null; }
                protected static net.minecraft.advancements.Criterion<?> has(net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag) { return null; }
            }
        """)
        val recipes = put(source, "src/main/java/example/Base.java", """
            package example;
            import java.util.function.Supplier;
            import net.minecraft.data.recipes.*;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.minecraft.world.level.ItemLike;
            abstract class Base extends RecipeProvider {
                Base(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> lookup) { super(output, lookup); }
                ResourceLocation prefix(String name) { return ResourceLocation.parse(name); }
                protected final void cook(Supplier<? extends ItemLike> material, Supplier<? extends ItemLike> result, float xp, RecipeOutput consumer) {
                    SimpleCookingRecipeBuilder.smelting(Ingredient.of(material.get()), RecipeCategory.MISC, result.get(), xp, 200)
                        .unlockedBy("has_item", has(material.get())).save(consumer, prefix("smelting"));
                }
                // The argument of the unqualified prefix(...) cannot be typed; prefix has one overload, so the call still has its type.
                protected final void named(RecipeOutput consumer, Supplier<? extends ItemLike> result) {
                    SimpleCookingRecipeBuilder.smelting(Ingredient.of(result.get()), RecipeCategory.MISC, result.get(), 0.1F, 100)
                        .unlockedBy("has_item", has(result.get())).save(consumer, prefix(untypedKey(result.get())));
                }
            }
        """)
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = recipes.readText()
        assertTrue(text.contains("com.modporter.generated.example.v2612.datagen.LegacyCookingRecipes.smelting(this.registries, Ingredient.of(material.get()), RecipeCategory.MISC, result.get(), xp, 200)"), text)
        assertTrue(text.contains(".save(consumer, net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.RECIPE, prefix(\"smelting\")))"), text)
        assertTrue(text.contains(".save(consumer, net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.RECIPE, prefix(untypedKey(result.get()))))"), text)
    }

    @Test fun `external library recipe id calls route through overloaded LegacyRecipeIds`() {
        val source = temp.resolve("external-recipe-id").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("external-recipe-id-api")
        common.forEach { (path, value) -> put(api, path, value) }
        put(api, "net/minecraft/data/recipes/RecipeProvider.java", """
            package net.minecraft.data.recipes;
            public abstract class RecipeProvider {
                public RecipeProvider(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> registry) {}
                protected abstract void buildRecipes(RecipeOutput output);
            }
        """)
        put(api, "com/example/lib/LibRecipeProvider.java", """
            package com.example.lib;
            import net.minecraft.data.PackOutput;
            import net.minecraft.data.recipes.RecipeProvider;
            import net.minecraft.resources.ResourceLocation;
            import java.util.concurrent.CompletableFuture;
            public abstract class LibRecipeProvider extends RecipeProvider {
                protected LibRecipeProvider(PackOutput output, CompletableFuture<net.minecraft.core.HolderLookup.Provider> registries) { super(output, registries); }
                protected ResourceLocation name(String id) { return ResourceLocation.parse(id); }
            }
        """)
        val recipes = put(source, "src/main/java/example/LibConsumer.java", """
            package example;
            import com.example.lib.LibRecipeProvider;
            import net.minecraft.data.PackOutput;
            import net.minecraft.data.recipes.RecipeCategory;
            import net.minecraft.data.recipes.RecipeOutput;
            import net.minecraft.data.recipes.SimpleCookingRecipeBuilder;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.minecraft.world.level.ItemLike;
            import java.util.concurrent.CompletableFuture;
            abstract class LibConsumer extends LibRecipeProvider {
                LibConsumer(PackOutput output, CompletableFuture<net.minecraft.core.HolderLookup.Provider> lookup) { super(output, lookup); }
                ResourceLocation localName(String s) { return ResourceLocation.parse(s); }
                protected final void add(ItemLike item, RecipeOutput consumer) {
                    SimpleCookingRecipeBuilder.smoking(new Ingredient(), RecipeCategory.MISC, item, 0.1F, 100).save(consumer, this.name("ext"));
                    SimpleCookingRecipeBuilder.smoking(new Ingredient(), RecipeCategory.MISC, item, 0.1F, 100).save(consumer, localName("loc"));
                }
            }
        """)
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = recipes.readText()
        assertTrue(text.contains(".save(consumer, com.modporter.generated.example.v2612.recipes.LegacyRecipeIds.recipeKey(this.name(\"ext\")))"), text)
        assertTrue(text.contains(".save(consumer, net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.RECIPE, localName(\"loc\")))"), text)
        val helper = source.resolve("src/main/java/com/modporter/generated/example/v2612/recipes/LegacyRecipeIds.java")
        assertTrue(helper.exists(), "LegacyRecipeIds.java should be emitted")
        val helperText = helper.readText()
        assertTrue(helperText.contains("public static ResourceKey<Recipe<?>> recipeKey(Identifier id)"), helperText)
        assertTrue(helperText.contains("public static ResourceKey<Recipe<?>> recipeKey(ResourceKey<Recipe<?>> key)"), helperText)
    }

    @Test fun `existing-file resource types and the location gson adapter move to generated shims and their creations reprint`() {
        val source = temp.resolve("resource-types").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("resource-types-api")
        common.forEach { (path, value) -> put(api, path, value) }
        put(api, "net/minecraft/server/packs/PackType.java", "package net.minecraft.server.packs; public enum PackType { CLIENT_RESOURCES, SERVER_DATA }")
        put(api, "net/minecraft/resources/ResourceLocation.java", """
            package net.minecraft.resources;
            public class ResourceLocation {
                public static ResourceLocation parse(String value) { return null; }
                public static class Serializer {}
            }
        """)
        put(api, "net/neoforged/neoforge/common/data/ExistingFileHelper.java", """
            package net.neoforged.neoforge.common.data;
            public class ExistingFileHelper {
                public interface IResourceType {}
                public static class ResourceType implements IResourceType {
                    public ResourceType(net.minecraft.server.packs.PackType type, String suffix, String prefix) {}
                }
                public void trackGenerated(net.minecraft.resources.ResourceLocation loc, IResourceType type) {}
            }
        """)
        val provider = put(source, "src/main/java/example/Foods.java", """
            package example;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.server.packs.PackType;
            import net.neoforged.neoforge.common.data.ExistingFileHelper;
            class Foods {
                private final ExistingFileHelper helper;
                private final ExistingFileHelper.IResourceType resourceType;
                private final Object gson;
                Foods(ExistingFileHelper helper) {
                    this.helper = helper;
                    this.resourceType = new ExistingFileHelper.ResourceType(PackType.SERVER_DATA, ".json", "foods");
                    this.gson = new ResourceLocation.Serializer();
                    helper.trackGenerated(ResourceLocation.parse("example:a"), resourceType);
                }
            }
        """)
        val result = run(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = provider.readText()
        val shim = "com.modporter.generated.example.v2612.datagen"
        assertTrue(text.contains("private final $shim.LegacyGeneratedResources.IResourceType resourceType;"), text)
        assertTrue(text.contains("this.resourceType = new $shim.LegacyGeneratedResources.ResourceType(PackType.SERVER_DATA, \".json\", \"foods\");"), text)
        assertTrue(text.contains("this.gson = new $shim.LegacyIdentifierSerializer();"), text)
        assertTrue(text.contains("$shim.LegacyGeneratedResources.trackGenerated(helper, Identifier.parse(\"example:a\"), resourceType);"), text)
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/datagen")
        assertTrue(generated.resolve("LegacyGeneratedResources.java").readText().contains("public static class ResourceType implements IResourceType"))
        assertTrue(generated.resolve("LegacyIdentifierSerializer.java").readText().contains("GsonHelper.convertToString(json, \"location\")"))
    }
    @Test fun `recipe provider constructors with deferred state fail closed`() {
        val source = temp.resolve("stateful").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("stateful-api")
        common.forEach { (path, value) -> put(api, path, value) }
        val recipes = put(source, "src/main/java/example/Recipes.java", """
            package example;
            class Recipes extends net.minecraft.data.recipes.RecipeProvider {
                private final java.util.List<String> names = new java.util.ArrayList<>();
                Recipes(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> registry) {
                    super(output, registry);
                    names.add(output.toString());
                }
                @Override protected void buildRecipes(net.minecraft.data.recipes.RecipeOutput output) {
                    net.minecraft.resources.ResourceLocation.parse("a:b");
                }
            }
        """)
        val before = recipes.readText()
        val result = run(source, api)
        assertTrue(result.errors.any { "deferred initialization" in it }, result.errors.joinToString())
        assertEquals(before, recipes.readText())
    }

    @Test fun `method references fail closed only when they can name a helper that takes the item lookup`() {
        val source = temp.resolve("references").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("references-api")
        common.forEach { (path, value) -> put(api, path, value) }
        put(api, "net/minecraft/data/recipes/ShapelessRecipeBuilder.java", """
            package net.minecraft.data.recipes;
            public class ShapelessRecipeBuilder implements RecipeBuilder {
                public static ShapelessRecipeBuilder shapeless(RecipeCategory category, net.minecraft.world.level.ItemLike result) { return null; }
                @Override public RecipeBuilder unlockedBy(String name, net.minecraft.advancements.Criterion<?> criterion) { return this; }
                @Override public void save(RecipeOutput output, net.minecraft.resources.ResourceLocation id) {}
            }
        """)
        val recipes = put(source, "src/main/java/example/Recipes.java", """
            package example;
            import net.minecraft.data.recipes.RecipeCategory;
            import net.minecraft.data.recipes.ShapelessRecipeBuilder;
            class Recipes {
                static void stone(net.minecraft.data.recipes.RecipeOutput output) {
                    ShapelessRecipeBuilder.shapeless(RecipeCategory.MISC, null).save(output, net.minecraft.resources.ResourceLocation.parse("example:a"));
                }
            }
        """)
        // The data run calls the helper: that is its datagen proof.
        val provider = put(source, "src/main/java/example/Provider.java", """
            package example;
            class Provider extends net.minecraft.data.recipes.RecipeProvider {
                Provider(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> lookup) { super(output, lookup); }
                @Override protected void buildRecipes(net.minecraft.data.recipes.RecipeOutput output) { Recipes.stone(output); }
            }
        """)
        // Another class's method of the same name builds no recipe: its reference stays as it is.
        val display = put(source, "src/main/java/example/Display.java", """
            package example;
            class Display {
                static java.util.List<Object> stone() { return java.util.List.of(); }
                static java.util.function.Supplier<java.util.List<Object>> recipes() { return Display::stone; }
            }
        """)
        val accepted = run(source, api)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.joinToString())
        assertTrue(recipes.readText().contains("static void stone(net.minecraft.core.HolderGetter<net.minecraft.world.item.Item> modporterItems, net.minecraft.data.recipes.RecipeOutput output)"), recipes.readText())
        assertTrue(display.readText().contains("return Display::stone;"), display.readText())
        assertTrue(provider.readText().contains("Recipes.stone(this.items, output);"), provider.readText())

        // A helper nothing in the project calls is API of the mod (lead decision 7): it takes the lookup, with a report note.
        put(source, "src/main/java/example/Provider.java", """
            package example;
            class Provider extends net.minecraft.data.recipes.RecipeProvider {
                Provider(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> lookup) { super(output, lookup); }
                @Override protected void buildRecipes(net.minecraft.data.recipes.RecipeOutput output) {}
            }
        """)
        put(source, "src/main/java/example/Recipes.java", """
            package example;
            import net.minecraft.data.recipes.RecipeCategory;
            import net.minecraft.data.recipes.ShapelessRecipeBuilder;
            public class Recipes {
                public static void stone(net.minecraft.data.recipes.RecipeOutput output) {
                    ShapelessRecipeBuilder.shapeless(RecipeCategory.MISC, null).save(output, net.minecraft.resources.ResourceLocation.parse("example:a"));
                }
            }
        """)
        val uncalledRecipes = source.resolve("src/main/java/example/Recipes.java")
        val uncalled = run(source, api)
        assertTrue(uncalled.errors.isEmpty(), uncalled.errors.joinToString())
        assertTrue(uncalledRecipes.readText().contains("public static void stone(net.minecraft.core.HolderGetter<net.minecraft.world.item.Item> modporterItems, " +
            "net.minecraft.data.recipes.RecipeOutput output)"), uncalledRecipes.readText())
        assertTrue(uncalled.notes.any { "example.Recipes.stone(net.minecraft.data.recipes.RecipeOutput)" in it.text && "public API of a mod" in it.text },
            uncalled.notes.joinToString { it.text })

        // An override family takes the lookup as one: the base declaration a callback calls, and every override.
        put(source, "src/main/java/example/Provider.java", """
            package example;
            class Provider extends net.minecraft.data.recipes.RecipeProvider {
                Provider(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> lookup) { super(output, lookup); }
                @Override protected void buildRecipes(net.minecraft.data.recipes.RecipeOutput output) { Part.create(output); }
            }
        """)
        val part = put(source, "src/main/java/example/Recipes.java", """
            package example;
            import net.minecraft.data.recipes.RecipeCategory;
            import net.minecraft.data.recipes.ShapelessRecipeBuilder;
            abstract class Part {
                static void create(net.minecraft.data.recipes.RecipeOutput output) { new Slab().recipes(output); new Stairs().recipes(output); }
                protected abstract void recipes(net.minecraft.data.recipes.RecipeOutput output);
                static class Slab extends Part {
                    @Override protected void recipes(net.minecraft.data.recipes.RecipeOutput output) {
                        ShapelessRecipeBuilder.shapeless(RecipeCategory.MISC, null).save(output, net.minecraft.resources.ResourceLocation.parse("example:a"));
                    }
                }
                static class Stairs extends Part {
                    @Override protected void recipes(net.minecraft.data.recipes.RecipeOutput output) {}
                }
            }
        """)
        val family = run(source, api)
        assertTrue(family.errors.isEmpty(), family.errors.joinToString())
        val partText = part.readText()
        assertEquals(3, Regex("""void recipes\(net\.minecraft\.core\.HolderGetter<net\.minecraft\.world\.item\.Item> modporterItems, net\.minecraft\.data\.recipes\.RecipeOutput output\)""")
            .findAll(partText).count(), partText)
        assertTrue(partText.contains("new Slab().recipes(modporterItems, output)") && partText.contains("new Stairs().recipes(modporterItems, output)"), partText)
        assertTrue(partText.contains("ShapelessRecipeBuilder.shapeless(modporterItems, RecipeCategory.MISC, null)"), partText)

        // A reference to the helper inside a method becomes a lambda passing that method's lookup, as a call there would.
        put(source, "src/main/java/example/Provider.java", """
            package example;
            class Provider extends net.minecraft.data.recipes.RecipeProvider {
                Provider(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> lookup) { super(output, lookup); }
                @Override protected void buildRecipes(net.minecraft.data.recipes.RecipeOutput output) { Recipes.all().accept(output); }
            }
        """)
        val captured = put(source, "src/main/java/example/Recipes.java", """
            package example;
            import net.minecraft.data.recipes.RecipeCategory;
            import net.minecraft.data.recipes.ShapelessRecipeBuilder;
            class Recipes {
                static void stone(net.minecraft.data.recipes.RecipeOutput output) {
                    ShapelessRecipeBuilder.shapeless(RecipeCategory.MISC, null).save(output, net.minecraft.resources.ResourceLocation.parse("example:a"));
                }
                static java.util.function.Consumer<net.minecraft.data.recipes.RecipeOutput> all() { return Recipes::stone; }
            }
        """)
        val lambda = run(source, api)
        assertTrue(lambda.errors.isEmpty(), lambda.errors.joinToString())
        assertTrue(captured.readText().contains("all(net.minecraft.core.HolderGetter<net.minecraft.world.item.Item> modporterItems)"), captured.readText())
        assertTrue(Regex("""return \(\s*modporterArg0\) -> Recipes\.stone\(modporterItems, modporterArg0\);""").containsMatchIn(captured.readText()), captured.readText())

        // A reference in a static initializer has no lookup to pass and fails closed.
        put(source, "src/main/java/example/Provider.java", """
            package example;
            class Provider extends net.minecraft.data.recipes.RecipeProvider {
                Provider(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> lookup) { super(output, lookup); }
                @Override protected void buildRecipes(net.minecraft.data.recipes.RecipeOutput output) { Recipes.stone(output); }
            }
        """)
        put(source, "src/main/java/example/Recipes.java", """
            package example;
            import net.minecraft.data.recipes.RecipeCategory;
            import net.minecraft.data.recipes.ShapelessRecipeBuilder;
            class Recipes {
                static void stone(net.minecraft.data.recipes.RecipeOutput output) {
                    ShapelessRecipeBuilder.shapeless(RecipeCategory.MISC, null).save(output, net.minecraft.resources.ResourceLocation.parse("example:a"));
                }
                static final java.util.function.Consumer<net.minecraft.data.recipes.RecipeOutput> ALL = Recipes::stone;
            }
        """)
        val refused = run(source, api)
        assertTrue(refused.errors.any { "Datagen helper example.Recipes.stone(net.minecraft.data.recipes.RecipeOutput) is called by the data run and outside it" in it },
            refused.errors.joinToString())
    }

    @Test fun `tag ingredients built in JEI plugin callbacks are constructed at use from the runtime item registry`() {
        val source = temp.resolve("jei").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("jei-api")
        common.forEach { (path, value) -> put(api, path, value) }
        put(api, "net/minecraft/resources/ResourceLocation.java", """
            package net.minecraft.resources;
            public class ResourceLocation {
                public static ResourceLocation parse(String value) { return null; }
                public static ResourceLocation fromNamespaceAndPath(String namespace, String path) { return null; }
            }
        """)
        put(api, "net/minecraft/core/registries/Registries.java", "package net.minecraft.core.registries; public class Registries { public static final Object ITEM = null; }")
        put(api, "net/minecraft/tags/TagKey.java", "package net.minecraft.tags; public class TagKey<T> { public static <T> TagKey<T> create(Object registry, net.minecraft.resources.ResourceLocation id) { return null; } }")
        put(api, "net/minecraft/world/item/crafting/Ingredient.java", """
            package net.minecraft.world.item.crafting;
            public class Ingredient { public static Ingredient of(net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag) { return null; } }
        """)
        put(api, "net/minecraft/client/Minecraft.java", """
            package net.minecraft.client;
            public class Minecraft { public Level level; public static Minecraft getInstance() { return null; } public static class Level { public Object registryAccess() { return null; } } }
        """)
        put(api, "mezz/jei/api/IModPlugin.java", "package mezz.jei.api; public interface IModPlugin { default void registerCategories(Object registration) {} }")
        val levelConvert = """
            package example;
            public class Convert {
                public static Builder convert(Object recipe) {
                    return new Builder().require(Tags.SANDPAPER).output(net.minecraft.client.Minecraft.getInstance().level.registryAccess());
                }
            }
        """
        val callbackPlugin = """
            package example;
            public class Plugin implements mezz.jei.api.IModPlugin {
                private final java.util.List<java.util.function.Function<Object, Builder>> converters = new java.util.ArrayList<>();
                @Override public void registerCategories(Object registration) { load(); }
                private void load() { converters.add(Convert::convert); }
            }
        """
        // Every run starts from the 1.21.1 sources; the pass rewrites them in place.
        fun sources(convertSource: String, pluginSource: String, defined: Boolean): Map<String, Path> {
            source.resolve("src").takeIf { it.exists() }?.toFile()?.deleteRecursively()
            put(source, "src/main/java/example/Tags.java", """
                package example;
                public class Tags {
                    public static final net.minecraft.tags.TagKey<net.minecraft.world.item.Item> SANDPAPER = net.minecraft.tags.TagKey.create(
                        net.minecraft.core.registries.Registries.ITEM, net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("example", "sandpaper"));
                }
            """)
            // The project's data defines the tag, so every bound item registry has it.
            if (defined) put(source, "src/main/resources/data/example/tags/item/sandpaper.json", "{\"values\":[]}")
            return mapOf(
                "builder" to put(source, "src/main/java/example/Builder.java", """
                    package example;
                    public class Builder {
                        public Builder require(net.minecraft.world.item.crafting.Ingredient ingredient) { return this; }
                        public Builder require(net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag) { return require(net.minecraft.world.item.crafting.Ingredient.of(tag)); }
                        public Builder output(Object value) { return this; }
                    }
                """),
                "recipes" to put(source, "src/main/java/example/Recipes.java", """
                    package example;
                    class Recipes extends net.minecraft.data.recipes.RecipeProvider {
                        Recipes(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> lookup) { super(output, lookup); }
                        @Override protected void buildRecipes(net.minecraft.data.recipes.RecipeOutput output) { new Builder().require(Tags.SANDPAPER); }
                    }
                """),
                "convert" to put(source, "src/main/java/example/Convert.java", convertSource),
                "plugin" to put(source, "src/main/java/example/Plugin.java", pluginSource))
        }
        val files = sources(levelConvert, callbackPlugin, defined = true)
        val accepted = run(source, api)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.joinToString())
        val convert = files.getValue("convert").readText()
        assertTrue(convert.contains("new Builder().require(net.minecraft.core.registries.BuiltInRegistries.ITEM, Tags.SANDPAPER)"), convert)
        assertTrue(convert.contains("public static Builder convert(Object recipe)"), convert)
        assertTrue(files.getValue("plugin").readText().contains("converters.add(Convert::convert);"), files.getValue("plugin").readText())
        assertTrue(files.getValue("recipes").readText().contains("new Builder().require(this.items, Tags.SANDPAPER)"), files.getValue("recipes").readText())
        assertTrue(files.getValue("builder").readText().contains("Ingredient.of(modporterItems.getOrThrow(tag))"), files.getValue("builder").readText())

        // A tag the project's data does not define could be absent from the bound registry: fail closed.
        sources(levelConvert, callbackPlugin, defined = false)
        val undefined = run(source, api)
        assertTrue(undefined.errors.any { "Runtime tag ingredient" in it && "is not defined by the project's data" in it }, undefined.errors.joinToString())

        // Without a client level, other mods could construct it before item tags are bound: the data-run threading would
        // reach the JEI callback override, so it fails closed.
        sources("""
            package example;
            public class Convert { public static Builder convert(Object recipe) { return new Builder().require(Tags.SANDPAPER); } }
        """, callbackPlugin, defined = true)
        val unbound = run(source, api)
        assertTrue(unbound.errors.any { "Datagen helper example.Builder.require" in it && "completes normally without a client level" in it },
            unbound.errors.joinToString())

        // Outside JEI's start callbacks the reference proves nothing about binding: fail closed.
        sources(levelConvert, """
            package example;
            public class Plugin implements mezz.jei.api.IModPlugin {
                static final java.util.function.Function<Object, Builder> CONVERTER = Convert::convert;
            }
        """, defined = true)
        val early = run(source, api)
        assertTrue(early.errors.any { "Datagen helper example.Builder.require" in it && "is not inside a method" in it }, early.errors.joinToString())

        // A runtime caller outside JEI drops the helper from the data run; the JEI site then waits on that report alone. (Uncalled,
        // Other.sand() would be API of the mod and take the lookup itself: lead decision 7.)
        sources(levelConvert, callbackPlugin, defined = true)
        put(source, "src/main/java/example/Other.java", """
            package example;
            public class Other {
                static final Builder SAND = sand();
                public static Builder sand() { return new Builder().require(Tags.SANDPAPER); }
            }
        """)
        val mixed = run(source, api)
        assertTrue(mixed.errors.any { "Datagen helper example.Builder.require" in it && "example.Other.sand()" in it }, mixed.errors.joinToString())
        assertTrue(mixed.errors.none { "callee takes no lookup" in it }, mixed.errors.joinToString())
    }

    @Test fun `runtime item predicates bind the sole unchanged registry parameter and preserve overrides`() {
        val api = temp.resolve("advancement-api")
        common.forEach { (path, value) -> put(api, path, value) }
        put(api, "net/minecraft/core/RegistryAccess.java", "package net.minecraft.core; public interface RegistryAccess {}")
        put(api, "net/minecraft/advancements/critereon/ItemPredicate.java", """
            package net.minecraft.advancements.critereon;
            public class ItemPredicate { public static class Builder {
                public static Builder item() { return null; }
                public Builder of(net.minecraft.world.level.ItemLike... items) { return this; }
                public Builder of(net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag) { return this; }
            } }
        """)
        for (mode in listOf("valid", "ambiguous", "assigned", "deferred")) {
            val source = temp.resolve("advancement-$mode").createDirectories()
            put(source, "gradle.properties", "mod_id=example\n")
            val params = "RegistryAccess live" + if (mode == "ambiguous") ", RegistryAccess other" else ""
            val calls = """
                ItemPredicate.Builder.item().of(items);
                ItemPredicate.Builder.item().of(tag);
            """.trimIndent()
            val file = put(source, "src/main/java/example/Changes.java", """
                package example;
                import net.minecraft.core.RegistryAccess;
                import net.minecraft.advancements.critereon.ItemPredicate;
                interface Callback { void apply($params); }
                class Changes implements Callback {
                    net.minecraft.world.level.ItemLike[] items;
                    net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag;
                    @Override public void apply($params) {
                        ${if (mode == "assigned") "live = null;" else ""}
                        ${if (mode == "deferred") "Runnable future = () -> { $calls };" else calls}
                    }
                }
            """)
            val result = run(source, api)
            if (mode == "valid") {
                assertTrue(result.errors.isEmpty(), result.errors.toString())
                val text = file.readText()
                assertContains(text, "void apply(RegistryAccess live)")
                for (argument in listOf("items", "tag"))
                    assertContains(text, ".of(live.lookupOrThrow(net.minecraft.core.registries.Registries.ITEM), $argument)")
            } else assertTrue(result.errors.any { "outside the data run" in it }, "$mode: ${result.errors}")
        }
    }

    @Test fun `loot modifier provider callbacks read the registries the library assigns before calling them`() {
        val source = temp.resolve("loot").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("loot-api")
        common.forEach { (path, value) -> put(api, path, value) }
        put(api, "net/minecraft/advancements/critereon/ItemPredicate.java", """
            package net.minecraft.advancements.critereon;
            public class ItemPredicate { public static class Builder {
                public static Builder item() { return null; }
                public Builder of(net.minecraft.world.level.ItemLike... items) { return this; }
            } }
        """)
        put(api, "net/neoforged/neoforge/common/data/GlobalLootModifierProvider.java", """
            package net.neoforged.neoforge.common.data;
            public abstract class GlobalLootModifierProvider implements net.minecraft.data.DataProvider {
                protected net.minecraft.core.HolderLookup.Provider registries;
                public GlobalLootModifierProvider(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> registries, String modid) {}
                protected abstract void start();
            }
        """)
        val body = """
            package example;
            class Loot extends net.neoforged.neoforge.common.data.GlobalLootModifierProvider {
                Loot(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> lookup) { super(output, lookup, "example"); }
                @Override protected void start() { net.minecraft.advancements.critereon.ItemPredicate.Builder.item().of((net.minecraft.world.level.ItemLike) null); }
                %s
            }
        """
        val loot = put(source, "src/main/java/example/Loot.java", body.format(""))
        val accepted = run(source, api)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.joinToString())
        assertTrue(loot.readText().contains("@Override protected void start() {"), loot.readText())
        assertTrue(loot.readText().contains(".of(this.registries.lookupOrThrow(net.minecraft.core.registries.Registries.ITEM), (net.minecraft.world.level.ItemLike) null)"), loot.readText())

        // A project assignment could replace the library's value: the override has no proven lookup and fails closed.
        put(source, "src/main/java/example/Loot.java", body.format("void reset() { this.registries = null; }"))
        val refused = run(source, api)
        assertTrue(refused.errors.any { "Item lookup needed outside the data run" in it &&
            "overrides library method net.neoforged.neoforge.common.data.GlobalLootModifierProvider.start()" in it }, refused.errors.joinToString())
    }

    @Test fun `lookup threading follows only data-run call paths`() {
        val source = temp.resolve("scope").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("scope-api")
        common.forEach { (path, value) -> put(api, path, value) }
        put(api, "net/minecraft/tags/TagKey.java", "package net.minecraft.tags; public class TagKey<T> {}")
        put(api, "net/minecraft/world/item/crafting/Ingredient.java", """
            package net.minecraft.world.item.crafting;
            public class Ingredient { public static Ingredient of(net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag) { return null; } }
        """)
        put(api, "net/minecraft/world/entity/Mob.java", "package net.minecraft.world.entity; public abstract class Mob { protected void registerGoals() {} }")
        put(source, "src/main/java/example/Tags.java", """
            package example;
            public class Tags { public static net.minecraft.tags.TagKey<net.minecraft.world.item.Item> SAND; }
        """)
        val recipes = """
            package example;
            class Recipes extends net.minecraft.data.recipes.RecipeProvider {
                Recipes(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> lookup) { super(output, lookup); }
                @Override protected void buildRecipes(net.minecraft.data.recipes.RecipeOutput output) { Util.sand(); }
            }
        """
        put(source, "src/main/java/example/Util.java", """
            package example;
            public class Util { static net.minecraft.world.item.crafting.Ingredient sand() { return net.minecraft.world.item.crafting.Ingredient.of(Tags.SAND); } }
        """)

        // An entity override reached only at runtime is no candidate: it keeps its signature, and its site needs a runtime transport.
        put(source, "src/main/java/example/Recipes.java", recipes)
        put(source, "src/main/java/example/Golem.java", """
            package example;
            class Golem extends net.minecraft.world.entity.Mob {
                @Override protected void registerGoals() { net.minecraft.world.item.crafting.Ingredient.of(Tags.SAND); }
            }
        """)
        val entity = run(source, api)
        assertTrue(entity.errors.none { "would change the signature" in it }, entity.errors.joinToString())
        assertTrue(entity.errors.any { "Item lookup needed outside the data run" in it && "example.Golem.registerGoals()" in it && "it overrides library method" in it },
            entity.errors.joinToString())
        assertTrue(entity.errors.none { "Util.sand" in it }, entity.errors.joinToString())

        // A datagen helper the entity also calls cannot take the data run's lookup for both callers.
        put(source, "src/main/java/example/Recipes.java", recipes)
        put(source, "src/main/java/example/Util.java", """
            package example;
            public class Util { static net.minecraft.world.item.crafting.Ingredient sand() { return net.minecraft.world.item.crafting.Ingredient.of(Tags.SAND); } }
        """)
        put(source, "src/main/java/example/Golem.java", """
            package example;
            class Golem extends net.minecraft.world.entity.Mob { @Override protected void registerGoals() { Util.sand(); } }
        """)
        val shared = run(source, api)
        assertTrue(shared.errors.any { "Datagen helper example.Util.sand() is called by the data run and outside it" in it && "example.Golem.registerGoals()" in it },
            shared.errors.joinToString())
        assertTrue(shared.errors.none { "would change the signature" in it }, shared.errors.joinToString())

        // With only the data run calling it, the helper takes the provider's lookup.
        put(source, "src/main/java/example/Recipes.java", recipes)
        val util = put(source, "src/main/java/example/Util.java", """
            package example;
            public class Util { static net.minecraft.world.item.crafting.Ingredient sand() { return net.minecraft.world.item.crafting.Ingredient.of(Tags.SAND); } }
        """)
        put(source, "src/main/java/example/Golem.java", """
            package example;
            class Golem extends net.minecraft.world.entity.Mob { @Override protected void registerGoals() {} }
        """)
        val dataOnly = run(source, api)
        assertTrue(dataOnly.errors.isEmpty(), dataOnly.errors.joinToString())
        assertTrue(util.readText().contains("sand(net.minecraft.core.HolderGetter<net.minecraft.world.item.Item> modporterItems)"), util.readText())
        assertTrue(util.readText().contains("Ingredient.of(modporterItems.getOrThrow(Tags.SAND))"), util.readText())
    }

    @Test fun `static RecipeProvider has calls outside provider instance methods are inlined with their context's lookup`() {
        val source = temp.resolve("has").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("has-api")
        common.forEach { (path, value) -> put(api, path, value) }
        put(api, "net/minecraft/advancements/critereon/MinMaxBounds.java", """
            package net.minecraft.advancements.critereon;
            public interface MinMaxBounds<T> { final class Ints implements MinMaxBounds<Integer> { public static Ints atLeast(int value) { return null; } } }
        """)
        put(api, "net/minecraft/data/recipes/RecipeProvider.java", """
            package net.minecraft.data.recipes;
            public abstract class RecipeProvider implements net.minecraft.data.DataProvider {
                public RecipeProvider(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> registry) {}
                protected abstract void buildRecipes(RecipeOutput output);
                protected static net.minecraft.advancements.Criterion<?> has(net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag) { return null; }
                protected static net.minecraft.advancements.Criterion<?> has(net.minecraft.world.level.ItemLike item) { return null; }
                protected static net.minecraft.advancements.Criterion<?> has(net.minecraft.advancements.critereon.MinMaxBounds.Ints count, net.minecraft.world.level.ItemLike item) { return null; }
            }
        """)
        val provider = """
            package example;
            class Provider extends net.minecraft.data.recipes.RecipeProvider {
                Provider(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> lookup) { super(output, lookup); }
                @Override protected void buildRecipes(net.minecraft.data.recipes.RecipeOutput output) { Object unlock = has((net.minecraft.tags.TagKey<net.minecraft.world.item.Item>) null); %s }
                %s
            }
        """
        val providerFile = put(source, "src/main/java/example/Provider.java", provider.format("", ""))
        val accepted = run(source, api)
        assertTrue(accepted.errors.none { "RecipeProvider#has" in it }, accepted.errors.joinToString())
        assertTrue(providerFile.readText().contains("Object unlock = has((net.minecraft.tags.TagKey<net.minecraft.world.item.Item>) null);"), providerFile.readText())

        // A static re-export nothing calls takes the lookup as API; a static helper the provider calls takes the provider's lookup.
        val helperFile = put(source, "src/main/java/example/Unlocks.java", """
            package example;
            class Unlocks {
                static Object counted(net.minecraft.world.level.ItemLike item) {
                    return net.minecraft.data.recipes.RecipeProvider.has(net.minecraft.advancements.critereon.MinMaxBounds.Ints.atLeast(2), item);
                }
            }
        """)
        put(source, "src/main/java/example/Provider.java", provider.format("Object counted = Unlocks.counted(null);", """
            @javax.annotation.Generated("tool")
            public static Object exported(net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag) { return net.minecraft.data.recipes.RecipeProvider.has(tag); }
        """))
        put(api, "javax/annotation/Generated.java", "package javax.annotation; public @interface Generated { String[] value(); }")
        val inlined = run(source, api)
        assertTrue(inlined.errors.isEmpty(), inlined.errors.joinToString())
        val text = providerFile.readText()
        assertTrue(text.contains("public static Object exported(net.minecraft.core.HolderGetter<net.minecraft.world.item.Item> modporterItems, " +
            "net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag) { return net.minecraft.advancements.criterion.InventoryChangeTrigger.TriggerInstance." +
            "hasItems(net.minecraft.advancements.criterion.ItemPredicate.Builder.item().of(modporterItems, tag)); }"), text)
        assertTrue(text.contains("Object counted = Unlocks.counted(this.items, null);"), text)
        // The count is set first, so the arguments keep their 1.21.1 evaluation order (the moved node keeps its own type rename).
        assertTrue(Regex("""return net\.minecraft\.advancements\.criterion\.InventoryChangeTrigger\.TriggerInstance\.hasItems\(""" +
            """net\.minecraft\.advancements\.criterion\.ItemPredicate\.Builder\.item\(\)\.withCount\(net\.minecraft\.advancements\.criter(e|i)on\.MinMaxBounds\.Ints\.atLeast\(2\)\)""" +
            """\.of\(modporterItems, item\)\);""").containsMatchIn(helperFile.readText()), helperFile.readText())
        assertTrue(helperFile.readText().contains("static Object counted(net.minecraft.core.HolderGetter<net.minecraft.world.item.Item> modporterItems, "), helperFile.readText())
        assertTrue(inlined.notes.any { "exported" in it.text && "takes the data run's item lookup" in it.text }, inlined.notes.joinToString { it.text })

        // A library's public static re-export (Registrate's) records its new lookup parameter for consumer ports.
        val library = temp.resolve("has-library").createDirectories()
        put(library, "settings.gradle", "rootProject.name = 'shared'\n")
        put(library, "src/main/java/example/Provider.java", provider.format("", """
            @javax.annotation.Generated("tool")
            public static Object exported(net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag) { return net.minecraft.data.recipes.RecipeProvider.has(tag); }
        """).replace("class Provider", "public class Provider"))
        val published = run(library, api)
        assertTrue(published.errors.isEmpty(), published.errors.joinToString())
        val manifest = library.resolve("src/main/resources/META-INF/modporter/datagen-contracts.json").readText()
        assertTrue(Regex(""""owner"\s*:\s*"example\.Provider"[\s\S]*"method"\s*:\s*"exported"[\s\S]*"kind"\s*:\s*"lookupParameter"""").containsMatchIn(manifest), manifest)

        // A static initializer has no data run's lookup, and a runtime caller is no data run either: both fail closed.
        put(source, "src/main/java/example/Provider.java", provider.format("", ""))
        put(source, "src/main/java/example/Unlocks.java", """
            package example;
            class Unlocks {
                static final Object EARLY = net.minecraft.data.recipes.RecipeProvider.has((net.minecraft.world.level.ItemLike) null);
                static Object late(net.minecraft.world.level.ItemLike item) { return net.minecraft.data.recipes.RecipeProvider.has(item); }
                static void tick() { late(null); }
            }
        """)
        put(source, "src/main/java/example/Ticker.java", """
            package example;
            class Ticker { @net.neoforged.bus.api.SubscribeEvent void tick(Object event) { Unlocks.tick(); } }
        """)
        val refused = run(source, api)
        assertTrue(refused.errors.any { "1.21.1 static RecipeProvider#has" in it && "static field Unlocks.EARLY" in it }, refused.errors.joinToString())
        assertTrue(refused.errors.any { "Item lookup needed outside the data run" in it && "example.Unlocks.late" in it }, refused.errors.joinToString())
    }

    @Test fun `tag ingredients built in a level read the runtime item registry`() {
        val source = temp.resolve("world").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("world-api")
        common.forEach { (path, value) -> put(api, path, value) }
        put(api, "net/minecraft/world/item/crafting/Ingredient.java", """
            package net.minecraft.world.item.crafting;
            public class Ingredient { public static Ingredient of(net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag) { return null; } }
        """)
        put(api, "net/minecraft/tags/ItemTags.java", """
            package net.minecraft.tags;
            public final class ItemTags { public static final TagKey<net.minecraft.world.item.Item> WOOL = null; }
        """)
        put(api, "net/minecraft/world/entity/Entity.java", "package net.minecraft.world.entity; public abstract class Entity {}")
        put(api, "net/minecraft/world/entity/Mob.java", "package net.minecraft.world.entity; public abstract class Mob extends Entity { protected void registerGoals() {} }")
        put(source, "src/main/java/example/Tags.java", """
            package example;
            public class Tags { public static final net.minecraft.tags.TagKey<net.minecraft.world.item.Item> SAND = null; }
        """)
        // A vanilla tag the 26.1.2 vanilla data pack defines, built by an entity callback.
        val ram = put(source, "src/main/java/example/Ram.java", """
            package example;
            import net.minecraft.tags.ItemTags;
            import net.minecraft.world.item.crafting.Ingredient;
            class Ram extends net.minecraft.world.entity.Mob {
                @Override protected void registerGoals() { Object tempt = Ingredient.of(ItemTags.WOOL); }
            }
        """)
        val accepted = run(source, api)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.joinToString())
        assertTrue(ram.readText().contains("Ingredient.of(net.minecraft.core.registries.BuiltInRegistries.ITEM.getOrThrow(ItemTags.WOOL))"), ram.readText())
        assertTrue(accepted.notes.any { it.section == "Runtime tag ingredients" && "#minecraft:wool" in it.text }, accepted.notes.joinToString { it.text })

        // A tag no data load is proven to define fails closed even in a level.
        put(source, "src/main/java/example/Ram.java", """
            package example;
            import net.minecraft.world.item.crafting.Ingredient;
            class Ram extends net.minecraft.world.entity.Mob {
                @Override protected void registerGoals() { Object tempt = Ingredient.of(Tags.SAND); }
            }
        """)
        val refused = run(source, api)
        assertTrue(refused.errors.any { "is constructed in a level" in it && "not proven defined" in it }, refused.errors.joinToString())

        // In-world Ingredient.fromValues(Stream.of(new TagValue(...))) binds against BuiltInRegistries.ITEM when every tag is proven defined.
        put(api, "net/minecraft/world/item/crafting/Ingredient.java", """
            package net.minecraft.world.item.crafting;
            public class Ingredient {
                public interface Value {}
                public record TagValue(net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag) implements Value {}
                public static Ingredient of(net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag) { return null; }
                public static Ingredient fromValues(java.util.stream.Stream<? extends Value> values) { return null; }
            }
        """)
        val goat = put(source, "src/main/java/example/Ram.java", """
            package example;
            import java.util.stream.Stream;
            import net.minecraft.tags.ItemTags;
            import net.minecraft.world.item.crafting.Ingredient;
            class Ram extends net.minecraft.world.entity.Mob {
                @Override protected void registerGoals() {
                    Object tempt = Ingredient.fromValues(Stream.of(new Ingredient.TagValue(ItemTags.WOOL)));
                }
            }
        """)
        val setup = put(source, "src/main/java/example/Setup.java", """
            package example;
            import net.minecraft.tags.ItemTags;
            import net.minecraft.world.item.crafting.Ingredient;
            class Setup {
                static Ingredient repair;
                static void init() { repair = Ingredient.of(ItemTags.WOOL); }
                @net.neoforged.bus.api.SubscribeEvent static void onSetup(Object event) { init(); }
            }
        """)
        val acceptedFromValues = run(source, api)
        assertTrue(acceptedFromValues.errors.isEmpty(), acceptedFromValues.errors.joinToString())
        assertTrue(setup.readText().contains("LegacyIngredientTag(ItemTags.WOOL)"), setup.readText())
        assertTrue(acceptedFromValues.notes.any { "Ingredient.fromValues" in it.text && "#minecraft:wool" in it.text },
            acceptedFromValues.notes.joinToString { it.text })

        // Unproven tag inside in-world fromValues still fails closed.
        val badSource = temp.resolve("world-fromvalues-refused").createDirectories()
        put(badSource, "gradle.properties", "mod_id=example\n")
        put(badSource, "src/main/java/example/Tags.java", """
            package example;
            public class Tags { public static final net.minecraft.tags.TagKey<net.minecraft.world.item.Item> SAND = null; }
        """)
        put(badSource, "src/main/java/example/Ram.java", """
            package example;
            import java.util.stream.Stream;
            import net.minecraft.world.item.crafting.Ingredient;
            class Ram extends net.minecraft.world.entity.Mob {
                @Override protected void registerGoals() {
                    Object tempt = Ingredient.fromValues(Stream.of(new Ingredient.TagValue(Tags.SAND)));
                }
            }
        """)
        val refusedFromValues = run(badSource, api)
        assertTrue(refusedFromValues.errors.any { "not proven defined" in it }, refusedFromValues.errors.joinToString())
    }

    @Test fun `air item stacks in datagen constructors and curried dual-callable stack helpers compile cleanly`() {
        val source = temp.resolve("air-and-curried").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("air-api")
        common.forEach { (path, value) -> put(api, path, value) }
        put(api, "net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item implements net.minecraft.world.level.ItemLike {}")
        put(api, "net/minecraft/world/item/Items.java", """
            package net.minecraft.world.item;
            public final class Items {
                public static final Item AIR = null;
                public static final Item BLACK_BANNER = null;
            }
        """)
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public class ItemStack {
                public ItemStack(net.minecraft.world.level.ItemLike item) {}
                public ItemStack(net.minecraft.world.level.ItemLike item, int count) {}
                public static boolean isSameItemSameComponents(ItemStack a, ItemStack b) { return false; }
            }
        """)
        put(api, "net/minecraft/core/RegistryAccess.java", """
            package net.minecraft.core;
            public interface RegistryAccess extends HolderLookup.Provider {}
        """)
        put(api, "net/neoforged/neoforge/common/data/AdvancementProvider.java", """
            package net.neoforged.neoforge.common.data;
            public class AdvancementProvider {
                public interface AdvancementGenerator {
                    void generate(net.minecraft.core.HolderLookup.Provider registries, java.util.function.Consumer<Object> saver, ExistingFileHelper helper);
                }
            }
        """)
        put(api, "net/neoforged/neoforge/common/data/ExistingFileHelper.java", "package net.neoforged.neoforge.common.data; public class ExistingFileHelper {}")
        put(api, "example/lib/MenuRegistry.java", """
            package example.lib;
            public class MenuRegistry {
                public static void register(java.util.function.Function<net.minecraft.core.RegistryAccess, java.util.function.Predicate<net.minecraft.world.item.ItemStack>> fn, String key) {}
            }
        """)
        put(api, "example/lib/RuntimeHook.java", """
            package example.lib;
            public interface RuntimeHook {
                void onClient();
            }
        """)
        val airRecipe = put(source, "src/main/java/example/AirRecipe.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class AirRecipe {
                public final ItemStack empty;
                public AirRecipe(int count) { this.empty = new ItemStack(Items.AIR, count); }
                public static AirRecipe fromRef(java.util.function.IntFunction<AirRecipe> fn) { return fn.apply(1); }
                public static AirRecipe make() { return fromRef(AirRecipe::new); }
            }
        """)
        val helper = put(source, "src/main/java/example/HelperItems.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public class HelperItems {
                public static ItemStack makeBanner(Object lookup) {
                    return new ItemStack(Items.BLACK_BANNER);
                }
            }
        """)
        val client = put(source, "src/main/java/example/ClientHooks.java", """
            package example;
            public class ClientHooks implements example.lib.RuntimeHook {
                private static void init() {
                    example.lib.MenuRegistry.register(reg -> stack -> net.minecraft.world.item.ItemStack.isSameItemSameComponents(stack, HelperItems.makeBanner(reg)), "k");
                }
                @Override public void onClient() {
                    init();
                    HelperItems.makeBanner("plain");
                }
            }
        """)
        val adv = put(source, "src/main/java/example/AdvData.java", """
            package example;
            public class AdvData implements net.neoforged.neoforge.common.data.AdvancementProvider.AdvancementGenerator {
                @Override public void generate(net.minecraft.core.HolderLookup.Provider registries, java.util.function.Consumer<Object> saver,
                        net.neoforged.neoforge.common.data.ExistingFileHelper helper) {
                    AirRecipe.make();
                    HelperItems.makeBanner(null);
                }
            }
        """)
        val accepted = run(source, api)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.joinToString())
        assertTrue(airRecipe.readText().contains("AirRecipe::new"), airRecipe.readText())
        assertFalse(airRecipe.readText().contains("HolderLookup.Provider"), airRecipe.readText())
        val helperText = helper.readText()
        assertTrue(helperText.contains("makeBanner(net.minecraft.core.HolderLookup.Provider modporterItems, Object lookup)"), helperText)
        assertTrue(helperText.contains("LegacyDatagenDefaults.stack(modporterItems, Items.BLACK_BANNER, 1)"), helperText)
        assertTrue(helperText.contains("return makeBanner((net.minecraft.core.HolderLookup.Provider) null, lookup);"), helperText)
        val clientText = client.readText()
        assertFalse(clientText.contains("HolderLookup.Provider"), clientText)
        assertTrue(clientText.contains("HelperItems.makeBanner(reg)"), clientText)
        assertTrue(clientText.contains("HelperItems.makeBanner(\"plain\")"), clientText)
        assertTrue(adv.readText().contains("HelperItems.makeBanner(registries, null)"), adv.readText())
    }

    @Test fun `datagen stacks in override methods of data-only recipe builders thread through constructors into a final field`() {
        val source = temp.resolve("override-builder").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("override-builder-api")
        common.forEach { (path, value) -> put(api, path, value) }
        put(api, "net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item implements net.minecraft.world.level.ItemLike {}")
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public class ItemStack {
                public ItemStack(net.minecraft.world.level.ItemLike item) {}
            }
        """)
        val builder = put(source, "src/main/java/example/CustomCookingBuilder.java", """
            package example;
            import net.minecraft.data.recipes.RecipeBuilder;
            import net.minecraft.data.recipes.RecipeOutput;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.ItemLike;
            public class CustomCookingBuilder implements RecipeBuilder {
                private final Item result;
                public CustomCookingBuilder(ItemLike result) { this.result = (Item) result; }
                public static CustomCookingBuilder generic(ItemLike result) { return new CustomCookingBuilder(result); }
                @Override public RecipeBuilder unlockedBy(String name, net.minecraft.advancements.Criterion<?> criterion) { return this; }
                @Override public void save(RecipeOutput output, ResourceLocation id) {
                    ItemStack stack = new ItemStack(this.result);
                    output.accept(id, null, null);
                }
            }
        """)
        val recipes = put(source, "src/main/java/example/Recipes.java", """
            package example;
            import net.minecraft.data.recipes.*;
            class Recipes extends RecipeProvider {
                Recipes(net.minecraft.data.PackOutput output, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> registries) { super(output, registries); }
                @Override protected void buildRecipes(RecipeOutput output) {
                    CustomCookingBuilder.generic(null).save(output);
                }
            }
        """)
        val accepted = run(source, api)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.joinToString())
        val builderText = builder.readText()
        assertTrue(builderText.contains("private final net.minecraft.core.HolderLookup.Provider modporterRegistries;"), builderText)
        assertTrue(builderText.contains("public CustomCookingBuilder(net.minecraft.core.HolderLookup.Provider modporterRegistries, ItemLike result)"), builderText)
        assertTrue(builderText.contains("this.modporterRegistries = modporterRegistries;"), builderText)
        assertTrue(builderText.contains("generic(net.minecraft.core.HolderLookup.Provider modporterItems, ItemLike result)"), builderText)
        assertTrue(builderText.contains("@Override public void save(RecipeOutput output, Identifier id)"), builderText)
        assertTrue(builderText.contains("LegacyDatagenDefaults.stack(this.modporterRegistries, this.result, 1)"), builderText)
        assertTrue(recipes.readText().contains("CustomCookingBuilder.generic(this.registries, null).save(output)"), recipes.readText())
    }

    @Test fun `model builders generate element rotation, face rotation, transforms, and face light mixins on emissivity`() {
        val source = temp.resolve("emissive-builders").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("emissive-api")
        common.forEach { (path, value) -> put(api, path, value) }
        mapOf(
            "net/minecraft/core/Direction.java" to "package net.minecraft.core; public enum Direction { NORTH, SOUTH, EAST, WEST, UP, DOWN; public enum Axis { X, Y, Z } }",
            "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block {}",
            "net/neoforged/neoforge/common/data/ExistingFileHelper.java" to "package net.neoforged.neoforge.common.data; public class ExistingFileHelper {}",
            "net/neoforged/neoforge/client/model/generators/ModelFile.java" to "package net.neoforged.neoforge.client.model.generators; public abstract class ModelFile {}",
            "net/neoforged/neoforge/client/model/generators/ModelBuilder.java" to """
                package net.neoforged.neoforge.client.model.generators;
                public class ModelBuilder<T extends ModelBuilder<T>> extends ModelFile {
                    public enum FaceRotation { ZERO, CLOCKWISE_90, UPSIDE_DOWN, COUNTERCLOCKWISE_90 }
                    public ElementBuilder element() { return null; }
                    public class ElementBuilder {
                        public ElementBuilder from(float x, float y, float z) { return this; }
                        public ElementBuilder to(float x, float y, float z) { return this; }
                        public ElementBuilder emissivity(int b, int s) { return this; }
                        public ElementBuilder allFaces(java.util.function.BiConsumer<net.minecraft.core.Direction, FaceBuilder> a) { return this; }
                        public T end() { return null; }
                        public class FaceBuilder {
                            public FaceBuilder texture(String t) { return this; }
                            public FaceBuilder rotation(FaceRotation r) { return this; }
                            public FaceBuilder emissivity(int b, int s) { return this; }
                            public ElementBuilder end() { return ElementBuilder.this; }
                        }
                    }
                }
            """,
            "net/neoforged/neoforge/client/model/generators/BlockModelBuilder.java" to """
                package net.neoforged.neoforge.client.model.generators;
                public class BlockModelBuilder extends ModelBuilder<BlockModelBuilder> {}
            """,
            "net/neoforged/neoforge/client/model/generators/BlockModelProvider.java" to """
                package net.neoforged.neoforge.client.model.generators;
                public abstract class BlockModelProvider {
                    public BlockModelBuilder getBuilder(String name) { return null; }
                }
            """,
            "net/neoforged/neoforge/client/model/generators/BlockStateProvider.java" to """
                package net.neoforged.neoforge.client.model.generators;
                public abstract class BlockStateProvider implements net.minecraft.data.DataProvider {
                    public BlockStateProvider(net.minecraft.data.PackOutput output, String modid, net.neoforged.neoforge.common.data.ExistingFileHelper helper) {}
                    protected abstract void registerStatesAndModels();
                    public BlockModelProvider models() { return null; }
                }
            """
        ).forEach { (path, value) -> put(api, path, value) }
        put(source, "src/main/java/example/EmissiveStates.java", """
            package example;
            import net.minecraft.data.PackOutput;
            import net.neoforged.neoforge.client.model.generators.BlockStateProvider;
            import net.neoforged.neoforge.client.model.generators.ModelBuilder;
            import net.neoforged.neoforge.common.data.ExistingFileHelper;
            class EmissiveStates extends BlockStateProvider {
                EmissiveStates(PackOutput output, ExistingFileHelper helper) { super(output, "example", helper); }
                @Override protected void registerStatesAndModels() {
                    models().getBuilder("glow").element().from(0, 0, 0).to(16, 16, 16)
                        .allFaces((dir, f) -> f.texture("#all").rotation(ModelBuilder.FaceRotation.CLOCKWISE_90).emissivity(10, 0))
                        .end();
                }
            }
        """)
        val accepted = run(source, api)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.joinToString())
        val datagenDir = source.resolve("src/main/java/com/modporter/generated/example/v2612/datagen")
        val elementText = datagenDir.resolve("ElementBuilder.java").readText()
        assertTrue(elementText.contains("private static final boolean FACE_LIGHT_MIXINS = true;"), elementText)
        assertTrue(elementText.contains("modporter_block_light"), elementText)
        assertTrue(elementText.contains("public ElementBuilder<T> allFaces("), elementText)
        assertTrue(elementText.contains("public FaceBuilder rotation(ModelBuilder.FaceRotation rot)"), elementText)
        val modelBuilderText = datagenDir.resolve("ModelBuilder.java").readText()
        assertTrue(modelBuilderText.contains("public enum FaceRotation"), modelBuilderText)
        assertTrue(modelBuilderText.contains("public TransformsBuilder transforms()"), modelBuilderText)
        val mixinDir = source.resolve("src/main/java/com/modporter/generated/example/v2612/mixin")
        assertTrue(mixinDir.resolve("LegacyQuadLightMixin.java").exists())
        assertTrue(mixinDir.resolve("LegacyCuboidFaceLightMixin.java").exists())
        assertTrue(mixinDir.resolve("LegacyElementFaceLightMixin.java").exists())
        assertTrue(mixinDir.resolve("LegacyItemLayerFaceLightMixin.java").exists())
    }

    @Test fun `item layer builder renderType activates force_translucent mixin and flag`() {
        val source = temp.resolve("item-layer-rt-datagen").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        put(source, "src/main/resources/META-INF/neoforge.mods.toml", """
            modLoader="javafml"
            loaderVersion="[4,)"
            license="MIT"
            [[mods]]
            modId="example"
            version="1.0"
        """.trimIndent())
        val api = temp.resolve("item-layer-rt-datagen-api")
        common.forEach { (path, value) -> put(api, path, value) }
        mapOf(
            "net/neoforged/neoforge/common/data/ExistingFileHelper.java" to "package net.neoforged.neoforge.common.data; public class ExistingFileHelper {}",
            "net/neoforged/neoforge/client/model/generators/ModelFile.java" to "package net.neoforged.neoforge.client.model.generators; public abstract class ModelFile {}",
            "net/neoforged/neoforge/client/model/generators/ModelBuilder.java" to """
                package net.neoforged.neoforge.client.model.generators;
                public class ModelBuilder<T extends ModelBuilder<T>> extends ModelFile {
                    public net.neoforged.neoforge.client.model.generators.loaders.ItemLayerModelBuilder<T> customLoader(
                        java.util.function.BiFunction<T, net.neoforged.neoforge.common.data.ExistingFileHelper,
                            net.neoforged.neoforge.client.model.generators.loaders.ItemLayerModelBuilder<T>> factory) { return null; }
                }
            """,
            "net/neoforged/neoforge/client/model/generators/ItemModelBuilder.java" to """
                package net.neoforged.neoforge.client.model.generators;
                public class ItemModelBuilder extends ModelBuilder<ItemModelBuilder> {}
            """,
            "net/neoforged/neoforge/client/model/generators/ItemModelProvider.java" to """
                package net.neoforged.neoforge.client.model.generators;
                public abstract class ItemModelProvider implements net.minecraft.data.DataProvider {
                    public ItemModelProvider(net.minecraft.data.PackOutput output, String modid, net.neoforged.neoforge.common.data.ExistingFileHelper helper) {}
                    protected abstract void registerModels();
                    public ItemModelBuilder basicItem(net.minecraft.resources.ResourceLocation item) { return null; }
                }
            """,
            "net/neoforged/neoforge/client/model/generators/loaders/ItemLayerModelBuilder.java" to """
                package net.neoforged.neoforge.client.model.generators.loaders;
                public class ItemLayerModelBuilder<T extends net.neoforged.neoforge.client.model.generators.ModelBuilder<T>> {
                    public ItemLayerModelBuilder<T> renderType(String renderType, int... layers) { return this; }
                    public T end() { return null; }
                }
            """
        ).forEach { (path, value) -> put(api, path, value) }
        put(source, "src/main/java/example/GlowItems.java", """
            package example;
            import net.minecraft.data.PackOutput;
            import net.minecraft.resources.ResourceLocation;
            import net.neoforged.neoforge.client.model.generators.ItemModelProvider;
            import net.neoforged.neoforge.client.model.generators.loaders.ItemLayerModelBuilder;
            import net.neoforged.neoforge.common.data.ExistingFileHelper;
            class GlowItems extends ItemModelProvider {
                GlowItems(PackOutput output, ExistingFileHelper helper) { super(output, "example", helper); }
                @Override protected void registerModels() {
                    basicItem(ResourceLocation.parse("example:glow"))
                        .customLoader((b, h) -> null)
                        .renderType("minecraft:translucent", 0)
                        .end();
                }
            }
        """)
        val accepted = run(source, api)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.joinToString())
        val builderText = source.resolve("src/main/java/com/modporter/generated/example/v2612/datagen/ItemLayerModelBuilder.java").readText()
        assertTrue(builderText.contains("private static final boolean ITEM_LAYER_TRANSLUCENT_MIXIN = true;"), builderText)
        assertTrue(builderText.contains("material.addProperty(\"force_translucent\", true);"), builderText)
        val mixinFile = source.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyItemLayerForceTranslucentMixin.java")
        assertTrue(mixinFile.exists())
        assertTrue(mixinFile.readText().contains("material.forceTranslucent()"))
    }

    @Test fun `datagen inline lookup provider exempts delegating recipe builders and routes datagen crafting remainders through LegacyDatagenDefaults`() {
        val source = temp.resolve("datagen-remainders").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("datagen-remainders-api")
        common.forEach { (path, value) -> put(api, path, value) }
        mapOf(
            "net/minecraft/world/item/Item.java" to """
                package net.minecraft.world.item;
                public class Item implements net.minecraft.world.level.ItemLike {
                    public Item asItem() { return this; }
                }
            """,
            "net/minecraft/world/item/ItemStack.java" to """
                package net.minecraft.world.item;
                public final class ItemStack {
                    public static final ItemStack EMPTY = new ItemStack();
                    public ItemStack() {}
                    public ItemStack(net.minecraft.world.level.ItemLike item, int count) {}
                    public boolean isEmpty() { return false; }
                    public ItemStack getCraftingRemainingItem() { return EMPTY; }
                }
            """,
            "net/neoforged/bus/api/Event.java" to "package net.neoforged.bus.api; public class Event {}",
            "net/neoforged/bus/api/SubscribeEvent.java" to "package net.neoforged.bus.api; public @interface SubscribeEvent {}",
            "net/neoforged/fml/event/IModBusEvent.java" to "package net.neoforged.fml.event; public interface IModBusEvent {}",
            "net/neoforged/neoforge/data/event/GatherDataEvent.java" to """
                package net.neoforged.neoforge.data.event;
                public class GatherDataEvent extends net.neoforged.bus.api.Event implements net.neoforged.fml.event.IModBusEvent {
                    public net.minecraft.data.DataGenerator getGenerator() { return null; }
                    public java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> getLookupProvider() { return null; }
                    public boolean includeServer() { return true; }
                }
            """,
            "net/neoforged/neoforge/common/data/DatapackBuiltinEntriesProvider.java" to """
                package net.neoforged.neoforge.common.data;
                public class DatapackBuiltinEntriesProvider implements net.minecraft.data.DataProvider {
                    public DatapackBuiltinEntriesProvider(net.minecraft.data.PackOutput output,
                        java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> registries,
                        Object builder, java.util.Set<String> modIds) {}
                    public java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> getRegistryProvider() { return null; }
                }
            """
        ).forEach { (path, value) -> put(api, path, value) }

        val customRecipe = put(source, "src/main/java/example/CustomRecipe.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Recipe;
            public class CustomRecipe implements Recipe<Object> {
                private final ItemStack container;
                public CustomRecipe(ItemStack output, ItemStack container) {
                    if (!container.isEmpty()) {
                        this.container = container;
                    } else if (!output.getCraftingRemainingItem().isEmpty()) {
                        this.container = output.getCraftingRemainingItem();
                    } else {
                        this.container = ItemStack.EMPTY;
                    }
                }
            }
        """)
        val builder = put(source, "src/main/java/example/CustomBuilder.java", """
            package example;
            import net.minecraft.advancements.Criterion;
            import net.minecraft.data.recipes.RecipeBuilder;
            import net.minecraft.data.recipes.RecipeOutput;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.ItemLike;
            public class CustomBuilder implements RecipeBuilder {
                private final ItemStack stack;
                public CustomBuilder(ItemLike result, int count) {
                    this(new ItemStack(result, count));
                }
                public CustomBuilder(ItemStack stack) {
                    this.stack = stack;
                }
                @Override public RecipeBuilder unlockedBy(String name, Criterion<?> criterion) { return this; }
                @Override public void save(RecipeOutput output, ResourceLocation id) {
                    output.accept(id, new CustomRecipe(this.stack, ItemStack.EMPTY), null);
                }
            }
        """)
        val recipes = put(source, "src/main/java/example/Recipes.java", """
            package example;
            import net.minecraft.data.PackOutput;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.data.recipes.RecipeOutput;
            import net.minecraft.data.recipes.RecipeProvider;
            import net.minecraft.resources.ResourceLocation;
            import java.util.concurrent.CompletableFuture;
            public class Recipes extends RecipeProvider {
                public Recipes(PackOutput output, CompletableFuture<HolderLookup.Provider> registries) { super(output, registries); }
                @Override protected void buildRecipes(RecipeOutput output) {
                    new CustomBuilder(null, 1).save(output, ResourceLocation.parse("example:dish"));
                }
            }
        """)
        val dataGen = put(source, "src/main/java/example/DataGen.java", """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.data.DataGenerator;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.neoforge.common.data.DatapackBuiltinEntriesProvider;
            import net.neoforged.neoforge.data.event.GatherDataEvent;
            import java.util.Set;
            import java.util.concurrent.CompletableFuture;
            public class DataGen {
                @SubscribeEvent
                public static void gatherData(GatherDataEvent event) {
                    DataGenerator generator = event.getGenerator();
                    DatapackBuiltinEntriesProvider datapack = new DatapackBuiltinEntriesProvider(generator.getPackOutput(), event.getLookupProvider(), null, Set.of("example"));
                    CompletableFuture<HolderLookup.Provider> lookupProvider = datapack.getRegistryProvider();
                    generator.addProvider(event.includeServer(), new Recipes(generator.getPackOutput(), lookupProvider));
                }
            }
        """)
        val runtimeOnly = put(source, "src/main/java/example/RuntimeOnly.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            public class RuntimeOnly {
                public ItemStack remainderOf(ItemStack stack) {
                    return stack.getCraftingRemainingItem();
                }
            }
        """)

        val accepted = run(source, api)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.joinToString("\n"))

        val recipeText = customRecipe.readText()
        assertTrue(recipeText.contains("LegacyDatagenDefaults.createTemplate(output.getCraftingRemainder())"), recipeText)
        assertFalse(recipeText.contains("ItemStackTemplate::create"), recipeText)

        val builderText = builder.readText()
        assertTrue(builderText.contains("LegacyDatagenDefaults.stack(modporterRegistries, result, count)"), builderText)

        val gatherText = dataGen.readText()
        assertTrue(gatherText.contains("LegacyDatagenDefaults.registerFallback(lookupProvider);"), gatherText)

        val runtimeText = runtimeOnly.readText()
        assertTrue(runtimeText.contains("ItemStackTemplate::create"), runtimeText)
        assertFalse(runtimeText.contains("LegacyDatagenDefaults.createTemplate"), runtimeText)

        val defaults = source.resolve("src/main/java/com/modporter/generated/example/v2612/datagen/LegacyDatagenDefaults.java").readText()
        assertTrue(defaults.contains("public static ItemStack createTemplate("), defaults)
        assertTrue(defaults.contains("@net.neoforged.fml.common.EventBusSubscriber(modid = \"example\")"), defaults)
        assertTrue(defaults.contains("onAddServerReloadListeners(net.neoforged.neoforge.event.AddServerReloadListenersEvent event)"), defaults)
        assertTrue(defaults.contains("onDefaultDataComponentsBound(net.neoforged.neoforge.event.DefaultDataComponentsBoundEvent event)"), defaults)
        assertTrue(defaults.contains("HolderLookup.Provider reload = serverReloadRegistries;"), defaults)
    }

    @Test fun `library project emits LegacyDatagenDefaults without EventBusSubscriber`() {
        val source = temp.resolve("datagen-library-defaults").createDirectories()
        put(source, "settings.gradle", "rootProject.name = 'samplelib'\n")
        val api = temp.resolve("datagen-library-defaults-api")
        common.forEach { (path, value) -> put(api, path, value) }
        mapOf(
            "net/minecraft/world/item/Item.java" to """
                package net.minecraft.world.item;
                public class Item implements net.minecraft.world.level.ItemLike {
                    public Item asItem() { return this; }
                }
            """,
            "net/minecraft/world/item/ItemStack.java" to """
                package net.minecraft.world.item;
                public final class ItemStack {
                    public static final ItemStack EMPTY = new ItemStack();
                    public ItemStack() {}
                    public ItemStack(net.minecraft.world.level.ItemLike item, int count) {}
                    public boolean isEmpty() { return false; }
                    public ItemStack getCraftingRemainingItem() { return EMPTY; }
                }
            """
        ).forEach { (path, value) -> put(api, path, value) }
        put(source, "src/main/java/samplelib/CustomRecipe.java", """
            package samplelib;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Recipe;
            import net.minecraft.data.recipes.RecipeOutput;
            import net.minecraft.data.recipes.RecipeProvider;
            import net.minecraft.data.PackOutput;
            import net.minecraft.core.HolderLookup;
            import java.util.concurrent.CompletableFuture;
            public class CustomRecipe extends RecipeProvider {
                public CustomRecipe(PackOutput output, CompletableFuture<HolderLookup.Provider> registries) { super(output, registries); }
                @Override protected void buildRecipes(RecipeOutput output) {
                    new ItemStack((net.minecraft.world.level.ItemLike) null, 1);
                }
            }
        """)

        val accepted = run(source, api)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.joinToString("\n"))
        val defaults = source.resolve("src/main/java/com/modporter/generated/samplelib/v2612/datagen/LegacyDatagenDefaults.java").readText()
        assertFalse(defaults.contains("@net.neoforged.fml.common.EventBusSubscriber"), defaults)
        assertFalse(defaults.contains("@SUBSCRIBER@"), defaults)
    }
}
