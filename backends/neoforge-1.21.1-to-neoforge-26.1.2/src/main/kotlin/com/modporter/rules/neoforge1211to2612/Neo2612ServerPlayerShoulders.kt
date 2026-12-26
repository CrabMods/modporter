package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.resolution.TypeSolver

/** Only ServerPlayer retains full shoulder NBT. Client parrot variants cannot stand in for that data. */
internal object Neo2612ServerPlayerShoulders {
    const val PLAYER = "net.minecraft.world.entity.player.Player"
    const val SERVER = "net.minecraft.server.level.ServerPlayer"
    private const val LEVEL = "net.minecraft.world.level.Level"
    private const val TAG = "net.minecraft.nbt.CompoundTag"
    val descriptors = listOf("Left", "Right").flatMap { side ->
        listOf("getShoulderEntity$side()Lnet/minecraft/nbt/CompoundTag;", "setShoulderEntity$side(Lnet/minecraft/nbt/CompoundTag;)V")
    }.toSet()
    private val names = descriptors.map { it.substringBefore('(') }.toSet()

    fun ownsCall(call: MethodCallExpr, types: TypeSolver): Boolean {
        if (call.nameAsString !in names) return false
        val receiver = call.scope.orElse(null) as? NameExpr ?: return false
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        if (method.nameAsString !in setOf("useWithoutItem", "useItemOn") || !method.getAnnotationByName("Override").isPresent) return false
        val player = method.parameters.singleOrNull { it.nameAsString == receiver.nameAsString } ?: return false
        if (runCatching { player.type.resolve().describe() }.getOrNull() != PLAYER) return false
        method.parameters.singleOrNull { runCatching { it.type.resolve().describe() }.getOrNull() == LEVEL } ?: return false
        val bound = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: return false
        if (bound.declaringType().qualifiedName != PLAYER) return false
        val read = call.nameAsString.startsWith("get")
        if (read && (bound.numberOfParams != 0 || bound.returnType.describe() != TAG)) return false
        if (!read && (bound.numberOfParams != 1 || bound.getParam(0).type.describe() != TAG || !bound.returnType.isVoid)) return false
        return true
    }

    fun plan(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        val edits = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in names) continue
            val receiver = call.scope.orElse(null) as? NameExpr ?: continue
            val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
            if (method.nameAsString !in setOf("useWithoutItem", "useItemOn") || !method.getAnnotationByName("Override").isPresent) continue
            val player = method.parameters.singleOrNull { it.nameAsString == receiver.nameAsString } ?: continue
            if (runCatching { player.type.resolve().describe() }.getOrNull() != PLAYER) continue
            val level = method.parameters.singleOrNull { runCatching { it.type.resolve().describe() }.getOrNull() == LEVEL } ?: continue
            val bound = Neo2612Resolution.method(call, types)
            if (bound.declaringType().qualifiedName != PLAYER) continue
            val read = call.nameAsString.startsWith("get")
            if (read && (bound.numberOfParams != 0 || bound.returnType.describe() != TAG)) continue
            if (!read && (bound.numberOfParams != 1 || bound.getParam(0).type.describe() != TAG || !bound.returnType.isVoid)) continue
            val statements = method.body.orElseThrow().statements
            val index = statements.indexOfFirst { it.isAncestorOf(call) }
            val guarded = index > 0 && statements.take(index).filterIsInstance<IfStmt>().any { guard ->
                val condition = guard.condition as? MethodCallExpr
                val yes = guard.thenStmt
                condition?.nameAsString == "isClientSide" && condition.arguments.isEmpty() &&
                    condition.scope.orElse(null)?.toString() == level.nameAsString &&
                    (yes is ReturnStmt || yes.isBlockStmt && yes.asBlockStmt().statements.lastOrNull() is ReturnStmt)
            }
            require(guarded && method.findAll(AssignExpr::class.java).none {
                it.target.toString() in setOf(player.nameAsString, level.nameAsString)
            }) { "ServerPlayer shoulder access needs an unchanged player after a returning client-side guard: $call" }
            edits += { call.setScope(StaticJavaParser.parseExpression("(($SERVER) $receiver)")) }
        }
        return edits
    }
}
