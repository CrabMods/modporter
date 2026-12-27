package com.modporter.rules.neoforge1211tofabric1211

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/**
 * Rule pack migrating native Mojang-mapped NeoForge 1.21.1 mods to Yarn-mapped Fabric 1.21.1
 * using paired SDK locks, official Mojang/Intermediary/Yarn mapping joins, and JavaParser AST rewriting.
 */
class NeoForgeToFabric1211RulePackProvider : RulePackProvider {
    override val id = "neoforge1211-fabric1211"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.source.platform == "neoforge@1.21.1" && context.target.platform == "fabric@1.21.1") {
            "Route mismatch for $id: expected neoforge@1.21.1 -> fabric@1.21.1, got ${context.source.platform} -> ${context.target.platform}"
        }
        val sdkContext = NeoForgeToFabricSdkContext(options.sdkPair, deferFlushToFinalPass = true)
        return listOf(
            NeoForgeToFabricGradleBuildPass(sdkContext),
            NeoForgeToFabricMappingsPass(sdkContext),
            NeoForgeToFabricApiPass(sdkContext),
            NeoForgeToFabricResourcePass(sdkContext),
        )
    }
}
