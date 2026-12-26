package com.modporter.rules.neoforge2612to1211

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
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
            (".get(" in source && ("BuiltInRegistries" in source || "Registry" in source))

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

        return out
    }
}
