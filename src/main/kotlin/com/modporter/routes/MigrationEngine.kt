package com.modporter.routes

import com.modporter.compat.biomeoccurrence.provenance.NativeBiomeProjectOptIn
import com.modporter.compat.biomeoccurrence.provenance.NativeBiomeProjectSession
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pipeline
import com.modporter.core.pipeline.PipelineResult
import com.modporter.core.pipeline.ProjectCopy
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.rules.HistoricalBiomeEventSourceRulePackProvider
import com.modporter.rules.HistoricalInlineCarrierPreview
import com.modporter.rules.HistoricalSourcePreview
import com.modporter.rules.NativeBiomeProjectRulePackProvider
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

    /**
     * Secondary acceptance phase for already measured artifacts. This never runs from port/analyze source
     * transformation, discovers project files, installs a default issuer, or reports whole-mod acceptance.
     */
    fun prepareNativeBiomeProject(context: MigrationContext, approval: NativeBiomeProjectOptIn): NativeBiomeProjectSession {
        require(context.allowExperimental) { "Native biome project acceptance requires explicit experimental opt-in" }
        require(context.route.status == RouteStatus.AVAILABLE || context.route.status == RouteStatus.EXPERIMENTAL)
        require(MigrationRoutes.get(context.route.id) == context.route) { "Only registered route definitions may execute" }
        val capable = context.route.rulePacks.map { id ->
            val descriptor = RulePacks.descriptor(id)
            require(descriptor.from == context.source.platform && descriptor.to == context.target.platform)
            RulePacks.bundledProvider(id)
        }.filterIsInstance<NativeBiomeProjectRulePackProvider>()
        require(capable.size == 1) { "Expected exactly one bundled native-biome acceptance provider" }
        return capable.single().prepareNativeBiomeProject(context, approval)
    }


    /** Source-only review; no ordinary port/analyze call reaches it, and it never authors edits on disk. */
    /**
     * Read-only source planning. A complete old ABI manifest independently admitted by the
     * operator may name the historical stock SRG lane or the reviewed named-derivation lane.
     * This is not a target-runtime registration or a grant to apply the returned edits.
     */
    fun previewHistoricalBiomeEventSources(
        context: MigrationContext,
        sourceRoot: Path,
        originalArtifactManifest: Path,
        operatorManifestSha256: String
    ): HistoricalSourcePreview.Family {
        require(context.allowExperimental) { "Historical biome event source review requires explicit opt-in" }
        require(context.route.status == RouteStatus.AVAILABLE || context.route.status == RouteStatus.EXPERIMENTAL)
        require(MigrationRoutes.get(context.route.id) == context.route) { "Only a registered route may review original source" }
        val providers = context.route.rulePacks.map { id ->
            val descriptor = RulePacks.descriptor(id)
            require(descriptor.from == context.source.platform && descriptor.to == context.target.platform)
            RulePacks.bundledProvider(id)
        }.filterIsInstance<HistoricalBiomeEventSourceRulePackProvider>()
        require(providers.size == 1) { "Expected exactly one historical biome event source-review provider" }
        return providers.single().previewHistoricalBiomeEventSources(
            context, sourceRoot, originalArtifactManifest, operatorManifestSha256
        )
    }

    /**
     * Review an explicitly selected provider-supported native envelope. Nothing here can issue an origin receipt, dispatch a
     * compatibility event, or enable the ordinary migration pipeline. A structural inline result remains HOLD.
     */
    fun previewHistoricalInlineCarrier(
        context: MigrationContext,
        evidence: HistoricalInlineCarrierPreview.Request
    ): HistoricalInlineCarrierPreview.Decision {
        require(context.allowExperimental) { "Historical inline carrier review requires explicit opt-in" }
        require(context.route.status == RouteStatus.AVAILABLE || context.route.status == RouteStatus.EXPERIMENTAL)
        require(MigrationRoutes.get(context.route.id) == context.route) { "Only a registered route may review a native carrier" }
        val providers = context.route.rulePacks.map { id ->
            val descriptor = RulePacks.descriptor(id)
            require(descriptor.from == context.source.platform && descriptor.to == context.target.platform)
            RulePacks.bundledProvider(id)
        }.filterIsInstance<HistoricalBiomeEventSourceRulePackProvider>()
        require(providers.size == 1) { "Expected exactly one historical biome carrier-review provider" }
        return providers.single().previewHistoricalInlineCarrier(context, evidence)
    }

}
