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
import com.modporter.registry.LegacyRoutes as PipelineRegistry
import com.modporter.report.ReportGenerator
import com.modporter.routes.MigrationEngine
import com.modporter.rules.OptInPortStage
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
    private val sdkLock by option("--sdk-lock", help = "Route-specific SDK and library checksums")
        .path(mustExist = true, canBeDir = false)
    private val portCatalog by option("--port-catalog", help = "Pinned ModPorter dependency candidates")
        .path(mustExist = true, canBeDir = false)

    private val stageId by option("--stage", help = "Run only a stage explicitly supported by the selected rule pack")
    private val stageInput by option("--stage-input", help = "Explicit input file for the selected stage")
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
    private val ruleReport by option("--rule-report", help = "Write per-rule outcomes to a JSON file").path()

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

    override fun run() {
        val rootStage = if (stageId != null && from != null && from != "auto" && to != null && pipelineId == null)
            migrationUsage { MigrationEngine.resolveExplicitRootStage(src,from!!,to!!,stageId!!,experimental) } else null
        val request = if (rootStage == null) resolveMigrationRequest(src, from, to, pipelineId, experimental) else null
        val context = rootStage ?: requireNotNull(request).context
        val sourceRoot = request?.sourceRoot ?: src.toAbsolutePath().normalize()
        if (stageId == null && stageInput != null) throw UsageError("--stage-input requires --stage.")
        val stage = stageId?.let { id ->
            migrationUsage { MigrationEngine.requireOptInStage(context, id) }
            if (portCatalog != null) throw UsageError("--stage cannot be combined with --port-catalog.")
            listOfNotNull(report, ruleReport).forEach { reportPath ->
                val destination = reportPath.toAbsolutePath().normalize()
                val parent = runCatching { destination.parent.toRealPath() }.getOrNull()
                if (parent == null || parent != destination.parent || parent.startsWith(sourceRoot.toRealPath()) ||
                    java.nio.file.Files.exists(destination, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    throw UsageError("Use a new report file in a canonical existing directory outside the source project.")
                }
            }
            val input = stageInput?.toAbsolutePath() ?: throw UsageError("--stage requires --stage-input.")
            val destination = out?.toAbsolutePath()?.normalize() ?: throw UsageError("--stage requires --out.")
            echo("Opt-in stage $id: original project sources will not be copied.")
            OptInPortStage(id,input,destination)
        }
        val candidates = loadPortCandidates(portCatalog, context.target.coordinate)
        val sdk = migrationUsage { com.modporter.registry.SdkPair.resolve(sdkLock, context) }
        val suffix = if (request?.legacy == true) "neoforge" else "${context.target.coordinate.loader}-${context.target.coordinate.minecraft}"
        val projectDir = out ?: sourceRoot.resolveSibling("${sourceRoot.fileName}-$suffix")
        if (request?.legacy == true) echo("Deprecated pipeline selection: use --from ${context.source.platform} --to ${context.target.platform}")
        val confidence = parseConfidence(minConfidence)

        if (!dryRun && confidence != Confidence.LOW) {
            throw UsageError(
                "--min-confidence filters reported changes only. Use --dry-run with " +
                    "--min-confidence $minConfidence to review filtered changes, then run apply " +
                    "mode without a confidence filter."
            )
        }

        val inPlace = projectDir.toAbsolutePath().normalize() == sourceRoot &&
            src.toAbsolutePath().normalize() == sourceRoot
        if (!dryRun && stage == null && !inPlace) {
            val sourcePath = sourceRoot.toRealPath()
            val outputPath = projectDir.toAbsolutePath().normalize()
            if (outputPath.startsWith(sourcePath)) throw UsageError("Output must not be inside the source project")
            echo("Copying project to $projectDir ...")
            copyProject(sourceRoot, projectDir)
        }

        val targetDir = if (dryRun || stage != null) sourceRoot else projectDir
        val options = PipelineOptions(
            offline = offline,
            resolveDeps = resolveDeps && stage == null,
            addToolCredit = addToolCredit,
            portCandidates = candidates,
            sdkPair = sdk
        )

        echo("===========================================")
        echo("  ${AppInfo.name} v${AppInfo.version}")
        echo("  Route: ${context.route.id}")
        echo("  Source: $src")
        echo("  Target: ${stage?.output ?: targetDir}")
        echo("  Mode: ${if (dryRun) "DRY RUN" else "APPLY"}")
        echo("  Min confidence: $confidence")
        if (options.resolveDeps) echo("  Dep resolution: ${if (offline) "offline only" else "online + offline"}")
        if (addToolCredit) echo("  Tool credit: enabled")
        echo("===========================================")
        echo()

        val result = if (stage == null) MigrationEngine.run(targetDir, context, options, dryRun, confidence)
        else migrationUsage { MigrationEngine.runOptInStage(sourceRoot, context, stage, dryRun, confidence) }
        echo(result.summary())

        try {
            writeMigrationReports(result, report, ruleReport)
        } catch (e: java.io.IOException) {
            if (!dryRun && result.totalErrors == 0 && result.totalSkipped == 0 &&
                (result.publication == null || result.publication == com.modporter.core.pipeline.PublicationStatus.COMMITTED)
            ) {
                echo(
                    "Publication outcome: COMMITTED_REPORT_FAILED " +
                        "(project edits committed; writing external report failed: ${e.javaClass.simpleName}: ${e.message})",
                    err = true
                )
            }
            throw e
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
    private val sdkLock by option("--sdk-lock", help = "Route-specific SDK and library checksums")
        .path(mustExist = true, canBeDir = false)
    private val portCatalog by option("--port-catalog", help = "Pinned ModPorter dependency candidates")
        .path(mustExist = true, canBeDir = false)

    private val report by option("--report", help = "Write report to file")
        .path()
    private val ruleReport by option("--rule-report", help = "Write per-rule outcomes to a JSON file").path()

    override fun run() {
        val request = resolveMigrationRequest(src, from, to, pipelineId, experimental)
        val context = request.context
        if (request.legacy) echo("Deprecated pipeline selection: use --from ${context.source.platform} --to ${context.target.platform}")
        val candidates = loadPortCandidates(portCatalog, context.target.coordinate)
        val sdk = migrationUsage { com.modporter.registry.SdkPair.resolve(sdkLock, context) }
        echo("Analyzing mod at: ${request.sourceRoot} (route: ${context.route.id})")
        val result = MigrationEngine.run(request.sourceRoot, context, PipelineOptions(portCandidates = candidates, sdkPair = sdk), dryRun = true)
        echo(result.summary())

        writeMigrationReports(result, report, ruleReport)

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
            com.modporter.platforms.ProjectInspector.inspectMigrationSource(src).resolve(target)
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

private fun CliktCommand.writeMigrationReports(result: PipelineResult, report: Path?, ruleReport: Path?) {
    val generator = ReportGenerator()
    report?.let {
        it.parent?.createDirectories()
        generator.generate(result, it)
        echo("Report written to: $it")
    }
    ruleReport?.let {
        it.parent?.createDirectories()
        generator.generateRuleReport(result, it)
        echo("Rule report written to: $it")
    }
}

private fun failOnBlockingMigrationResult(result: PipelineResult) {
    if (result.totalErrors == 0 && result.totalSkipped == 0) return
    throw UsageError(
        "Migration did not complete cleanly: ${result.totalErrors} errors, " +
            "${result.totalSkipped} skipped source shapes. See the summary/report for details."
    )
}
