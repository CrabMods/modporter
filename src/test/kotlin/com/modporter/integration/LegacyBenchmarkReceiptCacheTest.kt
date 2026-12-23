package com.modporter.integration

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class LegacyBenchmarkReceiptCacheTest {
    @TempDir lateinit var temp: Path

    @Test
    fun unrelatedUnitTestsDoNotInvalidateTheRuntimeHarness() {
        Files.writeString(temp.resolve("RealModBenchmarkTest.kt"), "launch")
        val helper = Files.writeString(temp.resolve("LegacyDimensionVisits.kt"), "first")
        val before = LegacyBenchmarkReceiptCache.harnessHashes(temp)
        Files.writeString(temp.resolve("BuildSystemTest.kt"), "unrelated")
        assertEquals(before, LegacyBenchmarkReceiptCache.harnessHashes(temp))
        Files.writeString(helper, "changed")
        kotlin.test.assertNotEquals(before, LegacyBenchmarkReceiptCache.harnessHashes(temp))
    }

    @Test
    fun `the world timeout advances once per complete distinct native observation`() {
        val progress = LegacyDimensionVisits.Progress()
        val log = temp.resolve("client.log")
        val marker = "[ModPorterContent] OK ITEM/example:wand {}"
        Files.writeString(log, "normal log\n$marker")
        assertEquals(0L, progress.additionalSeconds(log))
        Files.writeString(log, "\n$marker\n[ModPorterDimensions] SERVER example:world\n",
            java.nio.file.StandardOpenOption.APPEND)
        assertEquals(10L, progress.additionalSeconds(log))
        assertEquals(0L, progress.additionalSeconds(log))
    }

    @Test
    fun `a verified runtime suite is reused until the original evidence or scope changes`() {
        val prior = Files.createDirectory(temp.resolve("original"))
        val passed = RealModBenchmarkTest.CheckResult(RealModBenchmarkTest.CheckStatus.PASS, "passed")
        val verdict = LegacyBenchmarkReceiptCache.Verdict(
            passed, passed, passed, passed,
            StrictReviewValidationSummary(0, 0, 0, 0, 0, "NOT_EVALUATED"),
            LegacyCapabilityNativeValidation.notEvaluated()
        )
        for (task in listOf("runServer", "runGameTestServer", "runClient", "runClientWorld")) {
            Files.writeString(prior.resolve("case-$task.log"), task)
            Files.writeString(prior.resolve("case-$task.game.log"), "game-$task")
        }
        val key = LegacyBenchmarkReceiptCache.digest(listOf("identical inputs"))
        val cache = temp.resolve("receipts")
        LegacyBenchmarkReceiptCache.open(cache, key) { true }.use { it.remember(prior, "case", verdict) }
        val next = Files.createDirectory(temp.resolve("next"))
        LegacyBenchmarkReceiptCache.open(cache, key) { true }.use {
            assertNull(it.lookup(next, "case") { log -> !log.fileName.toString().endsWith(".game.log") })
            assertEquals(verdict, it.lookup(next, "case") { true })
        }
        assertEquals("game-runClientWorld", Files.readString(next.resolve("case-runClientWorld.game.log")))
        assertEquals("runClientWorld", Files.readString(next.resolve("case-runClientWorld.log")))
        LegacyBenchmarkReceiptCache.open(cache, key) { false }.use {
            assertNull(it.lookup(next, "case") { true })
            assertFailsWith<IllegalArgumentException> { it.remember(prior, "case", verdict) }
        }
        Files.writeString(prior.resolve("case-runClient.log"), "changed")
        LegacyBenchmarkReceiptCache.open(cache, key) { true }.use { assertNull(it.lookup(next, "case") { true }) }
    }

    @Test
    fun `the frozen world is supplied again without launching its generator`() {
        val key = LegacyBenchmarkReceiptCache.digest(listOf("server and generation settings"))
        val cache = temp.resolve("worlds").resolve(".")
        val world = Files.createDirectory(temp.resolve("generated"))
        Files.writeString(world.resolve("level.dat"), "fixture")
        val firstLog = temp.resolve("first.log")
        val secondLog = temp.resolve("second.log")
        val copy = { from: Path, to: Path -> Files.copy(from.resolve("level.dat"), to.resolve("level.dat")); Unit }
        val first = assertNotNull(LegacyBenchmarkReceiptCache.worldFixture(cache, key, firstLog, {
            Files.writeString(firstLog, "seeded and stopped")
            world
        }, copy))
        val second = LegacyBenchmarkReceiptCache.worldFixture(cache, key, secondLog, { error("generator launched again") }, copy)
        assertEquals(first.toRealPath(), first)
        assertEquals(first, second)
        assertEquals("seeded and stopped", Files.readString(secondLog))
    }
}
