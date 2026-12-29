package com.modporter.rules.forge189to1710

import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt

internal const val FML = "net.minecraftforge.fml"
internal const val LEGACY = "cpw.mods.fml"
internal const val INIT = "$FML.common.event.FMLInitializationEvent"
internal const val SUBSCRIBE = "$FML.common.eventhandler.SubscribeEvent"
internal const val INPUT = "$FML.common.gameevent.InputEvent"
internal const val TICK = "$FML.common.gameevent.TickEvent"
internal const val CLIENT_REGISTRY = "$FML.client.registry.ClientRegistry"
internal const val FORGE = "net.minecraftforge.common.MinecraftForge"
internal const val CLIENT = "net.minecraft.client.Minecraft"
internal const val PLAYER = "net.minecraft.client.entity.EntityPlayerSP"
internal const val OLD_PLAYER = "net.minecraft.client.entity.EntityClientPlayerMP"
internal const val KEY_BINDING = "net.minecraft.client.settings.KeyBinding"
internal const val GAME_SETTINGS = "net.minecraft.client.settings.GameSettings"
internal const val RENDER_OVERLAY = "net.minecraftforge.client.event.RenderGameOverlayEvent"
internal const val SIDE_ONLY = "$LEGACY.relauncher.SideOnly"
internal const val SIDE_ENUM = "$LEGACY.relauncher.Side"
internal val keyImports = setOf(INIT, SUBSCRIBE, INPUT)
internal val clientFmlImports = setOf(INIT, SUBSCRIBE, INPUT, TICK, CLIENT_REGISTRY)

private val fmlEventTypes = setOf("InputEvent.KeyInputEvent", "TickEvent.ClientTickEvent")
private val forgeEventTypes = setOf("RenderGameOverlayEvent.Post")

private fun isIntCoordinate(expr: Expression): Boolean {
    val e = expr.unwrapped()
    return when (e) {
        is IntegerLiteralExpr -> !e.value.endsWith("L", ignoreCase = true)
        is UnaryExpr -> e.operator in setOf(UnaryExpr.Operator.PLUS, UnaryExpr.Operator.MINUS) && isIntCoordinate(e.expression)
        is NameExpr -> e.declaredType() == "int"
        else -> false
    }
}

// Primitive fields survive SideOnly stripping. Never retain a client linkage in
// either the class initializer or the constructor on a dedicated server.
private fun safePrimitiveInitializer(expr: Expression): Boolean = when (val value = expr.unwrapped()) {
    is BooleanLiteralExpr, is CharLiteralExpr, is IntegerLiteralExpr, is LongLiteralExpr, is DoubleLiteralExpr -> true
    is UnaryExpr -> value.operator in setOf(UnaryExpr.Operator.PLUS, UnaryExpr.Operator.MINUS) &&
        safePrimitiveInitializer(value.expression)
    else -> false
}

/**
 * Game events are posted on the separate FML bus in 1.7.10. Route isolated
 * FML-only listeners to FMLCommonHandler.instance().bus(), and split mixed
 * FML+Forge client listeners across both buses with strict SDK and side proofs.
 */
