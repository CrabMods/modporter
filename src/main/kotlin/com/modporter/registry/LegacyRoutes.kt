package com.modporter.registry

import com.modporter.routes.MigrationRoutes
import com.modporter.rules.RulePacks
import java.nio.file.Files
import java.nio.file.Path

/** Metadata-only compatibility view for the deprecated CLI options. */
object LegacyRoutes {
    data class Entry(val id: String, val displayName: String, val sourceFramework: String,
                     val targetFramework: String, val detectionPatterns: List<String>, val validationPatterns: List<String>)

    private val pipelines by lazy {
        MigrationRoutes.all.filter { it.aliases.isNotEmpty() }.map { route ->
            val packs = route.rulePacks.map(RulePacks::descriptor)
            fun label(loader: String) = when (loader) {
                "neoforge" -> "NeoForge"
                else -> loader.replaceFirstChar { it.uppercaseChar() }
            }
            val display = "${label(route.source.loader)} ${route.source.minecraft} → ${label(route.target.loader)} ${route.target.minecraft}"
            Entry(route.id, display, route.from.replace('@', '-'), route.to.replace('@', '-'),
                packs.flatMap { it.detectionPatterns }, packs.flatMap { it.validationPatterns })
        }.associateBy { it.id }
    }

    fun list() = pipelines.values.toList()
    fun get(id: String) = MigrationRoutes.get(id)?.let { pipelines[it.id] }

    fun detect(buildDir: Path): Entry? {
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
