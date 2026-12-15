package com.modporter.registry

import com.modporter.pipelines.forge2neo.Forge2NeoPipeline
import mu.KotlinLogging
import java.nio.file.Files
import java.nio.file.Path

private val logger = KotlinLogging.logger {}

/**
 * Central registry of available migration pipelines.
 * Pipelines are registered at startup and can be looked up by ID or auto-detected.
 */
object PipelineRegistry {
    private val pipelines = mutableMapOf<String, PipelineDefinition>()

    init {
        register(Forge2NeoPipeline.definition)
    }

    fun register(definition: PipelineDefinition) {
        pipelines[definition.id] = definition
        logger.debug { "Registered pipeline: ${definition.id} (${definition.displayName})" }
    }

    fun get(id: String): PipelineDefinition? = pipelines[id]
        ?: com.modporter.routes.MigrationRoutes.get(id)?.let { pipelines[it.id] }

    fun list(): List<PipelineDefinition> = pipelines.values.toList()

    /**
     * Auto-detect which pipeline to use based on project contents.
     * Scans Java files for framework-specific patterns.
     */
    fun detect(buildDir: Path): PipelineDefinition? = LegacyRoutes.detect(buildDir)?.let { get(it.id) }
}
