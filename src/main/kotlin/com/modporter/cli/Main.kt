package com.modporter.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import com.github.ajalt.clikt.parameters.types.path
import com.modporter.AppInfo
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PipelineResult
import com.modporter.registry.PipelineOptions
import com.modporter.registry.PipelineRegistry
import com.modporter.report.ReportGenerator
import com.modporter.routes.MigrationEngine
import java.nio.file.Path
import kotlin.io.path.createDirectories

fun main(args: Array<String>) {
    ModPorter().subcommands(
        PortCommand(),
        AnalyzeCommand(),
        ValidateCommand(),
        ListCommand(),
        InspectCommand(),
        RoutesCommand(),
        PlanCommand()
    ).main(args)
}

// Keep Forge2Neo as alias for backward compatibility in tests.
class Forge2Neo : CliktCommand(
    name = "modporter",
    help = "General-purpose Minecraft Mod Migration Tool"
) {
    override fun run() = Unit
}

class ModPorter : CliktCommand(
    name = "modporter",
    help = "General-purpose Minecraft Mod Migration Tool"
) {
    override fun run() = Unit
}

class PortCommand : CliktCommand(
    name = "port",
    help = "Migrate mod source between loader@Minecraft platforms"
) {
    private val src by option("--src", help = "Source mod project directory")
        .path(mustExist = true, canBeFile = false)
        .required()

    private val out by option("--out", help = "Output directory (default: <src>-<loader>-<Minecraft version>)")
        .path()

    private val experimental by option("--experimental", help = "Enable routes whose strict acceptance is still in progress").flag()
    private val from by option("--from", help = "Source loader@Minecraft version, or auto")
    private val to by option("--to", help = "Target loader@Minecraft version")
    private val pipelineId by option("--pipeline", "-p", help = "Deprecated fixed-route alias")
    private val portCatalog by option("--port-catalog", help = "Pinned ModPorter dependency candidates")
        .path(mustExist = true, canBeDir = false)

    private val dryRun by option("--dry-run", help = "Preview changes without modifying files")
        .flag(default = false)

    private val minConfidence by option(
        "--min-confidence",
        help = "Minimum confidence level for dry-run/report output (high, medium, low)"
    )
        .default("low")

    private val report by option("--report", help = "Write detailed report to file")
        .path()

    @Suppress("unused")
    private val verbose by option("--verbose", help = "Show detailed transformation log")
        .flag(default = false)

    private val offline by option("--offline", help = "Skip online dependency resolution (use known mappings only)")
        .flag(default = false)

    private val resolveDeps by option("--resolve-deps", help = "Auto-resolve NeoForge versions of third-party deps (default: true)")
        .flag("--no-resolve-deps", default = true)

    private val addToolCredit by option(
        "--add-tool-credit",
        help = "Append a ModPorter credit to supported mod metadata credits fields"
    )
        .flag(default = false)

    private val developerBackport by option("--developer-backport",
        help = "Explicit incomplete H1 developer lane; writes only a built candidate, not a strict pass").flag()
    private val javaHome by option("--java-home", help = "Full Java 21 JDK for --developer-backport")
        .path(mustExist = true, canBeFile = false)

    private fun runDeveloperBackport() {
        if (from != "neoforge@26.1.2" || to != "neoforge@1.21.1" || experimental || pipelineId != null ||
            portCatalog != null || addToolCredit || report != null || minConfidence != "low") {
            throw UsageError("--developer-backport requires explicit --from neoforge@26.1.2 --to neoforge@1.21.1; " +
                "do not combine with --experimental, --pipeline, --port-catalog, --add-tool-credit, --report or a confidence filter")
        }
        if (!dryRun && !offline) throw UsageError("Developer backport currently requires explicit --offline")
        val output = out ?: throw UsageError("--developer-backport requires a fresh explicit --out")
        val outcome = migrationUsage {
            com.modporter.rules.backport.NeoBackportDeveloper.execute(
                com.modporter.rules.backport.NeoBackportDeveloper.Request(src, output, javaHome, dryRun)
            )
        }
        echo(outcome.text())
        if (!outcome.built && outcome.status != "SOURCE_PREVIEW_NOT_BUILT") {
            throw UsageError("Developer backport did not produce a built candidate; see the scope/build report above.")
        }
    }

    override fun run() {
        if (developerBackport) return runDeveloperBackport()
        if (javaHome != null) throw UsageError("--java-home requires --developer-backport")
        val request = resolveMigrationRequest(src, from, to, pipelineId, experimental)
        val context = request.context
        val candidates = loadPortCandidates(portCatalog, context.target.coordinate)
        val suffix = if (request.legacy) "neoforge" else "${context.target.coordinate.loader}-${context.target.coordinate.minecraft}"
        val projectDir = out ?: src.resolveSibling("${src.fileName}-$suffix")
        if (request.legacy) echo("Deprecated pipeline selection: use --from ${context.source.platform} --to ${context.target.platform}")
        val confidence = parseConfidence(minConfidence)

        if (!dryRun && confidence != Confidence.LOW) {
            throw UsageError(
                "--min-confidence filters reported changes only. Use --dry-run with " +
                    "--min-confidence $minConfidence to review filtered changes, then run apply " +
                    "mode without a confidence filter."
            )
        }

        if (!dryRun && projectDir != src) {
            val sourcePath = src.toRealPath()
            val outputPath = projectDir.toAbsolutePath().normalize()
            if (outputPath.startsWith(sourcePath)) throw UsageError("Output must not be inside the source project")
            echo("Copying project to $projectDir ...")
            copyProject(src, projectDir)
        }

        val targetDir = if (dryRun) src else projectDir
        val options = PipelineOptions(
            offline = offline,
            resolveDeps = resolveDeps,
            addToolCredit = addToolCredit,
            portCandidates = candidates
        )

        echo("===========================================")
        echo("  ${AppInfo.name} v${AppInfo.version}")
        echo("  Route: ${context.route.id}")
        echo("  Source: $src")
        echo("  Target: $targetDir")
        echo("  Mode: ${if (dryRun) "DRY RUN" else "APPLY"}")
        echo("  Min confidence: $confidence")
        if (resolveDeps) echo("  Dep resolution: ${if (offline) "offline only" else "online + offline"}")
        if (addToolCredit) echo("  Tool credit: enabled")
        echo("===========================================")
        echo()

        val result = MigrationEngine.run(targetDir, context, options, dryRun, confidence)
        echo(result.summary())

        val reportPath = report
        if (reportPath != null) {
            reportPath.parent?.createDirectories()
            ReportGenerator().generate(result, reportPath)
            echo("Report written to: $reportPath")
        }

        failOnBlockingMigrationResult(result)
    }

    private fun copyProject(src: Path, dest: Path) {
        migrationUsage { com.modporter.core.pipeline.ProjectCopy.copy(src, dest) }
    }

    private fun parseConfidence(value: String): Confidence = when (value.lowercase()) {
        "high" -> Confidence.HIGH
        "medium" -> Confidence.MEDIUM
        "low" -> Confidence.LOW
        else -> throw UsageError("Invalid --min-confidence '$value'; expected high, medium, or low.")
    }
}

