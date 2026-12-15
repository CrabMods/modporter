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

class ForgeSleepFinishedTimeCallbacksTest {
    @TempDir
    lateinit var root: Path

    private val owner = "src/main/java/orchard/dawn/OrchardDawn.java"
    private val caller = "src/main/java/orchard/dawn/WakeClock.java"
    private val extra = "src/main/java/orchard/dawn/ExtraSleepListener.java"
    private val other = "src/main/java/orchard/dawn/OtherWorldListener.java"
    private val mod = """
        package orchard.dawn;

        import net.minecraftforge.fml.common.Mod;

        @Mod("orchard_dawn")
        public final class OrchardDawn {}
    """.trimIndent() + "\n"
    private val before = """
        package orchard.dawn;

        import net.minecraft.world.level.LevelAccessor;
        import net.minecraftforge.event.world.SleepFinishedTimeEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;

        @Mod.EventBusSubscriber(modid = "orchard_dawn", bus = Mod.EventBusSubscriber.Bus.FORGE)
        public final class WakeClock {
            private static LevelAccessor lastLevel;
            private static boolean accepted;
            private static long nextTime;

            @SubscribeEvent(receiveCanceled = true)
            public static void proposedWakeTime(SleepFinishedTimeEvent event) {
                lastLevel = event.getWorld();
                long requested = event.getNewTime() + 480L;
                accepted = event.setTimeAddition(requested);
                nextTime = event.getNewTime();
            }
        }
    """.trimIndent() + "\n"
    private val manual = """
        package orchard.dawn;

        import net.minecraftforge.common.MinecraftForge;

        final class ExtraSleepListener {
            static void attach() {
                MinecraftForge.EVENT_BUS.addListener(WakeClock::proposedWakeTime);
            }
        }
    """.trimIndent() + "\n"
    private val parent = """
        package orchard.dawn;

        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;

        @Mod.EventBusSubscriber(modid = "orchard_dawn", bus = Mod.EventBusSubscriber.Bus.FORGE)
        public final class OtherWorldListener {
            private static net.minecraftforge.event.world.WorldEvent last;
            @SubscribeEvent(receiveCanceled = true)
            public static void observeParent(net.minecraftforge.event.world.WorldEvent event) { last = event; }
        }
    """.trimIndent() + "\n"

    private val requested = "        long requested = event.getNewTime() + 480L;"

    @Test
    fun ordinaryKeepsTheWholeTimeProposalAndItsBooleanReadback() {
        val m = put(owner, mod)
        val f = put(caller, before)
        val options = PipelineOptions(offline = true, resolveDeps = false)
        val a = MigrationEngine.run(root, context(), options, dryRun = true)
        assertEquals(listOf(2, 0, 0), listOf(a.totalChanges, a.totalSkipped, a.totalErrors))
        assertEquals(before, Files.readString(f))
        val p = MigrationEngine.run(root, context(), options)
        assertEquals(listOf(2, 0, 0), listOf(p.totalChanges, p.totalSkipped, p.totalErrors))
        assertEquals(after(before), Files.readString(f))
        assertEquals(mod, Files.readString(m))
    }

    @Test
    fun acceptedReadOnlyCallbackJustRelocatesTheImport() =
        positive(before.replace("        lastLevel = event.getWorld();\n$requested\n" +
            "        accepted = event.setTimeAddition(requested);\n", ""), 1)

    @Test
    fun setterOnlyDoesNotRewriteItsSignedLongArgument() =
        positive(before.replace("        lastLevel = event.getWorld();\n$requested\n" +
            "        accepted = event.setTimeAddition(requested);\n        nextTime = event.getNewTime();",
            "        accepted = event.setTimeAddition(Long.MIN_VALUE);"), 1)

    @Test
    fun existingMarkerCannotProveTheChosenDelivery() =
        hold(before.replace("@SubscribeEvent(receiveCanceled = true)", "@SubscribeEvent"))

    @Test
    fun doesNotChooseTheModBusForAWakeCallback() =
        hold(before.replace(".Bus.FORGE", ".Bus.MOD"))

    @Test
    fun doesNotEscapeTheCallbackObjectViaALocalAlias() =
        hold(before.replace("lastLevel = event.getWorld();", "var retained = event;\n        lastLevel = retained.getWorld();"))

