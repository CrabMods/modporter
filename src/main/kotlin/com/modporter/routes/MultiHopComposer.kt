package com.modporter.routes

import com.modporter.AppInfo
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.PipelineResult
import com.modporter.core.pipeline.ProjectCopy
import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.PlatformProfile
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.report.ReportGenerator
import com.modporter.rules.RulePackDescriptor
import com.modporter.rules.RulePacks
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.charset.Charset
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat
import java.util.TreeMap
import java.util.zip.ZipFile
import kotlin.io.path.createDirectories
import kotlin.io.path.name
import kotlin.io.path.writeText
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

@Serializable
data class MultiHopAdjacencyProof(
    val kind: String,
    val fromStepIndex: Int? = null,
    val toStepIndex: Int? = null,
    val stepDelta: Int? = null,
    val sameVersionCrossLoader: Boolean = false,
    val valid: Boolean
)

/**
 * Authoritative Minecraft release step ladder (extends scripts/rules.py MINECRAFT_STEPS with 26.2).
 * Multi-hop composition may only chain registered single-hop edges that either step across adjacent
 * Minecraft releases (`|step(from) - step(to)| == 1`) or transition across loaders on the same
 * registered Minecraft release (`from.minecraft == to.minecraft && from.loader != to.loader`).
 */
object MinecraftVersionLadder {
    const val KIND_ADJACENT_VERSION_STEP = "ADJACENT_VERSION_STEP"
    const val KIND_SAME_VERSION_CROSS_LOADER = "SAME_VERSION_CROSS_LOADER"
    const val KIND_NON_ADJACENT_REFUSED = "NON_ADJACENT_REFUSED"

    val STEPS: List<Set<String>> = listOf(
        setOf("1.7.10"),
        setOf("1.8.9"),
        setOf("1.12.2"),
        setOf("1.16.5"),
        setOf("1.18.1", "1.18.2"),
        setOf("1.19.2"),
        setOf("1.20.1"),
        setOf("1.21.1"),
        setOf("26.1.2"),
        setOf("26.2")
    )

    private val stepByVersion: Map<String, Int> = buildMap {
        STEPS.forEachIndexed { index, versions ->
            for (version in versions) {
                put(version, index)
            }
        }
    }

    fun stepIndex(minecraftVersion: String): Int? = stepByVersion[minecraftVersion]

    fun proveAdjacency(from: PlatformCoordinate, to: PlatformCoordinate): MultiHopAdjacencyProof {
        val start = stepIndex(from.minecraft)
        val end = stepIndex(to.minecraft)
        if (start == null || end == null) {
            return MultiHopAdjacencyProof(
                kind = KIND_NON_ADJACENT_REFUSED,
                fromStepIndex = start,
                toStepIndex = end,
                stepDelta = null,
                sameVersionCrossLoader = false,
                valid = false
            )
        }
        val delta = end - start
        if (delta == 0) {
            val crossLoader = from.minecraft == to.minecraft && from.loader != to.loader
            return MultiHopAdjacencyProof(
                kind = if (crossLoader) KIND_SAME_VERSION_CROSS_LOADER else KIND_NON_ADJACENT_REFUSED,
                fromStepIndex = start,
                toStepIndex = end,
                stepDelta = 0,
                sameVersionCrossLoader = crossLoader,
                valid = crossLoader
            )
        }
        val adjacent = kotlin.math.abs(delta) == 1
        return MultiHopAdjacencyProof(
            kind = if (adjacent) KIND_ADJACENT_VERSION_STEP else KIND_NON_ADJACENT_REFUSED,
            fromStepIndex = start,
            toStepIndex = end,
            stepDelta = delta,
            sameVersionCrossLoader = false,
            valid = adjacent
        )
    }

    fun isAdjacent(from: PlatformCoordinate, to: PlatformCoordinate): Boolean =
        proveAdjacency(from, to).valid
}

/** Validated, cycle-free sequence of registered adjacent single-hop migration edges. */
data class MultiHopPlan(
    val source: PlatformCoordinate,
    val target: PlatformCoordinate,
    val steps: List<MigrationRoute>,
    val allowExperimental: Boolean = false
) {
    init {
        require(source != target) { "Source and target are identical: $source" }
        require(steps.size >= 2) {
            if (steps.size == 1) {
                "Multi-hop composition requires at least 2 hops; use standard single-hop 'modporter port' for ${steps.single().id}"
            } else {
                "Multi-hop plan must contain at least 2 registered adjacent single-hop edges"
            }
        }
        val visited = linkedSetOf(source)
        val seenEdges = linkedSetOf<String>()
        var current = source
        for (edge in steps) {
            require(edge.source == current) {
                "Discontiguous multi-hop edge '${edge.id}': expected source $current, got ${edge.source}"
            }
            require(MinecraftVersionLadder.isAdjacent(edge.source, edge.target)) {
                "Edge '${edge.id}' skips Minecraft versions (${edge.source} -> ${edge.target}); " +
                    "multi-hop composition requires registered adjacent single-hop edges"
            }
            require(edge.status != RouteStatus.PLANNED) {
                "Disabled/planned edge '${edge.id}' cannot execute in a multi-hop composition"
            }
            require(edge.status == RouteStatus.AVAILABLE || allowExperimental) {
                "Experimental edge '${edge.id}' (${edge.source} -> ${edge.target}) requires --experimental"
            }
            require(edge.rulePacks.isNotEmpty()) {
                "Edge '${edge.id}' declares no rule packs"
            }
            require(seenEdges.add(edge.id)) {
                "Cycle or repeated edge detected in multi-hop plan: '${edge.id}'"
            }
            require(visited.add(edge.target)) {
                "Cycle detected in multi-hop plan at coordinate ${edge.target}"
            }
            current = edge.target
        }
        require(current == target) {
            "Multi-hop plan ends at $current, expected target $target"
        }
    }
}

/** Explicit opt-in request for intermediate-artifact multi-hop composition. */
data class MultiHopExecutionRequest(
    val sourceDir: Path,
    val intermediateRoot: Path,
    val plan: MultiHopPlan,
    val finalOutputDir: Path? = null,
    val receiptPath: Path? = null,
    val sdkLockMapFile: Path? = null,
    val producerJar: Path? = null,
    val sourceEvidence: List<String> = emptyList(),
    val offline: Boolean = false,
    val resolveDeps: Boolean = true,
    val addToolCredit: Boolean = false,
    val portCandidates: PortCandidateCatalog = PortCandidateCatalog.EMPTY
)

data class MultiHopExecutionResult(
    val receipt: MultiHopReceipt,
    val receiptPath: Path,
    val finalProjectDir: Path
)

class MultiHopExecutionException(
    message: String,
    val receipt: MultiHopReceipt,
    val receiptPath: Path,
    cause: Throwable? = null
) : IllegalStateException(message, cause)

data class MultiHopVerificationResult(
    val receipt: MultiHopReceipt,
    val receiptPath: Path,
    val verifiedHops: Int
)

@Serializable
enum class MultiHopVerificationErrorCode {
    RECEIPT_NOT_FOUND_OR_SYMLINK,
    MALFORMED_RECEIPT_JSON,
    UNSUPPORTED_SCHEMA,
    INCOMPLETE_OR_FAILED_RECEIPT,
    PRODUCER_MISMATCH,
    SDK_LOCK_MISMATCH,
    PATH_TRAVERSAL_OR_ESCAPE,
    SYMLINK_REFUSED,
    MISSING_OR_EMPTY_DIRECTORY,
    DUPLICATE_OR_FORKED_HOP,
    BROKEN_CHAIN_LINK,
    PROVENANCE_CHAIN_INVALID,
    TAMPERED_INVENTORY,
    TAMPERED_ARTIFACT,
    INVALID_ROUTE_OR_LADDER,
    VERIFICATION_FAILED
}

@Serializable
data class MultiHopVerificationDiagnostic(
    val code: MultiHopVerificationErrorCode,
    val message: String,
    val hopIndex: Int? = null,
    val edgeId: String? = null
)

@Serializable
data class MultiHopVerificationReport(
    val schema: String = MultiHopComposer.VERIFICATION_SCHEMA,
    val dryRun: Boolean = true,
    val verified: Boolean,
    val receiptPath: String,
    val receiptSchema: String? = null,
    val from: String? = null,
    val to: String? = null,
    val hops: Int = 0,
    val producerSha256: String? = null,
    val sourceInventorySha256: String? = null,
    val finalOutputInventorySha256: String? = null,
    val finalHopProvenanceSha256: String? = null,
    val merkleRootSha256: String? = null,
    val chainReopenChecked: Boolean = false,
    val expectedSdkLockCount: Int = 0,
    val strictReplayChecked: Boolean = false,
    val distinctHopTreesVerified: Boolean = false,
    val distinctHopReportsVerified: Boolean = false,
    val bundleVerified: Boolean = false,
    val bundlePath: String? = null,
    val bundleDigestSha256: String? = null,
    val diagnostics: List<MultiHopVerificationDiagnostic> = emptyList()
)

@Serializable
data class MultiHopBundleHopEntry(
    val crossLoader: Boolean,
    val edgeId: String,
    val from: String,
    val hopIndex: Int,
    val hopProvenanceSha256: String,
    val inputDir: String,
    val inputInventorySha256: String,
    val outputDir: String,
    val outputInventorySha256: String,
    val previousHopProvenanceSha256: String,
    val reportPath: String,
    val reportSha256: String,
    val ruleReportPath: String,
    val ruleReportSha256: String,
    val sdkLockSha256: String?,
    val to: String
)

@Serializable
private data class BundleDigestPayload(
    val allowExperimental: Boolean,
    val distinctHopTreeCount: Int,
    val distinctReportCount: Int,
    val distinctRuleReportCount: Int,
    val finalOutputInventorySha256: String,
    val from: String,
    val hops: List<MultiHopBundleHopEntry>,
    val hopsCount: Int,
    val merkleRootSha256: String,
    val plannedEdges: List<String>,
    val producerSha256: String,
    val receiptPath: String,
    val receiptSchema: String,
    val receiptSha256: String,
    val schema: String,
    val sourceInventorySha256: String,
    val to: String
)

@Serializable
data class MultiHopReceiptBundle(
    val schema: String = MultiHopComposer.BUNDLE_SCHEMA,
    val receiptSchema: String = MultiHopComposer.RECEIPT_SCHEMA,
    val receiptPath: String,
    val receiptSha256: String,
    val from: String,
    val to: String,
    val allowExperimental: Boolean,
    val plannedEdges: List<String>,
    val hopsCount: Int,
    val producerSha256: String,
    val sourceInventorySha256: String,
    val finalOutputInventorySha256: String,
    val merkleRootSha256: String,
    val distinctHopTreeCount: Int,
    val distinctReportCount: Int,
    val distinctRuleReportCount: Int,
    val hops: List<MultiHopBundleHopEntry>,
    val bundleDigestSha256: String
)

data class MultiHopBundleExportResult(
    val bundle: MultiHopReceiptBundle,
    val bundlePath: Path,
    val verification: MultiHopVerificationResult
)

class MultiHopVerificationException(
    val code: MultiHopVerificationErrorCode,
    message: String,
    val hopIndex: Int? = null,
    val edgeId: String? = null,
    cause: Throwable? = null
) : IllegalArgumentException(message, cause)

@Serializable
data class MultiHopReceipt(
    val schema: String = MultiHopComposer.RECEIPT_SCHEMA,
    val status: String,
    val from: String,
    val to: String,
    val allowExperimental: Boolean,
    val plannedEdges: List<String>,
    val sourceDir: String,
    val sourceInventorySha256: String,
    val intermediateRoot: String,
    val finalOutputDir: String? = null,
    val finalOutputInventorySha256: String? = null,
    val producerVersion: String,
    val producerSha256: String,
    val producerJarPath: String? = null,
    val failedAtHopIndex: Int? = null,
    val failureReason: String? = null,
    val hops: List<MultiHopRecord>
)

@Serializable
data class MultiHopRecord(
    val hopIndex: Int,
    val edgeId: String,
    val from: String,
    val to: String,
    val routeStatus: String,
    val validationProfile: String,
    val rulePackRevisions: Map<String, Int>,
    val producerSha256: String? = null,
    val sdkLockPath: String? = null,
    val sdkLockSha256: String? = null,
    val inputDir: String,
    val outputDir: String,
    val inputInventorySha256: String,
    val outputInventorySha256: String,
    val previousHopProvenanceSha256: String? = null,
    val hopProvenanceSha256: String? = null,
    val reportPath: String,
    val reportSha256: String,
    val ruleReportPath: String,
    val ruleReportSha256: String,
    val errorCount: Int,
    val refusalCount: Int,
    val skippedCount: Int,
    val changeCount: Int,
    val status: String
)

@Serializable
private data class HopProvenancePayload(
    val edgeId: String,
    val from: String,
    val hopIndex: Int,
    val inputInventorySha256: String,
    val outputInventorySha256: String,
    val previousHopProvenanceSha256: String,
    val producerSha256: String,
    val rulePackRevisions: Map<String, Int>,
    val sdkLockSha256: String?,
    val to: String
)

@Serializable
enum class MultiHopRefusalCode {
    IDENTICAL_ENDPOINTS,
    SINGLE_HOP_ONLY,
    NO_REGISTERED_PATH,
    UNREGISTERED_EDGE,
    DISCONTIGUOUS_CHAIN,
    VERSION_SKIP_REJECTED,
    CYCLE_DETECTED,
    PLANNED_EDGE_DISABLED,
    EXPERIMENTAL_FLAG_REQUIRED,
    MISSING_SDK_LOCK_MAP,
    MISSING_SDK_LOCK_ENTRY,
    INVALID_SDK_LOCK,
    UNEXPECTED_SDK_LOCK,
    SOURCE_INSPECTION_CONFLICT
}

@Serializable
data class MultiHopPlanRefusal(
    val code: MultiHopRefusalCode,
    val message: String,
    val edgeId: String? = null
)

@Serializable
data class MultiHopPlanHop(
    val hopIndex: Int,
    val edgeId: String,
    val routeId: String = edgeId,
    val from: String,
    val to: String,
    val routeStatus: String,
    val componentStatus: String = MultiHopComposer.componentStatusFor(routeStatus),
    val validationProfile: String,
    val rulePackRevisions: Map<String, Int>,
    val requiresSdkPair: Boolean,
    val sdkLockKey: String? = null,
    val sdkLockStatus: String,
    val adjacencyProof: MultiHopAdjacencyProof,
    val fromLoader: String,
    val toLoader: String,
    val crossLoader: Boolean,
    val fromMappingMode: String,
    val toMappingMode: String,
    val mappingChanged: Boolean,
    val fromJavaRelease: Int,
    val toJavaRelease: Int,
    val javaChanged: Boolean
)

@Serializable
data class MultiHopTransitionSummary(
    val hopIndex: Int,
    val edgeId: String,
    val from: String,
    val to: String,
    val changed: Boolean
)

@Serializable
data class MultiHopPlanReport(
    val schema: String = MultiHopComposer.PLAN_SCHEMA,
    val dryRun: Boolean = true,
    val executable: Boolean,
    val requestedFrom: String? = null,
    val requestedTo: String? = null,
    val requestedEdges: List<String>? = null,
    val resolvedFrom: String? = null,
    val resolvedTo: String? = null,
    val allowExperimental: Boolean,
    val sourceDir: String? = null,
    val sourceEvidence: List<String> = emptyList(),
    val hops: List<MultiHopPlanHop>,
    val requiredSdkLockKeys: List<String>,
    val loaderTransitions: List<MultiHopTransitionSummary>,
    val mappingTransitions: List<MultiHopTransitionSummary>,
    val javaTransitions: List<MultiHopTransitionSummary>,
    val refusals: List<MultiHopPlanRefusal>
)

data class MultiHopPlanRequest(
    val from: PlatformCoordinate? = null,
    val to: PlatformCoordinate? = null,
    val explicitEdgeIds: List<String>? = null,
    val allowExperimental: Boolean = false,
    val sourceDir: Path? = null,
    val sourceEvidence: List<String> = emptyList(),
    val sourceInspectionError: String? = null,
    val sdkLockMapFile: Path? = null
)

/** Loads and validates a `--sdk-lock-map <locks.json>` mapping `<route-id> -> <sdk-lock.json>`. */
object SdkLockMap {
    private val json = Json { ignoreUnknownKeys = false }

    fun load(mapFile: Path, validRouteIds: Set<String>): Map<String, Path> {
        if (Files.isSymbolicLink(mapFile)) {
            throw MultiHopVerificationException(
                MultiHopVerificationErrorCode.SYMLINK_REFUSED,
                "SDK lock map symlink refused: $mapFile"
            )
        }
        require(Files.exists(mapFile, LinkOption.NOFOLLOW_LINKS) &&
            Files.isRegularFile(mapFile, LinkOption.NOFOLLOW_LINKS)) {
            "SDK lock map must be an existing regular file: $mapFile"
        }
        val realMap = mapFile.toRealPath()
        val baseDir = realMap.parent
        val parsed = try {
            json.decodeFromString<Map<String, String>>(Files.readString(realMap))
        } catch (error: Exception) {
            throw IllegalArgumentException("Invalid SDK lock map JSON ($mapFile): ${error.message}", error)
        }
        val resolved = linkedMapOf<String, Path>()
        for ((routeId, rawPath) in parsed) {
            require(routeId.isNotBlank()) { "SDK lock map contains a blank route ID" }
            require(routeId in validRouteIds) { "SDK lock map references unregistered route '$routeId'" }
            require(rawPath.isNotBlank()) { "SDK lock map path for route '$routeId' is blank" }
            val parsedPath = Path.of(rawPath)
            val candidate = (if (parsedPath.isAbsolute) parsedPath else baseDir.resolve(parsedPath)).normalize()
            if (Files.isSymbolicLink(candidate)) {
                throw MultiHopVerificationException(
                    MultiHopVerificationErrorCode.SYMLINK_REFUSED,
                    "SDK lock symlink refused for route '$routeId': $candidate",
                    edgeId = routeId
                )
            }
            require(Files.exists(candidate, LinkOption.NOFOLLOW_LINKS) &&
                Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)) {
                "SDK lock file for route '$routeId' does not exist or is not a regular file: $candidate"
            }
            resolved[routeId] = candidate.toRealPath()
        }
        return resolved
    }
}

/**
 * Explicit, opt-in multi-hop intermediate-artifact composition executor and receipt verifier.
 * Single-hop execution in [MigrationEngine] remains completely unchanged.
 */
object MultiHopComposer {
    const val RECEIPT_SCHEMA = "modporter.multihop-receipt.v1"
    const val PLAN_SCHEMA = "modporter.multihop-plan.v1"
    const val VERIFICATION_SCHEMA = "modporter.multihop-verification.v1"
    const val BUNDLE_SCHEMA = "modporter.multihop-bundle.v1"
    const val STATUS_COMPLETED = "COMPLETED"
    const val STATUS_FAILED = "FAILED"
    const val HOP_STATUS_PASSED = "PASSED"
    const val HOP_STATUS_FAILED = "FAILED"
    const val SDK_STATUS_NOT_REQUIRED = "NOT_REQUIRED"
    const val SDK_STATUS_VERIFIED = "VERIFIED"
    const val SDK_STATUS_MISSING = "MISSING"
    const val SDK_STATUS_INVALID = "INVALID"
    const val SDK_STATUS_UNEXPECTED = "UNEXPECTED"
    const val COMPONENT_STATUS_STABLE = "STABLE"
    const val COMPONENT_STATUS_EXPERIMENTAL = "EXPERIMENTAL"
    const val COMPONENT_STATUS_PLANNED = "PLANNED"

    fun componentStatusFor(routeStatus: String): String = when (routeStatus) {
        RouteStatus.AVAILABLE.name -> COMPONENT_STATUS_STABLE
        RouteStatus.EXPERIMENTAL.name -> COMPONENT_STATUS_EXPERIMENTAL
        RouteStatus.PLANNED.name -> COMPONENT_STATUS_PLANNED
        else -> routeStatus
    }

    private val SHA256_REGEX = Regex("[a-f0-9]{64}")
    private val ZERO_SHA256 = "0".repeat(64)
    private val PROJECT_COPY_GENERATED_DIRS = setOf(
        ".git", ".gradle", "build", "out", "run", "run-client", "run-server", "runs"
    )
    private val compactJson = Json { prettyPrint = false; encodeDefaults = true }
    internal val prettyJson = Json { prettyPrint = true; encodeDefaults = true }
    private val strictJson = Json { ignoreUnknownKeys = false; isLenient = false }