class AnalyzeCommand : CliktCommand(
    name = "analyze",
    help = "Analyze a mod and report needed changes without modifying files"
) {
    private val src by option("--src", help = "Source mod project directory")
        .path(mustExist = true, canBeFile = false)
        .required()

    private val experimental by option("--experimental", help = "Enable routes whose strict acceptance is still in progress").flag()
    private val from by option("--from", help = "Source loader@Minecraft version, or auto")
    private val to by option("--to", help = "Target loader@Minecraft version")
    private val pipelineId by option("--pipeline", "-p", help = "Deprecated fixed-route alias")
    private val portCatalog by option("--port-catalog", help = "Pinned ModPorter dependency candidates")
        .path(mustExist = true, canBeDir = false)

    private val report by option("--report", help = "Write report to file")
        .path()

    override fun run() {
        val request = resolveMigrationRequest(src, from, to, pipelineId, experimental)
        val context = request.context
        if (request.legacy) echo("Deprecated pipeline selection: use --from ${context.source.platform} --to ${context.target.platform}")
        val candidates = loadPortCandidates(portCatalog, context.target.coordinate)
        echo("Analyzing mod at: $src (route: ${context.route.id})")
        val result = MigrationEngine.run(src, context, PipelineOptions(portCandidates = candidates), dryRun = true)
        echo(result.summary())

        val reportPath = report
        if (reportPath != null) {
            reportPath.parent?.createDirectories()
            ReportGenerator().generate(result, reportPath)
            echo("Report written to: $reportPath")
        }

        failOnBlockingMigrationResult(result)
    }
}

