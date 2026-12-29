package com.modporter.report

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.PipelineResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleFallback
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReportPrivacyTest {
    @TempDir lateinit var temp: Path

    @Test
    fun preservesParserOperatorsBesideRealPaths() {
        val expected = """Expected one of "/" "/=" "*" "+" "<<" ">>" ">=" """
        val cleaned = ReportPaths.clean(expected + "at '/tmp/private/Bad.java'")
        assertTrue(cleaned == expected + "at '[host-path]'", cleaned)
    }

    @Test
    fun redactsPunctuationLedRootsWithoutConsumingDivisionOperators() {
        val operators = """Expected "/" "/=" "*" "+" """
        for (root in listOf("/@private", "/+private", "/=private", "/#private", "//@private")) {
            val actual = ReportPaths.clean(operators + "at '$root/project/Bad.java'")
            assertTrue(actual == operators + "at '[host-path]'", actual)
        }
    }

    @Test
    fun redactsUnixWindowsAndUncInDecisionsDiagnosticsAndSnippets() {
        val roots = listOf("/tmp/modporter-preview-privateRoot/project", "/home/privateRoot/dev", "/@privateRoot/project",
            """D:\privateRoot\repo""", "C:/privateRoot/checkout", """\\privateRoot\share""")
        for ((index, root) in roots.withIndex()) {
            val file = Path.of("src/Mod.java")
            val absolute = temp.resolve("privateRoot/Mod.java")
            val nested = "cause='$root/Bad.java' [tag]"
            val result = PipelineResult(listOf(PassResult("test", listOf(
                Change(absolute, 1, nested, nested, nested, Confidence.MEDIUM, "example")),
                errors = listOf(nested), skipped = listOf(nested), notes = listOf(ReportNote("Note", nested)),
                refusals = listOf(RuleRefusal("example", absolute, 1, nested)),
                fallbacks = listOf(RuleFallback("example", file, 2, nested))
            )), dryRun = index % 2 == 0)
            val json = temp.resolve("$index.json")
            val md = temp.resolve("$index.md")
            ReportGenerator().generateRuleReport(result, json)
            ReportGenerator().generate(result, md)
            Json.parseToJsonElement(Files.readString(json))
            for (report in listOf(json, md)) {
                val text = Files.readString(report)
                assertFalse("privateRoot" in text || "modporter-preview-" in text)
                assertTrue("src/Mod.java" in text && "example" in text && "[tag]" in text)
            }
        }
    }
}
