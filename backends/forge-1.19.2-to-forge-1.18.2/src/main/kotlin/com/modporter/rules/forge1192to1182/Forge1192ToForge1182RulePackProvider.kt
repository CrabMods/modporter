package com.modporter.rules.forge1192to1182

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/** Rule pack migrating native Forge 1.19.2 mods to Forge 1.18.2 using paired SDKs and zero reflection. */
class Forge1192ToForge1182RulePackProvider : RulePackProvider {
    override val id = "forge1192-forge1182"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        val sourceForge = requireNotNull(context.source.loaderVersion) { "Missing source Forge profile" }
        val targetForge = requireNotNull(context.target.loaderVersion) { "Missing target Forge profile" }
        require(targetForge == Forge1192ToForge1182GradleBuildPass.TARGET_FORGE_VERSION) {
            "Conflicting Forge build and runtime targets"
        }
        val sdkContext = Forge1192BackportSdkContext(options.sdkPair, options.portCandidates, sourceForge, targetForge)
        return listOf(
            Forge1192ToForge1182GradleBuildPass(sdkContext),
            Forge1192ToForge1182ResourcePass(sdkContext),
            Forge1192ToForge1182TypedApiPass(sdkContext),
            Forge1192ToForge1182ValidationPass(sdkContext),
            Forge1182BackportRuntimeContracts(sdkContext),
        )
    }
}
