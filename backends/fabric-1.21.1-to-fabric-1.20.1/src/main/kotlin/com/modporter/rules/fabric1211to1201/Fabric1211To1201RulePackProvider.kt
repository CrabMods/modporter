package com.modporter.rules.fabric1211to1201

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/**
 * Rule pack backporting Yarn-mapped Fabric 1.21.1 mods (Gradle 9.7.0, Loom-remap 1.18.2, Java 21)
 * to Yarn-mapped Fabric 1.20.1 (Gradle 8.10.2, fabric-loom 1.8.13, Java 17, Loader 0.16.10).
 */
class Fabric1211To1201RulePackProvider : RulePackProvider {
    override val id = "fabric1211-fabric1201"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        val sdkContext = Fabric1211To1201SdkContext(options.sdkPair, stagedPipeline = true)
        return listOf(
            Fabric1211To1201GradleBuildPass(sdkContext),
            Fabric1211To1201TypedApiPass(sdkContext),
            Fabric1211To1201ValidationPass(sdkContext),
        )
    }
}
