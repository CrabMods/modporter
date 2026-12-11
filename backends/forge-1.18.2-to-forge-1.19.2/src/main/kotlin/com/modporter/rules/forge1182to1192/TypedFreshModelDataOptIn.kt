package com.modporter.rules.forge1182to1192

import java.nio.file.Files
import java.nio.file.Path

internal class TypedFreshModelDataOptIn(private val evidence: String) {
    data class Plan(val original: List<Path>, val target: List<Path>, val review: TypedFreshModelDataReview.Plan)

    private fun admit(): Pair<List<Path>, List<Path>> {
        val f = evidence.split('\t')
        require(f.size == 4 && f[0].matches(Regex("[a-f0-9]{64}")) && f[2].matches(Regex("[a-f0-9]{64}"))) {
            "Invalid explicit fresh owned model data compiler evidence"
        }
        return HistoricRegistryAndTickClasspath.admitFreshModelData(Path.of(f[1]), f[0], true) to
            HistoricRegistryAndTickClasspath.admitFreshModelData(Path.of(f[3]), f[2], false)
    }

    private fun unchangedJavaGraph(root: Path, graph: String) {
        Files.walk(root.parent.parent).use { paths ->
            require(paths.noneMatch { p -> p.fileName?.toString()?.substringAfterLast('.', "") in
                setOf("kt", "scala", "groovy", "class") }) {
                "Non-Java or precompiled project sources prevent a closed local model-data contract"
            }
        }
        require(HistoricJavaAttribution.freezeAnchored(root) == graph) { "Fresh owned model data source graph changed" }
    }

    fun inspect(root: Path, graph: String): Plan {
        unchangedJavaGraph(root, graph)
        val (old, target) = admit()
        val result = HistoricJavaAttribution.compile(root, old, graph, true,
            "Historical fresh owned model data did not bind with verified compiler operands") { units ->
            TypedFreshModelDataReview.inspect(units, false)
        }
        require(admit() == (old to target)) { "Fresh owned model data compiler operands changed" }
        unchangedJavaGraph(root, graph)
        return Plan(old, target, result)
    }

    fun verify(root: Path, graph: String, plan: Plan, post: Map<String, HistoricJavaAttribution.Postimage>) {
        unchangedJavaGraph(root, graph)
        require(admit() == (plan.original to plan.target)) { "Fresh owned model data compiler operands changed" }
        require(plan.review.holds().isEmpty() && plan.review.identities().isNotEmpty() && plan.review.edits().isNotEmpty())
        val result = HistoricJavaAttribution.compilePostimage(root, plan.target, graph, post,
            "Target fresh owned model data did not bind with verified compiler operands") { units ->
            TypedFreshModelDataReview.inspect(units, true)
        }
        require(result.holds().isEmpty() && result.edits().isEmpty() && result.identities() == plan.review.identities()) {
            "Target lost the exact local model-data builder/property/read graph"
        }
        require(admit() == (plan.original to plan.target)) { "Fresh owned model data compiler operands changed" }
        unchangedJavaGraph(root, graph)
    }
}
