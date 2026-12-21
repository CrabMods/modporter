package com.modporter.rules.forge1122to1165

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path

/**
 * Rewrites 1.12.2 SimpleNetworkWrapper/IMessage, Container/GuiContainer, ICommand/CommandBase,
 * and FMLEmbeddedChannel/IGuiHandler subclasses to Forge 1.16.5 without reflection.
 */
internal object Forge1122NetworkGuiConfigCommandRewriter {

    data class Collected(
        val needsCommandBridge: Boolean = false,
        val needsEmbeddedNetworkBridge: Boolean = false,
        val packetWrapperNames: Set<String> = emptySet(),
        val buttonsShadowedFqns: Set<String> = emptySet(),
        val commandSenderMethodParams: Map<Pair<String, Int>, Set<Int>> = emptyMap(),
        val inheritedMessageFqns: Set<String> = emptySet(),
        val inheritedHandlerFqns: Set<String> = emptySet(),
        val legacyChannels: Set<String> = emptySet(),
    )

    private val commandBridgeTypes = mapOf(
        "net.minecraft.command.ICommand" to "ModporterLegacyCommands.ICommand",
        "net.minecraft.command.CommandBase" to "ModporterLegacyCommands.CommandBase",
        "net.minecraft.command.ICommandSender" to "ModporterLegacyCommands.ICommandSender",
        "net.minecraft.command.CommandException" to "ModporterLegacyCommands.CommandException",
        "net.minecraft.command.SyntaxErrorException" to "ModporterLegacyCommands.SyntaxErrorException",
        "net.minecraft.command.WrongUsageException" to "ModporterLegacyCommands.WrongUsageException",
        "net.minecraft.command.CommandNotFoundException" to "ModporterLegacyCommands.CommandNotFoundException",
        "net.minecraft.command.NumberInvalidException" to "ModporterLegacyCommands.NumberInvalidException",
        "net.minecraft.command.PlayerNotFoundException" to "ModporterLegacyCommands.PlayerNotFoundException",
        "net.minecraft.command.EntitySelector" to "ModporterLegacyCommands.EntitySelector",
        "net.minecraft.command.ServerCommandManager" to "ModporterLegacyCommands.ServerCommandManager",
        "net.minecraftforge.client.ClientCommandHandler" to "ModporterLegacyCommands.ClientCommandHandler",
    )

    private val embeddedNetworkTypes = mapOf(
        "net.minecraftforge.fml.common.network.FMLEmbeddedChannel" to "ModporterLegacyNetworkBridge.FMLEmbeddedChannel",
        "net.minecraftforge.fml.common.network.FMLOutboundHandler" to "ModporterLegacyNetworkBridge.FMLOutboundHandler",
        "net.minecraftforge.fml.common.network.FMLOutboundHandler.OutboundTarget" to "ModporterLegacyNetworkBridge.FMLOutboundHandler.OutboundTarget",
        "net.minecraftforge.fml.common.network.internal.FMLProxyPacket" to "ModporterLegacyNetworkBridge.FMLProxyPacket",
        "net.minecraftforge.fml.common.network.handshake.NetworkDispatcher" to "ModporterLegacyNetworkBridge.NetworkDispatcher",
        "net.minecraftforge.fml.common.network.NetworkRegistry.TargetPoint" to "ModporterLegacyNetworkBridge.TargetPoint",
        "net.minecraftforge.fml.common.network.IGuiHandler" to "ModporterLegacyNetworkBridge.IGuiHandler",
        "net.minecraftforge.fml.common.network.ByteBufUtils" to "ModporterLegacyNetworkBridge.ByteBufUtils",
        "net.minecraftforge.fml.common.network.FMLEventChannel" to "ModporterLegacyNetworkBridge.FMLEventChannel",
        "net.minecraftforge.fml.common.network.FMLNetworkEvent" to "ModporterLegacyNetworkBridge.FMLNetworkEvent",
        "net.minecraftforge.fml.common.network.FMLNetworkEvent.CustomPacketEvent" to "ModporterLegacyNetworkBridge.FMLNetworkEvent.CustomPacketEvent",
        "net.minecraftforge.fml.common.network.FMLNetworkEvent.ClientCustomPacketEvent" to "ModporterLegacyNetworkBridge.FMLNetworkEvent.ClientCustomPacketEvent",
        "net.minecraftforge.fml.common.network.FMLNetworkEvent.ServerCustomPacketEvent" to "ModporterLegacyNetworkBridge.FMLNetworkEvent.ServerCustomPacketEvent",
        "net.minecraftforge.fml.common.network.FMLNetworkEvent.ServerConnectionFromClientEvent" to "ModporterLegacyNetworkBridge.FMLNetworkEvent.ServerConnectionFromClientEvent",
        "net.minecraft.client.gui.ScaledResolution" to "ModporterLegacyNetworkBridge.ScaledResolution",
    )

