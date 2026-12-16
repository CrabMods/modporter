package com.modporter.rules.backport

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/** Registers the lane with the shared RulePacks loader without bypassing route validation. */
class Forge1201To1192RulePackProvider : RulePackProvider {
    override val id = "forge1201-forge1192"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> = listOf(
        Forge1192HistoricalBuildDispatch,
        Forge1192VersionProperties,
        Forge1192Metadata,
        Forge1192CreativeTabMembership,
        Forge1192GradlePins,
        Forge1192DeferredGeneratorKey,
        Forge1192WorldGenScalars,
        Forge1192DragonFightReads,
        Forge1192RegistryOwners,
        Forge1192FixedBiomeGenerator,
        Forge1192ProviderClosurePass,
        Forge1192CategorizedDatagen,
        Forge1192CustomRecipes,
        Forge1192ModelProvidersDatagen,
        Forge1192ModelDisplaySlots,
        Forge1192VendorSoundAliases,
        Forge1192SoundDefinitionsDatagen,
        Forge1192BlockItemTagsDatagen,
        Forge1192BuiltinTagsDatagen,
        Forge1192LootAlternatives,
        Forge1192LootModifierDatagen,
        Forge1192PackMetadata,
        Forge1192DataProviders,
        Forge1192EntityLevelAccess,
        Forge1192ScreenFrame,
        Forge1192MenuRows,
        Forge1192ScreenCommands,
        Forge1192OverlayText,
        Forge1192ParticleSpriteProviders,
        Forge1192BlockPosContaining,
        Forge1192GameTestAssertions,
        Forge1192CommandFeedback,
        Forge1192ItemRendererContext,
        Forge1192PoseAxes,
        Forge1192PagedControls,
        Forge1192SharedEffectResources,
        Forge1192GameTestPlayers,
        Forge1192ReplaceableEmitter,
        Forge1192SpawnCancellation,
        Forge1192WildcardArrays,
        Forge1192WorldCallDiagnostics,
        Forge1192PoseMatrixFlow,
        Forge1192StageMatrixFlow,
        Forge1192ItemStackCopy,
        Forge1192SoundFactories,
        Forge1192DefaultButtons,
        Forge1192DropParameters,
        Forge1192TranslationFallback
    )
}
