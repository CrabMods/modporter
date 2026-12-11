package com.modporter.rules.forge1182to1192

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Durabilitys need exact typed source ownership and one versioned runtime, never an emitted helper. */
internal class TypedSharedDurabilityOptIn(private val evidence: String) {
    data class Plan(val old: List<Path>, val modern: List<Path>, val sites: List<SharedDurabilityBinding.Site>)

    private fun classpaths(): Pair<List<Path>,List<Path>> {
        val row = evidence.split('\t')
        require(row.size == 4 && row[0].matches(Regex("[0-9a-f]{64}")) && row[2].matches(Regex("[0-9a-f]{64}"))) {
            "Invalid shared durability evidence"
        }
        return SharedPredicateClasspath.admitDurability(Path.of(row[1]), row[0], true) to
            SharedPredicateClasspath.admitDurability(Path.of(row[3]), row[2], false)
    }

    fun inspect(root: Path, graph: String): Plan {
        val (old, target) = classpaths()
        val embedded = listOf(
            "com/modporter/compat/forge1192/LegacyItemDamage.java",
            "com/modporter/compat/forge1192/durability/LegacyItemDamage.java")
        require(embedded.none { Files.exists(root.resolve(it), NOFOLLOW_LINKS) }) {
            "An embedded durability helper already exists; use an unchanged historical source project"
        }
        val sites = HistoricJavaAttribution.compile(root, old, graph, true,
            "Historical source did not compile under authorized durability classpath") { units ->
            SharedDurabilityBinding.prove(units, false)
        }
        require(classpaths() == (old to target) && HistoricJavaAttribution.freezeAnchored(root) == graph) {
            "Durability source or compiler operand changed"
        }
        return Plan(old, target, sites)
    }

    fun verify(root: Path, graph: String, plan: Plan, post: Map<String,HistoricJavaAttribution.Postimage>) {
        require(plan.sites.isNotEmpty() && plan.sites.all { it.path() in post })
        fun order(sites: List<SharedDurabilityBinding.Site>) = sites.groupBy { it.path() }
            .mapValues { (_, sites) -> sites.sortedBy { it.start() }.map { listOf(it.stack(),it.amount(),it.random(),it.player()) } }
        require(classpaths() == (plan.old to plan.modern))
        val target = HistoricJavaAttribution.compilePostimage(root, plan.modern, graph, post,
            "Target selector did not compile under the exact shared durability runtime") { units ->
            SharedDurabilityBinding.prove(units,true)
        }
        require(order(target) == order(plan.sites) && classpaths() == (plan.old to plan.modern) &&
            HistoricJavaAttribution.freezeAnchored(root) == graph) {
            "Durability argument order, author source or binary custody changed"
        }
    }
}
