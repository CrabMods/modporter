package com.modporter.routes

import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pipeline
import com.modporter.core.pipeline.PipelineResult
import com.modporter.core.pipeline.ProjectCopy
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.rules.RulePacks
import java.nio.file.Files
import java.nio.file.Path

/** Executes registered semantic rules; planning alone never changes a project. */
object MigrationEngine {
    fun context(plan: MigrationPlan, evidence: List<String> = emptyList(), allowExperimental: Boolean = false): MigrationContext {
        plan.requireExecutable(allowExperimental)
        require(plan.steps.size == 1) {
            "Composed path requires an intermediate-artifact executor and its own validation; run explicit steps for now"
        }
        val route = plan.steps.single()
        require(route.source == plan.source && route.target == plan.target)
        require(MigrationRoutes.get(route.id) == route) { "Only registered route definitions may execute" }
        return MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target), evidence, allowExperimental)
    }

    fun run(project: Path, context: MigrationContext, options: PipelineOptions,
            dryRun: Boolean = false, confidence: Confidence = Confidence.LOW): PipelineResult {
        require(context.route.status == RouteStatus.AVAILABLE ||
            (context.allowExperimental && context.route.status == RouteStatus.EXPERIMENTAL))
        require(MigrationRoutes.get(context.route.id) == context.route) { "Only registered route definitions may execute" }
        options.portCandidates.verifyFor(context.target.coordinate)
        val rulePacks = context.route.rulePacks
        val passes = rulePacks.flatMap { RulePacks.create(it, context, options) }
        val name = "${context.source.platform} → ${context.target.platform}"
        if (dryRun && rulePacks.any { RulePacks.descriptor(it).previewOnProjectCopy }) {
            return previewOnCopy(project, Pipeline(passes, Confidence.LOW, false, name, context), confidence)
        }
        return Pipeline(passes, confidence, dryRun, name, context).run(project)
    }

    private fun previewOnCopy(project: Path, pipeline: Pipeline, confidence: Confidence): PipelineResult {
        val temp = Path.of(System.getProperty("java.io.tmpdir")).toRealPath()
        val scratch = Files.createTempDirectory(temp, "modporter-preview-")
        check(scratch.toRealPath().parent == temp) { "Preview workspace escaped the temporary directory" }
        try {
            val workingProject = scratch.resolve("project")
            ProjectCopy.copy(project, workingProject)
            val result = pipeline.run(workingProject)
            return result.copy(
                dryRun = true,
                passResults = result.passResults.map { pass ->
                    pass.copy(changes = pass.changes.filter { it.confidence.ordinal <= confidence.ordinal })
                }
            )
        } finally {
            // The scratch directory belongs to this invocation. Walking it never follows links.
            Files.walk(scratch).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }
    }
}
