package com.modporter.core.pipeline

import mu.KotlinLogging
import java.nio.file.Files
import java.nio.file.Path
import com.modporter.platforms.ObservedGradleModuleSelection
import java.util.concurrent.TimeUnit

private val logger = KotlinLogging.logger {}

/**
 * Pipeline orchestrator that runs transformation passes in order.
 */
class Pipeline(
    private val passes: List<Pass>,
    private val minConfidence: Confidence = Confidence.LOW,
    private val dryRun: Boolean = false,
    private val pipelineName: String = "ModPorter",
    private val migrationContext: com.modporter.routes.MigrationContext? = null
) {
    /**
     * Run all applicable passes on the project.
     */
    fun run(projectDir: Path): PipelineResult =
        recordTiming("pipeline", pipelineName) { runPasses(projectDir) }

    enum class ObservedPhase { MODULE, BUILD_ROOT }

    /** Exact analysis scope from the native Gradle graph, not heuristic module discovery. */
    fun analyzeObservedScope(
        buildRoot: Path,
        scope: ObservedGradleModuleSelection.Scope,
        phase: ObservedPhase,
        upstreamResults: List<PassResult> = emptyList(),
    ): PipelineResult {
        require(dryRun) { "Graph scope analysis must not apply changes" }
        val root = buildRoot.toRealPath()
        val moduleDir = root.resolve(scope.module.relativeDirectory).normalize()
        require(Files.isDirectory(moduleDir) && moduleDir.toRealPath() == moduleDir &&
                moduleDir.startsWith(root) && scope.directory == moduleDir) {
            "Observed Gradle analysis scope no longer belongs to the authenticated build root"
        }
        return recordTiming("pipeline", pipelineName) { runPasses(root, moduleDir, phase, upstreamResults) }
    }

    private fun runPasses(
        projectDir: Path,
        observedModule: Path? = null,
        observedPhase: ObservedPhase? = null,
        upstreamResults: List<PassResult> = emptyList(),
    ): PipelineResult {
        val project = projectDir.toAbsolutePath().normalize()
        logger.info { "Starting $pipelineName pipeline on: $project" }
        logger.info { "Mode: ${if (dryRun) "DRY RUN" else "APPLY"}, Min confidence: $minConfidence" }

        val sortedPasses = passes.filter { pass ->
            observedPhase == null || pass.migratesBuildRoot == (observedPhase == ObservedPhase.BUILD_ROOT)
        }.sortedBy { it.order }
        val results = mutableListOf<PassResult>()
        val unrunPasses = mutableListOf<UnrunPass>()
        var pipelineFailure: Throwable? = null
        try {
            val modDir = observedModule ?: GradleModLayout.modModule(project)
            if (modDir != project) logger.info { "Multi-project build: migrating mod module $modDir" }
            for ((index, pass) in sortedPasses.withIndex()) {
                val passDir = if (pass.migratesBuildRoot) project else modDir
                val applicable = migrationContext?.let { pass.isApplicable(passDir, it) } ?: pass.isApplicable(passDir)
                if (!applicable) {
                    logger.info { "Skipping pass '${pass.name}' (not applicable)" }
                    unrunPasses += UnrunPass(pass.name, PassSkipReason.NOT_APPLICABLE, pass.registeredRuleIds)
                    continue
                }

                logger.info { "Running pass ${pass.order}: ${pass.name}" }

                val result = recordTiming("pass", pass.name) {
                    if (pass is OutcomeGatePass) {
                        if (dryRun) pass.analyze(passDir, upstreamResults + results) else pass.apply(passDir, upstreamResults + results)
                    } else if (dryRun) {
                        if (pass is PlannedChangesAwarePass) {
                            pass.analyze(passDir, upstreamResults + results)
                        } else {
                            pass.analyze(passDir)
                        }
                    } else {
                        pass.apply(passDir)
                    }
                }

                val filtered = summarizePass(pass, result)

                results.add(filtered)
                logger.info {
                    val label = if (filtered.publication == null) "changes" else "planned changes"
                    "Pass '${pass.name}' complete: ${filtered.changeCount} $label " +
                    "(${filtered.highConfidence} high, ${filtered.mediumConfidence} medium, ${filtered.lowConfidence} low)"
                }

                if (filtered.errorCount != 0) {
                    logger.warn { "Pass '${pass.name}' had ${filtered.errorCount} blocking findings" }
                    filtered.errors.forEach { logger.warn { "  - $it" } }
                    filtered.refusals.forEach { logger.warn { "  - $it" } }
                }
                if (filtered.skipped.isNotEmpty()) {
                    logger.warn { "Pass '${pass.name}' skipped ${filtered.skipped.size} source shapes" }
                    filtered.skipped.forEach { logger.warn { "  - $it" } }
                }
                if (pass is ProjectScopedPass && pass.abortOnErrors && filtered.errorCount != 0) {
                    // Outcome gates after the aborting pass still record that they did not run.
                    for (gate in sortedPasses.drop(index + 1)) {
                        if (gate !is OutcomeGatePass) {
                            unrunPasses += UnrunPass(gate.name, PassSkipReason.EARLIER_FAILURE, gate.registeredRuleIds)
                            continue
                        }
                        val gateDir = if (gate.migratesBuildRoot) project else modDir
                        if (!(migrationContext?.let { gate.isApplicable(gateDir, it) } ?: gate.isApplicable(gateDir))) {
                            unrunPasses += UnrunPass(gate.name, PassSkipReason.NOT_APPLICABLE, gate.registeredRuleIds)
                            continue
                        }
                        val outcome = recordTiming("pass", gate.name) {
                            if (dryRun) gate.analyze(gateDir, upstreamResults + results) else gate.apply(gateDir, upstreamResults + results)
                        }
                        results.add(summarizePass(gate, outcome))
                        logger.info { "Outcome gate '${gate.name}' after the aborted pipeline: ${outcome.notes.joinToString("; ") { it.text }}" }
                        outcome.errors.forEach { logger.warn { "  - $it" } }
                        outcome.refusals.forEach { logger.warn { "  - $it" } }
                    }
                    break
                }
            }

            // A truncated sequence must never be reported as a successful migration.
            results.mapNotNull { it.batch }.distinct().forEach { batch ->
                batch.reportRoot = project
                if (batch.status == PublicationStatus.STAGED) {
                    val i = results.indexOfLast { it.batch === batch }
                    val last = results[i]
                    results[i] = batch.discard(last.copy(errors = last.errors +
                        "The required publication gate did not run. Staged changes were discarded."))
                }
            }
            return PipelineResult(results, dryRun, pipelineName, migrationContext, unrunPasses)
        } catch (failure: Throwable) {
            pipelineFailure = failure
            throw failure
        } finally {
            var cleanupFailure: Throwable? = null
            for (pass in sortedPasses.asReversed()) {
                if (pass !is ProjectScopedPass) continue
                try {
                    pass.finishProject(if (pass.migratesBuildRoot) project else observedModule ?: project)
                } catch (failure: Throwable) {
                    val previous = cleanupFailure
                    if (previous == null) cleanupFailure = failure
                    else previous.addSuppressed(failure)
                }
            }
            val failedCleanup = cleanupFailure
            if (failedCleanup != null) {
                val original = pipelineFailure
                if (original == null) throw failedCleanup
                original.addSuppressed(failedCleanup)
            }
        }
    }

    private fun summarizePass(pass: Pass, result: PassResult): PassResult =
        result.filtered(minConfidence, pass.registeredRuleIds)
}

