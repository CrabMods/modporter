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

/** Optional capability for a pack that accepts explicit route-rule input profiles. */
interface ProfiledRulePackProvider : RulePackProvider {
    val routeRuleInputProfiles: Set<String>
}

/** Optional sub-capability, preserving the original provider interface for writable rules. */
interface AnalyzeOnlyProfiledRulePackProvider : ProfiledRulePackProvider {
    val analyzeOnlyRouteRuleInputProfiles: Set<String>
}

/** Compatibility for callers that provide their own mappings to a mapping-backed pack. */
internal interface MappedRulePackProvider : RulePackProvider {
    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> =
        create(context, options, mappings = null)

    fun create(context: MigrationContext, options: PipelineOptions, mappings: MappingDatabase?): List<Pass>
}
