package com.modporter.rules.legacy

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

class Forge1710To189RulePackProvider : RulePackProvider {
    override val id = "forge1710-forge189"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> = listOf(
        Forge1710To189GradleBuildPass(options.sdkPair),
        Forge1710To189JavaLayoutPass(),
        Forge1710SrgNamesPass(),
        Forge1710To189TypedApiPass(options.sdkPair),
        Forge1710To189FmlPass()
    )
}
