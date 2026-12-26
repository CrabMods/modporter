package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver

internal object Neo2612PlayerContracts {
    /**
     * 1.21.1 declarations of displayClientMessage(Component, boolean) split into 26.1.2 sendOverlayMessage /
     * sendSystemMessage here: Player's, and LocalPlayer's override (1.21.1 LocalPlayer.java:413
     * handleSystemMessage(m, overlay); 26.1.2 LocalPlayer.java:445/450 handleSystemMessage(m, true) / handleOverlay(m),
     * the ChatListener routes vanilla 26.1.2 uses for its own client messages). ServerPlayer receivers stay with
     * Neo2612ServerApis (sendSystemMessage(m, overlay)).
     */
    fun generated(project: java.nio.file.Path, dynamicMessageUsed: Boolean): Map<java.nio.file.Path, String> {
        if (!dynamicMessageUsed) return emptyMap()
        val pkg = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.player"
        val source = requireNotNull(
            javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyPlayerMessages.java.template")
        ) { "Missing LegacyPlayerMessages template" }.bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
        return mapOf(project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyPlayerMessages.java") to source)
    }

    private val DECLARING = setOf("net.minecraft.world.entity.player.Player", "net.minecraft.client.player.LocalPlayer")
    private const val PLAYER = "net.minecraft.world.entity.player.Player"
    private const val ENTITY = "net.minecraft.world.entity.Entity"
    private const val HAND = "net.minecraft.world.InteractionHand"
    private const val VEC3 = "net.minecraft.world.phys.Vec3"

    fun plan(
        project: java.nio.file.Path,
        unit: CompilationUnit,
        types: TypeSolver,
        onDynamicMessage: () -> Unit = {}
    ): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "displayClientMessage" || call.arguments.size != 2) continue
            val method = try {
                Neo2612Resolution.method(call, types)
            } catch (failure: RuntimeException) {
                if (Neo2612Resolution.cannotBeOwnedBy(call, DECLARING, types)) continue
                throw failure
            }
            if (method.declaringType().qualifiedName !in DECLARING) continue
            val overlay = call.getArgument(1)
            if (overlay.isBooleanLiteralExpr) {
                val target = if (overlay.asBooleanLiteralExpr().value) "sendOverlayMessage" else "sendSystemMessage"
                actions += { call.setName(target); call.arguments.removeAt(1) }
            } else {
                require(call.scope.orElse(null) !is SuperExpr) {
                    "Player message mode needs single-evaluation transport: $call"
                }
                val helperPkg = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.player"
                onDynamicMessage()
                actions += {
                    val receiver = call.scope.map { it.clone() }.orElseGet { ThisExpr() }
                    val message = call.getArgument(0).clone()
                    val flag = call.getArgument(1).clone()
                    val replacement = MethodCallExpr(
                        StaticJavaParser.parseExpression("$helperPkg.LegacyPlayerMessages"),
                        "displayClientMessage",
                        com.github.javaparser.ast.NodeList(receiver, message, flag)
                    )
                    check(call.replace(replacement))
                }
            }
        }
        // Anonymous Player(Level, BlockPos, float, GameProfile) -> (Level, GameProfile) + gameMode().
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            val members = creation.anonymousClassBody.orElse(null) ?: continue
            if (creation.arguments.size != 4) continue
            val typeFqn = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (typeFqn != PLAYER) continue
            val methods = members.filterIsInstance<MethodDeclaration>()
            if (methods.any { it.nameAsString == "gameMode" && it.parameters.isEmpty() }) continue
            val spec = methods.singleOrNull { it.nameAsString == "isSpectator" && it.parameters.isEmpty() } ?: continue
            val cre = methods.singleOrNull { it.nameAsString == "isCreative" && it.parameters.isEmpty() } ?: continue
            if (spec.findAll(MethodCallExpr::class.java).any { it.scope.orElse(null) is SuperExpr && it.nameAsString == "isSpectator" } ||
                cre.findAll(MethodCallExpr::class.java).any { it.scope.orElse(null) is SuperExpr && it.nameAsString == "isCreative" }
            ) continue
            actions += {
                val posArg = creation.getArgument(1)
                val yRotArg = creation.getArgument(2)
                creation.arguments.removeAt(2)
                creation.arguments.removeAt(1)
                if (posArg.toString() != "BlockPos.ZERO" || yRotArg.toString() !in setOf("0", "0.0", "0.0F", "0F")) {
                    members.addFirst(StaticJavaParser.parseBodyDeclaration(
                        "{ this.setPos(net.minecraft.world.phys.Vec3.atBottomCenterOf($posArg)); this.setYRot($yRotArg); }"))
                }
                members.add(StaticJavaParser.parseBodyDeclaration(
                    "@Override public net.minecraft.world.level.GameType gameMode() { " +
                        "return this.isSpectator() ? net.minecraft.world.level.GameType.SPECTATOR : " +
                        "(this.isCreative() ? net.minecraft.world.level.GameType.CREATIVE : net.minecraft.world.level.GameType.SURVIVAL); }"))
            }
        }
        // Project Entity#interact(Player, InteractionHand) / Entity#interactAt(Player, Vec3, InteractionHand) -> interact(Player, InteractionHand, Vec3).
        if (!Neo2612EntityRendering.isMixinUnit(unit)) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.scope.orElse(null) is SuperExpr) continue
                when {
                    call.nameAsString == "interact" && call.arguments.size == 2 -> {
                        if (Neo2612Resolution.cannotBeOwnedBy(call, setOf(ENTITY), types)) continue
                        val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                        val decl = resolved.declaringType()
                        if (decl.qualifiedName != ENTITY && decl.allAncestors.none { it.qualifiedName == ENTITY }) continue
                        val params = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.erasure().describe() }
                        if (params == listOf(PLAYER, HAND)) {
                            actions += { call.addArgument(StaticJavaParser.parseExpression("net.minecraft.world.phys.Vec3.ZERO")) }
                        }
                    }
                    call.nameAsString == "interactAt" && call.arguments.size == 3 -> {
                        if (Neo2612Resolution.cannotBeOwnedBy(call, setOf(ENTITY), types)) continue
                        val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                        val decl = resolved.declaringType()
                        if (decl.qualifiedName != ENTITY && decl.allAncestors.none { it.qualifiedName == ENTITY }) continue
                        val params = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.erasure().describe() }
                        if (params == listOf(PLAYER, VEC3, HAND)) {
                            actions += {
                                val vecArg = call.getArgument(1).clone()
                                val handArg = call.getArgument(2).clone()
                                call.setName("interact")
                                call.setArgument(1, handArg)
                                call.setArgument(2, vecArg)
                            }
                        }
                    }
                }
            }
            for (owner in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (owner.isInterface) continue
                val resolvedOwner = runCatching { owner.resolve() }.getOrNull() ?: continue
                if (resolvedOwner.qualifiedName != ENTITY && resolvedOwner.allAncestors.none { it.qualifiedName == ENTITY }) continue
                val interact = owner.methods.singleOrNull { m ->
                    !m.isStatic && m.nameAsString == "interact" && m.parameters.size == 2 &&
                        runCatching { listOf(m.getParameter(0).type.resolve().describe(), m.getParameter(1).type.resolve().describe()) }.getOrNull() ==
                        listOf(PLAYER, HAND)
                }
                val interactAt = owner.methods.singleOrNull { m ->
                    !m.isStatic && m.nameAsString == "interactAt" && m.parameters.size == 3 &&
                        runCatching {
                            listOf(
                                m.getParameter(0).type.resolve().describe(),
                                m.getParameter(1).type.resolve().describe(),
                                m.getParameter(2).type.resolve().describe()
                            )
                        }.getOrNull() == listOf(PLAYER, VEC3, HAND)
                }
                if (interact == null && interactAt == null) continue
                if (interact != null && interactAt != null) {
                    val superInteract = interact.findAll(MethodCallExpr::class.java).filter {
                        it.scope.orElse(null) is SuperExpr && it.nameAsString == "interact" && it.arguments.size == 2
                    }
                    val superAt = interactAt.findAll(MethodCallExpr::class.java).filter {
                        it.scope.orElse(null) is SuperExpr && it.nameAsString == "interactAt" && it.arguments.size == 3
                    }
                    actions += {
                        interactAt.annotations.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") }
                        interactAt.setPrivate(true).setPublic(false).setProtected(false)
                        interactAt.setName("modporter\$interactAt")
                        superAt.forEach { call ->
                            val handArg = call.getArgument(2).clone()
                            val vecArg = call.getArgument(1).clone()
                            call.setName("interact")
                            call.setArgument(1, handArg)
                            call.setArgument(2, vecArg)
                        }
                        interact.annotations.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") }
                        interact.setPrivate(true).setPublic(false).setProtected(false)
                        interact.setName("modporter\$interact")
                        interact.addParameter(VEC3, "modporterLocation")
                        superInteract.forEach { it.addArgument(NameExpr("modporterLocation")) }
                        owner.addMember(StaticJavaParser.parseBodyDeclaration(
                            "@Override public net.minecraft.world.InteractionResult interact(" +
                                "$PLAYER modporterPlayer, $HAND modporterHand, $VEC3 modporterLocation) { " +
                                "net.minecraft.world.InteractionResult modporterRes = this.modporter\$interactAt(modporterPlayer, modporterLocation, modporterHand); " +
                                "return modporterRes != net.minecraft.world.InteractionResult.PASS ? modporterRes : this.modporter\$interact(modporterPlayer, modporterHand, modporterLocation); }"))
                    }
                } else if (interact != null) {
                    val superCalls = interact.findAll(MethodCallExpr::class.java).filter {
                        it.scope.orElse(null) is SuperExpr && it.nameAsString == "interact" && it.arguments.size == 2
                    }
                    actions += {
                        interact.addParameter(VEC3, "modporterLocation")
                        superCalls.forEach { it.addArgument(NameExpr("modporterLocation")) }
                    }
                } else if (interactAt != null) {
                    val superAt = interactAt.findAll(MethodCallExpr::class.java).filter {
                        it.scope.orElse(null) is SuperExpr && it.nameAsString == "interactAt" && it.arguments.size == 3
                    }
                    actions += {
                        interactAt.setName("interact")
                        val vecParam = interactAt.getParameter(1).clone()
                        val handParam = interactAt.getParameter(2).clone()
                        interactAt.setParameter(1, handParam)
                        interactAt.setParameter(2, vecParam)
                        superAt.forEach { call ->
                            val handArg = call.getArgument(2).clone()
                            val vecArg = call.getArgument(1).clone()
                            call.setName("interact")
                            call.setArgument(1, handArg)
                            call.setArgument(2, vecArg)
                        }
                    }
                }
            }
        }
        // Inventory.offhand/armor list fields are migrated by Neo2612InventoryLists (live slot-backed views).
        return actions
    }
}
