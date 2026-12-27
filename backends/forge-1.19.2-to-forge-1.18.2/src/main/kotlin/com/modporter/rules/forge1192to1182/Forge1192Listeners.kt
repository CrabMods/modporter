package com.modporter.rules.forge1192to1182

import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration

/** Registrations are evidence only when both the bus API and referenced overload resolve. */
internal object Forge1192Listeners {
    private fun key(method: ResolvedMethodDeclaration) = method.declaringType().qualifiedName to method.signature

    fun registration(call: MethodCallExpr): Pair<String, String>? {
        if (call.nameAsString != "addListener") return null
        val reference = call.arguments.singleOrNull() as? MethodReferenceExpr ?: return null
        return runCatching {
            val bus = call.resolve()
            if (bus.declaringType().qualifiedName != "net.minecraftforge.eventbus.api.IEventBus" ||
                bus.numberOfParams != 1 ||
                bus.getParam(0).type.asReferenceType().qualifiedName != "java.util.function.Consumer") return null
            val method = reference.resolve()
            if (method.numberOfParams != 1 || !method.returnType.isVoid) return null
            key(method)
        }.getOrNull()
    }

    fun matches(method: MethodDeclaration, registrations: Set<Pair<String, String>>): Boolean =
        registrations.isNotEmpty() && runCatching { key(method.resolve()) in registrations }.getOrDefault(false)
}
