package com.modporter.rules.forge1165to1182

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/** Rule pack migrating Forge 1.16.5 mods to Forge 1.18.2 using paired SDKs and zero reflection. */
class Forge1165ToForge1182RulePackProvider : RulePackProvider {
    override val id = "forge1165-forge1182"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        val sdkContext = Forge1165SdkContext(options.sdkPair, options.portCandidates)
        return listOf(
            Forge1165To1182GradleBuildPass(sdkContext),
            Forge1165To1182ResourcePass(sdkContext),
            Forge1165To1182TypedApiPass(sdkContext),
            Forge1165To1182FmlValidationPass(sdkContext),
            Forge1182RuntimeContracts(),
        )
    }
}
