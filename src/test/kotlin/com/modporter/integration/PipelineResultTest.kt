package com.modporter.integration

import com.modporter.core.pipeline.*
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PipelineResultTest {

    @Test
    fun everyPassReceivesTheSameAbsoluteProjectPath() {
        val input = Path.of(".", "unused", "..")
        val expected = input.toAbsolutePath().normalize()
        val rule = object : ProjectScopedPass {
            override val name = "Source ownership"
            override val order = 1
            override fun analyze(projectDir: Path): PassResult {
                assertEquals(expected, projectDir)
                return PassResult(name, emptyList())
            }
            override fun apply(projectDir: Path) = analyze(projectDir)
            override fun finishProject(projectDir: Path) {
                assertEquals(expected, projectDir)
            }
        }
        assertEquals(0, Pipeline(listOf(rule), dryRun = true).run(input).totalErrors)
    }

    @Test
    fun `summary contains all pass names`() {
        val result = PipelineResult(
            passResults = listOf(
                PassResult("Text Replacement", listOf(
                    Change(Path.of("a.java"), 1, "d", "b", "a", Confidence.HIGH, "r1"),
                    Change(Path.of("a.java"), 2, "d", "b", "a", Confidence.HIGH, "r2"),
                )),
                PassResult("AST Transform", listOf(
                    Change(Path.of("b.java"), 1, "d", "b", "a", Confidence.MEDIUM, "r3"),
                )),
                PassResult("Structural Refactor", emptyList(), errors = listOf("err1"), skipped = listOf("skip1.java")),
            ),
            dryRun = false
        )

        val summary = result.summary()
        assertTrue(summary.contains("Text Replacement: 2 changes"))
        assertTrue(summary.contains("AST Transform: 1 changes"))
        assertTrue(summary.contains("Structural Refactor: 0 changes, 1 skipped"))
        assertTrue(summary.contains("Total changes: 3"))
        assertTrue(summary.contains("Total skipped: 1"))
        assertTrue(summary.contains("Total errors: 1"))
        assertTrue(!summary.contains("DRY RUN"))
    }

    @Test
    fun `summary shows DRY RUN when applicable`() {
        val result = PipelineResult(passResults = emptyList(), dryRun = true)
        val summary = result.summary()
        assertTrue(summary.contains("DRY RUN"))
    }

    @Test
    fun `totalChanges sums across passes`() {
        val result = PipelineResult(
            passResults = listOf(
                PassResult("A", listOf(
                    Change(Path.of("x.java"), 1, "d", "b", "a", Confidence.HIGH, "r1"),
                )),
                PassResult("B", listOf(
                    Change(Path.of("y.java"), 1, "d", "b", "a", Confidence.LOW, "r2"),
                    Change(Path.of("z.java"), 1, "d", "b", "a", Confidence.MEDIUM, "r3"),
                )),
            ),
            dryRun = false
        )
        assertEquals(3, result.totalChanges)
        assertEquals(0, result.totalSkipped)
        assertEquals(0, result.totalErrors)
    }

    @Test
    fun `totalErrors sums across passes`() {
        val result = PipelineResult(
            passResults = listOf(
                PassResult("A", emptyList(), errors = listOf("e1", "e2")),
                PassResult("B", emptyList(), errors = listOf("e3")),
            ),
            dryRun = false
        )
        assertEquals(0, result.totalChanges)
        assertEquals(0, result.totalSkipped)
        assertEquals(3, result.totalErrors)
    }

    @Test
    fun `PassResult confidence counters work`() {
        val result = PassResult("Test", listOf(
            Change(Path.of("a.java"), 1, "d", "b", "a", Confidence.HIGH, "r1"),
            Change(Path.of("a.java"), 2, "d", "b", "a", Confidence.HIGH, "r2"),
            Change(Path.of("a.java"), 3, "d", "b", "a", Confidence.MEDIUM, "r3"),
            Change(Path.of("a.java"), 4, "d", "b", "a", Confidence.LOW, "r4"),
        ))

        assertEquals(4, result.changeCount)
        assertEquals(2, result.highConfidence)
        assertEquals(1, result.mediumConfidence)
        assertEquals(1, result.lowConfidence)
    }

    @Test
    fun `PassResult with skipped items`() {
        val result = PassResult("Test", emptyList(), skipped = listOf("skipped1.java", "skipped2.java"))
        assertEquals(0, result.changeCount)
        assertEquals(2, result.skipped.size)
        assertEquals(2, PipelineResult(listOf(result), dryRun = false).totalSkipped)
    }

    @Test
    fun `Pipeline skips non-applicable passes`() {
        val alwaysSkip = object : Pass {
            override val name = "Always Skip"
            override val order = 1
            override fun analyze(projectDir: Path) = PassResult(name, emptyList())
            override fun apply(projectDir: Path) = PassResult(name, emptyList())
            override fun isApplicable(projectDir: Path) = false
        }

        val pipeline = Pipeline(passes = listOf(alwaysSkip), dryRun = true)
        val result = pipeline.run(Path.of("."))

        assertEquals(0, result.passResults.size, "Non-applicable pass should be skipped")
    }

    @Test
    fun `Pipeline logs errors from passes`() {
        val errorPass = object : Pass {
            override val name = "Error Pass"
            override val order = 1
            override fun analyze(projectDir: Path) = PassResult(name, emptyList(), errors = listOf("test error"))
            override fun apply(projectDir: Path) = analyze(projectDir)
        }

        val pipeline = Pipeline(passes = listOf(errorPass), dryRun = true)
        val result = pipeline.run(Path.of("."))

        assertEquals(1, result.totalErrors)
        assertEquals("test error", result.passResults[0].errors[0])
    }

    @Test
    fun `rule refusal survives confidence filtering and blocks a downstream outcome gate`() {
        val refusal = RuleRefusal("preserve-callback", Path.of("Sample.java"), 12, "callback writes to an unknown owner")
        val rule = object : ProjectScopedPass {
            override val name = "Callback migration"
            override val order = 1
            override fun analyze(projectDir: Path) = PassResult(name, emptyList(), refusals = listOf(refusal))
            override fun apply(projectDir: Path) = analyze(projectDir)
            override fun finishProject(projectDir: Path) = Unit
        }
        val gate = object : OutcomeGatePass {
            override val name = "Acceptance"
            override val order = 2
            override fun analyze(projectDir: Path) = error("requires preceding pass outcomes")
            override fun apply(projectDir: Path) = error("requires preceding pass outcomes")
            override fun analyze(projectDir: Path, precedingResults: List<PassResult>): PassResult {
                assertEquals(refusal, precedingResults.single().refusals.single())
                return PassResult(name, emptyList(), notes = listOf(ReportNote("Acceptance", "blocked")))
            }
            override fun apply(projectDir: Path, precedingResults: List<PassResult>) = analyze(projectDir, precedingResults)
        }
        for (dryRun in listOf(false, true)) {
            val result = Pipeline(listOf(rule, gate), Confidence.HIGH, dryRun).run(Path.of("."))
            assertEquals(1, result.totalErrors)
            assertEquals("blocked", result.passResults.last().notes.single().text)
        }
    }

    @Test
    fun unmatchedAndUnfinishedRulesHaveDistinctOutcomes() {
        val file = Path.of("Sample.java")
        val executed = object : Pass {
            override val name = "Migration"
            override val order = 1
            override val registeredRuleIds = setOf("callback", "unobserved")
            override fun analyze(projectDir: Path): PassResult {
                val execution = RuleExecution()
                execution.match("callback", file, 1).accept()
                execution.match("callback", file, 2)
                return execution.recordIn(PassResult(name, listOf(
                    Change(file, 1, "preserve callback", "before", "after", Confidence.MEDIUM, "callback")
                )))
            }
            override fun apply(projectDir: Path) = analyze(projectDir)
        }
        val blocked = object : Pass by executed {
            override val name = "Later pass"
            override val order = 2
            override fun analyze(projectDir: Path): PassResult = error("earlier refusal must block execution")
        }
        val result = Pipeline(listOf(executed, blocked), Confidence.HIGH, dryRun = true).run(Path.of("."))
        val pass = result.passResults.single()
        assertEquals(1, result.totalErrors)
        assertEquals(2, pass.refusals.single().line)
        assertEquals(listOf(
            RuleOutcome("callback", true, 0, 1, 1, 1),
            RuleOutcome("unobserved", true, 0, 0, 0, 0)
        ), pass.ruleOutcomes())
        assertEquals(PassSkipReason.EARLIER_FAILURE, result.unrunPasses.single().reason)
        assertFalse(result.unrunPasses.single().registeredRuleIds.isEmpty())
    }
}
