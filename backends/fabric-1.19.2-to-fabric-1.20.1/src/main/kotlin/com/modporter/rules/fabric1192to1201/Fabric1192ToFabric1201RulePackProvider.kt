package com.modporter.rules.fabric1192to1201

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/**
 * Rule pack migrating native Yarn Fabric 1.19.2 mods to Yarn Fabric 1.20.1
 * using paired SDK locks, JavaParser symbol resolution, and Javassist bytecode contracts.
 */
class Fabric1192ToFabric1201RulePackProvider : RulePackProvider {
    override val id = "fabric1192-fabric1201"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        val sdkContext = Fabric1192SdkContext(options.sdkPair, stageAcrossPasses = true)
        return listOf(
            Fabric1192GradleBuildPass(sdkContext),
            Fabric1192TypedApiPass(sdkContext),
            Fabric1192ResourcePass(sdkContext),
        )
    }
}
