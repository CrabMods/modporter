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
            "com/mojang/blaze3d/vertex/VertexConsumer.java" to "package com.mojang.blaze3d.vertex; public interface VertexConsumer {}",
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
        fun run(): com.modporter.core.pipeline.PassResult {
            val solver = CombinedTypeSolver()
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
            solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
            val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
            return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
        }
        val supported = file.readText()
        val unsupported = supported.replace("for (AABB", "pose.translate(1, 2, 3); for (AABB")
        file.writeText(unsupported)
        val refused = run()
        assertTrue(refused.errors.any { "mutated or escapes" in it }, refused.errors.joinToString())
        assertEquals(unsupported, file.readText())
        file.writeText(supported)
        val result = run()
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("draw(net.neoforged.neoforge.client.event.ExtractBlockOutlineRenderStateEvent event)"), output)
        assertTrue(output.contains("red += 0.1F;"), output)
        assertTrue(output.contains("modporterOutline.lineBox(box, red, 1, 0, 0.4F)"), output)
        assertTrue(output.contains("modporterOutline.submit(true)"), output)
        assertFalse(output.contains("setCanceled("), output)
        assertFalse(output.contains("import net.minecraft.client.renderer.RenderType;"), output)
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/render/LegacyBlockOutline.java").exists())
    }
}
