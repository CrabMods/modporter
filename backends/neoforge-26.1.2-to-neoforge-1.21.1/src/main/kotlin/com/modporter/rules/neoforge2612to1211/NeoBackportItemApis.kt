package com.modporter.rules.neoforge2612to1211

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.rules.neoforge2612to1211.NeoBackportItemPredicateOwner.Edit

/**
 * Dual-SDK-verified `neoforge@26.1.2 -> neoforge@1.21.1` item/registry/vehicle API backport rules.
 *
 * Every transformation requires symbol proof when `resolved == true`, rejects ambiguous or
 * non-equivalent arguments (for example `Tool(..., false)` or `tooltipDisplay` reads), and
 * leaves unrelated receivers untouched.
 */
internal object NeoBackportItemApis {
    private const val REGISTRY = "net.minecraft.core.Registry"
    private const val IDENTIFIER = "net.minecraft.resources.Identifier"
    private const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
    private const val INTERACTION_HAND = "net.minecraft.world.InteractionHand"
    private const val TOOL = "net.minecraft.world.item.component.Tool"
    private const val TOOL_RULE = "net.minecraft.world.item.component.Tool.Rule"
    private const val BUILTIN_REGISTRIES = "net.minecraft.core.registries.BuiltInRegistries"
    private const val TOOLTIP_DISPLAY = "net.minecraft.world.item.component.TooltipDisplay"
    private const val BOAT_2612 = "net.minecraft.world.entity.vehicle.boat.Boat"
    private const val BOAT_1211 = "net.minecraft.world.entity.vehicle.Boat"
    private const val GAME_PROFILE = "com.mojang.authlib.GameProfile"
    private const val PROPERTY_MAP = "com.mojang.authlib.properties.PropertyMap"
    private const val MTH = "net.minecraft.util.Mth"
    private const val RESOURCE_KEY = "net.minecraft.resources.ResourceKey"
    private const val BLOCKABLE_EVENT_LOOP = "net.minecraft.util.thread.BlockableEventLoop"
    private const val FML_ENVIRONMENT = "net.neoforged.fml.loading.FMLEnvironment"
    private const val COMMANDS = "net.minecraft.commands.Commands"
    private const val COMMAND_SOURCE_STACK = "net.minecraft.commands.CommandSourceStack"
    private const val PERMISSIONS = "net.minecraft.server.permissions.Permissions"
    private const val MINECRAFT_SERVER = "net.minecraft.server.MinecraftServer"
    private const val PLAYER = "net.minecraft.world.entity.player.Player"
    private const val CLICK_EVENT = "net.minecraft.network.chat.ClickEvent"
    private const val HOVER_EVENT = "net.minecraft.network.chat.HoverEvent"
    private const val COMPOUND_TAG = "net.minecraft.nbt.CompoundTag"
    private const val PLAYER_TAB_OVERLAY = "net.minecraft.client.gui.components.PlayerTabOverlay"
    private const val MOD_CONTAINER = "net.neoforged.fml.ModContainer"
    private const val CONFIG_SCREEN_FACTORY = "net.neoforged.neoforge.client.gui.IConfigScreenFactory"
    private const val CONFIGURATION_SCREEN = "net.neoforged.neoforge.client.gui.ConfigurationScreen"
    private const val EVENT_BUS_SUBSCRIBER = "net.neoforged.fml.common.EventBusSubscriber"
    private const val SUBSCRIBE_EVENT = "net.neoforged.bus.api.SubscribeEvent"
    private const val I_MOD_BUS_EVENT = "net.neoforged.fml.event.IModBusEvent"
    private val KNOWN_MOD_BUS_EVENTS = setOf(
        "net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent",
        "net.neoforged.fml.event.lifecycle.FMLClientSetupEvent",
        "net.neoforged.fml.event.lifecycle.FMLDedicatedServerSetupEvent",
        "net.neoforged.fml.event.lifecycle.FMLLoadCompleteEvent",
        "net.neoforged.fml.event.config.ModConfigEvent",
        "net.neoforged.fml.event.config.ModConfigEvent.Loading",
        "net.neoforged.fml.event.config.ModConfigEvent.Reloading",
        "net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent",
        "net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent",
        "net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent",
        "net.neoforged.neoforge.registries.RegisterEvent"
    )
    private val COMMAND_LEVEL_FIELDS = setOf(
        "LEVEL_ALL", "LEVEL_MODERATORS", "LEVEL_GAMEMASTERS", "LEVEL_ADMINS", "LEVEL_OWNERS"
    )
    private val COMPOUND_OPTIONAL_GETTERS = setOf(
        "getBoolean", "getByte", "getShort", "getInt", "getLong", "getFloat", "getDouble", "getString"
    )

    fun candidate(source: String): Boolean =
        BOAT_2612 in source ||
            "hurtAndBreak" in source ||
            "appendHoverText" in source ||
            "acquireBootstrapRegistrationLookup" in source ||
            ".is(" in source ||
            "getGameProfile" in source ||
            "GameProfile" in source ||
            "PropertyMap" in source ||
            ("Mth" in source && (".sin(" in source || ".cos(" in source)) ||
            ("Tool" in source && "net.minecraft.world.item.component" in source) ||
            (".get(" in source && ("BuiltInRegistries" in source || "Registry" in source)) ||
            ".identifier(" in source ||
            ".schedule(" in source ||
            ("FMLEnvironment" in source && "getDist" in source) ||
            ("LEVEL_" in source && (".check(" in source || "hasPermission" in source)) ||
            PERMISSIONS in source ||
            ("isSingleplayerOwner" in source && "nameAndId" in source) ||
            "ClickEvent" in source || "HoverEvent" in source ||
            "RunCommand" in source || "SuggestCommand" in source || "CopyToClipboard" in source ||
            "OpenFile" in source || "OpenUrl" in source || "ChangePage" in source ||
            "ShowText" in source || "ShowItem" in source ||
            ".extractRenderState(" in source ||
            ("registerExtensionPoint" in source && "IConfigScreenFactory" in source && "ConfigurationScreen" in source) ||
            "EventBusSubscriber" in source ||
            ".orElse(" in source

    fun edits(
        source: String,
        unit: CompilationUnit,
        lineStarts: List<Int>,
        resolved: Boolean,
        overlaps: (Int, Int) -> Boolean
    ): List<Edit> {
        val out = mutableListOf<Edit>()

        fun bounds(node: Node): Pair<Int, Int> {
            val r = node.range.orElseThrow()
            return (lineStarts[r.begin.line - 1] + r.begin.column - 1) to
                (lineStarts[r.end.line - 1] + r.end.column)
        }

        fun addEdit(start: Int, end: Int, replacement: String) {
            if (start < 0 || end > source.length || end < start) return
            if (overlaps(start, end)) return
            if (out.any { e ->
                    val es = e.offset()
                    val ee = es + e.before().length
                    start < ee && es < end
                }
            ) return
            out += Edit(start, source.substring(start, end), replacement)
        }

        // 1. net.minecraft.world.entity.vehicle.boat.Boat -> net.minecraft.world.entity.vehicle.Boat
        for (imp in unit.imports) {
            if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == BOAT_2612) {
                val (s, e) = bounds(imp.name)
                addEdit(s, e, BOAT_1211)
            }
        }
        for (t in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (t.nameWithScope == BOAT_2612) {
                val (s, e) = bounds(t)
                addEdit(s, e, BOAT_1211)
            }
        }