private inline fun <T> recordTiming(scope: String, name: String, run: () -> T): T {
    val start = System.nanoTime()
    try {
        return run()
    } finally {
        val elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
        logger.info { "modporter_timing scope=$scope elapsed_ms=$elapsedMillis name=$name" }
    }
}

/**
 * Aggregate result of the entire pipeline run.
 */
enum class PassSkipReason { NOT_APPLICABLE, EARLIER_FAILURE }

data class UnrunPass(val passName: String, val reason: PassSkipReason, val registeredRuleIds: Set<String>)

data class PipelineResult(
    val passResults: List<PassResult>,
    val dryRun: Boolean,
    val pipelineName: String = "ModPorter",
    val migrationContext: com.modporter.routes.MigrationContext? = null,
    val unrunPasses: List<UnrunPass> = emptyList()
) {
    val totalChanges get() = passResults.sumOf { it.changeCount }
    val totalErrors get() = passResults.sumOf { it.errorCount }
    val totalSkipped get() = passResults.sumOf { it.skipped.size }

    /** Null leaves the reporting contract of uninstrumented backends unchanged. */
    val publication: PublicationStatus?
        get() {
            val states = passResults.mapNotNull { it.publication }.distinct()
            if (states.isEmpty()) return null
            if (dryRun) return PublicationStatus.PREVIEW
            if (passResults.any { it.publication == null &&
                    (it.changes.isNotEmpty() || it.hiddenRuleChanges.isNotEmpty() || it.fallbacks.isNotEmpty())
                }) return PublicationStatus.PARTIAL_OR_UNKNOWN
            return states.singleOrNull() ?: PublicationStatus.PARTIAL_OR_UNKNOWN
        }

    val plannedChanges get() = passResults.sumOf { it.plannedChanges }
    val committedChanges: Int? get() = publication?.committedChanges(plannedChanges)
    val recoveryBackupDirs: List<Path> get() = passResults.mapNotNull { it.recoveryBackupDir }.distinct()

    // Existing successful apply receipts consume the original report format.
    internal val reportPublication get() = publication?.takeUnless { it == PublicationStatus.COMMITTED }

    /** A scratch commit never publishes to the caller. Keep one preview batch per original batch. */
    fun previewFromCopy(confidence: Confidence, scratch: Path, source: Path): PipelineResult {
        val previews = mutableMapOf<EditBatch, EditBatch>()
        fun remap(path: Path) = if (path.startsWith(scratch)) source.resolve(scratch.relativize(path)) else path
        fun remapText(text: String) = text.replace(scratch.toString(), source.toString())
        return copy(dryRun = true, passResults = passResults.map { pass ->
            val filtered = pass.filtered(confidence)
            val mapped = filtered.copy(
                changes = filtered.changes.map { it.copy(file = remap(it.file)) },
                refusals = pass.refusals.map { it.copy(file = remap(it.file), reason = remapText(it.reason)) },
                fallbacks = pass.fallbacks.map { it.copy(file = remap(it.file), reason = remapText(it.reason)) },
                errors = pass.errors.map(::remapText), skipped = pass.skipped.map(::remapText),
                notes = pass.notes.map { it.copy(text = remapText(it.text)) }
            )
            pass.batch?.let { batch ->
                previews.getOrPut(batch) { EditBatch().preview().also { it.reportRoot = source } }.track(mapped)
            } ?: mapped
        })
    }

    fun summary(): String = buildString {
        val outcome = reportPublication
        val label = if (outcome == null) "changes" else "planned changes"
        appendLine("═══════════════════════════════════════════")
        appendLine("  $pipelineName Pipeline ${if (dryRun) "(DRY RUN)" else ""} Summary")
        appendLine("═══════════════════════════════════════════")
        for (result in passResults) {
            val skippedText = if (result.skipped.isNotEmpty()) ", ${result.skipped.size} skipped" else ""
            val count = if (outcome == null) result.changeCount else result.plannedChanges
            appendLine("  ${result.passName}: $count $label$skippedText")
        }
        appendLine("───────────────────────────────────────────")
        if (outcome == null) {
            appendLine("  Total changes: $totalChanges")
        } else {
            appendLine("  Publication: $outcome")
            appendLine("  Planned changes: $plannedChanges")
            appendLine("  Committed changes: ${committedChanges ?: "unknown"}")
            for (backupDir in recoveryBackupDirs) {
                appendLine("  Recovery backup: $backupDir")
            }
        }
        appendLine("  Total skipped: $totalSkipped")
        appendLine("  Total errors: $totalErrors")
        appendLine("═══════════════════════════════════════════")
    }
}
