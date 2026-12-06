package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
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

class Neo2612BlockTagRenamesTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, path: String, text: String) = root.resolve(path).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }
    private fun context() = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
    private fun project(name: String) = temp.resolve(name).createDirectories().also { put(it, "gradle.properties", "mod_id=example\n") }
    private fun migrate(source: Path): com.modporter.core.pipeline.PassResult {
        val api = temp.resolve("api")
        mapOf(
            "net/minecraft/resources/ResourceLocation.java" to """
                package net.minecraft.resources;
                public class ResourceLocation { public static ResourceLocation parse(String id) { return null; }
                    public static ResourceLocation withDefaultNamespace(String path) { return null; }
                    public static ResourceLocation fromNamespaceAndPath(String namespace,String path) { return null; } }
            """,
            "net/minecraft/resources/ResourceKey.java" to "package net.minecraft.resources; public class ResourceKey<T> {}",
            "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block {}",
            "net/minecraft/core/Registry.java" to "package net.minecraft.core; public interface Registry<T> {}",
            "net/minecraft/core/registries/Registries.java" to """
                package net.minecraft.core.registries;
                public class Registries { public static final net.minecraft.resources.ResourceKey<net.minecraft.core.Registry<net.minecraft.world.level.block.Block>> BLOCK=null;
                    public static final net.minecraft.resources.ResourceKey<net.minecraft.core.Registry<String>> ITEM=null; }
            """,
            "net/minecraft/tags/TagKey.java" to """
                package net.minecraft.tags;
                public class TagKey<T> { public static <T> TagKey<T> create(net.minecraft.resources.ResourceKey<? extends net.minecraft.core.Registry<T>> registry,net.minecraft.resources.ResourceLocation id) { return null; } }
            """,
            "net/minecraft/tags/BlockTags.java" to """
                package net.minecraft.tags;
                public class BlockTags { public static final TagKey<net.minecraft.world.level.block.Block> BAMBOO_PLANTABLE_ON=null; }
            """
        ).forEach { (path,text) -> put(api,path,text) }
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api,config));solver.add(JavaParserTypeSolver(source.resolve("src/main/java"),config));solver.add(ReflectionTypeSolver())
        return Neo2612ApiTypesPass(context(),{config},{solver}).apply(source)
    }

    @Test fun `field imports bound references and typed block tag identifiers follow the same target key`() {
        val source=project("java")
        val file=put(source,"src/main/java/example/Tags.java","""
            package example;
            import net.minecraft.tags.BlockTags;
            import net.minecraft.tags.TagKey;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.core.registries.Registries;
            import static net.minecraft.tags.BlockTags.BAMBOO_PLANTABLE_ON;
            class Tags {
                BlockTags evaluated() { return null; }
                Object qualified = BlockTags.BAMBOO_PLANTABLE_ON;
                Object imported = BAMBOO_PLANTABLE_ON;
                Object instance() { return evaluated().BAMBOO_PLANTABLE_ON; }
                java.util.function.Supplier<String> reference = BlockTags.BAMBOO_PLANTABLE_ON::toString;
                Object direct = TagKey.create(Registries.BLOCK,ResourceLocation.parse("minecraft:bamboo_plantable_on"));
                Object path = TagKey.create(Registries.BLOCK,ResourceLocation.withDefaultNamespace("bamboo_plantable_on"));
                Object pair = TagKey.create(Registries.BLOCK,ResourceLocation.fromNamespaceAndPath("minecraft","bamboo_plantable_on"));
                Object item = TagKey.create(Registries.ITEM,ResourceLocation.parse("minecraft:bamboo_plantable_on"));
                String message = "minecraft:bamboo_plantable_on";
                Object custom = Other.BAMBOO_PLANTABLE_ON;
            }
            class Other { static final String BAMBOO_PLANTABLE_ON = "own"; }
        """)
        val result=migrate(source)
        assertTrue(result.errors.isEmpty(),result.errors.joinToString())
        val text=file.readText();StaticJavaParser.parse(text)
        assertTrue(text.contains("qualified = BlockTags.SUPPORTS_BAMBOO;"),text)
        assertTrue(text.contains("imported = net.minecraft.tags.BlockTags.SUPPORTS_BAMBOO;"),text)
        assertTrue(text.contains("evaluated().SUPPORTS_BAMBOO"),text)
        assertTrue(text.contains("BlockTags.SUPPORTS_BAMBOO::toString"),text)
        assertTrue(text.contains("Identifier.parse(\"minecraft:supports_bamboo\")"),text)
        assertTrue(text.contains("Identifier.withDefaultNamespace(\"supports_bamboo\")"),text)
        assertTrue(text.contains("Identifier.fromNamespaceAndPath(\"minecraft\",\"supports_bamboo\")"),text)
        assertTrue(text.contains("Registries.ITEM,Identifier.parse(\"minecraft:bamboo_plantable_on\")"),text)
        assertTrue(text.contains("String message = \"minecraft:bamboo_plantable_on\";"),text)
        assertTrue(text.contains("Other.BAMBOO_PLANTABLE_ON"),text)
        assertFalse(text.contains("import static"),text)
    }

    @Test fun `data definitions and block references move together retaining replace required and contributed values`() {
        val source=project("data")
        val old=put(source,"src/generated/resources/data/minecraft/tags/block/bamboo_plantable_on.json","""{"replace":true,"values":["minecraft:gold_block",{"id":"#example:soil","required":false}]}""")
        val reference=put(source,"src/main/resources/data/example/tags/block/soil.json","""{"values":["#bamboo_plantable_on","#minecraft:bamboo_plantable_on",{"id":"#minecraft:bamboo_plantable_on","required":false}]}""")
        val unrelated=put(source,"src/main/resources/data/example/application/note.json","unparsed application data { comments allowed by this application }")
        val unrelatedBefore=unrelated.readText()
        val item=put(source,"src/main/resources/data/example/tags/item/same_name.json","""{"values":["#minecraft:bamboo_plantable_on"]}""")
        val predicate=put(source,"src/main/resources/data/example/worldgen/placed_feature/test.json","""{"feature":"example:child","placement":[{"type":"minecraft:block_predicate_filter","predicate":{"type":"minecraft:matching_block_tag","tag":"minecraft:bamboo_plantable_on"}}]}""")
        val before=old.readText();val itemBefore=item.readText()
        val target=old.resolveSibling("supports_bamboo.json")
        val pass=Neo2612ResourcesPass(context());val dry=pass.analyze(source)
        assertTrue(dry.errors.isEmpty(),dry.errors.joinToString());assertEquals(before,old.readText());assertFalse(target.exists())
        val result=pass.apply(source);assertTrue(result.errors.isEmpty(),result.errors.joinToString())
        assertFalse(old.exists());assertTrue(target.exists())
        assertEquals(Json.parseToJsonElement(before),Json.parseToJsonElement(target.readText()))
        assertEquals(itemBefore,item.readText())
        assertEquals(unrelatedBefore,unrelated.readText())
        assertFalse(reference.readText().contains("bamboo_plantable_on"));assertTrue(reference.readText().contains("#minecraft:supports_bamboo"));assertTrue(reference.readText().contains("false"))
        assertFalse(predicate.readText().contains("bamboo_plantable_on"));assertTrue(predicate.readText().contains("minecraft:supports_bamboo"))
        val replay=pass.apply(source);assertTrue(replay.errors.isEmpty(),replay.errors.joinToString());assertTrue(replay.changes.isEmpty(),replay.changes.joinToString())
    }

    @Test fun `an existing target definition in either resource root refuses before moving or rewriting inputs`() {
        for (otherRoot in listOf("main","generated")) {
            val source=project("collision-$otherRoot")
            val old=put(source,"src/main/resources/data/minecraft/tags/block/bamboo_plantable_on.json","""{"values":["minecraft:gold_block"]}""")
            val target=put(source,"src/$otherRoot/resources/data/minecraft/tags/block/supports_bamboo.json","""{"values":["minecraft:diamond_block"]}""")
            val before=old.readText();val targetBefore=target.readText()
            val result=Neo2612ResourcesPass(context()).apply(source)
            assertTrue(result.errors.isNotEmpty());assertEquals(before,old.readText());assertEquals(targetBefore,target.readText())
        }
    }
}
