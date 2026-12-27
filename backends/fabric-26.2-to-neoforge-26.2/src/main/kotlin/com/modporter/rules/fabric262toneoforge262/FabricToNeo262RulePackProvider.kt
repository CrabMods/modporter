package com.modporter.rules.fabric262toneoforge262

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/**
 * Rule pack migrating unobfuscated Java 25 Fabric 26.2 mods
 * (`net.fabricmc.fabric-loom` 1.20.2, Gradle 9.9.4, Fabric Loader 0.20.1)
 * to unobfuscated Java 25 NeoForge 26.2
 * (`net.neoforged.moddev` 2.0.151, Gradle 9.2.1, NeoForge 26.2.0.95).
 */
class FabricToNeo262RulePackProvider : RulePackProvider {
    override val id = "fabric262-neoforge262"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.route.id == "fabric-26.2-to-neoforge-26.2" &&
            context.source.platform == "fabric@26.2" && context.target.platform == "neoforge@26.2" &&
            listOf(context.source, context.target).all { it.javaRelease == 25 && it.mappingMode == "unobfuscated" }) {
            "Rule pack $id only supports fabric@26.2 -> neoforge@26.2, got ${context.source.platform} -> ${context.target.platform}"
        }
        val pair = requireNotNull(options.sdkPair) { "$id requires the route-bound unobfuscated SDK pair" }
        return stagedPasses(FabricToNeo262SdkContext(pair))
    }

    internal fun stagedPasses(
        sdkContext: FabricToNeo262SdkContext,
        checkpoint: (FabricToNeo262Publication.Step, java.nio.file.Path) -> Unit = { _, _ -> },
        accessOwner: (String) -> FabricToNeo262SdkContext.ClassMembers? = sdkContext::accessOwner,
    ): List<Pass> {
        val staging = FabricToNeo262Staging(sdkContext, checkpoint)
        return listOf(
            FabricToNeo262ApiPass(sdkContext),
            FabricToNeo262EntrypointAndBridgePass(sdkContext),
            FabricToNeo262BuildAndMetadataPass(sdkContext, accessOwner),
            FabricToNeo262ValidationPass(sdkContext),
        ).map { staging.wrap(it) }
    }
}
