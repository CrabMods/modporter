package com.modporter.rules

import com.modporter.core.pipeline.Pass
import com.modporter.mapping.MappingDatabase
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext

/** Supplies the ordered passes for a rule pack registered in rules/packs.json. */
interface RulePackProvider {
    val id: String
    fun create(context: MigrationContext, options: PipelineOptions): List<Pass>
}

/** Optional isolated output stage offered by a selected pack, never a default rule. */
data class OptInPortStage(val id: String, val input: java.nio.file.Path, val output: java.nio.file.Path)

interface OptInPortStageProvider : RulePackProvider {
    val optInPortStages: Set<String>
    /** Emits only external stage artifacts; ordinary Port root selection is unchanged. */
    fun acceptsHomogeneousSourceRoot(stageId: String): Boolean = false
    fun createOptInPortStage(context: MigrationContext, request: OptInPortStage): List<Pass>
}

/** Compatibility for callers that provide their own mappings to a mapping-backed pack. */
internal interface MappedRulePackProvider : RulePackProvider {
    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> =
        create(context, options, mappings = null)

    fun create(context: MigrationContext, options: PipelineOptions, mappings: MappingDatabase?): List<Pass>
}
