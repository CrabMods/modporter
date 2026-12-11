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
    data class Request(val rule: String, val historicalFailure: String, val profile: TypedEntityJoinCallbackOptIn)
    data class Inspection(val plans: Map<String, Plan>, val originalCompilations: Int)

    // The admitted digest pins bind every classpath entry's SHA-256 and exact order. Merely
    // comparing paths would allow different authorized bytes at the same mutable location.
    private data class Authority(
        val original: List<Path>, val target: List<Path>,
        val originalManifestSha: String, val targetManifestSha: String,
    )

    private fun admit(): Authority {
        val fields = evidence.split('\t')
        require(fields.size == 4 && fields[0].matches(Regex("[a-f0-9]{64}")) &&
            fields[2].matches(Regex("[a-f0-9]{64}"))) { "Invalid explicit entity join callback evidence" }
        return Authority(
            EntityJoinOwnerClasspath.admit(Path.of(fields[1]), fields[0], true, scope),
            EntityJoinOwnerClasspath.admit(Path.of(fields[3]), fields[2], false, scope),
            fields[0], fields[2],
        )
    }

    private fun expectedCohort(plan: Plan, verified: List<TypedEntityJoinCallbackReview.Callback>) {
        val expected = plan.callbacks.map { it.path() to it.identity() }.sortedWith(compareBy({ it.first }, { it.second }))
        val actual = verified.map { it.path() to it.identity() }.sortedWith(compareBy({ it.first }, { it.second }))
        require(verified.all { it.closed() && it.shapeSpans().isEmpty() } && actual == expected) {
            "Target did not preserve the exact private Forge callback cohort and native bus edge"
        }
    }

    companion object {
        /**
         * Share only one fresh attribution of the exact rooted original graph in this call.
         * Admission, complete callback scans and final checks remain independent for each profile.
         * The compiler's live Trees/Elements never escape the callback or get cached.
         */
        fun inspectPeers(root: Path, graph: String, selected: List<Request>): Inspection {
            require(selected.map { it.rule }.toSet().size == selected.size) { "Duplicate native callback profile" }
            val authorized = selected.associateWith { request ->
                historical(request) { request.profile.admit() }
            }
            val result = linkedMapOf<String, Plan>()
            var compilations = 0
            for ((key, group) in authorized.keys.groupBy { authorized.getValue(it) }) {
                val plans = historical(group.first()) {
                    HistoricJavaAttribution.compile(root, key.original, graph, true,
                        "Historical private native event source did not compile with the verified original compile operands"
                    ) { units ->
                        group.associateWith { request -> historical(request) {
                            TypedEntityJoinCallbackReview.review(units, false, request.profile.scope)
                        } }
                    }
                }
                compilations++
                for (request in group) {
                    historical(request) {
                        require(request.profile.admit() == key && HistoricJavaAttribution.freezeAnchored(root) == graph) {
                            "Private native event source or compile operands changed during historical attribution"
                        }
                    }
                    result[request.rule] = Plan(key.original, key.target, plans.getValue(request))
                }
            }
            return Inspection(result.toMap(), compilations)
        }

        /** One fresh postimage attribution per identical authority within this transaction. */
        fun verifyPeers(root: Path, graph: String, selected: List<Request>, plans: Map<String, Plan>,
                        post: Map<String, HistoricJavaAttribution.Postimage>): Int {
            val applicable = selected.filter { plans.getValue(it.rule).callbacks.isNotEmpty() }
            val authorized = applicable.associateWith { request ->
                val plan = plans.getValue(request.rule)
                require(plan.callbacks.all { it.closed() } && plan.callbacks.flatMap { it.shapeSpans() }.isNotEmpty())
                request.profile.admit().also { authority ->
                    require(authority.original == plan.original && authority.target == plan.target) {
                        "Private native event compile operands changed before postimage attribution"
                    }
                }
            }
            var compilations = 0
            for ((key, group) in authorized.keys.groupBy { authorized.getValue(it) }) {
                HistoricJavaAttribution.compilePostimage(root, key.target, graph, post,
                    "Published target did not attribute the complete projected private Forge event source graph"
                ) { units ->
                    for (request in group) {
                        val verified = TypedEntityJoinCallbackReview.review(units, true, request.profile.scope)
                        request.profile.expectedCohort(plans.getValue(request.rule), verified)
                    }
                }
                compilations++
                for (request in group) {
                    require(request.profile.admit() == key && HistoricJavaAttribution.freezeAnchored(root) == graph) {
                        "Private native event source or compile operands changed after target attribution"
                    }
                }
            }
            return compilations
        }

        private inline fun <T> historical(request: Request, inspect: () -> T): T = try {
            inspect()
        } catch (already: HistoricalCallbackFailure) {
            throw already
        } catch (cause: Exception) {
            throw HistoricalCallbackFailure("${request.historicalFailure}: ${cause.message}", cause)
        }
    }

    private class HistoricalCallbackFailure(message: String, cause: Exception) : IllegalArgumentException(message, cause)
}
