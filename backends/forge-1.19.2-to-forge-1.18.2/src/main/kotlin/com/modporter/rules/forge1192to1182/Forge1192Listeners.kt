package com.modporter.rules.forge1192to1182

import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration

/** Registrations are evidence only when both the bus API and referenced overload resolve. */
internal object Forge1192Listeners {
    private const val EVENT_BUS = "net.minecraftforge.eventbus.api.IEventBus"
    private const val CONSUMER = "java.util.function.Consumer"

    private fun key(method: ResolvedMethodDeclaration) = method.declaringType().qualifiedName to method.signature

    private fun isConsumerAddListenerOnEventBus(call: MethodCallExpr): Boolean {
        val resolvedCall = runCatching { call.resolve() }.getOrNull()
        if (resolvedCall != null) {
            return resolvedCall.declaringType().qualifiedName == EVENT_BUS &&
                resolvedCall.numberOfParams == 1 &&
                runCatching { resolvedCall.getParam(0).type.asReferenceType().qualifiedName == CONSUMER }.getOrDefault(false)
        }
        val scopeExpr = call.scope.orElse(null) ?: return false
        val scopeType = runCatching { scopeExpr.calculateResolvedType() }.getOrNull() ?: return false
        if (!scopeType.isReferenceType) return false
        val busRef = scopeType.asReferenceType()
        val isEventBus = busRef.qualifiedName == EVENT_BUS ||
            runCatching { busRef.allAncestors.any { it.qualifiedName == EVENT_BUS } }.getOrDefault(false)
        if (!isEventBus) return false
        val decl = busRef.typeDeclaration.orElse(null) ?: return false
        return decl.allMethods.any { usage ->
            val m = usage.declaration
            m.name == "addListener" &&
                m.numberOfParams == 1 &&
                runCatching { m.getParam(0).type.asReferenceType().qualifiedName == CONSUMER }.getOrDefault(false)
        }
    }

    private fun resolveReferencedMethod(reference: MethodReferenceExpr): ResolvedMethodDeclaration? {
        runCatching { reference.resolve() }.getOrNull()?.let { method ->
            return method.takeIf { it.numberOfParams == 1 && it.returnType.isVoid }
        }
        val refScope = reference.scope
        val isStaticRef = refScope is TypeExpr
        val targetDecl = runCatching {
            val resolvedType = if (refScope is TypeExpr) refScope.type.resolve() else refScope.calculateResolvedType()
            resolvedType.asReferenceType().typeDeclaration.orElse(null)
        }.getOrNull() ?: return null
        fun matching(methods: Collection<ResolvedMethodDeclaration>) = methods.filter { m ->
            m.name == reference.identifier &&
                m.numberOfParams == 1 &&
                m.returnType.isVoid &&
                m.isStatic == isStaticRef
        }
        val direct = matching(targetDecl.declaredMethods)
        if (direct.isNotEmpty()) return direct.singleOrNull()
        val inherited = matching(targetDecl.allMethods.map { it.declaration }.distinctBy { it.signature })
        return inherited.singleOrNull()
    }

    fun registration(call: MethodCallExpr): Pair<String, String>? {
        if (call.nameAsString != "addListener") return null
        val reference = call.arguments.singleOrNull() as? MethodReferenceExpr ?: return null
        return runCatching {
            if (!isConsumerAddListenerOnEventBus(call)) return null
            val method = resolveReferencedMethod(reference) ?: return null
            key(method)
        }.getOrNull()
    }

    fun matches(method: MethodDeclaration, registrations: Set<Pair<String, String>>): Boolean =
        registrations.isNotEmpty() && runCatching { key(method.resolve()) in registrations }.getOrDefault(false)
}
