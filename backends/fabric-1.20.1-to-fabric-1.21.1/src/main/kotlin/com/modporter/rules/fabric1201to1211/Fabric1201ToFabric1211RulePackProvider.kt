package com.modporter.rules.fabric1201to1211

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/**
 * Rule pack migrating native Yarn Fabric 1.20.1 mods to Yarn Fabric 1.21.1
 * using paired SDK locks, JavaParser symbol resolution, and Javassist bytecode contracts.
 */
class Fabric1201ToFabric1211RulePackProvider : RulePackProvider {
    override val id = "fabric1201-fabric1211"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        val sdkContext = Fabric1201SdkContext(options.sdkPair, deferWritesToFinalPass = true)
        return listOf(
            Fabric1201GradleBuildPass(sdkContext),
            Fabric1201TypedApiPass(sdkContext),
            Fabric1201ResourceAndValidationPass(sdkContext),
        )
    }
}
