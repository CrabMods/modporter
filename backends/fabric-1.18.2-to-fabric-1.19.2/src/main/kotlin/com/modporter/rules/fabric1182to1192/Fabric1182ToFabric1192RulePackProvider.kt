package com.modporter.rules.fabric1182to1192

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/**
 * Rule pack migrating native Yarn Fabric 1.18.2 mods to Yarn Fabric 1.19.2
 * using paired SDK locks, JavaParser symbol resolution, and Javassist bytecode contracts.
 */
class Fabric1182ToFabric1192RulePackProvider : RulePackProvider {
    override val id = "fabric1182-fabric1192"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        val sdkContext = Fabric1182SdkContext(options.sdkPair)
        return listOf(
            Fabric1182GradleBuildPass(sdkContext),
            Fabric1182TypedApiPass(sdkContext),
            Fabric1182ResourceAndValidationPass(sdkContext),
        )
    }
}
