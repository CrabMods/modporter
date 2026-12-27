package com.modporter.report

import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.PipelineResult
import com.modporter.core.pipeline.PublicationStatus
import com.modporter.core.pipeline.RuleOutcome
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.nio.file.Path
import kotlin.io.path.writeText

/**
 * Generates detailed migration reports in Markdown format.
 */
class ReportGenerator {

    private fun PassResult.display(path: Path): String {
        val root = batch?.reportRoot ?: return path.toString()
        if (!path.isAbsolute) return path.toString()
        return if (path.startsWith(root)) root.relativize(path).toString().replace('\\', '/').ifEmpty { "." }
        else "<external>/" + path.fileName
    }

    private fun sanitizeWithRoot(value: String, root: Path?): String {
        if (root == null) return value
        val raw = root.toString()
        val sep = root.fileSystem.separator
        val slash = raw.replace('\\', '/')
        return value
            .replace(raw + sep, "")
            .replace(raw, ".")
            .replace("$slash/", "")
            .replace(slash, ".")
    }

    private fun PassResult.sanitize(value: String): String = sanitizeWithRoot(value, batch?.reportRoot)

    private fun displayRecoveryDir(dir: Path, reportRoot: Path?): String {
        val normalized = dir.toAbsolutePath().normalize()
        if (reportRoot != null && normalized.startsWith(reportRoot)) {
            return reportRoot.relativize(normalized).toString().replace('\\', '/')
        }
        return "<tmpdir>/${normalized.fileName}"
    }

    fun generateRuleReport(result: PipelineResult, outputPath: Path) {
        val report = RuleReport(
            schemaVersion = 1,
            route = result.migrationContext?.route?.id,
            requiredWorldGates = result.migrationContext?.route?.requiredWorldGates.orEmpty(),
            dryRun = result.dryRun,
            passes = result.passResults.map { pass ->
                RulePassReport(
                    pass.passName, "ran", pass.ruleOutcomes(),
                    pass.errors.map { pass.sanitize(it) },
                    pass.skipped.map { pass.sanitize(it) },
                    pass.refusals.map { RuleDecisionReport(it.ruleId, pass.display(it.file), it.line, pass.sanitize(it.reason)) },
                    pass.fallbacks.map { RuleDecisionReport(it.ruleId, pass.display(it.file), it.line, pass.sanitize(it.reason)) }
                )
            } + result.unrunPasses.map { pass ->
                RulePassReport(pass.passName, pass.reason.name, pass.registeredRuleIds.sorted().map {
                    RuleOutcome(it, registered = true, changes = 0, hiddenChanges = 0, accepted = 0, refused = 0)
                })
            }
        )
        val json = Json { prettyPrint = true; encodeDefaults = true }
        val outcome = result.reportPublication
        if (outcome == null) {
            outputPath.writeText(json.encodeToString(RuleReport.serializer(), report))
            return
        }
        // Keep rule observations (including accepted matches and refusals) intact.
        val root = json.encodeToJsonElement(RuleReport.serializer(), report).jsonObject
        val passes = root.getValue("passes").jsonArray.mapIndexed { index, element ->
            val pass = result.passResults.getOrNull(index)
            val state = pass?.publication
            if (pass == null || state == null) element
            else element.jsonObject.withPublication(if (result.dryRun) PublicationStatus.PREVIEW else state, pass.plannedChanges)
        }
        val reportRoot = result.passResults.firstNotNullOfOrNull { it.batch?.reportRoot }
        val baseDetailed = JsonObject(root + ("passes" to JsonArray(passes))).withPublication(outcome, result.plannedChanges)
        val detailed = if (result.recoveryBackupDirs.isEmpty()) baseDetailed else JsonObject(
            baseDetailed + ("recoveryBackups" to JsonArray(
                result.recoveryBackupDirs.map { JsonPrimitive(displayRecoveryDir(it, reportRoot)) }
            ))
        )
        outputPath.writeText(json.encodeToString(JsonObject.serializer(), detailed))
    }

    private fun JsonObject.withPublication(status: PublicationStatus, count: Int): JsonObject =
        JsonObject(this + mapOf(
            "publication" to JsonPrimitive(status.name),
            "plannedChanges" to JsonPrimitive(count),
            "committedChanges" to JsonPrimitive(status.committedChanges(count))
        ))

