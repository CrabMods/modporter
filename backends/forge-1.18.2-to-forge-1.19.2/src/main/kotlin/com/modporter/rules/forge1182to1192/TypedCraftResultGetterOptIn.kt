package com.modporter.rules.forge1182to1192

import java.nio.file.Path

internal class TypedCraftResultGetterOptIn(private val evidence: String, private val scope: Scope = Scope.CRAFT) {
    enum class Scope(val label: String) { CRAFT("crafted-result"), DAMAGE("damage-stage"), ANVIL("anvil-repair"), FINAL_DAMAGE("final-damage"), PLAYER_TRANSITIONS("player-transitions"), PLAYER_INTERACTIONS("player-interactions") }
    private val label get() = scope.label
    private fun reads(units: List<HistoricJavaAttribution.Unit>, target: Boolean) = when (scope) {
        Scope.CRAFT -> TypedCraftResultGetterReview.inspect(units, target)
        Scope.DAMAGE -> TypedCraftResultGetterReview.inspectDamage(units, target)
        Scope.ANVIL -> TypedCraftResultGetterReview.inspectAnvil(units, target)
        Scope.FINAL_DAMAGE -> TypedCraftResultGetterReview.inspectFinalDamage(units, target)
        Scope.PLAYER_TRANSITIONS -> TypedCraftResultGetterReview.inspectPlayerTransitions(units, target)
        Scope.PLAYER_INTERACTIONS -> TypedCraftResultGetterReview.inspectPlayerInteractions(units, target)
    }
    data class Authority(
        val oldManifest: Path, val targetManifest: Path,
        val oldManifestSha: String, val targetManifestSha: String,
        val original: List<Path>, val target: List<Path>,
    )
    data class Plan(val authority: Authority, val observations: List<TypedCraftResultGetterReview.Observation>)
    data class Request(val rule: String, val profile: TypedCraftResultGetterOptIn)
    data class Inspection(val plans: Map<String, Plan>, val originalCompilations: Int)

    private fun admit(root: Path): Authority {
        if (scope == Scope.PLAYER_TRANSITIONS || scope == Scope.PLAYER_INTERACTIONS) {
            val src = root.parent.parent
            val extra = listOf(src.resolve("generated"), root.parent.resolve("kotlin"),
                root.parent.resolve("groovy"), root.parent.resolve("scala"))
            require(extra.all { java.nio.file.Files.notExists(it, java.nio.file.LinkOption.NOFOLLOW_LINKS) }) {
                "Scoped player callbacks require a single conventional Java graph, without generated or foreign source roots"
            }
        }
        val f = evidence.split('\t')
        require(f.size == 4 && f[0].matches(Regex("[a-f0-9]{64}")) && f[2].matches(Regex("[a-f0-9]{64}"))) {
            "Invalid explicit $label compiler evidence"
        }
        fun side(path: Path, sha: String, historical: Boolean) =
            when (scope) {
                Scope.CRAFT -> HistoricRegistryAndTickClasspath.admitCraftResult(path, sha, historical)
                Scope.DAMAGE -> HistoricRegistryAndTickClasspath.admitDamageActor(path, sha, historical)
                Scope.ANVIL -> HistoricRegistryAndTickClasspath.admitAnvilRepair(path, sha, historical)
                Scope.FINAL_DAMAGE -> HistoricRegistryAndTickClasspath.admitFinalDamageActor(path, sha, historical)
                Scope.PLAYER_TRANSITIONS -> HistoricRegistryAndTickClasspath.admitPlayerTransitions(path, sha, historical)
                Scope.PLAYER_INTERACTIONS -> HistoricRegistryAndTickClasspath.admitPlayerInteractions(path, sha, historical)
            }
        val old = Path.of(f[1])
        val target = Path.of(f[3])
        return Authority(old, target, f[0], f[2], side(old, f[0], true), side(target, f[2], false))
    }

    private fun verifyCohort(plan: Plan, findings: List<TypedCraftResultGetterReview.Observation>) {
        fun identity(observations: List<TypedCraftResultGetterReview.Observation>) =
            observations.map { Triple(it.path(), it.subscriber(), it.getterKeys()) }
        require(findings.all { it.admitted() && it.edits().isEmpty() } &&
            identity(findings) == identity(plan.observations)) {
            "$label target callback or ordered native receiver role identity changed"
        }
    }

    companion object {
        /**
         * Group only after each explicit scope passes its own admission. Never share across
         * graph snapshots or transactions, or across merely equivalent alternate manifest
         * paths. No javac context or file metadata survives this function as authority.
         */
        fun inspectPeers(root: Path, graph: String, selected: List<Request>): Inspection {
            require(selected.map { it.rule }.toSet().size == selected.size) { "Duplicate native event actor profiles" }
            val admitted = selected.associateWith { request ->
                checkScope(request) { request.profile.admit(root) }
            }
            val result = linkedMapOf<String, Plan>()
            var runs = 0
            for ((key, group) in admitted.keys.groupBy { admitted.getValue(it) }) {
                val findings = checkScope(group.first()) {
                    HistoricJavaAttribution.compile(root, key.original, graph, true,
                        "Original ${group.first().profile.label} graph did not attribute with the verified historical compiler roles"
                    ) { units -> group.associateWith { request -> checkScope(request) {
                        request.profile.reads(units, false)
                    } } }
                }
                runs++
                for (request in group) {
                    checkScope(request) {
                        require(request.profile.admit(root) == key && HistoricJavaAttribution.freezeAnchored(root) == graph) {
                            "Original graph or compiler operands changed during scoped actor attribution"
                        }
                    }
                    result[request.rule] = Plan(key, findings.getValue(request))
                }
            }
            return Inspection(result.toMap(), runs)
        }

        fun verifyPeers(root: Path, graph: String, selected: List<Request>, plans: Map<String, Plan>,
                        post: Map<String, HistoricJavaAttribution.Postimage>): Int {
            val applicable = selected.filter { plans.getValue(it.rule).observations.isNotEmpty() }
            val admitted = applicable.associateWith { request ->
                val plan = plans.getValue(request.rule)
                require(plan.observations.all { it.admitted() && it.getterCount() == it.edits().size && it.getterCount() > 0 })
                request.profile.admit(root).also { key ->
                    require(key == plan.authority) { "${request.profile.label} compiler operands changed before target attribution" }
                }
            }
            var runs = 0
            for ((key, group) in admitted.keys.groupBy { admitted.getValue(it) }) {
                HistoricJavaAttribution.compilePostimage(root, key.target, graph, post,
                    "Target ${group.first().profile.label} graph did not attribute with the verified compiler roles"
                ) { units ->
                    for (request in group)
                        request.profile.verifyCohort(plans.getValue(request.rule), request.profile.reads(units, true))
                }
                runs++
                for (request in group) require(request.profile.admit(root) == key && HistoricJavaAttribution.freezeAnchored(root) == graph) {
                    "${request.profile.label} original graph or compiler operands changed after target attribution"
                }
            }
            return runs
        }

        private inline fun <T> checkScope(request: Request, read: () -> T): T = try {
            read()
        } catch (known: ActorScopeException) {
            throw known
        } catch (cause: Exception) {
            throw ActorScopeException("${request.profile.label}: ${cause.message}", cause)
        }
    }

    private class ActorScopeException(message: String, cause: Exception) : IllegalArgumentException(message, cause)
}
