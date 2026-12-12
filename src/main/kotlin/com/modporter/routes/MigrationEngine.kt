package com.modporter.routes

import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pipeline
import com.modporter.core.pipeline.PipelineResult
import com.modporter.core.pipeline.ProjectCopy
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.rules.RulePacks
import com.modporter.rules.backport.ReviewedForge1192DimensionKey
import com.modporter.rules.backport.ReviewedForge1192BiomeKeys
import com.modporter.rules.backport.ReviewedForge1192ClosedBiomeFactory
import com.modporter.rules.backport.ReviewedForge1192LiteralDryClimate
import com.modporter.rules.backport.ReviewedForge1192OwnedAudio
import com.modporter.rules.backport.ReviewedForge1192VariableSoundFactory
import com.modporter.rules.backport.ReviewedForge1192DyeColorScalar
import com.modporter.rules.backport.ReviewedForge1192ImmediateCriterion
import com.modporter.rules.backport.ReviewedForge1192BuiltinPackVersion
import com.modporter.rules.backport.ReviewedForge1192MapColorCopy
import com.modporter.rules.backport.ReviewedForge1192EntityTypeTagKey
import com.modporter.rules.backport.ReviewedForge1192NativeSoundLineage
import com.modporter.rules.backport.ReviewedForge1192BetweenClosedCenter
import com.modporter.rules.backport.ReviewedForge1192OwnedEyeOffsetCenter
import com.modporter.rules.backport.ReviewedForge1192RotationSegment
import com.modporter.rules.backport.ReviewedForge1192GuardedStackIdentity
import com.modporter.rules.backport.ReviewedForge1192OwnedCraftSnapshot
import com.modporter.rules.backport.ReviewedForge1192OwnedEnumDefault
import com.modporter.rules.backport.ReviewedForge1192OwnedLootDisjunction
import com.modporter.rules.backport.ReviewedForge1192GuardedChunkStatus
import com.modporter.rules.backport.ReviewedForge1192PrivateStructureReference
import com.modporter.rules.backport.ReviewedForge1192DetachedPackJsonPath
import com.modporter.rules.backport.ReviewedForge1192PrivateGridConstructor
import com.modporter.rules.backport.ReviewedForge1192OwnedLanguageKey
import com.modporter.rules.backport.ReviewedForge1192PlayerDimensionCriterion
import com.modporter.rules.backport.ReviewedForge1192PrimitiveBlockCoordinates
import com.modporter.rules.backport.ReviewedForge1192OrderedBlockBounds
import com.modporter.rules.backport.ReviewedForge1192ArmorMaterialFieldCodec
import com.modporter.rules.backport.ReviewedForge1192NonEmptyStringFieldCodec
import com.modporter.rules.backport.ReviewedForge1192MapCenterField
import com.modporter.rules.backport.ReviewedForge1192ModelDisplayContext
import com.modporter.rules.backport.ReviewedForge1192ConfigList
import com.modporter.rules.backport.ReviewedForge1192ParticleRegister
import com.modporter.rules.backport.ReviewedForge1192DustColor
import com.modporter.rules.backport.ReviewedForge1192StandingWall
import com.modporter.rules.backport.ReviewedForge1192StructureInfo
import com.modporter.rules.backport.ReviewedForge1192LootRegistryKeys
import com.modporter.rules.backport.ReviewedForge1192GuardedBlockPosition
import com.modporter.rules.backport.ReviewedForge1192BiomePrecipitationRead
import com.modporter.rules.backport.ReviewedForge1192ArmorSlotAccessor
import com.modporter.rules.backport.ReviewedForge1192EntityGroundAccessor
import com.modporter.rules.backport.ReviewedForge1192ConstantBonemealBridge
import com.modporter.rules.backport.ReviewedForge1192NativeAtAccess
import com.modporter.rules.backport.ReviewedForge1192NamedChest
import com.modporter.rules.backport.ReviewedForge1192StaticTags
import java.nio.file.Files
import java.nio.file.Path

internal interface ReviewedRouteRuleScope : ProjectScopedPass {
    fun verifyFinalOutput(projectDir: Path)
}

