package com.modporter.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.arguments.optional
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.multiple
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import com.github.ajalt.clikt.parameters.types.path
import com.modporter.AppInfo
import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.ProjectInspector
import com.modporter.registry.LegacyRoutes as PipelineRegistry
import com.modporter.routes.*
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

internal fun <T> migrationUsage(block: () -> T): T = try { block() } catch (error: IllegalArgumentException) {
    throw UsageError(error.message ?: "Invalid migration request")
}

internal data class MigrationRequest(val context: MigrationContext, val legacy: Boolean, val sourceRoot: Path)

internal fun resolveMigrationRequest(src: Path, from: String?, to: String?, pipeline: String?, allowExperimental: Boolean = false): MigrationRequest = migrationUsage {
    val guarded = to != null && MigrationRoutes.all.any { route ->
        route.to == to && (from == null || from == "auto" || route.from == from) &&
            route.rulePacks.any { com.modporter.rules.RulePacks.descriptor(it).transactionalProject }
    }
    if (guarded) com.modporter.core.pipeline.OwnedPaths.validateInputs(src)
    val inspection = ProjectInspector.inspectMigrationSource(src, guarded)
    if (to != null || from != null) {
        require(pipeline == null) { "Use --from/--to or the deprecated --pipeline option, not both" }
        require(to != null) { "--to is required with --from" }
        val source = inspection.resolve(from?.takeUnless { it == "auto" }?.let(PlatformCoordinate::parse))
        val plan = MigrationRoutes.planner.plan(source, PlatformCoordinate.parse(to))
        MigrationRequest(MigrationEngine.context(plan, inspection.evidence, allowExperimental), false, inspection.root)
    } else {
        val definition = if (pipeline == null || pipeline == "auto") {
            PipelineRegistry.detect(src) ?: throw UsageError("No pipeline detected from project contents. Specify --from and --to.")
        } else PipelineRegistry.get(pipeline) ?: throw UsageError("Unknown pipeline: $pipeline")
        val route = requireNotNull(MigrationRoutes.get(definition.id))
        inspection.resolve(route.source) // Old import-only invocations retain their fixed source, but may not contradict SDK facts.
        MigrationRequest(MigrationEngine.context(MigrationPlan(route.source, route.target, listOf(route)), inspection.evidence), true, inspection.root)
    }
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
        val inspection = ProjectInspector.inspectMigrationSource(src)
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

internal fun parseExpectedSdkLockEntries(entries: List<String>): Map<String, String> {
    val parsed = linkedMapOf<String, String>()
    for (entry in entries) {
        val eq = entry.indexOf('=')
        if (eq <= 0 || eq == entry.lastIndex) {
            throw UsageError("Invalid --expected-sdk-lock '$entry'; expected <edge-id>=<sha256>.")
        }
        val edgeId = entry.substring(0, eq).trim()
        val sha = entry.substring(eq + 1).trim()
        if (edgeId.isEmpty() || sha.isEmpty()) {
            throw UsageError("Invalid --expected-sdk-lock '$entry'; expected <edge-id>=<sha256>.")
        }
        val prev = parsed.put(edgeId, sha)
        if (prev != null && prev != sha) {
            throw UsageError("Conflicting --expected-sdk-lock values for '$edgeId'.")
        }
    }
    return parsed
}

internal fun runDryRunReceiptVerification(
    receiptPath: Path?,
    expectedProducerSha256: String?,
    expectedSdkLockEntries: List<String>,
    expectedSdkLockMapFile: Path?,
    strictReplayCheck: Boolean = false,
    bundlePath: Path? = null,
    exportBundlePath: Path? = null,
    echoOut: (String) -> Unit,
    echoErr: (String) -> Unit
) {
    val expectedSdkLocks = parseExpectedSdkLockEntries(expectedSdkLockEntries)
    if (bundlePath != null && exportBundlePath != null) {
        throw UsageError("Specify either --bundle or --export-bundle, not both.")
    }
    val report = when {
        bundlePath != null -> MultiHopComposer.verifyReceiptBundleReport(
            bundlePath = bundlePath,
            expectedReceiptPath = receiptPath,
            expectedProducerSha256 = expectedProducerSha256,
            expectedSdkLockSha256ByEdge = expectedSdkLocks,
            expectedSdkLockMapFile = expectedSdkLockMapFile
        )
        exportBundlePath != null -> {
            val targetReceipt = receiptPath ?: throw UsageError("--export-bundle requires a receipt path.")
            try {
                val exported = MultiHopComposer.exportReceiptBundle(
                    receiptPath = targetReceipt,
                    bundleOut = exportBundlePath,
                    expectedProducerSha256 = expectedProducerSha256,
                    expectedSdkLockSha256ByEdge = expectedSdkLocks,
                    expectedSdkLockMapFile = expectedSdkLockMapFile
                )
                MultiHopComposer.verifyReceiptBundleReport(
                    bundlePath = exported.bundlePath,
                    expectedReceiptPath = targetReceipt,
                    expectedProducerSha256 = expectedProducerSha256,
                    expectedSdkLockSha256ByEdge = expectedSdkLocks,
                    expectedSdkLockMapFile = expectedSdkLockMapFile
                ).copy(dryRun = false)
            } catch (error: MultiHopVerificationException) {
                MultiHopVerificationReport(
                    schema = MultiHopComposer.VERIFICATION_SCHEMA,
                    dryRun = false,
                    verified = false,
                    receiptPath = targetReceipt.toAbsolutePath().normalize().toString().replace('\\', '/'),
                    chainReopenChecked = expectedProducerSha256 != null || expectedSdkLocks.isNotEmpty() || expectedSdkLockMapFile != null,
                    expectedSdkLockCount = expectedSdkLocks.size,
                    strictReplayChecked = true,
                    bundleVerified = false,
                    bundlePath = exportBundlePath.toAbsolutePath().normalize().toString().replace('\\', '/'),
                    diagnostics = listOf(
                        MultiHopVerificationDiagnostic(
                            code = error.code,
                            message = error.message ?: "Multi-hop receipt bundle export failed",
                            hopIndex = error.hopIndex,
                            edgeId = error.edgeId
                        )
                    )
                )
            } catch (error: IllegalArgumentException) {
                MultiHopVerificationReport(
                    schema = MultiHopComposer.VERIFICATION_SCHEMA,
                    dryRun = false,
                    verified = false,
                    receiptPath = targetReceipt.toAbsolutePath().normalize().toString().replace('\\', '/'),
                    chainReopenChecked = expectedProducerSha256 != null || expectedSdkLocks.isNotEmpty() || expectedSdkLockMapFile != null,
                    expectedSdkLockCount = expectedSdkLocks.size,
                    strictReplayChecked = true,
                    bundleVerified = false,
                    bundlePath = exportBundlePath.toAbsolutePath().normalize().toString().replace('\\', '/'),
                    diagnostics = listOf(
                        MultiHopVerificationDiagnostic(
                            code = MultiHopVerificationErrorCode.VERIFICATION_FAILED,
                            message = error.message ?: "Multi-hop receipt bundle export failed"
                        )
                    )
                )
            }
        }
        else -> {
            val targetReceipt = receiptPath ?: throw UsageError("Specify a receipt file path or --bundle <bundle.json>.")
            MultiHopComposer.verifyReceiptReport(
                receiptPath = targetReceipt,
                expectedProducerSha256 = expectedProducerSha256,
                expectedSdkLockSha256ByEdge = expectedSdkLocks,
                expectedSdkLockMapFile = expectedSdkLockMapFile,
                strictReplayCheck = strictReplayCheck
            )
        }
    }
    echoOut(MultiHopComposer.formatVerificationJson(report))
    if (!report.verified) {
        val summary = report.diagnostics.joinToString("; ") { "${it.code}: ${it.message}" }
        echoErr("Multi-hop receipt verification failed: $summary")
        throw ProgramResult(1)
    }
}

class VerifyReceiptCommand : CliktCommand(
    name = "verify-receipt",
    help = "Dry-run verify a modporter.multihop-receipt.v1 receipt or modporter.multihop-bundle.v1 bundle with JSON diagnostics"
) {
    private val receiptArg by argument(
        name = "RECEIPT",
        help = "Path to modporter.multihop-receipt.v1 JSON file"
    ).path().optional()
    private val receiptOption by option(
        "--receipt",
        help = "Path to modporter.multihop-receipt.v1 JSON file"
    ).path()
    private val expectedProducerSha256 by option(
        "--expected-producer-sha256",
        help = "Require an exact producer JAR SHA-256 when verifying a multi-hop receipt"
    )
    private val expectedSdkLocks by option(
        "--expected-sdk-lock",
        help = "Require an exact per-hop SDK lock SHA-256 for chain-reopen validation (<edge-id>=<sha256>, repeatable)"
    ).multiple()
    private val expectedSdkLockMap by option(
        "--expected-sdk-lock-map",
        help = "JSON file mapping <route-id> -> <sdk-lock.json> whose SHA-256 digests must match recorded hop locks"
    ).path()
    private val strictReplayCheck by option(
        "--strict-replay-check",
        help = "Enforce strict replay invariants: complete Merkle provenance chain, distinct hop raw logs, and pairwise non-overlapping temp/output trees"
    ).flag(default = false)
    private val bundle by option(
        "--bundle",
        help = "Verify a modporter.multihop-bundle.v1 manifest and its full strict replay provenance chain"
    ).path()
    private val exportBundle by option(
        "--export-bundle",
        help = "Verify with strict replay checks and export a tamper-evident modporter.multihop-bundle.v1 JSON manifest"
    ).path()
    @Suppress("unused")
    private val jsonOutput by option(
        "--json",
        help = "Emit structured JSON diagnostics (default output format)"
    ).flag(default = false)

    override fun run() {
        val target = when {
            receiptArg != null && receiptOption != null ->
                throw UsageError("Specify either positional RECEIPT or --receipt, not both.")
            receiptArg != null -> receiptArg
            receiptOption != null -> receiptOption
            bundle != null -> null
            else -> throw UsageError("Specify a receipt file path via positional RECEIPT, --receipt <path>, or --bundle <bundle.json>.")
        }
        runDryRunReceiptVerification(
            receiptPath = target,
            expectedProducerSha256 = expectedProducerSha256,
            expectedSdkLockEntries = expectedSdkLocks,
            expectedSdkLockMapFile = expectedSdkLockMap,
            strictReplayCheck = strictReplayCheck,
            bundlePath = bundle,
            exportBundlePath = exportBundle,
            echoOut = { echo(it) },
            echoErr = { echo(it, err = true) }
        )
    }
}

class MultiHopCommand : CliktCommand(
    name = "compose",
    help = "Opt-in multi-hop intermediate-artifact composition executor and receipt verifier"
) {
    private val verifyReceipt by option(
        "--verify-multihop-receipt",
        help = "Verify a modporter.multihop-receipt.v1 JSON file and its intermediate inventories without executing a migration"
    ).path(mustExist = true, canBeDir = false)
    private val verifyReceiptJson by option(
        "--verify-receipt",
        help = "Dry-run verify a modporter.multihop-receipt.v1 JSON file and its chained provenance with structured JSON diagnostics and exact exit codes (0=verified, 1=failed)"
    ).path()
    private val verifyBundle by option(
        "--verify-bundle",
        help = "Dry-run verify a modporter.multihop-bundle.v1 manifest and its full strict replay provenance chain with structured JSON diagnostics"
    ).path()
    private val strictReplayCheck by option(
        "--strict-replay-check",
        help = "Enforce strict replay invariants with --verify-receipt (distinct hop raw logs, pairwise non-overlapping trees, exact Merkle root)"
    ).flag(default = false)
    private val exportBundle by option(
        "--export-bundle",
        help = "Export a verified modporter.multihop-bundle.v1 manifest when using --verify-receipt"
    ).path()
    private val expectedProducerSha256 by option(
        "--expected-producer-sha256",
        help = "Require an exact producer JAR SHA-256 when verifying a multi-hop receipt or bundle"
    )
    private val expectedSdkLocks by option(
        "--expected-sdk-lock",
        help = "Require an exact per-hop SDK lock SHA-256 when using --verify-receipt or --verify-bundle (<edge-id>=<sha256>, repeatable)"
    ).multiple()
    private val expectedSdkLockMap by option(
        "--expected-sdk-lock-map",
        help = "JSON file mapping <route-id> -> <sdk-lock.json> for chain-reopen verification with --verify-receipt or --verify-bundle"
    ).path()
    private val planJson by option(
        "--plan-json",
        help = "Emit a dry-run structured modporter.multihop-plan.v1 JSON plan without modifying --src or executing Hop 1"
    ).flag(default = false)
    private val explainPlan by option(
        "--explain-plan",
        help = "Emit a deterministic dry-run JSON plan showing every hop's route ID, component status, SDK lock requirement, ladder adjacency proof, and upfront refusals without executing any hop"
    ).flag(default = false)
    private val jsonOutput by option(
        "--json",
        help = "Emit validated structured JSON with --explain-plan, --plan-json, --verify-receipt, or --verify-bundle"
    ).flag(default = false)
    private val planOut by option(
        "--plan-out",
        help = "Optional output file to also write the --plan-json / --explain-plan document"
    ).path()

    private val src by option("--src", help = "Source mod project directory (never mutated)")
        .path(mustExist = true, canBeFile = false)
    private val intermediateRoot by option(
        "--intermediate-root",
        help = "Empty or new directory for isolated per-hop intermediate artifacts and reports"
    ).path()
    private val out by option("--out", help = "Optional final output directory (created only if all hops pass)")
        .path()
    private val from by option("--from", help = "Source loader@Minecraft version, or auto")
    private val to by option("--to", help = "Target loader@Minecraft version")
    private val edges by option(
        "--edges",
        help = "Explicit comma-separated sequence of registered adjacent route IDs"
    )
    private val experimental by option(
        "--experimental",
        help = "Enable experimental edges in the multi-hop plan"
    ).flag(default = false)
    private val sdkLockMap by option(
        "--sdk-lock-map",
        help = "JSON file mapping <route-id> -> <sdk-lock.json> for SDK-locked hops"
    ).path(mustExist = true, canBeDir = false)
    private val portCatalog by option(
        "--port-catalog",
        help = "Pinned ModPorter dependency candidates"
    ).path(mustExist = true, canBeDir = false)
    private val receipt by option(
        "--receipt",
        help = "Output path for the modporter.multihop-receipt.v1 JSON file (default: <intermediate-root>/multihop-receipt.json)"
    ).path()
    private val producerJar by option(
        "--producer-jar",
        help = "Explicit ModPorter producer JAR path when not running from the packaged JAR"
    ).path(mustExist = true, canBeDir = false)
    private val offline by option("--offline", help = "Skip online dependency resolution").flag(default = false)
    private val resolveDeps by option("--resolve-deps", help = "Auto-resolve third-party dependencies (default: true)")
        .flag("--no-resolve-deps", default = true)
    private val addToolCredit by option("--add-tool-credit", help = "Append a ModPorter credit to supported mod metadata")
        .flag(default = false)

    override fun run() {
        val receiptToVerify = verifyReceipt
        val receiptToVerifyJson = verifyReceiptJson
        val bundleToVerify = verifyBundle
        if (listOfNotNull(receiptToVerify, receiptToVerifyJson).size > 1 ||
            (receiptToVerify != null && bundleToVerify != null)) {
            throw UsageError("Specify at most one of --verify-receipt, --verify-bundle, or --verify-multihop-receipt.")
        }
        val hasExecOrPlanOptions = listOfNotNull(
            src, intermediateRoot, out, from, to, edges, sdkLockMap, portCatalog, receipt, producerJar, planOut
        ).isNotEmpty() || planJson || explainPlan || experimental || offline || addToolCredit || !resolveDeps
        if (receiptToVerifyJson != null || bundleToVerify != null) {
            if (hasExecOrPlanOptions) {
                throw UsageError("--verify-receipt / --verify-bundle cannot be combined with composition execution or planning options.")
            }
            runDryRunReceiptVerification(
                receiptPath = receiptToVerifyJson,
                expectedProducerSha256 = expectedProducerSha256,
                expectedSdkLockEntries = expectedSdkLocks,
                expectedSdkLockMapFile = expectedSdkLockMap,
                strictReplayCheck = strictReplayCheck,
                bundlePath = bundleToVerify,
                exportBundlePath = exportBundle,
                echoOut = { echo(it) },
                echoErr = { echo(it, err = true) }
            )
            return
        }
        if (strictReplayCheck || exportBundle != null) {
            throw UsageError("--strict-replay-check and --export-bundle require --verify-receipt.")
        }
        if (expectedSdkLocks.isNotEmpty() || expectedSdkLockMap != null) {
            throw UsageError("--expected-sdk-lock and --expected-sdk-lock-map require --verify-receipt or --verify-bundle.")
        }
        if (receiptToVerify != null) {
            if (hasExecOrPlanOptions || jsonOutput) {
                throw UsageError("--verify-multihop-receipt cannot be combined with composition execution or planning options.")
            }
            val verified = migrationUsage { MultiHopComposer.verifyReceipt(receiptToVerify, expectedProducerSha256) }
            echo("Verified multi-hop receipt: ${verified.receiptPath}")
            echo("  Chain: ${verified.receipt.from} -> ${verified.receipt.to} (${verified.verifiedHops} hops)")
            echo("  Producer SHA-256: ${verified.receipt.producerSha256}")
            return
        }
        if (expectedProducerSha256 != null) {
            throw UsageError("--expected-producer-sha256 requires --verify-receipt, --verify-bundle, or --verify-multihop-receipt.")
        }
        val dryRunPlanMode = planJson || explainPlan
        if (planOut != null && !dryRunPlanMode) {
            throw UsageError("--plan-out requires --plan-json or --explain-plan.")
        }
        if (jsonOutput && !dryRunPlanMode) {
            throw UsageError("--json requires --explain-plan, --plan-json, --verify-receipt, or --verify-bundle.")
        }

        val explicitEdgeIds = edges?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
        if (dryRunPlanMode) {
            if (explicitEdgeIds == null && to == null) {
                throw UsageError("Specify --to (shortest adjacent chain) or --edges <id1,id2,...> with --plan-json / --explain-plan.")
            }
            val explicitFrom = from?.takeUnless { it == "auto" }?.let { migrationUsage { PlatformCoordinate.parse(it) } }
            val explicitTo = to?.let { migrationUsage { PlatformCoordinate.parse(it) } }
            var resolvedSource: PlatformCoordinate? = explicitFrom
            var inspectedRoot: Path? = null
            var inspectedEvidence: List<String> = emptyList()
            var inspectionError: String? = null
            val sourcePath = src
            if (sourcePath != null) {
                try {
                    val inspection = ProjectInspector.inspectMigrationSource(sourcePath)
                    inspectedRoot = inspection.root
                    inspectedEvidence = inspection.evidence
                    val expectedFrom = explicitFrom ?: explicitEdgeIds?.firstOrNull()?.let { id ->
                        MigrationRoutes.all.find { it.id == id }?.source
                    }
                    resolvedSource = inspection.resolve(expectedFrom)
                } catch (error: IllegalArgumentException) {
                    inspectedRoot = sourcePath.toAbsolutePath().normalize()
                    inspectionError = error.message ?: "Source inspection failed"
                }
            }
            val planReport = MultiHopComposer.planJson(
                MultiHopPlanRequest(
                    from = resolvedSource,
                    to = explicitTo,
                    explicitEdgeIds = explicitEdgeIds,
                    allowExperimental = experimental,
                    sourceDir = inspectedRoot,
                    sourceEvidence = inspectedEvidence,
                    sourceInspectionError = inspectionError,
                    sdkLockMapFile = sdkLockMap
                )
            )
            val rendered = MultiHopComposer.formatPlanJson(planReport)
            planOut?.let { target ->
                val normalizedOut = target.toAbsolutePath().normalize()
                if (inspectedRoot != null) {
                    val canonicalSrc = inspectedRoot.toRealPath()
                    var existing = normalizedOut
                    while (!Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
                        existing = existing.parent ?: break
                    }
                    val resolvedOut = existing.toRealPath().resolve(existing.relativize(normalizedOut))
                    if (resolvedOut.startsWith(canonicalSrc)) {
                        throw UsageError("--plan-out must not be inside the source project.")
                    }
                }
                normalizedOut.parent?.createDirectories()
                normalizedOut.writeText(rendered + "\n")
            }
            echo(rendered)
            if (!planReport.executable) {
                val summary = planReport.refusals.joinToString("; ") { "${it.code}: ${it.message}" }
                echo("Multi-hop plan refused (${planReport.refusals.size}): $summary", err = true)
                throw ProgramResult(1)
            }
            return
        }

        val sourcePath = src ?: throw UsageError("--src is required unless using --verify-receipt, --verify-multihop-receipt, --plan-json, or --explain-plan.")
        val hopRoot = intermediateRoot ?: throw UsageError("--intermediate-root is required for multi-hop composition.")
        if (explicitEdgeIds == null && to == null) {
            throw UsageError("Specify --to (shortest adjacent chain) or --edges <id1,id2,...>.")
        }

        val inspection = migrationUsage { ProjectInspector.inspectMigrationSource(sourcePath) }
        val explicitFrom = from?.takeUnless { it == "auto" }?.let { migrationUsage { PlatformCoordinate.parse(it) } }
        val explicitTo = to?.let { migrationUsage { PlatformCoordinate.parse(it) } }

        val plan = migrationUsage {
            if (explicitEdgeIds != null) {
                val tentative = MultiHopComposer.planExplicit(explicitEdgeIds, explicitFrom, explicitTo, experimental)
                val validatedSource = inspection.resolve(explicitFrom ?: tentative.source)
                MultiHopComposer.planExplicit(explicitEdgeIds, validatedSource, explicitTo ?: tentative.target, experimental)
            } else {
                val resolvedSource = inspection.resolve(explicitFrom)
                MultiHopComposer.planShortest(resolvedSource, requireNotNull(explicitTo), experimental)
            }
        }
        val candidates = migrationUsage { portCatalog?.let(PortCandidateCatalog::load) ?: PortCandidateCatalog.EMPTY }

        echo("===========================================")
        echo("  ${AppInfo.name} v${AppInfo.version} (Opt-In Multi-Hop Composer)")
        echo("  Chain: ${plan.source} -> ${plan.target} (${plan.steps.size} hops)")
        plan.steps.forEachIndexed { idx, edge -> echo("    ${idx + 1}. ${edge.id} [${edge.status}]") }
        echo("  Source: ${inspection.root}")
        echo("  Intermediate root: $hopRoot")
        if (out != null) echo("  Final output: $out")
        echo("===========================================")

        val outcome = try {
            migrationUsage {
                MultiHopComposer.execute(
                    MultiHopExecutionRequest(
                        sourceDir = inspection.root,
                        intermediateRoot = hopRoot,
                        plan = plan,
                        finalOutputDir = out,
                        receiptPath = receipt,
                        sdkLockMapFile = sdkLockMap,
                        producerJar = producerJar,
                        sourceEvidence = inspection.evidence,
                        offline = offline,
                        resolveDeps = resolveDeps,
                        addToolCredit = addToolCredit,
                        portCandidates = candidates
                    )
                )
            }
        } catch (failed: MultiHopExecutionException) {
            echo("Partial failure receipt written to: ${failed.receiptPath}")
            throw UsageError(failed.message ?: "Multi-hop composition failed")
        }

        echo("Multi-hop composition completed cleanly (${outcome.receipt.hops.size} hops).")
        echo("Final project: ${outcome.finalProjectDir}")
        echo("Receipt written to: ${outcome.receiptPath}")
    }
}
