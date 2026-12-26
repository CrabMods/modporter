package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612AccessWidenings
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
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

    private fun run(bound: Bound, widenings: Neo2612AccessWidenings = Neo2612AccessWidenings()): Pair<String, Map<Path, String>> {
        val rule = Neo2612RenderContracts(bound.project, bound.units, bound.solver, widenings)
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
        assertTrue(helper.contains("QUADS.draw(mesh)") && helper.contains("TRIANGLE_STRIP.draw(mesh)"), helper)
        assertTrue(Regex("\\.draw\\(mesh\\)").findAll(helper).count() >= 2, helper)
        assertFalse(helper.substringBefore("drawWeatherQuads").contains("mesh.close()"), helper)
        assertFalse(helper.substringAfter("rt.draw(mesh)").contains("mesh.close()"), helper)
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

    @Test fun `an immediate block entity quad submits all four colours through the recorder`() {
        val source = """
            package example;
            import com.mojang.blaze3d.vertex.*;
            import com.mojang.blaze3d.vertex.BufferUploader;
            import com.mojang.blaze3d.systems.RenderSystem;
            import net.minecraft.client.renderer.GameRenderer;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
            class Lamp implements BlockEntityRenderer<Object> {
                public void render(Object block, float tick, PoseStack pose, MultiBufferSource output, int light, int overlay) {
                    RenderSystem.enableBlend();
                    RenderSystem.enableDepthTest();
                    RenderSystem.defaultBlendFunc();
                    RenderSystem.setShader(GameRenderer::getPositionColorShader);
                    RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
                    face(pose);
                    RenderSystem.disableBlend();
                }
                private static void face(PoseStack pose) {
                    Tesselator tess = Tesselator.getInstance();
                    BufferBuilder mesh = tess.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
                    mesh.addVertex(1,2,3).setColor(1,2,3,4);
                    mesh.addVertex(2,2,3).setColor(2,3,4,5);
                    mesh.addVertex(2,3,3).setColor(3,4,5,6);
                    mesh.addVertex(1,3,3).setColor(4,5,6,7);
                    BufferUploader.drawWithShader(mesh.buildOrThrow());
                }
            }
        """
        val (out, _) = run(bind("quad", mapOf("example/Lamp.java" to source)))
        assertTrue("face(pose, output.getBuffer(" in out && "DEBUG_FILLED_BOX" in out, out)
        assertFalse("BufferUploader" in out || "enableBlend()" in out, out)
        assertTrue(out.split(".addVertex(").size == 5 && ".setColor(4,5,6,7)" in out, out)
        val other = bind("strip", mapOf("example/Lamp.java" to source.replace("Mode.QUADS", "Mode.TRIANGLE_STRIP")))
        assertTrue(com.modporter.rules.neoforge1211to2612.Neo2612BlockQuadSubmissions.plan(other.units.single()) == null)
    }

    @Test fun `independent line pairs forwarded into helpers acquire a per vertex width without connecting segments`() {
        val bound = bind("linePairs", mapOf("example/Preview.java" to """
            package example;
            import com.mojang.blaze3d.vertex.VertexConsumer;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.client.renderer.GameRenderer;
            class Preview {
                void draw(net.minecraft.client.renderer.MultiBufferSource.BufferSource buffers) {
                    var out = buffers.getBuffer(RenderType.lines());
                    pair(out, 1);
                    pair(out, 4);
                    com.mojang.blaze3d.systems.RenderSystem.setShader(GameRenderer::getPositionColorShader);
                    com.mojang.blaze3d.systems.RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
                    var separate = buffers.getBuffer(net.minecraft.client.renderer.RenderType.LINES);
                    pair(separate, 7);
                }
                private static void pair(VertexConsumer out, float x) {
                    out.addVertex(x, 0, 0).setColor(1, 2, 3, 255).setNormal(1, 0, 0);
                    out.addVertex(x + 1, 0, 0).setColor(1, 2, 3, 255).setNormal(1, 0, 0);
                }
            }
        """))
        val (output, generated) = run(bound)
        assertTrue("LegacyLineStrips.segments(buffers)" in output, output)
        assertTrue(output.split("LegacyLineStrips.segments(buffers)").size == 3, output)
        assertFalse("RenderSystem.setShader(" in output, output)
        assertFalse("LegacyLineStrips.begin(" in output)
        val helper = generated.values.single { "class LegacyLineStrips" in it }
        assertTrue("getAppropriateLineWidth(), false)" in helper)
        assertTrue("if (!this.connected)" in helper && ".setLineWidth(this.width)" in helper)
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

    @Test fun `standalone RenderLevelStageEvent stage guard and RenderType lines migrate to 26_1_2`() {
        val bound = bind("stage-and-lines", mapOf("example/StageHook.java" to """
            package example;
            import net.minecraft.client.Camera;
            import net.minecraft.client.renderer.RenderType;
            import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
            public class StageHook {
                public static void onRender(RenderLevelStageEvent event) {
                    if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_SKY) return;
                    Camera cam = event.getCamera();
                    RenderType rt = RenderType.lines();
                }
            }
        """))
        val (printed, _) = run(bound)
        assertTrue(printed.contains("RenderLevelStageEvent.AfterSky event"), printed)
        assertTrue(printed.contains("Camera cam = net.minecraft.client.Minecraft.getInstance().gameRenderer.getMainCamera();"), printed)
        val context = com.modporter.routes.MigrationEngine.context(
            com.modporter.routes.MigrationRoutes.planner.plan(
                com.modporter.platforms.PlatformCoordinate("neoforge", "1.21.1"),
                com.modporter.platforms.PlatformCoordinate("neoforge", "26.1.2")
            ),
            allowExperimental = true
        )
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(bound.solver))
        val passResult = com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass(context, { config }, { bound.solver }).apply(bound.project)
        assertTrue(passResult.errors.isEmpty(), passResult.errors.joinToString())
        val passText = bound.project.resolve("src/main/java/example/StageHook.java").readText()
        assertTrue(passText.contains("RenderTypes.lines()"), passText)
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
            "net/minecraft/client/Minecraft.java" to "package net.minecraft.client; public class Minecraft { public net.minecraft.client.renderer.GameRenderer gameRenderer; public Object level; public static Minecraft getInstance(){return null;} }",
            "net/minecraft/client/renderer/entity/EntityRenderDispatcher.java" to "package net.minecraft.client.renderer.entity; public class EntityRenderDispatcher { public net.minecraft.client.Camera camera; public net.minecraft.client.Options options; }",
            "net/minecraft/client/renderer/GameRenderer.java" to "package net.minecraft.client.renderer; public class GameRenderer { public static Object getPositionColorShader(){return null;} public net.minecraft.client.Camera getMainCamera(){return null;} }",
            "net/minecraft/client/renderer/ShaderInstance.java" to "package net.minecraft.client.renderer; public class ShaderInstance { public ShaderInstance(Object p, net.minecraft.resources.ResourceLocation id, Object fmt){} }",
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation {}",
            "net/minecraft/client/renderer/RenderType.java" to """
                package net.minecraft.client.renderer;
                public class RenderType {
                    public static class CompositeRenderType extends RenderType {}
                    public static final CompositeRenderType LINES = null;
                    public static RenderType lineStrip() { return null; }
                    public static RenderType lines() { return LINES; }
                }
            """,
            "net/minecraft/client/renderer/blockentity/BlockEntityRenderer.java" to "package net.minecraft.client.renderer.blockentity; public interface BlockEntityRenderer<T> {}",
            "net/minecraft/client/renderer/MultiBufferSource.java" to """
                package net.minecraft.client.renderer;
                public interface MultiBufferSource {
                    com.mojang.blaze3d.vertex.VertexConsumer getBuffer(RenderType type);
                    class BufferSource implements MultiBufferSource {
                        public com.mojang.blaze3d.vertex.VertexConsumer getBuffer(RenderType type) { return null; }
                    }
                }
            """,
            "net/minecraft/core/particles/DustParticleOptions.java" to "package net.minecraft.core.particles; public class DustParticleOptions { public DustParticleOptions(org.joml.Vector3f color,float scale){} }",
            "net/createmod/catnip/theme/Color.java" to "package net.createmod.catnip.theme; public class Color { public Color(int packed) {} public org.joml.Vector3f asVectorF() { return new org.joml.Vector3f(0, 0, 0); } }",
            "net/minecraft/util/Mth.java" to "package net.minecraft.util; public class Mth { public static int color(float r,float g,float b){return 0;} }",
            "com/mojang/blaze3d/vertex/VertexConsumer.java" to """
                package com.mojang.blaze3d.vertex;
                public interface VertexConsumer {
                    VertexConsumer addVertex(float x, float y, float z);
                    VertexConsumer setColor(int r, int g, int b, int a);
                    VertexConsumer setNormal(float x, float y, float z);
                }
            """,
            "com/mojang/blaze3d/vertex/MeshData.java" to "package com.mojang.blaze3d.vertex; public class MeshData {}",
            "com/mojang/blaze3d/vertex/BufferBuilder.java" to "package com.mojang.blaze3d.vertex; public class BufferBuilder { public MeshData buildOrThrow(){return null;} }",
            "com/mojang/blaze3d/vertex/VertexFormat.java" to "package com.mojang.blaze3d.vertex; public class VertexFormat { public enum Mode { QUADS, TRIANGLE_STRIP } }",
            "com/mojang/blaze3d/vertex/DefaultVertexFormat.java" to "package com.mojang.blaze3d.vertex; public class DefaultVertexFormat { public static final Object POSITION_COLOR=null; }",
            "com/mojang/blaze3d/vertex/Tesselator.java" to "package com.mojang.blaze3d.vertex; public class Tesselator { public static Tesselator getInstance(){return null;} public BufferBuilder begin(VertexFormat.Mode mode,Object format){return null;} }",
            "com/mojang/blaze3d/vertex/BufferUploader.java" to "package com.mojang.blaze3d.vertex; public class BufferUploader { public static void drawWithShader(MeshData mesh){} }",
            "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; public class PoseStack {}",
            "com/mojang/blaze3d/vertex/VertexBuffer.java" to """
                package com.mojang.blaze3d.vertex;
                public class VertexBuffer {
                    public enum Usage { STATIC, DYNAMIC }
                    public VertexBuffer(Usage usage) {}
                    public void bind() {}
                    public void upload(MeshData mesh) {}
                    public void drawWithShader(org.joml.Matrix4f mv, org.joml.Matrix4f proj, Object shader) {}
                    public static void unbind() {}
                }
            """.trimIndent(),
            "net/minecraft/client/renderer/LevelRenderer.java" to """
                package net.minecraft.client.renderer;
                public class LevelRenderer {
                    public int rainSoundTime;
                    public com.mojang.blaze3d.vertex.VertexBuffer skyBuffer;
                    public com.mojang.blaze3d.vertex.VertexBuffer darkBuffer;
                }
            """.trimIndent(),
            "net/minecraft/data/models/ItemModelGenerators.java" to """
                package net.minecraft.data.models;
                public class ItemModelGenerators {
                    public record TrimModelData(String name, Object material, java.util.Map<Object, String> override) {}
                    public static final java.util.List<TrimModelData> GENERATED_TRIM_MODELS = java.util.List.of();
                }
            """.trimIndent(),
            "com/mojang/blaze3d/systems/RenderSystem.java" to "package com.mojang.blaze3d.systems; public class RenderSystem { public static void enableBlend(){} public static void defaultBlendFunc(){} public static void blendFunc(int a,int b){} public static void disableCull(){} public static void depthMask(boolean b){} public static void setShader(java.util.function.Supplier<Object> s){} public static void setShaderColor(float r,float g,float b,float a){} public static void enableCull(){} public static void disableBlend(){} }",
            "net/neoforged/neoforge/client/event/RenderLevelStageEvent.java" to """
                package net.neoforged.neoforge.client.event;
                public class RenderLevelStageEvent {
                    public enum Stage { AFTER_PARTICLES, AFTER_SKY }
                    public Stage getStage(){return null;} public net.minecraft.client.Camera getCamera(){return null;}
                    public com.mojang.blaze3d.vertex.PoseStack getPoseStack(){return null;} public State getLevelRenderState(){return null;}
                    public static class State { public CameraState cameraRenderState; }
                    public static class CameraState { public net.minecraft.world.phys.Vec3 pos; }
                }
            """
        )
        entries.forEach { (path, source) -> put(api, path, source) }
    }

    @Test fun `level renderer weather rainSoundTime, sky buffers and vertex buffer shader colors migrate with widenings`() {
        val widenings = Neo2612AccessWidenings()
        val bound = bind("sky-weather", mapOf(
            "example/Sky.java" to """
                package example;
                import com.mojang.blaze3d.systems.RenderSystem;
                import com.mojang.blaze3d.vertex.VertexBuffer;
                import net.minecraft.client.renderer.LevelRenderer;
                public class Sky {
                    void render(LevelRenderer lr) {
                        lr.rainSoundTime++;
                        lr.rainSoundTime = 0;
                        VertexBuffer sky = lr.skyBuffer;
                        VertexBuffer dark = lr.darkBuffer;
                        RenderSystem.setShaderColor(1.0F, 0.5F, 0.25F, 1.0F);
                    }
                }
            """.trimIndent(),
            "example/Unrelated.java" to """
                package example;
                import com.mojang.blaze3d.systems.RenderSystem;
                public class Unrelated {
                    void tint() {
                        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
                    }
                }
            """.trimIndent()
        ))
        val (printed, generated) = run(bound, widenings)
        assertTrue(printed.contains("lr.weatherEffectRenderer.rainSoundTime++;"), printed)
        assertTrue(printed.contains("lr.weatherEffectRenderer.rainSoundTime = 0;"), printed)
        assertTrue(printed.contains("LegacyVertexBuffer.sky(lr)"), printed)
        assertTrue(printed.contains("LegacyVertexBuffer.dark(lr)"), printed)
        assertTrue(printed.contains("LegacyVertexBuffer.setShaderColor(1.0F, 0.5F, 0.25F, 1.0F);"), printed)
        assertTrue(printed.contains("RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);"), printed)
        assertTrue(generated.values.any { it.contains("class LegacyVertexBuffer") }, generated.keys.toString())
        val atEntries = widenings.entries(bound.project).map { it.line }
        assertTrue("public net.minecraft.client.renderer.LevelRenderer weatherEffectRenderer" in atEntries, atEntries.toString())
        assertTrue("public net.minecraft.client.renderer.WeatherEffectRenderer rainSoundTime" in atEntries, atEntries.toString())
        assertTrue("public net.minecraft.client.renderer.LevelRenderer skyRenderer" in atEntries, atEntries.toString())
    }

    @Test fun `full pass renames VertexBuffer and ItemModelGenerators and emits their legacy helpers`() {
        val project = temp.resolve("full-pass").createDirectories()
        put(project, "gradle.properties", "mod_id=example\n")
        val api = project.resolve("api").createDirectories()
        api(api)
        val items = project.resolve("src/main/java/example/Items.java").also {
            it.parent.createDirectories()
            it.writeText("""
                package example;
                import net.minecraft.data.models.ItemModelGenerators;
                public class Items {
                    Object trims() {
                        ItemModelGenerators.TrimModelData d = new ItemModelGenerators.TrimModelData("gold", null, java.util.Map.of());
                        return d != null ? ItemModelGenerators.GENERATED_TRIM_MODELS : null;
                    }
                }
            """.trimIndent())
        }
        val sky = project.resolve("src/main/java/example/Stars.java").also {
            it.parent.createDirectories()
            it.writeText("""
                package example;
                import com.mojang.blaze3d.vertex.VertexBuffer;
                public class Stars {
                    VertexBuffer buf = new VertexBuffer(VertexBuffer.Usage.STATIC);
                }
            """.trimIndent())
        }
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(project.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        val result = Neo2612ApiTypesPass(context, { config }, { solver }, mixins = Neo2612GeneratedMixins()).apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val itemsText = items.readText()
        val starsText = sky.readText()
        assertTrue(itemsText.contains("LegacyItemModelGenerators"), itemsText)
        assertTrue(starsText.contains("LegacyVertexBuffer"), starsText)
        assertTrue(project.resolve("src/main/java/com/modporter/generated/example/v2612/datagen/LegacyItemModelGenerators.java").toFile().exists())
        assertTrue(project.resolve("src/main/java/com/modporter/generated/example/v2612/client/LegacyVertexBuffer.java").toFile().exists())
    }

    @Test fun `standalone ShaderInstance reference also emits LegacyUniform and LegacyWorldGeometry`() {
        val bound = bind("shader-only", mapOf(
            "example/Shaders.java" to """
                package example;
                import net.minecraft.client.renderer.ShaderInstance;
                public class Shaders {
                    public ShaderInstance current;
                }
            """.trimIndent()
        ))
        val (printed, generated) = run(bound)
        assertTrue(printed.contains("LegacyShaderInstance"), printed)
        val names = generated.keys.map { it.fileName.toString() }.toSet()
        assertTrue("LegacyShaderInstance.java" in names, names.toString())
        assertTrue("LegacyUniform.java" in names, names.toString())
        assertTrue("LegacyWorldGeometry.java" in names, names.toString())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
        generated.values.forEach { parser.parse(it).result.orElseThrow() }
    }

    @Test fun `Vec3 toVector3f from fresh or unreassigned local Vec3 converts while nullable parameter refuses`() {
        val vecStub = "net/minecraft/world/phys/Vec3.java" to """
            package net.minecraft.world.phys;
            public class Vec3 {
                public final double x, y, z;
                public Vec3(double x, double y, double z) { this.x = x; this.y = y; this.z = z; }
                public org.joml.Vector3f toVector3f() { return new org.joml.Vector3f((float) x, (float) y, (float) z); }
            }
        """
        val api = temp.resolve("vec3-api").createDirectories()
        vecStub.let { (p, c) -> api.resolve(p).also { it.parent.createDirectories() }.writeText(c.trimIndent()) }
        api.resolve("org/joml/Vector3f.java").also { it.parent.createDirectories() }.writeText("package org.joml; public class Vector3f { public Vector3f(float x, float y, float z) {} }")
        api.resolve("net/minecraft/core/particles/DustParticleOptions.java").also { it.parent.createDirectories() }.writeText(
            "package net.minecraft.core.particles; public class DustParticleOptions { public DustParticleOptions(org.joml.Vector3f color, float scale) {} }"
        )
        fun bindWithVec(label: String, body: String): Bound {
            val root = temp.resolve(label).createDirectories()
            root.resolve("gradle.properties").writeText("mod_id=example\n")
            val src = root.resolve("src/main/java/example/VecDust.java").also { it.parent.createDirectories() }
            src.writeText(body.trimIndent())
            val solver = CombinedTypeSolver()
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
            solver.add(JavaParserTypeSolver(api, config))
            solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config))
            solver.add(ReflectionTypeSolver())
            val unit = JavaParser(config).parse(src).result.orElseThrow()
            LexicalPreservingPrinter.setup(unit)
            return Bound(root, listOf(unit), solver)
        }
        val ok = bindWithVec("vec3-ok", """
            package example;
            import net.minecraft.core.particles.DustParticleOptions;
            import net.minecraft.world.phys.Vec3;
            public class VecDust {
                void emit() {
                    Vec3 color = new Vec3(0.85D, 0.655D, 0.0D);
                    new DustParticleOptions(color.toVector3f(), 1.0F);
                    new DustParticleOptions(new Vec3(1.0D, 0.0D, 0.0D).toVector3f(), 0.5F);
                }
            }
        """)
        val (printed, _) = run(ok)
        assertTrue(printed.contains("LegacyRenderColors.dust(color.toVector3f(), 1.0F)"), printed)
        assertTrue(printed.contains("LegacyRenderColors.dust(new Vec3(1.0D, 0.0D, 0.0D).toVector3f(), 0.5F)"), printed)

        val bad = bindWithVec("vec3-param", """
            package example;
            import net.minecraft.core.particles.DustParticleOptions;
            import net.minecraft.world.phys.Vec3;
            public class VecDust {
                void emit(Vec3 color) {
                    new DustParticleOptions(color.toVector3f(), 1.0F);
                }
            }
        """)
        val unit = bad.units.single()
        val failure = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException::class.java) {
            Neo2612RenderContracts(bad.project, bad.units, bad.solver).plan(unit)
        }
        assertTrue(failure.message.orEmpty().contains("no retained aliases"), failure.message)
    }
}
