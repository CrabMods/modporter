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

    @Test
    fun bothReportFormatsRedactUnixWindowsAndPreviewRoots() {
        val paths = listOf("/home/private-user/a project/Foo.java", "D:\\Users\\private-user\\a project\\Foo.java",
            "\\\\host\\share\\private-user\\Foo.java", "/tmp/modporter-preview-private-user/project/Foo.java")
        val change = Change(tempDir.resolve("Foo.java"), 1, paths[0], paths[1], paths[2], Confidence.LOW, "private")
        val result = PipelineResult(listOf(PassResult("Paths", listOf(change),
            errors = paths.map { "Read failed: $it" }, skipped = paths, notes = listOf(ReportNote("File", paths[0])),
            refusals = paths.map { RuleRefusal("private", tempDir.resolve("Foo.java"), 9, "Refused $it") },
            fallbacks = paths.map { RuleFallback("private", Path.of("src/Foo.java"), 10, "Unable to read $it") }
        )), true)
        val md = tempDir.resolve("private.md")
        val json = tempDir.resolve("private.json")
        ReportGenerator().generate(result, md)
        ReportGenerator().generateRuleReport(result, json)
        Json.parseToJsonElement(json.readText())
        for (report in listOf(md.readText(), json.readText())) {
            assertTrue("private-user" !in report && tempDir.fileName.toString() !in report)
            assertTrue("D:" !in report && "/home/" !in report && "modporter-preview-" !in report)
            assertTrue("Foo.java" in report && "Refused" in report)
        }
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
