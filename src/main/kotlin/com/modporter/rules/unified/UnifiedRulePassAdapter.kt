package com.modporter.rules.unified

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.Path

/**
 * Outcome returned by a backend-supplied [UnifiedRuleExecutor] after applying a conflict-free [UnifiedPlan].
 */
data class UnifiedExecutionOutcome(
    val changes: List<Change>,
    val errors: List<String> = emptyList(),
    val notes: List<ReportNote> = emptyList(),
    val skipped: List<String> = emptyList()
)

/**
 * Backend-supplied write/reparse callback invoked by [UnifiedRulePassAdapter.apply]
 * ONLY when [UnifiedPlan.hasBlockingFindings] is false and [UnifiedPlan.edits] is non-empty.
 */
fun interface UnifiedRuleExecutor {
    fun apply(projectDir: Path, plan: UnifiedPlan): UnifiedExecutionOutcome
}

/**
 * Wraps a validated [UnifiedRuleSet], a backend-supplied [SymbolResolverAdapter], and a
 * [UnifiedRuleExecutor] into a standard [Pass] with complete [registeredRuleIds] and
 * [com.modporter.core.pipeline.RuleRefusal] accounting.
 *
 * Strictly additive: introduces zero breaking changes to [Pass] or [com.modporter.rules.RulePackProvider].
 */
class UnifiedRulePassAdapter(
    override val name: String,
    override val order: Int,
    ruleSet: UnifiedRuleSet,
    private val resolver: SymbolResolverAdapter,
    private val executor: UnifiedRuleExecutor,
    private val planner: UnifiedRulePlanner = UnifiedRulePlanner(),
    override val migratesBuildRoot: Boolean = false,
    private val applicabilityCheck: ((Path, MigrationContext?) -> Boolean)? = null
) : Pass {
    val ruleSet: UnifiedRuleSet = UnifiedRuleLoader.validate(ruleSet)

    override val registeredRuleIds: Set<String> =
        this.ruleSet.rules.sortedWith(compareBy<UnifiedRule>({ it.priority }, { it.id }))
            .mapTo(linkedSetOf()) { it.id }

    override fun isApplicable(projectDir: Path): Boolean =
        applicabilityCheck?.invoke(projectDir, null) ?: true

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean {
        val routeMatches = context.route.id == ruleSet.routeId &&
            context.source.platform == ruleSet.from &&
            context.target.platform == ruleSet.to
        if (!routeMatches) return false
        return applicabilityCheck?.invoke(projectDir, context) ?: true
    }

    /**
     * Pure planning preview. Never calls [executor] and never mutates [projectDir].
     */
    override fun analyze(projectDir: Path): PassResult {
        val plan = planner.plan(projectDir, ruleSet, resolver)
        return plan.toPassResult(name, projectDir, applied = false)
    }

    /**
     * Transactional fail-closed execution. If any refusal or single-writer conflict exists,
     * [executor] is never called and zero files are modified.
     */
    override fun apply(projectDir: Path): PassResult {
        val plan = planner.plan(projectDir, ruleSet, resolver)
        if (plan.hasBlockingFindings) {
            return plan.toPassResult(name, projectDir, applied = true)
        }
        if (plan.edits.isEmpty()) {
            return PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds)
        }
        val outcome = executor.apply(projectDir, plan)
        if (outcome.errors.isNotEmpty()) {
            return PassResult(
                passName = name,
                changes = emptyList(),
                errors = outcome.errors,
                skipped = outcome.skipped,
                notes = outcome.notes,
                registeredRuleIds = registeredRuleIds
            )
        }
        val execution = RuleExecution()
        for (edit in plan.edits) {
            val rel = UnifiedPlan.relativizeSafe(projectDir, edit.candidate.location.file)
            execution.match(edit.rule.id, rel, edit.candidate.location.line).accept()
        }
        return execution.recordIn(
            PassResult(
                passName = name,
                changes = outcome.changes,
                errors = emptyList(),
                skipped = outcome.skipped,
                notes = outcome.notes,
                registeredRuleIds = registeredRuleIds
            )
        )
    }
}

/**
 * Read-only shadow-equivalence report comparing an authoritative legacy [Pass]
 * against an isolated [UnifiedRulePassAdapter] without modifying the authoritative run.
 */
data class ShadowEquivalenceReport(
    val equivalent: Boolean,
    val authoritativeResult: PassResult,
    val shadowResult: PassResult,
    val diffs: List<String>
)

object UnifiedRuleShadowComparator {
    data class ChangeSite(val file: String, val line: Int, val before: String, val after: String)

    /**
     * Runs [authoritativePass] on [authoritativeDir] and [shadowPass] on an independent
     * pre-seeded [shadowDir] copy, verifying byte-for-byte file equivalence, blocking-outcome
     * equivalence, and change-site equivalence.
     */
    fun compareApply(
        authoritativePass: Pass,
        shadowPass: UnifiedRulePassAdapter,
        authoritativeDir: Path,
        shadowDir: Path
    ): ShadowEquivalenceReport {
        val authResult = authoritativePass.apply(authoritativeDir)
        val shadowResult = shadowPass.apply(shadowDir)
        val diffs = mutableListOf<String>()

        val authBlocked = authResult.errorCount > 0
        val shadowBlocked = shadowResult.errorCount > 0
        if (authBlocked != shadowBlocked) {
            diffs += "Blocking outcome mismatch: authoritative errorCount=${authResult.errorCount}, shadow errorCount=${shadowResult.errorCount}"
        }

        val authSites = authResult.changes.map {
            ChangeSite(
                UnifiedPlan.relativizeSafe(authoritativeDir, it.file).toString().replace('\\', '/'),
                it.line, it.before, it.after
            )
        }.sortedWith(compareBy({ it.file }, { it.line }, { it.before }, { it.after }))
        val shadowSites = shadowResult.changes.map {
            ChangeSite(
                UnifiedPlan.relativizeSafe(shadowDir, it.file).toString().replace('\\', '/'),
                it.line, it.before, it.after
            )
        }.sortedWith(compareBy({ it.file }, { it.line }, { it.before }, { it.after }))
        if (authSites != shadowSites) {
            diffs += "Change-site mismatch: authoritative=$authSites vs shadow=$shadowSites"
        }

        val authFiles = snapshotFiles(authoritativeDir)
        val shadowFiles = snapshotFiles(shadowDir)
        val allPaths = (authFiles.keys + shadowFiles.keys).sorted()
        for (rel in allPaths) {
            val a = authFiles[rel]
            val b = shadowFiles[rel]
            when {
                a == null -> diffs += "Shadow created unexpected file: $rel"
                b == null -> diffs += "Shadow missing expected file: $rel"
                !a.contentEquals(b) -> diffs += "File content drift at $rel"
            }
        }

        return ShadowEquivalenceReport(
            equivalent = diffs.isEmpty(),
            authoritativeResult = authResult,
            shadowResult = shadowResult,
            diffs = diffs
        )
    }

    private fun snapshotFiles(root: Path): Map<String, ByteArray> {
        val result = linkedMapOf<String, ByteArray>()
        Files.walk(root).use { stream ->
            stream.filter { Files.isRegularFile(it) }.sorted().forEach { file ->
                val rel = root.relativize(file).toString().replace('\\', '/')
                result[rel] = Files.readAllBytes(file)
            }
        }
        return result
    }
}
