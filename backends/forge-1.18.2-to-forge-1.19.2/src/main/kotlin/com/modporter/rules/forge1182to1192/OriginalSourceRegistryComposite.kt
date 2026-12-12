package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Compose read-only historic proof plans against one untouched source state before substitution. */
internal class OriginalSourceRegistryComposite(
    private val dictionary: (String) -> Pass?,
    private val chat: ((Path, String) -> TypedChatSourceProfile.Plan)? = null,
    private val paired: ((Path, String) -> SharedChatRegistrateProof.Plans)? = null,
    private val stockSound: ((Path, String) -> TypedStockSoundName.Plan)? = null,
    private val menuField: ((Path, String) -> TypedMenuRegistryField.Plan)? = null,
    private val professionField: ((Path, String) -> TypedMenuRegistryField.Plan)? = null,
    private val entityRegistryField: ((Path, String) -> TypedMenuRegistryField.Plan)? = null,
    private val missingMappingsProof: TypedMissingMappingsOptIn? = null,
    private val preparedSoundProof: TypedPreparedSoundOptIn? = null,
    private val clientKeyBindingProof: TypedClientKeyBindingOptIn? = null,
    private val entityJoinCallbackProof: TypedEntityJoinCallbackOptIn? = null,
    private val blockPlaceCallbackProof: TypedEntityJoinCallbackOptIn? = null,
    private val blockPlaceDryReceipt: TypedBlockPlaceDryReceipt? = null,
    private val livingDeathGetterProof: TypedLivingDeathGetterOptIn? = null,
    private val livingTargetGetterProof: TypedLivingDeathGetterOptIn? = null,
    private val strictNbtPredicateProof: StrictNbtPredicateOptIn? = null,
    private val registrateBlockContextProof: RegistrateBlockContextOptIn? = null,
    private val committedEnchantmentProof: CommittedEnchantmentKeyOptIn? = null,
    private val levelTickProof: TypedEntityJoinCallbackOptIn? = null,
    private val levelLifetimeProof: TypedEntityJoinCallbackOptIn? = null,
    private val entityLeaveProof: TypedEntityJoinCallbackOptIn? = null,
    private val trackingProof: TypedEntityJoinCallbackOptIn? = null,
    private val chunkLifetimeProof: TypedEntityJoinCallbackOptIn? = null,
    private val playerCloneProof: TypedEntityJoinCallbackOptIn? = null,
    private val playerLogoutProof: TypedEntityJoinCallbackOptIn? = null,
    private val effectAddedProof: TypedEntityJoinCallbackOptIn? = null,
    private val fluidVolumeProof: TypedFluidVolumeOptIn? = null,
    private val entitySerializerProof: TypedEntitySerializerOptIn? = null,
    private val craftResultProof: TypedCraftResultGetterOptIn? = null,
    private val damageActorProof: TypedCraftResultGetterOptIn? = null,
    private val anvilRepairProof: TypedCraftResultGetterOptIn? = null,
    private val finalDamageProof: TypedCraftResultGetterOptIn? = null,
    private val playerTransitionsProof: TypedCraftResultGetterOptIn? = null,
    private val playerInteractionsProof: TypedCraftResultGetterOptIn? = null,
    private val craftRemainderProof: TypedPrivateCraftRemainderOptIn? = null,
    private val blockPathProof: TypedBlockPathHookOptIn? = null,
    private val oreEntropyProof: TypedPrivateOreEntropyOptIn? = null,
    private val itemMaximumProof: TypedItemStackLimitHookOptIn? = null,
    private val freshModelDataProof: TypedFreshModelDataOptIn? = null,
    private val sharedLegacyToolProof: TypedLegacyToolSharedOptIn? = null,
    private val sharedPredicateProof: TypedSharedPredicateOptIn? = null,
    private val sharedDurabilityProof: TypedSharedDurabilityOptIn? = null,
    private val registrate: (Path, String) -> TypedRegistrateClassKeyProof.Plan,
) : ProjectScopedPass {
    override val name = "Forge attributed original registry compatibility"
    override val order = 0
    private val chatRule = "forge-chat-typed-list-insertion"
    private val soundRule = "forge-typed-stock-sound-name-string"
    private val menuRule = "forge-typed-menu-registry-field"
    private val professionRule = "forge-typed-villager-profession-registry-field"
    private val entityRegistryRule = "forge-typed-entity-registry-field"
    private val clientKeyBindingRule = "forge-typed-preserve-client-key-binding-phase"
    private val entityJoinCallbackRule = "forge-typed-private-entity-join-callback"
    private val levelTickRule = "forge-typed-private-native-level-tick"
    private val levelLifetimeRule = "forge-typed-private-native-level-lifetime"
    private val entityLeaveRule = "forge-typed-private-native-entity-leave"
    private val entitySerializerRule = "forge-typed-private-native-entity-data-serializer"
    private val craftResultRule = "forge-typed-private-crafted-result-actor"
    private val damageActorRule = "forge-typed-private-damage-stage-actor"
    private val anvilRepairRule = "forge-typed-private-anvil-repair-accessors"
    private val sharedDurabilityRule = "forge-native-durability-caller-rng-shared-runtime"
    private val sharedPredicateRule = "forge-native-singleton-block-predicate-shared-runtime"
    private val sharedLegacyToolRule = "forge-legacy-tool-action-shared-runtime"
    private val freshModelDataRule = "forge-typed-fresh-owned-model-data"
    private val itemMaximumRule = "forge-typed-final-item-stack-limit-bridge"
    private val blockPathRule = "forge-typed-final-block-path-bridge"
    private val oreEntropyRule = "forge-typed-private-ore-entropy"
    private val craftRemainderRule = "forge-typed-private-craft-remainder-pair"
    private val finalDamageRule = "forge-typed-private-final-damage-actor"
    private val playerTransitionsRule = "forge-typed-private-player-transition-actor"
    private val playerInteractionsRule = "forge-typed-private-player-interaction-world"
    private val fluidVolumeRule = "forge-typed-native-fluid-bucket-volume"
    private val effectAddedRule = "forge-typed-private-native-effect-added-scalar"
    private val playerLogoutRule = "forge-typed-private-native-logout-player"
    private val playerCloneRule = "forge-typed-private-native-clone-int-persistence"
    private val chunkLifetimeRule = "forge-typed-private-native-chunk-lifetime"
    private val trackingRule = "forge-typed-private-native-start-tracking-player"
    private val blockPlaceCallbackRule = "forge-typed-private-block-place-callback"
    private val livingDeathRule = "forge-typed-native-living-death-getter"
    private val livingTargetRule = "forge-typed-native-living-change-target-getter"
    private val strictNbtRule = "forge-typed-native-strict-nbt-predicate"
    private val registrateBlockContextRule = "forge-typed-registrate-committed-block-path"
    private val committedEnchantmentRule = "forge-typed-committed-enchantment-namespace"
    private val preparedSoundRule = "forge-typed-prepared-sound-registration"
    private val missingRule = "forge-typed-keyed-missing-mappings"
    override val registeredRuleIds: Set<String> = buildSet {
        if (chat != null) add(chatRule)
        if (stockSound != null) add(soundRule)
        if (menuField != null) add(menuRule)
        if (professionField != null) add(professionRule)
        if (entityRegistryField != null) add(entityRegistryRule)
        if (missingMappingsProof != null) add(missingRule)
        if (preparedSoundProof != null) add(preparedSoundRule)
        if (clientKeyBindingProof != null) add(clientKeyBindingRule)
        if (entityJoinCallbackProof != null) add(entityJoinCallbackRule)
        if (blockPlaceCallbackProof != null) add(blockPlaceCallbackRule)
        if (levelTickProof != null) add(levelTickRule)
        if (levelLifetimeProof != null) add(levelLifetimeRule)
        if (entityLeaveProof != null) add(entityLeaveRule)
        if (trackingProof != null) add(trackingRule)
        if (chunkLifetimeProof != null) add(chunkLifetimeRule)
        if (playerCloneProof != null) add(playerCloneRule)
        if (playerLogoutProof != null) add(playerLogoutRule)
        if (effectAddedProof != null) add(effectAddedRule)
        if (fluidVolumeProof != null) add(fluidVolumeRule)
        if (entitySerializerProof != null) add(entitySerializerRule)
        if (craftResultProof != null) add(craftResultRule)
        if (damageActorProof != null) add(damageActorRule)
        if (anvilRepairProof != null) add(anvilRepairRule)
        if (finalDamageProof != null) add(finalDamageRule)
        if (playerTransitionsProof != null) add(playerTransitionsRule)
        if (playerInteractionsProof != null) add(playerInteractionsRule)
        if (craftRemainderProof != null) add(craftRemainderRule)
        if (blockPathProof != null) add(blockPathRule)
        if (oreEntropyProof != null) add(oreEntropyRule)
        if (itemMaximumProof != null) add(itemMaximumRule)
        if (freshModelDataProof != null) add(freshModelDataRule)
        if (sharedLegacyToolProof != null) add(sharedLegacyToolRule)
        if (sharedPredicateProof != null) add(sharedPredicateRule)
        if (sharedDurabilityProof != null) add(sharedDurabilityRule)
        if (livingDeathGetterProof != null) add(livingDeathRule)
        if (livingTargetGetterProof != null) add(livingTargetRule)
        if (strictNbtPredicateProof != null) add(strictNbtRule)
        if (registrateBlockContextProof != null) add(registrateBlockContextRule)
        if (committedEnchantmentProof != null) add(committedEnchantmentRule)
    }
    override fun finishProject(projectDir: Path) { blockPlaceDryReceipt?.clear(projectDir) }

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private data class Segment(val start: Int, val end: Int, val before: String, val after: String, val rule: String)
    private fun fail(message: String) = PassResult(name, emptyList(), errors = listOf(message))
    private fun migrate(projectDir: Path, write: Boolean): PassResult {
        blockPlaceDryReceipt?.clear(projectDir)
        val root = projectDir.resolve("src/main/java").toAbsolutePath().normalize()
        if (!Files.isDirectory(root, NOFOLLOW_LINKS) || root.toRealPath() != root) return fail("Unverified original Java root")
        // Both proof calls see exact old inputs; neither writes. Running one historic rule via apply()
        // before the other would invalidate javac binding against the original old SDK.
        val usePaired = runCatching { paired != null && HistoricJavaAttribution.supportsAnchoredSources(root) }
            .getOrElse { return fail("Cannot inspect original Java root for shared proof: ${it.message}") }
        val anchored = usePaired || stockSound != null || menuField != null || professionField != null || entityRegistryField != null || missingMappingsProof != null || preparedSoundProof != null || clientKeyBindingProof != null || entityJoinCallbackProof != null || blockPlaceCallbackProof != null || livingDeathGetterProof != null || livingTargetGetterProof != null || strictNbtPredicateProof != null || registrateBlockContextProof != null || committedEnchantmentProof != null || levelTickProof != null || levelLifetimeProof != null || entityLeaveProof != null || trackingProof != null || chunkLifetimeProof != null || playerCloneProof != null || playerLogoutProof != null || effectAddedProof != null || fluidVolumeProof != null || entitySerializerProof != null || craftResultProof != null || damageActorProof != null || anvilRepairProof != null || finalDamageProof != null || playerTransitionsProof != null || playerInteractionsProof != null || craftRemainderProof != null || blockPathProof != null || oreEntropyProof != null || itemMaximumProof != null || freshModelDataProof != null || sharedLegacyToolProof != null || sharedPredicateProof != null || sharedDurabilityProof != null
        fun frozenGraph() = if (anchored) HistoricJavaAttribution.freezeAnchored(root)
            else OriginalRegistrySourceFingerprint.capture(root)
        val exactGraph = runCatching { frozenGraph() }
            .getOrElse { return fail("Cannot freeze entire original Java input: ${it.message}") }
        val a = runCatching { dictionary(exactGraph)?.analyze(projectDir) ?: PassResult(name, emptyList()) }
            .getOrElse { return fail("Original dictionary source proof failed: ${it.message}") }
        if (a.errors.isNotEmpty()) return fail("Legacy dictionary source proof failed: ${a.errors.joinToString()}")
        val pairedPlans = runCatching { if (usePaired) requireNotNull(paired).invoke(root, exactGraph) else null }.getOrElse {
            return fail("Shared chat and Registrate original source proof failed: ${it.message}")
        }
        val b = runCatching { pairedPlans?.registrate() ?: registrate(root, exactGraph) }.getOrElse {
            return fail("Original Registrate source proof failed: ${it.message}")
        }
        val c = runCatching { pairedPlans?.chat() ?: chat?.invoke(root, exactGraph) }.getOrElse {
            return fail("Original chat source proof failed: ${it.message}")
        }
        if (c != null && c.holds().isNotEmpty()) {
            // A proved but unsupported chat match aborts the explicit transaction.
            // Do not allow later lexical fallback to write the same refused source.
            return PassResult(name, emptyList(), refusals = c.holds().map { held ->
                RuleRefusal(chatRule, root.resolve(held.file()), held.line(), held.reason())
            })
        }
        val sound = runCatching { stockSound?.invoke(root, exactGraph) }.getOrElse {
            return fail("Original stock sound source proof failed: ${it.message}")
        }
        if (sound != null && sound.holds().isNotEmpty()) return PassResult(name, emptyList(),
            refusals = sound.holds().map { h -> RuleRefusal(soundRule, root.resolve(h.path()), h.line(), h.reason()) })
        val menu = runCatching { menuField?.invoke(root, exactGraph) }.getOrElse {
            return fail("Original menu registry source proof failed: ${it.message}")
        }
        val profession = runCatching { professionField?.invoke(root, exactGraph) }.getOrElse {
            return fail("Original villager profession registry source proof failed: ${it.message}")
        }
        val entityRegistries = runCatching { entityRegistryField?.invoke(root, exactGraph) }.getOrElse {
            return fail("Original entity registry source proof failed: ${it.message}")
        }
        val nativeAliases = listOf(menuRule to menu, professionRule to profession, entityRegistryRule to entityRegistries)
        val aliasRefusals = nativeAliases.flatMap { (rule, plan) ->
            plan?.holds().orEmpty().map { h -> RuleRefusal(rule, root.resolve(h.file()), h.line(), h.reason()) }
        }
        if (aliasRefusals.isNotEmpty()) return PassResult(name, emptyList(), refusals = aliasRefusals)
        val missing = runCatching { missingMappingsProof?.inspect(root, exactGraph) }.getOrElse {
            return fail("Original native missing mappings not proved: ${it.message}")
        }
        val prepared = runCatching { preparedSoundProof?.inspect(root, exactGraph) }.getOrElse {
            return fail("Original prepared sound registration not proved: ${it.message}")
        }
        val clientKeys = runCatching { clientKeyBindingProof?.inspect(root, exactGraph) }.getOrElse {
            return fail("Original client key binding phase not proved: ${it.message}")
        }
        val eventActorProfiles = listOf(craftResultRule to craftResultProof, damageActorRule to damageActorProof, anvilRepairRule to anvilRepairProof, finalDamageRule to finalDamageProof,
            playerTransitionsRule to playerTransitionsProof, playerInteractionsRule to playerInteractionsProof)
        val actorRequests = eventActorProfiles.mapNotNull { (rule, profile) ->
            profile?.let { TypedCraftResultGetterOptIn.Request(rule, it) }
        }
        val actorInspection = runCatching {
            TypedCraftResultGetterOptIn.inspectPeers(root, exactGraph, actorRequests)
        }.getOrElse { return fail("Original private native event actor not proved: ${it.message}") }
        val originalActorPlans = actorRequests.map { request ->
            Triple(request.rule, request.profile, actorInspection.plans.getValue(request.rule))
        }
        val actorRefusals = originalActorPlans.flatMap { (rule, _, plan) ->
            plan.observations.filterNot { it.admitted() }.map {
                RuleRefusal(rule, root.resolve(it.path()), Math.toIntExact(it.line()), it.reason())
            }
        }
        val entitySerializer = runCatching { entitySerializerProof?.inspect(root, exactGraph) }.getOrElse {
            return fail("Original private native entity data serializer not proved: ${it.message}")
        }
        val serializerRefusals = entitySerializer?.review?.holds().orEmpty().map {
            RuleRefusal(entitySerializerRule, root.resolve(it.path()), Math.toIntExact(it.line()), it.reason())
        }
        val craftRemainder = runCatching { craftRemainderProof?.inspect(root, exactGraph) }.getOrElse {
            return fail("Original private crafting remainder not proved: ${it.message}")
        }
        val craftRemainderRefusals = craftRemainder?.review?.holds().orEmpty().map {
            RuleRefusal(craftRemainderRule, root.resolve(it.file()), Math.toIntExact(it.line()), it.why())
        }
        val blockPath = runCatching { blockPathProof?.inspect(root, exactGraph) }.getOrElse {
            return fail("Original native block path hook not proved: ${it.message}")
        }
        val blockPathRefusals = blockPath?.review?.refusals().orEmpty().map {
            RuleRefusal(blockPathRule, root.resolve(it.path()), Math.toIntExact(it.line()), it.reason())
        }
        val oreEntropy = runCatching { oreEntropyProof?.inspect(root, exactGraph) }.getOrElse {
            return fail("Original private ore entropy graph not proved: ${it.message}")
        }
        val oreEntropyRefusals = oreEntropy?.review?.refusals().orEmpty().map {
            RuleRefusal(oreEntropyRule, root.resolve(it.path()), Math.toIntExact(it.line()), it.reason())
        }
        val itemMaximum = runCatching { itemMaximumProof?.inspect(root, exactGraph) }.getOrElse {
            return fail("Original native item stack-limit hook not proved: ${it.message}")
        }
        val itemMaximumRefusals = itemMaximum?.review?.refusals().orEmpty().map {
            RuleRefusal(itemMaximumRule, root.resolve(it.path()), Math.toIntExact(it.line()), it.reason())
        }
        val freshModelData = runCatching { freshModelDataProof?.inspect(root, exactGraph) }.getOrElse {
            return fail("Original local model data not proved: ${it.message}")
        }
        val freshModelDataRefusals = freshModelData?.review?.holds().orEmpty().map {
            RuleRefusal(freshModelDataRule, root.resolve(it.file()), Math.toIntExact(it.line()), it.reason())
        }
        val sharedDurability = runCatching { sharedDurabilityProof?.inspect(root, exactGraph) }.getOrElse {
            return fail("Original shared durability source not proved: ${it.message}")
        }
        val sharedPredicate = runCatching { sharedPredicateProof?.inspect(root, exactGraph) }.getOrElse {
            return fail("Original shared predicate source not proved: ${it.message}")
        }
        val sharedLegacyTool = runCatching { sharedLegacyToolProof?.inspect(root, exactGraph) }.getOrElse {
            return fail("Original shared LegacyTool source not proved: ${it.message}")
        }
        val fluidVolume = runCatching { fluidVolumeProof?.inspect(root, exactGraph) }.getOrElse {
            return fail("Original native fluid bucket volume not proved: ${it.message}")
        }
        val fluidRefusals = fluidVolume?.review?.holds().orEmpty().map {
            RuleRefusal(fluidVolumeRule, root.resolve(it.path()), Math.toIntExact(it.line()), it.reason())
        }
        fun callbackRequest(rule: String, label: String, profile: TypedEntityJoinCallbackOptIn?) =
            profile?.let { TypedEntityJoinCallbackOptIn.Request(rule, label, it) }
        // This list preserves the existing order in which distinct compiler authorities are inspected.
        val callbackRequests = listOfNotNull(
            callbackRequest(entityJoinCallbackRule, "Original private entity join callback not proved", entityJoinCallbackProof),
            callbackRequest(effectAddedRule, "Original private Forge Added effect scalar observer not proved", effectAddedProof),
            callbackRequest(playerLogoutRule, "Original private Forge logout callback not proved", playerLogoutProof),
            callbackRequest(playerCloneRule, "Original private Forge clone int persistence callback not proved", playerCloneProof),
            callbackRequest(chunkLifetimeRule, "Original private Forge chunk lifetime callback not proved", chunkLifetimeProof),
            callbackRequest(trackingRule, "Original private Forge start tracking callback not proved", trackingProof),
            callbackRequest(entityLeaveRule, "Original private Forge entity leave callback not proved", entityLeaveProof),
            callbackRequest(levelLifetimeRule, "Original private Forge level lifetime callback not proved", levelLifetimeProof),
            callbackRequest(levelTickRule, "Original private Forge server-side level tick callback not proved", levelTickProof),
            callbackRequest(blockPlaceCallbackRule, "Original private block place callback not proved", blockPlaceCallbackProof)
        )
        val callbackInspection = runCatching {
            TypedEntityJoinCallbackOptIn.inspectPeers(root, exactGraph, callbackRequests)
        }.getOrElse { return fail(it.message ?: "Original private native callback attribution failed") }
        val callbackPlans = callbackInspection.plans
        val entityJoin = callbackPlans[entityJoinCallbackRule]
        val effectAdded = callbackPlans[effectAddedRule]
        val playerClone = callbackPlans[playerCloneRule]
        val playerLogout = callbackPlans[playerLogoutRule]
        val chunkLifetime = callbackPlans[chunkLifetimeRule]
        val tracking = callbackPlans[trackingRule]
        val entityLeave = callbackPlans[entityLeaveRule]
        val levelLifetime = callbackPlans[levelLifetimeRule]
        val levelTick = callbackPlans[levelTickRule]
        val blockPlace = callbackPlans[blockPlaceCallbackRule]
        val nativeCallbacks = listOf(
            Triple(entityJoinCallbackRule, entityJoinCallbackProof, entityJoin),
            Triple(blockPlaceCallbackRule, blockPlaceCallbackProof, blockPlace),
            Triple(levelTickRule, levelTickProof, levelTick),
            Triple(levelLifetimeRule, levelLifetimeProof, levelLifetime),
            Triple(entityLeaveRule, entityLeaveProof, entityLeave),
            Triple(trackingRule, trackingProof, tracking),
            Triple(chunkLifetimeRule, chunkLifetimeProof, chunkLifetime),
            Triple(playerCloneRule, playerCloneProof, playerClone),
            Triple(playerLogoutRule, playerLogoutProof, playerLogout),
            Triple(effectAddedRule, effectAddedProof, effectAdded)
        )
        val callbackRefusals = nativeCallbacks.flatMap { (rule, _, plan) ->
            plan?.callbacks.orEmpty().filterNot { it.closed() }.map {
                RuleRefusal(rule, root.resolve(it.path()), Math.toIntExact(it.line()), it.reason())
            }
        }
        val livingDeath = runCatching { livingDeathGetterProof?.inspect(root, exactGraph) }.getOrElse {
            return fail("Original living-death getter not proved: ${it.message}")
        }
        val livingTarget = runCatching { livingTargetGetterProof?.inspect(root, exactGraph) }.getOrElse {
            return fail("Original living-change-target getter not proved: ${it.message}")
        }
        val livingGetters = listOf(Triple(livingDeathRule, livingDeathGetterProof, livingDeath),
            Triple(livingTargetRule, livingTargetGetterProof, livingTarget))
        val getterRefusals = livingGetters.flatMap { (rule, _, plan) ->
            plan?.reads.orEmpty().filterNot { it.admitted() }.map {
                RuleRefusal(rule, root.resolve(it.path()), Math.toIntExact(it.line()), it.reason())
            }
        }
        val strictNbt = runCatching { strictNbtPredicateProof?.inspect(root, exactGraph) }.getOrElse {
            return fail("Original native strict NBT predicate not proved: ${it.message}")
        }
        val strictNbtRefusals = strictNbt?.findings.orEmpty().filterNot { it.accepted() }.map {
            RuleRefusal(strictNbtRule, root.resolve(it.path()), it.line(), it.hold())
        }
        val registrateBlockContext = runCatching { registrateBlockContextProof?.inspect(root, exactGraph) }.getOrElse {
            return fail("Original Registrate block context not proved: ${it.message}")
        }
        val enchantment = runCatching { committedEnchantmentProof?.inspect(root, exactGraph) }.getOrElse {
            return fail("Original Forge enchantment registry context not proved: ${it.message}")
        }
        if (playerLogout != null && listOfNotNull(effectAdded, playerClone, chunkLifetime, tracking, entityLeave, levelTick, levelLifetime).any {
                it.original != playerLogout.original || it.target != playerLogout.target
            }) {
            return fail("Player logout and selected actor/level phases require the same physical compiler roles and order")
        }
        if (enchantment != null && playerLogout != null &&
            (!HistoricRegistryAndTickClasspath.complementary(enchantment.old, playerLogout.original) ||
             !HistoricRegistryAndTickClasspath.complementary(enchantment.target, playerLogout.target))) {
            return fail("Enchantment and logout require identical verified compiler operands with complementary named-role ordering")
        }
        if (effectAdded != null && listOfNotNull(playerClone, chunkLifetime, tracking, entityLeave, levelTick, levelLifetime).any {
                it.original != effectAdded.original || it.target != effectAdded.target
            }) {
            return fail("Added effect and selected entity/level phases require the same physical compiler roles and order")
        }
        if (enchantment != null && effectAdded != null &&
            (!HistoricRegistryAndTickClasspath.complementary(enchantment.old, effectAdded.original) ||
             !HistoricRegistryAndTickClasspath.complementary(enchantment.target, effectAdded.target))) {
            return fail("Enchantment and Added effect require identical verified compiler operands with complementary named-role ordering")
        }
        if (playerClone != null && listOfNotNull(chunkLifetime, tracking, entityLeave, levelTick, levelLifetime).any {
                it.original != playerClone.original || it.target != playerClone.target
            }) {
            return fail("Clone persistence and selected entity/level phases require the same physical compiler roles and order")
        }
        if (enchantment != null && playerClone != null &&
            (!HistoricRegistryAndTickClasspath.complementary(enchantment.old, playerClone.original) ||
             !HistoricRegistryAndTickClasspath.complementary(enchantment.target, playerClone.target))) {
            return fail("Enchantment and clone persistence require identical verified compiler operands with complementary named-role ordering")
        }
        if (chunkLifetime != null && listOfNotNull(tracking, entityLeave, levelTick, levelLifetime).any {
                it.original != chunkLifetime.original || it.target != chunkLifetime.target
            }) {
            return fail("Chunk lifetime and selected entity/level phases require the same physical compiler roles and order")
        }
        if (enchantment != null && chunkLifetime != null &&
            (!HistoricRegistryAndTickClasspath.complementary(enchantment.old, chunkLifetime.original) ||
             !HistoricRegistryAndTickClasspath.complementary(enchantment.target, chunkLifetime.target))) {
            return fail("Enchantment and chunk lifetime require identical verified compiler operands with complementary named-role ordering")
        }
        if (tracking != null && listOfNotNull(entityLeave, levelTick, levelLifetime).any {
                it.original != tracking.original || it.target != tracking.target
            }) {
            return fail("Start tracking and selected entity/level phases require the same physical compiler roles and order")
        }
        if (enchantment != null && tracking != null &&
            (!HistoricRegistryAndTickClasspath.complementary(enchantment.old, tracking.original) ||
             !HistoricRegistryAndTickClasspath.complementary(enchantment.target, tracking.target))) {
            return fail("Enchantment and start tracking require identical verified compiler operands with complementary named-role ordering")
        }
        if (entityLeave != null && listOfNotNull(levelTick, levelLifetime).any {
                it.original != entityLeave.original || it.target != entityLeave.target
            }) {
            return fail("Entity leave and level phases require exactly the same verified physical compiler roles and order")
        }
        if (enchantment != null && entityLeave != null &&
            (!HistoricRegistryAndTickClasspath.complementary(enchantment.old, entityLeave.original) ||
             !HistoricRegistryAndTickClasspath.complementary(enchantment.target, entityLeave.target))) {
            return fail("Enchantment and entity leave require identical verified compiler operands with complementary named-role ordering")
        }
        if (levelLifetime != null && levelTick != null &&
            (levelLifetime.original != levelTick.original || levelLifetime.target != levelTick.target)) {
            return fail("Level lifetime and tick require exactly the same verified physical compiler roles and order")
        }
        if (enchantment != null && levelLifetime != null &&
            (!HistoricRegistryAndTickClasspath.complementary(enchantment.old, levelLifetime.original) ||
             !HistoricRegistryAndTickClasspath.complementary(enchantment.target, levelLifetime.target))) {
            return fail("Enchantment and level lifetime require identical verified compiler operands with complementary named-role ordering")
        }
        if (enchantment != null && levelTick != null &&
            (!HistoricRegistryAndTickClasspath.complementary(enchantment.old, levelTick.original) ||
             !HistoricRegistryAndTickClasspath.complementary(enchantment.target, levelTick.target))) {
            return fail("Enchantment and level tick require identical verified compiler operands with complementary named-role ordering")
        }
        val enchantmentRefusals = enchantment?.findings.orEmpty().filterNot { it.qualified() }.map {
            RuleRefusal(committedEnchantmentRule, root.resolve(it.file()), it.line(), it.reason())
        }
        val registrateBlockRefusals = registrateBlockContext?.findings.orEmpty().filterNot { it.stockBuilder() }.map {
            RuleRefusal(registrateBlockContextRule, root.resolve(it.file()), it.line(), it.reason())
        }
        if (freshModelDataRefusals.isNotEmpty() || itemMaximumRefusals.isNotEmpty() || blockPathRefusals.isNotEmpty() || oreEntropyRefusals.isNotEmpty() || craftRemainderRefusals.isNotEmpty() || actorRefusals.isNotEmpty() || serializerRefusals.isNotEmpty() || fluidRefusals.isNotEmpty() || callbackRefusals.isNotEmpty() || getterRefusals.isNotEmpty() || strictNbtRefusals.isNotEmpty() || registrateBlockRefusals.isNotEmpty() || enchantmentRefusals.isNotEmpty())
            return PassResult(name, emptyList(), refusals = freshModelDataRefusals + itemMaximumRefusals + blockPathRefusals + oreEntropyRefusals + craftRemainderRefusals + actorRefusals + serializerRefusals + fluidRefusals + callbackRefusals + getterRefusals + strictNbtRefusals + registrateBlockRefusals + enchantmentRefusals)
        val changesByFile = sortedMapOf<Path, MutableList<Segment>>()
        val snapshot = sortedMapOf<Path, String>()
        fun bound(p: Path): String {
            require(p.startsWith(root) && Files.isRegularFile(p, NOFOLLOW_LINKS) && p.toRealPath() == p)
            return snapshot.getOrPut(p) { Files.readString(p) }
        }
        return try {
            require(exactGraph == frozenGraph()) {
                "The complete original Java graph changed between compiler proofs"
            }
            for (c in a.changes) {
                val file = c.file.toAbsolutePath().normalize()
                val before = bound(file)
                require(before == c.before && c.before != c.after)
                val idx = c.before.indices.firstOrNull { i -> i >= c.after.length || c.before[i] != c.after[i] }
                    ?: throw IllegalArgumentException("Unexpected dictionary delta")
                var oldEnd = c.before.length
                var newEnd = c.after.length
                while (oldEnd > idx && newEnd > idx && c.before[oldEnd - 1] == c.after[newEnd - 1]) {
                    oldEnd--; newEnd--
                }
                changesByFile.getOrPut(file) { mutableListOf() } += Segment(
                    idx, oldEnd, c.before.substring(idx, oldEnd), c.after.substring(idx, newEnd), c.ruleId
                )
            }
            for (e in b.edits()) {
                val rel = Path.of(e.path())
                require(!rel.isAbsolute && rel.normalize() == rel && rel.nameCount > 0 &&
                    rel.none { it.toString() == ".." || it.toString() == "." })
                val f = root.resolve(rel)
                val text = bound(f)
                require(e.sourceSha() == TypedDictionaryProof.textSha(text) && e.start() >= 0 &&
                    e.end() > e.start() && e.end() <= text.length &&
                    text.substring(e.start().toInt(), e.end().toInt()) == e.before())
                changesByFile.getOrPut(f) { mutableListOf() } += Segment(
                    e.start().toInt(), e.end().toInt(), e.before(), e.after(), "forge-registrate-class-key"
                )
            }
            if (c != null) for (e in c.edits()) {
                val rel = Path.of(e.file())
                require(!rel.isAbsolute && rel.normalize() == rel && rel.nameCount > 0 &&
                    rel.none { it.toString() == ".." || it.toString() == "." })
                val f = root.resolve(rel)
                val text = bound(f)
                require(e.sha() == TypedDictionaryProof.textSha(text) && e.start() >= 0 &&
                    e.end() > e.start() && e.end() <= text.length && text.substring(e.start(), e.end()) == e.before())
                changesByFile.getOrPut(f) { mutableListOf() } += Segment(
                    e.start(), e.end(), e.before(), e.after(), chatRule
                )
            }
            for (e in sound?.candidates().orEmpty()) {
                val rel = Path.of(e.relativePath())
                require(!rel.isAbsolute && rel.normalize() == rel && rel.nameCount > 0 &&
                  rel.none { it.toString() == ".." || it.toString() == "." })
                val f = root.resolve(rel)
                val text = bound(f)
                require(e.sourceSha() == TypedDictionaryProof.textSha(text) && e.start() >= 0 &&
                  e.end() > e.start() && e.end() <= text.length && text.substring(e.start(), e.end()) == e.oldText())
                changesByFile.getOrPut(f) { mutableListOf() } += Segment(e.start(), e.end(), e.oldText(), e.projectedName(), soundRule)
            }
            for ((rule, plan) in nativeAliases) for (e in plan?.edits().orEmpty()) {
                val rel = Path.of(e.file())
                require(!rel.isAbsolute && rel.normalize() == rel && rel.nameCount > 0 &&
                    rel.none { it.toString() == ".." || it.toString() == "." })
                val f = root.resolve(rel)
                val text = bound(f)
                require(e.sha() == TypedDictionaryProof.textSha(text) && e.start() >= 0 &&
                    e.end() > e.start() && e.end() <= text.length && text.substring(e.start(), e.end()) == e.before())
                changesByFile.getOrPut(f) { mutableListOf() } += Segment(e.start(), e.end(), e.before(), e.after(), rule)
            }
            for ((relative, draft) in missing?.files.orEmpty()) {
                val p = root.resolve(relative)
                val text = bound(p)
                require(TypedDictionaryProof.textSha(text) == draft.originalSha)
                for (edit in draft.plan.edits) {
                    require(edit.start >= 0 && edit.end > edit.start && edit.end <= text.length)
                    changesByFile.getOrPut(p) { mutableListOf() } += Segment(
                        edit.start, edit.end, text.substring(edit.start, edit.end), edit.replacement, missingRule)
                }
            }
            for (draft in prepared?.files.orEmpty()) {
                val p = root.resolve(draft.file())
                val text = bound(p)
                require(TypedDictionaryProof.textSha(text) == draft.sourceSha())
                for (edit in draft.spans()) {
                    require(edit.start() >= 0 && edit.end() > edit.start() && edit.end() <= text.length &&
                        text.substring(edit.start(), edit.end()) == edit.before())
                    changesByFile.getOrPut(p) { mutableListOf() } += Segment(
                        edit.start(), edit.end(), edit.before(), edit.after(), preparedSoundRule)
                }
            }
            for (draft in clientKeys?.files.orEmpty()) {
                val p = root.resolve(draft.path())
                val text = bound(p)
                require(TypedDictionaryProof.textSha(text) == draft.sourceSha())
                for (edit in draft.edits()) {
                    require(edit.start() >= 0 && edit.end() > edit.start() && edit.end() <= text.length &&
                        text.substring(edit.start(), edit.end()) == edit.before())
                    changesByFile.getOrPut(p) { mutableListOf() } += Segment(
                        edit.start(), edit.end(), edit.before(), edit.after(), clientKeyBindingRule)
                }
            }
            for (e in fluidVolume?.review?.edits().orEmpty()) {
                val rel = Path.of(e.path())
                require(!rel.isAbsolute && rel.normalize() == rel && rel.nameCount > 0 &&
                    rel.none { it.toString() == ".." || it.toString() == "." })
                val p = root.resolve(rel)
                val text = bound(p)
                require(TypedDictionaryProof.textSha(text) == e.digest() &&
                    e.start() >= 0 && e.end() > e.start() && e.end() <= text.length &&
                    text.substring(e.start(), e.end()) == e.before())
                changesByFile.getOrPut(p) { mutableListOf() } +=
                    Segment(e.start(), e.end(), e.before(), e.after(), fluidVolumeRule)
            }
            for (site in sharedDurability?.sites.orEmpty()) {
                val path = root.resolve(site.path())
                val old = bound(path)
                require(site.start() in old.indices && site.end() <= old.length &&
                    old.substring(site.start(), site.end()) == site.before()) { "Original durability selector changed" }
                changesByFile.getOrPut(path) { mutableListOf() } +=
                    Segment(site.start(), site.end(), site.before(), site.replacement(), sharedDurabilityRule)
            }
            for (site in sharedPredicate?.sites.orEmpty()) {
                val path = root.resolve(site.path())
                val old = bound(path)
                require(site.start() in old.indices && site.end() <= old.length &&
                    old.substring(site.start(), site.end()) == site.before()) { "Original predicate selector changed" }
                changesByFile.getOrPut(path) { mutableListOf() } +=
                    Segment(site.start(), site.end(), site.before(), SharedPredicateBinding.RUNTIME, sharedPredicateRule)
            }
            for (candidate in sharedLegacyTool?.files.orEmpty()) {
                val path = root.resolve(candidate.path)
                val old = bound(path)
                require(old == candidate.before && old != candidate.after) { "Original legacy tool material changed" }
                changesByFile.getOrPut(path) { mutableListOf() } += Segment(0, old.length, old, candidate.after, sharedLegacyToolRule)
            }
            for (e in freshModelData?.review?.edits().orEmpty()) {
                val rel = Path.of(e.file())
                require(!rel.isAbsolute && rel.normalize() == rel && rel.nameCount > 0 &&
                    rel.none { it.toString() == ".." || it.toString() == "." })
                val p = root.resolve(rel)
                val text = bound(p)
                require(TypedDictionaryProof.textSha(text) == e.sha() &&
                    e.start() >= 0 && e.end() > e.start() && e.end() <= text.length &&
                    text.substring(e.start(), e.end()) == e.before())
                changesByFile.getOrPut(p) { mutableListOf() } += Segment(e.start(), e.end(), e.before(), e.after(), freshModelDataRule)
            }
            for (e in itemMaximum?.review?.edits().orEmpty()) {
                val rel = Path.of(e.path())
                require(!rel.isAbsolute && rel.normalize() == rel && rel.nameCount > 0 &&
                    rel.none { it.toString() == ".." || it.toString() == "." })
                val p = root.resolve(rel)
                val text = bound(p)
                require(TypedDictionaryProof.textSha(text) == e.sha() &&
                    e.start() >= 0 && e.end() > e.start() && e.end() <= text.length &&
                    text.substring(e.start(), e.end()) == e.before())
                changesByFile.getOrPut(p) { mutableListOf() } += Segment(e.start(), e.end(), e.before(), e.after(), itemMaximumRule)
            }
            for (e in blockPath?.review?.edits().orEmpty()) {
                val rel = Path.of(e.path())
                require(!rel.isAbsolute && rel.normalize() == rel && rel.nameCount > 0 &&
                    rel.none { it.toString() == ".." || it.toString() == "." })
                val p = root.resolve(rel)
                val text = bound(p)
                require(TypedDictionaryProof.textSha(text) == e.sha() &&
                    e.start() >= 0 && e.end() > e.start() && e.end() <= text.length &&
                    text.substring(e.start(), e.end()) == e.before())
                changesByFile.getOrPut(p) { mutableListOf() } += Segment(e.start(), e.end(), e.before(), e.after(), blockPathRule)
            }
            for (e in oreEntropy?.review?.edits().orEmpty()) {
                val rel = Path.of(e.path())
                require(!rel.isAbsolute && rel.normalize() == rel && rel.nameCount > 0 &&
                    rel.none { it.toString() == ".." || it.toString() == "." })
                val p = root.resolve(rel)
                val text = bound(p)
                require(TypedDictionaryProof.textSha(text) == e.sha() &&
                    e.start() >= 0 && e.end() > e.start() && e.end() <= text.length &&
                    text.substring(e.start(), e.end()) == e.before())
                changesByFile.getOrPut(p) { mutableListOf() } += Segment(e.start(), e.end(), e.before(), e.after(), oreEntropyRule)
            }
            for (e in craftRemainder?.review?.edits().orEmpty()) {
                val rel = Path.of(e.file())
                require(!rel.isAbsolute && rel.normalize() == rel && rel.nameCount > 0 &&
                    rel.none { it.toString() == ".." || it.toString() == "." })
                val p = root.resolve(rel)
                val text = bound(p)
                require(TypedDictionaryProof.textSha(text) == e.sha() &&
                    e.start() >= 0 && e.end() > e.start() && e.end() <= text.length &&
                    text.substring(e.start(), e.end()) == e.before())
                changesByFile.getOrPut(p) { mutableListOf() } += Segment(e.start(), e.end(), e.before(), e.after(), craftRemainderRule)
            }
            for ((rule, _, plan) in originalActorPlans) for (e in plan.observations.flatMap { it.edits() }) {
                val rel = Path.of(e.path())
                require(!rel.isAbsolute && rel.normalize() == rel && rel.nameCount > 0 &&
                    rel.none { it.toString() == ".." || it.toString() == "." })
                val p = root.resolve(rel)
                val text = bound(p)
                require(TypedDictionaryProof.textSha(text) == e.sha() &&
                    e.start() >= 0 && e.end() > e.start() && e.end() <= text.length &&
                    text.substring(e.start(), e.end()) == e.before())
                changesByFile.getOrPut(p) { mutableListOf() } += Segment(e.start(), e.end(), e.before(), e.after(), rule)
            }
            for (e in entitySerializer?.review?.edits().orEmpty()) {
                val rel = Path.of(e.path())
                require(!rel.isAbsolute && rel.normalize() == rel && rel.nameCount > 0 &&
                    rel.none { it.toString() == ".." || it.toString() == "." })
                val p = root.resolve(rel)
                val text = bound(p)
                require(TypedDictionaryProof.textSha(text) == e.sha() &&
                    e.start() >= 0 && e.end() > e.start() && e.end() <= text.length &&
                    text.substring(e.start(), e.end()) == e.before())
                changesByFile.getOrPut(p) { mutableListOf() } +=
                    Segment(e.start(), e.end(), e.before(), e.after(), entitySerializerRule)
            }
            for ((rule, _, plan) in nativeCallbacks) for (e in plan?.callbacks.orEmpty().flatMap { it.shapeSpans() }) {
                val rel = Path.of(e.path())
                require(!rel.isAbsolute && rel.normalize() == rel && rel.nameCount > 0 &&
                    rel.none { it.toString() == ".." || it.toString() == "." })
                val p = root.resolve(rel)
                val text = bound(p)
                require(TypedDictionaryProof.textSha(text) == e.digest() &&
                    e.start() >= 0 && e.end() > e.start() && e.end() <= text.length &&
                    text.substring(e.start(), e.end()) == e.before())
                changesByFile.getOrPut(p) { mutableListOf() } +=
                    Segment(e.start(), e.end(), e.before(), e.after(), rule)
            }
            for (finding in enchantment?.findings.orEmpty()) {
                val rel = Path.of(finding.file())
                require(!rel.isAbsolute && rel.normalize() == rel && rel.nameCount > 0 &&
                    rel.none { it.toString() == ".." || it.toString() == "." })
                val p = root.resolve(rel)
                val text = bound(p)
                val e = requireNotNull(finding.proposal()) { finding.reason() }
                require(TypedDictionaryProof.textSha(text) == finding.sha() &&
                    e.start() >= 0 && e.end() > e.start() && e.end() <= text.length &&
                    text.substring(e.start(), e.end()) == e.before())
                changesByFile.getOrPut(p) { mutableListOf() } +=
                    Segment(e.start(), e.end(), e.before(), e.after(), committedEnchantmentRule)
            }
            for (finding in registrateBlockContext?.findings.orEmpty()) {
                val rel = Path.of(finding.file())
                require(!rel.isAbsolute && rel.normalize() == rel && rel.nameCount > 0 &&
                    rel.none { it.toString() == ".." || it.toString() == "." })
                val p = root.resolve(rel)
                val text = bound(p)
                val e = requireNotNull(finding.edit())
                require(TypedDictionaryProof.textSha(text) == finding.fileSha() &&
                    e.start() >= 0 && e.end() > e.start() && e.end() <= text.length &&
                    text.substring(e.start(), e.end()) == e.before())
                changesByFile.getOrPut(p) { mutableListOf() } +=
                    Segment(e.start(), e.end(), e.before(), e.after(), registrateBlockContextRule)
            }
            for (finding in strictNbt?.findings.orEmpty()) {
                val rel = Path.of(finding.path())
                require(!rel.isAbsolute && rel.normalize() == rel && rel.nameCount > 0 &&
                    rel.none { it.toString() == ".." || it.toString() == "." })
                val p = root.resolve(rel)
                val text = bound(p)
                require(TypedDictionaryProof.textSha(text) == finding.sha())
                for (e in finding.edits()) {
                    require(e.start() >= 0 && e.end() > e.start() && e.end() <= text.length &&
                        text.substring(e.start(), e.end()) == e.before())
                    changesByFile.getOrPut(p) { mutableListOf() } += Segment(e.start(), e.end(), e.before(), e.after(), strictNbtRule)
                }
            }
            for ((rule, _, plan) in livingGetters) for (e in plan?.reads.orEmpty().flatMap { it.edits() }) {
                val rel = Path.of(e.path())
                require(!rel.isAbsolute && rel.normalize() == rel && rel.nameCount > 0 &&
                    rel.none { it.toString() == ".." || it.toString() == "." })
                val p = root.resolve(rel)
                val text = bound(p)
                require(TypedDictionaryProof.textSha(text) == e.sha() &&
                    e.start() >= 0 && e.end() > e.start() && e.end() <= text.length &&
                    text.substring(e.start(), e.end()) == e.before())
                changesByFile.getOrPut(p) { mutableListOf() } +=
                    Segment(e.start(), e.end(), e.before(), e.after(), rule)
            }
            val phaseFiles = clientKeys?.files.orEmpty().flatMap { it.queueWitnessPaths() }.toSet()
            require(phaseFiles.all { path -> changesByFile[root.resolve(path)].orEmpty().all { it.rule == clientKeyBindingRule } }) {
                "A separate change touched the original client setup scheduling witness"
            }
            val modifications = changesByFile.map { (p, pieces) ->
                val pre = snapshot.getValue(p)
                val post = StringBuilder(pre)
                var last = pre.length
                for (d in pieces.sortedByDescending { it.start }) {
                    require(d.start < d.end && d.end <= last && pre.substring(d.start, d.end) == d.before) {
                        "Overlapping or stale original Java edits"
                    }
                    post.replace(d.start, d.end, d.after)
                    last = d.start
                }
                Change(p, pre.take(pieces.minOf { it.start }).count { it == '\n' } + 1,
                    "Commit the checked original registry source edits on this file",
                    pre, post.toString(), Confidence.HIGH, pieces.map { it.rule }.distinct().sorted().joinToString("+"))
            }
            fun targetPostimages() = modifications.associate { change ->
                root.relativize(change.file).toString() to HistoricJavaAttribution.Postimage(
                    TypedDictionaryProof.textSha(change.before), change.after)
            }
            if (missing != null && missing.files.isNotEmpty()) {
                val sites = missing.files.flatMap { (relative, draft) ->
                    val pieces = changesByFile.getValue(root.resolve(relative))
                    draft.plan.iterableKeys.map { (old, key) ->
                        val offset = old.toLong() + pieces.filter { it.end <= old }
                            .sumOf { it.after.length.toLong() - it.before.length }
                        TypedMissingMappingsTargetBinding.Site(relative, offset, key)
                    }
                }
                requireNotNull(missingMappingsProof).verify(root, exactGraph, missing, targetPostimages(), sites)
            }
            if (prepared != null && prepared.files.isNotEmpty()) {
                requireNotNull(preparedSoundProof).verify(root, exactGraph, prepared, targetPostimages())
            }
            if (clientKeys != null && clientKeys.files.isNotEmpty()) {
                val sites = clientKeys.files.flatMap { draft ->
                    val parts = changesByFile.getValue(root.resolve(draft.path()))
                    draft.originalInvocationStarts().map { original ->
                        val mapped = original.toLong() + parts.filter { it.end <= original }
                            .sumOf { it.after.length.toLong() - it.before.length }
                        TypedClientKeyBindingTarget.Site(draft.path(), mapped)
                    }
                }
                requireNotNull(clientKeyBindingProof).verify(root, exactGraph, clientKeys, targetPostimages(), sites)
            }
            val actorTargetCompilations = if (actorInspection.plans.values.any { it.observations.isNotEmpty() })
                TypedCraftResultGetterOptIn.verifyPeers(root, exactGraph, actorRequests,
                    actorInspection.plans, targetPostimages()) else 0
            if (entitySerializer != null && entitySerializer.review.edits().isNotEmpty())
                requireNotNull(entitySerializerProof).verify(root, exactGraph, entitySerializer, targetPostimages())
            if (craftRemainder != null && craftRemainder.review.edits().isNotEmpty())
                requireNotNull(craftRemainderProof).verify(root, exactGraph, craftRemainder, targetPostimages())
            if (blockPath != null && blockPath.review.edits().isNotEmpty())
                requireNotNull(blockPathProof).verify(root, exactGraph, blockPath, targetPostimages())
            if (oreEntropy != null && oreEntropy.review.edits().isNotEmpty())
                requireNotNull(oreEntropyProof).verify(root, exactGraph, oreEntropy, targetPostimages())
            if (itemMaximum != null && itemMaximum.review.edits().isNotEmpty())
                requireNotNull(itemMaximumProof).verify(root, exactGraph, itemMaximum, targetPostimages())
            if (freshModelData != null && freshModelData.review.edits().isNotEmpty())
                requireNotNull(freshModelDataProof).verify(root, exactGraph, freshModelData, targetPostimages())
            if (sharedDurability != null && sharedDurability.sites.isNotEmpty())
                requireNotNull(sharedDurabilityProof).verify(root, exactGraph, sharedDurability, targetPostimages())
            if (sharedPredicate != null && sharedPredicate.sites.isNotEmpty())
                requireNotNull(sharedPredicateProof).verify(root, exactGraph, sharedPredicate, targetPostimages())
            if (sharedLegacyTool != null && sharedLegacyTool.files.isNotEmpty())
                requireNotNull(sharedLegacyToolProof).verify(root, exactGraph, sharedLegacyTool, targetPostimages())
            if (fluidVolume != null && fluidVolume.review.edits().isNotEmpty()) {
                val sites = fluidVolume.review.sites().map { original ->
                    val before = changesByFile[root.resolve(original.path())].orEmpty()
                    val translated = original.start() + before.filter { it.end <= original.start() }
                        .sumOf { it.after.length.toLong() - it.before.length }
                    TypedFluidVolumeReview.Site(original.path(), translated)
                }
                requireNotNull(fluidVolumeProof).verify(root, exactGraph, fluidVolume, targetPostimages(), sites)
            }
            val callbackTargetCompilations = if (callbackPlans.values.none { it.callbacks.isNotEmpty() }) 0 else
                TypedEntityJoinCallbackOptIn.verifyPeers(root, exactGraph, callbackRequests, callbackPlans, targetPostimages())
            for ((_, proof, plan) in livingGetters) if (plan != null && plan.reads.isNotEmpty())
                requireNotNull(proof).verify(root, exactGraph, plan, targetPostimages())
            if (enchantment != null && enchantment.findings.isNotEmpty())
                requireNotNull(committedEnchantmentProof).verify(root, exactGraph, enchantment, targetPostimages())
            if (registrateBlockContext != null && registrateBlockContext.findings.isNotEmpty())
                requireNotNull(registrateBlockContextProof).verify(root, exactGraph, registrateBlockContext, targetPostimages())
            if (strictNbt != null && strictNbt.findings.isNotEmpty())
                requireNotNull(strictNbtPredicateProof).verify(root, exactGraph, strictNbt, targetPostimages())
            if (!write && blockPlace != null && blockPlace.callbacks.isNotEmpty()) {
                requireNotNull(blockPlaceDryReceipt).mark(projectDir,
                    changesByFile.filterValues { pieces -> pieces.any { it.rule == blockPlaceCallbackRule } }
                        .keys.associateWith { snapshot.getValue(it) })
            }
            val notes = a.notes + ReportNote("Original registry proof",
                "Verified ${a.changes.size} dictionary spans and ${b.edits().size} Registrate spans across ${modifications.size} files.")
            val attributionNotes = if (pairedPlans == null) notes else notes + ReportNote("Shared historic compiler attribution",
                "Chat and Registrate used one attribution over an identical independently admitted original graph.")
            val sharedCallbackNotes = if (callbackInspection.originalCompilations >= callbackRequests.size) attributionNotes
                else attributionNotes + ReportNote("Shared native callback compiler attribution",
                    "${callbackRequests.size} independently admitted profiles used ${callbackInspection.originalCompilations} original and " +
                        "$callbackTargetCompilations target compiler attribution graphs in this transaction.")
            val allNotes = if (c == null) sharedCallbackNotes else sharedCallbackNotes + ReportNote("Original chat proof",
                "Verified ${c.edits().size} native Component-list insertion spans against the same historical Java graph.")
            val actorNotes = if (actorRequests.size < 2) allNotes else allNotes + ReportNote(
                "Native event actor attribution",
                "${actorRequests.size} independently admitted profiles used ${actorInspection.originalCompilations} original and " +
                    "$actorTargetCompilations target compiler attribution graphs in this transaction."
            )
            val entropyNotes = if (oreEntropy?.review?.identities().isNullOrEmpty()) actorNotes else actorNotes + ReportNote(
                "Borrowed native feature entropy",
                "Private predicates retain the caller's stream, draw order and original super.place(context). " +
                    "Seed parity is not implied across different RNG implementations, such as legacy and Xoroshiro."
            )
            val reportNotes = if (clientKeys?.files.isNullOrEmpty()) entropyNotes else entropyNotes + ReportNote(
                "Shared Forge client key binding runtime",
                "The original client setup scheduling remains intact. Package and preflight the explicitly reviewed modporter client runtime 0.1.0; this source pass does not install it or run a client."
            )
            val holds = a.skipped + b.unsupported()
            val chatAccepted = c?.edits().orEmpty().groupingBy { Path.of(it.file()) }.eachCount()
            val soundAccepted = sound?.candidates().orEmpty().groupingBy { Path.of(it.relativePath()) }.eachCount()
            val aliasAccepted = nativeAliases.flatMap { (rule, plan) ->
                plan?.edits().orEmpty().map { Path.of(it.file()) to rule }
            }
            val missingAccepted = missing?.files.orEmpty().mapKeys { Path.of(it.key) }
                .mapValues { it.value.plan.iterableKeys.size }
            val preparedAccepted = prepared?.files.orEmpty().groupingBy { Path.of(it.file()) }.eachCount()
            val clientAccepted = clientKeys?.files.orEmpty().associate { Path.of(it.path()) to it.originalInvocationStarts().size }
            val actorAccepted = originalActorPlans.flatMap { (rule, _, plan) ->
                plan.observations.map { Path.of(it.path()) to rule }
            }
            val sharedDurabilityAccepted = sharedDurability?.sites.orEmpty().map { Path.of(it.path()) }
            val sharedPredicateAccepted = sharedPredicate?.sites.orEmpty().map { Path.of(it.path()) }
            val sharedLegacyToolAccepted = sharedLegacyTool?.files.orEmpty().map { it.path }
            val freshModelDataAccepted = freshModelData?.review?.edits().orEmpty().groupingBy { Path.of(it.file()) }.eachCount()
            val itemMaximumAccepted = itemMaximum?.review?.edits().orEmpty().groupingBy { Path.of(it.path()) }.eachCount()
            val blockPathAccepted = blockPath?.review?.edits().orEmpty().groupingBy { Path.of(it.path()) }.eachCount()
            val oreEntropyAccepted = oreEntropy?.review?.edits().orEmpty().groupingBy { Path.of(it.path()) }.eachCount()
            val craftRemainderAccepted = craftRemainder?.review?.edits().orEmpty().groupingBy { Path.of(it.file()) }.eachCount()
            val serializerAccepted = entitySerializer?.review?.identities().orEmpty().groupBy { Path.of(it.path()) }
                .mapValues { (_, holders) -> holders.sumOf { it.entries().size } }
            val fluidAccepted = fluidVolume?.review?.sites().orEmpty().groupingBy { Path.of(it.path()) }.eachCount()
            val callbackAccepted = nativeCallbacks.flatMap { (rule, _, plan) ->
                plan?.callbacks.orEmpty().map { Path.of(it.path()) to rule }
            }
            val getterAccepted = livingGetters.flatMap { (rule, _, plan) ->
                plan?.reads.orEmpty().map { Path.of(it.path()) to rule }
            }
            val strictNbtAccepted = strictNbt?.findings.orEmpty().associate { Path.of(it.path()) to it.sites() }
            val enchantmentAccepted = enchantment?.findings.orEmpty().groupingBy { Path.of(it.file()) }.eachCount()
            val registrateBlockAccepted = registrateBlockContext?.findings.orEmpty().groupingBy { Path.of(it.file()) }.eachCount()
            fun actualMatches(retained: Set<Path>) = chatAccepted.filterKeys { it in retained }
                .values.flatMap { List(it) { chatRule } } + soundAccepted.filterKeys { it in retained }
                .values.flatMap { List(it) { soundRule } } + aliasAccepted.filter { (file, _) -> file in retained }
                .map { it.second } + missingAccepted.filterKeys { it in retained }.values.flatMap { count -> List(count) { missingRule } } +
                preparedAccepted.filterKeys { it in retained }.values.flatMap { count -> List(count) { preparedSoundRule } } +
                clientAccepted.filterKeys { it in retained }.values.flatMap { count -> List(count) { clientKeyBindingRule } } +
                callbackAccepted.filter { (file, _) -> file in retained }.map { it.second } +
                getterAccepted.filter { (file, _) -> file in retained }.map { it.second } +
                strictNbtAccepted.filterKeys { it in retained }.values.flatMap { List(it) { strictNbtRule } } +
                registrateBlockAccepted.filterKeys { it in retained }.values.flatMap { List(it) { registrateBlockContextRule } } +
                enchantmentAccepted.filterKeys { it in retained }.values.flatMap { List(it) { committedEnchantmentRule } } +
                fluidAccepted.filterKeys { it in retained }.values.flatMap { List(it) { fluidVolumeRule } } +
                actorAccepted.filter { (file, _) -> file in retained }.map { it.second } +
                sharedDurabilityAccepted.filter { it in retained }.map { sharedDurabilityRule } +
                sharedPredicateAccepted.filter { it in retained }.map { sharedPredicateRule } +
                sharedLegacyToolAccepted.filter { it in retained }.map { sharedLegacyToolRule } +
                freshModelDataAccepted.filterKeys { it in retained }.values.flatMap { List(it) { freshModelDataRule } } +
                itemMaximumAccepted.filterKeys { it in retained }.values.flatMap { List(it) { itemMaximumRule } } +
                blockPathAccepted.filterKeys { it in retained }.values.flatMap { List(it) { blockPathRule } } +
                oreEntropyAccepted.filterKeys { it in retained }.values.flatMap { List(it) { oreEntropyRule } } +
                craftRemainderAccepted.filterKeys { it in retained }.values.flatMap { List(it) { craftRemainderRule } } +
                serializerAccepted.filterKeys { it in retained }.values.flatMap { List(it) { entitySerializerRule } }
            if (!write || modifications.isEmpty()) {
                PassResult(name, modifications, skipped = holds, notes = reportNotes, acceptedMatches = actualMatches(chatAccepted.keys + soundAccepted.keys + aliasAccepted.map { it.first } + missingAccepted.keys + preparedAccepted.keys + clientAccepted.keys + callbackAccepted.map { it.first } + getterAccepted.map { it.first } + strictNbtAccepted.keys + registrateBlockAccepted.keys + enchantmentAccepted.keys + fluidAccepted.keys + serializerAccepted.keys + craftRemainderAccepted.keys + blockPathAccepted.keys + oreEntropyAccepted.keys + itemMaximumAccepted.keys + freshModelDataAccepted.keys + sharedLegacyToolAccepted + sharedPredicateAccepted + sharedDurabilityAccepted + actorAccepted.map { it.first }))
            } else {
                require(exactGraph == frozenGraph()) {
                    "The complete original Java graph changed before source commit"
                }
                val result = AtomicOldSourceWrites.commit(root, modifications.map { c ->
                    AtomicOldSourceWrites.Pending(root.relativize(c.file), c.before, c.after)
                }, exactGraph, anchored)
                val retained = result.installed().toSet()
                PassResult(name, modifications.filter { root.relativize(it.file) in retained },
                    errors = result.failures(), skipped = holds, notes = reportNotes, acceptedMatches = actualMatches(retained))
            }
        } catch (wrong: Exception) {
            fail("Cannot compose original Java compatibility plans: ${wrong.message}")
        }
    }
}
