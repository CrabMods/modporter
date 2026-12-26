package com.modporter.rules.neoforge262to2612

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

class Neo262To2612RulePackProvider : RulePackProvider {
    override val id = "neoforge262-neoforge2612"
    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> =
        Neo262To2612Rules.create(context, options)
}
