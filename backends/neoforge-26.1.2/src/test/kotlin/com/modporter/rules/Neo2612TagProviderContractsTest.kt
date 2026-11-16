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
            import net.neoforged.neoforge.common.data.BlockTagsProvider;
            import net.neoforged.neoforge.common.data.ExistingFileHelper;
            class Items extends ItemTagsProvider {
                Items(PackOutput out,CompletableFuture<HolderLookup.Provider> lookup,BlockTagsProvider blocks,String id,ExistingFileHelper helper) {
                    super(out,lookup,blocks.contentsGetter(),id,helper);
                }
                protected void addTags(HolderLookup.Provider lookup) {}
            }
            class Biomes extends BiomeTagsProvider {
                TagAppender<Biome> field;
                Biomes(PackOutput out,CompletableFuture<HolderLookup.Provider> lookup,String id,ExistingFileHelper helper) { super(out,lookup,id,helper); }
                protected void addTags(HolderLookup.Provider lookup) {}
            }
        """)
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
        val generated=input.resolve("src/main/java/com/modporter/generated/example/v2612/datagen/LegacyItemTagsProvider.java").readText()
        assertTrue(generated.contains("thenCombine(blockTags"))
        assertTrue(generated.contains("getRemoveEntries().forEach(to::remove)"))
    }
}
