package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612BlockPropertyCopiesTest {
    @TempDir lateinit var temp:Path
    private fun put(root:Path,name:String,text:String)=root.resolve(name).also { it.parent.createDirectories();it.writeText(text.trimIndent()) }
    private fun properties(target:Boolean)="""
        package net.minecraft.world.level.block.state;
        import java.util.Optional;
        import net.minecraft.world.level.material.MapColor;
        public class BlockBehaviour {
            public Properties properties;
            public Optional<String> getLootTable() {
                if (properties != null && "fixed:empty".equals(properties.drops)) return Optional.empty();
                return Optional.of("minecraft:blocks/standing");
            }
            public static class Properties {
                public MapColor color;
                private String drops = "default";
                private String descriptionId = "default";
                public static Properties of() { return new Properties(); }
                public static Properties ofFullCopy(BlockBehaviour block) {
                    Properties properties = ofLegacyCopy(block);
                    if (${target}) {
                        properties.drops = block.properties.drops;
                        properties.descriptionId = block.properties.descriptionId;
                    } else if (block.getLootTable().isEmpty()) {
                        properties.drops = "fixed:empty";
                    }
                    return properties;
                }
                public static Properties ofLegacyCopy(BlockBehaviour block) {
                    Properties properties=new Properties();
                    properties.color=block==net.minecraft.world.level.block.Blocks.WHEAT?MapColor.${if(target) "COLOR_YELLOW" else "PLANT"}:MapColor.OTHER;
                    return properties;
                }
                public Properties mapColor(MapColor color) { this.color=color;return this; }
                public Properties noLootTable() { this.drops = "fixed:empty"; return this; }
                public Properties overrideLootTable(String value) { this.drops = value; return this; }
                public Properties overrideDescription(String value) { this.descriptionId = value; return this; }
                public String effectiveDrops() { return drops; }
                public String effectiveDescriptionId() { return descriptionId; }
            }
        }
    """
    private fun verify(source:Path,api:Path,id:String) {
        val classes=temp.resolve(id).createDirectories()
        val files=listOf(source.resolve("src/main/java"),api).flatMap { root->Files.walk(root).use { s->s.filter { it.extension=="java" }.toList() } }
        val diagnostics=java.io.ByteArrayOutputStream()
        assertEquals(0,javax.tools.ToolProvider.getSystemJavaCompiler().run(null,diagnostics,diagnostics,*(listOf("-encoding","UTF-8","-d",classes.toString())+files.map { it.toString() }).toTypedArray()),diagnostics.toString("UTF-8"))
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()),null).use { loader->loader.loadClass("example.Copies").getMethod("verify").invoke(null) }
    }
    @Test fun `copies retain source defaults dynamic selection qualifier order explicit setters and static factory references`() {
        val source=temp.resolve("source").createDirectories();put(source,"gradle.properties","mod_id=example\n")
        val api=temp.resolve("api")
        put(api,"net/minecraft/world/level/material/MapColor.java","package net.minecraft.world.level.material; public enum MapColor { PLANT,COLOR_YELLOW,OTHER }")
        put(api,"net/minecraft/world/level/block/Blocks.java","""
            package net.minecraft.world.level.block;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            public class Blocks {
                public static final BlockBehaviour WHEAT = block(BlockBehaviour.Properties.of());
                public static final BlockBehaviour OTHER = block(BlockBehaviour.Properties.of());
                public static final BlockBehaviour WALL_VARIANT = block(BlockBehaviour.Properties.of().overrideLootTable("fixed:minecraft:blocks/standing").overrideDescription("fixed:block.minecraft.standing"));
                public static final BlockBehaviour NO_LOOT = block(BlockBehaviour.Properties.of().noLootTable().overrideDescription("fixed:block.minecraft.no_loot"));
                private static BlockBehaviour block(BlockBehaviour.Properties p) { BlockBehaviour b = new BlockBehaviour(); b.properties = p; return b; }
            }
        """)
        val propertyApi=put(api,"net/minecraft/world/level/block/state/BlockBehaviour.java",properties(false))
        put(api,"net/minecraft/world/level/block/Block.java","package net.minecraft.world.level.block; public class Block extends net.minecraft.world.level.block.state.BlockBehaviour {}")
        val file=put(source,"src/main/java/example/Copies.java","""
            package example;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            import net.minecraft.world.level.block.state.BlockBehaviour.Properties;
            import net.minecraft.world.level.block.Blocks;
            import net.minecraft.world.level.material.MapColor;
            public class Copies {
                static String order="";
                static Properties qualifier(){order+="q";return null;}
                static BlockBehaviour selected(){order+="b";return Blocks.WHEAT;}
                static java.util.function.Function<BlockBehaviour,Properties> factory(){return Properties::ofLegacyCopy;}
                public static void verify() {
                    order="";
                    if(qualifier().ofFullCopy(selected()).color!=MapColor.PLANT || !order.equals("qb"))throw new AssertionError("qualifier/argument order/default");
                    if(Block.Properties.ofFullCopy(Blocks.WHEAT).color!=MapColor.PLANT)throw new AssertionError("inherited static member type");
                    if(net.minecraft.world.level.block.Block.Properties.ofFullCopy(Blocks.OTHER).color!=MapColor.OTHER)throw new AssertionError("qualified inherited static member type");
                    if(Properties.ofFullCopy(Blocks.WHEAT).mapColor(MapColor.COLOR_YELLOW).color!=MapColor.COLOR_YELLOW)throw new AssertionError("explicit override");
                    if(!Properties.ofFullCopy(Blocks.WALL_VARIANT).effectiveDrops().equals("default") || !Properties.ofFullCopy(Blocks.WALL_VARIANT).effectiveDescriptionId().equals("default"))throw new AssertionError("wallVariant leak");
                    if(!Properties.ofFullCopy(Blocks.NO_LOOT).effectiveDrops().equals("fixed:empty") || !Properties.ofFullCopy(Blocks.NO_LOOT).effectiveDescriptionId().equals("default"))throw new AssertionError("noLootTable copy");
                    Properties custom=Properties.ofFullCopy(Blocks.WALL_VARIANT).noLootTable().overrideDescription("custom");
                    if(!custom.effectiveDrops().equals("fixed:empty") || !custom.effectiveDescriptionId().equals("custom"))throw new AssertionError("explicit identity override");
                    if(factory().apply(Blocks.WHEAT).color!=MapColor.PLANT || factory().apply(Blocks.OTHER).color!=MapColor.OTHER)throw new AssertionError("method reference/dynamic argument");
                    if(Other.ofFullCopy(Blocks.WHEAT)!=17)throw new AssertionError("unrelated owner");
                }
            }
            class Other { static int ofFullCopy(BlockBehaviour block){return 17;} }
        """)
        verify(source,api,"before")
        val solver=CombinedTypeSolver();val config=ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api,config));solver.add(JavaParserTypeSolver(source.resolve("src/main/java"),config));solver.add(ReflectionTypeSolver())
        val context=MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge","1.21.1"),PlatformCoordinate("neoforge","26.1.2")),allowExperimental=true)
        val result=Neo2612ApiTypesPass(context,{config},{solver}).apply(source);assertTrue(result.errors.isEmpty(),result.errors.joinToString())
        val text=file.readText();StaticJavaParser.parse(text)
        assertTrue(text.contains("LegacyBlockPropertyCopies.ofFullCopy(qualifier(), selected())"),text)
        assertTrue(text.contains("LegacyBlockPropertyCopies.ofFullCopy(Blocks.WHEAT)"),text)
        assertTrue(text.contains("LegacyBlockPropertyCopies.ofFullCopy(Blocks.OTHER)"),text)
        assertTrue(text.contains("LegacyBlockPropertyCopies::ofLegacyCopy"),text)
        assertTrue(text.contains("Other.ofFullCopy(Blocks.WHEAT)"),text)
        propertyApi.writeText(properties(true).trimIndent());verify(source,api,"after")
    }
}
