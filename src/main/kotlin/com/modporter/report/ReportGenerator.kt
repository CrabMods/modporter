package com.modporter.report

import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PipelineResult
import com.modporter.core.pipeline.RuleOutcome
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Path
import kotlin.io.path.writeText

/** Redact before JSON escaping. Paths may be from a different OS than the reporter. */
internal object ReportPaths {
    private val absolute = Regex(
        """(?i)(?:file:/+|(?<!\w)[a-z]:[\\/]|\\\\|(?<![\w./\\])(?:(?<!:)//(?=[\p{L}\p{N}_.~-])|/(?=[\p{L}\p{N}_.~-]))|(?<![\w.\\])\\(?=\w))[^\r\n"'<>\x60|]*"""
    )

    fun clean(text: String): String = absolute.replace(text, "[host-path]")

    fun display(path: Path): String {
        val value = path.toString().replace('\\', '/')
        return if (path.isAbsolute || value.startsWith('/') || value.startsWith("../") ||
            Regex("^[A-Za-z]:").containsMatchIn(value)) "[project-file]" else clean(value)
    }
}

/**
 * Generates detailed migration reports in Markdown format.
 */
class ReportGenerator(private val createNew: Boolean = false) {
    private fun write(path: Path, text: String) {
        if (createNew) java.nio.file.Files.writeString(path, text, java.nio.file.StandardOpenOption.CREATE_NEW)
        else path.writeText(text)
    }

    fun generateRuleReport(result: PipelineResult, outputPath: Path) {
        val report = RuleReport(
            schemaVersion = 1,
            route = result.migrationContext?.route?.id,
            requiredWorldGates = result.migrationContext?.route?.requiredWorldGates.orEmpty(),
            dryRun = result.dryRun,
            applied = if (result.refusedWithoutPublication) 0 else null,
            passes = result.passResults.map { pass ->
                RulePassReport(ReportPaths.clean(pass.passName), "ran", pass.ruleOutcomes(), pass.errors.map(ReportPaths::clean),
                    pass.skipped.map(ReportPaths::clean), pass.refusals.map { RuleDecisionReport(it.ruleId, ReportPaths.display(it.file), it.line, ReportPaths.clean(it.reason)) },
                    pass.fallbacks.map { RuleDecisionReport(it.ruleId, ReportPaths.display(it.file), it.line, ReportPaths.clean(it.reason)) })
            } + result.unrunPasses.map { pass ->
                RulePassReport(ReportPaths.clean(pass.passName), pass.reason.name, pass.registeredRuleIds.sorted().map {
                    RuleOutcome(it, registered = true, changes = 0, hiddenChanges = 0, accepted = 0, refused = 0)
                })
            }
        )
        write(outputPath, Json { prettyPrint = true; encodeDefaults = true }.encodeToString(RuleReport.serializer(), report))
    }

