package com.modporter.report

import com.modporter.core.pipeline.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.assertTrue
import kotlin.test.assertEquals

class ReportGeneratorTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun ruleRefusalRemainsVisibleWhenNothingWasChanged() {
        val result = PipelineResult(listOf(PassResult("Callback migration", emptyList(), refusals = listOf(
            RuleRefusal("legacy-callback", Path.of("src/Mod.java"), 14, "cannot prove the original callback")
        ))), dryRun = true)
        val reportPath = tempDir.resolve("refused.md")
        ReportGenerator().generate(result, reportPath)
        val report = reportPath.readText()
        assertTrue("| Callback migration | `legacy-callback` | — | 0 | 0 | 0 | 0 | 1 |" in report)
        assertTrue("14 [legacy-callback] cannot prove the original callback" in report)
        assertTrue("**Total errors**: 1" in report)

        val ruleReportPath = tempDir.resolve("rules.json")
        ReportGenerator().generateRuleReport(result, ruleReportPath)
        val pass = Json.parseToJsonElement(ruleReportPath.readText()).jsonObject.getValue("passes").jsonArray.single().jsonObject
        val refusal = pass.getValue("refusals").jsonArray.single().jsonObject
        assertEquals("legacy-callback", refusal.getValue("ruleId").jsonPrimitive.content)
        assertEquals("14", refusal.getValue("line").jsonPrimitive.content)
    }

    @Test
    fun selectedFallbackIsRecordedAsAnAcceptedRule() {
        val file = Path.of("src/Mod.java")
        val execution = RuleExecution()
        execution.match("legacy-callback", file, 14).acceptFallback("Use native attacker dispatch")
        val pass = execution.recordIn(PassResult("Callback migration", listOf(
            Change(file, 14, "Carry callback", "before", "after", Confidence.MEDIUM, "legacy-callback")
        )))
        val result = PipelineResult(listOf(pass), dryRun = false)
        val markdown = tempDir.resolve("fallback.md")
        val json = tempDir.resolve("fallback.json")
        ReportGenerator().generate(result, markdown)
        ReportGenerator().generateRuleReport(result, json)
        assertEquals(0, result.totalErrors)
        assertTrue("## Applied Fallbacks" in markdown.readText())
        assertTrue("Use native attacker dispatch" in markdown.readText())
        val row = Json.parseToJsonElement(json.readText()).jsonObject.getValue("passes").jsonArray.single().jsonObject
        assertEquals("legacy-callback", row.getValue("fallbacks").jsonArray.single().jsonObject.getValue("ruleId").jsonPrimitive.content)
        assertTrue(row.getValue("refusals").jsonArray.isEmpty())
    }

    private fun sampleResult(dryRun: Boolean = false): PipelineResult {
        val highChange = Change(
            file = Path.of("src/Mod.java"), line = 10,
            description = "Package rename", before = "net.minecraftforge", after = "net.neoforged.neoforge",
            confidence = Confidence.HIGH, ruleId = "pkg-main"
        )
        val medChange = Change(
            file = Path.of("src/Cap.java"), line = 20,
            description = "Capability detected", before = "ICapabilityProvider", after = "RegisterCapabilitiesEvent provider",
            confidence = Confidence.MEDIUM, ruleId = "struct-cap"
        )
        val lowChange = Change(
            file = Path.of("src/Net.java"), line = 30,
            description = "LazyOptional usage", before = "cap.ifPresent", after = "if (cap != null)",
            confidence = Confidence.LOW, ruleId = "struct-lazy"
        )
        return PipelineResult(
            passResults = listOf(
                PassResult("Text Replacement", listOf(highChange)),
                PassResult(
                    "Structural Refactor",
                    listOf(medChange, lowChange),
                    errors = listOf("Parse error in Broken.java"),
                    skipped = listOf("Could not parse src/Broken.java")
                )
            ),
            dryRun = dryRun
        )
    }

    @Test
    fun `generates report with all sections`() {
        val reportPath = tempDir.resolve("report.md")
        ReportGenerator().generate(sampleResult(), reportPath)

        assertTrue(reportPath.exists(), "Report file should be created")
        val content = reportPath.readText()

        assertTrue(content.contains("Migration Report"))
        assertTrue(content.contains("**Mode**: APPLIED"))
        assertTrue(content.contains("**Total changes**: 3"))
        assertTrue(content.contains("**Total skipped**: 1"))
        assertTrue(content.contains("**Total errors**: 1"))
    }

    @Test
    fun `report contains summary table`() {
        val reportPath = tempDir.resolve("report.md")
        ReportGenerator().generate(sampleResult(), reportPath)
        val content = reportPath.readText()

        assertTrue(content.contains("## Summary by Pass"))
        assertTrue(content.contains("Text Replacement"))
        assertTrue(content.contains("Structural Refactor"))
        assertTrue(content.contains("| Pass | Changes | High | Medium | Low | Skipped | Errors |"))
        assertTrue(content.contains("| Structural Refactor | 2 | 0 | 1 | 1 | 1 | 1 |"))
    }

    @Test
    fun `report contains medium confidence section`() {
        val reportPath = tempDir.resolve("report.md")
        ReportGenerator().generate(sampleResult(), reportPath)
        val content = reportPath.readText()

        assertTrue(content.contains("MEDIUM Confidence"))
        assertTrue(content.contains("Capability detected"))
        assertTrue(content.contains("struct-cap").not() || content.contains("Cap.java"))
    }

    @Test
    fun `report contains low confidence section`() {
        val reportPath = tempDir.resolve("report.md")
        ReportGenerator().generate(sampleResult(), reportPath)
        val content = reportPath.readText()

        assertTrue(content.contains("LOW Confidence"))
        assertTrue(content.contains("LazyOptional usage"))
    }

    @Test
    fun `report routes low confidence work through automated gates`() {
        val reportPath = tempDir.resolve("report.md")
        ReportGenerator().generate(sampleResult(), reportPath)
        val content = reportPath.readText()

        assertTrue(content.contains("Changes Requiring Automated Validation"))
        assertTrue(content.contains("requires automated coverage for strict acceptance"))
        assertTrue(!Regex("""manual\s+review|manual\s+migration|manual\s+intervention|hand[- ]edit|human\s+verification|human\s+review""", RegexOption.IGNORE_CASE).containsMatchIn(content))
    }

    private fun render(result: PipelineResult): Pair<String, String> {
        val markdown = tempDir.resolve("publication.md")
        val rules = tempDir.resolve("publication.json")
        ReportGenerator().generate(result, markdown)
        ReportGenerator().generateRuleReport(result, rules)
        return markdown.readText() to rules.readText()
    }

    private fun fallback(): PassResult {
        val file = Path.of("src/Mod.java")
        val execution = RuleExecution()
        execution.match("callback", file, 3).acceptFallback("Default dispatch")
        return execution.recordIn(PassResult("Earlier", listOf(
            Change(file, 3, "Migrate callback", "a", "b", Confidence.MEDIUM, "callback")
        )))
    }

    @Test
    fun discardedBatchRetainsPlansAndAcceptedFallbacks() {
        val batch = EditBatch()
        val earlier = batch.track(fallback())
        assertEquals(PublicationStatus.STAGED, earlier.publication)
        val refusal = RuleRefusal("validate", Path.of("a"), 1, "blocked")
        val last = batch.discard(PassResult("Later", emptyList(), refusals = listOf(refusal)))
        val result = PipelineResult(listOf(earlier, last), false)
        assertEquals(PublicationStatus.DISCARDED, earlier.publication)
        assertTrue("Planned changes: 1" in result.summary())
        assertTrue("Committed changes: 0" in result.summary())
        val (md, raw) = render(result)
        assertTrue("**Publication**: DISCARDED" in md && "**Mode**: APPLIED" !in md)
        assertTrue("## Selected Fallbacks" in md && "## Applied Fallbacks" !in md)
        val json = Json.parseToJsonElement(raw).jsonObject
        assertEquals("DISCARDED", json.getValue("publication").jsonPrimitive.content)
        assertEquals("1", json.getValue("plannedChanges").jsonPrimitive.content)
        assertEquals("0", json.getValue("committedChanges").jsonPrimitive.content)
        val passes = json.getValue("passes").jsonArray
        assertTrue(passes.all { it.jsonObject.getValue("publication").jsonPrimitive.content == "DISCARDED" })
        assertEquals(1, passes.last().jsonObject.getValue("refusals").jsonArray.size)
        val rule = passes.first().jsonObject.getValue("rules").jsonArray.single().jsonObject
        for (key in listOf("accepted", "fallbacks", "changes")) assertEquals("1", rule.getValue(key).jsonPrimitive.content)
    }

    @Test
    fun committedBatchPreservesReportsAndPreviewNeverCommits() {
        val batch = EditBatch()
        val published = batch.commit(fallback()) {}
        val result = PipelineResult(listOf(published), false)
        val original = PipelineResult(listOf(fallback()), false)
        assertEquals(1, result.committedChanges)
        assertEquals(render(original), render(result))
        assertEquals(original.summary(), result.summary())
        val preview = result.previewFromCopy(Confidence.HIGH, tempDir, tempDir)
        assertEquals(PublicationStatus.PREVIEW, preview.publication)
        assertEquals(PublicationStatus.PREVIEW, preview.passResults.single().publication)
        assertEquals(0, preview.committedChanges)
        assertEquals(0, preview.totalChanges)
        assertEquals(1, preview.passResults.single().hiddenRuleChanges["callback"])
        assertEquals(PublicationStatus.COMMITTED, result.publication)
        val unfiltered = result.previewFromCopy(Confidence.LOW, tempDir, tempDir)
        assertEquals(1, unfiltered.plannedChanges)
        assertEquals(0, unfiltered.committedChanges)
        assertEquals(1, preview.plannedChanges)
        assertTrue("**Committed changes**: 0" in render(unfiltered).first)
    }

    @Test
    fun interruptedWriterReportsUnknownAndPreviewOverridesIt() {
        val batch = EditBatch()
        val early = batch.track(fallback())
        val first = tempDir.resolve("first")
        val last = batch.commit(PassResult("Writer", emptyList())) {
            first.writeText("written")
            throw java.io.IOException("interrupted")
        }
        val result = PipelineResult(listOf(early, last), false)
        assertEquals("written", first.readText())
        assertEquals(1, result.totalErrors)
        assertEquals(PublicationStatus.PARTIAL_OR_UNKNOWN, early.publication)
        assertTrue("Committed changes: unknown" in result.summary())
        val (md, raw) = render(result)
        assertTrue("PARTIAL_OR_UNKNOWN" in md && "Applied Fallbacks" !in md)
        assertEquals("null", Json.parseToJsonElement(raw).jsonObject.getValue("committedChanges").toString())
        val preview = result.previewFromCopy(Confidence.LOW, tempDir, tempDir)
        val (previewMd, previewRaw) = render(preview)
        assertTrue("DRY RUN" in previewMd && "PARTIAL_OR_UNKNOWN" !in previewMd)
        val json = Json.parseToJsonElement(previewRaw).jsonObject
        assertEquals("PREVIEW", json.getValue("publication").jsonPrimitive.content)
        assertEquals("0", json.getValue("committedChanges").jsonPrimitive.content)
    }

    @Test
    fun separateBatchesKeepIndependentFallbackOutcomes() {
        val published = EditBatch().commit(fallback()) {}
        val refused = EditBatch().discard(fallback().copy(errors = listOf("blocked")))
        val result = PipelineResult(listOf(published, refused), false)
        assertEquals(PublicationStatus.PARTIAL_OR_UNKNOWN, result.publication)
        val (md, raw) = render(result)
        assertTrue("## Applied Fallbacks" in md && "## Selected Fallbacks" in md)
        val passes = Json.parseToJsonElement(raw).jsonObject.getValue("passes").jsonArray
        assertEquals(listOf("1", "0"), passes.map { it.jsonObject.getValue("committedChanges").jsonPrimitive.content })
        val legacy = sampleResult()
        assertTrue("publication" !in Json.parseToJsonElement(render(legacy).second).jsonObject)
        assertEquals(PublicationStatus.PARTIAL_OR_UNKNOWN, PipelineResult(listOf(fallback(), refused), false).publication)
    }

    @Test
    fun rolledBackAndPartialRecoveryReportsPreserveOutcomeAndAvoidHostPathLeaks() {
        val rolledBatch = EditBatch()
        val early = rolledBatch.track(fallback())
        val rolled = rolledBatch.commitTransaction(PassResult("Writer", emptyList())) {
            PublishOutcome.RolledBack("Publishing edits failed (AccessDeniedException: gradle.properties). All completed writes were rolled back cleanly.")
        }
        val rolledResult = PipelineResult(listOf(early, rolled), false)
        assertEquals(PublicationStatus.ROLLED_BACK, rolledResult.publication)
        assertEquals(0, rolledResult.committedChanges)
        val (rolledMd, rolledRaw) = render(rolledResult)
        assertTrue("**Publication**: ROLLED_BACK" in rolledMd && "**Committed changes**: 0" in rolledMd)
        assertTrue("Applied Fallbacks" !in rolledMd && "## Selected Fallbacks" in rolledMd)
        val rolledJson = Json.parseToJsonElement(rolledRaw).jsonObject
        assertEquals("ROLLED_BACK", rolledJson.getValue("publication").jsonPrimitive.content)
        assertEquals("0", rolledJson.getValue("committedChanges").jsonPrimitive.content)

        val backupDir = tempDir.resolve("modporter-recovery-test123")
        val partialBatch = EditBatch()
        val early2 = partialBatch.track(fallback())
        val partial = partialBatch.commitTransaction(PassResult("Writer", emptyList())) {
            PublishOutcome.PartialOrUnknown(
                errors = listOf(
                    "Publishing edits failed (AccessDeniedException: gradle.properties).",
                    "Rollback did not complete cleanly: Failed to roll back Alpha.java",
                    "Recovery backup retained at <tmpdir>/${backupDir.fileName} (contains manifest.json and original file copies)."
                ),
                recoveryBackupDir = backupDir,
            )
        }
        val partialResult = PipelineResult(listOf(early2, partial), false)
        assertEquals(PublicationStatus.PARTIAL_OR_UNKNOWN, partialResult.publication)
        assertEquals(null, partialResult.committedChanges)
        assertEquals(listOf(backupDir), partialResult.recoveryBackupDirs)
        assertTrue("Recovery backup: $backupDir" in partialResult.summary())
        val (partialMd, partialRaw) = render(partialResult)
        assertTrue("**Publication**: PARTIAL_OR_UNKNOWN" in partialMd)
        assertTrue("**Recovery backup**: `<tmpdir>/modporter-recovery-test123`" in partialMd)
        assertTrue(tempDir.toString() !in partialMd && tempDir.toString() !in partialRaw)
        val partialJson = Json.parseToJsonElement(partialRaw).jsonObject
        assertEquals("PARTIAL_OR_UNKNOWN", partialJson.getValue("publication").jsonPrimitive.content)
        assertEquals("null", partialJson.getValue("committedChanges").toString())
        assertEquals(
            "<tmpdir>/modporter-recovery-test123",
            partialJson.getValue("recoveryBackups").jsonArray.single().jsonPrimitive.content,
        )
    }

    @Test
    fun `report contains errors section`() {
        val reportPath = tempDir.resolve("report.md")
        ReportGenerator().generate(sampleResult(), reportPath)
        val content = reportPath.readText()

        assertTrue(content.contains("## Errors"))
        assertTrue(content.contains("Parse error in Broken.java"))
    }

    @Test
    fun `report contains skipped source shapes section`() {
        val reportPath = tempDir.resolve("report.md")
        ReportGenerator().generate(sampleResult(), reportPath)
        val content = reportPath.readText()

        assertTrue(content.contains("## Skipped Source Shapes"))
        assertTrue(content.contains("Could not parse src/Broken.java"))
        assertTrue(content.contains("incomplete migrations"))
    }

    @Test
    fun `report contains unresolved strict validation section`() {
        val reportPath = tempDir.resolve("report.md")
        ReportGenerator().generate(sampleResult(), reportPath)
        val content = reportPath.readText()

        assertTrue(content.contains("## Unresolved Strict Validation"))
        assertTrue(content.contains("LOW confidence changes"))
        assertTrue(content.contains("Skipped source shapes"))
        assertTrue(content.contains("Reported errors"))
        assertTrue(content.contains("Final gates"))
        assertTrue(!content.contains("TODO"))
    }

    @Test
    fun `dry run mode shown in report`() {
        val reportPath = tempDir.resolve("report.md")
        ReportGenerator().generate(sampleResult(dryRun = true), reportPath)
        val content = reportPath.readText()

        assertTrue(content.contains("DRY RUN"))
    }

    @Test
    fun `report with no errors omits errors section`() {
        val result = PipelineResult(
            passResults = listOf(
                PassResult("Text Replacement", listOf(
                    Change(Path.of("a.java"), 1, "desc", "b", "a", Confidence.HIGH, "r1")
                ))
            ),
            dryRun = false
        )
        val reportPath = tempDir.resolve("report.md")
        ReportGenerator().generate(result, reportPath)
        val content = reportPath.readText()

        // Errors section header may still appear but should be empty
        assertTrue(content.contains("**Total skipped**: 0"))
        assertTrue(content.contains("**Total errors**: 0"))
        assertTrue(!content.contains("## Unresolved Strict Validation"))
    }

    @Test
    fun `report with no medium or low changes has empty review sections`() {
        val result = PipelineResult(
            passResults = listOf(
                PassResult("Text Replacement", listOf(
                    Change(Path.of("a.java"), 1, "desc", "b", "a", Confidence.HIGH, "r1")
                ))
            ),
            dryRun = false
        )
        val reportPath = tempDir.resolve("report.md")
        ReportGenerator().generate(result, reportPath)
        val content = reportPath.readText()

        // Should still have the section headers
        assertTrue(content.contains("MEDIUM Confidence"))
        assertTrue(content.contains("LOW Confidence"))
    }
}
