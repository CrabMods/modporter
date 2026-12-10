package com.modporter.rules.neoforge1211to2612

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

class Neo2612RulePackProvider : RulePackProvider {
    override val id = "neoforge1211-neoforge2612"
    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> = Neo2612Rules.create(context, options)
}
