package com.modporter.rules.fabric1201to1211

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.StagedProjectPass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider
import java.nio.file.Path

/**
 * Rule pack migrating native Yarn Fabric 1.20.1 mods to Yarn Fabric 1.21.1
 * using paired SDK locks, JavaParser symbol resolution, and Javassist bytecode contracts.
 */
class Fabric1201ToFabric1211RulePackProvider : RulePackProvider {
    override val id = "fabric1201-fabric1211"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        val sdkContext = Fabric1201SdkContext(options.sdkPair)
        return listOf(
            Fabric1201GradleBuildPass(sdkContext),
            Fabric1201TypedApiPass(sdkContext),
            Fabric1201ResourceAndValidationPass(sdkContext),
        )
    }
}

/** Pipeline calls finishProject even for skipped passes. Direct pass users also get
 * cleanup on exceptions and at the end of the resource pass. */
internal abstract class Fabric1201ProjectPass(
    protected val sdk: Fabric1201SdkContext,
    private val startsRun: Boolean = false,
    private val endsRun: Boolean = false,
) : StagedProjectPass {
    override val migratesBuildRoot get() = true
    final override val publishesProject get() = endsRun
    final override val abortOnErrors = false
    final override fun finishProject(projectDir: Path) = sdk.finishProject(projectDir)
    final override fun analyze(projectDir: Path) = runPass(projectDir, write = false)
    final override fun apply(projectDir: Path) = runPass(projectDir, write = true)

    private fun runPass(projectDir: Path, write: Boolean): PassResult {
        if (startsRun) finishProject(projectDir)
        var completed = false
        try {
            val result = execute(projectDir, write)
            if (write) {
                sdk.recordOutcome(projectDir, result.errorCount != 0 || result.skipped.isNotEmpty())
            }
            val published = if (endsRun) {
                sdk.flushOrDiscard(projectDir, result, write)
            } else {
                sdk.trackResult(projectDir, result)
            }
            completed = true
            return published
        } finally {
            if (!completed || endsRun) finishProject(projectDir)
        }
    }

    protected abstract fun execute(projectDir: Path, write: Boolean): PassResult
}
