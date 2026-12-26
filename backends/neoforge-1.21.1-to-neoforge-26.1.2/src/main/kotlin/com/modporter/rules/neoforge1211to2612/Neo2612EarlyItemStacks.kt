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
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.BreakStmt
import com.github.javaparser.ast.stmt.CatchClause
import com.github.javaparser.ast.stmt.ContinueStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.ThrowStmt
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
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserVariableDeclaration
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
    /** Enum/class instance fields that become memoized suppliers ([enumInstanceTransport]), and the assigned values they wrap, by position. */
    private val lazyInstanceFields = LinkedHashMap<String, String>()
    private val lazyValues = HashSet<String>()
    /** Contiguous constructor slices that initialize a single `private final` instance field via `Suppliers.memoize`. */
    private val lazySlices = mutableListOf<SliceTransport>()
    private val lazySliceStmts = HashSet<String>()
    /** Local variables constructed before binding and read solely inside deferred closures, rewritten to `Suppliers.memoize`. */
    private val lazyLocals = LinkedHashMap<String, String>()
    /** `Codec.unit(expr)` arguments in static initializers deferred to DFU's `Codec.unit(() -> expr)`. */
    private val deferredCodecUnits = HashSet<String>()

    private class SliceTransport(
        val variable: VariableDeclarator,
        val constructor: ConstructorDeclaration,
        val fieldKey: String,
        val ctorKey: String,
        val lo: Int,
        val hi: Int,
        val reads: List<Expression>,
        val fieldName: String,
        val ownerName: String
    )

    fun errors(): List<String> = failures.toList()
    fun notes(): List<ReportNote> = proofs.map { ReportNote("ItemStacks before component binding", it) }
    val transports: Int get() = lazyFields.size + lazyInstanceFields.size + lazySlices.size + lazyLocals.size + deferredCodecUnits.size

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
    private val implementations: Map<String, List<TypeDeclaration<*>>> by lazy {
        typeIndex.values.filterIsInstance<ClassOrInterfaceDeclaration>().flatMap { type ->
            type.implementedTypes.mapNotNull { impl -> runCatching { impl.resolve().asReferenceType().qualifiedName }.getOrNull()?.let { it to type } }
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
            ?: if (call.scope.isEmpty) resolveUniqueUnscoped(call) else null
        resolvedCalls[call] = value ?: none
        return value
    }

    /**
     * Resolve an unscoped call that JavaParser failed to infer (e.g. a multi-statement lambda argument)
     * ONLY when the innermost enclosing type declaring a method of that name has a single exact-arity,
     * non-variadic match (static-only in static contexts). Fails closed (returns null) on ambiguity.
     */
    private fun resolveUniqueUnscoped(call: MethodCallExpr): ResolvedMethodDeclaration? {
        val staticContext = generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }.firstOrNull { node ->
            when (node) {
                is MethodDeclaration -> true
                is ConstructorDeclaration -> true
                is InitializerDeclaration -> true
                is FieldDeclaration -> true
                else -> false
            }
        }?.let { node ->
            when (node) {
                is MethodDeclaration -> node.isStatic
                is InitializerDeclaration -> node.isStatic
                is FieldDeclaration -> node.isStatic
                else -> false
            }
        } ?: false
        val arity = call.arguments.size
        var cursor: Node? = call.parentNode.orElse(null)
        while (cursor != null) {
            if (cursor is TypeDeclaration<*>) {
                val typeNode = cursor
                val resolvedType = runCatching { typeNode.resolve() }.getOrNull()
                if (resolvedType != null) {
                    val named = runCatching { resolvedType.allMethods.filter { it.name == call.nameAsString } }.getOrNull().orEmpty()
                    if (named.isNotEmpty()) {
                        val matches = named.filter {
                            !it.declaration.hasVariadicParameter() &&
                                it.declaration.numberOfParams == arity &&
                                (!staticContext || it.declaration.isStatic)
                        }.distinctBy { runCatching { it.declaration.qualifiedSignature }.getOrDefault(it.name) }
                        return matches.singleOrNull()?.declaration
                    }
                }
            }
            cursor = cursor.parentNode.orElse(null)
        }
        return null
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

    private class Construction(val node: Node, val field: VariableDeclarator?, val via: String, val constructor: ConstructorDeclaration? = null)

    private inner class Scanner(private val field: VariableDeclarator?, private val descendProjectTypes: Boolean = true,
                                private val constructor: ConstructorDeclaration? = null) {
        val found = mutableListOf<Construction>()
        private val entered = HashSet<String>()

        fun walk(node: Node, via: String) {
            when (node) {
                is LambdaExpr -> { if (runsWhereWritten(node)) walk(node.body, via); return }
                is MethodReferenceExpr -> { if (runsWhereWritten(node)) referencedBodies(node).forEach { enter(it, "$via -> ${node}") }; return }
                is TypeDeclaration<*> -> return
                is ObjectCreationExpr -> { creation(node, via); return }
                is ExplicitConstructorInvocationStmt -> if (descendProjectTypes) resolveConstructor(node)?.let { constructor ->
                    mine(constructor)?.let { instanceInitialization(ownerOf(it), it, via) }
                }
                is MethodCallExpr -> {
                    if (tryDeferCodecUnit(node, via)) return
                    call(node, via)
                }
            }
            for (child in node.childNodes) walk(child, via)
        }

        private fun creation(node: ObjectCreationExpr, via: String) {
            node.scope.ifPresent { walk(it, via) }
            node.arguments.forEach { walk(it, via) }
            val created = createdType(node)
            if (created == ITEM_STACK || created == null && node.type.nameAsString == "ItemStack") {
                if (!exempt(node) && !isDeferredSite(node)) found += Construction(node, field, via, constructor)
            } else if (descendProjectTypes && created != null && created in typeIndex) {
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

        private fun tryDeferCodecUnit(node: MethodCallExpr, via: String): Boolean {
            if (field == null || node.nameAsString != "unit" || node.arguments.size != 1) return false
            val arg = node.getArgument(0)
            if (arg is LambdaExpr || arg is MethodReferenceExpr) return false
            val method = resolve(node) ?: return false
            if (!method.isStatic || runCatching { method.declaringType().qualifiedName }.getOrNull() != "com.mojang.serialization.Codec") return false
            val paramType = runCatching { method.getParam(0).type.erasure().describe() }.getOrNull()
            if (paramType == "java.util.function.Supplier") return false
            val sub = Scanner(field, descendProjectTypes, constructor)
            sub.walk(arg, via)
            if (sub.found.isEmpty()) return false
            if (timingDependence(arg) != null) return false
            deferredCodecUnits += key(arg)
            proofs += "Codec.unit(${arg.toString().take(60)}) at ${where(node)} is deferred via DFU Codec.unit(() -> ...) so the ItemStack is constructed at decode time after component binding"
            return true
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
            if (isProvenReadOnlyStackGetter(node, method)) return
            if (isVerifiedInterfaceStackGetter(node, method)) {
                val scopeExpr = node.scope.orElse(null)
                val receiverFqn = if (scopeExpr != null) {
                    runCatching { Neo2612Resolution.type(scopeExpr, types).asReferenceType().qualifiedName }.getOrNull()
                } else {
                    ownerOf(node)?.let { resolvedType(it)?.qualifiedName }
                } ?: I_ITEM_HANDLER
                projectImplementors(receiverFqn, method.name, method.numberOfParams).forEach { impl ->
                    enter(impl, "$via -> ${impl.nameAsString}")
                }
                return
            }
            if (!isDeferredSite(node) && isStack(runCatching { method.returnType }.getOrNull())) found += Construction(node, field, via, constructor)
        }

        private fun isVerifiedInterfaceStackGetter(node: MethodCallExpr, method: ResolvedMethodDeclaration): Boolean {
            if (method.isStatic || method.numberOfParams != 1 || method.name != "getStackInSlot") return false
            val declaring = runCatching { method.declaringType().qualifiedName }.getOrNull() ?: return false
            return declaring == I_ITEM_HANDLER || declaring == "net.neoforged.neoforge.items.ItemStackHandler"
        }

        private fun projectImplementors(baseFqn: String, methodName: String, arity: Int): List<MethodDeclaration> {
            val out = mutableListOf<MethodDeclaration>()
            val queue = ArrayDeque<TypeDeclaration<*>>()
            val seen = HashSet<String>()
            fun enqueue(t: TypeDeclaration<*>) {
                val qn = t.fullyQualifiedName.orElse(null) ?: return
                if (seen.add(qn)) queue += t
            }
            typeIndex[baseFqn]?.let(::enqueue)
            implementations[baseFqn].orEmpty().forEach(::enqueue)
            subclasses[baseFqn].orEmpty().forEach(::enqueue)
            while (queue.isNotEmpty()) {
                val current = queue.removeFirst()
                val qn = current.fullyQualifiedName.orElse(null) ?: continue
                current.methods.filter { !it.isStatic && it.nameAsString == methodName && it.parameters.size == arity }
                    .forEach { out += it }
                subclasses[qn].orEmpty().forEach(::enqueue)
                implementations[qn].orEmpty().forEach(::enqueue)
            }
            return out
        }

        private fun isProvenReadOnlyStackGetter(node: MethodCallExpr, method: ResolvedMethodDeclaration): Boolean {
            if (method.isStatic) return false
            val declaring = runCatching { method.declaringType().qualifiedName }.getOrNull() ?: return false
            if (declaring in typeIndex) return false
            val matchedOwner = when {
                declaring in READ_ONLY_STACK_GETTERS && method.name in READ_ONLY_STACK_GETTERS.getValue(declaring) -> declaring
                declaring in VANILLA_PLAYER_TYPES && method.name in READ_ONLY_STACK_GETTERS.getValue(LIVING_ENTITY) -> LIVING_ENTITY
                else -> return false
            }
            val scopeExpr = node.scope.orElse(null)
            val receiverFqn = if (scopeExpr != null) {
                runCatching { Neo2612Resolution.type(scopeExpr, types).asReferenceType().qualifiedName }.getOrNull()
            } else {
                ownerOf(node)?.let { resolvedType(it)?.qualifiedName }
            } ?: declaring
            val checkedNames = if (matchedOwner == LIVING_ENTITY && method.name in setOf("getItemInHand", "getMainHandItem", "getOffhandItem")) {
                setOf(method.name, "getItemBySlot")
            } else {
                setOf(method.name)
            }
            for (type in typeIndex.values) {
                if (!subtypeOf(resolvedType(type), receiverFqn)) continue
                if (type.methods.any { !it.isStatic && it.nameAsString in checkedNames }) return false
            }
            return true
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

    /**
     * True only when [function] is invoked immediately by its own scope (`f.run()`) or by a classified immediate library sink
     * (`Optional#ifPresent`, `Iterable#forEach`, `Util.make`, etc.) without passing through a project method or local variable
     * that could also store or escape it (or be overridden by a subtype that does).
     */
    private fun runsOnlyDirectlyInLibraryOrScope(function: Expression): Boolean {
        val held = use(function)
        val parent = held.parentNode.orElse(null)
        return when {
            parent is MethodCallExpr && parent.scope.orElse(null) === held -> true
            parent is MethodCallExpr && parent.arguments.any { it === held } -> {
                val index = parent.arguments.indexOfFirst { it === held }
                val method = resolve(parent) ?: return false
                mine(method) == null && !projectDeclared(method) && librarySink(method, index) == Sink.Immediate
            }
            else -> false
        }
    }

    /** True when the function [function] denotes runs where it is written, while the surrounding code runs. */
    private fun runsWhereWritten(function: Expression): Boolean {
        val held = use(function)
        val parent = held.parentNode.orElse(null)
        return when {
            parent is MethodCallExpr && parent.arguments.any { it === held } -> {
                val index = parent.arguments.indexOfFirst { it === held }
                val method = resolve(parent) ?: return false
                val declaration = mine(method)
                if (declaration != null) projectCallableTargets(declaration).any { invokes(it, index) } else librarySink(method, index) == Sink.Immediate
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
     * True when [callable] invokes its parameter [index] synchronously in its own body, or passes it on to a project method
     * or constructor that does, or to a library sink that runs it during the call. Deferred lambdas, nested/anonymous types,
     * and shadowed bindings are skipped so factory methods storing a lambda (such as recipe builders) are not treated as
     * running the lambda at registration time.
     */
    private fun invokes(callable: CallableDeclaration<*>, index: Int, seen: MutableSet<String> = HashSet()): Boolean {
        if (!seen.add(key(callable) + "#" + index)) return false
        val parameter = callable.parameters.getOrNull(index) ?: return true
        if (parameter.isVarArgs) return true
        val targetName = parameter.nameAsString
        val body: Node = when (callable) {
            is MethodDeclaration -> callable.body.orElse(null) ?: return false
            is ConstructorDeclaration -> callable.body
            else -> return true
        }
        fun invokesUse(reference: NameExpr): Boolean {
            val held = use(reference)
            return when (val parent = held.parentNode.orElse(null)) {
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
        fun scan(node: Node): Boolean {
            when (node) {
                is TypeDeclaration<*> -> return false
                is ObjectCreationExpr -> {
                    if (node.scope.isPresent && scan(node.scope.get())) return true
                    return node.arguments.any { scan(it) }
                }
                is LambdaExpr -> {
                    if (node.parameters.any { it.nameAsString == targetName }) return false
                    return runsWhereWritten(node) && scan(node.body)
                }
                is CatchClause -> {
                    if (node.parameter.nameAsString == targetName) return false
                    return scan(node.body)
                }
                is MethodDeclaration -> {
                    if (node.parameters.any { it.nameAsString == targetName }) return false
                }
                is ConstructorDeclaration -> {
                    if (node.parameters.any { it.nameAsString == targetName }) return false
                }
                is BlockStmt -> {
                    for (stmt in node.statements) {
                        if (scan(stmt)) return true
                        val vde = (stmt as? ExpressionStmt)?.expression as? VariableDeclarationExpr
                        if (vde != null && vde.variables.any { it.nameAsString == targetName }) return false
                    }
                    return false
                }
                is NameExpr -> {
                    if (node.nameAsString == targetName) return invokesUse(node)
                    return false
                }
            }
            for (child in node.childNodes) {
                if (child is TypePatternExpr && child.nameAsString == targetName) return false
                if (scan(child)) return true
            }
            return false
        }
        return scan(body)
    }

    // ---- Library functional sinks ---------------------------------------------------------------------------------------

    private sealed interface Sink {
        /** Runs the function during the call. */
        object Immediate : Sink
        /** Returns a function that runs this one when it is invoked. */
        object Wrapper : Sink
        class Leaf(val post: Boolean, val reason: String, val unclassified: Boolean = false, val preBinding: Boolean = false) : Sink
    }

    private fun librarySink(method: ResolvedMethodDeclaration, index: Int): Sink {
        val owner = runCatching { method.declaringType().qualifiedName }.getOrDefault("?")
        val name = method.name
        val qualified = "$owner.$name"
        return when {
            qualified in IMMEDIATE || owner.startsWith("java.util.stream.") || owner == "java.util.Optional" ||
                owner == "java.lang.Iterable" && name == "forEach" ||
                owner.startsWith("java.util.") && name in JDK_IMMEDIATE -> Sink.Immediate
            qualified in WRAPPERS -> Sink.Wrapper
            owner.startsWith("net.neoforged.neoforge.registries.DeferredRegister") ->
                Sink.Leaf(false, "a supplier given to $qualified, which RegisterEvent runs while mods load", preBinding = true)
            qualified in RENDERER_PROVIDERS || owner == "net.neoforged.neoforge.client.event.EntityRenderersEvent.RegisterRenderers" ->
                Sink.Leaf(false, "a renderer provider given to $qualified, which client resource reloads run (the first one at startup)", preBinding = true)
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
            qualified == REGISTRATE_MENU && isRegistrateMenuFactoryParam(method, index) ->
                Sink.Leaf(true, "a Registrate menu factory given to $qualified (MenuBuilder#createEntry wraps it in IMenuTypeExtension#create, opened only for a player in a level)")
            qualified == "$SIMPLE_ENTITY_VISUALIZER_BUILDER.factory" && index == 0 && paramErasure(method, index) == SIMPLE_ENTITY_VISUALIZER_FACTORY ->
                Sink.Leaf(true, "a Flywheel entity visualizer factory given to $qualified: $SIMPLE_ENTITY_VISUALIZER_EVIDENCE")
            qualified in PONDER_STORYBOARD_SINKS && paramErasure(method, index) == PONDER_STORYBOARD ->
                Sink.Leaf(true, "a Ponder storyboard given to $qualified: $PONDER_LEVEL_EVIDENCE")
            qualified == PONDER_ADD_INSTRUCTION && paramErasure(method, index) in setOf("java.util.function.Consumer", PONDER_INSTRUCTION) ->
                Sink.Leaf(true, "a Ponder scene instruction given to $qualified: $PONDER_LEVEL_EVIDENCE")
            else -> Sink.Leaf(false, "a function given to $qualified, whose run time is not classified", unclassified = true)
        }
    }

    private fun paramErasure(method: ResolvedMethodDeclaration, index: Int): String? =
        if (index in 0 until method.numberOfParams) {
            runCatching { method.getParam(index).type.erasure().describe() }.getOrNull()?.replace('$', '.')
        } else null

    private fun isRegistrateMenuFactoryParam(method: ResolvedMethodDeclaration, index: Int): Boolean =
        paramErasure(method, index) in REGISTRATE_MENU_FACTORIES

    private fun isRegistrateScreenFactorySupplierParam(ownerFqn: String, methodName: String, method: ResolvedMethodDeclaration, index: Int): Boolean {
        if (ownerFqn != REGISTRATE_CLASS || methodName != "menu") return false
        val raw = if (index in 0 until method.numberOfParams) runCatching { method.getParam(index).type }.getOrNull() else null
        if (raw == null || !raw.isReferenceType) return false
        val ref = raw.asReferenceType()
        if (ref.qualifiedName != REGISTRATE_NON_NULL_SUPPLIER) return false
        val inner = ref.typeParametersValues().singleOrNull() ?: return false
        return runCatching { inner.erasure().describe().replace('$', '.') }.getOrNull() == REGISTRATE_SCREEN_FACTORY
    }

    private fun isRegistrateScreenFactorySupplierCtorParam(creation: ObjectCreationExpr, index: Int): Boolean {
        if (createdType(creation) != REGISTRATE_MENU_BUILDER) return false
        val ctor = resolveConstructor(creation) ?: return false
        if (index !in 0 until ctor.numberOfParams) return false
        val raw = runCatching { ctor.getParam(index).type }.getOrNull() ?: return false
        if (!raw.isReferenceType) return false
        val ref = raw.asReferenceType()
        if (ref.qualifiedName != REGISTRATE_NON_NULL_SUPPLIER) return false
        val inner = ref.typeParametersValues().singleOrNull() ?: return false
        return runCatching { inner.erasure().describe().replace('$', '.') }.getOrNull() == REGISTRATE_SCREEN_FACTORY
    }

    /**
     * True when [returnedExpr] is the `ScreenFactory` produced by a `NonNullSupplier<ScreenFactory>` passed to
     * `AbstractRegistrate#menu` or `new MenuBuilder(...)` (possibly forwarded through a project helper).
     * The outer `NonNullSupplier` itself stays pre-binding (RegisterMenuScreensEvent calls `.get()` during startup);
     * only the returned `ScreenFactory` is proven post-binding.
     */
    private fun flowsToRegistrateScreenFactory(returnedExpr: Expression, depth: Int = 0, seen: MutableSet<String> = HashSet()): Boolean {
        if (depth > 8) return false
        val parent = returnedExpr.parentNode.orElse(null) ?: return false
        val outerLambda: LambdaExpr? = when {
            parent is ExpressionStmt && parent.expression === returnedExpr ->
                parent.parentNode.orElse(null) as? LambdaExpr
            parent is ReturnStmt && parent.expression.orElse(null) === returnedExpr -> {
                var cur: Node? = parent.parentNode.orElse(null)
                while (cur != null && cur !is CallableDeclaration<*> && cur !is TypeDeclaration<*> && cur !is LambdaExpr) {
                    cur = cur.parentNode.orElse(null)
                }
                cur as? LambdaExpr
            }
            else -> null
        }
        val carrier: Expression = outerLambda ?: return false
        return expressionFlowsToScreenFactorySupplier(carrier, depth, seen)
    }

    private fun expressionFlowsToScreenFactorySupplier(expr: Expression, depth: Int, seen: MutableSet<String>): Boolean {
        if (depth > 8 || !seen.add(key(expr))) return false
        val held = use(expr)
        val parent = held.parentNode.orElse(null) ?: return false
        return when {
            parent is MethodCallExpr && parent.arguments.any { it === held } -> {
                val idx = parent.arguments.indexOfFirst { it === held }
                val method = resolve(parent) ?: return false
                val owner = runCatching { method.declaringType().qualifiedName }.getOrDefault("")
                if (isRegistrateScreenFactorySupplierParam(owner, method.name, method, idx)) return true
                val decl = mine(method) ?: return false
                val paramName = decl.parameters.getOrNull(idx)?.nameAsString ?: return false
                val body = decl.body.orElse(null) ?: return false
                body.findAll(NameExpr::class.java).filter { it.nameAsString == paramName }
                    .any { expressionFlowsToScreenFactorySupplier(it, depth + 1, seen) }
            }
            parent is ObjectCreationExpr && parent.arguments.any { it === held } -> {
                val idx = parent.arguments.indexOfFirst { it === held }
                if (isRegistrateScreenFactorySupplierCtorParam(parent, idx)) return true
                val ctor = resolveConstructor(parent)?.let { mine(it) } ?: return false
                val paramName = ctor.parameters.getOrNull(idx)?.nameAsString ?: return false
                ctor.body.findAll(NameExpr::class.java).filter { it.nameAsString == paramName }
                    .any { expressionFlowsToScreenFactorySupplier(it, depth + 1, seen) }
            }
            else -> false
        }
    }

    private fun isVisualizerFactoryTarget(getCall: MethodCallExpr): Boolean {
        val parent = getCall.parentNode.orElse(null) ?: return false
        return when {
            parent is MethodCallExpr && parent.arguments.indexOfFirst { it === getCall } == 0 -> {
                val resolved = resolve(parent) ?: return false
                val owner = runCatching { resolved.declaringType().qualifiedName }.getOrNull()
                owner == SIMPLE_ENTITY_VISUALIZER_BUILDER && resolved.name == "factory" &&
                    paramErasure(resolved, 0) == SIMPLE_ENTITY_VISUALIZER_FACTORY
            }
            parent is ObjectCreationExpr && parent.arguments.indexOfFirst { it === getCall } == 0 -> {
                createdType(parent) == SIMPLE_ENTITY_VISUALIZER &&
                    resolveConstructor(parent)?.let { c ->
                        c.numberOfParams == 2 &&
                            runCatching { c.getParam(0).type.erasure().describe().replace('$', '.') }.getOrNull() == SIMPLE_ENTITY_VISUALIZER_FACTORY
                    } == true
            }
            else -> false
        }
    }

    private fun isNullComparison(expr: Expression): Boolean {
        val bin = expr.parentNode.orElse(null) as? BinaryExpr ?: return false
        return bin.operator in setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS) &&
            ((bin.left === expr && bin.right is NullLiteralExpr) || (bin.right === expr && bin.left is NullLiteralExpr))
    }

    private fun allReadsFlowToVisualizerFactory(
        refs: List<Expression>,
        depth: Int,
        seen: MutableSet<String>
    ): Boolean {
        var foundSink = false
        for (ref in refs) {
            val held = use(ref)
            if (isNullComparison(held)) continue
            val parent = held.parentNode.orElse(null) ?: return false
            when {
                parent is MethodCallExpr && parent.scope.orElse(null) === held && parent.nameAsString == "get" && parent.arguments.isEmpty() -> {
                    if (!isVisualizerFactoryTarget(parent)) return false
                    foundSink = true
                }
                parent is VariableDeclarator && parent.initializer.orElse(null) === held -> {
                    val block = parent.findAncestor(BlockStmt::class.java).orElse(null) ?: return false
                    val localRefs = block.findAll(NameExpr::class.java).filter { it.nameAsString == parent.nameAsString }
                    if (!allReadsFlowToVisualizerFactory(localRefs, depth + 1, seen)) return false
                    foundSink = true
                }
                else -> return false
            }
        }
        return foundSink
    }

    private fun flowsToEntityVisualizerFactory(returnedExpr: Expression, depth: Int = 0, seen: MutableSet<String> = HashSet()): Boolean {
        if (depth > 8) return false
        val parent = returnedExpr.parentNode.orElse(null) ?: return false
        val outerLambda: LambdaExpr? = when {
            parent is LambdaExpr && parent.body === returnedExpr -> parent
            parent is ExpressionStmt && parent.expression === returnedExpr ->
                parent.parentNode.orElse(null) as? LambdaExpr
            parent is ReturnStmt && parent.expression.orElse(null) === returnedExpr -> {
                var cur: Node? = parent.parentNode.orElse(null)
                while (cur != null && cur !is CallableDeclaration<*> && cur !is TypeDeclaration<*> && cur !is LambdaExpr) {
                    cur = cur.parentNode.orElse(null)
                }
                cur as? LambdaExpr
            }
            else -> null
        }
        val carrier: Expression = outerLambda ?: return false
        return expressionFlowsToVisualizerFactorySupplier(carrier, depth, seen)
    }

    private fun expressionFlowsToVisualizerFactorySupplier(expr: Expression, depth: Int, seen: MutableSet<String>): Boolean {
        if (depth > 8 || !seen.add(key(expr))) return false
        val held = use(expr)
        val parent = held.parentNode.orElse(null) ?: return false
        return when {
            parent is MethodCallExpr && parent.scope.orElse(null) === held && parent.nameAsString == "get" && parent.arguments.isEmpty() ->
                isVisualizerFactoryTarget(parent)
            parent is MethodCallExpr && parent.arguments.any { it === held } -> {
                val idx = parent.arguments.indexOfFirst { it === held }
                val method = resolve(parent) ?: return false
                val decl = mine(method) ?: return false
                val paramName = decl.parameters.getOrNull(idx)?.nameAsString ?: return false
                val body = decl.body.orElse(null) ?: return false
                val uses = body.findAll(NameExpr::class.java).filter { it.nameAsString == paramName }
                uses.isNotEmpty() && uses.all { expressionFlowsToVisualizerFactorySupplier(it, depth + 1, seen) }
            }
            parent is ObjectCreationExpr && parent.arguments.any { it === held } -> {
                val idx = parent.arguments.indexOfFirst { it === held }
                val ctor = resolveConstructor(parent)?.let { mine(it) } ?: return false
                val paramName = ctor.parameters.getOrNull(idx)?.nameAsString ?: return false
                val uses = ctor.body.findAll(NameExpr::class.java).filter { it.nameAsString == paramName }
                uses.isNotEmpty() && uses.all { expressionFlowsToVisualizerFactorySupplier(it, depth + 1, seen) }
            }
            parent is AssignExpr && parent.value === held -> {
                val field = resolveField(parent.target)?.let { mine(it) } ?: return false
                val fieldDecl = field.parentNode.orElse(null) as? FieldDeclaration ?: return false
                if (!fieldDecl.isPrivate && !fieldDecl.isProtected) return false
                val owner = ownerOf(fieldDecl)?.fullyQualifiedName?.orElse(null) ?: return false
                val reads = nameIndex[field.nameAsString].orEmpty().filter { ref ->
                    if (ref === parent.target) return@filter false
                    val refParent = ref.parentNode.orElse(null)
                    if (refParent is AssignExpr && refParent.target === ref && refParent.value !== ref) {
                        val f = resolveField(ref)?.let { mine(it) }
                        if (f === field) return@filter false
                    }
                    val resolved = resolveField(ref) ?: return@filter false
                    runCatching { resolved.declaringType().qualifiedName }.getOrNull() == owner && resolved.name == field.nameAsString
                }
                val alsoFieldAccess = referenceFieldsMatching(field, owner, parent.target)
                val allRefs = (reads + alsoFieldAccess).distinctBy { System.identityHashCode(it) }
                allReadsFlowToVisualizerFactory(allRefs, depth + 1, seen)
            }
            else -> false
        }
    }

    private fun referenceFieldsMatching(field: VariableDeclarator, owner: String, skipTarget: Expression): List<Expression> {
        val out = mutableListOf<Expression>()
        for (unit in units) {
            for (access in unit.findAll(FieldAccessExpr::class.java)) {
                if (access.nameAsString != field.nameAsString || access === skipTarget) continue
                val accessParent = access.parentNode.orElse(null)
                if (accessParent is AssignExpr && accessParent.target === access) continue
                val resolved = resolveField(access) ?: continue
                if (runCatching { resolved.declaringType().qualifiedName }.getOrNull() == owner && resolved.name == field.nameAsString) {
                    out += access
                }
            }
        }
        return out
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
                is LambdaExpr -> if (!runsOnlyDirectlyInLibraryOrScope(node)) return InFunction(node)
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
    private class Leaf(val post: Boolean, val reason: String, val preBinding: Boolean = false) : Pred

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
            val bodies = referencedBodies(reference)
            if (bodies.any { it === method || (it is MethodDeclaration && signature(it) in signatures) } ||
                runCatching { bodies.isEmpty() && mayName(reference, signatures) }.getOrDefault(true)
            ) {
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
        if (type.isAnnotationPresent("Mod")) out += Leaf(false, "FML constructs the @Mod class ${type.nameAsString} while mods load", preBinding = true)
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
            "FML initializes @EventBusSubscriber class ${type.nameAsString} while mods load (AutomaticEventSubscriber: Class.forName(name, true, loader))",
            preBinding = true)
        if (type.isAnnotationPresent("Mod")) out += Leaf(false, "FML loads the @Mod class ${type.nameAsString} while mods load", preBinding = true)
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
                if (declaration != null) projectCallableTargets(declaration).flatMap { callee ->
                    parameterPredecessors(callee, index).map { during(it, callee, parent) }
                }
                else {
                    blockEntityFactorySink(parent, method, index)?.let { return it }
                    when (val sink = librarySink(method, index)) {
                        Sink.Immediate -> listOf(Site(parent, "run by `${method.name}` at ${where(parent)}"))
                        Sink.Wrapper -> listOf(Then(InFunction(parent), "wrapped at ${where(parent)}"))
                        // A library cannot run a function before it receives it: an unclassified sink runs it no earlier than this call.
                        is Sink.Leaf -> if (sink.unclassified) listOf(Site(parent, "${sink.reason}, which runs it no earlier than this call (${where(parent)})"))
                            else listOf(Leaf(sink.post, "${sink.reason} (${where(parent)})", sink.preBinding))
                    }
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
            // earlier than the context that creates it. A ScreenFactory returned by a Registrate NonNullSupplier<ScreenFactory>
            // is registered with RegisterMenuScreensEvent#register (post-binding), while the outer supplier stays pre-binding.
            parent is ReturnStmt -> {
                if (flowsToRegistrateScreenFactory(held)) {
                    listOf(Leaf(true, "a Registrate ScreenFactory returned to AbstractRegistrate#menu (MenuBuilder#createEntry passes only the returned ScreenFactory to RegisterMenuScreensEvent#register, opened only for a player in a level)"))
                } else if (flowsToEntityVisualizerFactory(held)) {
                    listOf(Leaf(true, "a Flywheel entity visualizer factory returned to SimpleEntityVisualizer: $SIMPLE_ENTITY_VISUALIZER_EVIDENCE"))
                } else {
                    listOf(created(function) ?: Leaf(false, "function returned at ${where(parent)}"))
                }
            }
            parent is ExpressionStmt && parent.parentNode.orElse(null) is LambdaExpr -> {
                if (flowsToRegistrateScreenFactory(held)) {
                    listOf(Leaf(true, "a Registrate ScreenFactory returned to AbstractRegistrate#menu (MenuBuilder#createEntry passes only the returned ScreenFactory to RegisterMenuScreensEvent#register, opened only for a player in a level)"))
                } else if (flowsToEntityVisualizerFactory(held)) {
                    listOf(Leaf(true, "a Flywheel entity visualizer factory returned to SimpleEntityVisualizer: $SIMPLE_ENTITY_VISUALIZER_EVIDENCE"))
                } else {
                    listOf(created(function) ?: Leaf(false, "function used as ${parent.javaClass.simpleName} at ${where(held)}"))
                }
            }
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
        if (createdType(creation) == REGISTRATE_MENU_BUILDER &&
            !isRegistrateScreenFactorySupplierCtorParam(creation, index) &&
            resolveConstructor(creation)?.let { c ->
                index in 0 until c.numberOfParams &&
                    runCatching { c.getParam(index).type.erasure().describe().replace('$', '.') }.getOrNull() in REGISTRATE_MENU_FACTORIES
            } == true
        ) {
            return listOf(Leaf(true, "a Registrate menu factory given to MenuBuilder (${where(creation)}) (wrapped in IMenuTypeExtension#create, opened only for a player in a level)"))
        }
        if (createdType(creation) == SIMPLE_ENTITY_VISUALIZER && index == 0 &&
            resolveConstructor(creation)?.let { c ->
                c.numberOfParams == 2 &&
                    runCatching { c.getParam(0).type.erasure().describe().replace('$', '.') }.getOrNull() == SIMPLE_ENTITY_VISUALIZER_FACTORY
            } == true
        ) {
            return listOf(Leaf(true, "a Flywheel entity visualizer factory given to new SimpleEntityVisualizer (${where(creation)}): $SIMPLE_ENTITY_VISUALIZER_EVIDENCE"))
        }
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

    /**
     * Predecessors of a block entity factory given to `BlockEntityType.Builder.of(factory, blocks...)` at parameter 0, or null.
     * `BlockEntityType` stores `factory` in a private final field invoked only by `BlockEntityType#create(BlockPos, BlockState)`,
     * whose only platform callers in 26.1.2 run while a level loads/ticks. Any project call or method reference to
     * `BlockEntityType#create` with a compatible (or unresolved) block entity type argument is checked independently.
     */
    private fun blockEntityFactorySink(call: MethodCallExpr, method: ResolvedMethodDeclaration, index: Int): List<Pred>? {
        val qualified = runCatching { method.declaringType().qualifiedName + "." + method.name }.getOrNull() ?: return null
        if (qualified != BLOCK_ENTITY_BUILDER_OF || index != 0) return null
        val factoryType = runCatching {
            Neo2612Resolution.type(call, types).asReferenceType().typeParametersValues()
                .firstOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()?.typeDeclaration?.orElse(null)
        }.getOrNull()
        val out = mutableListOf<Pred>(Leaf(true, "a block entity factory given to BlockEntityType.Builder.of (${where(call)}): $BLOCK_ENTITY_FACTORY_EVIDENCE"))
        for (createCall in callIndex["create"].orEmpty()) {
            if (createCall.arguments.size != 2) continue
            val resolved = resolve(createCall)
            if (resolved != null) {
                if (resolved.isStatic || runCatching { resolved.declaringType().qualifiedName }.getOrNull() != BLOCK_ENTITY_TYPE) continue
            } else {
                val scope = createCall.scope.orElse(null)
                if (scope != null && typeName(scope)) continue
                val scopeOwner = scope?.let { runCatching { Neo2612Resolution.type(it, types).asReferenceType().qualifiedName }.getOrNull() }
                if (scopeOwner != null && scopeOwner != BLOCK_ENTITY_TYPE) continue
            }
            val receiverBeType = createCall.scope.orElse(null)?.let { scope ->
                runCatching {
                    Neo2612Resolution.type(scope, types).asReferenceType().typeParametersValues()
                        .firstOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()?.typeDeclaration?.orElse(null)
                }.getOrNull()
            }
            if (factoryType != null && receiverBeType != null &&
                !subtypeOf(receiverBeType, factoryType.qualifiedName) && !subtypeOf(factoryType, receiverBeType.qualifiedName)
            ) {
                continue
            }
            out += Site(createCall, "project call of BlockEntityType#create at ${where(createCall)}, which may run a block entity factory")
        }
        for (reference in referenceIndex["create"].orEmpty()) {
            val scope = reference.scope
            if (scope is TypeExpr) {
                val scopeOwner = runCatching { scope.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                if (scopeOwner != null && scopeOwner != BLOCK_ENTITY_TYPE) continue
            } else {
                val scopeOwner = runCatching { Neo2612Resolution.type(scope, types).asReferenceType().qualifiedName }.getOrNull()
                if (scopeOwner != null && scopeOwner != BLOCK_ENTITY_TYPE) continue
            }
            out += Then(InFunction(reference), "project method reference ${reference} at ${where(reference)}, which may run a block entity factory")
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
            parent is MethodCallExpr && parent.arguments.any { it === held } -> {
                val index = parent.arguments.indexOfFirst { it === held }
                val method = resolve(parent)
                if (method != null && mine(method) == null && !projectDeclared(method) && librarySink(method, index) == Sink.Immediate) {
                    listOf(Site(parent, "run by `${method.name}` at ${where(parent)}"))
                } else {
                    listOf(Then(InFunction(held), "passed on at ${where(held)}"))
                }
            }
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
        mixinRoot(method)?.let { return it }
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
        val levelParameter = method.parameters.any { parameter ->
            val decl = runCatching { parameter.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull()
            LEVEL_CONTEXT_TYPES.any { subtypeOf(decl, it) }
        }
        if (levelParameter && names.none { it in NULLABLE_LEVEL_CALLBACKS }) {
            return Leaf(true, "platform callback ${names.first()} receives a loaded-level context parameter (none exists before binding)")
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
        if (subtypeOf(event, "net.neoforged.fml.event.IModBusEvent")) return Leaf(false, "mod-bus event ${event.name} (${where(method)}), dispatched while mods load", preBinding = true)
        POST_EVENTS.entries.firstOrNull { subtypeOf(event, it.key) }?.let { return Leaf(true, "game-bus event ${event.name}: ${it.value}") }
        return Leaf(false, "game-bus event ${event.name} (${where(method)}) is not a classified binding context")
    }

    /**
     * Non-static Mixin/MixinExtras hook methods targeting non-initializer methods of proven in-world instance types
     * (Entity, Goal, AbstractContainerMenu, AbstractContainerScreen, Level) execute only on a live instance after binding.
     */
    private fun mixinRoot(method: MethodDeclaration): Pred? {
        if (method.isStatic) return null
        val handlerAnnotation = method.annotations.firstOrNull { annotation ->
            val resolved = runCatching { annotation.resolve().qualifiedName }.getOrNull()
            if (resolved != null) resolved in MIXIN_HANDLER_ANNOTATIONS
            else MIXIN_HANDLER_ANNOTATIONS.any { q ->
                annotation.nameAsString == q || annotation.nameAsString == q.substringAfterLast('.') &&
                    annotation.findCompilationUnit().map { cu -> cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == q } }.orElse(false)
            }
        } ?: return null
        val enclosing = method.parentNode.orElse(null) as? TypeDeclaration<*> ?: return null
        val mixinAnnotation = enclosing.annotations.firstOrNull { annotation ->
            val resolved = runCatching { annotation.resolve().qualifiedName }.getOrNull()
            resolved == MIXIN_ANNOTATION || annotation.nameAsString == MIXIN_ANNOTATION ||
                annotation.nameAsString == "Mixin" && annotation.findCompilationUnit().map { cu ->
                    cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == MIXIN_ANNOTATION }
                }.orElse(false)
        } ?: return null
        // Extract target method names; fail closed on <clinit>, <init>, or unresolved/dynamic targets.
        val isOverwrite = runCatching { handlerAnnotation.resolve().qualifiedName }.getOrNull() == MIXIN_OVERWRITE ||
            handlerAnnotation.name.identifier == "Overwrite"
        if (!isOverwrite) {
            val methodExpr = when (handlerAnnotation) {
                is com.github.javaparser.ast.expr.NormalAnnotationExpr ->
                    handlerAnnotation.pairs.singleOrNull { it.nameAsString == "method" }?.value
                else -> null
            } ?: return null
            val targetMethods = when (methodExpr) {
                is StringLiteralExpr -> listOf(methodExpr.asString())
                is com.github.javaparser.ast.expr.ArrayInitializerExpr ->
                    methodExpr.values.map { (it as? StringLiteralExpr)?.asString() ?: return null }
                else -> return null
            }
            if (targetMethods.isEmpty() || targetMethods.any { it.contains("<clinit>") || it.contains("<init>") }) return null
        } else if (method.nameAsString == "<clinit>" || method.nameAsString == "<init>") {
            return null
        }
        // Extract every @Mixin class target; fail closed if any string `targets` attribute or unresolved class exists.
        val targetExprs = when (mixinAnnotation) {
            is com.github.javaparser.ast.expr.SingleMemberAnnotationExpr -> listOf(mixinAnnotation.memberValue)
            is com.github.javaparser.ast.expr.NormalAnnotationExpr -> {
                if (mixinAnnotation.pairs.any { it.nameAsString == "targets" }) return null
                mixinAnnotation.pairs.singleOrNull { it.nameAsString == "value" }?.value?.let { listOf(it) } ?: return null
            }
            else -> return null
        }.flatMap { expr ->
            if (expr is com.github.javaparser.ast.expr.ArrayInitializerExpr) expr.values.toList() else listOf(expr)
        }
        if (targetExprs.isEmpty()) return null
        val targetNames = mutableListOf<String>()
        for (expr in targetExprs) {
            val classExpr = expr as? ClassExpr ?: return null
            val resolved = runCatching { classExpr.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull() ?: return null
            val inWorld = subtypeOf(resolved, ENTITY) || subtypeOf(resolved, GOAL) ||
                subtypeOf(resolved, MENU) || subtypeOf(resolved, CONTAINER_SCREEN) ||
                LEVELS.any { subtypeOf(resolved, it) }
            if (!inWorld) return null
            targetNames += resolved.qualifiedName
        }
        return Leaf(true, "mixin instance hook ${method.nameAsString} on ${targetNames.joinToString()} (instances exist only in a level after binding)")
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

    /** First definitively pre-binding trigger path reaching [start], skipping sites already wrapped by an earlier lazy field transport, or null. */
    private fun preBindingTrigger(start: Exec): String? {
        val visited = HashSet<String>()
        var steps = 0
        fun search(exec: Exec, path: List<String>): String? {
            val id = execKey(exec)
            if (id in provenAfterBinding || !visited.add(id)) return null
            if (++steps > STEP_BUDGET) return null
            val here = path + describe(exec)
            for (pred in predecessors(exec, allowUncalled = true)) {
                when (pred) {
                    is Leaf -> if (!pred.post && pred.preBinding) return (here + pred.reason).joinToString(" <- ")
                    is Site -> if (!isDeferredSite(pred.node)) contextOf(pred.node)?.let { search(it, here + pred.what) }?.let { return it }
                    is Then -> if (pred.exec !is InFunction || !isDeferredSite(pred.exec.function)) search(pred.exec, here + pred.what)?.let { return it }
                }
            }
            return null
        }
        return search(start, emptyList())
    }

    private fun isDeferredSite(node: Node): Boolean {
        var cur: Node? = node
        while (cur != null) {
            if (cur is VariableDeclarator && cur.initializer.map { it === node || it.isAncestorOf(node) }.orElse(false) &&
                (key(cur) in lazyFields || key(cur) in lazyLocals)
            ) return true
            if (cur is Expression && (key(cur) in lazyValues || key(cur) in deferredCodecUnits)) return true
            if (cur is com.github.javaparser.ast.stmt.Statement && key(cur) in lazySliceStmts) return true
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    // ---- Analysis -------------------------------------------------------------------------------------------------------

    fun analyze() = Neo2612Resolution.memoized {
        analyzeDeferredLocalStacks()
        analyzeTypes()
        analyzeInstanceConstructions()
    }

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
                if (afterEnchantingTableLookup(read)) {
                    proofs += "${where(read)} reads the item only after finding an EnchantingTableBlockEntity in a loaded Level"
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

    /** The display source exits before reading the item unless its Level supplies an enchanting table. */
    private fun afterEnchantingTableLookup(read: Expression): Boolean {
        val cost = read.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (cost.nameAsString != "getEnchantmentCost" || cost.arguments.lastOrNull() !== read) return false
        val method = read.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        if (method.parameters.isEmpty()) return false
        val guard = method.body.orElse(null)?.statements?.firstOrNull() as? IfStmt ?: return false
        if (guard.thenStmt !is ReturnStmt || guard.elseStmt.isPresent) return false
        val negated = guard.condition as? UnaryExpr ?: return false
        if (negated.operator != UnaryExpr.Operator.LOGICAL_COMPLEMENT) return false
        val test = (negated.expression as? EnclosedExpr)?.inner as? InstanceOfExpr ?: return false
        val lookup = test.expression as? MethodCallExpr ?: return false
        return lookup.nameAsString == "getSourceBlockEntity" && lookup.arguments.isEmpty() &&
            lookup.scope.orElse(null)?.toString() == method.getParameter(0).nameAsString &&
            test.type.asString() == "EnchantingTableBlockEntity"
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
        return constructorInstanceTransport(type, outside, reasons, "a construction is outside a static field initializer, and ")
    }

    /**
     * Instance ItemStack constructions inside concrete/abstract project classes reachable from a definitively pre-binding trigger
     * (such as renderer providers, DeferredRegister suppliers, `@Mod`, or mod-bus setup events). Mirrors static initializer & enum
     * transport cleanly without reflection: eligible `private final` inline fields or constructor-assigned fields become Guava
     * `Suppliers.memoize` suppliers, and proven post-binding reads gain `.get()`.
     */
    private fun analyzeInstanceConstructions() {
        for (type in typeIndex.values) {
            if (type !is ClassOrInterfaceDeclaration || type.isInterface) continue
            val constructions = try { instanceClassConstructions(type) } catch (failure: RuntimeException) {
                failures += "${type.nameAsString} (${where(type)}): cannot scan its instance initialization: ${failure.message}"
                continue
            }
            if (constructions.isEmpty()) continue
            try { instanceSite(type, constructions) } catch (failure: RuntimeException) {
                failures += "${type.nameAsString} (${where(type)}) constructs an ItemStack when instantiated, and the analysis failed: ${failure.javaClass.simpleName}: ${failure.message}"
            }
        }
    }

    private fun instanceClassConstructions(type: ClassOrInterfaceDeclaration): List<Construction> {
        val found = mutableListOf<Construction>()
        val initScanner = Scanner(null, descendProjectTypes = false)
        for (member in type.members) when (member) {
            is FieldDeclaration -> if (!member.isStatic) for (variable in member.variables) {
                val initializer = variable.initializer.orElse(null) ?: continue
                found += Scanner(variable, descendProjectTypes = false).also { it.walk(initializer, "${type.nameAsString}.${variable.nameAsString}") }.found
            }
            is InitializerDeclaration -> if (!member.isStatic) initScanner.walk(member.body, "${type.nameAsString} instance initializer")
            else -> {}
        }
        found += initScanner.found
        for (constructor in type.constructors) {
            val ctorScanner = Scanner(null, descendProjectTypes = false, constructor = constructor)
            ctorScanner.enter(constructor, "${type.nameAsString} constructor")
            found += ctorScanner.found
        }
        return found
    }

    private fun instanceSite(type: ClassOrInterfaceDeclaration, constructions: List<Construction>) {
        val first = constructions.first()
        val shown = "`${first.node.toString().take(80)}` (${where(first.node)}${if (first.via.contains("->")) ", via ${first.via}" else ""})"
        currentSite = "${type.nameAsString} (${where(type)}, $shown)"
        val hasUnscoped = constructions.any { it.constructor == null }
        val contexts: List<Exec> = if (hasUnscoped) {
            listOf(InConstruction(type, null, null))
        } else {
            constructions.mapNotNull { it.constructor }.distinctBy { key(it) }.map { InConstruction(type, it, null) }
        }
        val failing = contexts.filter { afterBinding(it) != null }
        if (failing.isEmpty()) {
            proofs += "${type.nameAsString} (${where(type)}) constructs ItemStacks when instantiated ($shown); every construction runs after item components are bound, so the construction needs no transport"
            return
        }
        val trigger = failing.firstNotNullOfOrNull { preBindingTrigger(it) } ?: return
        val earlyConstructions = if (hasUnscoped) {
            constructions
        } else {
            val failingCtors = failing.mapNotNull { (it as InConstruction).constructor }.map { key(it) }.toSet()
            constructions.filter { c ->
                val ctor = c.constructor ?: return@filter false
                key(ctor) in failingCtors && preBindingTrigger(InConstruction(type, ctor, null)) != null
            }
        }
        val firstEarly = earlyConstructions.first()
        val shownEarly = "`${firstEarly.node.toString().take(80)}` (${where(firstEarly.node)}${if (firstEarly.via.contains("->")) ", via ${firstEarly.via}" else ""})"
        val reasons = mutableListOf<String>()
        val inlineFields = earlyConstructions.mapNotNull { it.field }.distinctBy { key(it) }
        val outside = earlyConstructions.filter { it.field == null }
        val ctorTransports = if (outside.isEmpty()) emptyList() else constructorInstanceTransport(type, outside, reasons, "").orEmpty()
        val sliceTransport = if (outside.isNotEmpty() && ctorTransports.isEmpty()) {
            constructorSliceTransport(type, outside)?.also { reasons.clear() }
        } else null
        val inlineReads = LinkedHashMap<String, List<Expression>>()
        if (inlineFields.isNotEmpty()) {
            deferredItemStackEffectBlocker()?.let { reasons += it }
        }
        for (variable in inlineFields) {
            val field = variable.parentNode.orElse(null) as? FieldDeclaration
            if (field == null || field.isStatic || !field.isFinal || !field.isPrivate || field.variables.size != 1) {
                reasons += "${variable.nameAsString} is not a private final instance field declared alone"
                continue
            }
            val initializer = variable.initializer.get()
            if (initializer is ThisExpr || initializer.findAll(ThisExpr::class.java).isNotEmpty()) {
                reasons += "the initializer of ${variable.nameAsString} names `this`"
                continue
            }
            val dependence = timingDependence(initializer)
            if (dependence != null) {
                reasons += "the initializer of ${variable.nameAsString} is not timing-pure: $dependence"
                continue
            }
            val uses = fieldReads(type, variable)
            for (read in uses) {
                afterBinding(read)?.let { reasons += "${variable.nameAsString} is read before binding may have happened: $it" }
            }
            inlineReads[key(variable)] = uses
        }
        if (reasons.isEmpty()) {
            for (variable in inlineFields) {
                lazyFields[key(variable)] = "${type.nameAsString}.${variable.nameAsString}"
                inlineReads.getValue(key(variable)).forEach { lazyReads += key(it) }
                proofs += "${type.nameAsString}.${variable.nameAsString} (${where(variable)}) becomes a memoized instance supplier: " +
                    "instantiation is reachable before item components are bound ($trigger), and each of its " +
                    "${inlineReads.getValue(key(variable)).size} reads runs after binding; $ITEM_STACK_CONSTRUCTION_EVIDENCE"
            }
            for (transport in ctorTransports) {
                lazyInstanceFields[key(transport.variable)] = "${type.nameAsString}.${transport.variable.nameAsString}"
                transport.values.forEach { lazyValues += key(it) }
                transport.reads.forEach { lazyReads += key(it) }
                proofs += "${type.nameAsString}.${transport.variable.nameAsString} (${where(transport.variable)}) becomes a memoized instance supplier: " +
                    "instantiation is reachable before item components are bound ($trigger); constructor assignments wrap their " +
                    "timing-pure values in Suppliers.memoize, built on the first of ${transport.reads.size} post-binding reads; $ITEM_STACK_CONSTRUCTION_EVIDENCE"
            }
            if (sliceTransport != null) {
                lazySlices += sliceTransport
                sliceTransport.reads.forEach { lazyReads += key(it) }
                val stmts = sliceTransport.constructor.body.statements
                for (si in sliceTransport.lo..sliceTransport.hi) lazySliceStmts += key(stmts[si])
                proofs += "${type.nameAsString}.${sliceTransport.fieldName} (${where(sliceTransport.variable)}) becomes a memoized instance supplier: " +
                    "instantiation is reachable before item components are bound ($trigger); constructor statements ${sliceTransport.lo + 1}..${sliceTransport.hi + 1} " +
                    "are side-effect-contained and populate only this private final field, wrapped in Suppliers.memoize and built on the first of " +
                    "${sliceTransport.reads.size} post-binding reads; $ITEM_STACK_CONSTRUCTION_EVIDENCE"
            }
            return
        }
        failures += "${type.nameAsString} (${where(type)}) constructs an ItemStack when instantiated on a pre-binding path ($shownEarly): " +
            "$trigger; no exact transport: ${reasons.distinct().take(3).joinToString("; ")}"
    }

    /**
     * Local variables in pre-binding callables whose initializer directly constructs an `ItemStack` (or calls `Item#getDefaultInstance()`),
     * has no observable side effects or checked throws, is never reassigned, and is read solely inside deferred closures (`LambdaExpr` or
     * anonymous class methods that do not run synchronously where written). Rewrites the declaration to `Supplier<T> = Suppliers.memoize(() -> init)`
     * and each deferred read to `.get()`.
     */
    private fun analyzeDeferredLocalStacks() {
        if (deferredItemStackEffectBlocker() != null) return
        for (unit in units) {
            for (callable in unit.findAll(CallableDeclaration::class.java)) {
                val callableBody: BlockStmt? = when (callable) {
                    is MethodDeclaration -> callable.body.orElse(null)
                    is ConstructorDeclaration -> callable.body
                    else -> null
                }
                if (callableBody == null) continue
                val mutatedNames = hashSetOf<String>()
                callableBody.findAll(AssignExpr::class.java).forEach { (it.target as? NameExpr)?.let { n -> mutatedNames += n.nameAsString } }
                callableBody.findAll(UnaryExpr::class.java).forEach { u ->
                    if (isIncDec(u)) (u.expression as? NameExpr)?.let { n -> mutatedNames += n.nameAsString }
                }
                val ownerName = callable.findAncestor(TypeDeclaration::class.java).map { it.nameAsString }.orElse("?")
                for (block in callableBody.findAll(BlockStmt::class.java)) {
                    for (declIndex in block.statements.indices) {
                        val stmt = block.statements[declIndex] as? ExpressionStmt ?: continue
                        val vde = stmt.expression as? VariableDeclarationExpr ?: continue
                        if (vde.variables.size != 1) continue
                        val variable = vde.getVariable(0)
                        val init = variable.initializer.orElse(null) ?: continue
                        if (isDeferredSite(variable)) continue
                        if (variable.type.isPrimitiveType || variable.type.isVarType) continue
                        if (!isDirectItemStackConstruction(init)) continue
                        val trigger = afterBinding(variable) ?: continue
                        if (!safeDeferredLocalInitializer(init, mutatedNames)) continue
                        val reads = localReferencesInBlock(variable, block, declIndex) ?: continue
                        if (reads.isEmpty()) continue
                        if (reads.any { enclosingDeferredClosure(it, block) == null }) continue
                        lazyLocals[key(variable)] = "$ownerName.${variable.nameAsString}"
                        reads.forEach { lazyReads += key(it) }
                        proofs += "$ownerName.${variable.nameAsString} (${where(variable)}) becomes a memoized local supplier: " +
                            "its declaration runs on a pre-binding path ($trigger) while all ${reads.size} reads happen inside " +
                            "deferred closures; $ITEM_STACK_CONSTRUCTION_EVIDENCE"
                    }
                }
            }
        }
    }

    private fun isIncDec(unary: UnaryExpr): Boolean =
        unary.operator == UnaryExpr.Operator.PREFIX_INCREMENT ||
            unary.operator == UnaryExpr.Operator.POSTFIX_INCREMENT ||
            unary.operator == UnaryExpr.Operator.PREFIX_DECREMENT ||
            unary.operator == UnaryExpr.Operator.POSTFIX_DECREMENT

    private fun isDirectItemStackConstruction(expr: Expression): Boolean {
        var found = false
        fun walkSync(node: Node) {
            if (found) return
            when (node) {
                is LambdaExpr, is MethodReferenceExpr, is TypeDeclaration<*> -> return
                is ObjectCreationExpr -> {
                    val created = createdType(node)
                    if (!exempt(node) && (created == ITEM_STACK || (created == null && node.type.nameAsString == "ItemStack"))) {
                        found = true
                        return
                    }
                    node.scope.ifPresent(::walkSync)
                    node.arguments.forEach(::walkSync)
                    return
                }
                is MethodCallExpr -> {
                    if (!exempt(node) && node.nameAsString == "getDefaultInstance" && node.arguments.isEmpty()) {
                        val owner = runCatching { resolve(node)?.declaringType()?.qualifiedName }.getOrNull()
                        if (owner == "net.minecraft.world.item.Item") {
                            found = true
                            return
                        }
                    }
                }
            }
            for (child in node.childNodes) walkSync(child)
        }
        walkSync(expr)
        return found
    }

    private fun isUncheckedException(type: ResolvedType): Boolean {
        val decl = runCatching { type.asReferenceType().typeDeclaration.orElse(null) }.getOrNull() ?: return false
        return subtypeOf(decl, "java.lang.RuntimeException") || subtypeOf(decl, "java.lang.Error")
    }

    private fun safeDeferredLocalInitializer(init: Expression, mutatedNames: Set<String>): Boolean {
        for (node in init.findAll(Node::class.java)) {
            when (node) {
                is AssignExpr, is ThisExpr, is SuperExpr, is ThrowStmt, is ReturnStmt, is BreakStmt, is ContinueStmt, is LambdaExpr -> return false
                is UnaryExpr -> if (isIncDec(node)) return false
                is ObjectCreationExpr -> {
                    if (node.anonymousClassBody.isPresent) return false
                    val ctor = resolveConstructor(node)
                    if (ctor != null && ctor.specifiedExceptions.any { !isUncheckedException(it) }) return false
                }
                is MethodCallExpr -> {
                    val name = node.nameAsString
                    if (name in MUTATING_CALL_NAMES || name.startsWith("register")) return false
                    val method = resolve(node)
                    if (method != null) {
                        if (method.returnType.isVoid) return false
                        if (method.specifiedExceptions.any { !isUncheckedException(it) }) return false
                    }
                }
                is NameExpr -> {
                    if (node.nameAsString in mutatedNames) return false
                    if (qualifier(node) || typeName(node)) continue
                    val sym = runCatching { node.resolve() }.getOrNull() ?: return false
                    if (sym.isEnumConstant) continue
                    val field = resolveField(node)
                    if (field != null) {
                        if (!(field.isStatic && finalField(field))) return false
                    } else if (sym.isVariable || sym.isParameter) {
                        val symType = runCatching { sym.type }.getOrNull() ?: return false
                        if (!symType.isPrimitive) {
                            val qn = runCatching { symType.asReferenceType().qualifiedName }.getOrNull() ?: return false
                            if (qn !in IMMUTABLE_LOCAL_PARAM_TYPES) return false
                        }
                    } else {
                        return false
                    }
                }
                is FieldAccessExpr -> {
                    if (qualifier(node) || typeName(node)) continue
                    val sym = runCatching { Neo2612Resolution.field(node, types) }.getOrNull()
                    if (sym != null && sym.isEnumConstant) continue
                    val field = resolveField(node) ?: return false
                    if (!(field.isStatic && finalField(field))) return false
                }
            }
        }
        return true
    }

    private fun localReferencesInBlock(variable: VariableDeclarator, block: BlockStmt, declIndex: Int): List<Expression>? {
        val varName = variable.nameAsString
        val refs = mutableListOf<Expression>()
        var aborted = false

        fun walk(node: Node) {
            if (aborted) return
            when (node) {
                is TypePatternExpr -> if (node.nameAsString == varName) { aborted = true; return }
                is VariableDeclarator -> if (node !== variable && node.nameAsString == varName) { aborted = true; return }
                is CatchClause -> if (node.parameter.nameAsString == varName) return
                is LambdaExpr -> {
                    if (node.parameters.any { it.nameAsString == varName }) return
                    walk(node.body)
                    return
                }
                is ObjectCreationExpr -> {
                    node.scope.ifPresent(::walk)
                    node.arguments.forEach(::walk)
                    node.anonymousClassBody.ifPresent { members ->
                        val shadowsField = members.filterIsInstance<FieldDeclaration>().any { f -> f.variables.any { it.nameAsString == varName } }
                        if (shadowsField) return@ifPresent
                        members.forEach { walk(it) }
                    }
                    return
                }
                is TypeDeclaration<*> -> {
                    val shadowsField = node.fields.any { f -> f.variables.any { it.nameAsString == varName } }
                    if (shadowsField) return
                }
                is MethodDeclaration -> {
                    if (node.parameters.any { it.nameAsString == varName }) return
                }
                is ConstructorDeclaration -> {
                    if (node.parameters.any { it.nameAsString == varName }) return
                }
                is NameExpr -> if (node.nameAsString == varName) {
                    val p = node.parentNode.orElse(null)
                    if ((p is AssignExpr && p.target === node) || (p is UnaryExpr && isIncDec(p))) {
                        aborted = true
                        return
                    }
                    val sym = runCatching { node.resolve() }.getOrNull()
                    if (sym != null) {
                        if (sym.isType || sym.isField || sym.isParameter) return
                        if (sym is JavaParserVariableDeclaration && sym.variableDeclarator !== variable) {
                            aborted = true
                            return
                        }
                    }
                    refs += node
                    return
                }
            }
            for (child in node.childNodes) walk(child)
        }

        for (i in (declIndex + 1) until block.statements.size) {
            walk(block.statements[i])
            if (aborted) return null
        }
        return refs
    }

    private fun enclosingDeferredClosure(read: Expression, block: BlockStmt): Expression? {
        var cur: Node? = read.parentNode.orElse(null)
        while (cur != null && cur !== block) {
            when (cur) {
                is LambdaExpr -> if (!closureRunsWhereWritten(cur)) return cur
                is MethodDeclaration -> {
                    val parent = cur.parentNode.orElse(null)
                    if (parent is ObjectCreationExpr && parent.anonymousClassBody.isPresent && !closureRunsWhereWritten(parent)) {
                        return parent
                    }
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    private fun projectCallableTargets(method: MethodDeclaration): List<MethodDeclaration> {
        val out = linkedSetOf<MethodDeclaration>()
        out += method
        out += projectOverrides(method)
        if (!method.isStatic && !method.isPrivate && !method.isFinal) {
            val owner = (method.parentNode.orElse(null) as? TypeDeclaration<*>)?.fullyQualifiedName?.orElse(null)
            if (owner != null) {
                val queue = ArrayDeque<TypeDeclaration<*>>(subclasses[owner].orEmpty() + implementations[owner].orEmpty())
                val seen = HashSet<String>()
                while (queue.isNotEmpty()) {
                    val type = queue.removeFirst()
                    val name = type.fullyQualifiedName.orElse(null) ?: continue
                    if (!seen.add(name)) continue
                    out += type.methods.filter { it.nameAsString == method.nameAsString && it.parameters.size == method.parameters.size }
                    queue += subclasses[name].orEmpty()
                    queue += implementations[name].orEmpty()
                }
            }
        }
        return out.toList()
    }

    private fun closureRunsWhereWritten(closure: Expression): Boolean {
        if (runsWhereWritten(closure)) return true
        val held = use(closure)
        val parent = held.parentNode.orElse(null)
        if (parent is MethodCallExpr && parent.arguments.any { it === held }) {
            val index = parent.arguments.indexOfFirst { it === held }
            val method = resolve(parent)
            if (method == null) {
                return parent.nameAsString in IMMEDIATE_UNRESOLVED_CALL_NAMES
            }
            val declaration = mine(method)
            if (declaration != null) {
                return projectCallableTargets(declaration).any { invokes(it, index) }
            }
        }
        return false
    }

    private fun deferredItemStackEffectBlocker(): String? {
        // The deferred construction's own effects: its virtual calls and the default components it copies.
        for (unit in units) {
            unit.findAll(MethodDeclaration::class.java).firstOrNull { it.parameters.isEmpty() && it.nameAsString in setOf("asItem", "builtInRegistryHolder") }?.let {
                return "${it.nameAsString}() (${where(it)}) is declared in the project, and the deferred ItemStack constructor calls it"
            }
            unit.findAll(com.github.javaparser.ast.body.Parameter::class.java).firstOrNull { it.type.asString().substringAfterLast('.') == "ModifyDefaultComponentsEvent" }
                ?.let { return "the project modifies item default components (${where(it)}), which 1.21.1 copied at the construction" }
        }
        return null
    }

    private fun constructorInstanceTransport(type: TypeDeclaration<*>, outside: List<Construction>,
                                             reasons: MutableList<String>, reasonPrefix: String): List<InstanceTransport>? {
        fun refuse(why: String): List<InstanceTransport>? { reasons += "$reasonPrefix$why"; return null }
        val owner = type.fullyQualifiedName.orElse(null) ?: return refuse("${type.nameAsString} has no qualified name")
        val fields = LinkedHashMap<String, VariableDeclarator>()
        for (construction in outside) {
            val node = construction.node
            val constructor = node.findAncestor(ConstructorDeclaration::class.java).orElse(null)?.takeIf { it.parentNode.orElse(null) === type }
                ?: return refuse("`$node` (${where(node)}) is not in a constructor of ${type.nameAsString}")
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
        deferredItemStackEffectBlocker()?.let { return refuse(it) }
        val transports = mutableListOf<InstanceTransport>()
        for (variable in fields.values) {
            val values = mutableListOf<Expression>()
            for (assignment in units.flatMap { it.findAll(AssignExpr::class.java) }) {
                val resolvedTarget = resolveField(assignment.target)?.let { mine(it) } ?: continue
                if (key(resolvedTarget) != key(variable)) continue
                val target = instanceField(assignment.target, owner)
                val statement = assignment.parentNode.orElse(null) as? ExpressionStmt
                val constructor = statement?.parentNode?.orElse(null)?.parentNode?.orElse(null) as? ConstructorDeclaration
                if (target == null || assignment.operator != AssignExpr.Operator.ASSIGN || constructor == null || constructor.parentNode.orElse(null) !== type ||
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

    /**
     * Generic constructor-slice lazy supplier transport: when every pre-binding ItemStack construction in a constructor
     * lies inside a single contiguous top-level statement slice (indices `lo` to `hi`) that initializes one `private final`
     * instance field `f` (declared alone without initializer, assigned nowhere else), with no observable side effects,
     * no escaping locals, only read-only inputs, and all external reads proven post-binding, wrap the slice in
     * `this.f = Suppliers.memoize(() -> { ... })` and rewrite external reads to `.get()`.
     */
    private fun constructorSliceTransport(type: ClassOrInterfaceDeclaration, outside: List<Construction>): SliceTransport? {
        if (deferredItemStackEffectBlocker() != null) return null
        val owner = type.fullyQualifiedName.orElse(null) ?: return null
        val ctors = outside.mapNotNull { it.node.findAncestor(ConstructorDeclaration::class.java).orElse(null) }
            .distinctBy { key(it) }
        val ctor = ctors.singleOrNull()?.takeIf { it.parentNode.orElse(null) === type } ?: return null
        val stmts = ctor.body.statements
        val topIndices = outside.map { c ->
            stmts.indexOfFirst { s -> s === c.node || s.isAncestorOf(c.node) }
        }
        if (topIndices.any { it < 0 }) return null
        var lo = topIndices.min()
        var hi = topIndices.max()

        val topLevelLocals = mutableMapOf<String, Int>()
        for (i in stmts.indices) {
            val vde = (stmts[i] as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: continue
            for (v in vde.variables) topLevelLocals[v.nameAsString] = i
        }
        fun expandLo() {
            var changed = true
            while (changed) {
                changed = false
                val sliceLocals = stmts.subList(lo, hi + 1).flatMap { it.findAll(VariableDeclarator::class.java) }
                    .map { it.nameAsString }.toSet()
                for (i in lo..hi) {
                    for (n in stmts[i].findAll(NameExpr::class.java)) {
                        if (n.nameAsString in sliceLocals) continue
                        val declIdx = topLevelLocals[n.nameAsString]
                        if (declIdx != null && declIdx < lo) {
                            lo = declIdx
                            changed = true
                        }
                    }
                }
            }
        }
        expandLo()

        fun targetFieldOfAssign(assign: AssignExpr): VariableDeclarator? {
            val rawTarget = when (val t = assign.target) {
                is com.github.javaparser.ast.expr.ArrayAccessExpr -> t.name
                else -> t
            }
            return instanceField(rawTarget, owner)
        }
        val assignedInInitial = stmts.subList(lo, hi + 1).flatMap { it.findAll(AssignExpr::class.java) }
            .mapNotNull(::targetFieldOfAssign).distinctBy { key(it) }
        val fieldVar = if (assignedInInitial.size == 1) {
            assignedInInitial.single()
        } else if (assignedInInitial.isEmpty()) {
            val localNames = stmts.subList(lo, hi + 1).flatMap { it.findAll(VariableDeclarator::class.java) }
                .map { it.nameAsString }.toSet()
            var candidate: VariableDeclarator? = null
            var cur = hi + 1
            while (cur < stmts.size) {
                val stmtFields = stmts[cur].findAll(AssignExpr::class.java).mapNotNull(::targetFieldOfAssign).distinctBy { key(it) }
                val usesLocal = stmts[cur].findAll(NameExpr::class.java).any { it.nameAsString in localNames }
                if (stmtFields.size == 1 && (candidate == null || key(candidate) == key(stmtFields.single())) &&
                    (usesLocal || (candidate != null && stmts[cur].findAll(NameExpr::class.java).any { it.nameAsString == candidate!!.nameAsString }))
                ) {
                    candidate = stmtFields.single()
                    hi = cur
                    cur++
                } else break
            }
            candidate ?: return null
        } else return null

        val fieldDecl = fieldVar.parentNode.orElse(null) as? FieldDeclaration ?: return null
        if (fieldDecl.parentNode.orElse(null) !== type || fieldDecl.isStatic || !fieldDecl.isFinal || !fieldDecl.isPrivate ||
            fieldDecl.variables.size != 1 || fieldVar.initializer.isPresent
        ) return null
        val fieldName = fieldVar.nameAsString
        expandLo()

        val declaredInSlice = mutableSetOf<String>()
        for (i in lo..hi) {
            val vde = (stmts[i] as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: continue
            vde.variables.forEach { declaredInSlice += it.nameAsString }
        }
        for (i in (hi + 1) until stmts.size) {
            if (stmts[i].findAll(NameExpr::class.java).any { it.nameAsString in declaredInSlice }) return null
        }

        val allSliceLocals = stmts.subList(lo, hi + 1).flatMap { it.findAll(VariableDeclarator::class.java) }
            .map { it.nameAsString }.toSet()
        val sliceLambdaParams = stmts.subList(lo, hi + 1).flatMap { it.findAll(LambdaExpr::class.java) }
            .flatMap { it.parameters.map { p -> p.nameAsString } }.toSet()
        if (fieldName in allSliceLocals || fieldName in sliceLambdaParams) return null
        val ctorAssigned = ctor.body.findAll(AssignExpr::class.java).mapNotNull { (it.target as? NameExpr)?.nameAsString }.toSet() +
            ctor.body.findAll(UnaryExpr::class.java).mapNotNull { (it.expression as? NameExpr)?.nameAsString }
        val immutableCtorParams = ctor.parameters.map { it.nameAsString }.filter { it !in ctorAssigned }.toSet()

        val sliceNodes = stmts.subList(lo, hi + 1).toList()
        fun inSlice(node: Node): Boolean = sliceNodes.any { it === node || it.isAncestorOf(node) }
        for (assign in units.flatMap { it.findAll(AssignExpr::class.java) }) {
            val rawTarget = if (assign.target is com.github.javaparser.ast.expr.ArrayAccessExpr) {
                (assign.target as com.github.javaparser.ast.expr.ArrayAccessExpr).name
            } else assign.target
            val resolvedTarget = resolveField(rawTarget)?.let { mine(it) } ?: continue
            if (key(resolvedTarget) != key(fieldVar)) continue
            if (!inSlice(assign) || assign.operator != AssignExpr.Operator.ASSIGN) return null
        }

        val allRefs = nameIndex[fieldName].orEmpty().filter { reference ->
            val field = resolveField(reference) ?: return@filter false
            !field.isStatic && runCatching { field.declaringType().qualifiedName }.getOrNull() == owner && field.name == fieldName
        }
        val externalReads = mutableListOf<Expression>()
        for (ref in allRefs) {
            if (inSlice(ref)) continue
            if (ref.findAncestor(ConstructorDeclaration::class.java).orElse(null) === ctor) return null
            if (ref.parentNode.orElse(null).let { it is AssignExpr && it.target === ref }) continue
            if (afterBinding(ref) != null) return null
            externalReads += ref
        }

        fun isReadOnlyOwnField(fName: String): Boolean {
            val fDecl = type.fields.firstOrNull { !it.isStatic && it.isFinal && it.isPrivate && it.variables.size == 1 && it.getVariable(0).nameAsString == fName }
                ?: return false
            val fVar = fDecl.getVariable(0)
            val initBeforeLo = fVar.initializer.isPresent || (0 until lo).any { idx ->
                stmts[idx].findAll(AssignExpr::class.java).any { a -> instanceField(a.target, owner)?.let { key(it) == key(fVar) } == true }
            }
            if (!initBeforeLo) return false
            for (assign in units.flatMap { it.findAll(AssignExpr::class.java) }) {
                val isElemWrite = assign.target is com.github.javaparser.ast.expr.ArrayAccessExpr
                val rawT = if (isElemWrite) (assign.target as com.github.javaparser.ast.expr.ArrayAccessExpr).name else assign.target
                val resolved = resolveField(rawT)?.let { mine(it) } ?: continue
                if (key(resolved) != key(fVar)) continue
                if (isElemWrite) return false
                if (assign.findAncestor(ConstructorDeclaration::class.java).orElse(null) !== ctor) return false
                if (inSlice(assign)) return false
            }
            if (fVar.type.isArrayType) {
                val returned = type.findAll(ReturnStmt::class.java).any { ret ->
                    ret.findAll(NameExpr::class.java).any { it.nameAsString == fName } ||
                        ret.findAll(FieldAccessExpr::class.java).any { it.nameAsString == fName && it.scope is ThisExpr }
                }
                if (returned) return false
            }
            return true
        }

        val allowedLocalTypes = setOf(
            ITEM_STACK,
            "java.util.ArrayList",
            "java.util.LinkedList",
            "java.util.HashSet",
            "java.util.LinkedHashSet",
            "java.util.HashMap",
            "java.util.LinkedHashMap",
            "net.minecraft.nbt.CompoundTag"
        ) + PURE_CONSTRUCTIONS
        val allowedLocalMutators = setOf(
            "add", "get", "size", "isEmpty", "put", "putInt", "putString", "putBoolean", "putFloat", "putDouble", "putLong",
            "setDamageValue", "setCount"
        )
        val allowedSliceCalls = PURE_CALLS + setOf(
            "java.lang.String.split",
            "java.lang.Integer.parseInt",
            "java.lang.Long.parseLong",
            "java.lang.Double.parseDouble",
            "java.lang.Float.parseFloat",
            "java.lang.Boolean.parseBoolean",
            "net.minecraft.resources.ResourceLocation.parse",
            "net.minecraft.resources.Identifier.parse",
            "net.minecraft.core.Registry.getHolder",
            "net.minecraft.core.Registry.get",
            "net.minecraft.core.Registry.getOptional",
            "net.minecraft.core.DefaultedRegistry.get",
            "net.minecraft.core.Holder.value",
            "java.util.Optional.ifPresent",
            "java.util.Optional.map",
            "java.util.Optional.orElse",
            "java.util.Arrays.asList",
            "java.util.Arrays.copyOf",
            "net.minecraft.Util.make"
        )
        val localCreatedVars = mutableSetOf<String>()
        for (stmt in sliceNodes) {
            for (v in stmt.findAll(VariableDeclarator::class.java)) {
                val init = v.initializer.orElse(null)
                if (init is ObjectCreationExpr && createdType(init) in allowedLocalTypes) {
                    localCreatedVars += v.nameAsString
                }
            }
        }
        val sliceLocalAndParamNames = allSliceLocals + sliceLambdaParams + immutableCtorParams

        for (stmt in sliceNodes) {
            if (stmt.findAll(ReturnStmt::class.java).isNotEmpty()) return null
            if (stmt.findAll(ThrowStmt::class.java).isNotEmpty()) return null
            for (brk in stmt.findAll(BreakStmt::class.java)) {
                if (brk.label.isPresent || brk.findAncestor(com.github.javaparser.ast.stmt.ForStmt::class.java).orElse(null)?.let(::inSlice) != true &&
                    brk.findAncestor(com.github.javaparser.ast.stmt.ForEachStmt::class.java).orElse(null)?.let(::inSlice) != true &&
                    brk.findAncestor(com.github.javaparser.ast.stmt.WhileStmt::class.java).orElse(null)?.let(::inSlice) != true &&
                    brk.findAncestor(com.github.javaparser.ast.stmt.SwitchStmt::class.java).orElse(null)?.let(::inSlice) != true
                ) return null
            }
            for (cont in stmt.findAll(ContinueStmt::class.java)) {
                if (cont.label.isPresent || cont.findAncestor(com.github.javaparser.ast.stmt.ForStmt::class.java).orElse(null)?.let(::inSlice) != true &&
                    cont.findAncestor(com.github.javaparser.ast.stmt.ForEachStmt::class.java).orElse(null)?.let(::inSlice) != true &&
                    cont.findAncestor(com.github.javaparser.ast.stmt.WhileStmt::class.java).orElse(null)?.let(::inSlice) != true
                ) return null
            }
            for (assign in stmt.findAll(AssignExpr::class.java)) {
                if (assign.operator != AssignExpr.Operator.ASSIGN) return null
                val rawT = if (assign.target is com.github.javaparser.ast.expr.ArrayAccessExpr) {
                    (assign.target as com.github.javaparser.ast.expr.ArrayAccessExpr).name
                } else assign.target
                val isTargetField = instanceField(rawT, owner)?.let { key(it) == key(fieldVar) } == true
                val isLocal = rawT is NameExpr && rawT.nameAsString in allSliceLocals
                if (!isTargetField && !isLocal) return null
            }
            for (u in stmt.findAll(UnaryExpr::class.java)) {
                if (isIncDec(u)) {
                    val n = u.expression as? NameExpr ?: return null
                    if (n.nameAsString !in allSliceLocals) return null
                }
            }
            for (creation in stmt.findAll(ObjectCreationExpr::class.java)) {
                if (creation.anonymousClassBody.isPresent) return null
                val created = createdType(creation) ?: return null
                if (created !in allowedLocalTypes) return null
            }
            for (lambda in stmt.findAll(LambdaExpr::class.java)) {
                val pCall = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return null
                val pm = resolve(pCall) ?: return null
                val idx = pCall.arguments.indexOfFirst { it === lambda }
                if (idx < 0 || librarySink(pm, idx) != Sink.Immediate) return null
            }
            for (call in stmt.findAll(MethodCallExpr::class.java)) {
                val method = resolve(call) ?: return null
                val mOwner = runCatching { method.declaringType().qualifiedName }.getOrDefault("?")
                val qn = "$mOwner.${method.name}"
                if (qn in allowedSliceCalls) continue
                val scope = call.scope.orElse(null)
                val isLocalReceiver = when {
                    scope is NameExpr && scope.nameAsString in localCreatedVars -> true
                    scope is NameExpr && scope.nameAsString in sliceLambdaParams -> true
                    scope is ObjectCreationExpr && createdType(scope) in allowedLocalTypes -> true
                    else -> false
                }
                val isAllowedMutator = method.name in allowedLocalMutators && isLocalReceiver
                val isRegistryHolderRead = method.name == "getHolder" &&
                    subtypeOf(runCatching { method.declaringType() }.getOrNull(), "net.minecraft.core.Registry")
                val isHolderValueRead = method.name == "value" && method.numberOfParams == 0 &&
                    subtypeOf(runCatching { method.declaringType() }.getOrNull(), "net.minecraft.core.Holder")
                if (!isAllowedMutator && !isRegistryHolderRead && !isHolderValueRead) return null
            }
            for (expr in stmt.findAll(Expression::class.java)) {
                when (expr) {
                    is NameExpr -> {
                        if (expr.nameAsString in sliceLocalAndParamNames) continue
                        if (expr.nameAsString == fieldName && instanceField(expr, owner)?.let { key(it) == key(fieldVar) } == true) continue
                        if (runCatching { expr.resolve().isEnumConstant }.getOrDefault(false)) continue
                        val f = resolveField(expr)
                        if (f == null && (qualifier(expr) || typeName(expr))) continue
                        if (f != null && f.isStatic && finalField(f)) continue
                        if (f != null && !f.isStatic && runCatching { f.declaringType().qualifiedName }.getOrNull() == owner && isReadOnlyOwnField(f.name)) continue
                        return null
                    }
                    is FieldAccessExpr -> {
                        if (expr.nameAsString == "length") {
                            val sc = expr.scope
                            val isArrayScope = (sc is NameExpr && sc.nameAsString in sliceLocalAndParamNames) ||
                                (sc is NameExpr && isReadOnlyOwnField(sc.nameAsString)) ||
                                (sc is FieldAccessExpr && sc.scope is ThisExpr && isReadOnlyOwnField(sc.nameAsString)) ||
                                runCatching { Neo2612Resolution.type(sc, types).isArray }.getOrDefault(false)
                            if (isArrayScope) continue
                        }
                        if (expr.scope is ThisExpr && expr.nameAsString == fieldName) continue
                        if (expr.scope is ThisExpr && isReadOnlyOwnField(expr.nameAsString)) continue
                        if (runCatching { Neo2612Resolution.field(expr, types).isEnumConstant }.getOrDefault(false)) continue
                        val f = resolveField(expr)
                        if (f == null && (qualifier(expr) || typeName(expr))) continue
                        if (f != null && f.isStatic && finalField(f)) continue
                        return null
                    }
                }
            }
        }
        return SliceTransport(fieldVar, ctor, key(fieldVar), key(ctor), lo, hi, externalReads, fieldName, type.nameAsString)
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
        if (lazyFields.isEmpty() && lazyInstanceFields.isEmpty() && lazySlices.isEmpty() && lazyLocals.isEmpty() && deferredCodecUnits.isEmpty()) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        for (arg in unit.findAll(Expression::class.java).filter { key(it) in deferredCodecUnits }) {
            val lambda = StaticJavaParser.parseExpression<LambdaExpr>("() -> null")
            reprints += lambda
            actions += {
                check(arg.replace(lambda)) { "cannot defer Codec.unit argument `$arg`" }
                (lambda.body as ExpressionStmt).setExpression(arg)
            }
        }
        // The new expressions wrap nodes other rules may still rewrite; they are reprinted once every rewrite ran (the lexical
        // printer does not observe edits inside a node created by a rule).
        for (variable in unit.findAll(VariableDeclarator::class.java)) {
            if (key(variable) in lazyLocals) {
                val memoized = StaticJavaParser.parseExpression<MethodCallExpr>("$GUAVA_SUPPLIERS.memoize(() -> null)")
                reprints += memoized
                actions += {
                    val initializer = variable.initializer.orElseThrow()
                    val declared = variable.type.toString()
                    val supplierType = StaticJavaParser.parseClassOrInterfaceType("java.util.function.Supplier<$declared>")
                    val decl = variable.parentNode.orElse(null) as? VariableDeclarationExpr
                    val stmt = decl?.parentNode?.orElse(null) as? ExpressionStmt
                    if (decl != null && decl.variables.size == 1 && stmt != null) {
                        val skeleton = decl.clone()
                        skeleton.getVariable(0).setType(supplierType)
                        skeleton.getVariable(0).setInitializer(NullLiteralExpr())
                        val freshStmt = LexicalPreservingPrinter.setup(
                            StaticJavaParser.parseStatement("$skeleton;").asExpressionStmt()
                        )
                        check(stmt.replace(freshStmt)) { "cannot replace local declaration of ${variable.nameAsString}" }
                        val freshInit = freshStmt.expression.asVariableDeclarationExpr().getVariable(0).initializer.orElseThrow()
                        check(freshInit.replace(memoized)) { "cannot replace local initializer of ${variable.nameAsString}" }
                    } else {
                        variable.setType(supplierType)
                        check(initializer.replace(memoized)) { "cannot replace local initializer of ${variable.nameAsString}" }
                    }
                    ((memoized.getArgument(0) as LambdaExpr).body as ExpressionStmt).setExpression(initializer)
                }
                continue
            }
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
        // Constructor-slice lazy supplier transports (constructorSliceTransport).
        // Match by structural `key(...)` because `plan` receives a fresh printer CompilationUnit.
        for (slice in lazySlices) {
            val ctorInUnit = unit.findAll(ConstructorDeclaration::class.java).firstOrNull { key(it) == slice.ctorKey } ?: continue
            val fieldVarInUnit = unit.findAll(VariableDeclarator::class.java).firstOrNull { key(it) == slice.fieldKey } ?: continue
            val memoized = StaticJavaParser.parseExpression<MethodCallExpr>("$GUAVA_SUPPLIERS.memoize(() -> { return null; })")
            reprints += memoized
            actions += {
                val declared = fieldVarInUnit.type.toString()
                val supplierType = StaticJavaParser.parseClassOrInterfaceType("java.util.function.Supplier<$declared>")
                val field = fieldVarInUnit.parentNode.orElse(null) as? FieldDeclaration
                if (field != null && field.variables.size == 1 && fieldVarInUnit.initializer.isEmpty) {
                    val skeleton = field.clone()
                    skeleton.getVariable(0).setType(supplierType)
                    val freshField = LexicalPreservingPrinter.setup(
                        StaticJavaParser.parseBodyDeclaration(skeleton.toString()).asFieldDeclaration()
                    )
                    check(field.replace(freshField)) { "cannot replace slice field declaration of ${slice.fieldName}" }
                } else {
                    fieldVarInUnit.setType(supplierType)
                }
                val stmts = ctorInUnit.body.statements
                val moved = (slice.lo..slice.hi).map { stmts[it] }
                val resultLocal = "modporterLazyResult"
                val lambdaBlock = (memoized.getArgument(0) as LambdaExpr).body.asBlockStmt()
                lambdaBlock.statements.clear()
                lambdaBlock.addStatement(StaticJavaParser.parseStatement("$declared $resultLocal = null;"))
                val assignStmt = StaticJavaParser.parseStatement("this.${slice.fieldName} = null;").asExpressionStmt()
                assignStmt.expression.asAssignExpr().setValue(memoized)
                reprints += assignStmt.expression
                check(moved.first().replace(assignStmt)) { "cannot replace slice start for ${slice.fieldName}" }
                for (extra in moved.drop(1)) check(extra.remove()) { "cannot remove moved slice statement for ${slice.fieldName}" }
                for (stmt in moved) {
                    for (assign in stmt.findAll(AssignExpr::class.java)) {
                        val target = assign.target
                        val rawT = if (target is com.github.javaparser.ast.expr.ArrayAccessExpr) target.name else target
                        val matchesField = (rawT is NameExpr && rawT.nameAsString == slice.fieldName) ||
                            (rawT is FieldAccessExpr && rawT.scope is ThisExpr && rawT.nameAsString == slice.fieldName)
                        if (matchesField) {
                            rawT.replace(NameExpr(resultLocal))
                        }
                    }
                    lambdaBlock.addStatement(stmt)
                }
                lambdaBlock.addStatement(StaticJavaParser.parseStatement("return $resultLocal;"))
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
        const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
        /**
         * Bytecode-verified (minecraft-patched-26.1.2.126-merged.jar) read-only EntityEquipment / NonNullList / field
         * getters that never invoke any ItemStack(ItemLike, int) constructor or read an unbound Holder reference.
         */
        val READ_ONLY_STACK_GETTERS = mapOf(
            LIVING_ENTITY to setOf("getItemInHand", "getMainHandItem", "getOffhandItem", "getItemBySlot", "getUseItem"),
            "net.minecraft.world.entity.EntityEquipment" to setOf("get"),
            "net.minecraft.world.entity.player.Inventory" to setOf("getSelectedItem", "getItem"),
            // Bytecode-verified (minecraft-patched-26.1.2.126-merged.jar): ItemStack is final; copy() and copyWithCount(int)
            // return EMPTY when empty, else copy typeHolder()/count/components.copy() without reading holder.components().
            ITEM_STACK to setOf("copy", "copyWithCount"),
            // Verified in neoforge-26.1.2.126-sources.jar: returns this.stacks.get(slot).
            "net.neoforged.neoforge.items.ItemStackHandler" to setOf("getStackInSlot")
        )
        const val I_ITEM_HANDLER = "net.neoforged.neoforge.items.IItemHandler"
        const val REGISTRATE_CLASS = "com.tterrag.registrate.AbstractRegistrate"
        const val REGISTRATE_MENU = "com.tterrag.registrate.AbstractRegistrate.menu"
        const val REGISTRATE_MENU_BUILDER = "com.tterrag.registrate.builders.MenuBuilder"
        const val REGISTRATE_NON_NULL_SUPPLIER = "com.tterrag.registrate.util.nullness.NonNullSupplier"
        const val REGISTRATE_SCREEN_FACTORY = "com.tterrag.registrate.builders.MenuBuilder.ScreenFactory"
        const val SIMPLE_ENTITY_VISUALIZER = "dev.engine_room.flywheel.lib.visualization.SimpleEntityVisualizer"
        const val SIMPLE_ENTITY_VISUALIZER_BUILDER = "dev.engine_room.flywheel.lib.visualization.SimpleEntityVisualizer.Builder"
        const val SIMPLE_ENTITY_VISUALIZER_FACTORY = "dev.engine_room.flywheel.lib.visualization.SimpleEntityVisualizer.Factory"
        const val SIMPLE_ENTITY_VISUALIZER_EVIDENCE =
            "flywheel-neoforge-1.0.7-mc26.1-16.jar (sha256 577d98bf7a6be9dcba9ea70b96b26394b1f4f9e246b7e4c823c59522e5b312cc): " +
                "SimpleEntityVisualizer.Builder#factory stores the factory in this.visualFactory, #apply constructs " +
                "new SimpleEntityVisualizer(visualFactory, skipVanillaRender) and registers it via VisualizerRegistry.setVisualizer, " +
                "and SimpleEntityVisualizer#createVisual is the only caller of visualFactory.create(ctx, entity, partialTick), requiring a live Entity in a loaded level"
        val REGISTRATE_MENU_FACTORIES = setOf(
            "com.tterrag.registrate.builders.MenuBuilder.MenuFactory",
            "com.tterrag.registrate.builders.MenuBuilder.ForgeMenuFactory"
        )
        const val PONDER_STORYBOARD = "net.createmod.ponder.api.scene.PonderStoryBoard"
        const val PONDER_INSTRUCTION = "net.createmod.ponder.foundation.instruction.PonderInstruction"
        const val PONDER_ADD_INSTRUCTION = "net.createmod.ponder.foundation.PonderSceneBuilder.addInstruction"
        val PONDER_STORYBOARD_SINKS = setOf(
            "net.createmod.ponder.api.registration.MultiSceneBuilder.addStoryBoard",
            "net.createmod.ponder.api.registration.PonderSceneRegistrationHelper.addStoryBoard"
        )
        const val PONDER_LEVEL_EVIDENCE = "PonderSceneRegistry#compile (ponder-neoforge-1.0.87+mc1.21.1.jar) constructs " +
            "new PonderLevel(BlockPos.ZERO, Minecraft.getInstance().level) before compileScene runs storyboards/instructions, " +
            "and WrappedLevel.<init> requires a non-null loaded ClientLevel (after item components are bound)"
        val VANILLA_PLAYER_TYPES = setOf(
            "net.minecraft.world.entity.player.Player",
            "net.minecraft.server.level.ServerPlayer",
            "net.minecraft.client.player.AbstractClientPlayer",
            "net.minecraft.client.player.LocalPlayer",
            "net.minecraft.world.entity.Avatar"
        )
        const val GOAL = "net.minecraft.world.entity.ai.goal.Goal"
        const val MENU = "net.minecraft.world.inventory.AbstractContainerMenu"
        const val CONTAINER_SCREEN = "net.minecraft.client.gui.screens.inventory.AbstractContainerScreen"
        const val JEI_PLUGIN = "mezz.jei.api.IModPlugin"
        const val MIXIN_ANNOTATION = "org.spongepowered.asm.mixin.Mixin"
        const val MIXIN_OVERWRITE = "org.spongepowered.asm.mixin.Overwrite"
        val MIXIN_HANDLER_ANNOTATIONS = setOf(
            "org.spongepowered.asm.mixin.injection.Inject",
            "org.spongepowered.asm.mixin.injection.Redirect",
            "org.spongepowered.asm.mixin.injection.ModifyArg",
            "org.spongepowered.asm.mixin.injection.ModifyArgs",
            "org.spongepowered.asm.mixin.injection.ModifyConstant",
            "org.spongepowered.asm.mixin.injection.ModifyVariable",
            MIXIN_OVERWRITE,
            "com.llamalad7.mixinextras.injector.ModifyReturnValue",
            "com.llamalad7.mixinextras.injector.ModifyExpressionValue",
            "com.llamalad7.mixinextras.injector.ModifyReceiver",
            "com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation",
            "com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod"
        )
        const val STEP_BUDGET = 1500
        /** NeoForge interfaces whose methods only entities implement (entity extensions). */
        val ENTITY_INTERFACES = setOf("net.neoforged.neoforge.common.extensions.IEntityExtension", "net.neoforged.neoforge.common.extensions.ILivingEntityExtension")
        val LEVELS = setOf("net.minecraft.world.level.Level", "net.minecraft.server.level.ServerLevel")
        /** Parameter supertypes whose runtime instances carry a loaded Level (verified in minecraft-patched-26.1.2.126.jar). */
        val LEVEL_CONTEXT_TYPES = setOf(
            "net.minecraft.world.level.Level",
            "net.minecraft.world.level.ServerLevelAccessor",
            "net.minecraft.core.dispenser.BlockSource",
            "net.minecraft.world.item.context.UseOnContext",
            "net.minecraft.world.level.storage.loot.LootContext"
        )
        /** Platform callbacks whose Level parameter is @Nullable (1.21.1 sources). */
        val NULLABLE_LEVEL_CALLBACKS = setOf("net.minecraft.client.renderer.block.model.ItemOverrides.resolve",
            "net.minecraft.client.renderer.entity.ItemRenderer.getModel")
        val RENDER_CALLBACKS = mapOf(
            "net.minecraft.client.renderer.blockentity.BlockEntityRenderer.render" to
                "draws a block entity of a level, or of an item stack being rendered",
            "net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer.renderByItem" to
                "draws a non-empty item stack (1.21.1 ItemRenderer.java:112; 26.1.2 ItemModelResolver.java:45)",
            "net.minecraft.client.renderer.entity.EntityRenderer.render" to "draws an entity of a level",
            "net.minecraft.client.renderer.entity.layers.RenderLayer.render" to "draws an entity layer of a level",
            "net.minecraft.client.renderer.entity.layers.StuckInBodyLayer.renderStuckItem" to
                "draws a stuck entity on a living entity of a level (called only from StuckInBodyLayer#render / RenderLayer#render)")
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
            "net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent" to "the client joined a server (after its registries were bound)",
            "net.neoforged.neoforge.client.event.RenderHandEvent" to "the client renders a player's hand in a loaded level",
            "net.neoforged.neoforge.client.event.RenderArmEvent" to "the client renders a player's arm in a loaded level",
            "net.neoforged.neoforge.client.event.RenderLivingEvent" to "the client renders a living entity in a loaded level",
            "net.neoforged.neoforge.client.event.RenderPlayerEvent" to "the client renders a player in a loaded level",
            "net.neoforged.neoforge.client.event.RenderBlockScreenEffectEvent" to "the client renders a block overlay for a player in a loaded level",
            "net.neoforged.neoforge.client.event.RenderNameTagEvent" to "the client renders an entity name tag in a loaded level")
        val JEI_START = setOf("registerItemSubtypes", "registerFluidSubtypes", "registerIngredients", "registerSlotDisplayInterpreters",
            "registerExtraIngredients", "registerIngredientAliases", "registerAdvancedSearch", "registerModInfo", "registerCategories",
            "registerVanillaCategoryExtensions", "registerRecipes", "registerRecipeTransferHandlers", "registerRecipeCatalysts", "registerGuiHandlers",
            "registerAdvanced", "registerRuntime", "onRuntimeAvailable")
        val IMMEDIATE = setOf("net.minecraft.Util.make", "com.mojang.serialization.codecs.RecordCodecBuilder.create",
            "com.mojang.serialization.codecs.RecordCodecBuilder.mapCodec")
        val JDK_IMMEDIATE = setOf("forEach", "computeIfAbsent", "computeIfPresent", "compute", "merge", "replaceAll", "removeIf", "forEachRemaining")
        val IMMEDIATE_UNRESOLVED_CALL_NAMES = JDK_IMMEDIATE + setOf("map", "flatMap", "filter", "anyMatch", "allMatch", "noneMatch", "findFirst", "findAny")
        val MUTATING_CALL_NAMES = setOf("put", "putAll", "add", "addAll", "remove", "removeAll", "clear", "set")
        val IMMUTABLE_LOCAL_PARAM_TYPES = setOf(
            "net.minecraft.world.item.Item",
            "net.minecraft.world.level.block.Block",
            "net.minecraft.world.level.ItemLike",
            "net.minecraft.core.Holder",
            "net.minecraft.resources.ResourceKey",
            "net.minecraft.resources.ResourceLocation",
            "net.minecraft.resources.Identifier",
            "java.lang.String",
            "java.lang.Boolean",
            "java.lang.Byte",
            "java.lang.Short",
            "java.lang.Integer",
            "java.lang.Long",
            "java.lang.Float",
            "java.lang.Double",
            "java.lang.Character"
        )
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
        /** Javap of CommonHooks, ForgeCommonHooks and ServerContext in both CC:Tweaked builds. */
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
                "chunk data received for the client's level (1.21.1 LevelChunk.java:509, 26.1.2 LevelChunk.java:549), after the client's join bound item components",
            "net.minecraft.world.level.block.EntityBlock.newBlockEntity" to
                "an EntityBlock creates a block entity only for a level/chunk: 26.1.2 minecraft_26.1.2_client.jar invokes EntityBlock#newBlockEntity only from LevelChunk and WorldGenRegion (zero callers in neoforge-26.1.2.126); levels load after WorldLoader bound item components",
            "net.minecraft.world.inventory.MenuConstructor.createMenu" to SIMPLE_MENU_PROVIDER_EVIDENCE,
            "net.minecraft.world.level.block.state.BlockBehaviour.updateIndirectNeighbourShapes" to
                "a block updates indirect neighbour shapes only for a loaded level: 26.1.2 minecraft-patched-26.1.2.126-merged.jar " +
                "(sha256 2e9e1ca7bf90b777) invokes Block#updateIndirectNeighbourShapes only from BlockStateBase#updateIndirectNeighbourShapes, " +
                "whose only platform callers are Level#markAndNotifyBlock and PistonBaseBlock#moveBlocks(Level, ...) " +
                "(1.21.1 neoforge-21.1.54-minecraft.jar sha256 c0fd6f16ad4bb3d3 identical; zero callers in " +
                "neoforge-26.1.2.126-universal.jar sha256 6d480a6b83d279b8); levels exist only after WorldLoader or client play-phase join bound item components",
            "net.minecraft.world.level.block.state.BlockBehaviour.updateShape" to
                "a block updates its shape only for a loaded level or worldgen chunk: 26.1.2 minecraft-patched-26.1.2.126-merged.jar " +
                "(sha256 2e9e1ca7bf90b777) invokes Block#updateShape only from BlockStateBase#updateShape, whose only platform callers are " +
                "Block#updateFromNeighbourShapes (PistonMovingBlockEntity#{tick,finalTick}, StructureTemplate#placeInWorld(ServerLevelAccessor, ...), " +
                "LevelChunk#postProcessGeneration(ServerLevel), EndermanLeaveBlockGoal#tick, BlockInput#place(ServerLevel, ...)), " +
                "StructureTemplate#updateShapeAtEdge (StructureTemplate#placeInWorld, TreeFeature(WorldGenLevel, ...)), " +
                "UpgradeData\$BlockFixers 2/4 (UpgradeData#{upgradeSides,upgradeInside}(LevelChunk)), and NeighborUpdater#executeShapeUpdate " +
                "(CollectingNeighborUpdater\$ShapeUpdate#runNext(Level), InstantNeighborUpdater(Level), and LevelAccessor#neighborShapeChanged <- " +
                "BlockStateBase#updateNeighbourShapes [Level#markAndNotifyBlock, ShulkerBoxBlockEntity#doNeighborUpdates(Level, ...), " +
                "BedBlock#setPlacedBy(Level, ...), PistonBaseBlock#{triggerEvent,moveBlocks}(..., Level, ...)] and " +
                "RedStoneWireBlock#updateIndirectNeighbourShapes) (1.21.1 neoforge-21.1.54-minecraft.jar sha256 c0fd6f16ad4bb3d3 identical; " +
                "zero callers in neoforge-26.1.2.126-universal.jar sha256 6d480a6b83d279b8); levels and chunks load only after WorldLoader or client play-phase join bound item components")
        const val BLOCK_ENTITY_TYPE = "net.minecraft.world.level.block.entity.BlockEntityType"
        const val BLOCK_ENTITY_BUILDER_OF = "net.minecraft.world.level.block.entity.BlockEntityType.Builder.of"
        const val BLOCK_ENTITY_FACTORY_EVIDENCE = "BlockEntityType stores its BlockEntitySupplier in a private final factory field invoked only by BlockEntityType#create(BlockPos, BlockState); 26.1.2 minecraft_26.1.2_client.jar invokes BlockEntityType#create only from BlockEntity#loadStatic, LevelChunk and EntityBlock#newBlockEntity (zero callers in neoforge-26.1.2.126); levels load after WorldLoader bound item components"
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
