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

    private val hook = """
        package peer;
        import net.minecraft.world.entity.Entity;
        import org.spongepowered.asm.mixin.Mixin;
        import org.spongepowered.asm.mixin.injection.At;
        import org.spongepowered.asm.mixin.injection.Inject;
        import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
        @Mixin(Entity.class)
        public abstract class Observer {
            @Inject(method = "tick", at = @At("HEAD"))
            private void note(CallbackInfo info) {}
        }
    """.trimIndent()

    private val owner = "net.minecraft.world.entity.Entity"
    private val mark = "org.spongepowered.asm.mixin.Mixin"
    private val site = "method = \"tick\", at = @At(\"HEAD\")"
    private val redirect = hook.replace("Inject", "Redirect").replace(owner, "net.minecraft.world.entity.LivingEntity")
        .replace("Entity.class", "LivingEntity.class")
        .replace(site, "method = \"travel\", at = @At(value = \"INVOKE\", target = " +
            "\"Lnet/minecraft/world/level/Level;getSeaLevel()I\")")
        .replace("void note(CallbackInfo info) {}", "int note(net.minecraft.world.level.Level w) { return w.getSeaLevel(); }")

    private fun beside(text: String, accepted: Boolean = false, stage: String = route) {
        val side = file("src/main/java/peer/Observer.java", text)
        check(stage, accept = accepted)
        assertEquals(text, side.readText())
    }

    @Test fun unrelatedHookAndStageCanCoexist() {
        beside(hook, true)
        beside(hook.replace("tick", "tick()V").replace("HEAD", "RETURN").replace(
            "@Inject(", "@Inject(remap = false, "), true)
    }

    @Test fun redirectWithoutDispatchEdges() {
        beside(redirect, true)
    }

    @Test fun shadowMembersDoNotAuthorizeEditsToThePeer() {
        val model = hook.replace(owner, "net.minecraft.client.model.HumanoidModel")
            .replace("Entity.class", "HumanoidModel.class")
            .replace("@Mixin(", "import org.spongepowered.asm.mixin.Shadow;\nimport org.spongepowered.asm.mixin.Final;\n@Mixin(")
            .replace("    @Inject", "    @Shadow @Final public net.minecraft.client.model.geom.ModelPart body;\n    @Inject")
            .replace("tick", "setupAnim(Lnet/minecraft/world/entity/LivingEntity;FFFFF)V")
            .replace("HEAD", "TAIL")
        beside(model, true)
        beside(model.replace("@Shadow", "@Shadow(aliases = {\"other\"})"))
        beside(model.replace(" body;", " body = null;"))
        beside(model.replace("@Final", "@Final @Final"))
    }

    @Test fun onlyAProvenSingleClassLiteral() {
        for (literal in listOf("targets = \"net.minecraft.world.entity.Entity\"", "{Entity.class}",
            "Entity[].class", "net.minecraft.world.entity.Entity.class", "Unknown.class",
            "Entity.class, remap = false")) beside(hook.replace("Entity.class", literal))
    }

    @Test fun markerAndInjectionOwnersMustBeExact() {
        for (bad in listOf(hook.replace(mark, "peer.Mixin"), hook.replace(mark, "org.spongepowered.asm.mixin.*"),
            hook.replace("injection.At", "other.At"), hook.replace("injection.Inject", "other.Inject"),
            hook.replace("import $owner;", "import other.Entity;"), hook.replace("@Inject", "@Deprecated @Inject")))
            beside(bad)
    }

    @Test fun projectReplacementOfAnnotationHierarchyOrNativeClassIsNotEvidence() {
        for (fqn in listOf(owner, mark, "org.spongepowered.asm.mixin.injection.Inject",
            "org.spongepowered.asm.mixin.injection.At", "net.minecraftforge.common.extensions.IForgeEntity",
            "net.minecraftforge.common.capabilities.ICapabilityProvider")) {
            val peer = "package " + fqn.substringBeforeLast('.') + "; class " + fqn.substringAfterLast('.') + " {}"
            val path = file("src/test/java/peer/OtherFile.java", peer)
            beside(hook)
            assertEquals(peer, path.readText())
        }
    }

    @Test fun aMatchingLeafInAnotherPackageDoesNotChangeTheImport() {
        file("src/test/java/elsewhere/OtherFile.java", "package elsewhere; class Entity {}")
        beside(hook, true)
    }

    @Test fun dispatchFamiliesAreNeverRelaxed() {
        for (targetType in listOf("com.mojang.blaze3d.vertex.PoseStack",
            "net.minecraftforge.client.event.RenderLevelStageEvent", "com.mojang.blaze3d.vertex.VertexConsumer",
            "net.minecraft.client.Minecraft", "net.minecraft.client.renderer.RenderBuffers"))
            beside(hook.replace(owner, targetType).replace("Entity.class", targetType.substringAfterLast('.') + ".class"))
    }

    @Test fun noHiddenSideReceiversOrExtraInheritance() {
        for (role in listOf("Observer<Entity>", "Observer extends Parent", "Observer implements Relay"))
            beside(hook.replace("Observer {", "$role {"))
        beside(hook.replace("    @Inject", "    static class Entity {}\n    @Inject"))
        beside(hook.replace("    @Inject", "    Object extra = new Object() {};\n    @Inject"))
        beside(hook.replace("Observer", "Entity"))
        beside(hook.replace("Observer", "Mixin"))
    }

    @Test fun noOverwritesIndirectSelectorsOrFallbackStrings() {
        for (method in listOf("*", "tick*", "tick(", "tick()VV", "tick(V)V", "pose", "vertex()V",
            "tick(Lcom/mojang/math/Matrix4f;)V", "tick()Lcom/mojang/blaze3d/vertex/PoseStack;"))
            beside(hook.replace("tick", method))
        for (selector in listOf("{\"tick\"}", "\"ti\" + \"ck\"", "MethodName.TICK"))
            beside(hook.replace("\"tick\"", selector))
        beside(hook.replace("Inject", "Overwrite"))
        beside(hook.replace("HEAD", "INVOKE"))
    }

    @Test fun noDispatchInvocationRedirectsOrDescriptorGuesses() {
        for (target in listOf("Lnet/minecraft/client/Minecraft;other()I",
            "Lnet/minecraft/world/level/Level;getBuffer()I", "Lnet/minecraft/world/level/Level;read",
            "Lnet/minecraft/world/level/Level;read()Lcom/mojang/math/Matrix4f;",
            "Lnet/minecraft/world/level/Level;read()Lbad", "*/Level;read()I"))
            beside(redirect.replace("Lnet/minecraft/world/level/Level;getSeaLevel()I", target))
    }

    @Test fun noExtraIntroducedMembersOrAnnotationPayload() {
        for (bad in listOf(hook.replace("private void", "public void"), hook.replace("private void", "private static void"),
            hook.replace("private void", "private <T> void"), hook.replace("note(", "vertex("),
            hook.replace("    @Inject", "    void outside() {}\n    @Inject"),
            hook.replace("    @Inject", "    @Shadow int pose;\n    @Inject"),
            hook.replace("@Inject(", "@Inject(require = 1, "), hook.replace("@Inject(", "@Inject(remap = FLAG, ")))
            beside(bad)
    }

    @Test fun extraUseOrForgedRenderReceiverStillStopsTheRoute() {
        beside(hook, stage = route.replace("pose.popPose();", "escape(matrix); pose.popPose();"))
        beside(hook, stage = route.replace("lines = buffers.getBuffer", "lines = arbitrary.getBuffer"))
    }

    @Test fun aSecondOpenPeerStopsTheWholePlan() {
        file("src/test/java/peer/Unsafe.java", hook.replace("Observer", "Unsafe").replace("tick", "last"))
        beside(hook)
    }
}
