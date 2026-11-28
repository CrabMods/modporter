package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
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
    private val DECLARING = setOf("net.minecraft.world.entity.player.Player", "net.minecraft.client.player.LocalPlayer")

    fun plan(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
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
            require(overlay.isBooleanLiteralExpr) { "Player message mode needs single-evaluation transport: $call" }
            val target = if (overlay.asBooleanLiteralExpr().value) "sendOverlayMessage" else "sendSystemMessage"
            actions += { call.setName(target); call.arguments.removeAt(1) }
        }
        // Inventory.offhand/armor list fields are migrated by Neo2612InventoryLists (live slot-backed views).
        return actions
    }
}
