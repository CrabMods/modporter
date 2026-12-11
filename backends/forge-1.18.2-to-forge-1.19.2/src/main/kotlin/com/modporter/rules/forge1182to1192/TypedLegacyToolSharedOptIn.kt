package com.modporter.rules.forge1182to1192

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Source admission is separate from assembly of the exact shared Forge runtime. */
internal class TypedLegacyToolSharedOptIn(private val evidence: String) {
    data class Candidate(val path: Path, val before: String, val after: String)
    data class Plan(val old: List<Path>, val target: List<Path>, val owners: Map<String, String>, val files: List<Candidate>)

    private fun verifiedClasspath(): Pair<List<Path>, List<Path>> {
        val f=evidence.split('\t')
        require(f.size==4 && f[0].matches(Regex("[0-9a-f]{64}")) && f[2].matches(Regex("[0-9a-f]{64}"))) {
            "Invalid shared LegacyTool runtime evidence"
        }
        return HistoricRegistryAndTickClasspath.admitSharedLegacyTool(Path.of(f[1]),f[0],true) to
            HistoricRegistryAndTickClasspath.admitSharedLegacyTool(Path.of(f[3]),f[2],false)
    }

    fun inspect(root: Path, graph: String): Plan {
        val (old,target)=verifiedClasspath()
        require(HistoricJavaAttribution.freezeAnchored(root)==graph) { "Original tool graph changed" }
        val previous=root.resolve("com/modporter/compat/forge1192/LegacyToolHooks.java")
        val new=root.resolve("com/modporter/compat/forge1192/toolaction/LegacyToolHooks.java")
        require(!Files.exists(previous,NOFOLLOW_LINKS) && !Files.exists(new,NOFOLLOW_LINKS)) {
            "An embedded tool helper already occupies the project; leave it untouched and use a clean source baseline"
        }
        val project=root.parent.parent.parent
        val selected=ForgeLegacyToolHook().candidates(project)
        val files=selected.map { p -> Candidate(root.relativize(p.file),p.before,p.text) }
        val paths=files.map { it.path.toString() }.toSet()
        require(paths.size==files.size)
        val owners=if (paths.isEmpty()) emptyMap() else HistoricJavaAttribution.compile(root,old,graph,true,
            "Historical source did not compile with verified LegacyTool inputs") { units ->
            LegacyToolSharedBinding.prove(units,paths,false)
        }
        require(verifiedClasspath()==(old to target) && HistoricJavaAttribution.freezeAnchored(root)==graph) {
            "Tool compatibility source or compiler operands changed"
        }
        return Plan(old,target,owners,files)
    }

    fun verify(root: Path, graph: String, plan: Plan, post: Map<String, HistoricJavaAttribution.Postimage>) {
        require(plan.files.isNotEmpty() && plan.files.all { it.path.toString() in post })
        require(verifiedClasspath()==(plan.old to plan.target)) { "Shared LegacyTool runtime operands changed" }
        val modern=HistoricJavaAttribution.compilePostimage(root,plan.target,graph,post,
            "Target tool source did not compile against the exact versioned shared runtime") { units ->
            LegacyToolSharedBinding.prove(units,plan.owners.keys,true)
        }
        require(modern==plan.owners && verifiedClasspath()==(plan.old to plan.target) &&
            HistoricJavaAttribution.freezeAnchored(root)==graph) {
            "Target legacy and context owner identity or source custody changed"
        }
    }
}
