package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.resolution.TypeSolver

/** Source-call reachability and constructor context for stacks allocated by a data run. */
internal class Neo2612DatagenStacks(private val units: List<CompilationUnit>, private val types: TypeSolver,
    private val root: (MethodDeclaration) -> Boolean, private val callback: (Expression) -> Boolean,
    private val exempt: (ObjectCreationExpr) -> Boolean = { false }, private val library: Boolean = false) {
    private val declarations = linkedMapOf<String, CallableDeclaration<*>>()
    private val reachable = mutableSetOf<String>()
    private val creations = units.flatMap { it.findAll(ObjectCreationExpr::class.java) }
    private val invocations = units.flatMap { it.findAll(ExplicitConstructorInvocationStmt::class.java) }
    private val contexts = linkedMapOf<String, String>()
    private val stacks = linkedMapOf<String, String>()
    private val targets = java.util.IdentityHashMap<Node, String?>()
    private val signatures = java.util.IdentityHashMap<CallableDeclaration<*>, String>()
    val methodSeeds = mutableListOf<Pair<Expression, MethodDeclaration>>()
    val used: Boolean get() = stacks.isNotEmpty()
    private fun removedItemValue(creation: ObjectCreationExpr): Boolean {
        val value = creation.parentNode.orElse(null) as? ObjectCreationExpr ?: return false
        if (value.arguments.singleOrNull() !== creation || value.type.nameAsString != "ItemValue") return false
        if (runCatching { value.type.resolve().asReferenceType().qualifiedName }.getOrNull() != "net.minecraft.world.item.crafting.Ingredient.ItemValue") return false
        return value.findAncestor(MethodCallExpr::class.java).orElse(null)?.let { stream ->
            stream.parentNode.orElse(null)?.let { it as? MethodCallExpr }?.let { call ->
                call.nameAsString == "fromValues" && runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() == "net.minecraft.world.item.crafting.Ingredient"
            }
        } == true
    }
    private fun signature(declaration: CallableDeclaration<*>): String = signatures.getOrPut(declaration) {
        when (declaration) {
            is MethodDeclaration -> declaration.resolve().qualifiedSignature
            is ConstructorDeclaration -> declaration.resolve().qualifiedSignature
            else -> error("Unknown callable $declaration")
        }
    }
    private fun owner(node: Node): CallableDeclaration<*>? = generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }
        .firstOrNull { it is CallableDeclaration<*> } as? CallableDeclaration<*>
    private fun target(node: Node): String? {
        if (targets.containsKey(node)) return targets[node]
        val resolved = runCatching { when (node) {
        is MethodCallExpr -> Neo2612Resolution.method(node, types).qualifiedSignature
        is ObjectCreationExpr -> node.resolve().qualifiedSignature
        is ExplicitConstructorInvocationStmt -> node.resolve().qualifiedSignature
        is MethodReferenceExpr -> node.resolve().qualifiedSignature
        else -> null
        } }.getOrNull()
        targets[node] = resolved
        return resolved
    }
    private fun key(node: Node): String = node.findCompilationUnit().get().let { unit ->
        unit.packageDeclaration.map { it.nameAsString }.orElse("") + ":" + unit.types.firstOrNull()?.nameAsString + "@" + node.range.get()
    }
    private fun request(constructor: ConstructorDeclaration): Boolean {
        val id = signature(constructor)
        if (id in contexts) return false
        require(!library || !(constructor.isPublic || constructor.isProtected)) {
            "Exported datagen constructor $id needs a full registry-context contract"
        }
        val names = constructor.findAll(com.github.javaparser.ast.expr.SimpleName::class.java).map { it.identifier }.toSet()
        var name = "modporterRegistries"; var suffix = 0
        while (name in names) name = "modporterRegistries${++suffix}"
        contexts[id] = name
        selectAllocations(id)
        return true
    }

    private fun selectAllocations(callable: String) {
        for (creation in creations) {
            if (exempt(creation) || removedItemValue(creation) || owner(creation)?.let { signature(it) } != callable) continue
            val kind = allocation(creation) ?: continue
            val constructor = creation.resolve()
            val first = if (kind == "stack") "net.minecraft.world.level.ItemLike" else "net.minecraft.world.level.material.Fluid"
            require(!creation.anonymousClassBody.isPresent && constructor.numberOfParams in (if (kind == "stack") 1..3 else 2..3) &&
                constructor.getParam(0).type.describe() == first &&
                (constructor.numberOfParams == 1 || constructor.getParam(1).type.describe() == "int") &&
                (constructor.numberOfParams < 3 || constructor.getParam(2).type.describe() == "net.minecraft.core.component.DataComponentPatch")) {
                "Datagen stack constructor has no prototype transport: $creation"
            }
            stacks[key(creation)] = kind
        }
    }

    fun requireMethod(method: MethodDeclaration) = selectAllocations(signature(method))
    private fun allocation(creation: ObjectCreationExpr): String? = when (runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull()) {
        "net.minecraft.world.item.ItemStack" -> "stack"
        "net.neoforged.neoforge.fluids.FluidStack" -> "fluid"
        else -> null
    }

    fun analyze() {
        for (unit in units) for (declaration in unit.findAll(CallableDeclaration::class.java)) {
            if (declaration !is MethodDeclaration && declaration !is ConstructorDeclaration) continue
            runCatching { signature(declaration) }.getOrNull()?.let { declarations[it] = declaration }
        }
        val calls = units.flatMap { it.findAll(Node::class.java).filter { node -> node is MethodCallExpr || node is ObjectCreationExpr || node is MethodReferenceExpr || node is ExplicitConstructorInvocationStmt } }
        val byCaller = calls.groupBy { node -> owner(node)?.let { runCatching { signature(it) }.getOrNull() } }
        for (node in calls.filterIsInstance<Expression>()) {
            if (node.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).isEmpty) continue
            if (runCatching { callback(node) }.getOrDefault(false)) target(node)?.takeIf { it in declarations }?.let { reachable += it }
        }
        declarations.filterValues { it is MethodDeclaration && runCatching { root(it) }.getOrDefault(false) }.keys.forEach { reachable += it }
        val pending = java.util.ArrayDeque(reachable)
        while (pending.isNotEmpty()) {
            for (node in byCaller[pending.removeFirst()].orEmpty()) {
                target(node)?.takeIf { it in declarations }?.let { if (reachable.add(it)) pending.addLast(it) }
            }
        }
        val owners = reachable.mapNotNull { declarations[it]?.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)?.orElse(null)?.fullyQualifiedName?.orElse(null) }.toSet()
        for (creation in creations) {
            if (exempt(creation) || removedItemValue(creation)) continue
            if (allocation(creation) == null) continue
            val enclosing = owner(creation)
            if (enclosing == null) {
                val type = creation.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)?.fullyQualifiedName?.orElse(null)
                require(type !in owners) { "Datagen ItemStack initializer needs deferred context transport: $creation" }
                continue
            }
            if (signature(enclosing) !in reachable) continue
            selectAllocations(signature(enclosing))
            when (enclosing) {
                is ConstructorDeclaration -> request(enclosing)
                is MethodDeclaration -> methodSeeds += creation to enclosing
            }
        }
    }

    /** A lookup-taking helper called inside a reachable constructor makes that constructor take the context too. */
    fun requireConstructor(node: Node): Boolean {
        val constructor = owner(node) as? ConstructorDeclaration ?: return false
        return signature(constructor) in reachable && request(constructor)
    }

    fun constructorContext(node: Node): String? = (owner(node) as? ConstructorDeclaration)?.let { contexts[signature(it)] }

    /** Every caller is source-owned and data-run reachable; constructors propagate to their callers just like methods. */
    fun propagate(mark: (Expression, MethodDeclaration) -> Boolean): Boolean {
        var changed = false
        var grown: Boolean
        do {
            grown = false
            for (node in creations + invocations) {
                if (target(node) !in contexts) continue
                val enclosing = owner(node)
                require(enclosing != null || node is Expression && runCatching { callback(node) }.getOrDefault(false)) {
                    "Datagen context constructor is called outside the data run: $node"
                }
                when (enclosing) {
                    is ConstructorDeclaration -> if (request(enclosing)) { grown = true;changed = true }
                    is MethodDeclaration -> if (node is Expression && mark(node, enclosing)) changed = true
                }
            }
        } while (grown)
        for (unit in units) for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == "new" }) {
            val type = (reference.scope as? TypeExpr)?.type?.let { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }
            val owners = contexts.keys.mapNotNull { declarations[it]?.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)?.orElse(null)?.fullyQualifiedName?.orElse(null) }.toSet()
            require(target(reference) !in contexts && type !in owners) { "Datagen constructor reference needs explicit registry-context capture: $reference" }
        }
        return changed
    }

    fun plan(unit: CompilationUnit, helper: String, context: (Expression) -> String?): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (constructor in unit.findAll(ConstructorDeclaration::class.java)) contexts[signature(constructor)]?.let { name ->
            actions += { constructor.parameters.addFirst(Parameter(StaticJavaParser.parseType("net.minecraft.core.HolderLookup.Provider"), name)) }
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            val kind = stacks[key(creation)]
            val stack = kind != null
            val called = if (stack) null else target(creation)?.takeIf { it in contexts }
            if (!stack && called == null) continue
            val registry = context(creation) ?: throw IllegalArgumentException("Datagen stack/constructor has no full registry context: $creation")
            actions += {
                if (stack) {
                    val args = creation.arguments.toList()
                    val replacement = MethodCallExpr(StaticJavaParser.parseExpression(helper), requireNotNull(kind)).addArgument(registry)
                    creation.replace(replacement)
                    args.forEach { replacement.addArgument(it) }
                    if (args.size == 1) replacement.addArgument("1")
                } else creation.arguments.addFirst(StaticJavaParser.parseExpression(registry))
            }
        }
        for (invoke in unit.findAll(ExplicitConstructorInvocationStmt::class.java)) if (target(invoke) in contexts) {
            val registry = constructorContext(invoke) ?: throw IllegalArgumentException("Datagen constructor delegation has no registry context: $invoke")
            actions += { invoke.arguments.addFirst(StaticJavaParser.parseExpression(registry)) }
        }
        return actions
    }
}
