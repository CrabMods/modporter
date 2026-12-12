package com.modporter.rules.forge1165to1182

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.AnalyzeOnlyProfiledRulePackProvider
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class Forge1165ToForge1182RulePackProvider : AnalyzeOnlyProfiledRulePackProvider {
    override val id = "forge1165-forge1182"
    override val routeRuleInputProfiles = setOf(Forge1165NativeTooltipTextPass.profile, Forge1182ExistingNativeMaterialPass.profile,
        Forge1182LegacyRgbPass.profile, Forge1165NativeRawLightAuditPass.profile,
        Forge1165ConfigListenerPass.profile, Forge1165ConfigListenerPass.contextProfile,
        Forge1165ConfigListenerPass.declarationsProfile, Forge1165ConfigPackage.profile,
        Forge1165SlotRecordsPass.profile, Forge1165ConfigSlotIndex.profile, Forge1165ConfigSlotLoadout.profile,
        Forge1165PlayerStateBindings.profile, Forge1165CapabilityViews.profile, Forge1165EquippedState.profile, Forge1165StatePackage.profile,
        Forge1165BreakSpeed.profile, Forge1165DeferredSound.profile, Forge1165WaterAttachment.profile,
        Forge1165MineableBlocks.profile, Forge1165ArmorMaterials.profile, Forge1165EnergyCells.profile,
        Forge1165EnergyCells.inventoryProfile, Forge1165ConfiguredFeatures.profile, Forge1165BiomeFeatures.profile,
        Forge1165PackedLightKeyPass.profile, Forge1165PackedLightKeyPass.directionProfile,
        Forge1165PackedLightKeyPass.fluidProfile, Forge1165NativeNamespacePass.profile, Forge1165NativeNamespacePass.cornerProfile, Forge1165NativeNamespacePass.angleProfile, Forge1165NativeNamespacePass.clampProfile, Forge1165NativeNamespacePass.scalarProfile, Forge1165NativeNamespacePass.voxelProfile, Forge1165NativeNamespacePass.interactionProfile, Forge1165NativeNamespacePass.jsonProfile, Forge1165NativeNamespacePass.interpolationProfile, Forge1165NativeNamespacePass.hsvProfile, Forge1165NativeNamespacePass.utilProfile, Forge1165NativeNamespacePass.terrainProfile, Forge1165NativeNamespacePass.uuidProfile, Forge1165TranslatableConstructorPass.profile, Forge1165TranslatableConstructorPass.resourceProfile, Forge1165LegacyVec3NormalizationPass.profile, Forge1165BlockRangePass.profile, Forge1165BlockRangePass.streamProfile, Forge1165NonNullListPass.profile, Forge1165NonNullListPass.fixedProfile, Forge1165ChunkKeyPass.profile, Forge1165ChunkBoundsPass.profile, Forge1165BoxExpansionPass.profile, Forge1165BoxOverlapPass.profile, Forge1165ClosedNbtPass.profile, Forge1165ClosedNbtPass.stringProfile, Forge1165ClosedNbtPass.nestedProfile, Forge1165ClosedNbtPass.booleanProfile, Forge1165ClosedNbtPass.longProfile, Forge1165ClosedNbtPass.intArrayProfile, Forge1165ClosedNbtPass.mixedProfile, Forge1165ClosedNbtPass.mixedTreeProfile, Forge1165ClosedNbtPass.floatingProfile, Forge1165ClosedNbtPass.byteProfile, Forge1165ClosedNbtPass.intKindsProfile, Forge1165ClosedNbtPass.byteLongArrayProfile, Forge1165ClosedNbtPass.shortKindProfile, Forge1165OwnedPositionSizePass.profile, Forge1165ClosedNbtPass.keyViewProfile, Forge1165NearestDirectionPass.profile, Forge1165NearestDirectionPass.randomProfile, Forge1165NearestDirectionPass.planeProfile, Forge1165OwnedAabbObservationPass.profile, Forge1165OwnedIntegerPropertyPass.profile, Forge1165MonotonicClockPass.profile, Forge1165EffectiveSidePass.profile, Forge1165EffectiveSidePass.logicalThreadProfile, Forge1165EffectiveSidePass.logicalRelayProfile, Forge1165ModBusEventPass.profile, Forge1165FmlLifecyclePass.profile, Forge1165StockEntitySerializerPass.profile, Forge1165DirectUuidTagPass.profile, Forge1165LegacyFormatPrefixPass.profile, Forge1165EnumStringContractPass.profile, Forge1165BooleanPropertyValuePass.profile, Forge1165DirectionPlanePass.profile, Forge1165VectorTurnPass.profile, Forge1165VectorTurnPass.productProfile, Forge1165LocalAttributePass.profile, Forge1165GameRuleBooleanPass.profile, Forge1165FoodBuilderPass.profile, Forge1165FoodBuilderPass.supplierProfile, Forge1165WeightedChoicePass.profile, Forge1165EquipmentIndexPass.profile, Forge1165EquipmentIndexPass.maskProfile, Forge1165MutablePositionPass.profile, Forge1165MutablePositionPass.snapshotProfile, Forge1165MutablePositionPass.moveProfile, Forge1165BlockOrientationPass.profile, Forge1165PlainFloatLerpPass.profile, Forge1165PlainFloatLerpPass.intClampProfile, Forge1165PlainFloatLerpPass.floatingClampProfile, Forge1165PlainFloatLerpPass.floatWrapProfile, Forge1165CapabilitySidePass.profile, Forge1165ClientWindowPass.profile, Forge1165NbtDiscriminatorPass.profile, Forge1165NbtDiscriminatorPass.blockFlagsProfile, Forge1165VectorLengthPass.profile, Forge1165VectorLengthPass.dotProfile, Forge1165VoxelUnionPass.profile, Forge1165VoxelUnionPass.compareProfile, Forge1165VoxelUnionPass.optimizedProfile, Forge1165VoxelUnionPass.singletonProfile, Forge1165LiteralComponentPass.profile, Forge1165LegacyDoubleSqrtPass.profile, Forge1165DoubleRoundingPass.profile, Forge1165DirectionDataIdPass.profile, Forge1165VectorZeroPass.profile, Forge1165PositionDistancePass.profile, Forge1165ClosedNbtListPass.profile, Forge1165ClosedNbtListPass.doubleProfile, Forge1165DyeDataIdPass.profile, Forge1165ResourceTryParsePass.profile, Forge1165GridVectorFactoryPass.profile, Forge1165RecipeIngredientPass.profile, Forge1165RecipeIngredientPass.listProfile, Forge1165PoseStackPass.profile, Forge1165OwnedModelPartPass.profile, Forge1165OwnedModelPartPass.rotationProfile, Forge1165DirectionYawPass.profile, Forge1165OwnedPacketPass.profile, Forge1165OwnedPacketPass.positionProfile, Forge1165OwnedPacketPass.resourceProfile, Forge1165OwnedPacketPass.shortProfile, Forge1165OwnedPacketPass.floatProfile, Forge1165OwnedWorldBorderPass.profile, Forge1165SectionKeyPass.profile, Forge1165OwnedHitResultPass.profile, Forge1165NativeRegistryKeyPass.profile, Forge1165StockBlockStatePass.profile, Forge1165StockBlockStatePass.facingWaterloggedProfile, Forge1165StockBlockStatePass.hardnessProfile, Forge1165StockMaterialFlagsPass.profile, Forge1165RecipeResultJsonPass.profile, Forge1165OwnedComponentStylePass.profile, Forge1165NativeEpsilonPass.profile, Forge1165KeyedPositionNbtPass.profile, Forge1165OwnedStackTransferPass.profile, Forge1165OwnedStackTransferPass.childProfile, Forge1165OwnedStackTransferPass.persistProfile, Forge1165OwnedStackTransferPass.handlerProfile, Forge1165OwnedVanillaInventoryPass.profile, Forge1165OwnedEffectInstancePass.profile, Forge1165OwnedEnchantmentLevelPass.profile, Forge1165StandaloneDataSlotPass.profile, Forge1165StaticPrimitiveAccessTransformPass.profile, Forge1165OwnedStackTransferPass.stackabilityProfile, Forge1165AxisChoicePass.profile, Forge1165BlockNeighborPass.profile, Forge1165FluidStackNbtPass.profile, Forge1165FluidFamilyPass.profile, Forge1165ItemTagMatchPass.profile, Forge1165ItemTagMatchPass.fullProfile, Forge1165ItemTagMatchPass.remainderProfile, Forge1165ItemTagMatchPass.damageProfile, Forge1165PackedPositionDecodePass.profile)

    override val analyzeOnlyRouteRuleInputProfiles = setOf(Forge1165NativeRawLightAuditPass.profile)

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        val resources = if (options.validatedRouteRuleInputProfile in setOf(
                Forge1165ConfigPackage.profile, Forge1165StatePackage.profile, Forge1165BreakSpeed.profile)) {
            Forge1165ConfigPackage.stage(context.source.resourcePackFormat, context.target.resourcePackFormat)
        } else LanguagePackFormatPass(
            requireNotNull(context.source.resourcePackFormat),
            requireNotNull(context.target.resourcePackFormat)
        )
        // Every pass in this group requires a typed net.minecraft owner.
        val minecraft = listOf(
            Forge1165TypedStaticCallsPass(options.namedApiInputs,
                exactClampProfileSelected = options.validatedRouteRuleInputProfile in setOf(Forge1165NativeNamespacePass.clampProfile, Forge1165NativeNamespacePass.scalarProfile),
                exactFloatClampProfileSelected = options.validatedRouteRuleInputProfile == Forge1165NativeNamespacePass.hsvProfile,
                exactDoubleClampProfileSelected = options.validatedRouteRuleInputProfile == Forge1165NativeNamespacePass.terrainProfile,
                exactIntClampProfileSelected = options.validatedRouteRuleInputProfile == Forge1165PlainFloatLerpPass.intClampProfile,
                exactRecoveredFloatingClampProfileSelected = options.validatedRouteRuleInputProfile == Forge1165PlainFloatLerpPass.floatingClampProfile),
            Forge1165NativeArmorValuePass(options.namedApiInputs),
            Forge1165ThornsFactoryPass(options.namedApiInputs),
            Forge1165LastAttackTrackingPass(options.namedApiInputs),
            Forge1165EntityFireSecondsPass(options.namedApiInputs),
            Forge1165EntityPositionAxisPass(options.namedApiInputs),
            Forge1165LayerBrightnessPass(options.namedApiInputs),
            Forge1165EntityBlockPositionPass(options.namedApiInputs),
            Forge1165DimensionSkyReadPass(options.namedApiInputs),
            Forge1165WorldLogicalSidePass(options.namedApiInputs),
            Forge1165SkyDarkeningPass(options.namedApiInputs)
        )
        val selected = when (options.validatedRouteRuleInputProfile) {
            Forge1165NativeTooltipTextPass.profile -> Forge1165NativeTooltipTextPass.optIn(options.routeRuleInputs)
            Forge1182ExistingNativeMaterialPass.profile -> Forge1182ExistingNativeMaterialPass.optIn(options.routeRuleInputs)
            Forge1182LegacyRgbPass.profile -> Forge1182LegacyRgbPass.optIn(options.routeRuleInputs)
            Forge1165NativeRawLightAuditPass.profile -> Forge1165NativeRawLightAuditPass.optIn(options.routeRuleInputs)
            Forge1165PackedLightKeyPass.profile -> Forge1165PackedLightKeyPass.optIn(options.routeRuleInputs)
            Forge1165PackedLightKeyPass.directionProfile -> Forge1165PackedLightKeyPass.directionOptIn(options.routeRuleInputs)
            Forge1165PackedLightKeyPass.fluidProfile -> Forge1165PackedLightKeyPass.fluidOptIn(options.routeRuleInputs)
            Forge1165NativeNamespacePass.profile -> Forge1165NativeNamespacePass.optIn(options.routeRuleInputs)
            Forge1165TranslatableConstructorPass.profile -> options.routeRuleInputs?.let { Forge1165TranslatableConstructorPass(it) }
            Forge1165PackedPositionDecodePass.profile -> options.routeRuleInputs?.let(::Forge1165PackedPositionDecodePass)
            Forge1165ItemTagMatchPass.profile -> options.routeRuleInputs?.let { Forge1165ItemTagMatchPass(it) }
            Forge1165ItemTagMatchPass.fullProfile -> options.routeRuleInputs?.let { Forge1165ItemTagMatchPass(it,fullStack=true) }
            Forge1165ItemTagMatchPass.remainderProfile -> options.routeRuleInputs?.let { Forge1165ItemTagMatchPass(it,remainderOnly=true) }
            Forge1165ItemTagMatchPass.damageProfile -> options.routeRuleInputs?.let { Forge1165ItemTagMatchPass(it,damageOnly=true) }
            Forge1165FluidFamilyPass.profile -> options.routeRuleInputs?.let(::Forge1165FluidFamilyPass)
            Forge1165FluidStackNbtPass.profile -> options.routeRuleInputs?.let(::Forge1165FluidStackNbtPass)
            Forge1165BlockNeighborPass.profile -> options.routeRuleInputs?.let(::Forge1165BlockNeighborPass)
            Forge1165OwnedStackTransferPass.profile -> options.routeRuleInputs?.let { Forge1165OwnedStackTransferPass(it) }
            Forge1165AxisChoicePass.profile -> options.routeRuleInputs?.let(::Forge1165AxisChoicePass)
            Forge1165OwnedStackTransferPass.stackabilityProfile -> options.routeRuleInputs?.let { Forge1165OwnedStackTransferPass(it, stackability=true) }
            Forge1165StaticPrimitiveAccessTransformPass.profile -> options.routeRuleInputs?.let(::Forge1165StaticPrimitiveAccessTransformPass)
            Forge1165StandaloneDataSlotPass.profile -> options.routeRuleInputs?.let(::Forge1165StandaloneDataSlotPass)
            Forge1165OwnedEnchantmentLevelPass.profile -> options.routeRuleInputs?.let(::Forge1165OwnedEnchantmentLevelPass)
            Forge1165OwnedEffectInstancePass.profile -> options.routeRuleInputs?.let(::Forge1165OwnedEffectInstancePass)
            Forge1165OwnedVanillaInventoryPass.profile -> options.routeRuleInputs?.let(::Forge1165OwnedVanillaInventoryPass)
            Forge1165OwnedStackTransferPass.handlerProfile -> options.routeRuleInputs?.let { Forge1165OwnedStackTransferPass(it, handler=true) }
            Forge1165OwnedStackTransferPass.persistProfile -> options.routeRuleInputs?.let { Forge1165OwnedStackTransferPass(it, persistence=true) }
            Forge1165OwnedStackTransferPass.childProfile -> options.routeRuleInputs?.let { Forge1165OwnedStackTransferPass(it, children=true) }
            Forge1165KeyedPositionNbtPass.profile -> options.routeRuleInputs?.let(::Forge1165KeyedPositionNbtPass)
            Forge1165NativeEpsilonPass.profile -> options.routeRuleInputs?.let(::Forge1165NativeEpsilonPass)
            Forge1165OwnedComponentStylePass.profile -> options.routeRuleInputs?.let(::Forge1165OwnedComponentStylePass)
            Forge1165RecipeResultJsonPass.profile -> options.routeRuleInputs?.let(::Forge1165RecipeResultJsonPass)
            Forge1165StockBlockStatePass.profile -> options.routeRuleInputs?.let { Forge1165StockBlockStatePass(it) }
            Forge1165StockMaterialFlagsPass.profile -> options.routeRuleInputs?.let(::Forge1165StockMaterialFlagsPass)
            Forge1165StockBlockStatePass.facingWaterloggedProfile -> options.routeRuleInputs?.let { Forge1165StockBlockStatePass(it, exactFacingWaterlogged=true) }
            Forge1165StockBlockStatePass.hardnessProfile -> options.routeRuleInputs?.let { Forge1165StockBlockStatePass(it, hardness=true) }
            Forge1165NativeRegistryKeyPass.profile -> options.routeRuleInputs?.let(::Forge1165NativeRegistryKeyPass)
            Forge1165OwnedHitResultPass.profile -> options.routeRuleInputs?.let(::Forge1165OwnedHitResultPass)
            Forge1165SectionKeyPass.profile -> options.routeRuleInputs?.let(::Forge1165SectionKeyPass)
            Forge1165OwnedWorldBorderPass.profile -> options.routeRuleInputs?.let(::Forge1165OwnedWorldBorderPass)
            Forge1165OwnedPacketPass.floatProfile -> options.routeRuleInputs?.let { Forge1165OwnedPacketPass(it, floats=true) }
            Forge1165OwnedPacketPass.shortProfile -> options.routeRuleInputs?.let { Forge1165OwnedPacketPass(it,shorts=true) }
            Forge1165OwnedPacketPass.resourceProfile -> options.routeRuleInputs?.let { Forge1165OwnedPacketPass(it,resource=true) }
            Forge1165OwnedPacketPass.positionProfile -> options.routeRuleInputs?.let { Forge1165OwnedPacketPass(it, position=true) }
            Forge1165OwnedPacketPass.profile -> options.routeRuleInputs?.let { Forge1165OwnedPacketPass(it) }
            Forge1165DirectionYawPass.profile -> options.routeRuleInputs?.let(::Forge1165DirectionYawPass)
            Forge1165PoseStackPass.profile -> options.routeRuleInputs?.let(::Forge1165PoseStackPass)
            Forge1165OwnedModelPartPass.profile -> options.routeRuleInputs?.let(::Forge1165OwnedModelPartPass)
            Forge1165OwnedModelPartPass.rotationProfile -> options.routeRuleInputs?.let { Forge1165OwnedModelPartPass(it,literalRotations=true) }
            Forge1165RecipeIngredientPass.listProfile -> options.routeRuleInputs?.let { Forge1165RecipeIngredientPass(it,listOnly=true) }
            Forge1165RecipeIngredientPass.profile -> options.routeRuleInputs?.let(::Forge1165RecipeIngredientPass)
            Forge1165GridVectorFactoryPass.profile -> options.routeRuleInputs?.let(::Forge1165GridVectorFactoryPass)
            Forge1165ResourceTryParsePass.profile -> options.routeRuleInputs?.let(::Forge1165ResourceTryParsePass)
            Forge1165DyeDataIdPass.profile -> options.routeRuleInputs?.let(::Forge1165DyeDataIdPass)
            Forge1165ClosedNbtListPass.profile -> options.routeRuleInputs?.let { Forge1165ClosedNbtListPass(it) }
            Forge1165ClosedNbtListPass.doubleProfile -> options.routeRuleInputs?.let { Forge1165ClosedNbtListPass(it,doubleList=true) }
            Forge1165PositionDistancePass.profile -> options.routeRuleInputs?.let(::Forge1165PositionDistancePass)
            Forge1165VectorZeroPass.profile -> options.routeRuleInputs?.let(::Forge1165VectorZeroPass)
            Forge1165DirectionDataIdPass.profile -> options.routeRuleInputs?.let(::Forge1165DirectionDataIdPass)
            Forge1165DoubleRoundingPass.profile -> options.routeRuleInputs?.let(::Forge1165DoubleRoundingPass)
            Forge1165LegacyDoubleSqrtPass.profile -> options.routeRuleInputs?.let(::Forge1165LegacyDoubleSqrtPass)
            Forge1165LiteralComponentPass.profile -> options.routeRuleInputs?.let(::Forge1165LiteralComponentPass)
            Forge1165VoxelUnionPass.profile -> options.routeRuleInputs?.let { Forge1165VoxelUnionPass(it) }
            Forge1165VoxelUnionPass.optimizedProfile -> options.routeRuleInputs?.let { Forge1165VoxelUnionPass(it, optimizedList=true) }
            Forge1165VoxelUnionPass.singletonProfile -> options.routeRuleInputs?.let { Forge1165VoxelUnionPass(it, singletonIdentity=true) }
            Forge1165VoxelUnionPass.compareProfile -> options.routeRuleInputs?.let { Forge1165VoxelUnionPass(it,compare=true) }
            Forge1165VectorLengthPass.profile -> options.routeRuleInputs?.let { Forge1165VectorLengthPass(it) }
            Forge1165VectorLengthPass.dotProfile -> options.routeRuleInputs?.let { Forge1165VectorLengthPass(it,dot=true) }
            Forge1165PlainFloatLerpPass.profile -> options.routeRuleInputs?.let { Forge1165PlainFloatLerpPass(it) }
            Forge1165NbtDiscriminatorPass.profile -> options.routeRuleInputs?.let { Forge1165NbtDiscriminatorPass(it) }
            Forge1165NbtDiscriminatorPass.blockFlagsProfile -> options.routeRuleInputs?.let { Forge1165NbtDiscriminatorPass(it,blockFlags=true) }
            Forge1165ClientWindowPass.profile -> options.routeRuleInputs?.let(::Forge1165ClientWindowPass)
            Forge1165CapabilitySidePass.profile -> options.routeRuleInputs?.let(::Forge1165CapabilitySidePass)
            Forge1165PlainFloatLerpPass.floatingClampProfile -> options.routeRuleInputs?.let { Forge1165PlainFloatLerpPass(it, exactFloatingClamp=true) }
            Forge1165PlainFloatLerpPass.floatWrapProfile -> options.routeRuleInputs?.let { Forge1165PlainFloatLerpPass(it,exactFloatWrap=true) }
            Forge1165PlainFloatLerpPass.intClampProfile -> options.routeRuleInputs?.let { Forge1165PlainFloatLerpPass(it, exactIntClamp=true) }
            Forge1165BlockOrientationPass.profile -> options.routeRuleInputs?.let(::Forge1165BlockOrientationPass)
            Forge1165MutablePositionPass.moveProfile -> options.routeRuleInputs?.let { Forge1165MutablePositionPass(it, snapshots = false, moves = true) }
            Forge1165MutablePositionPass.snapshotProfile -> options.routeRuleInputs?.let { Forge1165MutablePositionPass(it, snapshots = true) }
            Forge1165MutablePositionPass.profile -> options.routeRuleInputs?.let(::Forge1165MutablePositionPass)
            Forge1165BiomeFeatures.profile -> options.routeRuleInputs?.let {
                Forge1165SlotRecordsPass(it, configuredFeatures = true, biomeFeatures = true)
            }
            Forge1165ConfiguredFeatures.profile -> options.routeRuleInputs?.let {
                Forge1165SlotRecordsPass(it, configuredFeatures = true)
            }
            Forge1165EnergyCells.inventoryProfile -> options.routeRuleInputs?.let {
                Forge1165SlotRecordsPass(it, stackInventory = true)
            }
            Forge1165EnergyCells.profile -> options.routeRuleInputs?.let {
                Forge1165SlotRecordsPass(it, energyCells = true)
            }
            Forge1165ArmorMaterials.profile -> options.routeRuleInputs?.let {
                Forge1165SlotRecordsPass(it, armorMaterials = true)
            }
            Forge1165MineableBlocks.profile -> options.routeRuleInputs?.let {
                Forge1165SlotRecordsPass(it, waterAttachment = true, registeredBlocks = true)
            }
            Forge1165WaterAttachment.profile -> options.routeRuleInputs?.let {
                Forge1165SlotRecordsPass(it, waterAttachment = true)
            }
            Forge1165DeferredSound.profile -> options.routeRuleInputs?.let {
                Forge1165SlotRecordsPass(it, soundRegistry = true)
            }
            Forge1165BreakSpeed.profile -> options.routeRuleInputs?.let {
                Forge1165SlotRecordsPass(it, configIndex = true, loadout = true, playerModel = true,
                    providerView = true, equippedState = true, packaged = true, breakSpeed = true)
            }
            Forge1165StatePackage.profile -> options.routeRuleInputs?.let {
                Forge1165SlotRecordsPass(it, configIndex = true, loadout = true, playerModel = true,
                    providerView = true, equippedState = true, packaged = true)
            }
            Forge1165EquippedState.profile -> options.routeRuleInputs?.let {
                Forge1165SlotRecordsPass(it, configIndex = true, loadout = true, playerModel = true,
                    providerView = true, equippedState = true)
            }
            Forge1165CapabilityViews.profile -> options.routeRuleInputs?.let {
                Forge1165SlotRecordsPass(it, configIndex = true, loadout = true, playerModel = true, providerView = true)
            }
            Forge1165PlayerStateBindings.profile -> options.routeRuleInputs?.let {
                Forge1165SlotRecordsPass(it, configIndex = true, loadout = true, playerModel = true)
            }
            Forge1165ConfigSlotLoadout.profile -> options.routeRuleInputs?.let {
                Forge1165SlotRecordsPass(it, configIndex = true, loadout = true)
            }
            Forge1165ConfigSlotIndex.profile -> options.routeRuleInputs?.let { Forge1165SlotRecordsPass(it, configIndex = true) }
            Forge1165SlotRecordsPass.profile -> options.routeRuleInputs?.let { Forge1165SlotRecordsPass(it) }
            Forge1165EquipmentIndexPass.profile -> options.routeRuleInputs?.let(::Forge1165EquipmentIndexPass)
            Forge1165EquipmentIndexPass.maskProfile -> options.routeRuleInputs?.let { Forge1165EquipmentIndexPass(it,slotMask=true) }
            Forge1165WeightedChoicePass.profile -> options.routeRuleInputs?.let(::Forge1165WeightedChoicePass)
            Forge1165FoodBuilderPass.profile -> options.routeRuleInputs?.let(::Forge1165FoodBuilderPass)
            Forge1165FoodBuilderPass.supplierProfile -> options.routeRuleInputs?.let { Forge1165FoodBuilderPass(it,supplierMode=true) }
            Forge1165GameRuleBooleanPass.profile -> options.routeRuleInputs?.let(::Forge1165GameRuleBooleanPass)
            Forge1165LocalAttributePass.profile -> options.routeRuleInputs?.let(::Forge1165LocalAttributePass)
            Forge1165VectorTurnPass.profile -> options.routeRuleInputs?.let(::Forge1165VectorTurnPass)
            Forge1165VectorTurnPass.productProfile -> options.routeRuleInputs?.let { Forge1165VectorTurnPass(it,componentProduct=true) }
            Forge1165DirectionPlanePass.profile -> options.routeRuleInputs?.let(::Forge1165DirectionPlanePass)
            Forge1165BooleanPropertyValuePass.profile -> options.routeRuleInputs?.let(::Forge1165BooleanPropertyValuePass)
            Forge1165EnumStringContractPass.profile -> options.routeRuleInputs?.let(::Forge1165EnumStringContractPass)
            Forge1165LegacyFormatPrefixPass.profile -> options.routeRuleInputs?.let(::Forge1165LegacyFormatPrefixPass)
            Forge1165DirectUuidTagPass.profile -> options.routeRuleInputs?.let(::Forge1165DirectUuidTagPass)
            Forge1165MonotonicClockPass.profile -> options.routeRuleInputs?.let(::Forge1165MonotonicClockPass)
            Forge1165EffectiveSidePass.profile -> options.routeRuleInputs?.let(::Forge1165EffectiveSidePass)
            Forge1165EffectiveSidePass.logicalThreadProfile -> options.routeRuleInputs?.let { Forge1165EffectiveSidePass.logicalThreads(it) }
            Forge1165EffectiveSidePass.logicalRelayProfile -> options.routeRuleInputs?.let { Forge1165EffectiveSidePass.logicalRelay(it) }
            Forge1165ModBusEventPass.profile -> options.routeRuleInputs?.let(::Forge1165ModBusEventPass)
            Forge1165ConfigListenerPass.profile -> options.routeRuleInputs?.let { Forge1165ConfigListenerPass(it) }
            Forge1165ConfigPackage.profile -> options.routeRuleInputs?.let {
                Forge1165ConfigListenerPass(it, directContext = true, declarations = true, packaged = true)
            }
            Forge1165ConfigListenerPass.declarationsProfile -> options.routeRuleInputs?.let {
                Forge1165ConfigListenerPass(it, directContext = true, declarations = true)
            }
            Forge1165ConfigListenerPass.contextProfile -> options.routeRuleInputs?.let {
                Forge1165ConfigListenerPass(it, directContext = true)
            }
            Forge1165FmlLifecyclePass.profile -> options.routeRuleInputs?.let(::Forge1165FmlLifecyclePass)
            Forge1165StockEntitySerializerPass.profile -> options.routeRuleInputs?.let(::Forge1165StockEntitySerializerPass)
            Forge1165OwnedIntegerPropertyPass.profile -> options.routeRuleInputs?.let(::Forge1165OwnedIntegerPropertyPass)
            Forge1165OwnedAabbObservationPass.profile -> options.routeRuleInputs?.let(::Forge1165OwnedAabbObservationPass)
            Forge1165NearestDirectionPass.randomProfile -> options.routeRuleInputs?.let { Forge1165NearestDirectionPass(it,randomOnly=true) }
            Forge1165NearestDirectionPass.planeProfile -> options.routeRuleInputs?.let { Forge1165NearestDirectionPass(it,planeOnly=true) }
            Forge1165NearestDirectionPass.profile -> options.routeRuleInputs?.let(::Forge1165NearestDirectionPass)
            Forge1165ClosedNbtPass.keyViewProfile -> options.routeRuleInputs?.let { Forge1165ClosedNbtPass(it, stringsOnly=false, keyViewOnly=true) }
            Forge1165OwnedPositionSizePass.profile -> options.routeRuleInputs?.let(::Forge1165OwnedPositionSizePass)
            Forge1165ClosedNbtPass.shortKindProfile -> options.routeRuleInputs?.let { Forge1165ClosedNbtPass(it, stringsOnly=false, shortKindOnly=true) }
            Forge1165ClosedNbtPass.byteLongArrayProfile -> options.routeRuleInputs?.let { Forge1165ClosedNbtPass(it, stringsOnly=false, byteLongArraysOnly=true) }
            Forge1165ClosedNbtPass.intKindsProfile -> options.routeRuleInputs?.let { Forge1165ClosedNbtPass(it, stringsOnly=false, intKindsOnly=true) }
            Forge1165ClosedNbtPass.byteProfile -> options.routeRuleInputs?.let { Forge1165ClosedNbtPass(it, stringsOnly=false, bytesOnly=true) }
            Forge1165ClosedNbtPass.floatingProfile -> options.routeRuleInputs?.let { Forge1165ClosedNbtPass(it, stringsOnly=false, floatingOnly=true) }
            Forge1165ClosedNbtPass.mixedTreeProfile -> options.routeRuleInputs?.let { Forge1165ClosedNbtPass(it, stringsOnly=false, mixedTree=true) }
            Forge1165ClosedNbtPass.mixedProfile -> options.routeRuleInputs?.let { Forge1165ClosedNbtPass(it, stringsOnly=false, mixedPrimitives=true) }
            Forge1165ClosedNbtPass.intArrayProfile -> options.routeRuleInputs?.let { Forge1165ClosedNbtPass(it,stringsOnly=false,intArraysOnly=true) }
            Forge1165ClosedNbtPass.longProfile -> options.routeRuleInputs?.let { Forge1165ClosedNbtPass(it, stringsOnly = false, longsOnly = true) }
            Forge1165ClosedNbtPass.booleanProfile -> options.routeRuleInputs?.let { Forge1165ClosedNbtPass(it, stringsOnly = false, booleansOnly = true) }
            Forge1165ClosedNbtPass.nestedProfile -> options.routeRuleInputs?.let { Forge1165ClosedNbtPass(it, stringsOnly = false, nestedOnly = true) }
            Forge1165ClosedNbtPass.stringProfile -> options.routeRuleInputs?.let { Forge1165ClosedNbtPass(it, stringsOnly = true) }
            Forge1165ClosedNbtPass.profile -> options.routeRuleInputs?.let(::Forge1165ClosedNbtPass)
            Forge1165BoxOverlapPass.profile -> options.routeRuleInputs?.let(::Forge1165BoxOverlapPass)
            Forge1165BoxExpansionPass.profile -> options.routeRuleInputs?.let(::Forge1165BoxExpansionPass)
            Forge1165ChunkBoundsPass.profile -> options.routeRuleInputs?.let(::Forge1165ChunkBoundsPass)
            Forge1165ChunkKeyPass.profile -> options.routeRuleInputs?.let(::Forge1165ChunkKeyPass)
            Forge1165NonNullListPass.fixedProfile -> options.routeRuleInputs?.let { Forge1165NonNullListPass(it, fixed=true) }
            Forge1165NonNullListPass.profile -> options.routeRuleInputs?.let(::Forge1165NonNullListPass)
            Forge1165BlockRangePass.streamProfile -> options.routeRuleInputs?.let { Forge1165BlockRangePass(it, streamMode=true) }
            Forge1165BlockRangePass.profile -> options.routeRuleInputs?.let { Forge1165BlockRangePass(it) }
            Forge1165LegacyVec3NormalizationPass.profile -> options.routeRuleInputs?.let(::Forge1165LegacyVec3NormalizationPass)
            Forge1165TranslatableConstructorPass.resourceProfile -> options.routeRuleInputs?.let { Forge1165TranslatableConstructorPass(it, resourceId = true) }
            Forge1165NativeNamespacePass.uuidProfile -> Forge1165NativeNamespacePass.optIn(options.routeRuleInputs, selectUuid = true)
            Forge1165NativeNamespacePass.terrainProfile -> Forge1165NativeNamespacePass.optIn(options.routeRuleInputs, selectTerrain = true)
            Forge1165NativeNamespacePass.utilProfile -> Forge1165NativeNamespacePass.optIn(options.routeRuleInputs, selectUtil = true)
            Forge1165NativeNamespacePass.hsvProfile -> Forge1165NativeNamespacePass.optIn(options.routeRuleInputs, selectHsv = true)
            Forge1165NativeNamespacePass.interpolationProfile -> Forge1165NativeNamespacePass.optIn(options.routeRuleInputs, selectInterpolation = true)
            Forge1165NativeNamespacePass.jsonProfile -> Forge1165NativeNamespacePass.optIn(options.routeRuleInputs, selectJson = true)
            Forge1165NativeNamespacePass.interactionProfile -> Forge1165NativeNamespacePass.optIn(options.routeRuleInputs, selectInteraction = true)
            Forge1165NativeNamespacePass.voxelProfile -> Forge1165NativeNamespacePass.optIn(options.routeRuleInputs, selectVoxelBoxes = true)
            Forge1165NativeNamespacePass.scalarProfile -> Forge1165NativeNamespacePass.optIn(options.routeRuleInputs, selectScalars = true)
            Forge1165NativeNamespacePass.clampProfile -> Forge1165NativeNamespacePass.optIn(options.routeRuleInputs, selectClamps = true)
            Forge1165NativeNamespacePass.angleProfile -> Forge1165NativeNamespacePass.optIn(options.routeRuleInputs, selectAngles = true)
            Forge1165NativeNamespacePass.cornerProfile -> Forge1165NativeNamespacePass.optIn(options.routeRuleInputs, selectCorners = true)
            else -> null
        }
        if (selected is Forge1165SlotRecordsPass) {
            return selected.route(minecraft, resources, noOtherSdk = options.namedApiInputs == null)
        }
        if (selected is Forge1165FmlOwnerPass) {
            return selected.withMinecraftPasses(minecraft, resources, allowExclusion = options.namedApiInputs == null)
        }
        return listOf(resources) + minecraft + listOfNotNull(selected)
    }
}

