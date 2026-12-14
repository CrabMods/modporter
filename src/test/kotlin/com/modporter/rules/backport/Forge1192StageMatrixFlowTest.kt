package com.modporter.rules.backport

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1192StageMatrixFlowTest {
    @TempDir lateinit var root: Path
    private val pass = Forge1192StageMatrixFlow
    private val from = "org.joml.Matrix4f"
    private val target = "com.mojang.math.Matrix4f"
    private val route = """
        package draw;
        import com.mojang.blaze3d.vertex.VertexConsumer;
        import net.minecraft.client.Minecraft;
        import net.minecraft.client.renderer.RenderType;
        import net.minecraftforge.client.event.RenderLevelStageEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import org.joml.Matrix4f; // retain layout
        public final class Line {
            @SubscribeEvent
            public static void render(RenderLevelStageEvent phase) {
                if (phase.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) return;
                var mc = Minecraft.getInstance();
                if (mc.player == null) return;
                var pose = phase.getPoseStack();
                pose.pushPose();
                var view = phase.getCamera().getPosition();
                pose.translate(-view.x, -view.y, -view.z);
                var buffers = mc.renderBuffers().bufferSource();
                var lines = buffers.getBuffer(RenderType.lines());
                var matrix = pose.last().pose();
                for (int i = 0; i < 3; ++i) {
                    trace(lines, matrix, i + 1, i);
                    if (i == 0) trace(lines, matrix, i, i + 1);
                }
                buffers.endBatch(RenderType.lines());
                pose.popPose();
            }
            private static void trace(VertexConsumer sink, Matrix4f value, double x, double y) {
                float delta = (float)(x - y);
                if (delta == 0) return;
                sink.vertex(value, (float)x, (float)y, 0f).color(1f, 1f, 1f, 1).normal(0f, delta, 1f).endVertex();
            }
        }
    """.trimIndent()

    private fun file(path: String, content: String): Path = root.resolve(path).also {
        it.parent.createDirectories()
        it.writeText(content)
    }

    private fun check(source: String, accept: Boolean = false, unrelated: Boolean = false) {
        val path = file("src/main/java/draw/Line.java", source)
        val preview = pass.analyze(root)
        assertEquals(source, path.readText())
        val applied = pass.apply(root)
        assertEquals(preview.refusals, applied.refusals)
        assertEquals(preview.changes, applied.changes)
        if (accept) {
            assertTrue(applied.refusals.isEmpty(), applied.refusals.toString())
            val edit = applied.changes.single()
            assertEquals(from to target, edit.before to edit.after)
            assertEquals(source.replace(from, target), path.readText())
            assertTrue(pass.apply(root).changes.isEmpty())
        } else {
            assertTrue(applied.changes.isEmpty())
            assertEquals(source, path.readText())
            if (unrelated) assertTrue(applied.refusals.isEmpty())
            else assertEquals(pass.registeredRuleIds.single(), applied.refusals.single().ruleId)
        }
    }

    @Test fun onlyTheTypeChanges() {
        check(route.replace("\n", "\r\n"), accept = true)
    }

    @Test fun unrelatedPackageStarWithExplicitOwners() {
        file("src/main/java/draw/util/Color.java", "package draw.util; public class Color {}")
        check(route.replace("package draw;", "package draw; import draw.util.*;"), accept = true)
    }

    @Test fun nativeOwnerMayNotComeFromStar() {
        check(route.replace("import net.minecraft.client.Minecraft;", "import net.minecraft.client.*;"))
    }

    @Test fun peerSuppliesCompetingOwner() {
        file("src/main/java/draw/util/Other.java", "package draw.util; class VertexConsumer {}")
        check(route.replace("package draw;", "package draw; import draw.util.*;"))
    }

    private fun peer(content: String) {
        file("src/extra/other/build.gradle", "")
        file("src/extra/other/settings.gradle", "")
        file("src/extra/other/src/main/java/some/Other.java", content)
    }

    @Test fun nestedPeerRemainsReadOnly() {
        val text = "package some; class Other {}"
        peer(text)
        check(route, accept = true)
        assertEquals(text, root.resolve("src/extra/other/src/main/java/some/Other.java").readText())
    }

    @Test fun nestedPeerDeclaresTheMatrixUnderAnotherFilename() {
        peer("package com.mojang.math; class Matrix4f {}")
        check(route)
    }

    @Test fun mixinTargetIsNotAssumedIndependent() {
        file("src/test/java/p/H.java", "package p; @Mixin(Elsewhere.class) class H {}")
        check(route)
    }

    @Test fun inheritedScopeIsNotThisPass() {
        check(route.replace("class Line {", "class Line extends Parent {"))
    }

    @Test fun unrelatedEventDoesNotClaimTheRule() {
        check(route.replace("render(RenderLevelStageEvent", "render(LocalStage"), unrelated = true)
    }

    @Test fun terminalAndProducerMustBothBind() {
        check(route.replace("pose.last().pose()", "external.last().pose()"))
        check(route.replace(".color(", ".save("))
        check(route.replace("RenderType.lines()", "other.lines()"))
        check(route.replace("phase.getPoseStack()", "other.getPoseStack()"))
    }

    @Test fun noOtherUseOfMatrixOrItsProducer() {
        check(route.replace("for (int", "retain(lines); for (int"))
        check(route.replace("for (int", "retain(matrix); for (int"))
        check(route.replace("for (int", "retain(pose.last().pose()); for (int"))
        check(route.replace("for (int", "var copy = matrix; for (int"))
        check(route.replace("float delta", "store(value); float delta"))
        check(route.replace("float delta", "value = null; float delta"))
    }

    @Test fun noCaptureOrForgedDispatch() {
        check(route.replace("var mc =", "var Minecraft = factory(); var mc ="))
        check(route.replace("trace(lines, matrix, i,", "trace(lines, other, i,"))
        check(route.replace("sink.vertex", "other.vertex"))
        check(route.replace("private static void trace", "public static void trace"))
        check(route.replace("class Line {", "class Line { private static Matrix4f cache;"))
    }

    @Test fun cannotPartiallyPublishTwoRoutes() {
        val bad = route.replace("class Line", "class Peer")
            .replace("pose.last()", "unknown.last()")
        val peer = file("src/main/java/draw/Peer.java", bad)
        check(route)
        assertEquals(bad, peer.readText())
    }
}
