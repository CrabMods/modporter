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

class Neo2612TagProviderContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, text: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }

    @Test fun `tag provider and inherited appender references preserve their registry types and copy dependency`() {
        val input=temp.resolve("input").createDirectories();val api=temp.resolve("api")
        put(input,"gradle.properties","mod_id=example\n")
        val definitions=mapOf(
            "net/minecraft/core/HolderLookup.java" to "package net.minecraft.core; public class HolderLookup { public interface Provider {} }",
            "net/minecraft/core/Registry.java" to "package net.minecraft.core; public interface Registry<T> {}",
            "net/minecraft/resources/ResourceKey.java" to "package net.minecraft.resources; public class ResourceKey<T> {}",
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public static ResourceLocation parse(String name) { return null; } }",
            "net/minecraft/tags/ItemTags.java" to "package net.minecraft.tags; public class ItemTags { public static String create(net.minecraft.resources.ResourceLocation id) { return null; } }",
            "net/minecraft/data/PackOutput.java" to "package net.minecraft.data; public class PackOutput {}",
            "net/minecraft/world/level/biome/Biome.java" to "package net.minecraft.world.level.biome; public class Biome {}",
            "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block {}",
            "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
            "net/neoforged/neoforge/common/data/ExistingFileHelper.java" to "package net.neoforged.neoforge.common.data; public class ExistingFileHelper {}",
            "net/minecraft/data/tags/TagsProvider.java" to """
                package net.minecraft.data.tags;
                public abstract class TagsProvider<T> {
                    public interface TagLookup<T> {}
                    public static class TagAppender<T> {}
                    public java.util.concurrent.CompletableFuture<TagLookup<T>> contentsGetter() { return null; }
                    protected abstract void addTags(net.minecraft.core.HolderLookup.Provider lookup);
                }
            """,
            "net/minecraft/data/tags/BiomeTagsProvider.java" to """
                package net.minecraft.data.tags;
                public abstract class BiomeTagsProvider extends TagsProvider<net.minecraft.world.level.biome.Biome> {
                    public BiomeTagsProvider(net.minecraft.data.PackOutput out,java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> lookup,String id,net.neoforged.neoforge.common.data.ExistingFileHelper helper) {}
                }
            """,
            "net/neoforged/neoforge/common/data/BlockTagsProvider.java" to """
                package net.neoforged.neoforge.common.data;
                public abstract class BlockTagsProvider extends net.minecraft.data.tags.TagsProvider<net.minecraft.world.level.block.Block> {
                    public BlockTagsProvider(net.minecraft.data.PackOutput out,java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> lookup,String id,ExistingFileHelper helper) {}
                }
            """,
            "net/minecraft/data/tags/ItemTagsProvider.java" to """
                package net.minecraft.data.tags;
                public abstract class ItemTagsProvider extends TagsProvider<net.minecraft.world.item.Item> {
                    public ItemTagsProvider(net.minecraft.data.PackOutput out,java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> lookup,
                        java.util.concurrent.CompletableFuture<TagsProvider.TagLookup<net.minecraft.world.level.block.Block>> blocks,String id,net.neoforged.neoforge.common.data.ExistingFileHelper helper) {}
                }
            """)
        definitions.forEach { (name,text)->put(api,name,text) }
        val file=put(input,"src/main/java/example/Providers.java", """
            package example;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.data.PackOutput;
            import net.minecraft.data.tags.ItemTagsProvider;
            import net.minecraft.data.tags.BiomeTagsProvider;
            import net.minecraft.world.level.biome.Biome;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.tags.ItemTags;
            import net.neoforged.neoforge.common.data.BlockTagsProvider;
            import net.neoforged.neoforge.common.data.ExistingFileHelper;
            class Items extends ItemTagsProvider {
                static final String GLASS = ItemTags.create(ResourceLocation.parse("forge:glass"));
                static final String PANES = ItemTags.create(ResourceLocation.parse("forge:glass_panes"));
                static final String BERRIES = ItemTags.create(ResourceLocation.parse("forge:berries"));
                Items(PackOutput out,CompletableFuture<HolderLookup.Provider> lookup,BlockTagsProvider blocks,String id,ExistingFileHelper helper) {
                    super(out,lookup,blocks.contentsGetter(),id,helper);
                }
                protected void addTags(HolderLookup.Provider lookup) {}
            }
            class Biomes extends BiomeTagsProvider {
                TagAppender<Biome> field;
                TagAppender<?> any;
                <T extends TagAppender<? extends Biome>> T identity(T appender) { return appender; }
                Biomes(PackOutput out,CompletableFuture<HolderLookup.Provider> lookup,String id,ExistingFileHelper helper) { super(out,lookup,id,helper); }
                protected void addTags(HolderLookup.Provider lookup) {}
            }
        """)
        val authored = """{"values":["minecraft:glass_pane"]}"""
        val authoredPanes = put(input, "src/main/resources/data/forge/tags/item/glass_panes.json", authored)
        val solver=CombinedTypeSolver();val config=ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api,config));solver.add(JavaParserTypeSolver(input.resolve("src/main/java"),config));solver.add(ReflectionTypeSolver())
        val context=MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge","1.21.1"),PlatformCoordinate("neoforge","26.1.2")),allowExperimental=true)
        val result=Neo2612ApiTypesPass(context,{config},{solver}).apply(input)
        assertTrue(result.errors.isEmpty(),result.errors.joinToString())
        val text=file.readText()
        assertTrue(text.contains("extends LegacyItemTagsProvider"),text)
        assertTrue(text.contains("super(out,lookup,blocks.contentsGetter(),id,helper)"),text)
        assertTrue(text.contains("super(out,lookup,id)"),text)
        assertTrue(text.contains("TagAppender<net.minecraft.resources.ResourceKey<Biome>, Biome>"),text)
        assertContains(text, "TagAppender<? extends net.minecraft.resources.ResourceKey<?>, ?> any")
        assertContains(text, "TagAppender<? extends net.minecraft.resources.ResourceKey<? extends Biome>, ? extends Biome>> T identity")
        val generated=input.resolve("src/main/java/com/modporter/generated/example/v2612/datagen/LegacyItemTagsProvider.java").readText()
        assertTrue(generated.contains("thenCombine(blockTags"))
        assertTrue(generated.contains("getRemoveEntries().forEach(to::remove)"))
        val fallbacks = input.resolve("src/modporter-retained/resources/data/forge/tags/item")
        assertContains(fallbacks.resolve("glass.json").readText(), "\"#c:glass_blocks\"")
        assertTrue(!fallbacks.resolve("glass_panes.json").exists() && !fallbacks.resolve("berries.json").exists())
        assertEquals(authored, authoredPanes.readText())
    }

    @Test fun `unpopulated recipe tag helper reference emits empty retained fallback tag while populated tag does not`() {
        val input = temp.resolve("recipe-fallback").createDirectories(); val api = temp.resolve("api-recipe")
        put(input, "gradle.properties", "mod_id=example\n")
        val definitions = mapOf(
            "net/minecraft/core/HolderLookup.java" to "package net.minecraft.core; public class HolderLookup { public interface Provider {} }",
            "net/minecraft/core/registries/Registries.java" to "package net.minecraft.core.registries; public class Registries { public static final String ITEM = \"item\"; }",
            "net/minecraft/resources/ResourceKey.java" to "package net.minecraft.resources; public class ResourceKey<T> {}",
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public static ResourceLocation fromNamespaceAndPath(String ns, String path) { return null; } }",
            "net/minecraft/tags/TagKey.java" to "package net.minecraft.tags; public class TagKey<T> { public static <T> TagKey<T> create(Object reg, net.minecraft.resources.ResourceLocation id) { return null; } }",
            "net/minecraft/tags/ItemTags.java" to "package net.minecraft.tags; public class ItemTags { public static TagKey<net.minecraft.world.item.Item> create(net.minecraft.resources.ResourceLocation id) { return null; } }",
            "net/minecraft/data/PackOutput.java" to "package net.minecraft.data; public class PackOutput {}",
            "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block {}",
            "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
            "net/neoforged/neoforge/common/data/ExistingFileHelper.java" to "package net.neoforged.neoforge.common.data; public class ExistingFileHelper {}",
            "net/minecraft/data/recipes/RecipeOutput.java" to "package net.minecraft.data.recipes; public interface RecipeOutput {}",
            "net/minecraft/data/recipes/RecipeProvider.java" to "package net.minecraft.data.recipes; public abstract class RecipeProvider { public RecipeProvider(net.minecraft.data.PackOutput out, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> lookup) {} protected abstract void buildRecipes(RecipeOutput output); }",
            "net/minecraft/data/tags/TagsProvider.java" to """
                package net.minecraft.data.tags;
                public abstract class TagsProvider<T> {
                    public interface TagLookup<T> {}
                    public static class TagAppender<T> {
                        public TagAppender<T> add(Object item) { return this; }
                    }
                    public TagAppender<T> tag(net.minecraft.tags.TagKey<T> key) { return new TagAppender<>(); }
                    protected abstract void addTags(net.minecraft.core.HolderLookup.Provider lookup);
                }
            """,
            "net/minecraft/data/tags/ItemTagsProvider.java" to """
                package net.minecraft.data.tags;
                public abstract class ItemTagsProvider extends TagsProvider<net.minecraft.world.item.Item> {
                    public ItemTagsProvider(net.minecraft.data.PackOutput out, java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> lookup,
                        java.util.concurrent.CompletableFuture<TagsProvider.TagLookup<net.minecraft.world.level.block.Block>> blocks, String id, net.neoforged.neoforge.common.data.ExistingFileHelper helper) {}
                }
            """
        )
        definitions.forEach { (name, text) -> put(api, name, text) }
        put(input, "src/main/java/example/ForgeTags.java", """
            package example;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.tags.ItemTags;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.item.Item;
            public class ForgeTags {
                public static final TagKey<Item> POPULATED = forgeItemTag("milk");
                public static final TagKey<Item> BERRIES = forgeItemTag("berries");
                private static TagKey<Item> forgeItemTag(String path) {
                    return ItemTags.create(ResourceLocation.fromNamespaceAndPath("forge", path));
                }
            }
        """)
        put(input, "src/main/java/example/MyItemTags.java", """
            package example;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.data.PackOutput;
            import net.minecraft.data.tags.ItemTagsProvider;
            import net.minecraft.data.tags.TagsProvider;
            import net.minecraft.world.level.block.Block;
            import net.neoforged.neoforge.common.data.ExistingFileHelper;
            class MyItemTags extends ItemTagsProvider {
                MyItemTags(PackOutput out, CompletableFuture<HolderLookup.Provider> lookup, CompletableFuture<TagsProvider.TagLookup<Block>> blocks, String id, ExistingFileHelper helper) {
                    super(out, lookup, blocks, id, helper);
                }
                protected void addTags(HolderLookup.Provider lookup) {
                    this.tag(ForgeTags.POPULATED);
                }
            }
        """)
        put(input, "src/main/java/example/MyRecipes.java", """
            package example;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.data.PackOutput;
            import net.minecraft.data.recipes.RecipeOutput;
            import net.minecraft.data.recipes.RecipeProvider;
            class MyRecipes extends RecipeProvider {
                MyRecipes(PackOutput out, CompletableFuture<HolderLookup.Provider> lookup) { super(out, lookup); }
                protected void buildRecipes(RecipeOutput output) {
                    Object a = ForgeTags.POPULATED;
                    Object b = ForgeTags.BERRIES;
                }
            }
        """)
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(input.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val result = Neo2612ApiTypesPass(context, { config }, { solver }).apply(input)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val fallbacks = input.resolve("src/modporter-retained/resources/data/forge/tags/item")
        assertTrue(fallbacks.resolve("berries.json").exists())
        assertContains(fallbacks.resolve("berries.json").readText(), "\"values\": []")
        assertFalse(fallbacks.resolve("milk.json").exists())
    }
}
