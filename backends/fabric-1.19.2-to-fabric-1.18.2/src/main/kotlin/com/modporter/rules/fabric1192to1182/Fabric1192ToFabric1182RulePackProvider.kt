package com.modporter.rules.fabric1192to1182

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/**
 * Rule pack backporting native Yarn Fabric 1.19.2 mods to Yarn Fabric 1.18.2
 * using paired SDK locks, JavaParser symbol resolution, and Javassist bytecode contracts.
 */
class Fabric1192ToFabric1182RulePackProvider : RulePackProvider {
    override val id = "fabric1192-fabric1182"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        val sdkContext = Fabric1192SdkContext(options.sdkPair)
        return listOf(
            Fabric1192GradleBuildPass(sdkContext),
            Fabric1192TypedApiPass(sdkContext),
            Fabric1192ResourceAndValidationPass(sdkContext),
        )
    }
}
