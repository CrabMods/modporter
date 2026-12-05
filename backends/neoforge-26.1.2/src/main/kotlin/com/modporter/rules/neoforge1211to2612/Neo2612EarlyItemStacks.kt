package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.BodyDeclaration
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.CompactConstructorDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.EnumConstantDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.InitializerDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.LiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedConstructorDeclaration
import com.github.javaparser.resolution.declarations.ResolvedFieldDeclaration
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.resolution.types.ResolvedType
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserConstructorDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserFieldDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserMethodDeclaration
import com.modporter.core.pipeline.ReportNote
import java.util.IdentityHashMap

/**
 * ItemStacks a class constructs while it initializes, before 26.1.2 binds item components.
 *
 * 26.1.2 `new ItemStack(holder, ..)` copies `holder.components()` (ItemStack.java:252-261), which throws "Components not bound
 * yet" until the holder is bound (Holder.java:272-273). Item holders are bound only when a server loads its data
 * (WorldLoader.java:80 -> ReloadableServerResources#updateComponentsAndStaticRegistryTags, :175) or reloads it
 * (MinecraftServer.java:1587), and when a client joins a remote server (RegistryDataCollector.java:156). Binding never
 * reverts, so code that runs after any of these runs after binding. Mod loading, registry events, client startup and its
 * first resource reload, menu screens and a server's first data reload listeners (and TagsUpdatedEvent, posted at :174
 * before the components at :175) run before it. In 1.21.1 the same stack existed from the class's initialization on.
 *
 * A class whose initialization constructs a stack (directly, through project code it runs, or through a library call
 * returning a stack) needs no transport when every trigger of its initialization (JLS 12.4.1: instance creation, static
 * method call, non-constant static field use, subclass initialization, plus FML's `Class.forName(name, true, ..)` for
 * `@EventBusSubscriber` classes, AutomaticEventSubscriber) provably runs after binding. Otherwise a `static final` field
 * whose initializer is timing-pure (its value does not depend on when it is evaluated) becomes a memoized supplier
 * (Guava `Suppliers.memoize`: evaluated on first access, the same instance afterwards) when every read of the field
 * provably runs after binding. Anything else fails closed with the site and the first pre-binding or unclassified path.
 *
 * A context runs after binding when every path to it ends at an in-world root: an entity, AI-goal, menu or container
 * screen callback, a platform callback receiving a Level (none exists before binding: ServerLevels are created after
 * WorldLoader, ClientLevels by the play-phase login), an item or block entity render callback (rendering a non-empty
 * stack: 1.21.1 ItemRenderer.java:112, 26.1.2 ItemModelResolver.java:45), a play-phase payload handler, a JEI start
 * callback, a platform callback whose platform callers run it only for a stack they found non-empty (no non-empty stack
 * exists before binding), or a game-bus event of a level, entity, tick or running server. Library functional sinks are classified by an
 * explicit table; a function given to any other library method is assumed to be stored, not run, while a class
 * initializes, and is unclassified when it reaches a read or trigger.
 */
