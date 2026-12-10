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
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

class Neo2612PropertyContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, text: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }
    private fun migrate(body: String): Pair<com.modporter.core.pipeline.PassResult, Path> {
        val input = temp.resolve("input").createDirectories()
        put(input, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        put(api,"net/minecraft/core/Direction.java","package net.minecraft.core; public enum Direction { UP, DOWN }")
        put(api,"net/minecraft/world/level/block/state/properties/EnumProperty.java","package net.minecraft.world.level.block.state.properties; public class EnumProperty<T extends Enum<T>> {}")
        put(api,"net/minecraft/world/level/block/state/properties/DirectionProperty.java", """
            package net.minecraft.world.level.block.state.properties;
            import net.minecraft.core.Direction;
            public class DirectionProperty extends EnumProperty<Direction> {
                public static DirectionProperty create(String name) { return null; }
                public static DirectionProperty create(String name, java.util.function.Predicate<Direction> filter) { return null; }
                public static DirectionProperty create(String name, Direction... values) { return null; }
                public static DirectionProperty create(String name, java.util.Collection<Direction> values) { return null; }
            }
        """)
        val file=put(input,"src/main/java/example/Usage.java", """
            package example;
            import net.minecraft.core.Direction;
            import net.minecraft.world.level.block.state.properties.DirectionProperty;
            public class Usage { $body }
        """)
        val solver=CombinedTypeSolver()
        val config=ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api,config));solver.add(JavaParserTypeSolver(input.resolve("src/main/java"),config));solver.add(ReflectionTypeSolver())
        val context=MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge","1.21.1"),PlatformCoordinate("neoforge","26.1.2")),allowExperimental=true)
        return Neo2612ApiTypesPass(context,{config},{solver}).apply(input) to file
    }

    @Test fun `directional declarations and factory overloads retain direction type and single evaluation`() {
        val (result,file)=migrate("""
            static int evaluations;
            static java.util.Collection<Direction> values() { evaluations++; return java.util.List.of(Direction.UP,Direction.DOWN); }
            public static DirectionProperty facing=DirectionProperty.create("facing",values());
            static DirectionProperty duplicate() { return DirectionProperty.create("duplicate", java.util.List.of(Direction.UP,Direction.UP)); }
            DirectionProperty field;
            java.util.List<DirectionProperty> list;
            DirectionProperty identity(DirectionProperty value) { return value; }
        """.trimIndent())
        assertTrue(result.errors.isEmpty(),result.errors.joinToString())
        val output=file.readText()
        assertTrue(output.contains("EnumProperty<net.minecraft.core.Direction> field;"),output)
        assertTrue(output.contains("java.util.List<EnumProperty<net.minecraft.core.Direction>>"),output)
        val api=temp.resolve("target")
        put(api,"net/minecraft/core/Direction.java","package net.minecraft.core; public enum Direction { UP, DOWN }")
        put(api,"net/minecraft/world/level/block/state/properties/EnumProperty.java", """
            package net.minecraft.world.level.block.state.properties;
            public class EnumProperty<T extends Enum<T>> {
                public final java.util.List<T> values;
                private EnumProperty(java.util.List<T> values) {
                    if(new java.util.HashSet<>(values).size()!=values.size()) throw new IllegalArgumentException("duplicate property value");
                    this.values=values;
                }
                public static <T extends Enum<T>> EnumProperty<T> create(String name,Class<T> type,java.util.List<T> values) { return new EnumProperty<>(values); }
            }
        """)
        put(api,"example/Driver.java", """
            package example;
            public class Driver { public static void verify() {
                if(Usage.evaluations!=1 || !Usage.facing.values.equals(java.util.List.of(net.minecraft.core.Direction.UP,net.minecraft.core.Direction.DOWN))) throw new AssertionError("direction set or evaluation changed");
                boolean refused=false;try { Usage.duplicate(); } catch(IllegalArgumentException expected) { refused=true; }
                if(!refused) throw new AssertionError("duplicate values accepted");
            } }
        """)
        val files=Files.walk(api).use { it.filter { p->p.extension=="java" }.map { p->p.toString() }.toList() }+file.toString()
        val classes=temp.resolve("classes").createDirectories();val diagnostics=java.io.ByteArrayOutputStream()
        val code=assertNotNull(ToolProvider.getSystemJavaCompiler()).run(null,diagnostics,diagnostics,*(listOf("-d",classes.toString(),"-proc:none")+files).toTypedArray())
        assertEquals(0,code,diagnostics.toString())
        URLClassLoader(arrayOf(classes.toUri().toURL()),null).use { it.loadClass("example.Driver").getMethod("verify").invoke(null) }
    }

    @Test fun `specialized runtime identity is refused instead of widening the tested class`() {
        for (body in listOf("Class<?> identity() { return DirectionProperty.class; }",
                "Class<?> identity() { return DirectionProperty[].class; }",
                "Object identity(Object value) { return (DirectionProperty[])value; }")) {
            val (result,file)=migrate(body)
            assertTrue(result.errors.any { "runtime identity" in it },result.errors.joinToString())
            assertTrue(file.readText().contains("DirectionProperty"))
            assertFalse(file.readText().contains("EnumProperty"))
        }
    }

    @Test fun `render factory moves independently of its returned render type`() {
        val input=temp.resolve("render").createDirectories();val api=temp.resolve("render-api")
        put(input,"gradle.properties","mod_id=example\n")
        put(api,"net/minecraft/resources/ResourceLocation.java","package net.minecraft.resources; public class ResourceLocation {}")
        put(api,"net/minecraft/client/renderer/RenderType.java", """
            package net.minecraft.client.renderer;
            public class RenderType { public static RenderType entitySolid(net.minecraft.resources.ResourceLocation id) { return null; } }
        """)
        val file=put(input,"src/main/java/example/Render.java", """
            package example;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.resources.ResourceLocation;
            class Render { RenderType type(ResourceLocation id) { return RenderType.entitySolid(id); } }
        """)
        val solver=CombinedTypeSolver();val config=ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api,config));solver.add(JavaParserTypeSolver(input.resolve("src/main/java"),config));solver.add(ReflectionTypeSolver())
        val context=MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge","1.21.1"),PlatformCoordinate("neoforge","26.1.2")),allowExperimental=true)
        val result=Neo2612ApiTypesPass(context,{config},{solver}).apply(input)
        assertTrue(result.errors.isEmpty(),result.errors.joinToString())
        assertTrue(file.readText().contains("net.minecraft.client.renderer.rendertype.RenderTypes.entitySolid(id)"),file.readText())
        assertTrue(file.readText().contains("import net.minecraft.client.renderer.rendertype.RenderType;"))
    }
}
