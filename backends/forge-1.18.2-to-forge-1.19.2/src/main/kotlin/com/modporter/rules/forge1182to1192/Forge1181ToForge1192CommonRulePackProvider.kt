package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/** Explicit common subset for the separately pinned Forge 39.0.36 source API. */
class Forge1181ToForge1192CommonRulePackProvider : RulePackProvider {
    override val id = "forge1181-forge1192-common"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> =
        listOf(
            LegacyChatFactories(setOf("TranslatableComponent")).forCommonOutput(options.portOutput),
            ForgeRegistryFieldRenames(setOf("BLOCK_ENTITIES")).forCommonOutput(options.portOutput),
            ForgeEventAccessors(setOf("net.minecraftforge.event.entity.EntityJoinWorldEvent"))
                .forOutput(options.portOutput),
        )
}