class ValidateCommand : CliktCommand(
    name = "validate",
    help = "Check if a ported mod still has remaining source framework references"
) {
    private val src by option("--src", help = "Mod project directory to validate")
        .path(mustExist = true, canBeFile = false)
        .required()

    private val from by option("--from", help = "Source loader@Minecraft version of the applied route")
    private val to by option("--to", help = "Target loader@Minecraft version of the applied route")
    private val pipelineId by option("--pipeline", "-p", help = "Deprecated fixed-route alias")

    override fun run() {
        val patterns = if (from != null || to != null) migrationUsage {
            require(from != null && to != null && from != "auto" && pipelineId == null) {
                "Validation requires explicit --from and --to; do not combine them with --pipeline"
            }
            val source = com.modporter.platforms.PlatformCoordinate.parse(from!!)
            val target = com.modporter.platforms.PlatformCoordinate.parse(to!!)
            val context = MigrationEngine.context(com.modporter.routes.MigrationRoutes.planner.plan(source, target))
            com.modporter.platforms.ProjectInspector.inspect(src).resolve(target)
            echo("Validating residual references at: $src (route: ${context.route.id})")
            context.route.rulePacks.flatMap { com.modporter.rules.RulePacks.descriptor(it).validationPatterns }.distinct()
        } else {
            val pipelineDef = resolvePipeline(pipelineId ?: "auto", src)
            echo("Validating residual references at: $src (deprecated pipeline: ${pipelineDef.displayName})")
            pipelineDef.validationPatterns
        }

        var found = 0
        java.nio.file.Files.walk(src).use { files ->
            files.filter { it.toString().endsWith(".java") }.forEach { file ->
                val content = file.toFile().readText()
                for (pattern in patterns) {
                    if (content.contains(pattern)) {
                        echo("  FOUND: $pattern in $file")
                        found++
                    }
                }
            }
        }

        if (found == 0) {
            echo("No remaining source framework references found.")
        } else {
            echo("Found $found remaining source framework references")
            throw UsageError("Validation failed: found $found remaining source framework references")
        }
    }
}

class ListCommand : CliktCommand(
    name = "list",
    help = "List available migration pipelines"
) {
    override fun run() {
        echo("Legacy pipeline list. Use 'modporter routes' for versioned routes and their implementation status.")
        echo()
        for (p in PipelineRegistry.list()) {
            echo("  ${p.id.padEnd(20)} ${p.displayName}")
            echo("    ${p.sourceFramework.padEnd(20)} -> ${p.targetFramework}")
        }
    }
}

/**
 * Resolve pipeline by ID or auto-detect from project contents.
 */
private fun resolvePipeline(pipelineId: String, projectDir: Path) =
    if (pipelineId == "auto") {
        PipelineRegistry.detect(projectDir)
            ?: throw UsageError("No pipeline detected from project contents. Use --pipeline to specify one explicitly.")
    } else {
        PipelineRegistry.get(pipelineId)
            ?: throw UsageError("Unknown pipeline: $pipelineId. Use 'modporter routes' to see available routes.")
    }

private fun failOnBlockingMigrationResult(result: PipelineResult) {
    if (result.totalErrors == 0 && result.totalSkipped == 0) return
    throw UsageError(
        "Migration did not complete cleanly: ${result.totalErrors} errors, " +
            "${result.totalSkipped} skipped source shapes. See the summary/report for details."
    )
}
