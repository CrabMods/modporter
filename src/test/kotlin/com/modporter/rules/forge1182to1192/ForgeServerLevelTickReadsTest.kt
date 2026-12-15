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

class ForgeServerLevelTickReadsTest {
    @TempDir
    lateinit var root: Path

    private val owner = "src/main/java/orchard/calendar/OrchardCalendar.java"
    private val caller = "src/main/java/orchard/calendar/PhaseLog.java"
    private val extra = "src/main/java/orchard/calendar/AdditionalTickReader.java"
    private val mod = """
        package orchard.calendar;

        import net.minecraftforge.fml.common.Mod;

        @Mod("orchard_calendar")
        public final class OrchardCalendar {}
    """.trimIndent() + "\n"
    private val before = """
        package orchard.calendar;

        import net.minecraft.world.level.Level;
        import net.minecraftforge.event.TickEvent;
        import net.minecraftforge.event.TickEvent.WorldTickEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.LogicalSide;
        import net.minecraftforge.fml.common.Mod;

        @Mod.EventBusSubscriber(modid = "orchard_calendar", bus = Mod.EventBusSubscriber.Bus.FORGE)
        public final class PhaseLog {
            private static Level lastTickLevel;
            private static TickEvent.Phase observedPhase;

            @SubscribeEvent(receiveCanceled = true)
            public static void rememberServerTick(WorldTickEvent event) {
                if (event.side != LogicalSide.SERVER) return;
                if (event.phase == TickEvent.Phase.END && event.haveTime()) {
                    lastTickLevel = event.world;
                    observedPhase = event.phase;
                }
            }
        }
    """.trimIndent() + "\n"

    private val guard = "        if (event.side != LogicalSide.SERVER) return;"
    private val outer = before.replace("import net.minecraftforge.event.TickEvent.WorldTickEvent;\n", "")
        .replace("rememberServerTick(WorldTickEvent ", "rememberServerTick(TickEvent.WorldTickEvent ")
        .replace(guard, "        if (LogicalSide.SERVER != event.side) { return; }")

    @Test
    fun ordinaryKeepsTheExistingServerGuardAndTheExactShortCircuit() {
        val registered = put(owner, mod)
        val f = put(caller, before)
        val options = PipelineOptions(offline = true, resolveDeps = false)
        val a = MigrationEngine.run(root, context(), options, dryRun = true)
        assertEquals(listOf(3, 0, 0), listOf(a.totalChanges, a.totalSkipped, a.totalErrors))
        assertEquals(before, Files.readString(f))
        val p = MigrationEngine.run(root, context(), options)
        assertEquals(listOf(3, 0, 0), listOf(p.totalChanges, p.totalSkipped, p.totalErrors))
        assertEquals(after(before), Files.readString(f))
        assertEquals(mod, Files.readString(registered))
    }

    @Test
    fun qualifiedTickTypeAcceptsTheReversedStockEnumComparison() {
        put(owner, mod)
        val f = put(caller, outer)
        val p = pass()
        val a = p.analyze(root)
        assertEquals(2, a.changes.size)
        assertEquals(emptyList(), a.skipped)
        assertEquals(outer, Files.readString(f))
        assertEquals(a.changes, p.apply(root).changes)
        assertEquals(after(outer), Files.readString(f))
    }

    @Test
    fun holdsAnUnguardedExistingSubscriber() = hold(before.replace("$guard\n", ""))

    @Test
    fun guardAfterAnObservationDoesNotProveClientInertness() =
        hold(before.replace(guard, "        observedPhase = event.phase;\n$guard"))

    @Test
    fun earlyReturnForServerProvesTheWrongSide() =
        hold(before.replace("event.side != LogicalSide.SERVER", "event.side == LogicalSide.SERVER"))

    @Test
    fun primaryGuardWithAnElseIsNotThisShape() =
        hold(before.replace(guard, "$guard else observedPhase = event.phase;"))

    @Test
    fun keepsTheOldTickTypeDiscriminatorRatherThanRetargetingIt() =
        hold(before.replace("event.phase == TickEvent.Phase.END", "event.type == TickEvent.Type.WORLD"))