    fun generate(result: PipelineResult, outputPath: Path) {
        val lowChangeCount = result.passResults.sumOf { it.lowConfidence }
        val refused = result.refusedWithoutPublication
        val report = buildString {
            appendLine("# ${result.pipelineName} Migration Report")
            appendLine()
            appendLine("**Mode**: ${if (result.dryRun) "DRY RUN (no changes applied)" else if (refused) "REFUSED (0 applied)" else "APPLIED"}")
            appendLine("**Total changes**: ${result.totalChanges}")
            appendLine("**Total skipped**: ${result.totalSkipped}")
            appendLine("**Total errors**: ${result.totalErrors}")
            appendLine()
            result.migrationContext?.let { context ->
                appendLine("## Migration path")
                appendLine()
                appendLine("- Route: `${context.route.id}`")
                appendLine("- Platforms: `${context.source.platform}` → `${context.target.platform}`")
                appendLine("- Target Java: ${context.target.javaRelease}; mappings: ${context.target.mappingMode}")
                appendLine("- Target loader: ${context.target.loaderVersion}; Gradle: ${context.target.gradleVersion}")
                appendLine("- Validation profile: `${context.route.validationProfile}` (separate acceptance gate)")
                appendLine("- Required world checks: " + context.route.requiredWorldGates.joinToString(", "))
                context.route.rulePacks.forEach { id ->
                    appendLine("- Rule pack: `$id`, revision ${com.modporter.rules.RulePacks.descriptor(id).revision}")
                }
                context.sourceEvidence.forEach { appendLine("- Source evidence: $it") }
                appendLine()
            }

            appendLine("## Summary by Pass")
            appendLine()
            appendLine("| Pass | Changes | High | Medium | Low | Skipped | Errors |")
            appendLine("|------|---------|------|--------|-----|---------|--------|")
            for (passResult in result.passResults) {
                appendLine(
                    "| ${passResult.passName} | ${passResult.changeCount} | " +
                        "${passResult.highConfidence} | ${passResult.mediumConfidence} | " +
                        "${passResult.lowConfidence} | ${passResult.skipped.size} | ${passResult.errorCount} |"
                )
            }
            appendLine()

            appendLine("## Observed Rule Outcomes")
            appendLine()
            appendLine("Counts describe this input. An accepted match completed its rule's checks. Runtime acceptance is recorded separately.")
            appendLine("A registered rule with zero outcomes has no recorded match or edit in this run.")
            appendLine()
            appendLine("| Pass | Rule | Registered | ${if (result.dryRun) "Proposed" else "Reported changes"} | Hidden by confidence | Accepted matches | Fallbacks | Unresolved |")
            appendLine("|------|------|------------|------------------|----------------------|------------------|-----------|------------|")
            for (pass in result.passResults) {
                for (rule in pass.ruleOutcomes()) {
                    appendLine("| ${pass.passName} | `${rule.ruleId}` | ${if (rule.registered) "Yes" else "—"} | " +
                        "${rule.changes} | ${rule.hiddenChanges} | ${rule.accepted} | ${rule.fallbacks} | ${rule.refused} |")
                }
            }
            appendLine()
            for (pass in result.unrunPasses) {
                appendLine("- ${pass.passName}: ${pass.reason.name.lowercase().replace('_', ' ')} " +
                    "(${pass.registeredRuleIds.size} registered rules).")
            }
            if (result.unrunPasses.isNotEmpty()) appendLine()

            val fallbacks = result.passResults.flatMap { it.fallbacks }
            if (fallbacks.isNotEmpty()) {
                appendLine(if (result.dryRun) "## Selected Fallbacks" else "## Applied Fallbacks")
                appendLine()
                for (fallback in fallbacks) {
                    appendLine("- **${ReportPaths.display(fallback.file)}:${fallback.line}** `${fallback.ruleId}` — ${fallback.reason}")
                }
                appendLine()
            }

            // Evidence-bound decisions (dependency pins, dropped dependencies, excluded integrations).
            val notes = result.passResults.flatMap { pass -> pass.notes.map { pass.passName to it } }
            for (section in notes.map { it.second.section }.distinct()) {
                appendLine("## $section")
                appendLine()
                notes.filter { it.second.section == section }.forEach { (pass, note) -> appendLine("- [$pass] ${note.text}") }
                appendLine()
            }

            appendLine("## Changes Requiring Automated Validation")
            appendLine()
            appendLine("### MEDIUM Confidence (expected to validate under strict gates)")
            appendLine()
            for (passResult in result.passResults) {
                val mediumChanges = passResult.changes.filter { it.confidence == Confidence.MEDIUM }
                if (mediumChanges.isNotEmpty()) {
                    appendLine("#### ${passResult.passName}")
                    for (change in mediumChanges) {
                        appendLine("- **${ReportPaths.display(change.file)}:${change.line}** - ${change.description}")
                        appendLine("  - Before: `${change.before}`")
                        appendLine("  - After: `${change.after}`")
                    }
                    appendLine()
                }
            }

            appendLine("### LOW Confidence (requires automated coverage for strict acceptance)")
            appendLine()
            for (passResult in result.passResults) {
                val lowChanges = passResult.changes.filter { it.confidence == Confidence.LOW }
                if (lowChanges.isNotEmpty()) {
                    appendLine("#### ${passResult.passName}")
                    for (change in lowChanges) {
                        appendLine("- **${ReportPaths.display(change.file)}:${change.line}** - ${change.description}")
                        appendLine("  - Before: `${change.before}`")
                        appendLine("  - After: `${change.after}`")
                    }
                    appendLine()
                }
            }

            if (result.totalSkipped > 0) {
                appendLine("## Skipped Source Shapes")
                appendLine()
                appendLine(
                    "Skipped source shapes are incomplete migrations and must be closed by parser support " +
                        "or explicit automated rules before a hands-off port is accepted."
                )
                appendLine()
                for (passResult in result.passResults) {
                    if (passResult.skipped.isNotEmpty()) {
                        appendLine("### ${passResult.passName}")
                        for (skipped in passResult.skipped) {
                            appendLine("- $skipped")
                        }
                        appendLine()
                    }
                }
            }

            if (result.totalErrors > 0) {
                appendLine("## Errors")
                appendLine()
                for (passResult in result.passResults) {
                    if (passResult.errorCount != 0) {
                        appendLine("### ${passResult.passName}")
                        for (error in passResult.errors) {
                            appendLine("- $error")
                        }
                        for (refusal in passResult.refusals) {
                            appendLine("- ${ReportPaths.display(refusal.file)}:${refusal.line} [${refusal.ruleId}] ${refusal.reason}")
                        }
                        appendLine()
                    }
                }
            }

            if (result.totalErrors > 0 || result.totalSkipped > 0 || lowChangeCount > 0) {
                appendLine("## Unresolved Strict Validation")
                appendLine()
                appendLine("Strict acceptance still requires coverage for these findings.")
                appendLine()
                if (lowChangeCount > 0) {
                    appendLine("- **LOW confidence changes**: add automated coverage or replace with deterministic rules.")
                }
                if (result.totalSkipped > 0) {
                    appendLine("- **Skipped source shapes**: add parser support or explicit source-shape migrations.")
                }
                if (result.totalErrors > 0) {
                    appendLine("- **Reported errors**: fix the failed migration rules or source-derived hard gates.")
                }
                appendLine(
                    "- **Final gates**: compile, client, server, GameTest, world-load, " +
                        "creative-tab browsing, and clean runtime logs must pass."
                )
            }
        }

        write(outputPath, ReportPaths.clean(report))
    }
}

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
@Serializable
private data class RuleReport(
    val schemaVersion: Int,
    val route: String?,
    val requiredWorldGates: List<String>,
    val dryRun: Boolean,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val applied: Int? = null,
    val passes: List<RulePassReport>
)

@Serializable
private data class RulePassReport(
    val pass: String,
    val status: String,
    val rules: List<RuleOutcome>,
    val errors: List<String> = emptyList(),
    val skipped: List<String> = emptyList(),
    val refusals: List<RuleDecisionReport> = emptyList(),
    val fallbacks: List<RuleDecisionReport> = emptyList()
)

@Serializable
private data class RuleDecisionReport(val ruleId: String, val file: String, val line: Int, val reason: String)
