package com.modporter.rules.forge1122to189

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/** Rule pack migrating Forge 1.12.2 mods to Forge 1.8.9 using paired SDKs and zero reflection. */
class Forge1122ToForge189RulePackProvider : RulePackProvider {
    override val id = "forge1122-forge189"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        val sdkContext = Forge1122BackportSdkContext(options.sdkPair, options.portCandidates)
        return listOf(
            Forge1122ToForge189GradleBuildPass(sdkContext),
            Forge1122ToForge189ResourcePass(sdkContext),
            Forge1122ToForge189TypedApiPass(sdkContext),
            Forge1122ToForge189ValidationPass(sdkContext),
        )
    }
}
