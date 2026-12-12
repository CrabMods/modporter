package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt

/** Recover late client registration hooks in intermediate projects that moved setup
 * to explicit mod-bus listeners but left @SubscribeEvent on an unregistered class.
 * Require a unique, guarded client setup listener on the very same public owner. */
internal class Neo2612ClientEventWiring(units: List<CompilationUnit>) {
    private val plans = java.util.IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()

    fun plan(unit: CompilationUnit): List<() -> Unit> = plans[unit].orEmpty()

    init {
        val classes = units.flatMap { it.types.filterIsInstance<ClassOrInterfaceDeclaration>() }
        val hooks = classes.filter { owner ->
            owner.isPublic && owner.annotations.none { it.name.identifier == "EventBusSubscriber" } &&
                owner.methods.any { it.parameters.size == 1 && it.getParameter(0).type.asString().substringAfterLast('.') in EVENTS }
        }
        if (hooks.isNotEmpty()) bind(units, hooks)
    }

    private fun bind(units: List<CompilationUnit>, hooks: List<ClassOrInterfaceDeclaration>) {
        val methods = units.flatMap { it.findAll(MethodReferenceExpr::class.java) }.groupBy { it.identifier }
        val calls = units.flatMap { it.findAll(MethodCallExpr::class.java) }.groupBy { it.nameAsString }
        val registered = calls["register"].orEmpty().flatMap { call ->
            call.arguments.filterIsInstance<ClassExpr>().map { it.type.asString().substringAfterLast('.') }
        }.toSet()
        for (owner in hooks) {
            val name = owner.fullyQualifiedName.orElse(null) ?: continue
            if (owner.nameAsString in registered) continue
            val setup = owner.methods.singleOrNull { method ->
                method.isPublic && method.isStatic && method.parameters.size == 1 &&
                    runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull() ==
                    "net.neoforged.fml.event.lifecycle.FMLClientSetupEvent"
            } ?: continue
            // Only the fully qualified static reference produced by the explicit wiring rule.
            val anchor = methods[setup.nameAsString].orEmpty().singleOrNull { it.scope.toString() == name } ?: continue
            val add = anchor.parentNode.orElse(null) as? MethodCallExpr ?: continue
            if (add.nameAsString != "addListener" || add.arguments.size != 1) continue
            val bus = add.scope.orElse(null) as? NameExpr ?: continue
            if (runCatching { bus.calculateResolvedType().describe() }.getOrNull() != "net.neoforged.bus.api.IEventBus") continue
            val stmt = add.parentNode.orElse(null) as? ExpressionStmt ?: continue
            val block = stmt.parentNode.orElse(null) as? BlockStmt ?: continue
            val guard = block.parentNode.orElse(null) as? IfStmt ?: continue
            if (guard.thenStmt !== block || !guard.findAncestor(ConstructorDeclaration::class.java).isPresent) continue
            val test = guard.condition as? BinaryExpr ?: continue
            val dist = test.right as? FieldAccessExpr ?: continue
            if (test.operator != BinaryExpr.Operator.EQUALS ||
                test.left.toString() != "net.neoforged.fml.loading.FMLLoader.getDist()" ||
                dist.toString() != "net.neoforged.api.distmarker.Dist.CLIENT") continue
            val unit = guard.findCompilationUnit().orElseThrow()
            for (handler in owner.methods) {
                if (!handler.isPublic || !handler.isStatic || !handler.type.isVoidType || handler.parameters.size != 1 ||
                    owner.getMethodsByName(handler.nameAsString).size != 1) continue
                if (handler.annotations.none { it.isMarkerAnnotationExpr &&
                        runCatching { it.resolve().qualifiedName }.getOrNull() == "net.neoforged.bus.api.SubscribeEvent" }) continue
                val event = runCatching { handler.getParameter(0).type.resolve().describe() }.getOrNull() ?: continue
                if (event.substringBeforeLast('.') != "net.neoforged.neoforge.client.event" || event.substringAfterLast('.') !in EVENTS) continue
                if (methods[handler.nameAsString].orEmpty().any { it.scope.toString() in setOf(name, owner.nameAsString) } ||
                    !calls[handler.nameAsString].isNullOrEmpty()) continue
                plans.getOrPut(unit) { mutableListOf() } += {
                    val listener = stmt.clone()
                    listener.findFirst(MethodReferenceExpr::class.java).orElseThrow().setIdentifier(handler.nameAsString)
                    block.addStatement(listener)
                }
            }
        }
    }

    private companion object {
        val EVENTS = setOf("RegisterMenuScreensEvent", "RegisterEntitySpectatorShadersEvent")
    }
}
