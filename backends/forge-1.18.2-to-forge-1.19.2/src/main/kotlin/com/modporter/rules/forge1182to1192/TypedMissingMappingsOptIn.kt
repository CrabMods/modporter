package com.modporter.rules.forge1182to1192

import java.nio.file.Path

/** A narrow, explicit coordinator for the same source transaction as the legacy aliases. */
internal class TypedMissingMappingsOptIn(private val evidence: String) {
    data class FileDraft(val originalSha: String, val plan: NativeMissingMappings.AttestedDraft)
    data class Plan(val oldClasspath: List<Path>, val targetClasspath: List<Path>, val files: Map<String, FileDraft>)
    private fun admit(): Pair<List<Path>, List<Path>> {
        val fields = evidence.split('\t')
        require(fields.size == 4 && fields[0].matches(Regex("[a-f0-9]{64}")) &&
            fields[2].matches(Regex("[a-f0-9]{64}"))) { "Invalid explicit typed missing-mappings manifests" }
        return TypedMissingMappingsClasspath.admit(Path.of(fields[1]), fields[0], TypedMissingMappingsClasspath.Side.OLD) to
            TypedMissingMappingsClasspath.admit(Path.of(fields[3]), fields[2], TypedMissingMappingsClasspath.Side.TARGET)
    }

    fun inspect(root: Path, graph: String): Plan {
        val (oldCp, targetCp) = admit()
        val drafts = HistoricJavaAttribution.compile(root, oldCp, graph, true,
            "Historical missing-mappings attribution did not compile") { units ->
            val pass = NativeMissingMappings()
            val byPath = units.associateBy { it.relativePath() }
            TypedMissingMappingsHistoricalBinding.inspect(units).groupBy { it.path() }.mapValues { (path, sites) ->
                val unit = byPath.getValue(path)
                FileDraft(unit.sourceSha(), pass.planAttested(unit.source(), root.resolve(path), sites))
            }
        }
        require(admit() == (oldCp to targetCp) && HistoricJavaAttribution.freezeAnchored(root) == graph) {
            "Original missing-mappings inputs changed during attribution"
        }
        return Plan(oldCp, targetCp, drafts)
    }

    fun verify(root: Path, graph: String, plan: Plan,
               postimages: Map<String, HistoricJavaAttribution.Postimage>,
               sites: List<TypedMissingMappingsTargetBinding.Site>) {
        require(plan.files.keys.all { it in postimages } && plan.files.values.sumOf { it.plan.iterableKeys.size } == sites.size)
        require(admit() == (plan.oldClasspath to plan.targetClasspath)) { "Changed missing-mappings classpaths" }
        HistoricJavaAttribution.compilePostimage(root, plan.targetClasspath, graph, postimages,
            "Target Java postimage did not compile for native missing mappings") { units ->
            TypedMissingMappingsTargetBinding.verify(units, sites)
        }
        require(admit() == (plan.oldClasspath to plan.targetClasspath) && HistoricJavaAttribution.freezeAnchored(root) == graph) {
            "Missing-mappings inputs changed after target attribution"
        }
    }
}
