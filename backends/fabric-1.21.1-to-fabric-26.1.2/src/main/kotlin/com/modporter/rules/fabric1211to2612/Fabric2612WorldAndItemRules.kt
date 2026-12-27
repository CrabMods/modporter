package com.modporter.rules.fabric1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/**
 * Verified MC 1.21.1 -> 26.1.2 common world, chunk, height, server-options, item-use, and
 * Registry.register item/block `Properties.setId(ResourceKey)` AST transformations.
 *
 * Every rule requires proven symbol ownership and fails closed with an explicit refusal when
 * semantics cannot be preserved losslessly.
 */
internal object Fabric2612WorldAndItemRules {
    val RULE_IDS = setOf(
        "fabric.h2.level-is-client-side",
        "fabric.h2.chunk-pos-record",
        "fabric.h2.level-height-bounds",
        "fabric.h2.world-gen-options",
        "fabric.h2.item-use-interaction-result",
        "fabric.h2.item-interaction-result",
        "fabric.h2.mixin-interaction-cir",
        "fabric.h2.registry-properties-id",
        "fabric.h2.registry-api",
        "fabric.h2.server-and-player-api",
        "fabric.h2.fabric-lifecycle-events",
        "fabric.h2.level-random-and-particles",
        "fabric.h2.nbt-api",
        "fabric.h2.saved-data-type",
        "fabric.h2.block-properties-api",
        "fabric.h2.loot-and-predicate-api",
        "fabric.h2.block-render-layer-map",
        "fabric.h2.chat-events-api",
        "fabric.h2.villager-data-api",
        "fabric.h2.loot-condition-codec",
        "fabric.h2.game-profile-record",
        "fabric.h2.player-inventory-api",
        "fabric.h2.sound-and-packet-api",
        "fabric.h2.resource-and-texture-api",
        "fabric.h2.entity-type-tag",
        "fabric.h2.cauldron-interaction",
        "fabric.h2.mc2612-common-api",
    )

    private const val LEVEL = "net.minecraft.world.level.Level"
    private const val LEVEL_HEIGHT_ACCESSOR = "net.minecraft.world.level.LevelHeightAccessor"
    private const val LEVEL_DATA = "net.minecraft.world.level.storage.LevelData"
    private const val CHUNK_POS = "net.minecraft.world.level.ChunkPos"
    private const val BLOCK_POS = "net.minecraft.core.BlockPos"
    private const val SECTION_POS = "net.minecraft.core.SectionPos"
    private const val CHUNK_ACCESS = "net.minecraft.world.level.chunk.ChunkAccess"
    private const val WORLD_DATA = "net.minecraft.world.level.storage.WorldData"
    private const val PRIMARY_LEVEL_DATA = "net.minecraft.world.level.storage.PrimaryLevelData"
    private const val SERVER = "net.minecraft.server.MinecraftServer"
    private const val ENTITY = "net.minecraft.world.entity.Entity"
    private const val PLAYER = "net.minecraft.world.entity.player.Player"
    private const val SERVER_PLAYER = "net.minecraft.server.level.ServerPlayer"
    private const val SERVER_GAME_PACKET_LISTENER = "net.minecraft.server.network.ServerGamePacketListenerImpl"
    private const val PLAYER_LIST = "net.minecraft.server.players.PlayerList"
    private const val GAME_PROFILE = "com.mojang.authlib.GameProfile"
    private const val ITEM = "net.minecraft.world.item.Item"
    private const val ITEM_PROPS = "net.minecraft.world.item.Item.Properties"
    private const val BLOCK = "net.minecraft.world.level.block.Block"
    private const val BLOCK_BEHAVIOUR = "net.minecraft.world.level.block.state.BlockBehaviour"
    private const val BLOCK_PROPS = "net.minecraft.world.level.block.state.BlockBehaviour.Properties"
    private const val INTERACTION_RESULT_HOLDER = "net.minecraft.world.InteractionResultHolder"
    private const val ITEM_INTERACTION_RESULT = "net.minecraft.world.ItemInteractionResult"
    private const val INTERACTION_RESULT = "net.minecraft.world.InteractionResult"
    private const val REGISTRY = "net.minecraft.core.Registry"
    private const val REGISTRY_ACCESS = "net.minecraft.core.RegistryAccess"
    private const val RESOURCE_KEY = "net.minecraft.resources.ResourceKey"
    private const val RESOURCE_LOCATION = "net.minecraft.resources.ResourceLocation"
    private const val IDENTIFIER = "net.minecraft.resources.Identifier"
    private const val BUILT_IN_REGISTRIES = "net.minecraft.core.registries.BuiltInRegistries"
    private const val DUST_PARTICLE_OPTIONS = "net.minecraft.core.particles.DustParticleOptions"
    private const val VECTOR3F = "org.joml.Vector3f"
    private const val COMPOUND_TAG = "net.minecraft.nbt.CompoundTag"
    private const val LIST_TAG = "net.minecraft.nbt.ListTag"
    private const val NBT_TAG = "net.minecraft.nbt.Tag"
    private const val CLIENT_TICK_EVENTS = "net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents"
    private const val SERVER_TICK_EVENTS = "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents"
    private const val SAVED_DATA = "net.minecraft.world.level.saveddata.SavedData"
    private const val SAVED_DATA_FACTORY = "net.minecraft.world.level.saveddata.SavedData.Factory"
    private const val DIMENSION_DATA_STORAGE = "net.minecraft.world.level.storage.DimensionDataStorage"
    private const val SAVED_DATA_STORAGE = "net.minecraft.world.level.storage.SavedDataStorage"
    private const val SAVED_DATA_TYPE = "net.minecraft.world.level.saveddata.SavedDataType"
    private const val TICKET = "net.minecraft.server.level.Ticket"
    private const val FRIENDLY_BYTE_BUF = "net.minecraft.network.FriendlyByteBuf"
    private const val COMMAND_SOURCE_STACK = "net.minecraft.commands.CommandSourceStack"
    private const val INVENTORY = "net.minecraft.world.entity.player.Inventory"
    private const val SOUND_INSTANCE = "net.minecraft.client.resources.sounds.SoundInstance"
    private const val SOUND_EVENT = "net.minecraft.sounds.SoundEvent"
    private const val BLOCKABLE_EVENT_LOOP = "net.minecraft.util.thread.BlockableEventLoop"
    private const val ENTITY_MOTION_PACKET = "net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket"
    private const val STYLE = "net.minecraft.network.chat.Style"
    private const val FONT_DESCRIPTION = "net.minecraft.network.chat.FontDescription"
    private const val PACK_RESOURCE = "net.minecraft.server.packs.resources.Resource"
    private const val DYNAMIC_TEXTURE = "net.minecraft.client.renderer.texture.DynamicTexture"
    private const val SHARED_SUGGESTION_PROVIDER = "net.minecraft.commands.SharedSuggestionProvider"
    private const val BLOCK_RENDER_LAYER_MAP = "net.fabricmc.fabric.api.blockrenderlayer.v1.BlockRenderLayerMap"
    private const val ITEM_PREDICATE_BUILDER_NEW = "net.minecraft.advancements.criterion.ItemPredicate.Builder"
    private const val ITEM_PREDICATE_BUILDER_OLD = "net.minecraft.advancements.critereon.ItemPredicate.Builder"
    private const val RENDER_TYPE_OLD = "net.minecraft.client.renderer.RenderType"
    private const val RENDER_TYPE_NEW = "net.minecraft.client.renderer.rendertype.RenderType"
    private const val CLICK_EVENT = "net.minecraft.network.chat.ClickEvent"
    private const val HOVER_EVENT = "net.minecraft.network.chat.HoverEvent"
    private const val MULTI_PLAYER_GAME_MODE = "net.minecraft.client.multiplayer.MultiPlayerGameMode"
    private const val ENTITY_TYPE = "net.minecraft.world.entity.EntityType"
    private const val TAG_KEY = "net.minecraft.tags.TagKey"
    private const val CAULDRON_INTERACTION = "net.minecraft.core.cauldron.CauldronInteraction"
    private const val CAULDRON_INTERACTIONS = "net.minecraft.core.cauldron.CauldronInteractions"
    private const val BLOCKS = "net.minecraft.world.level.block.Blocks"
    private const val MOB_EFFECTS = "net.minecraft.world.effect.MobEffects"
    private const val ENCHANTMENT_INSTANCE = "net.minecraft.world.item.enchantment.EnchantmentInstance"
    private const val JUKEBOX_SONG = "net.minecraft.world.item.JukeboxSong"
    private const val SOUND_EVENTS = "net.minecraft.sounds.SoundEvents"
    private const val LOOT_ITEM_CONDITION = "net.minecraft.world.level.storage.loot.predicates.LootItemCondition"
    private const val LOOT_ITEM_CONDITION_TYPE = "net.minecraft.world.level.storage.loot.predicates.LootItemConditionType"
    private val VILLAGER_DATA_TYPES = setOf(
        "net.minecraft.world.entity.npc.VillagerData",
        "net.minecraft.world.entity.npc.villager.VillagerData",
    )
    private val VILLAGER_PROFESSION_TYPES = setOf(
        "net.minecraft.world.entity.npc.VillagerProfession",
        "net.minecraft.world.entity.npc.villager.VillagerProfession",
    )
    private val VILLAGER_PROFESSION_KEY_CONSTS = setOf(
        "NONE", "ARMORER", "BUTCHER", "CARTOGRAPHER", "CLERIC", "FARMER",
        "FISHERMAN", "FLETCHER", "LEATHERWORKER", "LIBRARIAN", "MASON",
        "NITWIT", "SHEPHERD", "TOOLSMITH", "WEAPONSMITH",
    )