/** Executes registered semantic rules; planning alone never changes a project. */
object MigrationEngine {
    fun context(plan: MigrationPlan, evidence: List<String> = emptyList(), allowExperimental: Boolean = false): MigrationContext {
        plan.requireExecutable(allowExperimental)
        require(plan.steps.size == 1) {
            "Composed path requires an intermediate-artifact executor and its own validation; run explicit steps for now"
        }
        val route = plan.steps.single()
        require(route.source == plan.source && route.target == plan.target)
        require(MigrationRoutes.get(route.id) == route) { "Only registered route definitions may execute" }
        return MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target), evidence, allowExperimental)
    }

    fun run(project: Path, context: MigrationContext, options: PipelineOptions,
            dryRun: Boolean = false, confidence: Confidence = Confidence.LOW): PipelineResult = runConfigured(project, context, options, null, dryRun, confidence)

    internal fun reviewedRuleInput(context: MigrationContext, manifest: Path, source: Path,
                                   allowAnalysisOnly: Boolean = false, ownerNativeAuthority: Path? = null): ReviewedRouteRuleScope {
        require(context.allowExperimental && context.route.rulePacks == listOf("forge1201-forge1192") &&
            MigrationRoutes.get(context.route.id) == context.route) { "This route does not admit the supplied reviewed rule input" }
        if (ReviewedForge1192PrivateStructureReference.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native owned crafting snapshot only consumes reviewed compiler inputs" }
            return ReviewedForge1192PrivateStructureReference.load(manifest,source)
        }
        if (ReviewedForge1192DetachedPackJsonPath.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native detached pack JSON path only consumes reviewed compiler inputs" }
            return ReviewedForge1192DetachedPackJsonPath.load(manifest,source)
        }
        if (ReviewedForge1192PrivateGridConstructor.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native private crafting-grid allocation only consumes reviewed compiler inputs" }
            return ReviewedForge1192PrivateGridConstructor.load(manifest,source)
        }
        if (ReviewedForge1192OwnedLanguageKey.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native owned ResourceLocation language key only consumes reviewed compiler inputs" }
            return ReviewedForge1192OwnedLanguageKey.load(manifest,source)
        }
        if (ReviewedForge1192PlayerDimensionCriterion.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native PlayerTrigger dimension criterion only consumes reviewed compiler inputs" }
            return ReviewedForge1192PlayerDimensionCriterion.load(manifest,source)
        }
        if (ReviewedForge1192PrimitiveBlockCoordinates.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native primitive BlockPos coordinates only consume reviewed compiler inputs" }
            return ReviewedForge1192PrimitiveBlockCoordinates.load(manifest,source)
        }
        if (ReviewedForge1192OrderedBlockBounds.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native ordered BlockPos AABB corners only consume reviewed compiler inputs" }
            return ReviewedForge1192OrderedBlockBounds.load(manifest,source)
        }
        if (ReviewedForge1192ArmorMaterialFieldCodec.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native armor material codec only consume reviewed compiler inputs" }
            return ReviewedForge1192ArmorMaterialFieldCodec.load(manifest,source)
        }
        if (ReviewedForge1192NonEmptyStringFieldCodec.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native non-empty string field codec only consumes reviewed compiler inputs" }
            return ReviewedForge1192NonEmptyStringFieldCodec.load(manifest,source)
        }
        if (ReviewedForge1192MapCenterField.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native map center field only consumes reviewed compiler inputs" }
            return ReviewedForge1192MapCenterField.load(manifest,source)
        }
        if (ReviewedForge1192ModelDisplayContext.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native stock model display context only consumes reviewed compiler inputs" }
            return ReviewedForge1192ModelDisplayContext.load(manifest,source)
        }
        if (ReviewedForge1192StructureInfo.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native structure carrier reads only consume reviewed compiler inputs" }
            return ReviewedForge1192StructureInfo.load(manifest,source)
        }
        if (ReviewedForge1192StandingWall.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native standing/wall item only consumes reviewed compiler inputs" }
            return ReviewedForge1192StandingWall.load(manifest,source)
        }
        if (ReviewedForge1192DustColor.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native dust color only consumes reviewed compiler inputs" }
            return ReviewedForge1192DustColor.load(manifest,source)
        }
        if (ReviewedForge1192ParticleRegister.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native particle registration only consumes reviewed compiler inputs" }
            return ReviewedForge1192ParticleRegister.load(manifest,source)
        }
        if (ReviewedForge1192ConfigList.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native stock config list only consumes reviewed compiler inputs" }
            return ReviewedForge1192ConfigList.load(manifest,source)
        }
        if (ReviewedForge1192LootRegistryKeys.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native loot serializer registry key only consumes reviewed compiler inputs" }
            return ReviewedForge1192LootRegistryKeys.load(manifest,source)
        }
        if (ReviewedForge1192GuardedBlockPosition.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native guarded BlockPos Position factory only consumes reviewed compiler inputs" }
            return ReviewedForge1192GuardedBlockPosition.load(manifest,source)
        }
        if (ReviewedForge1192BiomePrecipitationRead.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native Biome precipitation read only consumes reviewed compiler inputs" }
            return ReviewedForge1192BiomePrecipitationRead.load(manifest,source)
        }
        if (ReviewedForge1192ArmorSlotAccessor.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native ArmorItem slot getter only consumes reviewed compiler inputs" }
            return ReviewedForge1192ArmorSlotAccessor.load(manifest,source)
        }
        if (ReviewedForge1192EntityGroundAccessor.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native Entity ground accessor only consumes reviewed compiler inputs" }
            return ReviewedForge1192EntityGroundAccessor.load(manifest,source)
        }
        if (ReviewedForge1192ConstantBonemealBridge.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native constant bonemeal ABI bridge only consumes reviewed compiler inputs" }
            return ReviewedForge1192ConstantBonemealBridge.load(manifest,source)
        }
        if (ReviewedForge1192NativeAtAccess.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native access restoration only consumes reviewed compiler inputs" }
            return ReviewedForge1192NativeAtAccess.load(manifest,source)
        }
        if (ReviewedForge1192GuardedChunkStatus.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native owned crafting snapshot only consumes reviewed compiler inputs" }
            return ReviewedForge1192GuardedChunkStatus.load(manifest,source)
        }
        if (ReviewedForge1192OwnedLootDisjunction.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native owned crafting snapshot only consumes reviewed compiler inputs" }
            return ReviewedForge1192OwnedLootDisjunction.load(manifest,source)
        }
        if (ReviewedForge1192OwnedEnumDefault.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native owned crafting snapshot only consumes reviewed compiler inputs" }
            return ReviewedForge1192OwnedEnumDefault.load(manifest,source)
        }
        if (ReviewedForge1192OwnedCraftSnapshot.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native owned crafting snapshot only consumes reviewed compiler inputs" }
            return ReviewedForge1192OwnedCraftSnapshot.load(manifest,source)
        }
        if (ReviewedForge1192GuardedStackIdentity.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native guarded stack identity only consumes reviewed compiler inputs" }
            return ReviewedForge1192GuardedStackIdentity.load(manifest,source)
        }
        if (ReviewedForge1192RotationSegment.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native rotation segments only consume reviewed compiler inputs" }
            return ReviewedForge1192RotationSegment.load(manifest,source)
        }
        if (ReviewedForge1192OwnedEyeOffsetCenter.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native eye-offset centers only consume reviewed compiler inputs" }
            return ReviewedForge1192OwnedEyeOffsetCenter.load(manifest,source)
        }
        if (ReviewedForge1192BetweenClosedCenter.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native block centers only consume reviewed compiler inputs" }
            return ReviewedForge1192BetweenClosedCenter.load(manifest,source)
        }
        if (ReviewedForge1192NativeSoundLineage.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Native sound lookups only consume reviewed compiler inputs" }
            return ReviewedForge1192NativeSoundLineage.load(manifest,source)
        }
        if (ReviewedForge1192EntityTypeTagKey.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Entity-type TagKey only consumes reviewed compiler inputs" }
            return ReviewedForge1192EntityTypeTagKey.load(manifest,source,allowAnalysisOnly)
        }
        if (ReviewedForge1192MapColorCopy.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Map color setters only consume reviewed compiler inputs" }
            return ReviewedForge1192MapColorCopy.load(manifest,source)
        }
        if (ReviewedForge1192BuiltinPackVersion.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Stock pack version only consumes reviewed compiler inputs" }
            return ReviewedForge1192BuiltinPackVersion.load(manifest,source)
        }
        if (ReviewedForge1192ImmediateCriterion.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Immediate criteria only consume reviewed compiler input" }
            return ReviewedForge1192ImmediateCriterion.load(manifest,source)
        }
        if (ReviewedForge1192DyeColorScalar.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "DyeColor scalars only consume reviewed compiler input" }
            return ReviewedForge1192DyeColorScalar.load(manifest,source)
        }
        if (ReviewedForge1192VariableSoundFactory.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Variable sound factory only consumes reviewed compiler input" }
            return ReviewedForge1192VariableSoundFactory.load(manifest,source)
        }
        if (ReviewedForge1192OwnedAudio.selects(manifest,source)) {
            require(ownerNativeAuthority == null) { "Owned native audio analysis does not consume a signing authority" }
            return ReviewedForge1192OwnedAudio.load(manifest,source,allowAnalysisOnly)
        }
        if (ReviewedForge1192LiteralDryClimate.selects(manifest, source)) {
            require(ownerNativeAuthority == null) { "Dry climate only consumes reviewed compiler input" }
            return ReviewedForge1192LiteralDryClimate.load(manifest, source)
        }
        if (ReviewedForge1192ClosedBiomeFactory.selects(manifest, source)) {
            require(ownerNativeAuthority == null) { "Closed biome factory analysis does not consume a signing authority" }
            return ReviewedForge1192ClosedBiomeFactory.load(manifest, source, allowAnalysisOnly)
        }
        if (ReviewedForge1192BiomeKeys.selects(manifest, source)) {
            require(ownerNativeAuthority == null) { "Biome key analysis does not consume a signing authority" }
            return ReviewedForge1192BiomeKeys.load(manifest, source, allowAnalysisOnly)
        }
        if (ReviewedForge1192NamedChest.selects(manifest, source)) {
            require(ownerNativeAuthority == null) { "Named chest analysis does not consume an owner authority" }
            return ReviewedForge1192NamedChest.load(manifest, source, allowAnalysisOnly)
        }
        if (ReviewedForge1192StaticTags.selects(manifest, source)) {
            return ReviewedForge1192StaticTags.load(manifest, source, ownerNativeAuthority)
        }
        return ReviewedForge1192DimensionKey.load(manifest, source, allowAnalysisOnly, ownerNativeAuthority)
    }

    internal fun runWithReviewedRule(project: Path, context: MigrationContext, options: PipelineOptions,
                                     review: ReviewedRouteRuleScope, dryRun: Boolean,
                                     confidence: Confidence): PipelineResult {
        require(context.allowExperimental && context.route.rulePacks == listOf("forge1201-forge1192")) {
            "Reviewed rule profile does not admit this route"
        }
        return runConfigured(project, context, options, review, dryRun, confidence)
    }

    private fun runConfigured(project: Path, context: MigrationContext, options: PipelineOptions,
                              review: ReviewedRouteRuleScope?, dryRun: Boolean,
                              confidence: Confidence): PipelineResult {
        require(context.route.status == RouteStatus.AVAILABLE ||
            (context.allowExperimental && context.route.status == RouteStatus.EXPERIMENTAL))
        require(MigrationRoutes.get(context.route.id) == context.route) { "Only registered route definitions may execute" }
        options.portCandidates.verifyFor(context.target.coordinate)
        val rulePacks = context.route.rulePacks
        val passes = listOfNotNull(review) + rulePacks.flatMap { RulePacks.create(it, context, options) }
        val name = "${context.source.platform} → ${context.target.platform}"
        // A reviewed scope may authorize analysis only, never simulate its Apply.
        if (dryRun && review == null && rulePacks.any { RulePacks.descriptor(it).previewOnProjectCopy }) {
            return previewOnCopy(project, Pipeline(passes, Confidence.LOW, false, name, context), confidence)
        }
        val result = Pipeline(passes, confidence, dryRun, name, context).run(project)
        if (!dryRun && review != null && result.totalErrors == 0) review.verifyFinalOutput(project)
        return result
    }

    private fun previewOnCopy(project: Path, pipeline: Pipeline, confidence: Confidence): PipelineResult {
        val temp = Path.of(System.getProperty("java.io.tmpdir")).toRealPath()
        val scratch = Files.createTempDirectory(temp, "modporter-preview-")
        check(scratch.toRealPath().parent == temp) { "Preview workspace escaped the temporary directory" }
        try {
            val workingProject = scratch.resolve("project")
            ProjectCopy.copy(project, workingProject)
            val result = pipeline.run(workingProject)
            return result.copy(
                dryRun = true,
                passResults = result.passResults.map { pass ->
                    pass.copy(changes = pass.changes.filter { it.confidence.ordinal <= confidence.ordinal })
                }
            )
        } finally {
            // The scratch directory belongs to this invocation. Walking it never follows links.
            Files.walk(scratch).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }
    }
}
