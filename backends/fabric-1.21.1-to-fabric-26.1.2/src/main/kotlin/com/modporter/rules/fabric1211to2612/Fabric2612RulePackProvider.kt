package com.modporter.rules.fabric1211to2612

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/**
 * Rule pack migrating native Fabric 1.21.1 mods (Yarn OR Official Mojang mappings)
 * to unobfuscated Fabric 26.1.2 (Gradle 9.5.0, Loom 1.17.21, Java 25, Loader 0.19.5).
 */
class Fabric2612RulePackProvider : RulePackProvider {
    override val id = "fabric1211-fabric2612"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        val sdkContext = Fabric2612SdkContext(options.sdkPair, deferFlush = true)
        return listOf(
            Fabric2612YarnToOfficialPass(sdkContext),
            Fabric2612VanillaAndFabricApiPass(sdkContext),
            Fabric2612GradleAndResourcePass(sdkContext),
            Fabric2612ValidationPass(sdkContext),
        )
    }
}
