package com.modporter.rules.forge1182to1192

import java.nio.file.Path

/** Explicit attribution of the stable nominal LivingDeathEvent callback and covariant getter. */
internal class TypedLivingDeathGetterOptIn(
    private val evidence: String,
    private val scope: TypedLivingDeathGetterReview.Scope,
) {
    constructor(evidence: String) : this(evidence, TypedLivingDeathGetterReview.Scope.DEATH)
    data class Plan(val original: List<Path>, val target: List<Path>,
                    val reads: List<TypedLivingDeathGetterReview.Observation>)

    private fun admit(): Pair<List<Path>, List<Path>> {
        val fields = evidence.split('\t')
        require(fields.size == 4 && fields[0].matches(Regex("[a-f0-9]{64}")) &&
            fields[2].matches(Regex("[a-f0-9]{64}"))) { "Invalid explicit ${scope.cli} getter evidence" }
        return LivingDeathOwnerClasspath.admit(Path.of(fields[1]), fields[0], true, scope) to
            LivingDeathOwnerClasspath.admit(Path.of(fields[3]), fields[2], false, scope)
    }

    fun inspect(root: Path, graph: String): Plan {
        val (old, target) = admit()
        val reads = HistoricJavaAttribution.compile(root, old, graph, true,
            "Original ${scope.cli} callback did not attribute with the admitted historical compiler roles"
        ) { u -> TypedLivingDeathGetterReview.inspect(u, false, scope) }
        require(admit() == (old to target) && HistoricJavaAttribution.freezeAnchored(root) == graph) {
            "Living-death getter evidence changed during historical attribution"
        }
        return Plan(old, target, reads)
    }

    fun verify(root: Path, graph: String, plan: Plan, post: Map<String, HistoricJavaAttribution.Postimage>) {
        require(plan.reads.isNotEmpty() && plan.reads.all {
            it.admitted() && it.getterCount() > 0 && it.getterCount() == it.edits().size
        })
        require(admit() == (plan.original to plan.target)) {
            "Living-death compile operands changed before reattribution"
        }
        val now = HistoricJavaAttribution.compilePostimage(root, plan.target, graph, post,
            "Target did not attribute the complete projected ${scope.cli} source graph"
        ) { u -> TypedLivingDeathGetterReview.inspect(u, true, scope) }
        fun fingerprint(reads: List<TypedLivingDeathGetterReview.Observation>) =
            reads.map { Triple(it.path(), it.method(), it.getterCount()) }
                .sortedWith(compareBy({ it.first }, { it.second }, { it.third }))
        require(now.all { it.admitted() && it.edits().isEmpty() } &&
            fingerprint(now) == fingerprint(plan.reads)) { "Native living entity getter binding or exact callback cohort changed" }
        require(admit() == (plan.original to plan.target) && HistoricJavaAttribution.freezeAnchored(root) == graph) {
            "Living-death original graph or compile roles changed after reattribution"
        }
    }
}
