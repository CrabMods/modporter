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

class Neo2612BlockOutlineContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value) }
    @Test fun `outline extraction preserves box colors and suppresses vanilla only through its deferred callback`() {
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        mapOf(
            "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; public class PoseStack { public void translate(double x,double y,double z) {} }",
            "com/mojang/blaze3d/vertex/VertexConsumer.java" to """
                package com.mojang.blaze3d.vertex;
                public interface VertexConsumer {
                    VertexConsumer addVertex(float x, float y, float z);
                    VertexConsumer setColor(int r, int g, int b, int a);
                    VertexConsumer setNormal(float x, float y, float z);
                }
            """,
            "net/minecraft/world/phys/AABB.java" to "package net.minecraft.world.phys; public class AABB {}",
            "net/minecraft/client/renderer/RenderType.java" to "package net.minecraft.client.renderer; public class RenderType { public static final RenderType LINES = new RenderType(); }",
            "net/minecraft/client/renderer/MultiBufferSource.java" to "package net.minecraft.client.renderer; public interface MultiBufferSource { com.mojang.blaze3d.vertex.VertexConsumer getBuffer(RenderType type); }",
            "net/minecraft/client/renderer/LevelRenderer.java" to """
                package net.minecraft.client.renderer;
                public class LevelRenderer { public static void renderLineBox(com.mojang.blaze3d.vertex.PoseStack pose, com.mojang.blaze3d.vertex.VertexConsumer consumer, net.minecraft.world.phys.AABB box, float r,float g,float b,float a) {} }
            """.trimIndent(),
            "net/neoforged/neoforge/client/event/RenderHighlightEvent.java" to """
                package net.neoforged.neoforge.client.event;
                public class RenderHighlightEvent { public static class Block {
                    public com.mojang.blaze3d.vertex.PoseStack getPoseStack() { return null; }
                    public net.minecraft.client.renderer.MultiBufferSource getMultiBufferSource() { return null; }
                    public void setCanceled(boolean value) {}
                } }
            """.trimIndent()
        ).forEach { (name, value) -> put(api, name, value) }
        val file = put(source, "src/main/java/example/Outline.java", """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import com.mojang.blaze3d.vertex.VertexConsumer;
            import net.minecraft.client.renderer.LevelRenderer;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.world.phys.AABB;
            import net.neoforged.neoforge.client.event.RenderHighlightEvent;
            class Outline {
                java.util.List<AABB> boxes;
                void draw(RenderHighlightEvent.Block event) {
                    float red = 0;
                    PoseStack pose = event.getPoseStack();
                    MultiBufferSource buffer = event.getMultiBufferSource();
                    VertexConsumer vertices = buffer.getBuffer(RenderType.LINES);
                    for (AABB box : boxes) {
                        red += 0.1F;
                        LevelRenderer.renderLineBox(pose, vertices, box, red, 1, 0, 0.4F);
                    }
                    event.setCanceled(true);
                }
            }
        """.trimIndent())
        fun run(root: Path = source): com.modporter.core.pipeline.PassResult {
            val solver = CombinedTypeSolver()
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
            solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
            val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
            return Neo2612ApiTypesPass(context, { config }, { solver }).apply(root)
        }
        val supported = file.readText()
        val unsupported = supported.replace("for (AABB", "pose.translate(1, 2, 3); for (AABB")
        file.writeText(unsupported)
        val refused = run()
        assertTrue(refused.errors.any { "mutated or escapes" in it }, refused.errors.joinToString())
        assertEquals(unsupported, file.readText())
        file.writeText(supported)
        val boxes = temp.resolve("boxes-only").createDirectories()
        put(boxes, "gradle.properties", "mod_id=example\n")
        put(boxes, "src/main/java/example/Outline.java", supported)
        val boxesResult = run(boxes)
        assertTrue(boxesResult.errors.isEmpty(), boxesResult.errors.joinToString())
        val boxesRoot = boxes.resolve("src/main/java/com/modporter/generated/example/v2612")
        val boxesOnly = boxesRoot.resolve("render/LegacyBlockOutline.java").readText()
        assertFalse("LegacyLineStrips" in boxesOnly || boxesRoot.resolve("client/LegacyLineStrips.java").exists(), boxesOnly)
        assertTrue("ShapeRenderer.renderShape(poses, vertices, shape, 0, 0, 0, color, lineWidth())" in boxesOnly)
        put(source, "src/main/java/example/Segments.java", """
            package example;
            import com.mojang.blaze3d.vertex.VertexConsumer;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.RenderType;
            public class Segments {
                static void draw(MultiBufferSource buffers) {
                    VertexConsumer lines = buffers.getBuffer(RenderType.LINES);
                    lines.addVertex(0, 0, 0).setColor(1, 2, 3, 4).setNormal(0, 1, 0);
                    lines.addVertex(1, 0, 0).setColor(1, 2, 3, 4).setNormal(0, 1, 0);
                }
            }
        """.trimIndent())
        val result = run()
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("draw(net.neoforged.neoforge.client.event.ExtractBlockOutlineRenderStateEvent event)"), output)
        assertTrue(output.contains("red += 0.1F;"), output)
        assertTrue(output.contains("modporterOutline.lineBox(box, red, 1, 0, 0.4F)"), output)
        assertTrue(output.contains("modporterOutline.cancel(true);"), output)
        assertTrue(output.contains("modporterOutline.submit();"), output)
        assertTrue(output.indexOf("modporterOutline.cancel(true);") < output.indexOf("modporterOutline.submit();"), output)
        assertFalse(output.contains("setCanceled("), output)
        assertFalse(output.contains("import net.minecraft.client.renderer.RenderType;"), output)
        val render = source.resolve("src/main/java/com/modporter/generated/example/v2612")
        val outline = render.resolve("render/LegacyBlockOutline.java").readText()
        assertTrue("LegacyLineStrips.nativeSegments(vertices), shape, 0, 0, 0, color, lineWidth()" in outline, outline)
        val adapter = render.resolve("client/LegacyLineStrips.java").readText()
        assertTrue("vertices instanceof Strip strip && !strip.connected" in adapter && "return strip.target;" in adapter)
    }

    @Test fun `outline shapes drawn through private helpers with the vanilla edge loop become recorded shapes`() {
        val source = temp.resolve("helpers").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("helpers-api")
        mapOf(
            "org/joml/Matrix4f.java" to "package org.joml; public class Matrix4f {}",
            "com/mojang/blaze3d/vertex/PoseStack.java" to """
                package com.mojang.blaze3d.vertex;
                public class PoseStack { public Pose last() { return null; } public void translate(double x,double y,double z) {}
                    public static final class Pose { public org.joml.Matrix4f pose() { return null; } } }
            """.trimIndent(),
            "com/mojang/blaze3d/vertex/VertexConsumer.java" to """
                package com.mojang.blaze3d.vertex;
                public interface VertexConsumer {
                    VertexConsumer addVertex(org.joml.Matrix4f pose, float x, float y, float z);
                    VertexConsumer addVertex(PoseStack.Pose pose, float x, float y, float z);
                    VertexConsumer setColor(float r, float g, float b, float a);
                    VertexConsumer setNormal(PoseStack.Pose pose, float x, float y, float z);
                }
            """.trimIndent(),
            "net/minecraft/util/Mth.java" to "package net.minecraft.util; public class Mth { public static float sqrt(float v) { return v; } }",
            "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos { public int getX() { return 0; } public int getY() { return 0; } public int getZ() { return 0; } }",
            "net/minecraft/world/phys/shapes/VoxelShape.java" to """
                package net.minecraft.world.phys.shapes;
                public class VoxelShape { public void forAllEdges(Shapes.DoubleLineConsumer action) {} }
            """.trimIndent(),
            "net/minecraft/world/phys/shapes/Shapes.java" to """
                package net.minecraft.world.phys.shapes;
                public class Shapes { public interface DoubleLineConsumer { void consume(double a, double b, double c, double d, double e, double f); } public static VoxelShape block() { return null; } }
            """.trimIndent(),
            "net/minecraft/world/phys/AABB.java" to "package net.minecraft.world.phys; public class AABB {}",
            "net/minecraft/world/phys/BlockHitResult.java" to "package net.minecraft.world.phys; public class BlockHitResult { public net.minecraft.core.BlockPos getBlockPos() { return null; } }",
            "net/minecraft/client/Camera.java" to "package net.minecraft.client; public class Camera { public double x() { return 0; } }",
            "net/minecraft/client/renderer/RenderType.java" to "package net.minecraft.client.renderer; public class RenderType { public static final RenderType LINES = new RenderType(); public static RenderType lines() { return LINES; } }",
            "net/minecraft/client/renderer/MultiBufferSource.java" to "package net.minecraft.client.renderer; public interface MultiBufferSource { com.mojang.blaze3d.vertex.VertexConsumer getBuffer(RenderType type); }",
            "net/minecraft/client/renderer/LevelRenderer.java" to """
                package net.minecraft.client.renderer;
                public class LevelRenderer { public static void renderLineBox(com.mojang.blaze3d.vertex.PoseStack pose, com.mojang.blaze3d.vertex.VertexConsumer consumer, net.minecraft.world.phys.AABB box, float r,float g,float b,float a) {} }
            """.trimIndent(),
            "net/neoforged/neoforge/client/event/RenderHighlightEvent.java" to """
                package net.neoforged.neoforge.client.event;
                public class RenderHighlightEvent { public static class Block {
                    public com.mojang.blaze3d.vertex.PoseStack getPoseStack() { return null; }
                    public net.minecraft.client.renderer.MultiBufferSource getMultiBufferSource() { return null; }
                    public net.minecraft.world.phys.BlockHitResult getTarget() { return null; }
                    public net.minecraft.client.Camera getCamera() { return null; }
                    public void setCanceled(boolean value) {}
                } }
            """.trimIndent()
        ).forEach { (name, value) -> put(api, name, value) }
        val supported = """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import com.mojang.blaze3d.vertex.VertexConsumer;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.core.BlockPos;
            import net.minecraft.util.Mth;
            import net.minecraft.world.phys.shapes.Shapes;
            import net.minecraft.world.phys.shapes.VoxelShape;
            import net.neoforged.neoforge.client.event.RenderHighlightEvent;
            class Outline {
                static boolean enabled;
                static void draw(RenderHighlightEvent.Block event) {
                    BlockPos pos = event.getTarget().getBlockPos();
                    if (!enabled) return;
                    event.setCanceled(true);
                    VertexConsumer lines = event.getMultiBufferSource().getBuffer(RenderType.lines());
                    double camX = event.getCamera().x();
                    renderHitOutline(event.getPoseStack(), lines, camX, pos, Shapes.block());
                }
                private static void renderHitOutline(PoseStack pPoseStack, VertexConsumer pConsumer, double pCamX, BlockPos pPos, VoxelShape shape) {
                    renderShape(pPoseStack, pConsumer, shape, (double) pPos.getX() - pCamX, (double) pPos.getY(), (double) pPos.getZ(), 0.0F, 0.0F, 0.0F, 0.4F);
                }
                private static void renderShape(PoseStack pPoseStack, VertexConsumer pConsumer, VoxelShape pShape, double pX, double pY, double pZ, float pRed, float pGreen, float pBlue, float pAlpha) {
                    PoseStack.Pose posestack${'$'}pose = pPoseStack.last();
                    pShape.forAllEdges((a, b, c, d, e, f) -> {
                        float dx = (float) (d - a);
                        float dy = (float) (e - b);
                        float dz = (float) (f - c);
                        float length = Mth.sqrt(dx * dx + dy * dy + dz * dz);
                        dx /= length;
                        dy /= length;
                        dz /= length;
                        pConsumer.addVertex(posestack${'$'}pose.pose(), (float) (a + pX), (float) (b + pY), (float) (c + pZ)).setColor(pRed, pGreen, pBlue, pAlpha).setNormal(posestack${'$'}pose, dx, dy, dz);
                        pConsumer.addVertex(posestack${'$'}pose.pose(), (float) (d + pX), (float) (e + pY), (float) (f + pZ)).setColor(pRed, pGreen, pBlue, pAlpha).setNormal(posestack${'$'}pose, dx, dy, dz);
                    });
                }
            }
        """.trimIndent()
        fun run(root: Path): com.modporter.core.pipeline.PassResult {
            val solver = CombinedTypeSolver()
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
            solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
            val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
            return Neo2612ApiTypesPass(context, { config }, { solver }).apply(root)
        }
        val file = put(source, "src/main/java/example/Outline.java", supported)
        val result = run(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("static void draw(net.neoforged.neoforge.client.event.ExtractBlockOutlineRenderStateEvent event)"), output)
        assertTrue(output.contains("com.modporter.generated.example.v2612.render.LegacyBlockOutline modporterOutline = new com.modporter.generated.example.v2612.render.LegacyBlockOutline(event);"), output)
        // Every exit seals what was drawn so far, as 1.21.1 had already drawn it.
        assertTrue(output.contains("modporterOutline.submit();\n            return;") || output.contains("{ modporterOutline.submit(); return; }") ||
            Regex("""modporterOutline\.submit\(\);\s*return;""").containsMatchIn(output), output)
        assertTrue(output.contains("modporterOutline.cancel(true);"), output)
        assertTrue(output.contains("event.getHitResult().getBlockPos()"), output)
        assertTrue(output.contains("renderHitOutline(modporterOutline, camX, pos, Shapes.block());"), output)
        assertTrue(output.contains("renderHitOutline(com.modporter.generated.example.v2612.render.LegacyBlockOutline pPoseStack, double pCamX"), output)
        assertTrue(output.contains("renderShape(pPoseStack, shape, (double) pPos.getX() - pCamX"), output)
        assertTrue(output.contains("pPoseStack.shape(pShape, pX, pY, pZ, pRed, pGreen, pBlue, pAlpha);"), output)
        assertFalse(output.contains("forAllEdges"), output)
        assertFalse(output.contains("getMultiBufferSource"), output)
        // An inline line buffer and an edge loop over a constant shape with float offsets and literal colour.
        val giant = """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import com.mojang.blaze3d.vertex.VertexConsumer;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.core.BlockPos;
            import net.minecraft.util.Mth;
            import net.minecraft.world.phys.shapes.Shapes;
            import net.minecraft.world.phys.shapes.VoxelShape;
            import net.neoforged.neoforge.client.event.RenderHighlightEvent;
            class Giant {
                private static final VoxelShape GIANT = Shapes.block();
                static void draw(RenderHighlightEvent.Block event) {
                    BlockPos pos = event.getTarget().getBlockPos();
                    event.setCanceled(true);
                    renderGiant(event.getPoseStack(), event.getMultiBufferSource().getBuffer(RenderType.lines()), event.getCamera().x(), pos);
                }
                private static void renderGiant(PoseStack poseStack, VertexConsumer consumer, double camX, BlockPos pos) {
                    PoseStack.Pose last = poseStack.last();
                    float posX = pos.getX() - (float) camX;
                    float posY = pos.getY();
                    float posZ = pos.getZ();
                    GIANT.forAllEdges((x, y, z, x1, y1, z1) -> {
                        float xSize = (float) (x1 - x);
                        float ySize = (float) (y1 - y);
                        float zSize = (float) (z1 - z);
                        float sqrt = Mth.sqrt(xSize * xSize + ySize * ySize + zSize * zSize);
                        xSize /= sqrt;
                        ySize /= sqrt;
                        zSize /= sqrt;
                        consumer.addVertex(last.pose(), (float) (x + posX), (float) (y + posY), (float) (z + posZ)).setColor(0.0F, 0.0F, 0.0F, 0.45F).setNormal(last, xSize, ySize, zSize);
                        consumer.addVertex(last.pose(), (float) (x1 + posX), (float) (y1 + posY), (float) (z1 + posZ)).setColor(0.0F, 0.0F, 0.0F, 0.45F).setNormal(last, xSize, ySize, zSize);
                    });
                }
            }
        """.trimIndent()
        val giantRoot = temp.resolve("helpers-giant").createDirectories()
        put(giantRoot, "gradle.properties", "mod_id=example\n")
        val giantFile = put(giantRoot, "src/main/java/example/Giant.java", giant)
        val giantResult = run(giantRoot)
        assertTrue(giantResult.errors.isEmpty(), giantResult.errors.joinToString())
        val giantOutput = giantFile.readText()
        assertTrue(giantOutput.contains("renderGiant(modporterOutline, event.getCamera().x(), pos);"), giantOutput)
        assertTrue(giantOutput.contains("poseStack.shape(GIANT, posX, posY, posZ, 0.0F, 0.0F, 0.0F, 0.45F);"), giantOutput)
        assertTrue(giantOutput.contains("float posX = pos.getX() - (float) camX;"), giantOutput)
        assertFalse(giantOutput.contains("poseStack.last()"), giantOutput)
        // A colour that differs between the two vertices of an edge is not the vanilla loop.
        val split = giant.replaceFirst("setColor(0.0F, 0.0F, 0.0F, 0.45F)", "setColor(1.0F, 0.0F, 0.0F, 0.45F)")
        val splitRoot = temp.resolve("helpers-giant-split").createDirectories()
        put(splitRoot, "gradle.properties", "mod_id=example\n")
        val splitFile = put(splitRoot, "src/main/java/example/Giant.java", split)
        assertTrue(run(splitRoot).errors.isNotEmpty())
        assertEquals(split, splitFile.readText())
        val template = source.resolve("src/main/java/com/modporter/generated/example/v2612/render/LegacyBlockOutline.java").readText()
        assertTrue(template.contains("ShapeRenderer.renderShape(poses, vertices, shape, x, y, z, color, lineWidth)"), template)
        assertTrue("LegacyLineStrips.nativeSegments(vertices)" in template, template)
        val refused = listOf(
            // The helper also draws outside the outline handler.
            supported.replace("private static void renderHitOutline(", "static void other(PoseStack pose, VertexConsumer lines) { renderShape(pose, lines, Shapes.block(), 0, 0, 0, 1F, 1F, 1F, 1F); }\n    private static void renderHitOutline("),
            // An edge loop that is not the vanilla one keeps the buffer as a receiver.
            supported.replace("dz /= length;", "dz /= length * 2;"),
            // A draw that could run after the handler returned.
            supported.replace("renderHitOutline(event.getPoseStack(), lines, camX, pos, Shapes.block());", "Runnable later = () -> renderHitOutline(event.getPoseStack(), lines, camX, pos, Shapes.block());"),
            // A non-literal cancellation.
            supported.replace("event.setCanceled(true);", "event.setCanceled(enabled);"))
        for ((index, text) in refused.withIndex()) {
            val root = temp.resolve("helpers-refused-$index").createDirectories()
            put(root, "gradle.properties", "mod_id=example\n")
            val refusedFile = put(root, "src/main/java/example/Outline.java", text)
            assertTrue(run(root).errors.isNotEmpty(), "unsupported outline transport accepted: $index")
            assertEquals(text, refusedFile.readText())
        }
    }

    @Test fun `unused LevelRenderer local is dropped while used getLevelRenderer still refuses`() {
        val api = temp.resolve("dead-lr-api")
        put(api, "com/mojang/blaze3d/vertex/PoseStack.java", "package com.mojang.blaze3d.vertex; public class PoseStack {}")
        put(api, "com/mojang/blaze3d/vertex/VertexConsumer.java", "package com.mojang.blaze3d.vertex; public interface VertexConsumer {}")
        put(api, "net/minecraft/client/renderer/RenderType.java", "package net.minecraft.client.renderer; public class RenderType { public static RenderType lines() { return null; } }")
        put(api, "net/minecraft/client/renderer/MultiBufferSource.java", "package net.minecraft.client.renderer; public interface MultiBufferSource { com.mojang.blaze3d.vertex.VertexConsumer getBuffer(RenderType type); }")
        put(api, "net/minecraft/world/phys/AABB.java", "package net.minecraft.world.phys; public class AABB {}")
        put(api, "net/minecraft/client/renderer/LevelRenderer.java", """
            package net.minecraft.client.renderer;
            public class LevelRenderer {
                public static void renderLineBox(com.mojang.blaze3d.vertex.PoseStack pose, com.mojang.blaze3d.vertex.VertexConsumer vc,
                    net.minecraft.world.phys.AABB box, float r, float g, float b, float a) {}
            }
        """.trimIndent())
        put(api, "net/neoforged/neoforge/client/event/RenderHighlightEvent.java", """
            package net.neoforged.neoforge.client.event;
            public class RenderHighlightEvent {
                public static class Block {
                    public com.mojang.blaze3d.vertex.PoseStack getPoseStack() { return null; }
                    public net.minecraft.client.renderer.MultiBufferSource getMultiBufferSource() { return null; }
                    public net.minecraft.client.renderer.LevelRenderer getLevelRenderer() { return null; }
                    public void setCanceled(boolean canceled) {}
                }
            }
        """.trimIndent())
        fun run(root: Path): com.modporter.core.pipeline.PassResult {
            val solver = CombinedTypeSolver()
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
            solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
            val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
            return Neo2612ApiTypesPass(context, { config }, { solver }).apply(root)
        }
        val dead = """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import com.mojang.blaze3d.vertex.VertexConsumer;
            import net.minecraft.client.renderer.LevelRenderer;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.RenderType;
            import net.neoforged.neoforge.client.event.RenderHighlightEvent;
            class DeadRendererLocal {
                static void draw(RenderHighlightEvent.Block event) {
                    PoseStack poseStack = event.getPoseStack();
                    LevelRenderer unused = event.getLevelRenderer();
                    MultiBufferSource buffers = event.getMultiBufferSource();
                    VertexConsumer lines = buffers.getBuffer(RenderType.lines());
                    LevelRenderer.renderLineBox(poseStack, lines, new net.minecraft.world.phys.AABB(), 1F, 1F, 0F, 1F);
                }
            }
        """.trimIndent()
        val source = temp.resolve("dead-level-renderer").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val okFile = put(source, "src/main/java/example/DeadRendererLocal.java", dead)
        val ok = run(source)
        assertTrue(ok.errors.isEmpty(), ok.errors.joinToString())
        assertFalse(okFile.readText().contains("getLevelRenderer"), okFile.readText())

        val badSource = temp.resolve("used-level-renderer").createDirectories()
        put(badSource, "gradle.properties", "mod_id=example\n")
        val usedFile = put(badSource, "src/main/java/example/UsedRendererLocal.java", dead.replace("DeadRendererLocal", "UsedRendererLocal")
            .replace("LevelRenderer.renderLineBox", "unused.hashCode(); LevelRenderer.renderLineBox"))
        val bad = run(badSource)
        assertTrue(bad.errors.any { "Block outline event escapes its extraction contract" in it }, bad.errors.joinToString())
        assertTrue(usedFile.readText().contains("getLevelRenderer"), usedFile.readText())
    }
}