        // 2. Registry.get(Identifier) -> Registry.getHolder(ResourceLocation)
        if (resolved) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "get" || call.arguments.size != 1 || call.typeArguments.isPresent) continue
                val sym = runCatching { call.resolve() }.getOrNull() ?: continue
                val param0 = runCatching { sym.getParam(0).type.describe() }.getOrNull() ?: continue
                if (param0 != IDENTIFIER) continue
                val decl = sym.declaringType()
                val isRegistry = decl.qualifiedName == REGISTRY ||
                    runCatching { decl.allAncestors.any { it.qualifiedName == REGISTRY } }.getOrDefault(false)
                if (!isRegistry) continue
                val (ns, ne) = bounds(call.name)
                if (source.substring(ns, ne) == "get") {
                    addEdit(ns, ne, "getHolder")
                }
            }
        }

        // 3. ItemStack.hurtAndBreak(int, LivingEntity, InteractionHand) ->
        //    ItemStack.hurtAndBreak(int, LivingEntity, LivingEntity.getSlotForHand(hand))
        if (resolved) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "hurtAndBreak" || call.arguments.size != 3) continue
                val sym = runCatching { call.resolve() }.getOrNull() ?: continue
                if (sym.declaringType().qualifiedName != ITEM_STACK) continue
                val param2 = runCatching { sym.getParam(2).type.describe() }.getOrNull() ?: continue
                if (param2 != INTERACTION_HAND) continue
                val (as_, ae) = bounds(call.getArgument(2))
                val handExpr = source.substring(as_, ae)
                addEdit(as_, ae, "net.minecraft.world.entity.LivingEntity.getSlotForHand($handExpr)")
            }
        }

        // 3b. Entity.is(TagKey<EntityType<?>>) -> Entity.getType().is(TagKey<EntityType<?>>)
        if (resolved) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "is" || call.arguments.size != 1 || call.typeArguments.isPresent) continue
                val scope = call.scope.orElse(null) ?: continue
                val scopeType = runCatching { scope.calculateResolvedType() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()
                    ?: continue
                val isEntity = scopeType.qualifiedName == "net.minecraft.world.entity.Entity" ||
                    runCatching { scopeType.allAncestors.any { it.qualifiedName == "net.minecraft.world.entity.Entity" } }.getOrDefault(false)
                if (!isEntity) continue
                val argType = runCatching { call.getArgument(0).calculateResolvedType().describe() }.getOrNull() ?: continue
                if (!argType.startsWith("net.minecraft.tags.TagKey<net.minecraft.world.entity.EntityType<")) continue
                val (ns, ne) = bounds(call.name)
                if (source.substring(ns, ne) == "is") {
                    addEdit(ns, ne, "getType().is")
                }
            }
        }

        // 3c. com.mojang.authlib.GameProfile#name() -> getName(), #id() -> getId() (authlib 7.0.63 -> 6.0.54)
        if (resolved) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                val mName = call.nameAsString
                if ((mName != "name" && mName != "id") || call.arguments.isNotEmpty() || call.typeArguments.isPresent) continue
                val sym = runCatching { call.resolve() }.getOrNull() ?: continue
                if (sym.declaringType().qualifiedName != "com.mojang.authlib.GameProfile") continue
                val (ns, ne) = bounds(call.name)
                if (source.substring(ns, ne) == mName) {
                    addEdit(ns, ne, if (mName == "name") "getName" else "getId")
                }
            }
        }

        // 3c. Mth.sin(double) / Mth.cos(double) (26.1.2) -> Mth.sin(float) / Mth.cos(float) (1.21.1)
        val mthImported = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == MTH }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in setOf("sin", "cos") || call.arguments.size != 1 || call.typeArguments.isPresent) continue
            val isMthDouble = if (resolved) {
                val sym = runCatching { call.resolve() }.getOrNull()
                sym != null &&
                    sym.declaringType().qualifiedName == MTH &&
                    runCatching { sym.getParam(0).type.describe() == "double" }.getOrDefault(false)
            } else {
                val sc = call.scope.orElse(null)?.toString()
                (sc == MTH || (mthImported && sc == "Mth")) &&
                    call.getArgument(0).isCastExpr &&
                    call.getArgument(0).asCastExpr().type.asString() == "double"
            }
            if (!isMthDouble) continue
            val arg0 = call.getArgument(0)
            val argType = if (resolved) runCatching { arg0.calculateResolvedType().describe() }.getOrNull() else "double"
            if (argType != "double") continue
            val (a0s, a0e) = bounds(arg0)
            if (arg0.isCastExpr && arg0.asCastExpr().type.asString() == "double") {
                val inner = arg0.asCastExpr().expression
                val innerType = if (resolved) runCatching { inner.calculateResolvedType().describe() }.getOrNull() else "float"
                val (ins, ine) = bounds(inner)
                val innerText = source.substring(ins, ine)
                if (innerType == "float") {
                    addEdit(a0s, a0e, innerText)
                } else {
                    addEdit(a0s, a0e, "(float) ($innerText)")
                }
            } else {
                addEdit(a0s, a0e, "(float) (${source.substring(a0s, a0e)})")
            }
        }

        // 4. new Tool(rules, defaultSpeed, damagePerBlock, true) -> new Tool(rules, defaultSpeed, damagePerBlock)
        //    Reject literal false or dynamic booleans (1.21.1 Tool has no canDestroyBlocksInCreative field).
        val toolImported = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == TOOL }
        val gameProfileImported = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == GAME_PROFILE }
        val propertyMapImported = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == PROPERTY_MAP }
        val localTypeNames = unit.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java).map { it.nameAsString }.toSet()
        for (ctor in unit.findAll(ObjectCreationExpr::class.java)) {
            if (ctor.anonymousClassBody.isPresent) continue
            // 4a. Authlib 6 -> 4: new GameProfile(id, name, props)
            if (ctor.arguments.size == 3) {
                val isGameProfile = if (resolved) {
                    runCatching { ctor.resolve().declaringType().qualifiedName == GAME_PROFILE }.getOrDefault(false)
                } else {
                    val tn = ctor.type.nameWithScope
                    tn == GAME_PROFILE || (gameProfileImported && tn == "GameProfile" && "GameProfile" !in localTypeNames)
                }
                if (isGameProfile) {
                    val hasNestedPropMap = ctor.findAll(ObjectCreationExpr::class.java).any {
                        it !== ctor && it.arguments.size == 1 && (it.type.nameWithScope == PROPERTY_MAP || it.type.nameWithScope == "PropertyMap")
                    }
                    if (!hasNestedPropMap) {
                        val (cs, ce) = bounds(ctor)
                        val (a0s, a0e) = bounds(ctor.getArgument(0))
                        val (a1s, a1e) = bounds(ctor.getArgument(1))
                        val (a2s, a2e) = bounds(ctor.getArgument(2))
                        val arg0 = source.substring(a0s, a0e)
                        val arg1 = source.substring(a1s, a1e)
                        val arg2 = source.substring(a2s, a2e)
                        val repl = "((java.util.function.BiFunction<$GAME_PROFILE, $PROPERTY_MAP, $GAME_PROFILE>) " +
                            "(__gp, __pm) -> { __gp.getProperties().putAll(__pm); return __gp; })" +
                            ".apply(new $GAME_PROFILE($arg0, $arg1), $arg2)"
                        addEdit(cs, ce, repl)
                    }
                    continue
                }
            }
            // 4b. Authlib 6 -> 4: new PropertyMap(multimap)
            if (ctor.arguments.size == 1) {
                val isPropertyMap = if (resolved) {
                    runCatching { ctor.resolve().declaringType().qualifiedName == PROPERTY_MAP }.getOrDefault(false)
                } else {
                    val tn = ctor.type.nameWithScope
                    tn == PROPERTY_MAP || (propertyMapImported && tn == "PropertyMap" && "PropertyMap" !in localTypeNames)
                }
                if (isPropertyMap) {
                    val (cs, ce) = bounds(ctor)
                    val (a0s, a0e) = bounds(ctor.getArgument(0))
                    val arg0 = source.substring(a0s, a0e)
                    val repl = "((java.util.function.Function<com.google.common.collect.Multimap<String, com.mojang.authlib.properties.Property>, $PROPERTY_MAP>) " +
                        "(__src) -> { $PROPERTY_MAP __pm = new $PROPERTY_MAP(); __pm.putAll(__src); return __pm; })" +
                        ".apply($arg0)"
                    addEdit(cs, ce, repl)
                    continue
                }
            }
            if (ctor.arguments.size != 4) continue
            val isToolType = if (resolved) {
                runCatching { ctor.resolve().declaringType().qualifiedName == TOOL }.getOrDefault(false)
            } else {
                val tn = ctor.type.nameWithScope
                tn == TOOL || (toolImported && tn == "Tool")
            }
            if (!isToolType) continue
            val fourth = ctor.getArgument(3)
            require(fourth.isBooleanLiteralExpr && fourth.asBooleanLiteralExpr().value) {
                "Tool 4-arg constructor with non-true canDestroyBlocksInCreative has no lossless 1.21.1 Tool equivalent"
            }
            val (_, thirdEnd) = bounds(ctor.getArgument(2))
            val (_, fourthEnd) = bounds(fourth)
            addEdit(thirdEnd, fourthEnd, "")
        }

        // 5. Tool.Rule.minesAndDrops(holderGetter.getOrThrow(tagKey), speed) where holderGetter is a local
        //    initialized via BuiltInRegistries.acquireBootstrapRegistrationLookup(BuiltInRegistries.BLOCK)
        if (resolved) {
            for (method in unit.findAll(MethodDeclaration::class.java)) {
                val body = method.body.orElse(null) ?: continue
                val lookupLocals = body.statements.filterIsInstance<ExpressionStmt>().mapNotNull { stmt ->
                    val declExpr = stmt.expression.takeIf { it.isVariableDeclarationExpr }?.asVariableDeclarationExpr()
                        ?: return@mapNotNull null
                    if (declExpr.variables.size != 1) return@mapNotNull null
                    val v = declExpr.getVariable(0)
                    val init = v.initializer.orElse(null)?.takeIf { it.isMethodCallExpr }?.asMethodCallExpr()
                        ?: return@mapNotNull null
                    val sym = runCatching { init.resolve() }.getOrNull() ?: return@mapNotNull null
                    if (sym.declaringType().qualifiedName != BUILTIN_REGISTRIES ||
                        sym.name != "acquireBootstrapRegistrationLookup" ||
                        init.arguments.size != 1
                    ) return@mapNotNull null
                    v.nameAsString to stmt
                }.toMap()
                if (lookupLocals.isEmpty()) continue

                val rewrittenLocals = mutableSetOf<String>()
                for (call in body.findAll(MethodCallExpr::class.java)) {
                    if (call.nameAsString != "minesAndDrops" || call.arguments.size != 2) continue
                    val sym = runCatching { call.resolve() }.getOrNull() ?: continue
                    if (sym.declaringType().qualifiedName != TOOL_RULE) continue
                    val arg0 = call.getArgument(0).takeIf { it.isMethodCallExpr }?.asMethodCallExpr() ?: continue
                    if (arg0.nameAsString != "getOrThrow" || arg0.arguments.size != 1) continue
                    val scopeName = arg0.scope.orElse(null)?.takeIf { it.isNameExpr }?.asNameExpr()?.nameAsString ?: continue
                    if (scopeName !in lookupLocals) continue
                    val tagArg = arg0.getArgument(0)
                    val tagType = runCatching { tagArg.calculateResolvedType().describe() }.getOrNull() ?: continue
                    if (!tagType.startsWith("net.minecraft.tags.TagKey<net.minecraft.world.level.block.Block>")) continue
                    val (a0s, a0e) = bounds(arg0)
                    val (ts, te) = bounds(tagArg)
                    addEdit(a0s, a0e, source.substring(ts, te))
                    rewrittenLocals += scopeName
                }

                for (name in rewrittenLocals) {
                    val declStmt = lookupLocals.getValue(name)
                    val otherUses = body.findAll(NameExpr::class.java).count { it.nameAsString == name }
                    val getOrThrowUses = body.findAll(MethodCallExpr::class.java).count { mc ->
                        mc.nameAsString == "getOrThrow" &&
                            mc.scope.orElse(null)?.takeIf { it.isNameExpr }?.asNameExpr()?.nameAsString == name
                    }
                    if (otherUses == getOrThrowUses) {
                        var (ds, de) = bounds(declStmt)
                        // Trim trailing newline on the removed declaration line for clean formatting.
                        if (de < source.length && source[de] == '\r') de++
                        if (de < source.length && source[de] == '\n') de++
                        while (ds > 0 && (source[ds - 1] == ' ' || source[ds - 1] == '\t')) ds--
                        addEdit(ds, de, "")
                    }
                }
            }
        }

        // 6. Item.appendHoverText(ItemStack, TooltipContext, TooltipDisplay, Consumer<Component>, TooltipFlag)
        //    -> appendHoverText(ItemStack, TooltipContext, List<Component>, TooltipFlag)
        val hasTooltipDisplayImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == TOOLTIP_DISPLAY }
        var rewroteTooltipDisplay = false
        val rewrittenHelpers = mutableSetOf<MethodDeclaration>()
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString != "appendHoverText" || method.parameters.size != 5) continue
            val p2Type = method.getParameter(2).typeAsString
            val isDisplay = p2Type == TOOLTIP_DISPLAY || (hasTooltipDisplayImport && p2Type == "TooltipDisplay")
            if (!isDisplay) continue
            val p3Type = method.getParameter(3).typeAsString
            if (!p3Type.contains("Consumer<") || !p3Type.contains("Component>")) continue
            val body = method.body.orElse(null) ?: continue

            val displayName = method.getParameter(2).nameAsString
            val consumerName = method.getParameter(3).nameAsString
            val superCalls = body.findAll(MethodCallExpr::class.java).filter { mc ->
                mc.nameAsString == "appendHoverText" && mc.scope.orElse(null)?.isSuperExpr == true
            }
            val displayRefs = body.findAll(NameExpr::class.java).filter { it.nameAsString == displayName }
            val allowedDisplayRefs = superCalls.mapNotNull { sc ->
                if (sc.arguments.size == 5) sc.getArgument(2) as? NameExpr else null
            }.filter { it.nameAsString == displayName }
            // Also allow exact pass-through to a same-file static client bridge helper (e.g. ModporterClientOnly.modporterClientAppendHoverText)
            // when the helper itself never reads its TooltipDisplay parameter and uses Consumer<Component> solely via .accept(...).
            val helperPassCalls = mutableListOf<Triple<MethodCallExpr, MethodDeclaration, Int>>()
            val helperAllowedDisplayRefs = mutableListOf<NameExpr>()
            val helperAllowedConsumerRefs = mutableListOf<NameExpr>()
            for (mc in body.findAll(MethodCallExpr::class.java)) {
                if (mc.scope.orElse(null)?.isSuperExpr == true) continue
                if (mc.arguments.size < 5) continue
                val dIdx = mc.arguments.indexOfFirst { (it as? NameExpr)?.nameAsString == displayName }
                if (dIdx < 0 || dIdx + 1 >= mc.arguments.size) continue
                val cArg = mc.getArgument(dIdx + 1) as? NameExpr ?: continue
                if (cArg.nameAsString != consumerName) continue
                val helperMethod = unit.findAll(MethodDeclaration::class.java).firstOrNull { hm ->
                    hm.isStatic &&
                        hm.nameAsString == mc.nameAsString &&
                        hm.parameters.size == mc.arguments.size &&
                        (hm.getParameter(dIdx).typeAsString == TOOLTIP_DISPLAY ||
                            (hasTooltipDisplayImport && hm.getParameter(dIdx).typeAsString == "TooltipDisplay")) &&
                        hm.getParameter(dIdx + 1).typeAsString.contains("Consumer<") &&
                        hm.getParameter(dIdx + 1).typeAsString.contains("Component>")
                } ?: continue
                val hBody = helperMethod.body.orElse(null) ?: continue
                val hDispName = helperMethod.getParameter(dIdx).nameAsString
                val hConsName = helperMethod.getParameter(dIdx + 1).nameAsString
                if (hBody.findAll(NameExpr::class.java).any { it.nameAsString == hDispName }) continue
                val hConsRefs = hBody.findAll(NameExpr::class.java).filter { it.nameAsString == hConsName }
                val hAccepts = mutableListOf<MethodCallExpr>()
                var hAllAccept = true
                for (hr in hConsRefs) {
                    val hp = hr.parentNode.orElse(null) as? MethodCallExpr
                    if (hp == null || hp.scope.orElse(null) !== hr || hp.nameAsString != "accept" || hp.arguments.size != 1) {
                        hAllAccept = false
                        break
                    }
                    hAccepts += hp
                }
                if (!hAllAccept) continue
                helperAllowedDisplayRefs += mc.getArgument(dIdx) as NameExpr
                helperAllowedConsumerRefs += cArg
                helperPassCalls += Triple(mc, helperMethod, dIdx)
                rewrittenHelpers += helperMethod
                val (hp2s, _) = bounds(helperMethod.getParameter(dIdx))
                val (_, hp3e) = bounds(helperMethod.getParameter(dIdx + 1))
                addEdit(hp2s, hp3e, "java.util.List<net.minecraft.network.chat.Component> $hConsName")
                val (ha2s, _) = bounds(mc.getArgument(dIdx))
                val (ha3s, _) = bounds(mc.getArgument(dIdx + 1))
                addEdit(ha2s, ha3s, "")
                for (ha in hAccepts) {
                    val (hns, hne) = bounds(ha.name)
                    addEdit(hns, hne, "add")
                }
            }
            require(displayRefs.all { ref -> allowedDisplayRefs.any { it === ref } || helperAllowedDisplayRefs.any { it === ref } }) {
                "appendHoverText reads TooltipDisplay parameter '$displayName', which has no 1.21.1 equivalent"
            }

            val consumerRefs = body.findAll(NameExpr::class.java).filter { it.nameAsString == consumerName }
            val allowedSuperConsumerRefs = superCalls.mapNotNull { sc ->
                if (sc.arguments.size == 5) sc.getArgument(3) as? NameExpr else null
            }.filter { it.nameAsString == consumerName }
            val acceptCalls = mutableListOf<MethodCallExpr>()
            for (ref in consumerRefs) {
                if (allowedSuperConsumerRefs.any { it === ref } || helperAllowedConsumerRefs.any { it === ref }) continue
                val parentCall = ref.parentNode.orElse(null) as? MethodCallExpr
                require(
                    parentCall != null &&
                        parentCall.scope.orElse(null) === ref &&
                        parentCall.nameAsString == "accept" &&
                        parentCall.arguments.size == 1
                ) {
                    "appendHoverText uses tooltip consumer '$consumerName' beyond .accept(Component)"
                }
                acceptCalls += parentCall
            }

            // Rewrite signature parameters 2 and 3 into `java.util.List<net.minecraft.network.chat.Component> <consumerName>`
            val (p2s, _) = bounds(method.getParameter(2))
            val (_, p3e) = bounds(method.getParameter(3))
            addEdit(p2s, p3e, "java.util.List<net.minecraft.network.chat.Component> $consumerName")

            for (sc in superCalls) {
                if (sc.arguments.size == 5) {
                    val (a2s, _) = bounds(sc.getArgument(2))
                    val (a3s, _) = bounds(sc.getArgument(3))
                    addEdit(a2s, a3s, "")
                }
            }
            for (ac in acceptCalls) {
                val (ns, ne) = bounds(ac.name)
                addEdit(ns, ne, "add")
            }
            rewroteTooltipDisplay = true
        }

        if (rewroteTooltipDisplay && hasTooltipDisplayImport) {
            val remainingDisplayUses = unit.findAll(ClassOrInterfaceType::class.java)
                .filter { it.nameWithScope == "TooltipDisplay" || it.nameWithScope == TOOLTIP_DISPLAY }
                .count { t ->
                    // Ignore the exact parameter nodes we just rewrote (appendHoverText + static bridge helpers).
                    val m = generateSequence<Node>(t) { it.parentNode.orElse(null) }
                        .filterIsInstance<MethodDeclaration>().firstOrNull()
                    m == null || (m !in rewrittenHelpers && (m.nameAsString != "appendHoverText" || m.parameters.size != 5))
                }
            if (remainingDisplayUses == 0) {
                for (imp in unit.imports) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == TOOLTIP_DISPLAY) {
                        var (is_, ie) = bounds(imp)
                        if (ie < source.length && source[ie] == '\r') ie++
                        if (ie < source.length && source[ie] == '\n') ie++
                        addEdit(is_, ie, "")
                    }
                }
            }
        }

        // 7. Symbol-resolved ResourceKey.identifier() -> ResourceKey.location()
        if (resolved) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "identifier" || call.arguments.isNotEmpty() || call.typeArguments.isPresent) continue
                val sym = runCatching { call.resolve() }.getOrNull() ?: continue
                if (sym.declaringType().qualifiedName != RESOURCE_KEY) continue
                val (ns, ne) = bounds(call.name)
                if (source.substring(ns, ne) == "identifier") {
                    addEdit(ns, ne, "location")
                }
            }
        }

        // 8. BlockableEventLoop.schedule(R) -> BlockableEventLoop.tell(R) (e.g. MinecraftServer.schedule(TickTask))
        val mcServerImported = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == MINECRAFT_SERVER }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "schedule" || call.arguments.size != 1 || call.typeArguments.isPresent) continue
            val isEventLoopSchedule = if (resolved) {
                val sym = runCatching { call.resolve() }.getOrNull()
                sym != null && (
                    sym.declaringType().qualifiedName == BLOCKABLE_EVENT_LOOP ||
                        runCatching { sym.declaringType().allAncestors.any { it.qualifiedName == BLOCKABLE_EVENT_LOOP } }.getOrDefault(false)
                    )
            } else {
                val sc = call.scope.orElse(null) as? NameExpr
                mcServerImported && sc != null && isDeclaredAsType(call, sc.nameAsString, setOf("MinecraftServer", MINECRAFT_SERVER))
            }
            if (!isEventLoopSchedule) continue
            val (ns, ne) = bounds(call.name)
            if (source.substring(ns, ne) == "schedule") {
                addEdit(ns, ne, "tell")
            }
        }

        // 9. FMLEnvironment.getDist() -> FMLEnvironment.dist
        val fmlEnvImported = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == FML_ENVIRONMENT }
        val fmlEnvShadowed = "FMLEnvironment" in localTypeNames ||
            unit.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).any { it.nameAsString == "FMLEnvironment" } ||
            unit.findAll(com.github.javaparser.ast.body.Parameter::class.java).any { it.nameAsString == "FMLEnvironment" }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "getDist" || call.arguments.isNotEmpty() || call.typeArguments.isPresent) continue
            val isFmlEnv = if (resolved) {
                val sym = runCatching { call.resolve() }.getOrNull()
                sym != null && sym.declaringType().qualifiedName == FML_ENVIRONMENT
            } else {
                val sc = call.scope.orElse(null)?.toString()
                sc == FML_ENVIRONMENT || (fmlEnvImported && !fmlEnvShadowed && sc == "FMLEnvironment")
            }
            if (!isFmlEnv) continue
            val (ns, _) = bounds(call.name)
            val (_, ce) = bounds(call)
            if (source.substring(ns, ce).startsWith("getDist")) {
                addEdit(ns, ce, "dist")
            }
        }

        // The built-in COMMANDS_GAMEMASTER is HasCommandLevel(GAMEMASTERS).
        // Both SDKs assign level 2. Keep the check on the original command source.
        val permissions = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == PERMISSIONS }
        if (permissions != null && resolved) {
            val uses = unit.findAll(SimpleName::class.java).filter { it.identifier == "Permissions" }
            val name = uses.singleOrNull()?.parentNode?.orElse(null) as? NameExpr
            val field = name?.parentNode?.orElse(null) as? com.github.javaparser.ast.expr.FieldAccessExpr
            val check = field?.parentNode?.orElse(null) as? MethodCallExpr
            val accessor = check?.scope?.orElse(null) as? MethodCallExpr
            val stack = accessor?.scope?.orElse(null) as? NameExpr
            if (field != null && check != null && accessor != null && stack != null &&
                field.nameAsString == "COMMANDS_GAMEMASTER" && check.arguments.singleOrNull() === field &&
                check.nameAsString == "hasPermission" && accessor.nameAsString == "permissions") {
                val constant = field.resolve().asField()
                val getter = accessor.resolve()
                val method = check.resolve()
                require(constant.isStatic && constant.declaringType().qualifiedName == PERMISSIONS &&
                    constant.type.describe() == "net.minecraft.server.permissions.Permission" &&
                    stack.calculateResolvedType().describe() == COMMAND_SOURCE_STACK &&
                    getter.declaringType().qualifiedName == COMMAND_SOURCE_STACK && !getter.isStatic &&
                    getter.numberOfParams == 0 && getter.returnType.describe() == "net.minecraft.server.permissions.PermissionSet" &&
                    method.declaringType().qualifiedName == getter.returnType.describe() && !method.isStatic &&
                    method.numberOfParams == 1 && method.getParam(0).type.describe() == constant.type.describe() &&
                    method.returnType.describe() == "boolean") { "Unproved command permission check" }
                val (cs, ce) = bounds(check)
                val (is_, ie) = bounds(permissions)
                require(source.substring(cs, ce) == "${stack.nameAsString}.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)" &&
                    source.substring(is_, ie) == "import $PERMISSIONS;" && !overlaps(cs, ce) && !overlaps(is_, ie)) {
                    "Ambiguous command permission tokens"
                }
                addEdit(cs, ce, "${stack.nameAsString}.hasPermission(2)")
                addEdit(is_, ie, "")
            }
        }

        // 10. Commands.LEVEL_*.check(stack.permissions()) -> stack.hasPermission(Commands.LEVEL_*)
        //     and Commands.hasPermission(Commands.LEVEL_*) -> Predicate<CommandSourceStack>
        val commandsImported = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == COMMANDS }
        val commandsShadowed = "Commands" in localTypeNames
        val cssImported = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == COMMAND_SOURCE_STACK }
        fun isCommandsLevelField(expr: com.github.javaparser.ast.expr.Expression): Boolean {
            val fa = expr.takeIf { it.isFieldAccessExpr }?.asFieldAccessExpr() ?: return false
            if (fa.nameAsString !in COMMAND_LEVEL_FIELDS) return false
            return if (resolved) {
                runCatching { fa.resolve().asField().declaringType().qualifiedName == COMMANDS }.getOrDefault(false)
            } else {
                val sc = fa.scope.toString()
                sc == COMMANDS || (commandsImported && !commandsShadowed && sc == "Commands")
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "check" && call.arguments.size == 1 && call.typeArguments.isEmpty) {
                val levelExpr = call.scope.orElse(null) ?: continue
                if (!isCommandsLevelField(levelExpr)) continue
                val permCall = call.getArgument(0).takeIf { it.isMethodCallExpr }?.asMethodCallExpr() ?: continue
                if (permCall.nameAsString != "permissions" || permCall.arguments.isNotEmpty() || permCall.typeArguments.isPresent) continue
                val stackExpr = permCall.scope.orElse(null) ?: continue
                val isCss = if (resolved) {
                    val rt = runCatching { stackExpr.calculateResolvedType() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()
                    rt != null && (
                        rt.qualifiedName == COMMAND_SOURCE_STACK ||
                            runCatching { rt.allAncestors.any { it.qualifiedName == COMMAND_SOURCE_STACK } }.getOrDefault(false)
                        )
                } else {
                    cssImported && stackExpr is NameExpr &&
                        isDeclaredAsType(call, stackExpr.nameAsString, setOf("CommandSourceStack", COMMAND_SOURCE_STACK))
                }
                if (!isCss) continue
                val (cs, ce) = bounds(call)
                val (ls, le) = bounds(levelExpr)
                val (ss, se) = bounds(stackExpr)
                val levelText = source.substring(ls, le)
                val rawStack = source.substring(ss, se)
                val safeStack = if (stackExpr is NameExpr || stackExpr.isFieldAccessExpr || stackExpr.isMethodCallExpr) rawStack else "($rawStack)"
                addEdit(cs, ce, "$safeStack.hasPermission($levelText)")
            } else if (call.nameAsString == "hasPermission" && call.arguments.size == 1 && call.typeArguments.isEmpty) {
                val isCmdStatic = if (resolved) {
                    runCatching { call.resolve().declaringType().qualifiedName == COMMANDS }.getOrDefault(false)
                } else {
                    val sc = call.scope.orElse(null)?.toString()
                    sc == COMMANDS || (commandsImported && !commandsShadowed && sc == "Commands")
                }
                if (!isCmdStatic) continue
                val levelExpr = call.getArgument(0)
                if (!isCommandsLevelField(levelExpr)) continue
                val (cs, ce) = bounds(call)
                val (ls, le) = bounds(levelExpr)
                val levelText = source.substring(ls, le)
                addEdit(cs, ce, "((java.util.function.Predicate<$COMMAND_SOURCE_STACK>) (__src) -> __src.hasPermission($levelText))")
            }
        }

        // 11. MinecraftServer.isSingleplayerOwner(player.nameAndId()) -> isSingleplayerOwner(player.getGameProfile())
        val playerTypes = setOf(
            "Player", "ServerPlayer", PLAYER, "net.minecraft.server.level.ServerPlayer"
        )
        val playerImported = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString in setOf(PLAYER, "net.minecraft.server.level.ServerPlayer") }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "isSingleplayerOwner" || call.arguments.size != 1 || call.typeArguments.isPresent) continue
            val arg0 = call.getArgument(0).takeIf { it.isMethodCallExpr }?.asMethodCallExpr() ?: continue
            if (arg0.nameAsString != "nameAndId" || arg0.arguments.isNotEmpty() || arg0.typeArguments.isPresent) continue
            val pScope = arg0.scope.orElse(null) ?: continue
            val valid = if (resolved) {
                val serverOk = runCatching { call.resolve().declaringType().qualifiedName == MINECRAFT_SERVER }.getOrDefault(false)
                val playerRt = runCatching { pScope.calculateResolvedType() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()
                val playerOk = playerRt != null && (
                    playerRt.qualifiedName == PLAYER ||
                        runCatching { playerRt.allAncestors.any { it.qualifiedName == PLAYER } }.getOrDefault(false)
                    )
                serverOk && playerOk
            } else {
                playerImported && pScope is NameExpr && isDeclaredAsType(call, pScope.nameAsString, playerTypes)
            }
            if (!valid) continue
            val (ns, ne) = bounds(arg0.name)
            if (source.substring(ns, ne) == "nameAndId") {
                addEdit(ns, ne, "getGameProfile")
            }
        }

        // 12. ClickEvent.* & HoverEvent.* 26.1.2 record subclasses -> 1.21.1 ClickEvent(Action, String) / HoverEvent(Action, T)
        val clickImported = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == CLICK_EVENT } && "ClickEvent" !in localTypeNames
        val hoverImported = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == HOVER_EVENT } && "HoverEvent" !in localTypeNames
        val clickRef = if (clickImported) "ClickEvent" else CLICK_EVENT
        val hoverRef = if (hoverImported) "HoverEvent" else HOVER_EVENT
        data class ChatEventSpec(val fq: String, val nested: String, val parentFq: String, val prefix: String, val suffix: String)
        val chatSpecs = listOf(
            ChatEventSpec("$CLICK_EVENT.RunCommand", "ClickEvent.RunCommand", CLICK_EVENT, "new $clickRef($clickRef.Action.RUN_COMMAND, ", ")"),
            ChatEventSpec("$CLICK_EVENT.SuggestCommand", "ClickEvent.SuggestCommand", CLICK_EVENT, "new $clickRef($clickRef.Action.SUGGEST_COMMAND, ", ")"),
            ChatEventSpec("$CLICK_EVENT.CopyToClipboard", "ClickEvent.CopyToClipboard", CLICK_EVENT, "new $clickRef($clickRef.Action.COPY_TO_CLIPBOARD, ", ")"),
            ChatEventSpec("$CLICK_EVENT.OpenFile", "ClickEvent.OpenFile", CLICK_EVENT, "new $clickRef($clickRef.Action.OPEN_FILE, ", ")"),
            ChatEventSpec("$CLICK_EVENT.ChangePage", "ClickEvent.ChangePage", CLICK_EVENT, "new $clickRef($clickRef.Action.CHANGE_PAGE, Integer.toString(", "))"),
            ChatEventSpec("$CLICK_EVENT.OpenUrl", "ClickEvent.OpenUrl", CLICK_EVENT, "new $clickRef($clickRef.Action.OPEN_URL, java.util.Objects.requireNonNull(", ").toString())"),
            ChatEventSpec("$HOVER_EVENT.ShowText", "HoverEvent.ShowText", HOVER_EVENT, "new $hoverRef($hoverRef.Action.SHOW_TEXT, ", ")"),
            ChatEventSpec("$HOVER_EVENT.ShowItem", "HoverEvent.ShowItem", HOVER_EVENT, "new $hoverRef($hoverRef.Action.SHOW_ITEM, new $hoverRef.ItemStackInfo(", "))")
        )
        val specByFq = chatSpecs.associateBy { it.fq }
        val directNestedImports = unit.imports
            .filter { !it.isStatic && !it.isAsterisk && it.nameAsString in specByFq }
            .associateBy { it.name.identifier }
        val rewrittenChatCtors = mutableSetOf<ObjectCreationExpr>()
        val rewrittenNestedSimple = mutableSetOf<String>()
        for (ctor in unit.findAll(ObjectCreationExpr::class.java)) {
            if (ctor.anonymousClassBody.isPresent || ctor.arguments.size != 1) continue
            val tn = ctor.type.nameWithScope
            val matchedSpec = if (resolved) {
                val resolvedQ = runCatching { ctor.resolve().declaringType().qualifiedName }.getOrNull()
                if (resolvedQ != null) specByFq[resolvedQ] else null
            } else {
                chatSpecs.firstOrNull { spec ->
                    val simple = spec.fq.substringAfterLast('.')
                    tn == spec.fq ||
                        (tn == spec.nested && ((spec.parentFq == CLICK_EVENT && clickImported) || (spec.parentFq == HOVER_EVENT && hoverImported))) ||
                        (tn == simple && simple !in localTypeNames && directNestedImports[simple]?.nameAsString == spec.fq)
                }
            }
            if (matchedSpec == null) continue
            val (cs, ce) = bounds(ctor)
            val (as_, ae) = bounds(ctor.getArgument(0))
            // Use non-overlapping prefix + suffix edits so nested rewrites inside the argument
            // (e.g. ResourceKey.identifier() -> .location() inside HoverEvent.ShowText) compose cleanly.
            addEdit(cs, as_, matchedSpec.prefix)
            if (source.substring(ae, ce) != matchedSpec.suffix) {
                addEdit(ae, ce, matchedSpec.suffix)
            }
            rewrittenChatCtors += ctor
            if (tn == matchedSpec.fq.substringAfterLast('.')) {
                rewrittenNestedSimple += tn
            }
        }
        // Cleanly remove direct nested imports (e.g. `import ...ClickEvent.RunCommand;`) ONLY when all references were rewritten.
        for ((simple, imp) in directNestedImports) {
            if (simple !in rewrittenNestedSimple) continue
            val otherTypeUses = unit.findAll(ClassOrInterfaceType::class.java).count { t ->
                t.nameWithScope == simple && t.parentNode.orElse(null) !in rewrittenChatCtors
            }
            val otherRefUses = unit.findAll(com.github.javaparser.ast.expr.FieldAccessExpr::class.java).count { it.scope.toString() == simple } +
                unit.findAll(MethodCallExpr::class.java).count { it.scope.map { s -> s.toString() == simple }.orElse(false) } +
                unit.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).count { it.scope.toString() == simple }
            if (otherTypeUses == 0 && otherRefUses == 0) {
                var (is_, ie) = bounds(imp)
                if (ie < source.length && source[ie] == '\r') ie++
                if (ie < source.length && source[ie] == '\n') ie++
                addEdit(is_, ie, "")
            }
        }

        // 13. CompoundTag Optional primitive/string getters with exact 1.21.1 default:
        //     tag.getBoolean(k).orElse(false) -> tag.getBoolean(k), tag.getInt(k).orElse(0) -> tag.getInt(k), etc.
        //     Non-default fallback values (e.g. .orElse(42)) are intentionally NOT stripped.
        val compoundImported = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == COMPOUND_TAG }
        val customDataImported = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.world.item.component.CustomData" }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "orElse" || call.arguments.size != 1 || call.typeArguments.isPresent) continue
            val inner = call.scope.orElse(null)?.takeIf { it.isMethodCallExpr }?.asMethodCallExpr() ?: continue
            val getter = inner.nameAsString
            if (getter !in COMPOUND_OPTIONAL_GETTERS || inner.arguments.size != 1 || inner.typeArguments.isPresent) continue
            if (!isCompoundDefaultLiteral(getter, call.getArgument(0))) continue
            val isCompound = if (resolved) {
                val sym = runCatching { inner.resolve() }.getOrNull()
                sym != null && sym.declaringType().qualifiedName == COMPOUND_TAG
            } else {
                val sc = inner.scope.orElse(null)
                when {
                    compoundImported && sc is NameExpr -> isDeclaredAsType(call, sc.nameAsString, setOf("CompoundTag", COMPOUND_TAG))
                    (compoundImported || customDataImported) && sc is MethodCallExpr -> sc.nameAsString in setOf("copyTag", "getCompound", "getPersistentData")
                    else -> false
                }
            }
            if (!isCompound) continue
            val (_, innerEnd) = bounds(inner)
            val (_, callEnd) = bounds(call)
            addEdit(innerEnd, callEnd, "")
        }

        // 14. PlayerTabOverlay.extractRenderState(GuiGraphicsExtractor, int, Scoreboard, Objective) -> render(...)
        val tabOverlayImported = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == PLAYER_TAB_OVERLAY }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "extractRenderState" || call.arguments.size != 4 || call.typeArguments.isPresent) continue
            val isTabOverlay = if (resolved) {
                runCatching { call.resolve().declaringType().qualifiedName == PLAYER_TAB_OVERLAY }.getOrDefault(false)
            } else {
                val sc = call.scope.orElse(null)
                val scName = when (sc) {
                    is NameExpr -> sc.nameAsString
                    is com.github.javaparser.ast.expr.FieldAccessExpr -> sc.nameAsString
                    else -> null
                }
                tabOverlayImported && scName != null && isDeclaredAsType(call, scName, setOf("PlayerTabOverlay", PLAYER_TAB_OVERLAY))
            }
            if (!isTabOverlay) continue
            val (ns, ne) = bounds(call.name)
            if (source.substring(ns, ne) == "extractRenderState") {
                addEdit(ns, ne, "render")
            }
        }

        // 15. Isolate client-only IConfigScreenFactory registration in common @Mod classes for 1.21.1 RuntimeDistCleaner.
        // NeoForge 26.1.2 removed RuntimeDistCleaner, allowing `modContainer.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new)`
        // directly in common @Mod constructors. On NeoForge 1.21.1 dedicated server, that method reference triggers
        // BootstrapMethodError trying to load client-only Screen unless isolated in a client-guarded inner class.
        val modContainerImported = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == MOD_CONTAINER }
        val cfgFactoryImported = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == CONFIG_SCREEN_FACTORY }
        val cfgScreenImported = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == CONFIGURATION_SCREEN }
        for (stmt in unit.findAll(ExpressionStmt::class.java)) {
            val call = stmt.expression.takeIf { it.isMethodCallExpr }?.asMethodCallExpr() ?: continue
            if (call.nameAsString != "registerExtensionPoint" || call.arguments.size != 2 || call.typeArguments.isPresent) continue
            val mcScope = call.scope.orElse(null) ?: continue
            val arg0 = call.getArgument(0).takeIf { it.isClassExpr }?.asClassExpr() ?: continue
            val arg1 = call.getArgument(1).takeIf { it.isMethodReferenceExpr }?.asMethodReferenceExpr() ?: continue
            if (arg1.identifier != "new" || arg1.typeArguments.isPresent) continue
            val enclosingClass = stmt.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                ?: continue
            val modAnn = enclosingClass.annotations.firstOrNull { a ->
                a.nameAsString == "Mod" || a.nameAsString == "net.neoforged.fml.common.Mod"
            } ?: continue
            // Skip if @Mod is already restricted to Dist.CLIENT.
            if ("Dist.CLIENT" in modAnn.toString()) continue
            // Skip if already inside a client dist guard or anonymous Runnable.
            val parents = generateSequence<Node>(stmt) { it.parentNode.orElse(null) }.toList()
            if (parents.any { it is com.github.javaparser.ast.stmt.IfStmt && ("isClient" in it.condition.toString() || "Dist.CLIENT" in it.condition.toString()) }) continue
            if (parents.any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent }) continue

            val valid = if (resolved) {
                val mcOk = runCatching { call.resolve().declaringType().qualifiedName == MOD_CONTAINER }.getOrDefault(false)
                val facOk = runCatching { arg0.type.resolve().asReferenceType().qualifiedName == CONFIG_SCREEN_FACTORY }.getOrDefault(false)
                val scrOk = runCatching { arg1.scope.calculateResolvedType().asReferenceType().qualifiedName == CONFIGURATION_SCREEN }.getOrDefault(false) ||
                    (arg1.scope.toString() == CONFIGURATION_SCREEN || (cfgScreenImported && arg1.scope.toString() == "ConfigurationScreen"))
                mcOk && facOk && scrOk
            } else {
                val mcName = (mcScope as? NameExpr)?.nameAsString
                val mcOk = mcName != null && (modContainerImported || MOD_CONTAINER in source) &&
                    isDeclaredAsType(call, mcName, setOf("ModContainer", MOD_CONTAINER))
                val facT = arg0.typeAsString
                val facOk = facT == CONFIG_SCREEN_FACTORY || (cfgFactoryImported && facT == "IConfigScreenFactory")
                val scrS = arg1.scope.toString()
                val scrOk = scrS == CONFIGURATION_SCREEN || (cfgScreenImported && scrS == "ConfigurationScreen")
                mcOk && facOk && scrOk
            }
            if (!valid) continue
            val (ss, se) = bounds(stmt)
            val (ms, me) = bounds(mcScope)
            val mcText = source.substring(ms, me)
            val guarded = "if (net.neoforged.fml.loading.FMLEnvironment.dist.isClient()) { " +
                "final $MOD_CONTAINER __mpMc = $mcText; " +
                "new Runnable() { @Override public void run() { " +
                "__mpMc.registerExtensionPoint($CONFIG_SCREEN_FACTORY.class, $CONFIGURATION_SCREEN::new); " +
                "} }.run(); }"
            addEdit(ss, se, guarded)
        }

        // 16. NeoForge 26.1.2 @EventBusSubscriber auto-bus & empty-class semantics -> 1.21.1 explicit Bus semantics:
        //     - On 26.1.2, @EventBusSubscriber on a class with zero @SubscribeEvent methods (and no superclass) is a no-op;
        //       on 1.21.1, EventBus.register(Class) throws IllegalArgumentException. Remove the no-op annotation cleanly.
        //     - On 26.1.2, @EventBusSubscriber without `bus = ...` auto-dispatches IModBusEvent handlers to the MOD bus;
        //       on 1.21.1, omitting `bus` defaults to Bus.GAME. Add explicit `bus = EventBusSubscriber.Bus.MOD` when all
        //       @SubscribeEvent methods are IModBusEvent subtypes, and refuse mixed-bus classes cleanly.
        val ebsImported = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == EVENT_BUS_SUBSCRIBER }
        val subEventImported = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == SUBSCRIBE_EVENT }
        val removedEbsAnns = mutableSetOf<com.github.javaparser.ast.expr.AnnotationExpr>()
        val directImportMap = unit.imports
            .filter { !it.isStatic && !it.isAsterisk }
            .associate { it.name.identifier to it.nameAsString }
        for (cls in unit.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            val ann = cls.annotations.firstOrNull { a ->
                val an = a.nameAsString
                an == EVENT_BUS_SUBSCRIBER || (ebsImported && an == "EventBusSubscriber")
            } ?: continue
            val hasExplicitBus = ann.isNormalAnnotationExpr && ann.asNormalAnnotationExpr().pairs.any { it.nameAsString == "bus" }
            val subMethods = cls.methods.filter { m ->
                m.annotations.any { a ->
                    val an = a.nameAsString
                    an == SUBSCRIBE_EVENT || (subEventImported && an == "SubscribeEvent")
                }
            }
            if (subMethods.isEmpty()) {
                if (cls.extendedTypes.isEmpty()) {
                    var (as_, ae) = bounds(ann)
                    while (as_ > 0 && (source[as_ - 1] == ' ' || source[as_ - 1] == '\t')) as_--
                    if (ae < source.length && source[ae] == '\r') ae++
                    if (ae < source.length && source[ae] == '\n') ae++
                    addEdit(as_, ae, "")
                    removedEbsAnns += ann
                }
                continue
            }
            if (hasExplicitBus) continue
            var modBus = 0
            var gameBus = 0
            var unknown = 0
            for (m in subMethods) {
                if (m.parameters.size != 1) {
                    unknown++
                    continue
                }
                val pType = m.getParameter(0).type
                val isModBus: Boolean? = if (resolved) {
                    val rt = runCatching { pType.resolve() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()
                    if (rt == null) null else {
                        rt.qualifiedName == I_MOD_BUS_EVENT ||
                            runCatching { rt.allAncestors.any { it.qualifiedName == I_MOD_BUS_EVENT } }.getOrDefault(false)
                    }
                } else {
                    val raw = pType.asString()
                    val fqn = when {
                        raw in KNOWN_MOD_BUS_EVENTS -> raw
                        '.' in raw -> {
                            val outer = raw.substringBefore('.')
                            val mappedOuter = directImportMap[outer]
                            if (mappedOuter != null) mappedOuter + "." + raw.substringAfter('.') else raw
                        }
                        else -> directImportMap[raw]
                    }
                    when {
                        fqn == null -> null
                        fqn in KNOWN_MOD_BUS_EVENTS -> true
                        fqn.startsWith("net.neoforged.neoforge.event.") || fqn.startsWith("net.neoforged.neoforge.client.event.") -> false
                        else -> null
                    }
                }
                when (isModBus) {
                    true -> modBus++
                    false -> gameBus++
                    null -> unknown++
                }
            }
            if (modBus > 0 && gameBus > 0) {
                throw IllegalArgumentException(
                    "@EventBusSubscriber class '${cls.nameAsString}' mixes IModBusEvent and game-bus @SubscribeEvent handlers; NeoForge 1.21.1 requires separate bus subscribers"
                )
            }
            if (modBus > 0 && gameBus == 0 && unknown == 0) {
                val busExpr = "bus = $EVENT_BUS_SUBSCRIBER.Bus.MOD"
                val (as_, ae) = bounds(ann)
                val annText = source.substring(as_, ae)
                val replacement = when {
                    ann.isMarkerAnnotationExpr -> "$annText($busExpr)"
                    ann.isSingleMemberAnnotationExpr -> {
                        val (vs, ve) = bounds(ann.asSingleMemberAnnotationExpr().memberValue)
                        "@${ann.nameAsString}(modid = ${source.substring(vs, ve)}, $busExpr)"
                    }
                    ann.isNormalAnnotationExpr -> {
                        val closeIdx = annText.lastIndexOf(')')
                        require(closeIdx > 0) { "Malformed @EventBusSubscriber annotation" }
                        val inner = annText.substring(annText.indexOf('(') + 1, closeIdx).trim()
                        if (inner.isEmpty()) annText.substring(0, closeIdx) + busExpr + ")"
                        else annText.substring(0, closeIdx) + ", $busExpr)"
                    }
                    else -> continue
                }
                addEdit(as_, ae, replacement)
            }
        }
        if (removedEbsAnns.isNotEmpty() && ebsImported) {
            val remainingEbsUses = unit.findAll(com.github.javaparser.ast.expr.AnnotationExpr::class.java)
                .count { it !in removedEbsAnns && (it.nameAsString == "EventBusSubscriber" || it.nameAsString == EVENT_BUS_SUBSCRIBER) } +
                unit.findAll(ClassOrInterfaceType::class.java).count { it.nameWithScope == "EventBusSubscriber" || it.nameWithScope == EVENT_BUS_SUBSCRIBER } +
                unit.findAll(com.github.javaparser.ast.expr.FieldAccessExpr::class.java).count { it.scope.toString().startsWith("EventBusSubscriber") }
            if (remainingEbsUses == 0) {
                for (imp in unit.imports) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == EVENT_BUS_SUBSCRIBER) {
                        var (is_, ie) = bounds(imp)
                        if (ie < source.length && source[ie] == '\r') ie++
                        if (ie < source.length && source[ie] == '\n') ie++
                        addEdit(is_, ie, "")
                    }
                }
            }
        }

        return out
    }

    private fun isDeclaredAsType(anchor: Node, name: String, allowedTypes: Set<String>): Boolean {
        var cur: Node? = anchor.parentNode.orElse(null)
        while (cur != null) {
            if (cur is MethodDeclaration) {
                cur.parameters.firstOrNull { it.nameAsString == name }?.let { return it.typeAsString in allowedTypes }
            }
            if (cur is com.github.javaparser.ast.body.ConstructorDeclaration) {
                cur.parameters.firstOrNull { it.nameAsString == name }?.let { return it.typeAsString in allowedTypes }
            }
            if (cur is com.github.javaparser.ast.stmt.BlockStmt) {
                for (vd in cur.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)) {
                    if (vd.nameAsString == name) return vd.typeAsString in allowedTypes
                }
            }
            if (cur is com.github.javaparser.ast.body.ClassOrInterfaceDeclaration) {
                for (fd in cur.fields) {
                    fd.variables.firstOrNull { it.nameAsString == name }?.let { return it.typeAsString in allowedTypes }
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun isCompoundDefaultLiteral(getter: String, expr: com.github.javaparser.ast.expr.Expression): Boolean {
        fun isZeroInt(e: com.github.javaparser.ast.expr.Expression): Boolean =
            e.isIntegerLiteralExpr && e.asIntegerLiteralExpr().asNumber().toInt() == 0
        fun isZeroNum(e: com.github.javaparser.ast.expr.Expression): Boolean = when {
            e.isIntegerLiteralExpr -> e.asIntegerLiteralExpr().asNumber().toInt() == 0
            e.isLongLiteralExpr -> e.asLongLiteralExpr().asNumber().toLong() == 0L
            e.isDoubleLiteralExpr -> e.asDoubleLiteralExpr().asDouble() == 0.0
            else -> false
        }
        return when (getter) {
            "getBoolean" -> expr.isBooleanLiteralExpr && !expr.asBooleanLiteralExpr().value
            "getByte" -> isZeroInt(expr) || (expr.isCastExpr && expr.asCastExpr().typeAsString == "byte" && isZeroInt(expr.asCastExpr().expression))
            "getShort" -> isZeroInt(expr) || (expr.isCastExpr && expr.asCastExpr().typeAsString == "short" && isZeroInt(expr.asCastExpr().expression))
            "getInt" -> isZeroInt(expr)
            "getLong" -> (expr.isLongLiteralExpr && expr.asLongLiteralExpr().asNumber().toLong() == 0L) || isZeroInt(expr)
            "getFloat", "getDouble" -> isZeroNum(expr)
            "getString" -> expr.isStringLiteralExpr && expr.asStringLiteralExpr().asString().isEmpty()
            else -> false
        }
    }
}
