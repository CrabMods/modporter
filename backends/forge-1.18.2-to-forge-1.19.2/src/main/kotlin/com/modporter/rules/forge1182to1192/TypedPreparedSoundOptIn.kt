package com.modporter.rules.forge1182to1192

import java.nio.file.Path

/** Explicit native-SDK profile for same-owner prepared sound registration, never a default rewrite. */
internal class TypedPreparedSoundOptIn(private val evidence: String) {
    data class Plan(
        val oldClasspath: List<Path>, val targetClasspath: List<Path>,
        val files: List<TypedPreparedSoundRegistration.Plan>
    )
    private fun admit(): Pair<List<Path>, List<Path>> {
        val f = evidence.split('\t')
        require(f.size == 4 && f[0].matches(Regex("[a-f0-9]{64}")) &&
            f[2].matches(Regex("[a-f0-9]{64}"))) { "Invalid explicit prepared sound registration evidence" }
        val scope = TypedMissingMappingsClasspath.Scope.PREPARED_SOUND_REGISTRATION
        return TypedMissingMappingsClasspath.admit(Path.of(f[1]), f[0], TypedMissingMappingsClasspath.Side.OLD, scope) to
            TypedMissingMappingsClasspath.admit(Path.of(f[3]), f[2], TypedMissingMappingsClasspath.Side.TARGET, scope)
    }

    fun inspect(root: Path, graph: String): Plan {
        val (oldCp, targetCp) = admit()
        val drafts = HistoricJavaAttribution.compile(root, oldCp, graph, true,
            "Historical prepared sound registration did not compile", TypedPreparedSoundRegistration::inspect)
        require(admit() == (oldCp to targetCp) && HistoricJavaAttribution.freezeAnchored(root) == graph) {
            "Original prepared sound inputs changed during attribution"
        }
        return Plan(oldCp, targetCp, drafts)
    }

    fun verify(root: Path, graph: String, plan: Plan, postimages: Map<String, HistoricJavaAttribution.Postimage>) {
        require(plan.files.all { it.file() in postimages })
        require(admit() == (plan.oldClasspath to plan.targetClasspath)) { "Changed prepared sound classpaths" }
        HistoricJavaAttribution.compilePostimage(root, plan.targetClasspath, graph, postimages,
            "Target Java postimage did not compile for prepared sound registration") { units ->
            TypedPreparedSoundTargetBinding.verify(units, plan.files)
        }
        require(admit() == (plan.oldClasspath to plan.targetClasspath) && HistoricJavaAttribution.freezeAnchored(root) == graph) {
            "Prepared sound inputs changed after target attribution"
        }
    }
}
