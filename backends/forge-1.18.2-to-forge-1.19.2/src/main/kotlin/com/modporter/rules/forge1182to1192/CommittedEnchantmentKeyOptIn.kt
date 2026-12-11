package com.modporter.rules.forge1182to1192

import java.nio.file.Path

internal class CommittedEnchantmentKeyOptIn(private val evidence: String) {
    data class Plan(val old: List<Path>, val target: List<Path>,
                    val findings: List<TypedCommittedEnchantmentKeyReview.Site>, val existing: Map<String, Int>)

    fun inspect(root: Path, graph: String): Plan {
        val fields = evidence.split('\t')
        require(fields.size == 4 && fields[1].matches(Regex("[a-f0-9]{64}")) &&
            fields[3].matches(Regex("[a-f0-9]{64}"))) { "Invalid explicit Forge enchantment compiler evidence" }
        val old = EnchantmentKeyRoleClasspath.admit(Path.of(fields[0]), fields[1], true)
        val target = EnchantmentKeyRoleClasspath.admit(Path.of(fields[2]), fields[3], false)
        return HistoricJavaAttribution.compile(root, old, graph, true,
            "Genuine Forge 40.2.0 rejected the complete original Java graph") { units ->
            val proposed = TypedCommittedEnchantmentKeyReview.inspect(units, false)
            val existing = TypedCommittedEnchantmentKeyReview.inspect(units, true)
                .filter { it.qualified() }.groupingBy { it.file() }.eachCount()
            Plan(old, target, proposed, existing)
        }
    }

    fun verify(root: Path, graph: String, plan: Plan, postimages: Map<String, HistoricJavaAttribution.Postimage>) {
        val f = evidence.split('\t')
        require(plan.old == EnchantmentKeyRoleClasspath.admit(Path.of(f[0]), f[1], true) &&
            plan.target == EnchantmentKeyRoleClasspath.admit(Path.of(f[2]), f[3], false)) { "Changed ordered Forge enchantment compiler role" }
        val expected = plan.existing.toMutableMap()
        for (site in plan.findings) {
            require(site.qualified() && site.proposal() != null && site.file() in postimages)
            expected[site.file()] = (expected[site.file()] ?: 0) + 1
        }
        HistoricJavaAttribution.compilePostimage(root, plan.target, graph, postimages,
            "Genuine Forge 43.5.0 rejected the complete enchantment Java postimage") { units ->
            val actual = TypedCommittedEnchantmentKeyReview.inspect(units, true)
                .filter { it.qualified() }.groupingBy { it.file() }.eachCount()
            require(actual == expected) { "Changed current native enchantment key binding in the target graph" }
        }
    }
}
