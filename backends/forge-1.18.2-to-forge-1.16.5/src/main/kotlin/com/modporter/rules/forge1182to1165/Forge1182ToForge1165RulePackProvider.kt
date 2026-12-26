package com.modporter.rules.forge1182to1165

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/** Rule pack backporting Forge 1.18.2 mods (JDK 17 Mojang) to Forge 1.16.5 (JDK 8 MCP/SRG). */
class Forge1182ToForge1165RulePackProvider : RulePackProvider {
    override val id = "forge1182-forge1165"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        val sdkContext = Forge1182BackportSdkContext(options.sdkPair, options.portCandidates, deferFlush = true)
        return listOf(
            Forge1182ToForge1165GradleBuildPass(sdkContext),
            Forge1182ToForge1165ResourcePass(sdkContext),
            Forge1182ToForge1165TypedApiPass(sdkContext),
            Forge1182ToForge1165ValidationPass(sdkContext),
        )
    }
}
