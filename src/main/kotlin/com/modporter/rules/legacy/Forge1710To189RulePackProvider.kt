package com.modporter.rules.legacy

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/** Registers the lane with the shared RulePacks loader without bypassing route validation. */
class Forge1710To189RulePackProvider : RulePackProvider {
    override val id = "forge1710-forge189"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> = listOf(
        Forge1710To189GradleBuildPass(),
        Forge1710To189FmlPass(),
        Forge1710To189WorldPositionsPass(),
        Forge1710To189TileEntitiesPass(),
        Forge1710To189BlockCallbacksPass(),
        Forge1710To189DirectionsPass()
    )
}
