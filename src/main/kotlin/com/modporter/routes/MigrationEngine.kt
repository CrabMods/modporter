package com.modporter.routes

import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pipeline
import com.modporter.core.pipeline.PipelineResult
import com.modporter.core.pipeline.ProjectCopy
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
        return select(context, options, dryRun, confidence).execute(project)
    }

    private data class Selection(val profile: String?, val execute: (Path) -> PipelineResult)

    private fun select(context: MigrationContext, options: PipelineOptions,
                       dryRun: Boolean, confidence: Confidence): Selection {
        require(context.route.status == RouteStatus.AVAILABLE ||
            (context.allowExperimental && context.route.status == RouteStatus.EXPERIMENTAL))
        require(MigrationRoutes.get(context.route.id) == context.route) { "Only registered route definitions may execute" }
        val activeProfile = requireRouteRuleMode(context, options.routeRuleInputs, dryRun)
        val validatedOptions = options.copy(validatedRouteRuleInputProfile = activeProfile)
        options.portCandidates.verifyFor(context.target.coordinate)
        val passes = context.route.rulePacks.flatMap { RulePacks.create(it, context, validatedOptions) }
        val name = "${context.source.platform} → ${context.target.platform}"
        if (dryRun && context.route.rulePacks.any { RulePacks.descriptor(it).previewOnProjectCopy }) {
            val preview = Pipeline(passes, Confidence.LOW, false, name, context)
            return Selection(activeProfile) { project -> previewOnCopy(project, preview, confidence) }
        }
        val pipeline = Pipeline(passes, confidence, dryRun, name, context)
        return Selection(activeProfile) { project -> pipeline.run(project) }
    }

    /**
     * Select the actual passes before the CLI allocates its output. A prepared set can be consumed
     * only once: some passes share state across a prepass and its corresponding apply phase.
     * Recheck the external selector and pinned dependencies after the intervening copy.
     */
    internal fun preparePort(context: MigrationContext, options: PipelineOptions, dryRun: Boolean,
                             confidence: Confidence): (Path) -> PipelineResult {
        val marker = options.routeRuleInputs
        val before = fingerprint(marker)
        val selection = select(context, options, dryRun, confidence)
        val pending = java.util.concurrent.atomic.AtomicBoolean(true)
        return { project ->
            check(pending.compareAndSet(true, false)) { "A prepared migration may only run once" }
            require(requireRouteRuleMode(context, marker, dryRun) == selection.profile &&
                before.contentEquals(fingerprint(marker))) { "Route-rule input manifest changed during project copy" }
            options.portCandidates.verifyFor(context.target.coordinate)
            selection.execute(project)
        }
    }

    private fun fingerprint(marker: Path?): ByteArray? {
        if (marker == null) return null
        val file = marker.toAbsolutePath().normalize()
        require(Files.isRegularFile(file, NOFOLLOW_LINKS) && file.toRealPath() == file) {
            "Route-rule input manifest must be a physical regular file"
        }
        return try {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            java.security.DigestInputStream(Files.newInputStream(file, READ, NOFOLLOW_LINKS), digest).use {
                it.transferTo(java.io.OutputStream.nullOutputStream())
            }
            digest.digest()
        } catch (e: java.io.IOException) {
            throw IllegalArgumentException("Could not fingerprint route-rule inputs", e)
        }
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
