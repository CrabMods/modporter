package com.modporter.routes

import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pipeline
import com.modporter.core.pipeline.PipelineResult
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.rules.OptInPortStage
import com.modporter.rules.OptInPortStages
import com.modporter.rules.RulePacks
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
        requireRegisteredRoute(context)
        options.portCandidates.verifyFor(context.target.coordinate)
        val passes = context.route.rulePacks.flatMap { RulePacks.create(it, context, options) }
        return Pipeline(passes, confidence, dryRun, "${context.source.platform} → ${context.target.platform}", context).run(project)
    }
    fun requireOptInStage(context: MigrationContext, stageId: String) {
        requireRegisteredRoute(context)
        OptInPortStages.provider(context,stageId)
    }

    fun runOptInStage(project: Path, context: MigrationContext, request: OptInPortStage,
                      dryRun: Boolean = false, confidence: Confidence = Confidence.LOW): PipelineResult {
        requireRegisteredRoute(context)
        val capability=OptInPortStages.provider(context,request.id)
        val passes=capability.createOptInPortStage(context,request)
        require(passes.isNotEmpty()) { "Selected opt-in stage produced no execution passes" }
        return Pipeline(passes,confidence,dryRun,"Opt-in stage ${request.id}",context).run(project)
    }

    private fun requireRegisteredRoute(context: MigrationContext) {
        require(context.route.status == RouteStatus.AVAILABLE ||
            (context.allowExperimental && context.route.status == RouteStatus.EXPERIMENTAL))
        require(MigrationRoutes.get(context.route.id) == context.route) { "Only registered route definitions may execute" }
    }
}
