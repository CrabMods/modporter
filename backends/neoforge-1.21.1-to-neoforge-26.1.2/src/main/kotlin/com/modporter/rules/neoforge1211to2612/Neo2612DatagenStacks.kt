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
    private val defaultInstanceCalls = units.flatMap { it.findAll(MethodCallExpr::class.java) }
        .filter { it.nameAsString == "getDefaultInstance" && it.arguments.isEmpty() }
    private val craftingRemainderCalls = units.flatMap { it.findAll(MethodCallExpr::class.java) }
        .filter { it.nameAsString == "getCraftingRemainingItem" && it.arguments.size in 0..1 }
    private val invocations = units.flatMap { it.findAll(ExplicitConstructorInvocationStmt::class.java) }
    private val contexts = linkedMapOf<String, String>()
    private val classFields = linkedMapOf<String, String>()
    private val stacks = linkedMapOf<String, String>()
    private val defaultInstances = linkedSetOf<String>()
    private val datagenCraftingRemainders = linkedSetOf<String>()
    private val targets = java.util.IdentityHashMap<Node, String?>()
    private val signatures = java.util.IdentityHashMap<CallableDeclaration<*>, String>()
    private val projectTypes by lazy {
        units.flatMap { it.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java) }
            .mapNotNull { runCatching { it.resolve().qualifiedName }.getOrNull() }.toSet()
    }
    val methodSeeds = mutableListOf<Pair<Expression, MethodDeclaration>>()
    val used: Boolean get() = stacks.isNotEmpty() || defaultInstances.isNotEmpty() || datagenCraftingRemainders.isNotEmpty()
    val usesFallbackDefaults: Boolean get() = datagenCraftingRemainders.isNotEmpty()
    fun handles(creation: ObjectCreationExpr): Boolean = key(creation) in stacks
    fun handlesDefaultInstance(call: MethodCallExpr): Boolean = key(call) in defaultInstances
    fun handlesCraftingRemainder(call: MethodCallExpr): Boolean = key(call) in datagenCraftingRemainders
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
    private fun airItemStack(creation: ObjectCreationExpr): Boolean {
        if (allocation(creation) != "stack" || creation.arguments.isEmpty()) return false
        val first = creation.getArgument(0)
        val field = runCatching {
            when (first) {
                is com.github.javaparser.ast.expr.FieldAccessExpr -> Neo2612Resolution.field(first, types)
                is com.github.javaparser.ast.expr.NameExpr -> first.resolve()
                else -> null
            }
        }.getOrNull()?.takeIf { it.isField }?.asField() ?: return false
        return field.isStatic && field.name == "AIR" &&
            runCatching { field.declaringType().qualifiedName }.getOrNull() == "net.minecraft.world.item.Items"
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
            if (exempt(creation) || removedItemValue(creation) || airItemStack(creation) || owner(creation)?.let { signature(it) } != callable) continue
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
        for (call in defaultInstanceCalls) {
            if (!isDefaultInstanceCall(call)) continue
            if (owner(call)?.let { runCatching { signature(it) }.getOrNull() } != callable) continue
            defaultInstances += key(call)
        }
    }

    private fun isDefaultInstanceCall(call: MethodCallExpr): Boolean {
        if (call.nameAsString != "getDefaultInstance" || call.arguments.isNotEmpty() || call.scope.isEmpty) return false
        if (call.scope.get() is com.github.javaparser.ast.expr.SuperExpr) return false
        val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: return false
        if (method.isStatic || method.numberOfParams != 0) return false
        val owner = method.declaringType()
        return owner.qualifiedName == "net.minecraft.world.item.Item" ||
            runCatching { owner.allAncestors.any { it.qualifiedName == "net.minecraft.world.item.Item" } }.getOrDefault(false)
    }

    private fun isCraftingRemainingItemCall(call: MethodCallExpr): Boolean {
        val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: return false
        if (method.isStatic) return false
        val owner = runCatching { method.declaringType().qualifiedName }.getOrNull() ?: return false
        return (call.arguments.isEmpty() && call.scope.isPresent &&
            owner in setOf("net.minecraft.world.item.ItemStack", "net.neoforged.neoforge.common.extensions.IItemStackExtension")) ||
            (call.arguments.size == 1 && owner == "net.neoforged.neoforge.common.extensions.IItemExtension" &&
                runCatching { method.getParam(0).type.describe() }.getOrNull() == "net.minecraft.world.item.ItemStack")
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
        val declaredMethodNames = declarations.values.filterIsInstance<MethodDeclaration>().mapTo(mutableSetOf()) { it.nameAsString }
        val declaredCtorTypeNames = declarations.values.filterIsInstance<ConstructorDeclaration>().mapTo(mutableSetOf()) { it.nameAsString }
        for (node in calls.filterIsInstance<Expression>()) {
            when (node) {
                is MethodCallExpr -> if (node.nameAsString !in declaredMethodNames) continue
                is ObjectCreationExpr -> if (node.type.nameAsString !in declaredCtorTypeNames) continue
                is MethodReferenceExpr -> if (node.identifier != "new" && node.identifier !in declaredMethodNames) continue
                else -> continue
            }
            if (node.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).isEmpty) continue
            if (runCatching { callback(node) }.getOrDefault(false)) target(node)?.takeIf { it in declarations }?.let { reachable += it }
        }
        declarations.filterValues { it is MethodDeclaration && runCatching { root(it) }.getOrDefault(false) }.keys.forEach { reachable += it }
        val nonInterfaceClasses = units.flatMap { it.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java) }
            .filter { !it.isInterface }
            .mapNotNull { cls -> cls.fullyQualifiedName.orElse(null)?.let { it to cls } }
        val ancestorsByClass = nonInterfaceClasses.associate { (fqn, cls) ->
            val ancestors = runCatching {
                cls.resolve().allAncestors.mapNotNull { runCatching { it.qualifiedName }.getOrNull() }.toSet()
            }.getOrDefault(emptySet()) + fqn
            fqn to ancestors
        }
        val externalOverridesByClass = nonInterfaceClasses.associate { (fqn, cls) ->
            val sigs = cls.methods.filter { overridesExternalMethod(it) }
                .mapNotNull { runCatching { signature(it) }.getOrNull() }
                .filter { it in declarations }
            fqn to sigs
        }
        val constructorSigsByClass = nonInterfaceClasses.associate { (fqn, cls) ->
            fqn to cls.constructors.mapNotNull { runCatching { signature(it) }.getOrNull() }.toSet()
        }
        fun classInstantiatedInReachable(fqn: String): Boolean {
            val ctors = constructorSigsByClass[fqn].orEmpty()
            if (ctors.isNotEmpty()) return ctors.any { it in reachable }
            return reachable.any { callerSig ->
                byCaller[callerSig].orEmpty().any { node ->
                    node is ObjectCreationExpr &&
                        runCatching { node.type.resolve().asReferenceType().qualifiedName }.getOrNull() == fqn
                }
            }
        }
        val pending = java.util.ArrayDeque(reachable)
        val instantiatedClasses = mutableSetOf<String>()
        do {
            while (pending.isNotEmpty()) {
                for (node in byCaller[pending.removeFirst()].orEmpty()) {
                    target(node)?.takeIf { it in declarations }?.let { if (reachable.add(it)) pending.addLast(it) }
                }
            }
            var advanced = false
            val externalOwnersInvoked = reachable.asSequence()
                .flatMap { byCaller[it].orEmpty().asSequence() }
                .filterIsInstance<MethodCallExpr>()
                .mapNotNull { call -> runCatching { Neo2612Resolution.method(call, types) }.getOrNull() }
                .filter { !it.isStatic }
                .mapNotNull { runCatching { it.declaringType().qualifiedName }.getOrNull() }
                .filter { it !in projectTypes }
                .toSet()
            if (externalOwnersInvoked.isNotEmpty()) {
                for ((fqn, _) in nonInterfaceClasses) {
                    val overrides = externalOverridesByClass[fqn].orEmpty()
                    if (overrides.isEmpty()) continue
                    if (fqn !in instantiatedClasses && classInstantiatedInReachable(fqn)) {
                        instantiatedClasses += fqn
                    }
                    if (fqn !in instantiatedClasses) continue
                    val ancestors = ancestorsByClass[fqn].orEmpty()
                    if (ancestors.any { it in externalOwnersInvoked }) {
                        for (overrideSig in overrides) {
                            if (reachable.add(overrideSig)) {
                                pending.addLast(overrideSig)
                                advanced = true
                            }
                        }
                    }
                }
            }
        } while (advanced)
        val owners = reachable.mapNotNull { declarations[it]?.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)?.orElse(null)?.fullyQualifiedName?.orElse(null) }.toSet()
        fun recordEnclosingSite(site: Expression, enclosing: CallableDeclaration<*>, enclosingSig: String) {
            when (enclosing) {
                is ConstructorDeclaration -> {
                    selectAllocations(enclosingSig)
                    request(enclosing)
                }
                is MethodDeclaration -> {
                    val ownerClass = enclosing.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val ownerFqn = ownerClass?.fullyQualifiedName?.orElse(null)
                    if (!library && overridesExternalMethod(enclosing) && ownerClass != null && ownerFqn != null &&
                        !ownerClass.isInterface && ownerClass.constructors.isNotEmpty() &&
                        ownerClass.constructors.all { runCatching { signature(it) }.getOrNull() in reachable } &&
                        ownerClass.fields.none { f -> f.variables.any { it.nameAsString.startsWith("modporterRegistries") } }) {
                        selectAllocations(enclosingSig)
                        classFields.getOrPut(ownerFqn) {
                            val usedNames = ownerClass.findAll(com.github.javaparser.ast.expr.SimpleName::class.java).map { it.identifier }.toSet()
                            var name = "modporterRegistries"; var suffix = 0
                            while (name in usedNames) name = "modporterRegistries${++suffix}"
                            name
                        }
                        ownerClass.constructors.forEach { request(it) }
                    } else {
                        selectAllocations(enclosingSig)
                        methodSeeds += site to enclosing
                    }
                }
            }
        }
        for (creation in creations) {
            if (exempt(creation) || removedItemValue(creation) || airItemStack(creation)) continue
            if (allocation(creation) == null) continue
            val enclosing = owner(creation)
            if (enclosing == null) {
                val type = creation.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)?.fullyQualifiedName?.orElse(null)
                require(type !in owners) { "Datagen ItemStack initializer needs deferred context transport: $creation" }
                continue
            }
            val enclosingSig = signature(enclosing)
            if (enclosingSig !in reachable) continue
            recordEnclosingSite(creation, enclosing, enclosingSig)
        }
        for (call in defaultInstanceCalls) {
            if (!isDefaultInstanceCall(call)) continue
            val enclosing = owner(call) ?: continue
            val enclosingSig = runCatching { signature(enclosing) }.getOrNull() ?: continue
            if (enclosingSig !in reachable) continue
            recordEnclosingSite(call, enclosing, enclosingSig)
        }
        for (call in craftingRemainderCalls) {
            if (!isCraftingRemainingItemCall(call)) continue
            val enclosing = owner(call) ?: continue
            val enclosingSig = runCatching { signature(enclosing) }.getOrNull() ?: continue
            if (enclosingSig !in reachable) continue
            datagenCraftingRemainders += key(call)
        }
    }

    private fun overridesExternalMethod(method: MethodDeclaration): Boolean {
        if (method.isStatic) return false
        return runCatching {
            val resolved = method.resolve()
            val paramErasures = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.erasure().describe() }
            resolved.declaringType().allAncestors.any { ancestor ->
                val decl = ancestor.typeDeclaration.orElse(null) ?: return@any false
                decl.qualifiedName !in projectTypes && decl.declaredMethods.any { m ->
                    !m.isStatic && m.name == method.nameAsString && m.numberOfParams == resolved.numberOfParams &&
                        (0 until m.numberOfParams).all { m.getParam(it).type.erasure().describe() == paramErasures[it] }
                }
            }
        }.getOrDefault(false)
    }

    /** A lookup-taking helper called inside a reachable constructor makes that constructor take the context too. */
    fun requireConstructor(node: Node): Boolean {
        val constructor = owner(node) as? ConstructorDeclaration ?: return false
        return signature(constructor) in reachable && request(constructor)
    }

    fun constructorContext(node: Node): String? = (owner(node) as? ConstructorDeclaration)?.let { contexts[signature(it)] }

    fun fieldContext(node: Node): String? {
        val method = owner(node) as? MethodDeclaration ?: return null
        if (method.isStatic) return null
        val ownerFqn = method.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)
            .flatMap { it.fullyQualifiedName }.orElse(null) ?: return null
        return classFields[ownerFqn]?.let { "this.$it" }
    }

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
        for (type in unit.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            val fqn = type.fullyQualifiedName.orElse(null) ?: continue
            val fieldName = classFields[fqn] ?: continue
            actions += {
                type.members.addFirst(StaticJavaParser.parseBodyDeclaration("private final net.minecraft.core.HolderLookup.Provider $fieldName;"))
            }
        }
        for (constructor in unit.findAll(ConstructorDeclaration::class.java)) contexts[signature(constructor)]?.let { name ->
            val ownerFqn = constructor.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)
                .flatMap { it.fullyQualifiedName }.orElse(null)
            val fieldName = ownerFqn?.let { classFields[it] }
            val delegatesToThis = constructor.body.statements.firstOrNull()
                ?.let { (it as? ExplicitConstructorInvocationStmt)?.isThis == true } == true
            actions += {
                constructor.parameters.addFirst(Parameter(StaticJavaParser.parseType("net.minecraft.core.HolderLookup.Provider"), name))
                if (fieldName != null && !delegatesToThis) {
                    val hasSuper = constructor.body.statements.firstOrNull() is ExplicitConstructorInvocationStmt
                    val assign = StaticJavaParser.parseStatement("this.$fieldName = $name;")
                    constructor.body.statements.add(if (hasSuper) 1 else 0, assign)
                }
            }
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
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (key(call) !in defaultInstances) continue
            val registry = context(call) ?: throw IllegalArgumentException("Datagen defaultInstance call has no full registry context: $call")
            actions += {
                if (call.parentNode.isPresent) {
                    val receiver = call.scope.orElseThrow().clone()
                    val replacement = MethodCallExpr(StaticJavaParser.parseExpression(helper), "defaultInstance")
                        .addArgument(registry)
                        .addArgument(receiver)
                    call.replace(replacement)
                }
            }
        }
        for (invoke in unit.findAll(ExplicitConstructorInvocationStmt::class.java)) if (target(invoke) in contexts) {
            val registry = constructorContext(invoke) ?: throw IllegalArgumentException("Datagen constructor delegation has no registry context: $invoke")
            actions += { invoke.arguments.addFirst(StaticJavaParser.parseExpression(registry)) }
        }
        return actions
    }
}
