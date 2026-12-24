package com.modporter.rules.forge1201to1192

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/** Rule pack migrating native Forge 1.20.1 mods to Forge 1.19.2 using paired SDKs and zero reflection. */
class Forge1201ToForge1192RulePackProvider : RulePackProvider {
    override val id = "forge1201-forge1192"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        val sdkContext = Forge1201BackportSdkContext(options.sdkPair, options.portCandidates)
        return listOf(
            Forge1201ToForge1192GradleBuildPass(sdkContext),
            Forge1201ToForge1192ResourcePass(sdkContext),
            Forge1201ToForge1192TypedApiPass(sdkContext),
            Forge1201ToForge1192ValidationPass(sdkContext),
            Forge1192BackportRuntimeContracts(sdkContext),
        )
    }
}
