package com.modporter.platforms.neoforge

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Progress watchdog of a Gradle resolution process whose console output goes to a log.
 *
 * The process is stopped only when it makes no observable progress (its output does not grow) for [stallMillis], or when it
 * is still running after [capMillis] in total. A run that keeps producing output is never stopped before the cap, and a
 * stalled run is never extended. [Outcome] carries the measured durations so the caller can record them.
 */
internal class ResolutionWatchdog(
    val stallMillis: Long = STALL_MILLIS,
    val capMillis: Long = CAP_MILLIS,
    private val pollMillis: Long = 1_000,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    init { require(stallMillis in 1..capMillis && pollMillis > 0) { "Watchdog limits are inconsistent" } }

    class Outcome(val exited: Boolean, val failure: String?, val elapsedMillis: Long, val longestSilenceMillis: Long) {
        fun record(stallMillis: Long, capMillis: Long): JsonObject = buildJsonObject {
            put("schema", "modporter.resolution-watchdog.v1")
            put("exited", exited)
            failure?.let { put("failure", it) }
            put("elapsedSeconds", elapsedMillis / 1000.0)
            put("longestSilenceSeconds", longestSilenceMillis / 1000.0)
            put("stallLimitSeconds", stallMillis / 1000)
            put("capSeconds", capMillis / 1000)
        }
    }

    /**
     * Waits until [waitForExit] (wait up to the given milliseconds, true once the process has exited) reports an exit, or a
     * limit is reached. [progress] is the observable output measure (the log's length): any change counts as progress.
     */
    fun await(waitForExit: (Long) -> Boolean, progress: () -> Long): Outcome {
        val start = clock()
        var lastProgress = start
        var lastValue = progress()
        var longest = 0L
        while (true) {
            val exited = waitForExit(pollMillis)
            val now = clock()
            val value = progress()
            if (value != lastValue) {
                longest = maxOf(longest, now - lastProgress)
                lastValue = value
                lastProgress = now
            }
            val silence = now - lastProgress
            if (exited) return Outcome(true, null, now - start, maxOf(longest, silence))
            if (silence >= stallMillis) return Outcome(false, "made no observable progress (no new output) for ${silence / 1000} s " +
                "(limit ${stallMillis / 1000} s)", now - start, maxOf(longest, silence))
            if (now - start >= capMillis) return Outcome(false, "was still running after the overall cap of ${capMillis / 1000} s " +
                "(last output ${silence / 1000} s ago)", now - start, maxOf(longest, silence))
        }
    }

    companion object {
        /** Lead decision 4 (library round 6A): 600 s without new output is a stall. */
        const val STALL_MILLIS = 600_000L

        /**
         * Overall cap: 3600 s. Healthy resolutions finish far below it: the 691 completed resolve-current.log runs of the
         * route work directories report Gradle build times of median 15 s, p95 47 s, max 83 s, and the whole source classpath
         * pass took 36 s (constructionwand), 3 min 24 s (Create), 3 min 50 s (WorldEdit) and 2 min 18 s to 9 min 08 s
         * (Registrate, under load) in the 2026-11-22 port logs. A run still printing after six times the former fixed 600 s
         * limit is a runaway (a retry or download loop that keeps printing), not a slow resolution, and the cap bounds what one
         * port may hold of a shared host.
         */
        const val CAP_MILLIS = 3_600_000L
    }
}
