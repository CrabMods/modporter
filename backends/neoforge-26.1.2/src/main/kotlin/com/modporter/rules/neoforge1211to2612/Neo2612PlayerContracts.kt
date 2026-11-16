package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.*

internal object Neo2612PlayerContracts {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "displayClientMessage" || call.arguments.size != 2) continue
            if (call.resolve().declaringType().qualifiedName != "net.minecraft.world.entity.player.Player") continue
            val overlay = call.getArgument(1)
            require(overlay.isBooleanLiteralExpr) { "Player message mode needs single-evaluation transport: $call" }
            val target = if (overlay.asBooleanLiteralExpr().value) "sendOverlayMessage" else "sendSystemMessage"
            actions += { call.setName(target); call.arguments.removeAt(1) }
        }
        for (field in unit.findAll(FieldAccessExpr::class.java)) {
            if (field.nameAsString != "offhand") continue
            val binding = field.resolve()
            if (!binding.isField || binding.asField().declaringType().qualifiedName != "net.minecraft.world.entity.player.Inventory") continue
            // Only eager collection copies are snapshots. Escaping or modifying the original list needs a backed view.
            val parent = field.parentNode.orElseThrow()
            val snapshot = when (parent) {
                is MethodCallExpr -> parent.arguments.size == 1 && parent.getArgument(0) === field &&
                    parent.nameAsString == "addAll" && parent.resolve().declaringType().qualifiedName in
                    setOf("java.util.Collection", "java.util.List", "java.util.AbstractCollection", "java.util.ArrayList")
                is ObjectCreationExpr -> parent.arguments.size == 1 && parent.getArgument(0) === field &&
                    parent.resolve().declaringType().qualifiedName in setOf("java.util.ArrayList", "java.util.LinkedList")
                else -> false
            }
            require(snapshot) { "Offhand list escapes its eager snapshot contract: $field" }
            actions += {
                val stack = MethodCallExpr(field.scope.clone(), "getItem")
                    .addArgument(StaticJavaParser.parseExpression("net.minecraft.world.entity.player.Inventory.SLOT_OFFHAND"))
                field.replace(MethodCallExpr(StaticJavaParser.parseExpression("java.util.Collections"), "singletonList").addArgument(stack))
            }
        }
        return actions
    }
}
