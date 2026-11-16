package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr

/** Preserve the source window object when the native key API stops accepting its handle. */
internal object Neo2612InputContracts {
    fun plan(unit: CompilationUnit): List<() -> Unit> = unit.findAll(MethodCallExpr::class.java)
        .filter { it.nameAsString == "isKeyDown" && it.arguments.size == 2 }
        .mapNotNull { call ->
            if (call.resolve().declaringType().qualifiedName != "com.mojang.blaze3d.platform.InputConstants") return@mapNotNull null
            val handle = call.getArgument(0) as? MethodCallExpr
                ?: throw IllegalArgumentException("Key query needs a source-bound window object: $call")
            require(handle.nameAsString == "getWindow" && handle.arguments.isEmpty() &&
                handle.resolve().declaringType().qualifiedName == "com.mojang.blaze3d.platform.Window") {
                "Key query uses a computed native handle without its window contract: $call"
            }
            val window = handle.scope.orElseThrow()
            val action: () -> Unit = { call.setArgument(0, window.clone()); Unit }
            action
        }
}
