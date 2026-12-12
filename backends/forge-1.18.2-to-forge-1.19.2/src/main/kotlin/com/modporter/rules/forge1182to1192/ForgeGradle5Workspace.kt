package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.OutcomeGatePass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/** Paired with the final gate so the original build stays visible to resource and source checks. */
internal class ForgeGradle5Workspace(
    private val evidence: String,
    private val layout: Boolean
) : OutcomeGatePass {
    private val rule = "forge-official-gradle-five-workspace"
    override val name = "ForgeGradle 5 official workspace"
    override val order = Int.MAX_VALUE
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(rule)

    val preflight = object : ProjectScopedPass {
        override val name = "Verify ForgeGradle 5 workspace"
        override val order = Int.MIN_VALUE
        override val migratesBuildRoot = true
        override val registeredRuleIds = setOf(rule)
        override fun analyze(projectDir: Path) = review(projectDir, name, false, true)
        override fun apply(projectDir: Path) = analyze(projectDir)
        override fun finishProject(projectDir: Path) = Unit
    }

    override fun analyze(projectDir: Path) = finish(projectDir, emptyList(), false)
    override fun apply(projectDir: Path) = finish(projectDir, emptyList(), true)
    override fun analyze(projectDir: Path, precedingResults: List<PassResult>) =
        finish(projectDir, precedingResults, false)
    override fun apply(projectDir: Path, precedingResults: List<PassResult>) =
        finish(projectDir, precedingResults, true)

    private fun finish(root: Path, previous: List<PassResult>, write: Boolean): PassResult {
        if (previous.any { it.errorCount != 0 || it.skipped.isNotEmpty() || it.fallbacks.isNotEmpty() }) {
            return PassResult(name, emptyList(), notes = listOf(ReportNote(name,
                "A preceding rule did not complete. The build has not been migrated.")))
        }
        val matches = previous.flatMap { it.ruleOutcomes() }
            .filter { it.ruleId == "forge-stock-jei-legacy-item-layout" }
        val edits = matches.sumOf { it.changes }
        if ((edits > 0) != layout || matches.any { it.accepted != it.changes || it.hiddenChanges != 0 }) {
            return PassResult(name, emptyList(), refusals = listOf(RuleRefusal(rule,
                root.resolve("build.gradle"), 1, "No build edit: mismatched layout source evidence")))
        }
        return review(root, name, write, false)
    }

    private fun review(root: Path, stage: String, write: Boolean, checkOnly: Boolean): PassResult {
        val file = root.resolve("build.gradle")
        return try {
            val plan = ForgeGradle5Files.review(root, evidence, layout)
            if (checkOnly) return PassResult(stage, emptyList())
            if (write) ForgeGradle5Files.publish(root, evidence, plan)
            val change = Change(file, plan.line(),
                "Migrate reviewed ForgeGradle roles to official 1.19.2 and Forge 43.5.0",
                plan.before(), plan.after(), Confidence.HIGH, rule)
            val instructions = if (layout) listOf(ReportNote(stage,
                "Use the pinned local layout repository for development. Package and audit the shared " +
                    "JEI runtime separately after reobfuscation; Port does not publish a release.")) else emptyList()
            PassResult(stage, listOf(change), notes = instructions, acceptedMatches = listOf(rule))
        } catch (failure: Exception) {
            val detail = failure.message?.takeIf { failure is IllegalArgumentException &&
                it.matches(Regex("[A-Za-z ,/-]{4,120}")) } ?: "invalid or inaccessible workspace evidence"
            PassResult(stage, emptyList(), refusals = listOf(RuleRefusal(rule, file, 1,
                "No ForgeGradle edit: " + detail)))
        }
    }
}
