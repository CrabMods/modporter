package com.modporter.rules.forge1182to1192

import java.nio.file.Files
import java.nio.file.Path

internal class TypedPrivateOreEntropyOptIn(private val evidence: String) {
    data class Plan(val original: List<Path>, val target: List<Path>, val review: TypedPrivateOreEntropyReview.Plan)

    private fun admit(): Pair<List<Path>, List<Path>> {
        val f = evidence.split('\t')
        require(f.size == 4 && f[0].matches(Regex("[a-f0-9]{64}")) && f[2].matches(Regex("[a-f0-9]{64}"))) {
            "Invalid explicit private ore predicate compiler evidence"
        }
        return HistoricRegistryAndTickClasspath.admitPrivateOreEntropy(Path.of(f[1]), f[0], true) to
            HistoricRegistryAndTickClasspath.admitPrivateOreEntropy(Path.of(f[3]), f[2], false)
    }

    private fun unchangedJavaGraph(root: Path, graph: String) {
        val extras = listOf(root.parent.parent.resolve("generated"), root.parent.resolve("kotlin"),
            root.parent.resolve("scala"), root.parent.resolve("groovy"))
        require(extras.all { Files.notExists(it, java.nio.file.LinkOption.NOFOLLOW_LINKS) }) {
            "A single conventional Java source graph is required for private ore predicates"
        }
        Files.walk(root).use { paths ->
            require(paths.noneMatch { p -> p.fileName?.toString()?.substringAfterLast('.', "") in
                setOf("kt", "scala", "groovy", "class") }) {
                "Non-Java or precompiled project sources prevent a closed private RNG contract"
            }
        }
        require(HistoricJavaAttribution.freezeAnchored(root) == graph) { "Private ore predicate source graph changed" }
    }

    fun inspect(root: Path, graph: String): Plan {
        unchangedJavaGraph(root, graph)
        val (old, target) = admit()
        val result = HistoricJavaAttribution.compile(root, old, graph, true,
            "Historical private ore predicate did not bind with verified compiler operands") { units ->
            TypedPrivateOreEntropyReview.inspect(units, false)
        }
        require(admit() == (old to target)) { "Private ore predicate compiler operands changed" }
        unchangedJavaGraph(root, graph)
        return Plan(old, target, result)
    }

    fun verify(root: Path, graph: String, plan: Plan, post: Map<String, HistoricJavaAttribution.Postimage>) {
        unchangedJavaGraph(root, graph)
        require(admit() == (plan.original to plan.target)) { "Private ore predicate compiler operands changed" }
        require(plan.review.refusals().isEmpty() && plan.review.identities().isNotEmpty() && plan.review.edits().isNotEmpty())
        val result = HistoricJavaAttribution.compilePostimage(root, plan.target, graph, post,
            "Target private ore predicate did not bind with verified compiler operands") { units ->
            TypedPrivateOreEntropyReview.inspect(units, true)
        }
        require(result.refusals().isEmpty() && result.edits().isEmpty() && result.identities() == plan.review.identities()) {
            "Target predicate no longer has the exact private borrow, draws and native continuation"
        }
        require(admit() == (plan.original to plan.target)) { "Private ore predicate compiler operands changed" }
        unchangedJavaGraph(root, graph)
    }
}
