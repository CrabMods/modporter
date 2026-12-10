package com.modporter.routes

import kotlinx.serialization.json.Json

object MigrationRoutes {
    val all: List<MigrationRoute> = Json.decodeFromString<List<MigrationRoute>>(
        requireNotNull(javaClass.getResourceAsStream("/routes/migrations.json"))
            .bufferedReader().use { it.readText() }
    ).also { routes ->
        val names = routes.flatMap { listOf(it.id) + it.aliases }
        require(names.size == names.distinct().size) { "Duplicate route ID or alias" }
        routes.forEach {
            require(it.source != it.target && it.validationProfile.isNotBlank())
            require(it.projectProvider == null || (it.projectProvider.isNotBlank() && it.rulePacks.isEmpty()))
            require(it.status != RouteStatus.AVAILABLE || it.rulePacks.isNotEmpty() || it.projectProvider != null)
        }
    }

    fun get(id: String) = all.find { it.id == id || id in it.aliases }
    val planner get() = RoutePlanner(all)
}