    fun applyFileRules(
        file: Path,
        cu: CompilationUnit,
        r: Fabric2612AstResolver,
        parser: JavaParser,
        hitRules: MutableSet<String>,
        refusals: MutableList<RuleRefusal>,
        ensureImport: (CompilationUnit, String) -> Unit,
        legacyRenderColorsFqn: String = "com.example.modporter_compat.LegacyRenderColors",
        onNeedLegacyRenderColors: () -> Unit = {},
        legacyNbtFqn: String = "com.example.modporter_compat.LegacyNbt",
        onNeedLegacyNbt: () -> Unit = {},
        legacySavedDataPkg: String = "com.example.modporter_compat",
        onNeedSavedData: () -> Unit = {},
        resourceRoots: List<Path> = emptyList(),
        legacyEntityQueriesFqn: String = "com.example.modporter_compat.LegacyEntityAndServerQueries",
        onNeedLegacyEntityQueries: () -> Unit = {},
        legacyChatEventsFqn: String = "com.example.modporter_compat.LegacyChatEvents",
        onNeedLegacyChatEvents: () -> Unit = {},
        cauldronInvokerFqn: String = "com.example.mixin.CauldronDispatcherInvoker",
        onNeedCauldronInvoker: () -> Unit = {},
    ) {
        fun parseExpr(src: String): Expression =
            parser.parseExpression<Expression>(src).result.orElseThrow { IllegalStateException("Failed to parse expr: $src") }
        fun parseType(src: String) =
            parser.parseType(src).result.orElseThrow { IllegalStateException("Failed to parse type: $src") }

        // 1. Level.isClientSide (field became private in 26.1.2) -> isClientSide()
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString != "isClientSide") continue
            val scopeFqn = r.resolveExprType(fa.scope) ?: continue
            if (!r.isSubtypeOrEqual(scopeFqn, setOf(LEVEL))) continue
            val parent = fa.parentNode.orElse(null)
            val isMutatingUnary = parent is UnaryExpr && parent.operator in setOf(
                UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT,
                UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT,
            )
            if ((parent is AssignExpr && parent.target === fa) || isMutatingUnary) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h2.level-is-client-side",
                        file,
                        fa.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] Level.isClientSide is private final in 26.1.2 and cannot be mutated: $parent",
                    )
                )
                continue
            }
            fa.replace(MethodCallExpr(fa.scope.clone(), "isClientSide"))
            hitRules.add("fabric.h2.level-is-client-side")
        }

        // 2. ChunkPos became record ChunkPos(int x, int z) + ChunkAccess.setUnsaved(true/false)
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString != "x" && fa.nameAsString != "z") continue
            val scopeFqn = r.resolveExprType(fa.scope)?.replace('$', '.') ?: continue
            if (scopeFqn != CHUNK_POS) continue
            val parent = fa.parentNode.orElse(null)
            val isMutatingUnary = parent is UnaryExpr && parent.operator in setOf(
                UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT,
                UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT,
            )
            if ((parent is AssignExpr && parent.target === fa) || isMutatingUnary) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h2.chunk-pos-record",
                        file,
                        fa.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] ChunkPos record component '${fa.nameAsString}' cannot be written: $parent",
                    )
                )
                continue
            }
            fa.replace(MethodCallExpr(fa.scope.clone(), fa.nameAsString))
            hitRules.add("fabric.h2.chunk-pos-record")
        }
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.arguments.size != 1 || oce.anonymousClassBody.isPresent) continue
            val typeFqn = r.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
            if (typeFqn != CHUNK_POS) continue
            val argType = r.resolveExprType(oce.getArgument(0))?.replace('$', '.') ?: continue
            val factory = when (argType) {
                BLOCK_POS -> "containing"
                "long", "java.lang.Long" -> "unpack"
                else -> continue
            }
            val recv = if (oce.type.scope.isPresent) r.buildQualifiedExpr(CHUNK_POS) else NameExpr(oce.type.nameAsString)
            oce.replace(MethodCallExpr(recv, factory, NodeList(oce.getArgument(0).clone())))
            hitRules.add("fabric.h2.chunk-pos-record")
        }
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "setUnsaved" || mc.arguments.size != 1) continue
            val scopeFqn = mc.scope.map { r.resolveExprType(it) }.orElse(null) ?: continue
            if (!r.isSubtypeOrEqual(scopeFqn, setOf(CHUNK_ACCESS))) continue
            val flag = mc.getArgument(0) as? BooleanLiteralExpr ?: continue
            if (!flag.value && mc.parentNode.orElse(null) !is ExpressionStmt) continue
            mc.setName(if (flag.value) "markUnsaved" else "tryMarkSaved")
            mc.arguments.clear()
            hitRules.add("fabric.h2.chunk-pos-record")
        }

        // 3. LevelHeightAccessor.getMinBuildHeight() -> getMinY(), getMaxBuildHeight() -> (recv.getMaxY() + 1)
        //    Verified via 26.1.2 LevelHeightAccessor bytecode: getMaxY() == getMinY() + getHeight() - 1 (inclusive),
        //    while 1.21.1 getMaxBuildHeight() == getMinBuildHeight() + getHeight() (exclusive).
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.arguments.isNotEmpty()) continue
            if (mc.nameAsString != "getMinBuildHeight" && mc.nameAsString != "getMaxBuildHeight") continue
            val ownerFqn = if (mc.scope.isPresent) {
                r.resolveExprType(mc.scope.get())
            } else {
                mc.findAncestor(TypeDeclaration::class.java).orElse(null)?.let { td ->
                    r.resolveMixinTargets(td).firstOrNull() ?: r.resolveTypeName(td.nameAsString, td)
                }
            } ?: continue
            if (!r.isSubtypeOrEqual(ownerFqn, setOf(LEVEL_HEIGHT_ACCESSOR, LEVEL))) continue
            if (mc.nameAsString == "getMinBuildHeight") {
                mc.setName("getMinY")
                hitRules.add("fabric.h2.level-height-bounds")
            } else {
                val maxYCall = mc.clone().apply { setName("getMaxY") }
                mc.replace(parseExpr("($maxYCall + 1)"))
                hitRules.add("fabric.h2.level-height-bounds")
            }
        }

        // 4. <server>.getWorldData()[.overworldData()].worldGenOptions() -> <server>.getWorldGenSettings().options()
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "worldGenOptions" || mc.arguments.isNotEmpty()) continue
            val scope = mc.scope.orElse(null) ?: continue
            val scopeFqn = r.resolveExprType(scope)?.replace('$', '.') ?: continue
            if (!r.isSubtypeOrEqual(scopeFqn, setOf(WORLD_DATA, PRIMARY_LEVEL_DATA))) continue
            val serverExpr = extractServerFromWorldData(scope, r)
            if (serverExpr == null) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h2.world-gen-options",
                        file,
                        mc.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] WorldData.worldGenOptions() moved to MinecraftServer.getWorldGenSettings().options(); cannot prove server receiver for: $mc",
                    )
                )
                continue
            }
            mc.replace(MethodCallExpr(MethodCallExpr(serverExpr.clone(), "getWorldGenSettings"), "options"))
            hitRules.add("fabric.h2.world-gen-options")
        }

        // 5. Item.use(Level, Player, InteractionHand): InteractionResultHolder<ItemStack> -> InteractionResult
        var usedInteractionResult = false
        var hadInteractionResultHolderEdit = false
        for (td in cu.findAll(TypeDeclaration::class.java)) {
            if (!r.hasSuperType(td, setOf(ITEM))) continue
            for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                if (md.nameAsString != "use" || md.parameters.size != 3) continue
                val retFqn = r.resolveTypeFqn(md.type)?.replace('$', '.') ?: continue
                if (retFqn != INTERACTION_RESULT_HOLDER) continue
                val levelParam = md.parameters[0].nameAsString
                val playerParam = md.parameters[1].nameAsString
                val handParam = md.parameters[2].nameAsString
                val body = md.body.orElse(null) ?: continue

                // Collect local variables proven to hold exactly `player.getItemInHand(hand)` (and never reassigned)
                val handStackLocals = collectUnchangedHandStackLocals(body, playerParam, handParam)

                val holderCalls = body.findAll(MethodCallExpr::class.java).filter { call ->
                    call.scope.map { s ->
                        r.resolveStaticTypeExpr(s)?.replace('$', '.') == INTERACTION_RESULT_HOLDER
                    }.orElse(false)
                }.toList()

                var failedMethod = false
                val planned = mutableListOf<Pair<MethodCallExpr, Expression>>()
                for (call in holderCalls) {
                    val mName = call.nameAsString
                    val irRef = if (r.isSimpleNameSafeAt(call, "InteractionResult", INTERACTION_RESULT, willImportTarget = true, allowVarCollision = false)) {
                        "InteractionResult"
                    } else {
                        INTERACTION_RESULT
                    }
                    when (mName) {
                        "pass", "fail" -> {
                            if (call.arguments.size != 1) {
                                failedMethod = true
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.h2.item-use-interaction-result",
                                        file,
                                        call.begin.map { it.line }.orElse(1),
                                        "[NON_LOSSLESS_FEATURE] Unsupported InteractionResultHolder.$mName arity: $call",
                                    )
                                )
                                continue
                            }
                            val arg = call.getArgument(0)
                            if (!isUnchangedHandStackExpr(arg, playerParam, handParam, handStackLocals)) {
                                failedMethod = true
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.h2.item-use-interaction-result",
                                        file,
                                        call.begin.map { it.line }.orElse(1),
                                        "[NON_LOSSLESS_FEATURE] InteractionResultHolder.$mName($arg) transforms held stack on non-success return, which 26.1.2 InteractionResult.${mName.uppercase()} cannot carry losslessly.",
                                    )
                                )
                                continue
                            }
                            planned.add(call to parseExpr("$irRef.${mName.uppercase()}"))
                        }
                        "consume" -> {
                            if (call.arguments.size != 1) { failedMethod = true; continue }
                            val arg = call.getArgument(0)
                            val repl = if (isUnchangedHandStackExpr(arg, playerParam, handParam, handStackLocals)) {
                                parseExpr("$irRef.CONSUME")
                            } else {
                                parseExpr("$irRef.CONSUME.heldItemTransformedTo(${arg.clone()})")
                            }
                            planned.add(call to repl)
                        }
                        "success" -> {
                            if (call.arguments.size != 1) { failedMethod = true; continue }
                            val arg = call.getArgument(0)
                            val sided = "($levelParam.isClientSide() ? $irRef.SUCCESS : $irRef.SUCCESS_SERVER)"
                            val repl = if (isUnchangedHandStackExpr(arg, playerParam, handParam, handStackLocals)) {
                                parseExpr(sided)
                            } else {
                                parseExpr("$sided.heldItemTransformedTo(${arg.clone()})")
                            }
                            planned.add(call to repl)
                        }
                        "sidedSuccess" -> {
                            if (call.arguments.size != 2) { failedMethod = true; continue }
                            val arg = call.getArgument(0)
                            val flag = call.getArgument(1)
                            val sided = "((${flag.clone()}) ? $irRef.SUCCESS : $irRef.SUCCESS_SERVER)"
                            val repl = if (isUnchangedHandStackExpr(arg, playerParam, handParam, handStackLocals)) {
                                parseExpr(sided)
                            } else {
                                parseExpr("$sided.heldItemTransformedTo(${arg.clone()})")
                            }
                            planned.add(call to repl)
                        }
                        else -> {
                            failedMethod = true
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h2.item-use-interaction-result",
                                    file,
                                    call.begin.map { it.line }.orElse(1),
                                    "[NON_LOSSLESS_FEATURE] Unsupported InteractionResultHolder method '$mName': $call",
                                )
                            )
                        }
                    }
                }
                if (failedMethod) continue
                for ((call, repl) in planned) call.replace(repl)
                val retTypeStr = if (r.isSimpleNameSafeAt(md, "InteractionResult", INTERACTION_RESULT, willImportTarget = true, allowVarCollision = true)) {
                    usedInteractionResult = true
                    "InteractionResult"
                } else {
                    INTERACTION_RESULT
                }
                md.setType(parseType(retTypeStr))
                hadInteractionResultHolderEdit = true
                hitRules.add("fabric.h2.item-use-interaction-result")
            }
        }
        if (usedInteractionResult) ensureImport(cu, INTERACTION_RESULT)
        if (hadInteractionResultHolderEdit) {
            val stillReferenced = cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "InteractionResultHolder" } ||
                cu.findAll(NameExpr::class.java).any { it.nameAsString == "InteractionResultHolder" }
            if (!stillReferenced) {
                cu.imports.removeIf { !it.isStatic && it.nameAsString == INTERACTION_RESULT_HOLDER }
            }
        }

        // 5b. BlockBehaviour.useItemOn(..., Level, ...): ItemInteractionResult -> InteractionResult (MC 1.21.2+)
        var hadItemInteractionResultEdit = false
        for (td in cu.findAll(TypeDeclaration::class.java)) {
            if (!r.hasSuperType(td, setOf(BLOCK, BLOCK_BEHAVIOUR))) continue
            for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                if (md.nameAsString != "useItemOn" || md.parameters.size != 7) continue
                val retFqn = r.resolveTypeFqn(md.type)?.replace('$', '.') ?: continue
                if (retFqn != ITEM_INTERACTION_RESULT) continue
                val levelParam = md.parameters[2].nameAsString
                val body = md.body.orElse(null) ?: continue

                val plannedExprs = mutableListOf<Pair<Expression, Expression>>()
                var failedMethod = false

                // Reject unsupported instance calls on ItemInteractionResult (e.g. .result(), .equals(...))
                for (call in body.findAll(MethodCallExpr::class.java)) {
                    val scope = call.scope.orElse(null) ?: continue
                    val staticOwner = r.resolveStaticTypeExpr(scope)?.replace('$', '.')
                    if (staticOwner == ITEM_INTERACTION_RESULT) {
                        val irRef = if (r.isSimpleNameSafeAt(call, "InteractionResult", INTERACTION_RESULT, willImportTarget = true, allowVarCollision = false)) {
                            "InteractionResult"
                        } else {
                            INTERACTION_RESULT
                        }
                        if (call.nameAsString == "sidedSuccess" && call.arguments.size == 1) {
                            val flag = call.getArgument(0)
                            plannedExprs.add(call to parseExpr("((${flag.clone()}) ? $irRef.SUCCESS : $irRef.CONSUME)"))
                        } else {
                            failedMethod = true
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h2.item-interaction-result",
                                    file,
                                    call.begin.map { it.line }.orElse(1),
                                    "[NON_LOSSLESS_FEATURE] Unsupported ItemInteractionResult static call '${call.nameAsString}': $call",
                                )
                            )
                        }
                    } else if (call.nameAsString in setOf("result", "consumesAction", "indicateItemUse", "shouldSwing")) {
                        val exprType = r.resolveExprType(scope)?.replace('$', '.')
                        if (exprType == ITEM_INTERACTION_RESULT) {
                            failedMethod = true
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h2.item-interaction-result",
                                    file,
                                    call.begin.map { it.line }.orElse(1),
                                    "[NON_LOSSLESS_FEATURE] ItemInteractionResult.${call.nameAsString}() cannot be converted losslessly to 26.1.2 InteractionResult without wrapper helper: $call",
                                )
                            )
                        }
                    }
                }
                for (fa in body.findAll(FieldAccessExpr::class.java)) {
                    val scopeOwner = r.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                    if (scopeOwner != ITEM_INTERACTION_RESULT) continue
                    val irRef = if (r.isSimpleNameSafeAt(fa, "InteractionResult", INTERACTION_RESULT, willImportTarget = true, allowVarCollision = false)) {
                        "InteractionResult"
                    } else {
                        INTERACTION_RESULT
                    }
                    val repl = when (fa.nameAsString) {
                        "PASS_TO_DEFAULT_BLOCK_INTERACTION" -> parseExpr("$irRef.TRY_WITH_EMPTY_HAND")
                        "SKIP_DEFAULT_BLOCK_INTERACTION" -> parseExpr("$irRef.PASS")
                        "CONSUME" -> parseExpr("$irRef.CONSUME")
                        "CONSUME_PARTIAL" -> parseExpr("$irRef.CONSUME.withoutItem()")
                        "FAIL" -> parseExpr("$irRef.FAIL")
                        "SUCCESS" -> parseExpr("($levelParam.isClientSide() ? $irRef.SUCCESS : $irRef.SUCCESS_SERVER)")
                        else -> {
                            failedMethod = true
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h2.item-interaction-result",
                                    file,
                                    fa.begin.map { it.line }.orElse(1),
                                    "[NON_LOSSLESS_FEATURE] Unknown ItemInteractionResult constant '${fa.nameAsString}': $fa",
                                )
                            )
                            null
                        }
                    }
                    if (repl != null) plannedExprs.add(fa to repl)
                }
                if (failedMethod) continue
                for ((orig, repl) in plannedExprs) orig.replace(repl)
                val retTypeStr = if (r.isSimpleNameSafeAt(md, "InteractionResult", INTERACTION_RESULT, willImportTarget = true, allowVarCollision = true)) {
                    usedInteractionResult = true
                    "InteractionResult"
                } else {
                    INTERACTION_RESULT
                }
                md.setType(parseType(retTypeStr))
                hadItemInteractionResultEdit = true
                hitRules.add("fabric.h2.item-interaction-result")
            }
        }
        // 5c. CauldronInteraction lambdas returning ItemInteractionResult -> InteractionResult (MC 1.21.2+)
        for (lambda in cu.findAll(com.github.javaparser.ast.expr.LambdaExpr::class.java).toList()) {
            if (lambda.parameters.size != 6) continue
            val pNode = lambda.parentNode.orElse(null)
            val declType = when (pNode) {
                is VariableDeclarator -> r.resolveTypeFqn(pNode.type)?.replace('$', '.')
                is com.github.javaparser.ast.expr.CastExpr -> r.resolveTypeFqn(pNode.type)?.replace('$', '.')
                else -> null
            }
            if (declType != CAULDRON_INTERACTION) continue
            val levelParam = lambda.parameters[1].nameAsString
            val plannedExprs = mutableListOf<Pair<Expression, Expression>>()
            var failedLambda = false
            for (call in lambda.body.findAll(MethodCallExpr::class.java)) {
                val scope = call.scope.orElse(null) ?: continue
                val staticOwner = r.resolveStaticTypeExpr(scope)?.replace('$', '.')
                if (staticOwner == ITEM_INTERACTION_RESULT) {
                    val irRef = if (r.isSimpleNameSafeAt(call, "InteractionResult", INTERACTION_RESULT, willImportTarget = true, allowVarCollision = false)) {
                        usedInteractionResult = true
                        "InteractionResult"
                    } else INTERACTION_RESULT
                    if (call.nameAsString == "sidedSuccess" && call.arguments.size == 1) {
                        val flag = call.getArgument(0)
                        plannedExprs.add(call to parseExpr("((${flag.clone()}) ? $irRef.SUCCESS : $irRef.CONSUME)"))
                    } else {
                        failedLambda = true
                        refusals.add(
                            RuleRefusal(
                                "fabric.h2.item-interaction-result",
                                file,
                                call.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] Unsupported ItemInteractionResult static call '${call.nameAsString}' in CauldronInteraction: $call",
                            )
                        )
                    }
                }
            }
            for (fa in lambda.body.findAll(FieldAccessExpr::class.java)) {
                val scopeOwner = r.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                if (scopeOwner != ITEM_INTERACTION_RESULT) continue
                val irRef = if (r.isSimpleNameSafeAt(fa, "InteractionResult", INTERACTION_RESULT, willImportTarget = true, allowVarCollision = false)) {
                    usedInteractionResult = true
                    "InteractionResult"
                } else INTERACTION_RESULT
                val repl = when (fa.nameAsString) {
                    "PASS_TO_DEFAULT_BLOCK_INTERACTION" -> parseExpr("$irRef.TRY_WITH_EMPTY_HAND")
                    "SKIP_DEFAULT_BLOCK_INTERACTION" -> parseExpr("$irRef.PASS")
                    "CONSUME" -> parseExpr("$irRef.CONSUME")
                    "CONSUME_PARTIAL" -> parseExpr("$irRef.CONSUME.withoutItem()")
                    "FAIL" -> parseExpr("$irRef.FAIL")
                    "SUCCESS" -> parseExpr("($levelParam.isClientSide() ? $irRef.SUCCESS : $irRef.SUCCESS_SERVER)")
                    else -> {
                        failedLambda = true
                        refusals.add(
                            RuleRefusal(
                                "fabric.h2.item-interaction-result",
                                file,
                                fa.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] Unknown ItemInteractionResult constant '${fa.nameAsString}' in CauldronInteraction: $fa",
                            )
                        )
                        null
                    }
                }
                if (repl != null) plannedExprs.add(fa to repl)
            }
            if (!failedLambda && plannedExprs.isNotEmpty()) {
                for ((orig, repl) in plannedExprs) orig.replace(repl)
                hadItemInteractionResultEdit = true
                hitRules.add("fabric.h2.item-interaction-result")
            }
        }
        if (usedInteractionResult) ensureImport(cu, INTERACTION_RESULT)
        if (hadItemInteractionResultEdit) {
            val stillReferenced = cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "ItemInteractionResult" } ||
                cu.findAll(NameExpr::class.java).any { it.nameAsString == "ItemInteractionResult" }
            if (!stillReferenced) {
                cu.imports.removeIf { !it.isStatic && it.nameAsString == ITEM_INTERACTION_RESULT }
            }
        }

        // 6. MC 26.1.2 RegistryAccess / Registry / ResourceKey API migrations (atomic Phase A -> Phase B swap!)
        val pendingRegistryRenames = mutableListOf<Pair<MethodCallExpr, String>>()
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val scope = mc.scope.orElse(null) ?: continue
            val scopeFqn = r.resolveExprType(scope)?.replace('$', '.')
            if (scopeFqn != null && r.isSubtypeOrEqual(scopeFqn, setOf(REGISTRY_ACCESS))) {
                when (mc.nameAsString) {
                    "registryOrThrow" -> if (mc.arguments.size == 1) pendingRegistryRenames.add(mc to "lookupOrThrow")
                    "registry" -> if (mc.arguments.size == 1) pendingRegistryRenames.add(mc to "lookup")
                }
            } else if (scopeFqn != null && r.isSubtypeOrEqual(scopeFqn, setOf(REGISTRY))) {
                when (mc.nameAsString) {
                    "get" -> if (mc.arguments.size == 1) {
                        val argType = r.resolveExprType(mc.getArgument(0))?.replace('$', '.')
                        if (argType in setOf(RESOURCE_LOCATION, IDENTIFIER, RESOURCE_KEY)) {
                            pendingRegistryRenames.add(mc to "getValue")
                        }
                    }
                    "getOrThrow" -> if (mc.arguments.size == 1) {
                        val argType = r.resolveExprType(mc.getArgument(0))?.replace('$', '.')
                        if (argType == RESOURCE_KEY) pendingRegistryRenames.add(mc to "getValueOrThrow")
                    }
                    "getHolder" -> if (mc.arguments.size == 1) pendingRegistryRenames.add(mc to "get")
                    "getHolderOrThrow" -> if (mc.arguments.size == 1) pendingRegistryRenames.add(mc to "getOrThrow")
                    "getTagNames" -> if (mc.arguments.isEmpty()) pendingRegistryRenames.add(mc to "listTagIds")
                    "holders" -> if (mc.arguments.isEmpty()) pendingRegistryRenames.add(mc to "listElements")
                }
            } else if (mc.nameAsString == "location" && mc.arguments.isEmpty()) {
                val isResourceKey = scopeFqn == RESOURCE_KEY ||
                    (scope is MethodCallExpr && scope.nameAsString == "getKey" && scope.arguments.isEmpty() &&
                        isMapEntryOfResourceKey(scope.scope.orElse(null), cu))
                if (isResourceKey) {
                    pendingRegistryRenames.add(mc to "identifier")
                }
            }
        }
        for ((mc, newName) in pendingRegistryRenames) {
            mc.setName(newName)
            hitRules.add("fabric.h2.registry-api")
        }

        // 7. MC 26.1.2 Server / Entity / PlayerList / RespawnData / SectionPos migrations
        // 7a. @Mixin(ServerPlayer.class) @Shadow ServerLevel serverLevel() -> level()
        for (td in cu.findAll(TypeDeclaration::class.java)) {
            if (SERVER_PLAYER !in r.resolveMixinTargets(td)) continue
            for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                if (md.nameAsString == "serverLevel" && md.parameters.isEmpty() &&
                    md.annotations.any { it.nameAsString.substringAfterLast('.') == "Shadow" }
                ) {
                    md.setName("level")
                    hitRules.add("fabric.h2.server-and-player-api")
                }
            }
        }
        // 7b. Inventory.items / Inventory.selected private fields in MC 26.1.2 -> getNonEquipmentItems() / getSelectedSlot() / setSelectedSlot(int)
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString !in setOf("items", "selected")) continue
            val scopeFqn = r.resolveExprType(fa.scope)?.replace('$', '.') ?: continue
            if (scopeFqn != INVENTORY) continue
            val parent = fa.parentNode.orElse(null)
            if (fa.nameAsString == "items") {
                if (parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === fa) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h2.player-inventory-api",
                            file,
                            fa.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] Inventory.items became private final in MC 26.1.2; cannot rewrite assignment to getNonEquipmentItems(): $parent",
                        )
                    )
                } else {
                    fa.replace(MethodCallExpr(fa.scope.clone(), "getNonEquipmentItems"))
                    hitRules.add("fabric.h2.player-inventory-api")
                }
            } else {
                // Inventory.selected
                when {
                    parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === fa -> {
                        if (parent.operator == com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN &&
                            parent.parentNode.orElse(null) is ExpressionStmt
                        ) {
                            parent.replace(MethodCallExpr(fa.scope.clone(), "setSelectedSlot", NodeList(parent.value.clone())))
                            hitRules.add("fabric.h2.player-inventory-api")
                        } else {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h2.player-inventory-api",
                                    file,
                                    fa.begin.map { it.line }.orElse(1),
                                    "[EVALUATION_ORDER_UNSAFE] Inventory.selected became private in MC 26.1.2; compound or expression-valued assignment cannot be rewritten losslessly to setSelectedSlot(): $parent",
                                )
                            )
                        }
                    }
                    parent is UnaryExpr && parent.operator in setOf(
                        UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_INCREMENT,
                        UnaryExpr.Operator.PREFIX_DECREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT,
                    ) -> {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h2.player-inventory-api",
                                file,
                                fa.begin.map { it.line }.orElse(1),
                                "[EVALUATION_ORDER_UNSAFE] Inventory.selected became private in MC 26.1.2; increment/decrement cannot be rewritten losslessly without double-evaluating receiver: $parent",
                            )
                        )
                    }
                    else -> {
                        fa.replace(MethodCallExpr(fa.scope.clone(), "getSelectedSlot"))
                        hitRules.add("fabric.h2.player-inventory-api")
                    }
                }
            }
        }
        // 7c. new DynamicTexture(NativeImage) -> new DynamicTexture(() -> "modporter_dynamic", NativeImage)
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.arguments.size != 1) continue
            val tFqn = r.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
            if (tFqn == DYNAMIC_TEXTURE) {
                oce.setArguments(NodeList(parseExpr("() -> \"modporter_dynamic\""), oce.getArgument(0).clone()))
                hitRules.add("fabric.h2.resource-and-texture-api")
            }
        }
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val scope = mc.scope.orElse(null)
            val scopeFqn = if (scope != null) r.resolveExprType(scope)?.replace('$', '.') else {
                mc.findAncestor(TypeDeclaration::class.java).orElse(null)?.let { td ->
                    r.resolveMixinTargets(td).firstOrNull() ?: r.resolveTypeName(td.nameAsString, td)
                }
            }
            if (scopeFqn == null) continue
            when (mc.nameAsString) {
                "getServer" -> if (mc.arguments.isEmpty() && r.isSubtypeOrEqual(scopeFqn, setOf(ENTITY))) {
                    val recv = scope?.clone() ?: com.github.javaparser.ast.expr.ThisExpr()
                    mc.replace(MethodCallExpr(MethodCallExpr(recv, "level"), "getServer"))
                    hitRules.add("fabric.h2.server-and-player-api")
                }
                "serverLevel" -> if (mc.arguments.isEmpty() && r.isSubtypeOrEqual(scopeFqn, setOf(SERVER_PLAYER))) {
                    mc.setName("level")
                    hitRules.add("fabric.h2.server-and-player-api")
                }
                "isOp", "op", "deop" -> if (mc.arguments.size == 1 && r.isSubtypeOrEqual(scopeFqn, setOf(PLAYER_LIST))) {
                    val arg0 = mc.getArgument(0)
                    val argType = r.resolveExprType(arg0)?.replace('$', '.')
                    val looksLikeProfile = argType == GAME_PROFILE ||
                        (arg0 is MethodCallExpr && arg0.nameAsString == "getGameProfile" && arg0.arguments.isEmpty())
                    if (looksLikeProfile) {
                        mc.setArgument(0, parseExpr("new net.minecraft.server.players.NameAndId(${arg0.clone()})"))
                        hitRules.add("fabric.h2.server-and-player-api")
                    }
                }
                "getSharedSpawnPos" -> if (mc.arguments.isEmpty() && r.isSubtypeOrEqual(scopeFqn, setOf(LEVEL))) {
                    val recv = scope?.clone() ?: com.github.javaparser.ast.expr.ThisExpr()
                    mc.replace(MethodCallExpr(MethodCallExpr(recv, "getRespawnData"), "pos"))
                    hitRules.add("fabric.h2.server-and-player-api")
                }
                "getDayTime" -> if (mc.arguments.isEmpty() && r.isSubtypeOrEqual(scopeFqn, setOf(LEVEL))) {
                    mc.setName("getOverworldClockTime")
                    hitRules.add("fabric.h2.server-and-player-api")
                }
                "getSpawnPos" -> if (mc.arguments.isEmpty() && r.isSubtypeOrEqual(scopeFqn, setOf(LEVEL_DATA))) {
                    val recv = scope?.clone() ?: com.github.javaparser.ast.expr.ThisExpr()
                    mc.replace(MethodCallExpr(MethodCallExpr(recv, "getRespawnData"), "pos"))
                    hitRules.add("fabric.h2.server-and-player-api")
                }
                "getSpawnAngle" -> if (mc.arguments.isEmpty() && r.isSubtypeOrEqual(scopeFqn, setOf(LEVEL_DATA))) {
                    val recv = scope?.clone() ?: com.github.javaparser.ast.expr.ThisExpr()
                    mc.replace(MethodCallExpr(MethodCallExpr(recv, "getRespawnData"), "yaw"))
                    hitRules.add("fabric.h2.server-and-player-api")
                }
                "isRaining", "isThundering" -> if (mc.arguments.isEmpty() && r.isSubtypeOrEqual(scopeFqn, setOf(LEVEL_DATA))) {
                    val dataCall = scope as? MethodCallExpr
                    val levelExpr = if (dataCall != null && dataCall.nameAsString == "getLevelData" && dataCall.arguments.isEmpty()) {
                        dataCall.scope.orElse(null)
                    } else null
                    val levelFqn = levelExpr?.let { r.resolveExprType(it)?.replace('$', '.') }
                    if (levelExpr != null && levelFqn != null && r.isSubtypeOrEqual(levelFqn, setOf(LEVEL))) {
                        mc.setScope(levelExpr)
                        hitRules.add("fabric.h2.server-and-player-api")
                    } else {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h2.server-and-player-api",
                                file,
                                mc.begin.map { it.line }.orElse(1),
                                "[MISSING_TARGET_SDK] LevelData.${mc.nameAsString}() was removed in MC 26.1.2; lossless rewrite requires direct Level.getLevelData().${mc.nameAsString}() receiver: $mc",
                            )
                        )
                    }
                }
                "getLocation" -> if (mc.arguments.isEmpty()) {
                    if (r.isSubtypeOrEqual(scopeFqn, setOf(SOUND_INSTANCE))) {
                        mc.setName("getIdentifier")
                        hitRules.add("fabric.h2.sound-and-packet-api")
                    } else if (scopeFqn == SOUND_EVENT) {
                        mc.setName("location")
                        hitRules.add("fabric.h2.sound-and-packet-api")
                    }
                }
                "tell" -> if (mc.arguments.size == 1 && r.isSubtypeOrEqual(scopeFqn, setOf(BLOCKABLE_EVENT_LOOP))) {
                    mc.setName("execute")
                    hitRules.add("fabric.h2.server-and-player-api")
                }
                "shouldSwing" -> if (mc.arguments.isEmpty() && r.isSubtypeOrEqual(scopeFqn, setOf(INTERACTION_RESULT))) {
                    val recv = scope?.clone() ?: com.github.javaparser.ast.expr.ThisExpr()
                    onNeedLegacyEntityQueries()
                    val helperRef = if (r.isSimpleNameSafeAt(mc, "LegacyEntityAndServerQueries", legacyEntityQueriesFqn, willImportTarget = true, allowVarCollision = false)) {
                        ensureImport(cu, legacyEntityQueriesFqn)
                        "LegacyEntityAndServerQueries"
                    } else {
                        legacyEntityQueriesFqn
                    }
                    mc.replace(parseExpr("$helperRef.shouldSwing($recv)"))
                    hitRules.add("fabric.h2.item-use-interaction-result")
                }
                "getXa", "getYa", "getZa" -> if (mc.arguments.isEmpty() && scopeFqn == ENTITY_MOTION_PACKET) {
                    val recv = scope?.clone() ?: com.github.javaparser.ast.expr.ThisExpr()
                    val axis = when (mc.nameAsString) {
                        "getXa" -> "x"
                        "getYa" -> "y"
                        else -> "z"
                    }
                    mc.replace(MethodCallExpr(MethodCallExpr(recv, "movement"), axis))
                    hitRules.add("fabric.h2.sound-and-packet-api")
                }
                "withUnderline" -> if (mc.arguments.size == 1 && scopeFqn == STYLE) {
                    mc.setName("withUnderlined")
                    hitRules.add("fabric.h2.chat-events-api")
                }
                "withFont" -> if (mc.arguments.size == 1 && scopeFqn == STYLE) {
                    val arg0 = mc.getArgument(0)
                    val argType = r.resolveExprType(arg0)?.replace('$', '.')
                    if (argType in setOf(RESOURCE_LOCATION, IDENTIFIER)) {
                        val fontRef = if (r.isSimpleNameSafeAt(mc, "FontDescription", FONT_DESCRIPTION, willImportTarget = true, allowVarCollision = false)) {
                            ensureImport(cu, FONT_DESCRIPTION)
                            "FontDescription"
                        } else {
                            FONT_DESCRIPTION
                        }
                        mc.setArgument(0, parseExpr("new $fontRef.Resource(${arg0.clone()})"))
                        hitRules.add("fabric.h2.chat-events-api")
                    }
                }
                "getInputStream" -> if (mc.arguments.isEmpty() && scopeFqn == PACK_RESOURCE) {
                    mc.setName("open")
                    hitRules.add("fabric.h2.resource-and-texture-api")
                }
                "moveTo" -> if (mc.arguments.size in setOf(1, 3, 5) && r.isSubtypeOrEqual(scopeFqn, setOf(ENTITY))) {
                    mc.setName("snapTo")
                    hitRules.add("fabric.h2.server-and-player-api")
                }
                "absMoveTo" -> if (mc.arguments.size in setOf(3, 5) && r.isSubtypeOrEqual(scopeFqn, setOf(ENTITY))) {
                    mc.setName("absSnapTo")
                    hitRules.add("fabric.h2.server-and-player-api")
                }
                "absRotateTo" -> if (mc.arguments.size == 2 && r.isSubtypeOrEqual(scopeFqn, setOf(ENTITY))) {
                    mc.setName("absSnapRotationTo")
                    hitRules.add("fabric.h2.server-and-player-api")
                }
                "getSectionCoord" -> if (mc.arguments.size == 1 && scopeFqn == SECTION_POS) {
                    mc.setName("blockToSectionCoord")
                    hitRules.add("fabric.h2.server-and-player-api")
                }
                "readResourceLocation" -> if (mc.arguments.isEmpty() && r.isSubtypeOrEqual(scopeFqn, setOf(FRIENDLY_BYTE_BUF))) {
                    mc.setName("readIdentifier")
                    hitRules.add("fabric.h2.resource-location-to-identifier")
                }
                "writeResourceLocation" -> if (mc.arguments.size == 1 && r.isSubtypeOrEqual(scopeFqn, setOf(FRIENDLY_BYTE_BUF))) {
                    mc.setName("writeIdentifier")
                    hitRules.add("fabric.h2.resource-location-to-identifier")
                }
                "getCommandSenderWorld" -> if (mc.arguments.isEmpty() && r.isSubtypeOrEqual(scopeFqn, setOf(ENTITY))) {
                    mc.setName("level")
                    hitRules.add("fabric.h2.server-and-player-api")
                }
                "getToasts" -> if (mc.arguments.isEmpty() && scopeFqn == "net.minecraft.client.Minecraft") {
                    mc.setName("getToastManager")
                    hitRules.add("fabric.h2.mc-class-moves")
                }
                "getId" -> if (mc.arguments.isEmpty() && scopeFqn == GAME_PROFILE) {
                    mc.setName("id")
                    hitRules.add("fabric.h2.game-profile-record")
                } else if (mc.arguments.isEmpty() && scopeFqn == ENTITY_MOTION_PACKET) {
                    mc.setName("id")
                    hitRules.add("fabric.h2.sound-and-packet-api")
                }
                "getName" -> if (mc.arguments.isEmpty() && scopeFqn == GAME_PROFILE) {
                    mc.setName("name")
                    hitRules.add("fabric.h2.game-profile-record")
                }
                "getProperties" -> if (mc.arguments.isEmpty() && scopeFqn == GAME_PROFILE) {
                    mc.setName("properties")
                    hitRules.add("fabric.h2.game-profile-record")
                }
                "isComplete", "isLegacy" -> if (mc.arguments.isEmpty() && scopeFqn == GAME_PROFILE) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h2.game-profile-record",
                            file,
                            mc.begin.map { it.line }.orElse(1),
                            "[MISSING_TARGET_SDK] Authlib 7 GameProfile became a record in MC 26.1.2 and removed ${mc.nameAsString}(): $mc",
                        )
                    )
                }
                "handleInventoryMouseClick" -> if (mc.arguments.size == 5 && r.isSubtypeOrEqual(scopeFqn, setOf(MULTI_PLAYER_GAME_MODE))) {
                    mc.setName("handleContainerInput")
                    hitRules.add("fabric.h2.server-and-player-api")
                }
                "getProfession", "getType" -> if (mc.arguments.isEmpty() && r.isSubtypeOrEqual(scopeFqn, VILLAGER_DATA_TYPES)) {
                    // The constructor now consumes the holders themselves. A value read
                    // anywhere else (including another constructor) still needs value().
                    val isType = mc.nameAsString == "getType"
                    var arg: Expression = mc
                    while (arg.parentNode.orElse(null) is EnclosedExpr) arg = arg.parentNode.get() as EnclosedExpr
                    val ctor = arg.parentNode.orElse(null) as? ObjectCreationExpr
                    val wantsHolder = ctor != null && ctor.arguments.size == 3 &&
                        ctor.getArgument(if (isType) 0 else 1) === arg &&
                        r.resolveTypeFqn(ctor.type)?.replace('$', '.') in VILLAGER_DATA_TYPES
                    mc.setName(if (isType) "type" else "profession")
                    if (!wantsHolder) mc.replace(MethodCallExpr(mc.clone(), "value"))
                    hitRules.add("fabric.h2.villager-data-api")
                }
                "getLevel" -> if (mc.arguments.isEmpty() && r.isSubtypeOrEqual(scopeFqn, VILLAGER_DATA_TYPES)) {
                    mc.setName("level")
                    hitRules.add("fabric.h2.villager-data-api")
                }
                "hasPermission" -> if (mc.arguments.size == 1 && r.isSubtypeOrEqual(scopeFqn, setOf(COMMAND_SOURCE_STACK, SHARED_SUGGESTION_PROVIDER))) {
                    val recv = scope?.clone() ?: com.github.javaparser.ast.expr.ThisExpr()
                    val arg0 = unwrap(mc.getArgument(0))
                    val intLit = (arg0 as? com.github.javaparser.ast.expr.IntegerLiteralExpr)?.asNumber()?.toInt()
                    val permConst = when (intLit) {
                        1 -> "net.minecraft.server.permissions.Permissions.COMMANDS_MODERATOR"
                        2 -> "net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER"
                        3 -> "net.minecraft.server.permissions.Permissions.COMMANDS_ADMIN"
                        4 -> "net.minecraft.server.permissions.Permissions.COMMANDS_OWNER"
                        else -> null
                    }
                    if (permConst != null) {
                        mc.replace(parseExpr("($recv).permissions().hasPermission($permConst)"))
                    } else {
                        onNeedLegacyEntityQueries()
                        val helperRef = if (r.isSimpleNameSafeAt(mc, "LegacyEntityAndServerQueries", legacyEntityQueriesFqn, willImportTarget = true, allowVarCollision = false)) {
                            ensureImport(cu, legacyEntityQueriesFqn)
                            "LegacyEntityAndServerQueries"
                        } else {
                            legacyEntityQueriesFqn
                        }
                        mc.replace(parseExpr("$helperRef.hasPermission($recv, ${mc.getArgument(0).clone()})"))
                    }
                    hitRules.add("fabric.h2.server-and-player-api")
                }
                "isInWaterRainOrBubble", "isInWaterOrBubble" -> if (mc.arguments.isEmpty() && r.isSubtypeOrEqual(scopeFqn, setOf(ENTITY))) {
                    val recv = scope?.clone() ?: com.github.javaparser.ast.expr.ThisExpr()
                    onNeedLegacyEntityQueries()
                    val helperRef = if (r.isSimpleNameSafeAt(mc, "LegacyEntityAndServerQueries", legacyEntityQueriesFqn, willImportTarget = true, allowVarCollision = false)) {
                        ensureImport(cu, legacyEntityQueriesFqn)
                        "LegacyEntityAndServerQueries"
                    } else {
                        legacyEntityQueriesFqn
                    }
                    mc.replace(parseExpr("$helperRef.${mc.nameAsString}($recv)"))
                    hitRules.add("fabric.h2.server-and-player-api")
                }
                "changeDimension" -> if (mc.arguments.size == 1 && r.isSubtypeOrEqual(scopeFqn, setOf(ENTITY))) {
                    mc.setName("teleport")
                    hitRules.add("fabric.h2.server-and-player-api")
                }
                "playNotifySound" -> if (mc.arguments.size == 4 && r.isSubtypeOrEqual(scopeFqn, setOf(SERVER_PLAYER))) {
                    val recv = scope?.clone() ?: com.github.javaparser.ast.expr.ThisExpr()
                    onNeedLegacyEntityQueries()
                    val helperRef = if (r.isSimpleNameSafeAt(mc, "LegacyEntityAndServerQueries", legacyEntityQueriesFqn, willImportTarget = true, allowVarCollision = false)) {
                        ensureImport(cu, legacyEntityQueriesFqn)
                        "LegacyEntityAndServerQueries"
                    } else {
                        legacyEntityQueriesFqn
                    }
                    val a0 = mc.getArgument(0).clone()
                    val a1 = mc.getArgument(1).clone()
                    val a2 = mc.getArgument(2).clone()
                    val a3 = mc.getArgument(3).clone()
                    mc.replace(parseExpr("$helperRef.playNotifySound($recv, $a0, $a1, $a2, $a3)"))
                    hitRules.add("fabric.h2.server-and-player-api")
                }
                "save" -> if (mc.arguments.isEmpty() && r.isSubtypeOrEqual(scopeFqn, setOf(DIMENSION_DATA_STORAGE, SAVED_DATA_STORAGE))) {
                    mc.setName("saveAndJoin")
                    hitRules.add("fabric.h2.saved-data-type")
                }
                "getProfileCache" -> if (mc.arguments.isEmpty() && r.isSubtypeOrEqual(scopeFqn, setOf(SERVER))) {
                    val recv = scope?.clone() ?: com.github.javaparser.ast.expr.ThisExpr()
                    val parentNode = mc.parentNode.orElse(null)
                    val isNullCheck = parentNode is com.github.javaparser.ast.expr.BinaryExpr &&
                        parentNode.operator in setOf(
                            com.github.javaparser.ast.expr.BinaryExpr.Operator.EQUALS,
                            com.github.javaparser.ast.expr.BinaryExpr.Operator.NOT_EQUALS,
                        ) &&
                        (parentNode.left is com.github.javaparser.ast.expr.NullLiteralExpr ||
                            parentNode.right is com.github.javaparser.ast.expr.NullLiteralExpr)
                    if (isNullCheck) {
                        mc.replace(MethodCallExpr(MethodCallExpr(recv, "services"), "nameToIdCache"))
                        hitRules.add("fabric.h2.server-and-player-api")
                        continue
                    }
                    val parentGet = parentNode as? MethodCallExpr
                    val optCall = if (parentGet != null && parentGet.scope.orElse(null) === mc &&
                        parentGet.nameAsString == "get" && parentGet.arguments.size == 1
                    ) {
                        parentGet.parentNode.orElse(null) as? MethodCallExpr
                    } else null
                    val lam = if (optCall != null && optCall.scope.orElse(null) === parentGet &&
                        optCall.nameAsString in setOf("ifPresent", "map", "flatMap") &&
                        optCall.arguments.size == 1
                    ) {
                        optCall.getArgument(0) as? com.github.javaparser.ast.expr.LambdaExpr
                    } else null
                    val pName = lam?.parameters?.singleOrNull()?.nameAsString
                    if (lam == null || pName == null) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h2.server-and-player-api",
                                file,
                                mc.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] MinecraftServer.getProfileCache() became services().nameToIdCache() returning UserNameToIdResolver/Optional<NameAndId> in 26.1.2; only .get(arg).{ifPresent|map|flatMap}(p -> ...) accessing id/name is lossless: $mc",
                            )
                        )
                        continue
                    }
                    fun isShadowedInLambda(ne: NameExpr): Boolean {
                        var cur: Node? = ne.parentNode.orElse(null)
                        while (cur != null && cur !== lam) {
                            if (cur is com.github.javaparser.ast.expr.LambdaExpr &&
                                cur.parameters.any { it.nameAsString == pName }
                            ) return true
                            if (cur is com.github.javaparser.ast.stmt.BlockStmt) {
                                var childInBlock: Node? = ne
                                while (childInBlock != null && childInBlock.parentNode.orElse(null) !== cur) {
                                    childInBlock = childInBlock.parentNode.orElse(null)
                                }
                                for (st in cur.statements) {
                                    if (st === childInBlock) break
                                    if (st is ExpressionStmt) {
                                        val vde = st.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr
                                        if (vde != null && vde.variables.any { it.nameAsString == pName }) return true
                                    }
                                }
                            }
                            cur = cur.parentNode.orElse(null)
                        }
                        return false
                    }
                    val pRefs = lam.body.findAll(NameExpr::class.java).filter { it.nameAsString == pName && !isShadowedInLambda(it) }
                    var unsupported = false
                    for (ne in pRefs) {
                        val parent = ne.parentNode.orElse(null)
                        if (parent is MethodCallExpr && parent.scope.orElse(null) === ne && parent.arguments.isEmpty()) {
                            when (parent.nameAsString) {
                                "getId", "id", "getName", "name", "equals", "hashCode", "toString" -> {}
                                else -> {
                                    unsupported = true
                                    refusals.add(
                                        RuleRefusal(
                                            "fabric.h2.server-and-player-api",
                                            file,
                                            parent.begin.map { it.line }.orElse(1),
                                            "[NON_LOSSLESS_FEATURE] MinecraftServer.services().nameToIdCache().get(...) returns Optional<NameAndId> in 26.1.2 (only id()/name() exist); unsupported GameProfile member '${parent.nameAsString}': $parent",
                                        )
                                    )
                                }
                            }
                        } else {
                            unsupported = true
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h2.server-and-player-api",
                                    file,
                                    ne.begin.map { it.line }.orElse(1),
                                    "[NON_LOSSLESS_FEATURE] MinecraftServer.services().nameToIdCache().get(...) yields NameAndId instead of GameProfile in 26.1.2; lambda parameter '$pName' escapes or is used as GameProfile: ${parent ?: ne}",
                                )
                            )
                        }
                    }
                    if (unsupported) continue
                    for (ne in pRefs) {
                        val parent = ne.parentNode.orElse(null) as? MethodCallExpr ?: continue
                        if (parent.nameAsString == "getId") parent.setName("id")
                        else if (parent.nameAsString == "getName") parent.setName("name")
                    }
                    mc.replace(MethodCallExpr(MethodCallExpr(recv, "services"), "nameToIdCache"))
                    hitRules.add("fabric.h2.server-and-player-api")
                }
                "displayClientMessage" -> if (mc.arguments.size == 2 && r.isSubtypeOrEqual(scopeFqn, setOf(PLAYER))) {
                    if (r.isSubtypeOrEqual(scopeFqn, setOf(SERVER_PLAYER))) {
                        // Verified via 1.21.1 ServerPlayer.displayClientMessage(Component, boolean) -> sendSystemMessage(Component, boolean)
                        mc.setName("sendSystemMessage")
                        hitRules.add("fabric.h2.server-and-player-api")
                    } else {
                        val overlayArg = unwrap(mc.getArgument(1))
                        if (overlayArg is BooleanLiteralExpr) {
                            mc.setName(if (overlayArg.value) "sendOverlayMessage" else "sendSystemMessage")
                            mc.arguments.removeAt(1)
                            hitRules.add("fabric.h2.server-and-player-api")
                        } else {
                            val recv = scope?.clone() ?: com.github.javaparser.ast.expr.ThisExpr()
                            val a0 = mc.getArgument(0).clone()
                            val a1 = mc.getArgument(1).clone()
                            val helperSimple = legacyEntityQueriesFqn.substringAfterLast('.')
                            val helperRef = if (r.isSimpleNameSafeAt(mc, helperSimple, legacyEntityQueriesFqn, willImportTarget = true, allowVarCollision = false)) {
                                ensureImport(cu, legacyEntityQueriesFqn)
                                helperSimple
                            } else {
                                legacyEntityQueriesFqn
                            }
                            onNeedLegacyEntityQueries()
                            mc.replace(parseExpr("$helperRef.displayClientMessage($recv, $a0, $a1)"))
                            hitRules.add("fabric.h2.server-and-player-api")
                        }
                    }
                }
                "updateTrades" -> if (mc.arguments.isEmpty() && r.isSubtypeOrEqual(scopeFqn, setOf("net.minecraft.world.entity.npc.AbstractVillager", "net.minecraft.world.entity.npc.villager.AbstractVillager"))) {
                    val exprStmt = mc.parentNode.orElse(null) as? ExpressionStmt
                    val pureScope = scope == null || scope is com.github.javaparser.ast.expr.ThisExpr ||
                        scope is NameExpr ||
                        (scope is FieldAccessExpr && (scope.scope is com.github.javaparser.ast.expr.ThisExpr || scope.scope is NameExpr))
                    if (exprStmt != null && pureScope) {
                        val recv = scope?.clone() ?: com.github.javaparser.ast.expr.ThisExpr()
                        val slFqn = "net.minecraft.server.level.ServerLevel"
                        val slRef = if (r.isSimpleNameSafeAt(mc, "ServerLevel", slFqn, willImportTarget = true, allowVarCollision = true)) {
                            ensureImport(cu, slFqn)
                            "ServerLevel"
                        } else {
                            slFqn
                        }
                        val slVar = "modporter\$sl"
                        val ifStmt = parser.parseStatement("if ($recv.level() instanceof $slRef $slVar) { $recv.updateTrades($slVar); }")
                            .result.orElseThrow { IllegalStateException("Failed to parse updateTrades statement") }
                        exprStmt.replace(ifStmt)
                        hitRules.add("fabric.h2.villager-data-api")
                    } else {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h2.villager-data-api",
                                file,
                                mc.begin.map { it.line }.orElse(1),
                                "[EVALUATION_ORDER_UNSAFE] AbstractVillager.updateTrades() requires ServerLevel in 26.1.2; receiver has side effects or call is not a standalone statement: $mc",
                            )
                        )
                    }
                }
                "teleport" -> if (mc.arguments.size == 6 && r.isSubtypeOrEqual(scopeFqn, setOf(SERVER_GAME_PACKET_LISTENER))) {
                    val relArg = mc.getArgument(5)
                    if (isProvenEmptySetExpr(relArg)) {
                        mc.arguments.removeAt(5)
                        hitRules.add("fabric.h2.server-and-player-api")
                    } else {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h2.server-and-player-api",
                                file,
                                mc.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] ServerGamePacketListenerImpl.teleport(x,y,z,yRot,xRot,Set<RelativeMovement>) with non-empty relative set requires PositionMoveRotation + Set<Relative> in 26.1.2: $mc",
                            )
                        )
                    }
                }
                "addParticle" -> if (mc.arguments.size == 8 && r.isSubtypeOrEqual(scopeFqn, setOf(LEVEL))) {
                    val arg1Type = r.resolveExprType(mc.getArgument(1))
                    if (arg1Type == "boolean" || arg1Type == "java.lang.Boolean") {
                        mc.arguments.add(2, BooleanLiteralExpr(false))
                        hitRules.add("fabric.h2.level-random-and-particles")
                    }
                }
            }
        }

        // 8. Fabric API 26.1.2 lifecycle tick event constant renames (WORLD_TICK -> LEVEL_TICK)
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString != "START_WORLD_TICK" && fa.nameAsString != "END_WORLD_TICK") continue
            val ownerFqn = r.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
            if (ownerFqn == CLIENT_TICK_EVENTS || ownerFqn == SERVER_TICK_EVENTS) {
                fa.setName(if (fa.nameAsString == "START_WORLD_TICK") "START_LEVEL_TICK" else "END_LEVEL_TICK")
                hitRules.add("fabric.h2.fabric-lifecycle-events")
            }
        }

        // 9. Level.random (became protected in 26.1.2) -> level.getRandom()
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString != "random") continue
            val scopeFqn = r.resolveExprType(fa.scope) ?: continue
            if (!r.isSubtypeOrEqual(scopeFqn, setOf(LEVEL))) continue
            val parent = fa.parentNode.orElse(null)
            if (parent is AssignExpr && parent.target === fa) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h2.level-random-and-particles",
                        file,
                        fa.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] Level.random is protected final in 26.1.2 and cannot be assigned: $parent",
                    )
                )
                continue
            }
            fa.replace(MethodCallExpr(fa.scope.clone(), "getRandom"))
            hitRules.add("fabric.h2.level-random-and-particles")
        }

        // 10. new DustParticleOptions(Vector3f, float) -> LegacyRenderColors.dust(color, scale) (int RGB in 26.1.2)
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.arguments.size != 2 || oce.anonymousClassBody.isPresent) continue
            val typeFqn = r.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
            if (typeFqn != DUST_PARTICLE_OPTIONS) continue
            val arg0Type = r.resolveExprType(oce.getArgument(0))?.replace('$', '.') ?: continue
            if (arg0Type != VECTOR3F) continue
            onNeedLegacyRenderColors()
            val helperRef = if (r.isSimpleNameSafeAt(oce, "LegacyRenderColors", legacyRenderColorsFqn, willImportTarget = true, allowVarCollision = false)) {
                ensureImport(cu, legacyRenderColorsFqn)
                "LegacyRenderColors"
            } else {
                legacyRenderColorsFqn
            }
            oce.replace(parseExpr("$helperRef.dust(${oce.getArgument(0).clone()}, ${oce.getArgument(1).clone()})"))
            hitRules.add("fabric.h2.level-random-and-particles")
        }

        // 11. Remove strictly unused imports from removed MC 1.21.1 transitive dep org.apache.commons.logging.*
        for (imp in cu.imports.toList()) {
            if (imp.isStatic || imp.isAsterisk) continue
            val fqn = imp.nameAsString
            if (!fqn.startsWith("org.apache.commons.logging.")) continue
            val simple = fqn.substringAfterLast('.')
            val usedInAst = cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simple } ||
                cu.findAll(NameExpr::class.java).any { it.nameAsString == simple }
            if (!usedInAst) {
                imp.remove()
                hitRules.add("fabric.h2.level-random-and-particles")
            }
        }

        // 12. MC 1.21.5+ / 26.1.2 CompoundTag & ListTag API migrations (Optional getters -> *Or/*OrEmpty, contains(k,t), getList(k,t))
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString != "TAG_ANY_NUMERIC") continue
            val owner = r.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
            if (owner == NBT_TAG) {
                fa.replace(parseExpr("99"))
                hitRules.add("fabric.h2.nbt-api")
            }
        }
        val compoundDefaults = mapOf(
            "getByte" to ("getByteOr" to "(byte) 0"),
            "getShort" to ("getShortOr" to "(short) 0"),
            "getInt" to ("getIntOr" to "0"),
            "getLong" to ("getLongOr" to "0L"),
            "getFloat" to ("getFloatOr" to "0.0F"),
            "getDouble" to ("getDoubleOr" to "0.0D"),
            "getBoolean" to ("getBooleanOr" to "false"),
            "getString" to ("getStringOr" to "\"\""),
        )
        val listDefaults = mapOf(
            "getShort" to ("getShortOr" to "(short) 0"),
            "getInt" to ("getIntOr" to "0"),
            "getFloat" to ("getFloatOr" to "0.0F"),
            "getDouble" to ("getDoubleOr" to "0.0D"),
            "getString" to ("getStringOr" to "\"\""),
        )
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val scope = mc.scope.orElse(null) ?: continue
            val scopeFqn = r.resolveExprType(scope)?.replace('$', '.') ?: continue
            if (scopeFqn == COMPOUND_TAG) {
                val mName = mc.nameAsString
                if (mc.arguments.size == 1 && mName in compoundDefaults) {
                    val (newName, defArg) = compoundDefaults.getValue(mName)
                    mc.setName(newName)
                    mc.addArgument(parseExpr(defArg))
                    hitRules.add("fabric.h2.nbt-api")
                } else if (mc.arguments.size == 1 && mName == "getCompound") {
                    mc.setName("getCompoundOrEmpty")
                    hitRules.add("fabric.h2.nbt-api")
                } else if (mc.arguments.isEmpty() && mName == "getAllKeys") {
                    mc.setName("keySet")
                    hitRules.add("fabric.h2.nbt-api")
                } else if (mc.arguments.size == 2 && (mName == "contains" || mName == "getList")) {
                    onNeedLegacyNbt()
                    val helperRef = if (r.isSimpleNameSafeAt(mc, "LegacyNbt", legacyNbtFqn, willImportTarget = true, allowVarCollision = false)) {
                        ensureImport(cu, legacyNbtFqn)
                        "LegacyNbt"
                    } else {
                        legacyNbtFqn
                    }
                    mc.replace(parseExpr("$helperRef.$mName(${scope.clone()}, ${mc.getArgument(0).clone()}, ${mc.getArgument(1).clone()})"))
                    hitRules.add("fabric.h2.nbt-api")
                }
            } else if (scopeFqn == LIST_TAG) {
                val mName = mc.nameAsString
                if (mc.arguments.size == 1 && mName in listDefaults) {
                    val (newName, defArg) = listDefaults.getValue(mName)
                    mc.setName(newName)
                    mc.addArgument(parseExpr(defArg))
                    hitRules.add("fabric.h2.nbt-api")
                } else if (mc.arguments.size == 1 && mName == "getCompound") {
                    mc.setName("getCompoundOrEmpty")
                    hitRules.add("fabric.h2.nbt-api")
                }
            }
        }

        // 13. Mixin @Inject CallbackInfoReturnable<ItemInteractionResult | InteractionResultHolder<...>> -> InteractionResult
        //     Lossless ONLY when the CIR parameter is never read or written in the handler body; otherwise fails closed!
        var hadMixinCirEdit = false
        for (td in cu.findAll(TypeDeclaration::class.java)) {
            if (r.resolveMixinTargets(td).isEmpty()) continue
            for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                if (md.annotations.none { it.nameAsString.substringAfterLast('.') == "Inject" }) continue
                for (param in md.parameters) {
                    val pType = param.type as? ClassOrInterfaceType ?: continue
                    if (pType.nameAsString != "CallbackInfoReturnable") continue
                    val typeArgs = pType.typeArguments.orElse(null) ?: continue
                    if (typeArgs.size != 1) continue
                    val innerFqn = r.resolveTypeFqn(typeArgs[0])?.replace('$', '.') ?: continue
                    if (innerFqn != ITEM_INTERACTION_RESULT && innerFqn != INTERACTION_RESULT_HOLDER) continue
                    val paramName = param.nameAsString
                    val body = md.body.orElse(null)
                    val isUsedInBody = body != null && body.findAll(NameExpr::class.java).any { it.nameAsString == paramName }
                    if (isUsedInBody) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h2.mixin-interaction-cir",
                                file,
                                param.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] Mixin @Inject handler reads/writes CallbackInfoReturnable parameter '$paramName' of removed 1.21.1 type '$innerFqn'; cannot rewrite usages to 26.1.2 InteractionResult losslessly.",
                            )
                        )
                        continue
                    }
                    val irRef = if (r.isSimpleNameSafeAt(param, "InteractionResult", INTERACTION_RESULT, willImportTarget = true, allowVarCollision = true)) {
                        ensureImport(cu, INTERACTION_RESULT)
                        "InteractionResult"
                    } else {
                        INTERACTION_RESULT
                    }
                    typeArgs[0] = parseType(irRef)
                    hadMixinCirEdit = true
                    hitRules.add("fabric.h2.mixin-interaction-cir")
                }
            }
        }
        if (hadMixinCirEdit) {
            for ((simple, fqn) in listOf("ItemInteractionResult" to ITEM_INTERACTION_RESULT, "InteractionResultHolder" to INTERACTION_RESULT_HOLDER)) {
                val stillRef = cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simple } ||
                    cu.findAll(NameExpr::class.java).any { it.nameAsString == simple }
                if (!stillRef) cu.imports.removeIf { !it.isStatic && it.nameAsString == fqn }
            }
        }

        // 14. net.minecraft.server.level.Ticket dropped its generic type parameter <T> in MC 1.21.5+ / 26.1.2
        for (cit in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            if (cit.typeArguments.isEmpty) continue
            val fqn = r.resolveTypeFqn(cit)?.replace('$', '.') ?: continue
            if (fqn == TICKET) {
                cit.removeTypeArguments()
                hitRules.add("fabric.h2.server-and-player-api")
            }
        }

        // 15. MC 1.21.1 SavedData / SavedData.Factory / DimensionDataStorage -> 26.1.2 SavedDataType via LegacySavedData & LegacySavedDataStorage
        val legacySavedDataFqn = "$legacySavedDataPkg.LegacySavedData"
        val legacySavedDataStorageFqn = "$legacySavedDataPkg.LegacySavedDataStorage"
        var hadSavedDataEdit = false
        for (cid in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
            if (cid.isInterface) continue
            for (ext in cid.extendedTypes.toList()) {
                val extFqn = r.resolveTypeFqn(ext)?.replace('$', '.') ?: continue
                if (extFqn == SAVED_DATA) {
                    onNeedSavedData()
                    val ref = if (r.isSimpleNameSafeAt(ext, "LegacySavedData", legacySavedDataFqn, willImportTarget = true, allowVarCollision = true)) {
                        ensureImport(cu, legacySavedDataFqn)
                        "LegacySavedData"
                    } else {
                        legacySavedDataFqn
                    }
                    ext.replace(parseType(ref) as ClassOrInterfaceType)
                    hadSavedDataEdit = true
                    hitRules.add("fabric.h2.saved-data-type")
                } else if (extFqn.startsWith("net.minecraft.") && r.isSubtypeOrEqual(extFqn, setOf(SAVED_DATA))) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h2.saved-data-type",
                            file,
                            ext.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] Project class '${cid.nameAsString}' extends vanilla SavedData subclass '$extFqn' whose 26.1.2 form is a codec-based SavedDataType; cannot migrate losslessly.",
                        )
                    )
                }
            }
        }
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            val typeFqn = r.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
            if (typeFqn == DIMENSION_DATA_STORAGE || typeFqn == SAVED_DATA_STORAGE) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h2.saved-data-type",
                        file,
                        oce.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] Direct construction of 1.21.1 DimensionDataStorage has no lossless 26.1.2 counterpart: $oce",
                    )
                )
            }
        }
        for (cit in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            if (cit.nameAsString != "Factory") continue
            val resolvedFqn = r.resolveTypeFqn(cit)?.replace('$', '.')
            val isSavedDataFactory = resolvedFqn == SAVED_DATA_FACTORY ||
                cit.scope.map { sc -> r.resolveTypeFqn(sc)?.replace('$', '.') == SAVED_DATA }.orElse(false)
            if (!isSavedDataFactory) continue
            onNeedSavedData()
            val ref = if (r.isSimpleNameSafeAt(cit, "LegacySavedData", legacySavedDataFqn, willImportTarget = true, allowVarCollision = true)) {
                ensureImport(cu, legacySavedDataFqn)
                "LegacySavedData"
            } else {
                legacySavedDataFqn
            }
            val typeArgsStr = cit.typeArguments.map { args ->
                if (args.isEmpty()) "<>" else "<${args.joinToString(", ")}>"
            }.orElse("")
            cit.replace(parseType("$ref.Factory$typeArgsStr") as ClassOrInterfaceType)
            hadSavedDataEdit = true
            hitRules.add("fabric.h2.saved-data-type")
        }
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val scope = mc.scope.orElse(null) ?: continue
            val scopeFqn = r.resolveExprType(scope)?.replace('$', '.') ?: continue
            if (scopeFqn == DIMENSION_DATA_STORAGE || scopeFqn == SAVED_DATA_STORAGE) {
                val mName = mc.nameAsString
                if (mName in setOf("computeIfAbsent", "get") && mc.arguments.size == 2) {
                    onNeedSavedData()
                    val helperRef = if (r.isSimpleNameSafeAt(mc, "LegacySavedDataStorage", legacySavedDataStorageFqn, willImportTarget = true, allowVarCollision = false)) {
                        ensureImport(cu, legacySavedDataStorageFqn)
                        "LegacySavedDataStorage"
                    } else {
                        legacySavedDataStorageFqn
                    }
                    mc.replace(parseExpr("$helperRef.$mName(${scope.clone()}, ${mc.getArgument(0).clone()}, ${mc.getArgument(1).clone()})"))
                    hadSavedDataEdit = true
                    hitRules.add("fabric.h2.saved-data-type")
                } else if (mName == "set" && mc.arguments.size == 2) {
                    val arg0Type = r.resolveExprType(mc.getArgument(0))?.replace('$', '.')
                    if (arg0Type != SAVED_DATA_TYPE) {
                        onNeedSavedData()
                        val helperRef = if (r.isSimpleNameSafeAt(mc, "LegacySavedDataStorage", legacySavedDataStorageFqn, willImportTarget = true, allowVarCollision = false)) {
                            ensureImport(cu, legacySavedDataStorageFqn)
                            "LegacySavedDataStorage"
                        } else {
                            legacySavedDataStorageFqn
                        }
                        mc.replace(parseExpr("$helperRef.set(${scope.clone()}, ${mc.getArgument(0).clone()}, ${mc.getArgument(1).clone()})"))
                        hadSavedDataEdit = true
                        hitRules.add("fabric.h2.saved-data-type")
                    }
                } else if (mName == "readTagFromDisk" && mc.arguments.size == 3) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h2.saved-data-type",
                            file,
                            mc.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] DimensionDataStorage.readTagFromDisk(String, DataFixTypes, int) changed to Path-based SavedDataStorage.readTagFromDisk in 26.1.2: $mc",
                        )
                    )
                }
            } else if (mc.nameAsString == "save" && mc.arguments.size == 2 && r.isSubtypeOrEqual(scopeFqn, setOf(SAVED_DATA))) {
                val arg0Type = r.resolveExprType(mc.getArgument(0))?.replace('$', '.')
                if (arg0Type == "java.io.File") {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h2.saved-data-type",
                            file,
                            mc.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] SavedData.save(File, HolderLookup.Provider) was removed in 26.1.2: $mc",
                        )
                    )
                }
            }
        }
        if (hadSavedDataEdit) {
            val stillSavedData = cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "SavedData" } ||
                cu.findAll(NameExpr::class.java).any { it.nameAsString == "SavedData" }
            if (!stillSavedData) {
                cu.imports.removeIf { !it.isStatic && it.nameAsString == SAVED_DATA }
            }
        }

        // 16. MC 1.21.2+ / 26.1.2 BlockBehaviour.Properties.noCollission() -> noCollision(),
        //     BlockBehaviour.getLootTable() (Optional in 26.1.2) -> .orElse(BuiltInLootTables.EMPTY),
        //     and ItemPredicate.Builder.of(...) -> of(BuiltInRegistries.ITEM, ...)
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val scope = mc.scope.orElse(null) ?: continue
            val scopeFqn = r.resolveExprType(scope)?.replace('$', '.')
            if (mc.nameAsString == "noCollission" && mc.arguments.isEmpty()) {
                val isBlockProps = scopeFqn == BLOCK_PROPS || isPropertiesExpr(scope, "BLOCK", r)
                if (isBlockProps) {
                    mc.setName("noCollision")
                    hitRules.add("fabric.h2.block-properties-api")
                }
            } else if (mc.nameAsString == "getLootTable" && mc.arguments.isEmpty() &&
                ((scopeFqn != null && r.isSubtypeOrEqual(scopeFqn, setOf(BLOCK, BLOCK_BEHAVIOUR))) ||
                    (scope is FieldAccessExpr && r.resolveStaticTypeExpr(scope.scope)?.replace('$', '.') == "net.minecraft.world.level.block.Blocks"))
            ) {
                val parent = mc.parentNode.orElse(null) as? MethodCallExpr
                val alreadyOptional = parent != null && parent.scope.orElse(null) === mc &&
                    parent.nameAsString in setOf("orElse", "orElseGet", "orElseThrow", "isPresent", "isEmpty", "map", "flatMap", "ifPresent")
                if (!alreadyOptional) {
                    mc.replace(parseExpr("(${mc.clone()}).orElse(net.minecraft.world.level.storage.loot.BuiltInLootTables.EMPTY)"))
                    hitRules.add("fabric.h2.loot-and-predicate-api")
                }
            } else if (mc.nameAsString == "of" && mc.arguments.isNotEmpty() &&
                scopeFqn in setOf(ITEM_PREDICATE_BUILDER_NEW, ITEM_PREDICATE_BUILDER_OLD)
            ) {
                val arg0 = mc.getArgument(0)
                val arg0Fqn = r.resolveExprType(arg0)?.replace('$', '.')
                val alreadyHasLookup = arg0Fqn != null && r.isSubtypeOrEqual(
                    arg0Fqn,
                    setOf("net.minecraft.core.HolderGetter", "net.minecraft.core.HolderLookup", REGISTRY),
                )
                if (!alreadyHasLookup && !arg0.toString().endsWith("BuiltInRegistries.ITEM")) {
                    mc.arguments.add(0, parseExpr("net.minecraft.core.registries.BuiltInRegistries.ITEM"))
                    hitRules.add("fabric.h2.loot-and-predicate-api")
                }
            }
        }

        // 17. Fabric API 26.1.2 removed BlockRenderLayerMap (MC 26.1.2 derives ChunkSectionLayer per quad from texture alpha).
        //     Lossless removal ONLY for cutout/cutoutMipped when EVERY project block PNG texture is proven strictly binary alpha
        //     (alpha == 0 or 255 for all texels). Any semi-transparent texel (1..254), missing block texture proof, or non-cutout
        //     layer (solid/translucent/dynamic) FAILS CLOSED with [NON_LOSSLESS_FEATURE].
        var hadBlockRenderLayerRemoval = false
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "putBlock" && mc.nameAsString != "putBlocks") continue
            val scope = mc.scope.orElse(null) ?: continue
            val isBlockRenderLayerMap = (scope is FieldAccessExpr && scope.nameAsString == "INSTANCE" &&
                r.resolveStaticTypeExpr(scope.scope)?.replace('$', '.') == BLOCK_RENDER_LAYER_MAP) ||
                r.resolveExprType(scope)?.replace('$', '.') == BLOCK_RENDER_LAYER_MAP
            if (!isBlockRenderLayerMap) continue

            val layerExpr = when {
                mc.nameAsString == "putBlock" && mc.arguments.size == 2 -> mc.getArgument(1)
                mc.nameAsString == "putBlocks" && mc.arguments.size >= 2 -> mc.getArgument(0)
                else -> null
            }
            val layerCall = layerExpr?.let { unwrap(it) } as? MethodCallExpr
            val layerScopeFqn = layerCall?.scope?.map { r.resolveStaticTypeExpr(it)?.replace('$', '.') }?.orElse(null)
            val isCutoutCall = layerCall != null && layerCall.arguments.isEmpty() &&
                layerCall.nameAsString in setOf("cutout", "cutoutMipped") &&
                layerScopeFqn in setOf(RENDER_TYPE_OLD, RENDER_TYPE_NEW)
            if (!isCutoutCall) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h2.block-render-layer-map",
                        file,
                        mc.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] Fabric 26.1.2 removed BlockRenderLayerMap (MC 26.1.2 derives ChunkSectionLayer from texture alpha); layer '$layerExpr' cannot be proven equivalent without a custom model hook: $mc",
                    )
                )
                continue
            }
            val stmt = mc.parentNode.orElse(null) as? ExpressionStmt
            if (stmt == null) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h2.block-render-layer-map",
                        file,
                        mc.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] BlockRenderLayerMap call is not a standalone statement: $mc",
                    )
                )
                continue
            }
            val proofErr = verifyAllBlockTexturesBinaryAlpha(resourceRoots)
            if (proofErr != null) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h2.block-render-layer-map",
                        file,
                        mc.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] Fabric 26.1.2 removed BlockRenderLayerMap (cutout derives from texture alpha); cannot prove lossless CUTOUT equivalence: $proofErr",
                    )
                )
                continue
            }
            val parentBlock = stmt.parentNode.orElse(null)
            if (parentBlock is com.github.javaparser.ast.stmt.BlockStmt) {
                parentBlock.statements.remove(stmt)
            } else {
                stmt.replace(com.github.javaparser.ast.stmt.BlockStmt())
            }
            hadBlockRenderLayerRemoval = true
            hitRules.add("fabric.h2.block-render-layer-map")
        }
        if (hadBlockRenderLayerRemoval) {
            for ((simple, fqn) in listOf(
                "BlockRenderLayerMap" to BLOCK_RENDER_LAYER_MAP,
                "RenderType" to RENDER_TYPE_OLD,
                "RenderType" to RENDER_TYPE_NEW,
            )) {
                val stillRef = cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simple } ||
                    cu.findAll(NameExpr::class.java).any { it.nameAsString == simple }
                if (!stillRef) cu.imports.removeIf { !it.isStatic && it.nameAsString == fqn }
            }
        }

        // 13. MC 26.1.2 sealed ClickEvent / HoverEvent record constructors (verified via ClickEvent / HoverEvent bytecode)
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            val typeFqn = r.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
            if (typeFqn == CLICK_EVENT && oce.arguments.size == 2) {
                val actionExpr = unwrap(oce.getArgument(0))
                val valExpr = oce.getArgument(1).clone()
                val actionConst = (actionExpr as? FieldAccessExpr)?.takeIf {
                    r.resolveStaticTypeExpr(it.scope)?.replace('$', '.') == "$CLICK_EVENT.Action"
                }?.nameAsString
                val cePrefix = if (oce.type.scope.isPresent) CLICK_EVENT else "ClickEvent"
                val replacement: Expression = when (actionConst) {
                    "RUN_COMMAND" -> parseExpr("new $cePrefix.RunCommand($valExpr)")
                    "SUGGEST_COMMAND" -> parseExpr("new $cePrefix.SuggestCommand($valExpr)")
                    "OPEN_FILE" -> parseExpr("new $cePrefix.OpenFile($valExpr)")
                    "COPY_TO_CLIPBOARD" -> parseExpr("new $cePrefix.CopyToClipboard($valExpr)")
                    "CHANGE_PAGE" -> parseExpr("new $cePrefix.ChangePage(Integer.parseInt($valExpr))")
                    "OPEN_URL" -> parseExpr("new $cePrefix.OpenUrl(java.net.URI.create($valExpr))")
                    else -> {
                        onNeedLegacyChatEvents()
                        val helperRef = if (r.isSimpleNameSafeAt(oce, "LegacyChatEvents", legacyChatEventsFqn, willImportTarget = true, allowVarCollision = false)) {
                            ensureImport(cu, legacyChatEventsFqn)
                            "LegacyChatEvents"
                        } else {
                            legacyChatEventsFqn
                        }
                        parseExpr("$helperRef.clickEvent(${oce.getArgument(0).clone()}, $valExpr)")
                    }
                }
                oce.replace(replacement)
                hitRules.add("fabric.h2.chat-events-api")
            } else if (typeFqn == HOVER_EVENT && oce.arguments.size == 2) {
                val actionExpr = unwrap(oce.getArgument(0))
                val actionConst = (actionExpr as? FieldAccessExpr)?.takeIf {
                    r.resolveStaticTypeExpr(it.scope)?.replace('$', '.') == "$HOVER_EVENT.Action"
                }?.nameAsString
                if (actionConst == "SHOW_TEXT") {
                    val hePrefix = if (oce.type.scope.isPresent) HOVER_EVENT else "HoverEvent"
                    oce.replace(parseExpr("new $hePrefix.ShowText(${oce.getArgument(1).clone()})"))
                    hitRules.add("fabric.h2.chat-events-api")
                } else {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h2.chat-events-api",
                            file,
                            oce.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] HoverEvent became a sealed interface in 26.1.2; only HoverEvent.Action.SHOW_TEXT has a lossless 1-to-1 HoverEvent.ShowText mapping here: $oce",
                        )
                    )
                }
            }
        }

        // 14. MC 26.1.2 VillagerProfession.<CONST> constants became ResourceKey<VillagerProfession>
        //     When compared (== / !=) against a VillagerProfession value, resolve via BuiltInRegistries.VILLAGER_PROFESSION.getValue(...)
        for (be in cu.findAll(com.github.javaparser.ast.expr.BinaryExpr::class.java).toList()) {
            if (be.operator != com.github.javaparser.ast.expr.BinaryExpr.Operator.EQUALS &&
                be.operator != com.github.javaparser.ast.expr.BinaryExpr.Operator.NOT_EQUALS
            ) continue
            fun isVpConst(e: Expression): Boolean {
                val fa = unwrap(e) as? FieldAccessExpr ?: return false
                if (fa.nameAsString !in VILLAGER_PROFESSION_KEY_CONSTS) return false
                return r.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') in VILLAGER_PROFESSION_TYPES
            }
            fun isVpValue(e: Expression): Boolean =
                !isVpConst(e) && r.resolveExprType(e)?.replace('$', '.') in VILLAGER_PROFESSION_TYPES
            if (isVpConst(be.right) && isVpValue(be.left)) {
                be.setRight(parseExpr("$BUILT_IN_REGISTRIES.VILLAGER_PROFESSION.getValue(${be.right.clone()})"))
                hitRules.add("fabric.h2.villager-data-api")
            } else if (isVpConst(be.left) && isVpValue(be.right)) {
                be.setLeft(parseExpr("$BUILT_IN_REGISTRIES.VILLAGER_PROFESSION.getValue(${be.left.clone()})"))
                hitRules.add("fabric.h2.villager-data-api")
            }
        }

        // 14b. MC 26.1.2 Player(Level, BlockPos, float, GameProfile) -> Player(Level, GameProfile)
        //      and ServerPlayer.server private field -> player.level().getServer()
        for (td in cu.findAll(TypeDeclaration::class.java)) {
            if (!r.hasSuperType(td, setOf(PLAYER))) continue
            for (ctor in td.members.filterIsInstance<ConstructorDeclaration>()) {
                val superCall = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
                if (superCall.isThis || superCall.arguments.size != 4) continue
                val a0Type = r.resolveExprType(superCall.getArgument(0))?.replace('$', '.') ?: continue
                val a3Type = r.resolveExprType(superCall.getArgument(3))?.replace('$', '.') ?: continue
                if (!r.isSubtypeOrEqual(a0Type, setOf(LEVEL)) || a3Type != GAME_PROFILE) continue
                val hasSideEffect = listOf(superCall.getArgument(1), superCall.getArgument(2)).any { arg ->
                    arg.findAll(MethodCallExpr::class.java).isNotEmpty() ||
                        arg.findAll(ObjectCreationExpr::class.java).isNotEmpty() ||
                        arg.findAll(AssignExpr::class.java).isNotEmpty() ||
                        arg.findAll(UnaryExpr::class.java).any { u ->
                            u.operator in setOf(
                                UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT,
                                UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT,
                            )
                        }
                }
                if (hasSideEffect) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h2.server-and-player-api",
                            file,
                            superCall.begin.map { it.line }.orElse(1),
                            "[EVALUATION_ORDER_UNSAFE] Player constructor dropped (BlockPos, float) parameters in 26.1.2; dropped super(...) arguments have side effects: $superCall",
                        )
                    )
                    continue
                }
                superCall.setArguments(NodeList(superCall.getArgument(0).clone(), superCall.getArgument(3).clone()))
                hitRules.add("fabric.h2.server-and-player-api")
            }
        }
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString != "server") continue
            val scopeFqn = r.resolveExprType(fa.scope)?.replace('$', '.') ?: continue
            if (!r.isSubtypeOrEqual(scopeFqn, setOf(SERVER_PLAYER))) continue
            val enclosingTd = fa.findAncestor(TypeDeclaration::class.java).orElse(null)
            val hasShadowServer = enclosingTd != null &&
                fa.scope is com.github.javaparser.ast.expr.ThisExpr &&
                enclosingTd.members.filterIsInstance<FieldDeclaration>().any { fd ->
                    fd.annotations.any { it.nameAsString.substringAfterLast('.') == "Shadow" } &&
                        fd.variables.any { it.nameAsString == "server" }
                }
            if (hasShadowServer) continue
            val parent = fa.parentNode.orElse(null)
            if (parent is AssignExpr && parent.target === fa) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h2.server-and-player-api",
                        file,
                        fa.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] ServerPlayer.server became private final in 26.1.2 and cannot be assigned: $parent",
                    )
                )
                continue
            }
            fa.replace(MethodCallExpr(MethodCallExpr(fa.scope.clone(), "level"), "getServer"))
            hitRules.add("fabric.h2.server-and-player-api")
        }

        // 15. MC 26.1.2 LootItemConditionType removal (LootItemCondition.codec() returns MapCodec<? extends LootItemCondition> directly,
        //     BuiltInRegistries.LOOT_CONDITION_TYPE registers MapCodec<? extends LootItemCondition> directly; verified via LootItemCondition bytecode).
        var hadLootConditionTypeChange = false
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            val tf = r.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
            if (tf == LOOT_ITEM_CONDITION_TYPE && oce.arguments.size == 1) {
                oce.replace(oce.getArgument(0).clone())
                hadLootConditionTypeChange = true
                hitRules.add("fabric.h2.loot-condition-codec")
            }
        }
        for (td in cu.findAll(TypeDeclaration::class.java)) {
            if (!r.hasSuperType(td, setOf(LOOT_ITEM_CONDITION))) continue
            for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                if (md.nameAsString == "getType" && md.parameters.isEmpty() &&
                    r.resolveTypeFqn(md.type)?.replace('$', '.') == LOOT_ITEM_CONDITION_TYPE
                ) {
                    md.setName("codec")
                    ensureImport(cu, "com.mojang.serialization.MapCodec")
                    ensureImport(cu, LOOT_ITEM_CONDITION)
                    md.setType(parseType("MapCodec<? extends LootItemCondition>"))
                    hadLootConditionTypeChange = true
                    hitRules.add("fabric.h2.loot-condition-codec")
                }
            }
        }
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString == "getType" && mc.arguments.isEmpty()) {
                val sf = mc.scope.map { r.resolveExprType(it)?.replace('$', '.') }.orElse(null)
                if (sf != null && r.isSubtypeOrEqual(sf, setOf(LOOT_ITEM_CONDITION))) {
                    mc.setName("codec")
                    hadLootConditionTypeChange = true
                    hitRules.add("fabric.h2.loot-condition-codec")
                }
            }
        }
        for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            if (r.resolveTypeFqn(t)?.replace('$', '.') == LOOT_ITEM_CONDITION_TYPE) {
                ensureImport(cu, "com.mojang.serialization.MapCodec")
                ensureImport(cu, LOOT_ITEM_CONDITION)
                t.replace(parseType("MapCodec<? extends LootItemCondition>"))
                hadLootConditionTypeChange = true
                hitRules.add("fabric.h2.loot-condition-codec")
            }
        }
        if (hadLootConditionTypeChange) {
            cu.imports.removeIf { !it.isStatic && it.nameAsString == LOOT_ITEM_CONDITION_TYPE }
        }

        // 24. EntityType.is(TagKey) -> EntityType.builtInRegistryHolder().is(TagKey) (removed in MC 26.1.2; bytecode-identical)
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "is" || mc.arguments.size != 1) continue
            val scope = mc.scope.orElse(null) ?: continue
            val scopeFqn = r.resolveExprType(scope)?.replace('$', '.') ?: continue
            if (!r.isSubtypeOrEqual(scopeFqn, setOf(ENTITY_TYPE))) continue
            val argType = r.resolveExprType(mc.getArgument(0))?.replace('$', '.')
            if (argType != TAG_KEY) continue
            mc.setScope(MethodCallExpr(scope.clone(), "builtInRegistryHolder"))
            hitRules.add("fabric.h2.entity-type-tag")
        }

        // 25. CauldronInteraction.{EMPTY,WATER,LAVA,POWDER_SNOW}.map().put(item, action) ->
        //     ((CauldronDispatcherInvoker) CauldronInteractions.<CONST>).modporter$put(item, action)
        //     Fail closed on any other .map() usage (26.1.2 Dispatcher splits items & tags).
        val cauldronConsts = setOf("EMPTY", "WATER", "LAVA", "POWDER_SNOW")
        val staticImportedCauldronConsts = linkedMapOf<String, com.github.javaparser.ast.ImportDeclaration>()
        for (imp in cu.imports) {
            if (imp.isStatic && !imp.isAsterisk) {
                val fqn = imp.nameAsString
                for (c in cauldronConsts) {
                    if (fqn == "$CAULDRON_INTERACTION.$c") {
                        staticImportedCauldronConsts[c] = imp
                    }
                }
            }
        }
        val cauldronRefNodes = mutableListOf<Pair<Expression, String>>()
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString !in cauldronConsts) continue
            val owner = r.resolveStaticTypeExpr(fa.scope)?.replace('$', '.')
            if (owner == CAULDRON_INTERACTION) {
                cauldronRefNodes.add(fa to fa.nameAsString)
            }
        }
        for (ne in cu.findAll(NameExpr::class.java).toList()) {
            if (ne.nameAsString in staticImportedCauldronConsts && !r.isLocalOrParamOrOwnField(ne, ne.nameAsString)) {
                cauldronRefNodes.add(ne to ne.nameAsString)
            }
        }
        var touchedCauldron = false
        var refusedCauldron = false
        for ((refExpr, constName) in cauldronRefNodes) {
            val mapCall = refExpr.parentNode.orElse(null) as? MethodCallExpr
            val putCall = if (mapCall != null && mapCall.scope.orElse(null) === refExpr &&
                mapCall.nameAsString == "map" && mapCall.arguments.isEmpty()
            ) {
                mapCall.parentNode.orElse(null) as? MethodCallExpr
            } else null
            if (putCall != null && putCall.scope.orElse(null) === mapCall &&
                putCall.nameAsString == "put" && putCall.arguments.size == 2
            ) {
                onNeedCauldronInvoker()
                val invokerSimple = cauldronInvokerFqn.substringAfterLast('.')
                val invokerRef = if (r.isSimpleNameSafeAt(putCall, invokerSimple, cauldronInvokerFqn, willImportTarget = true, allowVarCollision = false)) {
                    ensureImport(cu, cauldronInvokerFqn)
                    invokerSimple
                } else cauldronInvokerFqn
                val itemArg = putCall.getArgument(0).clone()
                val actionArg = putCall.getArgument(1).clone()
                putCall.replace(parseExpr("(($invokerRef) $CAULDRON_INTERACTIONS.$constName).modporter\$put($itemArg, $actionArg)"))
                touchedCauldron = true
                hitRules.add("fabric.h2.cauldron-interaction")
            } else {
                refusedCauldron = true
                refusals.add(
                    RuleRefusal(
                        "fabric.h2.cauldron-interaction",
                        file,
                        refExpr.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] CauldronInteraction.$constName moved to CauldronInteractions.$constName (Dispatcher splits items & tags in 26.1.2); only .map().put(item, action) has a lossless registration mapping.",
                    )
                )
            }
        }
        if (touchedCauldron && !refusedCauldron) {
            for ((constName, imp) in staticImportedCauldronConsts) {
                if (cu.findAll(NameExpr::class.java).none { it.nameAsString == constName }) {
                    imp.remove()
                }
            }
        }

        // 26. Bytecode-verified MC 26.1.2 common API renames:
        //     Blocks.CHAIN -> Blocks.IRON_CHAIN, MobEffects legacy field names, SoundEvents renames & GENERIC_EAT Holder,
        //     EnchantmentInstance record accessors, JukeboxSong.fromStack(reg, stack) -> fromStack(stack).
        val mobEffectRenames = mapOf(
            "MOVEMENT_SPEED" to "SPEED",
            "MOVEMENT_SLOWDOWN" to "SLOWNESS",
            "DIG_SPEED" to "HASTE",
            "DIG_SLOWDOWN" to "MINING_FATIGUE",
            "DAMAGE_BOOST" to "STRENGTH",
            "HEAL" to "INSTANT_HEALTH",
            "HARM" to "INSTANT_DAMAGE",
            "JUMP" to "JUMP_BOOST",
            "CONFUSION" to "NAUSEA",
            "DAMAGE_RESISTANCE" to "RESISTANCE",
        )
        val soundEventRenames = mapOf(
            "LEASH_KNOT_PLACE" to "LEAD_TIED",
            "LEASH_KNOT_BREAK" to "LEAD_BREAK",
        )
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            val staticOwner = r.resolveStaticTypeExpr(fa.scope)?.replace('$', '.')
            if (staticOwner == BLOCKS && fa.nameAsString == "CHAIN") {
                fa.setName("IRON_CHAIN")
                hitRules.add("fabric.h2.mc2612-common-api")
                continue
            }
            if (staticOwner == MOB_EFFECTS) {
                val mapped = mobEffectRenames[fa.nameAsString]
                if (mapped != null) {
                    fa.setName(mapped)
                    hitRules.add("fabric.h2.mc2612-common-api")
                    continue
                }
            }
            if (staticOwner == SOUND_EVENTS) {
                val mapped = soundEventRenames[fa.nameAsString]
                if (mapped != null) {
                    fa.setName(mapped)
                    hitRules.add("fabric.h2.mc2612-common-api")
                    continue
                }
                if (fa.nameAsString == "GENERIC_EAT") {
                    val parentCall = fa.parentNode.orElse(null) as? MethodCallExpr
                    if (parentCall != null && parentCall.nameAsString in setOf("playSound", "playLocalSound", "playNotifySound") &&
                        parentCall.arguments.any { it === fa }
                    ) {
                        fa.replace(MethodCallExpr(fa.clone(), "value"))
                        hitRules.add("fabric.h2.mc2612-common-api")
                        continue
                    }
                }
            }
            val exprOwner = r.resolveExprType(fa.scope)?.replace('$', '.')
            if (exprOwner == ENCHANTMENT_INSTANCE && fa.nameAsString in setOf("enchantment", "level")) {
                val parent = fa.parentNode.orElse(null)
                if (parent is AssignExpr && parent.target === fa) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h2.mc2612-common-api",
                            file,
                            fa.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] EnchantmentInstance became a Java record in 26.1.2; cannot assign field '${fa.nameAsString}'.",
                        )
                    )
                } else {
                    fa.replace(MethodCallExpr(fa.scope.clone(), fa.nameAsString))
                    hitRules.add("fabric.h2.mc2612-common-api")
                }
            }
        }
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString == "fromStack" && mc.arguments.size == 2) {
                val owner = mc.scope.map { r.resolveStaticTypeExpr(it)?.replace('$', '.') }.orElse(null)
                if (owner == JUKEBOX_SONG) {
                    val dropped = mc.getArgument(0)
                    if (!preserveRegistryEvaluation(mc, unwrap(dropped))) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h2.mc2612-common-api",
                                file,
                                mc.begin.map { it.line }.orElse(1),
                                "[EVALUATION_ORDER_UNSAFE] Dropping argument 0 of JukeboxSong.fromStack(registryAccess, stack) may skip side effects: $dropped",
                            )
                        )
                    } else {
                        mc.arguments.removeAt(0)
                        hitRules.add("fabric.h2.mc2612-common-api")
                    }
                }
            }
        }
    }

    private fun preserveRegistryEvaluation(call: MethodCallExpr, registry: Expression): Boolean {
        if (registry.isThisExpr || registry.isNullLiteralExpr) return true
        if (registry is NameExpr) {
            // Local and parameter reads are inert. A field read may be volatile or trigger class initialization.
            var child: Node = call
            while (true) {
                val owner = child.parentNode.orElse(null) ?: return false
                when (owner) {
                    is CallableDeclaration<*> -> return owner.parameters.any { it.nameAsString == registry.nameAsString }
                    is BlockStmt -> if (owner.statements.takeWhile { it !== child }.any { stmt ->
                            val decl = (stmt as? ExpressionStmt)?.expression as? VariableDeclarationExpr
                            decl?.variables?.any { it.nameAsString == registry.nameAsString } == true
                        }) return true
                    is TypeDeclaration<*>, is ObjectCreationExpr -> return false
                }
                child = owner
            }
        }
        // Preserve even a familiar-looking getter exactly once, immediately before the stack.
        // Do not lift it out of a conditional, lambda, other call, or multi-declarator statement.
        if (registry !is MethodCallExpr || registry.typeArguments.isPresent) return false
        val stmt = when (val parent = call.parentNode.orElse(null)) {
            is ReturnStmt, is ExpressionStmt -> parent
            is VariableDeclarator -> {
                val decl = parent.parentNode.orElse(null) as? VariableDeclarationExpr ?: return false
                if (decl.variables.size != 1) return false
                decl.parentNode.orElse(null) as? ExpressionStmt ?: return false
            }
            else -> return false
        }
        val block = stmt.parentNode.orElse(null) as? BlockStmt ?: return false
        val index = block.statements.indexOfFirst { it === stmt }
        if (index < 0) return false
        block.addStatement(index, ExpressionStmt(registry.clone()))
        return true
    }

    private fun verifyAllBlockTexturesBinaryAlpha(resourceRoots: List<Path>): String? {
        val pngs = mutableListOf<Path>()
        for (resRoot in resourceRoots) {
            val assetsDir = resRoot.resolve("assets")
            if (!java.nio.file.Files.isDirectory(assetsDir)) continue
            java.nio.file.Files.walk(assetsDir).use { s ->
                s.filter { p ->
                    java.nio.file.Files.isRegularFile(p) &&
                        p.fileName.toString().endsWith(".png", ignoreCase = true) &&
                        p.toString().replace('\\', '/').contains("/textures/block/")
                }.forEach { pngs.add(it) }
            }
        }
        if (pngs.isEmpty()) {
            return "no block PNG textures found under assets/*/textures/block/ to verify binary alpha"
        }
        for (png in pngs) {
            val img = try {
                javax.imageio.ImageIO.read(png.toFile())
            } catch (e: Exception) {
                return "failed to decode block texture '${png.fileName}': ${e.message}"
            } ?: return "unreadable block texture '${png.fileName}'"
            if (!img.colorModel.hasAlpha()) continue
            for (y in 0 until img.height) {
                for (x in 0 until img.width) {
                    val alpha = (img.getRGB(x, y) ushr 24) and 0xFF
                    if (alpha in 1..254) {
                        return "block texture '${png.fileName}' contains semi-transparent alpha=$alpha at ($x,$y), where 1.21.1 cutout (>=26) and 26.1.2 CUTOUT (>=128) / TRANSLUCENT diverge"
                    }
                }
            }
        }
        return null
    }

    fun generateLegacyPersistentDataSource(pkg: String): String = """package $pkg;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;

/** Saved data persisted through its 1.21.1 CompoundTag save method on Fabric 26.1.2. */
public interface LegacyPersistentData {
    CompoundTag save(CompoundTag tag, HolderLookup.Provider registries);
}
"""

    fun generateLegacySavedDataSource(pkg: String): String = """package $pkg;

import java.util.function.BiFunction;
import java.util.function.Supplier;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.saveddata.SavedData;

/** Fabric 1.21.1 SavedData base preserving save(CompoundTag, HolderLookup.Provider) and SavedData.Factory on 26.1.2. */
public abstract class LegacySavedData extends SavedData implements LegacyPersistentData {
    @Override
    public abstract CompoundTag save(CompoundTag tag, HolderLookup.Provider registries);

    public record Factory<T extends SavedData & LegacyPersistentData>(
        Supplier<T> constructor,
        BiFunction<CompoundTag, HolderLookup.Provider, T> deserializer,
        DataFixTypes type
    ) {
        public Factory(Supplier<T> constructor, BiFunction<CompoundTag, HolderLookup.Provider, T> deserializer) {
            this(constructor, deserializer, null);
        }
    }
}
"""

    fun generateSavedDataStorageAccessorSource(mixinPkg: String): String = """package $mixinPkg;

import net.minecraft.core.HolderLookup;
import net.minecraft.world.level.storage.SavedDataStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(SavedDataStorage.class)
public interface SavedDataStorageRegistriesAccessor {
    @Accessor("registries")
    HolderLookup.Provider modporter${'$'}getRegistries();
}
"""

    fun generateLegacySavedDataStorageSource(pkg: String, mixinPkg: String, modId: String): String = """package $pkg;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import $mixinPkg.SavedDataStorageRegistriesAccessor;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.EndTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;
import net.minecraft.world.level.storage.SavedDataStorage;

/**
 * Evaluation-preserving Fabric 26.1.2 adapter bridging 1.21.1 DimensionDataStorage#computeIfAbsent,
 * #get and #set onto 26.1.2 SavedDataStorage + SavedDataType.
 */
public final class LegacySavedDataStorage {
    private static final String NAMESPACE = "$modId";
    private static final String PREFIX = "legacy_saved_data/";

    private LegacySavedDataStorage() {}

    public static <T extends SavedData & LegacyPersistentData> T computeIfAbsent(
        SavedDataStorage storage,
        LegacySavedData.Factory<T> factory,
        String name
    ) {
        SavedDataType<T> dataType = type(storage, name, factory);
        T existing = storage.get(dataType);
        if (existing != null) {
            return existing;
        }
        T created = factory.constructor().get();
        boolean dirty = created.isDirty();
        storage.set(dataType, created);
        created.setDirty(dirty);
        return created;
    }

    public static <T extends SavedData & LegacyPersistentData> T get(
        SavedDataStorage storage,
        LegacySavedData.Factory<T> factory,
        String name
    ) {
        return storage.get(type(storage, name, factory));
    }

    public static <T extends SavedData & LegacyPersistentData> void set(
        SavedDataStorage storage,
        String name,
        T data
    ) {
        boolean dirty = data.isDirty();
        storage.set(type(storage, name, null), data);
        data.setDirty(dirty);
    }

    private static <T extends SavedData & LegacyPersistentData> SavedDataType<T> type(
        SavedDataStorage storage,
        String name,
        LegacySavedData.Factory<T> factory
    ) {
        HolderLookup.Provider registries = ((SavedDataStorageRegistriesAccessor) storage).modporter${'$'}getRegistries();
        Identifier id = id(name);
        Codec<T> codec = new Codec<>() {
            @Override
            public <O> DataResult<Pair<T, O>> decode(DynamicOps<O> ops, O input) {
                if (factory == null) {
                    return DataResult.error(() -> "No 1.21.1 factory reads saved data " + name);
                }
                if (!(ops.empty() instanceof EndTag)) {
                    return DataResult.error(() -> "1.21.1 saved data " + name + " is read from NBT");
                }
                CompoundTag data = input instanceof CompoundTag compound ? compound : new CompoundTag();
                T value = factory.deserializer().apply(data, registries);
                if (value == null) {
                    return DataResult.error(() -> "The 1.21.1 deserializer of saved data " + name + " returned no data");
                }
                return DataResult.success(Pair.of(value, input));
            }

            @Override
            @SuppressWarnings("unchecked")
            public <O> DataResult<O> encode(T value, DynamicOps<O> ops, O prefix) {
                if (!(ops.empty() instanceof EndTag) || !(prefix instanceof EndTag)) {
                    return DataResult.error(() -> "1.21.1 saved data " + name + " is written as NBT");
                }
                Tag tag = value.save(new CompoundTag(), registries).copy();
                return DataResult.success((O) tag);
            }
        };
        return new SavedDataType<>(id, () -> {
            if (factory == null) {
                throw new IllegalStateException("No 1.21.1 factory creates saved data " + name);
            }
            return factory.constructor().get();
        }, codec, factory == null ? null : factory.type());
    }

    private static Identifier id(String name) {
        StringBuilder path = new StringBuilder(PREFIX);
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '.' || c == '-') {
                path.append(c);
            } else {
                path.append('_').append(String.format("%04x", (int) c));
            }
        }
        return Identifier.fromNamespaceAndPath(NAMESPACE, path.toString());
    }
}
"""

    fun generateLegacyEntityAndServerQueriesSource(fqn: String): String = """package ${fqn.substringBeforeLast('.')};

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Blocks;

/**
 * Evaluation-preserving Fabric 26.1.2 adapters for removed 1.21.1 Entity water/bubble queries,
 * ServerPlayer.playNotifySound, Player.displayClientMessage, InteractionResult.shouldSwing,
 * and numeric CommandSourceStack.hasPermission(int).
 */
public final class LegacyEntityAndServerQueries {
    private LegacyEntityAndServerQueries() {}

    public static boolean shouldSwing(InteractionResult result) {
        return result instanceof InteractionResult.Success s && s.swingSource() != InteractionResult.SwingSource.NONE;
    }

    public static void displayClientMessage(Player player, Component message, boolean overlay) {
        if (player instanceof ServerPlayer serverPlayer) {
            serverPlayer.sendSystemMessage(message, overlay);
        } else if (overlay) {
            player.sendOverlayMessage(message);
        } else {
            player.sendSystemMessage(message);
        }
    }

    public static boolean isInWaterRainOrBubble(Entity entity) {
        return entity.isInWaterOrRain() || entity.getInBlockState().is(Blocks.BUBBLE_COLUMN);
    }

    public static boolean isInWaterOrBubble(Entity entity) {
        return entity.isInWater() || entity.getInBlockState().is(Blocks.BUBBLE_COLUMN);
    }

    public static void playNotifySound(ServerPlayer player, SoundEvent sound, SoundSource source, float volume, float pitch) {
        player.connection.send(new ClientboundSoundPacket(
            BuiltInRegistries.SOUND_EVENT.wrapAsHolder(sound),
            source,
            player.getX(),
            player.getY(),
            player.getZ(),
            volume,
            pitch,
            player.getRandom().nextLong()
        ));
    }

    public static boolean hasPermission(CommandSourceStack source, int requiredLevel) {
        if (requiredLevel <= 0) {
            return true;
        }
        return switch (requiredLevel) {
            case 1 -> source.permissions().hasPermission(Permissions.COMMANDS_MODERATOR);
            case 2 -> source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
            case 3 -> source.permissions().hasPermission(Permissions.COMMANDS_ADMIN);
            case 4 -> source.permissions().hasPermission(Permissions.COMMANDS_OWNER);
            default -> false;
        };
    }
}
"""

    fun generateLegacyChatEventsSource(fqn: String): String = """package ${fqn.substringBeforeLast('.')};

import java.net.URI;
import java.util.Objects;
import net.minecraft.network.chat.ClickEvent;

/** Evaluation-preserving 26.1.2 factory for dynamic ClickEvent(ClickEvent.Action, String) construction. */
public final class LegacyChatEvents {
    private LegacyChatEvents() {}

    public static ClickEvent clickEvent(ClickEvent.Action action, String value) {
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(value, "value");
        return switch (action) {
            case OPEN_URL -> new ClickEvent.OpenUrl(URI.create(value));
            case OPEN_FILE -> new ClickEvent.OpenFile(value);
            case RUN_COMMAND -> new ClickEvent.RunCommand(value);
            case SUGGEST_COMMAND -> new ClickEvent.SuggestCommand(value);
            case CHANGE_PAGE -> new ClickEvent.ChangePage(Integer.parseInt(value));
            case COPY_TO_CLIPBOARD -> new ClickEvent.CopyToClipboard(value);
            default -> throw new IllegalArgumentException("Unsupported 1.21.1 ClickEvent.Action for string value: " + action);
        };
    }
}
"""

    fun generateLegacyNbtSource(fqn: String): String = """package ${fqn.substringBeforeLast('.')};

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

/** Evaluation-preserving 26.1.2 adapters for removed 1.21.1 CompoundTag.contains(k, type) and getList(k, type). */
public final class LegacyNbt {
    public static final int ANY_NUMERIC_TAG = 99;

    private LegacyNbt() {}

    public static boolean contains(CompoundTag tag, String key, int requestedType) {
        Tag value = tag.get(key);
        int actualType = value == null ? 0 : value.getId();
        return actualType == requestedType || (requestedType == ANY_NUMERIC_TAG && actualType >= 1 && actualType <= 6);
    }

    public static ListTag getList(CompoundTag tag, String key, int elementType) {
        Tag value = tag.get(key);
        if (value instanceof ListTag list && (list.isEmpty() || list.stream().allMatch(entry -> entry.getId() == elementType))) {
            return list;
        }
        return new ListTag();
    }
}
"""

    fun generateLegacyRenderColorsSource(fqn: String): String = """package ${fqn.substringBeforeLast('.')};

import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.util.Mth;
import org.joml.Vector3f;

/** Evaluation-preserving colour adapters for removed 1.21.1 DustParticleOptions(Vector3f, float). */
public final class LegacyRenderColors {
    private LegacyRenderColors() {}

    public static DustParticleOptions dust(Vector3f color, float scale) {
        int rgb = (Mth.floor(color.x() * 255.0F) & 255) << 16
            | (Mth.floor(color.y() * 255.0F) & 255) << 8
            | Mth.floor(color.z() * 255.0F) & 255;
        return new DustParticleOptions(rgb, scale);
    }
}
"""

    private fun isProvenEmptySetExpr(expr: Expression): Boolean {
        val unwrapped = if (expr is EnclosedExpr) expr.inner else expr
        val call = unwrapped as? MethodCallExpr ?: return false
        val owner = call.scope.orElse(null)?.toString()?.substringAfterLast('.') ?: return false
        return when (call.nameAsString) {
            "emptySet" -> owner == "Collections" && call.arguments.isEmpty()
            "of" -> (owner == "Set" || owner == "ImmutableSet") && call.arguments.isEmpty()
            "noneOf" -> owner == "EnumSet" && call.arguments.size == 1
            else -> false
        }
    }

    private fun isMapEntryOfResourceKey(expr: Expression?, cu: CompilationUnit): Boolean {
        val name = (expr as? NameExpr)?.nameAsString ?: return false
        fun matchesType(ts: String): Boolean =
            ts.contains("Entry") && (ts.contains("ResourceKey") || ts.contains("RegistryKey"))
        var cur: Node? = expr
        while (cur != null) {
            if (cur is com.github.javaparser.ast.body.CallableDeclaration<*>) {
                val p = cur.parameters.firstOrNull { it.nameAsString == name }
                if (p != null) return matchesType(p.typeAsString)
            } else if (cur is com.github.javaparser.ast.expr.LambdaExpr) {
                val p = cur.parameters.firstOrNull { it.nameAsString == name }
                if (p != null) return matchesType(p.typeAsString)
            }
            cur = cur.parentNode.orElse(null)
        }
        for (vd in cu.findAll(VariableDeclarator::class.java)) {
            if (vd.nameAsString == name && matchesType(vd.typeAsString)) return true
        }
        return false
    }

    private data class RegBinding(
        val registryKind: String, // "ITEM" or "BLOCK"
        val ownerClassFqn: String,
        val idExpr: Expression,
        val idSourceCu: CompilationUnit,
    )

    /**
     * Cross-file pass ensuring `Item.Properties` and `BlockBehaviour.Properties` receive
     * `.setId(ResourceKey.create(Registries.ITEM/BLOCK, id))` for Fabric `Registry.register`
     * registrations (required since MC 1.21.2; missing setId throws NPE at construction time).
     */
    fun applyRegistryPropertiesIds(
        parsed: Map<Path, CompilationUnit>,
        allTypes: Map<String, TypeDeclaration<*>>,
        resolverFor: (CompilationUnit) -> Fabric2612AstResolver,
        parser: JavaParser,
        touchedFiles: MutableSet<Path>,
        hitRulesByFile: MutableMap<Path, MutableSet<String>>,
    ) {
        fun parseExpr(src: String): Expression =
            parser.parseExpression<Expression>(src).result.orElseThrow { IllegalStateException("Failed to parse expr: $src") }

        val fieldBindings = linkedMapOf<Pair<String, String>, MutableList<RegBinding>>()
        val inlineTargets = mutableListOf<Triple<Path, CompilationUnit, Triple<String, Expression, Expression>>>()

        // Step A: Scan all Registry.register(BuiltInRegistries.ITEM/BLOCK, idExpr, valueExpr)
        for ((file, cu) in parsed) {
            val r = resolverFor(cu)
            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                if (mc.nameAsString != "register" || mc.arguments.size != 3) continue
                val scopeFqn = mc.scope.map { r.resolveStaticTypeExpr(it)?.replace('$', '.') }.orElse(null)
                if (scopeFqn != REGISTRY) continue
                val regArg = mc.getArgument(0)
                val regKind = when {
                    regArg is FieldAccessExpr && regArg.nameAsString in setOf("ITEM", "BLOCK") &&
                        r.resolveStaticTypeExpr(regArg.scope)?.replace('$', '.') == BUILT_IN_REGISTRIES -> regArg.nameAsString
                    else -> null
                } ?: continue

                val idExpr = mc.getArgument(1)
                val valueExpr = mc.getArgument(2)
                if (valueExpr is ObjectCreationExpr) {
                    inlineTargets.add(Triple(file, cu, Triple(regKind, idExpr, valueExpr)))
                } else {
                    val targetField = resolveStaticProjectField(valueExpr, cu, r) ?: continue
                    val ownerFqn = cu.findAll(TypeDeclaration::class.java).firstOrNull()?.let { td ->
                        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                        if (pkg.isEmpty()) td.nameAsString else "$pkg.${td.nameAsString}"
                    } ?: ""
                    fieldBindings.computeIfAbsent(targetField) { mutableListOf() }
                        .add(RegBinding(regKind, ownerFqn, idExpr.clone(), cu))
                }
            }
        }

        // Step B: Inline `Registry.register(BuiltInRegistries.ITEM/BLOCK, id, new Foo(new Properties()...))`
        for ((file, cu, info) in inlineTargets) {
            val (regKind, idExpr, valueExpr) = info
            val oce = valueExpr as ObjectCreationExpr
            val r = resolverFor(cu)
            if (isSimplePureIdExpr(idExpr)) {
                val propsArg = findPropertiesArg(oce, regKind, r)
                if (propsArg != null && !alreadyCallsSetId(propsArg)) {
                    val regField = if (regKind == "ITEM") "ITEM" else "BLOCK"
                    val qualifiedId = qualifyIdExpr(idExpr, cu, r, targetCu = cu)
                    if (qualifiedId != null) {
                        val keyExpr = "net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.$regField, $qualifiedId)"
                        propsArg.replace(parseExpr("(${propsArg.clone()}).setId($keyExpr)"))
                        touchedFiles.add(file)
                        hitRulesByFile.computeIfAbsent(file) { linkedSetOf() }.add("fabric.h2.registry-properties-id")
                    }
                }
            }
        }

        // Step C: Static-field registrations (`public static final FooItem X = new FooItem(...);`)
        // Track zero-arg constructor single-ID bindings (`class FooItem extends Item { public FooItem() { super(new Properties()...); } }`)
        val ctorSingleBindings = linkedMapOf<String, MutableList<RegBinding>>()
        for ((file, cu) in parsed) {
            val r = resolverFor(cu)
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                val tdFqn = if (pkg.isEmpty()) td.nameAsString else "$pkg.${td.nameAsString}"
                for (fd in td.members.filterIsInstance<FieldDeclaration>()) {
                    if (!fd.isStatic) continue
                    for (v in fd.variables) {
                        val bindings = fieldBindings[tdFqn to v.nameAsString] ?: continue
                        if (bindings.size != 1) continue // fail closed on ambiguous multi-registration
                        val binding = bindings.single()
                        val init = v.initializer.orElse(null) as? ObjectCreationExpr ?: continue
                        val propsArg = findPropertiesArg(init, binding.registryKind, r)
                        if (propsArg != null && !alreadyCallsSetId(propsArg)) {
                            val qualifiedId = qualifyIdExpr(binding.idExpr, binding.idSourceCu, resolverFor(binding.idSourceCu), targetCu = cu)
                            if (qualifiedId != null) {
                                val regField = if (binding.registryKind == "ITEM") "ITEM" else "BLOCK"
                                val keyExpr = "net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.$regField, $qualifiedId)"
                                propsArg.replace(parseExpr("(${propsArg.clone()}).setId($keyExpr)"))
                                touchedFiles.add(file)
                                hitRulesByFile.computeIfAbsent(file) { linkedSetOf() }.add("fabric.h2.registry-properties-id")
                            }
                        } else if (init.arguments.isEmpty()) {
                            val constructedFqn = r.resolveTypeFqn(init.type)?.replace('$', '.')
                            if (constructedFqn != null && constructedFqn in allTypes) {
                                ctorSingleBindings.computeIfAbsent(constructedFqn) { mutableListOf() }.add(binding)
                            }
                        }
                    }
                }
            }
        }

        // Step D: Zero-arg constructors uniquely bound to a single registered static field
        for ((clsFqn, bindings) in ctorSingleBindings) {
            if (bindings.size != 1) continue // fail closed if multiple distinct items construct the same 0-arg class
            val binding = bindings.single()
            val td = allTypes[clsFqn] as? ClassOrInterfaceDeclaration ?: continue
            val targetCu = td.findCompilationUnit().orElse(null) ?: continue
            val targetFile = parsed.entries.firstOrNull { it.value === targetCu }?.key ?: continue
            val zeroArgCtor = td.constructors.singleOrNull { it.parameters.isEmpty() } ?: continue
            val superCall = zeroArgCtor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
            if (superCall.isThis) continue
            val r = resolverFor(targetCu)
            val propsArg = superCall.arguments.firstOrNull { isPropertiesExpr(it, binding.registryKind, r) } ?: continue
            if (alreadyCallsSetId(propsArg)) continue
            val qualifiedId = qualifyIdExpr(binding.idExpr, binding.idSourceCu, resolverFor(binding.idSourceCu), targetCu = targetCu) ?: continue
            val regField = if (binding.registryKind == "ITEM") "ITEM" else "BLOCK"
            val keyExpr = "net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.$regField, $qualifiedId)"
            propsArg.replace(parseExpr("(${propsArg.clone()}).setId($keyExpr)"))
            touchedFiles.add(targetFile)
            hitRulesByFile.computeIfAbsent(targetFile) { linkedSetOf() }.add("fabric.h2.registry-properties-id")
        }
    }

    private fun extractServerFromWorldData(scope: Expression, r: Fabric2612AstResolver): Expression? {
        val unwrapped = unwrap(scope)
        val mc = unwrapped as? MethodCallExpr ?: return null
        if (mc.nameAsString == "overworldData" && mc.arguments.isEmpty() && mc.scope.isPresent) {
            return extractServerFromWorldData(mc.scope.get(), r)
        }
        if (mc.nameAsString == "getWorldData" && mc.arguments.isEmpty() && mc.scope.isPresent) {
            val srv = mc.scope.get()
            val srvFqn = r.resolveExprType(srv)?.replace('$', '.')
            if (srvFqn != null && r.isSubtypeOrEqual(srvFqn, setOf(SERVER))) return srv
        }
        return null
    }

    private fun collectUnchangedHandStackLocals(
        body: Node,
        playerParam: String,
        handParam: String,
    ): Set<String> {
        val reassigned = body.findAll(AssignExpr::class.java)
            .mapNotNull { (it.target as? NameExpr)?.nameAsString }
            .toSet()
        val locals = mutableSetOf<String>()
        for (vd in body.findAll(VariableDeclarator::class.java)) {
            if (vd.nameAsString in reassigned) continue
            val init = vd.initializer.orElse(null) ?: continue
            if (isDirectGetItemInHand(init, playerParam, handParam)) {
                locals.add(vd.nameAsString)
            }
        }
        return locals
    }

    private fun isDirectGetItemInHand(expr: Expression, playerParam: String, handParam: String): Boolean {
        val mc = unwrap(expr) as? MethodCallExpr ?: return false
        return mc.nameAsString == "getItemInHand" &&
            mc.arguments.size == 1 &&
            (unwrap(mc.getArgument(0)) as? NameExpr)?.nameAsString == handParam &&
            mc.scope.map { (unwrap(it) as? NameExpr)?.nameAsString == playerParam }.orElse(false)
    }

    private fun isUnchangedHandStackExpr(
        expr: Expression,
        playerParam: String,
        handParam: String,
        handStackLocals: Set<String>,
    ): Boolean {
        val u = unwrap(expr)
        if (isDirectGetItemInHand(u, playerParam, handParam)) return true
        if (u is NameExpr && u.nameAsString in handStackLocals) return true
        return false
    }

    private fun resolveStaticProjectField(
        expr: Expression,
        cu: CompilationUnit,
        r: Fabric2612AstResolver,
    ): Pair<String, String>? {
        return when (val u = unwrap(expr)) {
            is NameExpr -> {
                val td = u.findAncestor(TypeDeclaration::class.java).orElse(null) ?: return null
                val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                val fqn = if (pkg.isEmpty()) td.nameAsString else "$pkg.${td.nameAsString}"
                if (td.members.filterIsInstance<FieldDeclaration>().any { fd -> fd.isStatic && fd.variables.any { it.nameAsString == u.nameAsString } }) {
                    fqn to u.nameAsString
                } else null
            }
            is FieldAccessExpr -> {
                val owner = r.resolveStaticTypeExpr(u.scope)?.replace('$', '.') ?: return null
                owner to u.nameAsString
            }
            else -> null
        }
    }

    private fun isSimplePureIdExpr(expr: Expression): Boolean = when (val u = unwrap(expr)) {
        is StringLiteralExpr, is NameExpr -> true
        is FieldAccessExpr -> isSimplePureIdExpr(u.scope)
        is MethodCallExpr -> u.nameAsString in setOf("fromNamespaceAndPath", "parse", "withDefaultNamespace", "of", "tryParse") &&
            u.arguments.all { isSimplePureIdExpr(it) }
        else -> false
    }

    private fun qualifyIdExpr(
        expr: Expression,
        srcCu: CompilationUnit,
        srcResolver: Fabric2612AstResolver,
        targetCu: CompilationUnit,
    ): String? {
        val u = unwrap(expr)
        return when (u) {
            is StringLiteralExpr -> u.toString()
            is NameExpr -> {
                val td = u.findAncestor(TypeDeclaration::class.java).orElse(null)
                    ?: srcCu.types.firstOrNull()
                val name = u.nameAsString
                val isStaticField = td?.members?.filterIsInstance<FieldDeclaration>()
                    ?.any { fd -> fd.isStatic && fd.variables.any { it.nameAsString == name } } == true
                if (!isStaticField) return null
                if (srcCu === targetCu) name
                else {
                    val pkg = srcCu.packageDeclaration.map { it.nameAsString }.orElse("")
                    val ownerFqn = if (pkg.isEmpty()) td!!.nameAsString else "$pkg.${td!!.nameAsString}"
                    "$ownerFqn.$name"
                }
            }
            is FieldAccessExpr -> {
                val owner = srcResolver.resolveStaticTypeExpr(u.scope)?.replace('$', '.') ?: return null
                "$owner.${u.nameAsString}"
            }
            is MethodCallExpr -> {
                val scopeFqn = u.scope.map { srcResolver.resolveStaticTypeExpr(it)?.replace('$', '.') }.orElse(null) ?: return null
                val mappedScope = Fabric2612Mappings.OFFICIAL_1211_TO_2612_CLASSES[scopeFqn] ?: scopeFqn
                val isProjectIdHelper = mappedScope in srcResolver.allTypes && run {
                    val td = srcResolver.allTypes[mappedScope]
                    td?.members?.filterIsInstance<MethodDeclaration>()?.any { md ->
                        md.isStatic && md.nameAsString == u.nameAsString && md.parameters.size == u.arguments.size &&
                            md.typeAsString.substringAfterLast('.') in setOf("Identifier", "ResourceLocation")
                    } == true
                }
                if (mappedScope != "net.minecraft.resources.Identifier" && !isProjectIdHelper) return null
                val mappedArgs = u.arguments.map { qualifyIdExpr(it, srcCu, srcResolver, targetCu) ?: return null }
                "$mappedScope.${u.nameAsString}(${mappedArgs.joinToString(", ")})"
            }
            else -> null
        }
    }

    private fun findPropertiesArg(
        oce: ObjectCreationExpr,
        regKind: String,
        r: Fabric2612AstResolver,
    ): Expression? = oce.arguments.singleOrNull { isPropertiesExpr(it, regKind, r) }

    private fun isPropertiesExpr(
        expr: Expression,
        regKind: String,
        r: Fabric2612AstResolver,
    ): Boolean {
        val target = if (regKind == "ITEM") ITEM_PROPS else BLOCK_PROPS
        val resolved = r.resolveExprType(expr)?.replace('$', '.')
        if (resolved == target) return true
        // Walk fluent builder chain root: e.g. `new Properties().stacksTo(1)` or `BlockBehaviour.Properties.of().strength(...)`
        var cur: Expression = unwrap(expr)
        while (cur is MethodCallExpr && cur.scope.isPresent) {
            if (cur.nameAsString in setOf("of", "ofFullCopy", "ofLegacyCopy") && regKind == "BLOCK") {
                val sf = r.resolveStaticTypeExpr(cur.scope.get())?.replace('$', '.')
                if (sf == BLOCK_PROPS) return true
            }
            cur = unwrap(cur.scope.get())
        }
        if (cur is ObjectCreationExpr) {
            val tf = r.resolveTypeFqn(cur.type)?.replace('$', '.')
            if (tf == target) return true
            // Inside `Item` subclass, `new Properties()` resolves to `Item.Properties`
            if (regKind == "ITEM" && cur.type.nameAsString == "Properties") {
                val td = cur.findAncestor(TypeDeclaration::class.java).orElse(null)
                if (td != null && r.hasSuperType(td, setOf(ITEM))) return true
            }
            if (regKind == "BLOCK" && cur.type.nameAsString == "Properties") {
                val td = cur.findAncestor(TypeDeclaration::class.java).orElse(null)
                if (td != null && r.hasSuperType(td, setOf(BLOCK))) return true
            }
        }
        return false
    }

    private fun alreadyCallsSetId(expr: Expression): Boolean =
        expr.findAll(MethodCallExpr::class.java).any { it.nameAsString == "setId" }

    private fun unwrap(expr: Expression): Expression {
        var cur = expr
        while (cur is EnclosedExpr) cur = cur.inner
        return cur
    }
}
