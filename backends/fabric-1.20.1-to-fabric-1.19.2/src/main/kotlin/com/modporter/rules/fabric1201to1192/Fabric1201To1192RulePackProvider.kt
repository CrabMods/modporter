package com.modporter.rules.fabric1201to1192

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/**
 * Rule pack backporting Yarn-mapped Fabric 1.20.1 mods (Gradle 8.10.2, fabric-loom 1.8.13, Java 17)
 * to Yarn-mapped Fabric 1.19.2 (Gradle 8.10.2, fabric-loom 1.8.13, Java 17, Loader 0.16.10).
 */
class Fabric1201To1192RulePackProvider : RulePackProvider {
    override val id = "fabric1201-fabric1192"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        val sdkContext = Fabric1201To1192SdkContext(options.sdkPair)
        return listOf(
            Fabric1201To1192GradleBuildPass(sdkContext),
            Fabric1201To1192TypedApiPass(sdkContext),
            Fabric1201To1192ValidationPass(sdkContext),
        )
    }
}
