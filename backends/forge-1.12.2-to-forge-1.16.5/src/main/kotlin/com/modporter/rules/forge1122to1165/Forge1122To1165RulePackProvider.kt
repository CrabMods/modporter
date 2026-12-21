package com.modporter.rules.forge1122to1165

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.OptInPortStage
import com.modporter.rules.OptInPortStageProvider

class Forge1122To1165RulePackProvider : OptInPortStageProvider {
    override val id = "forge1122-forge1165"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.route.id == "forge-1.12.2-to-forge-1.16.5" && context.allowExperimental)
        val sdkPair = options.sdkPair
        if (sdkPair != null) {
            val sdkContext = Forge1122SdkContext(sdkPair, options.portCandidates)
            return listOf(
                Forge1122To1165GradleBuildPass(sdkContext),
                Forge1122To1165ModsTomlAndBootstrapPass(sdkContext),
                Forge1122To1165TypedApiPass(sdkContext),
                Forge1122To1165ResourcesAndDatapackPass(sdkContext),
            )
        }
        Forge1122StockGeometryPass.requireOneWriterProfile(System.getenv().keys)
        Forge1122StableProducerPass.requireOneWriterProfile(System.getenv().keys)
        return buildList {
            val stableProducers = if (context.target.javaRelease == 8 && context.target.loaderVersion == "36.2.42")
                System.getenv(Forge1122StableProducerPass.ENV)?.let { Forge1122StableProducerPass(it) }
            else null
            val stockSnow = if (context.target.javaRelease == 8 && context.target.loaderVersion == "36.2.42")
                System.getenv(Forge1122ClosedSnowStateStage.TARGET_ENV) else null
            val nativeCoordinates=if (context.target.javaRelease == 8 && context.target.loaderVersion == "36.2.42")
                System.getenv(Forge1122CoordinateNbtStage.TARGET_ENV) else null
            val borrowedCoordinates=if (context.target.javaRelease == 8 && context.target.loaderVersion == "36.2.42")
                System.getenv(Forge1122CoordinateNbtStage.BORROWED_TARGET_ENV) else null
            val primitiveArrayTarget=if (context.target.javaRelease == 8 && context.target.loaderVersion == "36.2.42")
                System.getenv(Forge1122NativePrimitiveArrayNbtPass.TARGET_ENV) else null
            val compoundMergeTarget=if (context.target.javaRelease == 8 && context.target.loaderVersion == "36.2.42")
                System.getenv(Forge1122NativeClosedCompoundMergePass.TARGET_ENV) else null
            val keyViewTarget=if(context.target.javaRelease==8 && context.target.loaderVersion=="36.2.42")
                System.getenv(Forge1122NativeNbtKeyViewPass.TARGET_ENV) else null
            addAll(listOf(Forge1122LegacyConfigOwnershipPass(), Forge1122StatePropertiesPass(snowTarget = stockSnow),
                Forge1122NbtCompoundPass(stableProducers = stableProducers, coordinateTarget = nativeCoordinates, borrowedPositionTarget = borrowedCoordinates,
                    primitiveArrayOwned = primitiveArrayTarget != null, compoundMergeOwned = compoundMergeTarget != null, keyViewOwned = keyViewTarget != null), Forge1122ResourceLocationPass(),
                Forge1122EntityPositionPass(stableProducers = stableProducers),
                Forge1122TextureCompatibilityPass()))
            if (context.target.javaRelease == 8 && context.target.loaderVersion == "36.2.42") {
                add(Forge1122PacketTextWireGuard())
                add(Forge1122PacketItemWireGuard())
                if (System.getenv(Forge1122NativeClosedVectorDistancePass.TARGET_ENV) != null)
                    add(Forge1122NativeClosedVectorDistancePass())
                if (System.getenv(Forge1122NativeYawCoordinatePass.TARGET_ENV) != null)
                    add(Forge1122NativeYawCoordinatePass())
                if (System.getenv(Forge1122NativeBooleanStateHookPass.TARGET_ENV) != null)
                    add(Forge1122NativeBooleanStateHookPass())
                val injectedRegistry = System.getenv(Forge1122NativeEventInjectedRegistryPass.TARGET_ENV)
                if (injectedRegistry != null) add(Forge1122NativeEventInjectedRegistryPass(targetSetting=injectedRegistry))
                if (System.getenv(Forge1122NativeRegistrationBusPass.TARGET_ENV) != null)
                    add(Forge1122NativeRegistrationBusPass(jointOwns=injectedRegistry!=null))
                if (System.getenv(Forge1122NativeObjectHolderPass.TARGET_ENV) != null)
                    add(Forge1122NativeObjectHolderPass(jointOwns=injectedRegistry!=null))
                add(Forge1122NativeItemStackTagReadPass())
                add(Forge1122NativeMathHelperRandomPass())
                if (System.getenv(Forge1122NativeCommandWordsPass.TARGET_ENV) != null) add(Forge1122NativeCommandWordsPass())
                add(Forge1122ActionResultConstructorPass())
                if (System.getenv("MODPORTER_FORGE1122_GSON_ABI") != null) add(Forge1122NativeJsonUtilsPass())
                if (System.getenv(Forge1122PrivateStringEnumPass.TARGET_ENV) != null) add(Forge1122PrivateStringEnumPass())
                if (System.getenv(Forge1122SharedCartesianForeachPass.TARGET_ENV) != null) add(Forge1122SharedCartesianForeachPass())
                if (System.getenv(Forge1122NativeBoxForeachPass.TARGET_ENV) != null) add(Forge1122NativeBoxForeachPass())
                if (System.getenv(Forge1122NativeVectorNormPass.TARGET_ENV) != null) add(Forge1122NativeVectorNormPass())
                if (System.getenv(Forge1122NativeMutableBlockPosPass.TARGET_ENV) != null) add(Forge1122NativeMutableBlockPosPass())
                if (System.getenv(Forge1122NativeIntPositionListPass.TARGET_ENV) != null) add(Forge1122NativeIntPositionListPass())
                if (primitiveArrayTarget != null) add(Forge1122NativePrimitiveArrayNbtPass(targetSetting = primitiveArrayTarget))
                if (compoundMergeTarget != null) add(Forge1122NativeClosedCompoundMergePass(targetSetting=compoundMergeTarget))
                if (keyViewTarget != null) add(Forge1122NativeNbtKeyViewPass(targetSetting=keyViewTarget))
                if (System.getenv(Forge1122NativeDyeNumericProjectionPass.TARGET_ENV) != null) add(Forge1122NativeDyeNumericProjectionPass())
                if (System.getenv(Forge1122NativeLegacyAabbPointPass.TARGET_ENV) != null) add(Forge1122NativeLegacyAabbPointPass())
                if (System.getenv(Forge1122NativeLegacyUtf8WirePass.TARGET_ENV) != null) add(Forge1122NativeLegacyUtf8WirePass())
                val renderTickTarget=System.getenv(Forge1122NativeServerTickPhasePass.RENDER_TARGET_ENV)
                if(renderTickTarget!=null) add(Forge1122NativeServerTickPhasePass(
                    targetSetting=renderTickTarget,
                    eventBusSetting=System.getenv(Forge1122NativeServerTickPhasePass.RENDER_EVENTBUS_ENV),
                    variant=NativeServerTickPhaseJavacPair.Variant.RENDER))
                if (System.getenv(Forge1122NativeServerTickPhasePass.TARGET_ENV) != null) add(Forge1122NativeServerTickPhasePass())
                if (System.getenv(Forge1122NativeActionbarPass.TARGET_ENV) != null) add(Forge1122NativeActionbarPass())
                if (System.getenv(Forge1122NativePackedPositionPass.TARGET_ENV) != null) add(Forge1122NativePackedPositionPass())
                if (System.getenv(Forge1122NativeMaskedRgbPass.TARGET_ENV) != null) add(Forge1122NativeMaskedRgbPass())
                if (System.getenv(Forge1122NativeInverseLerpPass.TARGET_ENV) != null) add(Forge1122NativeInverseLerpPass())
                if (System.getenv(Forge1122NativeFastInverseSqrtPass.TARGET_ENV) != null) add(Forge1122NativeFastInverseSqrtPass())
                if (System.getenv(Forge1122NativeVec2ScalarPass.TARGET_ENV) != null) add(Forge1122NativeVec2ScalarPass())
                if (System.getenv(Forge1122NativeVectorBlockFloorPass.TARGET_ENV) != null) add(Forge1122NativeVectorBlockFloorPass())
                if (System.getenv(Forge1122NativeVectorRotateYawPass.TARGET_ENV) != null) add(Forge1122NativeVectorRotateYawPass())
                if (System.getenv(Forge1122NativeVectorRotatePitchPass.TARGET_ENV) != null) add(Forge1122NativeVectorRotatePitchPass())
                if (System.getenv(Forge1122NativeChildTagPass.TARGET_ENV) != null) add(Forge1122NativeChildTagPass())
                if (System.getenv(Forge1122NativeCoordinateSeedPass.TARGET_ENV) != null) add(Forge1122NativeCoordinateSeedPass())
                if (System.getenv(Forge1122NativeOwnedDotProductPass.TARGET_ENV) != null) add(Forge1122NativeOwnedDotProductPass())
                if (System.getenv(Forge1122NativeParseDoublePass.TARGET_ENV) != null) add(Forge1122NativeParseDoublePass())
                if (System.getenv(Forge1122NativeFacingVectorPass.TARGET_ENV) != null) add(Forge1122NativeFacingVectorPass())
                if (System.getenv(Forge1122NativeBiomePalettePass.TARGET_ENV) != null) add(Forge1122NativeBiomePalettePass())
                if (System.getenv(Forge1122NativeClientResourceStreamPass.TARGET_ENV) != null) add(Forge1122NativeClientResourceStreamPass())
                if (System.getenv(Forge1122NativeHorizontalIndexPass.TARGET_ENV) != null) add(Forge1122NativeHorizontalIndexPass())
                if (System.getenv(Forge1122NativeFreshYawPass.TARGET_ENV) != null) add(Forge1122NativeFreshYawPass())
                if (System.getenv(Forge1122NativeUuidTagPass.TARGET_ENV) != null) add(Forge1122NativeUuidTagPass())
                if (System.getenv(Forge1122NativePositionRandomPass.TARGET_ENV) != null) add(Forge1122NativePositionRandomPass())
                if (System.getenv(Forge1122NativePitchYawPass.TARGET_ENV) != null) add(Forge1122NativePitchYawPass())
                if (System.getenv(Forge1122NativeBlockPosOriginPass.TARGET_ENV) != null) add(Forge1122NativeBlockPosOriginPass())
                if (System.getenv(Forge1122NativeTextProfilePass.TARGET_ENV) != null) add(Forge1122NativeTextProfilePass())
                if (System.getenv(Forge1122NativeBoundedIntParsePass.TARGET_ENV) != null) add(Forge1122NativeBoundedIntParsePass())
                if (System.getenv(Forge1122NativeFreshNormalizePass.TARGET_ENV) != null) add(Forge1122NativeFreshNormalizePass())
                if (System.getenv(Forge1122NativeMutableBoxPass.TARGET_ENV) != null) add(Forge1122NativeMutableBoxPass())
                if (System.getenv(Forge1122NativeStringListWirePass.TARGET_ENV) != null) add(Forge1122NativeStringListWirePass())
                if (System.getenv(Forge1122NativeNbtStringListPass.TARGET_ENV) != null) add(Forge1122NativeNbtStringListPass())
                if (System.getenv(Forge1122NativeTuplePass.TARGET_ENV) != null) add(Forge1122NativeTuplePass())
                if (System.getenv(Forge1122NativeReportedCrashPass.TARGET_ENV) != null) add(Forge1122NativeReportedCrashPass())
                if (System.getenv(Forge1122NativeIndirectSourcePass.TARGET_ENV) != null) add(Forge1122NativeIndirectSourcePass())
                if (System.getenv(Forge1122NativeSlotMetadataPass.TARGET_ENV) != null) add(Forge1122NativeSlotMetadataPass())
                if (System.getenv(Forge1122NativePositionVectorCopyPass.TARGET_ENV) != null) add(Forge1122NativePositionVectorCopyPass())
                if (System.getenv(Forge1122NativeWrappedBlockDistancePass.TARGET_ENV) != null) add(Forge1122NativeWrappedBlockDistancePass())
                if (System.getenv(Forge1122NativeStaticBoxTopPass.TARGET_ENV) != null) add(Forge1122NativeStaticBoxTopPass())
                if (System.getenv(Forge1122NativeScalarIntListPass.TARGET_ENV) != null) add(Forge1122NativeScalarIntListPass())
                if (System.getenv(Forge1122NativeSavedPackedPositionPass.TARGET_ENV) != null) add(Forge1122NativeSavedPackedPositionPass())
                if (System.getenv(Forge1122NativeDecodedNbtIntegerKeysPass.TARGET_ENV) != null) add(Forge1122NativeDecodedNbtIntegerKeysPass())
                if (System.getenv(Forge1122NativeFacingNamePass.TARGET_ENV) != null) add(Forge1122NativeFacingNamePass())
                if (System.getenv(Forge1122NativeBoundedSimplex2dPass.TARGET_ENV) != null) add(Forge1122NativeBoundedSimplex2dPass())
                if (System.getenv(Forge1122NativeStructureBoundsPass.TARGET_ENV) != null) add(Forge1122NativeStructureBoundsPass())
                if (System.getenv(Forge1122NativeVectorAddPass.TARGET_ENV) != null) add(Forge1122NativeVectorAddPass())
                if (System.getenv(Forge1122NativeVectorScalePass.TARGET_ENV) != null) add(Forge1122NativeVectorScalePass())
                val subtractChain = System.getenv(Forge1122NativeVectorSubtractPass.CHAIN_ENV)
                val subtract = System.getenv(Forge1122NativeVectorSubtractPass.TARGET_ENV)
                val triangleCross = System.getenv(Forge1122NativeVectorSubtractPass.TRIANGLE_ENV)
                if (subtractChain != null || subtract != null || triangleCross != null) add(Forge1122NativeVectorSubtractPass(
                    targetSetting=subtract,chainSetting=subtractChain,triangleSetting=triangleCross))
                if (System.getenv(Forge1122NativeDirectionCrossPass.TARGET_ENV) != null) add(Forge1122NativeDirectionCrossPass())
                if (System.getenv(Forge1122NativeFixedBlockOffsetPass.TARGET_ENV) != null) add(Forge1122NativeFixedBlockOffsetPass())
                if (System.getenv(Forge1122NativeHandSidePass.TARGET_ENV) != null) add(Forge1122NativeHandSidePass())
                if (System.getenv(Forge1122NativeHandIndexPass.TARGET_ENV) != null) add(Forge1122NativeHandIndexPass())
                if (System.getenv(Forge1122NativeAxisNamePass.TARGET_ENV) != null) add(Forge1122NativeAxisNamePass())
                if (System.getenv(Forge1122NativeEntityBlockPosPass.TARGET_ENV) != null) add(Forge1122NativeEntityBlockPosPass())
                if (System.getenv(Forge1122NativeBoxRayHitPass.TARGET_ENV) != null) add(Forge1122NativeBoxRayHitPass())
                if (System.getenv(Forge1122NativeTwoBoxClipPass.TARGET_ENV) != null) add(Forge1122NativeTwoBoxClipPass())
                if (System.getenv(Forge1122NativeDirectionRotatePass.TARGET_ENV) != null) add(Forge1122NativeDirectionRotatePass())
                val nbtCardinality=System.getenv(Forge1122NativeNbtCardinalityPass.TARGET_ENV)
                val nbtIntegral=System.getenv(Forge1122NativeNbtCardinalityPass.INTEGRAL_TARGET_ENV)
                val nbtTextual=System.getenv(Forge1122NativeNbtCardinalityPass.TEXT_TARGET_ENV)
                val nbtGzip=System.getenv(Forge1122NativeNbtCardinalityPass.GZIP_TARGET_ENV)
                if (nbtCardinality != null || nbtIntegral != null || nbtTextual != null || nbtGzip != null) add(Forge1122NativeNbtCardinalityPass(
                    targetSetting=nbtCardinality,integralSetting=nbtIntegral,textSetting=nbtTextual,gzipSetting=nbtGzip))
                if (System.getenv(Forge1122NativeMaterialProjectionPass.TARGET_ENV) != null) add(Forge1122NativeMaterialProjectionPass())
                if (System.getenv(Forge1122NativeCenterDistancePass.TARGET_ENV) != null) add(Forge1122NativeCenterDistancePass())
                val lateTick=System.getenv(Forge1122NativeLateRandomTickPass.TARGET_ENV)
                val lateSound=System.getenv(Forge1122NativeLateRandomTickPass.SOUND_TARGET_ENV)
                val lateFriction=System.getenv(Forge1122NativeLateRandomTickPass.FRICTION_TARGET_ENV)
                if(lateTick!=null||lateSound!=null||lateFriction!=null) add(Forge1122NativeLateRandomTickPass(
                    targetSetting=lateTick, soundSetting=lateSound, frictionSetting=lateFriction))
                if (System.getenv(Forge1122NativeNamedBlockRegistryPass.TARGET_ENV) != null ||
                    System.getenv(Forge1122NativeNamedBlockRegistryPass.ITEM_TARGET_ENV) != null) add(Forge1122NativeNamedBlockRegistryPass())
                if (System.getenv(Forge1122NativePlanePass.TARGET_ENV) != null) add(Forge1122NativePlanePass())
                if (System.getenv(Forge1122NativeComparatorPass.TARGET_ENV) != null) add(Forge1122NativeComparatorPass())
                val subscriptions = Forge1122NativeEventAnnotationPass(
                    registrationOwned = System.getenv(Forge1122NativeRegistrationBusPass.TARGET_ENV) != null,
                    jointRegistryOwned = injectedRegistry != null,
                )
                val resources = listOfNotNull(
                    System.getenv(Forge1122StockGeometryPass.ENV)?.let { Forge1122StockGeometryPass(it) },
                    stableProducers,
                    if (System.getenv(Forge1122CommonTranslationPass.ENV) != null ||
                        System.getenv(CommonTranslationDependency.ENV) != null)
                        Forge1122CommonTranslationPass(System.getenv(Forge1122CommonTranslationPass.ENV).orEmpty())
                    else null,
                    System.getenv(Forge1122ProjectPackMetadataPass.ENV)?.let { Forge1122ProjectPackMetadataPass(it) },
                    System.getenv(Forge1122ProjectVariantsPass.ENV)?.let { Forge1122ProjectVariantsPass(it) },
                    System.getenv(Forge1122ProjectStockTexturesPass.ENV)?.let { Forge1122ProjectStockTexturesPass(it) },
                    System.getenv(Forge1122ProjectLanguagesPass.ENV)?.let { Forge1122ProjectLanguagesPass(it) },
                )
                val joint = subscriptions.enabled && resources.isNotEmpty()
                val transaction = when {
                    joint -> Forge1122ProjectResourcesPass.combine(resources + SubscriptionProjectRole(subscriptions))
                    resources.isNotEmpty() -> Forge1122ProjectResourcesPass.combine(resources)
                    else -> null
                }
                add(Forge1122NativeCompoundListPass(holdWhenUnselected = true, savedFrames = transaction?.takeIf {
                    stableProducers != null && Forge1122StableProducerPass.INTEGRAL in it.registeredRuleIds
                }))
                add(Forge1122NativeFacingPass())
                if (!joint) add(subscriptions)
                if (transaction != null) add(transaction)
            }
        }
    }
    override val optInPortStages = setOf("config-owner-bootstrap", "config-on-save", "config-post", "feature-producer", "config-server-command", "tile-tick-forwarding", "tile-registry-source", "tile-registry-tick-source", "tile-registry-factory-source", "legacy-lang-resource", "legacy-lang-group")

    override fun acceptsHomogeneousSourceRoot(stageId: String) = stageId == "feature-producer" || stageId == "tile-tick-forwarding" || stageId == "tile-registry-source" || stageId == "tile-registry-tick-source" || stageId == "tile-registry-factory-source"

    override fun createOptInPortStage(context: MigrationContext, request: OptInPortStage): List<Pass> {
        require(context.route.id == "forge-1.12.2-to-forge-1.16.5" && context.allowExperimental &&
            request.id in optInPortStages)
        require(context.target.javaRelease == 8 && context.target.loaderVersion == "36.2.42") {
            "Opt-in source staging matches Forge 36.2.42 on Java 8 only"
        }
        return listOf(when (request.id) {
            "legacy-lang-group" -> Forge1122LegacyLangResourceStage(request.input, request.output, group = true)
            "legacy-lang-resource" -> Forge1122LegacyLangResourceStage(request.input,request.output)
            "config-on-save" -> Forge1165ConfigOnSaveStage(request.input,request.output)
            "config-post" -> Forge1165ConfigPostStage(request.input,request.output)
            "feature-producer" -> Forge1165FeatureProducerStage(request.input,request.output)
            "config-server-command" -> Forge1165ConfigCommandStage(request.input,request.output)
            "tile-tick-forwarding" -> Forge1122TileTickForwardingStage(request.input,request.output)
            "tile-registry-tick-source" -> Forge1122TileRegistrySourceStage(request.input,request.output,true)
            "tile-registry-factory-source" -> Forge1122TileRegistrySourceStage(request.input,request.output,withFactory=true)
            "tile-registry-source" -> Forge1122TileRegistrySourceStage(request.input,request.output)
            else -> Forge1165ConfigOwnerBootstrapStage(request.input,request.output)
        })
    }
}
