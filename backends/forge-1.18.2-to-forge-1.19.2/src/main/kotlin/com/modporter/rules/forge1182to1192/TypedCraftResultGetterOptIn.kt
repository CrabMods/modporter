package com.modporter.rules.forge1182to1192

import java.nio.file.Path

internal class TypedCraftResultGetterOptIn(private val evidence: String, private val scope: Scope = Scope.CRAFT) {
    enum class Scope(val label: String) { CRAFT("crafted-result"), DAMAGE("damage-stage"), ANVIL("anvil-repair") }
    private val label get() = scope.label
    private fun reads(units: List<HistoricJavaAttribution.Unit>, target: Boolean) = when (scope) {
        Scope.CRAFT -> TypedCraftResultGetterReview.inspect(units, target)
        Scope.DAMAGE -> TypedCraftResultGetterReview.inspectDamage(units, target)
        Scope.ANVIL -> TypedCraftResultGetterReview.inspectAnvil(units, target)
    }
    data class Plan(val original: List<Path>, val target: List<Path>, val observations: List<TypedCraftResultGetterReview.Observation>)

    private fun admit(): Pair<List<Path>, List<Path>> {
        val f = evidence.split('\t')
        require(f.size == 4 && f[0].matches(Regex("[a-f0-9]{64}")) && f[2].matches(Regex("[a-f0-9]{64}"))) {
            "Invalid explicit $label compiler evidence"
        }
        fun side(path: String, sha: String, historical: Boolean) =
            when (scope) {
                Scope.CRAFT -> HistoricRegistryAndTickClasspath.admitCraftResult(Path.of(path), sha, historical)
                Scope.DAMAGE -> HistoricRegistryAndTickClasspath.admitDamageActor(Path.of(path), sha, historical)
                Scope.ANVIL -> HistoricRegistryAndTickClasspath.admitAnvilRepair(Path.of(path), sha, historical)
            }
        return side(f[1], f[0], true) to side(f[3], f[2], false)
    }

    fun inspect(root: Path, graph: String): Plan {
        val (old, target) = admit()
        val findings = HistoricJavaAttribution.compile(root, old, graph, true,
            "Original $label graph did not attribute with the verified historical compiler roles") {
            reads(it, false)
        }
        require(admit() == (old to target) && HistoricJavaAttribution.freezeAnchored(root) == graph) {
            "$label original graph or compiler operands changed during attribution"
        }
        return Plan(old, target, findings)
    }

    fun verify(root: Path, graph: String, plan: Plan, post: Map<String, HistoricJavaAttribution.Postimage>) {
        require(plan.observations.all { it.admitted() && it.getterCount() == it.edits().size && it.getterCount() > 0 })
        val sides = plan.original to plan.target
        require(admit() == sides) { "$label compiler operands changed before target attribution" }
        val findings = HistoricJavaAttribution.compilePostimage(root, plan.target, graph, post,
            "Target $label graph did not attribute with the verified compiler roles") {
            reads(it, true)
        }
        fun identity(observations: List<TypedCraftResultGetterReview.Observation>) =
            observations.map { Triple(it.path(), it.subscriber(), it.getterKeys()) }
        require(findings.all { it.admitted() && it.edits().isEmpty() } &&
            identity(findings) == identity(plan.observations)) { "$label target callback or receiver identity changed" }
        require(admit() == sides && HistoricJavaAttribution.freezeAnchored(root) == graph) {
            "$label original graph or compiler operands changed after target attribution"
        }
    }
}
