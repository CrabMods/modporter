package com.modporter.rules

import com.modporter.core.pipeline.Pass
import com.modporter.mapping.MappingDatabase
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.legacy.Forge1201ToNeo1211Rules
import com.modporter.rules.legacy.Forge1710To189BlockCallbacksPass
import com.modporter.rules.legacy.Forge1710To189DirectionsPass
import com.modporter.rules.legacy.Forge1710To189FmlPass
import com.modporter.rules.legacy.Forge1710To189GradleBuildPass
import com.modporter.rules.legacy.Forge1710To189TileEntitiesPass
import com.modporter.rules.legacy.Forge1710To189WindmillApiPass
import com.modporter.rules.legacy.Forge1710To189WindmillStatesPass
import com.modporter.rules.legacy.Forge1710To189WindmillRendererPass
import com.modporter.rules.legacy.Forge1710To189WindmillClientAssetsPass
import com.modporter.rules.legacy.Forge1710To189WorldPositionsPass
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
    val detectionPatterns: List<String> = emptyList()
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
        return when (id) {
            "forge1201-neoforge1211" -> Forge1201ToNeo1211Rules.create(
                mappings ?: MappingDatabase.load(requireNotNull(pack.mappingsPrefix)), context, options)
            "forge1710-forge189" -> listOf(
                Forge1710To189WindmillApiPass(options.legacyApiInputs), Forge1710To189GradleBuildPass(),
                Forge1710To189FmlPass(),
                Forge1710To189WorldPositionsPass(), Forge1710To189TileEntitiesPass(),
                Forge1710To189BlockCallbacksPass(), Forge1710To189DirectionsPass(), Forge1710To189WindmillStatesPass(),
                Forge1710To189WindmillRendererPass(), Forge1710To189WindmillClientAssetsPass()
            )
            else -> {
                val providers = ServiceLoader.load(RulePackProvider::class.java).filter { it.id == id }.toList()
                require(providers.size == 1) { "Expected exactly one bundled implementation for rule pack $id; found ${providers.size}" }
                providers.single().create(context, options)
            }
        }
    }
}
