package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612CameraNearPlaneContracts
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

class Neo2612CameraNearPlaneContractsTest {
    @TempDir lateinit var temp: Path

    private data class Bound(val units: List<CompilationUnit>, val types: CombinedTypeSolver)

    private fun put(root: Path, path: String, source: String) {
        root.resolve(path).also { it.parent.createDirectories() }.writeText(source.trimIndent())
    }

    private fun bind(name: String, sources: Map<String, String>): Bound {
        val root = temp.resolve(name).createDirectories()
        val api = root.resolve("api").createDirectories()
        api().forEach { (path, source) -> put(api, path, source) }
        sources.forEach { (path, source) -> put(root.resolve("src"), path, source) }
        val types = CombinedTypeSolver()
        val configuration = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(types))
        types.add(JavaParserTypeSolver(api, configuration))
        types.add(JavaParserTypeSolver(root.resolve("src"), configuration))
        types.add(ReflectionTypeSolver())
        val parser = JavaParser(configuration)
        return Bound(sources.keys.map { parser.parse(root.resolve("src/$it")).result.orElseThrow() }, types)
    }

    private fun oldCalls(bound: Bound): List<Pair<CompilationUnit, MethodCallExpr>> = bound.units.flatMap { unit ->
        unit.findAll(MethodCallExpr::class.java)
            .filter { it.nameAsString == "getNearPlane" && it.arguments.isEmpty() }
            .map { unit to it }
    }

    @Test fun `admits every immediate source point method and a discarded result`() {
        val bound = bind("valid", mapOf("example/Use.java" to """
            package example;
            import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
            class Use { void use(EntityRenderDispatcher d) {
                d.camera.getNearPlane();
                d.camera.getNearPlane().getTopLeft();
                d.camera.getNearPlane().getTopRight();
                d.camera.getNearPlane().getBottomLeft();
                d.camera.getNearPlane().getBottomRight();
                d.camera.getNearPlane().getPointOnPlane(1.0F, -2.0F);
            } }
        """))
        assertDoesNotThrow {
            oldCalls(bound).forEach { (unit, call) ->
                Neo2612CameraNearPlaneContracts.requireSupported(unit, call, bound.types, bound.units)
            }
        }
    }

    @Test fun `rejects native NearPlane identity escaping into a variable`() {
        val bound = bind("escape", mapOf("example/Use.java" to """
            package example;
            import net.minecraft.client.Camera;
            import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
            class Use { Camera.NearPlane use(EntityRenderDispatcher d) {
                Camera.NearPlane plane = d.camera.getNearPlane();
                return plane;
            } }
        """))
        val (unit, call) = oldCalls(bound).single()
        assertThrows(IllegalArgumentException::class.java) {
            Neo2612CameraNearPlaneContracts.requireSupported(unit, call, bound.types, bound.units)
        }
    }

    @Test fun `rejects an unrelated immediate method and a non-native dispatcher field`() {
        val bound = bind("impostors", mapOf("example/Use.java" to """
            package example;
            import net.minecraft.client.Camera;
            class Use {
                static class OtherDispatcher { public Camera camera; }
                void badUse(net.minecraft.client.renderer.entity.EntityRenderDispatcher d) {
                    d.camera.getNearPlane().toString();
                }
                void badField(OtherDispatcher d) { d.camera.getNearPlane().getTopLeft(); }
            }
        """))
        oldCalls(bound).forEach { (unit, call) ->
            assertThrows(IllegalArgumentException::class.java) {
                Neo2612CameraNearPlaneContracts.requireSupported(unit, call, bound.types, bound.units)
            }
        }
    }

    @Test fun `rejects project Camera source overrides and target vector getter collisions`() {
        listOf(
            "public NearPlane getNearPlane(){ return null; }",
            "public Object forwardVector(){ return null; }",
            "public Object upVector(){ return null; }",
            "public Object leftVector(){ return null; }"
        ).forEachIndexed { index, member ->
            val bound = bind("collision-$index", mapOf(
                "example/CustomCamera.java" to """
                    package example;
                    public class CustomCamera extends net.minecraft.client.Camera { $member }
                """,
                "example/Use.java" to """
                    package example;
                    class Use { void use(net.minecraft.client.renderer.entity.EntityRenderDispatcher d) {
                        d.camera.getNearPlane().getPointOnPlane(0.0F, 0.0F);
                    } }
                """
            ))
            val (unit, call) = oldCalls(bound).single()
            assertThrows(IllegalArgumentException::class.java) {
                Neo2612CameraNearPlaneContracts.requireSupported(unit, call, bound.types, bound.units)
            }
        }
    }

    @Test fun `fails closed when a camera-sensitive project hierarchy cannot resolve`() {
        val bound = bind("unresolved", mapOf(
            "example/Ambiguous.java" to """
                package example;
                class Ambiguous extends MissingBase { public Object forwardVector(){ return null; } }
            """,
            "example/Use.java" to """
                package example;
                class Use { void use(net.minecraft.client.renderer.entity.EntityRenderDispatcher d) {
                    d.camera.getNearPlane().getTopLeft();
                } }
            """
        ))
        val (unit, call) = oldCalls(bound).single()
        assertThrows(IllegalArgumentException::class.java) {
            Neo2612CameraNearPlaneContracts.requireSupported(unit, call, bound.types, bound.units)
        }
    }

    private fun api(): Map<String, String> = mapOf(
        "net/minecraft/world/phys/Vec3.java" to "package net.minecraft.world.phys; public class Vec3 {}",
        "net/minecraft/client/Camera.java" to """
            package net.minecraft.client;
            public class Camera {
                public NearPlane getNearPlane(){ return null; }
                public static class NearPlane {
                    public net.minecraft.world.phys.Vec3 getTopLeft(){ return null; }
                    public net.minecraft.world.phys.Vec3 getTopRight(){ return null; }
                    public net.minecraft.world.phys.Vec3 getBottomLeft(){ return null; }
                    public net.minecraft.world.phys.Vec3 getBottomRight(){ return null; }
                    public net.minecraft.world.phys.Vec3 getPointOnPlane(float left, float up){ return null; }
                }
            }
        """,
        "net/minecraft/client/renderer/entity/EntityRenderDispatcher.java" to """
            package net.minecraft.client.renderer.entity;
            public class EntityRenderDispatcher { public net.minecraft.client.Camera camera; }
        """
    )
}