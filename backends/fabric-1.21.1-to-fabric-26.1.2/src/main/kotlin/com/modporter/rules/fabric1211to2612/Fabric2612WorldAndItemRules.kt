package com.modporter.rules.fabric1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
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
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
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
        "fabric.h2.registry-properties-id",
        "fabric.h2.registry-api",
        "fabric.h2.server-and-player-api",
        "fabric.h2.fabric-lifecycle-events",
        "fabric.h2.level-random-and-particles",
        "fabric.h2.nbt-api",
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
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h2.server-and-player-api",
                                    file,
                                    mc.begin.map { it.line }.orElse(1),
                                    "[NON_LOSSLESS_FEATURE] Player.displayClientMessage(Component, boolean) split into sendOverlayMessage(Component) / sendSystemMessage(Component) in 26.1.2 and requires a boolean literal on non-ServerPlayer receivers: $mc",
                                )
                            )
                        }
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
    }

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
        ensureImport: (CompilationUnit, String) -> Unit,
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
                if (mappedScope != "net.minecraft.resources.Identifier") return null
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
