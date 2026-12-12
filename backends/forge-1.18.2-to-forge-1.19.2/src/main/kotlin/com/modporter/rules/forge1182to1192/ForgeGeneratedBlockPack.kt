package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.OutcomeGatePass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/** The operator selects a two-sided resource closure, never a broad pack-format bump. */
internal class ForgeGeneratedBlockPack @JvmOverloads constructor(
    private val evidence: String,
    private val formats: ForgePackSurfaceReview.Formats,
    private val bootstrap: Boolean = false
) : OutcomeGatePass {
    companion object {
        const val bootstrapProperty = "modporter.forge1182.bootstrapMixinPackEvidence"
        fun mixedOptions() = System.getProperties().stringPropertyNames().any {
            it.startsWith("modporter.forge1182.") && it != bootstrapProperty
        }
    }

    private val pinnedReturn = bootstrap && evidence.startsWith("return-v1\t")
    private val rule = when {
        pinnedReturn -> "forge-mixin-return-typed-pack"
        bootstrap -> "forge-mixin-bootstrap-typed-pack"
        else -> "forge-generated-block-typed-pack"
    }
    override val name = if (bootstrap) "Forge mixin bootstrap pack metadata" else "Forge generated block pack metadata"
    override val order = Int.MAX_VALUE - 1
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(rule)

    // Check the pristine artifacts before even independent source writers can change the copy.
    // The final gate rechecks the same pins; no mutable project state crosses pipeline runs.
    val preflight = object : ProjectScopedPass {
        override val name = if (bootstrap) "Verify mixin bootstrap inputs" else "Verify generated block pack inputs"
        override val order = Int.MIN_VALUE + 1
        override val migratesBuildRoot = true
        override val registeredRuleIds = setOf(rule)
        override fun analyze(projectDir: Path) = review(projectDir, name, false, true)
        override fun apply(projectDir: Path) = analyze(projectDir)
        override fun finishProject(projectDir: Path) = Unit
    }

    override fun analyze(projectDir: Path) = review(projectDir, name, false, false)
    override fun apply(projectDir: Path) = review(projectDir, name, true, false)
    override fun analyze(projectDir: Path, precedingResults: List<PassResult>) =
        finish(projectDir, precedingResults, false)
    override fun apply(projectDir: Path, precedingResults: List<PassResult>) =
        finish(projectDir, precedingResults, true)

    private fun finish(root: Path, results: List<PassResult>, write: Boolean): PassResult {
        if (results.any { it.errorCount != 0 || it.skipped.isNotEmpty() || it.fallbacks.isNotEmpty() }) {
            return PassResult(name, emptyList(), notes = listOf(ReportNote(name,
                "A preceding rule did not establish a complete migration. Metadata not published.")))
        }
        return review(root, name, write, false)
    }

    private fun review(root: Path, stage: String, write: Boolean, checkOnly: Boolean): PassResult {
        val file = root.resolve(GeneratedPackArtifacts.PATH)
        return try {
            require(formats == ForgePackSurfaceReview.Formats(8, 9, 9, 10)) { "Unexpected pack type versions" }
            require(!bootstrap || !mixedOptions()) { "Overlapping mixin metadata profile" }
            val edit = GeneratedPackArtifacts.review(root, evidence, bootstrap)
            if (checkOnly || edit.before() == edit.after()) return PassResult(stage, emptyList())
            if (write) GeneratedPackArtifacts.publish(root, evidence, edit, bootstrap)
            val scope = when {
                pinnedReturn -> "a return injection with a checked target selector and reference map"
                bootstrap -> "a mixin bootstrap with no asset or data payload"
                else -> edit.blocks().toString() + " self-drop block resource graphs"
            }
            val change = Change(file, edit.line(),
                "Preserve the staged metadata and split client 9 from server 10 for " + scope,
                edit.before(), edit.after(), Confidence.HIGH, rule)
            PassResult(stage, listOf(change), acceptedMatches = listOf(rule))
        } catch (error: Exception) {
            val detail = if (error is IllegalArgumentException && error.message?.matches(Regex("[A-Za-z ,/-]{4,128}")) == true)
                error.message else null
            PassResult(stage, emptyList(), refusals = listOf(RuleRefusal(rule, file, 1,
                "No typed pack edit: " + (detail ?: "invalid or inaccessible resource evidence"))))
        }
    }
}
