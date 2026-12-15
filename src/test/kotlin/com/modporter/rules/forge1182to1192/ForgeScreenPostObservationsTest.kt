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

class ForgeScreenPostObservationsTest {
    @TempDir
    lateinit var root: Path

    private val entryPath = "src/main/java/orchard/OrchardMod.java"
    private val filePath = "src/main/java/orchard/ScreenTiming.java"
    private val entry = """
        package orchard;

        import net.minecraftforge.fml.common.Mod;

        @Mod("orchard")
        public final class OrchardMod {
        }
    """.trimIndent() + "\n"
    private val original = """
        package orchard;

        import net.minecraftforge.api.distmarker.Dist;
        import net.minecraftforge.client.event.ScreenEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;

        @Mod.EventBusSubscriber(modid = "orchard", bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
        public final class ScreenTiming {
            public record Frame(int mouseX, int mouseY, float partialTick) {}
            private static Frame latest;

            @SubscribeEvent(receiveCanceled = true)
            public static void snapshot(ScreenEvent.DrawScreenEvent.Post event) {
                final int mouseX = event.getMouseX();
                if (mouseX == Integer.MAX_VALUE) {
                    return;
                }
                latest = new Frame(mouseX, event.getMouseY(), event.getPartialTicks());
            }

            public static Frame latest() {
                return latest;
            }
        }
    """.trimIndent() + "\n"

    @Test
    fun ordinaryRetainsBackgroundSentinelEarlyReturnAndScalarReadOrder() {
        val mod = put(entryPath, entry)
        val f = put(filePath, original)
        val options = PipelineOptions(offline = true, resolveDeps = false)
        val a = MigrationEngine.run(root, context(), options, dryRun = true)
        assertEquals(listOf(2, 0, 0), listOf(a.totalChanges, a.totalSkipped, a.totalErrors))
        assertEquals(original, Files.readString(f))
        val b = MigrationEngine.run(root, context(), options)
        assertEquals(listOf(2, 0, 0), listOf(b.totalChanges, b.totalSkipped, b.totalErrors))
        assertEquals(after(original), Files.readString(f))
        assertEquals(entry, Files.readString(mod))
    }

    @Test
    fun movesTwoIndependentConfirmedPostObserversTogether() {
        val peer = original.replace("ScreenTiming", "FrameTracker").replace("snapshot(", "track(")
        val t = put("src/main/java/orchard/FrameTracker.java", peer)
        val f = put(filePath, original)
        put(entryPath, entry)
        val p = rule()
        val a = p.analyze(root)
        assertEquals(4, a.changes.size)
        assertEquals(emptyList(), a.skipped)
        assertEquals(a.changes, p.apply(root).changes)
        assertEquals(after(original), Files.readString(f))
        assertEquals(after(peer), Files.readString(t))
    }

    @Test
    fun preservesTheTwoExistingCoordinateReadsWithoutAddingATickRead() {
        val before = original.replace("event.getPartialTicks()", "0.0F")
        val f = put(filePath, before)
        put(entryPath, entry)
        val p = rule()
        val a = p.analyze(root)
        assertEquals(1, a.changes.size)
        assertEquals(emptyList(), a.skipped)
        assertEquals(a.changes, p.apply(root).changes)
        assertEquals(after(before), Files.readString(f))
    }

    @Test
    fun doesNotTurnPreIntoPost() = hold(original.replace("DrawScreenEvent.Post", "DrawScreenEvent.Pre"))

    @Test
    fun keepsAnUnprovedDrawingStackConsumer() = hold(original.replace(
        "        final int mouseX", "        event.getPoseStack().last();\n        final int mouseX"))

    @Test
    fun keepsTheUnprovedDeliveryFlag() =
        hold(original.replace("@SubscribeEvent(receiveCanceled = true)", "@SubscribeEvent"))

    @Test
    fun refusesTheModBusInsteadOfTheForgeBus() = hold(original.replace("Bus.FORGE", "Bus.MOD"))

    @Test
    fun keepsAnEscapingEventAlias() = hold(original.replace(
        "        final int mouseX", "        final ScreenEvent.DrawScreenEvent.Post kept = event;\n        final int mouseX"))

    @Test
    fun keepsAnExtraManualMethodReference() {
        val listener = """
            package orchard;
            import net.minecraftforge.eventbus.api.IEventBus;
            public final class ManualScreenTiming {
                public static void attach(IEventBus bus) { bus.addListener(ScreenTiming::snapshot); }
            }
        """.trimIndent() + "\n"
        val peer = put("src/main/java/orchard/ManualScreenTiming.java", listener)
        hold(original)
        assertEquals(listener, Files.readString(peer))
    }

    @Test
    fun keepsAProvedFileWhenTheWholeProjectGroupContainsPre() {
        val peer = original.replace("ScreenTiming", "BeforeScreen").replace("snapshot(", "before(")
            .replace("DrawScreenEvent.Post", "DrawScreenEvent.Pre")
        val t = put("src/main/java/orchard/BeforeScreen.java", peer)
        val f = put(filePath, original)
        put(entryPath, entry)
        val p = rule()
        val a = p.analyze(root)
        val b = p.apply(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.errors)
        assertEquals(listOf(
            "src/main/java/orchard/BeforeScreen.java: unproved scalar client screen Post group; observers left unchanged",
            "$filePath: unproved scalar client screen Post group; observers left unchanged"
        ), a.skipped)
        assertEquals(a.skipped, b.skipped)
        assertEquals(a.changes, b.changes)
        assertEquals(original, Files.readString(f))
        assertEquals(peer, Files.readString(t))
    }

    @Test
    fun refusesAnAuthoredScreenEventOwner() {
        val source = "package net.minecraftforge.client.event;\npublic class ScreenEvent {}\n"
        val f = put("src/generated/java/net/minecraftforge/client/event/ScreenEvent.java", source)
        hold(original)
        assertEquals(source, Files.readString(f))
    }

    @Test
    fun ordinarySelectorDoesNotEnterClaimedOrSideRoutes() {
        assertNotNull(ForgeScreenPostObservations.select(context(), ForwardOutput(), claimed = false))
        assertNull(ForgeScreenPostObservations.select(context(), ForwardOutput(), claimed = true))
        assertNull(ForgeScreenPostObservations.select(context("1.18.1"), ForwardOutput(), claimed = false))
    }

    private fun after(s: String) = s.replace("DrawScreenEvent.Post", "Render.Post")
        .replace(".getPartialTicks()", ".getPartialTick()")

    private fun hold(before: String) {
        val f = put(filePath, before)
        val mod = put(entryPath, entry)
        val p = rule()
        val a = p.analyze(root)
        val b = p.apply(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.errors)
        assertEquals(listOf("$filePath: unproved scalar client screen Post group; observers left unchanged"), a.skipped)
        assertEquals(a.skipped, b.skipped)
        assertEquals(a.changes, b.changes)
        assertEquals(a.errors, b.errors)
        assertEquals(before, Files.readString(f))
        assertEquals(entry, Files.readString(mod))
    }

    private fun rule() = assertNotNull(ForgeScreenPostObservations.select(context(), ForwardOutput(), claimed = false))

    private fun put(path: String, text: String): Path = root.resolve(path).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, text)
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}
