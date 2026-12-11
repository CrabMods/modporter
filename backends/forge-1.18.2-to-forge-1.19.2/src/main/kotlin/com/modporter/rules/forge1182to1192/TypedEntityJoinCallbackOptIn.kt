package com.modporter.rules.forge1182to1192

import java.nio.file.Path

/** Original and prospective Java graphs for explicit private Forge global-bus listener shapes. */
internal class TypedEntityJoinCallbackOptIn(
    private val evidence: String,
    private val scope: TypedEntityJoinCallbackReview.Scope,
) {
    constructor(evidence: String) : this(evidence, TypedEntityJoinCallbackReview.Scope.ENTITY_JOIN)
    data class Plan(val original: List<Path>, val target: List<Path>,
                    val callbacks: List<TypedEntityJoinCallbackReview.Callback>)
    private fun admit(): Pair<List<Path>, List<Path>> {
        val fields = evidence.split('\t')
        require(fields.size == 4 && fields[0].matches(Regex("[a-f0-9]{64}")) &&
            fields[2].matches(Regex("[a-f0-9]{64}"))) { "Invalid explicit entity join callback evidence" }
        return EntityJoinOwnerClasspath.admit(Path.of(fields[1]), fields[0], true, scope) to
            EntityJoinOwnerClasspath.admit(Path.of(fields[3]), fields[2], false, scope)
    }

    fun inspect(root: Path, graph: String): Plan {
        val (old, target) = admit()
        val callbacks = HistoricJavaAttribution.compile(root, old, graph, true,
            "Historical private native event source did not compile with the verified original compile operands"
        ) { units -> TypedEntityJoinCallbackReview.review(units, false, scope) }
        require(admit() == (old to target) && HistoricJavaAttribution.freezeAnchored(root) == graph) {
            "Private native event source or compile operands changed during historical attribution"
        }
        return Plan(old, target, callbacks)
    }

    fun verify(root: Path, graph: String, plan: Plan, post: Map<String, HistoricJavaAttribution.Postimage>) {
        val old = plan.callbacks
        require(old.isNotEmpty() && old.all { it.closed() } && old.flatMap { it.shapeSpans() }.isNotEmpty())
        require(admit() == (plan.original to plan.target)) { "Private native event compile operands changed before postimage attribution" }
        val verified = HistoricJavaAttribution.compilePostimage(root, plan.target, graph, post,
            "Published target did not attribute the complete projected private Forge event source graph") { units ->
            TypedEntityJoinCallbackReview.review(units, true, scope)
        }
        val expected = old.map { it.path() to it.identity() }.sortedWith(compareBy({ it.first }, { it.second }))
        val actual = verified.map { it.path() to it.identity() }.sortedWith(compareBy({ it.first }, { it.second }))
        require(verified.all { it.closed() && it.shapeSpans().isEmpty() } && actual == expected) {
            "Target did not preserve the exact private Forge callback cohort and native bus edge"
        }
        require(admit() == (plan.original to plan.target) && HistoricJavaAttribution.freezeAnchored(root) == graph) {
            "Private native event source or compile operands changed after target attribution"
        }
    }
}