    fun scanProject(units: List<Pair<Path, CompilationUnit>>): Collected {
        var needsCommands = false
        var needsNet = false
        val packetWrapperNames = LinkedHashSet<String>()
        val legacyChannels = LinkedHashSet<String>()
        val buttonsOwners = LinkedHashSet<String>()
        val messageOwners = LinkedHashSet<String>()
        val handlerOwners = LinkedHashSet<String>()
        val superMap = HashMap<String, MutableList<String>>()
        for ((_, cu) in units) {
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val clsFqn = if (pkg.isEmpty()) cls.nameAsString else "$pkg.${cls.nameAsString}"
                if (cls.fields.any { f -> f.variables.any { it.nameAsString == "buttons" } }) {
                    buttonsOwners += clsFqn
                    buttonsOwners += cls.nameAsString
                }
                val implFqns = cls.implementedTypes.map { t -> Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, t).substringBefore('<') }
                if (implFqns.any { it.endsWith("IMessage") }) {
                    messageOwners += clsFqn
                }
                if (implFqns.any { it.endsWith("IMessageHandler") }) {
                    handlerOwners += clsFqn
                }
                for (ext in cls.extendedTypes) {
                    val supFqn = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, ext).substringBefore('<')
                    superMap.getOrPut(supFqn) { mutableListOf() }.add(clsFqn)
                    superMap.getOrPut(ext.nameAsString) { mutableListOf() }.add(clsFqn)
                }
                for (field in cls.fields.filter { it.isStatic && it.isFinal }) {
                    if (field.elementType.asString().substringAfterLast('.') == "SimpleNetworkWrapper" &&
                        Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, field.elementType) ==
                            "net.minecraftforge.fml.common.network.simpleimpl.SimpleNetworkWrapper")
                        for (v in field.variables) legacyChannels += "$clsFqn.${v.nameAsString}"
                }
                val hasOwnSend = cls.methods.any { m ->
                    m.nameAsString in setOf("sendTo", "sendToAll", "sendToAllTracking", "sendToAllTrackingAndSelf", "sendToAllAround", "sendToDimension", "sendToServer")
                }
                if (hasOwnSend) {
                    packetWrapperNames += cls.nameAsString
                    if (pkg.isNotEmpty()) packetWrapperNames += "$pkg.${cls.nameAsString}"
                }
            }
            for (imp in cu.imports) {
                val n = imp.nameAsString
                if (n in commandBridgeTypes) needsCommands = true
                if (n in embeddedNetworkTypes || n == "net.minecraftforge.fml.common.network.internal.FMLNetworkHandler") needsNet = true
            }
            for (call in cu.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString in setOf("registerServerCommand", "registerCommand")) needsCommands = true
                if (call.nameAsString in setOf("newChannel", "newEventDrivenChannel", "registerGuiHandler", "sendToDimension", "sendToAllAround") ||
                    (call.nameAsString == "openGui" && call.arguments.size in setOf(6, 7)) ||
                    (call.nameAsString == "registerMessage" && call.arguments.size == 4 && !call.getArgument(0).toString().endsWith(".class"))
                ) needsNet = true
            }
            if (!needsNet && cu.findAll(ClassOrInterfaceType::class.java).any {
                    it.nameWithScope == "NetworkRegistry.TargetPoint" ||
                        it.nameWithScope == "net.minecraftforge.fml.common.network.NetworkRegistry.TargetPoint"
                }
            ) {
                needsNet = true
            }
        }
        val buttonsShadowedFqns = LinkedHashSet(buttonsOwners)
        val queue = ArrayDeque<String>(buttonsOwners)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            for (sub in superMap[cur].orEmpty()) {
                if (buttonsShadowedFqns.add(sub)) {
                    queue.addLast(sub)
                }
            }
        }
        val commandSenderMethodParams = HashMap<Pair<String, Int>, MutableSet<Int>>()
        for ((_, cu) in units) {
            for (m in cu.findAll(MethodDeclaration::class.java)) {
                val idxs = mutableSetOf<Int>()
                m.parameters.forEachIndexed { idx, param ->
                    val pt = param.type
                    val pSimple = param.typeAsString.substringAfterLast('.')
                    val pFqn = (pt as? ClassOrInterfaceType)?.let { Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it) }
                    if (pSimple == "ICommandSender" ||
                        pFqn in setOf("net.minecraft.command.ICommandSender", "ModporterLegacyCommands.ICommandSender")
                    ) {
                        idxs += idx
                    }
                }
                if (idxs.isNotEmpty()) {
                    commandSenderMethodParams.getOrPut(m.nameAsString to m.parameters.size) { mutableSetOf() } += idxs
                }
            }
        }
        val inheritedMessageFqns = LinkedHashSet<String>()
        val msgQueue = ArrayDeque<String>(messageOwners)
        while (msgQueue.isNotEmpty()) {
            val cur = msgQueue.removeFirst()
            for (sub in superMap[cur].orEmpty()) {
                if (sub !in messageOwners && inheritedMessageFqns.add(sub)) {
                    msgQueue.addLast(sub)
                }
            }
        }
        val inheritedHandlerFqns = LinkedHashSet<String>()
        val handlerQueue = ArrayDeque<String>(handlerOwners)
        while (handlerQueue.isNotEmpty()) {
            val cur = handlerQueue.removeFirst()
            for (sub in superMap[cur].orEmpty()) {
                if (sub !in handlerOwners && inheritedHandlerFqns.add(sub)) {
                    handlerQueue.addLast(sub)
                }
            }
        }
        return Collected(needsCommands, needsNet, packetWrapperNames, buttonsShadowedFqns, commandSenderMethodParams, inheritedMessageFqns, inheritedHandlerFqns, legacyChannels)
    }

    fun rewriteUnit(
        cu: CompilationUnit,
        metadata: Forge1122ModMetadata,
        sdkContext: Forge1122SdkContext?,
        collected: Collected = Collected(),
        projectGuiContainerFqns: Set<String> = emptySet(),
        projectGuiScreenFqns: Set<String> = emptySet(),
        projectAbstractGuiFqns: Set<String> = emptySet(),
        projectContainerFqns: Set<String> = emptySet(),
        projectGuiButtonFqns: Set<String> = emptySet(),
        projectTextFieldFqns: Set<String> = emptySet(),
    ): Boolean {
        var changed = false
        val helperPkg = Forge1122ConfigAndLegacyFmlRewriter.helperPackage(metadata)
        fun pkgOf(simple: String): String = sdkContext?.bridgePackage(simple, helperPkg) ?: helperPkg
        val cmdPkg = pkgOf("ModporterLegacyCommands")
        val netPkg = pkgOf("ModporterLegacyNetworkBridge")
        val cfgPkg = pkgOf("ModporterLegacyGuiConfig")
        val cuPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")

        // Bridge legacy ICommand / CommandBase / ICommandSender classes & registerServerCommand calls
        if (collected.needsCommandBridge) {
            val replacedCmdSimple = LinkedHashMap<String, String>()
            for (imp in cu.imports.toList()) {
                val mapped = commandBridgeTypes[imp.nameAsString] ?: continue
                replacedCmdSimple[imp.name.identifier] = mapped
                imp.remove()
                changed = true
            }
            if (replacedCmdSimple.isNotEmpty() || cu.findAll(MethodCallExpr::class.java).any { it.nameAsString == "registerServerCommand" }) {
                for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                    if (t.findCompilationUnit().isEmpty) continue
                    val mapped = commandBridgeTypes[t.nameWithScope] ?: if (!t.scope.isPresent) replacedCmdSimple[t.nameAsString] else null
                    if (mapped != null && t.nameWithScope != mapped) {
                        t.replace(StaticJavaParser.parseClassOrInterfaceType(mapped))
                        changed = true
                    }
                }
                for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                    if (fa.findCompilationUnit().isEmpty) continue
                    val s = fa.scope.toString()
                    val mapped = commandBridgeTypes[s] ?: replacedCmdSimple[s]
                    if (mapped != null && mapped != s) {
                        fa.setScope(StaticJavaParser.parseExpression(mapped))
                        changed = true
                    }
                }
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val s = call.scope.orElse(null)?.toString() ?: continue
                    val mapped = commandBridgeTypes[s] ?: replacedCmdSimple[s]
                    if (mapped != null && mapped != s) {
                        call.setScope(StaticJavaParser.parseExpression(mapped))
                        changed = true
                    }
                }
                if (cuPkg != cmdPkg && replacedCmdSimple.isNotEmpty()) {
                    cu.addImport("$cmdPkg.ModporterLegacyCommands")
                }
            }
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (call.nameAsString == "registerServerCommand" && call.arguments.size == 1 && call.scope.isPresent) {
                    val evtExpr = call.scope.get()
                    val cmdArg = call.getArgument(0)
                    call.replace(
                        StaticJavaParser.parseExpression(
                            "$cmdPkg.ModporterLegacyCommands.registerServerCommand($evtExpr.getServer().getCommandManager().getDispatcher(), $cmdArg)"
                        )
                    )
                    if (cuPkg != cmdPkg) cu.addImport("$cmdPkg.ModporterLegacyCommands")
                    changed = true
                } else if (call.nameAsString == "registerCommand" && call.arguments.size == 1 && call.scope.isPresent) {
                    var mgrExpr = call.scope.get()
                    while (mgrExpr is com.github.javaparser.ast.expr.EnclosedExpr || mgrExpr is com.github.javaparser.ast.expr.CastExpr) {
                        mgrExpr = when (mgrExpr) {
                            is com.github.javaparser.ast.expr.EnclosedExpr -> mgrExpr.inner
                            is com.github.javaparser.ast.expr.CastExpr -> mgrExpr.expression
                            else -> break
                        }
                    }
                    val isClientCommandHandler = "ClientCommandHandler" in mgrExpr.toString() ||
                        runCatching { mgrExpr.calculateResolvedType().describe() }.getOrNull()?.contains("ClientCommandHandler") == true
                    if (!isClientCommandHandler) {
                        val cmdArg = call.getArgument(0)
                        call.replace(
                            StaticJavaParser.parseExpression(
                                "$cmdPkg.ModporterLegacyCommands.registerServerCommand($mgrExpr.getDispatcher(), $cmdArg)"
                            )
                        )
                        if (cuPkg != cmdPkg) cu.addImport("$cmdPkg.ModporterLegacyCommands")
                        changed = true
                    }
                }
            }
        }

        // Bridge legacy FMLEmbeddedChannel / FMLProxyPacket / IGuiHandler / TargetPoint / NetworkDispatcher / FMLEventChannel / ByteBufUtils
        if (collected.needsEmbeddedNetworkBridge) {
            val usesTargetPointOnly = cu.findAll(ClassOrInterfaceType::class.java).any {
                it.nameWithScope == "NetworkRegistry.TargetPoint" ||
                    it.nameWithScope == "net.minecraftforge.fml.common.network.NetworkRegistry.TargetPoint"
            }
            val usesEmbeddedInCu = cu.imports.any { it.nameAsString in embeddedNetworkTypes } ||
                cu.findAll(MethodCallExpr::class.java).any { it.nameAsString in setOf("newChannel", "newEventDrivenChannel", "registerGuiHandler") } ||
                usesTargetPointOnly
            if (usesEmbeddedInCu) {
                val netMap = LinkedHashMap<String, String>(embeddedNetworkTypes)
                val alsoUsesSimpleChannel = cu.findAll(MethodCallExpr::class.java).any { it.nameAsString in setOf("newSimpleChannel") }
                if (!alsoUsesSimpleChannel) {
                    netMap["net.minecraftforge.fml.common.network.NetworkRegistry"] = "ModporterLegacyNetworkBridge.NetworkRegistry"
                } else {
                    for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                        if (mc.nameAsString == "registerGuiHandler" && mc.scope.map { "NetworkRegistry" in it.toString() }.orElse(false)) {
                            mc.setScope(StaticJavaParser.parseExpression("$netPkg.ModporterLegacyNetworkBridge.NetworkRegistry.INSTANCE"))
                            changed = true
                        }
                    }
                }
                netMap["NetworkRegistry.TargetPoint"] = "ModporterLegacyNetworkBridge.TargetPoint"
                val replacedNetSimple = LinkedHashMap<String, String>()
                for (imp in cu.imports.toList()) {
                    val mapped = netMap[imp.nameAsString] ?: continue
                    replacedNetSimple[imp.name.identifier] = mapped
                    imp.remove()
                    changed = true
                }
                for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                    if (t.findCompilationUnit().isEmpty) continue
                    val mapped = netMap[t.nameWithScope] ?: if (!t.scope.isPresent) {
                        replacedNetSimple[t.nameAsString]
                    } else {
                        replacedNetSimple[t.scope.get().nameWithScope]?.let { "$it.${t.nameAsString}" }
                    }
                    if (mapped != null && t.nameWithScope != mapped) {
                        t.replace(StaticJavaParser.parseClassOrInterfaceType(mapped))
                        changed = true
                    }
                }
                for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                    if (fa.findCompilationUnit().isEmpty) continue
                    val s = fa.scope.toString()
                    val mapped = netMap[s] ?: replacedNetSimple[s]
                    if (mapped != null && mapped != s) {
                        fa.setScope(StaticJavaParser.parseExpression(mapped))
                        changed = true
                    }
                }
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val s = call.scope.orElse(null)?.toString() ?: continue
                    val mapped = netMap[s] ?: replacedNetSimple[s]
                    if (mapped != null && mapped != s) {
                        call.setScope(StaticJavaParser.parseExpression(mapped))
                        changed = true
                    }
                }
                for (mr in cu.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).toList()) {
                    val s = mr.scope.toString()
                    val mapped = netMap[s] ?: replacedNetSimple[s]
                    if (mapped != null && mapped != s) {
                        mr.setScope(com.github.javaparser.ast.expr.TypeExpr(StaticJavaParser.parseClassOrInterfaceType(mapped)))
                        changed = true
                    }
                }
                if (cuPkg != netPkg) {
                    cu.addImport("$netPkg.ModporterLegacyNetworkBridge")
                }
            }
        }

        val importsIMessageBefore = cu.imports.any { it.nameAsString == "net.minecraftforge.fml.common.network.simpleimpl.IMessage" }
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface) continue
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val clsFqn = if (pkg.isEmpty()) cls.nameAsString else "$pkg.${cls.nameAsString}"
            val implNames = cls.implementedTypes.map { t -> Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, t) }
            val superNames = cls.extendedTypes.map { t -> Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, t) }

            val isInheritedMsg = clsFqn in collected.inheritedMessageFqns
            val isInheritedHandler = clsFqn in collected.inheritedHandlerFqns
            if (implNames.any { it.endsWith("IMessage") || it.endsWith("IMessageHandler") } || isInheritedMsg || isInheritedHandler) {
                if (rewriteMessageClass(cls, isInheritedMsg, isInheritedHandler)) {
                    val stillUsesByteBuf = Regex("""\bByteBuf\b""").containsMatchIn(cu.types.joinToString("\n"))
                    cu.imports.removeIf { imp ->
                        (imp.nameAsString == "io.netty.buffer.ByteBuf" && !stillUsesByteBuf) ||
                            imp.nameAsString in setOf(
                                "net.minecraftforge.fml.common.network.simpleimpl.IMessage",
                                "net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler",
                                "net.minecraftforge.fml.common.network.simpleimpl.MessageContext",
                            )
                    }
                    changed = true
                }
            }
            if (clsFqn in projectContainerFqns || superNames.any {
                    it == "net.minecraft.inventory.container.Container" ||
                        it == "net.minecraft.inventory.Container" ||
                        it == "Container" ||
                        sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.inventory.Container") == true ||
                        sdkContext?.targetIndex?.isSubtype(it, "net.minecraft.inventory.Container") == true
                }
            ) {
                if (rewriteContainerClass(cls, superNames)) changed = true
            }
            if (clsFqn in projectGuiContainerFqns || superNames.any {
                    it == "net.minecraft.client.gui.inventory.GuiContainer" ||
                        it == "net.minecraft.client.gui.screen.inventory.ContainerScreen" ||
                        it == "GuiContainer" ||
                        sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.client.gui.inventory.GuiContainer") == true ||
                        sdkContext?.targetIndex?.isSubtype(it, "net.minecraft.client.gui.inventory.GuiContainer") == true
                }
            ) {
                if (rewriteGuiContainerClass(cu, cls, projectContainerFqns, sdkContext, cfgPkg, collected.buttonsShadowedFqns)) changed = true
            } else if (clsFqn in projectGuiScreenFqns || superNames.any {
                    it == "net.minecraft.client.gui.GuiScreen" ||
                        it == "net.minecraft.client.gui.screen.Screen" ||
                        it == "GuiScreen" ||
                        sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.client.gui.GuiScreen") == true ||
                        sdkContext?.targetIndex?.isSubtype(it, "net.minecraft.client.gui.GuiScreen") == true
                }
            ) {
                if (rewriteGuiScreenClass(cu, cls, cfgPkg, collected.buttonsShadowedFqns)) changed = true
            } else if (clsFqn in projectGuiButtonFqns || superNames.any {
                    it == "net.minecraft.client.gui.GuiButton" ||
                        it == "net.minecraft.client.gui.widget.button.Button" ||
                        it == "GuiButton" ||
                        it == "Button" ||
                        sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.client.gui.GuiButton") == true
                }
            ) {
                if (rewriteGuiButtonClass(cu, cls, cfgPkg)) changed = true
            } else if (clsFqn in projectTextFieldFqns || superNames.any {
                    it == "net.minecraft.client.gui.GuiTextField" ||
                        it == "net.minecraft.client.gui.widget.TextFieldWidget" ||
                        it == "GuiTextField" ||
                        it == "TextFieldWidget" ||
                        sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.client.gui.GuiTextField") == true
                }
            ) {
                if (rewriteGuiTextFieldClass(cls)) changed = true
            }

            if (!collected.needsCommandBridge && superNames.any {
                    it == "net.minecraft.command.CommandBase" ||
                        it == "CommandBase" ||
                        sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.command.CommandBase") == true ||
                        sdkContext?.targetIndex?.isSubtype(it, "net.minecraft.command.CommandBase") == true
                }
            ) {
                if (rewriteCommandClass(cu, cls)) changed = true
            }

            if (cls.implementedTypes.any { it.nameAsString == "IToast" || it.nameWithScope.endsWith(".IToast") }) {
                for (method in cls.methods) {
                    if (method.nameAsString == "draw" && method.parameters.size == 2 && method.getParameter(1).typeAsString == "long") {
                        method.setName("func_230444_a_")
                        method.getParameter(0).setType("net.minecraft.client.gui.toasts.ToastGui")
                        val msName = if (method.parameters.any { it.nameAsString == "matrixStack" }) "modporterMatrixStack" else "matrixStack"
                        method.parameters.add(0, com.github.javaparser.ast.body.Parameter(StaticJavaParser.parseType("com.mojang.blaze3d.matrix.MatrixStack"), msName))
                        changed = true
                    }
                }
            }
        }

        // Rewrite project-wide GUI/Font/TextField/ConfirmOpenLink calls
        if (rewriteProjectWideGuiNodes(cu, projectGuiContainerFqns, projectGuiScreenFqns, projectAbstractGuiFqns, sdkContext, projectGuiButtonFqns, projectTextFieldFqns, cfgPkg)) changed = true

        // Upgrade anonymous `new Container() { ... }` -> `new Container(null, 0) { ... }`
        for (oce in cu.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).toList()) {
            if (oce.anonymousClassBody.isPresent && oce.arguments.isEmpty() &&
                oce.type.nameWithScope in setOf("Container", "net.minecraft.inventory.Container", "net.minecraft.inventory.container.Container")
            ) {
                oce.addArgument("null")
                oce.addArgument("0")
                changed = true
            }
        }

        // Upgrade generic packet dispatcher methods (`<T extends Base & IMessageHandler<...>> registerMessage(Class<T> clazz)`) without reflection
        var rewroteGenericDispatcher = false
        for (method in cu.findAll(MethodDeclaration::class.java).toList()) {
            if (method.typeParameters.isEmpty() || method.body.isEmpty) continue
            val classParamIdx = method.parameters.indexOfFirst { p ->
                val t = p.type as? ClassOrInterfaceType
                t != null && t.nameAsString == "Class" && t.typeArguments.orElse(null)?.size == 1
            }
            if (classParamIdx < 0) continue
            val classParam = method.getParameter(classParamIdx)
            val paramType = (classParam.type as ClassOrInterfaceType).typeArguments.get()[0].asString()
            val tp = method.typeParameters.firstOrNull { it.nameAsString == paramType } ?: continue
            val hasHandlerBound = tp.typeBound.any { it.nameAsString == "IMessageHandler" || it.nameWithScope.endsWith(".IMessageHandler") }
            val bodyCallsRegister4 = method.body.get().findAll(MethodCallExpr::class.java).any { c ->
                c.nameAsString == "registerMessage" && c.arguments.size == 4 &&
                    c.getArgument(0).toString() == classParam.nameAsString &&
                    c.getArgument(1).toString() == classParam.nameAsString
            }
            if (!hasHandlerBound && !bodyCallsRegister4) continue

            tp.typeBound.removeIf { it.nameAsString == "IMessageHandler" || it.nameWithScope.endsWith(".IMessageHandler") }
            val handlerBaseType = tp.typeBound.firstOrNull { !it.nameAsString.endsWith("IMessage") }?.nameWithScope ?: paramType
            if (method.parameters.none { it.nameAsString == "modporterFactory" }) {
                method.addParameter("java.util.function.Supplier<$paramType>", "modporterFactory")
                cu.addImport("java.util.function.Supplier")
            }
            val origArity = method.parameters.size - 1
            val methodName = method.nameAsString
            for (site in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (site.nameAsString == methodName && site.arguments.size == origArity) {
                    val clsArg = site.getArgument(classParamIdx)
                    if (clsArg is com.github.javaparser.ast.expr.ClassExpr) {
                        val msgTypeName = clsArg.type.asString()
                        site.addArgument(StaticJavaParser.parseExpression("$msgTypeName::new"))
                    }
                }
            }
            for (c in method.body.get().findAll(MethodCallExpr::class.java).toList()) {
                if (c.nameAsString == "registerMessage" && c.arguments.size == 4 &&
                    c.getArgument(0).toString() == classParam.nameAsString &&
                    c.getArgument(1).toString() == classParam.nameAsString
                ) {
                    val idArg = c.getArgument(2)
                    val sideArg = c.getArgument(3)
                    val dirExpr = if ("CLIENT" in sideArg.toString()) {
                        "java.util.Optional.of(net.minecraftforge.fml.network.NetworkDirection.PLAY_TO_CLIENT)"
                    } else {
                        "java.util.Optional.of(net.minecraftforge.fml.network.NetworkDirection.PLAY_TO_SERVER)"
                    }
                    c.setArguments(
                        NodeList(
                            idArg.clone(),
                            StaticJavaParser.parseExpression(classParam.nameAsString),
                            StaticJavaParser.parseExpression("(modporterMsg, modporterBuf) -> modporterMsg.toBytes(modporterBuf)"),
                            StaticJavaParser.parseExpression("modporterBuf -> { $paramType modporterMsg = modporterFactory.get(); modporterMsg.fromBytes(modporterBuf); return modporterMsg; }"),
                            StaticJavaParser.parseExpression("$handlerBaseType::handle"),
                            StaticJavaParser.parseExpression(dirExpr),
                        )
                    )
                }
            }
            rewroteGenericDispatcher = true
            changed = true
        }
        if (rewroteGenericDispatcher) {
            val bodyText = cu.types.joinToString("\n")
            cu.imports.removeIf { imp ->
                imp.nameAsString in setOf(
                    "net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler",
                    "net.minecraftforge.fml.common.network.simpleimpl.IMessage",
                ) && !Regex("""\b${Regex.escape(imp.name.identifier)}\b""").containsMatchIn(bodyText)
            }
        }

        // Upgrade non-generic packet dispatcher methods (e.g. `registerMessage(Class<? extends BaseMsg> clazz, Dist side)`) without reflection
        for (method in cu.findAll(MethodDeclaration::class.java).toList()) {
            if (method.body.isEmpty || method.parameters.none { it.nameAsString == "modporterFactory" }.not()) continue
            val classParamIdx = method.parameters.indexOfFirst { p ->
                val t = p.type as? ClassOrInterfaceType
                t != null && t.nameAsString == "Class" && t.typeArguments.orElse(null)?.size == 1 &&
                    t.typeArguments.get()[0] is com.github.javaparser.ast.type.WildcardType
            }
            if (classParamIdx < 0) continue
            val classParam = method.getParameter(classParamIdx)
            val wildcard = (classParam.type as ClassOrInterfaceType).typeArguments.get()[0] as com.github.javaparser.ast.type.WildcardType
            val baseMsgType = wildcard.extendedType.orElse(null)?.asString() ?: continue
            val regCall = method.body.get().findAll(MethodCallExpr::class.java).firstOrNull { c ->
                c.nameAsString == "registerMessage" && c.arguments.size == 4 &&
                    c.getArgument(1).toString() == classParam.nameAsString &&
                    !c.getArgument(0).toString().endsWith(".class")
            } ?: continue

            val origArity = method.parameters.size
            method.addParameter("java.util.function.Supplier<? extends $baseMsgType>", "modporterFactory")
            val methodName = method.nameAsString
            for (site in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (site.nameAsString == methodName && site.arguments.size == origArity) {
                    val clsArg = site.getArgument(classParamIdx)
                    if (clsArg is com.github.javaparser.ast.expr.ClassExpr) {
                        val msgTypeName = clsArg.type.asString()
                        site.addArgument(StaticJavaParser.parseExpression("$msgTypeName::new"))
                    }
                }
            }
            val handlerArg = regCall.getArgument(0)
            val idArg = regCall.getArgument(2)
            val sideArg = regCall.getArgument(3)
            val sideStr = sideArg.toString()
            val dirExpr = when {
                "CLIENT" in sideStr ->
                    "java.util.Optional.of(net.minecraftforge.fml.network.NetworkDirection.PLAY_TO_CLIENT)"
                "SERVER" in sideStr ->
                    "java.util.Optional.of(net.minecraftforge.fml.network.NetworkDirection.PLAY_TO_SERVER)"
                else ->
                    "java.util.Optional.of(($sideArg) == net.minecraftforge.api.distmarker.Dist.CLIENT ? net.minecraftforge.fml.network.NetworkDirection.PLAY_TO_CLIENT : net.minecraftforge.fml.network.NetworkDirection.PLAY_TO_SERVER)"
            }
            val localHelperPkg = Forge1122ConfigAndLegacyFmlRewriter.helperPackage(metadata)
            val bridgePkg = sdkContext?.bridgePackage("ModporterLegacyNetworkBridge", localHelperPkg) ?: localHelperPkg
            val regCallScope = regCall.scope.map { it.toString() }.orElse("null")
            regCall.replace(
                StaticJavaParser.parseExpression(
                    "$bridgePkg.ModporterLegacyNetworkBridge.registerLegacyMessage($regCallScope, $idArg, ${classParam.nameAsString}, (modporterMsg, modporterBuf) -> modporterMsg.toBytes(modporterBuf), modporterBuf -> { $baseMsgType modporterMsg = modporterFactory.get(); modporterMsg.fromBytes(modporterBuf); return modporterMsg; }, $handlerArg, $dirExpr)"
                )
            )
            cu.addImport("$bridgePkg.ModporterLegacyNetworkBridge")
            changed = true
        }
        // Convert IMessageHandler<REQ, REPLY> return/parameter types & factory returns into BiConsumer<REQ, Supplier<NetworkEvent.Context>>
        for (m in cu.findAll(MethodDeclaration::class.java).toList()) {
            val retT = m.type as? ClassOrInterfaceType ?: continue
            if (retT.nameAsString == "IMessageHandler" && retT.typeArguments.isPresent && retT.typeArguments.get().size == 2) {
                val reqT = retT.typeArguments.get()[0].asString()
                m.setType("java.util.function.BiConsumer<$reqT, java.util.function.Supplier<net.minecraftforge.fml.network.NetworkEvent.Context>>")
                m.body.ifPresent { body ->
                    for (ret in body.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java)) {
                        val oce = ret.expression.orElse(null) as? com.github.javaparser.ast.expr.ObjectCreationExpr ?: continue
                        if (!oce.anonymousClassBody.isPresent && oce.arguments.isEmpty()) {
                            val handlerClsName = oce.type.nameAsString
                            val targetDecl = cu.findAll(ClassOrInterfaceDeclaration::class.java).firstOrNull { it.nameAsString == handlerClsName }
                            val clientText = targetDecl?.toString().orEmpty()
                            val handlerIsClientOnly = "net.minecraft.client." in clientText ||
                                "Minecraft" in clientText ||
                                "FMLClientHandler" in clientText
                            val inClientIfBranch = ret.findAncestor(com.github.javaparser.ast.stmt.IfStmt::class.java)
                                .map { "CLIENT" in it.condition.toString() }
                                .orElse(false)
                            val replacement = if (handlerIsClientOnly || inClientIfBranch) {
                                "(modporterMsg, modporterCtx) -> { if (net.minecraftforge.fml.loading.FMLEnvironment.dist == net.minecraftforge.api.distmarker.Dist.CLIENT) { ${oce.type.asString()}.handle(modporterMsg, modporterCtx); } }"
                            } else {
                                "${oce.type.asString()}::handle"
                            }
                            ret.setExpression(StaticJavaParser.parseExpression(replacement))
                        }
                    }
                }
                changed = true
            }
        }

        // Rewrite SimpleNetworkWrapper channel creation and dispatch calls
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            when (call.nameAsString) {
                "registerMessage" -> {
                    val scope = call.scope.orElse(null)
                    if (scope != null && call.arguments.size == 4) {
                        val handlerArg = call.getArgument(0)
                        val msgArg = call.getArgument(1)
                        val idArg = call.getArgument(2)
                        val sideArg = call.getArgument(3)
                        if (handlerArg.toString().endsWith(".class") && msgArg.toString().endsWith(".class")) {
                            val handlerCls = handlerArg.toString().removeSuffix(".class")
                            val msgCls = msgArg.toString().removeSuffix(".class")
                            val dirExpr = if ("CLIENT" in sideArg.toString()) {
                                "java.util.Optional.of(net.minecraftforge.fml.network.NetworkDirection.PLAY_TO_CLIENT)"
                            } else {
                                "java.util.Optional.of(net.minecraftforge.fml.network.NetworkDirection.PLAY_TO_SERVER)"
                            }
                            call.setArguments(
                                NodeList(
                                    idArg.clone(),
                                    msgArg.clone(),
                                    StaticJavaParser.parseExpression("$msgCls::encode"),
                                    StaticJavaParser.parseExpression("$msgCls::decode"),
                                    StaticJavaParser.parseExpression("$handlerCls::handle"),
                                    StaticJavaParser.parseExpression(dirExpr),
                                )
                            )
                            changed = true
                        }
                    }
                }
                "newSimpleChannel" -> {
                    val scopeStr = call.scope.orElse(null)?.toString() ?: ""
                    if ("NetworkRegistry" in scopeStr && call.arguments.size == 1) {
                        val chanArg = call.getArgument(0)
                        val modIdRef = if (metadata.mainModClassFqn != null && !metadata.modIdExpr.startsWith("\"") && metadata.modIdExpr.count { it == '.' } < 2) {
                            "${metadata.mainModClassFqn}.${metadata.modIdExpr.substringAfterLast('.')}"
                        } else {
                            metadata.modIdExpr
                        }
                        val chanPathExpr = if (chanArg is com.github.javaparser.ast.expr.StringLiteralExpr) {
                            "\"${chanArg.asString().lowercase()}\""
                        } else if (chanArg.toString() == metadata.modIdExpr || chanArg.toString().endsWith(".MOD_ID")) {
                            modIdRef
                        } else {
                            "($chanArg).toLowerCase(java.util.Locale.ROOT)"
                        }
                        val rlExpr = "new net.minecraft.util.ResourceLocation($modIdRef, $chanPathExpr)"
                        call.replace(
                            StaticJavaParser.parseExpression(
                                "net.minecraftforge.fml.network.NetworkRegistry.newSimpleChannel($rlExpr, () -> \"1\", s -> true, s -> true)"
                            )
                        )
                        changed = true
                    }
                }
                "sendToAll" -> {
                    val scope = call.scope.orElse(null)
                    val sType = scope?.let { runCatching { it.calculateResolvedType().describe() }.getOrNull() }
                    val isCustomWrapper = scope != null &&
                        sType?.substringAfterLast('.') !in setOf("SimpleNetworkWrapper", "SimpleChannel") &&
                        (scope.toString().substringAfterLast('.') in collected.packetWrapperNames || sType in collected.packetWrapperNames)
                    if (scope != null && !isCustomWrapper && call.arguments.size == 1) {
                        call.setName("send")
                        call.setArguments(
                            NodeList(
                                StaticJavaParser.parseExpression("net.minecraftforge.fml.network.PacketDistributor.ALL.noArg()"),
                                call.getArgument(0).clone(),
                            )
                        )
                        changed = true
                    }
                }
                "sendTo" -> {
                    val scope = call.scope.orElse(null)
                    val sType = scope?.let { runCatching { it.calculateResolvedType().describe() }.getOrNull() }
                    val isCustomWrapper = scope != null &&
                        sType?.substringAfterLast('.') !in setOf("SimpleNetworkWrapper", "SimpleChannel") &&
                        (scope.toString().substringAfterLast('.') in collected.packetWrapperNames || sType in collected.packetWrapperNames)
                    if (scope != null && !isCustomWrapper && call.arguments.size == 2) {
                        val msg = call.getArgument(0).clone()
                        val player = call.getArgument(1).clone()
                        call.setName("send")
                        call.setArguments(
                            NodeList(
                                StaticJavaParser.parseExpression("net.minecraftforge.fml.network.PacketDistributor.PLAYER.with(() -> (net.minecraft.entity.player.ServerPlayerEntity) $player)"),
                                msg,
                            )
                        )
                        changed = true
                    }
                }
                "sendToAllTracking" -> {
                    val scope = call.scope.orElse(null)
                    val sType = scope?.let { runCatching { it.calculateResolvedType().describe() }.getOrNull() }
                    val isCustomWrapper = scope != null &&
                        sType?.substringAfterLast('.') !in setOf("SimpleNetworkWrapper", "SimpleChannel") &&
                        (scope.toString().substringAfterLast('.') in collected.packetWrapperNames || sType in collected.packetWrapperNames)
                    if (scope != null && !isCustomWrapper && call.arguments.size == 2) {
                        val msg = call.getArgument(0).clone()
                        val target = call.getArgument(1).clone()
                        val tType = runCatching { target.calculateResolvedType().describe() }.getOrNull()
                            ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, target)
                        val isTargetPoint = (tType != null && "TargetPoint" in tType) ||
                            (target is com.github.javaparser.ast.expr.ObjectCreationExpr && "TargetPoint" in target.type.nameWithScope) ||
                            "TargetPoint" in target.toString() ||
                            target.toString().substringAfterLast('.').endsWith("Point", ignoreCase = true)
                        val statement = call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt
                        val cls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        val receiver = scope.toString().substringBeforeLast('.')
                        val knownChannel = cu.imports.any { imp ->
                            !imp.isStatic && !imp.isAsterisk && imp.name.identifier == receiver &&
                                (imp.nameAsString + "." + scope.toString().substringAfterLast('.')) in collected.legacyChannels
                        }
                        if (knownChannel && !isTargetPoint && msg.isNameExpr && target.isMethodCallExpr &&
                            target.asMethodCallExpr().scope.orElse(null)?.isThisExpr == true &&
                            target.asMethodCallExpr().arguments.isEmpty() && statement != null && statement.expression === call &&
                            cls != null && cls.methods.any { it.nameAsString == target.asMethodCallExpr().nameAsString &&
                                it.parameters.isEmpty() && Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it.type) in
                                    setOf("net.minecraft.entity.EntityLivingBase", "net.minecraft.entity.LivingEntity", "net.minecraft.entity.Entity") } &&
                            !cls.toString().contains("modporterTrackedEntity")
                        ) {
                            // SimpleChannel's tracker casts the chunk source to ServerChunkProvider.
                            // Client replicas run the same entity tick but have no tracking audience.
                            statement.replace(StaticJavaParser.parseStatement("""
                                {
                                    final net.minecraft.entity.Entity modporterTrackedEntity = $target;
                                    if (modporterTrackedEntity.world instanceof net.minecraft.world.server.ServerWorld) {
                                        $scope.send(net.minecraftforge.fml.network.PacketDistributor.TRACKING_ENTITY.with(() -> modporterTrackedEntity), $msg);
                                    }
                                }
                            """.trimIndent()))
                            changed = true
                            continue
                        }
                        val distExpr = if (isTargetPoint) {
                            "$netPkg.ModporterLegacyNetworkBridge.near($target)"
                        } else {
                            "net.minecraftforge.fml.network.PacketDistributor.TRACKING_ENTITY.with(() -> $target)"
                        }
                        call.setName("send")
                        call.setArguments(
                            NodeList(
                                StaticJavaParser.parseExpression(distExpr),
                                msg,
                            )
                        )
                        changed = true
                    }
                }
                "sendToAllTrackingAndSelf" -> {
                    val scope = call.scope.orElse(null)
                    val sType = scope?.let { runCatching { it.calculateResolvedType().describe() }.getOrNull() }
                    val isCustomWrapper = scope != null &&
                        sType?.substringAfterLast('.') !in setOf("SimpleNetworkWrapper", "SimpleChannel") &&
                        (scope.toString().substringAfterLast('.') in collected.packetWrapperNames || sType in collected.packetWrapperNames)
                    if (scope != null && !isCustomWrapper && call.arguments.size == 2) {
                        val msg = call.getArgument(0).clone()
                        val target = call.getArgument(1).clone()
                        call.setName("send")
                        call.setArguments(
                            NodeList(
                                StaticJavaParser.parseExpression("net.minecraftforge.fml.network.PacketDistributor.TRACKING_ENTITY_AND_SELF.with(() -> $target)"),
                                msg,
                            )
                        )
                        changed = true
                    }
                }
                "sendToAllAround" -> {
                    val scope = call.scope.orElse(null)
                    val sType = scope?.let { runCatching { it.calculateResolvedType().describe() }.getOrNull() }
                    val isCustomWrapper = scope != null &&
                        sType?.substringAfterLast('.') !in setOf("SimpleNetworkWrapper", "SimpleChannel") &&
                        (scope.toString().substringAfterLast('.') in collected.packetWrapperNames || sType in collected.packetWrapperNames)
                    if (scope != null && !isCustomWrapper && call.arguments.size == 2) {
                        val msg = call.getArgument(0).clone()
                        val point = call.getArgument(1).clone()
                        call.setName("send")
                        call.setArguments(
                            NodeList(
                                StaticJavaParser.parseExpression("$netPkg.ModporterLegacyNetworkBridge.near($point)"),
                                msg,
                            )
                        )
                        changed = true
                    }
                }
                "sendToDimension" -> {
                    val scope = call.scope.orElse(null)
                    val sType = scope?.let { runCatching { it.calculateResolvedType().describe() }.getOrNull() }
                    val isCustomWrapper = scope != null &&
                        sType?.substringAfterLast('.') !in setOf("SimpleNetworkWrapper", "SimpleChannel") &&
                        (scope.toString().substringAfterLast('.') in collected.packetWrapperNames || sType in collected.packetWrapperNames)
                    if (scope != null && !isCustomWrapper && call.arguments.size == 2) {
                        val msg = call.getArgument(0).clone()
                        val dimId = call.getArgument(1).clone()
                        call.setName("send")
                        call.setArguments(
                            NodeList(
                                StaticJavaParser.parseExpression("net.minecraftforge.fml.network.PacketDistributor.DIMENSION.with(() -> $netPkg.ModporterLegacyNetworkBridge.dimensionKey($dimId))"),
                                msg,
                            )
                        )
                        changed = true
                    }
                }
                "openGui" -> if (call.arguments.size == 6 && call.scope.isPresent) {
                    val player = call.scope.get()
                    call.replace(
                        StaticJavaParser.parseExpression(
                            "$netPkg.ModporterLegacyNetworkBridge.openGui($player, ${call.arguments.joinToString(", ")})"
                        )
                    )
                    cu.imports.removeIf { it.nameAsString == "net.minecraftforge.fml.common.network.internal.FMLNetworkHandler" }
                    changed = true
                } else if (call.arguments.size == 7 &&
                    call.scope.map { it.toString().substringAfterLast('.') == "FMLNetworkHandler" }.orElse(false)
                ) {
                    call.replace(
                        StaticJavaParser.parseExpression(
                            "$netPkg.ModporterLegacyNetworkBridge.openGui(${call.arguments.joinToString(", ")})"
                        )
                    )
                    cu.imports.removeIf { it.nameAsString == "net.minecraftforge.fml.common.network.internal.FMLNetworkHandler" }
                    changed = true
                }
                else -> if (collected.needsCommandBridge && call.nameAsString != "asSender") {
                    val senderParamIndices = collected.commandSenderMethodParams[call.nameAsString to call.arguments.size]
                        ?: if (call.nameAsString == "respond" && !call.scope.isPresent && call.arguments.size >= 2) setOf(0) else null
                    if (senderParamIndices != null) {
                        for (idx in senderParamIndices) {
                            if (idx >= call.arguments.size) continue
                            val arg = call.getArgument(idx)
                            if (arg is com.github.javaparser.ast.expr.NullLiteralExpr) continue
                            if ("asSender(" in arg.toString()) continue
                            val argType = (arg as? com.github.javaparser.ast.expr.CastExpr)?.let {
                                Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it.type)
                            }
                                ?: runCatching { arg.calculateResolvedType().describe() }.getOrNull()
                                ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, arg)
                            val simple = argType?.substringAfterLast('.')
                            val isEntityOrServer = argType != null && "ICommandSender" !in argType && (
                                simple in setOf(
                                    "Entity", "LivingEntity", "EntityLivingBase",
                                    "PlayerEntity", "EntityPlayer", "ServerPlayerEntity", "EntityPlayerMP",
                                    "ClientPlayerEntity", "EntityPlayerSP", "AbstractClientPlayerEntity",
                                    "MinecraftServer",
                                ) ||
                                    sdkContext?.targetIndex?.isSubtype(argType, "net.minecraft.entity.Entity") == true ||
                                    sdkContext?.sourceIndex?.isSubtype(argType, "net.minecraft.entity.Entity") == true ||
                                    sdkContext?.targetIndex?.isSubtype(argType, "net.minecraft.server.MinecraftServer") == true ||
                                    sdkContext?.sourceIndex?.isSubtype(argType, "net.minecraft.server.MinecraftServer") == true
                                )
                            if (isEntityOrServer) {
                                val cmdPkg = sdkContext?.bridgePackage("ModporterLegacyCommands", Forge1122ConfigAndLegacyFmlRewriter.helperPackage(metadata))
                                    ?: Forge1122ConfigAndLegacyFmlRewriter.helperPackage(metadata)
                                call.setArgument(idx, StaticJavaParser.parseExpression("$cmdPkg.ModporterLegacyCommands.asSender($arg)"))
                                changed = true
                            }
                        }
                    }
                }
            }
        }

        // Coalesce consecutive opposite-side bidirectional SimpleChannel.registerMessage pairs into a single Optional.empty() registration
        for (block in cu.findAll(com.github.javaparser.ast.stmt.BlockStmt::class.java)) {
            var i = 0
            while (i + 1 < block.statements.size) {
                val stmtA = block.statements[i] as? com.github.javaparser.ast.stmt.ExpressionStmt
                val stmtB = block.statements[i + 1] as? com.github.javaparser.ast.stmt.ExpressionStmt
                val callA = stmtA?.expression as? MethodCallExpr
                val callB = stmtB?.expression as? MethodCallExpr
                if (callA != null && callB != null &&
                    callA.nameAsString == "registerMessage" && callB.nameAsString == "registerMessage" &&
                    callA.arguments.size == 6 && callB.arguments.size == 6
                ) {
                    val scopeA = callA.scope.map { it.toString() }.orElse("")
                    val scopeB = callB.scope.map { it.toString() }.orElse("")
                    val msgA = callA.getArgument(1).toString()
                    val msgB = callB.getArgument(1).toString()
                    val dirA = callA.getArgument(5).toString()
                    val dirB = callB.getArgument(5).toString()
                    val oppositeDirs = ("PLAY_TO_CLIENT" in dirA && "PLAY_TO_SERVER" in dirB) ||
                        ("PLAY_TO_SERVER" in dirA && "PLAY_TO_CLIENT" in dirB)
                    val idABase = callA.getArgument(0).toString().replace("++", "").trim()
                    val idBBase = callB.getArgument(0).toString().replace("++", "").trim()
                    if (scopeA == scopeB && msgA == msgB && oppositeDirs && idABase == idBBase) {
                        val idA = callA.getArgument(0).toString()
                        val idB = callB.getArgument(0).toString()
                        if ("++" in idB && "++" !in idA) {
                            callA.setArgument(0, callB.getArgument(0).clone())
                        }
                        callA.setArgument(5, StaticJavaParser.parseExpression("java.util.Optional.empty()"))
                        block.statements.removeAt(i + 1)
                        changed = true
                    }
                }
                i++
            }
        }

        // Upgrade standalone MessageContext member accesses (`ctx.getServerHandler().player` -> `ctx.getSender()`, `ctx.getServerHandler()` -> `ctx.getSender()`, `ctx.side` -> `ctx.getDirection().getReceptionSide()`) and leftover `IMessage` type usages
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            val sc = fa.scope
            if (fa.nameAsString == "player" && sc is MethodCallExpr && sc.nameAsString == "getServerHandler" && sc.arguments.isEmpty() && sc.scope.isPresent) {
                fa.replace(StaticJavaParser.parseExpression("${sc.scope.get()}.getSender()"))
                changed = true
            } else if (fa.nameAsString == "side") {
                val sType = runCatching { sc.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, sc)
                if (sType != null && ("MessageContext" in sType || "NetworkEvent.Context" in sType || "NetworkEvent\$Context" in sType)) {
                    val parent = fa.parentNode.orElse(null)
                    if (parent is MethodCallExpr && parent.scope.orElse(null) === fa) {
                        fa.replace(StaticJavaParser.parseExpression("$sc.getDirection().getReceptionSide()"))
                    } else {
                        fa.replace(StaticJavaParser.parseExpression("($sc.getDirection().getReceptionSide().isClient() ? net.minecraftforge.api.distmarker.Dist.CLIENT : net.minecraftforge.api.distmarker.Dist.DEDICATED_SERVER)"))
                    }
                    changed = true
                }
            }
        }
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString == "getServerHandler" && call.arguments.isEmpty() && call.scope.isPresent) {
                val sc = call.scope.get()
                val sType = runCatching { sc.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, sc)
                if (sType != null && ("MessageContext" in sType || "NetworkEvent.Context" in sType || "NetworkEvent\$Context" in sType)) {
                    call.setName("getSender")
                    changed = true
                }
            }
        }
        val importsIMessage = importsIMessageBefore || cu.imports.any { it.nameAsString == "net.minecraftforge.fml.common.network.simpleimpl.IMessage" }
        for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            if (t.findCompilationUnit().isEmpty) continue
            val p = t.parentNode.orElse(null)
            if (p is ClassOrInterfaceDeclaration && t in p.implementedTypes) continue
            if (t.nameWithScope == "net.minecraftforge.fml.common.network.simpleimpl.IMessage" ||
                (importsIMessage && !t.scope.isPresent && t.nameAsString == "IMessage")
            ) {
                t.replace(StaticJavaParser.parseClassOrInterfaceType("Object"))
                changed = true
            }
        }
        if (importsIMessage && cu.imports.removeIf { it.nameAsString == "net.minecraftforge.fml.common.network.simpleimpl.IMessage" }) {
            changed = true
        }

        return changed
    }

    private fun rewriteMessageClass(
        cls: ClassOrInterfaceDeclaration,
        isInheritedMsg: Boolean = false,
        isInheritedHandler: Boolean = false,
    ): Boolean {
        val isMsg = cls.implementedTypes.any { it.nameAsString == "IMessage" } || isInheritedMsg
        val isHandler = cls.implementedTypes.any { it.nameAsString == "IMessageHandler" } || isInheritedHandler
        if (!isMsg && !isHandler) return false

        cls.implementedTypes.removeIf { it.nameAsString == "IMessage" || it.nameAsString == "IMessageHandler" }

        if (isMsg) {
            for (method in cls.methods) {
                if (method.nameAsString in setOf("fromBytes", "toBytes") && method.parameters.size == 1) {
                    method.annotations.removeIf { it.nameAsString == "Override" }
                    method.getParameter(0).setType("net.minecraft.network.PacketBuffer")
                }
            }
            val clsName = cls.nameAsString
            val hasToBytes = cls.methods.any { it.nameAsString == "toBytes" && it.parameters.size == 1 }
            if ((!cls.isAbstract || hasToBytes) && cls.methods.none { it.nameAsString == "encode" }) {
                val enc = cls.addMethod("encode", Modifier.Keyword.PUBLIC, Modifier.Keyword.STATIC)
                enc.addParameter(clsName, "msg")
                enc.addParameter("net.minecraft.network.PacketBuffer", "buf")
                enc.body.ifPresent { b -> b.addStatement(StaticJavaParser.parseStatement("msg.toBytes(buf);")) }
            }
            if (!cls.isAbstract && cls.methods.none { it.nameAsString == "decode" }) {
                val dec = cls.addMethod("decode", Modifier.Keyword.PUBLIC, Modifier.Keyword.STATIC)
                dec.setType(clsName)
                dec.addParameter("net.minecraft.network.PacketBuffer", "buf")
                dec.body.ifPresent { b ->
                    b.addStatement(StaticJavaParser.parseStatement("$clsName msg = new $clsName();"))
                    b.addStatement(StaticJavaParser.parseStatement("msg.fromBytes(buf);"))
                    b.addStatement(StaticJavaParser.parseStatement("return msg;"))
                }
            }
        }

        // Convert IMessageHandler.onMessage(msg, ctx) -> handle(msg, Supplier<NetworkEvent.Context>)
        val onMessage = cls.methods.firstOrNull { it.nameAsString == "onMessage" && it.parameters.size == 2 }
        if (onMessage != null) {
            val isClientOnlyHandler = onMessage.annotations.any { ann ->
                ann.nameAsString.substringAfterLast('.') in setOf("SideOnly", "OnlyIn") && "CLIENT" in ann.toString()
            } || (isHandler && !isMsg && cls.annotations.any { ann ->
                ann.nameAsString.substringAfterLast('.') in setOf("SideOnly", "OnlyIn") && "CLIENT" in ann.toString()
            })
            onMessage.annotations.removeIf { ann ->
                ann.nameAsString == "Override" ||
                    (isClientOnlyHandler && ann.nameAsString.substringAfterLast('.') in setOf("SideOnly", "OnlyIn"))
            }
            if (isHandler && !isMsg && isClientOnlyHandler) {
                cls.annotations.removeIf { ann ->
                    ann.nameAsString.substringAfterLast('.') in setOf("SideOnly", "OnlyIn")
                }
            }
            val msgParam = onMessage.getParameter(0)
            val msgType = msgParam.typeAsString
            val msgName = msgParam.nameAsString
            val ctxName = onMessage.getParameter(1).nameAsString
            onMessage.setName("handle")
            onMessage.setModifiers(Modifier.Keyword.PUBLIC, Modifier.Keyword.STATIC)
            if (cls.typeParameters.isNotEmpty() && onMessage.typeParameters.isEmpty()) {
                onMessage.setTypeParameters(NodeList(cls.typeParameters.map { it.clone() }))
            }
            onMessage.setType("void")
            onMessage.parameters.clear()
            onMessage.addParameter(msgType, msgName)
            onMessage.addParameter("java.util.function.Supplier<net.minecraftforge.fml.network.NetworkEvent.Context>", "ctxSupplier")
            val body = BlockStmt()
            body.addStatement(StaticJavaParser.parseStatement("net.minecraftforge.fml.network.NetworkEvent.Context $ctxName = ctxSupplier.get();"))
            val workBody = BlockStmt()
            onMessage.body.ifPresent { orig ->
                for (stmt in orig.statements) {
                    workBody.addStatement(stmt.clone())
                }
            }
            for (ret in workBody.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java).toList()) {
                var anc: com.github.javaparser.ast.Node? = ret.parentNode.orElse(null)
                var crossedBoundary = false
                while (anc != null && anc !== workBody) {
                    if (anc is com.github.javaparser.ast.expr.LambdaExpr ||
                        anc is com.github.javaparser.ast.expr.ObjectCreationExpr ||
                        anc is com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
                    ) {
                        crossedBoundary = true
                        break
                    }
                    anc = anc.parentNode.orElse(null)
                }
                if (!crossedBoundary && ret.expression.isPresent) {
                    ret.removeExpression()
                }
            }
            val lastWorkStmt = workBody.statements.lastOrNull() as? com.github.javaparser.ast.stmt.ReturnStmt
            if (lastWorkStmt != null && !lastWorkStmt.expression.isPresent) {
                lastWorkStmt.remove()
            }
            val instanceFields = cls.fields.filter { !it.isStatic }.flatMap { f -> f.variables.map { it.nameAsString } }.toSet()
            val instanceMethodsByKey = cls.methods
                .filter { it !== onMessage && !it.isStatic }
                .groupBy { it.nameAsString to it.parameters.size }
            fun canPromoteToStatic(m: MethodDeclaration, visiting: MutableSet<Pair<String, Int>>): Boolean {
                val key = m.nameAsString to m.parameters.size
                if (!visiting.add(key)) return true
                val b = m.body.orElse(null) ?: return false
                if (b.findAll(com.github.javaparser.ast.expr.ThisExpr::class.java).isNotEmpty()) return false
                if (b.findAll(com.github.javaparser.ast.expr.SuperExpr::class.java).isNotEmpty()) return false
                val localNames = m.parameters.map { it.nameAsString }.toMutableSet()
                for (vd in b.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)) {
                    localNames += vd.nameAsString
                }
                if (b.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).any { ne ->
                        ne.nameAsString in instanceFields && ne.nameAsString !in localNames
                    }
                ) return false
                for (mc in b.findAll(MethodCallExpr::class.java)) {
                    if (mc.scope.isPresent) continue
                    val targetKey = mc.nameAsString to mc.arguments.size
                    val targets = instanceMethodsByKey[targetKey].orEmpty()
                    if (targets.isEmpty()) return false
                    if (targets.any { !canPromoteToStatic(it, visiting) }) return false
                }
                return true
            }
            val toPromote = LinkedHashSet<MethodDeclaration>()
            for (mc in workBody.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.scope.isPresent) continue
                val targets = instanceMethodsByKey[mc.nameAsString to mc.arguments.size].orEmpty()
                if (targets.isEmpty()) continue
                if (targets.all { canPromoteToStatic(it, mutableSetOf()) }) {
                    toPromote += targets
                } else if (msgType == cls.nameAsString) {
                    mc.setScope(com.github.javaparser.ast.expr.NameExpr(msgName))
                }
            }
            for (m in toPromote) {
                if (!m.isStatic) m.addModifier(Modifier.Keyword.STATIC)
            }
            if (isClientOnlyHandler) {
                for (m in cls.methods) {
                    if (m !== onMessage && m.isPrivate && m.annotations.any { it.nameAsString.substringAfterLast('.') in setOf("SideOnly", "OnlyIn") }) {
                        m.modifiers.removeIf { it.keyword == Modifier.Keyword.PRIVATE }
                    }
                }
                val handlerClsName = "ModporterClientPacketHandler"
                if (cls.members.none { it is ClassOrInterfaceDeclaration && it.nameAsString == handlerClsName }) {
                    val nested = StaticJavaParser.parseBodyDeclaration(
                        """
                        @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
                        private static final class $handlerClsName {
                            private $handlerClsName() {}
                        }
                        """.trimIndent()
                    ) as ClassOrInterfaceDeclaration
                    val runMethod = nested.addMethod("run", Modifier.Keyword.PRIVATE, Modifier.Keyword.STATIC)
                    if (onMessage.typeParameters.isNotEmpty()) {
                        runMethod.setTypeParameters(NodeList(onMessage.typeParameters.map { it.clone() }))
                    }
                    runMethod.setType("void")
                    runMethod.addParameter(msgType, msgName)
                    runMethod.addParameter("net.minecraftforge.fml.network.NetworkEvent.Context", ctxName)
                    runMethod.setBody(workBody)
                    cls.addMember(nested)
                }
                body.addStatement(StaticJavaParser.parseStatement("$ctxName.enqueueWork(() -> net.minecraftforge.fml.DistExecutor.unsafeRunWhenOn(net.minecraftforge.api.distmarker.Dist.CLIENT, () -> () -> $handlerClsName.run($msgName, $ctxName)));"))
            } else {
                body.addStatement(StaticJavaParser.parseStatement("$ctxName.enqueueWork(() -> $workBody);"))
            }
            body.addStatement(StaticJavaParser.parseStatement("$ctxName.setPacketHandled(true);"))
            onMessage.setBody(body)
        }

        return true
    }

    private fun rewriteContainerClass(cls: ClassOrInterfaceDeclaration, superNames: List<String> = emptyList()): Boolean {
        var changed = false
        val isDirectContainer = superNames.any {
            it == "net.minecraft.inventory.container.Container" ||
                it == "net.minecraft.inventory.Container" ||
                it == "Container"
        }
        if (isDirectContainer) {
            if (cls.constructors.isEmpty()) {
                val ctor = cls.addConstructor(Modifier.Keyword.PUBLIC)
                ctor.body.addStatement(StaticJavaParser.parseExplicitConstructorInvocationStmt("super(null, 0);"))
                changed = true
            } else {
                for (ctor in cls.constructors) {
                    val firstStmt = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
                    if (firstStmt == null) {
                        ctor.body.addStatement(0, StaticJavaParser.parseExplicitConstructorInvocationStmt("super(null, 0);"))
                        changed = true
                    } else if (!firstStmt.isThis && firstStmt.arguments.isEmpty()) {
                        firstStmt.setArguments(NodeList(StaticJavaParser.parseExpression("null"), StaticJavaParser.parseExpression("0")))
                        changed = true
                    }
                }
            }
        }
        for (ne in cls.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).toList()) {
            if (ne.findCompilationUnit().isEmpty || ne.nameAsString != "inventoryItemStacks") continue
            val p = ne.parentNode.orElse(null)
            if (p is FieldAccessExpr && p.name === ne) continue
            if (p is MethodCallExpr && p.name === ne) continue
            ne.replace(StaticJavaParser.parseExpression("this.getInventory()"))
            changed = true
        }
        for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty || fa.nameAsString != "inventoryItemStacks") continue
            if (fa.scope.toString() in setOf("this", "super")) {
                fa.replace(StaticJavaParser.parseExpression("this.getInventory()"))
                changed = true
            }
        }
        for (stmt in cls.findAll(ExpressionStmt::class.java).toList()) {
            val call = stmt.expression as? MethodCallExpr ?: continue
            if (call.nameAsString == "sendAllWindowProperties" && call.arguments.size == 2) {
                if (stmt.parentNode.orElse(null) is BlockStmt) stmt.remove() else stmt.replace(BlockStmt())
                changed = true
            }
        }
        for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString == "addSlotToContainer" && call.arguments.size == 1 && call.scope.map { it.toString() == "this" }.orElse(true)) {
                call.setName("addSlot")
                changed = true
            }
        }
        return changed
    }

    private fun rewriteGuiContainerClass(
        cu: CompilationUnit,
        cls: ClassOrInterfaceDeclaration,
        projectContainerFqns: Set<String> = emptySet(),
        sdkContext: Forge1122SdkContext? = null,
        cfgPkg: String = "",
        buttonsShadowedFqns: Set<String> = emptySet(),
    ): Boolean {
        var changed = false
        for (ext in cls.extendedTypes) {
            if (ext.nameAsString in setOf("GuiContainer", "ContainerScreen") && ext.typeArguments.isEmpty) {
                val containerType = inferContainerTypeFromCtor(cu, cls, projectContainerFqns, sdkContext) ?: "net.minecraft.inventory.container.Container"
                ext.setName("net.minecraft.client.gui.screen.inventory.ContainerScreen")
                ext.setTypeArguments(StaticJavaParser.parseType(containerType))
                changed = true
            }
        }
        for (ctor in cls.constructors) {
            val superStmt = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
            if (superStmt != null && !superStmt.isThis && superStmt.arguments.size == 1 && "ContainerScreen" in cls.extendedTypes.toString()) {
                val existingInvParam = ctor.parameters.firstOrNull { "PlayerInventory" in it.typeAsString || "InventoryPlayer" in it.typeAsString }
                if (existingInvParam == null) {
                    ctor.addParameter("net.minecraft.entity.player.PlayerInventory", "inv")
                    ctor.addParameter("net.minecraft.util.text.ITextComponent", "titleIn")
                    superStmt.addArgument("inv")
                    superStmt.addArgument("titleIn")
                    if (!cls.isFinal) {
                        val compat = cls.addConstructor(Modifier.Keyword.PUBLIC)
                        ctor.parameters.dropLast(2).forEach { compat.addParameter(it.clone()) }
                        val fwdArgs = ctor.parameters.dropLast(2).map { it.nameAsString } +
                            listOf("net.minecraft.client.Minecraft.getInstance().player.inventory", "new net.minecraft.util.text.StringTextComponent(\"\")")
                        compat.body.addStatement(StaticJavaParser.parseExplicitConstructorInvocationStmt("this(${fwdArgs.joinToString(", ")});"))
                    }
                    changed = true
                } else if (ctor.parameters.none { "ITextComponent" in it.typeAsString }) {
                    val origParams = ctor.parameters.map { it.clone() }
                    val invName = existingInvParam.nameAsString
                    val titleName = if (ctor.parameters.any { it.nameAsString == "titleIn" }) "modporterTitleIn" else "titleIn"
                    ctor.addParameter("net.minecraft.util.text.ITextComponent", titleName)
                    superStmt.addArgument(invName)
                    superStmt.addArgument(titleName)
                    if (!cls.isFinal) {
                        val compat = cls.addConstructor(Modifier.Keyword.PUBLIC)
                        origParams.forEach { compat.addParameter(it.clone()) }
                        val fwdArgs = origParams.map { it.nameAsString } +
                            listOf("new net.minecraft.util.text.StringTextComponent(\"\")")
                        compat.body.addStatement(StaticJavaParser.parseExplicitConstructorInvocationStmt("this(${fwdArgs.joinToString(", ")});"))
                    }
                    changed = true
                }
            }
        }
        if (rewriteScreenAndContainerMembers(cu, cls, cfgPkg, buttonsShadowedFqns)) changed = true
        return changed
    }

    private fun rewriteGuiScreenClass(cu: CompilationUnit, cls: ClassOrInterfaceDeclaration, cfgPkg: String = "", buttonsShadowedFqns: Set<String> = emptySet()): Boolean {
        var changed = false
        val immediateSuper = cls.extendedTypes.firstOrNull()?.nameAsString
        if (immediateSuper in setOf("GuiScreen", "Screen")) {
            if (cls.constructors.isEmpty()) {
                val c = cls.addConstructor(Modifier.Keyword.PUBLIC)
                c.body.addStatement(StaticJavaParser.parseExplicitConstructorInvocationStmt("super(net.minecraft.util.text.StringTextComponent.EMPTY);"))
                changed = true
            } else {
                for (ctor in cls.constructors) {
                    val first = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
                    if (first == null) {
                        ctor.body.addStatement(0, StaticJavaParser.parseExplicitConstructorInvocationStmt("super(net.minecraft.util.text.StringTextComponent.EMPTY);"))
                        changed = true
                    } else if (!first.isThis && first.arguments.isEmpty()) {
                        first.addArgument("net.minecraft.util.text.StringTextComponent.EMPTY")
                        changed = true
                    }
                }
            }
        }
        if (rewriteScreenAndContainerMembers(cu, cls, cfgPkg, buttonsShadowedFqns)) changed = true
        return changed
    }

    private fun rewriteGuiTextFieldClass(cls: ClassOrInterfaceDeclaration): Boolean {
        var changed = false
        if (cls.extendedTypes.firstOrNull()?.nameAsString in setOf("GuiTextField", "TextFieldWidget")) {
            for (ctor in cls.constructors) {
                val sup = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt ?: continue
                if (!sup.isThis && sup.arguments.size == 6) {
                    val fontArg = sup.getArgument(1).clone()
                    val x = sup.getArgument(2).clone()
                    val y = sup.getArgument(3).clone()
                    val w = sup.getArgument(4).clone()
                    val h = sup.getArgument(5).clone()
                    sup.setArguments(NodeList(fontArg, x, y, w, h, StaticJavaParser.parseExpression("net.minecraft.util.text.StringTextComponent.EMPTY")))
                    changed = true
                }
            }
        }
        val tbMethod = cls.methods.firstOrNull { it.nameAsString == "textboxKeyTyped" && it.parameters.size == 2 }
        if (tbMethod != null) {
            if (tbMethod.annotations.removeIf { it.nameAsString == "Override" }) changed = true
            for (c in tbMethod.findAll(MethodCallExpr::class.java).toList()) {
                if (c.nameAsString == "textboxKeyTyped" && c.arguments.size == 2 && c.scope.map { it.toString() == "super" }.orElse(false)) {
                    val ch = c.getArgument(0)
                    val kc = c.getArgument(1)
                    c.replace(StaticJavaParser.parseExpression("(($ch != '\\u0000' && super.charTyped($ch, 0)) || ($kc != 0 && super.keyPressed($kc, 0, 0)))"))
                    changed = true
                }
            }
            if (cls.methods.none { it.nameAsString == "charTyped" && it.parameters.size == 2 }) {
                val m = cls.addMethod("charTyped", Modifier.Keyword.PUBLIC)
                m.addAnnotation("Override")
                m.setType("boolean")
                m.addParameter("char", "codePoint")
                m.addParameter("int", "modifiers")
                m.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("return this.textboxKeyTyped(codePoint, 0);")) }
                changed = true
            }
            if (cls.methods.none { it.nameAsString == "keyPressed" && it.parameters.size == 3 }) {
                val m = cls.addMethod("keyPressed", Modifier.Keyword.PUBLIC)
                m.addAnnotation("Override")
                m.setType("boolean")
                m.addParameter("int", "keyCode")
                m.addParameter("int", "scanCode")
                m.addParameter("int", "modifiers")
                m.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("return this.textboxKeyTyped('\\u0000', keyCode);")) }
                changed = true
            }
        }
        return changed
    }

    private fun upgradeLegacyButtonMousePressed(method: MethodDeclaration): Boolean {
        if (method.nameAsString != "mousePressed" || method.parameters.size != 3) return false
        val pMc = method.getParameter(0).nameAsString
        val pX = method.getParameter(1).nameAsString
        val pY = method.getParameter(2).nameAsString
        val mx = if (pX == "pMouseX") "pMouseX_" else "pMouseX"
        val my = if (pY == "pMouseY") "pMouseY_" else "pMouseY"
        method.setName("mouseClicked")
        method.parameters.clear()
        method.addParameter("double", mx)
        method.addParameter("double", my)
        method.addParameter("int", "modporterMouseBtn")
        replaceSuperCall(method, "mousePressed", "mouseClicked", listOf(mx, my, "modporterMouseBtn"))
        method.body.ifPresent { body ->
            body.statements.add(0, StaticJavaParser.parseStatement("final int $pY = (int) $my;"))
            body.statements.add(0, StaticJavaParser.parseStatement("final int $pX = (int) $mx;"))
            body.statements.add(0, StaticJavaParser.parseStatement("final net.minecraft.client.Minecraft $pMc = net.minecraft.client.Minecraft.getInstance();"))
            body.statements.add(0, StaticJavaParser.parseStatement("if (modporterMouseBtn != 0) return false;"))
        }
        return true
    }

    private fun isShadowedByLocalOrParam(node: com.github.javaparser.ast.Node, name: String): Boolean {
        var cur: com.github.javaparser.ast.Node? = node.parentNode.orElse(null)
        while (cur != null) {
            when (cur) {
                is MethodDeclaration -> if (cur.parameters.any { it.nameAsString == name }) return true
                is com.github.javaparser.ast.body.ConstructorDeclaration -> if (cur.parameters.any { it.nameAsString == name }) return true
                is com.github.javaparser.ast.expr.LambdaExpr -> if (cur.parameters.any { it.nameAsString == name }) return true
                is com.github.javaparser.ast.stmt.BlockStmt -> {
                    val hasDecl = cur.statements.any { stmt ->
                        stmt.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).any { it.nameAsString == name }
                    }
                    if (hasDecl) return true
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun isInsideStaticNestedNonScreenClass(
        cu: CompilationUnit,
        screenCls: ClassOrInterfaceDeclaration,
        node: com.github.javaparser.ast.Node,
    ): Boolean {
        var cur: com.github.javaparser.ast.Node? = node.parentNode.orElse(null)
        while (cur != null && cur !== screenCls) {
            if (cur is ClassOrInterfaceDeclaration && cur.isStatic) {
                return true
            }
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun toTextComponentExpr(expr: com.github.javaparser.ast.expr.Expression): String {
        val exprType = runCatching { expr.calculateResolvedType().describe() }.getOrNull()
        return if (exprType != null && ("ITextComponent" in exprType || "TextComponent" in exprType)) {
            expr.toString()
        } else {
            "new net.minecraft.util.text.StringTextComponent($expr)"
        }
    }

    private fun rewriteGuiButtonClass(
        cu: CompilationUnit,
        cls: ClassOrInterfaceDeclaration,
        cfgPkg: String = "",
    ): Boolean {
        var changed = false
        val enclosingScreen = cls.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
        val enclosingActionPerformed = enclosingScreen?.methods?.firstOrNull {
            it.nameAsString == "actionPerformed" && it.parameters.size == 1
        }
        if (enclosingActionPerformed != null && !enclosingActionPerformed.isPublic) {
            enclosingActionPerformed.removeModifier(Modifier.Keyword.PROTECTED, Modifier.Keyword.PRIVATE)
            enclosingActionPerformed.addModifier(Modifier.Keyword.PUBLIC)
            changed = true
        }
        val pressCallback = when {
            enclosingActionPerformed == null || enclosingScreen == null -> "modporterBtn -> {}"
            cls.isStatic -> "modporterBtn -> { if (net.minecraft.client.Minecraft.getInstance().currentScreen instanceof ${enclosingScreen.nameAsString}) ((${enclosingScreen.nameAsString}) net.minecraft.client.Minecraft.getInstance().currentScreen).actionPerformed(modporterBtn); }"
            else -> "modporterBtn -> ${enclosingScreen.nameAsString}.this.actionPerformed(modporterBtn)"
        }

        for (ctor in cls.constructors) {
            val sup = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt ?: continue
            if (sup.isThis) continue
            val directGuiButtonParent = cls.extendedTypes.firstOrNull()?.nameAsString in setOf(
                "GuiButton", "Button", "net.minecraft.client.gui.GuiButton", "net.minecraft.client.gui.widget.button.Button",
            )
            if (!directGuiButtonParent) continue
            when (sup.arguments.size) {
                4 -> {
                    val idArg = sup.getArgument(0).clone()
                    val x = sup.getArgument(1).clone()
                    val y = sup.getArgument(2).clone()
                    val text = toTextComponentExpr(sup.getArgument(3))
                    sup.setArguments(
                        NodeList(
                            x,
                            y,
                            StaticJavaParser.parseExpression("200"),
                            StaticJavaParser.parseExpression("20"),
                            StaticJavaParser.parseExpression(text),
                            StaticJavaParser.parseExpression(pressCallback),
                        )
                    )
                    if (cfgPkg.isNotEmpty()) {
                        ctor.body.statements.add(1, StaticJavaParser.parseStatement("$cfgPkg.ModporterLegacyGuiConfig.registerWidgetId(this, $idArg);"))
                    }
                    changed = true
                }
                6 -> {
                    val idArg = sup.getArgument(0).clone()
                    val x = sup.getArgument(1).clone()
                    val y = sup.getArgument(2).clone()
                    val w = sup.getArgument(3).clone()
                    val h = sup.getArgument(4).clone()
                    val text = toTextComponentExpr(sup.getArgument(5))
                    sup.setArguments(
                        NodeList(
                            x,
                            y,
                            w,
                            h,
                            StaticJavaParser.parseExpression(text),
                            StaticJavaParser.parseExpression(pressCallback),
                        )
                    )
                    if (cfgPkg.isNotEmpty()) {
                        ctor.body.statements.add(1, StaticJavaParser.parseStatement("$cfgPkg.ModporterLegacyGuiConfig.registerWidgetId(this, $idArg);"))
                    }
                    changed = true
                }
            }
        }

        for (method in cls.methods) {
            if (method.nameAsString == "drawButton" && method.parameters.size == 4) {
                val pMc = method.getParameter(0).nameAsString
                val pX = method.getParameter(1).nameAsString
                val pY = method.getParameter(2).nameAsString
                val pPt = method.getParameter(3).nameAsString
                val ms = if (method.parameters.any { it.nameAsString == "matrixStack" }) "modporterMatrixStack" else "matrixStack"
                method.setName("renderWidget")
                method.parameters.clear()
                method.addParameter("com.mojang.blaze3d.matrix.MatrixStack", ms)
                method.addParameter("int", pX)
                method.addParameter("int", pY)
                method.addParameter("float", pPt)
                replaceSuperCall(method, "drawButton", "renderWidget", listOf(ms, pX, pY, pPt))
                method.body.ifPresent { body ->
                    body.statements.add(0, StaticJavaParser.parseStatement("final net.minecraft.client.Minecraft $pMc = net.minecraft.client.Minecraft.getInstance();"))
                }
                changed = true
            } else if (method.nameAsString == "drawButton" && method.parameters.size == 3) {
                val pMc = method.getParameter(0).nameAsString
                val pX = method.getParameter(1).nameAsString
                val pY = method.getParameter(2).nameAsString
                val ms = if (method.parameters.any { it.nameAsString == "matrixStack" }) "modporterMatrixStack" else "matrixStack"
                method.setName("renderWidget")
                method.parameters.clear()
                method.addParameter("com.mojang.blaze3d.matrix.MatrixStack", ms)
                method.addParameter("int", pX)
                method.addParameter("int", pY)
                method.addParameter("float", "partialTicks")
                replaceSuperCall(method, "drawButton", "renderWidget", listOf(ms, pX, pY, "partialTicks"))
                method.body.ifPresent { body ->
                    body.statements.add(0, StaticJavaParser.parseStatement("final net.minecraft.client.Minecraft $pMc = net.minecraft.client.Minecraft.getInstance();"))
                }
                changed = true
            } else if (upgradeLegacyButtonMousePressed(method)) {
                changed = true
            } else if (method.nameAsString == "playPressSound" && method.parameters.size == 1) {
                method.setName("playDownSound")
                replaceSuperCall(method, "playPressSound", "playDownSound", listOf(method.getParameter(0).nameAsString))
                changed = true
            }
        }

        for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
            val sc = call.scope.orElse(null)?.toString()
            if (sc != null && sc !in setOf("this", "super")) continue
            val ms = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                ?.parameters?.firstOrNull { it.typeAsString.endsWith("MatrixStack") }?.nameAsString
                ?: "new com.mojang.blaze3d.matrix.MatrixStack()"
            if (call.nameAsString == "getHoverState" && call.arguments.size == 1) {
                call.setName("getYImage")
                changed = true
            } else if (call.nameAsString == "mouseDragged" && call.arguments.size == 3) {
                val pfx = if (sc != null) "$sc." else ""
                call.replace(StaticJavaParser.parseExpression("${pfx}renderBg($ms, ${call.arguments.joinToString(", ")})"))
                changed = true
            }
        }

        for (ne in cls.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).toList()) {
            val p = ne.parentNode.orElse(null)
            if (p is FieldAccessExpr && p.name === ne) continue
            if (p is MethodCallExpr && p.name === ne) continue
            if (ne.nameAsString == "enabled" && !isShadowedByLocalOrParam(ne, "enabled")) {
                ne.setName("active")
                changed = true
            } else if (ne.nameAsString == "hovered" && !isShadowedByLocalOrParam(ne, "hovered")) {
                ne.setName("isHovered")
                changed = true
            } else if (ne.nameAsString == "packedFGColour" && !isShadowedByLocalOrParam(ne, "packedFGColour")) {
                ne.setName("packedFGColor")
                changed = true
            } else if (ne.nameAsString == "BUTTON_TEXTURES" && !isShadowedByLocalOrParam(ne, "BUTTON_TEXTURES")) {
                ne.setName("WIDGETS_LOCATION")
                changed = true
            } else if (ne.nameAsString == "displayString" && !isShadowedByLocalOrParam(ne, "displayString")) {
                if (p is com.github.javaparser.ast.expr.AssignExpr && p.target === ne && p.operator == com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN) {
                    p.replace(StaticJavaParser.parseExpression("setMessage(${toTextComponentExpr(p.value)})"))
                } else if (!(p is com.github.javaparser.ast.expr.AssignExpr && p.target === ne)) {
                    ne.replace(StaticJavaParser.parseExpression("getMessage().getString()"))
                }
                changed = true
            }
        }
        for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.scope.toString() !in setOf("this", "super")) continue
            if (fa.nameAsString == "enabled") {
                fa.setName("active")
                changed = true
            } else if (fa.nameAsString == "hovered") {
                fa.setName("isHovered")
                changed = true
            } else if (fa.nameAsString == "packedFGColour") {
                fa.setName("packedFGColor")
                changed = true
            } else if (fa.nameAsString == "BUTTON_TEXTURES") {
                fa.setName("WIDGETS_LOCATION")
                changed = true
            } else if (fa.nameAsString == "displayString") {
                val p = fa.parentNode.orElse(null)
                if (p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa && p.operator == com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN) {
                    p.replace(StaticJavaParser.parseExpression("${fa.scope}.setMessage(${toTextComponentExpr(p.value)})"))
                } else if (!(p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa)) {
                    fa.replace(StaticJavaParser.parseExpression("${fa.scope}.getMessage().getString()"))
                }
                changed = true
            }
        }
        return changed
    }

    private fun rewriteScreenAndContainerMembers(cu: CompilationUnit, cls: ClassOrInterfaceDeclaration, cfgPkg: String = "", buttonsShadowedFqns: Set<String> = emptySet()): Boolean {
        var changed = false
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val clsFqn = if (pkg.isEmpty()) cls.nameAsString else "$pkg.${cls.nameAsString}"
        val hasOwnOrSuperButtonsField = cls.fields.any { f -> f.variables.any { it.nameAsString == "buttons" } } ||
            clsFqn in buttonsShadowedFqns ||
            cls.nameAsString in buttonsShadowedFqns ||
            cls.extendedTypes.any { ext ->
                val extFqn = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, ext)
                extFqn in buttonsShadowedFqns || ext.nameAsString in buttonsShadowedFqns
            }
        val fieldRenames = mapOf(
            "mc" to "minecraft",
            "fontRenderer" to "font",
            "itemRender" to "itemRenderer",
            "inventorySlots" to "container",
            "buttonList" to (if (hasOwnOrSuperButtonsField) "((net.minecraft.client.gui.screen.Screen) this).buttons" else "buttons"),
        )
        for (ne in cls.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).toList()) {
            val p = ne.parentNode.orElse(null)
            if (p is FieldAccessExpr && p.name === ne) continue
            if (p is MethodCallExpr && p.name === ne) continue
            val name = ne.nameAsString
            val replacement = fieldRenames[name] ?: continue
            if (isShadowedByLocalOrParam(ne, name)) continue
            if (isInsideStaticNestedNonScreenClass(cu, cls, ne)) continue
            if ('.' in replacement) {
                ne.replace(StaticJavaParser.parseExpression(replacement))
            } else {
                ne.setName(replacement)
            }
            changed = true
        }
        for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
            val scopeStr = fa.scope.toString()
            if (scopeStr in setOf("this", "super") || scopeStr.endsWith(".this")) {
                if (scopeStr in setOf("this", "super") && isInsideStaticNestedNonScreenClass(cu, cls, fa)) continue
                fieldRenames[fa.nameAsString]?.let { replacement ->
                    if ('.' in replacement) {
                        fa.replace(StaticJavaParser.parseExpression(replacement))
                    } else {
                        fa.setName(replacement)
                    }
                    changed = true
                }
            }
        }

        val hasActionPerformed = cls.methods.any { it.nameAsString == "actionPerformed" && it.parameters.size == 1 }
        if (hasActionPerformed) {
            for (m in cls.methods) {
                if (m.nameAsString == "actionPerformed" && m.parameters.size == 1 && !m.isPublic) {
                    m.removeModifier(Modifier.Keyword.PROTECTED, Modifier.Keyword.PRIVATE)
                    m.addModifier(Modifier.Keyword.PUBLIC)
                    changed = true
                }
            }
        }
        for (oce in cls.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty) continue
            if (isInsideStaticNestedNonScreenClass(cu, cls, oce)) continue
            if (oce.anonymousClassBody.isPresent) {
                for (m in oce.anonymousClassBody.get().filterIsInstance<MethodDeclaration>()) {
                    if (upgradeLegacyButtonMousePressed(m)) changed = true
                }
            }
            val tn = oce.type.nameWithScope
            val pressExpr = if (hasActionPerformed) {
                "modporterBtn -> { try { this.actionPerformed(modporterBtn); } catch (Exception modporterEx) { throw new RuntimeException(modporterEx); } }"
            } else {
                "modporterBtn -> {}"
            }
            if (tn in setOf("GuiButton", "Button", "net.minecraft.client.gui.GuiButton", "net.minecraft.client.gui.widget.button.Button")) {
                when (oce.arguments.size) {
                    4 -> {
                        val idArg = oce.getArgument(0).clone()
                        val x = oce.getArgument(1).clone()
                        val y = oce.getArgument(2).clone()
                        val text = toTextComponentExpr(oce.getArgument(3))
                        oce.setArguments(
                            NodeList(
                                x,
                                y,
                                StaticJavaParser.parseExpression("200"),
                                StaticJavaParser.parseExpression("20"),
                                StaticJavaParser.parseExpression(text),
                                StaticJavaParser.parseExpression(pressExpr),
                            )
                        )
                        if (cfgPkg.isNotEmpty()) {
                            val clonedOce = oce.clone()
                            oce.replace(StaticJavaParser.parseExpression("$cfgPkg.ModporterLegacyGuiConfig.registerWidgetId($clonedOce, $idArg)"))
                        }
                        changed = true
                    }
                    6 -> {
                        val idArg = oce.getArgument(0).clone()
                        val x = oce.getArgument(1).clone()
                        val y = oce.getArgument(2).clone()
                        val w = oce.getArgument(3).clone()
                        val h = oce.getArgument(4).clone()
                        val text = toTextComponentExpr(oce.getArgument(5))
                        oce.setArguments(
                            NodeList(
                                x,
                                y,
                                w,
                                h,
                                StaticJavaParser.parseExpression(text),
                                StaticJavaParser.parseExpression(pressExpr),
                            )
                        )
                        if (cfgPkg.isNotEmpty()) {
                            val clonedOce = oce.clone()
                            oce.replace(StaticJavaParser.parseExpression("$cfgPkg.ModporterLegacyGuiConfig.registerWidgetId($clonedOce, $idArg)"))
                        }
                        changed = true
                    }
                }
            } else if (hasActionPerformed && (
                    (tn in setOf("GuiButtonExt", "ModporterLegacyGuiConfig.GuiButtonExt") && oce.arguments.size in setOf(4, 6)) ||
                        (tn in setOf("GuiCheckBox", "ModporterLegacyGuiConfig.GuiCheckBox") && oce.arguments.size == 5) ||
                        (tn in setOf("GuiSlider", "ModporterLegacyGuiConfig.GuiSlider") && oce.arguments.size in setOf(8, 12, 13))
                    )
            ) {
                val cbArg = if (tn in setOf("GuiSlider", "ModporterLegacyGuiConfig.GuiSlider")) {
                    "(net.minecraft.client.gui.widget.button.Button.IPressable) ($pressExpr)"
                } else {
                    pressExpr
                }
                oce.addArgument(StaticJavaParser.parseExpression(cbArg))
                changed = true
            }
        }
        for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty || isInsideStaticNestedNonScreenClass(cu, cls, call)) continue
            val scopeName = call.scope.orElse(null)?.toString()
            if (call.nameAsString == "add" && call.arguments.size == 1 && (scopeName == "buttons" || scopeName == "this.buttons")) {
                val pfx = if (scopeName == "this.buttons") "this." else ""
                call.replace(StaticJavaParser.parseExpression("${pfx}addButton(${call.getArgument(0)})"))
                changed = true
            } else if (call.nameAsString == "checkHotbarKeys" && call.arguments.size == 1 &&
                (scopeName == null || scopeName == "this" || scopeName == "super")
            ) {
                val pfx = if (scopeName != null) "$scopeName." else ""
                call.replace(StaticJavaParser.parseExpression("${pfx}itemStackMoved(${call.getArgument(0)}, 0)"))
                changed = true
            } else if (call.nameAsString == "isShiftKeyDown" && call.arguments.isEmpty() && scopeName == null) {
                call.replace(StaticJavaParser.parseExpression("net.minecraft.client.gui.screen.Screen.hasShiftDown()"))
                changed = true
            }
        }
        for (catchClause in cls.findAll(com.github.javaparser.ast.stmt.CatchClause::class.java).toList()) {
            val caught = catchClause.parameter.typeAsString.substringAfterLast('.')
            if (caught != "IOException") continue
            val tryStmt = catchClause.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.TryStmt ?: continue
            val callsGuiInput = tryStmt.tryBlock.findAll(MethodCallExpr::class.java).any {
                it.nameAsString in setOf("mouseClicked", "mouseReleased", "mouseClickMove", "mouseDragged", "keyTyped", "keyPressed", "initGui", "init")
            }
            if (callsGuiInput) {
                catchClause.parameter.setType("java.lang.Exception")
                changed = true
            }
        }

        for (stmt in cls.findAll(ExpressionStmt::class.java).toList()) {
            val assign = stmt.expression as? com.github.javaparser.ast.expr.AssignExpr ?: continue
            if (assign.target.toString() in setOf("allowUserInput", "this.allowUserInput") && stmt.parentNode.orElse(null) is BlockStmt) {
                stmt.remove()
                changed = true
            }
        }
        for (method in cls.methods) {
            if (method.nameAsString in setOf("confirmClicked", "handleKeyboardInput", "handleMouseInput", "actionPerformed", "setGuiSize")) {
                if (method.annotations.removeIf { it.nameAsString == "Override" }) {
                    changed = true
                }
                if (method.nameAsString in setOf("handleKeyboardInput", "handleMouseInput", "actionPerformed", "setGuiSize")) {
                    val mName = method.nameAsString
                    method.findAll(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).toList().forEach { stmt ->
                        val c = stmt.expression as? MethodCallExpr
                        if (c != null && c.nameAsString == mName && c.scope.orElse(null) is com.github.javaparser.ast.expr.SuperExpr) {
                            if (stmt.parentNode.orElse(null) is BlockStmt) stmt.remove() else stmt.replace(BlockStmt())
                            changed = true
                        }
                    }
                    for (ts in method.findAll(com.github.javaparser.ast.stmt.TryStmt::class.java).toList()) {
                        if (ts.resources.isEmpty() && ts.tryBlock.statements.isEmpty()) {
                            if (ts.finallyBlock.isPresent) {
                                ts.replace(ts.finallyBlock.get())
                            } else {
                                ts.remove()
                            }
                            changed = true
                        }
                    }
                }
            }
            when (method.nameAsString) {
                "drawScreen" -> {
                    val oldParamNames = method.parameters.map { it.nameAsString }
                    method.setName("render")
                    method.parameters.clear()
                    method.addParameter("com.mojang.blaze3d.matrix.MatrixStack", "matrixStack")
                    method.addParameter("int", "mouseX")
                    method.addParameter("int", "mouseY")
                    method.addParameter("float", "partialTicks")
                    if (oldParamNames.size == 3) {
                        val renameMap = linkedMapOf<String, String>()
                        if (oldParamNames[0] != "mouseX") renameMap[oldParamNames[0]] = "mouseX"
                        if (oldParamNames[1] != "mouseY") renameMap[oldParamNames[1]] = "mouseY"
                        if (oldParamNames[2] != "partialTicks") renameMap[oldParamNames[2]] = "partialTicks"
                        if (renameMap.isNotEmpty()) {
                            method.body.ifPresent { body ->
                                for (ne in body.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).toList()) {
                                    val p = ne.parentNode.orElse(null)
                                    if (p is FieldAccessExpr && p.name === ne) continue
                                    if (p is MethodCallExpr && p.name === ne) continue
                                    val mapped = renameMap[ne.nameAsString] ?: continue
                                    if (!isShadowedByLocalOrParam(ne, ne.nameAsString)) {
                                        ne.setName(mapped)
                                    }
                                }
                            }
                        }
                    }
                    replaceSuperCall(method, "drawScreen", "render", listOf("matrixStack", "mouseX", "mouseY", "partialTicks"))
                    changed = true
                }
                "initGui" -> {
                    method.setName("init")
                    replaceSuperCall(method, "initGui", "init", emptyList())
                    changed = true
                }
                "doesGuiPauseGame" -> if (method.parameters.isEmpty()) {
                    method.setName("isPauseScreen")
                    replaceSuperCall(method, "doesGuiPauseGame", "isPauseScreen", emptyList())
                    changed = true
                }
                "setWorldAndResolution" -> if (method.parameters.size == 3) {
                    val p0 = method.getParameter(0).nameAsString
                    val p1 = method.getParameter(1).nameAsString
                    val p2 = method.getParameter(2).nameAsString
                    method.setName("init")
                    replaceSuperCall(method, "setWorldAndResolution", "init", listOf(p0, p1, p2))
                    changed = true
                }
                "updateScreen" -> {
                    method.setName("tick")
                    replaceSuperCall(method, "updateScreen", "tick", emptyList())
                    changed = true
                }
                "drawGuiContainerBackgroundLayer" -> {
                    val pPartial = method.parameters.getOrNull(0)?.nameAsString ?: "partialTicks"
                    val pX = method.parameters.getOrNull(1)?.nameAsString ?: "mouseX"
                    val pY = method.parameters.getOrNull(2)?.nameAsString ?: "mouseY"
                    method.parameters.clear()
                    method.addParameter("com.mojang.blaze3d.matrix.MatrixStack", "matrixStack")
                    method.addParameter("float", pPartial)
                    method.addParameter("int", pX)
                    method.addParameter("int", pY)
                    changed = true
                }
                "drawGuiContainerForegroundLayer" -> {
                    val pX = method.parameters.getOrNull(0)?.nameAsString ?: "mouseX"
                    val pY = method.parameters.getOrNull(1)?.nameAsString ?: "mouseY"
                    method.parameters.clear()
                    method.addParameter("com.mojang.blaze3d.matrix.MatrixStack", "matrixStack")
                    method.addParameter("int", pX)
                    method.addParameter("int", pY)
                    replaceSuperCall(method, "drawGuiContainerForegroundLayer", "drawGuiContainerForegroundLayer", listOf("matrixStack", pX, pY))
                    changed = true
                }
                "onGuiClosed" -> if (method.parameters.isEmpty()) {
                    method.setName("onClose")
                    replaceSuperCall(method, "onGuiClosed", "onClose", emptyList())
                    changed = true
                }
                "renderToolTip" -> if (method.parameters.size == 3) {
                    val p0 = method.getParameter(0).nameAsString
                    val p1 = method.getParameter(1).nameAsString
                    val p2 = method.getParameter(2).nameAsString
                    val msName = if (method.parameters.any { it.nameAsString == "matrixStack" }) "modporterMatrixStack" else "matrixStack"
                    method.setName("renderTooltip")
                    method.removeModifier(Modifier.Keyword.PROTECTED, Modifier.Keyword.PRIVATE)
                    if (!method.isPublic) method.addModifier(Modifier.Keyword.PUBLIC)
                    method.parameters.clear()
                    method.addParameter("com.mojang.blaze3d.matrix.MatrixStack", msName)
                    method.addParameter("net.minecraft.item.ItemStack", p0)
                    method.addParameter("int", p1)
                    method.addParameter("int", p2)
                    replaceSuperCall(method, "renderToolTip", "renderTooltip", listOf(msName, p0, p1, p2))
                    changed = true
                }
                "mouseClicked" -> if (method.parameters.size == 3 && method.getParameter(0).typeAsString == "int") {
                    val px = method.getParameter(0).nameAsString
                    val py = method.getParameter(1).nameAsString
                    val pb = method.getParameter(2).nameAsString
                    val mx = if (px == "pMouseX") "pMouseX_" else "pMouseX"
                    val my = if (py == "pMouseY") "pMouseY_" else "pMouseY"
                    val returnsVoid = method.typeAsString == "void"
                    method.removeModifier(Modifier.Keyword.PROTECTED, Modifier.Keyword.PRIVATE)
                    if (!method.isPublic) method.addModifier(Modifier.Keyword.PUBLIC)
                    method.thrownExceptions.clear()
                    method.setType("boolean")
                    method.parameters.clear()
                    method.addParameter("double", mx)
                    method.addParameter("double", my)
                    method.addParameter("int", pb)
                    replaceSuperCall(method, "mouseClicked", "mouseClicked", listOf(mx, my, pb))
                    method.body.ifPresent { body ->
                        if (returnsVoid) {
                            body.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java)
                                .filter { !it.expression.isPresent && it.findAncestor(MethodDeclaration::class.java).orElse(null) === method && it.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).isEmpty }
                                .forEach { it.setExpression(StaticJavaParser.parseExpression("true")) }
                        }
                        body.statements.add(0, StaticJavaParser.parseStatement("final int $py = (int) $my;"))
                        body.statements.add(0, StaticJavaParser.parseStatement("final int $px = (int) $mx;"))
                        if (returnsVoid) body.addStatement(StaticJavaParser.parseStatement("return true;"))
                    }
                    changed = true
                } else if (method.parameters.size == 3 && method.isProtected) {
                    method.removeModifier(Modifier.Keyword.PROTECTED)
                    method.addModifier(Modifier.Keyword.PUBLIC)
                    changed = true
                }
                "mouseReleased" -> if (method.parameters.size == 3 && method.getParameter(0).typeAsString == "int") {
                    val px = method.getParameter(0).nameAsString
                    val py = method.getParameter(1).nameAsString
                    val pb = method.getParameter(2).nameAsString
                    val mx = if (px == "pMouseX") "pMouseX_" else "pMouseX"
                    val my = if (py == "pMouseY") "pMouseY_" else "pMouseY"
                    val returnsVoid = method.typeAsString == "void"
                    method.removeModifier(Modifier.Keyword.PROTECTED, Modifier.Keyword.PRIVATE)
                    if (!method.isPublic) method.addModifier(Modifier.Keyword.PUBLIC)
                    method.thrownExceptions.clear()
                    method.setType("boolean")
                    method.parameters.clear()
                    method.addParameter("double", mx)
                    method.addParameter("double", my)
                    method.addParameter("int", pb)
                    replaceSuperCall(method, "mouseReleased", "mouseReleased", listOf(mx, my, pb))
                    method.body.ifPresent { body ->
                        if (returnsVoid) {
                            body.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java)
                                .filter { !it.expression.isPresent && it.findAncestor(MethodDeclaration::class.java).orElse(null) === method && it.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).isEmpty }
                                .forEach { it.setExpression(StaticJavaParser.parseExpression("true")) }
                        }
                        body.statements.add(0, StaticJavaParser.parseStatement("final int $py = (int) $my;"))
                        body.statements.add(0, StaticJavaParser.parseStatement("final int $px = (int) $mx;"))
                        if (returnsVoid) body.addStatement(StaticJavaParser.parseStatement("return true;"))
                    }
                    changed = true
                } else if (method.parameters.size == 3 && method.isProtected) {
                    method.removeModifier(Modifier.Keyword.PROTECTED)
                    method.addModifier(Modifier.Keyword.PUBLIC)
                    changed = true
                }
                "mouseClickMove" -> if (method.parameters.size == 4) {
                    val px = method.getParameter(0).nameAsString
                    val py = method.getParameter(1).nameAsString
                    val pb = method.getParameter(2).nameAsString
                    val pt = method.getParameter(3).nameAsString
                    val mx = if (px == "pMouseX") "pMouseX_" else "pMouseX"
                    val my = if (py == "pMouseY") "pMouseY_" else "pMouseY"
                    val returnsVoid = method.typeAsString == "void"
                    method.setName("mouseDragged")
                    method.removeModifier(Modifier.Keyword.PROTECTED, Modifier.Keyword.PRIVATE)
                    if (!method.isPublic) method.addModifier(Modifier.Keyword.PUBLIC)
                    method.thrownExceptions.clear()
                    method.setType("boolean")
                    method.parameters.clear()
                    method.addParameter("double", mx)
                    method.addParameter("double", my)
                    method.addParameter("int", pb)
                    method.addParameter("double", "dragX")
                    method.addParameter("double", "dragY")
                    method.body.ifPresent { body ->
                        if (returnsVoid) {
                            body.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java)
                                .filter { !it.expression.isPresent && it.findAncestor(MethodDeclaration::class.java).orElse(null) === method && it.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).isEmpty }
                                .forEach { it.setExpression(StaticJavaParser.parseExpression("true")) }
                        }
                        replaceSuperCall(method, "mouseClickMove", "mouseDragged", listOf(mx, my, pb, "dragX", "dragY"))
                        body.statements.add(0, StaticJavaParser.parseStatement("final long $pt = 0L;"))
                        body.statements.add(0, StaticJavaParser.parseStatement("final int $py = (int) $my;"))
                        body.statements.add(0, StaticJavaParser.parseStatement("final int $px = (int) $mx;"))
                        if (returnsVoid) body.addStatement(StaticJavaParser.parseStatement("return true;"))
                    }
                    changed = true
                }
                "mouseDragged" -> if (method.parameters.size == 5 && method.isProtected) {
                    method.removeModifier(Modifier.Keyword.PROTECTED)
                    method.addModifier(Modifier.Keyword.PUBLIC)
                    changed = true
                }
                "keyTyped" -> if (method.parameters.size == 2) {
                    val pChar = method.getParameter(0).nameAsString
                    val pKey = method.getParameter(1).nameAsString
                    val returnsVoid = method.typeAsString == "void"
                    method.setName("keyPressed")
                    method.removeModifier(Modifier.Keyword.PROTECTED, Modifier.Keyword.PRIVATE)
                    if (!method.isPublic) method.addModifier(Modifier.Keyword.PUBLIC)
                    method.thrownExceptions.clear()
                    method.setType("boolean")
                    method.parameters.clear()
                    method.addParameter("int", pKey)
                    method.addParameter("int", "scanCode")
                    method.addParameter("int", "modifiers")
                    method.body.ifPresent { body ->
                        if (returnsVoid) {
                            body.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java)
                                .filter { !it.expression.isPresent && it.findAncestor(MethodDeclaration::class.java).orElse(null) === method && it.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).isEmpty }
                                .forEach { it.setExpression(StaticJavaParser.parseExpression("true")) }
                        }
                        body.statements.add(0, StaticJavaParser.parseStatement("final char $pChar = (char) $pKey;"))
                        replaceSuperCall(method, "keyTyped", "keyPressed", listOf(pKey, "scanCode", "modifiers"))
                        if (returnsVoid) body.addStatement(StaticJavaParser.parseStatement("return false;"))
                    }
                    changed = true
                }
                "keyPressed" -> if (method.parameters.size == 3 && method.isProtected) {
                    method.removeModifier(Modifier.Keyword.PROTECTED)
                    method.addModifier(Modifier.Keyword.PUBLIC)
                    changed = true
                }
                "isPointInRegion" -> if (method.parameters.size == 6 &&
                    method.getParameter(4).typeAsString == "int" &&
                    method.getParameter(5).typeAsString == "int"
                ) {
                    val p4 = method.getParameter(4).nameAsString
                    val p5 = method.getParameter(5).nameAsString
                    val dp4 = "modporterD_$p4"
                    val dp5 = "modporterD_$p5"
                    method.getParameter(4).setType("double").setName(dp4)
                    method.getParameter(5).setType("double").setName(dp5)
                    method.body.ifPresent { body ->
                        body.statements.add(0, StaticJavaParser.parseStatement("final int $p5 = (int) $dp5;"))
                        body.statements.add(0, StaticJavaParser.parseStatement("final int $p4 = (int) $dp4;"))
                    }
                    changed = true
                }
                "hasClickedOutside" -> if (method.parameters.size == 4) {
                    val p0 = method.getParameter(0).nameAsString
                    val p1 = method.getParameter(1).nameAsString
                    val p2 = method.getParameter(2).nameAsString
                    val p3 = method.getParameter(3).nameAsString
                    val d0 = "modporterD_$p0"
                    val d1 = "modporterD_$p1"
                    method.parameters.clear()
                    method.addParameter("double", d0)
                    method.addParameter("double", d1)
                    method.addParameter("int", p2)
                    method.addParameter("int", p3)
                    method.addParameter("int", "modporterMouseButton")
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "hasClickedOutside" && it.arguments.size == 6 }
                        .forEach { rbCall ->
                            rbCall.setName("func_195604_a")
                            rbCall.setArgument(0, StaticJavaParser.parseExpression(d0))
                            rbCall.setArgument(1, StaticJavaParser.parseExpression(d1))
                            rbCall.addArgument("modporterMouseButton")
                        }
                    method.body.ifPresent { body ->
                        body.statements.add(0, StaticJavaParser.parseStatement("final int $p1 = (int) $d1;"))
                        body.statements.add(0, StaticJavaParser.parseStatement("final int $p0 = (int) $d0;"))
                    }
                    changed = true
                }
                "func_194310_f" -> if (method.parameters.isEmpty()) {
                    method.setName("getRecipeGui")
                    changed = true
                }
            }
        }
        return changed
    }

    private fun isScreenClass(
        cu: CompilationUnit,
        cls: ClassOrInterfaceDeclaration,
        projectGuiContainerFqns: Set<String>,
        projectGuiScreenFqns: Set<String>,
        sdkContext: Forge1122SdkContext?,
    ): Boolean {
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val clsFqn = if (pkg.isEmpty()) cls.nameAsString else "$pkg.${cls.nameAsString}"
        if (clsFqn in projectGuiContainerFqns || clsFqn in projectGuiScreenFqns) return true
        val superNames = cls.extendedTypes.map { Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it) }
        return superNames.any {
            it in setOf(
                "net.minecraft.client.gui.GuiScreen",
                "net.minecraft.client.gui.screen.Screen",
                "GuiScreen",
                "Screen",
                "net.minecraft.client.gui.inventory.GuiContainer",
                "net.minecraft.client.gui.screen.inventory.ContainerScreen",
                "GuiContainer",
                "ContainerScreen",
            ) || sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.client.gui.GuiScreen") == true
        }
    }

    private fun isAbstractGuiClass(
        cu: CompilationUnit,
        cls: ClassOrInterfaceDeclaration,
        projectGuiContainerFqns: Set<String>,
        projectGuiScreenFqns: Set<String>,
        projectAbstractGuiFqns: Set<String>,
        sdkContext: Forge1122SdkContext?,
    ): Boolean {
        if (isScreenClass(cu, cls, projectGuiContainerFqns, projectGuiScreenFqns, sdkContext)) return true
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val clsFqn = if (pkg.isEmpty()) cls.nameAsString else "$pkg.${cls.nameAsString}"
        if (clsFqn in projectAbstractGuiFqns) return true
        val superNames = cls.extendedTypes.map { Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it) }
        return superNames.any {
            it in setOf(
                "net.minecraft.client.gui.Gui",
                "net.minecraft.client.gui.AbstractGui",
                "Gui",
                "AbstractGui",
                "net.minecraft.client.gui.GuiButton",
                "net.minecraft.client.gui.widget.button.Button",
                "net.minecraft.client.gui.widget.Widget",
                "GuiButton",
                "Button",
                "Widget",
            ) || sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.client.gui.Gui") == true
        }
    }

    private fun hasEnclosingGuiOrScreen(
        cu: CompilationUnit,
        node: com.github.javaparser.ast.Node,
        screenOnly: Boolean,
        projectGuiContainerFqns: Set<String>,
        projectGuiScreenFqns: Set<String>,
        projectAbstractGuiFqns: Set<String>,
        sdkContext: Forge1122SdkContext?,
    ): Boolean {
        var cur: com.github.javaparser.ast.Node? = node
        var crossedNonScreenStatic = false
        while (cur != null) {
            if (cur is ClassOrInterfaceDeclaration) {
                val ok = if (screenOnly) {
                    !crossedNonScreenStatic && isScreenClass(cu, cur, projectGuiContainerFqns, projectGuiScreenFqns, sdkContext)
                } else {
                    isAbstractGuiClass(cu, cur, projectGuiContainerFqns, projectGuiScreenFqns, projectAbstractGuiFqns, sdkContext)
                }
                if (ok) return true
                if (screenOnly && cur.isStatic) crossedNonScreenStatic = true
            }
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun isItemRendererExpr(expr: com.github.javaparser.ast.expr.Expression): Boolean {
        val t = runCatching { expr.calculateResolvedType().describe() }.getOrNull()
        if (t == "net.minecraft.client.renderer.ItemRenderer") return true
        val tail = expr.toString().substringAfterLast('.').lowercase()
        return "itemrender" in tail || "renderitem" in tail
    }

    private fun isLocalZLevelShadowed(ne: com.github.javaparser.ast.expr.NameExpr): Boolean {
        var cur: com.github.javaparser.ast.Node? = ne.parentNode.orElse(null)
        while (cur != null) {
            when (cur) {
                is MethodDeclaration -> if (cur.parameters.any { it.nameAsString == "zLevel" }) return true
                is com.github.javaparser.ast.body.ConstructorDeclaration -> if (cur.parameters.any { it.nameAsString == "zLevel" }) return true
                is com.github.javaparser.ast.expr.LambdaExpr -> if (cur.parameters.any { it.nameAsString == "zLevel" }) return true
                is com.github.javaparser.ast.stmt.BlockStmt -> {
                    val hasDecl = cur.statements.any { stmt ->
                        stmt.toString().let { "zLevel =" in it || "zLevel;" in it } &&
                            stmt.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).any { it.nameAsString == "zLevel" }
                    }
                    if (hasDecl) return true
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun rewriteProjectWideGuiNodes(
        cu: CompilationUnit,
        projectGuiContainerFqns: Set<String> = emptySet(),
        projectGuiScreenFqns: Set<String> = emptySet(),
        projectAbstractGuiFqns: Set<String> = emptySet(),
        sdkContext: Forge1122SdkContext? = null,
        projectGuiButtonFqns: Set<String> = emptySet(),
        projectTextFieldFqns: Set<String> = emptySet(),
        cfgPkg: String = "",
    ): Boolean {
        var changed = false

        // Upgrade TextFieldWidget / non-Screen GuiButton ctors and widget fields (.enabled -> .active, .displayString)
        for (oce in cu.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty) continue
            val tn = oce.type.nameWithScope
            if (tn in setOf("GuiButton", "GuiOptionButton", "Button", "net.minecraft.client.gui.GuiButton", "net.minecraft.client.gui.GuiOptionButton", "net.minecraft.client.gui.widget.button.Button") &&
                oce.arguments.size in setOf(4, 6) &&
                !(oce.arguments.size == 6 && "IPressable" in oce.getArgument(5).toString())
            ) {
                val firstType = runCatching { oce.getArgument(0).calculateResolvedType().describe() }.getOrNull()
                val fifthArg = if (oce.arguments.size == 6) oce.getArgument(5) else oce.getArgument(3)
                val fifthIsText = oce.arguments.size == 4 || fifthArg.isStringLiteralExpr ||
                    runCatching { fifthArg.calculateResolvedType().describe() }.getOrNull() == "java.lang.String" ||
                    "I18n" in fifthArg.toString() || "format(" in fifthArg.toString()
                if ((firstType == null || firstType in setOf("int", "java.lang.Integer")) && fifthIsText) {
                    val idArg = oce.getArgument(0).clone()
                    val x = oce.getArgument(1).clone()
                    val y = oce.getArgument(2).clone()
                    val w = if (oce.arguments.size == 6) oce.getArgument(3).clone() else StaticJavaParser.parseExpression("200")
                    val h = if (oce.arguments.size == 6) oce.getArgument(4).clone() else StaticJavaParser.parseExpression("20")
                    val text = toTextComponentExpr(fifthArg)
                    oce.setArguments(NodeList(x, y, w, h, StaticJavaParser.parseExpression(text), StaticJavaParser.parseExpression("modporterBtn -> {}")))
                    if (cfgPkg.isNotEmpty()) {
                        val clonedOce = oce.clone()
                        oce.replace(StaticJavaParser.parseExpression("$cfgPkg.ModporterLegacyGuiConfig.registerWidgetId($clonedOce, $idArg)"))
                    }
                    changed = true
                    continue
                }
            }
            if ((tn == "GuiTextField" || tn == "TextFieldWidget" || tn.endsWith(".TextFieldWidget")) && oce.arguments.size == 6) {
                val fontArg = oce.getArgument(1).clone()
                val x = oce.getArgument(2).clone()
                val y = oce.getArgument(3).clone()
                val w = oce.getArgument(4).clone()
                val h = oce.getArgument(5).clone()
                oce.setArguments(NodeList(fontArg, x, y, w, h, StaticJavaParser.parseExpression("net.minecraft.util.text.StringTextComponent.EMPTY")))
                changed = true
            } else if ((tn == "GuiTextField" || tn == "TextFieldWidget" || tn.endsWith(".TextFieldWidget")) && oce.arguments.size == 5) {
                oce.addArgument(StaticJavaParser.parseExpression("net.minecraft.util.text.StringTextComponent.EMPTY"))
                changed = true
            } else if (tn == "GuiConfirmOpenLink" || tn == "ConfirmOpenLinkScreen" || tn.endsWith(".ConfirmOpenLinkScreen")) {
                cu.imports.removeIf { it.nameAsString == "net.minecraft.client.gui.GuiYesNoCallback" }
                if (oce.arguments.size in 3..4) {
                    val idVal = if (oce.arguments.size == 4) oce.getArgument(2).toString() else "0"
                    val urlArg = oce.getArgument(1)
                    val trustedArg = if (oce.arguments.size == 4) oce.getArgument(3) else oce.getArgument(2)
                    val firstArg = oce.getArgument(0)
                    val anonCb = firstArg as? com.github.javaparser.ast.expr.ObjectCreationExpr
                    val confirmMethod = anonCb?.anonymousClassBody?.orElse(null)
                        ?.filterIsInstance<MethodDeclaration>()
                        ?.firstOrNull { it.nameAsString == "confirmClicked" && it.parameters.size == 2 }
                    val lambdaCb = firstArg as? com.github.javaparser.ast.expr.LambdaExpr
                    val replacement = when {
                        confirmMethod != null && confirmMethod.body.isPresent -> {
                            val resName = confirmMethod.getParameter(0).nameAsString
                            val idName = confirmMethod.getParameter(1).nameAsString
                            val bodyStmts = confirmMethod.body.get().statements.joinToString("\n")
                            "new net.minecraft.client.gui.screen.ConfirmOpenLinkScreen(($resName) -> { final int $idName = $idVal; $bodyStmts }, $urlArg, $trustedArg)"
                        }
                        lambdaCb != null && lambdaCb.parameters.size == 2 -> {
                            val resName = lambdaCb.getParameter(0).nameAsString
                            val idName = lambdaCb.getParameter(1).nameAsString
                            val bodyStmts = if (lambdaCb.body.isBlockStmt) {
                                lambdaCb.body.asBlockStmt().statements.joinToString("\n")
                            } else {
                                "${lambdaCb.body};"
                            }
                            "new net.minecraft.client.gui.screen.ConfirmOpenLinkScreen(($resName) -> { final int $idName = $idVal; $bodyStmts }, $urlArg, $trustedArg)"
                        }
                        else -> null
                    }
                    if (replacement != null) {
                        oce.replace(StaticJavaParser.parseExpression(replacement))
                        changed = true
                    }
                }
            }
        }

        // Rewrite `this.zLevel = v` / `zLevel` reads -> `setBlitOffset` / `getBlitOffset()` inside Gui / AbstractGui contexts (never ItemRenderer)
        for (assign in cu.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).toList()) {
            if (assign.findCompilationUnit().isEmpty) continue
            val op = assign.operator
            if (op !in setOf(
                    com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN,
                    com.github.javaparser.ast.expr.AssignExpr.Operator.PLUS,
                    com.github.javaparser.ast.expr.AssignExpr.Operator.MINUS,
                )
            ) {
                continue
            }
            val tgt = assign.target
            val prefix: String? = when (tgt) {
                is com.github.javaparser.ast.expr.NameExpr ->
                    if (tgt.nameAsString == "zLevel" && !isLocalZLevelShadowed(tgt) &&
                        hasEnclosingGuiOrScreen(cu, assign, false, projectGuiContainerFqns, projectGuiScreenFqns, projectAbstractGuiFqns, sdkContext)
                    ) {
                        ""
                    } else {
                        null
                    }
                is FieldAccessExpr -> if (tgt.nameAsString == "zLevel" && !isItemRendererExpr(tgt.scope)) {
                    val s = tgt.scope.toString()
                    val ok = if (s in setOf("this", "super") || s.endsWith(".this")) {
                        hasEnclosingGuiOrScreen(cu, assign, false, projectGuiContainerFqns, projectGuiScreenFqns, projectAbstractGuiFqns, sdkContext)
                    } else {
                        val scopeType = runCatching { tgt.scope.calculateResolvedType().describe() }.getOrNull()
                        scopeType != null && ("AbstractGui" in scopeType || "Screen" in scopeType || ".Gui" in scopeType || scopeType == "Gui")
                    }
                    if (ok) "$s." else null
                } else {
                    null
                }
                else -> null
            }
            if (prefix != null) {
                val exprText = when (op) {
                    com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN ->
                        "${prefix}setBlitOffset((int) (${assign.value}))"
                    com.github.javaparser.ast.expr.AssignExpr.Operator.PLUS ->
                        "${prefix}setBlitOffset((int) (${prefix}getBlitOffset() + (${assign.value})))"
                    com.github.javaparser.ast.expr.AssignExpr.Operator.MINUS ->
                        "${prefix}setBlitOffset((int) (${prefix}getBlitOffset() - (${assign.value})))"
                    else -> continue
                }
                assign.replace(StaticJavaParser.parseExpression(exprText))
                changed = true
            }
        }
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty || fa.nameAsString != "zLevel") continue
            val p = fa.parentNode.orElse(null)
            if (p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa) continue
            if (isItemRendererExpr(fa.scope)) continue
            val s = fa.scope.toString()
            val ok = if (s in setOf("this", "super") || s.endsWith(".this")) {
                hasEnclosingGuiOrScreen(cu, fa, false, projectGuiContainerFqns, projectGuiScreenFqns, projectAbstractGuiFqns, sdkContext)
            } else {
                val scopeType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                scopeType != null && ("AbstractGui" in scopeType || "Screen" in scopeType || ".Gui" in scopeType || scopeType == "Gui")
            }
            if (ok) {
                fa.replace(StaticJavaParser.parseExpression("$s.getBlitOffset()"))
                changed = true
            }
        }
        for (ne in cu.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).toList()) {
            if (ne.findCompilationUnit().isEmpty || ne.nameAsString != "zLevel") continue
            val p = ne.parentNode.orElse(null)
            if (p is FieldAccessExpr && p.name === ne) continue
            if (p is MethodCallExpr && p.name === ne) continue
            if (p is com.github.javaparser.ast.expr.AssignExpr && p.target === ne) continue
            if (isLocalZLevelShadowed(ne)) continue
            if (hasEnclosingGuiOrScreen(cu, ne, false, projectGuiContainerFqns, projectGuiScreenFqns, projectAbstractGuiFqns, sdkContext)) {
                ne.replace(StaticJavaParser.parseExpression("getBlitOffset()"))
                changed = true
            }
        }

        for (fe in cu.findAll(com.github.javaparser.ast.stmt.ForEachStmt::class.java).toList()) {
            if (fe.iterable.toString() in setOf("this.buttons", "buttons") &&
                fe.variable.commonType.asString().substringAfterLast('.') in setOf("Button", "GuiButton") &&
                hasEnclosingGuiOrScreen(cu, fe, false, projectGuiContainerFqns, projectGuiScreenFqns, projectAbstractGuiFqns, sdkContext)
            ) {
                fe.variable.getVariable(0).setType("net.minecraft.client.gui.widget.Widget")
                changed = true
            }
        }

        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            val ms = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                ?.parameters?.firstOrNull { it.typeAsString.endsWith("MatrixStack") }?.nameAsString
                ?: "new com.mojang.blaze3d.matrix.MatrixStack()"
            val scopeStr = call.scope.orElse(null)?.toString()
            val isRecipeBookScope by lazy(LazyThreadSafetyMode.NONE) {
                if (scopeStr?.lowercase()?.contains("recipebook") == true) {
                    true
                } else {
                    val s = call.scope.orElse(null)
                    val sType = s?.let {
                        runCatching { it.calculateResolvedType().describe() }.getOrNull()
                            ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, it)
                    }
                    val simpleType = sType?.substringAfterLast('.')?.substringBefore('<')
                    if (simpleType in setOf("GuiRecipeBook", "RecipeBookGui")) {
                        true
                    } else if (s is com.github.javaparser.ast.expr.NameExpr) {
                        val id = s.nameAsString
                        val mDecl = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                        val cDecl = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        val paramMatch = mDecl?.parameters?.any { p ->
                            p.nameAsString == id && p.typeAsString.substringAfterLast('.').substringBefore('<') in setOf("GuiRecipeBook", "RecipeBookGui")
                        } == true
                        val localMatch = mDecl?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)?.any { v ->
                            v.nameAsString == id && v.typeAsString.substringAfterLast('.').substringBefore('<') in setOf("GuiRecipeBook", "RecipeBookGui")
                        } == true
                        val fieldMatch = cDecl?.fields?.any { f ->
                            f.variables.any { it.nameAsString == id } &&
                                f.commonType.asString().substringAfterLast('.').substringBefore('<') in setOf("GuiRecipeBook", "RecipeBookGui")
                        } == true
                        paramMatch || localMatch || fieldMatch
                    } else {
                        false
                    }
                }
            }
            when (call.nameAsString) {
                "drawTexturedModalRect" -> if (call.arguments.size == 6) {
                    val p = if (scopeStr != null) "$scopeStr." else ""
                    val a0 = call.getArgument(0)
                    val a1 = call.getArgument(1)
                    val rest = (2 until 6).joinToString(", ") { call.getArgument(it).toString() }
                    call.replace(StaticJavaParser.parseExpression("${p}blit($ms, (int) ($a0), (int) ($a1), $rest)"))
                    changed = true
                } else if (call.arguments.size == 5) {
                    val p = if (scopeStr != null) "$scopeStr." else ""
                    val a0 = call.getArgument(0)
                    val a1 = call.getArgument(1)
                    val sprite = call.getArgument(2)
                    val w = call.getArgument(3)
                    val h = call.getArgument(4)
                    call.replace(StaticJavaParser.parseExpression("${p}blit($ms, (int) ($a0), (int) ($a1), getBlitOffset(), (int) ($w), (int) ($h), $sprite)"))
                    changed = true
                }
                "drawRect" -> if (call.arguments.size == 5) {
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.client.gui.AbstractGui.fill($ms, ${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "drawGradientRect" -> if (call.arguments.size == 6) {
                    val p = if (scopeStr != null) "$scopeStr." else ""
                    call.replace(StaticJavaParser.parseExpression("${p}fillGradient($ms, ${call.arguments.joinToString(", ")})"))
                    changed = true
                } else if (call.arguments.size == 7 && scopeStr?.substringAfterLast('.') == "GuiUtils") {
                    val hasNonForgeGuiUtilsImport = cu.imports.any { imp ->
                        !imp.isAsterisk && imp.nameAsString.endsWith(".GuiUtils") &&
                            !imp.nameAsString.startsWith("net.minecraftforge.")
                    }
                    val hasForgeGuiUtilsImport = cu.imports.any { imp ->
                        (imp.nameAsString.endsWith(".GuiUtils") && imp.nameAsString.startsWith("net.minecraftforge.fml.client.")) ||
                            imp.nameAsString == "net.minecraftforge.fml.client.gui.*" ||
                            imp.nameAsString == "net.minecraftforge.fml.client.config.*"
                    }
                    val isExplicitForgeGuiUtils = scopeStr.startsWith("net.minecraftforge.") || hasForgeGuiUtilsImport
                    if (!hasNonForgeGuiUtilsImport && isExplicitForgeGuiUtils) {
                        call.replace(StaticJavaParser.parseExpression("net.minecraftforge.fml.client.gui.GuiUtils.drawGradientRect(($ms).getLast().getMatrix(), ${call.arguments.joinToString(", ")})"))
                        changed = true
                    }
                }
                "renderGhostRecipe" -> if (call.arguments.size == 4 && isRecipeBookScope) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.func_230477_a_($ms, ${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "renderTooltip" -> if (call.arguments.size == 4 && isRecipeBookScope) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.func_238924_c_($ms, ${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "render" -> if (call.arguments.size == 3 && isRecipeBookScope) {
                    call.arguments.add(0, StaticJavaParser.parseExpression(ms))
                    changed = true
                }
                "func_194303_a" -> if (call.arguments.size == 5 && isRecipeBookScope) {
                    call.setName("init")
                    val arg4 = call.getArgument(4).toString()
                    if ("craftMatrix" in arg4) {
                        val baseContainer = arg4.removeSuffix(".craftMatrix").trim()
                        call.setArgument(4, StaticJavaParser.parseExpression("((net.minecraft.inventory.container.RecipeBookContainer<?>) ($baseContainer))"))
                    }
                    changed = true
                }
                "renderMainMenu" -> if (call.arguments.size == 5 && scopeStr?.substringAfterLast('.') == "ForgeHooksClient") {
                    call.replace(StaticJavaParser.parseExpression("net.minecraftforge.client.ForgeHooksClient.renderMainMenu(${call.getArgument(0)}, $ms, ${call.getArgument(1)}, ${call.getArgument(2)}, ${call.getArgument(3)}, -1)"))
                    changed = true
                }
                "setGuiSize" -> if (call.arguments.size == 2 && call.scope.isPresent) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.resize(net.minecraft.client.Minecraft.getInstance(), ${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "getBrandings" -> if (call.arguments.size == 1 && scopeStr?.contains("FMLCommonHandler") == true) {
                    call.replace(StaticJavaParser.parseExpression("java.util.Collections.singletonList(net.minecraftforge.fml.BrandingControl.getClientBranding())"))
                    cu.imports.removeIf { "FMLCommonHandler" in it.nameAsString }
                    changed = true
                }
                "drawString", "drawStringWithShadow" -> if (call.arguments.size == 4 && call.getArgument(0).toString() != ms && "MatrixStack" !in call.getArgument(0).toString()) {
                    val sType = call.scope.orElse(null)?.let { s ->
                        runCatching { s.calculateResolvedType().describe() }.getOrNull() ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, s)
                    }
                    val isFontReceiver = sType == "net.minecraft.client.gui.FontRenderer" ||
                        sType?.endsWith(".LegacyFontRenderer") == true ||
                        (sType == null && (scopeStr == null || scopeStr == "font" || scopeStr == "fontRenderer" || scopeStr.endsWith(".font") || scopeStr.endsWith(".fontRenderer") || "fontrenderer" in scopeStr.lowercase()))
                    if (isFontReceiver) {
                        call.arguments.add(0, StaticJavaParser.parseExpression(ms))
                        changed = true
                    }
                } else if (call.nameAsString == "drawString" && call.arguments.size == 5 && "MatrixStack" !in call.getArgument(0).toString()) {
                    val sType = call.scope.orElse(null)?.let { s ->
                        runCatching { s.calculateResolvedType().describe() }.getOrNull() ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, s)
                    }
                    val isFontReceiver = sType == "net.minecraft.client.gui.FontRenderer" ||
                        sType?.endsWith(".LegacyFontRenderer") == true ||
                        (sType == null && (scopeStr == null || scopeStr == "font" || scopeStr == "fontRenderer" || scopeStr.endsWith(".font") || scopeStr.endsWith(".fontRenderer") || "fontrenderer" in scopeStr.lowercase()))
                    if (isFontReceiver) {
                        val p = if (scopeStr != null) "$scopeStr." else ""
                        val a0 = call.getArgument(0)
                        val a1 = call.getArgument(1)
                        val a2 = call.getArgument(2)
                        val a3 = call.getArgument(3)
                        val a4 = call.getArgument(4)
                        val a4Str = a4.toString().trim()
                        if (a4Str == "false") {
                            call.replace(StaticJavaParser.parseExpression("${p}drawString($ms, $a0, $a1, $a2, $a3)"))
                        } else if (a4Str == "true") {
                            call.replace(StaticJavaParser.parseExpression("${p}drawStringWithShadow($ms, $a0, $a1, $a2, $a3)"))
                        } else {
                            val parentStmt = call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt
                            if (parentStmt != null) {
                                parentStmt.replace(
                                    StaticJavaParser.parseStatement(
                                        "if ($a4) { ${p}drawStringWithShadow($ms, $a0, $a1, $a2, $a3); } else { ${p}drawString($ms, $a0, $a1, $a2, $a3); }"
                                    )
                                )
                            } else {
                                call.replace(
                                    StaticJavaParser.parseExpression(
                                        "(($a4) ? ${p}drawStringWithShadow($ms, $a0, $a1, $a2, $a3) : ${p}drawString($ms, $a0, $a1, $a2, $a3))"
                                    )
                                )
                            }
                        }
                        changed = true
                    } else if (call.nameAsString == "drawString" && call.arguments.size == 5 &&
                        ("font" in call.getArgument(0).toString().lowercase() ||
                            hasEnclosingGuiOrScreen(cu, call, false, projectGuiContainerFqns, projectGuiScreenFqns, projectAbstractGuiFqns, sdkContext))
                    ) {
                        call.replace(
                            StaticJavaParser.parseExpression(
                                "net.minecraft.client.gui.AbstractGui.drawString($ms, ${call.arguments.joinToString(", ")})"
                            )
                        )
                        changed = true
                    }
                }
                "drawSplitString" -> if (call.arguments.size == 5) {
                    val sType = call.scope.orElse(null)?.let { s ->
                        runCatching { s.calculateResolvedType().describe() }.getOrNull() ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, s)
                    }
                    val isFontReceiver = sType == "net.minecraft.client.gui.FontRenderer" ||
                        sType?.endsWith(".LegacyFontRenderer") == true ||
                        (sType == null && (scopeStr == null || scopeStr == "font" || scopeStr == "fontRenderer" || scopeStr.endsWith(".font") || scopeStr.endsWith(".fontRenderer") || "fontrenderer" in scopeStr.lowercase()))
                    if (isFontReceiver) {
                        val p = if (scopeStr != null) "$scopeStr." else ""
                        call.replace(
                            StaticJavaParser.parseExpression(
                                "${p}func_238418_a_(new net.minecraft.util.text.StringTextComponent(${call.getArgument(0)}), ${call.getArgument(1)}, ${call.getArgument(2)}, ${call.getArgument(3)}, ${call.getArgument(4)})"
                            )
                        )
                        changed = true
                    }
                }
                "getUnicodeFlag" -> if (call.arguments.isEmpty()) {
                    val sType = call.scope.orElse(null)?.let { s ->
                        runCatching { s.calculateResolvedType().describe() }.getOrNull() ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, s)
                    }
                    val isFontReceiver = sType == "net.minecraft.client.gui.FontRenderer" ||
                        sType?.endsWith(".LegacyFontRenderer") == true ||
                        (sType == null && (scopeStr == null || scopeStr == "font" || scopeStr == "fontRenderer" || scopeStr.endsWith(".font") || scopeStr.endsWith(".fontRenderer") || "fontrenderer" in scopeStr.lowercase()))
                    if (isFontReceiver) {
                        call.setName("getBidiFlag")
                        changed = true
                    }
                }
                "setUnicodeFlag" -> if (call.arguments.size == 1) {
                    val sType = call.scope.orElse(null)?.let { s ->
                        runCatching { s.calculateResolvedType().describe() }.getOrNull() ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, s)
                    }
                    val isFontReceiver = sType == "net.minecraft.client.gui.FontRenderer" ||
                        sType?.endsWith(".LegacyFontRenderer") == true ||
                        (sType == null && (scopeStr == null || scopeStr == "font" || scopeStr == "fontRenderer" || scopeStr.endsWith(".font") || scopeStr.endsWith(".fontRenderer") || "fontrenderer" in scopeStr.lowercase()))
                    if (isFontReceiver) {
                        val stmt = call.findAncestor(ExpressionStmt::class.java).orElse(null)
                        if (stmt != null && stmt.expression === call && stmt.parentNode.orElse(null) is BlockStmt) {
                            stmt.remove()
                        } else {
                            val mPkg = sdkContext?.bridgePackage("ModporterLegacyModels", cfgPkg) ?: cfgPkg
                            if (mPkg.isNotEmpty()) {
                                call.replace(StaticJavaParser.parseExpression("$mPkg.ModporterLegacyModels.setUnicodeFlag(${scopeStr ?: "this.font"}, ${call.getArgument(0)})"))
                            } else if (stmt != null && stmt.expression === call) {
                                stmt.replace(BlockStmt())
                            }
                        }
                        changed = true
                    }
                }
                "drawCenteredString" -> if (call.arguments.size == 5 && "MatrixStack" !in call.getArgument(0).toString()) {
                    val p = if (scopeStr != null) "$scopeStr." else ""
                    call.replace(StaticJavaParser.parseExpression("${p}drawCenteredString($ms, ${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "drawBackground" -> if (call.arguments.size == 1 && targetsScreenClass(cu, call, projectGuiContainerFqns, projectGuiScreenFqns, sdkContext)) {
                    call.setName("renderDirtBackground")
                    changed = true
                }
                "drawScreen" -> if (call.arguments.size == 3 && scopeStr != null) {
                    val sType = call.scope.orElse(null)?.let { s ->
                        runCatching { s.calculateResolvedType().describe() }.getOrNull() ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, s)
                    }
                    if (sType == "net.minecraft.client.gui.screen.Screen" ||
                        sType?.endsWith("NotificationModUpdateScreen") == true ||
                        "Screen" in sType.orEmpty() ||
                        "notification" in scopeStr.lowercase() ||
                        targetsScreenClass(cu, call, projectGuiContainerFqns, projectGuiScreenFqns, sdkContext)
                    ) {
                        call.replace(StaticJavaParser.parseExpression("$scopeStr.render($ms, ${call.arguments.joinToString(", ")})"))
                        changed = true
                    }
                }
                "drawButton" -> if (call.arguments.size == 4 && scopeStr != null) {
                    val sType = call.scope.orElse(null)?.let { s ->
                        runCatching { s.calculateResolvedType().describe() }.getOrNull() ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, s)
                    }
                    if (sType in setOf("net.minecraft.client.gui.widget.button.Button", "net.minecraft.client.gui.widget.Widget") ||
                        "button" in scopeStr.lowercase()
                    ) {
                        call.replace(StaticJavaParser.parseExpression("$scopeStr.render($ms, ${call.getArgument(1)}, ${call.getArgument(2)}, ${call.getArgument(3)})"))
                        changed = true
                    }
                }
                "disableSecurityWarning" -> if (call.arguments.isEmpty()) {
                    val stmt = call.findAncestor(ExpressionStmt::class.java).orElse(null)
                    if (stmt != null && stmt.expression === call && stmt.parentNode.orElse(null) is BlockStmt) {
                        stmt.remove()
                        changed = true
                    }
                }
                "handleComponentClick" -> if (call.arguments.size == 1 && targetsScreenClass(cu, call, projectGuiContainerFqns, projectGuiScreenFqns, sdkContext)) {
                    val p = if (scopeStr != null) "$scopeStr." else ""
                    call.replace(StaticJavaParser.parseExpression("${p}handleComponentClicked((${call.getArgument(0)}).getStyle())"))
                    changed = true
                }
                "isActiveAndMatches" -> if (call.arguments.size == 1 && call.scope.isPresent) {
                    val arg0 = call.getArgument(0)
                    val aType = runCatching { arg0.calculateResolvedType().describe() }.getOrNull()
                    if ((aType == "int" || aType == "java.lang.Integer" || (aType == null && !arg0.toString().contains("InputMappings"))) &&
                        "getInputByCode" !in arg0.toString()
                    ) {
                        call.setArgument(0, StaticJavaParser.parseExpression("net.minecraft.client.util.InputMappings.getInputByCode($arg0, 0)"))
                        changed = true
                    }
                }
                "drawDefaultBackground" -> if (call.arguments.isEmpty() && targetsScreenClass(cu, call, projectGuiContainerFqns, projectGuiScreenFqns, sdkContext)) {
                    call.setName("renderBackground")
                    call.addArgument(StaticJavaParser.parseExpression(ms))
                    changed = true
                }
                "renderHoveredToolTip" -> if (call.arguments.size == 2 && targetsScreenClass(cu, call, projectGuiContainerFqns, projectGuiScreenFqns, sdkContext)) {
                    call.setName("renderHoveredTooltip")
                    call.arguments.add(0, StaticJavaParser.parseExpression(ms))
                    changed = true
                }
                "renderToolTip" -> if (call.arguments.size == 3 && targetsScreenClass(cu, call, projectGuiContainerFqns, projectGuiScreenFqns, sdkContext)) {
                    val isSelfOrSuper = scopeStr == null || scopeStr == "this" || scopeStr == "super" || scopeStr.endsWith(".this")
                    val recvType = if (!isSelfOrSuper && call.scope.isPresent) {
                        runCatching { call.scope.get().calculateResolvedType().describe() }.getOrNull()
                            ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, call.scope.get())
                    } else null
                    val isProjectScreenSub = recvType != null && (
                        recvType in projectGuiScreenFqns || recvType in projectGuiContainerFqns ||
                            projectGuiScreenFqns.any { it.substringAfterLast('.') == recvType.substringAfterLast('.') } ||
                            projectGuiContainerFqns.any { it.substringAfterLast('.') == recvType.substringAfterLast('.') }
                        )
                    if (isSelfOrSuper || isProjectScreenSub) {
                        val p = if (scopeStr != null) "$scopeStr." else ""
                        call.replace(StaticJavaParser.parseExpression("${p}renderTooltip($ms, ${call.arguments.joinToString(", ")})"))
                    } else {
                        call.replace(
                            StaticJavaParser.parseExpression(
                                "$scopeStr.func_243308_b($ms, $scopeStr.getTooltipFromItem(${call.getArgument(0)}), ${call.getArgument(1)}, ${call.getArgument(2)})"
                            )
                        )
                    }
                    changed = true
                }
                "drawHoveringText" -> if (call.arguments.size == 7 && (scopeStr == "GuiUtils" || scopeStr?.endsWith(".GuiUtils") == true)) {
                    call.replace(
                        StaticJavaParser.parseExpression(
                            "net.minecraftforge.fml.client.gui.GuiUtils.drawHoveringText($ms, com.google.common.collect.Lists.transform(${call.getArgument(0)}, net.minecraft.util.text.StringTextComponent::new), ${call.getArgument(1)}, ${call.getArgument(2)}, ${call.getArgument(3)}, ${call.getArgument(4)}, ${call.getArgument(5)}, ${call.getArgument(6)})"
                        )
                    )
                    changed = true
                } else if (call.arguments.size in 3..4 && targetsScreenClass(cu, call, projectGuiContainerFqns, projectGuiScreenFqns, sdkContext)) {
                    val p = if (scopeStr != null) "$scopeStr." else ""
                    val fontFallback = if (scopeStr == null || scopeStr == "this" || scopeStr == "super" || scopeStr.endsWith(".this")) {
                        "font"
                    } else {
                        "net.minecraft.client.Minecraft.getInstance().fontRenderer"
                    }
                    val arg0 = call.getArgument(0)
                    val isSingleString = arg0.isStringLiteralExpr ||
                        runCatching { arg0.calculateResolvedType().describe() }.getOrNull() == "java.lang.String"
                    if (call.arguments.size == 3 && isSingleString) {
                        call.replace(StaticJavaParser.parseExpression("${p}renderTooltip($ms, new net.minecraft.util.text.StringTextComponent($arg0), ${call.getArgument(1)}, ${call.getArgument(2)})"))
                    } else if (call.arguments.size == 3) {
                        call.replace(StaticJavaParser.parseExpression("${p}renderWrappedToolTip($ms, com.google.common.collect.Lists.transform($arg0, net.minecraft.util.text.StringTextComponent::new), ${call.getArgument(1)}, ${call.getArgument(2)}, $fontFallback)"))
                    } else {
                        call.replace(StaticJavaParser.parseExpression("${p}renderWrappedToolTip($ms, com.google.common.collect.Lists.transform($arg0, net.minecraft.util.text.StringTextComponent::new), ${call.getArgument(1)}, ${call.getArgument(2)}, ${call.getArgument(3)})"))
                    }
                    changed = true
                }
                "add", "remove" -> if (call.arguments.size == 1 && call.scope.orElse(null) is MethodCallExpr) {
                    val inner = call.scope.get() as MethodCallExpr
                    if (inner.arguments.isEmpty() && inner.scope.isPresent && inner.nameAsString in setOf("getButtonList", "getWidgetList")) {
                        val evScope = inner.scope.get()
                        val evType = runCatching { evScope.calculateResolvedType().describe() }.getOrNull()
                            ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, evScope)
                        if (inner.nameAsString == "getButtonList" || (evType != null && "InitGuiEvent" in evType) || "event" in evScope.toString().lowercase()) {
                            val helper = if (call.nameAsString == "add") "addWidget" else "removeWidget"
                            call.replace(StaticJavaParser.parseExpression("$evScope.$helper(${call.getArgument(0)})"))
                            changed = true
                        }
                    }
                }
                "getButtonList" -> if (call.arguments.isEmpty() && call.scope.isPresent) {
                    val p = call.parentNode.orElse(null)
                    val handledByAddRemove = p is MethodCallExpr && p.scope.orElse(null) === call && p.nameAsString in setOf("add", "remove") && p.arguments.size == 1
                    if (!handledByAddRemove) {
                        call.setName("getWidgetList")
                        changed = true
                    }
                }
                "drawTextBox" -> if (call.arguments.isEmpty()) {
                    val p = if (scopeStr != null) "$scopeStr." else ""
                    call.replace(StaticJavaParser.parseExpression("${p}render($ms, 0, 0, 0.0F)"))
                    changed = true
                }
                "textboxKeyTyped" -> if (call.arguments.size == 2 && scopeStr != null) {
                    val exprStr = "($scopeStr.charTyped(${call.getArgument(0)}, 0) || $scopeStr.keyPressed(${call.getArgument(1)}, 0, 0))"
                    val parentStmt = call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt
                    if (parentStmt != null && parentStmt.expression === call) {
                        parentStmt.replace(StaticJavaParser.parseStatement("if $exprStr {}"))
                    } else {
                        call.replace(StaticJavaParser.parseExpression(exprStr))
                    }
                    changed = true
                }
                "updateCursorCounter" -> if (call.arguments.isEmpty()) {
                    call.setName("tick")
                    changed = true
                }
                "getCharWidth" -> if (call.arguments.size == 1 && scopeStr != null) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.getStringWidth(String.valueOf(${call.getArgument(0)}))"))
                    changed = true
                }
                "listFormattedStringToWidth" -> if (call.arguments.size == 2 && scopeStr != null) {
                    call.replace(StaticJavaParser.parseExpression("java.util.Arrays.asList($scopeStr.trimStringToWidth(new net.minecraft.util.text.StringTextComponent(${call.getArgument(0)}), ${call.getArgument(1)}).stream().map(Object::toString).toArray(String[]::new))"))
                    changed = true
                }
                "setFocused" -> if (call.arguments.size == 1 && scopeStr != null) {
                    val sType = runCatching { call.scope.get().calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, call.scope.get())
                    if (sType in setOf("net.minecraft.client.gui.GuiTextField", "net.minecraft.client.gui.widget.TextFieldWidget") ||
                        "text" in scopeStr.lowercase() || "field" in scopeStr.lowercase() || "input" in scopeStr.lowercase() || "name" in scopeStr.lowercase()
                    ) {
                        call.setName("setFocused2")
                        changed = true
                    }
                }
                "isShiftKeyDown", "isCtrlKeyDown", "isAltKeyDown" -> if (call.arguments.isEmpty() &&
                    scopeStr != null && (
                        scopeStr.substringAfterLast('.') in setOf("GuiScreen", "Screen") ||
                            targetsScreenClass(cu, call, projectGuiContainerFqns, projectGuiScreenFqns, sdkContext) ||
                            runCatching { Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, StaticJavaParser.parseClassOrInterfaceType(scopeStr)) }
                                .getOrNull()?.let { it in projectGuiScreenFqns || it in projectGuiContainerFqns } == true
                        )
                ) {
                    val repl = when (call.nameAsString) {
                        "isShiftKeyDown" -> "net.minecraft.client.gui.screen.Screen.hasShiftDown()"
                        "isCtrlKeyDown" -> "net.minecraft.client.gui.screen.Screen.hasControlDown()"
                        else -> "net.minecraft.client.gui.screen.Screen.hasAltDown()"
                    }
                    call.replace(StaticJavaParser.parseExpression(repl))
                    changed = true
                }
                "initGui" -> if (call.arguments.isEmpty() && scopeStr != null && scopeStr != "this" && scopeStr != "super" &&
                    targetsScreenClass(cu, call, projectGuiContainerFqns, projectGuiScreenFqns, sdkContext)
                ) {
                    call.replace(StaticJavaParser.parseExpression("$scopeStr.init(net.minecraft.client.Minecraft.getInstance(), $scopeStr.width, $scopeStr.height)"))
                    changed = true
                }
                "isMouseOver" -> if (call.arguments.isEmpty() && scopeStr != null) {
                    val sType = runCatching { call.scope.get().calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, call.scope.get())
                    if (sType != null && ("GuiButton" in sType || "widget.button." in sType || sType.endsWith(".Widget") || sType.endsWith(".Button"))) {
                        call.setName("isHovered")
                        changed = true
                    }
                }
            }
        }

        // Rewrite GuiTextField / TextFieldWidget method references & external widget .width / .height reads
        for (mr in cu.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).toList()) {
            if (mr.findCompilationUnit().isEmpty) continue
            val sc = mr.scope.toString().substringAfterLast('.')
            val isTf = sc in setOf("GuiTextField", "TextFieldWidget") ||
                projectTextFieldFqns.any { it.substringAfterLast('.') == sc }
            if (isTf && mr.identifier == "updateCursorCounter") {
                mr.setIdentifier("tick")
                changed = true
            } else if (isTf && mr.identifier == "drawTextBox") {
                val ms = mr.findAncestor(MethodDeclaration::class.java).orElse(null)
                    ?.parameters?.firstOrNull { it.typeAsString.endsWith("MatrixStack") }?.nameAsString
                    ?: "new com.mojang.blaze3d.matrix.MatrixStack()"
                mr.replace(StaticJavaParser.parseExpression("(modporterTf -> modporterTf.render($ms, 0, 0, 0.0F))"))
                changed = true
            }
        }

        // Rename Widget/Button `.enabled` -> `.active`, `.displayString` -> setMessage/getMessage, and external `.width`/`.height` -> `.getWidth()`/`.getHeight()`
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList().asReversed()) {
            if (fa.findCompilationUnit().isEmpty) continue
            val name = fa.nameAsString
            if (name !in setOf("enabled", "displayString", "width", "height", "mc", "id")) continue
            val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
            val tail = fa.scope.toString().substringAfterLast('.').lowercase()
            if (name == "mc") {
                if (fa.scope.toString() in setOf("this", "super") || fa.scope.toString().endsWith(".this")) continue
                val p = fa.parentNode.orElse(null)
                if (p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa) continue
                val isExternalScreen = sType != null && (
                    sType in setOf(
                        "net.minecraft.client.gui.GuiScreen",
                        "net.minecraft.client.gui.screen.Screen",
                        "net.minecraft.client.gui.inventory.GuiContainer",
                        "net.minecraft.client.gui.screen.inventory.ContainerScreen",
                    ) || sType in projectGuiScreenFqns || sType in projectGuiContainerFqns ||
                        projectGuiScreenFqns.any { it.substringAfterLast('.') == sType.substringAfterLast('.') } ||
                        projectGuiContainerFqns.any { it.substringAfterLast('.') == sType.substringAfterLast('.') }
                    )
                if (isExternalScreen) {
                    fa.replace(StaticJavaParser.parseExpression("${fa.scope}.getMinecraft()"))
                    changed = true
                }
                continue
            }
            if (name == "id") {
                if (cfgPkg.isEmpty()) continue
                val isStrictButtonType = (sType != null && (
                    sType in setOf(
                        "net.minecraft.client.gui.GuiButton",
                        "net.minecraft.client.gui.widget.button.Button",
                        "net.minecraft.client.gui.widget.button.AbstractButton",
                        "net.minecraft.client.gui.widget.Widget",
                        "GuiButton",
                        "Button",
                        "AbstractButton",
                        "Widget",
                    ) || sType in projectGuiButtonFqns ||
                        projectGuiButtonFqns.any { it.substringAfterLast('.') == sType.substringAfterLast('.') } ||
                        sdkContext?.sourceIndex?.isSubtype(sType, "net.minecraft.client.gui.GuiButton") == true
                    )) || (sType == null && (fa.scope.toString() in setOf("button", "btn") || fa.scope.toString().endsWith(".getButton()")))
                if (isStrictButtonType) {
                    val p = fa.parentNode.orElse(null)
                    if (p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa && p.operator == com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN) {
                        p.replace(StaticJavaParser.parseExpression("$cfgPkg.ModporterLegacyGuiConfig.registerWidgetId(${fa.scope}, ${p.value})"))
                    } else if (!(p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa)) {
                        fa.replace(StaticJavaParser.parseExpression("$cfgPkg.ModporterLegacyGuiConfig.getWidgetId(${fa.scope})"))
                    }
                    changed = true
                }
                continue
            }
            if (name in setOf("width", "height")) {
                if (fa.scope.toString() in setOf("this", "super") || fa.scope.toString().endsWith(".this")) continue
                val isExternalWidget = (sType != null && (
                    sType in setOf(
                        "net.minecraft.client.gui.GuiTextField",
                        "net.minecraft.client.gui.widget.TextFieldWidget",
                        "net.minecraft.client.gui.GuiButton",
                        "net.minecraft.client.gui.widget.button.Button",
                        "net.minecraft.client.gui.widget.Widget",
                    ) || "GuiButtonExt" in sType || "GuiSlider" in sType || "GuiCheckBox" in sType || "widget." in sType ||
                        sType in projectGuiButtonFqns || sType in projectTextFieldFqns ||
                        projectGuiButtonFqns.any { it.substringAfterLast('.') == sType.substringAfterLast('.') } ||
                        projectTextFieldFqns.any { it.substringAfterLast('.') == sType.substringAfterLast('.') }
                    )) || "textfield" in tail || "slider" in tail || "checkbox" in tail || tail.startsWith("chbx")
                if (isExternalWidget) {
                    val p = fa.parentNode.orElse(null)
                    if (p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa && p.operator == com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN) {
                        val setter = if (name == "width") "setWidth" else "setHeight"
                        p.replace(StaticJavaParser.parseExpression("${fa.scope}.$setter(${p.value})"))
                        changed = true
                    } else if (!(p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa)) {
                        val getter = if (name == "width") "getWidth()" else "getHeight()"
                        fa.replace(StaticJavaParser.parseExpression("${fa.scope}.$getter"))
                        changed = true
                    }
                }
                continue
            }
            val isButtonOrWidget = sType != null && (
                "GuiButton" in sType || "GuiButtonExt" in sType || "GuiSlider" in sType || "GuiCheckBox" in sType ||
                    "widget.button." in sType || sType.endsWith(".Widget") || sType.endsWith(".Button") ||
                    sType in projectGuiButtonFqns || projectGuiButtonFqns.any { it.substringAfterLast('.') == sType.substringAfterLast('.') } ||
                    sdkContext?.sourceIndex?.isSubtype(sType, "net.minecraft.client.gui.GuiButton") == true
                ) || tail.startsWith("btn") || "button" in tail || "slider" in tail || "checkbox" in tail || tail.startsWith("chbx")
            if (!isButtonOrWidget) continue
            if (name == "enabled") {
                fa.setName("active")
                changed = true
            } else {
                val p = fa.parentNode.orElse(null)
                if (p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa && p.operator == com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN) {
                    p.replace(StaticJavaParser.parseExpression("${fa.scope}.setMessage(${toTextComponentExpr(p.value)})"))
                } else if (!(p is com.github.javaparser.ast.expr.AssignExpr && p.target === fa)) {
                    fa.replace(StaticJavaParser.parseExpression("${fa.scope}.getMessage().getString()"))
                }
                changed = true
            }
        }

        // Handle ContainerScreen calling super(container) without PlayerInventory/ITextComponent
        return changed
    }

    private fun targetsScreenClass(
        cu: CompilationUnit,
        call: MethodCallExpr,
        projectGuiContainerFqns: Set<String>,
        projectGuiScreenFqns: Set<String>,
        sdkContext: Forge1122SdkContext?,
    ): Boolean {
        val scope = call.scope.orElse(null)
        val scopeStr = scope?.toString()
        if (scopeStr == null || scopeStr == "this" || scopeStr == "super" || scopeStr.endsWith(".this")) {
            if (scopeStr == null) {
                val directCls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                if (directCls != null && directCls.methods.any { it.nameAsString == call.nameAsString && it.parameters.size == call.arguments.size }) {
                    return false
                }
                val anon = call.findAncestor(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).orElse(null)
                if (anon != null && anon.anonymousClassBody.isPresent) {
                    val matchingMethod = anon.anonymousClassBody.get()
                        .filterIsInstance<MethodDeclaration>()
                        .firstOrNull { it.nameAsString == call.nameAsString && it.parameters.size == call.arguments.size }
                    if (matchingMethod != null) {
                        val isDiffOverload = call.nameAsString == "drawHoveringText" && call.arguments.size == 3 &&
                            matchingMethod.getParameter(0).typeAsString == "String" &&
                            !call.getArgument(0).isStringLiteralExpr &&
                            runCatching { call.getArgument(0).calculateResolvedType().describe() }.getOrNull() != "java.lang.String"
                        if (!isDiffOverload) return false
                    }
                }
            }
            return hasEnclosingGuiOrScreen(cu, call, true, projectGuiContainerFqns, projectGuiScreenFqns, emptySet(), sdkContext)
        }
        val recvType = runCatching { scope.calculateResolvedType().describe() }.getOrNull()
            ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, scope)
            ?: return false
        return "Screen" in recvType || "GuiScreen" in recvType || "GuiContainer" in recvType || "ContainerScreen" in recvType ||
            recvType in projectGuiScreenFqns || recvType in projectGuiContainerFqns
    }

    private fun rewriteCommandClass(cu: CompilationUnit, cls: ClassOrInterfaceDeclaration): Boolean {
        val getNameMethod = cls.methods.firstOrNull { it.nameAsString == "getName" }
        val literalExpr = getNameMethod?.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java)
            ?.firstOrNull()?.expression?.orElse(null)?.toString()
            ?: "\"${cls.nameAsString.lowercase()}\""

        cls.extendedTypes.clear()
        if (cls.methods.none { it.nameAsString == "register" }) {
            val reg = cls.addMethod("register", Modifier.Keyword.PUBLIC, Modifier.Keyword.STATIC)
            reg.addParameter("com.mojang.brigadier.CommandDispatcher<net.minecraft.command.CommandSource>", "dispatcher")
            reg.body.ifPresent { b ->
                b.addStatement(
                    StaticJavaParser.parseStatement(
                        "dispatcher.register(net.minecraft.command.Commands.literal($literalExpr));"
                    )
                )
            }
        }
        cu.addImport("com.mojang.brigadier.CommandDispatcher")
        cu.addImport("net.minecraft.command.CommandSource")
        cu.addImport("net.minecraft.command.Commands")
        return true
    }

    private fun inferContainerTypeFromCtor(
        cu: CompilationUnit,
        cls: ClassOrInterfaceDeclaration,
        projectContainerFqns: Set<String>,
        sdkContext: Forge1122SdkContext?,
    ): String? {
        for (ctor in cls.constructors) {
            val sup = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
            if (sup != null && !sup.isThis && sup.arguments.isNotEmpty()) {
                val arg0 = sup.getArgument(0)
                if (arg0 is com.github.javaparser.ast.expr.ObjectCreationExpr) {
                    return arg0.type.nameWithScope
                }
                val resolved = runCatching { arg0.calculateResolvedType().describe() }.getOrNull()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, arg0)
                if (resolved != null && (resolved in projectContainerFqns || "Container" in resolved)) {
                    return resolved
                }
            }
        }
        val matchingParam = cls.constructors.firstOrNull()?.parameters?.firstOrNull { param ->
            val resolved = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, param.type)
            resolved in projectContainerFqns || "Container" in resolved ||
                sdkContext?.sourceIndex?.isSubtype(resolved, "net.minecraft.inventory.Container") == true ||
                sdkContext?.targetIndex?.isSubtype(resolved, "net.minecraft.inventory.Container") == true
        }
        return matchingParam?.typeAsString ?: cls.constructors.firstOrNull()?.parameters?.firstOrNull()?.typeAsString
    }

    private fun replaceSuperCall(method: MethodDeclaration, oldName: String, newName: String, newArgs: List<String>) {
        method.findAll(MethodCallExpr::class.java)
            .filter { it.nameAsString == oldName && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
            .forEach { call ->
                call.setName(newName)
                call.setArguments(NodeList(newArgs.map { StaticJavaParser.parseExpression(it) }))
            }
    }

    fun emitArtifactsIfNeeded(
        modDir: Path,
        metadata: Forge1122ModMetadata,
        collected: Collected,
        apply: Boolean,
        sdkContext: Forge1122SdkContext? = null,
        dynamicDimensions: Boolean = false,
    ): List<Pair<Path, String>> {
        val emitted = mutableListOf<Pair<Path, String>>()
        val pkg = Forge1122ConfigAndLegacyFmlRewriter.helperPackage(metadata)
        val pkgDir = modDir.resolve("src/main/java/${pkg.replace('.', '/')}")

        if (collected.needsCommandBridge && sdkContext?.isProvidedByCatalog("ModporterLegacyCommands") != true) {
            val path = pkgDir.resolve("ModporterLegacyCommands.java")
            val code = renderLegacyCommandsClass(pkg)
            if (apply) {
                Files.createDirectories(path.parent)
                Files.writeString(path, code, UTF_8)
            }
            emitted += path to code
        }
        if (collected.needsEmbeddedNetworkBridge && sdkContext?.isProvidedByCatalog("ModporterLegacyNetworkBridge") != true) {
            val path = pkgDir.resolve("ModporterLegacyNetworkBridge.java")
            val code = renderLegacyNetworkBridgeClass(pkg, dynamicDimensions)
            if (apply) {
                Files.createDirectories(path.parent)
                Files.writeString(path, code, UTF_8)
            }
            emitted += path to code
        }
        return emitted
    }

    private fun renderLegacyCommandsClass(pkg: String): String = """package $pkg;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.command.CommandSource;
import net.minecraft.command.Commands;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.ServerPlayerEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.vector.Vector3d;
import net.minecraft.util.text.ITextComponent;
import net.minecraft.util.text.StringTextComponent;
import net.minecraft.util.text.TranslationTextComponent;
import net.minecraft.world.World;

/**
 * Zero-reflection adapter bridging 1.12.2 ICommand/CommandBase onto 1.16.5 Brigadier CommandDispatcher.
 */
public final class ModporterLegacyCommands {
    private ModporterLegacyCommands() {}

    public static class CommandException extends RuntimeException {
        private final Object[] errorObjects;
        public CommandException(String message, Object... objects) {
            super(message);
            this.errorObjects = objects;
        }
        public Object[] getErrorObjects() { return errorObjects; }
    }

    public static class SyntaxErrorException extends CommandException {
        public SyntaxErrorException() { super("commands.generic.syntax"); }
        public SyntaxErrorException(String message, Object... objects) { super(message, objects); }
    }

    public static class WrongUsageException extends SyntaxErrorException {
        public WrongUsageException(String message, Object... objects) { super(message, objects); }
    }

    public static class CommandNotFoundException extends CommandException {
        public CommandNotFoundException() { super("commands.generic.notFound"); }
        public CommandNotFoundException(String message, Object... objects) { super(message, objects); }
    }

    public static class NumberInvalidException extends CommandException {
        public NumberInvalidException() { super("commands.generic.num.invalid"); }
        public NumberInvalidException(String message, Object... objects) { super(message, objects); }
    }

    public static class PlayerNotFoundException extends CommandException {
        public PlayerNotFoundException() { super("commands.generic.player.notFound"); }
        public PlayerNotFoundException(String message, Object... objects) { super(message, objects); }
    }

    public static class ServerCommandManager {}

    public static final class EntitySelector {
        private EntitySelector() {}

        @Nullable
        public static ServerPlayerEntity matchOnePlayer(@Nullable ICommandSender sender, @Nullable String target) {
            MinecraftServer srv = sender != null ? sender.getServer() : net.minecraftforge.fml.server.ServerLifecycleHooks.getCurrentServer();
            if (srv == null || target == null) return null;
            return srv.getPlayerList().getPlayerByUsername(target);
        }

        @SuppressWarnings("unchecked")
        public static <T extends net.minecraft.entity.Entity> java.util.List<T> matchEntities(
            @Nullable ICommandSender sender,
            @Nullable String token,
            Class<? extends T> targetClass
        ) {
            if (targetClass == null) return java.util.Collections.emptyList();
            if (net.minecraft.entity.player.PlayerEntity.class.isAssignableFrom(targetClass)) {
                ServerPlayerEntity p = matchOnePlayer(sender, token);
                return p != null ? java.util.Collections.singletonList((T) p) : java.util.Collections.emptyList();
            }
            return java.util.Collections.emptyList();
        }
    }

    public interface ICommandSender {
        String getName();
        default ITextComponent getDisplayName() { return new StringTextComponent(getName()); }
        void sendMessage(ITextComponent component);
        boolean canUseCommand(int permLevel, String commandName);
        default BlockPos getPosition() { return BlockPos.ZERO; }
        default Vector3d getPositionVector() { return Vector3d.ZERO; }
        World getEntityWorld();
        @Nullable default Entity getCommandSenderEntity() { return null; }
        default boolean sendCommandFeedback() { return true; }
        @Nullable MinecraftServer getServer();
    }

    private static final class CommandSourceSender implements ICommandSender {
        private final CommandSource source;
        CommandSourceSender(CommandSource source) { this.source = source; }
        @Override public String getName() { return source.getName(); }
        @Override public void sendMessage(ITextComponent component) { source.sendFeedback(component, false); }
        @Override public boolean canUseCommand(int permLevel, String commandName) { return source.hasPermissionLevel(permLevel); }
        @Override public BlockPos getPosition() { return new BlockPos(source.getPos()); }
        @Override public Vector3d getPositionVector() { return source.getPos(); }
        @Override public World getEntityWorld() { return source.getWorld(); }
        @Override public Entity getCommandSenderEntity() { return source.getEntity(); }
        @Override public MinecraftServer getServer() { return source.getServer(); }
    }

    private static final class EntitySender implements ICommandSender {
        private final Entity entity;
        EntitySender(Entity entity) { this.entity = entity; }
        @Override public String getName() { return entity.getName().getString(); }
        @Override public ITextComponent getDisplayName() { return entity.getDisplayName(); }
        @Override public void sendMessage(ITextComponent component) { if (component != null) entity.sendMessage(component, net.minecraft.util.Util.DUMMY_UUID); }
        @Override public boolean canUseCommand(int permLevel, String commandName) { return entity.hasPermissionLevel(permLevel); }
        @Override public BlockPos getPosition() { return entity.getPosition(); }
        @Override public Vector3d getPositionVector() { return entity.getPositionVec(); }
        @Override public World getEntityWorld() { return entity.world; }
        @Override public Entity getCommandSenderEntity() { return entity; }
        @Override public MinecraftServer getServer() { return entity.getServer(); }
    }

    public interface ICommand extends Comparable<ICommand> {
        String getName();
        String getUsage(ICommandSender sender);
        default List<String> getAliases() { return Collections.emptyList(); }
        void execute(MinecraftServer server, ICommandSender sender, String[] args) throws CommandException;
        default boolean checkPermission(MinecraftServer server, ICommandSender sender) { return true; }
        default List<String> getTabCompletions(MinecraftServer server, ICommandSender sender, String[] args, @Nullable BlockPos targetPos) {
            return Collections.emptyList();
        }
        default boolean isUsernameIndex(String[] args, int index) { return false; }
        @Override default int compareTo(ICommand o) { return getName().compareTo(o.getName()); }
    }

    public abstract static class CommandBase implements ICommand {
        public static String buildString(String[] args, int startPos) {
            StringBuilder sb = new StringBuilder();
            for (int i = startPos; i < args.length; i++) {
                if (i > startPos) sb.append(" ");
                sb.append(args[i]);
            }
            return sb.toString();
        }
        public static net.minecraft.util.text.ITextComponent getChatComponentFromNthArg(ICommandSender sender, String[] args, int index) {
            if (args == null || index < 0 || index >= args.length) return new net.minecraft.util.text.StringTextComponent("");
            return new net.minecraft.util.text.StringTextComponent(buildString(args, index));
        }
        public static net.minecraft.util.text.ITextComponent getChatComponentFromNthArg(ICommandSender sender, String[] args, int index, boolean checkPermission) {
            return getChatComponentFromNthArg(sender, args, index);
        }
        public static int parseInt(String input) throws NumberInvalidException {
            try { return Integer.parseInt(input); } catch (NumberFormatException e) { throw new NumberInvalidException("commands.generic.num.invalid", input); }
        }
        public static int parseInt(String input, int min) throws NumberInvalidException {
            return parseInt(input, min, Integer.MAX_VALUE);
        }
        public static int parseInt(String input, int min, int max) throws NumberInvalidException {
            int i = parseInt(input);
            if (i < min) throw new NumberInvalidException("commands.generic.num.tooSmall", i, min);
            if (i > max) throw new NumberInvalidException("commands.generic.num.tooBig", i, max);
            return i;
        }
        public static double parseDouble(String input) throws NumberInvalidException {
            try { return Double.parseDouble(input); } catch (NumberFormatException e) { throw new NumberInvalidException("commands.generic.num.invalid", input); }
        }
        public static double parseDouble(String input, double min) throws NumberInvalidException {
            return parseDouble(input, min, Double.MAX_VALUE);
        }
        public static double parseDouble(String input, double min, double max) throws NumberInvalidException {
            double d = parseDouble(input);
            if (d < min) throw new NumberInvalidException("commands.generic.num.tooSmall", d, min);
            if (d > max) throw new NumberInvalidException("commands.generic.num.tooBig", d, max);
            return d;
        }
        public static double parseDouble(double base, String input, boolean centerBlock) throws NumberInvalidException {
            return parseDouble(base, input, -30000000, 30000000, centerBlock);
        }
        public static double parseDouble(double base, String input, int min, int max, boolean centerBlock) throws NumberInvalidException {
            return parseCoordinate(base, input, min, max, centerBlock).getResult();
        }
        public static boolean parseBoolean(String input) throws CommandException {
            if ("true".equalsIgnoreCase(input) || "1".equals(input)) return true;
            if ("false".equalsIgnoreCase(input) || "0".equals(input)) return false;
            throw new CommandException("commands.generic.boolean.invalid", input);
        }
        public static net.minecraft.util.math.BlockPos parseBlockPos(ICommandSender sender, String[] args, int startIndex, boolean centerBlock) throws NumberInvalidException {
            net.minecraft.util.math.BlockPos pos = sender != null ? sender.getPosition() : net.minecraft.util.math.BlockPos.ZERO;
            return new net.minecraft.util.math.BlockPos(
                parseCoordinate(pos.getX(), args[startIndex], -30000000, 30000000, centerBlock).getResult(),
                parseCoordinate(pos.getY(), args[startIndex + 1], 0, 256, false).getResult(),
                parseCoordinate(pos.getZ(), args[startIndex + 2], -30000000, 30000000, centerBlock).getResult()
            );
        }
        public static java.util.List<String> getTabCompletionCoordinate(String[] inputArgs, int index, @javax.annotation.Nullable net.minecraft.util.math.BlockPos pos) {
            if (pos == null) return java.util.Collections.singletonList("~");
            int offset = inputArgs.length - 1 - index;
            String s = offset == 0 ? Integer.toString(pos.getX()) : (offset == 1 ? Integer.toString(pos.getY()) : (offset == 2 ? Integer.toString(pos.getZ()) : "~"));
            return java.util.Collections.singletonList(s);
        }
        public static java.util.List<String> getTabCompletionCoordinateXZ(String[] inputArgs, int index, @javax.annotation.Nullable net.minecraft.util.math.BlockPos pos) {
            if (pos == null) return java.util.Collections.singletonList("~");
            int offset = inputArgs.length - 1 - index;
            String s = offset == 0 ? Integer.toString(pos.getX()) : (offset == 1 ? Integer.toString(pos.getZ()) : "~");
            return java.util.Collections.singletonList(s);
        }
        public static java.util.List<String> getListOfStringsMatchingLastWord(String[] inputArgs, String... possibilities) {
            return getListOfStringsMatchingLastWord(inputArgs, java.util.Arrays.asList(possibilities));
        }
        public static java.util.List<String> getListOfStringsMatchingLastWord(String[] inputArgs, java.util.Collection<?> possibilities) {
            String last = inputArgs != null && inputArgs.length > 0 ? inputArgs[inputArgs.length - 1] : "";
            java.util.List<String> list = new java.util.ArrayList<>();
            if (possibilities != null) {
                for (Object obj : possibilities) {
                    if (obj == null) continue;
                    String s = String.valueOf(obj);
                    if (s.regionMatches(true, 0, last, 0, last.length())) {
                        list.add(s);
                    }
                }
            }
            return list;
        }
        public static void notifyCommandListener(ICommandSender sender, ICommand command, String translationKey, Object... args) {
            sender.sendMessage(new TranslationTextComponent(translationKey, args));
        }
        public static ServerPlayerEntity getCommandSenderAsPlayer(ICommandSender sender) throws PlayerNotFoundException {
            Entity e = sender.getCommandSenderEntity();
            if (e instanceof ServerPlayerEntity) return (ServerPlayerEntity) e;
            throw new PlayerNotFoundException("commands.generic.player.notFound");
        }
        public static ServerPlayerEntity getPlayer(MinecraftServer server, ICommandSender sender, String targetName) throws PlayerNotFoundException {
            if (server != null && targetName != null && !targetName.isEmpty()) {
                if ("@p".equals(targetName)) return getCommandSenderAsPlayer(sender);
                ServerPlayerEntity found = server.getPlayerList().getPlayerByUsername(targetName);
                if (found != null) return found;
            }
            throw new PlayerNotFoundException("commands.generic.player.notFound");
        }
        public static net.minecraft.block.BlockState convertArgToBlockState(net.minecraft.block.Block block, String arg) {
            return block != null ? block.getDefaultState() : net.minecraft.block.Blocks.AIR.getDefaultState();
        }
        public int getRequiredPermissionLevel() {
            return 4;
        }
        @Override
        public boolean checkPermission(MinecraftServer server, ICommandSender sender) {
            return ICommand.super.checkPermission(server, sender);
        }
        public static class CoordinateArg {
            private final double result;
            private final double amount;
            private final boolean relative;
            public CoordinateArg(double result, double amount, boolean relative) {
                this.result = result;
                this.amount = amount;
                this.relative = relative;
            }
            public double getResult() { return result; }
            public double getAmount() { return amount; }
            public boolean isRelative() { return relative; }
        }
        public static CoordinateArg parseCoordinate(double base, String input, boolean centerBlock) throws NumberInvalidException {
            return parseCoordinate(base, input, -30000000, 30000000, centerBlock);
        }
        public static CoordinateArg parseCoordinate(double base, String input, int min, int max, boolean centerBlock) throws NumberInvalidException {
            boolean rel = input != null && input.startsWith("~");
            double d0 = rel ? base : 0.0D;
            String s = rel ? input.substring(1) : (input == null ? "" : input);
            double amt = 0.0D;
            if (!rel || !s.isEmpty()) {
                amt = parseDouble(s);
                if (!rel && centerBlock && !s.contains(".")) {
                    amt += 0.5D;
                }
            }
            double res = d0 + amt;
            if (res < min) throw new NumberInvalidException("commands.generic.num.tooSmall", res, min);
            if (res > max) throw new NumberInvalidException("commands.generic.num.tooBig", res, max);
            return new CoordinateArg(res, amt, rel);
        }
    }

    public static final class ClientCommandHandler {
        public static final ClientCommandHandler instance = new ClientCommandHandler();
        public void registerCommand(ICommand command) {}
        @Nullable
        public CommandDispatcher<CommandSource> getDispatcher() { return null; }
    }

    public static void registerServerCommand(CommandDispatcher<CommandSource> dispatcher, ICommand command) {
        if (dispatcher == null || command == null) return;
        LiteralArgumentBuilder<CommandSource> root = Commands.literal(command.getName())
            .requires(src -> command.checkPermission(src.getServer(), new CommandSourceSender(src)))
            .executes(ctx -> invoke(command, ctx, new String[0]))
            .then(Commands.argument("args", StringArgumentType.greedyString())
                .suggests((ctx, builder) -> {
                    String rem = builder.getRemaining();
                    String[] parts = rem.isEmpty() ? new String[]{""} : rem.split(" ", -1);
                    for (String opt : command.getTabCompletions(ctx.getSource().getServer(), new CommandSourceSender(ctx.getSource()), parts, null)) {
                        builder.suggest(opt);
                    }
                    return builder.buildFuture();
                })
                .executes(ctx -> {
                    String raw = StringArgumentType.getString(ctx, "args").trim();
                    return invoke(command, ctx, raw.isEmpty() ? new String[0] : raw.split("\\s+"));
                }));
        dispatcher.register(root);
        for (String alias : command.getAliases()) {
            dispatcher.register(Commands.literal(alias).redirect(dispatcher.getRoot().getChild(command.getName())));
        }
    }

    public static ICommandSender asSender(@Nullable Entity e) {
        return e != null ? new EntitySender(e) : null;
    }

    public static ICommandSender asSender(@Nullable ICommandSender s) {
        return s;
    }

    public static ICommandSender asSender(@Nullable MinecraftServer s) {
        return s != null ? new CommandSourceSender(s.getCommandSource()) : null;
    }

    private static int invoke(ICommand command, CommandContext<CommandSource> ctx, String[] args) {
        CommandSource src = ctx.getSource();
        try {
            command.execute(src.getServer(), new CommandSourceSender(src), args);
            return 1;
        } catch (CommandException e) {
            src.sendErrorMessage(new TranslationTextComponent(e.getMessage(), e.getErrorObjects()));
            return 0;
        }
    }
}
"""

    private fun renderLegacyNetworkBridgeClass(pkg: String, dynamicDimensions: Boolean): String = """package $pkg;

import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.AttributeKey;
import java.util.EnumMap;
import java.util.Map;
import javax.annotation.Nullable;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.ServerPlayerEntity;
import net.minecraft.network.INetHandler;
import net.minecraft.network.PacketBuffer;
import net.minecraft.network.play.ServerPlayNetHandler;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.World;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.network.event.EventNetworkChannel;

/**
 * Zero-reflection compatibility bridge for Forge 1.12.2 FMLEmbeddedChannel, FMLProxyPacket,
 * NetworkDispatcher, TargetPoint, and IGuiHandler contracts.
 */
public final class ModporterLegacyNetworkBridge {
    private ModporterLegacyNetworkBridge() {}

    public static net.minecraft.util.RegistryKey<net.minecraft.world.World> dimensionKey(int id) {
        if (id == 0) return net.minecraft.world.World.OVERWORLD;
        if (id == -1) return net.minecraft.world.World.THE_NETHER;
        if (id == 1) return net.minecraft.world.World.THE_END;
        ${if (dynamicDimensions) "return ModporterDimensions.key(id);" else "throw new UnsupportedOperationException(\"Unmapped legacy packet dimension ID \" + id);"}
    }

    public static net.minecraftforge.fml.network.PacketDistributor.PacketTarget near(TargetPoint point) {
        return net.minecraftforge.fml.network.PacketDistributor.NEAR.with(
            net.minecraftforge.fml.network.PacketDistributor.TargetPoint.p(
                point.x, point.y, point.z, point.range, dimensionKey(point.dimension)));
    }

    public static class FMLEmbeddedChannel extends EmbeddedChannel {
        private final String channelName;
        public FMLEmbeddedChannel(String channelName, Dist side, ChannelHandler... handlers) {
            super(handlers != null ? handlers : new ChannelHandler[0]);
            this.channelName = channelName;
            if (pipeline().get("fml:inbound") == null) {
                pipeline().addFirst("fml:inbound", new io.netty.channel.ChannelInboundHandlerAdapter() {});
            }
            if (pipeline().get("fml:outbound") == null) {
                pipeline().addLast("fml:outbound", new io.netty.channel.ChannelOutboundHandlerAdapter() {});
            }
        }
        public String findChannelName() { return channelName; }
        @Override
        public boolean writeOutbound(Object... msgs) { return super.writeOutbound(msgs); }
    }

    private static ResourceLocation channelLocation(String name) {
        String clean = (name == null || name.isEmpty()) ? "default" : name.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9/._-]", "_");
        return new ResourceLocation("modporter_net", clean);
    }

    @net.minecraftforge.api.distmarker.OnlyIn(Dist.CLIENT)
    public static final class ScaledResolution {
        private final net.minecraft.client.Minecraft mc;
        public ScaledResolution(net.minecraft.client.Minecraft mc) { this.mc = mc; }
        public int getScaledWidth() { return mc.getMainWindow().getScaledWidth(); }
        public int getScaledHeight() { return mc.getMainWindow().getScaledHeight(); }
        public int getScaleFactor() { return (int) Math.max(1.0D, mc.getMainWindow().getGuiScaleFactor()); }
        public double getScaledWidth_double() { return (double) mc.getMainWindow().getScaledWidth(); }
        public double getScaledHeight_double() { return (double) mc.getMainWindow().getScaledHeight(); }
    }

    public static final class ByteBufUtils {
        private ByteBufUtils() {}
        public static int varIntByteCount(int toCount) {
            return (toCount & 0xFFFFFF80) == 0 ? 1 : ((toCount & 0xFFFFC000) == 0 ? 2 : ((toCount & 0xFFE00000) == 0 ? 3 : ((toCount & 0xF0000000) == 0 ? 4 : 5)));
        }
        public static int readVarInt(io.netty.buffer.ByteBuf from, int maxSize) {
            PacketBuffer pb = from instanceof PacketBuffer ? (PacketBuffer) from : new PacketBuffer(from);
            return pb.readVarInt();
        }
        public static void writeVarInt(io.netty.buffer.ByteBuf to, int toWrite, int maxSize) {
            PacketBuffer pb = to instanceof PacketBuffer ? (PacketBuffer) to : new PacketBuffer(to);
            pb.writeVarInt(toWrite);
        }
        public static String readUTF8String(io.netty.buffer.ByteBuf from) {
            PacketBuffer pb = from instanceof PacketBuffer ? (PacketBuffer) from : new PacketBuffer(from);
            return pb.readString(32767);
        }
        public static void writeUTF8String(io.netty.buffer.ByteBuf to, String string) {
            PacketBuffer pb = to instanceof PacketBuffer ? (PacketBuffer) to : new PacketBuffer(to);
            pb.writeString(string != null ? string : "");
        }
        public static <T extends net.minecraftforge.registries.IForgeRegistryEntry<T>> void writeRegistryEntry(io.netty.buffer.ByteBuf to, @javax.annotation.Nullable T entry) {
            net.minecraft.util.ResourceLocation rl = entry != null ? entry.getRegistryName() : null;
            writeUTF8String(to, rl != null ? rl.toString() : "");
        }
        @javax.annotation.Nullable
        public static <T extends net.minecraftforge.registries.IForgeRegistryEntry<T>> T readRegistryEntry(io.netty.buffer.ByteBuf from, net.minecraftforge.registries.IForgeRegistry<T> registry) {
            String s = readUTF8String(from);
            if (s == null || s.isEmpty() || registry == null) return null;
            net.minecraft.util.ResourceLocation rl = net.minecraft.util.ResourceLocation.tryCreate(s);
            return rl != null ? registry.getValue(rl) : null;
        }
        public static net.minecraft.item.ItemStack readItemStack(io.netty.buffer.ByteBuf from) {
            PacketBuffer pb = from instanceof PacketBuffer ? (PacketBuffer) from : new PacketBuffer(from);
            return pb.readItemStack();
        }
        public static void writeItemStack(io.netty.buffer.ByteBuf to, net.minecraft.item.ItemStack stack) {
            PacketBuffer pb = to instanceof PacketBuffer ? (PacketBuffer) to : new PacketBuffer(to);
            pb.writeItemStack(stack != null ? stack : net.minecraft.item.ItemStack.EMPTY);
        }
        @Nullable
        public static net.minecraft.nbt.CompoundNBT readTag(io.netty.buffer.ByteBuf from) {
            PacketBuffer pb = from instanceof PacketBuffer ? (PacketBuffer) from : new PacketBuffer(from);
            return pb.readCompoundTag();
        }
        public static void writeTag(io.netty.buffer.ByteBuf to, @Nullable net.minecraft.nbt.CompoundNBT tag) {
            PacketBuffer pb = to instanceof PacketBuffer ? (PacketBuffer) to : new PacketBuffer(to);
            pb.writeCompoundTag(tag);
        }
    }

    public static class FMLNetworkEvent extends net.minecraftforge.eventbus.api.Event {
        public static class ServerConnectionFromClientEvent extends FMLNetworkEvent {
            @Nullable private final net.minecraft.network.NetworkManager manager;
            @Nullable private final INetHandler handler;
            public ServerConnectionFromClientEvent() { this(null, null); }
            public ServerConnectionFromClientEvent(@Nullable net.minecraft.network.NetworkManager manager) { this(manager, null); }
            public ServerConnectionFromClientEvent(@Nullable net.minecraft.network.NetworkManager manager, @Nullable INetHandler handler) {
                this.manager = manager;
                this.handler = handler;
            }
            @Nullable public net.minecraft.network.NetworkManager getManager() { return manager; }
            @Nullable public INetHandler getHandler() { return handler; }
        }
        public static abstract class CustomPacketEvent<T extends INetHandler> extends FMLNetworkEvent {
            private final FMLProxyPacket packet;
            private final T handler;
            private final Dist side;
            @Nullable private final net.minecraft.network.NetworkManager manager;
            @Nullable private FMLProxyPacket reply;
            protected CustomPacketEvent(FMLProxyPacket packet, T handler, Dist side) {
                this(packet, handler, side, null);
            }
            protected CustomPacketEvent(FMLProxyPacket packet, T handler, Dist side, @Nullable net.minecraft.network.NetworkManager manager) {
                this.packet = packet;
                this.handler = handler;
                this.side = side;
                this.manager = manager;
            }
            public FMLProxyPacket getPacket() { return packet; }
            public T getHandler() { return handler; }
            public Dist side() { return side; }
            @Nullable public net.minecraft.network.NetworkManager getManager() { return manager; }
            @Nullable public FMLProxyPacket reply() { return reply; }
            public void setReply(@Nullable FMLProxyPacket reply) { this.reply = reply; }
        }
        public static class ServerCustomPacketEvent extends CustomPacketEvent<net.minecraft.network.play.IServerPlayNetHandler> {
            public ServerCustomPacketEvent(FMLProxyPacket packet, net.minecraft.network.play.IServerPlayNetHandler handler) {
                this(packet, handler, null);
            }
            public ServerCustomPacketEvent(FMLProxyPacket packet, net.minecraft.network.play.IServerPlayNetHandler handler, @Nullable net.minecraft.network.NetworkManager manager) {
                super(packet, handler, Dist.DEDICATED_SERVER, manager);
            }
        }
        public static class ClientCustomPacketEvent extends CustomPacketEvent<net.minecraft.client.network.play.IClientPlayNetHandler> {
            public ClientCustomPacketEvent(FMLProxyPacket packet, net.minecraft.client.network.play.IClientPlayNetHandler handler) {
                this(packet, handler, null);
            }
            public ClientCustomPacketEvent(FMLProxyPacket packet, net.minecraft.client.network.play.IClientPlayNetHandler handler, @Nullable net.minecraft.network.NetworkManager manager) {
                super(packet, handler, Dist.CLIENT, manager);
            }
        }
    }

    @net.minecraftforge.api.distmarker.OnlyIn(Dist.CLIENT)
    private static final class ClientPacketSender {
        static void send(net.minecraft.network.IPacket<?> pkt) {
            net.minecraft.client.network.play.ClientPlayNetHandler conn = net.minecraft.client.Minecraft.getInstance().getConnection();
            if (conn != null) conn.sendPacket(pkt);
        }
    }

    public static final class FMLEventChannel {
        private static final java.util.concurrent.ConcurrentHashMap<ResourceLocation, EventNetworkChannel> CHANNELS = new java.util.concurrent.ConcurrentHashMap<>();
        private final String channelName;
        private final net.minecraftforge.eventbus.api.IEventBus bus = net.minecraftforge.eventbus.api.BusBuilder.builder().build();
        private final EventNetworkChannel eventChannel;

        public FMLEventChannel(String channelName) {
            this.channelName = channelName;
            ResourceLocation id = channelLocation(channelName);
            this.eventChannel = CHANNELS.computeIfAbsent(id, rl ->
                net.minecraftforge.fml.network.NetworkRegistry.newEventChannel(rl, () -> "1", s -> true, s -> true)
            );
            this.eventChannel.addListener((net.minecraftforge.fml.network.NetworkEvent evt) -> {
                PacketBuffer buf = evt.getPayload();
                if (buf == null) return;
                net.minecraftforge.fml.network.NetworkEvent.Context ctx = evt.getSource().get();
                FMLProxyPacket pkt = new FMLProxyPacket(new PacketBuffer(buf.copy()), this.channelName);
                INetHandler nh = ctx.getNetworkManager() != null ? ctx.getNetworkManager().getNetHandler() : null;
                pkt.setHandler(nh);
                if (evt instanceof net.minecraftforge.fml.network.NetworkEvent.ServerCustomPayloadEvent) {
                    if (ctx.getSender() != null) pkt.setDispatcher(new NetworkDispatcher(ctx.getSender()));
                    if (nh instanceof net.minecraft.network.play.IServerPlayNetHandler) {
                        this.bus.post(new FMLNetworkEvent.ServerCustomPacketEvent(pkt, (net.minecraft.network.play.IServerPlayNetHandler) nh, ctx.getNetworkManager()));
                        ctx.setPacketHandled(true);
                    }
                } else if (evt instanceof net.minecraftforge.fml.network.NetworkEvent.ClientCustomPayloadEvent) {
                    if (nh instanceof net.minecraft.client.network.play.IClientPlayNetHandler) {
                        this.bus.post(new FMLNetworkEvent.ClientCustomPacketEvent(pkt, (net.minecraft.client.network.play.IClientPlayNetHandler) nh, ctx.getNetworkManager()));
                        ctx.setPacketHandled(true);
                    }
                }
            });
        }

        public void register(Object target) { this.bus.register(target); }
        public void unregister(Object target) { this.bus.unregister(target); }

        public void send(net.minecraftforge.fml.network.PacketDistributor.PacketTarget target, FMLProxyPacket pkt) {
            if (target == null || pkt == null) return;
            try {
                for (net.minecraft.network.IPacket<net.minecraft.client.network.play.IClientPlayNetHandler> p : pkt.toS3FPackets()) {
                    target.send(p);
                }
            } catch (java.io.IOException ignored) {}
        }

        public void sendToAll(FMLProxyPacket pkt) {
            net.minecraft.server.MinecraftServer srv = net.minecraftforge.fml.server.ServerLifecycleHooks.getCurrentServer();
            if (srv == null || pkt == null) return;
            try {
                for (net.minecraft.network.IPacket<net.minecraft.client.network.play.IClientPlayNetHandler> p : pkt.toS3FPackets()) {
                    for (ServerPlayerEntity sp : srv.getPlayerList().getPlayers()) sp.connection.sendPacket(p);
                }
            } catch (java.io.IOException ignored) {}
        }
        public void sendTo(FMLProxyPacket pkt, ServerPlayerEntity player) {
            if (player == null || player.connection == null || pkt == null) return;
            try {
                for (net.minecraft.network.IPacket<net.minecraft.client.network.play.IClientPlayNetHandler> p : pkt.toS3FPackets()) {
                    player.connection.sendPacket(p);
                }
            } catch (java.io.IOException ignored) {}
        }
        public void sendToAllAround(FMLProxyPacket pkt, TargetPoint point) {
            net.minecraft.server.MinecraftServer srv = net.minecraftforge.fml.server.ServerLifecycleHooks.getCurrentServer();
            if (srv == null || pkt == null || point == null) return;
            net.minecraft.util.RegistryKey<net.minecraft.world.World> destination = dimensionKey(point.dimension);
            double maxSq = point.range > 0.0D ? point.range * point.range : Double.MAX_VALUE;
            try {
                for (net.minecraft.network.IPacket<net.minecraft.client.network.play.IClientPlayNetHandler> p : pkt.toS3FPackets()) {
                    for (ServerPlayerEntity sp : srv.getPlayerList().getPlayers()) {
                        if (sp.world.getDimensionKey() == destination && sp.getDistanceSq(point.x, point.y, point.z) <= maxSq) sp.connection.sendPacket(p);
                    }
                }
            } catch (java.io.IOException ignored) {}
        }
        public void sendToAllTracking(FMLProxyPacket pkt, TargetPoint point) { sendToAllAround(pkt, point); }
        public void sendToAllTracking(FMLProxyPacket pkt, net.minecraft.entity.Entity entity) {
            if (entity == null || pkt == null || !(entity.world instanceof net.minecraft.world.server.ServerWorld)) return;
            try {
                for (net.minecraft.network.IPacket<net.minecraft.client.network.play.IClientPlayNetHandler> p : pkt.toS3FPackets()) {
                    ((net.minecraft.world.server.ServerWorld) entity.world).getChunkProvider().sendToAllTracking(entity, p);
                }
            } catch (java.io.IOException ignored) {}
        }
        public void sendToDimension(FMLProxyPacket pkt, int dimensionId) {
            net.minecraft.util.RegistryKey<net.minecraft.world.World> destination = dimensionKey(dimensionId);
            net.minecraft.server.MinecraftServer srv = net.minecraftforge.fml.server.ServerLifecycleHooks.getCurrentServer();
            if (srv == null || pkt == null) return;
            for (ServerPlayerEntity player : srv.getPlayerList().getPlayers()) {
                if (player.world.getDimensionKey() == destination) sendTo(pkt, player);
            }
        }
        public void sendToServer(FMLProxyPacket pkt) {
            if (pkt != null && net.minecraftforge.fml.loading.FMLEnvironment.dist == Dist.CLIENT) {
                net.minecraft.network.play.client.CCustomPayloadPacket c17 = pkt.toC17Packet();
                net.minecraftforge.fml.DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientPacketSender.send(c17));
            }
        }
    }

    public static final class FMLProxyPacket implements net.minecraft.network.IPacket<INetHandler> {
        private final PacketBuffer payload;
        private final String channel;
        private INetHandler netHandler;
        @Nullable private NetworkDispatcher dispatcher;

        public FMLProxyPacket(PacketBuffer payload, String channel) {
            this.payload = payload != null ? payload : new PacketBuffer(Unpooled.buffer());
            this.channel = channel;
        }

        public PacketBuffer payload() { return payload; }
        public String channel() { return channel; }
        @Nullable public INetHandler handler() { return netHandler; }
        public void setHandler(INetHandler handler) { this.netHandler = handler; }
        public void setDispatcher(NetworkDispatcher dispatcher) { this.dispatcher = dispatcher; }
        @Nullable public NetworkDispatcher getDispatcher() { return dispatcher; }
        public FMLProxyPacket copy() { return new FMLProxyPacket(new PacketBuffer(payload.copy()), channel); }
        public net.minecraft.network.play.client.CCustomPayloadPacket toC17Packet() {
            return new net.minecraft.network.play.client.CCustomPayloadPacket(channelLocation(this.channel), new PacketBuffer(this.payload.copy()));
        }
        public java.util.List<net.minecraft.network.IPacket<net.minecraft.client.network.play.IClientPlayNetHandler>> toS3FPackets() throws java.io.IOException {
            return java.util.Collections.singletonList(new net.minecraft.network.play.server.SCustomPayloadPlayPacket(channelLocation(this.channel), new PacketBuffer(this.payload.copy())));
        }
        @Override public void readPacketData(PacketBuffer buf) throws java.io.IOException {}
        @Override public void writePacketData(PacketBuffer buf) throws java.io.IOException {}
        @Override public void processPacket(INetHandler handler) {}
    }

    public static final class FMLOutboundHandler {
        public static final AttributeKey<OutboundTarget> FML_MESSAGETARGET = AttributeKey.valueOf("fml:outboundTarget");
        public static final AttributeKey<Object> FML_MESSAGETARGETARGS = AttributeKey.valueOf("fml:outboundTargetArgs");

        public enum OutboundTarget {
            NOWHERE,
            TOSERVER,
            ALL,
            PLAYER,
            ALLAROUNDPOINT,
            TRACKING_POINT,
            TRACKING_ENTITY,
            DIMENSION,
            DISPATCHER,
            REPLY
        }
    }

    public static void openGui(PlayerEntity player, Object mod, int modGuiId, World world, int x, int y, int z) {}

    public static class NetworkDispatcher {
        public static final AttributeKey<NetworkDispatcher> FML_DISPATCHER = AttributeKey.valueOf("fml:dispatcher");
        private final ServerPlayerEntity player;
        public NetworkDispatcher(@Nullable ServerPlayerEntity player) { this.player = player; }
        @Nullable
        public static NetworkDispatcher get(Channel ch) { return null; }
        public void sendProxy(FMLProxyPacket pkt) {}
        @Nullable public ServerPlayerEntity getPlayer() { return player; }
    }

    public static final class TargetPoint {
        public final int dimension;
        public final double x;
        public final double y;
        public final double z;
        public final double range;
        public TargetPoint(int dimension, double x, double y, double z, double range) {
            this.dimension = dimension;
            this.x = x;
            this.y = y;
            this.z = z;
            this.range = range;
        }
    }

    public interface IGuiHandler {
        @Nullable Object getServerGuiElement(int id, PlayerEntity player, World world, int x, int y, int z);
        @Nullable Object getClientGuiElement(int id, PlayerEntity player, World world, int x, int y, int z);
    }

    public static final class NetworkRegistry {
        public static final NetworkRegistry INSTANCE = new NetworkRegistry();
        public static final AttributeKey<Dist> CHANNEL_SOURCE = AttributeKey.valueOf("fml:channelSource");
        public static final AttributeKey<String> FML_CHANNEL = AttributeKey.valueOf("fml:channelName");
        public static final AttributeKey<String> FML_PROTOCOL_VERSION = AttributeKey.valueOf("fml:protocolVersion");
        public static final AttributeKey<INetHandler> NET_HANDLER = AttributeKey.valueOf("fml:netHandler");

        public EnumMap<Dist, FMLEmbeddedChannel> newChannel(String name, ChannelHandler... handlers) {
            EnumMap<Dist, FMLEmbeddedChannel> map = new EnumMap<>(Dist.class);
            FMLEmbeddedChannel serverCh = new FMLEmbeddedChannel(name, Dist.DEDICATED_SERVER, handlers);
            serverCh.attr(CHANNEL_SOURCE).set(Dist.DEDICATED_SERVER);
            serverCh.attr(FML_CHANNEL).set(name);
            FMLEmbeddedChannel clientCh = new FMLEmbeddedChannel(name, Dist.CLIENT, handlers);
            clientCh.attr(CHANNEL_SOURCE).set(Dist.CLIENT);
            clientCh.attr(FML_CHANNEL).set(name);
            map.put(Dist.DEDICATED_SERVER, serverCh);
            map.put(Dist.CLIENT, clientCh);
            return map;
        }

        public FMLEventChannel newEventDrivenChannel(String name) { return new FMLEventChannel(name); }

        public void registerGuiHandler(Object mod, IGuiHandler handler) {}
    }

    private static final java.util.Map<net.minecraftforge.fml.network.simple.SimpleChannel, java.util.Map<Class<?>, java.util.function.BiConsumer<?, java.util.function.Supplier<net.minecraftforge.fml.network.NetworkEvent.Context>>[]>> LEGACY_MESSAGE_HANDLERS =
        java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<>());

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static <MSG, S extends MSG> void registerLegacyMessage(
        net.minecraftforge.fml.network.simple.SimpleChannel channel,
        int id,
        Class<S> clazz,
        java.util.function.BiConsumer<MSG, PacketBuffer> encoder,
        java.util.function.Function<PacketBuffer, MSG> decoder,
        java.util.function.BiConsumer<MSG, java.util.function.Supplier<net.minecraftforge.fml.network.NetworkEvent.Context>> handler,
        java.util.Optional<net.minecraftforge.fml.network.NetworkDirection> dir
    ) {
        if (channel == null || clazz == null) return;
        java.util.Map<Class<?>, java.util.function.BiConsumer<?, java.util.function.Supplier<net.minecraftforge.fml.network.NetworkEvent.Context>>[]> byClass;
        synchronized (LEGACY_MESSAGE_HANDLERS) {
            byClass = LEGACY_MESSAGE_HANDLERS.computeIfAbsent(channel, k -> new java.util.concurrent.ConcurrentHashMap<>());
        }
        int slot = (dir != null && dir.isPresent())
            ? (dir.get() == net.minecraftforge.fml.network.NetworkDirection.PLAY_TO_CLIENT ? 0 : 1)
            : -1;
        final java.util.function.BiConsumer[] slots;
        synchronized (byClass) {
            java.util.function.BiConsumer[] existing = byClass.get(clazz);
            if (existing != null) {
                if (slot >= 0) {
                    existing[slot] = handler;
                } else {
                    existing[0] = handler;
                    existing[1] = handler;
                }
                return;
            }
            slots = new java.util.function.BiConsumer[2];
            if (slot >= 0) {
                slots[slot] = handler;
            } else {
                slots[0] = handler;
                slots[1] = handler;
            }
            byClass.put(clazz, slots);
        }
        channel.registerMessage(
            id,
            (Class<MSG>) clazz,
            encoder,
            decoder,
            (msg, ctxSup) -> {
                net.minecraftforge.fml.network.NetworkEvent.Context ctx = ctxSup != null ? ctxSup.get() : null;
                boolean clientSide = ctx != null && ctx.getDirection().getReceptionSide().isClient();
                java.util.function.BiConsumer target = clientSide
                    ? (slots[0] != null ? slots[0] : slots[1])
                    : (slots[1] != null ? slots[1] : slots[0]);
                if (target != null) {
                    target.accept(msg, ctxSup);
                }
            },
            java.util.Optional.empty()
        );
    }

    public static <MSG, S extends MSG> void registerLegacyMessage(
        net.minecraftforge.fml.network.simple.SimpleChannel channel,
        int id,
        Class<S> clazz,
        java.util.function.BiConsumer<MSG, PacketBuffer> encoder,
        java.util.function.Function<PacketBuffer, MSG> decoder,
        java.util.function.BiConsumer<MSG, java.util.function.Supplier<net.minecraftforge.fml.network.NetworkEvent.Context>> handler
    ) {
        registerLegacyMessage(channel, id, clazz, encoder, decoder, handler, java.util.Optional.empty());
    }
}
"""
}
