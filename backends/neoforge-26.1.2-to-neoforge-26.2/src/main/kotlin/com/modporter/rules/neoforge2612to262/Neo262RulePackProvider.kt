package com.modporter.rules.neoforge2612to262

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

class Neo262RulePackProvider : RulePackProvider {
    override val id = "neoforge2612-neoforge262"
    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> =
        Neo262Rules.create(context, options)
}
