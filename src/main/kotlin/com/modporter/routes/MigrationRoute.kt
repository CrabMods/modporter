package com.modporter.routes

import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.PlatformProfile
import kotlinx.serialization.Serializable

enum class RouteStatus { AVAILABLE, EXPERIMENTAL, PLANNED }

@Serializable
data class MigrationRoute(
    val id: String,
    val from: String,
    val to: String,
    val rulePacks: List<String>,
    val validationProfile: String,
    val status: RouteStatus,
    val aliases: List<String> = emptyList(),
    val note: String = ""
) {
    // Every direction and loader inherits the same admission requirements. No route flag can disable them.
    val requiredWorldGates: List<String> get() = listOf("modporter.dimension-visits.v1", "modporter.world-content.v1")
    val source get() = PlatformCoordinate.parse(from)
    val target get() = PlatformCoordinate.parse(to)
}

data class MigrationContext(
    val route: MigrationRoute,
    val source: PlatformProfile,
    val target: PlatformProfile,
    val sourceEvidence: List<String> = emptyList(),
    val allowExperimental: Boolean = false
) {
    init {
        require(source.coordinate == route.source && target.coordinate == route.target) {
            "Platform profiles do not match route ${route.id}"
        }
    }
}

data class MigrationPlan(val source: PlatformCoordinate, val target: PlatformCoordinate, val steps: List<MigrationRoute>) {
    fun requireExecutable(allowExperimental: Boolean = false) {
        require(steps.isNotEmpty()) { "Source and target are identical: $source" }
        require(steps.all { it.status == RouteStatus.AVAILABLE || (allowExperimental && it.status == RouteStatus.EXPERIMENTAL) }) {
            "Route is not enabled for execution (experimental routes require --experimental): " + steps.filter { it.status != RouteStatus.AVAILABLE }
                .joinToString { "${it.id}: ${it.note}" }
        }
    }
}

/** Plans registered edges only. It makes no runtime-acceptance claim about composition. */
class RoutePlanner(private val routes: List<MigrationRoute>) {
    fun plan(source: PlatformCoordinate, target: PlatformCoordinate): MigrationPlan {
        require(source != target) { "Source and target are identical: $source" }
        fun search(availableOnly: Boolean): List<MigrationRoute>? {
            val queue = ArrayDeque<Pair<PlatformCoordinate, List<MigrationRoute>>>()
            val seen = mutableSetOf(source)
            queue.add(source to emptyList())
            while (queue.isNotEmpty()) {
                val (at, path) = queue.removeFirst()
                for (edge in routes.filter { it.source == at && (!availableOnly || it.status == RouteStatus.AVAILABLE) }) {
                    val next = path + edge
                    if (edge.target == target) return next
                    if (seen.add(edge.target)) queue.add(edge.target to next)
                }
            }
            return null
        }
        return MigrationPlan(source, target, search(true) ?: search(false)
            ?: throw IllegalArgumentException("No registered migration path: $source -> $target"))
    }
}
