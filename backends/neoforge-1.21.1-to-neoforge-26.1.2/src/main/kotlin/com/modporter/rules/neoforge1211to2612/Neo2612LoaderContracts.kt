package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory

/**
 * FML and NeoForge loader utilities that 26.1.2 removed.
 *
 * - `@EventBusSubscriber(bus = ...)`: FML 4.0.42 (NeoForge 21.1.228+) ignores the deprecated `bus` and subscribes
 *   each listener to the mod bus exactly when its event type is an `IModBusEvent`; FML 4.0.24 honoured `bus`, but a
 *   listener on the wrong bus failed registration (the mod bus is marker-typed to `IModBusEvent`, the game bus
 *   rejects it). FML 11.0.15 (26.1.2) has no `bus` and routes every listener by the same `IModBusEvent` test
 *   (`AutomaticEventSubscriber`), so dropping the attribute keeps every listener on its bus.
 * - `LogicalSidedProvider.WORKQUEUE.get(LogicalSide.SERVER)` returned the server that
 *   `ServerLifecycleHooks.handleServerAboutToStart` published until `handleServerStopped` cleared it; 26.1.2
 *   `ServerLifecycleHooks.getCurrentServer()` is set and cleared at the same two points. Outside that window the
 *   1.21.1 supplier threw; the adaptation throws `NullPointerException` there too.
 * - NeoForge `TriState` became vanilla `net.minecraft.util.TriState` (api-types type delta) with the same constants
 *   and `isTrue`/`isDefault`/`isFalse`, but declared in a different order (TRUE, FALSE, DEFAULT instead of TRUE,
 *   DEFAULT, FALSE): `ordinal()`, `compareTo`, `values()` and the enum class itself (EnumSet/EnumMap order) fail closed.
 */
internal object Neo2612LoaderContracts {
    private const val SUBSCRIBER = "net.neoforged.fml.common.EventBusSubscriber"
    private const val SIDED = "net.neoforged.neoforge.common.util.LogicalSidedProvider"
    private const val TRI_STATE = "net.neoforged.neoforge.common.util.TriState"
    private const val FML_LOADER = "net.neoforged.fml.loading.FMLLoader"
    val names = listOf(SUBSCRIBER, SIDED, TRI_STATE, FML_LOADER)

