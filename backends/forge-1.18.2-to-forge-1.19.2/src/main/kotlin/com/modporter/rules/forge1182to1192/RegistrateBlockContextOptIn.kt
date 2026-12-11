package com.modporter.rules.forge1182to1192

import java.nio.file.Path

/** Preflight bridge for an explicit exact Registrate blockstate registry-path profile. */
internal class RegistrateBlockContextOptIn(private val evidence: String) {
    data class Plan(val original: List<Path>, val target: List<Path>,
                    val findings: List<TypedRegistrateBlockContextReview.Finding>)

    private fun admit(): Pair<List<Path>, List<Path>> {
        val fields = evidence.split('\t')
        require(fields.size == 4 && fields[0].matches(Regex("[a-f0-9]{64}")) &&
            fields[2].matches(Regex("[a-f0-9]{64}"))) { "Invalid explicit Registrate block context evidence" }
        return RegistrateBlockContextRoleClasspath.admit(Path.of(fields[1]), fields[0], true) to
            RegistrateBlockContextRoleClasspath.admit(Path.of(fields[3]), fields[2], false)
    }

    fun inspect(root: Path, graph: String): Plan {
        val (old, target) = admit()
        val findings = HistoricJavaAttribution.compile(root, old, graph, true,
            "Original Registrate blockstate binding did not attribute with the admitted historical compiler roles"
        ) { TypedRegistrateBlockContextReview.inspect(it, false) }
        require(admit() == (old to target) && HistoricJavaAttribution.freezeAnchored(root) == graph) {
            "Registrate block context evidence changed during historical attribution"
        }
        return Plan(old, target, findings)
    }

    fun verify(root: Path, graph: String, plan: Plan, images: Map<String, HistoricJavaAttribution.Postimage>) {
        require(plan.findings.isNotEmpty() && plan.findings.all { it.stockBuilder() && it.edit() != null })
        require(admit() == (plan.original to plan.target)) { "Registrate block context roles changed before reattribution" }
        val names = plan.findings.map { it.file() }.toSet()
        val bound = HistoricJavaAttribution.compilePostimage(root, plan.target, graph, images,
            "Target Registrate blockstate registry path did not attribute with the admitted native compiler roles"
        ) { TypedRegistrateBlockContextReview.inspect(it, true) }
        val relevant = bound.filter { it.file() in names }
        fun fingerprint(x: List<TypedRegistrateBlockContextReview.Finding>) =
            x.groupingBy { Pair(it.file(), it.line()) }.eachCount()
        require(relevant.all { it.stockBuilder() && it.edit() == null } &&
            fingerprint(relevant) == fingerprint(plan.findings)) {
            "Target did not preserve the stock blockstate cohort and committed native block registry path"
        }
        require(admit() == (plan.original to plan.target) && HistoricJavaAttribution.freezeAnchored(root) == graph) {
            "Registrate block context evidence changed during target attribution"
        }
    }
}