    private fun publicationLabel(result: PipelineResult): String {
        if (result.dryRun) return "DRY RUN (no changes applied)"
        return if (result.reportPublication == null) "APPLIED" else "APPLY"
    }

    fun generate(result: PipelineResult, outputPath: Path) {
        val lowChangeCount = result.passResults.sumOf { it.lowConfidence }
        val outcome = result.reportPublication
        val report = buildString {
            appendLine("# ${result.pipelineName} Migration Report")
            appendLine()
            appendLine("**Mode**: ${publicationLabel(result)}")
            if (outcome == null) {
                appendLine("**Total changes**: ${result.totalChanges}")
            } else {
                appendLine("**Publication**: $outcome")
                appendLine("**Planned changes**: ${result.plannedChanges}")
                appendLine("**Committed changes**: ${result.committedChanges ?: "unknown"}")
                val reportRoot = result.passResults.firstNotNullOfOrNull { it.batch?.reportRoot }
                for (backupDir in result.recoveryBackupDirs) {
                    appendLine("**Recovery backup**: `${displayRecoveryDir(backupDir, reportRoot)}`")
                }
                appendLine("Rule counts and validation notes describe the planned edits.")
            }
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
                val reportRoot = result.passResults.firstNotNullOfOrNull { it.batch?.reportRoot }
                context.sourceEvidence.forEach { appendLine("- Source evidence: ${sanitizeWithRoot(it, reportRoot)}") }
                appendLine()
            }

            appendLine("## Summary by Pass")
            appendLine()
            val countLabel = if (outcome == null) "Changes" else "Planned changes"
            appendLine("| Pass | $countLabel | High | Medium | Low | Skipped | Errors |")
            appendLine("|------|---------|------|--------|-----|---------|--------|")
            for (passResult in result.passResults) {
                val count = if (outcome == null) passResult.changeCount else passResult.plannedChanges
                appendLine(
                    "| ${passResult.passName} | $count | " +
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
            val ruleLabel = if (result.dryRun || outcome != null) "Proposed" else "Reported changes"
            appendLine("| Pass | Rule | Registered | $ruleLabel | Hidden by confidence | Accepted matches | Fallbacks | Unresolved |")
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

            val fallbackGroups = result.passResults.groupBy { pass ->
                !result.dryRun && (outcome == null || pass.publication == PublicationStatus.COMMITTED)
            }
            for ((applied, passes) in fallbackGroups) {
                val fallbacks = passes.flatMap { pass ->
                    pass.fallbacks.map { pass.display(it.file) to it }
                }
                if (fallbacks.isEmpty()) continue
                appendLine(if (applied) "## Applied Fallbacks" else "## Selected Fallbacks")
                appendLine()
                for ((file, fallback) in fallbacks) {
                    val pass = passes.first { p -> fallback in p.fallbacks }
                    appendLine("- **$file:${fallback.line}** `${fallback.ruleId}` — ${pass.sanitize(fallback.reason)}")
                }
                appendLine()
            }

            // Evidence-bound decisions (dependency pins, dropped dependencies, excluded integrations).
            val notes = result.passResults.flatMap { pass -> pass.notes.map { pass to it } }
            for (section in notes.map { (pass, note) -> pass.sanitize(note.section) }.distinct()) {
                appendLine("## $section")
                appendLine()
                notes.filter { (pass, note) -> pass.sanitize(note.section) == section }
                    .forEach { (pass, note) -> appendLine("- [${pass.passName}] ${pass.sanitize(note.text)}") }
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
                        appendLine("- **${passResult.display(change.file)}:${change.line}** - ${passResult.sanitize(change.description)}")
                        appendLine("  - Before: `${passResult.sanitize(change.before)}`")
                        appendLine("  - After: `${passResult.sanitize(change.after)}`")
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
                        appendLine("- **${passResult.display(change.file)}:${change.line}** - ${passResult.sanitize(change.description)}")
                        appendLine("  - Before: `${passResult.sanitize(change.before)}`")
                        appendLine("  - After: `${passResult.sanitize(change.after)}`")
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
                            appendLine("- ${passResult.sanitize(skipped)}")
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
                            appendLine("- ${passResult.sanitize(error)}")
                        }
                        for (refusal in passResult.refusals) {
                            appendLine("- ${passResult.display(refusal.file)}:${refusal.line} [${refusal.ruleId}] ${passResult.sanitize(refusal.reason)}")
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
