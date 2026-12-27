package com.modporter.report

import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PipelineResult
import com.modporter.core.pipeline.RuleOutcome
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Path
import kotlin.io.path.writeText

/**
 * Generates detailed migration reports in Markdown format.
 */
class ReportGenerator {

    fun generateRuleReport(result: PipelineResult, outputPath: Path) {
        val safe = result.forReport()
        val report = RuleReport(
            schemaVersion = 1,
            route = result.migrationContext?.route?.id,
            requiredWorldGates = result.migrationContext?.route?.requiredWorldGates.orEmpty(),
            dryRun = result.dryRun,
            passes = safe.passResults.map { pass ->
                RulePassReport(pass.passName, "ran", pass.ruleOutcomes(), pass.errors,
                    pass.skipped, pass.refusals.map { RuleDecisionReport(it.ruleId, it.file.toString(), it.line, it.reason) },
                    pass.fallbacks.map { RuleDecisionReport(it.ruleId, it.file.toString(), it.line, it.reason) })
            } + result.unrunPasses.map { pass ->
                RulePassReport(pass.passName, pass.reason.name, pass.registeredRuleIds.sorted().map {
                    RuleOutcome(it, registered = true, changes = 0, hiddenChanges = 0, accepted = 0, refused = 0)
                })
            }
        )
        val json = Json { prettyPrint = true; encodeDefaults = true }
        val fields = json.encodeToJsonElement(RuleReport.serializer(), report) as JsonObject
        val publication = result.publication
        val payload = if (publication == null) fields else JsonObject(fields + mapOf(
            "plannedByPass" to JsonArray(publication.plannedByPass.map { JsonPrimitive(it) }),
            "applied" to JsonPrimitive(result.appliedChanges),
        ))
        outputPath.writeText(json.encodeToString(JsonObject.serializer(), payload))
    }

    fun generate(result: PipelineResult, outputPath: Path) = writeMarkdown(result.forReport(), outputPath)

    private fun writeMarkdown(result: PipelineResult, outputPath: Path) {
        val lowChangeCount = result.passResults.sumOf { it.lowConfidence }
        val report = buildString {
            appendLine("# ${result.pipelineName} Migration Report")
            appendLine()
            val mode = when {
                result.dryRun -> "DRY RUN (no changes applied)"
                result.publication != null && (result.totalErrors > 0 || result.totalSkipped > 0) -> "REFUSED (no changes applied)"
                else -> "APPLIED"
            }
            appendLine("**Mode**: $mode")
            result.publication?.let {
                appendLine("**Planned changes**: ${it.plannedByPass.sum()}")
                appendLine("**Applied changes**: ${result.appliedChanges}")
            }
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
                    appendLine("- **${fallback.file}:${fallback.line}** `${fallback.ruleId}` — ${fallback.reason}")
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
                        appendLine("- **${change.file}:${change.line}** - ${change.description}")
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
                        appendLine("- **${change.file}:${change.line}** - ${change.description}")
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
                            appendLine("- $refusal")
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

        outputPath.writeText(report)
    }
}

// Keep private exception details in the original result. Both report formats use the
// same project-relative projection, including notes, source evidence and excerpts.
private val unsafeDetail = Regex(
    """(?i)(?:[a-z]:[\\/]|\\\\|(?<![\w.])/(?![/*])|file:/|password|passwd|secret|token\s*[:=]|api[-_]?key|credentials?|org\.gradle\.java\.home)"""
)

private fun PipelineResult.forReport(): PipelineResult {
    val root = publication?.root ?: return this
    fun text(value: String): String {
        val relative = value.replace(root.toString() + root.fileSystem.separator, "")
            .replace(root.toString(), ".")
        return if (unsafeDetail.containsMatchIn(relative)) "[private detail omitted]" else relative.take(512)
    }
    fun file(path: Path): Path {
        val normalized = path.normalize()
        val relative = when {
            !normalized.isAbsolute -> normalized
            normalized.startsWith(root) -> root.relativize(normalized)
            else -> return Path.of("[external]")
        }
        if (relative.startsWith("..")) return Path.of("[external]")
        return Path.of(text(relative.toString().replace('\\', '/')))
    }
    return copy(
        migrationContext = migrationContext?.let { it.copy(sourceEvidence = it.sourceEvidence.map(::text)) },
        passResults = passResults.map { pass ->
            pass.copy(
                changes = pass.changes.map { it.copy(file = file(it.file), description = text(it.description),
                    before = text(it.before), after = text(it.after)) },
                errors = pass.errors.map(::text),
                skipped = pass.skipped.map(::text),
                refusals = pass.refusals.map { it.copy(file = file(it.file), reason = text(it.reason)) },
                fallbacks = pass.fallbacks.map { it.copy(file = file(it.file), reason = text(it.reason)) },
                notes = pass.notes.map { it.copy(section = text(it.section), text = text(it.text)) },
            )
        },
    )
}

@Serializable
private data class RuleReport(
    val schemaVersion: Int,
    val route: String?,
    val requiredWorldGates: List<String>,
    val dryRun: Boolean,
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
