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
import com.modporter.routes.ProjectBuildHandoff
import com.modporter.routes.ProjectRouteInput
import com.modporter.routes.ProjectSourceEvidence
import com.modporter.routes.ProjectSourceProjection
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
    private val fabricSdkLock by option("--fabric-sdk-lock", help = "Exact SDK lock for the experimental Fabric source provider")
        .path(mustExist = true, canBeDir = false)
    private val fabricYarnClassPreflight by option(
        "--fabric-yarn-class-preflight", help = "Add reviewed Yarn class-only evidence to refused Fabric dry-runs"
    ).path(mustExist = true, canBeDir = false)
    private val fabricH1Profile by option(
        "--fabric-h1-profile", help = "Review a Fabric H1 projection or emit separately verified source; no build or H2 admission"
    ).path(mustExist = true, canBeDir = false)
    private val fabricH1ProfileSha by option(
        "--trusted-fabric-h1-profile-sha256", help = "Independently reviewed H1 input profile SHA-256"
    )
    private val fabricH1Intent by option(
        "--fabric-h1-intent", help = "Separately reviewed project-specific Fabric H1 behavior"
    ).path(mustExist = true, canBeDir = false)
    private val fabricH1IntentSha by option(
        "--trusted-fabric-h1-intent-sha256", help = "Independent SHA-256 of that exact project choice"
    )
    private val yarnPlan by option(
        "--fabric-yarn-plan", help = "Pinned clean Yarn H1 declaration plan for source output"
    ).path(mustExist = true, canBeDir = false)
    private val yarnTools by option(
        "--fabric-yarn-toolchain", help = "Private verifier toolchain JSON for Yarn H1 source output"
    ).path(mustExist = true, canBeDir = false)
    private val yarnCheck by option(
        "--fabric-yarn-verification", help = "Independent Yarn verification receipt, not a Loom handoff"
    ).path(mustExist = true, canBeDir = false)
    private val yarnCheckSha by option(
        "--trusted-fabric-yarn-verification-sha256", help = "Separately trusted independent Yarn receipt SHA-256"
    )
    private val original by option("--original", help = "Original 1.20.1 tree for replay on the second Fabric hop")
        .path(mustExist = true, canBeFile = false)

    private val requireH1Build by option(
        "--require-h1-build", help = "Require independently verified first-hop build evidence for Fabric hop two"
    ).flag()
    private val firstJar by option("--first-jar", help = "Primary Loom archive from the completed first hop")
        .path(mustExist = true, canBeDir = false)
    private val firstBuildReceipt by option("--first-build-receipt", help = "External first-hop build receipt")
        .path(mustExist = true, canBeDir = false)
    private val trustedFirstBuildReceiptSha256 by option(
        "--trusted-first-build-receipt-sha256", help = "First-hop receipt SHA-256 from the trusted builder"
    )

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
        val evidence = if (yarnPlan != null || yarnTools != null || yarnCheck != null || yarnCheckSha != null) {
            if (dryRun || out == null) throw UsageError("Verified Yarn source output needs --out without --dry-run")
            val missing = "Supply --fabric-yarn-plan, --fabric-yarn-toolchain, --fabric-yarn-verification " +
                "and --trusted-fabric-yarn-verification-sha256 together"
            ProjectSourceEvidence(yarnPlan ?: throw UsageError(missing), yarnTools ?: throw UsageError(missing),
                yarnCheck ?: throw UsageError(missing), yarnCheckSha ?: throw UsageError(missing))
        } else null
        val projection = if (evidence != null || fabricH1Profile != null || fabricH1ProfileSha != null ||
            fabricH1Intent != null || fabricH1IntentSha != null) {
            val missing = "Provide --fabric-h1-profile and --trusted-fabric-h1-profile-sha256 together"
            if ((fabricH1Intent == null) != (fabricH1IntentSha == null) || !dryRun && fabricH1Intent == null) {
                throw UsageError("Source output requires --fabric-h1-intent and --trusted-fabric-h1-intent-sha256")
            }
            if (fabricYarnClassPreflight != null || original != null || requireH1Build ||
                firstJar != null || firstBuildReceipt != null || trustedFirstBuildReceiptSha256 != null) {
                throw UsageError("Fabric H1 projection cannot use Yarn preflight, replay or build handoff")
            }
            ProjectSourceProjection(fabricH1Profile ?: throw UsageError(missing),
                fabricH1ProfileSha ?: throw UsageError(missing), fabricH1Intent, fabricH1IntentSha, evidence)
        } else null
        val request = if (projection == null) resolveMigrationRequest(src, from, to, pipelineId, experimental)
            else resolveFabricH1Projection(from, to, pipelineId, experimental)
        val context = request.context
        val suffix = if (request.legacy) "neoforge" else "${context.target.coordinate.loader}-${context.target.coordinate.minecraft}"
        val projectDir = out ?: src.resolveSibling("${src.fileName}-$suffix")
        if (request.legacy) echo("Deprecated pipeline selection: use --from ${context.source.platform} --to ${context.target.platform}")
        val confidence = parseConfidence(minConfidence)
        val hasBuildHandoff = requireH1Build ||
            firstJar != null || firstBuildReceipt != null || trustedFirstBuildReceiptSha256 != null
        if (hasBuildHandoff && context.route.projectProvider != "fabric-source") {
            throw UsageError("First-hop build evidence is only for the Fabric source provider")
        }
        if (context.route.projectProvider != null) {
            if (portCatalog != null || addToolCredit || confidence != Confidence.LOW || report != null || ruleReport != null) {
                throw UsageError("The Fabric source backend does not support --port-catalog, --add-tool-credit, --min-confidence filtering, --report, or --rule-report; its exact JSON receipt is printed.")
            }
            val lock = fabricSdkLock ?: throw UsageError("This experimental Fabric route requires --fabric-sdk-lock")
            if (fabricYarnClassPreflight != null && !dryRun) {
                throw UsageError("--fabric-yarn-class-preflight is read-only; pass --dry-run")
            }
            val handoff = if (hasBuildHandoff) {
                if (!requireH1Build) throw UsageError("First-hop build evidence requires explicit --require-h1-build")
                if (fabricYarnClassPreflight != null) {
                    throw UsageError("--require-h1-build cannot be used with --fabric-yarn-class-preflight")
                }
                val missing = "Supply --first-jar, --first-build-receipt and --trusted-first-build-receipt-sha256 together"
                ProjectBuildHandoff(
                    firstJar ?: throw UsageError(missing),
                    firstBuildReceipt ?: throw UsageError(missing),
                    trustedFirstBuildReceiptSha256 ?: throw UsageError(missing),
                )
            } else null
            val result = migrationUsage {
                MigrationEngine.runProject(
                    context, ProjectRouteInput(src, projectDir, lock, original, dryRun, fabricYarnClassPreflight, handoff, projection)
                )
            }
            echo(result.trimEnd())
            return
        }
        if (fabricSdkLock != null || original != null) {
            throw UsageError("--fabric-sdk-lock and --original are only for the Fabric source provider")
        }
        if (fabricYarnClassPreflight != null) throw UsageError("--fabric-yarn-class-preflight is only for the Fabric source provider")
        val candidates = loadPortCandidates(portCatalog, context.target.coordinate)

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

        writeMigrationReports(result, report, ruleReport)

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
    private val ruleReport by option("--rule-report", help = "Write per-rule outcomes to a JSON file").path()

    override fun run() {
        val request = resolveMigrationRequest(src, from, to, pipelineId, experimental)
        val context = request.context
        if (context.route.projectProvider != null) throw UsageError("Use port --dry-run with --fabric-sdk-lock for the whole-project Fabric provider")
        if (request.legacy) echo("Deprecated pipeline selection: use --from ${context.source.platform} --to ${context.target.platform}")
        val candidates = loadPortCandidates(portCatalog, context.target.coordinate)
        echo("Analyzing mod at: $src (route: ${context.route.id})")
        val result = MigrationEngine.run(src, context, PipelineOptions(portCandidates = candidates), dryRun = true)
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
