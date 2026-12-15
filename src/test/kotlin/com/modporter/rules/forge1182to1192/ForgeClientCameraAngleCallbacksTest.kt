package com.modporter.rules.forge1182to1192

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ForgeClientCameraAngleCallbacksTest {
    @TempDir
    lateinit var root: Path

    private val owner = "src/main/java/orchard/view/OrchardView.java"
    private val caller = "src/main/java/orchard/view/AngleDisplay.java"
    private val extra = "src/main/java/orchard/view/ExtraCameraListener.java"
    private val mod = """
        package orchard.view;

        import net.minecraftforge.fml.common.Mod;

        @Mod("orchard_view")
        public final class OrchardView {}
    """.trimIndent() + "\n"
    private val before = """
        package orchard.view;

        import net.minecraft.client.Camera;
        import net.minecraftforge.api.distmarker.Dist;
        import net.minecraftforge.client.event.EntityViewRenderEvent.CameraSetup;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;

        @Mod.EventBusSubscriber(modid = "orchard_view", bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
        public final class AngleDisplay {
            private static double previousTick;
            private static float previousYaw;
            private static Camera previousCamera;

            @SubscribeEvent(receiveCanceled = true)
            public static void angles(CameraSetup event) {
                previousTick = event.getPartialTicks();
                previousYaw = event.getYaw();
                previousCamera = event.getCamera();
                event.setRoll(Math.min(18.0F, event.getRoll() + 2.0F));
            }
        }
    """.trimIndent() + "\n"
    private val manual = """
        package orchard.view;

        import net.minecraftforge.common.MinecraftForge;

        final class ExtraCameraListener {
            static void attach() {
                MinecraftForge.EVENT_BUS.addListener(AngleDisplay::angles);
            }
        }
    """.trimIndent() + "\n"

    private val outer = before.replace("EntityViewRenderEvent.CameraSetup;", "EntityViewRenderEvent;")
        .replace("angles(CameraSetup ", "angles(EntityViewRenderEvent.CameraSetup ")

    @Test
    fun ordinaryKeepsCameraReadsAndTheExistingFloatAdjustmentInOrder() {
        val m = put(owner, mod)
        val f = put(caller, before)
        val options = PipelineOptions(offline = true, resolveDeps = false)
        val a = MigrationEngine.run(root, context(), options, dryRun = true)
        assertEquals(listOf(3, 0, 0), listOf(a.totalChanges, a.totalSkipped, a.totalErrors))
        assertEquals(before, Files.readString(f))
        val p = MigrationEngine.run(root, context(), options)
        assertEquals(listOf(3, 0, 0), listOf(p.totalChanges, p.totalSkipped, p.totalErrors))
        assertEquals(after(before), Files.readString(f))
        assertEquals(mod, Files.readString(m))
    }

    @Test
    fun outerQualifiedCameraCallbackChangesOnlyTheImportTypeAndTimeGetter() =
        positive(outer, 4)

    @Test
    fun setterOnlyStillProvesTheExactCameraCallback() {
        val old = before.replace("        previousTick = event.getPartialTicks();\n", "")
            .replace("        previousYaw = event.getYaw();\n", "")
            .replace("        previousCamera = event.getCamera();\n", "")
        positive(old.replace("event.setRoll(Math.min(18.0F, event.getRoll() + 2.0F));",
            "event.setPitch((float) Math.PI);"), 2)
    }

    @Test
    fun theExplicitOneElementClientSideArrayIsLeftInPlace() =
        positive(before.replace("value = Dist.CLIENT", "value = {Dist.CLIENT}"), 3)

    @Test
    fun keepsASubscriberForTheWrongPhysicalSide() =
        hold(before.replace("value = Dist.CLIENT", "value = Dist.DEDICATED_SERVER"))

    @Test
    fun keepsAnExistingUnprovedDeliveryFlag() =
        hold(before.replace("@SubscribeEvent(receiveCanceled = true)", "@SubscribeEvent"))

    @Test
    fun keepsAReceiverEscapeEvenWithOtherProvedDirectReads() =
        hold(before.replace("previousYaw = event.getYaw();", "var kept = event;\n        previousYaw = kept.getYaw();"))

    @Test
    fun keepsAnExistingReceiverMethodReference() =
        hold(before.replace("previousYaw = event.getYaw();",
            "java.util.function.DoubleSupplier deferred = event::getYaw;\n        previousYaw = (float) deferred.getAsDouble();"))

    @Test
    fun keepsADeferredSetterRatherThanInferringItsTiming() =
        hold(before.replace("event.setRoll(Math.min(18.0F, event.getRoll() + 2.0F));",
            "Runnable applyLater = () -> event.setRoll(1.0F);"))

    @Test
    fun keepsTheSeparateOrdinaryManualRegistration() {
        val x = put(extra, manual)
        hold(before)
        assertEquals(manual, Files.readString(x))
    }

    @Test
    fun sharedOuterImportWithAFogCallbackIsNotSplit() =
        hold(outer.replace("    @SubscribeEvent(receiveCanceled = true)",
            "    @SubscribeEvent(receiveCanceled = true)\n" +
                "    public static void fog(EntityViewRenderEvent.FogColors other) { previousCamera = other.getCamera(); }\n\n" +
                "    @SubscribeEvent(receiveCanceled = true)"))

    @Test
    fun otherUnitOldFogTypeKeepsTheClosedCameraCohortUnchanged() {
        val text = """
            package orchard.view;
            import net.minecraftforge.client.event.EntityViewRenderEvent.FogColors;
            final class ExtraCameraListener {
                static float sampleFog(FogColors fog) { return fog.getRed(); }
            }
        """.trimIndent() + "\n"
        val x = put(extra, text)
        hold(before)
        assertEquals(text, Files.readString(x))
    }

    @Test
    fun generatedViewportOwnerIsNotTheStockTarget() {
        val file = "src/generated/java/net/minecraftforge/client/event/ViewportEvent.java"
        val text = "package net.minecraftforge.client.event;\npublic class ViewportEvent { public static class ComputeCameraAngles {} }\n"
        val x = put(file, text)
        hold(before)
        assertEquals(text, Files.readString(x))
    }

    @Test
    fun stockConstructorInAnotherSourceDoesNotProveTheRuntimePost() {
        val text = """
            package orchard.view;
            import net.minecraft.client.Camera;
            import net.minecraft.client.renderer.GameRenderer;
            final class ExtraCameraListener {
                static Object create(GameRenderer renderer, Camera camera) {
                    return new net.minecraftforge.client.event.EntityViewRenderEvent.CameraSetup(renderer, camera, 0.0, 0.0F, 0.0F, 0.0F);
                }
            }
        """.trimIndent() + "\n"
        val x = put(extra, text)
        hold(before)
        assertEquals(text, Files.readString(x))
    }

    @Test
    fun anUnrelatedSameSimpleNameIsNotACameraCandidate() {
        val unrelated = before.replace("net.minecraftforge.client.event.EntityViewRenderEvent.CameraSetup",
            "orchard.foreign.EntityViewRenderEvent.CameraSetup")
        val f = put(caller, unrelated)
        put(owner, mod)
        val p = pass()
        val a = p.analyze(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.skipped)
        assertEquals(a, p.apply(root))
        assertEquals(unrelated, Files.readString(f))
    }

    @Test
    fun selectorIsExclusiveToTheOrdinaryExactRoute() {
        assertNotNull(ForgeClientCameraAngleCallbacks.select(context(), ForwardOutput(), claimed = false))
        assertNull(ForgeClientCameraAngleCallbacks.select(context(), ForwardOutput(), claimed = true))
        assertNull(ForgeClientCameraAngleCallbacks.select(context("1.18.1"), ForwardOutput(), claimed = false))
    }

    private fun positive(text: String, count: Int) {
        val f = put(caller, text)
        put(owner, mod)
        val p = pass()
        val a = p.analyze(root)
        assertEquals(count, a.changes.size)
        assertEquals(emptyList(), a.skipped)
        assertEquals(text, Files.readString(f))
        assertEquals(a.changes, p.apply(root).changes)
        assertEquals(after(text), Files.readString(f))
    }

    private fun after(text: String) = text.replace("EntityViewRenderEvent", "ViewportEvent")
        .replace("CameraSetup", "ComputeCameraAngles").replace("getPartialTicks", "getPartialTick")

    private fun hold(text: String) {
        val f = put(caller, text)
        val m = put(owner, mod)
        val p = pass()
        val a = p.analyze(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.errors)
        assertEquals(listOf("$caller: unproved stock client camera-angle group; callbacks left unchanged"), a.skipped)
        assertEquals(a, p.apply(root))
        assertEquals(text, Files.readString(f))
        assertEquals(mod, Files.readString(m))
    }

    private fun pass() = assertNotNull(ForgeClientCameraAngleCallbacks.select(context(), ForwardOutput(), claimed = false))

    private fun put(path: String, value: String): Path = root.resolve(path).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, value)
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}
