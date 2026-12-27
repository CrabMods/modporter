package com.modporter.rules.fabric2612toneoforge2612

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider
import java.nio.file.Path

/**
 * Rule pack migrating unobfuscated Java 25 Fabric 26.1.2 mods
 * (`net.fabricmc.fabric-loom` 1.17.21, Gradle 9.5.0, Fabric Loader 0.19.5)
 * to unobfuscated Java 25 NeoForge 26.1.2
 * (`net.neoforged.moddev` 2.0.148, Gradle 9.2.1, NeoForge 26.1.2.126).
 */
class FabricToNeo2612RulePackProvider : RulePackProvider {
    override val id = "fabric2612-neoforge2612"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.source.platform == "fabric@26.1.2" && context.target.platform == "neoforge@26.1.2") {
            "Rule pack $id only supports fabric@26.1.2 -> neoforge@26.1.2, got ${context.source.platform} -> ${context.target.platform}"
        }
        return stagedPasses(FabricToNeo2612SdkContext(options.sdkPair))
    }

    internal fun stagedPasses(
        sdkContext: FabricToNeo2612SdkContext,
        beforeOperation: (Path, Boolean) -> Unit = { _, _ -> },
    ): List<Pass> {
        val staging = FabricToNeo2612Staging(sdkContext, beforeOperation)
        return listOf(
            FabricToNeo2612ApiPass(sdkContext),
            FabricToNeo2612EntrypointAndBridgePass(sdkContext),
            FabricToNeo2612BuildAndMetadataPass(sdkContext),
            FabricToNeo2612ValidationPass(sdkContext),
        ).map { staging.wrap(it) }
    }
}
