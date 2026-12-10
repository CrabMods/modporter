package com.modporter.rules.forge189to1122

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/** Source-only experimental pilot. Never claims a target build or native acceptance. */
internal class Forge189ToForge1122RulePackProvider : RulePackProvider {
    override val id = "forge189-forge1122"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.allowExperimental) { "Forge 1.8.9 -> 1.12.2 source-only migration requires --experimental" }
        val sourceOnly = listOf(ForgeWorldGeneratorSignaturePass(), ForgeMathHelperSignaturePass(), ForgeBlocksStaticFieldPass(), ForgeEntityEventGetterPass(), ForgeEntityWorldFieldPass(), ForgeWorldSpawnEntityPass(), ForgeServerHandlerPlayerFieldPass(), ForgeEntityDistancePass(), ForgeDamageSourceAccessorPass(), ForgeWorldProviderDimensionPass(), ForgeItemsStaticFieldPass(), ForgeChatFormattingTextPass(), ForgeSharedAttributeFieldPass(), ForgeMaterialStaticFieldPass(), ForgeSharedAttributeNamePass(), ForgeVec3ScalarLocalPass(), ForgeNativeNavigatorClearPass(), ForgeDamageSourceSingletonFieldPass(), ForgeRenderItemMesherAliasPass(), ForgeBlockExpDropOverridePass(), ForgeCreativeBuildingTabPass(), ForgeModelBakeryVariantsOwnerPass(), ForgeBlockPosSpawnLocalPass(), ForgePlainPlayerChatPass(), ForgeLegacyTranslationFacadePass(), ForgeImmutableMeshVariantLocationsPass(), ForgeConstantNativeMesherRegistrationPass(), ForgeInventoryDisplayNameComponentsPass(), ForgeInventoryUsableCallbackPass(), ForgeNativeMinableClosurePass(), ForgeStepSoundPositionCallbackPass(), ForgeNativeRayOperandVectorsPass())
        val runtimePin = Forge189LegacyRuntimePin.resolve(options.portCandidates, context.target.coordinate)
        return if (runtimePin == null) sourceOnly else sourceOnly + ForgeBlockPosNativeDifficultyPass(runtimePin)
    }
}
