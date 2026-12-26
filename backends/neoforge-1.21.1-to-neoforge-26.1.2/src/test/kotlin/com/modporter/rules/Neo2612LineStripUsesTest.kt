package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

class Neo2612LineStripUsesTest {
    @TempDir lateinit var temp: Path

    private data class Bound(val unit: CompilationUnit, val types: TypeSolver)

    private fun put(root: Path, path: String, text: String) {
        root.resolve(path).also { it.parent.createDirectories() }.writeText(text.trimIndent())
    }

    private fun bind(name: String, body: String): Bound {
        val root = temp.resolve(name).createDirectories()
        val api = root.resolve("api").createDirectories()
        put(api, "net/minecraft/client/renderer/RenderType.java", """
            package net.minecraft.client.renderer;
            public class RenderType {
                public static RenderType lineStrip() { return null; }
                public static RenderType lines() { return null; }
            }
        """)
        put(api, "net/minecraft/world/phys/shapes/Shapes.java", """
            package net.minecraft.world.phys.shapes;
            public class Shapes {
                public interface DoubleLineConsumer { void consume(double a, double b, double c, double x, double y, double z); }
            }
        """)
        put(api, "net/minecraft/world/phys/shapes/VoxelShape.java", """
            package net.minecraft.world.phys.shapes;
            public class VoxelShape { public void forAllEdges(Shapes.DoubleLineConsumer edges) {} }
        """)
        put(api, "net/minecraft/client/renderer/MultiBufferSource.java", """
            package net.minecraft.client.renderer;
            public interface MultiBufferSource {
                com.mojang.blaze3d.vertex.VertexConsumer getBuffer(RenderType type);
            }
        """)
        put(api, "com/mojang/blaze3d/vertex/VertexConsumer.java", """
            package com.mojang.blaze3d.vertex;
            public interface VertexConsumer {
                VertexConsumer addVertex(float x, float y, float z);
                VertexConsumer setColor(int red, int green, int blue, int alpha);
                VertexConsumer setNormal(float x, float y, float z);
                VertexConsumer setUv(float u, float v);
                VertexConsumer setOverlay(int overlay);
                VertexConsumer setLight(int light);
                VertexConsumer setLineWidth(float width);
            }
        """)
        put(root, "src/main/java/example/Hook.java", """
            package example;
            public class Hook {
                $body
            }
        """)
        val types = CombinedTypeSolver()
        val configuration = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(types))
        types.add(JavaParserTypeSolver(api, configuration))
        types.add(JavaParserTypeSolver(root.resolve("src/main/java"), configuration))
        types.add(ReflectionTypeSolver())
        val unit = JavaParser(configuration).parse(root.resolve("src/main/java/example/Hook.java")).result.orElseThrow()
        return Bound(unit, types)
    }

    private fun prove(bound: Bound) {
        val buffer = bound.unit.findAll(MethodCallExpr::class.java).first {
            it.nameAsString == "getBuffer" && (it.getArgument(0) as? MethodCallExpr)?.nameAsString == "lineStrip"
        }
        Neo2612LineStripUses.requireSupported(bound.unit, buffer, bound.types)
    }

    @Test fun `accepts current fishing renderer local through private static helper`() {
        val bound = bind("helper", """
            void draw(net.minecraft.client.renderer.MultiBufferSource buffers) {
                com.mojang.blaze3d.vertex.VertexConsumer line = buffers.getBuffer(net.minecraft.client.renderer.RenderType.lineStrip());
                for (int i = 0; i < 16; i++) stringVertex(line, i);
            }
            private static void stringVertex(com.mojang.blaze3d.vertex.VertexConsumer consumer, int i) {
                consumer.addVertex(i, i + 1, i + 2).setColor(1, 2, 3, 255).setNormal(0, 1, 0);
                consumer.addVertex(i + 1, i + 2, i + 3).setColor(4, 5, 6, 255).setNormal(0, 1, 0);
            }
        """)
        assertDoesNotThrow { prove(bound) }
    }

    @Test fun `independent segments follow shared shape helpers and synchronous consumers only`() {
        val shape = "net.minecraft.world.phys.shapes.VoxelShape"
        val consumer = "com.mojang.blaze3d.vertex.VertexConsumer"
        val body = """
            static java.util.function.Consumer<$shape> saved;
            private static void walk($shape shape, java.util.function.Consumer<$shape> visitor) {
                visitor.accept(shape);
            }
            public static void edges($shape shape, $consumer buffer) {
                shape.forAllEdges((a,b,c,x,y,z) -> {
                    buffer.addVertex((float)a,(float)b,(float)c).setColor(1,2,3,4).setNormal(0,1,0);
                    buffer.addVertex((float)x,(float)y,(float)z).setColor(1,2,3,4).setNormal(0,1,0);
                });
            }
            void draw(net.minecraft.client.renderer.MultiBufferSource source, $shape shape) {
                $consumer line = source.getBuffer(net.minecraft.client.renderer.RenderType.lines());
                edges(shape, line);
                walk(shape, s -> { edges(s, line); });
            }
        """
        fun check(id: String, code: String) {
            val bound = bind(id, code)
            val buffer = bound.unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "getBuffer" }
            Neo2612LineStripUses.requireSupported(bound.unit, buffer, bound.types, segments = true)
        }
        assertDoesNotThrow { check("immediate", body) }
        for ((index, invalid) in listOf(
            body.replace("visitor.accept(shape);", "saved = visitor; visitor.accept(shape);"),
            body.replace("visitor.accept(shape);", "Runnable later = () -> visitor.accept(shape);"),
            body.replace("public static void edges", "public void edges"),
            body.replace("setColor(1,2,3,4)", "setColor(1,2,3,4).setLight(1)")
        ).withIndex()) {
            assertThrows<IllegalArgumentException> { check("escaping$index", invalid) }
        }
    }

    @Test fun `independent segments accept vanilla LevelRenderer renderLineBox and reject strip wrong arity and shadows`() {
        fun checkLineBox(id: String, code: String, segments: Boolean = true, extraApi: Map<String, String> = emptyMap()) {
            val bound = bind(id, code)
            val api = temp.resolve("$id/api")
            put(api, "net/minecraft/client/renderer/LevelRenderer.java", """
                package net.minecraft.client.renderer;
                import com.mojang.blaze3d.vertex.VertexConsumer;
                public class LevelRenderer {
                    public static void renderLineBox(Object pose, VertexConsumer vc, double x0, double y0, double z0, double x1, double y1, double z1, float r, float g, float b, float a, float r2, float g2, float b2) {}
                    public static void renderLineBox(Object pose, VertexConsumer vc, Object box, float r, float g, float b, float a) {}
                    public static void renderLineBox(Object pose, VertexConsumer vc, double x0, double y0, double z0, double x1, double y1, double z1, float r) {}
                    public static void renderLineBox(VertexConsumer vc, Object pose, Object box, float r, float g, float b, float a) {}
                }
            """)
            extraApi.forEach { (rel, src) -> put(api, rel, src) }
            val types = CombinedTypeSolver()
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
                .setSymbolResolver(JavaSymbolSolver(types))
            types.add(JavaParserTypeSolver(api, config))
            types.add(JavaParserTypeSolver(temp.resolve("$id/src/main/java"), config))
            types.add(ReflectionTypeSolver())
            val unit = JavaParser(config).parse(temp.resolve("$id/src/main/java/example/Hook.java")).result.orElseThrow()
            val buffer = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "getBuffer" }
            Neo2612LineStripUses.requireSupported(unit, buffer, types, segments = segments)
        }
        val vc = "com.mojang.blaze3d.vertex.VertexConsumer"
        assertDoesNotThrow {
            checkLineBox("lb15", """
                void draw(net.minecraft.client.renderer.MultiBufferSource src, Object pose) {
                    $vc line = src.getBuffer(net.minecraft.client.renderer.RenderType.lines());
                    net.minecraft.client.renderer.LevelRenderer.renderLineBox(pose, line, 0,0,0,1,1,1,1,0,0,1,1,0,0);
                }
            """)
        }
        assertDoesNotThrow {
            checkLineBox("lb7", """
                void draw(net.minecraft.client.renderer.MultiBufferSource src, Object pose, Object box) {
                    $vc line = src.getBuffer(net.minecraft.client.renderer.RenderType.lines());
                    net.minecraft.client.renderer.LevelRenderer.renderLineBox(pose, line, box, 1,0,0,1);
                }
            """)
        }
        assertThrows<IllegalArgumentException> {
            checkLineBox("lb_strip", """
                void draw(net.minecraft.client.renderer.MultiBufferSource src, Object pose, Object box) {
                    $vc line = src.getBuffer(net.minecraft.client.renderer.RenderType.lineStrip());
                    net.minecraft.client.renderer.LevelRenderer.renderLineBox(pose, line, box, 1,0,0,1);
                }
            """, segments = false)
        }
        assertThrows<IllegalArgumentException> {
            checkLineBox("lb_arity9", """
                void draw(net.minecraft.client.renderer.MultiBufferSource src, Object pose) {
                    $vc line = src.getBuffer(net.minecraft.client.renderer.RenderType.lines());
                    net.minecraft.client.renderer.LevelRenderer.renderLineBox(pose, line, 0,0,0,1,1,1,1);
                }
            """)
        }
        assertThrows<IllegalArgumentException> {
            checkLineBox("lb_arg0", """
                void draw(net.minecraft.client.renderer.MultiBufferSource src, Object pose, Object box) {
                    $vc line = src.getBuffer(net.minecraft.client.renderer.RenderType.lines());
                    net.minecraft.client.renderer.LevelRenderer.renderLineBox(line, pose, box, 1,0,0,1);
                }
            """)
        }
        assertThrows<IllegalArgumentException> {
            checkLineBox("lb_shadow", """
                void draw(net.minecraft.client.renderer.MultiBufferSource src, Object pose, Object box) {
                    $vc line = src.getBuffer(net.minecraft.client.renderer.RenderType.lines());
                    custom.LevelRenderer.renderLineBox(pose, line, box, 1,0,0,1);
                }
            """, extraApi = mapOf(
                "custom/LevelRenderer.java" to "package custom; import com.mojang.blaze3d.vertex.VertexConsumer; public class LevelRenderer { public static void renderLineBox(Object pose, VertexConsumer vc, Object box, float r, float g, float b, float a) {} }"
            ))
        }
    }

    @Test fun `accepts a direct complete vertex chain`() {
        val bound = bind("direct", """
            void draw(net.minecraft.client.renderer.MultiBufferSource buffers) {
                com.mojang.blaze3d.vertex.VertexConsumer line = buffers.getBuffer(net.minecraft.client.renderer.RenderType.lineStrip());
                line.addVertex(0, 1, 2).setColor(1, 2, 3, 255).setNormal(0, 1, 0);
            }
        """)
        assertDoesNotThrow { prove(bound) }
    }

    @Test fun `refuses unsupported data reached through a private static helper parameter`() {
        val bound = bind("helper-unsupported", """
            void draw(net.minecraft.client.renderer.MultiBufferSource buffers) {
                com.mojang.blaze3d.vertex.VertexConsumer line = buffers.getBuffer(net.minecraft.client.renderer.RenderType.lineStrip());
                stringVertex(line);
            }
            private static void stringVertex(com.mojang.blaze3d.vertex.VertexConsumer consumer) {
                consumer.addVertex(0, 1, 2).setColor(1, 2, 3, 255).setUv(0, 0).setNormal(0, 1, 0);
            }
        """)
        val failure = assertThrows<IllegalArgumentException> { prove(bound) }
        assertTrue(failure.message.orEmpty().contains("unsupported `setUv`"), failure.message)
    }

    @Test fun `distinguishes same named locals and parameters in a nested method`() {
        val bound = bind("shadowed", """
            void draw(net.minecraft.client.renderer.MultiBufferSource buffers) {
                com.mojang.blaze3d.vertex.VertexConsumer line = buffers.getBuffer(net.minecraft.client.renderer.RenderType.lineStrip());
                line.addVertex(0, 1, 2).setColor(1, 2, 3, 255).setNormal(0, 1, 0);
                class Local {
                    void parameter(com.mojang.blaze3d.vertex.VertexConsumer line) {
                        line.addVertex(0, 1, 2).setColor(1, 2, 3, 255).setUv(0, 0).setNormal(0, 1, 0);
                    }
                    void local() {
                        com.mojang.blaze3d.vertex.VertexConsumer line = null;
                        line.addVertex(0, 1, 2).setColor(1, 2, 3, 255).setLight(15).setNormal(0, 1, 0);
                    }
                }
            }
        """)
        assertDoesNotThrow { prove(bound) }
    }

    @Test fun `accepts an unused local`() {
        val bound = bind("unused", """
            void draw(net.minecraft.client.renderer.MultiBufferSource buffers) {
                com.mojang.blaze3d.vertex.VertexConsumer line = buffers.getBuffer(net.minecraft.client.renderer.RenderType.lineStrip());
            }
        """)
        assertDoesNotThrow { prove(bound) }
    }

    @Test fun `refuses reassignment`() {
        val bound = bind("reassign", """
            void draw(net.minecraft.client.renderer.MultiBufferSource buffers) {
                com.mojang.blaze3d.vertex.VertexConsumer line = buffers.getBuffer(net.minecraft.client.renderer.RenderType.lineStrip());
                line = buffers.getBuffer(net.minecraft.client.renderer.RenderType.lineStrip());
            }
        """)
        val failure = assertThrows<IllegalArgumentException> { prove(bound) }
        assertTrue(failure.message.orEmpty().contains("reassigned"), failure.message)
    }

    @Test fun `refuses escaping and nonprivate helper calls`() {
        val bound = bind("escape", """
            void draw(net.minecraft.client.renderer.MultiBufferSource buffers) {
                com.mojang.blaze3d.vertex.VertexConsumer line = buffers.getBuffer(net.minecraft.client.renderer.RenderType.lineStrip());
                sink(line);
            }
            static void sink(com.mojang.blaze3d.vertex.VertexConsumer consumer) {}
        """)
        val failure = assertThrows<IllegalArgumentException> { prove(bound) }
        assertTrue(failure.message.orEmpty().contains("private static void"), failure.message)
    }

    @Test fun `refuses helper parameter that erases the typed VertexConsumer proof`() {
        val bound = bind("object-helper", """
            void draw(net.minecraft.client.renderer.MultiBufferSource buffers) {
                com.mojang.blaze3d.vertex.VertexConsumer line = buffers.getBuffer(net.minecraft.client.renderer.RenderType.lineStrip());
                sink(line);
            }
            private static void sink(Object consumer) {}
        """)
        val failure = assertThrows<IllegalArgumentException> { prove(bound) }
        assertTrue(failure.message.orEmpty().contains("expected com.mojang.blaze3d.vertex.VertexConsumer"), failure.message)
    }

    @Test fun `refuses uv light overlay width and incomplete chains`() {
        val cases = mapOf(
            "uv" to "line.addVertex(0, 0, 0).setColor(1, 2, 3, 255).setUv(0, 0).setNormal(0, 1, 0);",
            "light" to "line.addVertex(0, 0, 0).setColor(1, 2, 3, 255).setLight(15).setNormal(0, 1, 0);",
            "overlay" to "line.addVertex(0, 0, 0).setColor(1, 2, 3, 255).setOverlay(0).setNormal(0, 1, 0);",
            "width" to "line.addVertex(0, 0, 0).setColor(1, 2, 3, 255).setLineWidth(2).setNormal(0, 1, 0);",
            "incomplete" to "line.addVertex(0, 0, 0).setColor(1, 2, 3, 255);"
        )
        for ((name, use) in cases) {
            val bound = bind(name, """
                void draw(net.minecraft.client.renderer.MultiBufferSource buffers) {
                    com.mojang.blaze3d.vertex.VertexConsumer line = buffers.getBuffer(net.minecraft.client.renderer.RenderType.lineStrip());
                    $use
                }
            """)
            assertThrows<IllegalArgumentException>(name) { prove(bound) }
        }
    }

    @Test fun `refuses deferred lambda anonymous class and local type capture`() {
        val captures = mapOf(
            "lambda" to "Runnable task = () -> line.addVertex(0, 0, 0).setColor(1, 2, 3, 255).setNormal(0, 1, 0);",
            "anonymous" to "Object task = new Object() { Object kept = line; };",
            "local-type" to "class Local { Object kept = line; }"
        )
        for ((name, capture) in captures) {
            val bound = bind("capture-$name", """
                void draw(net.minecraft.client.renderer.MultiBufferSource buffers) {
                    com.mojang.blaze3d.vertex.VertexConsumer line = buffers.getBuffer(net.minecraft.client.renderer.RenderType.lineStrip());
                    $capture
                }
            """)
            val failure = assertThrows<IllegalArgumentException>(name) { prove(bound) }
            assertTrue(failure.message.orEmpty().contains("boundary"), failure.message)
        }
    }

    @Test fun `refuses normal before color even though runtime adapter is defensive`() {
        val bound = bind("wrong-order", """
            void draw(net.minecraft.client.renderer.MultiBufferSource buffers) {
                com.mojang.blaze3d.vertex.VertexConsumer line = buffers.getBuffer(net.minecraft.client.renderer.RenderType.lineStrip());
                line.addVertex(0, 0, 0).setNormal(0, 1, 0).setColor(1, 2, 3, 255);
            }
        """)
        val failure = assertThrows<IllegalArgumentException> { prove(bound) }
        assertTrue(failure.message.orEmpty().contains("expected setColor"), failure.message)
    }
}
