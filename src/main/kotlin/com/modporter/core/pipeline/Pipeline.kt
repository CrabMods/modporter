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

    internal enum class ObservedPhase { MODULE, BUILD_ROOT }

    /** Exact analysis scope from the native Gradle graph, not heuristic module discovery. */
    internal fun analyzeObservedScope(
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
        logger.info { "Starting $pipelineName pipeline on: $projectDir" }
        logger.info { "Mode: ${if (dryRun) "DRY RUN" else "APPLY"}, Min confidence: $minConfidence" }

        val sortedPasses = passes.filter { pass ->
            observedPhase == null || pass.migratesBuildRoot == (observedPhase == ObservedPhase.BUILD_ROOT)
        }.sortedBy { it.order }
        val results = mutableListOf<PassResult>()
        var pipelineFailure: Throwable? = null
        try {
            val modDir = observedModule ?: GradleModLayout.modModule(projectDir)
            if (modDir != projectDir) logger.info { "Multi-project build: migrating mod module $modDir" }
            for ((index, pass) in sortedPasses.withIndex()) {
                val passDir = if (pass.migratesBuildRoot) projectDir else modDir
                val applicable = migrationContext?.let { pass.isApplicable(passDir, it) } ?: pass.isApplicable(passDir)
                if (!applicable) {
                    logger.info { "Skipping pass '${pass.name}' (not applicable)" }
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

                // Filter by confidence (lower ordinal = higher confidence)
                // HIGH=0, MEDIUM=1, LOW=2 — keep changes with ordinal <= minConfidence ordinal
                val filtered = result.copy(
                    changes = result.changes.filter { it.confidence.ordinal <= minConfidence.ordinal }
                )

                results.add(filtered)
                logger.info {
                    "Pass '${pass.name}' complete: ${filtered.changeCount} changes " +
                    "(${filtered.highConfidence} high, ${filtered.mediumConfidence} medium, ${filtered.lowConfidence} low)"
                }

                if (filtered.errors.isNotEmpty()) {
                    logger.warn { "Pass '${pass.name}' had ${filtered.errors.size} errors" }
                    filtered.errors.forEach { logger.warn { "  - $it" } }
                }
                if (filtered.skipped.isNotEmpty()) {
                    logger.warn { "Pass '${pass.name}' skipped ${filtered.skipped.size} source shapes" }
                    filtered.skipped.forEach { logger.warn { "  - $it" } }
                }
                if (pass is ProjectScopedPass && pass.abortOnErrors && filtered.errors.isNotEmpty()) {
                    // Outcome gates after the aborting pass still record that they did not run.
                    for (gate in sortedPasses.drop(index + 1).filterIsInstance<OutcomeGatePass>()) {
                        val gateDir = if (gate.migratesBuildRoot) projectDir else modDir
                        if (!(migrationContext?.let { gate.isApplicable(gateDir, it) } ?: gate.isApplicable(gateDir))) continue
                        val outcome = recordTiming("pass", gate.name) {
                            if (dryRun) gate.analyze(gateDir, upstreamResults + results) else gate.apply(gateDir, upstreamResults + results)
                        }
                        results.add(outcome.copy(changes = outcome.changes.filter { it.confidence.ordinal <= minConfidence.ordinal }))
                        logger.info { "Outcome gate '${gate.name}' after the aborted pipeline: ${outcome.notes.joinToString("; ") { it.text }}" }
                        outcome.errors.forEach { logger.warn { "  - $it" } }
                    }
                    break
                }
            }

            return PipelineResult(results, dryRun, pipelineName, migrationContext)
        } catch (failure: Throwable) {
            pipelineFailure = failure
            throw failure
        } finally {
            var cleanupFailure: Throwable? = null
            for (pass in sortedPasses.asReversed()) {
                if (pass !is ProjectScopedPass) continue
                try {
                    pass.finishProject(if (pass.migratesBuildRoot) projectDir else observedModule ?: projectDir)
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
data class PipelineResult(
    val passResults: List<PassResult>,
    val dryRun: Boolean,
    val pipelineName: String = "ModPorter",
    val migrationContext: com.modporter.routes.MigrationContext? = null
) {
    val totalChanges get() = passResults.sumOf { it.changeCount }
    val totalErrors get() = passResults.sumOf { it.errors.size }
    val totalSkipped get() = passResults.sumOf { it.skipped.size }

    fun summary(): String = buildString {
        appendLine("═══════════════════════════════════════════")
        appendLine("  $pipelineName Pipeline ${if (dryRun) "(DRY RUN)" else ""} Summary")
        appendLine("═══════════════════════════════════════════")
        for (result in passResults) {
            val skippedText = if (result.skipped.isNotEmpty()) ", ${result.skipped.size} skipped" else ""
            appendLine("  ${result.passName}: ${result.changeCount} changes$skippedText")
        }
        appendLine("───────────────────────────────────────────")
        appendLine("  Total changes: $totalChanges")
        appendLine("  Total skipped: $totalSkipped")
        appendLine("  Total errors: $totalErrors")
        appendLine("═══════════════════════════════════════════")
    }
}