internal class Neo2612EarlyItemStacks(private val units: List<CompilationUnit>, private val types: TypeSolver,
                                      private val library: Boolean = false, private val resourceRoots: List<java.nio.file.Path> = emptyList(),
                                      /** Constructions another rule removes (Neo2612AdvancementIcons templates): no ItemStack is built there. */
                                      private val exempt: (Node) -> Boolean = { false },
                                      private val project: java.nio.file.Path? = null) {
    private val failures = mutableListOf<String>()
    private val proofs = mutableListOf<String>()
    /** Field declarators that become memoized suppliers, and their reads, by position. */
    private val lazyFields = LinkedHashMap<String, String>()
    private val lazyReads = HashSet<String>()
    /** Enum instance fields that become memoized suppliers ([enumInstanceTransport]), and the assigned values they wrap, by position. */
    private val lazyInstanceFields = LinkedHashMap<String, String>()
    private val lazyValues = HashSet<String>()
    private val createSnapshot = Neo2612CreateSourceSnapshot()

    fun errors(): List<String> = failures.toList()
    fun notes(): List<ReportNote> = proofs.map { ReportNote("ItemStacks before component binding", it) }
    val transports: Int get() = lazyFields.size + lazyInstanceFields.size

    // ---- Keys and indexes ---------------------------------------------------------------------------------------------

    private fun unitKey(node: Node): String = node.findCompilationUnit().map { cu ->
        cu.packageDeclaration.map { it.nameAsString }.orElse("") + ":" + (cu.types.firstOrNull()?.nameAsString ?: "")
    }.orElse("")

    private fun key(node: Node): String = unitKey(node) + "@" +
        node.range.map { "${it.begin.line}:${it.begin.column}-${it.end.line}:${it.end.column}" }.orElse("?")

    private fun where(node: Node): String {
        val unit = node.findCompilationUnit().orElse(null)
        val file = unit?.let { cu -> cu.packageDeclaration.map { it.nameAsString.replace('.', '/') + "/" }.orElse("") +
            (cu.types.firstOrNull()?.nameAsString ?: "?") + ".java" } ?: "?"
        return "$file:${node.begin.map { it.line }.orElse(0)}"
    }

    private val typeIndex: Map<String, TypeDeclaration<*>> by lazy {
        units.flatMap { it.findAll(TypeDeclaration::class.java) }.mapNotNull { type -> type.fullyQualifiedName.orElse(null)?.let { it to type } }.toMap()
    }
    private val callIndex by lazy { units.flatMap { it.findAll(MethodCallExpr::class.java) }.groupBy { it.nameAsString } }
    private val creationIndex by lazy { units.flatMap { it.findAll(ObjectCreationExpr::class.java) }.groupBy { it.type.nameAsString } }
    private val referenceIndex by lazy { units.flatMap { it.findAll(MethodReferenceExpr::class.java) }.groupBy { it.identifier } }
    private val nameIndex: Map<String, List<Expression>> by lazy { units.flatMap { references(it) }.groupBy { referenceName(it) } }

    /** Simple names and field accesses of [node]: every syntactic reference to a field. */
    private fun references(node: Node): List<Expression> =
        node.findAll(NameExpr::class.java).map<NameExpr, Expression> { it } + node.findAll(FieldAccessExpr::class.java)

    private fun referenceName(reference: Expression): String = when (reference) {
        is NameExpr -> reference.nameAsString
        is FieldAccessExpr -> reference.nameAsString
        else -> ""
    }
    private val explicitInvocations by lazy { units.flatMap { it.findAll(ExplicitConstructorInvocationStmt::class.java) } }
    private val callables by lazy { units.flatMap { it.findAll(CallableDeclaration::class.java) }.associateBy { key(it) } }
    private val declarators by lazy { units.flatMap { it.findAll(VariableDeclarator::class.java) }.associateBy { key(it) } }
    private val subclasses: Map<String, List<TypeDeclaration<*>>> by lazy {
        typeIndex.values.filterIsInstance<ClassOrInterfaceDeclaration>().flatMap { type ->
            type.extendedTypes.mapNotNull { extended -> runCatching { extended.resolve().asReferenceType().qualifiedName }.getOrNull()?.let { it to type } }
        }.groupBy({ it.first }, { it.second })
    }

    private val none = Any()
    private val resolvedCalls = IdentityHashMap<MethodCallExpr, Any>()
    private val resolvedCreations = IdentityHashMap<Node, Any>()
    private val resolvedFields = IdentityHashMap<Expression, Any>()

    private fun resolve(call: MethodCallExpr): ResolvedMethodDeclaration? {
        val cached = resolvedCalls[call]
        if (cached != null) return if (cached === none) null else cached as ResolvedMethodDeclaration
        val value = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
        resolvedCalls[call] = value ?: none
        return value
    }

    private fun resolveConstructor(node: Node): ResolvedConstructorDeclaration? {
        val cached = resolvedCreations[node]
        if (cached != null) return if (cached === none) null else cached as ResolvedConstructorDeclaration
        val value = runCatching {
            when (node) {
                is ObjectCreationExpr -> node.resolve()
                is ExplicitConstructorInvocationStmt -> Neo2612Resolution.constructor(node, types)
                else -> null
            }
        }.getOrNull()
        resolvedCreations[node] = value ?: none
        return value
    }

    /** The static or instance field [reference] (a NameExpr or FieldAccessExpr) denotes, or null. */
    private fun resolveField(reference: Expression): ResolvedFieldDeclaration? {
        val cached = resolvedFields[reference]
        if (cached != null) return if (cached === none) null else cached as ResolvedFieldDeclaration
        val value = runCatching {
            when (reference) {
                is NameExpr -> reference.resolve()
                is FieldAccessExpr -> Neo2612Resolution.field(reference, types)
                else -> null
            }
        }.getOrNull()?.takeIf { it.isField }?.asField()
        resolvedFields[reference] = value ?: none
        return value
    }

    private fun createdType(creation: ObjectCreationExpr): String? =
        runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull()

    private fun mine(method: ResolvedMethodDeclaration): MethodDeclaration? =
        (method as? JavaParserMethodDeclaration)?.wrappedNode?.let { callables[key(it)] as? MethodDeclaration }

    private fun mine(constructor: ResolvedConstructorDeclaration): ConstructorDeclaration? =
        (constructor as? JavaParserConstructorDeclaration<*>)?.wrappedNode?.let { callables[key(it)] as? ConstructorDeclaration }

    private fun mine(field: ResolvedFieldDeclaration): VariableDeclarator? =
        (field as? JavaParserFieldDeclaration)?.variableDeclarator?.let { declarators[key(it)] }

    private fun signature(method: MethodDeclaration): String? = runCatching { method.resolve().qualifiedSignature }.getOrNull()

    /** Declared by a type of this project's analysed sources (anything else is library or platform code). */
    private fun projectDeclared(method: ResolvedMethodDeclaration): Boolean =
        runCatching { method.declaringType().qualifiedName in typeIndex }.getOrDefault(method is JavaParserMethodDeclaration)

    private fun ownerOf(member: Node): TypeDeclaration<*>? {
        var node = member.parentNode.orElse(null)
        while (node != null) {
            if (node is ObjectCreationExpr) return null
            if (node is TypeDeclaration<*>) return node
            node = node.parentNode.orElse(null)
        }
        return null
    }

    private fun resolvedType(type: TypeDeclaration<*>): ResolvedReferenceTypeDeclaration? = runCatching { type.resolve() }.getOrNull()

    private fun subtypeOf(type: ResolvedReferenceTypeDeclaration?, name: String): Boolean = type != null &&
        (type.qualifiedName == name || runCatching { type.getAllAncestors().any { it.qualifiedName == name } }.getOrDefault(false))

    private fun isStack(type: ResolvedType?): Boolean = type != null && (
        type.isReferenceType && type.asReferenceType().qualifiedName == ITEM_STACK ||
            type.isArray && type.asArrayType().componentType.let { it.isReferenceType && it.asReferenceType().qualifiedName == ITEM_STACK })

    /** Declarations [method] overrides, from every ancestor; a type-variable parameter matches any parameter. */
    private fun overridden(method: MethodDeclaration): List<ResolvedMethodDeclaration> {
        if (method.isStatic || method.isPrivate) return emptyList()
        val owner = when (val parent = method.parentNode.orElse(null)) {
            is TypeDeclaration<*> -> resolvedType(parent)
            is ObjectCreationExpr -> runCatching { parent.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull()?.let { base ->
                return (listOf(base) + runCatching { base.getAllAncestors().mapNotNull { it.typeDeclaration.orElse(null) } }.getOrDefault(emptyList()))
                    .flatMap { declaredMatching(it, method) }
            }
            else -> null
        } ?: return emptyList()
        val ancestors = runCatching { owner.getAllAncestors().mapNotNull { it.typeDeclaration.orElse(null) } }.getOrDefault(emptyList())
        return ancestors.flatMap { declaredMatching(it, method) }
    }

    private fun declaredMatching(type: ResolvedReferenceTypeDeclaration, method: MethodDeclaration): List<ResolvedMethodDeclaration> {
        val declared = runCatching { type.declaredMethods }.getOrNull() ?: return emptyList()
        val parameters = method.parameters.map { parameter -> runCatching { parameter.type.resolve().erasure().describe() }.getOrNull() }
        return declared.filter { candidate ->
            candidate.name == method.nameAsString && candidate.numberOfParams == method.parameters.size && !candidate.isStatic &&
                (0 until candidate.numberOfParams).all { index ->
                    val declaredType = runCatching { candidate.getParam(index).type }.getOrNull() ?: return@all true
                    declaredType.isTypeVariable || parameters[index] == null || runCatching { declaredType.erasure().describe() }.getOrNull() == parameters[index]
                }
        }
    }

    private fun projectOverrides(method: MethodDeclaration): List<MethodDeclaration> {
        if (method.isStatic || method.isPrivate || method.isFinal) return emptyList()
        val owner = (method.parentNode.orElse(null) as? TypeDeclaration<*>)?.fullyQualifiedName?.orElse(null) ?: return emptyList()
        val result = mutableListOf<MethodDeclaration>()
        val queue = ArrayDeque(subclasses[owner].orEmpty())
        val seen = HashSet<String>()
        while (queue.isNotEmpty()) {
            val type = queue.removeFirst()
            val name = type.fullyQualifiedName.orElse(null) ?: continue
            if (!seen.add(name)) continue
            result += type.methods.filter { it.nameAsString == method.nameAsString && it.parameters.size == method.parameters.size }
            queue += subclasses[name].orEmpty()
        }
        return result
    }

    // ---- Constructions while a class initializes ------------------------------------------------------------------------

    private class Construction(val node: Node, val field: VariableDeclarator?, val via: String)

    private inner class Scanner(private val field: VariableDeclarator?) {
        val found = mutableListOf<Construction>()
        private val entered = HashSet<String>()

        fun walk(node: Node, via: String) {
            when (node) {
                is LambdaExpr -> { if (runsWhereWritten(node)) walk(node.body, via); return }
                is MethodReferenceExpr -> { if (runsWhereWritten(node)) referencedBodies(node).forEach { enter(it, "$via -> ${node}") }; return }
                is TypeDeclaration<*> -> return
                is ObjectCreationExpr -> { creation(node, via); return }
                is ExplicitConstructorInvocationStmt -> resolveConstructor(node)?.let { constructor ->
                    mine(constructor)?.let { instanceInitialization(ownerOf(it), it, via) }
                }
                is MethodCallExpr -> call(node, via)
            }
            for (child in node.childNodes) walk(child, via)
        }

        private fun creation(node: ObjectCreationExpr, via: String) {
            node.scope.ifPresent { walk(it, via) }
            node.arguments.forEach { walk(it, via) }
            val created = createdType(node)
            if (created == ITEM_STACK || created == null && node.type.nameAsString == "ItemStack") {
                if (!exempt(node)) found += Construction(node, field, via)
            } else if (created != null && created in typeIndex) {
                val constructor = resolveConstructor(node)?.let { mine(it) }
                instanceInitialization(typeIndex.getValue(created), constructor, "$via -> new ${node.type.nameAsString}")
            }
            node.anonymousClassBody.ifPresent { members -> members.forEach { anonymousMember(it, via) } }
        }

        private fun anonymousMember(member: BodyDeclaration<*>, via: String) {
            when (member) {
                is FieldDeclaration -> if (!member.isStatic) member.variables.forEach { variable -> variable.initializer.ifPresent { walk(it, via) } }
                is InitializerDeclaration -> if (!member.isStatic) walk(member.body, via)
                else -> {}
            }
        }

        /** The constructor (or all of them when unknown), instance initializers and superclass chain of [type]. */
        fun instanceInitialization(type: TypeDeclaration<*>?, constructor: ConstructorDeclaration?, via: String) {
            if (type == null || !entered.add("init:" + key(type) + ":" + (constructor?.let { key(it) } ?: "*"))) return
            for (member in type.members) when (member) {
                is FieldDeclaration -> if (!member.isStatic) member.variables.forEach { variable -> variable.initializer.ifPresent { walk(it, via) } }
                is InitializerDeclaration -> if (!member.isStatic) walk(member.body, via)
                else -> {}
            }
            val constructors = if (constructor != null) listOf(constructor) else type.constructors
            for (each in constructors) enter(each, via)
            val explicit = constructors.any { each -> each.body.statements.firstOrNull() is ExplicitConstructorInvocationStmt }
            if (!explicit && type is ClassOrInterfaceDeclaration) {
                val parent = type.extendedTypes.firstOrNull()?.let { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }
                parent?.let { typeIndex[it] }?.let { superType -> instanceInitialization(superType, superType.constructors.firstOrNull { it.parameters.isEmpty() }, via) }
            }
        }

        private fun call(node: MethodCallExpr, via: String) {
            // A converted leaf (or an inlined call) builds no stack and runs no project body any more; its operands are still walked.
            if (exempt(node)) return
            val method = resolve(node) ?: return
            val declaration = mine(method)
            if (declaration != null) {
                enter(declaration, "$via -> ${declaration.nameAsString}")
                projectOverrides(declaration).forEach { enter(it, "$via -> ${it.nameAsString}") }
                return
            }
            if (projectDeclared(method)) return
            if (isStack(runCatching { method.returnType }.getOrNull())) found += Construction(node, field, via)
        }

        fun enter(callable: CallableDeclaration<*>, via: String) {
            if (!entered.add(key(callable))) return
            when (callable) {
                is MethodDeclaration -> callable.body.ifPresent { walk(it, via) }
                is ConstructorDeclaration -> walk(callable.body, via)
            }
        }
    }

    /** Project methods a method reference evaluated where it is written may run. */
    private fun referencedBodies(reference: MethodReferenceExpr): List<CallableDeclaration<*>> {
        val scopeType = runCatching {
            when (val scope = reference.scope) {
                is TypeExpr -> scope.type.resolve().asReferenceType().qualifiedName
                else -> Neo2612Resolution.type(scope, types).asReferenceType().qualifiedName
            }
        }.getOrNull() ?: return emptyList()
        val type = typeIndex[scopeType] ?: return emptyList()
        return if (reference.identifier == "new") type.constructors else type.methods.filter { it.nameAsString == reference.identifier }
    }

    /**
     * Where a function value [function] is used: its holder after enclosing parentheses, casts, conditionals and identity
     * pass-throughs ([identityPassThrough]).
     */
    private fun use(function: Expression): Expression {
        var node: Expression = function
        while (true) {
            val parent = node.parentNode.orElse(null)
            node = when {
                parent is EnclosedExpr -> parent
                parent is CastExpr -> parent
                parent is ConditionalExpr && parent.condition !== node -> parent
                parent is MethodCallExpr && parent.arguments.firstOrNull() === node && identityPassThrough(parent) -> parent
                else -> return node
            }
        }
    }

    /**
     * True for `java.util.Objects.requireNonNull(value[, message])`, which returns its first argument and runs nothing of it (lead
     * decision, datagen round 6): [REQUIRE_NON_NULL_EVIDENCE]. Its result is the function value itself.
     */
    private fun identityPassThrough(call: MethodCallExpr): Boolean {
        if (call.nameAsString != "requireNonNull" || call.arguments.size !in 1..2) return false
        return resolve(call)?.let { runCatching { it.declaringType().qualifiedName }.getOrNull() } == "java.util.Objects"
    }

    /** Whether [held], a use of a function value, is an identity pass-through whose result the statement discards. */
    private fun discarded(held: Expression): Boolean =
        held is MethodCallExpr && identityPassThrough(held) && held.parentNode.orElse(null) is ExpressionStmt

    /** True when the function [function] denotes runs where it is written, while the surrounding code runs. */
    private fun runsWhereWritten(function: Expression): Boolean {
        val held = use(function)
        val parent = held.parentNode.orElse(null)
        return when {
            parent is MethodCallExpr && parent.arguments.any { it === held } -> {
                val index = parent.arguments.indexOfFirst { it === held }
                val method = resolve(parent) ?: return false
                val declaration = mine(method)
                if (declaration != null) invokes(declaration, index) else librarySink(method, index) == Sink.Immediate
            }
            parent is ObjectCreationExpr && parent.arguments.any { it === held } -> {
                val constructor = resolveConstructor(parent)?.let { mine(it) } ?: return false
                invokes(constructor, parent.arguments.indexOfFirst { it === held })
            }
            parent is MethodCallExpr && parent.scope.orElse(null) === held -> true
            parent is VariableDeclarator && parent.parentNode.orElse(null) is VariableDeclarationExpr -> {
                val block = parent.findAncestor(com.github.javaparser.ast.stmt.BlockStmt::class.java).orElse(null) ?: return true
                block.findAll(MethodCallExpr::class.java).any { call -> (call.scope.orElse(null) as? NameExpr)?.nameAsString == parent.nameAsString }
            }
            else -> false
        }
    }

    /**
     * True when [callable] invokes its parameter [index] in its own body, or passes it on to a project method or constructor
     * that does, or to a library sink that runs it during the call.
     */
    private fun invokes(callable: CallableDeclaration<*>, index: Int, seen: MutableSet<String> = HashSet()): Boolean {
        if (!seen.add(key(callable) + "#" + index)) return false
        val parameter = callable.parameters.getOrNull(index) ?: return true
        if (parameter.isVarArgs) return true
        val body: Node = when (callable) {
            is MethodDeclaration -> callable.body.orElse(null) ?: return false
            is ConstructorDeclaration -> callable.body
            else -> return true
        }
        return body.findAll(NameExpr::class.java).filter { it.nameAsString == parameter.nameAsString }.any { reference ->
            val held = use(reference)
            when (val parent = held.parentNode.orElse(null)) {
                is MethodCallExpr -> parent.scope.orElse(null) === held || parent.arguments.any { it === held } && resolve(parent)?.let { method ->
                    val position = parent.arguments.indexOfFirst { it === held }
                    mine(method)?.let { invokes(it, position, seen) } ?: (librarySink(method, position) == Sink.Immediate)
                } == true
                is ObjectCreationExpr -> parent.arguments.any { it === held } &&
                    resolveConstructor(parent)?.let { mine(it) }?.let { invokes(it, parent.arguments.indexOfFirst { a -> a === held }, seen) } == true
                is ExplicitConstructorInvocationStmt -> parent.arguments.any { it === held } &&
                    resolveConstructor(parent)?.let { mine(it) }?.let { invokes(it, parent.arguments.indexOfFirst { a -> a === held }, seen) } == true
                else -> false
            }
        }
    }

    // ---- Library functional sinks ---------------------------------------------------------------------------------------

    private sealed interface Sink {
        /** Runs the function during the call. */
        object Immediate : Sink
        /** Returns a function that runs this one when it is invoked. */
        object Wrapper : Sink
        class Leaf(val post: Boolean, val reason: String, val unclassified: Boolean = false) : Sink
    }

    private fun librarySink(method: ResolvedMethodDeclaration, index: Int): Sink {
        val owner = runCatching { method.declaringType().qualifiedName }.getOrDefault("?")
        val name = method.name
        val qualified = "$owner.$name"
        return when {
            qualified in IMMEDIATE || owner.startsWith("java.util.stream.") || owner == "java.util.Optional" ||
                owner.startsWith("java.util.") && name in JDK_IMMEDIATE -> Sink.Immediate
            qualified in WRAPPERS -> Sink.Wrapper
            owner.startsWith("net.neoforged.neoforge.registries.DeferredRegister") ->
                Sink.Leaf(false, "a supplier given to $qualified, which RegisterEvent runs while mods load")
            qualified in RENDERER_PROVIDERS || owner == "net.neoforged.neoforge.client.event.EntityRenderersEvent.RegisterRenderers" ->
                Sink.Leaf(false, "a renderer provider given to $qualified, which client resource reloads run (the first one at startup)")
            qualified == "net.minecraft.world.entity.EntityType.Builder.of" && index == 0 ->
                Sink.Leaf(true, "an entity factory (EntityType#create builds the entity for a level)")
            owner == "net.neoforged.neoforge.network.registration.PayloadRegistrar" && name in setOf("playToClient", "playToServer", "playBidirectional") ->
                Sink.Leaf(true, "a play-phase payload handler")
            qualified == "net.neoforged.neoforge.client.event.RegisterMenuScreensEvent.register" || qualified == "net.minecraft.client.gui.screens.MenuScreens.register" ->
                Sink.Leaf(true, "a menu screen factory (opened for the menu of a player in a level)")
            qualified == "net.neoforged.neoforge.common.extensions.IMenuTypeExtension.create" ->
                Sink.Leaf(true, "a menu factory (a player in a level opens it)")
            qualified == ITEM_COLOR_REGISTRATION && index == 0 ->
                Sink.Leaf(true, "an item colour (1.21.1 ItemColor#getColor) given to $qualified, which runs only for a non-empty stack: " +
                    "$ITEM_COLOR_EVIDENCE; $NON_EMPTY_STACK_PREMISE")
            else -> Sink.Leaf(false, "a function given to $qualified, whose run time is not classified", unclassified = true)
        }
    }

    // ---- Execution contexts ---------------------------------------------------------------------------------------------

    private sealed interface Exec
    private class InMethod(val method: MethodDeclaration) : Exec
    private class InConstruction(val type: TypeDeclaration<*>?, val constructor: CallableDeclaration<*>?, val anonymous: ObjectCreationExpr?) : Exec
    private class InClassInit(val type: TypeDeclaration<*>) : Exec
    private class InFunction(val function: Expression) : Exec

    private fun execKey(exec: Exec): String = when (exec) {
        is InMethod -> "m:" + key(exec.method)
        is InConstruction -> "c:" + (exec.anonymous?.let { key(it) } ?: (exec.type?.let { key(it) } + "/" + (exec.constructor?.let { key(it) } ?: "*")))
        is InClassInit -> "s:" + key(exec.type)
        is InFunction -> "f:" + key(exec.function)
    }

    private fun describe(exec: Exec): String = when (exec) {
        is InMethod -> "${(exec.method.parentNode.orElse(null) as? TypeDeclaration<*>)?.nameAsString ?: "(anonymous)"}#${exec.method.nameAsString} (${where(exec.method)})"
        is InConstruction -> exec.anonymous?.let { "anonymous ${it.type.nameAsString} (${where(it)})" } ?: "construction of ${exec.type?.nameAsString}"
        is InClassInit -> "initialization of ${exec.type.nameAsString}"
        is InFunction -> "function `${exec.function.toString().take(60)}` (${where(exec.function)})"
    }

    /** The innermost context whose run executes [start]. */
    private fun contextOf(start: Node): Exec? {
        var child: Node = start
        var node: Node? = start.parentNode.orElse(null)
        while (node != null) {
            when (node) {
                is LambdaExpr -> if (!runsWhereWritten(node)) return InFunction(node)
                is MethodReferenceExpr -> {}
                is MethodDeclaration -> return InMethod(node)
                is ConstructorDeclaration -> return construction(node, node)
                is CompactConstructorDeclaration -> return construction(node, null)
                is InitializerDeclaration -> return if (node.isStatic) ownerOf(node)?.let { InClassInit(it) } else construction(node, null)
                is FieldDeclaration -> {
                    val owner = ownerOf(node)
                    return if (node.isStatic || owner is ClassOrInterfaceDeclaration && owner.isInterface) owner?.let { InClassInit(it) } else construction(node, null)
                }
                is EnumConstantDeclaration -> if (child !is BodyDeclaration<*>) return (node.parentNode.orElse(null) as? EnumDeclaration)?.let { InClassInit(it) }
                is TypeDeclaration<*> -> return null
            }
            child = node
            node = node.parentNode.orElse(null)
        }
        return null
    }

    private fun construction(member: Node, constructor: CallableDeclaration<*>?): Exec? {
        var node = member.parentNode.orElse(null)
        while (node != null) {
            if (node is ObjectCreationExpr) return InConstruction(null, null, node)
            if (node is TypeDeclaration<*>) return InConstruction(node, constructor, null)
            node = node.parentNode.orElse(null)
        }
        return null
    }

    private sealed interface Pred
    private class Site(val node: Node, val what: String) : Pred
    private class Then(val exec: Exec, val what: String) : Pred
    private class Leaf(val post: Boolean, val reason: String) : Pred

    private fun predecessors(exec: Exec, allowUncalled: Boolean = true): List<Pred> = when (exec) {
        is InMethod -> methodPredecessors(exec.method, allowUncalled)
        is InConstruction -> constructionPredecessors(exec)
        is InClassInit -> initializationPredecessors(exec.type)
        is InFunction -> functionPredecessors(exec.function)
    }

    private fun methodPredecessors(method: MethodDeclaration, allowUncalled: Boolean = true): List<Pred> {
        val out = mutableListOf<Pred>()
        root(method)?.let { out += it }
        val own = signature(method) ?: return out + Leaf(false, "cannot resolve ${method.nameAsString} (${where(method)})")
        val signatures = setOf(own) + overridden(method).mapNotNull { runCatching { it.qualifiedSignature }.getOrNull() }
        for (call in callIndex[method.nameAsString].orEmpty()) {
            if (call.arguments.size != method.parameters.size && !method.parameters.any { it.isVarArgs }) continue
            val target = resolve(call)?.let { runCatching { it.qualifiedSignature }.getOrNull() }
            // `super.m(..)` invokes exactly the declaration it resolves to (JLS 15.12.4.4): no override is dispatched.
            if (call.scope.orElse(null) is com.github.javaparser.ast.expr.SuperExpr && target != null && target != own) continue
            if (target == null) {
                if (callMayTarget(call, method)) out += Leaf(false, "unresolved call `$call` (${where(call)}) may reach ${method.nameAsString}")
            } else if (target in signatures) out += Site(call, "called at ${where(call)}")
        }
        for (reference in referenceIndex[method.nameAsString].orEmpty()) {
            if (referencedBodies(reference).any { it === method } || runCatching { referencedBodies(reference).isEmpty() && mayName(reference, signatures) }.getOrDefault(true)) {
                out += Then(InFunction(reference), "referenced at ${where(reference)}")
            }
        }
        if (out.isEmpty()) out += (if (allowUncalled) uncalledEntry(method)?.let { Leaf(true, it) } else null)
            ?: Leaf(false, "${method.nameAsString} (${where(method)}) has no caller in the project and is no classified platform callback")
        return out
    }

    private var currentSite: String? = null
    private val entryNotes = HashSet<String>()

    /**
     * Why [method], which [methodPredecessors] found no project caller of, can only be run by third-party code, or null (lead
     * decision, datagen round 5): a public static method of an exported type of a mod (not a library, whose consumers call its
     * API) that no project call or method reference names (any `::name` counts), no source string names for reflection, no
     * resource file names the owner of, and no annotation marks for a loader. A third-party caller running it before item
     * component binding would build an ItemStack before binding, which 26.1.2 refuses for every mod and vanilla alike: a
     * platform-wide change, accepted with a report note at the site and no transport.
     *
     * A public instance method qualifies under the same conditions plus two more (lead decision, datagen round 6), both proven by
     * [noSupertypeDispatch]: it overrides or implements nothing, so no polymorphic call from library or vanilla code reaches it,
     * and no runtime class of an instance (its class or a project subclass) inherits it as the implementation of a supertype
     * method, so library or vanilla code handed an instance cannot call it through a supertype either.
     */
    private fun uncalledEntry(method: MethodDeclaration): String? {
        if (library || !method.isPublic || !method.body.isPresent) return null
        val type = method.parentNode.orElse(null) as? TypeDeclaration<*> ?: return null
        if (!exported(type)) return null
        val dispatch = if (method.isStatic) null else noSupertypeDispatch(type, method) ?: return null
        if (method.annotations.any { it.nameAsString.substringAfterLast('.') !in INERT_METHOD_ANNOTATIONS }) return null
        val name = method.nameAsString
        val owner = type.fullyQualifiedName.orElse(null) ?: return null
        val binary = binaryName(type)
        if (referenceIndex[name].orEmpty().isNotEmpty()) return null
        val named = units.any { unit ->
            unit.findAll(StringLiteralExpr::class.java).any { literal -> literal.value == name || "$owner.$name" in literal.value || "$binary.$name" in literal.value } ||
                unit.findAll(com.github.javaparser.ast.expr.TextBlockLiteralExpr::class.java).any { block -> Regex("\\b${Regex.escape(name)}\\b").containsMatchIn(block.value) }
        }
        if (named) return null
        val resourceNames = setOf(owner, binary, owner.replace('.', '/'), binary.replace('.', '/'))
        for (root in resourceRoots) {
            if (!java.nio.file.Files.isDirectory(root)) continue
            val mentioned = java.nio.file.Files.walk(root).use { files ->
                files.filter { java.nio.file.Files.isRegularFile(it) }.anyMatch { file ->
                    val text = runCatching { String(java.nio.file.Files.readAllBytes(file), Charsets.ISO_8859_1) }.getOrDefault("")
                    resourceNames.any { text.contains(it) }
                }
            }
            if (mentioned) return null
        }
        val kind = if (dispatch == null) "public static" else "a public instance method that $dispatch,"
        val reason = "${type.nameAsString}#$name (${where(method)}) is $kind and nothing in the project can run it (no call or method reference " +
            "names it, no source string names it for reflection, no resource file names ${type.nameAsString}, no annotation marks it for a loader); " +
            "only a third-party caller could, and one running before item component binding would build an ItemStack before binding, which 26.1.2 " +
            "refuses for every mod and vanilla alike (platform-wide change)"
        if (entryNotes.add(key(method))) {
            proofs += "Platform-wide 26.1.2 difference accepted: $reason; ${currentSite?.let { "the ItemStack construction of $it" } ?: "an ItemStack construction"} " +
                "is reached through it, and no transport is added"
        }
        return reason
    }

    /**
     * Why no code can reach the instance method [method] of [type] through a supertype, or null. [type] must be a class, enum or
     * record; neither it nor any project subclass (transitively, local classes included) may have an unresolvable ancestor or an
     * ancestor other than [type] that declares a method of the same name and arity (java.lang.Object's methods included), so
     * [method] overrides or implements nothing and no runtime class of an instance inherits it as a supertype method's
     * implementation. Matching by name and arity alone over-approximates overriding (JLS 8.4.8.1), which only fails closed.
     */
    private fun noSupertypeDispatch(type: TypeDeclaration<*>, method: MethodDeclaration): String? {
        if (type is ClassOrInterfaceDeclaration && type.isInterface) return null
        if (type !is ClassOrInterfaceDeclaration && type !is EnumDeclaration && type !is RecordDeclaration) return null
        val owner = type.fullyQualifiedName.orElse(null) ?: return null
        val name = method.nameAsString
        val arity = method.parameters.size
        if (OBJECT_METHODS.any { (objectName, objectArity) -> objectName == name && objectArity == arity }) return null
        val subtypes = mutableListOf<ClassOrInterfaceDeclaration>()
        val names = mutableSetOf(owner)
        if (type is ClassOrInterfaceDeclaration) {
            val classes = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.filter { !it.isInterface && it !== type }
            var grew = true
            while (grew) {
                grew = false
                for (declaration in classes) {
                    if (subtypes.any { it === declaration }) continue
                    val extended = declaration.extendedTypes.firstOrNull() ?: continue
                    val parent = runCatching { extended.resolve().asReferenceType().qualifiedName }.getOrNull()
                    if (parent == null) {
                        if (names.any { it.substringAfterLast('.') == extended.nameAsString }) return null
                        continue
                    }
                    if (parent !in names) continue
                    names += declaration.fullyQualifiedName.orElse(null) ?: return null
                    subtypes += declaration
                    grew = true
                }
            }
        }
        for (each in listOf(type) + subtypes) {
            val resolved = resolvedType(each) ?: return null
            val ancestors = runCatching { resolved.getAllAncestors().map { it.typeDeclaration.orElse(null) } }.getOrNull() ?: return null
            for (ancestor in ancestors) {
                if (ancestor == null) return null
                if (ancestor.qualifiedName == owner) continue
                val declares = runCatching { ancestor.declaredMethods.any { it.name == name && it.numberOfParams == arity } }.getOrNull() ?: return null
                if (declares) return null
            }
        }
        val scope = if (subtypes.isEmpty()) "${type.nameAsString}, which no project class extends," else "${type.nameAsString} or its project subclasses " +
            subtypes.joinToString(", ") { it.nameAsString }
        return "overrides or implements nothing (no supertype of $scope declares a method named $name with $arity parameter${if (arity == 1) "" else "s"}), " +
            "so no library or vanilla code can call it, polymorphically or through a supertype of an instance it is handed"
    }

    /** Whether an unresolved [call] could target [method]: its receiver type is unknown or related. */
    private fun callMayTarget(call: MethodCallExpr, method: MethodDeclaration): Boolean {
        val owner = (method.parentNode.orElse(null) as? TypeDeclaration<*>)?.let { resolvedType(it) } ?: return true
        val scope = call.scope.orElse(null) ?: return ownerOf(call)?.let { enclosing -> resolvedType(enclosing)?.let { it.qualifiedName == owner.qualifiedName || subtypeOf(it, owner.qualifiedName) || subtypeOf(owner, it.qualifiedName) } } ?: true
        val type = runCatching { Neo2612Resolution.type(scope, types).asReferenceType().typeDeclaration.orElse(null) }.getOrNull() ?: return true
        return subtypeOf(type, owner.qualifiedName) || subtypeOf(owner, type.qualifiedName)
    }

    private fun mayName(reference: MethodReferenceExpr, signatures: Set<String>): Boolean {
        val type = runCatching {
            when (val scope = reference.scope) {
                is TypeExpr -> scope.type.resolve().asReferenceType().typeDeclaration.orElse(null)
                else -> Neo2612Resolution.type(scope, types).asReferenceType().typeDeclaration.orElse(null)
            }
        }.getOrNull() ?: return true
        return runCatching { type.allMethods.any { it.declaration.qualifiedSignature in signatures } }.getOrDefault(true)
    }

    private fun constructionPredecessors(exec: InConstruction): List<Pred> {
        exec.anonymous?.let { return listOf(Site(it, "anonymous instance created at ${where(it)}")) }
        val type = exec.type ?: return listOf(Leaf(false, "construction of a local type"))
        val name = type.fullyQualifiedName.orElse(null) ?: return listOf(Leaf(false, "construction of local type ${type.nameAsString}"))
        val out = mutableListOf<Pred>()
        if (type.isAnnotationPresent("Mod")) out += Leaf(false, "FML constructs the @Mod class ${type.nameAsString} while mods load")
        val wanted = exec.constructor as? ConstructorDeclaration
        for (creation in creationIndex[type.nameAsString].orEmpty()) {
            if (createdType(creation) != name) continue
            val constructor = resolveConstructor(creation)?.let { mine(it) }
            if (wanted == null || constructor == null || constructor === wanted) out += Site(creation, "created at ${where(creation)}")
        }
        for (invocation in explicitInvocations) {
            val target = resolveConstructor(invocation) ?: continue
            if (runCatching { target.declaringType().qualifiedName }.getOrNull() != name) continue
            if (wanted == null || mine(target) === wanted) contextOf(invocation)?.let { out += Then(it, "${if (invocation.isThis) "this" else "super"}(..) at ${where(invocation)}") }
        }
        for (sub in subclasses[name].orEmpty()) {
            // A subclass constructor without an explicit invocation runs the no-argument constructor.
            if (wanted != null && wanted.parameters.isNotEmpty()) continue
            val implicit = sub.constructors.filter { it.body.statements.firstOrNull() !is ExplicitConstructorInvocationStmt }
            if (sub.constructors.isEmpty()) out += Then(InConstruction(sub, null, null), "subclass ${sub.nameAsString}")
            else implicit.forEach { out += Then(InConstruction(sub, it, null), "subclass constructor (${where(it)})") }
        }
        for (reference in referenceIndex["new"].orEmpty()) {
            val scope = (reference.scope as? TypeExpr)?.let { runCatching { it.type.resolve().asReferenceType().qualifiedName }.getOrNull() }
            if (scope == name) out += Then(InFunction(reference), "constructor reference at ${where(reference)}")
        }
        if (out.isEmpty()) out += Leaf(false, "${type.nameAsString} has no construction in the project")
        return out
    }

    private fun initializationPredecessors(type: TypeDeclaration<*>): List<Pred> {
        val name = type.fullyQualifiedName.orElse(null) ?: return listOf(Leaf(false, "local type ${type.nameAsString}"))
        val out = mutableListOf<Pred>()
        if (type.isAnnotationPresent("EventBusSubscriber")) out += Leaf(false,
            "FML initializes @EventBusSubscriber class ${type.nameAsString} while mods load (AutomaticEventSubscriber: Class.forName(name, true, loader))")
        if (type.isAnnotationPresent("Mod")) out += Leaf(false, "FML loads the @Mod class ${type.nameAsString} while mods load")
        fun outside(node: Node): Boolean {
            var parent = node.parentNode.orElse(null)
            while (parent != null) {
                if (parent is TypeDeclaration<*> && !(parent is ClassOrInterfaceDeclaration && parent.isLocalClassDeclaration)) return parent !== type
                parent = parent.parentNode.orElse(null)
            }
            return true
        }
        for (method in type.methods.filter { it.isStatic }) {
            root(method)?.let { out += it }
            val signature = signature(method)
            for (call in callIndex[method.nameAsString].orEmpty()) {
                if (!outside(call)) continue
                val target = resolve(call)?.let { runCatching { it.qualifiedSignature }.getOrNull() }
                if (target == null && callMayTarget(call, method)) out += Leaf(false, "unresolved call `$call` (${where(call)}) may initialize ${type.nameAsString}")
                else if (target != null && target == signature) out += Site(call, "static call at ${where(call)}")
            }
            for (reference in referenceIndex[method.nameAsString].orEmpty()) {
                if (outside(reference) && referencedBodies(reference).any { it === method }) out += Then(InFunction(reference), "static method reference at ${where(reference)}")
            }
        }
        val fields = type.fields.filter { it.isStatic || type is ClassOrInterfaceDeclaration && type.isInterface }
        for (field in fields) for (variable in field.variables) {
            if (constantVariable(field, variable)) continue
            for (reference in nameIndex[variable.nameAsString].orEmpty()) {
                if (!outside(reference)) continue
                val resolved = resolveField(reference) ?: continue
                if (runCatching { resolved.declaringType().qualifiedName }.getOrNull() == name) out += Site(reference, "static field use at ${where(reference)}")
            }
        }
        if (type is EnumDeclaration) for (constant in type.entries) for (reference in nameIndex[constant.nameAsString].orEmpty()) {
            if (!outside(reference)) continue
            val resolved = runCatching { (reference as? NameExpr)?.resolve() ?: (reference as FieldAccessExpr).resolve() }.getOrNull()
            if (resolved != null && runCatching { resolved.type.asReferenceType().qualifiedName }.getOrNull() == name) out += Site(reference, "enum constant use at ${where(reference)}")
        }
        // The implicit static methods of an enum (JLS 8.9.3) initialize it like any static method call (JLS 12.4.1).
        if (type is EnumDeclaration) for ((implicit, arity) in listOf("values" to 0, "valueOf" to 1)) {
            for (call in callIndex[implicit].orEmpty()) {
                if (!outside(call) || call.arguments.size != arity) continue
                val owner = resolve(call)?.let { runCatching { it.declaringType().qualifiedName }.getOrNull() }
                if (owner == name) out += Site(call, "implicit $implicit call at ${where(call)}")
                else if (owner == null && call.scope.map { it.toString().substringAfterLast('.') == type.nameAsString }.orElse(true)) {
                    out += Leaf(false, "unresolved call `$call` (${where(call)}) may initialize ${type.nameAsString}")
                }
            }
            for (reference in referenceIndex[implicit].orEmpty()) {
                val scope = (reference.scope as? TypeExpr)?.let { runCatching { it.type.resolve().asReferenceType().qualifiedName }.getOrNull() }
                if (scope == name && outside(reference)) out += Then(InFunction(reference), "implicit $implicit reference at ${where(reference)}")
            }
        }
        for (creation in creationIndex[type.nameAsString].orEmpty()) {
            if (outside(creation) && createdType(creation) == name) out += Site(creation, "created at ${where(creation)}")
        }
        for (reference in referenceIndex["new"].orEmpty()) {
            val scope = (reference.scope as? TypeExpr)?.let { runCatching { it.type.resolve().asReferenceType().qualifiedName }.getOrNull() }
            if (scope == name && outside(reference)) out += Then(InFunction(reference), "constructor reference at ${where(reference)}")
        }
        for (sub in subclasses[name].orEmpty()) out += Then(InClassInit(sub), "subclass ${sub.nameAsString} initializes it first")
        for (call in callIndex["forName"].orEmpty()) {
            if ((call.arguments.firstOrNull() as? StringLiteralExpr)?.value == name) out += Site(call, "Class.forName at ${where(call)}")
        }
        if (out.isEmpty()) out += Leaf(false, "nothing in the project initializes ${type.nameAsString}, so its initialization time is unknown")
        return out
    }

    /** JLS 4.12.4: a final primitive or String variable initialized with a constant expression; using it initializes nothing. */
    private fun constantVariable(field: FieldDeclaration, variable: VariableDeclarator): Boolean {
        val owner = ownerOf(field)
        val final = field.isFinal || owner is ClassOrInterfaceDeclaration && owner.isInterface
        if (!final) return false
        val primitiveOrString = variable.type.isPrimitiveType || variable.type.asString() in setOf("String", "java.lang.String")
        val initializer = variable.initializer.orElse(null) ?: return false
        return primitiveOrString && initializer.findAll(Node::class.java).all { it is LiteralExpr || it is BinaryExpr || it is UnaryExpr || it is EnclosedExpr || it is NameExpr || it is FieldAccessExpr || it == initializer || it is com.github.javaparser.ast.expr.SimpleName } &&
            initializer.findAll(NameExpr::class.java).none { name -> resolveField(name)?.let { !it.isStatic } ?: true }
    }

    private fun functionPredecessors(function: Expression): List<Pred> {
        val held = use(function)
        val parent = held.parentNode.orElse(null)
        return when {
            discarded(held) -> emptyList()
            parent is MethodCallExpr && parent.scope.orElse(null) === held -> listOf(Site(parent, "invoked at ${where(parent)}"))
            parent is MethodCallExpr && parent.arguments.any { it === held } -> {
                val index = parent.arguments.indexOfFirst { it === held }
                val method = resolve(parent) ?: return listOf(Leaf(false, "unresolved call `$parent` (${where(parent)}) receives the function"))
                val declaration = mine(method)
                if (declaration != null) (listOf(declaration) + projectOverrides(declaration)).flatMap { callee ->
                    parameterPredecessors(callee, index).map { during(it, callee, parent) }
                }
                else when (val sink = librarySink(method, index)) {
                    Sink.Immediate -> listOf(Site(parent, "run by `${method.name}` at ${where(parent)}"))
                    Sink.Wrapper -> listOf(Then(InFunction(parent), "wrapped at ${where(parent)}"))
                    // A library cannot run a function before it receives it: an unclassified sink runs it no earlier than this call.
                    is Sink.Leaf -> if (sink.unclassified) listOf(Site(parent, "${sink.reason}, which runs it no earlier than this call (${where(parent)})"))
                        else listOf(Leaf(sink.post, "${sink.reason} (${where(parent)})"))
                }
            }
            parent is ObjectCreationExpr && parent.arguments.any { it === held } -> {
                val index = parent.arguments.indexOfFirst { it === held }
                val constructor = resolveConstructor(parent)?.let { mine(it) }
                    ?: return libraryConstructorSink(parent, index)
                    ?: listOf(Leaf(false, "library constructor `new ${parent.type}` (${where(parent)}) receives the function"))
                parameterPredecessors(constructor, index).map { during(it, constructor, parent) }
            }
            parent is ExplicitConstructorInvocationStmt && parent.arguments.any { it === held } -> {
                val constructor = resolveConstructor(parent)?.let { mine(it) }
                    ?: return listOf(Leaf(false, "library constructor (${where(parent)}) receives the function"))
                parameterPredecessors(constructor, parent.arguments.indexOfFirst { it === held })
            }
            parent is VariableDeclarator && parent.parentNode.orElse(null) is FieldDeclaration -> fieldFunctionPredecessors(parent)
            parent is VariableDeclarator -> localFunctionPredecessors(parent)
            parent is AssignExpr && parent.value === held -> {
                val target = resolveField(parent.target)?.let { mine(it) }
                    ?: return listOf(Leaf(false, "function assigned to `${parent.target}` (${where(parent)})"))
                fieldFunctionPredecessors(target)
            }
            // A lambda or method reference cannot run before it is evaluated: where its flow is not followed further, it runs no
            // earlier than the context that creates it.
            parent is ReturnStmt -> listOf(created(function) ?: Leaf(false, "function returned at ${where(parent)}"))
            else -> listOf(created(function) ?: Leaf(false, "function used as ${parent?.javaClass?.simpleName} at ${where(held)}"))
        }
    }

    /**
     * [pred], a use of a parameter of [callee] that [call] passed the function to: an invocation written directly in [callee]'s
     * own body (not in a lambda, local or anonymous class of it) runs during the activation [call] created, whose parameter
     * holds this function (JLS 15.12.4), so that call is its only predecessor rather than every caller of [callee].
     */
    private fun during(pred: Pred, callee: CallableDeclaration<*>, call: Node): Pred {
        if (pred !is Site) return pred
        val direct = when (val exec = contextOf(pred.node)) {
            is InMethod -> exec.method === callee
            is InConstruction -> exec.anonymous == null && exec.constructor === callee
            else -> false
        }
        return if (direct) Site(call, "${pred.what}, during the call at ${where(call)}") else pred
    }

    private fun created(function: Expression): Pred? =
        if (function is LambdaExpr || function is MethodReferenceExpr) Site(function, "function created at ${where(function)}, which runs no earlier than its creation") else null

    /**
     * Predecessors of a function given to the library constructor [creation] at [index], or null when it is unclassified. A menu
     * constructor given to SimpleMenuProvider (lead decision, datagen round 6) runs only when that provider's createMenu runs
     * ([SIMPLE_MENU_PROVIDER_EVIDENCE]): on the platform only from ServerPlayer#openMenu, for a player of a level. Each project
     * call that may dispatch to a library MenuProvider's createMenu (or that does not resolve) is a predecessor of its own.
     */
    private fun libraryConstructorSink(creation: ObjectCreationExpr, index: Int): List<Pred>? {
        if (createdType(creation) != SIMPLE_MENU_PROVIDER || index != 0 || creation.arguments.size != 2) return null
        if (entryNotes.add(SIMPLE_MENU_PROVIDER)) proofs += "A menu constructor given to SimpleMenuProvider runs only from its createMenu: $SIMPLE_MENU_PROVIDER_EVIDENCE"
        val out = mutableListOf<Pred>(Leaf(true, "a menu constructor given to `new SimpleMenuProvider` (${where(creation)}): $SIMPLE_MENU_PROVIDER_EVIDENCE"))
        for (call in callIndex["createMenu"].orEmpty()) {
            if (call.arguments.size != 3) continue
            val owner = resolve(call)?.let { runCatching { it.declaringType().qualifiedName }.getOrNull() }
            if (owner == null || owner in MENU_PROVIDER_TYPES) out += Site(call, "project call of createMenu at ${where(call)}, which may run a SimpleMenuProvider's menu constructor")
        }
        // A project `x::createMenu` on a library-typed (or unresolved) receiver runs its createMenu whenever that function runs; a
        // project type's own createMenu is project code, whose calls of a provider's createMenu are counted above.
        for (reference in referenceIndex["createMenu"].orEmpty()) {
            val receiver = runCatching {
                when (val scope = reference.scope) {
                    is TypeExpr -> scope.type.resolve().asReferenceType().qualifiedName
                    else -> Neo2612Resolution.type(scope, types).asReferenceType().qualifiedName
                }
            }.getOrNull()
            if (receiver != null && receiver in typeIndex) continue
            out += Then(InFunction(reference), "project method reference ${reference} at ${where(reference)}, which may run a SimpleMenuProvider's menu constructor")
        }
        return out
    }

    private fun parameterPredecessors(callable: CallableDeclaration<*>, index: Int): List<Pred> {
        val parameter = callable.parameters.getOrNull(index) ?: return listOf(Leaf(false, "variable-arity argument of ${callable.nameAsString}"))
        if (parameter.isVarArgs) return listOf(Leaf(false, "variable-arity argument of ${callable.nameAsString} (${where(callable)})"))
        val body: Node = when (callable) {
            is MethodDeclaration -> callable.body.orElse(null) ?: return listOf(Leaf(false, "abstract ${callable.nameAsString} (${where(callable)}) receives the function"))
            is ConstructorDeclaration -> callable.body
            else -> return listOf(Leaf(false, "${callable.nameAsString} receives the function"))
        }
        val name = parameter.nameAsString
        if (body.findAll(com.github.javaparser.ast.body.Parameter::class.java).any { it.nameAsString == name } ||
            body.findAll(VariableDeclarator::class.java).any { it.nameAsString == name }) {
            return listOf(Leaf(false, "parameter $name of ${callable.nameAsString} (${where(callable)}) is shadowed"))
        }
        return body.findAll(NameExpr::class.java).filter { it.nameAsString == name }.flatMap { valueUse(it) }
    }

    /** How a use [reference] of a function value runs it. */
    private fun valueUse(reference: Expression): List<Pred> {
        val held = use(reference)
        val parent = held.parentNode.orElse(null)
        return when {
            parent is AssignExpr && parent.target === held -> emptyList()
            // `Objects.requireNonNull(f);` returns f to a statement that drops it: this use runs nothing.
            discarded(held) -> emptyList()
            parent is MethodCallExpr && parent.scope.orElse(null) === held -> listOf(Site(parent, "invoked at ${where(parent)}"))
            parent is MethodCallExpr || parent is ObjectCreationExpr || parent is ExplicitConstructorInvocationStmt ||
                parent is AssignExpr || parent is VariableDeclarator || parent is ReturnStmt -> listOf(Then(InFunction(held), "passed on at ${where(held)}"))
            parent is BinaryExpr && (parent.operator == BinaryExpr.Operator.EQUALS || parent.operator == BinaryExpr.Operator.NOT_EQUALS) -> emptyList()
            else -> listOf(Leaf(false, "function value used as ${parent?.javaClass?.simpleName} at ${where(held)}"))
        }
    }

    private fun fieldFunctionPredecessors(variable: VariableDeclarator): List<Pred> {
        val field = variable.parentNode.orElse(null) as? FieldDeclaration ?: return listOf(Leaf(false, "unknown field ${variable.nameAsString}"))
        val owner = ownerOf(field)?.fullyQualifiedName?.orElse(null) ?: return listOf(Leaf(false, "field of a local type"))
        val out = mutableListOf<Pred>()
        for (reference in nameIndex[variable.nameAsString].orEmpty()) {
            val resolved = resolveField(reference) ?: continue
            if (runCatching { resolved.declaringType().qualifiedName }.getOrNull() != owner) continue
            out += valueUse(reference)
        }
        return out
    }

    private fun localFunctionPredecessors(variable: VariableDeclarator): List<Pred> {
        val block = variable.findAncestor(com.github.javaparser.ast.stmt.BlockStmt::class.java).orElse(null)
            ?: return listOf(Leaf(false, "local ${variable.nameAsString} outside a block"))
        return block.findAll(NameExpr::class.java).filter { it.nameAsString == variable.nameAsString }.flatMap { valueUse(it) }
    }

    // ---- Roots ----------------------------------------------------------------------------------------------------------

    private fun root(method: MethodDeclaration): Pred? {
        if (method.isAnnotationPresent("SubscribeEvent")) return eventRoot(method)
        if (annotated(method, LUA_FUNCTION)) return Leaf(true, "CC:Tweaked Lua function ${method.nameAsString} ($LUA_FUNCTION_EVIDENCE)")
        val owner = when (val parent = method.parentNode.orElse(null)) {
            is TypeDeclaration<*> -> resolvedType(parent)
            else -> null
        }
        if (owner != null && subtypeOf(owner, JEI_PLUGIN) && method.nameAsString in JEI_START && !method.isStatic) {
            return Leaf(true, "JEI start callback (JeiStarter#start runs it after the client bound its registries)")
        }
        val platform = overridden(method).filter { !projectDeclared(it) }
        if (platform.isEmpty()) return null
        val names = platform.mapNotNull { runCatching { it.declaringType().qualifiedName + "." + it.name }.getOrNull() }
        val anonymousBase = (method.parentNode.orElse(null) as? ObjectCreationExpr)?.let { runCatching { it.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull() }
        val self = owner ?: anonymousBase
        if (subtypeOf(self, ENTITY) && platform.any { declared -> runCatching { subtypeOf(declared.declaringType(), ENTITY) || ENTITY_INTERFACES.any { subtypeOf(declared.declaringType(), it) } }.getOrDefault(false) }) {
            return Leaf(true, "entity callback ${names.first()} (entities exist only in a level)")
        }
        if (subtypeOf(self, GOAL)) return Leaf(true, "AI goal callback ${names.first()} (goals run from Mob#serverAiStep)")
        if (subtypeOf(self, MENU) || subtypeOf(self, CONTAINER_SCREEN)) return Leaf(true, "container callback ${names.first()} (menus belong to a player in a level)")
        names.firstNotNullOfOrNull { RENDER_CALLBACKS[it] }?.let { return Leaf(true, "${names.first()}: $it") }
        names.firstOrNull { it in IN_WORLD_CALLBACKS }?.let { return Leaf(true, "$it: ${IN_WORLD_CALLBACKS.getValue(it)}") }
        platform.firstNotNullOfOrNull { nonEmptyStackCallback(method, it) }?.let { return it }
        if (ATTACHMENT_READ in names) {
            val type = method.parentNode.orElse(null) as? TypeDeclaration<*>
            type?.let { attachmentValue(it) }?.let { return Leaf(true, "$ATTACHMENT_READ of ${type.nameAsString}: $it") }
        }
        val levelParameter = method.parameters.any { parameter -> runCatching { parameter.type.resolve().asReferenceType().qualifiedName }.getOrNull() in LEVELS }
        if (levelParameter && names.none { it in NULLABLE_LEVEL_CALLBACKS }) {
            return Leaf(true, "platform callback ${names.first()} receives a Level (none exists before binding)")
        }
        // Any other platform callback runs on an existing instance: binding never reverts, so it runs after binding when
        // every construction of the instance (of this class or a subclass, or this anonymous object) does.
        (method.parentNode.orElse(null) as? ObjectCreationExpr)?.let { return Site(it, "platform callback ${names.first()} of an anonymous instance created at ${where(it)}") }
        val type = method.parentNode.orElse(null) as? TypeDeclaration<*>
        if (type != null && type.fullyQualifiedName.isPresent) return Then(InConstruction(type, null, null), "platform callback ${names.first()} runs on an instance of ${type.nameAsString}")
        return Leaf(false, "platform callback ${names.first()} (${where(method)}) is not a classified binding context")
    }

    /**
     * A platform callback [declared] that its platform callers run only for an ItemStack they found non-empty (lead decision 1):
     * in 26.1.2 a non-empty stack cannot exist before item components are bound ([NON_EMPTY_STACK_PREMISE]), so such a callback
     * runs after binding. The override must take that stack at the recorded position; project calls of it are separate
     * predecessors of [methodPredecessors], each proven on its own, so a project path passing an empty stack stays unproven.
     */
    private fun nonEmptyStackCallback(method: MethodDeclaration, declared: ResolvedMethodDeclaration): Leaf? {
        val name = runCatching { declared.declaringType().qualifiedName + "." + declared.name }.getOrNull() ?: return null
        val callback = NON_EMPTY_STACK_CALLBACKS[name] ?: return null
        if (declared.numberOfParams != callback.arity || method.parameters.size != callback.arity) return null
        val declaredStack = runCatching { declared.getParam(callback.stack).type }.getOrNull()
        val overrideStack = runCatching { method.getParameter(callback.stack).type.resolve() }.getOrNull()
        if (!isStack(declaredStack) || !isStack(overrideStack) || declaredStack!!.isArray || overrideStack!!.isArray) return null
        return Leaf(true, "$name receives a stack its platform caller found non-empty (parameter ${callback.stack + 1}): ${callback.evidence}; $NON_EMPTY_STACK_PREMISE")
    }

    /** Whether [node] carries the annotation [qualified]: resolved, else named by its single-type import or written qualified. */
    private fun annotated(node: com.github.javaparser.ast.nodeTypes.NodeWithAnnotations<*>, qualified: String): Boolean = node.annotations.any { annotation ->
        runCatching { annotation.resolve().qualifiedName }.getOrNull()?.let { return@any it == qualified }
        val simple = qualified.substringAfterLast('.')
        annotation.nameAsString == qualified || annotation.nameAsString == simple && annotation.findCompilationUnit().map { unit ->
            unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == qualified }
        }.orElse(false)
    }

    /**
     * Null unless [type]'s instances are only attachment values: every construction of it in the project is the default value
     * factory given to NeoForge `AttachmentType.serializable` (a constructor reference, or a lambda whose body is the creation),
     * so the platform deserializes them only through the attachment reader; then why the reader runs in a level.
     */
    private fun attachmentValue(type: TypeDeclaration<*>): String? {
        val name = type.fullyQualifiedName.orElse(null) ?: return null
        val creations = creationIndex[type.nameAsString].orEmpty().filter { createdType(it) == name }
        val references = referenceIndex["new"].orEmpty().filter { reference ->
            (reference.scope as? TypeExpr)?.let { runCatching { it.type.resolve().asReferenceType().qualifiedName }.getOrNull() } == name
        }
        if (creations.isEmpty() && references.isEmpty()) return null
        fun factory(function: Expression): Boolean {
            val held = use(function)
            val call = held.parentNode.orElse(null) as? MethodCallExpr ?: return false
            if (call.nameAsString != "serializable" || call.arguments.size != 1 || call.getArgument(0) !== held) return false
            val owner = resolve(call)?.let { runCatching { it.declaringType().qualifiedName }.getOrNull() }
                ?: (call.scope.orElse(null) as? NameExpr)?.takeIf { scope -> scope.nameAsString == "AttachmentType" && scope.findCompilationUnit().map { unit ->
                    unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == ATTACHMENT_TYPE } }.orElse(false) }?.let { ATTACHMENT_TYPE }
                ?: (call.scope.orElse(null) as? FieldAccessExpr)?.toString()
            return owner == ATTACHMENT_TYPE
        }
        val all = references.all { factory(it) } && creations.all { creation ->
            val lambda = creation.parentNode.orElse(null) as? LambdaExpr
                ?: (creation.parentNode.orElse(null) as? ExpressionStmt)?.parentNode?.orElse(null) as? LambdaExpr
            lambda != null && lambda.expressionBody.map { it === creation }.orElse(false) && factory(lambda)
        }
        return if (all) ATTACHMENT_EVIDENCE else null
    }

    private fun eventRoot(method: MethodDeclaration): Pred {
        val event = method.parameters.firstOrNull()?.let { parameter -> runCatching { parameter.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull() }
            ?: return Leaf(false, "event handler ${method.nameAsString} (${where(method)}) has an unresolved event type")
        if (subtypeOf(event, "net.neoforged.fml.event.IModBusEvent")) return Leaf(false, "mod-bus event ${event.name} (${where(method)}), dispatched while mods load")
        POST_EVENTS.entries.firstOrNull { subtypeOf(event, it.key) }?.let { return Leaf(true, "game-bus event ${event.name}: ${it.value}") }
        return Leaf(false, "game-bus event ${event.name} (${where(method)}) is not a classified binding context")
    }

    // ---- Proof search ---------------------------------------------------------------------------------------------------

    private val provenAfterBinding = HashSet<String>()
    private val provenInWorld = HashSet<String>()

    /** Null when every path to [node] runs after binding, else the first path that does not. */
    private fun afterBinding(node: Node, allowUncalled: Boolean = true): String? {
        val start = contextOf(node) ?: return "${where(node)} is in no classified context"
        return afterBinding(start, allowUncalled)
    }

    private fun afterBinding(start: Exec, allowUncalled: Boolean = true): String? {
        val proven = if (allowUncalled) provenAfterBinding else provenInWorld
        val visited = HashSet<String>()
        var steps = 0
        fun search(exec: Exec, path: List<String>): String? {
            val id = execKey(exec)
            if (id in proven || !visited.add(id)) return null
            if (++steps > STEP_BUDGET) return (path + "proof budget of $STEP_BUDGET contexts exhausted").joinToString(" <- ")
            val here = path + describe(exec)
            for (pred in predecessors(exec, allowUncalled)) {
                when (pred) {
                    is Leaf -> if (!pred.post) return (here + pred.reason).joinToString(" <- ")
                    is Site -> {
                        val next = contextOf(pred.node) ?: return (here + "${pred.what}: no classified context").joinToString(" <- ")
                        search(next, here + pred.what)?.let { return it }
                    }
                    is Then -> search(pred.exec, here + pred.what)?.let { return it }
                }
            }
            return null
        }
        val failure = search(start, emptyList())
        if (failure == null) proven += visited
        // MODPORTER_DEBUG_EARLY_STACKS=full keeps whole chains in diagnostics of partial ports.
        if (System.getenv("MODPORTER_DEBUG_EARLY_STACKS") == "full") return failure
        return failure?.let { chain -> chain.split(" <- ").let { if (it.size > 14) (it.take(5) + "..." + it.takeLast(8)).joinToString(" <- ") else chain } }
    }

    // ---- Analysis -------------------------------------------------------------------------------------------------------

    fun analyze() = Neo2612Resolution.memoized { analyzeTypes() }

    /** Null when every path to [node] provably runs after item components are bound, else the first path that may not. */
    fun afterBindingOf(node: Node): String? = Neo2612Resolution.memoized { afterBinding(node, allowUncalled = true) }

    /** Null when every path to [node] provably runs in a loaded/bound runtime world (excluding uncalled third-party assumptions). */
    fun inWorldOf(node: Node): String? = Neo2612Resolution.memoized { afterBinding(node, allowUncalled = false) }

    private fun analyzeTypes() {
        for (type in typeIndex.values) {
            if (type is com.github.javaparser.ast.body.AnnotationDeclaration) continue
            val constructions = try { classConstructions(type) } catch (failure: RuntimeException) {
                failures += "${type.nameAsString} (${where(type)}): cannot scan its initialization: ${failure.message}"
                continue
            }
            if (constructions.isEmpty()) continue
            try { site(type, constructions) } catch (failure: RuntimeException) {
                failures += "${type.nameAsString} (${where(type)}) constructs an ItemStack while it initializes, and the analysis failed: ${failure.javaClass.simpleName}: ${failure.message}"
            }
        }
    }

    private fun classConstructions(type: TypeDeclaration<*>): List<Construction> {
        val found = mutableListOf<Construction>()
        val interfaceType = type is ClassOrInterfaceDeclaration && type.isInterface
        for (member in type.members) when (member) {
            is FieldDeclaration -> if (member.isStatic || interfaceType) for (variable in member.variables) {
                val initializer = variable.initializer.orElse(null) ?: continue
                found += Scanner(variable).also { it.walk(initializer, "${type.nameAsString}.${variable.nameAsString}") }.found
            }
            is InitializerDeclaration -> if (member.isStatic) found += Scanner(null).also { it.walk(member.body, "${type.nameAsString} static initializer") }.found
            else -> {}
        }
        if (type is EnumDeclaration && type.entries.isNotEmpty()) {
            val scanner = Scanner(null)
            for (constant in type.entries) {
                constant.arguments.forEach { scanner.walk(it, "${type.nameAsString}.${constant.nameAsString}") }
                constant.classBody.forEach { member -> if (member is FieldDeclaration && !member.isStatic) member.variables.forEach { v -> v.initializer.ifPresent { scanner.walk(it, "${type.nameAsString}.${constant.nameAsString}") } } }
            }
            scanner.instanceInitialization(type, null, "${type.nameAsString} constants")
            found += scanner.found
        }
        return found
    }

    private fun site(type: TypeDeclaration<*>, constructions: List<Construction>) {
        val first = constructions.first()
        val shown = "`${first.node.toString().take(80)}` (${where(first.node)}${if (first.via.contains("->")) ", via ${first.via}" else ""})"
        currentSite = "${type.nameAsString} (${where(type)}, $shown)"
        val trigger = afterBinding(InClassInit(type))
        if (trigger == null) {
            proofs += "${type.nameAsString} (${where(type)}) constructs ItemStacks while it initializes ($shown); every trigger of its initialization runs after item components are bound, so the construction needs no transport"
            return
        }
        unreachable(type)?.let { proof ->
            proofs += "${type.nameAsString} (${where(type)}) constructs ItemStacks while it initializes ($shown), but $proof, so no construction can happen before item components are bound; no transport"
            return
        }
        val reasons = mutableListOf<String>()
        val fields = constructions.map { it.field }
        val outside = constructions.filter { it.field == null }
        val instance = if (outside.isEmpty()) emptyList() else enumInstanceTransport(type, outside, reasons).orEmpty()
        val lazy = fields.filterNotNull().distinctBy { key(it) }
        val reads = LinkedHashMap<String, List<Expression>>()
        for (variable in lazy) {
            val field = variable.parentNode.orElse(null) as FieldDeclaration
            if (!field.isStatic && !(type is ClassOrInterfaceDeclaration && type.isInterface)) { reasons += "${variable.nameAsString} is not static"; continue }
            if (!field.isFinal && !(type is ClassOrInterfaceDeclaration && type.isInterface)) { reasons += "${variable.nameAsString} is not final"; continue }
            if (field.variables.size != 1) { reasons += "${variable.nameAsString} shares its declaration"; continue }
            val dependence = timingDependence(variable.initializer.get())
            if (dependence != null) { reasons += "the initializer of ${variable.nameAsString} is not timing-pure: $dependence"; continue }
            // A library's consumers read the field in their own code: its new binary type would need their reads rewritten, each
            // with its own proof that it runs after binding, and no library manifest records that yet.
            if (library && (field.isPublic || field.isProtected || type is ClassOrInterfaceDeclaration && type.isInterface) && exported(type)) {
                reasons += "${variable.nameAsString} is a ${if (field.isProtected) "protected" else "public"} field of a library type its consumers can read; " +
                    "memoizing it changes its binary type to Supplier<${variable.type}> for them, and no library manifest records that change for consumer ports"
                continue
            }
            val uses = fieldReads(type, variable)
            for (read in uses) {
                if (afterCreateEnchantingTableLookup(read)) {
                    proofs += "${where(read)} reads the pickaxe only after the display link found an enchanting table in a loaded Level"
                } else {
                    afterBinding(read)?.let { reasons += "${variable.nameAsString} is read before binding may have happened: $it" }
                }
            }
            reads[key(variable)] = uses
        }
        if (reasons.isEmpty()) {
            for (variable in lazy) {
                lazyFields[key(variable)] = "${type.nameAsString}.${variable.nameAsString}"
                reads.getValue(key(variable)).forEach { lazyReads += key(it) }
                val field = variable.parentNode.get() as FieldDeclaration
                proofs += "${type.nameAsString}.${variable.nameAsString} (${where(variable)}) becomes a memoized supplier: its initialization is triggered before item " +
                    "components are bound ($trigger), and each of its ${reads.getValue(key(variable)).size} reads runs after binding" +
                    if ((field.isPublic || field.isProtected) && exported(type)) "; its binary member changes from ${variable.type} to Supplier<${variable.type}> " +
                        "for code outside the project, which only third-party addons of this mod (not a library) could read" else ""
            }
            for (transport in instance) {
                lazyInstanceFields[key(transport.variable)] = "${type.nameAsString}.${transport.variable.nameAsString}"
                transport.values.forEach { lazyValues += key(it) }
                transport.reads.forEach { lazyReads += key(it) }
                proofs += "${type.nameAsString}.${transport.variable.nameAsString} (${where(transport.variable)}) becomes a memoized supplier per enum constant " +
                    "(lead decision, datagen round 7): the constants initialize before item components are bound ($trigger); each constructor assignment " +
                    "wraps its timing-pure value in Suppliers.memoize, so each constant keeps one stack (identity kept), built by the first of the field's " +
                    "${transport.reads.size} reads, all after binding (no data-run path reads it); $ITEM_STACK_CONSTRUCTION_EVIDENCE"
            }
            return
        }
        failures += "${type.nameAsString} (${where(type)}) constructs an ItemStack while it initializes ($shown), but its initialization is not proven to follow " +
            "item component binding: $trigger; no exact transport: ${reasons.distinct().take(3).joinToString("; ")}"
    }

    /** The reviewed display source exits before its pickaxe read unless its Level supplies an enchanting table. */
    private fun afterCreateEnchantingTableLookup(read: Expression): Boolean {
        val root = project ?: return false
        val cost = read.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (cost.nameAsString != "getEnchantmentCost" || cost.arguments.lastOrNull() !== read) return false
        val method = read.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        if (method.nameAsString != "provideLine" || method.parameters.size != 2 || ownerOf(method)?.fullyQualifiedName?.orElse(null) !=
            "com.simibubi.create.content.redstone.displayLink.source.EnchantPowerDisplaySource") return false
        val guard = method.body.orElse(null)?.statements?.firstOrNull() as? IfStmt ?: return false
        if (guard.thenStmt !is ReturnStmt || guard.elseStmt.isPresent) return false
        val negated = guard.condition as? UnaryExpr ?: return false
        if (negated.operator != UnaryExpr.Operator.LOGICAL_COMPLEMENT) return false
        val test = (negated.expression as? EnclosedExpr)?.inner as? InstanceOfExpr ?: return false
        val lookup = test.expression as? MethodCallExpr ?: return false
        return lookup.nameAsString == "getSourceBlockEntity" && lookup.arguments.isEmpty() &&
            lookup.scope.orElse(null)?.toString() == method.getParameter(0).nameAsString &&
            test.type.asString() == "EnchantingTableBlockEntity" && createSnapshot.matches(root)
    }

    /** An enum instance field whose constructor assignments become memoized suppliers ([enumInstanceTransport]). */
    private class InstanceTransport(val variable: VariableDeclarator, val values: List<Expression>, val reads: List<Expression>)

    /**
     * Lead decision (datagen round 7, BTV Memory): the stacks an enum's constructors build into one of its instance fields while
     * the constants initialize become, per field, `Suppliers.memoize(() -> value)` (Guava: evaluated on the first get(), the same
     * object afterwards, thread-safe), and each read `.get()`. Exact when:
     * - every construction outside a static field initializer is (inside) the whole value of a top-level `this.f = value` or
     *   `f = value` statement of a constructor of the enum itself, for a private final instance field `f` of the enum declared
     *   alone without initializer, and every assignment of `f` in the project is such a statement: each constant then holds one
     *   supplier, and the field keeps its identity (one stack per constant, created by the first read instead of the constructor);
     * - each value is timing-pure ([timingDependence]) over the constructor's never-assigned parameters (which the lambda
     *   captures) and names no `this`;
     * - every read of the field provably runs after item component binding ([afterBinding]); a path that may run before it (a
     *   data run reading the stack) fails closed;
     * - the deferred construction has no effect but the new stack: [ITEM_STACK_CONSTRUCTION_EVIDENCE], no project class declares
     *   asItem() or builtInRegistryHolder() (the constructor's only virtual calls), and the project registers no
     *   ModifyDefaultComponentsEvent listener (1.21.1 copied the item's default components at the construction; 26.1.2 reads the
     *   bound ones at the first read).
     * Null, with the reason in [reasons], when any condition fails.
     */
    private fun enumInstanceTransport(type: TypeDeclaration<*>, outside: List<Construction>, reasons: MutableList<String>): List<InstanceTransport>? {
        if (type !is EnumDeclaration) { reasons += "a construction is outside a static field initializer"; return null }
        fun refuse(why: String): List<InstanceTransport>? { reasons += "a construction is outside a static field initializer, and $why"; return null }
        val owner = type.fullyQualifiedName.orElse(null) ?: return refuse("${type.nameAsString} has no qualified name")
        val fields = LinkedHashMap<String, VariableDeclarator>()
        for (construction in outside) {
            val node = construction.node
            val constructor = node.findAncestor(ConstructorDeclaration::class.java).orElse(null)?.takeIf { it.parentNode.orElse(null) === type }
                ?: return refuse("`$node` (${where(node)}) is not in a constructor of the enum ${type.nameAsString}")
            val statement = node.findAncestor(ExpressionStmt::class.java).orElse(null)?.takeIf { it.parentNode.orElse(null) === constructor.body }
                ?: return refuse("`$node` (${where(node)}) is not in a top-level statement of its constructor")
            val assignment = statement.expression as? AssignExpr
            if (assignment == null || assignment.operator != AssignExpr.Operator.ASSIGN || !(assignment.value === node || assignment.value.isAncestorOf(node))) {
                return refuse("`$node` (${where(node)}) is not the value of a field assignment")
            }
            val variable = instanceField(assignment.target, owner)
                ?: return refuse("`${assignment.target}` (${where(assignment)}) is no instance field of ${type.nameAsString}")
            val declaration = variable.parentNode.orElse(null) as? FieldDeclaration
            if (declaration == null || declaration.parentNode.orElse(null) !== type || declaration.isStatic || !declaration.isFinal || !declaration.isPrivate ||
                declaration.variables.size != 1 || variable.initializer.isPresent) {
                return refuse("${variable.nameAsString} is not a private final instance field of ${type.nameAsString} declared alone without initializer")
            }
            fields[key(variable)] = variable
        }
        // The deferred construction's own effects: its virtual calls and the default components it copies.
        for (unit in units) {
            unit.findAll(MethodDeclaration::class.java).firstOrNull { it.parameters.isEmpty() && it.nameAsString in setOf("asItem", "builtInRegistryHolder") }?.let {
                return refuse("${it.nameAsString}() (${where(it)}) is declared in the project, and the deferred ItemStack constructor calls it")
            }
            unit.findAll(com.github.javaparser.ast.body.Parameter::class.java).firstOrNull { it.type.asString().substringAfterLast('.') == "ModifyDefaultComponentsEvent" }
                ?.let { return refuse("the project modifies item default components (${where(it)}), which 1.21.1 copied at the construction") }
        }
        val transports = mutableListOf<InstanceTransport>()
        for (variable in fields.values) {
            val values = mutableListOf<Expression>()
            for (assignment in units.flatMap { it.findAll(AssignExpr::class.java) }) {
                val target = instanceField(assignment.target, owner) ?: continue
                if (key(target) != key(variable)) continue
                val statement = assignment.parentNode.orElse(null) as? ExpressionStmt
                val constructor = statement?.parentNode?.orElse(null)?.parentNode?.orElse(null) as? ConstructorDeclaration
                if (assignment.operator != AssignExpr.Operator.ASSIGN || constructor == null || constructor.parentNode.orElse(null) !== type ||
                    statement.parentNode.orElse(null) !== constructor.body) {
                    return refuse("${variable.nameAsString} is assigned at ${where(assignment)} outside a top-level constructor statement")
                }
                val assigned = constructor.body.findAll(AssignExpr::class.java).mapNotNull { (it.target as? NameExpr)?.nameAsString }.toSet() +
                    constructor.body.findAll(UnaryExpr::class.java).mapNotNull { (it.expression as? NameExpr)?.nameAsString }
                val parameters = constructor.parameters.map { it.nameAsString }.filter { it !in assigned }.toSet()
                if (assignment.value is ThisExpr || assignment.value.findAll(ThisExpr::class.java).isNotEmpty()) {
                    return refuse("the value of ${variable.nameAsString} at ${where(assignment)} names `this`")
                }
                timingDependence(assignment.value, parameters)?.let { return refuse("the value of ${variable.nameAsString} at ${where(assignment)} is not timing-pure: $it") }
                values += assignment.value
            }
            val reads = nameIndex[variable.nameAsString].orEmpty().filter { reference ->
                if (reference.parentNode.orElse(null).let { it is AssignExpr && it.target === reference }) return@filter false
                val field = resolveField(reference) ?: return@filter false
                !field.isStatic && runCatching { field.declaringType().qualifiedName }.getOrNull() == owner && field.name == variable.nameAsString
            }
            for (read in reads) afterBinding(read)?.let { return refuse("${variable.nameAsString} is read before binding may have happened: $it") }
            transports += InstanceTransport(variable, values, reads)
        }
        return transports
    }

    /** The instance field of [owner] that `this.f` or `f` names, as declared in the project. */
    private fun instanceField(target: Expression, owner: String): VariableDeclarator? {
        if (!(target is NameExpr || target is FieldAccessExpr && target.scope is ThisExpr)) return null
        val field = resolveField(target) ?: return null
        if (field.isStatic || runCatching { field.declaringType().qualifiedName }.getOrNull() != owner) return null
        return mine(field)
    }

    /** Every type enclosing [type], and [type] itself, is visible outside its package (public, or a member of an interface). */
    private fun exported(type: TypeDeclaration<*>): Boolean {
        var node: Node? = type
        while (node != null) {
            if (node is ObjectCreationExpr) return false
            if (node is TypeDeclaration<*>) {
                val parent = node.parentNode.orElse(null)
                if (node is ClassOrInterfaceDeclaration && node.isLocalClassDeclaration) return false
                if (!node.isPublic && !(parent is ClassOrInterfaceDeclaration && parent.isInterface)) return false
            }
            node = node.parentNode.orElse(null)
        }
        return true
    }

    /**
     * Why nothing can initialize [type] (JLS 12.4.1), or null. In a mod (not a library, whose consumers may name its types),
     * initialization needs code that names the type: an expression naming it (a static member, a creation, a class literal,
     * a method reference, the implicit enum `values`/`valueOf`), a subtype, or reflection by its name. So the type qualifies
     * when no project expression outside it names it, no project type extends or implements it, no source string or resource
     * file holds its binary name, and it carries no annotation a loader could scan for.
     */
    private fun unreachable(type: TypeDeclaration<*>): String? {
        if (library) return null
        val name = type.fullyQualifiedName.orElse(null) ?: return null
        val simple = type.nameAsString
        // Only a type the trigger search found no initialization of at all.
        val triggers = initializationPredecessors(type)
        if (triggers.size != 1 || (triggers.single() as? Leaf)?.reason?.startsWith("nothing in the project initializes") != true) return null
        var enclosing: Node? = type
        while (enclosing != null) {
            if (enclosing is TypeDeclaration<*> && enclosing.annotations.isNotEmpty()) return null
            enclosing = enclosing.parentNode.orElse(null)
        }
        fun inside(node: Node): Boolean = generateSequence(node) { it.parentNode.orElse(null) }.any { it === type }
        for (unit in units) {
            val named = unit.findAll(Expression::class.java).any { expression ->
                !inside(expression) && when (expression) {
                    is NameExpr -> expression.nameAsString == simple
                    is FieldAccessExpr -> expression.nameAsString == simple
                    is ObjectCreationExpr -> expression.type.nameAsString == simple
                    is MethodReferenceExpr -> expression.scope.toString().substringBefore('<').substringAfterLast('.') == simple
                    is ClassExpr -> expression.type.asString().substringAfterLast('.') == simple
                    is TypeExpr -> expression.type.asString().substringAfterLast('.').substringBefore('<') == simple
                    is StringLiteralExpr -> expression.value.contains(name) || expression.value.contains(binaryName(type))
                    else -> false
                }
            }
            if (named) return null
            val extended = unit.findAll(ClassOrInterfaceDeclaration::class.java).any { declaration ->
                (declaration.extendedTypes + declaration.implementedTypes).any { it.nameAsString == simple }
            } || unit.findAll(EnumDeclaration::class.java).any { declaration -> declaration.implementedTypes.any { it.nameAsString == simple } } ||
                unit.findAll(RecordDeclaration::class.java).any { declaration -> declaration.implementedTypes.any { it.nameAsString == simple } }
            if (extended) return null
        }
        val resourceNames = setOf(name, binaryName(type))
        for (root in resourceRoots) {
            if (!java.nio.file.Files.isDirectory(root)) continue
            val mentioned = java.nio.file.Files.walk(root).use { files ->
                files.filter { java.nio.file.Files.isRegularFile(it) }.anyMatch { file ->
                    val text = runCatching { String(java.nio.file.Files.readAllBytes(file), Charsets.ISO_8859_1) }.getOrDefault("")
                    resourceNames.any { text.contains(it) } || text.contains(name.replace('.', '/'))
                }
            }
            if (mentioned) return null
        }
        return "nothing in the project initializes it: no project expression outside ${type.nameAsString} names it (no static member, creation, class " +
            "literal or method reference), no project type extends or implements it, no source string or resource file holds its name, and no " +
            "annotation marks it for a loader; this mod is no library, so only a third-party mod naming it could initialize it"
    }

    private fun binaryName(type: TypeDeclaration<*>): String {
        val outer = generateSequence(type.parentNode.orElse(null)) { it.parentNode.orElse(null) }.filterIsInstance<TypeDeclaration<*>>().firstOrNull()
        return if (outer == null) type.fullyQualifiedName.orElse(type.nameAsString) else binaryName(outer) + "$" + type.nameAsString
    }

    /** Reads of the static field [variable] of [type] in the project, outside its own initializer. */
    private fun fieldReads(type: TypeDeclaration<*>, variable: VariableDeclarator): List<Expression> {
        val owner = type.fullyQualifiedName.orElse(null) ?: return emptyList()
        return nameIndex[variable.nameAsString].orEmpty().filter { reference ->
            if (reference is FieldAccessExpr && reference.parentNode.orElse(null).let { it is AssignExpr && it.target === reference }) return@filter false
            val field = resolveField(reference) ?: return@filter false
            runCatching { field.declaringType().qualifiedName }.getOrNull() == owner && field.name == variable.nameAsString &&
                reference.findAncestor(VariableDeclarator::class.java).map { it !== variable }.orElse(true)
        }
    }

    /**
     * Null when evaluating [initializer] later yields the same value as at class initialization, else why not: it may only
     * read literals, static final fields and registry holders (stable after registration), and construct stacks, item
     * particles, chat components, arrays, project records and project value classes ([valueClassDependence]). A fresh
     * container filled by `Util.make` with such values is one too ([freshContainerDependence]). [parameters] are the
     * never-assigned parameters of the value-class constructor being checked, which hold such values themselves.
     */
    private fun timingDependence(initializer: Expression, parameters: Set<String> = emptySet(), seen: MutableSet<String> = HashSet()): String? {
        if (initializer is MethodCallExpr && initializer.nameAsString == "make" && initializer.arguments.size == 2) {
            resolve(initializer)?.takeIf { runCatching { it.declaringType().qualifiedName }.getOrNull() == "net.minecraft.Util" }?.let {
                return freshContainerDependence(initializer, seen)
            }
        }
        for (node in initializer.findAll(Expression::class.java)) {
            when (node) {
                is LiteralExpr, is EnclosedExpr, is CastExpr, is BinaryExpr, is ConditionalExpr, is TypeExpr, is ClassExpr, is ThisExpr,
                is com.github.javaparser.ast.expr.ArrayCreationExpr, is com.github.javaparser.ast.expr.ArrayInitializerExpr -> {}
                is UnaryExpr -> if (node.operator.name.endsWith("INCREMENT") || node.operator.name.endsWith("DECREMENT")) return "`$node` assigns"
                is NameExpr, is FieldAccessExpr -> {
                    if (node is NameExpr && node.nameAsString in parameters) continue
                    // An enum constant is one fixed object from its type's initialization on.
                    if (runCatching { (if (node is NameExpr) node.resolve() else Neo2612Resolution.field(node as FieldAccessExpr, types)).isEnumConstant }.getOrDefault(false)) continue
                    val field = resolveField(node)
                    // An unresolved qualifier names a package or type; the member it qualifies is checked itself.
                    if (field == null && (qualifier(node) || typeName(node))) continue
                    if (field == null || !(field.isStatic && finalField(field))) return "`$node` is not a static final field"
                }
                is ObjectCreationExpr -> {
                    if (node.anonymousClassBody.isPresent) return "`new ${node.type}` declares a class"
                    val created = createdType(node) ?: return "cannot resolve `new ${node.type}`"
                    val record = typeIndex[created] as? RecordDeclaration
                    if (created !in PURE_CONSTRUCTIONS && !(record != null && record.constructors.isEmpty() && record.compactConstructors.isEmpty())) {
                        valueClassDependence(created, seen)?.let { return "`new ${node.type}` is not a known value construction: $it" }
                    }
                }
                is MethodCallExpr -> {
                    val method = resolve(node) ?: return "cannot resolve `$node`"
                    val owner = runCatching { method.declaringType().qualifiedName }.getOrDefault("?")
                    val qualified = "$owner.${method.name}"
                    val holder = method.name == "get" && method.numberOfParams == 0 && node.scope.map { scope ->
                        runCatching { Neo2612Resolution.type(scope, types).asReferenceType().typeDeclaration.orElse(null) }.getOrNull()
                            .let { declaration -> REGISTRY_HOLDERS.any { subtypeOf(declaration, it) } }
                    }.orElse(false)
                    if (!holder && qualified !in PURE_CALLS) return "`$node` (${qualified}) is not a known pure call"
                }
                else -> return "`$node` is not a pure expression"
            }
        }
        return null
    }

    /**
     * Null when `Util.make(container, p -> { p.put(k, v); .. })` builds the same value whenever it runs: the container is a
     * fresh empty JDK or Guava collection, and the function only puts (or adds) timing-pure values into it, using its parameter
     * for nothing else. `Util.make` applies the function to the container and returns it (1.21.1 and 26.1.2 Util#make).
     */
    private fun freshContainerDependence(call: MethodCallExpr, seen: MutableSet<String>): String? {
        val container = call.getArgument(0)
        // The fresh container's kind: a map takes puts, a list or set adds.
        val kind = when (container) {
            is MethodCallExpr -> if (container.arguments.isEmpty()) {
                val owner = resolve(container)?.let { method -> runCatching { method.declaringType().qualifiedName }.getOrNull() }
                    ?: when (val scope = container.scope.orElse(null)) {
                        // An unresolved static factory: the owner its single-type import or qualified name gives.
                        is NameExpr -> container.findCompilationUnit().map { unit ->
                            unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.name.identifier == scope.nameAsString }?.nameAsString
                        }.orElse(null)
                        is FieldAccessExpr -> scope.toString()
                        else -> null
                    }
                FRESH_CONTAINER_FACTORIES["$owner.${container.nameAsString}"]
            } else null
            is ObjectCreationExpr -> if (!container.anonymousClassBody.isPresent &&
                (container.arguments.isEmpty() || createdType(container) == "java.util.EnumMap" && container.arguments.singleOrNull() is ClassExpr)) {
                FRESH_CONTAINERS[createdType(container)]
            } else null
            else -> null
        } ?: return "`$container` is not a fresh empty collection"
        val function = call.getArgument(1) as? LambdaExpr ?: return "`Util.make` fills the container with `${call.getArgument(1)}`, not a lambda"
        if (function.parameters.size != 1) return "the `Util.make` function takes ${function.parameters.size} parameters"
        val name = function.getParameter(0).nameAsString
        val statements = when (val body = function.body) {
            is com.github.javaparser.ast.stmt.BlockStmt -> body.statements.toList()
            else -> listOf(body)
        }
        for (statement in statements) {
            val put = (statement as? ExpressionStmt)?.expression as? MethodCallExpr
                ?: return "the `Util.make` function runs `$statement`, not a put"
            // Util.make passes the container itself to the function, so `p.put`/`p.add` is that JDK collection's own method.
            val arity = if (kind == "map") 2 else 1
            if ((put.scope.orElse(null) as? NameExpr)?.nameAsString != name || put.nameAsString != (if (kind == "map") "put" else "add") || put.arguments.size != arity) {
                return "the `Util.make` function runs `$put`, not a put into its container"
            }
            for (argument in put.arguments) timingDependence(argument, emptySet(), seen)?.let { return it }
        }
        if (function.body.findAll(NameExpr::class.java).count { it.nameAsString == name } != statements.size) return "the `Util.make` function uses its container beyond its puts"
        return null
    }

    /**
     * Null when constructing the project class [created] yields the same object state whenever it runs: a static nested or
     * top-level class extending Object, with no static or instance initializer blocks, constant or absent static fields, timing-pure
     * instance field initializers, and constructors that only delegate (`this(..)`) or assign their own fields from timing-pure
     * expressions over their parameters.
     */
    private fun valueClassDependence(created: String, seen: MutableSet<String>): String? {
        val type = typeIndex[created] as? ClassOrInterfaceDeclaration ?: return "`$created` is no project class"
        if (!seen.add(created)) return null
        if (type.isInterface || type.isAbstract || type.isLocalClassDeclaration) return "${type.nameAsString} is no concrete class"
        val parent = type.parentNode.orElse(null)
        if (parent is TypeDeclaration<*> && !type.isStatic && !(parent is ClassOrInterfaceDeclaration && parent.isInterface)) return "${type.nameAsString} is an inner class"
        if (type.extendedTypes.isNotEmpty()) return "${type.nameAsString} extends ${type.extendedTypes.first()}"
        if (type.implementedTypes.any { implemented -> runCatching { implemented.resolve().asReferenceType().qualifiedName }.getOrNull().let { it == null || it in typeIndex } }) {
            return "${type.nameAsString} implements a project or unresolved interface"
        }
        for (member in type.members) when (member) {
            is InitializerDeclaration -> return "${type.nameAsString} has an initializer block"
            is FieldDeclaration -> for (variable in member.variables) {
                val initializer = variable.initializer.orElse(null) ?: continue
                if (member.isStatic) { if (!constantVariable(member, variable)) return "${type.nameAsString}.${variable.nameAsString} is a static field with an initializer" }
                else timingDependence(initializer, emptySet(), seen)?.let { return it }
            }
            else -> {}
        }
        for (constructor in type.constructors) {
            val parameters = constructor.parameters.map { it.nameAsString }.toSet()
            for (statement in constructor.body.statements) {
                when {
                    statement is ExplicitConstructorInvocationStmt && statement.isThis ->
                        statement.arguments.forEach { argument -> timingDependence(argument, parameters, seen)?.let { return it } }
                    statement is ExpressionStmt && statement.expression is AssignExpr -> {
                        val assignment = statement.expression as AssignExpr
                        val target = assignment.target
                        val own = assignment.operator == AssignExpr.Operator.ASSIGN && (target is FieldAccessExpr && target.scope is ThisExpr || target is NameExpr) &&
                            resolveField(target)?.let { !it.isStatic && runCatching { it.declaringType().qualifiedName }.getOrNull() == created } == true
                        if (!own) return "a ${type.nameAsString} constructor assigns `$target`"
                        timingDependence(assignment.value, parameters, seen)?.let { return it }
                    }
                    else -> return "a ${type.nameAsString} constructor runs `$statement`"
                }
            }
        }
        return null
    }

    private fun finalField(field: ResolvedFieldDeclaration): Boolean {
        mine(field)?.let { variable -> (variable.parentNode.orElse(null) as? FieldDeclaration)?.let { declaration ->
            val owner = ownerOf(declaration)
            return declaration.isFinal || owner is ClassOrInterfaceDeclaration && owner.isInterface
        } }
        (field as? JavaParserFieldDeclaration)?.let { source ->
            val owner = ownerOf(source.wrappedNode)
            return source.wrappedNode.isFinal || owner is ClassOrInterfaceDeclaration && owner.isInterface
        }
        // Library fields: JavaParser's Javassist and reflection models keep the modifiers on their wrapped field only.
        return runCatching {
            val wrapped = field.javaClass.declaredFields.first { it.name == "ctField" || it.type == java.lang.reflect.Field::class.java }
                .also { it.isAccessible = true }.get(field)
            val modifiers = if (wrapped is java.lang.reflect.Field) wrapped.modifiers else wrapped.javaClass.getMethod("getModifiers").invoke(wrapped) as Int
            java.lang.reflect.Modifier.isFinal(modifiers)
        }.getOrDefault(false)
    }

    private fun qualifier(expression: Expression): Boolean = when (val parent = expression.parentNode.orElse(null)) {
        is FieldAccessExpr -> parent.scope === expression
        is MethodCallExpr -> parent.scope.orElse(null) === expression
        else -> false
    }

    private fun typeName(expression: Expression): Boolean = runCatching {
        val text = expression.toString()
        com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory.getContext(expression, types).solveType(text).isSolved
    }.getOrDefault(false)

    // ---- Transport ------------------------------------------------------------------------------------------------------

    /** Rewrites of one printer unit: each lazy field becomes `Supplier<T> = Suppliers.memoize(() -> init)`, each read `.get()`. */
    fun plan(unit: CompilationUnit, reprints: MutableList<Expression>): List<() -> Unit> {
        if (lazyFields.isEmpty() && lazyInstanceFields.isEmpty()) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        // The new expressions wrap nodes other rules may still rewrite; they are reprinted once every rewrite ran (the lexical
        // printer does not observe edits inside a node created by a rule).
        for (variable in unit.findAll(VariableDeclarator::class.java)) {
            if (key(variable) in lazyInstanceFields) {
                actions += {
                    val supplierType = StaticJavaParser.parseClassOrInterfaceType("java.util.function.Supplier<${variable.type}>")
                    val field = variable.parentNode.orElse(null) as? FieldDeclaration
                    if (field != null && field.variables.size == 1 && variable.initializer.isEmpty) {
                        val skeleton = field.clone()
                        skeleton.getVariable(0).setType(supplierType)
                        val freshField = LexicalPreservingPrinter.setup(
                            StaticJavaParser.parseBodyDeclaration(skeleton.toString()).asFieldDeclaration()
                        )
                        check(field.replace(freshField)) { "cannot replace field declaration of ${variable.nameAsString}" }
                    } else {
                        variable.setType(supplierType)
                    }
                }
                continue
            }
            if (key(variable) !in lazyFields) continue
            val memoized = StaticJavaParser.parseExpression<MethodCallExpr>("$GUAVA_SUPPLIERS.memoize(() -> null)")
            reprints += memoized
            actions += {
                val initializer = variable.initializer.orElseThrow()
                val declared = variable.type.toString()
                val supplierType = StaticJavaParser.parseClassOrInterfaceType("java.util.function.Supplier<$declared>")
                val field = variable.parentNode.orElse(null) as? FieldDeclaration
                if (field != null && field.variables.size == 1) {
                    val skeleton = field.clone()
                    skeleton.getVariable(0).setType(supplierType)
                    skeleton.getVariable(0).setInitializer(NullLiteralExpr())
                    val freshField = LexicalPreservingPrinter.setup(
                        StaticJavaParser.parseBodyDeclaration(skeleton.toString()).asFieldDeclaration()
                    )
                    check(field.replace(freshField)) { "cannot replace field declaration of ${variable.nameAsString}" }
                    check(freshField.getVariable(0).initializer.orElseThrow().replace(memoized)) {
                        "cannot replace the initializer of ${variable.nameAsString}"
                    }
                } else {
                    variable.setType(supplierType)
                    check(initializer.replace(memoized)) { "cannot replace the initializer of ${variable.nameAsString}" }
                }
                ((memoized.getArgument(0) as LambdaExpr).body as ExpressionStmt).setExpression(initializer)
            }
        }
        // Each enum constructor's assigned value of a memoized instance field (enumInstanceTransport).
        for (value in unit.findAll(Expression::class.java).filter { key(it) in lazyValues }) {
            val memoized = StaticJavaParser.parseExpression<MethodCallExpr>("$GUAVA_SUPPLIERS.memoize(() -> null)")
            reprints += memoized
            actions += {
                check(value.replace(memoized)) { "cannot replace the assigned value `$value`" }
                ((memoized.getArgument(0) as LambdaExpr).body as ExpressionStmt).setExpression(value)
            }
        }
        val reads = references(unit).filter { key(it) in lazyReads }
        for (read in reads) {
            val call = MethodCallExpr(null, "get")
            reprints += call
            actions += {
                check(read.replace(call)) { "cannot rewrite the read `$read`" }
                call.setScope(read)
            }
        }
        return actions
    }

    private companion object {
        const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        const val ENTITY = "net.minecraft.world.entity.Entity"
        const val GOAL = "net.minecraft.world.entity.ai.goal.Goal"
        const val MENU = "net.minecraft.world.inventory.AbstractContainerMenu"
        const val CONTAINER_SCREEN = "net.minecraft.client.gui.screens.inventory.AbstractContainerScreen"
        const val JEI_PLUGIN = "mezz.jei.api.IModPlugin"
        const val STEP_BUDGET = 1500
        /** NeoForge interfaces whose methods only entities implement (entity extensions). */
        val ENTITY_INTERFACES = setOf("net.neoforged.neoforge.common.extensions.IEntityExtension", "net.neoforged.neoforge.common.extensions.ILivingEntityExtension")
        val LEVELS = setOf("net.minecraft.world.level.Level", "net.minecraft.server.level.ServerLevel")
        /** Platform callbacks whose Level parameter is @Nullable (1.21.1 sources). */
        val NULLABLE_LEVEL_CALLBACKS = setOf("net.minecraft.client.renderer.block.model.ItemOverrides.resolve",
            "net.minecraft.client.renderer.entity.ItemRenderer.getModel")
        val RENDER_CALLBACKS = mapOf(
            "net.minecraft.client.renderer.blockentity.BlockEntityRenderer.render" to
                "draws a block entity of a level, or of an item stack being rendered",
            "net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer.renderByItem" to
                "draws a non-empty item stack (1.21.1 ItemRenderer.java:112; 26.1.2 ItemModelResolver.java:45)",
            "net.minecraft.client.renderer.entity.EntityRenderer.render" to "draws an entity of a level")
        val POST_EVENTS = linkedMapOf(
            "net.neoforged.neoforge.event.tick.ServerTickEvent" to "a running server ticks (servers start after WorldLoader bound components)",
            "net.neoforged.neoforge.event.tick.LevelTickEvent" to "a level ticks",
            "net.neoforged.neoforge.event.tick.PlayerTickEvent" to "a player in a level ticks",
            "net.neoforged.neoforge.event.tick.EntityTickEvent" to "an entity in a level ticks",
            "net.neoforged.neoforge.event.entity.EntityEvent" to "it concerns an entity (entities exist only in a level)",
            // Not an EntityEvent: neoforge-26.1.2.126 posts it only from Animal#spawnChildFromBreeding(ServerLevel, Animal)
            // (Animal.java:209-212) and a fox's breed goal (Fox.java:879-882), for two mobs of a level.
            "net.neoforged.neoforge.event.entity.living.BabyEntitySpawnEvent" to "two mobs of a level breed (26.1.2 posts it only from " +
                "Animal#spawnChildFromBreeding(ServerLevel, Animal), Animal.java:209-212, and a fox's breed goal, Fox.java:879-882)",
            "net.neoforged.neoforge.event.level.LevelEvent" to "it concerns a level",
            "net.neoforged.neoforge.event.level.BlockEvent" to "it concerns a block of a level",
            "net.neoforged.neoforge.event.server.ServerLifecycleEvent" to "the server exists (created after WorldLoader bound components)",
            "net.neoforged.neoforge.client.event.RenderLevelStageEvent" to "a client level renders",
            "net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent" to "the client joined a server (after its registries were bound)")
        val JEI_START = setOf("registerItemSubtypes", "registerFluidSubtypes", "registerIngredients", "registerSlotDisplayInterpreters",
            "registerExtraIngredients", "registerIngredientAliases", "registerAdvancedSearch", "registerModInfo", "registerCategories",
            "registerVanillaCategoryExtensions", "registerRecipes", "registerRecipeTransferHandlers", "registerRecipeCatalysts", "registerGuiHandlers",
            "registerAdvanced", "registerRuntime", "onRuntimeAvailable")
        val IMMEDIATE = setOf("net.minecraft.Util.make", "com.mojang.serialization.codecs.RecordCodecBuilder.create",
            "com.mojang.serialization.codecs.RecordCodecBuilder.mapCodec")
        val JDK_IMMEDIATE = setOf("forEach", "computeIfAbsent", "computeIfPresent", "compute", "merge", "replaceAll", "removeIf", "forEachRemaining")
        /** 26.1.2 minecraft-patched-26.1.2.126-sources.jar: what a deferred `new ItemStack(item, count)` does besides building the stack. */
        const val ITEM_STACK_CONSTRUCTION_EVIDENCE = "26.1.2 `new ItemStack(ItemLike, int)` (ItemStack.java:244-246, sha256 15d4b428) calls " +
            "item.asItem() (Item.java:194-196 returns this; only Item and Block declare it in 26.1.2, and no project class does) and " +
            "builtInRegistryHolder() (Item.java:153-155, a field read), then ItemStack(Holder, int) (:252-254) reads Holder.Reference#components() " +
            "(Holder.java:272-274, a field read that throws only while unbound) into new PatchedDataComponentMap(prototype) " +
            "(PatchedDataComponentMap.java:22-30, field writes of the new map), and the private constructor (:264-268) writes the new stack's " +
            "fields, whose declarations have no initializers (:153-157): no effect but the new objects; the project registers no " +
            "ModifyDefaultComponentsEvent listener, so the default components 26.1.2 copies at the first read differ from the ones 1.21.1 copied at " +
            "the constant's initialization only by another mod's listener changing these items' defaults (cross-mod)"
        /** Guava's Suppliers, named at run time: the shadow jar relocates Guava and rewrites every string constant starting with its package. */
        val GUAVA_SUPPLIERS = listOf("com", "google", "common", "base", "Suppliers").joinToString(".")
        val WRAPPERS = setOf("$GUAVA_SUPPLIERS.memoize", "net.neoforged.neoforge.common.util.Lazy.of",
            "net.neoforged.neoforge.common.util.Lazy.concurrentOf")
        /** JDK 25.0.5 (lib/modules sha256 1cb0e9773730b32b) `javap -c java.util.Objects`. */
        const val REQUIRE_NON_NULL_EVIDENCE = "JDK 25.0.5 Objects#requireNonNull(T), (T, String) and (T, Supplier<String>) are " +
            "`aload_0; ifnonnull L; new NullPointerException .. athrow; L: aload_0; areturn`: each returns its first argument unchanged and invokes " +
            "nothing on it (the Supplier form calls only the message supplier, and only for a null value)"
        const val SIMPLE_MENU_PROVIDER = "net.minecraft.world.SimpleMenuProvider"
        /** Library types whose createMenu a call may dispatch to a SimpleMenuProvider (MenuProvider extends MenuConstructor). */
        val MENU_PROVIDER_TYPES = setOf(SIMPLE_MENU_PROVIDER, "net.minecraft.world.MenuProvider", "net.minecraft.world.inventory.MenuConstructor")
        /** minecraft-patched-26.1.2.126-sources.jar sha256 63098392c95d86eb; neoforge-26.1.2.126-universal.jar holds no createMenu reference. */
        const val SIMPLE_MENU_PROVIDER_EVIDENCE = "SimpleMenuProvider is final and keeps the constructor in a private field read only by its " +
            "createMenu (26.1.2 SimpleMenuProvider.java:9-26, 1.21.1 the same), and the only platform call of MenuProvider#createMenu in " +
            "minecraft-patched-26.1.2.126 and neoforge-26.1.2.126 is ServerPlayer#openMenu's `provider.createMenu(this.containerCounter, " +
            "this.getInventory(), this)` (ServerPlayer.java:1426), which runs on a ServerPlayer, constructed only with a ServerLevel " +
            "(ServerPlayer.java:394); ServerLevels exist only after WorldLoader bound item components"
        val RENDERER_PROVIDERS = setOf("net.minecraft.client.renderer.blockentity.BlockEntityRenderers.register",
            "net.minecraft.client.renderer.entity.EntityRenderers.register")
        val PURE_CONSTRUCTIONS = setOf(ITEM_STACK, "net.minecraft.core.particles.ItemParticleOption")
        val PURE_CALLS = setOf("net.minecraft.world.item.Item.getDefaultInstance", "net.minecraft.world.level.ItemLike.asItem",
            "net.minecraft.world.item.Item.asItem", "net.minecraft.world.level.block.Block.asItem",
            "com.tterrag.registrate.util.entry.ItemProviderEntry.asStack", "com.tterrag.registrate.util.entry.ItemProviderEntry.asItem",
            "net.minecraft.network.chat.Component.translatable", "net.minecraft.network.chat.Component.literal",
            "net.minecraft.resources.ResourceLocation.fromNamespaceAndPath", "net.minecraft.resources.ResourceLocation.withDefaultNamespace")
        /** Registry holders whose `get()` is the registered value, fixed after registration. */
        val REGISTRY_HOLDERS = setOf("net.neoforged.neoforge.registries.DeferredHolder", "com.tterrag.registrate.util.entry.RegistryEntry")
        /** Factories of a fresh empty collection, by kind (`map` takes puts, `collection` adds). */
        /** Guava's collect package, named at run time like [GUAVA_SUPPLIERS] (the shadow jar rewrites string constants naming Guava). */
        val GUAVA_COLLECT = listOf("com", "google", "common", "collect").joinToString(".")
        val FRESH_CONTAINER_FACTORIES = mapOf(
            "$GUAVA_COLLECT.Maps.newHashMap" to "map", "$GUAVA_COLLECT.Maps.newLinkedHashMap" to "map",
            "$GUAVA_COLLECT.Maps.newIdentityHashMap" to "map", "$GUAVA_COLLECT.Maps.newTreeMap" to "map",
            "$GUAVA_COLLECT.Lists.newArrayList" to "collection", "$GUAVA_COLLECT.Lists.newLinkedList" to "collection",
            "$GUAVA_COLLECT.Sets.newHashSet" to "collection", "$GUAVA_COLLECT.Sets.newLinkedHashSet" to "collection")
        val FRESH_CONTAINERS = mapOf("java.util.HashMap" to "map", "java.util.LinkedHashMap" to "map", "java.util.TreeMap" to "map",
            "java.util.IdentityHashMap" to "map", "java.util.EnumMap" to "map", "java.util.ArrayList" to "collection",
            "java.util.LinkedList" to "collection", "java.util.HashSet" to "collection", "java.util.LinkedHashSet" to "collection")
        const val LUA_FUNCTION = "dan200.computercraft.api.lua.LuaFunction"
        /** Javap of CommonHooks, ForgeCommonHooks and ServerContext in both CC:Tweaked builds (Create declares 1.116.1 runtimeOnly). */
        const val LUA_FUNCTION_EVIDENCE = "CC:Tweaked runs computers only while a server runs: CommonHooks#onServerStarting, called from " +
            "ServerStartingEvent (ForgeCommonHooks), creates the ServerContext that owns the computer threads and the main-thread task queue, and " +
            "onServerStopped closes it; Lua functions run on those computer threads, mainThread ones in ServerContext#tick from ServerTickEvent.Pre " +
            "(cc-tweaked-1.21.1-forge-1.116.1.jar sha256 f5e8872a2ccca38a, cc-tweaked-26.1.2-forge-1.120.0.jar sha256 298265ac55a43aa3), and a server " +
            "starts after WorldLoader bound item components"
        /** Platform callbacks every caller of which runs for a level that exists (1.21.1 and 26.1.2 patched sources). */
        val IN_WORLD_CALLBACKS = mapOf(
            "net.minecraft.world.level.block.entity.BlockEntity.loadAdditional" to
                "a block entity loads saved data only for a level: 1.21.1 BlockEntity#loadWithComponents/#loadCustomOnly (BlockEntity.java:83, :91) run from " +
                "chunk loading (ChunkSerializer.java:440, LevelChunk.java:509, :575), world generation (WorldGenRegion.java:226), structure placement " +
                "(StructureTemplate.java:276), falling blocks (FallingBlockEntity.java:192), block commands (BlockInput.java:72, CloneCommands.java:313, " +
                "BlockDataAccessor.java:54), block item placement (BlockItem.java:174), play-phase block entity packets (IBlockEntityExtension.java:38, :50) " +
                "and block snapshots of a level (BlockSnapshot.java:146, :199); 26.1.2 likewise (BlockEntity.java:107, :112 from SerializableChunkData.java:569, " +
                "LevelChunk.java:620, WorldGenRegion.java:207, StructureTemplate.java:306, FallingBlockEntity.java:218, BlockInput.java:87, CloneCommands.java:276, " +
                "BlockDataAccessor.java:62, BlockItem.java:164, IBlockEntityExtension.java:37, :48, BlockSnapshot.java:148, :202); a world loads after " +
                "WorldLoader bound item components and a client receives chunks after its join bound them",
            "net.neoforged.neoforge.common.extensions.IBlockEntityExtension.onDataPacket" to
                "a play-phase block entity packet for a block entity of the client's level (1.21.1 ClientPacketListener.java:1314, 26.1.2 " +
                "ClientPacketListener.java:1482), received after the client's join bound item components",
            "net.neoforged.neoforge.common.extensions.IBlockEntityExtension.handleUpdateTag" to
                "chunk data received for the client's level (1.21.1 LevelChunk.java:509, 26.1.2 LevelChunk.java:549), after the client's join bound item components")
        /** A platform callback whose parameter [stack] (of [arity]) every platform caller passes only after finding it non-empty. */
        class NonEmptyStackCallback(val arity: Int, val stack: Int, val evidence: String)
        /** java.lang.Object's methods by name and arity (JLS 4.3.2): every class inherits them. */
        val OBJECT_METHODS = listOf("equals" to 1, "hashCode" to 0, "toString" to 0, "clone" to 0, "finalize" to 0, "getClass" to 0,
            "notify" to 0, "notifyAll" to 0, "wait" to 0, "wait" to 1, "wait" to 2)
        /** Annotations that no loader dispatches a method by. */
        val INERT_METHOD_ANNOTATIONS = setOf("Deprecated", "SuppressWarnings", "Nullable", "NotNull", "Nonnull", "NonNull", "CheckReturnValue",
            "ApiStatus.Internal", "Internal", "VisibleForTesting", "Contract", "SafeVarargs")
        const val ITEM_COLOR = "net.minecraft.client.color.item.ItemColor.getColor"
        const val ITEM_COLOR_REGISTRATION = "net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Item.register"
        /**
         * Lead decision (datagen round 5, option a): a 1.21.1 item colour runs in 26.1.2 only from the port's generated tables, and
         * only for a non-empty stack, by two independent proofs (minecraft-patched-26.1.2.126 / neoforge-26.1.2.126 sources).
         */
        const val ITEM_COLOR_EVIDENCE = "the port keeps a 1.21.1 item colour only in its generated tables: a mod's " +
            "LegacyItemVisuals#registerColor (COLORS) or a library's LegacyItemColors, read only by LegacyItemVisuals.Tint#calculate " +
            "(`COLORS.get(stack.getItem())`, a linked library's `get(stack.getItem())`), which legacyColor also runs; (i) every caller " +
            "passes a non-empty stack: 26.1.2 calls ItemTintSource#calculate only at CuboidItemModelWrapper.java:90 inside ItemModel#update " +
            "(:66-74), whose callers are ItemModelResolver#appendItemLayers (ItemModelResolver.java:57) and models delegating their own " +
            "stack (CompositeModel.java:40, ConditionalItemModel.java:46, RangeSelectItemModel.java:81, SelectItemModel.java:48, NeoForge " +
            "DynamicFluidContainerModel.java:179, TrimmedArmorModel.java:73,82); appendItemLayers (:51-59) updates a model only when " +
            "`item.get(DataComponents.ITEM_MODEL)` is non-null, never for an empty stack (DataComponentHolder.java:10-11 reads " +
            "ItemStack#getComponents, DataComponentMap.EMPTY for an empty stack, ItemStack.java:220-222), and its callers are " +
            "ItemModelResolver.java:47 (after `!item.isEmpty()` at :45) and BundleSelectedItemSpecialRenderer.java:33; the generated " +
            "legacyColor runs from LegacyItemModelBridge#update (an ItemModel#update) and LegacyBlockRenderer#itemColor, reached only " +
            "under `colored = !stack.isEmpty()` in renderQuadList; (ii) the mod table never holds AIR: the port proves every registered " +
            "ItemLike non-AIR (Neo2612NonAirItems) and registerColor throws for AIR, so a colour runs only for an item " +
            "`stack.getItem()` returned other than AIR, which an empty stack never yields (ItemStack.java:349-356)"
        /**
         * Why a non-empty stack proves binding (minecraft-patched-26.1.2.126-sources.jar sha256 63098392c95d86eb): every public
         * ItemStack constructor reads `holder.components()` (ItemStack.java:244-262), which throws until the holder is bound; the
         * private constructors make only EMPTY (:151, :270) and copies of a stack that is non-empty (copy(), :615-620); binding
         * never reverts.
         */
        const val NON_EMPTY_STACK_PREMISE = "a non-empty ItemStack exists in 26.1.2 only after item components are bound: every public " +
            "ItemStack constructor reads holder.components() (ItemStack.java:244-262), which throws until the holder is bound, the private ones " +
            "make only EMPTY (:151, :270) and copies of a non-empty stack (copy(), :615-620), and binding never reverts"
        val NON_EMPTY_STACK_CALLBACKS = mapOf(
            // 1.21.1 Item#appendHoverText(ItemStack, TooltipContext, List<Component>, TooltipFlag); the port keeps the stack first
            // in the 26.1.2 override (Neo2612ItemContracts inserts TooltipDisplay as the third parameter).
            "net.minecraft.world.item.Item.appendHoverText" to NonEmptyStackCallback(4, 0,
                "its only 26.1.2 platform call is ItemStack#addDetailsToTooltip's `this.getItem().appendHoverText(this, ..)` (ItemStack.java:925; " +
                    "no other call in minecraft-patched-26.1.2.126 or neoforge-26.1.2.126 sources), and getItem() is typeHolder().value(), Items.AIR's " +
                    "for an empty stack (:349-356), so an override of a project item runs only for a non-empty receiver stack; the port keeps the " +
                    "stack as the override's first parameter"),
            // 1.21.1 and 26.1.2 Item#interactLivingEntity(ItemStack, Player, LivingEntity, InteractionHand).
            "net.minecraft.world.item.Item.interactLivingEntity" to NonEmptyStackCallback(4, 0,
                "its only 26.1.2 platform call is ItemStack#interactLivingEntity's `this.getItem().interactLivingEntity(this, player, target, hand)` " +
                    "(ItemStack.java:612; no other call in minecraft-patched-26.1.2.126 or neoforge-26.1.2.126 sources), and getItem() is " +
                    "typeHolder().value(), Items.AIR's for an empty stack (:349-356), so an override of a project item runs only for a non-empty " +
                    "receiver stack"),
            // 1.21.1 ItemColor#getColor(ItemStack, int): 26.1.2 has no ItemColor; the port keeps the colour in its generated tables.
            ITEM_COLOR to NonEmptyStackCallback(2, 0, ITEM_COLOR_EVIDENCE),
            "net.neoforged.neoforge.items.ItemStackHandler.getStackLimit" to NonEmptyStackCallback(2, 1,
                "its only 26.1.2 platform call is ItemStackHandler#insertItem (neoforge-26.1.2.126-sources.jar sha256 953ce6adc84198f2, " +
                    "ItemStackHandler.java:74), which returns at :64 for an empty stack (EntityEquipmentInvWrapper#getStackLimit is an unrelated " +
                    "method of its own class); the port's LegacyItemStackHandler declares no getStackLimit and calls super.insertItem"))
        const val ATTACHMENT_READ = "net.neoforged.neoforge.common.util.INBTSerializable.deserializeNBT"
        const val ATTACHMENT_TYPE = "net.neoforged.neoforge.attachment.AttachmentType"
        const val ATTACHMENT_EVIDENCE = "an attachment value that only its AttachmentType.serializable factory makes; the platform deserializes it only " +
            "in that type's reader (1.21.1 AttachmentType.java:135-137; the one other platform call, ChunkSerializer.java:187, is on the chunk's own light " +
            "manager), which AttachmentHolder#deserializeAttachments runs while an entity (Entity.java:1804), block entity (BlockEntity.java:79), chunk " +
            "(ChunkAccess.java:547) or level (LevelAttachmentsSavedData.java:36) of a level loads, and which the default copy handler (AttachmentType.java:82) " +
            "runs when an entity of a level is cloned or a chunk is promoted (AttachmentInternals.java:45-63); 26.1.2 AttachmentHolder#deserializeAttachments " +
            "(AttachmentHolder.java:144-160) is reached from Entity.java:2088, BlockEntity.java:103, ChunkAccess (AttachmentHolder.java:184) and " +
            "LevelAttachmentsSavedData.java:41, the copy handler from AttachmentType.java:94; levels load after WorldLoader bound item components"
    }
}
