package com.modporter.rules

import com.modporter.core.pipeline.Pass
import com.modporter.mapping.MappingDatabase
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import java.util.ServiceLoader
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class RulePackDescriptor(
    val id: String,
    val revision: Int,
    val from: String,
    val to: String,
    val mappingsPrefix: String? = null,
    val validationPatterns: List<String> = emptyList(),
    val detectionPatterns: List<String> = emptyList(),
    val previewOnProjectCopy: Boolean = false,
    val requiresSdkPair: Boolean = false
)

/** Descriptors select applicability; Kotlin factories implement semantic transformations. */
object RulePacks {
    private val descriptors = Json.decodeFromString<List<RulePackDescriptor>>(
        requireNotNull(javaClass.getResourceAsStream("/rules/packs.json"))
            .bufferedReader().use { it.readText() }
    ).also { require(it.map { pack -> pack.id }.distinct().size == it.size) }.associateBy { it.id }

    fun descriptor(id: String) = descriptors[id] ?: error("Unknown rule pack: $id")

    /** Capabilities are chosen from the already selected route packs, not a route-ID switch. */
    fun routeRuleInputProfiles(ids: List<String>): Set<String> {
        val declared = ids.flatMap { id ->
            (provider(id) as? ProfiledRulePackProvider)?.routeRuleInputProfiles.orEmpty()
        }
        require(declared.size == declared.toSet().size) { "Duplicate route-rule input profile for selected packs" }
        return declared.toSet()
    }

    internal fun isAnalysisOnlyInputProfile(ids: List<String>, profile: String): Boolean {
        val declared = ids.mapNotNull { provider(it) as? AnalysisOnlyRuleInputProfiles }
        declared.forEach { pack ->
            require(pack.routeRuleInputProfiles.containsAll(pack.analysisOnlyRouteRuleInputProfiles)) {
                "Analysis-only profiles must be declared by the same provider"
            }
        }
        return declared.any { profile in it.analysisOnlyRouteRuleInputProfiles }
    }

    private fun provider(id: String): RulePackProvider {
        val providers = ServiceLoader.load(RulePackProvider::class.java).filter { it.id == id }.toList()
        require(providers.size == 1) {
            "Expected exactly one bundled implementation for rule pack $id; found ${providers.size}"
        }
        return providers.single()
    }

    fun create(id: String, context: MigrationContext, options: PipelineOptions, mappings: MappingDatabase? = null): List<Pass> {
        val pack = descriptor(id)
        require(pack.from == context.source.platform && pack.to == context.target.platform) {
            "Rule pack $id applies only to ${pack.from} -> ${pack.to}"
        }
        val provider = provider(id)
        return if (mappings != null && provider is MappedRulePackProvider) {
            provider.create(context, options, mappings)
        } else {
            provider.create(context, options)
        }
    }
}

