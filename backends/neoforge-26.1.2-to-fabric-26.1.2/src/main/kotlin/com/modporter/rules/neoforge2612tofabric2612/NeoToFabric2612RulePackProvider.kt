package com.modporter.rules.neoforge2612tofabric2612

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/**
 * Rule pack migrating unobfuscated Java 25 NeoForge 26.1.2 mods
 * (`net.neoforged.moddev` 2.0.148, Gradle 9.2.1, NeoForge 26.1.2.126)
 * to unobfuscated Java 25 Fabric 26.1.2
 * (`net.fabricmc.fabric-loom` 1.17.21, Gradle 9.5.0, Fabric Loader 0.19.5, Fabric API 0.155.5+26.1.2).
 */
class NeoToFabric2612RulePackProvider : RulePackProvider {
    override val id = "neoforge2612-fabric2612"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.source.platform == "neoforge@26.1.2" && context.target.platform == "fabric@26.1.2") {
            "Rule pack $id only supports neoforge@26.1.2 -> fabric@26.1.2, got ${context.source.platform} -> ${context.target.platform}"
        }
        val sdkContext = NeoToFabric2612SdkContext(options.sdkPair)
        return listOf(
            NeoToFabric2612ApiPass(sdkContext),
            NeoToFabric2612EntrypointAndBridgePass(sdkContext),
            NeoToFabric2612BuildAndMetadataPass(sdkContext),
            NeoToFabric2612ValidationPass(sdkContext),
        )
    }
}