/**
 * Both versions use the same string-to-string language JSON. Only migrate the
 * pack format of a verifiably language-only resource root, not mixed asset/data
 * metadata, worldgen, models, or arbitrary project resources.
 */
private class LanguagePackFormatPass(private val from: Int, private val to: Int) : Pass {
    override val name = "Forge translation-only pack metadata"
    override val order = 1
    private val json = Json { prettyPrint = true }
    private val namespace = Regex("[a-z0-9_.-]+")
    private val locale = Regex("[a-z0-9_]+[.]json")

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(projectDir: Path, write: Boolean): PassResult {
        val src = projectDir.resolve("src")
        val main = src.resolve("main")
        val resources = main.resolve("resources")
        val metadata = resources.resolve("pack.mcmeta")
        if (!Files.isRegularFile(metadata, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        if (listOf(src, main, resources).any { Files.isSymbolicLink(it) } ||
            Files.exists(src.resolve("generated/resources"), NOFOLLOW_LINKS) ||
            Files.isSymbolicLink(src.resolve("generated"))) {
            return skipped("Cannot prove a single non-generated language resource root")
        }
        return try {
            val before = Files.readString(metadata)
            val doc = json.parseToJsonElement(before) as? JsonObject ?: return skipped("Invalid pack metadata")
            val pack = doc["pack"] as? JsonObject ?: return skipped("Missing pack metadata")
            if (pack["pack_format"] == JsonPrimitive(to)) return PassResult(name, emptyList())
            if (pack["pack_format"] != JsonPrimitive(from)) return skipped("Unexpected source pack format")
            if (!languageOnly(resources, metadata)) return skipped("Resource root is not exclusively language JSON")
            val after = json.encodeToString(
                JsonObject.serializer(), JsonObject(doc + ("pack" to JsonObject(pack + ("pack_format" to JsonPrimitive(to)))))
            ) + "\n"
            if (write) Files.writeString(metadata, after)
            PassResult(name, listOf(Change(metadata, 1, "Update language-only resource pack format",
                before, after, Confidence.HIGH, "forge-language-pack-format")))
        } catch (_: IllegalArgumentException) {
            skipped("Malformed JSON left unchanged")
        }
    }

    private fun skipped(reason: String) = PassResult(name, emptyList(), skipped = listOf(reason))

    private fun languageOnly(resources: Path, metadata: Path): Boolean {
        var found = false
        Files.walk(resources).use { entries ->
            for (entry in entries) {
                if (entry == metadata || Files.isDirectory(entry, NOFOLLOW_LINKS)) continue
                if (!Files.isRegularFile(entry, NOFOLLOW_LINKS)) return false
                val relative = resources.relativize(entry)
                if (relative.nameCount != 4 || relative.getName(0).toString() != "assets" ||
                    !namespace.matches(relative.getName(1).toString()) || relative.getName(2).toString() != "lang" ||
                    !locale.matches(relative.getName(3).toString())) return false
                val translations = json.parseToJsonElement(Files.readString(entry)) as? JsonObject ?: return false
                if (translations.values.any { it !is JsonPrimitive || !it.isString }) return false
                found = true
            }
        }
        return found
    }
}
