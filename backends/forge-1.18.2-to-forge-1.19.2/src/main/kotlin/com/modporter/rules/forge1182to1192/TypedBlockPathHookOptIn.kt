package com.modporter.rules.forge1182to1192

import java.nio.file.Files
import java.nio.file.Path

internal class TypedBlockPathHookOptIn(private val evidence: String) {
    data class Plan(val original: List<Path>, val target: List<Path>, val review: TypedBlockPathHookReview.Plan)

    private fun admit(): Pair<List<Path>, List<Path>> {
        val f = evidence.split('\t')
        require(f.size == 4 && f[0].matches(Regex("[a-f0-9]{64}")) && f[2].matches(Regex("[a-f0-9]{64}"))) {
            "Invalid explicit final block path compatibility bridge compiler evidence"
        }
        return HistoricRegistryAndTickClasspath.admitBlockPathBridge(Path.of(f[1]), f[0], true) to
            HistoricRegistryAndTickClasspath.admitBlockPathBridge(Path.of(f[3]), f[2], false)
    }

    private fun unchangedJavaGraph(root: Path, graph: String) {
        Files.walk(root).use { paths ->
            require(paths.noneMatch { p -> p.fileName?.toString()?.substringAfterLast('.', "") in
                setOf("kt", "scala", "groovy", "class") }) {
                "Non-Java or precompiled project sources prevent a closed block path compatibility contract"
            }
        }
        require(HistoricJavaAttribution.freezeAnchored(root) == graph) { "Final block path compatibility bridge source graph changed" }
    }

    fun inspect(root: Path, graph: String): Plan {
        unchangedJavaGraph(root, graph)
        val (old, target) = admit()
        val result = HistoricJavaAttribution.compile(root, old, graph, true,
            "Historical final block path compatibility bridge did not bind with verified compiler operands") { units ->
            TypedBlockPathHookReview.inspect(units, false)
        }
        require(admit() == (old to target)) { "Final block path compatibility bridge compiler operands changed" }
        unchangedJavaGraph(root, graph)
        return Plan(old, target, result)
    }

    fun verify(root: Path, graph: String, plan: Plan, post: Map<String, HistoricJavaAttribution.Postimage>) {
        unchangedJavaGraph(root, graph)
        require(admit() == (plan.original to plan.target)) { "Final block path compatibility bridge compiler operands changed" }
        require(plan.review.refusals().isEmpty() && plan.review.identities().isNotEmpty() && plan.review.edits().isNotEmpty())
        val result = HistoricJavaAttribution.compilePostimage(root, plan.target, graph, post,
            "Target final block path compatibility bridge did not bind with verified compiler operands") { units ->
            TypedBlockPathHookReview.inspect(units, true)
        }
        require(result.refusals().isEmpty() && result.edits().isEmpty() && result.identities() == plan.review.identities()) {
            "Target bridge no longer binds the exact original method and native override"
        }
        require(admit() == (plan.original to plan.target)) { "Final block path compatibility bridge compiler operands changed" }
        unchangedJavaGraph(root, graph)
    }
}
