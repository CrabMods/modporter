package com.modporter.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import com.github.ajalt.clikt.parameters.types.path
import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.ProjectInspector
import com.modporter.registry.PipelineRegistry
import com.modporter.routes.*
import java.nio.file.Path

internal fun <T> migrationUsage(block: () -> T): T = try { block() } catch (error: IllegalArgumentException) {
    throw UsageError(error.message ?: "Invalid migration request")
}

internal data class MigrationRequest(val context: MigrationContext, val legacy: Boolean)

internal fun resolveMigrationRequest(src: Path, from: String?, to: String?, pipeline: String?, allowExperimental: Boolean = false): MigrationRequest = migrationUsage {
    val inspection = ProjectInspector.inspect(src)
    if (to != null || from != null) {
        require(pipeline == null) { "Use --from/--to or the deprecated --pipeline option, not both" }
        require(to != null) { "--to is required with --from" }
        val source = inspection.resolve(from?.takeUnless { it == "auto" }?.let(PlatformCoordinate::parse))
        val plan = MigrationRoutes.planner.plan(source, PlatformCoordinate.parse(to))
        MigrationRequest(MigrationEngine.context(plan, inspection.evidence, allowExperimental), false)
    } else {
        val definition = if (pipeline == null || pipeline == "auto") {
            PipelineRegistry.detect(src) ?: throw UsageError("No pipeline detected from project contents. Specify --from and --to.")
        } else PipelineRegistry.get(pipeline) ?: throw UsageError("Unknown pipeline: $pipeline")
        val route = requireNotNull(MigrationRoutes.get(definition.id))
        inspection.resolve(route.source) // Old import-only invocations retain their fixed source, but may not contradict SDK facts.
        MigrationRequest(MigrationEngine.context(MigrationPlan(route.source, route.target, listOf(route)), inspection.evidence), true)
    }
}

/**
 * This explicit operator choice selects a whole-project provider, never the
 * single-loader inspector. The provider verifies the reviewed root digest,
 * unique Fabric module, shared declarations, actual game APIs and intent
 * before emitting any files. Ambiguous ordinary routes still fail closed.
 */
internal fun resolveFabricH1Projection(
    from: String?, to: String?, pipeline: String?, experimental: Boolean
): MigrationRequest = migrationUsage {
    require(from == "fabric@1.20.1" && to == "fabric@1.21.1" && pipeline == null) {
        "Qualified projection needs explicit --from fabric@1.20.1 --to fabric@1.21.1 and no pipeline alias"
    }
    val plan = MigrationRoutes.planner.plan(PlatformCoordinate.parse(requireNotNull(from)), PlatformCoordinate.parse(requireNotNull(to)))
    val context = MigrationEngine.context(plan, allowExperimental = experimental)
    require(context.route.projectProvider == "fabric-source") { "Expected the Fabric source provider" }
    MigrationRequest(context, false)
}

internal fun loadPortCandidates(path: Path?, target: PlatformCoordinate): PortCandidateCatalog = migrationUsage {
    (path?.let(PortCandidateCatalog::load) ?: PortCandidateCatalog.EMPTY).also { it.verifyFor(target) }
}

class InspectCommand : CliktCommand(name = "inspect", help = "Inspect source platform evidence without executing the build") {
    private val src by option("--src").path(mustExist = true, canBeFile = false).required()
    override fun run() {
        val inspection = ProjectInspector.inspect(src)
        inspection.modules.forEach { module ->
            echo("Module: ${module.directory}")
            echo("  Loaders: ${module.loaders.ifEmpty { setOf("unknown") }.joinToString()}")
            echo("  Minecraft: ${module.minecraftVersions.ifEmpty { setOf("unknown") }.joinToString()}")
            module.evidence.forEach { echo("  $it") }
        }
        echo(runCatching { "Source: ${inspection.resolve()}" }.getOrElse { "Source unresolved: ${it.message}" })
    }
}

class RoutesCommand : CliktCommand(name = "routes", help = "List available and planned version migration routes") {
    override fun run() {
        for (route in MigrationRoutes.all) {
            echo("${route.from} -> ${route.to} [${route.status}]")
            echo("  ID: ${route.id}; validation: ${route.validationProfile}")
            if (route.aliases.isNotEmpty()) echo("  Deprecated aliases: ${route.aliases.joinToString()}")
            if (route.note.isNotBlank()) echo("  ${route.note}")
        }
    }
}

class PlanCommand : CliktCommand(name = "plan", help = "Plan registered version migration steps without changing files") {
    private val src by option("--src").path(mustExist = true, canBeFile = false).required()
    private val from by option("--from", help = "Source loader@Minecraft version; defaults to auto")
    private val to by option("--to", help = "Target loader@Minecraft version").required()
    private val catalog by option("--port-catalog", help = "Pinned ModPorter dependency candidates").path(mustExist = true, canBeDir = false)
    override fun run() = migrationUsage {
        val inspection = ProjectInspector.inspect(src)
        val source = inspection.resolve(from?.takeUnless { it == "auto" }?.let(PlatformCoordinate::parse))
        val target = PlatformCoordinate.parse(to)
        val plan = MigrationRoutes.planner.plan(source, target)
        echo("Migration plan: $source -> $target")
        plan.steps.forEachIndexed { index, route ->
            echo("  ${index + 1}. ${route.id} [${route.status}]")
            if (route.note.isNotBlank()) echo("     ${route.note}")
        }
        if (plan.steps.size > 1) echo("Composition needs separate intermediate-artifact execution and acceptance.")
        val pins = loadPortCandidates(catalog, target).verifyFor(target)
        pins.forEach { echo("  ModPorter candidate: ${it.entry.sourceModule} -> ${it.entry.coordinate}; SHA-256 ${it.entry.sha256}") }
        echo("No project files changed; runtime acceptance is a separate gate.")
    }
}