    @Test
    fun existingTimeGetterMethodReferenceHoldsTheWholeInput() =
        hold(before.replace(requested,
            "        java.util.function.LongSupplier deferred = event::getNewTime;\n        long requested = deferred.getAsLong() + 480L;"))

    @Test
    fun setterInADeferredLambdaIsNotMatchedAsStockCallbackWork() =
        hold(before.replace("accepted = event.setTimeAddition(requested);",
            "Runnable later = () -> accepted = event.setTimeAddition(requested);"))

    @Test
    fun separateManualListenerIsNotTheStockSubscriber() {
        val x = put(extra, manual)
        hold(before)
        assertEquals(manual, Files.readString(x))
    }

    @Test
    fun keepsAnOldWorldParentTypedListenerInASeparateUnit() {
        val x = put(other, parent)
        hold(before)
        assertEquals(parent, Files.readString(x))
    }

    @Test
    fun alsoKeepsAnAlreadyMigratedLevelParentListenerInASeparateUnit() {
        val mixed = parent.replace("net.minecraftforge.event.world.WorldEvent", "net.minecraftforge.event.level.LevelEvent")
        val x = put(other, mixed)
        hold(before)
        assertEquals(mixed, Files.readString(x))
    }

    @Test
    fun independentLoadLeafOnlyQualifiesATypeAndDoesNotHoldSleep() {
        val load = """
            package orchard.dawn;
            import net.minecraftforge.event.world.WorldEvent;
            final class OtherWorldListener {
                static Object observeLoad(WorldEvent.Load event) { return event; }
            }
        """.trimIndent() + "\n"
        val x = put(other, load)
        positive(before, 2)
        assertEquals(load, Files.readString(x))
    }

    @Test
    fun targetSleepOwnerInGeneratedJavaHoldsTheWholeInput() {
        val target = "src/generated/java/net/minecraftforge/event/level/SleepFinishedTimeEvent.java"
        val space = "package net.minecraftforge.event.level;\npublic class SleepFinishedTimeEvent {}\n"
        val x = put(target, space)
        hold(before)
        assertEquals(space, Files.readString(x))
    }

    @Test
    fun extraAuthoredSleepObjectDoesNotProveTheStockPost() {
        val text = """
            package orchard.dawn;
            import net.minecraft.server.level.ServerLevel;
            final class ExtraSleepListener {
                static Object create(ServerLevel level) {
                    return new net.minecraftforge.event.world.SleepFinishedTimeEvent(level, 10L, 7L);
                }
            }
        """.trimIndent() + "\n"
        val x = put(extra, text)
        hold(before)
        assertEquals(text, Files.readString(x))
    }

    @Test
    fun unrelatedSameSimpleNameIsNotAForgeCandidate() {
        val foreign = before.replace("net.minecraftforge.event.world.SleepFinishedTimeEvent",
            "orchard.foreign.SleepFinishedTimeEvent")
        val f = put(caller, foreign)
        put(owner, mod)
        val p = pass()
        val a = p.analyze(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.skipped)
        assertEquals(a, p.apply(root))
        assertEquals(foreign, Files.readString(f))
    }

    @Test
    fun selectorIsExclusiveToTheOrdinaryExactRoute() {
        assertNotNull(ForgeSleepFinishedTimeCallbacks.select(context(), ForwardOutput(), claimed = false))
        assertNull(ForgeSleepFinishedTimeCallbacks.select(context(), ForwardOutput(), claimed = true))
        assertNull(ForgeSleepFinishedTimeCallbacks.select(context("1.18.1"), ForwardOutput(), claimed = false))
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

    private fun after(text: String) = text.replace("net.minecraftforge.event.world.SleepFinishedTimeEvent",
        "net.minecraftforge.event.level.SleepFinishedTimeEvent").replace("event.getWorld()", "event.getLevel()")

    private fun hold(text: String) {
        val f = put(caller, text)
        val m = put(owner, mod)
        val p = pass()
        val a = p.analyze(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.errors)
        assertEquals(listOf("$caller: unproved stock sleep-finished time group; callbacks left unchanged"), a.skipped)
        assertEquals(a, p.apply(root))
        assertEquals(text, Files.readString(f))
        assertEquals(mod, Files.readString(m))
    }

    private fun pass() = assertNotNull(ForgeSleepFinishedTimeCallbacks.select(context(), ForwardOutput(), claimed = false))

    private fun put(path: String, value: String): Path = root.resolve(path).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, value)
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}