    fun plan(unit: CompilationUnit, types: TypeSolver): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        subscriberBuses(unit, actions)
        serverWorkQueues(unit, actions)
        loaderGetters(unit, types, actions)
        triStateOrder(unit, types)
        return actions
    }

    private fun subscriberBuses(unit: CompilationUnit, actions: MutableList<Pair<Node, () -> Unit>>) {
        var removed = false
        for (annotation in unit.findAll(NormalAnnotationExpr::class.java)) {
            if (annotation.name.identifier != "EventBusSubscriber") continue
            val declaration = runCatching { annotation.resolve() }.getOrNull() ?: continue
            if (declaration.qualifiedName != SUBSCRIBER) continue
            val bus = annotation.pairs.firstOrNull { it.nameAsString == "bus" } ?: continue
            require(bus.value.toString().substringAfterLast('.') in setOf("MOD", "GAME")) {
                "EventBusSubscriber bus is not a Bus constant: ${bus.value}"
            }
            removed = true
            actions += annotation to {
                bus.remove()
                when {
                    annotation.pairs.isEmpty() -> annotation.replace(MarkerAnnotationExpr(annotation.name.clone()))
                    annotation.pairs.size == 1 && annotation.pairs[0].nameAsString == "value" ->
                        annotation.replace(SingleMemberAnnotationExpr(annotation.name.clone(), annotation.pairs[0].value.clone()))
                }
            }
        }
        if (!removed) return
        // Bus imports used only by the removed attributes would name a type the target annotation no longer has.
        val busValues = unit.findAll(MemberValuePair::class.java).filter { it.nameAsString == "bus" }.map { it.value }
        for (import in unit.imports) {
            val name = import.nameAsString
            if (name != "$SUBSCRIBER.Bus" && !name.startsWith("$SUBSCRIBER.Bus.")) continue
            val simple = name.substringAfterLast('.')
            val outside = unit.findAll(NameExpr::class.java).any { use -> (import.isAsterisk || use.nameAsString == simple) &&
                busValues.none { value -> value === use || value.isAncestorOf(use) } }
            if (!outside) actions += import to { import.remove() }
        }
    }

    private fun serverWorkQueues(unit: CompilationUnit, actions: MutableList<Pair<Node, () -> Unit>>) {
        var migrated = 0
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "get" || call.arguments.size != 1) continue
            val scope = call.scope.orElse(null) as? FieldAccessExpr ?: continue
            if (scope.nameAsString != "WORKQUEUE") continue
            val field = runCatching { scope.resolve() }.getOrNull() ?: continue
            if (!field.isField || field.asField().declaringType().qualifiedName != SIDED) continue
            val side = call.getArgument(0)
            val constant = runCatching { (side as? FieldAccessExpr)?.resolve() ?: (side as? NameExpr)?.resolve() }.getOrNull()
            if (constant == null || !constant.isEnumConstant || constant.name != "SERVER" ||
                constant.type.describe() != "net.neoforged.fml.LogicalSide") continue
            if (scope.scope.toString() == "LogicalSidedProvider") migrated++
            actions += call to {
                call.replace(StaticJavaParser.parseExpression(
                    "java.util.Objects.requireNonNull(net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer(), \"Unable to access server\")"))
            }
        }
        if (migrated == 0) return
        val uses = unit.findAll(NameExpr::class.java).count { it.nameAsString == "LogicalSidedProvider" } +
            unit.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString == "LogicalSidedProvider" }
        if (uses == migrated) unit.imports.filter { !it.isStatic && it.nameAsString == SIDED }.forEach { import -> actions += import to { import.remove() } }
    }

    private fun loaderGetters(unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        val targets = mapOf(
            "getLoadingModList" to "getLoadingModList",
            "versionInfo" to "getVersionInfo",
            "getGamePath" to "getGameDir",
            "getGameDir" to "getGameDir",
            "getGameLayer" to "getGameLayer",
            "getBindings" to "getBindings"
        )
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val target = targets[call.nameAsString] ?: continue
            if (call.arguments.isNotEmpty()) continue
            val scope = call.scope.orElse(null) ?: continue
            if (typeName(scope, types) != FML_LOADER) continue
            actions += call to {
                call.setName(target)
                call.setScope(StaticJavaParser.parseExpression("$FML_LOADER.getCurrent()"))
            }
        }
    }

    private fun triStateOrder(unit: CompilationUnit, types: TypeSolver) {
        val mentions = unit.imports.any { it.nameAsString.startsWith(TRI_STATE) || it.nameAsString == "net.neoforged.neoforge.common.util" } ||
            unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "TriState" }
        if (!mentions) return
        for (literal in unit.findAll(ClassExpr::class.java)) {
            if (!literal.type.asString().endsWith("TriState")) continue
            val type = runCatching { literal.type.resolve() }.getOrNull() ?: continue
            if (!(type.isReferenceType && type.asReferenceType().qualifiedName == TRI_STATE)) continue
            val annotation = literal.findAncestor(com.github.javaparser.ast.expr.AnnotationExpr::class.java).orElse(null)
            val nonMixinAnnotation = annotation != null && runCatching { annotation.resolve().qualifiedName }.getOrNull()
                ?.let { !it.startsWith("org.spongepowered.asm.mixin.") && !it.startsWith("com.llamalad7.mixinextras.") } == true
            require(nonMixinAnnotation) {
                "TriState constant order differs in 26.1.2 (TRUE, FALSE, DEFAULT); its enum class has no order-preserving equivalent: $literal"
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in setOf("ordinal", "compareTo", "values")) continue
            val scope = call.scope.orElse(null) ?: continue
            val owner = typeName(scope, types) ?: runCatching { Neo2612Resolution.type(scope, types) }.getOrNull()
                ?.takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName
            require(owner != TRI_STATE) { "TriState constant order differs in 26.1.2 (TRUE, FALSE, DEFAULT): $call" }
        }
    }

    /** The type a static receiver names (`TriState.values()`), or null for a value receiver. */
    private fun typeName(scope: Expression, types: TypeSolver): String? = runCatching {
        if (scope !is NameExpr && scope !is FieldAccessExpr) return@runCatching null
        val context = JavaParserFactory.getContext(scope, types)
        if (scope is NameExpr && context.solveSymbol(scope.nameAsString).isSolved) return@runCatching null
        val solved = context.solveType(scope.toString())
        if (solved.isSolved) solved.correspondingDeclaration.qualifiedName else null
    }.getOrNull()
}
