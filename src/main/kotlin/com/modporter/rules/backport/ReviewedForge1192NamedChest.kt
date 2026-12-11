package com.modporter.rules.backport

import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.ReviewedRouteRuleScope
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Ordinary route-input transport, limited to a no-write native evidence staging plan. */
internal class ReviewedForge1192NamedChest private constructor(
    private val source: Path,
    private val tables: Map<String, String>,
    private val roots: Set<String>,
    private val plan: Forge1192NamedChestPlan.Plan,
) : ReviewedRouteRuleScope {
    override val name = "Reviewed static named chest loot intake"
    override val order = Int.MIN_VALUE
    override val registeredRuleIds = setOf(RULE_ID)

    override fun analyze(projectDir: Path): PassResult {
        require(physical(projectDir) == source) { "Named chest intake may only inspect its exact source" }
        val fresh = Forge1192NamedChestPlan.read(source, tables, roots)
        require(fresh == plan) { "Named chest source changed after the reviewed plan" }
        val exec = RuleExecution()
        for (entry in plan.ordered()) exec.match(RULE_ID, source.resolve(entry.relativePath()), 1).accept()
        return exec.recordIn(PassResult(name, emptyList(), notes = listOf(
            ReportNote("Reviewed Named Chest Analysis Only", plan.reviewedPlanSha()),
            ReportNote("Native evidence", "Not issued. This plan does not approve runtime, packaging or Port."),
        )))
    }

    override fun apply(projectDir: Path): PassResult =
        throw IllegalStateException("Reviewed named chest analysis does not admit Port")

    override fun finishProject(projectDir: Path) = Unit
    override fun verifyFinalOutput(projectDir: Path) =
        throw IllegalStateException("Reviewed named chest analysis does not admit native or build output")

    companion object {
        private const val HEADER = "profile\tPUBLISHER_1201_TO_FORGE_435_NAMED_CHEST_ANALYSIS_ONLY"
        private const val RULE_ID = "forge1192-reviewed-named-chest-intake"
        private val SHA = Regex("[a-f0-9]{64}")

        private fun physical(path: Path) = ReviewedForge1192DimensionKey.physical(path)
        private fun manifestFile(path: Path, project: Path): Path {
            val actual = physical(path)
            require(!actual.startsWith(physical(project)) && Files.isRegularFile(actual, NOFOLLOW_LINKS)
                && Files.size(actual) in 1..16_384) { "Expected an external bounded reviewed rule manifest" }
            return actual
        }

        fun selects(path: Path, project: Path): Boolean =
            Files.newBufferedReader(manifestFile(path, project), UTF_8).use { it.readLine() == HEADER }

        fun load(path: Path, project: Path, allowAnalysisOnly: Boolean): ReviewedForge1192NamedChest {
            require(allowAnalysisOnly) { "Reviewed named chest intake is analysis-only and cannot Port" }
            val source = physical(project)
            val lines = Files.readAllLines(manifestFile(path, project), UTF_8)
            require(lines.size in 3..130 && lines.firstOrNull() == HEADER) { "Malformed named chest manifest" }
            val tables = linkedMapOf<String, String>()
            val roots = linkedSetOf<String>()
            for (line in lines.drop(1)) {
                val cols = line.split('\t')
                when (cols.first()) {
                    "table" -> require(cols.size == 3 && SHA.matches(cols[1]) &&
                        tables.putIfAbsent(cols[2], cols[1]) == null) { "Invalid or duplicate named chest table" }
                    "root" -> require(cols.size == 2 && roots.add(cols[1])) { "Invalid or duplicate named chest root" }
                    else -> throw IllegalArgumentException("Unsupported analysis record in named chest input")
                }
            }
            return ReviewedForge1192NamedChest(source, tables.toMap(), roots.toSet(),
                Forge1192NamedChestPlan.read(source, tables, roots))
        }
    }
}
