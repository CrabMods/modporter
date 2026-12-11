package com.modporter.routes

import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pipeline
import com.modporter.core.pipeline.PipelineResult
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.rules.RulePacks
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ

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

    /** Validate just the declared profile before CLI copies a project; pack validates the remaining manifest. */
    fun requireRouteRuleInputs(context: MigrationContext, marker: Path?): String? {
        if (marker == null) return null
        require(MigrationRoutes.get(context.route.id) == context.route) { "Only registered route definitions may execute" }
        val profiles = RulePacks.routeRuleInputProfiles(context.route.rulePacks)
        require(profiles.isNotEmpty()) { "--route-rule-inputs is not supported by route ${context.route.id}" }
        val file = marker.toAbsolutePath().normalize()
        require(Files.isRegularFile(file, NOFOLLOW_LINKS) && file.toRealPath() == file) {
            "Route-rule input manifest must be a physical regular file"
        }
        val head = try {
            Files.newInputStream(file, READ, NOFOLLOW_LINKS).use { it.readNBytes(129) }
        } catch (e: java.io.IOException) {
            throw IllegalArgumentException("Could not read selected route-rule input profile", e)
        }
        val newline = head.indexOf(10.toByte())
        val profile = if (newline in 1..64) String(head, 0, newline, Charsets.US_ASCII) else ""
        require(profile in profiles) {
            "Unsupported route-rule input profile; choose one of: ${profiles.sorted().joinToString()}"
        }
        return profile
    }

    /** Reject an explicitly read-only profile in APPLY, before CLI touches the destination. */
    fun requireRouteRuleMode(context: MigrationContext, marker: Path?, dryRun: Boolean): String? {
        val profile = requireRouteRuleInputs(context, marker)
        if (!dryRun && profile != null) {
            require(!RulePacks.isAnalysisOnlyInputProfile(context.route.rulePacks, profile)) {
                "Route-rule input profile '$profile' is analysis-only. Use analyze or port --dry-run."
            }
        }
        return profile
    }

    fun run(project: Path, context: MigrationContext, options: PipelineOptions,
            dryRun: Boolean = false, confidence: Confidence = Confidence.LOW): PipelineResult {
        require(context.route.status == RouteStatus.AVAILABLE ||
            (context.allowExperimental && context.route.status == RouteStatus.EXPERIMENTAL))
        require(MigrationRoutes.get(context.route.id) == context.route) { "Only registered route definitions may execute" }
        val activeProfile = requireRouteRuleMode(context, options.routeRuleInputs, dryRun)
        val validatedOptions = options.copy(validatedRouteRuleInputProfile = activeProfile)
        options.portCandidates.verifyFor(context.target.coordinate)
        val passes = context.route.rulePacks.flatMap { RulePacks.create(it, context, validatedOptions) }
        return Pipeline(passes, confidence, dryRun, "${context.source.platform} → ${context.target.platform}", context).run(project)
    }
}

