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
        if (passes.any { it is TransactionalProjectPass }) runTransaction(projectDir, projectDir)
        else recordTiming("pipeline", pipelineName) { runPasses(projectDir) }

    internal fun runTransaction(source: Path, output: Path): PipelineResult {
        val guard = passes.filterIsInstance<TransactionalProjectPass>().single()
        val transaction = ProjectTransaction(source, output, dryRun)
        return try {
            transaction.execute(guard::preflight) { stage ->
                // Preview must exercise the same writes and final validation, exclusively in the stage.
                val pipeline = Pipeline(passes, minConfidence, false, pipelineName, migrationContext)
                recordTiming("pipeline", pipelineName) { pipeline.runPasses(stage) }.copy(dryRun = dryRun)
            }
        } catch (failure: Exception) {
            if (failure is RecoveryRequired) throw failure
            val reason = when (failure) {
                is ProjectRefusal -> failure.message ?: "Project preflight refused"
                else -> "Project transaction failed (${failure.javaClass.simpleName})"
            }
            PipelineResult(listOf(PassResult("Project transaction", emptyList(), errors = listOf(reason))),
                dryRun, pipelineName, migrationContext, publicationVetoed = true)
        }
    }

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
                    "Pass '${pass.name}' complete: ${filtered.changeCount} changes " +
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

    private fun summarizePass(pass: Pass, result: PassResult): PassResult {
        val (visible, hidden) = result.changes.partition { it.confidence.ordinal <= minConfidence.ordinal }
        return result.copy(
            changes = visible,
            registeredRuleIds = result.registeredRuleIds + pass.registeredRuleIds,
            hiddenRuleChanges = hidden.groupingBy { it.ruleId }.eachCount()
        )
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
enum class PassSkipReason { NOT_APPLICABLE, EARLIER_FAILURE }

data class UnrunPass(val passName: String, val reason: PassSkipReason, val registeredRuleIds: Set<String>)

data class PipelineResult(
    val passResults: List<PassResult>,
    val dryRun: Boolean,
    val pipelineName: String = "ModPorter",
    val migrationContext: com.modporter.routes.MigrationContext? = null,
    val unrunPasses: List<UnrunPass> = emptyList(),
    val publicationVetoed: Boolean = false
) {
    val totalChanges get() = passResults.sumOf { it.changeCount }
    val totalErrors get() = passResults.sumOf { it.errorCount }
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
        if (publicationVetoed) appendLine("  Vetoed: 0 applied")
        appendLine("  Total changes: $totalChanges")
        appendLine("  Total skipped: $totalSkipped")
        appendLine("  Total errors: $totalErrors")
        appendLine("═══════════════════════════════════════════")
    }
}