internal fun JavaPlan.keyListener(clientSideOnly: Boolean = false) {
    val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration
        ?: throw InvalidInput("Expected one key listener class")
    val imports = unit.imports.associateBy { it.nameAsString }
    val usedFml = imports.keys.filter { it in clientFmlImports }.toSet()
    requireInput(owner.isPublic && !owner.isInterface && owner.extendedTypes.isEmpty() &&
        owner.implementedTypes.isEmpty() &&
        unit.findAll(TypeDeclaration::class.java).size == 1 &&
        owner.typeParameters.isEmpty() && owner.methods.all { it.typeParameters.isEmpty() } &&
        unit.imports.none { it.isStatic || it.isAsterisk } &&
        imports.keys.containsAll(setOf(INIT, SUBSCRIBE, MOD, FORGE)) &&
        (INPUT in imports || TICK in imports) &&
        unit.findAll(SimpleName::class.java).none { it.identifier in setOf("cpw", "EntityClientPlayerMP", "SideOnly") } &&
        imports.keys.none { it.startsWith("cpw.") || it.endsWith(".cpw") || it.endsWith(".EntityClientPlayerMP") } &&
        unit.findAll(LambdaExpr::class.java).isEmpty() &&
        unit.findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent }
    ) { "Unproven key listener hierarchy or binding" }

    val fields = owner.members.filterIsInstance<FieldDeclaration>()
    val methods = owner.members.filterIsInstance<MethodDeclaration>()
    requireInput(fields.size + methods.size == owner.members.size) { "Unsupported member in event listener class" }

    // Validate fields: allow compile-time String constants, primitive state, and uninitialized private KeyBinding fields (clientSideOnly).
    val keyBindingFields = mutableSetOf<String>()
    val clientTypedFields = mutableListOf<FieldDeclaration>()
    for (field in fields) {
        requireInput(field.annotations.isEmpty() && field.variables.size == 1) { "Unsupported field declaration in listener" }
        val v = field.variables.single()
        when {
            field.isPublic && field.isStatic && field.isFinal && v.typeAsString == "String" &&
                v.initializer.map { it.isStringLiteralExpr }.orElse(false) -> Unit
            field.isPrivate && v.type.isPrimitiveType -> requireInput(
                v.initializer.map(::safePrimitiveInitializer).orElse(true)
            ) { "Unproven primitive initializer in listener: ${v.nameAsString}" }
            clientSideOnly && field.isPrivate && v.typeAsString == "KeyBinding" && KEY_BINDING in imports &&
                !v.initializer.isPresent -> {
                keyBindingFields += v.nameAsString
                clientTypedFields += field
            }
            else -> throw InvalidInput("Unsupported field in listener: ${v.nameAsString}")
        }
    }

    val lifecycle = methods.singleOrNull { it.annotations.singleOrNull()?.nameAsString == "Mod.EventHandler" }
        ?: throw InvalidInput("Expected one initialization handler")
    val subscribers = methods.filter { it.annotations.singleOrNull()?.nameAsString == "SubscribeEvent" }
    val helpers = methods.filter { it !== lifecycle && it !in subscribers }
    requireInput(subscribers.isNotEmpty()) { "Expected at least one event subscriber" }
    requireInput(helpers.isEmpty() || (clientSideOnly && helpers.all { h ->
        h.isPrivate && !h.isStatic && h.annotations.isEmpty() && h.body.isPresent &&
            h.parameters.none { it.isVarArgs }
    })) { "Unsupported helper method in listener" }

    val initParam = lifecycle.parameters.singleOrNull()
    requireInput(lifecycle.isPublic && !lifecycle.isStatic && lifecycle.type.isVoidType && lifecycle.body.isPresent &&
        lifecycle.annotations.singleOrNull() is MarkerAnnotationExpr &&
        initParam != null && !initParam.isVarArgs && initParam.typeAsString == "FMLInitializationEvent" &&
        lifecycle.findAll(NameExpr::class.java).none { it.nameAsString == initParam.nameAsString }
    ) { "Unsupported initialization handler signature" }

    var hasFmlEvents = false
    var hasForgeEvents = false
    for (sub in subscribers) {
        val arg = sub.parameters.singleOrNull()
        val marker = sub.annotations.singleOrNull()
        requireInput(sub.isPublic && !sub.isStatic && sub.type.isVoidType && sub.body.isPresent &&
            marker is MarkerAnnotationExpr && marker.nameAsString == "SubscribeEvent" &&
            arg != null && !arg.isVarArgs
        ) { "Unsupported event signature" }
        val eventType = arg!!.typeAsString
        when (eventType) {
            in fmlEventTypes -> {
                hasFmlEvents = true
                if (eventType == "InputEvent.KeyInputEvent") {
                    requireInput(INPUT in imports && sub.findAll(NameExpr::class.java).none { it.nameAsString == arg.nameAsString }) {
                        "Unsupported KeyInputEvent use"
                    }
                } else {
                    requireInput(TICK in imports && clientSideOnly) { "TickEvent requires clientSideOnly proof" }
                }
            }
            in forgeEventTypes -> {
                hasForgeEvents = true
                requireInput(RENDER_OVERLAY in imports && clientSideOnly) { "RenderGameOverlayEvent requires clientSideOnly proof" }
            }
            else -> throw InvalidInput("Unsupported event signature, event use or mixed event buses")
        }
    }
    requireInput(hasFmlEvents) { "Expected FML game event subscriber" }
    requireInput(!hasForgeEvents || clientSideOnly) { "Mixed Forge and FML buses require clientSideOnly proof" }

    // Validate init body: exact single MinecraftForge.EVENT_BUS.register(this), plus optional KeyBinding init when clientSideOnly.
    val initStmts = lifecycle.body.get().statements
    var registerStmt: ExpressionStmt? = null
    var registerBus: FieldAccessExpr? = null
    for (stmt in initStmts) {
        val exprStmt = stmt as? ExpressionStmt ?: throw InvalidInput("Unsupported statement in initialization handler")
        val expr = exprStmt.expression
        val call = expr as? MethodCallExpr
        val bus = call?.scope?.orElse(null) as? FieldAccessExpr
        when {
            call != null && call.nameAsString == "register" && !call.typeArguments.isPresent &&
                call.arguments.singleOrNull()?.toString() == "this" && bus?.toString() == "MinecraftForge.EVENT_BUS" -> {
                requireInput(registerStmt == null) { "Expected one direct self-registration on the Forge bus" }
                registerStmt = exprStmt
                registerBus = bus
            }
            clientSideOnly && expr is AssignExpr && expr.operator == AssignExpr.Operator.ASSIGN &&
                (expr.target as? NameExpr)?.nameAsString in keyBindingFields &&
                (expr.value as? ObjectCreationExpr)?.typeAsString == "KeyBinding" -> Unit
            clientSideOnly && call != null && call.scope.map { it.toString() == "ClientRegistry" }.orElse(false) &&
                CLIENT_REGISTRY in imports && call.nameAsString == "registerKeyBinding" &&
                (call.arguments.singleOrNull() as? NameExpr)?.nameAsString in keyBindingFields -> Unit
            else -> throw InvalidInput("Unsupported statement in initialization handler")
        }
    }
    requireInput(registerStmt != null && registerBus != null &&
        unit.findAll(ThisExpr::class.java).size == 1 &&
        unit.findAll(NameExpr::class.java).count { it.nameAsString == "MinecraftForge" } == 1 &&
        unit.findAll(AnnotationExpr::class.java).size == 1 + 1 + subscribers.size
    ) { "Expected one direct self-registration on the Forge bus" }

    val names = unit.findAll(SimpleName::class.java).groupingBy { it.identifier }.eachCount()
    requireInput(names["FMLInitializationEvent"] == 1 && names["SubscribeEvent"] == null) {
        "Unreviewed event type use"
    }

    // Rewrite event bus registration and add Side.CLIENT guard when clientSideOnly = true.
    val fmlBusExpr = "$LEGACY.common.FMLCommonHandler.instance().bus()"
    val guard = "if (${initParam!!.nameAsString}.getSide() != $SIDE_ENUM.CLIENT) return;"
    if (clientSideOnly) {
        val first = initStmts.first()
        if (first === registerStmt) {
            val regReplacement = if (hasForgeEvents) {
                "MinecraftForge.EVENT_BUS.register(this);\n        $fmlBusExpr.register(this);"
            } else {
                "$fmlBusExpr.register(this);"
            }
            replace(first, "$guard\n        $regReplacement", Rule.KEY_INPUT)
        } else {
            replace(first, "$guard\n        $first", Rule.KEY_INPUT)
            if (hasForgeEvents) {
                replace(registerStmt!!, "MinecraftForge.EVENT_BUS.register(this);\n        $fmlBusExpr.register(this);", Rule.KEY_INPUT)
            } else {
                replace(registerBus!!, fmlBusExpr, Rule.KEY_INPUT)
            }
        }
        // Strip client-only fields, subscribers, and client-typed helpers on Dedicated Server via Forge 1.7.10 SideTransformer.
        val sideAnn = "@$SIDE_ONLY($SIDE_ENUM.CLIENT)"
        for (cf in clientTypedFields) {
            val mod = cf.modifiers.firstOrNull() ?: fail(cf, Rule.KEY_INPUT, "Missing modifier on client field")
            replace(mod, "$sideAnn ${mod.keyword.asString()}", Rule.KEY_INPUT)
        }
        for (sub in subscribers) {
            val ann = sub.annotations.single()
            replace(ann, "$sideAnn\n    $ann", Rule.KEY_INPUT)
        }
        for (h in helpers) {
            val mod = h.modifiers.firstOrNull() ?: fail(h, Rule.KEY_INPUT, "Missing modifier on helper")
            replace(mod, "$sideAnn ${mod.keyword.asString()}", Rule.KEY_INPUT)
        }
    } else {
        replace(registerBus!!, fmlBusExpr, Rule.KEY_INPUT)
    }

    for (entry in usedFml) {
        replace(imports.getValue(entry), "import ${entry.replaceFirst(FML, LEGACY)};", Rule.KEY_INPUT)
    }

    // Strictly AST-typed Minecraft.fontRendererObj -> Minecraft.fontRenderer with int-coordinate guard.
    for (access in unit.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == "fontRendererObj" }) {
        val recvType = access.scope.declaredType()
        if (CLIENT in imports && recvType != null && exact(recvType, CLIENT)) {
            val call = access.parent as? MethodCallExpr
            if (call != null && call.scope.orElse(null) === access && call.nameAsString == "drawStringWithShadow") {
                requireInput(call.arguments.size == 4 && isIntCoordinate(call.arguments[1]) && isIntCoordinate(call.arguments[2])) {
                    "FontRenderer.drawStringWithShadow requires integer coordinates in 1.7.10"
                }
            }
            replace(access.name, "fontRenderer", Rule.KEY_INPUT)
        } else if (CLIENT in imports && recvType == null) {
            fail(access, Rule.KEY_INPUT, "Unproven receiver for fontRendererObj")
        }
    }

    if (PLAYER in imports) {
        // The client field narrows the owner. Do not rename a base player,
        // construction, cast, method parameter or an escaping local.
        val players = unit.findAll(VariableDeclarator::class.java).filter { it.typeAsString == "EntityPlayerSP" }
        requireInput(CLIENT in imports && players.isNotEmpty() && names["EntityPlayerSP"] == players.size &&
            names["Minecraft"] == players.size) { "Unproven client player binding" }
        for (player in players) {
            val receiver = player.initializer.orElse(null)
            requireInput(receiver?.toString() == "Minecraft.getMinecraft().thePlayer") { "Expected the client player field" }
            local(player, Rule.KEY_INPUT) { _, reads ->
                for (read in reads) {
                    val use = read.parent
                    val valid = when (use) {
                        is BinaryExpr -> use.operator in setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS) &&
                            (use.left.isNullLiteralExpr || use.right.isNullLiteralExpr)
                        is MethodCallExpr -> use.scope.orElse(null) === read && use.nameAsString == "sendChatMessage" &&
                            use.arguments.singleOrNull() is StringLiteralExpr && use.parent is ExpressionStmt
                        is FieldAccessExpr -> use.scope === read && use.nameAsString == "capabilities" &&
                            (use.parent as? FieldAccessExpr)?.let {
                                it.scope === use && it.nameAsString == "isCreativeMode" &&
                                    it.parent is IfStmt
                            } == true
                        else -> false
                    }
                    if (!valid) fail(read, Rule.KEY_INPUT, "Unsupported client player use")
                }
            }
            replace(player.type, "EntityClientPlayerMP", Rule.KEY_INPUT)
        }
        replace(imports.getValue(PLAYER), "import $OLD_PLAYER;", Rule.KEY_INPUT)
    }
}
