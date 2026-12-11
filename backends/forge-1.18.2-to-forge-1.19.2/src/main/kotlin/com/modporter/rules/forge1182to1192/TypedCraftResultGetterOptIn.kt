package com.modporter.rules.forge1182to1192

import java.nio.file.Path

internal class TypedCraftResultGetterOptIn(private val evidence: String) {
    data class Plan(val original: List<Path>, val target: List<Path>, val observations: List<TypedCraftResultGetterReview.Observation>)

    private fun admit(): Pair<List<Path>, List<Path>> {
        val f = evidence.split('\t')
        require(f.size == 4 && f[0].matches(Regex("[a-f0-9]{64}")) && f[2].matches(Regex("[a-f0-9]{64}"))) {
            "Invalid explicit crafted-result compiler evidence"
        }
        return HistoricRegistryAndTickClasspath.admitCraftResult(Path.of(f[1]), f[0], true) to
            HistoricRegistryAndTickClasspath.admitCraftResult(Path.of(f[3]), f[2], false)
    }

    fun inspect(root: Path, graph: String): Plan {
        val (old, target) = admit()
        val findings = HistoricJavaAttribution.compile(root, old, graph, true,
            "Original crafted-result graph did not attribute with the verified historical compiler roles") {
            TypedCraftResultGetterReview.inspect(it, false)
        }
        require(admit() == (old to target) && HistoricJavaAttribution.freezeAnchored(root) == graph) {
            "Crafted-result original graph or compiler operands changed during attribution"
        }
        return Plan(old, target, findings)
    }

    fun verify(root: Path, graph: String, plan: Plan, post: Map<String, HistoricJavaAttribution.Postimage>) {
        require(plan.observations.all { it.admitted() && it.getterCount() == it.edits().size && it.getterCount() > 0 })
        val sides = plan.original to plan.target
        require(admit() == sides) { "Crafted-result compiler operands changed before target attribution" }
        val findings = HistoricJavaAttribution.compilePostimage(root, plan.target, graph, post,
            "Target crafted-result graph did not attribute with the verified compiler roles") {
            TypedCraftResultGetterReview.inspect(it, true)
        }
        fun identity(observations: List<TypedCraftResultGetterReview.Observation>) =
            observations.map { Triple(it.path(), it.line(), it.getterCount()) }
        require(findings.all { it.admitted() && it.edits().isEmpty() } &&
            identity(findings) == identity(plan.observations)) { "Crafted-result target callback or receiver identity changed" }
        require(admit() == sides && HistoricJavaAttribution.freezeAnchored(root) == graph) {
            "Crafted-result original graph or compiler operands changed after target attribution"
        }
    }
}
