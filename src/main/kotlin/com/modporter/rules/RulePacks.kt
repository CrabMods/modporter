package com.modporter.rules

import com.modporter.core.pipeline.Pass
import com.modporter.mapping.MappingDatabase
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.legacy.Forge1201ToNeo1211Rules
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class RulePackDescriptor(
    val id: String,
    val revision: Int,
    val from: String,
    val to: String,
    val mappingsPrefix: String,
    val validationPatterns: List<String>,
    val detectionPatterns: List<String>
)

/** Descriptors select applicability; Kotlin factories implement semantic transformations. */
object RulePacks {
    private val descriptors = Json.decodeFromString<List<RulePackDescriptor>>(
        requireNotNull(javaClass.getResourceAsStream("/rules/packs.json"))
            .bufferedReader().use { it.readText() }
    ).also { require(it.map { pack -> pack.id }.distinct().size == it.size) }.associateBy { it.id }

    fun descriptor(id: String) = descriptors[id] ?: error("Unknown rule pack: $id")

    fun create(id: String, context: MigrationContext, options: PipelineOptions, mappings: MappingDatabase? = null): List<Pass> {
        val pack = descriptor(id)
        require(pack.from == context.source.platform && pack.to == context.target.platform) {
            "Rule pack $id applies only to ${pack.from} -> ${pack.to}"
        }
        val database = mappings ?: MappingDatabase.load(pack.mappingsPrefix)
        return when (id) {
            "forge1201-neoforge1211" -> Forge1201ToNeo1211Rules.create(database, context, options)
            else -> error("No Kotlin implementation for rule pack $id")
        }
    }
}