    private val PLAN_ROOT_KEYS = setOf(
        "schema", "dryRun", "executable", "requestedFrom", "requestedTo", "requestedEdges",
        "resolvedFrom", "resolvedTo", "allowExperimental", "sourceDir", "sourceEvidence",
        "hops", "requiredSdkLockKeys", "loaderTransitions", "mappingTransitions",
        "javaTransitions", "refusals"
    )
    private val PLAN_HOP_KEYS = setOf(
        "hopIndex", "edgeId", "routeId", "from", "to", "routeStatus", "componentStatus",
        "validationProfile", "rulePackRevisions", "requiresSdkPair", "sdkLockKey",
        "sdkLockStatus", "adjacencyProof", "fromLoader", "toLoader", "crossLoader",
        "fromMappingMode", "toMappingMode", "mappingChanged", "fromJavaRelease",
        "toJavaRelease", "javaChanged"
    )
    private val PLAN_ADJACENCY_KEYS = setOf(
        "kind", "fromStepIndex", "toStepIndex", "stepDelta", "sameVersionCrossLoader", "valid"
    )
    private val PLAN_TRANSITION_KEYS = setOf("hopIndex", "edgeId", "from", "to", "changed")
    private val PLAN_REFUSAL_KEYS = setOf("code", "message", "edgeId")
    private val RECEIPT_ROOT_KEYS = setOf(
        "schema", "status", "from", "to", "allowExperimental", "plannedEdges", "sourceDir",
        "sourceInventorySha256", "intermediateRoot", "finalOutputDir", "finalOutputInventorySha256",
        "producerVersion", "producerSha256", "producerJarPath", "failedAtHopIndex",
        "failureReason", "hops"
    )
    private val RECEIPT_HOP_KEYS = setOf(
        "hopIndex", "edgeId", "from", "to", "routeStatus", "validationProfile",
        "rulePackRevisions", "producerSha256", "sdkLockPath", "sdkLockSha256", "inputDir",
        "outputDir", "inputInventorySha256", "outputInventorySha256",
        "previousHopProvenanceSha256", "hopProvenanceSha256", "reportPath", "reportSha256",
        "ruleReportPath", "ruleReportSha256", "errorCount", "refusalCount", "skippedCount",
        "changeCount", "status"
    )
    private val BUNDLE_ROOT_KEYS = setOf(
        "schema", "receiptSchema", "receiptPath", "receiptSha256", "from", "to",
        "allowExperimental", "plannedEdges", "hopsCount", "producerSha256",
        "sourceInventorySha256", "finalOutputInventorySha256", "merkleRootSha256",
        "distinctHopTreeCount", "distinctReportCount", "distinctRuleReportCount", "hops",
        "bundleDigestSha256"
    )
    private val BUNDLE_HOP_KEYS = setOf(
        "crossLoader", "edgeId", "from", "hopIndex", "hopProvenanceSha256", "inputDir",
        "inputInventorySha256", "outputDir", "outputInventorySha256",
        "previousHopProvenanceSha256", "reportPath", "reportSha256", "ruleReportPath",
        "ruleReportSha256", "sdkLockSha256", "to"
    )
    private val VALID_LOADERS = setOf("forge", "neoforge", "fabric")
    private val VALID_SDK_STATUSES = setOf(
        SDK_STATUS_NOT_REQUIRED, SDK_STATUS_VERIFIED, SDK_STATUS_MISSING,
        SDK_STATUS_INVALID, SDK_STATUS_UNEXPECTED
    )
    private val VALID_ADJACENCY_KINDS = setOf(
        MinecraftVersionLadder.KIND_ADJACENT_VERSION_STEP,
        MinecraftVersionLadder.KIND_SAME_VERSION_CROSS_LOADER,
        MinecraftVersionLadder.KIND_NON_ADJACENT_REFUSED
    )

    private val defaultRunner: MultiHopRunner
        get() = MultiHopRunner(
            registeredRoutes = MigrationRoutes.all,
            profileLookup = PlatformProfiles::get,
            rulePackLookup = RulePacks::descriptor,
            sdkResolver = SdkPair::resolve,
            hopContextFactory = { edge, evidence, allowExperimental ->
                MigrationEngine.context(MigrationPlan(edge.source, edge.target, listOf(edge)), evidence, allowExperimental)
            },
            hopExecutor = { projectDir, context, options ->
                MigrationEngine.run(projectDir, context, options, dryRun = false, confidence = Confidence.LOW)
            }
        )

    fun planShortest(
        source: PlatformCoordinate,
        target: PlatformCoordinate,
        allowExperimental: Boolean = false
    ): MultiHopPlan = defaultRunner.planShortest(source, target, allowExperimental)

    fun planExplicit(
        edgeIds: List<String>,
        source: PlatformCoordinate? = null,
        target: PlatformCoordinate? = null,
        allowExperimental: Boolean = false
    ): MultiHopPlan = defaultRunner.planExplicit(edgeIds, source, target, allowExperimental)

    fun plan(
        from: PlatformCoordinate,
        to: PlatformCoordinate,
        allowExperimental: Boolean = false,
        sdkLockMapFile: Path? = null
    ): MultiHopPlanReport = defaultRunner.buildPlanReport(
        MultiHopPlanRequest(
            from = from,
            to = to,
            allowExperimental = allowExperimental,
            sdkLockMapFile = sdkLockMapFile
        )
    )

    fun plan(
        from: String,
        to: String,
        allowExperimental: Boolean = false,
        sdkLockMapFile: Path? = null
    ): MultiHopPlanReport = plan(
        PlatformCoordinate.parse(from),
        PlatformCoordinate.parse(to),
        allowExperimental,
        sdkLockMapFile
    )

    fun planJson(request: MultiHopPlanRequest): MultiHopPlanReport =
        defaultRunner.buildPlanReport(request)

    fun formatPlanJson(report: MultiHopPlanReport): String {
        validatePlanReportSchema(report)
        return prettyJson.encodeToString(MultiHopPlanReport.serializer(), report)
    }

    /**
     * Validates a raw `modporter.multihop-plan.v1` JSON string against `docs/schemas/multihop-plan.v1.schema.json`
     * (exact key sets, types, enums, and cross-field semantic invariants), matching Python's `validate_explain_plan_json`.
     */
    fun validatePlanJsonSchema(rawJson: String): MultiHopPlanReport {
        val element = try {
            strictJson.parseToJsonElement(rawJson)
        } catch (error: Exception) {
            throw IllegalArgumentException("Malformed multi-hop plan JSON: ${error.message}", error)
        }
        val root = element as? JsonObject
            ?: throw IllegalArgumentException("Multi-hop plan JSON root must be an object")
        require(root.keys == PLAN_ROOT_KEYS) {
            val missing = (PLAN_ROOT_KEYS - root.keys).sorted()
            val extra = (root.keys - PLAN_ROOT_KEYS).sorted()
            "Multi-hop plan JSON root keys violate modporter.multihop-plan.v1 schema (missing=$missing, extra=$extra)"
        }
        val schemaPrim = root["schema"] as? JsonPrimitive
        require(schemaPrim != null && schemaPrim.isString && schemaPrim.content == PLAN_SCHEMA) {
            "Multi-hop plan schema must be '$PLAN_SCHEMA'"
        }
        val dryRunPrim = root["dryRun"] as? JsonPrimitive
        require(dryRunPrim != null && !dryRunPrim.isString && dryRunPrim.booleanOrNull == true) {
            "Multi-hop plan dryRun must be boolean true"
        }
        val execPrim = root["executable"] as? JsonPrimitive
        require(execPrim != null && !execPrim.isString && execPrim.booleanOrNull != null) {
            "Multi-hop plan executable must be a boolean"
        }
        val expPrim = root["allowExperimental"] as? JsonPrimitive
        require(expPrim != null && !expPrim.isString && expPrim.booleanOrNull != null) {
            "Multi-hop plan allowExperimental must be a boolean"
        }

        val hopsArr = root["hops"] as? JsonArray
            ?: throw IllegalArgumentException("Multi-hop plan hops must be an array")
        for ((idx, hopElem) in hopsArr.withIndex()) {
            val hopObj = hopElem as? JsonObject
                ?: throw IllegalArgumentException("Multi-hop plan hops[$idx] must be an object")
            require(hopObj.keys == PLAN_HOP_KEYS) {
                val missing = (PLAN_HOP_KEYS - hopObj.keys).sorted()
                val extra = (hopObj.keys - PLAN_HOP_KEYS).sorted()
                "Multi-hop plan hops[$idx] keys violate schema (missing=$missing, extra=$extra)"
            }
            val adjObj = hopObj["adjacencyProof"] as? JsonObject
                ?: throw IllegalArgumentException("Multi-hop plan hops[$idx].adjacencyProof must be an object")
            require(adjObj.keys == PLAN_ADJACENCY_KEYS) {
                val missing = (PLAN_ADJACENCY_KEYS - adjObj.keys).sorted()
                val extra = (adjObj.keys - PLAN_ADJACENCY_KEYS).sorted()
                "Multi-hop plan hops[$idx].adjacencyProof keys violate schema (missing=$missing, extra=$extra)"
            }
            val revObj = hopObj["rulePackRevisions"] as? JsonObject
                ?: throw IllegalArgumentException("Multi-hop plan hops[$idx].rulePackRevisions must be an object")
            for ((packId, revElem) in revObj) {
                val revPrim = revElem as? JsonPrimitive
                val revVal = revPrim?.takeIf { !it.isString }?.intOrNull
                require(revVal != null && revVal >= 1) {
                    "Multi-hop plan hops[$idx].rulePackRevisions['$packId'] must be an integer >= 1"
                }
            }
        }
        for (listKey in listOf("loaderTransitions", "mappingTransitions", "javaTransitions")) {
            val arr = root[listKey] as? JsonArray
                ?: throw IllegalArgumentException("Multi-hop plan $listKey must be an array")
            for ((idx, item) in arr.withIndex()) {
                val obj = item as? JsonObject
                    ?: throw IllegalArgumentException("Multi-hop plan $listKey[$idx] must be an object")
                require(obj.keys == PLAN_TRANSITION_KEYS) {
                    val missing = (PLAN_TRANSITION_KEYS - obj.keys).sorted()
                    val extra = (obj.keys - PLAN_TRANSITION_KEYS).sorted()
                    "Multi-hop plan $listKey[$idx] keys violate schema (missing=$missing, extra=$extra)"
                }
            }
        }
        val refArr = root["refusals"] as? JsonArray
            ?: throw IllegalArgumentException("Multi-hop plan refusals must be an array")
        for ((idx, item) in refArr.withIndex()) {
            val obj = item as? JsonObject
                ?: throw IllegalArgumentException("Multi-hop plan refusals[$idx] must be an object")
            require(obj.keys == PLAN_REFUSAL_KEYS) {
                val missing = (PLAN_REFUSAL_KEYS - obj.keys).sorted()
                val extra = (obj.keys - PLAN_REFUSAL_KEYS).sorted()
                "Multi-hop plan refusals[$idx] keys violate schema (missing=$missing, extra=$extra)"
            }
            val edgeElem = obj["edgeId"]
            require(edgeElem is JsonNull || (edgeElem is JsonPrimitive && edgeElem.isString)) {
                "Multi-hop plan refusals[$idx].edgeId must be string or null"
            }
        }

        val decoded = try {
            strictJson.decodeFromString(MultiHopPlanReport.serializer(), rawJson)
        } catch (error: Exception) {
            throw IllegalArgumentException("Multi-hop plan JSON violates modporter.multihop-plan.v1 schema: ${error.message}", error)
        }
        validatePlanReportSchema(decoded)
        return decoded
    }

    fun validatePlanReportSchema(report: MultiHopPlanReport) {
        require(report.schema == PLAN_SCHEMA) { "Invalid plan schema: '${report.schema}' (expected '$PLAN_SCHEMA')" }
        require(report.dryRun) { "Multi-hop plan report must have dryRun=true" }
        val expectedExecutable = report.refusals.isEmpty() && report.hops.size >= 2
        require(report.executable == expectedExecutable) {
            "Multi-hop plan executable=${report.executable} disagrees with refusals=${report.refusals.size}, hops=${report.hops.size}"
        }
        require(report.loaderTransitions.size == report.hops.size &&
            report.mappingTransitions.size == report.hops.size &&
            report.javaTransitions.size == report.hops.size) {
            "Transition arrays must match hops length (${report.hops.size})"
        }
        val expectedSdkKeys = report.hops.filter { it.requiresSdkPair }.map { it.edgeId }
        require(report.requiredSdkLockKeys == expectedSdkKeys) {
            "requiredSdkLockKeys (${report.requiredSdkLockKeys}) disagrees with hops ($expectedSdkKeys)"
        }
        for ((idx, hop) in report.hops.withIndex()) {
            val expectedIndex = idx + 1
            require(hop.hopIndex == expectedIndex) { "Non-consecutive plan hopIndex at $idx: ${hop.hopIndex}" }
            require(hop.edgeId.isNotBlank() && hop.routeId == hop.edgeId) {
                "Plan hop $expectedIndex routeId ('${hop.routeId}') must equal non-blank edgeId ('${hop.edgeId}')"
            }
            val parsedFrom = PlatformCoordinate.parse(hop.from)
            val parsedTo = PlatformCoordinate.parse(hop.to)
            require(hop.fromLoader in VALID_LOADERS && hop.toLoader in VALID_LOADERS) {
                "Plan hop $expectedIndex has invalid loader(s): ${hop.fromLoader} -> ${hop.toLoader}"
            }
            require(hop.fromLoader == parsedFrom.loader && hop.toLoader == parsedTo.loader) {
                "Plan hop $expectedIndex loader fields disagree with coordinates"
            }
            require(hop.crossLoader == (hop.fromLoader != hop.toLoader)) {
                "Plan hop $expectedIndex crossLoader flag disagrees with loaders"
            }
            require(hop.routeStatus in setOf(RouteStatus.AVAILABLE.name, RouteStatus.EXPERIMENTAL.name, RouteStatus.PLANNED.name)) {
                "Plan hop $expectedIndex invalid routeStatus: '${hop.routeStatus}'"
            }
            require(hop.componentStatus == componentStatusFor(hop.routeStatus)) {
                "Plan hop $expectedIndex componentStatus ('${hop.componentStatus}') disagrees with routeStatus ('${hop.routeStatus}')"
            }
            require(hop.sdkLockStatus in VALID_SDK_STATUSES) {
                "Plan hop $expectedIndex invalid sdkLockStatus: '${hop.sdkLockStatus}'"
            }
            require(hop.sdkLockKey == (if (hop.requiresSdkPair) hop.edgeId else null)) {
                "Plan hop $expectedIndex sdkLockKey disagrees with requiresSdkPair=${hop.requiresSdkPair}"
            }
            val proof = hop.adjacencyProof
            require(proof.kind in VALID_ADJACENCY_KINDS) {
                "Plan hop $expectedIndex invalid adjacencyProof.kind: '${proof.kind}'"
            }
            require(proof.valid == (proof.kind != MinecraftVersionLadder.KIND_NON_ADJACENT_REFUSED)) {
                "Plan hop $expectedIndex adjacencyProof.valid disagrees with kind '${proof.kind}'"
            }
            require(proof.sameVersionCrossLoader == (proof.kind == MinecraftVersionLadder.KIND_SAME_VERSION_CROSS_LOADER)) {
                "Plan hop $expectedIndex adjacencyProof.sameVersionCrossLoader disagrees with kind '${proof.kind}'"
            }
            require(hop.fromMappingMode.isNotBlank() && hop.toMappingMode.isNotBlank() &&
                hop.mappingChanged == (hop.fromMappingMode != hop.toMappingMode)) {
                "Plan hop $expectedIndex mapping transition inconsistent"
            }
            require(hop.fromJavaRelease >= 8 && hop.toJavaRelease >= 8 &&
                hop.javaChanged == (hop.fromJavaRelease != hop.toJavaRelease)) {
                "Plan hop $expectedIndex Java release transition inconsistent"
            }
            val lt = report.loaderTransitions[idx]
            val mt = report.mappingTransitions[idx]
            val jt = report.javaTransitions[idx]
            require(lt.hopIndex == expectedIndex && lt.edgeId == hop.edgeId &&
                lt.from == hop.fromLoader && lt.to == hop.toLoader && lt.changed == hop.crossLoader) {
                "loaderTransitions[$idx] disagrees with hop $expectedIndex"
            }
            require(mt.hopIndex == expectedIndex && mt.edgeId == hop.edgeId &&
                mt.from == hop.fromMappingMode && mt.to == hop.toMappingMode && mt.changed == hop.mappingChanged) {
                "mappingTransitions[$idx] disagrees with hop $expectedIndex"
            }
            require(jt.hopIndex == expectedIndex && jt.edgeId == hop.edgeId &&
                jt.from == hop.fromJavaRelease.toString() && jt.to == hop.toJavaRelease.toString() && jt.changed == hop.javaChanged) {
                "javaTransitions[$idx] disagrees with hop $expectedIndex"
            }
        }
        for ((idx, refusal) in report.refusals.withIndex()) {
            require(refusal.message.isNotBlank()) { "Plan refusal[$idx] message must not be blank" }
        }
    }

    /**
     * Validates a raw `modporter.multihop-receipt.v1` JSON string against `docs/schemas/multihop-receipt.v1.schema.json`
     * (exact key sets with `additionalProperties: false`, raw JSON types, enums, and status invariants).
     */
    fun validateReceiptJsonSchema(rawJson: String): MultiHopReceipt {
        val element = try {
            strictJson.parseToJsonElement(rawJson)
        } catch (error: Exception) {
            throw IllegalArgumentException("Malformed multi-hop receipt JSON: ${error.message}", error)
        }
        val root = element as? JsonObject
            ?: throw IllegalArgumentException("Multi-hop receipt JSON root must be an object")
        require(root.keys == RECEIPT_ROOT_KEYS) {
            val missing = (RECEIPT_ROOT_KEYS - root.keys).sorted()
            val extra = (root.keys - RECEIPT_ROOT_KEYS).sorted()
            "Multi-hop receipt JSON root keys violate modporter.multihop-receipt.v1 schema (missing=$missing, extra=$extra)"
        }
        val schemaPrim = root["schema"] as? JsonPrimitive
        require(schemaPrim != null && schemaPrim.isString && schemaPrim.content == RECEIPT_SCHEMA) {
            "Multi-hop receipt schema must be '$RECEIPT_SCHEMA'"
        }
        val expPrim = root["allowExperimental"] as? JsonPrimitive
        require(expPrim != null && !expPrim.isString && expPrim.booleanOrNull != null) {
            "Multi-hop receipt allowExperimental must be a boolean"
        }
        val hopsArr = root["hops"] as? JsonArray
            ?: throw IllegalArgumentException("Multi-hop receipt hops must be an array")
        require(hopsArr.isNotEmpty()) { "Multi-hop receipt hops must contain at least 1 hop" }
        for ((idx, hopElem) in hopsArr.withIndex()) {
            val hopObj = hopElem as? JsonObject
                ?: throw IllegalArgumentException("Multi-hop receipt hops[$idx] must be an object")
            require(hopObj.keys == RECEIPT_HOP_KEYS) {
                val missing = (RECEIPT_HOP_KEYS - hopObj.keys).sorted()
                val extra = (hopObj.keys - RECEIPT_HOP_KEYS).sorted()
                "Multi-hop receipt hops[$idx] keys violate schema (missing=$missing, extra=$extra)"
            }
            val revObj = hopObj["rulePackRevisions"] as? JsonObject
                ?: throw IllegalArgumentException("Multi-hop receipt hops[$idx].rulePackRevisions must be an object")
            require(revObj.isNotEmpty()) { "Multi-hop receipt hops[$idx].rulePackRevisions must not be empty" }
            for ((packId, revElem) in revObj) {
                val revPrim = revElem as? JsonPrimitive
                val revVal = revPrim?.takeIf { !it.isString }?.intOrNull
                require(revVal != null && revVal >= 1) {
                    "Multi-hop receipt hops[$idx].rulePackRevisions['$packId'] must be an integer >= 1"
                }
            }
            for (countKey in listOf("hopIndex", "errorCount", "refusalCount", "skippedCount", "changeCount")) {
                val prim = hopObj[countKey] as? JsonPrimitive
                val intVal = prim?.takeIf { !it.isString }?.intOrNull
                require(intVal != null && (if (countKey == "hopIndex") intVal >= 1 else intVal >= 0)) {
                    "Multi-hop receipt hops[$idx].$countKey must be a valid integer"
                }
            }
        }

        val decoded = try {
            strictJson.decodeFromString(MultiHopReceipt.serializer(), rawJson)
        } catch (error: Exception) {
            throw IllegalArgumentException("Multi-hop receipt JSON violates modporter.multihop-receipt.v1 schema: ${error.message}", error)
        }
        require(decoded.status == STATUS_COMPLETED || decoded.status == STATUS_FAILED) {
            "Multi-hop receipt status must be COMPLETED or FAILED: '${decoded.status}'"
        }
        PlatformCoordinate.parse(decoded.from)
        PlatformCoordinate.parse(decoded.to)
        require(decoded.plannedEdges.size >= 2 && decoded.plannedEdges.all { it.isNotBlank() } &&
            decoded.plannedEdges.distinct().size == decoded.plannedEdges.size) {
            "Multi-hop receipt plannedEdges must have at least 2 unique non-blank edges"
        }
        require(decoded.sourceDir.isNotBlank() && decoded.intermediateRoot.isNotBlank() && decoded.producerVersion.isNotBlank()) {
            "Multi-hop receipt sourceDir, intermediateRoot, and producerVersion must be non-blank"
        }
        requireValidSha256(decoded.sourceInventorySha256, "sourceInventorySha256")
        requireValidSha256(decoded.producerSha256, "producerSha256")
        if (decoded.finalOutputInventorySha256 != null) {
            requireValidSha256(decoded.finalOutputInventorySha256, "finalOutputInventorySha256")
        }
        if (decoded.status == STATUS_COMPLETED) {
            require(decoded.failedAtHopIndex == null && decoded.failureReason == null) {
                "COMPLETED multi-hop receipt must have null failedAtHopIndex and failureReason"
            }
            require(decoded.hops.size >= 2) { "COMPLETED multi-hop receipt must have at least 2 hops" }
        } else {
            require(decoded.failedAtHopIndex != null && decoded.failedAtHopIndex >= 1 && !decoded.failureReason.isNullOrBlank()) {
                "FAILED multi-hop receipt must record failedAtHopIndex >= 1 and non-blank failureReason"
            }
        }
        for ((idx, hop) in decoded.hops.withIndex()) {
            val expectedIdx = idx + 1
            require(hop.hopIndex == expectedIdx) { "Non-consecutive receipt hopIndex at $idx: ${hop.hopIndex}" }
            require(hop.edgeId.isNotBlank() && hop.validationProfile.isNotBlank()) {
                "Receipt hop $expectedIdx edgeId and validationProfile must be non-blank"
            }
            PlatformCoordinate.parse(hop.from)
            PlatformCoordinate.parse(hop.to)
            require(hop.routeStatus in setOf(RouteStatus.AVAILABLE.name, RouteStatus.EXPERIMENTAL.name, RouteStatus.PLANNED.name)) {
                "Receipt hop $expectedIdx invalid routeStatus: '${hop.routeStatus}'"
            }
            require(hop.status == HOP_STATUS_PASSED || hop.status == HOP_STATUS_FAILED) {
                "Receipt hop $expectedIdx invalid status: '${hop.status}'"
            }
            requireValidSha256(hop.inputInventorySha256, "hop[$expectedIdx].inputInventorySha256")
            requireValidSha256(hop.outputInventorySha256, "hop[$expectedIdx].outputInventorySha256")
            requireValidSha256(hop.reportSha256, "hop[$expectedIdx].reportSha256")
            requireValidSha256(hop.ruleReportSha256, "hop[$expectedIdx].ruleReportSha256")
            hop.producerSha256?.let { requireValidSha256(it, "hop[$expectedIdx].producerSha256") }
            hop.sdkLockSha256?.let { requireValidSha256(it, "hop[$expectedIdx].sdkLockSha256") }
            hop.previousHopProvenanceSha256?.let { requireValidSha256(it, "hop[$expectedIdx].previousHopProvenanceSha256") }
            hop.hopProvenanceSha256?.let { requireValidSha256(it, "hop[$expectedIdx].hopProvenanceSha256") }
        }
        return decoded
    }

