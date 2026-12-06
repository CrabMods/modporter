package com.modporter.rules

import com.modporter.platforms.neoforge.ResolutionWatchdog
import org.junit.jupiter.api.Test
import kotlin.test.*

/** Lead decision 4: the source classpath resolution stops only on 600 s without new output or at the overall cap. */
class ResolutionWatchdogTest {
    /** A simulated process: [exitAt] (ms) or never, and an output length as a function of time. */
    private class Simulation(val exitAt: Long?, val output: (Long) -> Long) {
        var now = 0L
        val clock = { now }
        val wait = { millis: Long ->
            val target = now + millis
            now = if (exitAt != null && exitAt in (now + 1)..target) exitAt else target
            exitAt != null && now >= exitAt
        }
        val progress = { output(now) }
    }

    private fun watchdog(simulation: Simulation, stall: Long = 600_000, cap: Long = 3_600_000) =
        ResolutionWatchdog(stall, cap, 1_000, simulation.clock)

    @Test fun `a run that keeps printing is not stopped at the former 600 s limit`() {
        // Output every 5 minutes, exit after 25 minutes.
        val simulation = Simulation(1_500_000) { now -> now / 300_000 }
        val outcome = watchdog(simulation).await(simulation.wait, simulation.progress)
        assertTrue(outcome.exited)
        assertNull(outcome.failure)
        assertEquals(1_500_000, outcome.elapsedMillis)
        assertEquals(300_000, outcome.longestSilenceMillis)
        val record = outcome.record(600_000, 3_600_000).toString()
        assertTrue("\"elapsedSeconds\":1500.0" in record && "\"stallLimitSeconds\":600" in record && "\"capSeconds\":3600" in record, record)
    }

    @Test fun `a run without new output for 600 s is stopped, never extended`() {
        // Prints for 2 minutes, then nothing.
        val simulation = Simulation(null) { now -> minOf(now, 120_000) / 1_000 }
        val outcome = watchdog(simulation).await(simulation.wait, simulation.progress)
        assertFalse(outcome.exited)
        assertTrue(outcome.failure!!.startsWith("made no observable progress (no new output) for 600 s"), outcome.failure)
        assertEquals(720_000, outcome.elapsedMillis)
        assertEquals(600_000, outcome.longestSilenceMillis)
    }

    @Test fun `a run that keeps printing past the overall cap is stopped there`() {
        val simulation = Simulation(null) { now -> now / 10_000 }
        val outcome = watchdog(simulation).await(simulation.wait, simulation.progress)
        assertFalse(outcome.exited)
        assertTrue(outcome.failure!!.startsWith("was still running after the overall cap of 3600 s"), outcome.failure)
        assertEquals(3_600_000, outcome.elapsedMillis)
    }

    @Test fun `a quick exit reports its duration`() {
        val simulation = Simulation(42_500) { 7 }
        val outcome = watchdog(simulation).await(simulation.wait, simulation.progress)
        assertTrue(outcome.exited)
        assertEquals(42_500, outcome.elapsedMillis)
        assertEquals(42_500, outcome.longestSilenceMillis)
    }

    @Test fun `inconsistent limits are refused`() {
        assertFailsWith<IllegalArgumentException> { ResolutionWatchdog(4_000_000, 3_600_000) }
        assertEquals(600_000, ResolutionWatchdog.STALL_MILLIS)
        assertEquals(3_600_000, ResolutionWatchdog.CAP_MILLIS)
    }
}
