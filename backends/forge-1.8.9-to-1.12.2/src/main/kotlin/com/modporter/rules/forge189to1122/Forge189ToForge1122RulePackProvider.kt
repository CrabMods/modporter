package com.modporter.rules.forge189to1122

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.AnalysisOnlyRuleInputProfiles

/** Source-only experimental pilot. Never claims a target build or native acceptance. */
internal class Forge189ToForge1122RulePackProvider : AnalysisOnlyRuleInputProfiles {
    override val analysisOnlyRouteRuleInputProfiles = setOf(ForgeTypedPartialMathCohortPass.eventPreviewProfile)
    override val id = "forge189-forge1122"
    override val routeRuleInputProfiles = setOf(ForgeTypedPartialMathCohortPass.profile, ForgeTypedPartialMathCohortPass.slotProfile, ForgeTypedPartialMathCohortPass.worldProfile, ForgeTypedPartialMathCohortPass.buttonProfile, ForgeTypedPartialMathCohortPass.experienceProfile, ForgeTypedPartialMathCohortPass.registryProfile, ForgeTypedPartialMathCohortPass.screenFontProfile, ForgeTypedPartialMathCohortPass.armorIndexProfile, ForgeTypedPartialMathCohortPass.eventPreviewProfile, ForgeFixedIntWatcherPass.profile, ForgeLegacyIeepInstancePass.profile, ForgeTypedBlocksFieldPass.profile, ForgeTypedItemsBlocksFieldUnionPass.profile, ForgeTypedItemsBlocksWorldFieldUnionPass.profile, ForgeTypedTerrainMaterialFieldsPass.profile, ForgeTypedOwnedMutableBlockPosPass.profile, ForgeTypedSinglePassBlockBoxPass.profile, ForgeTypedTileWorldFieldPass.profile, ForgeTypedDyePaletteReadPass.profile, ForgeTypedLocalChatColourPass.profile, ForgeTypedOwnedStructureCenterPass.profile, ForgeTypedStructureBoxContainsPass.profile, ForgeTypedChunkCoordinateKeyPass.profile, ForgeTypedArrowPickupStatePass.profile, ForgeTypedLocalChatClickPass.profile, ForgeTypedPackedBlockPositionPass.profile, ForgeTypedFreshEntityHitPass.profile, ForgeTypedFreshVectorLengthPass.profile, ForgeTypedCanonicalModelKeyPass.profile, ForgeFreshIntBlockPosPass.profile, ForgeFreshIntBlockPosPass.directionalProfile, ForgeFreshIntBlockPosPass.floatingProfile, ForgeFreshIntBlockPosPass.entitySnapshotProfile, ForgeTypedItemsFieldPass.profile, ForgeTypedTextureAtlasFieldPass.profile, ForgeTypedSlotPositionPass.profile, ForgeTypedArmorInventoryIndexPass.profile, ForgeTypedEntityWorldFieldPass.profile, ForgeTypedItemsEntityWorldUnionPass.profile, ForgeTypedGuiButtonPositionPass.profile, ForgeTypedMinecraftClientFieldPass.profile, ForgeTypedClientFieldUnionPass.profile, ForgeTypedSingleUnitClientFieldUnionPass.profile, ForgeTypedSingleUnitClientFontFieldUnionPass.profile, ForgeTypedAtSlotPreview.profile, ForgeTileRegistrationSpellingPass.profile, ForgeTypedGuiScreenFontPass.profile, ForgeTypedServerConnectionPass.profile, ForgeTypedExperienceSyncPass.profile, ForgeTypedRetainedGuiDrawPass.profile, ForgeTypedEntityVelocityPass.profile, ForgeTypedFreshEntityItemPayloadPass.profile, ForgeTypedClientConnectionPass.profile, ForgeTypedStockSqrtPass.profile, ForgeTypedStockTrigPass.profile, ForgeTypedStockAbsPass.profile, ForgeTypedStockRangedMotionPass.profile, ForgeTypedStockWorldCoordinateMotionPass.profile, ForgeTypedInventoryDisplayNamePass.profile, ForgeTypedCenteredNativeTitlePass.profile, ForgeTypedScreenTextClientCohortPass.profile, ForgeTypedStockVerifiedScalarCohortPass.profile, ForgeTypedDispenserFacingPass.profile, ForgeTypedFreshAttributeNamePass.profile, ForgeTypedFreshAttributeNamePass.watchedProfile, ForgeTypedStockClampPass.profile, ForgeTypedStockIntClampPass.profile, ForgeTypedStockIntClampAndCeilPass.profile, ForgeTypedStockClampFloatRoundingPass.profile, ForgeTypedMinecraftFontPass.profile, ForgeTypedTessellatorCpuPass.profile, ForgeTypedMouseHitKindPass.profile, ForgeTypedBlockLayerPass.profile, ForgeTypedBlockStateContainerPass.profile, ForgeTypedBlockConstructorMaterialPass.profile, ForgeTypedBlockMaskBridgePass.profile, ForgeTypedCommandCallbackBridgePass.profile, ForgeTypedItemAnimationPass.profile, ForgeTypedCommonTranslationLookupPass.profile, ForgeTypedCommonTranslationLookupPass.formattedProfile, ForgeTypedCommonTranslationLookupPass.colorUnionProfile, ForgeTypedCommonTranslationLookupPass.renderedColorUnionProfile, ForgeTypedStockRoundingPass.profile, ForgeTypedStockAngularRandomPass.profile, ForgeTypedNbtPredicatePass.profile, ForgeTypedFreshAabbGrowPass.profile, ForgeTypedLegacyNbtRuntime.profile, ForgeTypedLegacyNbtRuntime.onV115Profile, ForgeTypedLegacyNbtRuntime.mixedProfile, ForgeTypedLegacyHurtRuntime.profile, ForgeTypedLegacyWorldEventRuntime.profile, ForgeTypedLegacyEntityEventRuntime.profile, ForgeTypedLegacyPlayerEventRuntime.profile, ForgeTypedLegacyPlayerCloneRuntime.profile, ForgeTypedLegacyLivingAttackRuntime.profile, ForgeTypedLegacyPlayerCloneRuntime.coinstallProfile, ForgeTypedLegacyLivingDropsRuntime.profile, ForgeTypedSharedAttackAttributeNamePass.profile, ForgeTypedFreshNormalizedVectorPass.profile, ForgeTypedToolMaterialDamagePass.profile, ForgeTypedBlockUpdatePacketPass.profile, ForgeTypedVelocityPacketPass.profile, ForgeTypedSystemTranslationPacketPass.profile, ForgeTypedLegacyEnchantmentRuntime.profile, ForgeTypedLegacyEnchantmentRuntime.onV115Profile, ForgeTypedLegacyStackTagEqualityRuntime.profile, ForgeTypedLegacyStackTagEqualityRuntime.onV115Profile, ForgeTypedLegacyStackItemTagRuntime.profile, ForgeTypedCombinedLightPositionPass.profile, ForgeTypedEntityDistancePass.profile, ForgeTypedFormattingStringsPass.profile, ForgeTypedMouseHitEntityPass.profile, ForgeTypedMouseHitSidePass.profile) +
        ForgeTypedStockBlocksCohortPass.profile + ForgeTypedPartialMathCohortPass.stockBlocksProfile +
        ForgeTypedCoordinateCarrier.profile + ForgeTypedDoorReads.profile + ForgeTypedBiomeNames.profile + ForgeNativeEventSlots.profile +
        ForgeLegacyIeepInstancePass.directProfile + ForgeNativeEventSlots.stackProfile + ForgeTypedProviderSlot.profile +
        ForgeTypedDecorationSlots.profile + ForgeTypedWorldRead.profile + ForgeTypedBlockKeys.profile + ForgeTypedStateViews.profile +
        ForgeTypedBiomeMembership.profile + ForgeTypedBlockLabels.profile + ForgeTypedBlockLabels.gameplay +
        ForgeTypedBlockRegistration.profile + ForgeTypedBlockRegistration.gameplay + ForgeTypedItemFactory.profile +
        ForgeTypedClientModelBoundary.profile + ForgeTypedItemTooltipPass.profile + ForgeTypedStackCountPass.profile +
        ForgeTypedInventoryIngress.profile + ForgeTypedInventoryProjection.plainProfile +
        ForgeTypedInventoryProjection.signedProfile + ForgeTypedInventoryPresence.profile +
        ForgeTypedInventoryPresence.snapshots + ForgeTypedLayerNamesPass.profile + ForgeTypedClientReferenceReadsPass.profile +
        ForgeTypedLegacyNbtRuntime.Capability.entries.filter { it.requiresV18Cohabitation || it.requiresV112Cohabitation }.map { it.selector }

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.allowExperimental) { "Forge 1.8.9 -> 1.12.2 source-only migration requires --experimental" }
        val sourceOnly = listOf(ForgeWorldGeneratorSignaturePass(), ForgeMathHelperSignaturePass(), ForgeBlocksStaticFieldPass(), ForgeEntityEventGetterPass(), ForgeEntityWorldFieldPass(), ForgeWorldSpawnEntityPass(), ForgeServerHandlerPlayerFieldPass(), ForgeEntityDistancePass(), ForgeDamageSourceAccessorPass(), ForgeWorldProviderDimensionPass(), ForgeItemsStaticFieldPass(), ForgeChatFormattingTextPass(), ForgeSharedAttributeFieldPass(), ForgeMaterialStaticFieldPass(), ForgeSharedAttributeNamePass(), ForgeVec3ScalarLocalPass(), ForgeNativeNavigatorClearPass(), ForgeDamageSourceSingletonFieldPass(), ForgeRenderItemMesherAliasPass(), ForgeBlockExpDropOverridePass(), ForgeCreativeBuildingTabPass(), ForgeModelBakeryVariantsOwnerPass(), ForgeBlockPosSpawnLocalPass(), ForgePlainPlayerChatPass(), ForgeByteBufStackBoundaryPass(), ForgeInventoryNullSlotBoundaryPass(), ForgeLiteralResourcePathCasePass(), ForgeLegacyTranslationFacadePass(), ForgeImmutableMeshVariantLocationsPass(), ForgeConstantNativeMesherRegistrationPass(), ForgeInventoryDisplayNameComponentsPass(), ForgeInventoryUsableCallbackPass(), ForgeNativeMinableClosurePass(), ForgeStepSoundPositionCallbackPass(), ForgeNativeRayOperandVectorsPass())
        val runtimePin = Forge189LegacyRuntimePin.resolve(options.portCandidates, context.target.coordinate)
        val stateViews = options.validatedRouteRuleInputProfile == ForgeTypedStateViews.profile
        val registrations = options.validatedRouteRuleInputProfile == ForgeTypedBlockRegistration.gameplay
        val labels = registrations || options.validatedRouteRuleInputProfile == ForgeTypedBlockLabels.gameplay
        val biomeMembership = labels || options.validatedRouteRuleInputProfile == ForgeTypedBiomeMembership.profile
        val blockKeys = biomeMembership || stateViews || options.validatedRouteRuleInputProfile == ForgeTypedBlockKeys.profile
        val blockRead = blockKeys || options.validatedRouteRuleInputProfile == ForgeTypedWorldRead.profile
        val decoration = blockRead || options.validatedRouteRuleInputProfile == ForgeTypedDecorationSlots.profile
        require(decoration == (runtimePin?.entry?.coordinate == ForgeTypedDecorationSlots.coordinate)) {
            "The native 2.2.0 decoration runtime and its specific typed profile must be selected together"
        }
        val selected = options.validatedRouteRuleInputProfile
        val signedCount = selected == ForgeTypedInventoryIngress.profile ||
            selected == ForgeTypedInventoryProjection.signedProfile || selected == ForgeTypedStackCountPass.profile
        require(signedCount == (runtimePin?.entry?.coordinate == ForgeTypedStackCountPass.coordinate)) {
            "Signed stack reads and the exact 2.3.0 native runtime must be selected together"
        }
        if (selected == ForgeTypedClientReferenceReadsPass.profile) {
            require(runtimePin == null) { "Direct client reference reads do not install a runtime" }
            return listOf(ForgeTypedClientReferenceReadsPass(requireNotNull(options.routeRuleInputs)))
        }
        if (selected == ForgeTypedLayerNamesPass.profile) {
            require(runtimePin == null) { "Renderer source spelling does not install a runtime" }
            return listOf(ForgeTypedLayerNamesPass(requireNotNull(options.routeRuleInputs)))
        }
        if (signedCount || selected == ForgeTypedInventoryProjection.plainProfile ||
            selected == ForgeTypedInventoryPresence.profile || selected == ForgeTypedInventoryPresence.snapshots) {
            require(signedCount || runtimePin == null) { "Direct inventory profiles do not install a runtime" }
            return listOf(ForgeTypedStackCountPass(requireNotNull(options.routeRuleInputs), runtimePin, requireNotNull(selected)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedItemTooltipPass.profile) {
            require(runtimePin == null) { "The typed tooltip callback profile has no runtime dependency" }
            return listOf(ForgeTypedItemTooltipPass(requireNotNull(options.routeRuleInputs)))
        }
        val clientOwner = options.validatedRouteRuleInputProfile == ForgeTypedClientModelBoundary.profile
        val constructors = clientOwner || options.validatedRouteRuleInputProfile == ForgeTypedItemFactory.profile
        if (constructors || options.validatedRouteRuleInputProfile == ForgeTypedBlockRegistration.profile) {
            require(runtimePin == null) { "Standalone registration does not select an event runtime" }
            return listOf(ForgeTypedPartialMathCohortPass(requireNotNull(options.routeRuleInputs),
                freshBlocks = true, directFactories = constructors, clientOwner = clientOwner))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedBlockLabels.profile) {
            require(runtimePin == null) { "Standalone labels do not select an event runtime" }
            return listOf(ForgeTypedPartialMathCohortPass(requireNotNull(options.routeRuleInputs), blockLabels = true))
        }
        if (options.validatedRouteRuleInputProfile == ForgeNativeEventSlots.stackProfile) {
            require(runtimePin?.entry?.coordinate == ForgeNativeEventSlots.stackCoordinate) {
                "Native event and stack slots require the exact 2.1.0 runtime catalog"
            }
            return listOf(ForgeBlockPosNativeDifficultyPass(runtimePin, requireNotNull(options.routeRuleInputs),
                ForgeTypedLegacyNbtRuntime.Capability.NATIVE_EVENT_STACK))
        }
        require(runtimePin?.entry?.coordinate != ForgeNativeEventSlots.stackCoordinate) {
            "The 2.1.0 native slot runtime requires its own explicit event and stack profile"
        }
        if (options.validatedRouteRuleInputProfile == ForgeNativeEventSlots.profile) {
            require(runtimePin?.entry?.coordinate == ForgeNativeEventSlots.coordinate) {
                "Native event slots require the exact 2.0.0 runtime catalog"
            }
            return listOf(ForgeBlockPosNativeDifficultyPass(runtimePin, requireNotNull(options.routeRuleInputs),
                ForgeTypedLegacyNbtRuntime.Capability.NATIVE_EVENTS))
        }
        require(runtimePin?.entry?.coordinate != ForgeNativeEventSlots.coordinate) {
            "The 2.0.0 native event runtime does not supply legacy 1.x capabilities"
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedPartialMathCohortPass.eventPreviewProfile) {
            return listOf(ForgeTypedPartialMathCohortPass(requireNotNull(options.routeRuleInputs),
                eventPreview = true, previewRuntime = runtimePin))
        }

        val providerSlot = decoration || options.validatedRouteRuleInputProfile == ForgeTypedProviderSlot.profile
        val biomeNames = providerSlot || options.validatedRouteRuleInputProfile == ForgeTypedBiomeNames.profile
        val coordinateCarrier = biomeNames || options.validatedRouteRuleInputProfile == ForgeTypedCoordinateCarrier.profile
        val doorReads = options.validatedRouteRuleInputProfile == ForgeTypedDoorReads.profile
        val expandedBlocks = coordinateCarrier || doorReads || options.validatedRouteRuleInputProfile == ForgeTypedPartialMathCohortPass.stockBlocksProfile
        // Reuse the complete inherited input contract and suppress the same lexical fallbacks.
        val incrementalScope = if (expandedBlocks) ForgeTypedPartialMathCohortPass.armorIndexProfile
            else options.validatedRouteRuleInputProfile
        if (incrementalScope in setOf(ForgeTypedPartialMathCohortPass.profile, ForgeTypedPartialMathCohortPass.slotProfile, ForgeTypedPartialMathCohortPass.worldProfile, ForgeTypedPartialMathCohortPass.buttonProfile, ForgeTypedPartialMathCohortPass.experienceProfile, ForgeTypedPartialMathCohortPass.registryProfile, ForgeTypedPartialMathCohortPass.screenFontProfile, ForgeTypedPartialMathCohortPass.armorIndexProfile)) {
            require(runtimePin == null || decoration) { "The primitive math cohort cannot be mixed with a shared runtime" }
            val chain = listOf(ForgeTypedPartialMathCohortPass(requireNotNull(options.routeRuleInputs),
                slots = incrementalScope == ForgeTypedPartialMathCohortPass.slotProfile,
                worlds = incrementalScope == ForgeTypedPartialMathCohortPass.worldProfile,
                buttons = incrementalScope == ForgeTypedPartialMathCohortPass.buttonProfile,
                experience = incrementalScope == ForgeTypedPartialMathCohortPass.experienceProfile,
                registry = incrementalScope == ForgeTypedPartialMathCohortPass.registryProfile,
                screenFont = incrementalScope == ForgeTypedPartialMathCohortPass.screenFontProfile,
                armorIndex = incrementalScope == ForgeTypedPartialMathCohortPass.armorIndexProfile,
                stockBlocks = expandedBlocks, coordinateCarrier = coordinateCarrier, doorReads = doorReads, biomeNames = biomeNames,
                providerSlot = providerSlot, decoration = if (decoration) requireNotNull(runtimePin) else null,
                blockRead = blockRead, blockKeys = blockKeys, stateViews = stateViews, biomeMembership = biomeMembership,
                blockLabels = labels, freshBlocks = registrations)) +
                // This is a closed data ABI. After a refusal no unrelated gameplay spelling
                // pass may still change a file. All gameplay profiles keep their existing passes.
                if (stateViews) emptyList() else sourceOnly.filterNot {
                    it is ForgeMathHelperSignaturePass || providerSlot && it is ForgeWorldProviderDimensionPass ||
                        incrementalScope in setOf(ForgeTypedPartialMathCohortPass.worldProfile, ForgeTypedPartialMathCohortPass.buttonProfile, ForgeTypedPartialMathCohortPass.experienceProfile, ForgeTypedPartialMathCohortPass.registryProfile, ForgeTypedPartialMathCohortPass.screenFontProfile, ForgeTypedPartialMathCohortPass.armorIndexProfile) &&
                        it is ForgeEntityWorldFieldPass ||
                        incrementalScope in setOf(ForgeTypedPartialMathCohortPass.experienceProfile, ForgeTypedPartialMathCohortPass.registryProfile, ForgeTypedPartialMathCohortPass.screenFontProfile, ForgeTypedPartialMathCohortPass.armorIndexProfile) &&
                        it is ForgeServerHandlerPlayerFieldPass ||
                        incrementalScope in setOf(ForgeTypedPartialMathCohortPass.registryProfile, ForgeTypedPartialMathCohortPass.screenFontProfile, ForgeTypedPartialMathCohortPass.armorIndexProfile) &&
                        (it is ForgeItemsStaticFieldPass || it is ForgeBlocksStaticFieldPass)
                }
            return if (biomeMembership) ForgeTypedBiomeMembership.guarded(chain,
                requireNotNull(options.validatedRouteRuleInputProfile)) else chain
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedFreshEntityItemPayloadPass.profile) {
            require(runtimePin == null) { "Fresh EntityItem payload cannot use a shared runtime candidate" }
            return listOf(ForgeTypedFreshEntityItemPayloadPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedLegacyStackItemTagRuntime.profile) {
            require(runtimePin?.entry?.coordinate == Forge189LegacyRuntimePin.stackItemTagCoordinate) {
                "The legacy stack item/tag comparison profile requires the exact 1.15.0 runtime catalog"
            }
            return listOf(ForgeBlockPosNativeDifficultyPass(runtimePin, requireNotNull(options.routeRuleInputs),
                ForgeTypedLegacyNbtRuntime.Capability.STACK_ITEM_TAG_COMPARISON))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedLegacyStackTagEqualityRuntime.onV115Profile) {
            require(runtimePin?.entry?.coordinate == Forge189LegacyRuntimePin.stackItemTagCoordinate) {
                "The legacy tag-only co-install profile requires the exact 1.15.0 runtime catalog"
            }
            Forge189LegacyRuntimePin.verifyStackTagsOnV115(requireNotNull(runtimePin))
            return listOf(ForgeBlockPosNativeDifficultyPass(runtimePin, requireNotNull(options.routeRuleInputs),
                ForgeTypedLegacyNbtRuntime.Capability.STACK_TAG_EQUALITY_ON_V115))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedLegacyEnchantmentRuntime.onV115Profile) {
            require(runtimePin?.entry?.coordinate == Forge189LegacyRuntimePin.stackItemTagCoordinate) {
                "The legacy enchantment level co-install profile requires the exact 1.15.0 runtime catalog"
            }
            Forge189LegacyRuntimePin.verifyEnchantmentOnV115(requireNotNull(runtimePin))
            return listOf(ForgeBlockPosNativeDifficultyPass(runtimePin, requireNotNull(options.routeRuleInputs),
                ForgeTypedLegacyNbtRuntime.Capability.ENCHANTMENT_LEVEL_ON_V115))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedLegacyNbtRuntime.onV115Profile) {
            require(runtimePin?.entry?.coordinate == Forge189LegacyRuntimePin.stackItemTagCoordinate) {
                "The legacy NBT predicate co-install profile requires the exact 1.15.0 runtime catalog"
            }
            Forge189LegacyRuntimePin.verifyNbtOnV115(requireNotNull(runtimePin))
            return listOf(ForgeBlockPosNativeDifficultyPass(runtimePin, requireNotNull(options.routeRuleInputs),
                ForgeTypedLegacyNbtRuntime.Capability.NBT_ON_V115))
        }
        require(runtimePin?.entry?.coordinate != Forge189LegacyRuntimePin.stackItemTagCoordinate) {
            "Select an explicit joint item/tag, tag-only, enchantment-level or NBT co-install profile before using the 1.15.0 runtime"
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedLegacyStackTagEqualityRuntime.profile) {
            require(runtimePin?.entry?.coordinate == Forge189LegacyRuntimePin.stackTagEqualityCoordinate) {
                "The legacy stack tag equality profile requires the exact 1.14.0 shared runtime catalog"
            }
            return listOf(ForgeBlockPosNativeDifficultyPass(runtimePin, requireNotNull(options.routeRuleInputs),
                ForgeTypedLegacyNbtRuntime.Capability.STACK_TAG_EQUALITY))
        }
        require(runtimePin?.entry?.coordinate != Forge189LegacyRuntimePin.stackTagEqualityCoordinate) {
            "Select the explicit stack tag equality profile before using the 1.14.0 runtime"
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedLegacyEnchantmentRuntime.profile) {
            require(runtimePin?.entry?.coordinate == Forge189LegacyRuntimePin.enchantmentLevelCoordinate) {
                "The legacy enchantment level profile requires the exact 1.13.0 shared runtime catalog"
            }
            return listOf(ForgeBlockPosNativeDifficultyPass(runtimePin, requireNotNull(options.routeRuleInputs),
                ForgeTypedLegacyNbtRuntime.Capability.ENCHANTMENT_LEVEL))
        }
        require(runtimePin?.entry?.coordinate != Forge189LegacyRuntimePin.enchantmentLevelCoordinate) {
            "Select the explicit enchantment level profile before using the 1.13.0 runtime"
        }
        val v112Capability = ForgeTypedLegacyNbtRuntime.Capability.entries.singleOrNull {
            (it == ForgeTypedLegacyNbtRuntime.Capability.LIVING_DROPS || it.requiresV112Cohabitation) &&
                it.selector == options.validatedRouteRuleInputProfile
        }
        if (v112Capability != null) {
            require(runtimePin?.entry?.coordinate == Forge189LegacyRuntimePin.livingDropsCoordinate) {
                "The explicit drops, clone or attack co-install profile requires the exact 1.12.0 shared runtime catalog"
            }
            return listOf(ForgeBlockPosNativeDifficultyPass(runtimePin, requireNotNull(options.routeRuleInputs),v112Capability))
        }
        require(runtimePin?.entry?.coordinate != Forge189LegacyRuntimePin.livingDropsCoordinate) {
            "Select an explicit drops, clone or attack co-install profile before using the 1.12.0 runtime"
        }
        val v111Capability = when (options.validatedRouteRuleInputProfile) {
            ForgeTypedLegacyLivingAttackRuntime.profile -> ForgeTypedLegacyNbtRuntime.Capability.LIVING_ATTACK
            ForgeTypedLegacyPlayerCloneRuntime.coinstallProfile -> ForgeTypedLegacyNbtRuntime.Capability.PLAYER_CLONE_ON_V111
            else -> null
        }
        if (v111Capability != null) {
            require(runtimePin?.entry?.coordinate == Forge189LegacyRuntimePin.livingAttackCoordinate) {
                "The explicit living attack or player clone co-install profile requires the exact 1.11.0 shared runtime catalog"
            }
            return listOf(ForgeBlockPosNativeDifficultyPass(runtimePin, requireNotNull(options.routeRuleInputs),v111Capability))
        }
        require(runtimePin?.entry?.coordinate != Forge189LegacyRuntimePin.livingAttackCoordinate) {
            "Select an explicit living attack or player clone co-install profile before using the 1.11.0 runtime"
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedLegacyPlayerCloneRuntime.profile) {
            require(runtimePin?.entry?.coordinate == Forge189LegacyRuntimePin.playerCloneCoordinate) {
                "The typed legacy player clone profile requires the exact 1.10.0 shared runtime catalog"
            }
            return listOf(ForgeBlockPosNativeDifficultyPass(runtimePin, requireNotNull(options.routeRuleInputs),
                ForgeTypedLegacyNbtRuntime.Capability.PLAYER_CLONE))
        }
        require(runtimePin?.entry?.coordinate != Forge189LegacyRuntimePin.playerCloneCoordinate) {
            "Select the explicit typed legacy player clone profile before using the 1.10.0 runtime"
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedLegacyPlayerEventRuntime.profile) {
            require(runtimePin?.entry?.coordinate == Forge189LegacyRuntimePin.playerEventCoordinate) {
                "The typed legacy player event profile requires the exact 1.9.0 shared runtime catalog"
            }
            return listOf(ForgeBlockPosNativeDifficultyPass(runtimePin, requireNotNull(options.routeRuleInputs),
                ForgeTypedLegacyNbtRuntime.Capability.PLAYER_EVENT))
        }
        require(runtimePin?.entry?.coordinate != Forge189LegacyRuntimePin.playerEventCoordinate) {
            "Select the explicit typed legacy player event profile before using the 1.9.0 runtime"
        }
        val v18Cohab = ForgeTypedLegacyNbtRuntime.Capability.entries.singleOrNull {
            it.requiresV18Cohabitation && it.selector == options.validatedRouteRuleInputProfile
        }
        if (v18Cohab != null) {
            require(runtimePin?.entry?.coordinate == Forge189LegacyRuntimePin.entityEventCoordinate) {
                "The explicit v1.8 co-install source profile requires the audited 1.8.0 shared runtime catalog"
            }
            return listOf(ForgeBlockPosNativeDifficultyPass(runtimePin, requireNotNull(options.routeRuleInputs), v18Cohab))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedLegacyEntityEventRuntime.profile) {
            require(runtimePin?.entry?.coordinate == Forge189LegacyRuntimePin.entityEventCoordinate) {
                "The typed legacy entity event profile requires the exact 1.8.0 shared runtime catalog"
            }
            return listOf(ForgeBlockPosNativeDifficultyPass(runtimePin, requireNotNull(options.routeRuleInputs),
                ForgeTypedLegacyNbtRuntime.Capability.ENTITY_EVENT))
        }
        require(runtimePin?.entry?.coordinate != Forge189LegacyRuntimePin.entityEventCoordinate) {
            "Select the explicit typed legacy entity event profile before using the 1.8.0 runtime"
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedLegacyWorldEventRuntime.profile) {
            require(runtimePin?.entry?.coordinate == Forge189LegacyRuntimePin.worldEventCoordinate) {
                "The typed legacy world event profile requires the exact 1.7.0 shared runtime catalog"
            }
            return listOf(ForgeBlockPosNativeDifficultyPass(runtimePin, requireNotNull(options.routeRuleInputs),
                ForgeTypedLegacyNbtRuntime.Capability.WORLD_EVENT))
        }
        require(runtimePin?.entry?.coordinate != Forge189LegacyRuntimePin.worldEventCoordinate) {
            "Select the explicit typed legacy world event profile before using the 1.7.0 runtime"
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedLegacyHurtRuntime.profile) {
            require(runtimePin?.entry?.coordinate == Forge189LegacyRuntimePin.hurtCoordinate) {
                "The typed legacy hurt profile requires exactly the audited 1.6.0 shared runtime catalog"
            }
            return listOf(ForgeBlockPosNativeDifficultyPass(runtimePin, requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedLegacyNbtRuntime.mixedProfile) {
            require(runtimePin?.entry?.coordinate == Forge189LegacyRuntimePin.hurtCoordinate) {
                "The explicit NBT co-install profile requires the audited 1.6.0 shared runtime catalog"
            }
            return listOf(ForgeBlockPosNativeDifficultyPass(runtimePin, requireNotNull(options.routeRuleInputs),
                ForgeTypedLegacyNbtRuntime.Capability.NBT_ON_HURT))
        }
        require(runtimePin?.entry?.coordinate != Forge189LegacyRuntimePin.hurtCoordinate) {
            "Select the explicit typed legacy hurt or NBT co-install source profile before using the 1.6.0 runtime"
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedLegacyNbtRuntime.profile) {
            require(runtimePin?.entry?.coordinate == Forge189LegacyRuntimePin.nbtCoordinate) {
                "The typed legacy NBT profile requires exactly the audited 1.5.0 shared runtime catalog"
            }
            return listOf(ForgeBlockPosNativeDifficultyPass(runtimePin, requireNotNull(options.routeRuleInputs)))
        }
        require(runtimePin?.entry?.coordinate != Forge189LegacyRuntimePin.nbtCoordinate) {
            "Select the explicit typed legacy NBT source profile before using the 1.5.0 runtime"
        }
        if (options.validatedRouteRuleInputProfile == ForgeLegacyIeepInstancePass.directProfile) {
            require(runtimePin == null) { "Select the direct entity ABI without another runtime profile" }
            return listOf(ForgeLegacyIeepInstancePass(requireNotNull(options.routeRuleInputs),
                ForgeLegacyIeepInstancePlanner.Abi.DIRECT))
        }
        if (options.validatedRouteRuleInputProfile == ForgeLegacyIeepInstancePass.profile) {
            require(runtimePin == null) { "The IEEP instance profile is not qualified together with another shared runtime profile" }
            return listOf(ForgeLegacyIeepInstancePass(requireNotNull(options.routeRuleInputs))) + sourceOnly
        }
        if (options.validatedRouteRuleInputProfile == ForgeFixedIntWatcherPass.profile) {
            require(runtimePin == null) { "The fixed Watcher profile is not qualified with another shared runtime profile" }
            return listOf(ForgeFixedIntWatcherPass(requireNotNull(options.routeRuleInputs))) + sourceOnly
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedCanonicalModelKeyPass.profile) {
            require(runtimePin == null) { "The typed canonical model key profile requires no shared runtime" }
            return listOf(ForgeTypedCanonicalModelKeyPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedFreshVectorLengthPass.profile) {
            require(runtimePin == null) { "The typed fresh vector length profile requires no shared runtime" }
            return listOf(ForgeTypedFreshVectorLengthPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedFreshEntityHitPass.profile) {
            require(runtimePin == null) { "The typed fresh entity hit profile requires no shared runtime" }
            return listOf(ForgeTypedFreshEntityHitPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedPackedBlockPositionPass.profile) {
            require(runtimePin == null) { "The typed packed position profile requires no shared runtime" }
            return listOf(ForgeTypedPackedBlockPositionPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedLocalChatClickPass.profile) {
            require(runtimePin == null) { "The typed local click profile requires no shared runtime" }
            return listOf(ForgeTypedLocalChatClickPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedArrowPickupStatePass.profile) {
            require(runtimePin == null) { "The typed arrow pickup state profile requires no shared runtime" }
            return listOf(ForgeTypedArrowPickupStatePass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedChunkCoordinateKeyPass.profile) {
            require(runtimePin == null) { "The typed chunk-coordinate key profile requires no shared runtime" }
            return listOf(ForgeTypedChunkCoordinateKeyPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedStructureBoxContainsPass.profile) {
            require(runtimePin == null) { "The typed structure box containment profile requires no shared runtime" }
            return listOf(ForgeTypedStructureBoxContainsPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedOwnedStructureCenterPass.profile) {
            require(runtimePin == null) { "The owned structure-centre profile requires no shared runtime" }
            return listOf(ForgeTypedOwnedStructureCenterPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedLocalChatColourPass.profile) {
            require(runtimePin == null) { "The local chat colour profile requires no shared runtime" }
            return listOf(ForgeTypedLocalChatColourPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedDyePaletteReadPass.profile) {
            require(runtimePin == null) { "The typed dye palette rule requires no shared runtime" }
            return listOf(ForgeTypedDyePaletteReadPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedTileWorldFieldPass.profile) {
            require(runtimePin == null) { "The tile world field profile requires no shared runtime" }
            return listOf(ForgeTypedTileWorldFieldPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedSinglePassBlockBoxPass.profile) {
            require(runtimePin == null) { "The single-pass immutable block box rule requires no shared runtime" }
            return listOf(ForgeTypedSinglePassBlockBoxPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedOwnedMutableBlockPosPass.profile) {
            require(runtimePin == null) { "The owned mutable position profile cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedOwnedMutableBlockPosPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedTerrainMaterialFieldsPass.profile) {
            require(runtimePin == null) { "The typed terrain material fields cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedTerrainMaterialFieldsPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedStockBlocksCohortPass.profile) {
            require(runtimePin == null) { "The stock block field cohort cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedStockBlocksCohortPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedItemsBlocksWorldFieldUnionPass.profile) {
            require(runtimePin == null) { "The Items, Blocks and Entity world union cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedItemsBlocksWorldFieldUnionPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedItemsBlocksFieldUnionPass.profile) {
            require(runtimePin == null) { "The explicit Items/Blocks field union cannot use another runtime candidate" }
            return listOf(ForgeTypedItemsBlocksFieldUnionPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedBlocksFieldPass.profile) {
            require(runtimePin == null) { "The explicit typed Blocks profile is not qualified with another runtime profile" }
            return listOf(ForgeTypedBlocksFieldPass(requireNotNull(options.routeRuleInputs))) + sourceOnly
        }
        if (options.validatedRouteRuleInputProfile == ForgeFreshIntBlockPosPass.entitySnapshotProfile) {
            require(runtimePin == null) { "Entity coordinate snapshots cannot use a shared runtime candidate" }
            return listOf(ForgeFreshIntBlockPosPass(requireNotNull(options.routeRuleInputs), entitySnapshot = true))
        }
        if (options.validatedRouteRuleInputProfile == ForgeFreshIntBlockPosPass.floatingProfile) {
            require(runtimePin == null) { "Double coordinates cannot use a shared runtime candidate" }
            return listOf(ForgeFreshIntBlockPosPass(requireNotNull(options.routeRuleInputs), floating = true))
        }
        if (options.validatedRouteRuleInputProfile == ForgeFreshIntBlockPosPass.directionalProfile) {
            require(runtimePin == null) { "Directional coordinates cannot use a shared runtime candidate" }
            return listOf(ForgeFreshIntBlockPosPass(requireNotNull(options.routeRuleInputs), directional = true))
        }
        if (options.validatedRouteRuleInputProfile == ForgeFreshIntBlockPosPass.profile) {
            require(runtimePin == null) { "The explicit fresh integer coordinate profile is not qualified with another runtime profile" }
            return listOf(ForgeFreshIntBlockPosPass(requireNotNull(options.routeRuleInputs))) + sourceOnly
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedTextureAtlasFieldPass.profile) {
            require(runtimePin == null) { "The explicit client atlas field cannot use a shared runtime candidate" }
            return listOf(ForgeTypedTextureAtlasFieldPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedItemsFieldPass.profile) {
            require(runtimePin == null) { "The explicit typed Items profile is not qualified with another runtime profile" }
            // Do not run the historical lexical Items rule inside this compiler-bound profile.
            return listOf(ForgeTypedItemsFieldPass(requireNotNull(options.routeRuleInputs))) +
                sourceOnly.filterNot { it is ForgeItemsStaticFieldPass }
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedArmorInventoryIndexPass.profile) {
            require(runtimePin == null) { "The armor index profile does not require a shared runtime" }
            return listOf(ForgeTypedArmorInventoryIndexPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedSlotPositionPass.profile) {
            require(runtimePin == null) { "The explicit typed Slot position profile is not qualified with another runtime profile" }
            return listOf(ForgeTypedSlotPositionPass(requireNotNull(options.routeRuleInputs))) + sourceOnly
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedItemsEntityWorldUnionPass.profile) {
            require(runtimePin == null) { "The explicit Items and entity world profile cannot use a shared runtime candidate" }
            return listOf(ForgeTypedItemsEntityWorldUnionPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedEntityWorldFieldPass.profile) {
            require(runtimePin == null) { "The explicit typed Entity world-field profile is not qualified with another runtime profile" }
            // Keep the existing lexical rule on the default route only.
            return listOf(ForgeTypedEntityWorldFieldPass(requireNotNull(options.routeRuleInputs))) +
                sourceOnly.filterNot { it is ForgeEntityWorldFieldPass }
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedGuiButtonPositionPass.profile) {
            require(runtimePin == null) { "The explicit typed GuiButton position profile is not qualified with another runtime profile" }
            return listOf(ForgeTypedGuiButtonPositionPass(requireNotNull(options.routeRuleInputs))) + sourceOnly
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedMinecraftClientFieldPass.profile) {
            require(runtimePin == null) { "The explicit Minecraft client field profile is not qualified with another runtime profile" }
            return listOf(ForgeTypedMinecraftClientFieldPass(requireNotNull(options.routeRuleInputs))) + sourceOnly
        }
        if (options.validatedRouteRuleInputProfile == ForgeTileRegistrationSpellingPass.profile) {
            require(runtimePin == null) { "The tile registration spelling inspection cannot use a shared runtime" }
            return listOf(ForgeTileRegistrationSpellingPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedAtSlotPreview.profile) {
            require(runtimePin == null) { "The access-transformer slot preview cannot use a shared runtime" }
            return listOf(ForgeTypedAtSlotPreview(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedSingleUnitClientFontFieldUnionPass.profile) {
            require(runtimePin == null) { "The single-unit client and font field union cannot use a shared runtime" }
            return listOf(ForgeTypedSingleUnitClientFontFieldUnionPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedSingleUnitClientFieldUnionPass.profile) {
            require(runtimePin == null) { "The single-unit client field union cannot use a shared runtime" }
            return listOf(ForgeTypedSingleUnitClientFieldUnionPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedClientFieldUnionPass.profile) {
            require(runtimePin == null) { "The typed client field union cannot be mixed with a runtime profile" }
            return listOf(ForgeTypedClientFieldUnionPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedGuiScreenFontPass.profile) {
            require(runtimePin == null) { "The typed GuiScreen font profile cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedGuiScreenFontPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedServerConnectionPass.profile) {
            require(runtimePin == null) { "The typed server connection profile cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedServerConnectionPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedExperienceSyncPass.profile) {
            require(runtimePin == null) { "The typed stock construction profile cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedExperienceSyncPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedRetainedGuiDrawPass.profile) {
            require(runtimePin == null) { "The retained native GUI callback profile cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedRetainedGuiDrawPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedMouseHitSidePass.profile) {
            require(runtimePin == null) { "Mouse-hit BLOCK side cannot use a shared runtime candidate" }
            return listOf(ForgeTypedMouseHitSidePass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedMouseHitEntityPass.profile) {
            require(runtimePin == null) { "The typed mouse-hit entity profile is not combined with a shared runtime" }
            return listOf(ForgeTypedMouseHitEntityPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedFormattingStringsPass.profile) {
            require(runtimePin == null) { "Formatting strings cannot use a shared runtime candidate" }
            return listOf(ForgeTypedFormattingStringsPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedEntityDistancePass.profile) {
            require(runtimePin == null) { "Entity distance dispatch cannot use a shared runtime candidate" }
            return listOf(ForgeTypedEntityDistancePass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedCombinedLightPositionPass.profile) {
            require(runtimePin == null) { "The typed combined-light coordinate profile is not combined with a shared runtime" }
            return listOf(ForgeTypedCombinedLightPositionPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedSystemTranslationPacketPass.profile) {
            require(runtimePin == null) { "The typed system translation packet profile is not combined with a shared runtime" }
            return listOf(ForgeTypedSystemTranslationPacketPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedVelocityPacketPass.profile) {
            require(runtimePin == null) { "The typed entity-velocity packet profile is not combined with a shared runtime" }
            return listOf(ForgeTypedVelocityPacketPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedBlockUpdatePacketPass.profile) {
            require(runtimePin == null) { "The typed block update packet profile is not combined with a shared runtime" }
            return listOf(ForgeTypedBlockUpdatePacketPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedToolMaterialDamagePass.profile) {
            require(runtimePin == null) { "The typed tool material damage profile is not combined with a shared runtime" }
            return listOf(ForgeTypedToolMaterialDamagePass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedFreshNormalizedVectorPass.profile) {
            require(runtimePin == null) { "The typed normalized vector scalar profile is not combined with a shared runtime" }
            return listOf(ForgeTypedFreshNormalizedVectorPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedSharedAttackAttributeNamePass.profile) {
            require(runtimePin == null) { "The typed stock attack attribute name profile is not combined with a shared runtime" }
            return listOf(ForgeTypedSharedAttackAttributeNamePass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedCommonTranslationLookupPass.renderedColorUnionProfile) {
            require(runtimePin == null) { "The rendered color union cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedCommonTranslationLookupPass(requireNotNull(options.routeRuleInputs), colorUnion = true, explicitRendering = true))
        }

        if (options.validatedRouteRuleInputProfile == ForgeTypedCommonTranslationLookupPass.colorUnionProfile) {
            require(runtimePin == null) { "The translated color union cannot use a shared runtime candidate" }
            return listOf(ForgeTypedCommonTranslationLookupPass(requireNotNull(options.routeRuleInputs), colorUnion = true))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedCommonTranslationLookupPass.formattedProfile) {
            require(runtimePin == null) { "Common formatting cannot use another runtime candidate" }
            return listOf(ForgeTypedCommonTranslationLookupPass(requireNotNull(options.routeRuleInputs), formatted = true))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedCommonTranslationLookupPass.profile) {
            require(runtimePin == null) { "The typed common translation lookup does not select a shared runtime" }
            return listOf(ForgeTypedCommonTranslationLookupPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedItemAnimationPass.profile) {
            require(runtimePin == null) { "The typed item animation slot does not select a shared runtime" }
            return listOf(ForgeTypedItemAnimationPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedCommandCallbackBridgePass.profile) {
            require(runtimePin == null) { "Native command callback bridge does not select a shared runtime" }
            return listOf(ForgeTypedCommandCallbackBridgePass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedBlockMaskBridgePass.profile) {
            require(runtimePin == null) { "The exact block-mask bridge cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedBlockMaskBridgePass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedBlockConstructorMaterialPass.profile) {
            require(runtimePin == null) { "The exact constructor-material profile cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedBlockConstructorMaterialPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedBlockStateContainerPass.profile) {
            require(runtimePin == null) { "The exact state container profile cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedBlockStateContainerPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedBlockLayerPass.profile) {
            require(runtimePin == null) { "The exact block-layer profile cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedBlockLayerPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedMouseHitKindPass.profile) {
            require(runtimePin == null) { "The exact mouse-hit comparison profile cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedMouseHitKindPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedTessellatorCpuPass.profile) {
            require(runtimePin == null) { "The exact CPU tessellator profile cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedTessellatorCpuPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedMinecraftFontPass.profile) {
            require(runtimePin == null) { "The typed Minecraft font profile cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedMinecraftFontPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedFreshAabbGrowPass.profile) {
            require(runtimePin == null) { "The typed fresh-box rule cannot be combined with a shared runtime profile" }
            return listOf(ForgeTypedFreshAabbGrowPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedNbtPredicatePass.profile) {
            require(runtimePin == null) { "The exact NBT predicate profile cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedNbtPredicatePass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedStockAngularRandomPass.profile) {
            require(runtimePin == null) { "The typed native angular/random profile does not select a shared runtime" }
            return listOf(ForgeTypedStockAngularRandomPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedStockRoundingPass.profile) {
            require(runtimePin == null) { "The exact rounding profile cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedStockRoundingPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedStockClampFloatRoundingPass.profile) {
            require(runtimePin == null) { "The explicit integer clamp and float rounding profile cannot use a shared runtime candidate" }
            return listOf(ForgeTypedStockClampFloatRoundingPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedStockIntClampAndCeilPass.profile) {
            require(runtimePin == null) { "Integer clamp and float ceil cannot use a shared runtime candidate" }
            return listOf(ForgeTypedStockIntClampAndCeilPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedStockIntClampPass.profile) {
            require(runtimePin == null) { "Integer clamp cannot use a shared runtime candidate" }
            return listOf(ForgeTypedStockIntClampPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedStockClampPass.profile) {
            require(runtimePin == null) { "The exact native clamp profile cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedStockClampPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedFreshAttributeNamePass.watchedProfile) {
            require(runtimePin == null) { "The watched attribute name rule cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedFreshAttributeNamePass(requireNotNull(options.routeRuleInputs), allowWatched = true))
        }

        if (options.validatedRouteRuleInputProfile == ForgeTypedFreshAttributeNamePass.profile) {
            require(runtimePin == null) { "The native attribute name rule cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedFreshAttributeNamePass(requireNotNull(options.routeRuleInputs)))
        }

        if (options.validatedRouteRuleInputProfile == ForgeTypedDispenserFacingPass.profile) {
            require(runtimePin == null) { "The native dispenser metadata rule cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedDispenserFacingPass(requireNotNull(options.routeRuleInputs)))
        }

        if (options.validatedRouteRuleInputProfile == ForgeTypedStockVerifiedScalarCohortPass.profile) {
            require(runtimePin == null) { "The verified scalar math cohort cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedStockVerifiedScalarCohortPass(requireNotNull(options.routeRuleInputs)))
        }

        if (options.validatedRouteRuleInputProfile == ForgeTypedScreenTextClientCohortPass.profile) {
            require(runtimePin == null) { "The native screen source cohort cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedScreenTextClientCohortPass(requireNotNull(options.routeRuleInputs)))
        }

        if (options.validatedRouteRuleInputProfile == ForgeTypedCenteredNativeTitlePass.profile) {
            require(runtimePin == null) { "The centered native title rule cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedCenteredNativeTitlePass(requireNotNull(options.routeRuleInputs)))
        }

        if (options.validatedRouteRuleInputProfile == ForgeTypedInventoryDisplayNamePass.profile) {
            require(runtimePin == null) { "The inventory display-name rule cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedInventoryDisplayNamePass(requireNotNull(options.routeRuleInputs)))
        }

        if (options.validatedRouteRuleInputProfile == ForgeTypedStockWorldCoordinateMotionPass.profile) {
            require(runtimePin == null) { "The native world-coordinate math rule cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedStockWorldCoordinateMotionPass(requireNotNull(options.routeRuleInputs)))
        }

        if (options.validatedRouteRuleInputProfile == ForgeTypedStockRangedMotionPass.profile) {
            require(runtimePin == null) { "The native motion math rule cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedStockRangedMotionPass(requireNotNull(options.routeRuleInputs)))
        }

        if (options.validatedRouteRuleInputProfile == ForgeTypedStockAbsPass.profile) {
            require(runtimePin == null) { "The typed stock absolute value profile is not combined with a shared runtime" }
            return listOf(ForgeTypedStockAbsPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedStockTrigPass.profile) {
            require(runtimePin == null) { "The exact native trigonometry profile cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedStockTrigPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedStockSqrtPass.profile) {
            require(runtimePin == null) { "The exact native sqrt profile cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedStockSqrtPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedClientConnectionPass.profile) {
            require(runtimePin == null) { "The typed client connection profile cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedClientConnectionPass(requireNotNull(options.routeRuleInputs)))
        }
        if (options.validatedRouteRuleInputProfile == ForgeTypedEntityVelocityPass.profile) {
            require(runtimePin == null) { "The typed entity velocity packet profile cannot be mixed with a shared runtime" }
            return listOf(ForgeTypedEntityVelocityPass(requireNotNull(options.routeRuleInputs)))
        }
        if (runtimePin == null) return sourceOnly
        val ordered = if (Forge189LegacyRuntimePin.profileFor(runtimePin.entry.coordinate)?.ray == true) {
            // In the opted ray profile, prove the closed vector graph before the scalar-only
            // rule diagnoses other old Vec3 uses. Default and prior profiles keep their order.
            val operands = sourceOnly.filterIsInstance<ForgeNativeRayOperandVectorsPass>().single()
            sourceOnly.toMutableList().apply {
                remove(operands)
                add(indexOfFirst { it is ForgeVec3ScalarLocalPass }, operands)
            }
        } else sourceOnly
        return ordered + ForgeBlockPosNativeDifficultyPass(runtimePin)
    }
}
