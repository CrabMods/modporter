package com.modporter.routes

import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pipeline
import com.modporter.core.pipeline.PipelineResult
import com.modporter.core.pipeline.ProjectCopy
import com.modporter.core.pipeline.ProjectRoot
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.rules.OptInPortStage
import com.modporter.rules.OptInPortStages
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
        requireRegisteredRoute(context)
        val root = ProjectRoot.directory(project)
        options.portCandidates.verifyFor(context.target.coordinate)
        val sdk = options.sdkPair
        require(sdk != null || !RulePacks.requiresSdkPair(context)) {
            "Route ${context.route.id} requires an SDK pair"
        }
        return if (sdk == null) execute(root, context, options, dryRun, confidence)
        else sdk.withVerifiedSnapshot { snapshot ->
            execute(root, context, options.copy(sdkPair = snapshot), dryRun, confidence)
        }
    }

    private fun execute(root: Path, context: MigrationContext, options: PipelineOptions,
                        dryRun: Boolean, confidence: Confidence): PipelineResult {
        val rulePacks = context.route.rulePacks
        val passes = rulePacks.flatMap { RulePacks.create(it, context, options) }
        val name = "${context.source.platform} → ${context.target.platform}"
        if (dryRun && rulePacks.any { RulePacks.descriptor(it).previewOnProjectCopy }) {
            return previewOnCopy(root, Pipeline(passes, Confidence.LOW, false, name, context), confidence)
        }
        return Pipeline(passes, confidence, dryRun, name, context).run(root)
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

    fun requireOptInStage(context: MigrationContext, stageId: String) {
        requireRegisteredRoute(context)
        OptInPortStages.provider(context,stageId)
    }

    fun resolveExplicitRootStage(project: Path, from: String, to: String, stageId: String,
                                 experimental: Boolean): MigrationContext? {
        val source = com.modporter.platforms.PlatformCoordinate.parse(from)
        val target = com.modporter.platforms.PlatformCoordinate.parse(to)
        val plan = MigrationRoutes.planner.plan(source,target)
        val preliminary = context(plan, allowExperimental=experimental)
        if (!OptInPortStages.provider(preliminary,stageId).acceptsHomogeneousSourceRoot(stageId)) return null
        return context(plan, inspectHomogeneousRoot(project,source), experimental)
    }

    private fun inspectHomogeneousRoot(project: Path, source: com.modporter.platforms.PlatformCoordinate): List<String> {
        val root = ProjectRoot.directory(project)
        val inspection = com.modporter.platforms.ProjectInspector.inspect(root)
        require(inspection.modules.isNotEmpty() && inspection.modules.any { it.directory==root } &&
            inspection.modules.all { it.directory.startsWith(root) && it.directory.toRealPath()==it.directory } &&
            inspection.modules.map {it.directory}.toSet()==com.modporter.platforms.ProjectInspector.canonicalStaticStageGraph(root)) {
            "Opt-in source root lacks a canonical included build graph"
        }
        val local=inspection.modules.map { com.modporter.platforms.ProjectInspector.inspectCanonicalStageModule(it.directory) }
        require(local.all { fact ->
            fact.loaders==setOf(source.loader) && fact.minecraftVersions==setOf(source.minecraft) &&
                fact.evidence.any { it == "build.gradle: loader=${source.loader}" ||
                    it == "build.gradle.kts: loader=${source.loader}" }
        }) {
            "Opt-in source root requires homogeneous explicit loader and Minecraft evidence in each participating module"
        }
        return local.flatMap { fact -> fact.evidence.map { "${root.relativize(fact.directory)}: $it" } }
    }

    fun runOptInStage(project: Path, context: MigrationContext, request: OptInPortStage,
                      dryRun: Boolean = false, confidence: Confidence = Confidence.LOW): PipelineResult {
        requireRegisteredRoute(context)
        val root = ProjectRoot.directory(project)
        val capability=OptInPortStages.provider(context,request.id)
        if (capability.acceptsHomogeneousSourceRoot(request.id)) inspectHomogeneousRoot(root,context.source.coordinate)
        val output = ProjectRoot.destination(request.output)
        val passes = capability.createOptInPortStage(context, request.copy(output = output))
        require(passes.isNotEmpty()) { "Selected opt-in stage produced no execution passes" }
        return Pipeline(passes,confidence,dryRun,"Opt-in stage ${request.id}",context).run(root)
    }

    private fun requireRegisteredRoute(context: MigrationContext) {
        require(context.route.status == RouteStatus.AVAILABLE ||
            (context.allowExperimental && context.route.status == RouteStatus.EXPERIMENTAL))
        require(MigrationRoutes.get(context.route.id) == context.route) { "Only registered route definitions may execute" }
    }
}
