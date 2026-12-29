package com.modporter.rules.fabric1211toneoforge1211

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/**
 * Rule pack migrating native Fabric 1.21.1 mods (Yarn or Official Mojang mappings)
 * to NeoForge 1.21.1 (ModDevGradle 2.0.140, Gradle 8.14.4, NeoForge 21.1.230, Mojang mappings).
 */
class FabricToNeoForge1211RulePackProvider : RulePackProvider {
    override val id = "fabric1211-neoforge1211"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        val sdkContext = FabricToNeoForge1211SdkContext(options.sdkPair, stagedPipeline = true)
        return listOf(
            FabricToNeoForge1211MappingPass(sdkContext),
            FabricToNeoForge1211ApiPass(sdkContext),
            FabricToNeoForge1211GradlePass(sdkContext),
        )
    }
}
