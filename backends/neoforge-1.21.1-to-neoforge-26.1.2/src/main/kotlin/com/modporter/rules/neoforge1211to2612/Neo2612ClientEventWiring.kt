package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import java.nio.file.Path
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
internal class Neo2612ClientEventWiring(project: Path, units: List<CompilationUnit>) {
    private val plans = java.util.IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()

    fun plan(unit: CompilationUnit): List<() -> Unit> = plans[unit].orEmpty()

    init {
        val classes = units.flatMap { it.types.filterIsInstance<ClassOrInterfaceDeclaration>() }
        val hooks = classes.filter { owner ->
            owner.isPublic && owner.annotations.none { it.name.identifier == "EventBusSubscriber" } &&
                owner.methods.any { it.parameters.size == 1 && it.getParameter(0).type.asString().substringAfterLast('.') in EVENTS }
        }
        if (hooks.isNotEmpty()) bind(units, hooks)
        for (unit in units) {
            if (unit.imports.none { it.nameAsString == RELOADABLE }) continue
            bindClientResourceBootstrap(project, unit)
        }
    }

    /** A client-dist constructor also runs under data generation, where
     * Minecraft.getInstance() is absent. Bind the listener to the same mod bus
     * that registers its enclosing client hooks. Leave explicit manual calls
     * available and share a single factory for the original callback body. */
    private fun bindClientResourceBootstrap(project: Path, unit: CompilationUnit) {
        for (hook in unit.findAll(MethodDeclaration::class.java)) {
            if (!hook.isStatic || !hook.type.isVoidType || hook.parameters.isNotEmpty()) continue
            val handler = hook.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: continue
            val body = hook.body.orElse(null)?.statements ?: continue
            if (body.size != 2) continue
            val variable = ((body[0] as? ExpressionStmt)?.expression as? VariableDeclarationExpr)?.variables?.singleOrNull() ?: continue
            val lookup = variable.initializer.orElse(null) as? MethodCallExpr ?: continue
            if (lookup.nameAsString != "getResourceManager" || lookup.arguments.isNotEmpty()) continue
            val client = lookup.scope.orElse(null) as? MethodCallExpr ?: continue
            if (client.nameAsString != "getInstance" || client.arguments.isNotEmpty() ||
                runCatching { client.resolve().declaringType().qualifiedName }.getOrNull() != "net.minecraft.client.Minecraft") continue
            val branch = body[1] as? IfStmt ?: continue
            val test = branch.condition as? InstanceOfExpr ?: continue
            if (branch.elseStmt.isPresent || test.pattern.isPresent || test.expression.toString() != variable.nameAsString ||
                runCatching { test.type.resolve().describe() }.getOrNull() != RELOADABLE) continue
            val statement = (branch.thenStmt as? BlockStmt)?.statements?.singleOrNull() as? ExpressionStmt ?: continue
            val register = statement.expression as? MethodCallExpr ?: continue
            val cast = (register.scope.orElse(null) as? EnclosedExpr)?.inner as? CastExpr ?: continue
            if (cast.expression.toString() != variable.nameAsString || cast.type != test.type ||
                register.nameAsString != "registerReloadListener" ||
                runCatching { register.resolve().declaringType().qualifiedName }.getOrNull() != RELOADABLE) continue
            val listener = register.arguments.singleOrNull() as? ObjectCreationExpr ?: continue
            if (listener.scope.isPresent || listener.arguments.isNotEmpty() ||
                listener.anonymousClassBody.orElse(null)?.all { it is MethodDeclaration } != true ||
                listener.findAll(NameExpr::class.java).any { it.nameAsString == variable.nameAsString } ||
                runCatching { listener.type.resolve().asReferenceType().qualifiedName }.getOrNull() !=
                    "net.minecraft.server.packs.resources.SimplePreparableReloadListener") continue
            val call = unit.findAll(MethodCallExpr::class.java).singleOrNull {
                it.nameAsString == hook.nameAsString && it.arguments.isEmpty() &&
                    (it.scope.orElse(null) as? NameExpr)?.nameAsString == handler.nameAsString &&
                    runCatching { it.resolve().declaringType().qualifiedName }.getOrNull() == handler.fullyQualifiedName.orElse(null)
            } ?: continue
            val bootstrap = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
            val bus = bootstrap.parameters.singleOrNull() ?: continue
            if (!bootstrap.isStatic || runCatching { bus.type.resolve().describe() }.getOrNull() != "net.neoforged.bus.api.IEventBus") continue
            val statements = bootstrap.body.orElse(null)?.statements ?: continue
            val pos = statements.indexOfFirst { (it as? ExpressionStmt)?.expression === call }
            if (pos < 1) continue
            val anchor = (statements[pos - 1] as? ExpressionStmt)?.expression as? MethodCallExpr ?: continue
            val registered = anchor.arguments.singleOrNull() as? ClassExpr ?: continue
            if (anchor.nameAsString != "register" || (anchor.scope.orElse(null) as? NameExpr)?.nameAsString != bus.nameAsString ||
                runCatching { registered.type.resolve().describe() }.getOrNull() != handler.fullyQualifiedName.orElse(null)) continue
            val owner = handler.fullyQualifiedName.orElseThrow()
            val factory = "modporterCreate" + hook.nameAsString.replaceFirstChar { it.uppercase() }
            if (handler.getMethodsByName(factory).isNotEmpty()) continue
            val modId = Neo2612ModMetadata.modIdOrNull(project) ?: continue
            val slug = (owner + "." + hook.nameAsString).lowercase().replace(Regex("[^a-z0-9_.-]"), "_")
            val eventName = generateSequence(0) { it + 1 }.map { "modporterReload$it" }
                .first { name -> bootstrap.findAll(com.github.javaparser.ast.expr.SimpleName::class.java).none { it.identifier == name } }
            plans.getOrPut(unit) { mutableListOf() } += {
                val method = StaticJavaParser.parseMethodDeclaration(
                    "private static net.minecraft.server.packs.resources.PreparableReloadListener $factory() { return $listener; }")
                check(listener.replace(StaticJavaParser.parseExpression<MethodCallExpr>("$factory()")))
                handler.addMember(method)
                check(call.replace(StaticJavaParser.parseExpression<MethodCallExpr>(
                    "${bus.nameAsString}.addListener((net.neoforged.neoforge.client.event.AddClientReloadListenersEvent $eventName) -> " +
                    "$eventName.addListener(net.minecraft.resources.Identifier.fromNamespaceAndPath(\"$modId\", \"$slug\"), " +
                    "${handler.nameAsString}.$factory()))")))
            }
        }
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
        const val RELOADABLE = "net.minecraft.server.packs.resources.ReloadableResourceManager"
        val EVENTS = setOf("RegisterMenuScreensEvent", "RegisterEntitySpectatorShadersEvent")
    }
}
