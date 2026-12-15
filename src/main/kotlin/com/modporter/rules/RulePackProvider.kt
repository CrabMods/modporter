package com.modporter.rules

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext

/** Supplies the ordered passes for a rule pack registered in rules/packs.json. */
interface RulePackProvider {
    val id: String
    fun create(context: MigrationContext, options: PipelineOptions): List<Pass>
}