    /**
     * Validates a raw `modporter.multihop-bundle.v1` JSON string against `docs/schemas/multihop-bundle.v1.schema.json`
     * (exact key sets with `additionalProperties: false`, raw JSON types, digests, and hop consistency).
     */
    fun validateBundleJsonSchema(rawJson: String): MultiHopReceiptBundle {
        val element = try {
            strictJson.parseToJsonElement(rawJson)
        } catch (error: Exception) {
            throw IllegalArgumentException("Malformed multi-hop bundle JSON: ${error.message}", error)
        }
        val root = element as? JsonObject
            ?: throw IllegalArgumentException("Multi-hop bundle JSON root must be an object")
        require(root.keys == BUNDLE_ROOT_KEYS) {
            val missing = (BUNDLE_ROOT_KEYS - root.keys).sorted()
            val extra = (root.keys - BUNDLE_ROOT_KEYS).sorted()
            "Multi-hop bundle JSON root keys violate modporter.multihop-bundle.v1 schema (missing=$missing, extra=$extra)"
        }
        val schemaPrim = root["schema"] as? JsonPrimitive
        require(schemaPrim != null && schemaPrim.isString && schemaPrim.content == BUNDLE_SCHEMA) {
            "Multi-hop bundle schema must be '$BUNDLE_SCHEMA'"
        }
        val recSchemaPrim = root["receiptSchema"] as? JsonPrimitive
        require(recSchemaPrim != null && recSchemaPrim.isString && recSchemaPrim.content == RECEIPT_SCHEMA) {
            "Multi-hop bundle receiptSchema must be '$RECEIPT_SCHEMA'"
        }
        val expPrim = root["allowExperimental"] as? JsonPrimitive
        require(expPrim != null && !expPrim.isString && expPrim.booleanOrNull != null) {
            "Multi-hop bundle allowExperimental must be a boolean"
        }
        val hopsArr = root["hops"] as? JsonArray
            ?: throw IllegalArgumentException("Multi-hop bundle hops must be an array")
        require(hopsArr.size >= 2) { "Multi-hop bundle hops must contain at least 2 hops" }
        for ((idx, hopElem) in hopsArr.withIndex()) {
            val hopObj = hopElem as? JsonObject
                ?: throw IllegalArgumentException("Multi-hop bundle hops[$idx] must be an object")
            require(hopObj.keys == BUNDLE_HOP_KEYS) {
                val missing = (BUNDLE_HOP_KEYS - hopObj.keys).sorted()
                val extra = (hopObj.keys - BUNDLE_HOP_KEYS).sorted()
                "Multi-hop bundle hops[$idx] keys violate schema (missing=$missing, extra=$extra)"
            }
            val crossPrim = hopObj["crossLoader"] as? JsonPrimitive
            require(crossPrim != null && !crossPrim.isString && crossPrim.booleanOrNull != null) {
                "Multi-hop bundle hops[$idx].crossLoader must be a boolean"
            }
            val idxPrim = hopObj["hopIndex"] as? JsonPrimitive
            val idxVal = idxPrim?.takeIf { !it.isString }?.intOrNull
            require(idxVal != null && idxVal == idx + 1) {
                "Multi-hop bundle hops[$idx].hopIndex must be ${idx + 1}"
            }
        }

        val decoded = try {
            strictJson.decodeFromString(MultiHopReceiptBundle.serializer(), rawJson)
        } catch (error: Exception) {
            throw IllegalArgumentException("Multi-hop bundle JSON violates modporter.multihop-bundle.v1 schema: ${error.message}", error)
        }
        PlatformCoordinate.parse(decoded.from)
        PlatformCoordinate.parse(decoded.to)
        require(decoded.receiptPath.isNotBlank()) { "Multi-hop bundle receiptPath must be non-blank" }
        requireValidSha256(decoded.receiptSha256, "receiptSha256")
        requireValidSha256(decoded.producerSha256, "producerSha256")
        requireValidSha256(decoded.sourceInventorySha256, "sourceInventorySha256")
        requireValidSha256(decoded.finalOutputInventorySha256, "finalOutputInventorySha256")
        requireValidSha256(decoded.merkleRootSha256, "merkleRootSha256")
        requireValidSha256(decoded.bundleDigestSha256, "bundleDigestSha256")
        require(decoded.hopsCount == decoded.hops.size && decoded.hopsCount >= 2) {
            "Multi-hop bundle hopsCount (${decoded.hopsCount}) disagrees with hops (${decoded.hops.size})"
        }
        require(decoded.plannedEdges.size == decoded.hopsCount && decoded.plannedEdges.distinct().size == decoded.hopsCount) {
            "Multi-hop bundle plannedEdges must contain ${decoded.hopsCount} unique edges"
        }
        require(decoded.distinctHopTreeCount == decoded.hopsCount &&
            decoded.distinctReportCount == decoded.hopsCount &&
            decoded.distinctRuleReportCount == decoded.hopsCount) {
            "Multi-hop bundle distinct counts must equal hopsCount (${decoded.hopsCount})"
        }
        for ((idx, hop) in decoded.hops.withIndex()) {
            val expectedIdx = idx + 1
            val parsedFrom = PlatformCoordinate.parse(hop.from)
            val parsedTo = PlatformCoordinate.parse(hop.to)
            require(hop.edgeId.isNotBlank() && hop.edgeId == decoded.plannedEdges[idx]) {
                "Multi-hop bundle hop $expectedIdx edgeId disagrees with plannedEdges"
            }
            require(hop.crossLoader == (parsedFrom.loader != parsedTo.loader)) {
                "Multi-hop bundle hop $expectedIdx crossLoader disagrees with coordinates"
            }
            requireValidSha256(hop.inputInventorySha256, "hop[$expectedIdx].inputInventorySha256")
            requireValidSha256(hop.outputInventorySha256, "hop[$expectedIdx].outputInventorySha256")
            requireValidSha256(hop.previousHopProvenanceSha256, "hop[$expectedIdx].previousHopProvenanceSha256")
            requireValidSha256(hop.hopProvenanceSha256, "hop[$expectedIdx].hopProvenanceSha256")
            requireValidSha256(hop.reportSha256, "hop[$expectedIdx].reportSha256")
            requireValidSha256(hop.ruleReportSha256, "hop[$expectedIdx].ruleReportSha256")
            hop.sdkLockSha256?.let { requireValidSha256(it, "hop[$expectedIdx].sdkLockSha256") }
        }
        return decoded
    }

    fun execute(request: MultiHopExecutionRequest): MultiHopExecutionResult =
        defaultRunner.execute(request)

    fun verifyReceipt(
        receiptPath: Path,
        expectedProducerSha256: String? = null
    ): MultiHopVerificationResult = defaultRunner.verifyReceipt(receiptPath, expectedProducerSha256)

    fun verifyChainReopen(
        receiptPath: Path,
        expectedProducerSha256: String? = null,
        expectedSdkLockSha256ByEdge: Map<String, String> = emptyMap()
    ): MultiHopVerificationResult = defaultRunner.verifyChainReopen(
        receiptPath = receiptPath,
        expectedProducerSha256 = expectedProducerSha256,
        expectedSdkLockSha256ByEdge = expectedSdkLockSha256ByEdge
    )

    fun verifyReceiptReport(
        receiptPath: Path,
        expectedProducerSha256: String? = null,
        expectedSdkLockSha256ByEdge: Map<String, String> = emptyMap(),
        expectedSdkLockMapFile: Path? = null,
        strictReplayCheck: Boolean = false
    ): MultiHopVerificationReport = defaultRunner.verifyReceiptReport(
        receiptPath = receiptPath,
        expectedProducerSha256 = expectedProducerSha256,
        expectedSdkLockSha256ByEdge = expectedSdkLockSha256ByEdge,
        expectedSdkLockMapFile = expectedSdkLockMapFile,
        strictReplayCheck = strictReplayCheck
    )

    fun verifyStrictReplay(
        receiptPath: Path,
        expectedProducerSha256: String? = null,
        expectedSdkLockSha256ByEdge: Map<String, String> = emptyMap()
    ): MultiHopVerificationResult = defaultRunner.verifyStrictReplay(
        receiptPath = receiptPath,
        expectedProducerSha256 = expectedProducerSha256,
        expectedSdkLockSha256ByEdge = expectedSdkLockSha256ByEdge
    )

    fun exportReceiptBundle(
        receiptPath: Path,
        bundleOut: Path,
        expectedProducerSha256: String? = null,
        expectedSdkLockSha256ByEdge: Map<String, String> = emptyMap(),
        expectedSdkLockMapFile: Path? = null
    ): MultiHopBundleExportResult = defaultRunner.exportReceiptBundle(
        receiptPath = receiptPath,
        bundleOut = bundleOut,
        expectedProducerSha256 = expectedProducerSha256,
        expectedSdkLockSha256ByEdge = expectedSdkLockSha256ByEdge,
        expectedSdkLockMapFile = expectedSdkLockMapFile
    )

    fun verifyReceiptBundleReport(
        bundlePath: Path,
        expectedReceiptPath: Path? = null,
        expectedProducerSha256: String? = null,
        expectedSdkLockSha256ByEdge: Map<String, String> = emptyMap(),
        expectedSdkLockMapFile: Path? = null
    ): MultiHopVerificationReport = defaultRunner.verifyReceiptBundleReport(
        bundlePath = bundlePath,
        expectedReceiptPath = expectedReceiptPath,
        expectedProducerSha256 = expectedProducerSha256,
        expectedSdkLockSha256ByEdge = expectedSdkLockSha256ByEdge,
        expectedSdkLockMapFile = expectedSdkLockMapFile
    )

    fun formatVerificationJson(report: MultiHopVerificationReport): String =
        prettyJson.encodeToString(MultiHopVerificationReport.serializer(), report)

    fun formatBundleJson(bundle: MultiHopReceiptBundle): String =
        prettyJson.encodeToString(MultiHopReceiptBundle.serializer(), bundle)

    /**
     * Domain-separated deterministic SHA-256 Merkle root over `[sourceInventorySha256] + hopProvenanceSha256s`,
     * matching `scripts/verify_multihop_receipt.py::compute_chain_merkle_root_sha256` bit-for-bit.
     */
    fun computeChainMerkleRootSha256(
        sourceInventorySha256: String,
        hopProvenanceSha256s: List<String>
    ): String {
        val validSource = requireValidSha256(sourceInventorySha256, "sourceInventorySha256")
        require(hopProvenanceSha256s.size >= 2) {
            "Merkle root requires at least 2 hop provenance digests, found ${hopProvenanceSha256s.size}"
        }
        val validLeaves = listOf(validSource) + hopProvenanceSha256s.mapIndexed { idx, sha ->
            requireValidSha256(sha, "hop[${idx + 1}].hopProvenanceSha256")
        }
        var level = validLeaves.map { leaf ->
            sha256Bytes("leaf:$leaf".toByteArray(Charsets.UTF_8))
        }
        while (level.size > 1) {
            val next = mutableListOf<String>()
            var i = 0
            while (i < level.size) {
                val left = level[i]
                val right = if (i + 1 < level.size) level[i + 1] else level[i]
                next += sha256Bytes("node:$left:$right".toByteArray(Charsets.UTF_8))
                i += 2
            }
            level = next
        }
        return level.single()
    }

    internal fun computeBundleDigestSha256(bundle: MultiHopReceiptBundle): String {
        val payload = BundleDigestPayload(
            allowExperimental = bundle.allowExperimental,
            distinctHopTreeCount = bundle.distinctHopTreeCount,
            distinctReportCount = bundle.distinctReportCount,
            distinctRuleReportCount = bundle.distinctRuleReportCount,
            finalOutputInventorySha256 = bundle.finalOutputInventorySha256,
            from = bundle.from,
            hops = bundle.hops,
            hopsCount = bundle.hopsCount,
            merkleRootSha256 = bundle.merkleRootSha256,
            plannedEdges = bundle.plannedEdges,
            producerSha256 = bundle.producerSha256,
            receiptPath = bundle.receiptPath,
            receiptSchema = bundle.receiptSchema,
            receiptSha256 = bundle.receiptSha256,
            schema = bundle.schema,
            sourceInventorySha256 = bundle.sourceInventorySha256,
            to = bundle.to
        )
        val canonicalJson = compactJson.encodeToString(BundleDigestPayload.serializer(), payload)
        return sha256Bytes(canonicalJson.toByteArray(Charsets.UTF_8))
    }

    /**
     * Deterministic per-hop chained provenance SHA-256 matching `scripts/verify_multihop_receipt.py`.
     * Binds hop identity, producer SHA-256, SDK lock SHA-256, rule pack revisions, input/output inventories,
     * and the prior hop's provenance digest so any intermediate mutation invalidates all downstream hops.
     */
    fun computeHopProvenanceSha256(
        hopIndex: Int,
        edgeId: String,
        from: String,
        to: String,
        producerSha256: String,
        sdkLockSha256: String?,
        rulePackRevisions: Map<String, Int>,
        inputInventorySha256: String,
        outputInventorySha256: String,
        previousHopProvenanceSha256: String
    ): String {
        val sortedRevisions = TreeMap<String, Int>(CODEPOINT_COMPARATOR).apply { putAll(rulePackRevisions) }
        val payload = HopProvenancePayload(
            edgeId = edgeId,
            from = from,
            hopIndex = hopIndex,
            inputInventorySha256 = inputInventorySha256,
            outputInventorySha256 = outputInventorySha256,
            previousHopProvenanceSha256 = previousHopProvenanceSha256,
            producerSha256 = producerSha256,
            rulePackRevisions = sortedRevisions,
            sdkLockSha256 = sdkLockSha256,
            to = to
        )
        val canonicalJson = compactJson.encodeToString(HopProvenancePayload.serializer(), payload)
        return sha256Bytes(canonicalJson.toByteArray(Charsets.UTF_8))
    }

    fun sha256File(file: Path): String {
        require(Files.exists(file, LinkOption.NOFOLLOW_LINKS) &&
            !Files.isSymbolicLink(file) &&
            Files.isRegularFile(file)) {
            "Expected an existing non-symlink regular file for SHA-256: $file"
        }
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS), digest).use { stream ->
            stream.transferTo(OutputStream.nullOutputStream())
        }
        return HexFormat.of().formatHex(digest.digest())
    }

    fun sha256Bytes(bytes: ByteArray): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    data class JarArchiveInspection(
        val signed: Boolean,
        val fileEntryNames: List<String>
    )

    private val IBM437_CHARSET: Charset =
        runCatching { Charset.forName("IBM437") }.getOrDefault(Charsets.ISO_8859_1)

    private fun isSignedJarMarkerName(name: String): Boolean {
        val upper = name.uppercase()
        return upper.startsWith("META-INF/") && (
            upper.endsWith(".SF") ||
                upper.endsWith(".RSA") ||
                upper.endsWith(".DSA") ||
                upper.endsWith(".EC") ||
                upper.startsWith("META-INF/SIG-")
            )
    }

    private fun isCanonicalJarFileEntryName(name: String): Boolean {
        if (name.isEmpty() || '\\' in name || name.startsWith('/') || name.endsWith('/')) return false
        return name.split('/').all { it.isNotEmpty() && it != "." && it != ".." }
    }

    private fun isSafeJarDirectoryEntryName(name: String): Boolean {
        if (!name.endsWith('/') || '\\' in name || name.startsWith('/')) return false
        val trimmed = name.dropLast(1)
        if (trimmed.isEmpty()) return false
        return trimmed.split('/').all { it.isNotEmpty() && it != "." && it != ".." }
    }

    private fun readChannelFully(channel: FileChannel, offset: Long, length: Int, jarPath: Path): ByteArray {
        val buf = ByteBuffer.allocate(length)
        var pos = offset
        while (buf.hasRemaining()) {
            val n = channel.read(buf, pos)
            if (n <= 0) throw IllegalArgumentException("Truncated JAR archive while reading ZIP structure: $jarPath")
            pos += n
        }
        return buf.array()
    }

    private fun leUInt16(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun leInt32(bytes: ByteArray, offset: Int): Int =
        ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int

    private fun leUInt32(bytes: ByteArray, offset: Int): Long =
        leInt32(bytes, offset).toLong() and 0xFFFFFFFFL

    private fun leInt64(bytes: ByteArray, offset: Int): Long =
        ByteBuffer.wrap(bytes, offset, 8).order(ByteOrder.LITTLE_ENDIAN).long

    private fun parseZipCentralDirectory(canonicalJar: Path): List<Pair<String, Int>> {
        FileChannel.open(canonicalJar, StandardOpenOption.READ).use { channel ->
            val fileSize = channel.size()
            require(fileSize >= 22L) { "Invalid or truncated JAR archive: $canonicalJar" }
            val tailLen = minOf(fileSize, 65557L).toInt()
            val tailStart = fileSize - tailLen
            val tail = readChannelFully(channel, tailStart, tailLen, canonicalJar)

            var eocdLocalPos = -1
            for (i in (tail.size - 22) downTo 0) {
                if (leInt32(tail, i) == 0x06054b50) {
                    val commentLen = leUInt16(tail, i + 20)
                    if (i + 22 + commentLen == tail.size) {
                        eocdLocalPos = i
                        break
                    }
                }
            }
            require(eocdLocalPos >= 0) { "Invalid or corrupt JAR archive (missing ZIP EOCD): $canonicalJar" }

            val eocdFilePos = tailStart + eocdLocalPos
            var totalEntries = leUInt16(tail, eocdLocalPos + 10).toLong()
            var cenSize = leUInt32(tail, eocdLocalPos + 12)
            var cenOffset = leUInt32(tail, eocdLocalPos + 16)

            if (totalEntries == 0xFFFFL || cenSize == 0xFFFFFFFFL || cenOffset == 0xFFFFFFFFL) {
                require(eocdFilePos >= 20L) { "Corrupt ZIP64 locator in JAR archive: $canonicalJar" }
                val loc = readChannelFully(channel, eocdFilePos - 20L, 20, canonicalJar)
                require(leInt32(loc, 0) == 0x07064b50) { "Missing ZIP64 EOCD locator in JAR archive: $canonicalJar" }
                val zip64Offset = leInt64(loc, 8)
                require(zip64Offset >= 0L && zip64Offset + 56L <= eocdFilePos) {
                    "Invalid ZIP64 EOCD offset in JAR archive: $canonicalJar"
                }
                val z64 = readChannelFully(channel, zip64Offset, 56, canonicalJar)
                require(leInt32(z64, 0) == 0x06064b50) { "Invalid ZIP64 EOCD signature in JAR archive: $canonicalJar" }
                totalEntries = leInt64(z64, 32)
                cenSize = leInt64(z64, 40)
                cenOffset = leInt64(z64, 48)
            }

            require(cenOffset >= 0L && cenSize >= 0L && cenOffset + cenSize <= eocdFilePos && cenSize <= 128L * 1024L * 1024L) {
                "Invalid ZIP central directory bounds in JAR archive: $canonicalJar"
            }

            val cenBytes = readChannelFully(channel, cenOffset, cenSize.toInt(), canonicalJar)
            val entries = mutableListOf<Pair<String, Int>>()
            var cursor = 0
            while (cursor < cenBytes.size) {
                require(cursor + 46 <= cenBytes.size && leInt32(cenBytes, cursor) == 0x02014b50) {
                    "Corrupt ZIP central directory header in JAR archive: $canonicalJar"
                }
                val flagBits = leUInt16(cenBytes, cursor + 8)
                val nameLen = leUInt16(cenBytes, cursor + 28)
                val extraLen = leUInt16(cenBytes, cursor + 30)
                val commentLen = leUInt16(cenBytes, cursor + 32)
                val nameStart = cursor + 46
                val nameEnd = nameStart + nameLen
                val nextCursor = nameEnd + extraLen + commentLen
                require(nextCursor <= cenBytes.size) {
                    "Truncated ZIP central directory entry in JAR archive: $canonicalJar"
                }
                val charset = if ((flagBits and 0x0800) != 0) Charsets.UTF_8 else IBM437_CHARSET
                val name = String(cenBytes, nameStart, nameLen, charset)
                entries += name to flagBits
                cursor = nextCursor
            }
            require(entries.size.toLong() == totalEntries) {
                "ZIP central directory entry count mismatch in JAR archive ($canonicalJar): parsed=${entries.size}, header=$totalEntries"
            }
            return entries
        }
    }

    /**
     * Strict ZIP/JAR archive validator matching `scripts/strict_artifacts.py::runtime_payload` conventions.
     * Refuses symlinks, corrupt archives, empty/directory-only JARs, duplicate file entries, `..`,
     * backslash separators, absolute/non-canonical POSIX paths, and encrypted entries (`flagBits & 1`).
     */
    fun validateJarArchiveStrict(jarPath: Path): JarArchiveInspection {
        require(!Files.isSymbolicLink(jarPath)) {
            "Symbolic link JAR archive refused: $jarPath"
        }
        require(Files.exists(jarPath, LinkOption.NOFOLLOW_LINKS) &&
            Files.isRegularFile(jarPath, LinkOption.NOFOLLOW_LINKS)) {
            "Expected an existing non-symlink regular JAR file: $jarPath"
        }
        val canonical = jarPath.toRealPath()
        val cenEntries = parseZipCentralDirectory(canonical)
        var signed = false
        val seenFiles = linkedSetOf<String>()
        for ((name, flagBits) in cenEntries) {
            if (isSignedJarMarkerName(name)) {
                signed = true
            }
            require((flagBits and 1) == 0) {
                "Ambiguous JAR entry '$name' (encrypted entry refused)"
            }
            if (name.endsWith('/')) {
                require(isSafeJarDirectoryEntryName(name)) {
                    "Ambiguous JAR entry '$name'"
                }
                continue
            }
            require(isCanonicalJarFileEntryName(name)) {
                "Ambiguous JAR entry '$name'"
            }
            require(seenFiles.add(name)) {
                "Ambiguous JAR entry '$name' (duplicate entry refused)"
            }
        }
        require(seenFiles.isNotEmpty()) { "Empty JAR: $canonical" }
        try {
            ZipFile(canonical.toFile()).use { zf ->
                require(zf.getEntry(seenFiles.first()) != null) {
                    "Unreadable JAR entry '${seenFiles.first()}' in $canonical"
                }
            }
        } catch (error: Exception) {
            if (error is IllegalArgumentException) throw error
            throw IllegalArgumentException("Invalid or corrupt JAR archive ($canonical): ${error.message}", error)
        }
        return JarArchiveInspection(signed = signed, fileEntryNames = seenFiles.toList())
    }

    /**
     * Deterministic JAR runtime payload SHA-256 matching `scripts/strict_artifacts.py::runtime_payload` bit-for-bit.
     * Signed archives preserve exact byte identity (`sha256File`); unsigned archives hash every entry's
     * content independently of ZIP timestamps and compression metadata. Ambiguous/encrypted/empty archives fail closed.
     */
    fun computeJarRuntimePayloadSha256(jarPath: Path): String {
        val inspection = validateJarArchiveStrict(jarPath)
        val canonical = jarPath.toRealPath()
        if (inspection.signed) {
            return sha256File(canonical)
        }
        val entries = TreeMap<String, String>(CODEPOINT_COMPARATOR)
        try {
            ZipFile(canonical.toFile()).use { zf ->
                for (name in inspection.fileEntryNames) {
                    val entry = zf.getEntry(name)
                        ?: throw IllegalArgumentException("Missing JAR entry '$name' in $canonical")
                    val digest = MessageDigest.getInstance("SHA-256")
                    DigestInputStream(zf.getInputStream(entry), digest).use { stream ->
                        stream.transferTo(OutputStream.nullOutputStream())
                    }
                    entries[name] = HexFormat.of().formatHex(digest.digest())
                }
            }
        } catch (error: Exception) {
            if (error is IllegalArgumentException) throw error
            throw IllegalArgumentException("Failed reading JAR archive ($canonical): ${error.message}", error)
        }
        val canonicalJson = compactJson.encodeToString(
            MapSerializer(String.serializer(), String.serializer()),
            entries
        )
        return sha256Bytes(canonicalJson.toByteArray(Charsets.UTF_8))
    }

    /**
     * Deterministic SHA-256 inventory of a project directory.
     * Uses compact UTF-8 JSON with codepoint-sorted POSIX relative paths (`{"rel":"sha256",...}`),
     * matching `scripts/verify_multihop_receipt.py` and `scripts/strict_artifacts.py`.
     */
    fun hashDirectoryInventory(root: Path, excludeProjectCopyIgnored: Boolean = false): String {
        if (Files.isSymbolicLink(root)) {
            throw MultiHopVerificationException(
                MultiHopVerificationErrorCode.SYMLINK_REFUSED,
                "Symbolic link directory refused for inventory hash: $root"
            )
        }
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS) ||
            !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            throw MultiHopVerificationException(
                MultiHopVerificationErrorCode.MISSING_OR_EMPTY_DIRECTORY,
                "Expected an existing non-symlink directory for inventory hash: $root"
            )
        }
        val canonicalRoot = root.toRealPath()
        val entries = TreeMap<String, String>(CODEPOINT_COMPARATOR)
        Files.walkFileTree(canonicalRoot, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (attrs.isSymbolicLink || dir.toRealPath() != dir) {
                    throw MultiHopVerificationException(
                        MultiHopVerificationErrorCode.SYMLINK_REFUSED,
                        "Symbolic link or junction directory refused in inventory: $dir"
                    )
                }
                if (excludeProjectCopyIgnored && dir != canonicalRoot) {
                    val parent = dir.parent
                    val parentBuild = parent == canonicalRoot ||
                        (parent != null && (
                            Files.isRegularFile(parent.resolve("build.gradle"), LinkOption.NOFOLLOW_LINKS) ||
                                Files.isRegularFile(parent.resolve("build.gradle.kts"), LinkOption.NOFOLLOW_LINKS)
                            ))
                    if (parentBuild && dir.fileName.toString() in PROJECT_COPY_GENERATED_DIRS) {
                        return FileVisitResult.SKIP_SUBTREE
                    }
                    if (dir == canonicalRoot.resolve(".modporter/tmp")) {
                        return FileVisitResult.SKIP_SUBTREE
                    }
                }
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (attrs.isSymbolicLink || file.toRealPath() != file) {
                    throw MultiHopVerificationException(
                        MultiHopVerificationErrorCode.SYMLINK_REFUSED,
                        "Symbolic link file refused in inventory: $file"
                    )
                }
                if (excludeProjectCopyIgnored && file.parent == canonicalRoot && file.fileName.toString() == ".git") {
                    return FileVisitResult.CONTINUE
                }
                if (!attrs.isRegularFile) {
                    throw MultiHopVerificationException(
                        MultiHopVerificationErrorCode.TAMPERED_ARTIFACT,
                        "Non-regular file refused in inventory: $file"
                    )
                }
                val rel = canonicalRoot.relativize(file).toString().replace('\\', '/')
                if (rel.any { it.code < 0x20 }) {
                    throw MultiHopVerificationException(
                        MultiHopVerificationErrorCode.PATH_TRAVERSAL_OR_ESCAPE,
                        "Control character in path refused: $rel"
                    )
                }
                entries[rel] = sha256File(file)
                return FileVisitResult.CONTINUE
            }
        })
        if (entries.isEmpty()) {
            throw MultiHopVerificationException(
                MultiHopVerificationErrorCode.MISSING_OR_EMPTY_DIRECTORY,
                "Directory inventory is empty: $root"
            )
        }
        val canonicalJson = compactJson.encodeToString(
            MapSerializer(String.serializer(), String.serializer()),
            entries
        )
        return sha256Bytes(canonicalJson.toByteArray(Charsets.UTF_8))
    }

    internal fun requireValidSha256(value: String?, label: String): String {
        require(value != null && SHA256_REGEX.matches(value) && value != ZERO_SHA256) {
            "Invalid or zero SHA-256 for $label: $value"
        }
        return value
    }

    private val CODEPOINT_COMPARATOR = Comparator<String> { a, b ->
        var ia = 0
        var ib = 0
        while (ia < a.length && ib < b.length) {
            val ca = a.codePointAt(ia)
            val cb = b.codePointAt(ib)
            if (ca != cb) return@Comparator ca.compareTo(cb)
            ia += Character.charCount(ca)
            ib += Character.charCount(cb)
        }
        a.length.compareTo(b.length)
    }
}

