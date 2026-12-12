package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver

/**
 * `HolderGetter.Provider#get(ResourceKey<? extends Registry<? extends T>> registry, ResourceKey<T> key)` is the 1.21.1
 * default method `lookup(registry).flatMap(l -> l.get(key))` (1.21.1 `core/HolderGetter.java:27-28`; no 1.21.1 type
 * overrides it). 26.1.2 removed that overload: its one-argument `get(ResourceKey<T>)` looks the key up in the key's own
 * registry (26.1.2 `core/HolderGetter.java:32-33`), which differs whenever the key belongs to another registry than the
 * argument. 26.1.2 keeps `Provider#lookup` and `HolderGetter#get(ResourceKey)` (`core/HolderGetter.java:9,26`), so the
 * call becomes the 1.21.1 body. The receiver and the registry are evaluated first as before; the key moves into the
 * lambda, so it must be a read without evaluation effects that Java can capture (a field read through `this` or a type,
 * an effectively final local or parameter). Any other key fails closed.
 */
internal object Neo2612HolderLookups {
    private const val PROVIDER = "net.minecraft.core.HolderGetter.Provider"
    private const val LOOKUP_PROVIDER = "net.minecraft.core.HolderLookup.Provider"
    val names = listOf("net.minecraft.core.HolderGetter", "net.minecraft.core.HolderLookup")

    private val STEPS = setOf(UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT,
        UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT)

    /** A chain of names only: reading it evaluates nothing but those names. */
    private fun names(expression: Expression): Boolean = expression is NameExpr ||
        expression is FieldAccessExpr && names(expression.scope)

    private fun capturable(key: Expression): Boolean = when (key) {
        is FieldAccessExpr -> {
            val field = runCatching { key.resolve() }.getOrNull()
            field != null && field.isField && (key.scope is ThisExpr || field.asField().isStatic && names(key.scope))
        }
        is NameExpr -> {
            val resolved = runCatching { key.resolve() }.getOrNull()
            when {
                resolved == null -> false
                resolved.isField -> true
                resolved.isParameter || resolved.isVariable -> {
                    // Effectively final: its enclosing callable never assigns, increments or decrements the name.
                    val callable = key.findAncestor(CallableDeclaration::class.java).orElse(null)
                    callable != null && callable.findAll(AssignExpr::class.java).none { (it.target as? NameExpr)?.nameAsString == key.nameAsString } &&
                        callable.findAll(UnaryExpr::class.java).none { it.operator in STEPS && (it.expression as? NameExpr)?.nameAsString == key.nameAsString }
                }
                else -> false
            }
        }
        else -> false
    }

    fun plan(unit: CompilationUnit, types: TypeSolver): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "get" || call.arguments.size != 2 || !call.scope.isPresent) continue
            val resolved = try { Neo2612Resolution.method(call, types) } catch (failure: RuntimeException) {
                if (call.arguments.any { Neo2612Resolution.incompatibleRegistryKey(it, types) }) continue
                if (Neo2612Resolution.cannotBeOwnedBy(call, setOf(PROVIDER, LOOKUP_PROVIDER), types)) continue
                throw IllegalArgumentException("Cannot bind $call, a possible registry lookup whose 26.1.2 overload is gone: ${failure.message}")
            }
            if (resolved.declaringType().qualifiedName != PROVIDER || resolved.getParam(0).type.describe().substringBefore('<') !=
                "net.minecraft.resources.ResourceKey") continue
            val key = call.getArgument(1)
            require(capturable(key)) { "Registry lookup key must be a capturable read without evaluation effects: $call" }
            actions += call to {
                val registry = call.getArgument(0)
                registry.replace(NullLiteralExpr())
                key.replace(NullLiteralExpr())
                call.setName("lookup")
                call.setArguments(NodeList(registry))
                val lambda = StaticJavaParser.parseExpression<LambdaExpr>("modporterRegistry -> modporterRegistry.get(modporterKey)")
                lambda.findFirst(NameExpr::class.java) { it.nameAsString == "modporterKey" }.orElseThrow().replace(key)
                val replacement = MethodCallExpr(null, "flatMap", NodeList<Expression>(lambda))
                call.replace(replacement)
                replacement.setScope(call)
            }
        }
        return actions
    }
}
