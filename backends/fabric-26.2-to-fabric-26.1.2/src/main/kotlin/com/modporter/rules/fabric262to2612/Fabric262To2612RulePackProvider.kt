package com.modporter.rules.fabric262to2612

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/**
 * Rule pack backporting unobfuscated Fabric 26.2 mods (Java 25, Loader 0.20.1, Loom 1.20.2, Gradle 9.9.4)
 * to unobfuscated Fabric 26.1.2 (Java 25, Loader 0.19.5, Loom 1.17.21, Gradle 9.5.0).
 */
class Fabric262To2612RulePackProvider : RulePackProvider {
    override val id = "fabric262-fabric2612"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        val sdkContext = Fabric262To2612SdkContext(options.sdkPair, deferFlush = true)
        return listOf(
            Fabric262To2612ApiPass(sdkContext),
            Fabric262To2612GradleAndResourcePass(sdkContext),
            Fabric262To2612ValidationPass(sdkContext),
        )
    }
}
