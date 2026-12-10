package com.modporter.rules

import com.modporter.core.pipeline.Pass
import com.modporter.mapping.MappingDatabase
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.backport.Forge1192BlockPosContaining
import com.modporter.rules.backport.Forge1192CreativeTabMembership
import com.modporter.rules.backport.Forge1192CustomRecipes
import com.modporter.rules.backport.Forge1192DataProviders
import com.modporter.rules.backport.Forge1192ScreenWidgets
import com.modporter.rules.backport.Forge1192EntityLevelAccess
import com.modporter.rules.backport.Forge1192GradlePins
import com.modporter.rules.backport.Forge1192HotBathAlexMobsNativeCalls
import com.modporter.rules.backport.Forge1192HotBathCreatePipe
import com.modporter.rules.backport.Forge1192HotBathFinalNativeContracts
import com.modporter.rules.backport.Forge1192HotBathRuntimeBindings
import com.modporter.rules.backport.Forge1192HotBathFogColor
import com.modporter.rules.backport.Forge1192HotBathSmallNativeContracts
import com.modporter.rules.backport.Forge1192HotBathNativeStateFlags
import com.modporter.rules.backport.Forge1192HotBathStockMagic
import com.modporter.rules.backport.Forge1192Metadata
import com.modporter.rules.backport.Forge1192ParticleSpriteProviders
import com.modporter.rules.backport.Forge1192PlayerLevelAccess
import com.modporter.rules.backport.Forge1192RegistryOwners
import com.modporter.rules.backport.Forge1192VersionProperties
import com.modporter.rules.legacy.Forge1201ToNeo1211Rules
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
            "forge1201-forge1192" -> listOf(Forge1192VersionProperties, Forge1192Metadata, Forge1192CreativeTabMembership, Forge1192GradlePins, Forge1192RegistryOwners, Forge1192CustomRecipes, Forge1192DataProviders, Forge1192ScreenWidgets, Forge1192PlayerLevelAccess, Forge1192EntityLevelAccess, Forge1192ParticleSpriteProviders, Forge1192HotBathFogColor, Forge1192HotBathCreatePipe, Forge1192BlockPosContaining, Forge1192HotBathSmallNativeContracts, Forge1192HotBathStockMagic, Forge1192HotBathNativeStateFlags, Forge1192HotBathAlexMobsNativeCalls, Forge1192HotBathFinalNativeContracts, Forge1192HotBathRuntimeBindings)
            else -> {
                val providers = ServiceLoader.load(RulePackProvider::class.java).filter { it.id == id }.toList()
                require(providers.size == 1) { "Expected exactly one bundled implementation for rule pack $id; found ${providers.size}" }
                providers.single().create(context, options)
            }
        }
    }
}
