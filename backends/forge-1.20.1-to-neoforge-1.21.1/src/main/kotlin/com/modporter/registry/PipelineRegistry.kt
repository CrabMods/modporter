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
    fun detect(buildDir: Path): PipelineDefinition? {
        val projectDir = com.modporter.core.pipeline.GradleModLayout.modModule(buildDir)
        val javaFiles = if (Files.exists(projectDir.resolve("src/main/java"))) {
            Files.walk(projectDir.resolve("src/main/java")).use { files ->
                files.filter { it.toString().endsWith(".java") }.toList()
            }
        } else {
            emptyList()
        }

        if (javaFiles.isEmpty()) return null

        val executableContent = javaFiles.joinToString("\n") { file ->
            com.modporter.platforms.SourceMask.mask(file.toFile().readText())
        }

        // Score each pipeline by how many detection patterns match
        return pipelines.values
            .map { def ->
                val score = def.detectionPatterns.count { pattern -> executableContent.contains(pattern) }
                def to score
            }
            .filter { it.second > 0 }
            .maxByOrNull { it.second }
            ?.first
    }

}
