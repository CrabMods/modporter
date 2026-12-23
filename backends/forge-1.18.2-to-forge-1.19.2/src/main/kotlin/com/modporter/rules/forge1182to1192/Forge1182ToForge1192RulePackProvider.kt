package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/** Rule pack migrating Forge 1.18.2 mods to Forge 1.19.2 using paired SDKs and zero reflection. */
class Forge1182ToForge1192RulePackProvider : RulePackProvider {
    override val id = "forge1182-forge1192"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        val sdkContext = Forge1182SdkContext(options.sdkPair, options.portCandidates)
        return listOf(
            Forge1182ToForge1192GradleBuildPass(sdkContext),
            Forge1182ToForge1192ResourcePass(sdkContext),
            Forge1182ToForge1192TypedApiPass(sdkContext),
            Forge1182ToForge1192ValidationPass(sdkContext),
            Forge1192RuntimeContracts(sdkContext),
        )
    }
}
