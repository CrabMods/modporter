package com.modporter.rules.forge1182to1192

import java.nio.file.Path

/** Ordinary, explicit source admission for the phase-preserving shared client call. */
internal class TypedClientKeyBindingOptIn(private val evidence: String) {
    data class Plan(val oldClasspath: List<Path>, val targetClasspath: List<Path>, val files: List<TypedClientKeyBindingPhase.FilePlan>)
    private fun admit(): Pair<List<Path>, List<Path>> {
        val f = evidence.split('\t')
        require(f.size == 4 && f[0].matches(Regex("[a-f0-9]{64}")) && f[2].matches(Regex("[a-f0-9]{64}"))) {
            "Invalid explicit historical and target shared key binding evidence"
        }
        return TypedClientKeyClasspathAdmission.admit(Path.of(f[1]),f[0],true) to
            TypedClientKeyClasspathAdmission.admit(Path.of(f[3]),f[2],false)
    }

    fun inspect(root: Path, graph: String): Plan {
        val (old, target) = admit()
        val files = HistoricJavaAttribution.compile(root, old, graph, true,
            "Historical client key binding source did not compile against the admitted client owner graph",
            TypedClientKeyBindingPhase::inspect)
        require(admit() == (old to target) && HistoricJavaAttribution.freezeAnchored(root) == graph) {
            "Historical key binding inputs changed during attribution"
        }
        return Plan(old,target,files)
    }

    fun verify(root: Path, graph: String, plan: Plan, post: Map<String, HistoricJavaAttribution.Postimage>,
               sites: List<TypedClientKeyBindingTarget.Site>) {
        require(plan.files.all { it.path() in post } && plan.files.sumOf { it.originalInvocationStarts().size } == sites.size)
        require(admit() == (plan.oldClasspath to plan.targetClasspath)) { "Key binding classpaths changed before target attribution" }
        HistoricJavaAttribution.compilePostimage(root,plan.targetClasspath,graph,post,
            "Target key binding source did not compile with the verified shared compatibility operand") { u ->
            TypedClientKeyBindingTarget.verify(u,sites)
        }
        require(admit() == (plan.oldClasspath to plan.targetClasspath) && HistoricJavaAttribution.freezeAnchored(root) == graph) {
            "Key binding inputs changed after target attribution"
        }
    }
}
