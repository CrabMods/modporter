package com.modporter.rules.forge1182to1192

import com.modporter.compat.biomeoccurrence.provenance.NativeBiomeProjectOptIn
import com.modporter.compat.biomeoccurrence.provenance.NativeBiomeProjectSession
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectCopy
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.HistoricalBiomeEventSourceRulePackProvider
import com.modporter.rules.HistoricalInlineCarrierPreview
import com.modporter.rules.HistoricalSourcePreview
import com.modporter.rules.NativeBiomeProjectRulePackProvider
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class Forge1182ToForge1192RulePackProvider : NativeBiomeProjectRulePackProvider, HistoricalBiomeEventSourceRulePackProvider {
    override val id = "forge1182-forge1192"

    override fun prepareNativeBiomeProject(
        context: MigrationContext,
        approval: NativeBiomeProjectOptIn
    ): NativeBiomeProjectSession {
        require(context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            id in context.route.rulePacks) { "This native biome scope is not authorized for the selected route" }
        return approval.open(context.source.platform, context.target.platform)
    }

    override fun previewHistoricalBiomeEventSources(
        context: MigrationContext,
        sourceRoot: Path,
        originalArtifactManifest: Path,
        operatorManifestSha256: String
    ): HistoricalSourcePreview.Family {
        require(context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2"
            && context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2"
            && id in context.route.rulePacks) { "Historical biome review is outside the selected route" }
        // Named SDK role admission and the real historical Forge subscriber bus are both checked in the typed proof.
        val proof = TypedBiomeEventFamilyProof.proveApproved(sourceRoot, originalArtifactManifest, operatorManifestSha256)
        val files = proof.files().map { row ->
            HistoricalSourcePreview.FilePlan(row.path(), row.sourceSha(), row.edits().map {
                HistoricalSourcePreview.Edit(it.start(), it.end(), it.original(), it.replacement())
            })
        }
        return HistoricalSourcePreview.Family(files, proof.roots(), proof.methods(), proof.callEdges(),
            proof.nativeAccessors(), proof.publicAbiHolds())
    }

    override fun previewHistoricalInlineCarrier(
        context: MigrationContext,
        evidence: HistoricalInlineCarrierPreview.Request
    ): HistoricalInlineCarrierPreview.Decision {
        require(context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2"
            && context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2"
            && id in context.route.rulePacks) { "Historical biome carrier review is outside the selected route" }
        val findings = TypedFixedBiomeCarrierReview.review(evidence.originalPatchedSdk(), evidence.originalBaseSdk(),
            evidence.targetSdk(), evidence.exactOriginal(), evidence.exactTarget(),
            evidence.operatorOriginalSha256(), evidence.operatorTargetSha256())
        val outcome = when (findings.state()) {
            TypedFixedBiomeCarrierReview.Verdict.REFERENCED_NATIVE_BIOME_NOT_INLINE -> HistoricalInlineCarrierPreview.Outcome.REGISTRY_REFERENCE
            TypedFixedBiomeCarrierReview.Verdict.NAMED_INLINE_NOT_ANONYMOUS -> HistoricalInlineCarrierPreview.Outcome.NAMED_INLINE
            TypedFixedBiomeCarrierReview.Verdict.HOLD_UNAUTHENTICATED_NATIVE_INLINE_OCCURRENCE -> HistoricalInlineCarrierPreview.Outcome.HOLD_UNVERIFIED_NATIVE_ORIGIN
        }
        return HistoricalInlineCarrierPreview.Decision(outcome, findings.carrier(), findings.slot(),
            findings.historicalCategory(), findings.exactOldBytesSha256(), findings.exactTargetBytesSha256())
    }

    /**
     * Independent diagnostic route specifically for old stock native builtin observations. Closing this review
     * does not arm a runtime path, perform legacy event publication, or consume the named project issuer.
     */
    fun previewHistoricalStockBuiltin(
        context: MigrationContext,
        evidence: StockBuiltinOriginProviderReview.Request
    ): StockBuiltinOriginProviderReview.Report {
        require(context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2"
            && context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2"
            && id in context.route.rulePacks) { "Stock builtin observation is outside the selected route" }
        return StockBuiltinOriginProviderReview.review(evidence)
    }

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        val bootstrap = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty(ForgeGeneratedBlockPack.bootstrapProperty)?.let {
                ForgeGeneratedBlockPack(it, ForgePackSurfaceReview.Formats(
                    context.source.resourcePackFormat ?: -1, context.source.dataPackFormat ?: -1,
                    context.target.resourcePackFormat ?: -1, context.target.dataPackFormat ?: -1), true)
            } else null
        if (bootstrap != null && ForgeGeneratedBlockPack.mixedOptions()) return listOf(bootstrap.preflight)
        if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2") {
            SharedLegacyBiomeOwner.rejection()?.let { return listOf(it) }
        }
        val localNames = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty(ForgeLocalBlockNames.property)?.let { ForgeLocalBlockNames(it) }
        else null
        if (localNames?.conflictingProfile == true) return listOf(localNames)
        val holders = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty(ForgeBlockHolderLookup.property)?.let { ForgeBlockHolderLookup(it) }
                ?: System.getProperty(ForgeBlockHolderLookup.flowProperty)?.let { ForgeBlockHolderLookup(it, true) }
                ?: System.getProperty(ForgeBlockHolderLookup.stateProperty)?.let { ForgeBlockHolderLookup(it, true, true) }
        else null
        if (holders?.conflictingProfile == true) return listOf(holders)
        if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2") {
            val cohort = System.getProperty("modporter.forge1182.namedJeiCategoryEvidence")
            val resources = System.getProperty("modporter.forge1182.namedResourceEvidence")
            val lifecycle = System.getProperty("modporter.forge1182.stockDataLifecycleEvidence")
            val hooks = System.getProperty("modporter.forge1182.stockInteractionHookEvidence")
            val named = cohort ?: resources ?: lifecycle ?: hooks
            val original = System.getProperty("modporter.forge1182.originalNamedEvidence")
            val drawables = System.getProperty("modporter.forge1182.stockJeiDrawableEvidence")
            val catalysts = System.getProperty("modporter.forge1182.stockJeiCatalystEvidence")
            val live = System.getProperty("modporter.forge1182.stockJeiLiveListEvidence")
            val layout = System.getProperty("modporter.forge1182.stockJeiItemLayoutEvidence")
            if (layout != null && live == null)
                return listOf(ForgeNamedResourceContracts("", conflict = true, itemLayout = layout))
            if (live != null && (original == null || catalysts != live || drawables != live || cohort != live))
                return listOf(ForgeNamedResourceContracts("", conflict = true, liveLists = true))
            if (catalysts != null && (original == null || cohort != catalysts || drawables != catalysts))
                return listOf(ForgeNamedResourceContracts("", conflict = true, catalysts = true))
            val notices = System.getProperty("modporter.forge1182.stockServerBlockNoticeEvidence")
            val entityNames = System.getProperty("modporter.forge1182.registeredEntityNameEvidence")
            if (entityNames != null && (original == null || (cohort ?: resources) != entityNames ||
                    System.getProperty("modporter.forge1182.entityRegistryEvidence") != null ||
                    System.getProperty("modporter.forge1182.stockRegistryBatchEvidence") != null))
                return listOf(ForgeNamedResourceContracts("", conflict = true, registeredEntityNames = true))
            val scripts = System.getProperty("modporter.forge1182.stockScriptDataEvidence")
            if (scripts != null && (original == null || (cohort ?: resources) != scripts))
                return listOf(ForgeNamedResourceContracts("", conflict = true, scriptData = true))
            if (notices != null && (original == null || (cohort ?: resources) != notices ||
                    System.getProperty("modporter.forge1182.chatListInsertEvidence") != null))
                return listOf(ForgeNamedResourceContracts("", conflict = true))
            if (drawables != null && (original == null || cohort == null || drawables != cohort))
                return listOf(ForgeNamedResourceContracts("", conflict = true, categories = true, drawables = true))
            if (original != null && cohort == null && resources == null)
                return listOf(ForgeNamedResourceContracts("", conflict = true))
            if (named != null && (cohort != null && resources != null ||
                    hooks != null && (hooks != named ||
                        System.getProperty("modporter.forge1182.playerInteractionWorldEvidence") != null) ||
                    lifecycle != null && (lifecycle != named ||
                        System.getProperty("modporter.forge1182.dataProviderSchedulingEvidence") != null) ||
                    listOf("stockSoundStringEvidence", "jeiTransferClassKeyEvidence",
                    "jeiRecipeSetupEvidence", "jeiRecipeIdentityEvidence", "jeiIngredientEvidence",
                    "jeiRecipeRegistrationEvidence", "modelResourceArgumentsEvidence", "staticResourceKeyEvidence")
                    .any { System.getProperty("modporter.forge1182." + it) != null }))
                return listOf(ForgeNamedResourceContracts(named, conflict = true, categories = cohort != null))
        }
        val accessTransformer = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.accessTransformerEvidence")?.let(::ForgeAccessTransformerSurface) else null
        val privateRecipeCondition = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.privateRecipeConditionEvidence")?.let(::ForgeLegacyRecipeCondition) else null
        val legacyQuadCopies = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.legacyQuadCopiesEvidence")?.let(::ForgeLegacyQuadCopies) else null
        val registryBatch = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.stockRegistryBatchEvidence")?.let { evidence ->
                val conflicts = listOf("menuRegistryEvidence", "entityRegistryEvidence",
                    "stockDeferredSoundRegisterEvidence", "stockSoundStringEvidence", "preparedSoundRegistrationEvidence")
                    .any { System.getProperty("modporter.forge1182."+it) != null }
                ForgeStockRegistryBatch(evidence, conflicts)
            } else null
        val entityRegistry = if (registryBatch == null && context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.entityRegistryEvidence") else null
        // The legacy pass owns only these two names; never let it bypass the explicitly
        // selected attributed profile's nonmatches, refusals or invalid evidence.
        val typed = selectedKeyOrJeiContracts(context)
        val ordinaryRecipeCalls = ForgeRecipeConditionCalls.select(
            context, options.portOutput, claimed = privateRecipeCondition != null || typed.isNotEmpty()
        )
        // The active-identity graph owns all ENTITIES references or refuses the cohort.
        // Analyze and Apply must never offer the same token to the lexical fallback.
        val namedContract = typed.filterIsInstance<ForgeNamedResourceContracts>().singleOrNull()
        val legacyRegistryAliases = when {
            entityRegistry != null || registryBatch != null -> null
            namedContract?.registeredEntityNames == true -> ForgeRegistryFieldRenames(namedContract)
            // Only this stock route opts in to the closed on-demand lookup form.
            typed.isEmpty() && context.allowExperimental && id in context.route.rulePacks &&
                context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
                context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2" ->
                ForgeRegistryFieldRenames().withOrdinaryImports(options.portOutput)
            else -> ForgeRegistryFieldRenames().withExplicitImports(options.portOutput)
        }
        val missingMappings = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.missingMappingsEvidence")?.let(::TypedMissingMappingsOptIn) else null
        // An explicitly selected proof (even malformed or refusing) owns the former lexical range.
        val legacyMissingMappings = if (missingMappings == null) NativeMissingMappings().forOutput(options.portOutput) else null
        val preparedSound = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.preparedSoundRegistrationEvidence")?.let(::TypedPreparedSoundOptIn) else null
        val clientKeys = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.preservedClientKeyBindingsEvidence")?.let(::TypedClientKeyBindingOptIn) else null
        val clientColorReview = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.clientColorReviewEvidence")?.let(::ForgeOriginalClientColorReview) else null
        val entityJoin = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.privateEntityJoinEvidence")?.let(::TypedEntityJoinCallbackOptIn) else null
        val blockPlace = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.privateBlockPlaceEvidence")?.let {
                TypedEntityJoinCallbackOptIn(it, TypedEntityJoinCallbackReview.Scope.BLOCK_PLACE)
            } else null
        val placeDryReceipt = if (blockPlace == null) null else TypedBlockPlaceDryReceipt()
        val livingDeath = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.livingDeathGetterEvidence")?.let(::TypedLivingDeathGetterOptIn) else null
        val livingTarget = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.livingTargetGetterEvidence")?.let {
                TypedLivingDeathGetterOptIn(it, TypedLivingDeathGetterReview.Scope.TARGET_CHANGE)
            } else null
        val strictNbt = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.strictNbtPredicateEvidence")?.let(::StrictNbtPredicateOptIn) else null
        val registrateBlockContext = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.registrateBlockContextEvidence")?.let(::RegistrateBlockContextOptIn) else null
        val committedEnchantment = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.committedEnchantmentKeyEvidence")?.let(::CommittedEnchantmentKeyOptIn) else null
        val levelTick = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.privateLevelTickEvidence")?.let {
                TypedEntityJoinCallbackOptIn(it, TypedEntityJoinCallbackReview.Scope.LEVEL_TICK)
            } else null
        val levelLifetime = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.privateLevelLifetimeEvidence")?.let {
                TypedEntityJoinCallbackOptIn(it, TypedEntityJoinCallbackReview.Scope.LEVEL_LIFETIME)
            } else null
        val entityLeave = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.privateEntityLeaveEvidence")?.let {
                TypedEntityJoinCallbackOptIn(it, TypedEntityJoinCallbackReview.Scope.ENTITY_LEAVE)
            } else null
        val tracking = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.privateStartTrackingEvidence")?.let {
                TypedEntityJoinCallbackOptIn(it, TypedEntityJoinCallbackReview.Scope.PLAYER_TRACKING)
            } else null
        val chunkLifetime = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.privateChunkLifetimeEvidence")?.let {
                TypedEntityJoinCallbackOptIn(it, TypedEntityJoinCallbackReview.Scope.CHUNK_LIFETIME)
            } else null
        val playerLogout = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.playerLogoutCallbackEvidence")?.let {
                TypedEntityJoinCallbackOptIn(it, TypedEntityJoinCallbackReview.Scope.PLAYER_LOGOUT)
            } else null
        val playerClone = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.privateCloneIntPersistenceEvidence")?.let {
                TypedEntityJoinCallbackOptIn(it, TypedEntityJoinCallbackReview.Scope.PLAYER_CLONE)
            } else null
        val effectAdded = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.privateEffectAddedEvidence")?.let {
                TypedEntityJoinCallbackOptIn(it, TypedEntityJoinCallbackReview.Scope.EFFECT_ADDED)
            } else null
        val fluidVolume = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.fluidBucketVolumeEvidence")?.let {
                TypedFluidVolumeOptIn(it)
            } else null
        val entitySerializer = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.privateEntityDataSerializerEvidence")?.let {
                TypedEntitySerializerOptIn(it)
            } else null
        val craftResult = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.craftedResultActorEvidence")?.let { TypedCraftResultGetterOptIn(it) } else null
        val damageActor = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.damageStageActorEvidence")?.let { TypedCraftResultGetterOptIn(it, TypedCraftResultGetterOptIn.Scope.DAMAGE) } else null
        val anvilRepair = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.anvilRepairEvidence")?.let {
                TypedCraftResultGetterOptIn(it, TypedCraftResultGetterOptIn.Scope.ANVIL)
            } else null
        val finalDamage = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.finalDamageActorEvidence")?.let {
                TypedCraftResultGetterOptIn(it, TypedCraftResultGetterOptIn.Scope.FINAL_DAMAGE)
            } else null
        val playerTransitions = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.playerTransitionActorEvidence")?.let {
                TypedCraftResultGetterOptIn(it, TypedCraftResultGetterOptIn.Scope.PLAYER_TRANSITIONS)
            } else null
        val playerInteractions = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.playerInteractionWorldEvidence")?.let {
                TypedCraftResultGetterOptIn(it, TypedCraftResultGetterOptIn.Scope.PLAYER_INTERACTIONS)
            } else null
        val craftRemainder = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.privateCraftRemainderEvidence")?.let(::TypedPrivateCraftRemainderOptIn) else null
        val oreEntropy = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.privateOreEntropyEvidence")?.let(::TypedPrivateOreEntropyOptIn) else null
        val blockPath = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.blockPathBridgeEvidence")?.let(::TypedBlockPathHookOptIn) else null
        val itemMaximum = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.itemStackLimitBridgeEvidence")?.let(::TypedItemStackLimitHookOptIn) else null
        val freshModelData = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.freshModelDataEvidence")?.let(::TypedFreshModelDataOptIn) else null
        val sharedLegacyTool = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.sharedLegacyToolEvidence")?.let(::TypedLegacyToolSharedOptIn) else null
        val sharedPredicate = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.sharedPredicateEvidence")?.let(::TypedSharedPredicateOptIn) else null
        val sharedDurability = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.sharedDurabilityEvidence")?.let(::TypedSharedDurabilityOptIn) else null
        // Lifecycle proof owns both the import and all provider sites, including dry runs
        // and proof refusals. Never let the historical lexical writer split that cohort.
        val nativeProfile = typed.filterIsInstance<ForgeNativeDataLifecycle>().singleOrNull()
            ?: namedContract?.publisher
        val nativeSchedule = nativeProfile?.scheduling == true
        val chatFactories = if (nativeProfile?.notices == true)
            LegacyChatFactories(typed.filterIsInstance<ForgeNamedResourceContracts>().single())
        else LegacyChatFactories().forOutput(options.portOutput)
        val workspace = if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.officialGradle5Evidence")?.let {
                ForgeGradle5Workspace(it, System.getProperty("modporter.forge1182.stockJeiItemLayoutEvidence") != null)
            } else null
        val mixedPack = bootstrap ?: if (context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
            context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
            System.getProperty("modporter.forge1182.generatedBlockPackEvidence")?.let {
                ForgeGeneratedBlockPack(it, ForgePackSurfaceReview.Formats(
                    context.source.resourcePackFormat ?: -1, context.source.dataPackFormat ?: -1,
                    context.target.resourcePackFormat ?: -1, context.target.dataPackFormat ?: -1))
            } else null
        val interactionOwner = playerInteractions != null || nativeProfile?.interactions == true
        val selectedProfiles: List<Pass> = listOfNotNull(localNames, holders, registryBatch, accessTransformer, privateRecipeCondition, legacyQuadCopies, clientColorReview) + selectedJeiOverrideAnnotationReview(context) + selectedJeiTransferClassKey(context) + selectedJeiRecipeSetup(context) + typed + selectedHudPostCallback(context) + selectedBlockPositionMenuOpen(context) + selectedOriginalDataProviderReview(context) + selectedOriginalCraftTweakerIDataReview(context) + selectedPackSurfaceReview(context) + selectedCommittedBlockRoundTrip(context) + selectedRegisteredVendorSoundPlay(context) + (if (registryBatch == null) selectedStockDeferredSoundRegister(context) else emptyList()) + selectedOriginalRegistryPass(context, registryBatch != null, entityRegistry, missingMappings, preparedSound, clientKeys, entityJoin, blockPlace, placeDryReceipt, livingDeath, livingTarget, strictNbt, registrateBlockContext, committedEnchantment, levelTick, levelLifetime, entityLeave, tracking, chunkLifetime, playerClone, playerLogout, effectAdded, fluidVolume, entitySerializer, craftResult, damageActor, anvilRepair, finalDamage, playerTransitions, playerInteractions, craftRemainder, blockPath, oreEntropy, itemMaximum, freshModelData, sharedLegacyTool, sharedPredicate, sharedDurability)
        // A historical profile owns its whole graph, even if its evidence is
        // invalid or it reports no change. Only a plain route may claim these sites.
        val ordinary = selectedProfiles.isEmpty() && workspace == null && mixedPack == null
        legacyRegistryAliases?.withQualifiedRegisters(ordinary)
        val stackReads = ForgeStackExtensionReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val bucketReads = ForgeBucketVolumeReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val capabilityQueries = ForgeCapabilityQueries.select(context, options.forwardOutput(), claimed = !ordinary)
        val particleFactories = ForgeParticleFactorySubscriptions.select(context, options.forwardOutput(), claimed = !ordinary)
        val tooltipPlayerReads = ForgeTooltipPlayerReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val blockColorCallbacks = ForgeBlockColorSubscriptions.select(context, options.forwardOutput(), claimed = !ordinary)
        val localModelReads = ForgeFreshLocalModelData.select(context, options.forwardOutput(), claimed = !ordinary)
        val itemEnchantments = ForgeItemEnchantmentOverrides.select(context, options.forwardOutput(), claimed = !ordinary)
        val directBlockPathHooks = ForgeDirectBlockPathHooks.select(context, options.forwardOutput(), claimed = !ordinary)
        val bakedModelReads = ForgeBakedModelReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val screenPostObservations = ForgeScreenPostObservations.select(context, options.forwardOutput(), claimed = !ordinary)
        val staticCraftRemainder = ForgeStaticCraftRemainder.select(context, options.forwardOutput(), claimed = !ordinary)
        val effectAddedObservations = ForgeEffectAddedObservations.select(context, options.forwardOutput(), claimed = !ordinary)
        val serverLevelTickReads = ForgeServerLevelTickReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val itemStackMaximums = ForgeItemStackMaximumOverrides.select(context, options.forwardOutput(), claimed = !ordinary)
        val cameraAngleCallbacks = ForgeClientCameraAngleCallbacks.select(context, options.forwardOutput(), claimed = !ordinary)
        val sleepFinishedTimeCallbacks = ForgeSleepFinishedTimeCallbacks.select(context, options.forwardOutput(), claimed = !ordinary)
        val itemColorSubscriptions = ForgeItemColorSubscriptions.select(context, options.forwardOutput(), claimed = !ordinary)
        val bonemealPayloadReads = ForgeBonemealPayloadReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val farmlandTrampleCallbacks = ForgeFarmlandTrampleCallbacks.select(context, options.forwardOutput(), claimed = !ordinary)
        val livingTickCallbacks = ForgeLivingTickCallbacks.select(context, options.forwardOutput(), claimed = !ordinary)
        val craftingRemainderOverrides = ForgeCraftingRemainderOverrides.select(context, options.forwardOutput(), claimed = !ordinary)
        val clientNameTagCallbacks = ForgeClientNameTagCallbacks.select(context, options.forwardOutput(), claimed = !ordinary)
        val lootingPayloadReads = ForgeLootingPayloadReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val livingHurtPayloadReads = ForgeLivingHurtPayloadReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val fillBucketPayloadReads = ForgeFillBucketPayloadReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val playerSleepPayloadReads = ForgePlayerSleepPayloadReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val playerWakePayloadReads = ForgePlayerWakePayloadReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val playerXpChangeReads = ForgePlayerXpChangeReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val playerLevelChangeReads = ForgePlayerLevelChangeReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val playerPickupXpReads = ForgePlayerPickupXpReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val playerFlyableFallReads = ForgePlayerFlyableFallReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val playerSpawnReads = ForgePlayerSpawnReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val playerContainerCloseReads = ForgePlayerContainerCloseReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val playerContainerOpenReads = ForgePlayerContainerOpenReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val playerCriticalObservationReads = ForgePlayerCriticalObservationReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val playerBreakSpeedReads = ForgePlayerBreakSpeedReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val playerHarvestCheckReads = ForgePlayerHarvestCheckReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val livingVisibilityReads = ForgeLivingVisibilityReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val livingHealReads = ForgeLivingHealReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val livingJumpReads = ForgeLivingJumpReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val livingEquipmentChangeReads = ForgeLivingEquipmentChangeReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val livingKnockbackReads = ForgeLivingKnockbackReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val livingItemUseStopReads = ForgeLivingItemUseStopReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val livingItemUseFinishReads = ForgeLivingItemUseFinishReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val livingItemUseTickReads = ForgeLivingItemUseTickReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val playerItemSmeltedReads = ForgePlayerItemSmeltedReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val playerItemCraftedReads = ForgePlayerItemCraftedReads.select(context, options.forwardOutput(), claimed = !ordinary || craftResult != null)
        val playerItemPickupReads = ForgePlayerItemPickupReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val animalTameReads = ForgeAnimalTameReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val livingShieldBlockReads = ForgeLivingShieldBlockReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val anvilRepairReads = ForgeAnvilRepairReads.select(context, options.forwardOutput(), claimed = !ordinary || anvilRepair != null)
        val playerNameFormatReads = ForgePlayerNameFormatReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val playerTabListNameReads = ForgePlayerTabListNameReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val playerGameModeReads = ForgePlayerGameModeReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val livingConversionPostReads = ForgeLivingConversionPostReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val livingFallReads = ForgeLivingFallReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val livingAttackReads = ForgeLivingAttackReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val playerRespawnReads = ForgePlayerRespawnReads.select(context, options.forwardOutput(), claimed = !ordinary || playerTransitions != null)
        val playerChangedDimensionReads = ForgePlayerChangedDimensionReads.select(context, options.forwardOutput(), claimed = !ordinary || playerTransitions != null)
        val playerLoadNoticeReads = ForgePlayerLoadNoticeReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val playerSaveNoticeReads = ForgePlayerSaveNoticeReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val playerCloneObserverReads = ForgePlayerCloneObserverReads.select(context, options.forwardOutput(), claimed = !ordinary || playerClone != null)
        val playerLogoutObserverReads = ForgePlayerLogoutObserverReads.select(context, options.forwardOutput(), claimed = !ordinary || playerLogout != null)
        val playerLoginObserverReads = ForgePlayerLogoutObserverReads.selectLogin(context, options.forwardOutput(), claimed = !ordinary || playerTransitions != null)
        val cropGrowthPostReads = ForgeCropGrowthPostReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val cropGrowthPreReads = ForgeCropGrowthPostReads.selectPre(context, options.forwardOutput(), claimed = !ordinary)
        val blockHighlightReads = ForgeBlockHighlightReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val clientDisconnectObserver = ForgeClientDisconnectObserver.select(context, options.forwardOutput(), claimed = !ordinary)
        val playerStopTrackingReads = ForgePlayerStopTrackingReads.select(context, options.forwardOutput(), claimed = !ordinary || tracking != null)
        val playerStartTrackingReads = ForgePlayerStopTrackingReads.selectStart(context, options.forwardOutput(), claimed = !ordinary || tracking != null)
        val itemTossReads = ForgeItemTossReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val itemExpiryReads = ForgeItemTossReads.selectExpiry(context, options.forwardOutput(), claimed = !ordinary)
        val entityItemPickupOfferReads = ForgeEntityItemPickupOfferReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val sleepLocationCheckReads = ForgeSleepLocationCheckReads.select(context, options.forwardOutput(), claimed = !ordinary)
        val legacyBiomeManualBindingNotice = ForgeLegacyBiomeManualBindingNotice.select(context, claimed = !ordinary)
        val reloadResourcePresence = ForgeReloadResourcePresence.select(context, options.forwardOutput(), claimed = !ordinary)
        val legacyBiomeDictionaryNotice = ForgeLegacyBiomeDictionaryNotice.select(context, claimed = !ordinary)
        return selectedProfiles + listOfNotNull(workspace?.preflight, workspace, mixedPack?.preflight, mixedPack ?: PlainLanguagePackMetadata(
            requireNotNull(context.source.resourcePackFormat),
            requireNotNull(context.target.resourcePackFormat),
            typed = context.allowExperimental && context.route.id == "forge-1.18.2-to-forge-1.19.2" &&
                context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2" &&
                context.source.resourcePackFormat == 8 && context.source.dataPackFormat == 9 &&
                context.target.resourcePackFormat == 9 && context.target.dataPackFormat == 10
        ).forOutput(options.portOutput), chatFactories, BlockTickRandomSource().forOutput(options.portOutput), legacyMissingMappings, legacyRegistryAliases,
            ordinaryRecipeCalls, stackReads, bucketReads, capabilityQueries, particleFactories, tooltipPlayerReads, blockColorCallbacks,
            localModelReads, itemEnchantments, directBlockPathHooks, bakedModelReads, screenPostObservations,
            staticCraftRemainder, effectAddedObservations, serverLevelTickReads, itemStackMaximums, cameraAngleCallbacks,
            sleepFinishedTimeCallbacks, itemColorSubscriptions, bonemealPayloadReads, farmlandTrampleCallbacks, livingTickCallbacks,
            craftingRemainderOverrides, clientNameTagCallbacks, lootingPayloadReads, livingHurtPayloadReads, fillBucketPayloadReads, playerSleepPayloadReads, playerWakePayloadReads, playerXpChangeReads, playerLevelChangeReads, playerPickupXpReads, playerFlyableFallReads, playerSpawnReads, playerContainerCloseReads, playerContainerOpenReads, playerCriticalObservationReads, playerBreakSpeedReads, playerHarvestCheckReads, livingVisibilityReads, livingHealReads, livingJumpReads, livingEquipmentChangeReads, livingKnockbackReads, livingItemUseStopReads, livingItemUseFinishReads, livingItemUseTickReads, playerItemSmeltedReads, playerItemCraftedReads, playerItemPickupReads, animalTameReads, livingShieldBlockReads, anvilRepairReads, playerNameFormatReads, playerTabListNameReads, playerGameModeReads, livingConversionPostReads, livingFallReads, livingAttackReads, playerRespawnReads, playerChangedDimensionReads, playerLoadNoticeReads, playerSaveNoticeReads, playerCloneObserverReads, playerLogoutObserverReads, playerLoginObserverReads, cropGrowthPostReads, cropGrowthPreReads, blockHighlightReads, clientDisconnectObserver, playerStopTrackingReads, playerStartTrackingReads, itemTossReads, itemExpiryReads, entityItemPickupOfferReads, sleepLocationCheckReads, legacyBiomeManualBindingNotice, legacyBiomeDictionaryNotice, reloadResourcePresence,
            if (nativeSchedule) ForgeEventAccessors.withDataLifecycle(entityJoin != null, blockPlace != null, placeDryReceipt,
                livingDeath != null, tracking != null, finalDamage != null, playerTransitions != null, interactionOwner)
            else if (entityJoin == null && blockPlace == null && livingDeath == null && tracking == null && finalDamage == null && playerTransitions == null && !interactionOwner)
                ForgeEventAccessors().forOutput(options.portOutput).also {
                    if (clientKeys == null && context.allowExperimental &&
                        context.route.id == "forge-1.18.2-to-forge-1.19.2" && id in context.route.rulePacks &&
                        context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2") {
                        it.withInputCallbacks()
                        // A selected private listener owns its entire graph even if its proof refuses.
                        if (entityLeave == null && levelLifetime == null && levelTick == null && chunkLifetime == null &&
                            playerClone == null && playerLogout == null && effectAdded == null && typed.isEmpty())
                            it.withDepartureCallbacks().withLevelNotifications()
                    }
                }
            else ForgeEventAccessors.withVerifiedCallbackProfiles(entityJoin != null, blockPlace != null, placeDryReceipt, livingDeath != null, tracking != null, finalDamage != null, playerTransitions != null, interactionOwner),
            if (nativeSchedule) null else ForgeDataProviders().forOutput(options.portOutput), ForgeArmorItemExtensions().forOutput(options.portOutput), ForgeLegacyLootCodecs(), ForgeRegistrySubscribers().forOutput(options.portOutput), ForgeLootListAbi().forOutput(options.portOutput), ForgeOreExperienceCompat(), ForgeBlockPredicateCompat(sharedPredicate != null), UnusedSpawnRandom().forOutput(options.portOutput), ForgeLootFormulaRedirect().forOutput(options.portOutput), ForgeItemDamageRngCompat(sharedDurability != null), ForgeOreFeatureRandomGraph(), ForgeLegacyToolHook(sharedLegacyTool != null), ForgeNativeCropRandom().forOutput(options.portOutput))
    }

    private fun selectedStockDeferredSoundRegister(context: MigrationContext): List<Pass> {
        if (!context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
            context.source.platform != "forge@1.18.2" || context.target.platform != "forge@1.19.2") return emptyList()
        return System.getProperty("modporter.forge1182.stockDeferredSoundRegisterEvidence")
            ?.let { listOf(ForgeStockDeferredSoundRegister(it)) }.orEmpty()
    }

    private fun selectedRegisteredVendorSoundPlay(context: MigrationContext): List<Pass> {
        if (!context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
            context.source.platform != "forge@1.18.2" || context.target.platform != "forge@1.19.2") return emptyList()
        return System.getProperty("modporter.forge1182.registeredVendorSoundPlayEvidence")
            ?.let { listOf(ForgeRegisteredVendorSoundPlay(it)) }.orEmpty()
    }

    private fun selectedCommittedBlockRoundTrip(context: MigrationContext): List<Pass> {
        if (!context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
            context.source.platform != "forge@1.18.2" || context.target.platform != "forge@1.19.2") return emptyList()
        return System.getProperty("modporter.forge1182.committedBlockRoundTripEvidence")
            ?.let { listOf(ForgeCommittedBlockRoundTrip(it)) }.orEmpty()
    }

    private fun selectedPackSurfaceReview(context: MigrationContext): List<Pass> {
        if (!context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
            context.source.platform != "forge@1.18.2" || context.target.platform != "forge@1.19.2" ||
            System.getProperty("modporter.forge1182.packSurfaceReview") != "true") return emptyList()
        return listOf(ForgePackSurfaceReview(ForgePackSurfaceReview.Formats(
            context.source.resourcePackFormat ?: return emptyList(),
            context.source.dataPackFormat ?: return emptyList(),
            context.target.resourcePackFormat ?: return emptyList(),
            context.target.dataPackFormat ?: return emptyList()
        )))
    }
 
    private fun selectedOriginalCraftTweakerIDataReview(context: MigrationContext): List<Pass> {
        if (!context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
            context.source.platform != "forge@1.18.2" || context.target.platform != "forge@1.19.2") return emptyList()
        return System.getProperty("modporter.forge1182.craftTweakerIDataReviewEvidence")
            ?.let { listOf(ForgeOriginalCraftTweakerIDataReview(it)) }.orEmpty()
    }

    private fun selectedBlockPositionMenuOpen(context: MigrationContext): List<Pass> {
        if (!context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
            context.source.platform != "forge@1.18.2" || context.target.platform != "forge@1.19.2") return emptyList()
        return System.getProperty("modporter.forge1182.stockBlockPositionMenuOpenEvidence")
            ?.let { listOf(ForgeBlockPositionMenuOpen(it)) }.orEmpty()
    }

    private fun selectedHudPostCallback(context: MigrationContext): List<Pass> {
        if (!context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
            context.source.platform != "forge@1.18.2" || context.target.platform != "forge@1.19.2") return emptyList()
        return System.getProperty("modporter.forge1182.hudPostCallbackEvidence")
            ?.let { listOf(ForgeHudPostCallback(it)) }.orEmpty()
    }

    private fun selectedKeyOrJeiContracts(context: MigrationContext): List<Pass> {
        if (!context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
            context.source.platform != "forge@1.18.2" || context.target.platform != "forge@1.19.2") return emptyList()
        val identity = System.getProperty("modporter.forge1182.jeiRecipeIdentityEvidence")
        val combined = System.getProperty("modporter.forge1182.jeiIngredientEvidence")
        val recipes = System.getProperty("modporter.forge1182.jeiRecipeRegistrationEvidence")
        val keys = System.getProperty("modporter.forge1182.staticResourceKeyEvidence")
        val modelArgs = System.getProperty("modporter.forge1182.modelResourceArgumentsEvidence")
        val named = System.getProperty("modporter.forge1182.namedResourceEvidence")
        val schedule = System.getProperty("modporter.forge1182.stockDataLifecycleEvidence")
        val hook = System.getProperty("modporter.forge1182.stockInteractionHookEvidence")
        val notices = System.getProperty("modporter.forge1182.stockServerBlockNoticeEvidence")
        val lifecycle = (schedule ?: hook ?: notices)?.let {
            listOf(ForgeNativeDataLifecycle(it, scheduling = schedule != null, interactions = hook != null,
                notices = notices != null))
        }.orEmpty()
        val category = System.getProperty("modporter.forge1182.namedJeiCategoryEvidence")
        val members = category ?: named
        if (members != null) {
            val original = System.getProperty("modporter.forge1182.originalNamedEvidence")
            if (original != null) return listOf(ForgeNamedResourceContracts(members,
                categories = category != null, original = original, publisher = lifecycle.singleOrNull(),
                drawables = System.getProperty("modporter.forge1182.stockJeiDrawableEvidence") != null,
                scriptData = System.getProperty("modporter.forge1182.stockScriptDataEvidence") != null,
                registeredEntityNames = System.getProperty("modporter.forge1182.registeredEntityNameEvidence") != null,
                catalysts = System.getProperty("modporter.forge1182.stockJeiCatalystEvidence") != null,
                liveLists = System.getProperty("modporter.forge1182.stockJeiLiveListEvidence") != null,
                itemLayout = System.getProperty("modporter.forge1182.stockJeiItemLayoutEvidence")))
            return listOf(ForgeNamedResourceContracts(members, categories = category != null)) + lifecycle
        }
        if (lifecycle.isNotEmpty()) return lifecycle
        if (modelArgs != null) {
            val conflict = keys != null || combined != null || identity != null || recipes != null ||
                listOf("jeiTransferClassKeyEvidence", "jeiRecipeSetupEvidence")
                    .any { System.getProperty("modporter.forge1182." + it) != null }
            return listOf(ForgeStaticResourceKeys(modelArgs, conflict, models = true))
        }
        if (keys != null) {
            val conflict = combined != null || identity != null || recipes != null ||
                listOf("jeiTransferClassKeyEvidence", "jeiRecipeSetupEvidence")
                    .any { System.getProperty("modporter.forge1182." + it) != null }
            return listOf(ForgeStaticResourceKeys(keys, conflict))
        }
        if (recipes != null) {
            val conflict = combined != null || identity != null ||
                listOf("jeiTransferClassKeyEvidence", "jeiRecipeSetupEvidence")
                    .any { System.getProperty("modporter.forge1182." + it) != null }
            return listOf(ForgeJeiRecipeIdentity(recipes, includeTokens = true, conflict = conflict, includeRecipes = true))
        }
        if (combined != null) {
            val conflict = identity != null || listOf("jeiTransferClassKeyEvidence", "jeiRecipeSetupEvidence")
                .any { System.getProperty("modporter.forge1182." + it) != null }
            return listOf(ForgeJeiRecipeIdentity(combined, includeTokens = true, conflict = conflict))
        }
        return identity?.let { listOf(ForgeJeiRecipeIdentity(it)) }.orEmpty()
    }

    private fun selectedJeiRecipeSetup(context: MigrationContext): List<Pass> {
        if (!context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
            context.source.platform != "forge@1.18.2" || context.target.platform != "forge@1.19.2") return emptyList()
        return System.getProperty("modporter.forge1182.jeiRecipeSetupEvidence")
            ?.let { listOf(ForgeJeiRecipeSetup(it)) }.orEmpty()
    }

    private fun selectedJeiTransferClassKey(context: MigrationContext): List<Pass> {
        if (!context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
            context.source.platform != "forge@1.18.2" || context.target.platform != "forge@1.19.2") return emptyList()
        return System.getProperty("modporter.forge1182.jeiTransferClassKeyEvidence")
            ?.let { listOf(ForgeJeiTransferClassKey(it)) }.orEmpty()
    }

    private fun selectedJeiOverrideAnnotationReview(context: MigrationContext): List<Pass> {
        if (!context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
            context.source.platform != "forge@1.18.2" || context.target.platform != "forge@1.19.2") return emptyList()
        return System.getProperty("modporter.forge1182.jeiOverrideAnnotationReviewEvidence")
            ?.let { listOf(ForgeJeiOverrideAnnotationReview(it)) }.orEmpty()
    }

    private fun selectedOriginalDataProviderReview(context: MigrationContext): List<Pass> {
        if (!context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
            context.source.platform != "forge@1.18.2" || context.target.platform != "forge@1.19.2") return emptyList()
        return System.getProperty("modporter.forge1182.dataProviderSchedulingEvidence")
            ?.let { listOf(ForgeOriginalDataProviderReview(it)) }.orEmpty()
    }

    private fun selectedOriginalRegistryPass(context: MigrationContext, registryBatch: Boolean, entityRegistry: String?,
                                             missingMappings: TypedMissingMappingsOptIn?,
                                             preparedSound: TypedPreparedSoundOptIn?,
                                             clientKeys: TypedClientKeyBindingOptIn?,
                                             entityJoin: TypedEntityJoinCallbackOptIn?,
                                             blockPlace: TypedEntityJoinCallbackOptIn?,
                                             placeDryReceipt: TypedBlockPlaceDryReceipt?,
                                             livingDeath: TypedLivingDeathGetterOptIn?,
                                             livingTarget: TypedLivingDeathGetterOptIn?,
                                             strictNbt: StrictNbtPredicateOptIn?,
                                             registrateBlockContext: RegistrateBlockContextOptIn?,
                                             committedEnchantment: CommittedEnchantmentKeyOptIn?,
                                             levelTick: TypedEntityJoinCallbackOptIn?,
                                             levelLifetime: TypedEntityJoinCallbackOptIn?,
                                             entityLeave: TypedEntityJoinCallbackOptIn?,
                                             tracking: TypedEntityJoinCallbackOptIn?,
                                             chunkLifetime: TypedEntityJoinCallbackOptIn?,
                                             playerClone: TypedEntityJoinCallbackOptIn?,
                                             playerLogout: TypedEntityJoinCallbackOptIn?,
                                             effectAdded: TypedEntityJoinCallbackOptIn?,
                                             fluidVolume: TypedFluidVolumeOptIn?,
                                             entitySerializer: TypedEntitySerializerOptIn?, craftResult: TypedCraftResultGetterOptIn?,
                                             damageActor: TypedCraftResultGetterOptIn?, anvilRepair: TypedCraftResultGetterOptIn?,
                                             finalDamage: TypedCraftResultGetterOptIn?,
                                             playerTransitions: TypedCraftResultGetterOptIn?,
                                             playerInteractions: TypedCraftResultGetterOptIn?,
                                             craftRemainder: TypedPrivateCraftRemainderOptIn?, blockPath: TypedBlockPathHookOptIn?, oreEntropy: TypedPrivateOreEntropyOptIn?, itemMaximum: TypedItemStackLimitHookOptIn?, freshModelData: TypedFreshModelDataOptIn?, sharedLegacyTool: TypedLegacyToolSharedOptIn?, sharedPredicate: TypedSharedPredicateOptIn?, sharedDurability: TypedSharedDurabilityOptIn?): List<Pass> {
        if (!context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2") return emptyList()
        val dictionaryEnabled = !System.getProperty(SharedLegacyBiomeOwner.sourceProperty).isNullOrBlank() &&
            SharedLegacyBiomeOwner.check()
        val dictionary: (String) -> Pass? = { graph ->
            if (dictionaryEnabled) ForgeDirectBiomeDictionary(immutableOriginalGraph = graph) else null
        }
        val registrate = System.getProperty("modporter.forge1182.registrateClassKeyEvidence")
        val chat = System.getProperty("modporter.forge1182.chatListInsertEvidence")
        val stockSound = System.getProperty("modporter.forge1182.stockSoundStringEvidence")
        val menuRegistry = if (registryBatch) null else System.getProperty("modporter.forge1182.menuRegistryEvidence")
        val professionRegistry = System.getProperty("modporter.forge1182.villagerProfessionRegistryEvidence")
        if (registrate == null && chat == null && stockSound == null && menuRegistry == null && professionRegistry == null && entityRegistry == null && missingMappings == null && preparedSound == null && clientKeys == null && entityJoin == null && blockPlace == null && livingDeath == null && livingTarget == null && strictNbt == null && registrateBlockContext == null && committedEnchantment == null && levelTick == null && levelLifetime == null && entityLeave == null && tracking == null && chunkLifetime == null && playerClone == null && playerLogout == null && effectAdded == null && fluidVolume == null && entitySerializer == null && craftResult == null && damageActor == null && anvilRepair == null && finalDamage == null && playerTransitions == null && playerInteractions == null && craftRemainder == null && oreEntropy == null && blockPath == null && itemMaximum == null && freshModelData == null && sharedLegacyTool == null && sharedPredicate == null && sharedDurability == null)
            return if (dictionaryEnabled) listOf(ForgeDirectBiomeDictionary()) else emptyList()
        // Explicit operator uses old-manifest SHA, physical old-manifest path and exact target named SDK.
        // Only this opt-in consumes chat proof; no inferred project setting or arbitrary directory scan.
        val chatProof: ((Path, String) -> TypedChatSourceProfile.Plan)? = chat?.let { evidence ->
            { oldRoot, graph ->
                require(context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
                val f = evidence.split('\t')
                require(f.size == 3 && f[0].matches(Regex("[0-9a-f]{64}"))) {
                    "Invalid explicit typed chat source evidence"
                }
                TypedChatSourceProfile(Path.of(f[1]), f[0], Path.of(f[2])).inspect(oldRoot, graph)
            }
        }
        // Pool compiler attribution only when both independently admitted configurations name the
        // same exact old manifest, expected digest and target named SDK. Different or malformed
        // configurations retain their existing independent validation and diagnostics.
        val regFields = registrate?.split('\t')
        val chatFields = chat?.split('\t')
        val pairedProof: ((Path, String) -> SharedChatRegistrateProof.Plans)? =
            if (regFields?.size == 4 && chatFields?.size == 3 && regFields.take(3) == chatFields &&
                chatFields[0].matches(Regex("[0-9a-f]{64}")) &&
                context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2") {
                { oldRoot, graph -> SharedChatRegistrateProof.inspect(oldRoot, graph, Path.of(chatFields[1]),
                    chatFields[0], Path.of(chatFields[2]), Path.of(regFields[3])) }
            } else null
        val soundProof: ((Path, String) -> TypedStockSoundName.Plan)? = stockSound?.let { evidence ->
            { oldRoot, graph ->
                require(context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
                val fields = evidence.split('\t')
                require(fields.size == 3 && fields[0].matches(Regex("[0-9a-f]{64}"))) {
                    "Invalid explicit typed stock sound source evidence"
                }
                TypedStockSoundStringProfile(Path.of(fields[1]), fields[0], Path.of(fields[2])).inspect(oldRoot, graph)
            }
        }
        val menuProof: ((Path, String) -> TypedMenuRegistryField.Plan)? = menuRegistry?.let { evidence ->
            { oldRoot, graph ->
                require(context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
                val fields = evidence.split('\t')
                require(fields.size == 3 && fields[0].matches(Regex("[0-9a-f]{64}"))) {
                    "Invalid explicit typed menu registry evidence"
                }
                TypedMenuRegistryProfile(Path.of(fields[1]), fields[0], Path.of(fields[2])).inspect(oldRoot, graph)
            }
        }
        val professionProof: ((Path, String) -> TypedMenuRegistryField.Plan)? = professionRegistry?.let { evidence ->
            { oldRoot, graph ->
                require(context.source.platform == "forge@1.18.2" && context.target.platform == "forge@1.19.2")
                val fields = evidence.split('\t')
                require(fields.size == 3 && fields[0].matches(Regex("[0-9a-f]{64}"))) {
                    "Invalid explicit typed villager profession registry evidence"
                }
                TypedMenuRegistryProfile(Path.of(fields[1]), fields[0], Path.of(fields[2]),
                    TypedMenuRegistryField.Scope.VILLAGER_PROFESSION).inspect(oldRoot, graph)
            }
        }
        val entityRegistryProof: ((Path, String) -> TypedMenuRegistryField.Plan)? = entityRegistry?.let { evidence ->
            { oldRoot, graph ->
                val fields = evidence.split('\t')
                require(fields.size == 3 && fields[0].matches(Regex("[0-9a-f]{64}"))) {
                    "Invalid explicit typed entity registry evidence"
                }
                TypedMenuRegistryProfile(Path.of(fields[1]), fields[0], Path.of(fields[2]),
                    TypedMenuRegistryField.Scope.ENTITY_REGISTRIES).inspect(oldRoot, graph)
            }
        }
        return listOf(OriginalSourceRegistryComposite(dictionary, chatProof, pairedProof, soundProof, menuProof,
            professionProof, entityRegistryProof, missingMappings, preparedSound, clientKeys, entityJoin, blockPlace, placeDryReceipt, livingDeath, livingTarget, strictNbt, registrateBlockContext, committedEnchantment, levelTick, levelLifetime, entityLeave, tracking, chunkLifetime, playerClone, playerLogout, effectAdded, fluidVolume, entitySerializer, craftResult, damageActor, anvilRepair, finalDamage, playerTransitions, playerInteractions, craftRemainder, blockPath, oreEntropy, itemMaximum, freshModelData, sharedLegacyTool, sharedPredicate, sharedDurability) { oldRoot, graph ->
            if (registrate == null) TypedRegistrateClassKeyProof.Plan(emptyList(), emptyList())
            else {
                // Old-manifest SHA/path, target named SDK, target Registrate.
                val fields = registrate.split('\t')
                require(fields.size == 4 && fields[0].matches(Regex("[0-9a-f]{64}"))) {
                    "Invalid explicit Registrate source evidence"
                }
                TypedRegistrateClassKeyProof.inspect(oldRoot, Path.of(fields[1]), fields[0],
                    Path.of(fields[2]), Path.of(fields[3]), graph)
            }
        })
    }
}

/**
 * Change only the format integer tokens of a plain, language-only resource pack.
 * Do not infer support for a project's other source sets, feature payloads,
 * richer descriptions, filters, data packs, generated resources or side effects.
 */
private class PlainLanguagePackMetadata @JvmOverloads constructor(
    private val source: Int,
    private val target: Int,
    private val typed: Boolean = false
) : Pass {
    private var output = ProjectCopy.PortOutput()

    @JvmSynthetic
    internal fun forOutput(files: ProjectCopy.PortOutput) = also { it.output = files }

    override val name = "Forge plain language-pack metadata"
    private val rule = "forge-plain-language-pack-format"
    override val registeredRuleIds = setOf(rule)
    override val order = 1

    private val ws = """[ \t\r\n]*"""
    private val glyph = """(?:[^"\\\p{Cntrl}]|\\u[0-9A-Fa-f]{4})"""

    // JSON member order is immaterial. Keep the same two-field grammar and capture
    // only the integer, so the description and original whitespace stay verbatim.
    private val metadataShapes = run {
        val format = """"pack_format"$ws:$ws(0|[1-9][0-9]*)"""
        val description = """"description"$ws:$ws"$glyph*+""""
        fun shape(first: String, second: String) = Regex(
            """\A$ws\{$ws"pack"$ws:$ws\{$ws$first$ws,$ws$second$ws}$ws}$ws\z"""
        )
        listOf(shape(format, description), shape(description, format))
    }
    // Forge reads these two overrides ahead of pack_format. In the stock 1.18.2
    // layout the fallback is already 9, not the effective client version (8).
    private val typedStart = Regex("""\A$ws\{$ws"pack"$ws:$ws\{""")
    private val typedField = Regex(
        """$ws(?:"description"$ws:$ws"$glyph*+"|"(pack_format|forge:resource_pack_format|forge:data_pack_format)"$ws:$ws(0|[1-9][0-9]*))$ws"""
    )
    private val typedEnd = Regex("""}$ws}$ws\z""")

    private fun typedMetadata(text: String): String? {
        val start = typedStart.find(text) ?: return null
        var cursor = start.range.last + 1
        val numbers = mutableMapOf<String, MatchGroup>()
        repeat(4) { index ->
            if (index > 0) {
                if (text.getOrNull(cursor) != ',') return null
                cursor++
            }
            val field = typedField.matchAt(text, cursor) ?: return null
            cursor = field.range.last + 1
            val key = field.groups[1]?.value
            if (key != null && numbers.put(key, requireNotNull(field.groups[2])) != null) return null
        }
        // Four fields, three distinct numeric keys, hence exactly one description.
        if (!typedEnd.matchesAt(text, cursor) || numbers["pack_format"]?.value != "9") return null
        val resource = numbers["forge:resource_pack_format"] ?: return null
        val data = numbers["forge:data_pack_format"] ?: return null
        if (resource.value == "9" && data.value == "10") return text
        if (resource.value != "8" || data.value != "9") return null
        // Replace the one-column resource value first: the data range remains valid
        // in either order. Keep every other byte, including the description.
        return text.replaceRange(resource.range, "9").replaceRange(data.range, "10")
    }

    private val languagePath = Regex("""assets/[a-z0-9_.-]+/lang/[a-z0-9_]+\.json""")

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val src = project.resolve("src")
        val main = src.resolve("main")
        val root = main.resolve("resources")
        val metadata = root.resolve("pack.mcmeta")

        if (listOf(src, main, root, metadata).any(Files::isSymbolicLink)) {
            return skipped("A canonical resource path is a symbolic link")
        }
        if (!Files.isRegularFile(metadata, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        if (Files.exists(src.resolve("generated"), NOFOLLOW_LINKS)) {
            return skipped("Generated source roots are outside this rule")
        }

        val before = Files.readString(metadata)
        val token = metadataShapes.firstNotNullOfOrNull { it.matchEntire(before)?.groups?.get(1) }
        val split = if (typed && token == null) typedMetadata(before) else null
        if (token == null && split == null) return skipped("Pack metadata is not in the supported plain form")
        if ((split != null || before.any { it == '\\' || it in '\u0080'..'\u009f' }) && !plainAfterDecoding(before)) {
            return skipped("Pack description is not plain text after decoding")
        }
        if (token?.value == target.toString()) return PassResult(name, emptyList())
        if (token != null && token.value != source.toString()) return skipped("Unexpected resource pack format")
        if (!isLanguageOnly(root, metadata)) return skipped("Resource root contains unsupported payload")
        if (split == before) return PassResult(name, emptyList())
        val after = split ?: before.replaceRange(requireNotNull(token).range, target.toString())
        if (apply) output.writeString(metadata, after)
        return PassResult(name, listOf(Change(metadata, 1, "Update plain language-pack format",
            before, after, Confidence.HIGH, rule)), acceptedMatches = listOf(rule))
    }

    // Only the description can contain escapes or raw C1 controls, which POSIX Cntrl allows.
    // Inspect Unicode scalar values, not UTF-16 halves, and never serialize the input.
    private fun plainAfterDecoding(metadata: String): Boolean {
        val root = try {
            Json.parseToJsonElement(metadata) as? JsonObject ?: return false
        } catch (_: IllegalArgumentException) {
            return false
        }
        val pack = root["pack"] as? JsonObject ?: return false
        val value = pack["description"] as? JsonPrimitive ?: return false
        return value.isString && value.content.codePoints().noneMatch {
            Character.isISOControl(it) || it in 0xD800..0xDFFF || it == '"'.code || it == '\\'.code
        }
    }

    private fun isLanguageOnly(root: Path, metadata: Path): Boolean {
        var found = false
        Files.walk(root).use { paths ->
            for (path in paths) {
                if (path == metadata || Files.isDirectory(path, NOFOLLOW_LINKS)) continue
                if (!Files.isRegularFile(path, NOFOLLOW_LINKS) ||
                    !languagePath.matches(root.relativize(path).joinToString("/"))) return false
                val entries = try {
                    Json.parseToJsonElement(Files.readString(path)) as? JsonObject ?: return false
                } catch (_: IllegalArgumentException) {
                    return false
                }
                if (entries.values.any { it !is JsonPrimitive || !it.isString }) return false
                found = true
            }
        }
        return found
    }

    private fun skipped(reason: String) = PassResult(name, emptyList(), skipped = listOf(reason))
}
