package com.modporter.rules.forge189to1710

import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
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
internal const val FORGE = "net.minecraftforge.common.MinecraftForge"
internal const val CLIENT = "net.minecraft.client.Minecraft"
internal const val PLAYER = "net.minecraft.client.entity.EntityPlayerSP"
internal const val OLD_PLAYER = "net.minecraft.client.entity.EntityClientPlayerMP"
internal val keyImports = setOf(INIT, SUBSCRIBE, INPUT)

/**
 * Game events are posted on the separate FML bus in 1.7.10. Only move a
 * registration whose complete subscriber set consists of key input methods.
 */
internal fun JavaPlan.keyListener() {
    val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration
        ?: throw InvalidInput("Expected one key listener class")
    val imports = unit.imports.associateBy { it.nameAsString }
    requireInput(owner.isPublic && !owner.isInterface && owner.extendedTypes.isEmpty() &&
        owner.implementedTypes.isEmpty() && owner.members.all { it is MethodDeclaration } &&
        unit.findAll(TypeDeclaration::class.java).size == 1 &&
        owner.typeParameters.isEmpty() && owner.methods.all { it.typeParameters.isEmpty() } &&
        unit.imports.none { it.isStatic || it.isAsterisk } &&
        imports.keys.containsAll(keyImports + setOf(MOD, FORGE)) &&
        unit.findAll(SimpleName::class.java).none { it.identifier in setOf("cpw", "EntityClientPlayerMP") } &&
        imports.keys.none { it.startsWith("cpw.") || it.endsWith(".cpw") || it.endsWith(".EntityClientPlayerMP") } &&
        unit.findAll(LambdaExpr::class.java).isEmpty() &&
        unit.findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent }
    ) { "Unproven key listener hierarchy or binding" }
    val handlers = owner.methods
    val lifecycle = handlers.singleOrNull { it.annotations.singleOrNull()?.nameAsString == "Mod.EventHandler" }
        ?: throw InvalidInput("Expected one initialization handler")
    requireInput(handlers.size >= 2 && handlers.all { handler ->
        val arg = handler.parameters.singleOrNull()
        val marker = handler.annotations.singleOrNull()
        val init = handler === lifecycle
        handler.isPublic && !handler.isStatic && handler.type.isVoidType && handler.body.isPresent &&
            marker is MarkerAnnotationExpr && marker.nameAsString == (if (init) "Mod.EventHandler" else "SubscribeEvent") &&
            arg != null && !arg.isVarArgs && arg.typeAsString == (if (init) "FMLInitializationEvent" else "InputEvent.KeyInputEvent") &&
            handler.findAll(NameExpr::class.java).none { it.nameAsString == arg.nameAsString }
    }) { "Unsupported event signature, event use or mixed event buses" }
    val statement = lifecycle.body.get().statements.singleOrNull() as? ExpressionStmt
    val call = statement?.expression as? MethodCallExpr
    val bus = call?.scope?.orElse(null) as? FieldAccessExpr
    requireInput(call != null && call.nameAsString == "register" && !call.typeArguments.isPresent &&
        call.arguments.singleOrNull()?.toString() == "this" && bus?.toString() == "MinecraftForge.EVENT_BUS" &&
        unit.findAll(ThisExpr::class.java).size == 1 &&
        unit.findAll(NameExpr::class.java).count { it.nameAsString == "MinecraftForge" } == 1 &&
        unit.findAll(AnnotationExpr::class.java).size == 1 + handlers.size
    ) { "Expected one direct self-registration on the Forge bus" }
    val names = unit.findAll(SimpleName::class.java).groupingBy { it.identifier }.eachCount()
    requireInput(names["FMLInitializationEvent"] == 1 && names["InputEvent"] == handlers.size - 1 &&
        names["KeyInputEvent"] == handlers.size - 1 && names["SubscribeEvent"] == null) {
        "Unreviewed event type use"
    }
    replace(requireNotNull(bus), "$LEGACY.common.FMLCommonHandler.instance().bus()", Rule.KEY_INPUT)
    for (entry in keyImports) {
        replace(imports.getValue(entry), "import ${entry.replaceFirst(FML, LEGACY)};", Rule.KEY_INPUT)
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
