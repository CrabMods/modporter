package com.modporter.rules.fabric2612to1211

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/**
 * Rule pack backporting unobfuscated Fabric 26.1.2 mods (Gradle 9.5.0, Loom 1.17.21, Java 25)
 * to Yarn-mapped Fabric 1.21.1 (Gradle 9.7.0, Loom-remap 1.18.2, Java 21, Loader 0.18.4).
 */
class Fabric2612To1211RulePackProvider : RulePackProvider {
    override val id = "fabric2612-fabric1211"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        val sdkContext = Fabric2612To1211SdkContext(options.sdkPair, stagedPipeline = true)
        return listOf(
            Fabric2612To1211GradleBuildPass(sdkContext),
            Fabric2612To1211ApiAndYarnPass(sdkContext),
            Fabric2612To1211ValidationPass(sdkContext),
        )
    }
}
