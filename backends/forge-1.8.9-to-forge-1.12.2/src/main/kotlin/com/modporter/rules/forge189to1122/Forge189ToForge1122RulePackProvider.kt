package com.modporter.rules.forge189to1122

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/** Rule pack migrating Forge 1.8.9 mods to Forge 1.12.2 using paired SDKs and zero reflection. */
class Forge189ToForge1122RulePackProvider : RulePackProvider {
    override val id = "forge189-forge1122"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> = listOf(
        Forge189To1122GradleBuildPass(options.sdkPair),
        Forge189To1122ResourcePass(),
        Forge189To1122AsmRemapPass(),
        Forge189To1122SrgNamesPass(),
        Forge189To1122TypedApiPass(options.sdkPair),
        Forge189To1122FmlPass(),
        Forge189HookContracts()
    )
}