/**
 * Configurable multi-hop runner backing [MultiHopComposer].
 * Production callers use [MultiHopComposer], which wires live registries and [MigrationEngine].
 */
internal class MultiHopRunner(
    private val registeredRoutes: List<MigrationRoute>,
    private val profileLookup: (PlatformCoordinate) -> PlatformProfile,
    private val rulePackLookup: (String) -> RulePackDescriptor,
    private val sdkResolver: (Path?, MigrationContext) -> SdkPair?,
    private val hopContextFactory: (MigrationRoute, List<String>, Boolean) -> MigrationContext = { edge, evidence, allowExp ->
        MigrationContext(edge, profileLookup(edge.source), profileLookup(edge.target), evidence, allowExp)
    },
    private val hopExecutor: (Path, MigrationContext, PipelineOptions) -> PipelineResult,
    private val reportWriter: (PipelineResult, Path, Path) -> Unit = { result, reportPath, ruleReportPath ->
        val generator = ReportGenerator()
        generator.generate(result, reportPath)
        generator.generateRuleReport(result, ruleReportPath)
    }
) {
    private val routesById: Map<String, MigrationRoute> = registeredRoutes.associateBy { it.id }

    fun planShortest(
        source: PlatformCoordinate,
        target: PlatformCoordinate,
        allowExperimental: Boolean = false
    ): MultiHopPlan {
        require(source != target) { "Source and target are identical: $source" }
        fun bfs(predicate: (MigrationRoute) -> Boolean): List<MigrationRoute>? {
            val queue = ArrayDeque<Pair<PlatformCoordinate, List<MigrationRoute>>>()
            val seen = mutableSetOf(source)
            queue.add(source to emptyList())
            while (queue.isNotEmpty()) {
                val (at, path) = queue.removeFirst()
                for (edge in registeredRoutes.filter { it.source == at && predicate(it) }) {
                    val next = path + edge
                    if (edge.target == target) return next
                    if (seen.add(edge.target)) queue.add(edge.target to next)
                }
            }
            return null
        }

        val availableOnly = bfs {
            it.status == RouteStatus.AVAILABLE &&
                it.rulePacks.isNotEmpty() &&
                MinecraftVersionLadder.isAdjacent(it.source, it.target)
        }
        val executable = availableOnly ?: if (allowExperimental) {
            bfs {
                (it.status == RouteStatus.AVAILABLE || it.status == RouteStatus.EXPERIMENTAL) &&
                    it.rulePacks.isNotEmpty() &&
                    MinecraftVersionLadder.isAdjacent(it.source, it.target)
            }
        } else null

        if (executable != null) {
            return MultiHopPlan(source, target, executable, allowExperimental)
        }

        if (!allowExperimental) {
            val experimentalPath = bfs {
                (it.status == RouteStatus.AVAILABLE || it.status == RouteStatus.EXPERIMENTAL) &&
                    it.rulePacks.isNotEmpty() &&
                    MinecraftVersionLadder.isAdjacent(it.source, it.target)
            }
            if (experimentalPath != null) {
                val experimentalIds = experimentalPath.filter { it.status == RouteStatus.EXPERIMENTAL }.map { it.id }
                throw IllegalArgumentException(
                    "Multi-hop route $source -> $target requires --experimental for edge(s): ${experimentalIds.joinToString()}"
                )
            }
        }

        val plannedPath = bfs { MinecraftVersionLadder.isAdjacent(it.source, it.target) }
        if (plannedPath != null) {
            val plannedIds = plannedPath.filter { it.status == RouteStatus.PLANNED || it.rulePacks.isEmpty() }.map { it.id }
            throw IllegalArgumentException(
                "Multi-hop route $source -> $target includes disabled/planned edge(s) that cannot execute: ${plannedIds.joinToString()}"
            )
        }

        val skippingPath = bfs { true }
        if (skippingPath != null) {
            val bad = skippingPath.filterNot { MinecraftVersionLadder.isAdjacent(it.source, it.target) }
                .joinToString { "${it.id} (${it.source} -> ${it.target})" }
            throw IllegalArgumentException(
                "No valid adjacent multi-hop path for $source -> $target; rejected version-skipping edge(s): $bad"
            )
        }

        throw IllegalArgumentException("No registered multi-hop migration path: $source -> $target")
    }

    fun planExplicit(
        edgeIds: List<String>,
        source: PlatformCoordinate? = null,
        target: PlatformCoordinate? = null,
        allowExperimental: Boolean = false
    ): MultiHopPlan {
        require(edgeIds.size >= 2) {
            if (edgeIds.size == 1) {
                "Multi-hop composition requires at least 2 edges; use standard single-hop 'modporter port' for ${edgeIds.single()}"
            } else {
                "Multi-hop explicit edge list must contain at least 2 registered edges"
            }
        }
        val edges = edgeIds.map { rawId ->
            val id = rawId.trim()
            routesById[id] ?: throw IllegalArgumentException("Unregistered migration edge: '$id'")
        }
        val resolvedSource = source ?: edges.first().source
        val resolvedTarget = target ?: edges.last().target
        require(edges.first().source == resolvedSource) {
            "First edge '${edges.first().id}' starts at ${edges.first().source}, expected $resolvedSource"
        }
        require(edges.last().target == resolvedTarget) {
            "Last edge '${edges.last().id}' ends at ${edges.last().target}, expected $resolvedTarget"
        }
        return MultiHopPlan(resolvedSource, resolvedTarget, edges, allowExperimental)
    }

    fun buildPlanReport(request: MultiHopPlanRequest): MultiHopPlanReport {
        val refusals = mutableListOf<MultiHopPlanRefusal>()
        if (request.sourceInspectionError != null) {
            refusals += MultiHopPlanRefusal(
                code = MultiHopRefusalCode.SOURCE_INSPECTION_CONFLICT,
                message = request.sourceInspectionError
            )
        }

        val candidateEdges = mutableListOf<MigrationRoute>()
        var resolvedFrom: PlatformCoordinate? = request.from
        var resolvedTo: PlatformCoordinate? = request.to

        if (request.explicitEdgeIds != null) {
            val cleaned = request.explicitEdgeIds.map { it.trim() }.filter { it.isNotEmpty() }
            if (cleaned.isEmpty()) {
                refusals += MultiHopPlanRefusal(
                    code = MultiHopRefusalCode.NO_REGISTERED_PATH,
                    message = "Multi-hop explicit edge list must contain at least 2 registered edges"
                )
            }
            for (edgeId in cleaned) {
                val edge = routesById[edgeId]
                if (edge == null) {
                    refusals += MultiHopPlanRefusal(
                        code = MultiHopRefusalCode.UNREGISTERED_EDGE,
                        message = "Unregistered migration edge: '$edgeId'",
                        edgeId = edgeId
                    )
                } else {
                    candidateEdges += edge
                }
            }
            if (cleaned.size == 1 && candidateEdges.size == 1) {
                refusals += MultiHopPlanRefusal(
                    code = MultiHopRefusalCode.SINGLE_HOP_ONLY,
                    message = "Multi-hop composition requires at least 2 edges; use standard single-hop 'modporter port' for ${candidateEdges.single().id}",
                    edgeId = candidateEdges.single().id
                )
            }
            if (resolvedFrom == null) resolvedFrom = candidateEdges.firstOrNull()?.source
            if (resolvedTo == null) resolvedTo = candidateEdges.lastOrNull()?.target
            if (resolvedFrom != null && resolvedTo != null && resolvedFrom == resolvedTo) {
                refusals += MultiHopPlanRefusal(
                    code = MultiHopRefusalCode.IDENTICAL_ENDPOINTS,
                    message = "Source and target are identical: $resolvedFrom"
                )
            }
            if (candidateEdges.isNotEmpty()) {
                if (resolvedFrom != null && candidateEdges.first().source != resolvedFrom) {
                    refusals += MultiHopPlanRefusal(
                        code = MultiHopRefusalCode.DISCONTIGUOUS_CHAIN,
                        message = "First edge '${candidateEdges.first().id}' starts at ${candidateEdges.first().source}, expected $resolvedFrom",
                        edgeId = candidateEdges.first().id
                    )
                }
                val visited = linkedSetOf(candidateEdges.first().source)
                val seenEdges = linkedSetOf<String>()
                for ((idx, edge) in candidateEdges.withIndex()) {
                    if (idx > 0 && edge.source != candidateEdges[idx - 1].target) {
                        refusals += MultiHopPlanRefusal(
                            code = MultiHopRefusalCode.DISCONTIGUOUS_CHAIN,
                            message = "Discontiguous multi-hop edge '${edge.id}': expected source ${candidateEdges[idx - 1].target}, got ${edge.source}",
                            edgeId = edge.id
                        )
                    }
                    if (!MinecraftVersionLadder.isAdjacent(edge.source, edge.target)) {
                        refusals += MultiHopPlanRefusal(
                            code = MultiHopRefusalCode.VERSION_SKIP_REJECTED,
                            message = "Edge '${edge.id}' skips Minecraft versions (${edge.source} -> ${edge.target})",
                            edgeId = edge.id
                        )
                    }
                    if (edge.status == RouteStatus.PLANNED || edge.rulePacks.isEmpty()) {
                        refusals += MultiHopPlanRefusal(
                            code = MultiHopRefusalCode.PLANNED_EDGE_DISABLED,
                            message = "Disabled/planned edge '${edge.id}' cannot execute in a multi-hop composition",
                            edgeId = edge.id
                        )
                    } else if (edge.status == RouteStatus.EXPERIMENTAL && !request.allowExperimental) {
                        refusals += MultiHopPlanRefusal(
                            code = MultiHopRefusalCode.EXPERIMENTAL_FLAG_REQUIRED,
                            message = "Experimental edge '${edge.id}' (${edge.source} -> ${edge.target}) requires --experimental",
                            edgeId = edge.id
                        )
                    }
                    val repeatedEdge = !seenEdges.add(edge.id)
                    val repeatedCoord = !visited.add(edge.target)
                    if (repeatedEdge || repeatedCoord) {
                        refusals += MultiHopPlanRefusal(
                            code = MultiHopRefusalCode.CYCLE_DETECTED,
                            message = "Cycle detected at edge '${edge.id}' (${edge.source} -> ${edge.target})",
                            edgeId = edge.id
                        )
                    }
                }
                if (resolvedTo != null && candidateEdges.last().target != resolvedTo) {
                    refusals += MultiHopPlanRefusal(
                        code = MultiHopRefusalCode.DISCONTIGUOUS_CHAIN,
                        message = "Last edge '${candidateEdges.last().id}' ends at ${candidateEdges.last().target}, expected $resolvedTo",
                        edgeId = candidateEdges.last().id
                    )
                }
            }
        } else {
            val fromCoord = resolvedFrom
            val toCoord = resolvedTo
            if (fromCoord == null || toCoord == null) {
                if (request.sourceInspectionError == null) {
                    refusals += MultiHopPlanRefusal(
                        code = MultiHopRefusalCode.SOURCE_INSPECTION_CONFLICT,
                        message = "Cannot resolve both source and target coordinates for multi-hop plan; supply --from/--src and --to"
                    )
                }
            } else if (fromCoord == toCoord) {
                refusals += MultiHopPlanRefusal(
                    code = MultiHopRefusalCode.IDENTICAL_ENDPOINTS,
                    message = "Source and target are identical: $fromCoord"
                )
            } else {
                fun bfs(predicate: (MigrationRoute) -> Boolean): List<MigrationRoute>? {
                    val queue = ArrayDeque<Pair<PlatformCoordinate, List<MigrationRoute>>>()
                    val seen = mutableSetOf(fromCoord)
                    queue.add(fromCoord to emptyList())
                    while (queue.isNotEmpty()) {
                        val (at, path) = queue.removeFirst()
                        for (edge in registeredRoutes.filter { it.source == at && predicate(it) }) {
                            val next = path + edge
                            if (edge.target == toCoord) return next
                            if (seen.add(edge.target)) queue.add(edge.target to next)
                        }
                    }
                    return null
                }

                val path = bfs {
                    it.status == RouteStatus.AVAILABLE &&
                        it.rulePacks.isNotEmpty() &&
                        MinecraftVersionLadder.isAdjacent(it.source, it.target)
                } ?: bfs {
                    (it.status == RouteStatus.AVAILABLE || it.status == RouteStatus.EXPERIMENTAL) &&
                        it.rulePacks.isNotEmpty() &&
                        MinecraftVersionLadder.isAdjacent(it.source, it.target)
                } ?: bfs {
                    MinecraftVersionLadder.isAdjacent(it.source, it.target)
                } ?: bfs { true }

                if (path == null) {
                    refusals += MultiHopPlanRefusal(
                        code = MultiHopRefusalCode.NO_REGISTERED_PATH,
                        message = "No registered multi-hop migration path: $fromCoord -> $toCoord"
                    )
                } else {
                    candidateEdges += path
                    if (path.size == 1) {
                        refusals += MultiHopPlanRefusal(
                            code = MultiHopRefusalCode.SINGLE_HOP_ONLY,
                            message = "Multi-hop composition requires at least 2 hops; use standard single-hop 'modporter port' for ${path.single().id}",
                            edgeId = path.single().id
                        )
                    }
                    for (edge in path) {
                        if (!MinecraftVersionLadder.isAdjacent(edge.source, edge.target)) {
                            refusals += MultiHopPlanRefusal(
                                code = MultiHopRefusalCode.VERSION_SKIP_REJECTED,
                                message = "Edge '${edge.id}' skips Minecraft versions (${edge.source} -> ${edge.target})",
                                edgeId = edge.id
                            )
                        }
                        if (edge.status == RouteStatus.PLANNED || edge.rulePacks.isEmpty()) {
                            refusals += MultiHopPlanRefusal(
                                code = MultiHopRefusalCode.PLANNED_EDGE_DISABLED,
                                message = "Disabled/planned edge '${edge.id}' cannot execute in a multi-hop composition",
                                edgeId = edge.id
                            )
                        } else if (edge.status == RouteStatus.EXPERIMENTAL && !request.allowExperimental) {
                            refusals += MultiHopPlanRefusal(
                                code = MultiHopRefusalCode.EXPERIMENTAL_FLAG_REQUIRED,
                                message = "Experimental edge '${edge.id}' (${edge.source} -> ${edge.target}) requires --experimental",
                                edgeId = edge.id
                            )
                        }
                    }
                }
            }
        }

        val sdkMapLoaded: Map<String, Path>? = if (request.sdkLockMapFile != null) {
            try {
                SdkLockMap.load(request.sdkLockMapFile, routesById.keys)
            } catch (error: IllegalArgumentException) {
                refusals += MultiHopPlanRefusal(
                    code = MultiHopRefusalCode.INVALID_SDK_LOCK,
                    message = error.message ?: "Invalid SDK lock map: ${request.sdkLockMapFile}"
                )
                null
            }
        } else null

        val requiredSdkLockKeys = candidateEdges
            .filter { edge -> edge.rulePacks.any { rulePackLookup(it).requiresSdkPair } }
            .map { it.id }

        if (requiredSdkLockKeys.isNotEmpty() && request.sdkLockMapFile == null) {
            refusals += MultiHopPlanRefusal(
                code = MultiHopRefusalCode.MISSING_SDK_LOCK_MAP,
                message = "Multi-hop plan requires --sdk-lock-map entries for SDK-locked edge(s): ${requiredSdkLockKeys.joinToString()}"
            )
        }

        val planHops = candidateEdges.mapIndexed { idx, edge ->
            val hopNumber = idx + 1
            val srcProfile = profileLookup(edge.source)
            val tgtProfile = profileLookup(edge.target)
            val requiresSdk = edge.rulePacks.any { rulePackLookup(it).requiresSdkPair }
            val sdkStatus = if (!requiresSdk) {
                if (sdkMapLoaded != null && edge.id in sdkMapLoaded) {
                    refusals += MultiHopPlanRefusal(
                        code = MultiHopRefusalCode.UNEXPECTED_SDK_LOCK,
                        message = "Edge '${edge.id}' does not consume an SDK lock, but --sdk-lock-map provided one",
                        edgeId = edge.id
                    )
                    MultiHopComposer.SDK_STATUS_UNEXPECTED
                } else {
                    MultiHopComposer.SDK_STATUS_NOT_REQUIRED
                }
            } else {
                when {
                    request.sdkLockMapFile == null -> MultiHopComposer.SDK_STATUS_MISSING
                    sdkMapLoaded == null -> MultiHopComposer.SDK_STATUS_INVALID
                    edge.id !in sdkMapLoaded -> {
                        refusals += MultiHopPlanRefusal(
                            code = MultiHopRefusalCode.MISSING_SDK_LOCK_ENTRY,
                            message = "Missing SDK lock entry in --sdk-lock-map for '${edge.id}'",
                            edgeId = edge.id
                        )
                        MultiHopComposer.SDK_STATUS_MISSING
                    }
                    else -> {
                        val lockFile = sdkMapLoaded.getValue(edge.id)
                        val checkContext = MigrationContext(edge, srcProfile, tgtProfile, emptyList(), allowExperimental = true)
                        try {
                            val resolved = sdkResolver(lockFile, checkContext)
                            if (resolved == null) {
                                refusals += MultiHopPlanRefusal(
                                    code = MultiHopRefusalCode.INVALID_SDK_LOCK,
                                    message = "SDK lock verification returned null for '${edge.id}'",
                                    edgeId = edge.id
                                )
                                MultiHopComposer.SDK_STATUS_INVALID
                            } else {
                                MultiHopComposer.SDK_STATUS_VERIFIED
                            }
                        } catch (error: IllegalArgumentException) {
                            refusals += MultiHopPlanRefusal(
                                code = MultiHopRefusalCode.INVALID_SDK_LOCK,
                                message = "Invalid SDK lock for '${edge.id}': ${error.message}",
                                edgeId = edge.id
                            )
                            MultiHopComposer.SDK_STATUS_INVALID
                        }
                    }
                }
            }

            val sortedRevisions = edge.rulePacks.sorted().associateWith { rulePackLookup(it).revision }
            MultiHopPlanHop(
                hopIndex = hopNumber,
                edgeId = edge.id,
                routeId = edge.id,
                from = edge.from,
                to = edge.to,
                routeStatus = edge.status.name,
                componentStatus = MultiHopComposer.componentStatusFor(edge.status.name),
                validationProfile = edge.validationProfile,
                rulePackRevisions = sortedRevisions,
                requiresSdkPair = requiresSdk,
                sdkLockKey = if (requiresSdk) edge.id else null,
                sdkLockStatus = sdkStatus,
                adjacencyProof = MinecraftVersionLadder.proveAdjacency(edge.source, edge.target),
                fromLoader = edge.source.loader,
                toLoader = edge.target.loader,
                crossLoader = edge.source.loader != edge.target.loader,
                fromMappingMode = srcProfile.mappingMode,
                toMappingMode = tgtProfile.mappingMode,
                mappingChanged = srcProfile.mappingMode != tgtProfile.mappingMode,
                fromJavaRelease = srcProfile.javaRelease,
                toJavaRelease = tgtProfile.javaRelease,
                javaChanged = srcProfile.javaRelease != tgtProfile.javaRelease
            )
        }

        val loaderTransitions = planHops.map {
            MultiHopTransitionSummary(it.hopIndex, it.edgeId, it.fromLoader, it.toLoader, it.crossLoader)
        }
        val mappingTransitions = planHops.map {
            MultiHopTransitionSummary(it.hopIndex, it.edgeId, it.fromMappingMode, it.toMappingMode, it.mappingChanged)
        }
        val javaTransitions = planHops.map {
            MultiHopTransitionSummary(it.hopIndex, it.edgeId, it.fromJavaRelease.toString(), it.toJavaRelease.toString(), it.javaChanged)
        }

        return MultiHopPlanReport(
            schema = MultiHopComposer.PLAN_SCHEMA,
            dryRun = true,
            executable = refusals.isEmpty() && planHops.size >= 2,
            requestedFrom = request.from?.toString(),
            requestedTo = request.to?.toString(),
            requestedEdges = request.explicitEdgeIds,
            resolvedFrom = resolvedFrom?.toString(),
            resolvedTo = resolvedTo?.toString(),
            allowExperimental = request.allowExperimental,
            sourceDir = request.sourceDir?.toAbsolutePath()?.normalize()?.toString()?.replace('\\', '/'),
            sourceEvidence = request.sourceEvidence,
            hops = planHops,
            requiredSdkLockKeys = requiredSdkLockKeys,
            loaderTransitions = loaderTransitions,
            mappingTransitions = mappingTransitions,
            javaTransitions = javaTransitions,
            refusals = refusals
        )
    }

    fun execute(request: MultiHopExecutionRequest): MultiHopExecutionResult {
        val plan = request.plan
        validatePlanAgainstRegistry(plan)

        // 1. Validate producer JAR and paths BEFORE creating any intermediate directories.
        val (producerJarPath, producerSha256) = resolveProducerJar(request.producerJar)
        val sourceRoot = requireExistingCanonicalDirectory(request.sourceDir, "source project")
        val intermediateRoot = resolveTargetPath(request.intermediateRoot)
        require(!intermediateRoot.startsWith(sourceRoot) && !sourceRoot.startsWith(intermediateRoot)) {
            "Intermediate root ($intermediateRoot) and source project ($sourceRoot) must not overlap"
        }
        requireNonExistentOrEmptyDir(intermediateRoot, "Intermediate root")

        val finalOutputDir = request.finalOutputDir?.let { resolveTargetPath(it) }
        if (finalOutputDir != null) {
            require(!finalOutputDir.startsWith(sourceRoot) && !sourceRoot.startsWith(finalOutputDir)) {
                "Final output ($finalOutputDir) and source project ($sourceRoot) must not overlap"
            }
            require(!finalOutputDir.startsWith(intermediateRoot) && !intermediateRoot.startsWith(finalOutputDir)) {
                "Final output ($finalOutputDir) and intermediate root ($intermediateRoot) must not overlap"
            }
            requireNonExistentOrEmptyDir(finalOutputDir, "Final output directory")
        }

        val receiptPath = resolveTargetPath(request.receiptPath ?: intermediateRoot.resolve("multihop-receipt.json"))
        require(!receiptPath.startsWith(sourceRoot)) {
            "Multi-hop receipt path must not be inside the source project: $receiptPath"
        }
        require(!Files.exists(receiptPath, LinkOption.NOFOLLOW_LINKS)) {
            "Multi-hop receipt already exists; refusing to overwrite: $receiptPath"
        }

        // 2. Validate per-hop SDK locks and port candidates UPFRONT before Hop 1 runs.
        val sdkLocks = request.sdkLockMapFile?.let { SdkLockMap.load(it, routesById.keys) }.orEmpty()
        val resolvedSdks = validateSdkLocksUpfront(plan, sdkLocks)
        for (edge in plan.steps) {
            request.portCandidates.verifyFor(edge.target)
        }

        // 3. Snapshot immutable source inventory before Hop 1 runs.
        val sourceInventorySha256 = MultiHopComposer.hashDirectoryInventory(sourceRoot, excludeProjectCopyIgnored = true)

        // 4. Create intermediate root and receipt parent only after ALL upfront checks pass.
        intermediateRoot.createDirectories()
        val canonicalIntermediateRoot = intermediateRoot.toRealPath()
        receiptPath.parent?.createDirectories()
        val canonicalReceiptPath = receiptPath.parent.toRealPath().resolve(receiptPath.fileName)
        val receiptBase = canonicalReceiptPath.parent

        val records = mutableListOf<MultiHopRecord>()
        val completedHopDirs = mutableListOf<Pair<Path, String>>()
        var currentInputDir = sourceRoot
        var expectedInputHash = sourceInventorySha256
        var previousProvenanceSha = sourceInventorySha256

        for ((index, edge) in plan.steps.withIndex()) {
            val hopNumber = index + 1
            val hopRoot = canonicalIntermediateRoot.resolve(hopDirName(hopNumber, edge.id))
            require(!Files.exists(hopRoot, LinkOption.NOFOLLOW_LINKS)) {
                "Hop directory already exists; refusing to overwrite: $hopRoot"
            }
            val hopProjectDir = hopRoot.resolve("project")
            hopRoot.createDirectories()

            // Verify prior directory was not modified before copying into the new isolated hop directory.
            val currentOnDiskHash = MultiHopComposer.hashDirectoryInventory(
                currentInputDir,
                excludeProjectCopyIgnored = (index == 0)
            )
            check(currentOnDiskHash == expectedInputHash) {
                "Input inventory drift before hop $hopNumber (${edge.id}): expected $expectedInputHash, got $currentOnDiskHash"
            }

            ProjectCopy.copy(currentInputDir, hopProjectDir)
            val copiedInputHash = MultiHopComposer.hashDirectoryInventory(hopProjectDir, excludeProjectCopyIgnored = false)
            check(copiedInputHash == expectedInputHash) {
                "Copied hop $hopNumber (${edge.id}) input inventory mismatch: expected $expectedInputHash, got $copiedInputHash"
            }

            val hopEvidence = if (index == 0) {
                request.sourceEvidence
            } else {
                listOf("composed-from-hop-$index: ${plan.steps[index - 1].id} ($expectedInputHash)")
            }
            val hopContext = hopContextFactory(edge, hopEvidence, plan.allowExperimental)
            val (sdkPair, sdkLockSha256, sdkLockFilePath) = resolvedSdks.getValue(edge.id)
            val hopOptions = PipelineOptions(
                offline = request.offline,
                resolveDeps = request.resolveDeps,
                addToolCredit = request.addToolCredit,
                portCandidates = request.portCandidates,
                sdkPair = sdkPair
            )

            val reportFile = hopRoot.resolve("report.md")
            val ruleReportFile = hopRoot.resolve("rule-report.json")
            val packRevisions = edge.rulePacks.sorted().associateWith { rulePackLookup(it).revision }

            var thrownFailure: Throwable? = null
            val pipelineResult = try {
                hopExecutor(hopProjectDir, hopContext, hopOptions)
            } catch (failure: Throwable) {
                thrownFailure = failure
                PipelineResult(
                    passResults = listOf(
                        PassResult(
                            passName = edge.id,
                            changes = emptyList(),
                            errors = listOf("Hop execution failed: ${failure.message ?: failure::class.simpleName}")
                        )
                    ),
                    dryRun = false,
                    pipelineName = "${edge.source} -> ${edge.target}",
                    migrationContext = hopContext
                )
            }

            reportWriter(pipelineResult, reportFile, ruleReportFile)
            val reportSha256 = MultiHopComposer.sha256File(reportFile)
            val ruleReportSha256 = MultiHopComposer.sha256File(ruleReportFile)
            val hopOutputHash = MultiHopComposer.hashDirectoryInventory(hopProjectDir, excludeProjectCopyIgnored = false)

            // Prove source and every prior hop directory remained completely untouched.
            check(MultiHopComposer.hashDirectoryInventory(sourceRoot, excludeProjectCopyIgnored = true) == sourceInventorySha256) {
                "Source project was mutated during hop $hopNumber (${edge.id})"
            }
            for ((priorDir, priorHash) in completedHopDirs) {
                check(MultiHopComposer.hashDirectoryInventory(priorDir, excludeProjectCopyIgnored = false) == priorHash) {
                    "Earlier hop directory was mutated during hop $hopNumber (${edge.id}): $priorDir"
                }
            }

            val refusalCount = pipelineResult.passResults.sumOf { it.refusals.size }
            val errorCount = pipelineResult.totalErrors
            val skippedCount = pipelineResult.totalSkipped
            val changeCount = pipelineResult.totalChanges
            val hopFailed = thrownFailure != null || errorCount > 0 || skippedCount > 0

            val hopProvenanceSha = MultiHopComposer.computeHopProvenanceSha256(
                hopIndex = hopNumber,
                edgeId = edge.id,
                from = edge.from,
                to = edge.to,
                producerSha256 = producerSha256,
                sdkLockSha256 = sdkLockSha256,
                rulePackRevisions = packRevisions,
                inputInventorySha256 = expectedInputHash,
                outputInventorySha256 = hopOutputHash,
                previousHopProvenanceSha256 = previousProvenanceSha
            )

            val record = MultiHopRecord(
                hopIndex = hopNumber,
                edgeId = edge.id,
                from = edge.from,
                to = edge.to,
                routeStatus = edge.status.name,
                validationProfile = edge.validationProfile,
                rulePackRevisions = packRevisions,
                producerSha256 = producerSha256,
                sdkLockPath = sdkLockFilePath?.let { serializePath(receiptBase, it) },
                sdkLockSha256 = sdkLockSha256,
                inputDir = serializePath(receiptBase, currentInputDir),
                outputDir = serializePath(receiptBase, hopProjectDir),
                inputInventorySha256 = expectedInputHash,
                outputInventorySha256 = hopOutputHash,
                previousHopProvenanceSha256 = previousProvenanceSha,
                hopProvenanceSha256 = hopProvenanceSha,
                reportPath = serializePath(receiptBase, reportFile),
                reportSha256 = reportSha256,
                ruleReportPath = serializePath(receiptBase, ruleReportFile),
                ruleReportSha256 = ruleReportSha256,
                errorCount = errorCount,
                refusalCount = refusalCount,
                skippedCount = skippedCount,
                changeCount = changeCount,
                status = if (hopFailed) MultiHopComposer.HOP_STATUS_FAILED else MultiHopComposer.HOP_STATUS_PASSED
            )
            records += record

            if (hopFailed) {
                val reason = buildString {
                    append("Hop $hopNumber (${edge.id}) failed closed: ")
                    append("$errorCount error(s), $refusalCount refusal(s), $skippedCount skipped")
                    if (thrownFailure != null) {
                        append(" (${thrownFailure.message ?: thrownFailure::class.simpleName})")
                    }
                }
                val partialReceipt = MultiHopReceipt(
                    schema = MultiHopComposer.RECEIPT_SCHEMA,
                    status = MultiHopComposer.STATUS_FAILED,
                    from = plan.source.toString(),
                    to = plan.target.toString(),
                    allowExperimental = plan.allowExperimental,
                    plannedEdges = plan.steps.map { it.id },
                    sourceDir = serializePath(receiptBase, sourceRoot),
                    sourceInventorySha256 = sourceInventorySha256,
                    intermediateRoot = serializePath(receiptBase, canonicalIntermediateRoot),
                    finalOutputDir = null,
                    finalOutputInventorySha256 = null,
                    producerVersion = AppInfo.version,
                    producerSha256 = producerSha256,
                    producerJarPath = serializePath(receiptBase, producerJarPath),
                    failedAtHopIndex = hopNumber,
                    failureReason = reason,
                    hops = records
                )
                writeReceipt(canonicalReceiptPath, partialReceipt)
                throw MultiHopExecutionException(reason, partialReceipt, canonicalReceiptPath, thrownFailure)
            }

            completedHopDirs += hopProjectDir to hopOutputHash
            currentInputDir = hopProjectDir
            expectedInputHash = hopOutputHash
            previousProvenanceSha = hopProvenanceSha
        }

        val finalProjectDir = if (finalOutputDir != null) {
            ProjectCopy.copy(currentInputDir, finalOutputDir)
            val canonicalFinal = finalOutputDir.toRealPath()
            val finalHash = MultiHopComposer.hashDirectoryInventory(canonicalFinal, excludeProjectCopyIgnored = false)
            check(finalHash == expectedInputHash) {
                "Final output inventory mismatch after copy: expected $expectedInputHash, got $finalHash"
            }
            canonicalFinal
        } else {
            currentInputDir
        }

        val finalReceipt = MultiHopReceipt(
            schema = MultiHopComposer.RECEIPT_SCHEMA,
            status = MultiHopComposer.STATUS_COMPLETED,
            from = plan.source.toString(),
            to = plan.target.toString(),
            allowExperimental = plan.allowExperimental,
            plannedEdges = plan.steps.map { it.id },
            sourceDir = serializePath(receiptBase, sourceRoot),
            sourceInventorySha256 = sourceInventorySha256,
            intermediateRoot = serializePath(receiptBase, canonicalIntermediateRoot),
            finalOutputDir = finalOutputDir?.let { serializePath(receiptBase, finalProjectDir) },
            finalOutputInventorySha256 = finalOutputDir?.let { expectedInputHash },
            producerVersion = AppInfo.version,
            producerSha256 = producerSha256,
            producerJarPath = serializePath(receiptBase, producerJarPath),
            failedAtHopIndex = null,
            failureReason = null,
            hops = records
        )
        writeReceipt(canonicalReceiptPath, finalReceipt)
        return MultiHopExecutionResult(finalReceipt, canonicalReceiptPath, finalProjectDir)
    }

    fun verifyReceipt(
        receiptPath: Path,
        expectedProducerSha256: String? = null
    ): MultiHopVerificationResult {
        verifyRequire(!Files.isSymbolicLink(receiptPath), MultiHopVerificationErrorCode.SYMLINK_REFUSED) {
            "Multi-hop receipt symlink refused: $receiptPath"
        }
        verifyRequire(
            Files.exists(receiptPath, LinkOption.NOFOLLOW_LINKS) &&
                Files.isRegularFile(receiptPath, LinkOption.NOFOLLOW_LINKS),
            MultiHopVerificationErrorCode.RECEIPT_NOT_FOUND_OR_SYMLINK
        ) {
            "Multi-hop receipt must be an existing regular file: $receiptPath"
        }
        val canonicalReceiptPath = receiptPath.toRealPath()
        val receiptBase = canonicalReceiptPath.parent
        val receipt = try {
            MultiHopComposer.prettyJson.decodeFromString(MultiHopReceipt.serializer(), Files.readString(canonicalReceiptPath))
        } catch (error: Exception) {
            throw MultiHopVerificationException(
                MultiHopVerificationErrorCode.MALFORMED_RECEIPT_JSON,
                "Malformed multi-hop receipt JSON ($receiptPath): ${error.message}",
                cause = error
            )
        }

        verifyRequire(receipt.schema == MultiHopComposer.RECEIPT_SCHEMA, MultiHopVerificationErrorCode.UNSUPPORTED_SCHEMA) {
            "Unsupported multi-hop receipt schema: '${receipt.schema}' (expected '${MultiHopComposer.RECEIPT_SCHEMA}')"
        }
        verifyRequire(receipt.status == MultiHopComposer.STATUS_COMPLETED, MultiHopVerificationErrorCode.INCOMPLETE_OR_FAILED_RECEIPT) {
            "Multi-hop receipt is not COMPLETED (status=${receipt.status}, failedAtHopIndex=${receipt.failedAtHopIndex}): ${receipt.failureReason ?: "incomplete chain"}"
        }
        verifyRequire(receipt.failedAtHopIndex == null && receipt.failureReason == null, MultiHopVerificationErrorCode.INCOMPLETE_OR_FAILED_RECEIPT) {
            "COMPLETED multi-hop receipt must not contain failure metadata"
        }

        val producerSha = verifySha256(receipt.producerSha256, "producerSha256", MultiHopVerificationErrorCode.PRODUCER_MISMATCH)
        if (expectedProducerSha256 != null) {
            val expected = verifySha256(expectedProducerSha256, "expectedProducerSha256", MultiHopVerificationErrorCode.PRODUCER_MISMATCH)
            verifyRequire(producerSha == expected, MultiHopVerificationErrorCode.PRODUCER_MISMATCH) {
                "Producer JAR SHA-256 mismatch: receipt=$producerSha, expected=$expected"
            }
        }
        if (receipt.producerJarPath != null) {
            val jarPath = resolveReceiptPath(receiptBase, receipt.producerJarPath)
            verifyRequire(!Files.isSymbolicLink(jarPath), MultiHopVerificationErrorCode.SYMLINK_REFUSED) {
                "Recorded producer JAR symlink refused: $jarPath"
            }
            verifyRequire(
                Files.exists(jarPath, LinkOption.NOFOLLOW_LINKS) &&
                    Files.isRegularFile(jarPath, LinkOption.NOFOLLOW_LINKS) &&
                    jarPath.name.endsWith(".jar"),
                MultiHopVerificationErrorCode.PRODUCER_MISMATCH
            ) {
                "Recorded producer JAR is missing or invalid: $jarPath"
            }
            val actualJarSha = MultiHopComposer.sha256File(jarPath)
            verifyRequire(actualJarSha == producerSha, MultiHopVerificationErrorCode.PRODUCER_MISMATCH) {
                "Recorded producer JAR SHA-256 mismatch on disk: actual=$actualJarSha, receipt=$producerSha"
            }
            try {
                MultiHopComposer.validateJarArchiveStrict(jarPath)
            } catch (error: IllegalArgumentException) {
                throw MultiHopVerificationException(
                    MultiHopVerificationErrorCode.TAMPERED_ARTIFACT,
                    "Recorded producer JAR failed strict archive validation ($jarPath): ${error.message}",
                    cause = error
                )
            }
        }

        val receiptFrom = try {
            PlatformCoordinate.parse(receipt.from)
        } catch (error: IllegalArgumentException) {
            throw MultiHopVerificationException(MultiHopVerificationErrorCode.INVALID_ROUTE_OR_LADDER, error.message ?: "Invalid from coordinate", cause = error)
        }
        val receiptTo = try {
            PlatformCoordinate.parse(receipt.to)
        } catch (error: IllegalArgumentException) {
            throw MultiHopVerificationException(MultiHopVerificationErrorCode.INVALID_ROUTE_OR_LADDER, error.message ?: "Invalid to coordinate", cause = error)
        }
        verifyRequire(receiptFrom != receiptTo, MultiHopVerificationErrorCode.INVALID_ROUTE_OR_LADDER) {
            "Receipt source and target are identical: $receiptFrom"
        }

        verifyRequire(receipt.plannedEdges.size >= 2, MultiHopVerificationErrorCode.INVALID_ROUTE_OR_LADDER) {
            "Multi-hop receipt must plan at least 2 hops, found ${receipt.plannedEdges.size}"
        }
        verifyRequire(receipt.plannedEdges.distinct().size == receipt.plannedEdges.size, MultiHopVerificationErrorCode.DUPLICATE_OR_FORKED_HOP) {
            "Multi-hop receipt plannedEdges contains duplicates: ${receipt.plannedEdges}"
        }

        val seenHopIndices = linkedSetOf<Int>()
        for (hop in receipt.hops) {
            verifyRequire(
                seenHopIndices.add(hop.hopIndex),
                MultiHopVerificationErrorCode.DUPLICATE_OR_FORKED_HOP,
                hopIndex = hop.hopIndex,
                edgeId = hop.edgeId
            ) {
                "Duplicate or forked hopIndex ${hop.hopIndex} detected in receipt (edge '${hop.edgeId}')"
            }
        }
        val seenHopEdges = linkedSetOf<String>()
        for (hop in receipt.hops) {
            verifyRequire(
                seenHopEdges.add(hop.edgeId),
                MultiHopVerificationErrorCode.DUPLICATE_OR_FORKED_HOP,
                hopIndex = hop.hopIndex,
                edgeId = hop.edgeId
            ) {
                "Duplicate or forked edgeId '${hop.edgeId}' detected in receipt hops"
            }
        }

        verifyRequire(receipt.hops.size == receipt.plannedEdges.size, MultiHopVerificationErrorCode.BROKEN_CHAIN_LINK) {
            "Missing or extra hops in receipt: expected ${receipt.plannedEdges.size} (${receipt.plannedEdges}), found ${receipt.hops.size}"
        }
        verifyRequire(receipt.hops.map { it.edgeId } == receipt.plannedEdges, MultiHopVerificationErrorCode.BROKEN_CHAIN_LINK) {
            "Executed hop edgeIds ${receipt.hops.map { it.edgeId }} do not match plannedEdges ${receipt.plannedEdges}"
        }

        val rawSourceDir = resolveReceiptPath(receiptBase, receipt.sourceDir)
        val sourceDir = requireExistingCanonicalDirectory(rawSourceDir, "sourceDir")
        val rawIntermediateRoot = resolveReceiptPath(receiptBase, receipt.intermediateRoot)
        val intermediateRoot = requireExistingCanonicalDirectory(rawIntermediateRoot, "intermediateRoot")
        verifyRequire(!intermediateRoot.startsWith(sourceDir) && !sourceDir.startsWith(intermediateRoot), MultiHopVerificationErrorCode.PATH_TRAVERSAL_OR_ESCAPE) {
            "Receipt intermediateRoot and sourceDir overlap"
        }
        val intermediateHasEntries = Files.list(intermediateRoot).use { it.findAny().isPresent }
        verifyRequire(intermediateHasEntries, MultiHopVerificationErrorCode.MISSING_OR_EMPTY_DIRECTORY) {
            "Receipt intermediateRoot directory is empty: $intermediateRoot"
        }

        val recordedSourceSha = verifySha256(receipt.sourceInventorySha256, "sourceInventorySha256", MultiHopVerificationErrorCode.TAMPERED_INVENTORY)
        val actualSourceSha = MultiHopComposer.hashDirectoryInventory(sourceDir, excludeProjectCopyIgnored = true)
        verifyRequire(actualSourceSha == recordedSourceSha, MultiHopVerificationErrorCode.TAMPERED_INVENTORY) {
            "Source directory inventory tampered or changed: disk=$actualSourceSha, receipt=$recordedSourceSha"
        }

        val visitedCoords = linkedSetOf(receiptFrom)
        val seenInputDirs = linkedSetOf<Path>()
        val seenOutputDirs = linkedSetOf<Path>()
        var expectedCoord = receiptFrom
        var expectedInputSha = recordedSourceSha
        var expectedInputDir = sourceDir
        var expectedPrevProvenanceSha = recordedSourceSha
        var hasPerHopProducer: Boolean? = null
        var hasProvenanceChain: Boolean? = null

        for ((index, hop) in receipt.hops.withIndex()) {
            val expectedIndex = index + 1
            verifyRequire(
                hop.hopIndex == expectedIndex,
                MultiHopVerificationErrorCode.DUPLICATE_OR_FORKED_HOP,
                hopIndex = hop.hopIndex,
                edgeId = hop.edgeId
            ) {
                "Non-consecutive hopIndex at position $index: expected $expectedIndex, got ${hop.hopIndex}"
            }
            val registered = routesById[hop.edgeId]
                ?: throw MultiHopVerificationException(
                    MultiHopVerificationErrorCode.INVALID_ROUTE_OR_LADDER,
                    "Receipt references unregistered edge '${hop.edgeId}'",
                    hopIndex = expectedIndex,
                    edgeId = hop.edgeId
                )
            val hopFrom = try {
                PlatformCoordinate.parse(hop.from)
            } catch (error: IllegalArgumentException) {
                throw MultiHopVerificationException(
                    MultiHopVerificationErrorCode.INVALID_ROUTE_OR_LADDER,
                    error.message ?: "Invalid hop source coordinate",
                    hopIndex = expectedIndex,
                    edgeId = hop.edgeId,
                    cause = error
                )
            }
            val hopTo = try {
                PlatformCoordinate.parse(hop.to)
            } catch (error: IllegalArgumentException) {
                throw MultiHopVerificationException(
                    MultiHopVerificationErrorCode.INVALID_ROUTE_OR_LADDER,
                    error.message ?: "Invalid hop target coordinate",
                    hopIndex = expectedIndex,
                    edgeId = hop.edgeId,
                    cause = error
                )
            }
            verifyRequire(
                hopFrom == registered.source && hopTo == registered.target,
                MultiHopVerificationErrorCode.INVALID_ROUTE_OR_LADDER,
                hopIndex = expectedIndex,
                edgeId = hop.edgeId
            ) {
                "Hop $expectedIndex (${hop.edgeId}) endpoints ${hopFrom} -> ${hopTo} disagree with registered route ${registered.source} -> ${registered.target}"
            }
            verifyRequire(
                MinecraftVersionLadder.isAdjacent(hopFrom, hopTo),
                MultiHopVerificationErrorCode.INVALID_ROUTE_OR_LADDER,
                hopIndex = expectedIndex,
                edgeId = hop.edgeId
            ) {
                "Hop $expectedIndex (${hop.edgeId}) skips Minecraft versions (${hopFrom} -> ${hopTo})"
            }
            verifyRequire(
                hopFrom == expectedCoord,
                MultiHopVerificationErrorCode.BROKEN_CHAIN_LINK,
                hopIndex = expectedIndex,
                edgeId = hop.edgeId
            ) {
                "Discontiguous hop $expectedIndex (${hop.edgeId}): expected source $expectedCoord, got $hopFrom"
            }
            verifyRequire(
                visitedCoords.add(hopTo),
                MultiHopVerificationErrorCode.INVALID_ROUTE_OR_LADDER,
                hopIndex = expectedIndex,
                edgeId = hop.edgeId
            ) {
                "Cycle detected in receipt at hop $expectedIndex (${hop.edgeId}): coordinate $hopTo repeated"
            }
            verifyRequire(
                hop.routeStatus == registered.status.name,
                MultiHopVerificationErrorCode.INVALID_ROUTE_OR_LADDER,
                hopIndex = expectedIndex,
                edgeId = hop.edgeId
            ) {
                "Hop $expectedIndex (${hop.edgeId}) routeStatus '${hop.routeStatus}' disagrees with registered '${registered.status.name}'"
            }
            verifyRequire(
                registered.status != RouteStatus.PLANNED,
                MultiHopVerificationErrorCode.INVALID_ROUTE_OR_LADDER,
                hopIndex = expectedIndex,
                edgeId = hop.edgeId
            ) {
                "Hop $expectedIndex (${hop.edgeId}) uses a PLANNED route"
            }
            verifyRequire(
                registered.status == RouteStatus.AVAILABLE || receipt.allowExperimental,
                MultiHopVerificationErrorCode.INVALID_ROUTE_OR_LADDER,
                hopIndex = expectedIndex,
                edgeId = hop.edgeId
            ) {
                "Hop $expectedIndex (${hop.edgeId}) is EXPERIMENTAL but receipt allowExperimental=false"
            }
            verifyRequire(
                hop.status == MultiHopComposer.HOP_STATUS_PASSED,
                MultiHopVerificationErrorCode.INCOMPLETE_OR_FAILED_RECEIPT,
                hopIndex = expectedIndex,
                edgeId = hop.edgeId
            ) {
                "Hop $expectedIndex (${hop.edgeId}) did not pass (status=${hop.status})"
            }
            verifyRequire(
                hop.errorCount == 0 && hop.refusalCount == 0 && hop.skippedCount == 0 && hop.changeCount >= 0,
                MultiHopVerificationErrorCode.INCOMPLETE_OR_FAILED_RECEIPT,
                hopIndex = expectedIndex,
                edgeId = hop.edgeId
            ) {
                "Hop $expectedIndex (${hop.edgeId}) has blocking counts: errors=${hop.errorCount}, refusals=${hop.refusalCount}, skipped=${hop.skippedCount}"
            }

            val expectedPackRevisions = registered.rulePacks.associateWith { rulePackLookup(it).revision }
            verifyRequire(
                hop.rulePackRevisions == expectedPackRevisions,
                MultiHopVerificationErrorCode.INVALID_ROUTE_OR_LADDER,
                hopIndex = expectedIndex,
                edgeId = hop.edgeId
            ) {
                "Hop $expectedIndex (${hop.edgeId}) rulePackRevisions mismatch: receipt=${hop.rulePackRevisions}, expected=$expectedPackRevisions"
            }

            val hopProducerPresent = hop.producerSha256 != null
            if (hasPerHopProducer == null) {
                hasPerHopProducer = hopProducerPresent
            } else {
                verifyRequire(
                    hopProducerPresent == hasPerHopProducer,
                    MultiHopVerificationErrorCode.PRODUCER_MISMATCH,
                    hopIndex = expectedIndex,
                    edgeId = hop.edgeId
                ) {
                    "Inconsistent per-hop producerSha256 binding at hop $expectedIndex (${hop.edgeId}); downstream chain invalidated"
                }
            }
            val effectiveHopProducerSha = if (hop.producerSha256 != null) {
                val hopProd = verifySha256(
                    hop.producerSha256,
                    "hop[$expectedIndex].producerSha256",
                    MultiHopVerificationErrorCode.PRODUCER_MISMATCH,
                    hopIndex = expectedIndex,
                    edgeId = hop.edgeId
                )
                verifyRequire(
                    hopProd == producerSha,
                    MultiHopVerificationErrorCode.PRODUCER_MISMATCH,
                    hopIndex = expectedIndex,
                    edgeId = hop.edgeId
                ) {
                    "Hop $expectedIndex (${hop.edgeId}) producerSha256 mismatch: hop=$hopProd != receipt=$producerSha; downstream chain invalidated"
                }
                hopProd
            } else {
                producerSha
            }

            val requiresSdk = registered.rulePacks.any { rulePackLookup(it).requiresSdkPair }
            if (requiresSdk) {
                val recordedSdkSha = verifySha256(
                    hop.sdkLockSha256,
                    "hop[$expectedIndex].sdkLockSha256",
                    MultiHopVerificationErrorCode.SDK_LOCK_MISMATCH,
                    hopIndex = expectedIndex,
                    edgeId = hop.edgeId
                )
                if (hop.sdkLockPath != null) {
                    val sdkPath = resolveReceiptPath(receiptBase, hop.sdkLockPath, expectedIndex, hop.edgeId)
                    verifyRequire(
                        !Files.isSymbolicLink(sdkPath),
                        MultiHopVerificationErrorCode.SYMLINK_REFUSED,
                        hopIndex = expectedIndex,
                        edgeId = hop.edgeId
                    ) {
                        "SDK lock symlink refused at hop $expectedIndex (${hop.edgeId}): $sdkPath; downstream chain invalidated"
                    }
                    verifyRequire(
                        Files.exists(sdkPath, LinkOption.NOFOLLOW_LINKS) &&
                            Files.isRegularFile(sdkPath, LinkOption.NOFOLLOW_LINKS),
                        MultiHopVerificationErrorCode.SDK_LOCK_MISMATCH,
                        hopIndex = expectedIndex,
                        edgeId = hop.edgeId
                    ) {
                        "Missing or invalid SDK lock file at hop $expectedIndex (${hop.edgeId}): $sdkPath; downstream chain invalidated"
                    }
                    val actualSdkSha = MultiHopComposer.sha256File(sdkPath.toRealPath())
                    verifyRequire(
                        actualSdkSha == recordedSdkSha,
                        MultiHopVerificationErrorCode.SDK_LOCK_MISMATCH,
                        hopIndex = expectedIndex,
                        edgeId = hop.edgeId
                    ) {
                        "Tampered or changed SDK lock at hop $expectedIndex (${hop.edgeId}): disk=$actualSdkSha, receipt=$recordedSdkSha; downstream chain invalidated"
                    }
                }
            } else {
                verifyRequire(
                    hop.sdkLockSha256 == null && hop.sdkLockPath == null,
                    MultiHopVerificationErrorCode.SDK_LOCK_MISMATCH,
                    hopIndex = expectedIndex,
                    edgeId = hop.edgeId
                ) {
                    "Hop $expectedIndex (${hop.edgeId}) does not require an SDK lock, but receipt recorded sdkLockSha256=${hop.sdkLockSha256}, sdkLockPath=${hop.sdkLockPath}"
                }
            }

            val resolvedInputDir = resolveReceiptPath(receiptBase, hop.inputDir, expectedIndex, hop.edgeId)
            if (index > 0 && resolvedInputDir != sourceDir && resolvedInputDir != rawSourceDir) {
                requireContainedNoSymlinkComponents(
                    resolved = resolvedInputDir,
                    rawRoot = rawIntermediateRoot,
                    canonicalRoot = intermediateRoot,
                    label = "hop[$expectedIndex].inputDir",
                    allowEqual = false,
                    hopIndex = expectedIndex,
                    edgeId = hop.edgeId
                )
            }
            val hopInputDir = requireExistingCanonicalDirectory(
                resolvedInputDir,
                "hop[$expectedIndex].inputDir",
                hopIndex = expectedIndex,
                edgeId = hop.edgeId
            )
            verifyRequire(
                seenInputDirs.add(hopInputDir),
                MultiHopVerificationErrorCode.DUPLICATE_OR_FORKED_HOP,
                hopIndex = expectedIndex,
                edgeId = hop.edgeId
            ) {
                "Forked hop $expectedIndex (${hop.edgeId}) reuses already-consumed inputDir: $hopInputDir"
            }
            verifyRequire(
                hopInputDir == expectedInputDir,
                MultiHopVerificationErrorCode.BROKEN_CHAIN_LINK,
                hopIndex = expectedIndex,
                edgeId = hop.edgeId
            ) {
                "Hop $expectedIndex (${hop.edgeId}) inputDir ($hopInputDir) does not match previous directory ($expectedInputDir)"
            }

            val hopInputSha = verifySha256(
                hop.inputInventorySha256,
                "hop[$expectedIndex].inputInventorySha256",
                MultiHopVerificationErrorCode.BROKEN_CHAIN_LINK,
                hopIndex = expectedIndex,
                edgeId = hop.edgeId
            )
            val hopOutputSha = verifySha256(
                hop.outputInventorySha256,
                "hop[$expectedIndex].outputInventorySha256",
                MultiHopVerificationErrorCode.TAMPERED_INVENTORY,
                hopIndex = expectedIndex,
                edgeId = hop.edgeId
            )
            verifyRequire(
                hopInputSha == expectedInputSha,
                MultiHopVerificationErrorCode.BROKEN_CHAIN_LINK,
                hopIndex = expectedIndex,
                edgeId = hop.edgeId
            ) {
                "Broken chain link at hop $expectedIndex (${hop.edgeId}): inputInventorySha256=$hopInputSha != previous outputInventorySha256=$expectedInputSha"
            }

            val resolvedOutputDir = resolveReceiptPath(receiptBase, hop.outputDir, expectedIndex, hop.edgeId)
            requireContainedNoSymlinkComponents(
                resolved = resolvedOutputDir,
                rawRoot = rawIntermediateRoot,
                canonicalRoot = intermediateRoot,
                label = "hop[$expectedIndex].outputDir",
                allowEqual = false,
                hopIndex = expectedIndex,
                edgeId = hop.edgeId
            )
            val hopOutputDir = requireExistingCanonicalDirectory(
                resolvedOutputDir,
                "hop[$expectedIndex].outputDir",
                hopIndex = expectedIndex,
                edgeId = hop.edgeId
            )
            verifyRequire(
                hopOutputDir.startsWith(intermediateRoot) && hopOutputDir != intermediateRoot,
                MultiHopVerificationErrorCode.PATH_TRAVERSAL_OR_ESCAPE,
                hopIndex = expectedIndex,
                edgeId = hop.edgeId
            ) {
                "Hop $expectedIndex (${hop.edgeId}) outputDir escapes intermediateRoot: $hopOutputDir"
            }
            verifyRequire(
                hopOutputDir != sourceDir,
                MultiHopVerificationErrorCode.PATH_TRAVERSAL_OR_ESCAPE,
                hopIndex = expectedIndex,
                edgeId = hop.edgeId
            ) {
                "Hop $expectedIndex (${hop.edgeId}) outputDir overlaps sourceDir: $hopOutputDir"
            }
            verifyRequire(
                seenOutputDirs.add(hopOutputDir),
                MultiHopVerificationErrorCode.DUPLICATE_OR_FORKED_HOP,
                hopIndex = expectedIndex,
                edgeId = hop.edgeId
            ) {
                "Hop $expectedIndex (${hop.edgeId}) outputDir overlaps another hop: $hopOutputDir"
            }

            val actualOutputSha = try {
                MultiHopComposer.hashDirectoryInventory(hopOutputDir, excludeProjectCopyIgnored = false)
            } catch (error: MultiHopVerificationException) {
                throw MultiHopVerificationException(
                    error.code,
                    "Hop $expectedIndex (${hop.edgeId}) output inventory failed: ${error.message}",
                    hopIndex = expectedIndex,
                    edgeId = hop.edgeId,
                    cause = error
                )
            }
            verifyRequire(
                actualOutputSha == hopOutputSha,
                MultiHopVerificationErrorCode.TAMPERED_INVENTORY,
                hopIndex = expectedIndex,
                edgeId = hop.edgeId
            ) {
                "Tampered intermediate inventory at hop $expectedIndex (${hop.edgeId}): disk=$actualOutputSha, receipt=$hopOutputSha"
            }

            verifyBoundFile(
                receiptBase,
                rawIntermediateRoot,
                intermediateRoot,
                hop.reportPath,
                hop.reportSha256,
                "hop[$expectedIndex].report",
                expectedIndex,
                hop.edgeId
            )
            verifyBoundFile(
                receiptBase,
                rawIntermediateRoot,
                intermediateRoot,
                hop.ruleReportPath,
                hop.ruleReportSha256,
                "hop[$expectedIndex].ruleReport",
                expectedIndex,
                hop.edgeId
            )

            val hopHasProvenance = hop.hopProvenanceSha256 != null || hop.previousHopProvenanceSha256 != null
            if (hasProvenanceChain == null) {
                hasProvenanceChain = hopHasProvenance
            } else {
                verifyRequire(
                    hopHasProvenance == hasProvenanceChain,
                    MultiHopVerificationErrorCode.PROVENANCE_CHAIN_INVALID,
                    hopIndex = expectedIndex,
                    edgeId = hop.edgeId
                ) {
                    "Inconsistent provenance chain binding at hop $expectedIndex (${hop.edgeId}); downstream chain invalidated"
                }
            }
            if (hopHasProvenance) {
                val recordedPrevProv = verifySha256(
                    hop.previousHopProvenanceSha256,
                    "hop[$expectedIndex].previousHopProvenanceSha256",
                    MultiHopVerificationErrorCode.PROVENANCE_CHAIN_INVALID,
                    hopIndex = expectedIndex,
                    edgeId = hop.edgeId
                )
                val recordedHopProv = verifySha256(
                    hop.hopProvenanceSha256,
                    "hop[$expectedIndex].hopProvenanceSha256",
                    MultiHopVerificationErrorCode.PROVENANCE_CHAIN_INVALID,
                    hopIndex = expectedIndex,
                    edgeId = hop.edgeId
                )
                verifyRequire(
                    recordedPrevProv == expectedPrevProvenanceSha,
                    MultiHopVerificationErrorCode.PROVENANCE_CHAIN_INVALID,
                    hopIndex = expectedIndex,
                    edgeId = hop.edgeId
                ) {
                    "Broken provenance chain at hop $expectedIndex (${hop.edgeId}): " +
                        "previousHopProvenanceSha256=$recordedPrevProv != expected=$expectedPrevProvenanceSha; downstream chain invalidated"
                }
                val computedHopProv = MultiHopComposer.computeHopProvenanceSha256(
                    hopIndex = expectedIndex,
                    edgeId = hop.edgeId,
                    from = hop.from,
                    to = hop.to,
                    producerSha256 = effectiveHopProducerSha,
                    sdkLockSha256 = hop.sdkLockSha256,
                    rulePackRevisions = hop.rulePackRevisions,
                    inputInventorySha256 = hopInputSha,
                    outputInventorySha256 = hopOutputSha,
                    previousHopProvenanceSha256 = recordedPrevProv
                )
                verifyRequire(
                    recordedHopProv == computedHopProv,
                    MultiHopVerificationErrorCode.PROVENANCE_CHAIN_INVALID,
                    hopIndex = expectedIndex,
                    edgeId = hop.edgeId
                ) {
                    "Provenance hash mismatch at hop $expectedIndex (${hop.edgeId}): " +
                        "recorded=$recordedHopProv != computed=$computedHopProv; downstream chain invalidated"
                }
                expectedPrevProvenanceSha = recordedHopProv
            }

            expectedCoord = hopTo
            expectedInputSha = hopOutputSha
            expectedInputDir = hopOutputDir
        }

        verifyRequire(expectedCoord == receiptTo, MultiHopVerificationErrorCode.BROKEN_CHAIN_LINK) {
            "Receipt final hop target $expectedCoord does not match receipt target $receiptTo"
        }

        if (receipt.finalOutputDir != null || receipt.finalOutputInventorySha256 != null) {
            val finalOutputDirRaw = receipt.finalOutputDir
            val finalOutputShaRaw = receipt.finalOutputInventorySha256
            if (finalOutputDirRaw == null || finalOutputShaRaw == null) {
                throw MultiHopVerificationException(
                    MultiHopVerificationErrorCode.BROKEN_CHAIN_LINK,
                    "Receipt finalOutputDir and finalOutputInventorySha256 must either both be set or both be null"
                )
            }
            val finalRecordedSha = verifySha256(
                finalOutputShaRaw,
                "finalOutputInventorySha256",
                MultiHopVerificationErrorCode.TAMPERED_INVENTORY
            )
            verifyRequire(finalRecordedSha == expectedInputSha, MultiHopVerificationErrorCode.BROKEN_CHAIN_LINK) {
                "Receipt finalOutputInventorySha256 ($finalRecordedSha) does not match final hop output ($expectedInputSha)"
            }
            val finalDir = requireExistingCanonicalDirectory(
                resolveReceiptPath(receiptBase, finalOutputDirRaw),
                "finalOutputDir"
            )
            verifyRequire(
                !finalDir.startsWith(sourceDir) && !sourceDir.startsWith(finalDir) &&
                    !finalDir.startsWith(intermediateRoot) && !intermediateRoot.startsWith(finalDir),
                MultiHopVerificationErrorCode.PATH_TRAVERSAL_OR_ESCAPE
            ) {
                "Receipt finalOutputDir ($finalDir) overlaps sourceDir or intermediateRoot"
            }
            val actualFinalSha = MultiHopComposer.hashDirectoryInventory(finalDir, excludeProjectCopyIgnored = false)
            verifyRequire(actualFinalSha == finalRecordedSha, MultiHopVerificationErrorCode.TAMPERED_INVENTORY) {
                "Tampered final output inventory: disk=$actualFinalSha, receipt=$finalRecordedSha"
            }
        }

        return MultiHopVerificationResult(receipt, canonicalReceiptPath, receipt.hops.size)
    }

    fun verifyChainReopen(
        receiptPath: Path,
        expectedProducerSha256: String? = null,
        expectedSdkLockSha256ByEdge: Map<String, String> = emptyMap()
    ): MultiHopVerificationResult {
        val verified = verifyReceipt(receiptPath, expectedProducerSha256)
        val hopsByEdge = verified.receipt.hops.associateBy { it.edgeId }
        for ((edgeId, expectedLockSha) in expectedSdkLockSha256ByEdge) {
            val expected = verifySha256(
                expectedLockSha,
                "expectedSdkLockSha256[$edgeId]",
                MultiHopVerificationErrorCode.SDK_LOCK_MISMATCH,
                edgeId = edgeId
            )
            val hop = hopsByEdge[edgeId]
                ?: throw MultiHopVerificationException(
                    MultiHopVerificationErrorCode.SDK_LOCK_MISMATCH,
                    "Chain reopen references edge '$edgeId' absent from receipt",
                    edgeId = edgeId
                )
            verifyRequire(
                hop.sdkLockSha256 == expected,
                MultiHopVerificationErrorCode.SDK_LOCK_MISMATCH,
                hopIndex = hop.hopIndex,
                edgeId = edgeId
            ) {
                "Chain reopen SDK lock mismatch at hop ${hop.hopIndex} ($edgeId): " +
                    "receipt=${hop.sdkLockSha256}, expected=$expected; downstream chain invalidated"
            }
        }
        return verified
    }

    fun verifyStrictReplay(
        receiptPath: Path,
        expectedProducerSha256: String? = null,
        expectedSdkLockSha256ByEdge: Map<String, String> = emptyMap()
    ): MultiHopVerificationResult {
        val verified = verifyChainReopen(receiptPath, expectedProducerSha256, expectedSdkLockSha256ByEdge)
        enforceStrictReplayInvariants(verified)
        return verified
    }

    private fun enforceStrictReplayInvariants(verified: MultiHopVerificationResult): String {
        val receipt = verified.receipt
        val receiptBase = verified.receiptPath.parent
        val sourceDir = requireExistingCanonicalDirectory(resolveReceiptPath(receiptBase, receipt.sourceDir), "sourceDir")
        val intermediateRoot = requireExistingCanonicalDirectory(
            resolveReceiptPath(receiptBase, receipt.intermediateRoot),
            "intermediateRoot"
        )
        val finalDir = receipt.finalOutputDir?.let {
            requireExistingCanonicalDirectory(resolveReceiptPath(receiptBase, it), "finalOutputDir")
        }

        val hopRoots = mutableListOf<Pair<Int, Path>>()
        val hopOutputDirs = mutableListOf<Pair<Int, Path>>()
        val seenReportFiles = linkedSetOf<Path>()
        val seenRuleReportFiles = linkedSetOf<Path>()
        val provenanceLeaves = mutableListOf<String>()

        for (hop in receipt.hops) {
            val prevProv = hop.previousHopProvenanceSha256
            val hopProv = hop.hopProvenanceSha256
            if (hop.producerSha256 == null || prevProv == null || hopProv == null) {
                throw MultiHopVerificationException(
                    MultiHopVerificationErrorCode.PROVENANCE_CHAIN_INVALID,
                    "Strict replay check requires complete per-hop Merkle provenance binding at hop ${hop.hopIndex} (${hop.edgeId})",
                    hopIndex = hop.hopIndex,
                    edgeId = hop.edgeId
                )
            }
            provenanceLeaves += hopProv

            val hopOutputDir = requireExistingCanonicalDirectory(
                resolveReceiptPath(receiptBase, hop.outputDir, hop.hopIndex, hop.edgeId),
                "hop[${hop.hopIndex}].outputDir",
                hop.hopIndex,
                hop.edgeId
            )
            val hopRoot = hopOutputDir.parent
                ?: throw MultiHopVerificationException(
                    MultiHopVerificationErrorCode.PATH_TRAVERSAL_OR_ESCAPE,
                    "Strict replay check requires hop ${hop.hopIndex} (${hop.edgeId}) to reside in its own isolated directory inside intermediateRoot: $hopOutputDir",
                    hopIndex = hop.hopIndex,
                    edgeId = hop.edgeId
                )
            verifyRequire(
                hopRoot.startsWith(intermediateRoot) && hopRoot != intermediateRoot,
                MultiHopVerificationErrorCode.PATH_TRAVERSAL_OR_ESCAPE,
                hopIndex = hop.hopIndex,
                edgeId = hop.edgeId
            ) {
                "Strict replay check requires hop ${hop.hopIndex} (${hop.edgeId}) to reside in its own isolated directory inside intermediateRoot: $hopOutputDir"
            }

            // Pairwise non-overlapping hop output trees and hop temp roots.
            for ((otherIdx, otherOut) in hopOutputDirs) {
                verifyRequire(
                    !hopOutputDir.startsWith(otherOut) && !otherOut.startsWith(hopOutputDir),
                    MultiHopVerificationErrorCode.DUPLICATE_OR_FORKED_HOP,
                    hopIndex = hop.hopIndex,
                    edgeId = hop.edgeId
                ) {
                    "Strict replay check detected overlapping hop output trees between hop $otherIdx ($otherOut) and hop ${hop.hopIndex} ($hopOutputDir)"
                }
            }
            for ((otherIdx, otherRoot) in hopRoots) {
                verifyRequire(
                    !hopRoot.startsWith(otherRoot) && !otherRoot.startsWith(hopRoot),
                    MultiHopVerificationErrorCode.DUPLICATE_OR_FORKED_HOP,
                    hopIndex = hop.hopIndex,
                    edgeId = hop.edgeId
                ) {
                    "Strict replay check detected overlapping hop isolated roots between hop $otherIdx ($otherRoot) and hop ${hop.hopIndex} ($hopRoot)"
                }
            }
            verifyRequire(
                !hopRoot.startsWith(sourceDir) && !sourceDir.startsWith(hopRoot),
                MultiHopVerificationErrorCode.PATH_TRAVERSAL_OR_ESCAPE,
                hopIndex = hop.hopIndex,
                edgeId = hop.edgeId
            ) {
                "Strict replay check detected hop ${hop.hopIndex} root overlapping sourceDir: $hopRoot"
            }
            if (finalDir != null) {
                verifyRequire(
                    !hopRoot.startsWith(finalDir) && !finalDir.startsWith(hopRoot) &&
                        !hopOutputDir.startsWith(finalDir) && !finalDir.startsWith(hopOutputDir),
                    MultiHopVerificationErrorCode.PATH_TRAVERSAL_OR_ESCAPE,
                    hopIndex = hop.hopIndex,
                    edgeId = hop.edgeId
                ) {
                    "Strict replay check detected hop ${hop.hopIndex} tree overlapping finalOutputDir: $hopRoot"
                }
            }
            hopRoots += hop.hopIndex to hopRoot
            hopOutputDirs += hop.hopIndex to hopOutputDir

            // Distinct raw report / rule-report files confined to each hop's own isolated root and outside its project tree.
            val reportFile = resolveReceiptPath(receiptBase, hop.reportPath, hop.hopIndex, hop.edgeId).toRealPath()
            val ruleReportFile = resolveReceiptPath(receiptBase, hop.ruleReportPath, hop.hopIndex, hop.edgeId).toRealPath()
            verifyRequire(
                reportFile != ruleReportFile,
                MultiHopVerificationErrorCode.TAMPERED_ARTIFACT,
                hopIndex = hop.hopIndex,
                edgeId = hop.edgeId
            ) {
                "Strict replay check requires distinct reportPath and ruleReportPath at hop ${hop.hopIndex} (${hop.edgeId})"
            }
            verifyRequire(
                reportFile.startsWith(hopRoot) && !reportFile.startsWith(hopOutputDir),
                MultiHopVerificationErrorCode.PATH_TRAVERSAL_OR_ESCAPE,
                hopIndex = hop.hopIndex,
                edgeId = hop.edgeId
            ) {
                "Strict replay check requires hop ${hop.hopIndex} reportPath ($reportFile) inside its own hop root ($hopRoot) and outside its project output dir"
            }
            verifyRequire(
                ruleReportFile.startsWith(hopRoot) && !ruleReportFile.startsWith(hopOutputDir),
                MultiHopVerificationErrorCode.PATH_TRAVERSAL_OR_ESCAPE,
                hopIndex = hop.hopIndex,
                edgeId = hop.edgeId
            ) {
                "Strict replay check requires hop ${hop.hopIndex} ruleReportPath ($ruleReportFile) inside its own hop root ($hopRoot) and outside its project output dir"
            }
            verifyRequire(
                seenReportFiles.add(reportFile),
                MultiHopVerificationErrorCode.DUPLICATE_OR_FORKED_HOP,
                hopIndex = hop.hopIndex,
                edgeId = hop.edgeId
            ) {
                "Strict replay check detected shared/duplicate raw report file across hops: $reportFile"
            }
            verifyRequire(
                seenRuleReportFiles.add(ruleReportFile),
                MultiHopVerificationErrorCode.DUPLICATE_OR_FORKED_HOP,
                hopIndex = hop.hopIndex,
                edgeId = hop.edgeId
            ) {
                "Strict replay check detected shared/duplicate rule report file across hops: $ruleReportFile"
            }
        }

        return MultiHopComposer.computeChainMerkleRootSha256(receipt.sourceInventorySha256, provenanceLeaves)
    }

    private fun resolveExpectedSdkLocks(
        expectedSdkLockSha256ByEdge: Map<String, String>,
        expectedSdkLockMapFile: Path?
    ): Map<String, String> {
        val combined = linkedMapOf<String, String>()
        if (expectedSdkLockMapFile != null) {
            val loaded = try {
                SdkLockMap.load(expectedSdkLockMapFile, routesById.keys)
            } catch (error: MultiHopVerificationException) {
                throw error
            } catch (error: IllegalArgumentException) {
                throw MultiHopVerificationException(
                    MultiHopVerificationErrorCode.SDK_LOCK_MISMATCH,
                    error.message ?: "Invalid expected SDK lock map: $expectedSdkLockMapFile",
                    cause = error
                )
            }
            for ((edgeId, lockFile) in loaded) {
                combined[edgeId] = MultiHopComposer.sha256File(lockFile)
            }
        }
        for ((edgeId, sha) in expectedSdkLockSha256ByEdge) {
            val existing = combined[edgeId]
            if (existing != null && existing != sha) {
                throw MultiHopVerificationException(
                    MultiHopVerificationErrorCode.SDK_LOCK_MISMATCH,
                    "Conflicting expected SDK lock SHA-256 for edge '$edgeId': map=$existing, explicit=$sha",
                    edgeId = edgeId
                )
            }
            combined[edgeId] = sha
        }
        return combined
    }

    fun exportReceiptBundle(
        receiptPath: Path,
        bundleOut: Path,
        expectedProducerSha256: String? = null,
        expectedSdkLockSha256ByEdge: Map<String, String> = emptyMap(),
        expectedSdkLockMapFile: Path? = null
    ): MultiHopBundleExportResult {
        val combinedExpectedSdkLocks = resolveExpectedSdkLocks(expectedSdkLockSha256ByEdge, expectedSdkLockMapFile)
        val verified = verifyChainReopen(receiptPath, expectedProducerSha256, combinedExpectedSdkLocks)
        val merkleRoot = enforceStrictReplayInvariants(verified)

        val receipt = verified.receipt
        val receiptBase = verified.receiptPath.parent
        val sourceDir = requireExistingCanonicalDirectory(resolveReceiptPath(receiptBase, receipt.sourceDir), "sourceDir")
        val intermediateRoot = requireExistingCanonicalDirectory(
            resolveReceiptPath(receiptBase, receipt.intermediateRoot),
            "intermediateRoot"
        )
        val finalDir = receipt.finalOutputDir?.let {
            requireExistingCanonicalDirectory(resolveReceiptPath(receiptBase, it), "finalOutputDir")
        }

        val resolvedBundleOut = resolveTargetPath(bundleOut)
        verifyRequire(!Files.isSymbolicLink(bundleOut), MultiHopVerificationErrorCode.SYMLINK_REFUSED) {
            "Refusing to export receipt bundle to symbolic link: $bundleOut"
        }
        verifyRequire(!Files.exists(resolvedBundleOut, LinkOption.NOFOLLOW_LINKS), MultiHopVerificationErrorCode.TAMPERED_ARTIFACT) {
            "Receipt bundle output already exists; refusing to overwrite: $resolvedBundleOut"
        }
        verifyRequire(
            !resolvedBundleOut.startsWith(sourceDir) &&
                !resolvedBundleOut.startsWith(intermediateRoot) &&
                (finalDir == null || !resolvedBundleOut.startsWith(finalDir)),
            MultiHopVerificationErrorCode.PATH_TRAVERSAL_OR_ESCAPE
        ) {
            "Receipt bundle output must reside outside sourceDir, intermediateRoot, and finalOutputDir: $resolvedBundleOut"
        }

        val bundleParent = requireNotNull(resolvedBundleOut.parent) {
            "Receipt bundle output must have a parent directory: $resolvedBundleOut"
        }
        bundleParent.createDirectories()
        val canonicalBundleParent = bundleParent.toRealPath()
        val canonicalBundleOut = canonicalBundleParent.resolve(resolvedBundleOut.fileName)
        val receiptSha = MultiHopComposer.sha256File(verified.receiptPath)
        val finalInvSha = receipt.finalOutputInventorySha256 ?: receipt.hops.last().outputInventorySha256

        val hopEntries = receipt.hops.map { hop ->
            val fromCoord = PlatformCoordinate.parse(hop.from)
            val toCoord = PlatformCoordinate.parse(hop.to)
            MultiHopBundleHopEntry(
                crossLoader = fromCoord.loader != toCoord.loader,
                edgeId = hop.edgeId,
                from = hop.from,
                hopIndex = hop.hopIndex,
                hopProvenanceSha256 = requireNotNull(hop.hopProvenanceSha256),
                inputDir = hop.inputDir,
                inputInventorySha256 = hop.inputInventorySha256,
                outputDir = hop.outputDir,
                outputInventorySha256 = hop.outputInventorySha256,
                previousHopProvenanceSha256 = requireNotNull(hop.previousHopProvenanceSha256),
                reportPath = hop.reportPath,
                reportSha256 = hop.reportSha256,
                ruleReportPath = hop.ruleReportPath,
                ruleReportSha256 = hop.ruleReportSha256,
                sdkLockSha256 = hop.sdkLockSha256,
                to = hop.to
            )
        }

        val unsigned = MultiHopReceiptBundle(
            schema = MultiHopComposer.BUNDLE_SCHEMA,
            receiptSchema = receipt.schema,
            receiptPath = serializePath(canonicalBundleParent, verified.receiptPath),
            receiptSha256 = receiptSha,
            from = receipt.from,
            to = receipt.to,
            allowExperimental = receipt.allowExperimental,
            plannedEdges = receipt.plannedEdges,
            hopsCount = receipt.hops.size,
            producerSha256 = receipt.producerSha256,
            sourceInventorySha256 = receipt.sourceInventorySha256,
            finalOutputInventorySha256 = finalInvSha,
            merkleRootSha256 = merkleRoot,
            distinctHopTreeCount = receipt.hops.size,
            distinctReportCount = receipt.hops.size,
            distinctRuleReportCount = receipt.hops.size,
            hops = hopEntries,
            bundleDigestSha256 = ""
        )
        val signed = unsigned.copy(bundleDigestSha256 = MultiHopComposer.computeBundleDigestSha256(unsigned))
        val rendered = MultiHopComposer.formatBundleJson(signed)
        MultiHopComposer.validateBundleJsonSchema(rendered)
        canonicalBundleOut.writeText(rendered + "\n")
        return MultiHopBundleExportResult(signed, canonicalBundleOut, verified)
    }

    fun verifyReceiptBundleReport(
        bundlePath: Path,
        expectedReceiptPath: Path? = null,
        expectedProducerSha256: String? = null,
        expectedSdkLockSha256ByEdge: Map<String, String> = emptyMap(),
        expectedSdkLockMapFile: Path? = null
    ): MultiHopVerificationReport {
        val displayBundlePath = bundlePath.toAbsolutePath().normalize().toString().replace('\\', '/')
        val displayReceiptPath = expectedReceiptPath?.toAbsolutePath()?.normalize()?.toString()?.replace('\\', '/')
            ?: displayBundlePath
        val reopenRequested = expectedProducerSha256 != null ||
            expectedSdkLockSha256ByEdge.isNotEmpty() ||
            expectedSdkLockMapFile != null
        var expectedSdkCount = expectedSdkLockSha256ByEdge.size
        try {
            val combinedExpectedSdkLocks = resolveExpectedSdkLocks(expectedSdkLockSha256ByEdge, expectedSdkLockMapFile)
            expectedSdkCount = combinedExpectedSdkLocks.size

            verifyRequire(!Files.isSymbolicLink(bundlePath), MultiHopVerificationErrorCode.SYMLINK_REFUSED) {
                "Multi-hop receipt bundle symlink refused: $bundlePath"
            }
            verifyRequire(
                Files.exists(bundlePath, LinkOption.NOFOLLOW_LINKS) &&
                    Files.isRegularFile(bundlePath, LinkOption.NOFOLLOW_LINKS),
                MultiHopVerificationErrorCode.RECEIPT_NOT_FOUND_OR_SYMLINK
            ) {
                "Multi-hop receipt bundle must be an existing regular file: $bundlePath"
            }
            val canonicalBundlePath = bundlePath.toRealPath()
            val bundleBase = canonicalBundlePath.parent
            val bundle = try {
                MultiHopComposer.prettyJson.decodeFromString(
                    MultiHopReceiptBundle.serializer(),
                    Files.readString(canonicalBundlePath)
                )
            } catch (error: Exception) {
                throw MultiHopVerificationException(
                    MultiHopVerificationErrorCode.MALFORMED_RECEIPT_JSON,
                    "Malformed multi-hop receipt bundle JSON ($bundlePath): ${error.message}",
                    cause = error
                )
            }

            verifyRequire(bundle.schema == MultiHopComposer.BUNDLE_SCHEMA, MultiHopVerificationErrorCode.UNSUPPORTED_SCHEMA) {
                "Unsupported multi-hop bundle schema: '${bundle.schema}' (expected '${MultiHopComposer.BUNDLE_SCHEMA}')"
            }
            verifyRequire(bundle.receiptSchema == MultiHopComposer.RECEIPT_SCHEMA, MultiHopVerificationErrorCode.UNSUPPORTED_SCHEMA) {
                "Unsupported receiptSchema in bundle: '${bundle.receiptSchema}'"
            }
            val recordedDigest = verifySha256(bundle.bundleDigestSha256, "bundleDigestSha256", MultiHopVerificationErrorCode.TAMPERED_ARTIFACT)
            val computedDigest = MultiHopComposer.computeBundleDigestSha256(bundle)
            verifyRequire(recordedDigest == computedDigest, MultiHopVerificationErrorCode.TAMPERED_ARTIFACT) {
                "Tampered multi-hop receipt bundle digest: recorded=$recordedDigest != computed=$computedDigest"
            }

            val resolvedReceipt = resolveReceiptPath(bundleBase, bundle.receiptPath)
            verifyRequire(!Files.isSymbolicLink(resolvedReceipt), MultiHopVerificationErrorCode.SYMLINK_REFUSED) {
                "Bundle references a symbolic link receipt: $resolvedReceipt"
            }
            verifyRequire(
                Files.exists(resolvedReceipt, LinkOption.NOFOLLOW_LINKS) &&
                    Files.isRegularFile(resolvedReceipt, LinkOption.NOFOLLOW_LINKS),
                MultiHopVerificationErrorCode.RECEIPT_NOT_FOUND_OR_SYMLINK
            ) {
                "Bundle references missing or non-regular receipt: $resolvedReceipt"
            }
            val canonicalReceipt = resolvedReceipt.toRealPath()
            if (expectedReceiptPath != null) {
                verifyRequire(!Files.isSymbolicLink(expectedReceiptPath), MultiHopVerificationErrorCode.SYMLINK_REFUSED) {
                    "Expected receipt path symlink refused: $expectedReceiptPath"
                }
                verifyRequire(
                    Files.exists(expectedReceiptPath, LinkOption.NOFOLLOW_LINKS) &&
                        Files.isRegularFile(expectedReceiptPath, LinkOption.NOFOLLOW_LINKS),
                    MultiHopVerificationErrorCode.RECEIPT_NOT_FOUND_OR_SYMLINK
                ) {
                    "Expected receipt path must be an existing regular file: $expectedReceiptPath"
                }
                verifyRequire(expectedReceiptPath.toRealPath() == canonicalReceipt, MultiHopVerificationErrorCode.TAMPERED_ARTIFACT) {
                    "Bundle receiptPath ($canonicalReceipt) does not match requested receipt (${expectedReceiptPath.toRealPath()})"
                }
            }

            val recordedReceiptSha = verifySha256(bundle.receiptSha256, "receiptSha256", MultiHopVerificationErrorCode.TAMPERED_ARTIFACT)
            val actualReceiptSha = MultiHopComposer.sha256File(canonicalReceipt)
            verifyRequire(actualReceiptSha == recordedReceiptSha, MultiHopVerificationErrorCode.TAMPERED_ARTIFACT) {
                "Bundle receiptSha256 mismatch on disk: actual=$actualReceiptSha, bundle=$recordedReceiptSha"
            }

            val verified = verifyChainReopen(canonicalReceipt, expectedProducerSha256, combinedExpectedSdkLocks)
            val liveMerkleRoot = enforceStrictReplayInvariants(verified)
            val rec = verified.receipt
            val liveFinalInvSha = rec.finalOutputInventorySha256 ?: rec.hops.last().outputInventorySha256

            verifyRequire(
                bundle.from == rec.from &&
                    bundle.to == rec.to &&
                    bundle.allowExperimental == rec.allowExperimental &&
                    bundle.plannedEdges == rec.plannedEdges &&
                    bundle.hopsCount == rec.hops.size &&
                    bundle.producerSha256 == rec.producerSha256 &&
                    bundle.sourceInventorySha256 == rec.sourceInventorySha256 &&
                    bundle.finalOutputInventorySha256 == liveFinalInvSha &&
                    bundle.distinctHopTreeCount == rec.hops.size &&
                    bundle.distinctReportCount == rec.hops.size &&
                    bundle.distinctRuleReportCount == rec.hops.size,
                MultiHopVerificationErrorCode.TAMPERED_ARTIFACT
            ) {
                "Multi-hop bundle metadata disagrees with verified receipt"
            }
            verifyRequire(bundle.merkleRootSha256 == liveMerkleRoot, MultiHopVerificationErrorCode.PROVENANCE_CHAIN_INVALID) {
                "Multi-hop bundle merkleRootSha256 (${bundle.merkleRootSha256}) disagrees with verified Merkle root ($liveMerkleRoot)"
            }
            verifyRequire(bundle.hops.size == rec.hops.size, MultiHopVerificationErrorCode.TAMPERED_ARTIFACT) {
                "Multi-hop bundle hop count (${bundle.hops.size}) disagrees with verified receipt (${rec.hops.size})"
            }
            for ((idx, bHop) in bundle.hops.withIndex()) {
                val rHop = rec.hops[idx]
                val expectedCross = PlatformCoordinate.parse(rHop.from).loader != PlatformCoordinate.parse(rHop.to).loader
                verifyRequire(
                    bHop.hopIndex == rHop.hopIndex &&
                        bHop.edgeId == rHop.edgeId &&
                        bHop.from == rHop.from &&
                        bHop.to == rHop.to &&
                        bHop.crossLoader == expectedCross &&
                        bHop.sdkLockSha256 == rHop.sdkLockSha256 &&
                        bHop.inputDir == rHop.inputDir &&
                        bHop.outputDir == rHop.outputDir &&
                        bHop.inputInventorySha256 == rHop.inputInventorySha256 &&
                        bHop.outputInventorySha256 == rHop.outputInventorySha256 &&
                        bHop.previousHopProvenanceSha256 == rHop.previousHopProvenanceSha256 &&
                        bHop.hopProvenanceSha256 == rHop.hopProvenanceSha256 &&
                        bHop.reportPath == rHop.reportPath &&
                        bHop.reportSha256 == rHop.reportSha256 &&
                        bHop.ruleReportPath == rHop.ruleReportPath &&
                        bHop.ruleReportSha256 == rHop.ruleReportSha256,
                    MultiHopVerificationErrorCode.TAMPERED_ARTIFACT,
                    hopIndex = rHop.hopIndex,
                    edgeId = rHop.edgeId
                ) {
                    "Multi-hop bundle hop ${rHop.hopIndex} (${rHop.edgeId}) disagrees with verified receipt"
                }
            }

            return MultiHopVerificationReport(
                schema = MultiHopComposer.VERIFICATION_SCHEMA,
                dryRun = true,
                verified = true,
                receiptPath = canonicalReceipt.toString().replace('\\', '/'),
                receiptSchema = rec.schema,
                from = rec.from,
                to = rec.to,
                hops = verified.verifiedHops,
                producerSha256 = rec.producerSha256,
                sourceInventorySha256 = rec.sourceInventorySha256,
                finalOutputInventorySha256 = liveFinalInvSha,
                finalHopProvenanceSha256 = rec.hops.lastOrNull()?.hopProvenanceSha256,
                merkleRootSha256 = liveMerkleRoot,
                chainReopenChecked = reopenRequested,
                expectedSdkLockCount = combinedExpectedSdkLocks.size,
                strictReplayChecked = true,
                distinctHopTreesVerified = true,
                distinctHopReportsVerified = true,
                bundleVerified = true,
                bundlePath = canonicalBundlePath.toString().replace('\\', '/'),
                bundleDigestSha256 = recordedDigest,
                diagnostics = emptyList()
            )
        } catch (error: MultiHopVerificationException) {
            return MultiHopVerificationReport(
                schema = MultiHopComposer.VERIFICATION_SCHEMA,
                dryRun = true,
                verified = false,
                receiptPath = displayReceiptPath,
                chainReopenChecked = reopenRequested,
                expectedSdkLockCount = expectedSdkCount,
                strictReplayChecked = true,
                bundleVerified = false,
                bundlePath = displayBundlePath,
                diagnostics = listOf(
                    MultiHopVerificationDiagnostic(
                        code = error.code,
                        message = error.message ?: "Multi-hop receipt bundle verification failed",
                        hopIndex = error.hopIndex,
                        edgeId = error.edgeId
                    )
                )
            )
        } catch (error: IllegalArgumentException) {
            return MultiHopVerificationReport(
                schema = MultiHopComposer.VERIFICATION_SCHEMA,
                dryRun = true,
                verified = false,
                receiptPath = displayReceiptPath,
                chainReopenChecked = reopenRequested,
                expectedSdkLockCount = expectedSdkCount,
                strictReplayChecked = true,
                bundleVerified = false,
                bundlePath = displayBundlePath,
                diagnostics = listOf(
                    MultiHopVerificationDiagnostic(
                        code = MultiHopVerificationErrorCode.VERIFICATION_FAILED,
                        message = error.message ?: "Multi-hop receipt bundle verification failed"
                    )
                )
            )
        }
    }

    fun verifyReceiptReport(
        receiptPath: Path,
        expectedProducerSha256: String? = null,
        expectedSdkLockSha256ByEdge: Map<String, String> = emptyMap(),
        expectedSdkLockMapFile: Path? = null,
        strictReplayCheck: Boolean = false
    ): MultiHopVerificationReport {
        val displayReceiptPath = receiptPath.toAbsolutePath().normalize().toString().replace('\\', '/')
        var expectedSdkCount = expectedSdkLockSha256ByEdge.size
        val reopenRequested = expectedProducerSha256 != null ||
            expectedSdkLockSha256ByEdge.isNotEmpty() ||
            expectedSdkLockMapFile != null
        try {
            val combinedExpectedSdkLocks = resolveExpectedSdkLocks(expectedSdkLockSha256ByEdge, expectedSdkLockMapFile)
            expectedSdkCount = combinedExpectedSdkLocks.size
            val verified = verifyChainReopen(
                receiptPath = receiptPath,
                expectedProducerSha256 = expectedProducerSha256,
                expectedSdkLockSha256ByEdge = combinedExpectedSdkLocks
            )
            val rec = verified.receipt
            val provLeaves = rec.hops.mapNotNull { it.hopProvenanceSha256 }
            val merkleRoot = if (strictReplayCheck) {
                enforceStrictReplayInvariants(verified)
            } else if (provLeaves.size == rec.hops.size) {
                MultiHopComposer.computeChainMerkleRootSha256(rec.sourceInventorySha256, provLeaves)
            } else null
            return MultiHopVerificationReport(
                schema = MultiHopComposer.VERIFICATION_SCHEMA,
                dryRun = true,
                verified = true,
                receiptPath = verified.receiptPath.toString().replace('\\', '/'),
                receiptSchema = rec.schema,
                from = rec.from,
                to = rec.to,
                hops = verified.verifiedHops,
                producerSha256 = rec.producerSha256,
                sourceInventorySha256 = rec.sourceInventorySha256,
                finalOutputInventorySha256 = rec.finalOutputInventorySha256 ?: rec.hops.lastOrNull()?.outputInventorySha256,
                finalHopProvenanceSha256 = rec.hops.lastOrNull()?.hopProvenanceSha256,
                merkleRootSha256 = merkleRoot,
                chainReopenChecked = reopenRequested,
                expectedSdkLockCount = combinedExpectedSdkLocks.size,
                strictReplayChecked = strictReplayCheck,
                distinctHopTreesVerified = strictReplayCheck,
                distinctHopReportsVerified = strictReplayCheck,
                diagnostics = emptyList()
            )
        } catch (error: MultiHopVerificationException) {
            return MultiHopVerificationReport(
                schema = MultiHopComposer.VERIFICATION_SCHEMA,
                dryRun = true,
                verified = false,
                receiptPath = displayReceiptPath,
                chainReopenChecked = reopenRequested,
                expectedSdkLockCount = expectedSdkCount,
                strictReplayChecked = strictReplayCheck,
                diagnostics = listOf(
                    MultiHopVerificationDiagnostic(
                        code = error.code,
                        message = error.message ?: "Multi-hop receipt verification failed",
                        hopIndex = error.hopIndex,
                        edgeId = error.edgeId
                    )
                )
            )
        } catch (error: IllegalArgumentException) {
            return MultiHopVerificationReport(
                schema = MultiHopComposer.VERIFICATION_SCHEMA,
                dryRun = true,
                verified = false,
                receiptPath = displayReceiptPath,
                chainReopenChecked = reopenRequested,
                expectedSdkLockCount = expectedSdkCount,
                strictReplayChecked = strictReplayCheck,
                diagnostics = listOf(
                    MultiHopVerificationDiagnostic(
                        code = MultiHopVerificationErrorCode.VERIFICATION_FAILED,
                        message = error.message ?: "Multi-hop receipt verification failed"
                    )
                )
            )
        }
    }

    private fun validatePlanAgainstRegistry(plan: MultiHopPlan) {
        for (edge in plan.steps) {
            val registered = routesById[edge.id]
            require(registered == edge) {
                "Only exact registered route definitions may execute in multi-hop composition: '${edge.id}'"
            }
        }
    }

    private fun validateSdkLocksUpfront(
        plan: MultiHopPlan,
        sdkLocks: Map<String, Path>
    ): Map<String, Triple<SdkPair?, String?, Path?>> {
        val missing = plan.steps.filter { edge ->
            edge.rulePacks.any { rulePackLookup(it).requiresSdkPair } && edge.id !in sdkLocks
        }.map { it.id }
        require(missing.isEmpty()) {
            "Multi-hop plan requires --sdk-lock-map entries for SDK-locked edge(s): ${missing.joinToString()}"
        }

        val resolved = linkedMapOf<String, Triple<SdkPair?, String?, Path?>>()
        for (edge in plan.steps) {
            val requiresSdk = edge.rulePacks.any { rulePackLookup(it).requiresSdkPair }
            val lockPath = sdkLocks[edge.id]
            if (!requiresSdk && lockPath != null) {
                throw IllegalArgumentException(
                    "Edge '${edge.id}' does not consume an SDK lock, but --sdk-lock-map provided one"
                )
            }
            val context = hopContextFactory(edge, emptyList(), plan.allowExperimental)
            val sdkPair = sdkResolver(lockPath, context)
            val lockSha = lockPath?.let(MultiHopComposer::sha256File)
            if (requiresSdk) {
                requireNotNull(sdkPair) { "SDK lock verification returned null for SDK-locked edge '${edge.id}'" }
                requireNotNull(lockSha) { "Missing SDK lock SHA-256 for edge '${edge.id}'" }
            }
            resolved[edge.id] = Triple(sdkPair, lockSha, lockPath)
        }
        return resolved
    }

    private fun resolveProducerJar(explicitJar: Path?): Pair<Path, String> {
        val jarPath = explicitJar ?: detectCurrentProducerJar()
            ?: throw IllegalArgumentException(
                "Cannot determine exact producer JAR SHA-256 from runtime classpath; pass --producer-jar <modporter.jar>"
            )
        require(Files.exists(jarPath, LinkOption.NOFOLLOW_LINKS) &&
            !Files.isSymbolicLink(jarPath) &&
            Files.isRegularFile(jarPath) &&
            jarPath.name.endsWith(".jar")) {
            "Producer JAR must be an existing regular .jar file: $jarPath"
        }
        val canonical = jarPath.toRealPath()
        MultiHopComposer.validateJarArchiveStrict(canonical)
        return canonical to MultiHopComposer.sha256File(canonical)
    }

    private fun detectCurrentProducerJar(): Path? {
        val location = MultiHopComposer::class.java.protectionDomain?.codeSource?.location ?: return null
        val path = runCatching { Path.of(location.toURI()) }.getOrNull() ?: return null
        return path.takeIf { Files.isRegularFile(it) && it.name.endsWith(".jar") }
    }

    private fun verifyRequire(
        condition: Boolean,
        code: MultiHopVerificationErrorCode,
        hopIndex: Int? = null,
        edgeId: String? = null,
        message: () -> String
    ) {
        if (!condition) {
            throw MultiHopVerificationException(code, message(), hopIndex = hopIndex, edgeId = edgeId)
        }
    }

    private fun verifySha256(
        value: String?,
        label: String,
        code: MultiHopVerificationErrorCode,
        hopIndex: Int? = null,
        edgeId: String? = null
    ): String = try {
        MultiHopComposer.requireValidSha256(value, label)
    } catch (error: IllegalArgumentException) {
        throw MultiHopVerificationException(code, error.message ?: "Invalid SHA-256 for $label", hopIndex, edgeId, error)
    }

    private fun requireContainedNoSymlinkComponents(
        resolved: Path,
        rawRoot: Path,
        canonicalRoot: Path,
        label: String,
        allowEqual: Boolean = false,
        hopIndex: Int? = null,
        edgeId: String? = null
    ) {
        val matchedRoot = when {
            resolved.startsWith(canonicalRoot) -> canonicalRoot
            resolved.startsWith(rawRoot) -> rawRoot
            else -> throw MultiHopVerificationException(
                MultiHopVerificationErrorCode.PATH_TRAVERSAL_OR_ESCAPE,
                "$label escapes intermediateRoot (path traversal refused): $resolved",
                hopIndex = hopIndex,
                edgeId = edgeId
            )
        }
        if (!allowEqual) {
            verifyRequire(
                resolved != matchedRoot,
                MultiHopVerificationErrorCode.PATH_TRAVERSAL_OR_ESCAPE,
                hopIndex = hopIndex,
                edgeId = edgeId
            ) {
                "$label must reside strictly inside intermediateRoot: $resolved"
            }
        }
        val rel = matchedRoot.relativize(resolved)
        var current = canonicalRoot
        for (part in rel) {
            val partStr = part.toString()
            if (partStr.isEmpty() || partStr == ".") continue
            current = current.resolve(part)
            if (Files.isSymbolicLink(current)) {
                throw MultiHopVerificationException(
                    MultiHopVerificationErrorCode.SYMLINK_REFUSED,
                    "Symbolic link component refused for $label: $current",
                    hopIndex = hopIndex,
                    edgeId = edgeId
                )
            }
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS) && current.toRealPath() != current) {
                throw MultiHopVerificationException(
                    MultiHopVerificationErrorCode.SYMLINK_REFUSED,
                    "Non-canonical or junction component refused for $label: $current",
                    hopIndex = hopIndex,
                    edgeId = edgeId
                )
            }
        }
    }

    private fun verifyBoundFile(
        receiptBase: Path,
        rawIntermediateRoot: Path,
        intermediateRoot: Path,
        rawPath: String,
        expectedSha: String,
        label: String,
        hopIndex: Int,
        edgeId: String
    ) {
        val sha = verifySha256(expectedSha, "${label}Sha256", MultiHopVerificationErrorCode.TAMPERED_ARTIFACT, hopIndex, edgeId)
        val resolved = resolveReceiptPath(receiptBase, rawPath, hopIndex, edgeId)
        requireContainedNoSymlinkComponents(
            resolved = resolved,
            rawRoot = rawIntermediateRoot,
            canonicalRoot = intermediateRoot,
            label = label,
            allowEqual = false,
            hopIndex = hopIndex,
            edgeId = edgeId
        )
        verifyRequire(!Files.isSymbolicLink(resolved), MultiHopVerificationErrorCode.SYMLINK_REFUSED, hopIndex, edgeId) {
            "Symbolic link refused for $label file: $resolved"
        }
        verifyRequire(
            Files.exists(resolved, LinkOption.NOFOLLOW_LINKS) &&
                Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS),
            MultiHopVerificationErrorCode.TAMPERED_ARTIFACT,
            hopIndex,
            edgeId
        ) {
            "Missing or invalid $label file: $resolved"
        }
        val canonical = resolved.toRealPath()
        verifyRequire(canonical.startsWith(intermediateRoot), MultiHopVerificationErrorCode.PATH_TRAVERSAL_OR_ESCAPE, hopIndex, edgeId) {
            "$label file escapes intermediateRoot: $canonical"
        }
        val actual = MultiHopComposer.sha256File(canonical)
        verifyRequire(actual == sha, MultiHopVerificationErrorCode.TAMPERED_ARTIFACT, hopIndex, edgeId) {
            "Tampered $label file: disk=$actual, receipt=$sha"
        }
    }

    private fun writeReceipt(path: Path, receipt: MultiHopReceipt) {
        val rendered = MultiHopComposer.prettyJson.encodeToString(MultiHopReceipt.serializer(), receipt)
        MultiHopComposer.validateReceiptJsonSchema(rendered)
        path.writeText(rendered + "\n")
    }

    private fun hopDirName(hopNumber: Int, edgeId: String): String {
        val safeId = edgeId.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return "hop-${hopNumber.toString().padStart(2, '0')}-$safeId"
    }

    private fun requireExistingCanonicalDirectory(
        path: Path,
        label: String,
        hopIndex: Int? = null,
        edgeId: String? = null
    ): Path {
        verifyRequire(!Files.isSymbolicLink(path), MultiHopVerificationErrorCode.SYMLINK_REFUSED, hopIndex, edgeId) {
            "Symbolic link directory refused for $label: $path"
        }
        verifyRequire(
            Files.exists(path, LinkOption.NOFOLLOW_LINKS) &&
                Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS),
            MultiHopVerificationErrorCode.MISSING_OR_EMPTY_DIRECTORY,
            hopIndex,
            edgeId
        ) {
            "Expected an existing non-symlink directory for $label: $path"
        }
        return path.toRealPath()
    }

    private fun requireNonExistentOrEmptyDir(path: Path, label: String) {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
        require(!Files.isSymbolicLink(path) && Files.isDirectory(path)) {
            "$label must be a directory: $path"
        }
        val empty = Files.list(path).use { it.findAny().isEmpty }
        require(empty) { "$label must be empty to avoid overwriting earlier artifacts: $path" }
    }

    private fun resolveTargetPath(path: Path): Path {
        val absolute = path.toAbsolutePath().normalize()
        var existing = absolute
        while (!Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
            existing = requireNotNull(existing.parent) { "Cannot resolve path: $absolute" }
        }
        return existing.toRealPath().resolve(existing.relativize(absolute))
    }

    private fun resolveReceiptPath(
        receiptBase: Path,
        raw: String,
        hopIndex: Int? = null,
        edgeId: String? = null
    ): Path {
        verifyRequire(raw.isNotBlank(), MultiHopVerificationErrorCode.PATH_TRAVERSAL_OR_ESCAPE, hopIndex, edgeId) {
            "Receipt contains a blank path"
        }
        verifyRequire(raw.none { it.code < 0x20 }, MultiHopVerificationErrorCode.PATH_TRAVERSAL_OR_ESCAPE, hopIndex, edgeId) {
            "Receipt contains control character in path"
        }
        val parsed = try {
            Path.of(raw)
        } catch (error: Exception) {
            throw MultiHopVerificationException(
                MultiHopVerificationErrorCode.PATH_TRAVERSAL_OR_ESCAPE,
                "Invalid path in receipt: $raw",
                hopIndex = hopIndex,
                edgeId = edgeId,
                cause = error
            )
        }
        return (if (parsed.isAbsolute) parsed else receiptBase.resolve(parsed)).normalize()
    }

    private fun serializePath(base: Path, target: Path): String {
        val canonicalBase = base.toRealPath()
        val canonicalTarget = target.toRealPath()
        return if (canonicalBase.root == canonicalTarget.root) {
            canonicalBase.relativize(canonicalTarget).toString().replace('\\', '/').ifEmpty { "." }
        } else {
            canonicalTarget.toString().replace('\\', '/')
        }
    }
}
