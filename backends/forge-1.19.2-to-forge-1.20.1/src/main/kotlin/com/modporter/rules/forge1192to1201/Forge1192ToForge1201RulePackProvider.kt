package com.modporter.rules.forge1192to1201

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/** Rule pack migrating Forge 1.19.2 mods to Forge 1.20.1 using paired SDKs and zero reflection. */
class Forge1192ToForge1201RulePackProvider : RulePackProvider {
    override val id = "forge1192-forge1201"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        val sdkContext = Forge1192SdkContext(options.sdkPair, options.portCandidates)
        return listOf(
            Forge1192ToForge1201GradleBuildPass(sdkContext),
            Forge1192ToForge1201ResourcePass(sdkContext),
            Forge1192ToForge1201TypedApiPass(sdkContext),
            Forge1192ToForge1201ValidationPass(sdkContext),
            Forge1201RuntimeContracts(sdkContext),
        )
    }
}
