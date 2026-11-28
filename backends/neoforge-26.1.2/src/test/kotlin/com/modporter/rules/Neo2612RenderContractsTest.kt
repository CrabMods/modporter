package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612RenderContracts
import com.modporter.rules.neoforge1211to2612.Neo2612PrintedSource
import com.github.javaparser.ast.expr.MethodCallExpr
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

class Neo2612RenderContractsTest {
    @TempDir lateinit var temp: Path

    private data class Bound(val project: Path, val units: List<CompilationUnit>, val solver: CombinedTypeSolver)

    private fun put(root: Path, path: String, text: String) {
        root.resolve(path).also { it.parent.createDirectories() }.writeText(text.trimIndent())
    }

    private fun bind(name: String, sources: Map<String, String>): Bound {
        val project = temp.resolve(name).createDirectories()
        put(project, "gradle.properties", "mod_id=example\n")
        val api = project.resolve("api").createDirectories()
        api(api)
        sources.forEach { (path, source) -> put(project, "src/main/java/$path", source) }
        val solver = CombinedTypeSolver()
        val configuration = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, configuration))
        solver.add(JavaParserTypeSolver(project.resolve("src/main/java"), configuration))
        solver.add(ReflectionTypeSolver())
        val parser = JavaParser(configuration)
        val units = sources.keys.map { path ->
            LexicalPreservingPrinter.setup(parser.parse(project.resolve("src/main/java/$path")).result.orElseThrow())
        }
        return Bound(project, units, solver)
    }

    private fun run(bound: Bound): Pair<String, Map<Path, String>> {
        val rule = Neo2612RenderContracts(bound.project, bound.units, bound.solver)
        bound.units.forEach { unit -> rule.plan(unit).forEach { it() } }
        val printed = bound.units.joinToString("\n") { LexicalPreservingPrinter.print(it) }
        // Printed source is the deliverable: reparse it rather than accepting an AST-only mutation.
        bound.units.forEach { JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
            .parse(LexicalPreservingPrinter.print(it)).result.orElseThrow() }
        return printed to rule.generated()
    }

    @Test fun `after particles geometry receives exact registered immediate pipeline`() {
        val bound = bind("world", mapOf("example/Trail.java" to world()))
        val (printed, generated) = run(bound)
        assertTrue(printed.contains("RenderLevelStageEvent.AfterTranslucentParticles event"), printed)
        assertFalse(printed.contains("getStage()"), printed)
        assertTrue(printed.contains("event.getLevelRenderState().cameraRenderState.pos"), printed)
        assertFalse(printed.contains("RenderSystem.enableBlend()") || printed.contains("RenderSystem.depthMask"), printed)
        assertTrue(printed.contains("LegacyWorldGeometry.drawQuads(buffer.buildOrThrow())"), printed)
        assertTrue(printed.contains("LegacyWorldGeometry.drawTriangleStrip(buffer.buildOrThrow())"), printed)

        val helper = generated.values.single { it.contains("class LegacyWorldGeometry") }
        assertTrue(helper.contains("SourceFactor.SRC_ALPHA, DestFactor.ONE_MINUS_SRC_ALPHA, SourceFactor.ONE, DestFactor.ZERO"), helper)
        assertTrue(helper.contains("new DepthStencilState(CompareOp.LESS_THAN_OR_EQUAL, false)"), helper)
        assertTrue(helper.contains(".withCull(false)") && helper.contains("RenderPipelines.MATRICES_PROJECTION_SNIPPET"), helper)
        assertTrue(helper.contains("VertexFormat.Mode.QUADS") && helper.contains("VertexFormat.Mode.TRIANGLE_STRIP"), helper)
        assertTrue(helper.contains("getParticlesTarget()") && helper.contains("new OutputTarget"), helper)
        assertTrue(helper.contains("@EventBusSubscriber(modid = \"example\", value = Dist.CLIENT)") && helper.contains("registerPipeline(QUADS_PIPELINE)"), helper)
        assertFalse(helper.contains("EventBusSubscriber.Bus"), helper)
        assertEquals(2, Regex("\\.draw\\(mesh\\)").findAll(helper).count(), helper)
        assertFalse(helper.contains("mesh.close()"), helper)
    }

    @Test fun `changed world state sequence refuses without deleting draw code`() {
        val source = world().replace("RenderSystem.defaultBlendFunc();", "RenderSystem.blendFunc(1, 1);")
        val bound = bind("world-refusal", mapOf("example/Trail.java" to source))
        val before = LexicalPreservingPrinter.print(bound.units.single())
        val rule = Neo2612RenderContracts(bound.project, bound.units, bound.solver)
        assertTrue(rule.plan(bound.units.single()).isEmpty())
        assertEquals(before, LexicalPreservingPrinter.print(bound.units.single()))
        assertTrue(rule.generated().isEmpty())
    }

    @Test fun `line strip is scoped per buffer and camera receives source fov`() {
        val bound = bind("lines", mapOf("example/Hook.java" to """
            package example;
            public class Hook {
                void draw(net.minecraft.client.renderer.MultiBufferSource buffers,
                          net.minecraft.client.renderer.entity.EntityRenderDispatcher dispatcher) {
                    dispatcher.camera.getNearPlane();
                    com.mojang.blaze3d.vertex.VertexConsumer line = buffers.getBuffer(net.minecraft.client.renderer.RenderType.lineStrip());
                }
            }
        """))
        val (printed, generated) = run(bound)
        assertTrue(printed.contains("LegacyCameraPlane.nearPlane(dispatcher)"), printed)
        assertTrue(printed.contains("LegacyLineStrips.begin(buffers)"), printed)
        val helper = generated.values.single { it.contains("class LegacyLineStrips") }
        val camera = generated.values.single { it.contains("class LegacyCameraPlane") }
        assertTrue(camera.contains("Objects.requireNonNull(dispatcher.camera)") && camera.contains("minecraft.options.fov().get().intValue()"), camera)
        assertTrue(camera.contains("minecraft.getWindow().getWidth()") && camera.contains("* 0.05F"), camera)
        assertFalse(camera.contains("dispatcher.options") || camera.contains(".projection."), camera)
        assertTrue(helper.contains("new Strip(buffers.getBuffer(RenderTypes.lines()), width)"), helper)
        assertTrue(helper.contains("getAppropriateLineWidth()"), helper)
        assertTrue(helper.contains("this.emit(this.previous);") && helper.contains("this.emit(vertex);"), helper)
        assertTrue(helper.contains("setLineWidth(this.width)"), helper)

        fun logicalSegments(strip: List<Int>) = strip.zipWithNext().flatMap { (a, b) -> listOf(a, b) }
        fun physicalLines(logical: List<Int>) = logical.flatMap { listOf(it, it) }
        assertEquals(4, physicalLines(logicalSegments(listOf(10, 20))).size)
        assertEquals(listOf(10, 10, 20, 20, 20, 20, 30, 30), physicalLines(logicalSegments(listOf(10, 20, 30))))
        assertEquals(listOf(1, 2, 8, 9), logicalSegments(listOf(1, 2)) + logicalSegments(listOf(8, 9)),
            "fresh adapters must not add a segment from 2 to 8")
    }

    @Test fun `dust and old Mth color preserve evaluation and packing contracts`() {
        val bound = bind("colors", mapOf("example/Colors.java" to """
            package example;
            public class Colors {
                org.joml.Vector3f nextColor() { return new org.joml.Vector3f(0.0F, 0.7F, 0.2F); }
                float nextScale() { return 1.0F; }
                int draw() {
                    net.minecraft.core.particles.DustParticleOptions dust = new net.minecraft.core.particles.DustParticleOptions(new org.joml.Vector3f(nextScale(), 0, 1), nextScale());
                    return net.minecraft.util.Mth.color(nextScale(), nextScale(), nextScale());
                }
                int literals() {
                    net.minecraft.core.particles.DustParticleOptions dust = new net.minecraft.core.particles.DustParticleOptions(new org.joml.Vector3f(nextScale(), 0, 1), 1);
                    return net.minecraft.util.Mth.color(nextScale(), 0, 1);
                }
                void catnip(int packed) {
                    org.joml.Vector3f color = new net.createmod.catnip.theme.Color(packed).asVectorF();
                    net.minecraft.core.particles.DustParticleOptions dust = new net.minecraft.core.particles.DustParticleOptions(color, 1);
                }
                void viaParameter(int packed) {
                    net.createmod.catnip.theme.Color selected = new net.createmod.catnip.theme.Color(packed);
                    emit(selected);
                }
                static void emit(net.createmod.catnip.theme.Color selected) {
                    new net.minecraft.core.particles.DustParticleOptions(selected.asVectorF(), 1);
                }
            }
        """))
        val (printed, generated) = run(bound)
        assertTrue(printed.contains("LegacyRenderColors.dust(new org.joml.Vector3f(nextScale(), 0, 1), nextScale())"), printed)
        assertTrue(printed.contains("LegacyRenderColors.mthColor(nextScale(), nextScale(), nextScale())"), printed)
        assertTrue(printed.contains("LegacyRenderColors.mthColor(nextScale(), 0, 1)"), printed)
        assertTrue(printed.contains("LegacyRenderColors.dust(new org.joml.Vector3f(nextScale(), 0, 1), 1)"), printed)
        assertTrue(printed.contains("new net.createmod.catnip.theme.Color(packed).asVectorF()") &&
            printed.contains("LegacyRenderColors.dust(color, 1)"), printed)
        assertTrue(printed.contains("LegacyRenderColors.dust(selected.asVectorF(), 1)"), printed)
        val helper = generated.values.single()
        assertTrue(helper.contains("Mth.floor(color.x() * 255.0F) & 255") && helper.contains("new DustParticleOptions(rgb, scale)"), helper)
        assertTrue(helper.contains("return Mth.floor(red * 255.0F) << 16 | Mth.floor(green * 255.0F) << 8 | Mth.floor(blue * 255.0F);"), helper)
        assertFalse(helper.contains("ARGB.color("), helper)
    }

    @Test fun `render parents preserve original arguments and receivers for later bound migrations`() {
        val bound = bind("composition", mapOf("example/Composition.java" to """
            package example;
            public class Composition {
                float oldScale(){return 1;} float newScale(){return 1;}
                org.joml.Vector3f oldColor(){return null;} org.joml.Vector3f newColor(){return null;}
                net.minecraft.client.renderer.entity.EntityRenderDispatcher oldDispatcher(){return null;}
                net.minecraft.client.renderer.entity.EntityRenderDispatcher newDispatcher(){return null;}
                void render() {
                    new net.minecraft.core.particles.DustParticleOptions(new org.joml.Vector3f(oldScale(), 0, 1), oldScale());
                    net.minecraft.util.Mth.color(oldScale(), 0, 1);
                    oldDispatcher().camera.getNearPlane();
                }
            }
        """))
        val unit = bound.units.single()
        val children = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in setOf("oldScale", "oldColor", "oldDispatcher") }
        val rule = Neo2612RenderContracts(bound.project, bound.units, bound.solver)
        rule.plan(unit).forEach { it() }
        for (child in children) {
            assertTrue(child.findCompilationUnit().orElse(null) === unit, "Bound render descendant detached: $child")
            child.setName(child.nameAsString.replaceFirst("old", "new"))
        }
        val printed = LexicalPreservingPrinter.print(unit)
        Neo2612PrintedSource.verify(unit, printed, JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)))
        assertTrue(printed.contains("LegacyRenderColors.dust(new org.joml.Vector3f(newScale(), 0, 1), newScale())"), printed)
        assertTrue(printed.contains("LegacyRenderColors.mthColor(newScale(), 0, 1)"), printed)
        assertTrue(printed.contains("LegacyCameraPlane.nearPlane(newDispatcher())"), printed)
    }

    @Test fun `dust permits fresh local reassignment but refuses a retained vector alias before mutation`() {
        val source = """
            package example;
            class DustColor {void draw(boolean change){
                org.joml.Vector3f color = new org.joml.Vector3f(1, 1, 1);
                if(change) color = new org.joml.Vector3f(0, 1, 0);
                new net.minecraft.core.particles.DustParticleOptions(color, 1);
            }}
        """.trimIndent()
        val bound = bind("fresh-local-color", mapOf("example/DustColor.java" to source))
        assertTrue(run(bound).first.contains("LegacyRenderColors.dust(color, 1)"))
        val aliased = bind("aliased-local-color", mapOf("example/DustColor.java" to source.replace(
            "if(change)", "Object retained = color; if(change)")))
        val unit = aliased.units.single(); val before = LexicalPreservingPrinter.print(unit)
        val failure = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException::class.java) {
            Neo2612RenderContracts(aliased.project, aliased.units, aliased.solver).plan(unit)
        }
        assertTrue(failure.message.orEmpty().contains("no retained aliases"), failure.message)
        assertEquals(before, LexicalPreservingPrinter.print(unit))
    }

    private fun world() = """
        package example;
        import com.mojang.blaze3d.systems.RenderSystem;
        import com.mojang.blaze3d.vertex.*;
        import net.minecraft.client.Camera;
        import net.minecraft.client.Minecraft;
        import net.minecraft.client.renderer.GameRenderer;
        import net.minecraft.world.phys.Vec3;
        import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
        import org.joml.Matrix4f;
        public class Trail {
            public static void render(RenderLevelStageEvent event) {
                if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES) return;
                Minecraft mc = Minecraft.getInstance();
                Camera camera = event.getCamera();
                Vec3 cameraPos = camera.getPosition();
                PoseStack pose = event.getPoseStack();
                RenderSystem.enableBlend();
                RenderSystem.defaultBlendFunc();
                RenderSystem.disableCull();
                RenderSystem.depthMask(false);
                RenderSystem.setShader(GameRenderer::getPositionColorShader);
                rainbow(new Matrix4f());
                RenderSystem.depthMask(true);
                RenderSystem.enableCull();
                RenderSystem.disableBlend();
            }
            private static void rainbow(Matrix4f matrix) {
                BufferBuilder buffer = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
                BufferUploader.drawWithShader(buffer.buildOrThrow());
            }
            private static void unusedStrip(Matrix4f matrix) {
                BufferBuilder buffer = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLE_STRIP, DefaultVertexFormat.POSITION_COLOR);
                BufferUploader.drawWithShader(buffer.buildOrThrow());
            }
        }
    """

    private fun api(api: Path) {
        val entries = mapOf(
            "org/joml/Vector3f.java" to "package org.joml; public class Vector3f { public Vector3f(float x,float y,float z){} public float x(){return 0;} public float y(){return 0;} public float z(){return 0;} }",
            "org/joml/Matrix4f.java" to "package org.joml; public class Matrix4f {}",
            "net/minecraft/world/phys/Vec3.java" to "package net.minecraft.world.phys; public class Vec3 { public double x,y,z; }",
            "net/minecraft/client/Camera.java" to "package net.minecraft.client; public class Camera { public net.minecraft.world.phys.Vec3 getPosition(){return null;} public NearPlane getNearPlane(){return null;} public static class NearPlane{} }",
            "net/minecraft/client/Options.java" to "package net.minecraft.client; public class Options { public Value fov(){return null;} public static class Value { public Integer get(){return 70;} } }",
            "net/minecraft/client/Minecraft.java" to "package net.minecraft.client; public class Minecraft { public Object level; public static Minecraft getInstance(){return null;} }",
            "net/minecraft/client/renderer/entity/EntityRenderDispatcher.java" to "package net.minecraft.client.renderer.entity; public class EntityRenderDispatcher { public net.minecraft.client.Camera camera; public net.minecraft.client.Options options; }",
            "net/minecraft/client/renderer/GameRenderer.java" to "package net.minecraft.client.renderer; public class GameRenderer { public static Object getPositionColorShader(){return null;} }",
            "net/minecraft/client/renderer/RenderType.java" to "package net.minecraft.client.renderer; public class RenderType { public static RenderType lineStrip(){return null;} }",
            "net/minecraft/client/renderer/MultiBufferSource.java" to "package net.minecraft.client.renderer; public interface MultiBufferSource { com.mojang.blaze3d.vertex.VertexConsumer getBuffer(RenderType type); }",
            "net/minecraft/core/particles/DustParticleOptions.java" to "package net.minecraft.core.particles; public class DustParticleOptions { public DustParticleOptions(org.joml.Vector3f color,float scale){} }",
            "net/createmod/catnip/theme/Color.java" to "package net.createmod.catnip.theme; public class Color { public Color(int packed) {} public org.joml.Vector3f asVectorF() { return new org.joml.Vector3f(0, 0, 0); } }",
            "net/minecraft/util/Mth.java" to "package net.minecraft.util; public class Mth { public static int color(float r,float g,float b){return 0;} }",
            "com/mojang/blaze3d/vertex/VertexConsumer.java" to "package com.mojang.blaze3d.vertex; public interface VertexConsumer {}",
            "com/mojang/blaze3d/vertex/MeshData.java" to "package com.mojang.blaze3d.vertex; public class MeshData {}",
            "com/mojang/blaze3d/vertex/BufferBuilder.java" to "package com.mojang.blaze3d.vertex; public class BufferBuilder { public MeshData buildOrThrow(){return null;} }",
            "com/mojang/blaze3d/vertex/VertexFormat.java" to "package com.mojang.blaze3d.vertex; public class VertexFormat { public enum Mode { QUADS, TRIANGLE_STRIP } }",
            "com/mojang/blaze3d/vertex/DefaultVertexFormat.java" to "package com.mojang.blaze3d.vertex; public class DefaultVertexFormat { public static final Object POSITION_COLOR=null; }",
            "com/mojang/blaze3d/vertex/Tesselator.java" to "package com.mojang.blaze3d.vertex; public class Tesselator { public static Tesselator getInstance(){return null;} public BufferBuilder begin(VertexFormat.Mode mode,Object format){return null;} }",
            "com/mojang/blaze3d/vertex/BufferUploader.java" to "package com.mojang.blaze3d.vertex; public class BufferUploader { public static void drawWithShader(MeshData mesh){} }",
            "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; public class PoseStack {}",
            "com/mojang/blaze3d/systems/RenderSystem.java" to "package com.mojang.blaze3d.systems; public class RenderSystem { public static void enableBlend(){} public static void defaultBlendFunc(){} public static void blendFunc(int a,int b){} public static void disableCull(){} public static void depthMask(boolean b){} public static void setShader(java.util.function.Supplier<Object> s){} public static void enableCull(){} public static void disableBlend(){} }",
            "net/neoforged/neoforge/client/event/RenderLevelStageEvent.java" to """
                package net.neoforged.neoforge.client.event;
                public class RenderLevelStageEvent {
                    public enum Stage { AFTER_PARTICLES }
                    public Stage getStage(){return null;} public net.minecraft.client.Camera getCamera(){return null;}
                    public com.mojang.blaze3d.vertex.PoseStack getPoseStack(){return null;} public State getLevelRenderState(){return null;}
                    public static class State { public CameraState cameraRenderState; }
                    public static class CameraState { public net.minecraft.world.phys.Vec3 pos; }
                }
            """
        )
        entries.forEach { (path, source) -> put(api, path, source) }
    }
}
