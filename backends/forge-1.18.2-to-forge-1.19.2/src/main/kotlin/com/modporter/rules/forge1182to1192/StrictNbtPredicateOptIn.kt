package com.modporter.rules.forge1182to1192

import java.nio.file.Path

/** Explicit old/new native proof for immediate strict NBT predicates over native vanilla stacks. */
internal class StrictNbtPredicateOptIn(private val evidence: String) {
    data class Plan(val original: List<Path>, val target: List<Path>,
                    val findings: List<TypedStrictNbtPredicateReview.Finding>)

    private fun admit(): Pair<List<Path>, List<Path>> {
        val fields = evidence.split('\t')
        require(fields.size == 4 && fields[0].matches(Regex("[a-f0-9]{64}")) &&
            fields[2].matches(Regex("[a-f0-9]{64}"))) { "Invalid explicit strict NBT predicate evidence" }
        return StrictNbtPredicateRoleClasspath.admit(Path.of(fields[1]), fields[0], true) to
            StrictNbtPredicateRoleClasspath.admit(Path.of(fields[3]), fields[2], false)
    }

    fun inspect(root: Path, graph: String): Plan {
        val (old, target) = admit()
        val findings = HistoricJavaAttribution.compile(root, old, graph, true,
            "Original strict NBT predicate did not attribute with the admitted historical compiler roles"
        ) { TypedStrictNbtPredicateReview.inspect(it, false) }
        require(admit() == (old to target) && HistoricJavaAttribution.freezeAnchored(root) == graph) {
            "Strict NBT predicate evidence changed during historical attribution"
        }
        return Plan(old, target, findings)
    }

    fun verify(root: Path, graph: String, plan: Plan, images: Map<String, HistoricJavaAttribution.Postimage>) {
        require(plan.findings.isNotEmpty() && plan.findings.all { it.accepted() && it.edits().isNotEmpty() })
        require(admit() == (plan.original to plan.target)) { "Strict NBT predicate operands changed before reattribution" }
        val expected = plan.findings.associate { it.path() to it.sites() }
        val bound = HistoricJavaAttribution.compilePostimage(root, plan.target, graph, images,
            "Target strict NBT predicate did not attribute with the admitted native compiler roles"
        ) { TypedStrictNbtPredicateReview.inspect(it, true) }
        val narrowed = bound.filter { it.path() in expected }
        require(narrowed.all { it.accepted() && it.edits().isEmpty() } &&
            narrowed.associate { it.path() to it.sites() } == expected) {
            "Target strict NBT predicate changed the proved closed Boolean dispatch"
        }
        require(admit() == (plan.original to plan.target) && HistoricJavaAttribution.freezeAnchored(root) == graph) {
            "Strict NBT predicate evidence changed during target attribution"
        }
    }
}