    @Test
    fun keepsAnEscapedEventDespiteTheGuard() =
        hold(before.replace("lastTickLevel = event.world;", "var later = event;\n            lastTickLevel = later.world;"))

    @Test
    fun keepsADeferredFieldReadDespiteTheGuard() =
        hold(before.replace("lastTickLevel = event.world;", "Runnable later = () -> lastTickLevel = event.world;"))

    @Test
    fun keepsASeparateSourceUnitManualListenerReference() {
        val source = """
            package orchard.calendar;
            import net.minecraftforge.common.MinecraftForge;
            final class AdditionalTickReader {
                static void attach() { MinecraftForge.EVENT_BUS.addListener(PhaseLog::rememberServerTick); }
            }
        """.trimIndent() + "\n"
        val f = put(extra, source)
        hold(before)
        assertEquals(source, Files.readString(f))
    }

    @Test
    fun keepsASeparateAuthoredWorldTickConstruction() {
        val source = """
            package orchard.calendar;
            import net.minecraft.world.level.Level;
            import net.minecraftforge.event.TickEvent;
            import net.minecraftforge.fml.LogicalSide;
            final class AdditionalTickReader {
                static Object create(Level level) {
                    return new net.minecraftforge.event.TickEvent.WorldTickEvent(LogicalSide.SERVER, TickEvent.Phase.END, level, () -> true);
                }
            }
        """.trimIndent() + "\n"
        val f = put(extra, source)
        hold(before)
        assertEquals(source, Files.readString(f))
    }

    @Test
    fun keepsTheSubscriberWhenGeneratedJavaSuppliesTheForgeOuterOwner() {
        val source = """
            package net.minecraftforge.event;
            public class TickEvent { public static final class LevelTickEvent {} }
        """.trimIndent() + "\n"
        val f = put("src/generated/java/net/minecraftforge/event/TickEvent.java", source)
        hold(before)
        assertEquals(source, Files.readString(f))
    }

    @Test
    fun leavesAnUnrelatedSameSimpleNameOutOfTheForgeCandidates() {
        val unrelated = before.replace("net.minecraftforge.event.TickEvent", "orchard.foreign.TickEvent")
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
    fun guardedReadOnlyOfPhaseAndBudgetNeedsOnlyTheTypeChange() {
        put(owner, mod)
        val body = before.replace("            lastTickLevel = event.world;\n", "")
        val f = put(caller, body)
        val p = pass()
        val a = p.analyze(root)
        assertEquals(2, a.changes.size)
        assertEquals(emptyList(), a.skipped)
        assertEquals(a.changes, p.apply(root).changes)
        assertEquals(after(body), Files.readString(f))
    }

    @Test
    fun keepsAnExistingDefaultListenerRatherThanChoosingDelivery() =
        hold(before.replace("@SubscribeEvent(receiveCanceled = true)", "@SubscribeEvent"))

    @Test
    fun selectorIsExclusiveToTheOrdinaryExactRoute() {
        assertNotNull(ForgeServerLevelTickReads.select(context(), ForwardOutput(), claimed = false))
        assertNull(ForgeServerLevelTickReads.select(context(), ForwardOutput(), claimed = true))
        assertNull(ForgeServerLevelTickReads.select(context("1.18.1"), ForwardOutput(), claimed = false))
    }

    private fun after(source: String) = source.replace("WorldTickEvent", "LevelTickEvent").replace("event.world", "event.level")

    private fun hold(text: String) {
        val f = put(caller, text)
        val m = put(owner, mod)
        val p = pass()
        val a = p.analyze(root)
        val b = p.apply(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.errors)
        assertEquals(listOf("$caller: unproved server-only level tick group; callbacks left unchanged"), a.skipped)
        assertEquals(a, b)
        assertEquals(text, Files.readString(f))
        assertEquals(mod, Files.readString(m))
    }

    private fun pass() = assertNotNull(ForgeServerLevelTickReads.select(context(), ForwardOutput(), claimed = false))

    private fun put(path: String, value: String): Path = root.resolve(path).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, value)
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}
