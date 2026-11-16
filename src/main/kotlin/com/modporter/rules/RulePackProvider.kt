package com.modporter.rules

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext

/** A bundled version backend supplies semantic rules without a compile dependency from the host. */
interface RulePackProvider {
    val id: String
    fun create(context: MigrationContext, options: PipelineOptions): List<Pass>
}
