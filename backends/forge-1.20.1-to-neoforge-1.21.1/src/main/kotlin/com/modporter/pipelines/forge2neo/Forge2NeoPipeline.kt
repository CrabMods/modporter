package com.modporter.pipelines.forge2neo

import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineDefinition
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.RulePacks

/** Compatibility facade. Route metadata and semantic rule assembly live in their own modules. */
object Forge2NeoPipeline {
    private val route = requireNotNull(MigrationRoutes.get("forge2neo"))
    private val pack = RulePacks.descriptor(route.rulePacks.single())
    val definition = PipelineDefinition(
        id = route.id,
        displayName = "Forge 1.20.1 → NeoForge 1.21.1",
        sourceFramework = "${route.source.loader}-${route.source.minecraft}",
        targetFramework = "${route.target.loader}-${route.target.minecraft}",
        mappingsPrefix = requireNotNull(pack.mappingsPrefix),
        passFactory = { mappings, options ->
            com.modporter.rules.legacy.Forge1201ToNeo1211RulePackProvider().create(
                MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target)),
                options, mappings)
        },
        validationPatterns = pack.validationPatterns,
        detectionPatterns = pack.detectionPatterns
    )
}
