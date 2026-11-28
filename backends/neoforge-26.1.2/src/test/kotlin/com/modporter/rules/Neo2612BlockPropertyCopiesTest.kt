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
        import net.minecraft.world.level.material.MapColor;
        public class BlockBehaviour {
            public static class Properties {
                public MapColor color;
                public static Properties ofFullCopy(BlockBehaviour block) { return ofLegacyCopy(block); }
                public static Properties ofLegacyCopy(BlockBehaviour block) {
                    Properties properties=new Properties();
                    properties.color=block==net.minecraft.world.level.block.Blocks.WHEAT?MapColor.${if(target) "COLOR_YELLOW" else "PLANT"}:MapColor.OTHER;
                    return properties;
                }
                public Properties mapColor(MapColor color) { this.color=color;return this; }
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
        put(api,"net/minecraft/world/level/block/Blocks.java","package net.minecraft.world.level.block; public class Blocks { public static final net.minecraft.world.level.block.state.BlockBehaviour WHEAT=new net.minecraft.world.level.block.state.BlockBehaviour(),OTHER=new net.minecraft.world.level.block.state.BlockBehaviour(); }")
        val propertyApi=put(api,"net/minecraft/world/level/block/state/BlockBehaviour.java",properties(false))
        val file=put(source,"src/main/java/example/Copies.java","""
            package example;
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
                    if(Properties.ofFullCopy(Blocks.WHEAT).mapColor(MapColor.COLOR_YELLOW).color!=MapColor.COLOR_YELLOW)throw new AssertionError("explicit override");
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
        assertTrue(text.contains("LegacyBlockPropertyCopies::ofLegacyCopy"),text)
        assertTrue(text.contains("Other.ofFullCopy(Blocks.WHEAT)"),text)
        propertyApi.writeText(properties(true).trimIndent());verify(source,api,"after")
    }
}
