package com.modporter.rules.fabric1211to2612

import com.modporter.core.pipeline.EditBatch
import com.modporter.core.pipeline.GradleModLayout
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.PublicationStatus
import com.modporter.core.pipeline.StagedProjectPass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider
import java.nio.file.Path

/**
 * Rule pack migrating native Fabric 1.21.1 mods (Yarn OR Official Mojang mappings)
 * to unobfuscated Fabric 26.1.2 (Gradle 9.5.0, Loom 1.17.21, Java 25, Loader 0.19.5).
 */
class Fabric2612RulePackProvider : RulePackProvider {
    override val id = "fabric1211-fabric2612"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        val sdkContext = Fabric2612SdkContext(options.sdkPair, deferFlush = true)
        val run = Fabric2612Invocation(sdkContext)
        return listOf(
            Fabric2612YarnToOfficialPass(sdkContext),
            Fabric2612VanillaAndFabricApiPass(sdkContext),
            Fabric2612GradleAndResourcePass(sdkContext),
            Fabric2612ValidationPass(sdkContext),
        ).map { run.wrap(it) }
    }
}

/** One ordered four-pass invocation. No provider state survives completion or interruption. */
private class Fabric2612Invocation(private val sdk: Fabric2612SdkContext) {
    private var batch: EditBatch? = null
    private var module: Path? = null
    private var next = 10
    private var applying = false

    fun wrap(pass: Pass): Pass = object : StagedProjectPass, Pass by pass {
        override val publishesProject get() = pass is Fabric2612ValidationPass
        override val abortOnErrors = false
        override fun finishProject(projectDir: Path) = clear()
        override fun apply(projectDir: Path) = execute(pass, projectDir, true)
        override fun analyze(projectDir: Path) = execute(pass, projectDir, false)
    }

    private fun execute(pass: Pass, projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        try {
            check(pass.order == next) { "Incomplete or out-of-order Fabric migration" }
            if (next == 10) {
                module = root
                applying = write
                batch = EditBatch().also { sdk.begin(root, it) }
            }
            check(applying == write) { "Fabric migration mode changed between passes" }
            if (pass.migratesBuildRoot) {
                check(GradleModLayout.modModule(root) == module) { "Unexpected Fabric build root" }
                sdk.bindBuildRoot(root)
            } else {
                check(root == module) { "Fabric migration module changed between passes" }
            }
            val current = requireNotNull(batch)
            val result = if (write) pass.apply(root) else pass.analyze(root)
            if (result.errorCount > 0 || result.skipped.isNotEmpty()) sdk.markRefusal(root)
            current.track(result)
            if (pass is Fabric2612ValidationPass) clear() else next += 10
            return result
        } catch (failure: Throwable) {
            clear()
            throw failure
        }
    }

    private fun clear() {
        batch?.takeIf { it.status == PublicationStatus.STAGED }?.discard()
        sdk.finish()
        batch = null
        module = null
        next = 10
    }
}
