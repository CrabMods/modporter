package com.modporter.rules.fabric2612to262

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/**
 * Rule pack migrating unobfuscated Fabric 26.1.2 mods (Java 25, Loader 0.19.5, Loom 1.17.21)
 * to unobfuscated Fabric 26.2 (Java 25, Loader 0.20.1, Loom 1.20.2, Gradle 9.9.4).
 */
class Fabric262RulePackProvider : RulePackProvider {
    override val id = "fabric2612-fabric262"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        val sdkContext = Fabric262SdkContext(options.sdkPair)
        return listOf(
            Fabric262ApiPass(sdkContext),
            Fabric262GradleAndResourcePass(sdkContext),
            Fabric262ValidationPass(sdkContext),
        )
    }
}
