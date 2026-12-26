package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.EnumConstantDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.nodeTypes.NodeWithArguments
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.BreakStmt
import com.github.javaparser.ast.stmt.ContinueStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.ThrowStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.UnknownType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.declarations.ResolvedTypeParameterDeclaration
import com.github.javaparser.resolution.declarations.ResolvedValueDeclaration
import com.github.javaparser.resolution.logic.FunctionalInterfaceLogic
import com.github.javaparser.resolution.logic.MethodResolutionLogic
import com.github.javaparser.resolution.model.typesystem.ReferenceTypeImpl
import com.github.javaparser.resolution.types.ResolvedReferenceType
import com.github.javaparser.resolution.types.ResolvedType
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFacade
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory

/**
 * Method resolution with proven fallbacks. JavaParser types an implicitly typed lambda parameter of a
 * variable initializer (`SuggestionProvider<CommandSourceStack> p = (context, builder) -> ...`) from the
 * functional method without the variable's type arguments, so `context.getSource()` stays the bare `S`.
 * When resolution fails, the receiver chain is typed as javac types it: such a lambda parameter gets the
 * declared functional type's parameter with its type arguments applied, and each call is solved in its
 * receiver type with the receiver's type arguments applied to its return type. Anything still mentioning a
 * type variable, a shadowed parameter, or an unsupported expression keeps the original failure.
 *
 * Datagen chains add three javac facts: a type name as receiver is a static receiver of that type; a call
 * returning `? extends B` is used through its capture, which is assignable to B; and a call whose argument
 * cannot be typed still has a proven declaration (or result type) when exactly one same-arity overload accepts
 * the typed arguments (or all such overloads return the same type).
 */
internal object Neo2612Resolution {
    /** Shadow relocates constant strings beginning with Guava's package,
     * but source symbols belong to the input project's original classpath. */
    private val sourceGuava = listOf("com", "google", "common").joinToString(".")
    fun guavaOwner(relativeName: String): String = "$sourceGuava.$relativeName"

    fun method(call: MethodCallExpr, types: TypeSolver): ResolvedMethodDeclaration = try {
        call.resolve()
    } catch (failure: RuntimeException) {
        memoized {
            (if (call.scope.isPresent) runCatching { solve(call, types) }.getOrNull() else null)
                ?: implicitLambdaMethod(call, types)
                ?: throw failure
        }
    }

    /** A source-declared functional callback can prove the receiver without a complete javac type inference. */
    private fun implicitLambdaMethod(call: MethodCallExpr, types: TypeSolver): ResolvedMethodDeclaration? = runCatching {
        val scope = call.scope.orElse(null) ?: return@runCatching null
        val receiver = lambdaReceiver(scope, types) ?: (scope as? NameExpr)
            ?.takeIf { enclosingLambdaParameter(it, it.nameAsString) != null }?.let { typeOf(it, types) }
            ?: return@runCatching null
        if (!receiver.isReferenceType) return@runCatching null
        candidates(call, receiver, call.arguments.map { typeOf(it, types) }).singleOrNull()
    }.getOrNull()

    /** Follow only a chain rooted in the exact implicit callback parameter, resolving a unique member at each link. */
    private fun lambdaReceiver(expression: Expression, types: TypeSolver, depth: Int = 0): ResolvedType? {
        if (depth > 16) return null
        return when (expression) {
            is NameExpr -> enclosingLambdaParameter(expression, expression.nameAsString)?.let { (lambda, index) ->
                lambdaParamErasure(lambda, index, types, depth + 1)?.takeIf { it.isReferenceType }
            }
            is EnclosedExpr -> lambdaReceiver(expression.inner, types, depth + 1)
            is MethodCallExpr -> {
                val scope = expression.scope.orElse(null) ?: return null
                val receiver = lambdaReceiver(scope, types, depth + 1) ?: return null
                val method = lambdaChainCandidates(expression, receiver, types).singleOrNull() ?: return null
                val result = receiver.asReferenceType().useThisTypeParametersOnTheGivenType(method.returnType)
                val bound = inferMethodTypeVariables(method, receiver, expression, result, types) ?: result
                bound.takeIf { it.isReferenceType } ?: uniqueMemberBound(expression, bound)
            }
            else -> null
        }
    }

    /**
     * For a callback chain on an intersection return type, do not erase a type variable
     * to its first bound. Only follow an immediately invoked zero-argument method when
     * all contributing upper bounds agree on one declaration and one projected result.
     */
    private fun uniqueMemberBound(expression: MethodCallExpr, result: ResolvedType): ResolvedType? {
        if (!result.isTypeVariable) return null
        val next = expression.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (next.scope.orElse(null) !== expression || next.arguments.isNotEmpty()) return null
        val matches = linkedMapOf<Pair<String, String>, ResolvedType>()
        for (bound in result.asTypeParameter().bounds) {
            if (!bound.isExtends || !bound.type.isReferenceType) return null
            val parent = bound.type.asReferenceType()
            val declaration = parent.typeDeclaration.orElse(null) ?: return null
            if (declaration.allMethods.any { it.name == next.nameAsString && it.declaration.hasVariadicParameter() }) return null
            for (member in candidates(next, parent, emptyList())) {
                if (member.isStatic) return null
                val projected = parent.useThisTypeParametersOnTheGivenType(member.returnType)
                matches[member.qualifiedSignature to projected.describe()] = parent
            }
        }
        return matches.values.singleOrNull()
    }

    /**
     * A poly argument like `TagKey.create(...)` can have a proven result class without inferred type arguments.
     * Its erased class excludes unrelated parameter classes. Keep every overload compatible with that erasure so
     * the chain still refuses when this information cannot select a single declaration.
     */
    private fun lambdaChainCandidates(call: MethodCallExpr, receiver: ResolvedType, types: TypeSolver): List<ResolvedMethodDeclaration> =
        candidates(call, receiver, call.arguments.map { typeOf(it, types) ?: erased(it, types) }, allowPartialTypes = true)

    /**
     * An explicit constructor invocation (`super(...)`, `this(...)`) with a proven fallback. JavaParser types a simple
     * type name through on-demand imports before the member types the class inherits, so in
     * `class Magnet extends Item { Magnet(Properties properties) { super(properties); } }` with `import java.util.*;`
     * it types `properties` as java.util.Properties and finds no Item constructor (TwilightForest OreMagnetItem). javac
     * follows JLS 6.4.1 (a member type, declared or inherited, shadows a type imported on demand) and binds
     * Item(Item.Properties). When resolution fails, the invocation binds among the accessible constructors of its
     * target (the direct superclass for `super`, the class itself for `this`): the source compiled, so the invoked
     * constructor is applicable; when exactly one fixed-arity constructor has the argument count and no
     * variable-arity constructor could take that count, it is that one. Otherwise it is the one same-arity
     * constructor that accepts every argument whose type is known; an argument typed with a simple name that a member
     * type of the class shadows is unknown. A qualified `outer.super(...)` or anything else keeps the failure.
     */
    fun constructor(invocation: com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt, types: TypeSolver? = null):
        com.github.javaparser.resolution.declarations.ResolvedConstructorDeclaration = try {
        invocation.resolve()
    } catch (failure: RuntimeException) {
        runCatching { solveConstructor(invocation, types) }.getOrNull() ?: throw failure
    }

    private fun solveConstructor(invocation: com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt, types: TypeSolver?):
        com.github.javaparser.resolution.declarations.ResolvedConstructorDeclaration? {
        if (invocation.expression.isPresent) return null
        val owner = invocation.findAncestor(com.github.javaparser.ast.body.ConstructorDeclaration::class.java).orElse(null)
            ?.parentNode?.orElse(null) as? com.github.javaparser.ast.body.ClassOrInterfaceDeclaration ?: return null
        val self = owner.resolve()
        val targetType = if (invocation.isThis) ReferenceTypeImpl(self) else {
            val extended = owner.extendedTypes.singleOrNull() ?: return null
            extended.resolve().asReferenceType()
        }
        val target = targetType.typeDeclaration.orElse(null) ?: return null
        val samePackage = target.packageName == self.packageName
        val accessible = target.constructors.filter { constructor ->
            when (constructor.accessSpecifier()) {
                com.github.javaparser.ast.AccessSpecifier.PUBLIC, com.github.javaparser.ast.AccessSpecifier.PROTECTED -> true
                com.github.javaparser.ast.AccessSpecifier.NONE -> samePackage
                com.github.javaparser.ast.AccessSpecifier.PRIVATE -> invocation.isThis
            }
        }
        val arity = invocation.arguments.size
        val fixed = accessible.filter { !it.hasVariadicParameter() && it.numberOfParams == arity }
        val variadic = accessible.any { it.hasVariadicParameter() && it.numberOfParams - 1 <= arity }
        if (!variadic && fixed.size == 1) return fixed.single()
        if (variadic) return null
        // Simple names a member type of the class shadows: JavaParser may have typed them through an import instead.
        val memberTypes = (listOf(self) + self.allAncestors.mapNotNull { it.typeDeclaration.orElse(null) })
            .flatMap { declaration -> runCatching { declaration.internalTypes() }.getOrDefault(emptySet()) }
        fun known(argument: Expression): ResolvedType? {
            val type = (if (types != null) typeOf(argument, types) else runCatching { argument.calculateResolvedType() }.getOrNull()) ?: return null
            if (type.isReferenceType) {
                val name = type.asReferenceType().qualifiedName
                if (memberTypes.any { it.name == name.substringAfterLast('.') && it.qualifiedName != name }) return null
            }
            return type
        }
        val arguments = invocation.arguments.map(::known)
        return fixed.filter { constructor ->
            arguments.withIndex().all { (index, argument) ->
                argument == null || runCatching {
                    targetType.useThisTypeParametersOnTheGivenType(constructor.getParam(index).type).isAssignableBy(argument)
                }.getOrDefault(false)
            }
        }.singleOrNull()
    }

    /**
     * An object creation (`new X(...)`) with the same JLS 6.4.1 member-type fallback as [constructor] on
     * `ExplicitConstructorInvocationStmt`: JavaSymbolSolver fails when an argument is typed with an inherited member
     * type such as `Block.Properties` (which names `BlockBehaviour.Properties`). When `creation.resolve()` throws,
     * accessible constructors of `creation.type` are narrowed by fixed arity and any argument whose type resolves cleanly.
     */
    fun constructor(creation: ObjectCreationExpr, types: TypeSolver? = null):
        com.github.javaparser.resolution.declarations.ResolvedConstructorDeclaration = try {
        creation.resolve()
    } catch (failure: RuntimeException) {
        runCatching { solveCreation(creation, types) }.getOrNull() ?: throw failure
    }

    private fun solveCreation(creation: ObjectCreationExpr, types: TypeSolver?):
        com.github.javaparser.resolution.declarations.ResolvedConstructorDeclaration? {
        if (creation.scope.isPresent) return null
        val caller = creation.findAncestor(TypeDeclaration::class.java).orElse(null)?.resolve() ?: return null
        val targetType = creation.type.resolve().asReferenceType()
        val target = targetType.typeDeclaration.orElse(null) ?: return null
        val samePackage = target.packageName == caller.packageName
        val callerExtends = caller.qualifiedName == target.qualifiedName ||
            caller.allAncestors.any { it.qualifiedName == target.qualifiedName }
        val accessible = target.constructors.filter { constructor ->
            when (constructor.accessSpecifier()) {
                com.github.javaparser.ast.AccessSpecifier.PUBLIC -> true
                com.github.javaparser.ast.AccessSpecifier.PROTECTED ->
                    samePackage || callerExtends || creation.anonymousClassBody.isPresent
                com.github.javaparser.ast.AccessSpecifier.NONE -> samePackage
                com.github.javaparser.ast.AccessSpecifier.PRIVATE ->
                    caller.qualifiedName == target.qualifiedName ||
                        caller.qualifiedName.substringBeforeLast('$') == target.qualifiedName.substringBeforeLast('$')
            }
        }
        val arity = creation.arguments.size
        val fixed = accessible.filter { !it.hasVariadicParameter() && it.numberOfParams == arity }
        val variadic = accessible.any { it.hasVariadicParameter() && it.numberOfParams - 1 <= arity }
        if (!variadic && fixed.size == 1) return fixed.single()
        if (variadic) return null
        val memberTypes = (listOf(caller) + caller.allAncestors.mapNotNull { it.typeDeclaration.orElse(null) })
            .flatMap { declaration -> runCatching { declaration.internalTypes() }.getOrDefault(emptySet()) }
        fun known(argument: Expression): ResolvedType? {
            val type = (if (types != null) typeOf(argument, types) else runCatching { argument.calculateResolvedType() }.getOrNull()) ?: return null
            if (type.isReferenceType) {
                val name = type.asReferenceType().qualifiedName
                if (memberTypes.any { it.name == name.substringAfterLast('.') && it.qualifiedName != name }) return null
            }
            return type
        }
        val arguments = creation.arguments.map(::known)
        return fixed.filter { constructor ->
            arguments.withIndex().all { (index, argument) ->
                argument == null || runCatching {
                    targetType.useThisTypeParametersOnTheGivenType(constructor.getParam(index).type).isAssignableBy(argument)
                }.getOrDefault(false)
            }
        }.singleOrNull()
    }

    /**
     * True when [call], resolvable or not, cannot be a method declared by any of [owners] (or inherited from them).
     * An unqualified call can only reach methods of its enclosing types (and their ancestors) or static imports; a
     * qualified call only those of its receiver's type. When none of those types is or extends an owner, the call is
     * provably none of the owners' methods. Anything not typable keeps the answer false.
     */
    /** A lost lambda receiver does not make a string key or index a ResourceKey.
     * Keep ambiguous calls (including null and unbound method invocations) under the ownership gate. */
    fun excludesRegistryGet(call: MethodCallExpr, candidates: List<Pair<String, List<String>>>, types: TypeSolver): Boolean {
        if (call.nameAsString != "get" || call.arguments.size != 1 || candidates.isEmpty() ||
            candidates.any { (owner, params) ->
                owner !in setOf("net.minecraft.core.Registry", "net.minecraft.core.DefaultedRegistry",
                    "net.minecraft.core.MappedRegistry", "net.minecraft.core.DefaultedMappedRegistry") ||
                    params.singleOrNull() !in setOf("net.minecraft.resources.ResourceKey", "net.minecraft.resources.ResourceLocation")
            }) return false
        return incompatibleRegistryKey(call.getArgument(0), types)
    }

    fun incompatibleRegistryKey(key: Expression, types: TypeSolver): Boolean {
        if (key is LiteralExpr) return key !is NullLiteralExpr
        // All Java unary operators yield numeric or boolean values, including index++.
        if (key is UnaryExpr) return true
        if (key is BinaryExpr && key.operator == BinaryExpr.Operator.PLUS &&
            (key.left is StringLiteralExpr || key.right is StringLiteralExpr)) return true
        // Do not use a context-dependent type inferred for a generic method invocation.
        if (key !is NameExpr && key !is FieldAccessExpr && key !is MethodCallExpr) return false
        val type = runCatching {
            if (key is MethodCallExpr) method(key, types).returnType else key.calculateResolvedType()
        }.getOrNull() ?: return false
        return type.isPrimitive || type.isReferenceType && type.asReferenceType().qualifiedName in setOf("java.lang.String", "java.util.UUID")
    }

    /**
     * JLS 15.11.1 / 15.12.1: a call whose result is directly used as the receiver of a member access,
     * method call, or method reference cannot invoke any candidate whose declared return type is primitive or void.
     */
    fun excludesPrimitiveResultAsScope(
        call: MethodCallExpr,
        candidates: List<Triple<String, String, List<String>>>,
        types: TypeSolver
    ): Boolean = runCatching {
        if (candidates.isEmpty()) return@runCatching false
        var current: Node = call
        while (current.parentNode.orElse(null) is EnclosedExpr) {
            current = current.parentNode.orElseThrow()
        }
        val parent = current.parentNode.orElse(null)
        val usedAsScope = (parent is MethodCallExpr && parent.scope.orElse(null) === current) ||
            (parent is FieldAccessExpr && parent.scope === current) ||
            (parent is MethodReferenceExpr && parent.scope === current)
        if (!usedAsScope) return@runCatching false
        candidates.all { (owner, name, params) ->
            val ownerDecl = runCatching { types.tryToSolveType(owner) }.getOrNull()
                ?.takeIf { it.isSolved }?.correspondingDeclaration ?: return@all false
            val matched = ownerDecl.allMethods.map { it.declaration }.filter { m ->
                m.name == name && m.numberOfParams == params.size &&
                    (0 until m.numberOfParams).all { i ->
                        runCatching { m.getParam(i).type.describe() == params[i] }.getOrDefault(false)
                    }
            }
            matched.isNotEmpty() && matched.all { m ->
                runCatching { m.returnType.let { it.isPrimitive || it.isVoid } }.getOrDefault(false)
            }
        }
    }.getOrDefault(false)

    fun cannotBeOwnedBy(call: MethodCallExpr, owners: Set<String>, types: TypeSolver): Boolean = runCatching {
        fun reaches(type: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration) =
            type.qualifiedName in owners || type.getAllAncestors().any { it.qualifiedName in owners }
        if (call.scope.isPresent) {
            val receiver = call.scope.orElseThrow()
            val scope = typeOf(receiver, types)?.takeIf { it.isReferenceType }
                ?: lambdaReceiver(receiver, types)?.takeIf { it.isReferenceType }
                ?: erased(receiver, types)?.takeIf { it.qualifiedName != "java.lang.Object" }
                ?: run {
                    if (receiver is MethodCallExpr && receiver.nameAsString == "getIngredients" &&
                        receiver.arguments.isEmpty() && receiver.scope.isPresent
                    ) {
                        val rScope = unwrapReferenceDecl(receiver.scope.get(), types)
                        if (rScope != null && (rScope.qualifiedName == "net.minecraft.world.item.crafting.Recipe" ||
                                rScope.allAncestors.any { it.qualifiedName == "net.minecraft.world.item.crafting.Recipe" })) {
                            return@runCatching owners.none {
                                it in setOf(
                                    "net.minecraft.core.NonNullList",
                                    "java.util.AbstractList",
                                    "java.util.AbstractCollection",
                                    "java.util.List",
                                    "java.util.Collection",
                                    "java.lang.Iterable",
                                    "java.lang.Object"
                                )
                            }
                        }
                    }
                    return@runCatching unwrapReferenceDecl(receiver, types)?.let { it.qualifiedName != "java.lang.Object" && !reaches(it) } ?: false
                }
            val declaration = scope.asReferenceType().typeDeclaration.orElse(null) ?: return@runCatching false
            return@runCatching !reaches(declaration)
        }
        val unit = call.findCompilationUnit().orElse(null) ?: return@runCatching false
        if (unit.imports.any { it.isStatic && (it.isAsterisk || it.nameAsString.substringAfterLast('.') == call.nameAsString) &&
                it.nameAsString.let { name -> owners.any { owner -> name == owner || name.startsWith("$owner.") } } }) return@runCatching false
        var node: com.github.javaparser.ast.Node? = call
        var enclosing = false
        while (node != null) {
            val type = when (node) {
                is com.github.javaparser.ast.body.TypeDeclaration<*> -> node.resolve()
                is ObjectCreationExpr -> if (node.anonymousClassBody.isPresent) node.type.resolve().asReferenceType().typeDeclaration.orElse(null) else null
                else -> null
            }
            if (type != null) {
                enclosing = true
                if (reaches(type)) return@runCatching false
            }
            node = node.parentNode.orElse(null)
        }
        enclosing
    }.getOrDefault(false)

    /** Unwraps wildcard / type-variable bounds (including record component accessors on generic wildcards). */
    internal fun unwrapReferenceDecl(
        expression: Expression,
        types: TypeSolver,
        depth: Int = 0
    ): com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration? {
        if (depth > 6) return null
        fun refDecl(t: ResolvedType?): com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration? = when {
            t == null -> null
            t.isReferenceType -> t.asReferenceType().typeDeclaration.orElse(null)
            t.isWildcard && t.asWildcard().isExtends -> refDecl(t.asWildcard().boundedType)
            t.isTypeVariable -> t.asTypeParameter().bounds.firstOrNull { it.isExtends }?.let { refDecl(it.type) }
            else -> null
        }
        val directType = typeOf(expression, types)
            ?: lambdaReceiver(expression, types)
            ?: runCatching { expression.calculateResolvedType() }.getOrNull()
        refDecl(directType)?.let { return it }
        if (expression is MethodCallExpr && expression.scope.isPresent) {
            val baseDecl = unwrapReferenceDecl(expression.scope.get(), types, depth + 1) ?: return null
            val candidates = (sequenceOf(baseDecl) + runCatching {
                baseDecl.allAncestors.asSequence().mapNotNull { it.typeDeclaration.orElse(null) }
            }.getOrDefault(emptySequence()))
                .flatMap { decl -> runCatching { decl.declaredMethods.asSequence() }.getOrDefault(emptySequence()) }
                .filter { it.name == expression.nameAsString && it.numberOfParams == expression.arguments.size }
                .mapNotNull { m -> runCatching { refDecl(m.returnType) }.getOrNull() }
                .distinctBy { it.qualifiedName }
                .toList()
            if (candidates.size == 1) return candidates.single()
            val recordAst = (baseDecl as? com.github.javaparser.resolution.declarations.AssociableToAST)
                ?.toAst()?.orElse(null) as? com.github.javaparser.ast.body.RecordDeclaration
            if (recordAst != null && expression.arguments.isEmpty()) {
                val comp = recordAst.parameters.singleOrNull { it.nameAsString == expression.nameAsString }
                if (comp != null) {
                    runCatching { refDecl(comp.type.resolve()) }.getOrNull()?.let { return it }
                }
            }
        }
        return null
    }

    /** An unresolved method reference is outside these owners when its qualifier has disjoint ancestry. */
    fun cannotBeOwnedBy(reference: MethodReferenceExpr, owners: Set<String>, types: TypeSolver): Boolean = runCatching {
        val scope = referenceScopeWithErasure(reference.scope, types) ?: return@runCatching false
        val declaration = scope.asReferenceType().typeDeclaration.orElseThrow()
        declaration.qualifiedName !in owners && declaration.allAncestors.none { it.qualifiedName in owners }
    }.getOrDefault(false)

    /** `access.resolve()` with the same fallback for its receiver chain; only fields of the receiver type qualify. */
    fun field(access: FieldAccessExpr, types: TypeSolver): ResolvedValueDeclaration = try {
        access.resolve()
    } catch (failure: RuntimeException) {
        runCatching {
            val scope = typeOf(access.scope, types)?.takeIf { it.isReferenceType && !mentionsTypeVariable(it) }
                ?: lambdaReceiver(access.scope, types)?.takeIf { it.isReferenceType && !mentionsTypeVariable(it) }
            val decl = scope?.asReferenceType()?.typeDeclaration?.orElse(null) ?: return@runCatching null
            runCatching { decl.getField(access.nameAsString) }.getOrNull() ?: run {
                val recordAst = (decl as? com.github.javaparser.resolution.declarations.AssociableToAST)
                    ?.toAst()?.orElse(null) as? com.github.javaparser.ast.body.RecordDeclaration
                val comp = recordAst?.parameters?.singleOrNull { it.nameAsString == access.nameAsString }
                comp?.let { com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserParameterDeclaration(it, types) }
            }
        }.getOrNull() ?: throw failure
    }

    data class ReferenceScope(val type: ResolvedType, val isTypeReference: Boolean)

    /**
     * The static type of a method reference's scope. JavaParser parses an ambiguous dotted name before `::`
     * (`source::get`, `Holders.ENTRY::get`) as a type. javac reclassifies it (JLS 6.5.2): a leftmost name that is a
     * variable in scope is an expression, and so is `T.f` for a field `f` of type `T`; only otherwise is it a type.
     */
    fun referenceScope(scope: Expression, types: TypeSolver): ResolvedType =
        referenceScopeClassification(scope, types).type

    fun referenceScopeClassification(scope: Expression, types: TypeSolver): ReferenceScope {
        if (scope !is TypeExpr) return ReferenceScope(type(scope, types), isTypeReference = false)
        val facade = JavaParserFacade.get(types)
        // Type arguments make it a ReferenceType; javac does not reclassify it.
        val names = referenceNames(scope) ?: return ReferenceScope(facade.convertToUsage(scope.type), isTypeReference = true)
        fun unresolved(): Nothing = throw IllegalArgumentException("Cannot classify method reference scope $scope")
        val context = JavaParserFactory.getContext(scope, types)
        var expression: ResolvedType? = null
        var typeName: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration? = null
        var packageName: String? = null
        names.forEachIndexed { index, name ->
            val qualifier = expression
            val owner = typeName
            when {
                index == 0 -> {
                    val variable = context.solveSymbol(name)
                    if (variable.isSolved) expression = variable.correspondingDeclaration.type else {
                        val type = context.solveType(name)
                        if (type.isSolved && type.correspondingDeclaration.isReferenceType) typeName = type.correspondingDeclaration.asReferenceType()
                        else packageName = name
                    }
                }
                qualifier != null -> {
                    if (!qualifier.isReferenceType) unresolved()
                    expression = qualifier.asReferenceType().typeDeclaration.orElse(null)?.getField(name)?.type ?: unresolved()
                }
                // A field of a type name is an expression before a member type of the same name is a type.
                owner != null -> if (owner.hasField(name)) { expression = owner.getField(name).type; typeName = null } else {
                    typeName = owner.internalTypes().firstOrNull { it.name == name } ?: unresolved()
                }
                else -> {
                    val qualified = "$packageName.$name"
                    val type = types.tryToSolveType(qualified)
                    if (type.isSolved) { typeName = type.correspondingDeclaration; packageName = null } else packageName = qualified
                }
            }
        }
        expression?.let { return ReferenceScope(it, isTypeReference = false) }
        val type = typeName ?: unresolved()
        val resolvedType = runCatching { facade.convertToUsage(scope.type) }.getOrElse { ReferenceTypeImpl(type) }
        return ReferenceScope(resolvedType, isTypeReference = true)
    }

    private fun referenceNames(scope: TypeExpr): List<String>? = (scope.type as? ClassOrInterfaceType)?.let { type ->
        generateSequence(type) { it.scope.orElse(null) }.toList().takeIf { chain ->
            chain.none { it.typeArguments.isPresent || it.annotations.isNotEmpty() }
        }?.reversed()?.map { it.nameAsString }
    }

    /** Owner checks can follow an inferred lambda parameter and its fields by their declared types. */
    fun referenceScopeWithErasure(scope: Expression, types: TypeSolver): ResolvedType? {
        val names = when (scope) {
            is NameExpr -> listOf(scope.nameAsString)
            is TypeExpr -> referenceNames(scope)
            is FieldAccessExpr -> (scope.scope as? NameExpr)?.let { listOf(it.nameAsString, scope.nameAsString) }
            else -> null
        }
        val inferred = names?.firstOrNull()?.let { enclosingLambdaParameter(scope, it) }?.let { (lambda, index) ->
            lambdaParameterErasure(lambda, index, types)
        }
        if (inferred != null && names != null) {
            val member = runCatching {
                names.drop(1).fold(inferred) { receiver, name ->
                    val reference = receiver.asReferenceType()
                    val field = reference.typeDeclaration.orElseThrow().getField(name)
                    reference.useThisTypeParametersOnTheGivenType(field.type)
                }
            }.getOrNull()
            if (member != null) return member
        }
        return runCatching { referenceScope(scope, types) }.getOrNull()
    }

    /** The static type of an expression, with the receiver-chain fallbacks above; fails when neither applies. */
    fun type(expression: Expression, types: TypeSolver): ResolvedType {
        val direct = runCatching { expression.calculateResolvedType() }
        val value = direct.getOrNull()
        // A Java method's declared result cannot be the null type. JavaParser can infer it for Box<T>#orElse(null)
        // even when the receiver already binds T; use that receiver's declaration before accepting the answer.
        if (value != null && !mentionsTypeVariable(value) && !(expression is MethodCallExpr && value.isNull)) return value
        return memoized { runCatching { typeOf(expression, types) }.getOrNull() } ?: value ?: throw direct.exceptionOrNull()!!
    }

    /**
     * The receiver type [method] resolved [call] in: JavaParser's when it resolves the call itself, else the re-typed
     * receiver chain (JavaParser can answer Object for a chain it cannot infer, such as `map(Button.class::cast)`).
     */
    fun receiverType(call: MethodCallExpr, types: TypeSolver): ResolvedType {
        val scope = call.scope.orElseThrow()
        if (runCatching { call.resolve() }.isSuccess) return type(scope, types)
        return memoized { receiver(call, types) ?: type(scope, types) }
    }

    private fun receiver(call: MethodCallExpr, types: TypeSolver): ResolvedType? {
        val scope = typeOf(call.scope.get(), types) ?: return null
        return if (!scope.isReferenceType || mentionsTypeVariable(scope)) null else scope
    }

    /**
     * Selects the single most-derived declaration hiding all others of the same signature.
     * Bytecode loaded from JARs can include javac covariant bridge methods on the same
     * declaring type with strictly broader (supertype or raw) return types alongside the
     * real covariant override; among same-owner declarations, select the unique one whose
     * return type is strictly more specific than every sibling's return type.
     */
    internal fun mostDerivedOverride(overriding: List<ResolvedMethodDeclaration>): ResolvedMethodDeclaration? {
        overriding.singleOrNull()?.let { return it }
        val byOwner = overriding.groupBy { it.declaringType().qualifiedName }
        val mostDerivedOwners = byOwner.keys.filter { ownerName ->
            val sample = byOwner.getValue(ownerName).first()
            val ancestors = runCatching { sample.declaringType().allAncestors.map { it.qualifiedName }.toSet() }
                .getOrDefault(emptySet())
            byOwner.keys.all { it == ownerName || it in ancestors }
        }
        val ownerName = mostDerivedOwners.singleOrNull() ?: return null
        val sameOwner = byOwner.getValue(ownerName)
            .distinctBy { method -> runCatching { method.returnType.describe() }.getOrElse { method.qualifiedSignature } }
        sameOwner.singleOrNull()?.let { return it }
        fun moreSpecificReturn(specific: ResolvedMethodDeclaration, general: ResolvedMethodDeclaration): Boolean {
            val sRet = runCatching { specific.returnType }.getOrNull() ?: return false
            val gRet = runCatching { general.returnType }.getOrNull() ?: return false
            if (sRet.describe() == gRet.describe()) return false
            if (sRet.isReferenceType && gRet.isReferenceType) {
                val sRef = sRet.asReferenceType()
                val gRef = gRet.asReferenceType()
                if (sRef.qualifiedName == gRef.qualifiedName) {
                    return sRef.typeParametersValues().isNotEmpty() && gRef.typeParametersValues().isEmpty()
                }
                val sAncestors = runCatching { sRef.allAncestors.map { it.qualifiedName }.toSet() }.getOrDefault(emptySet())
                if (gRef.qualifiedName in sAncestors) return true
            }
            return runCatching {
                gRet.erasure().isAssignableBy(sRet.erasure()) && !sRet.erasure().isAssignableBy(gRet.erasure())
            }.getOrDefault(false)
        }
        return sameOwner.filter { candidate ->
            sameOwner.all { other -> other === candidate || moreSpecificReturn(candidate, other) }
        }.singleOrNull()
    }

    /** Same-name, same-arity overloads that accept every argument whose type is known. */
    private fun candidates(call: MethodCallExpr, scope: ResolvedType, arguments: List<ResolvedType?>,
                           allowPartialTypes: Boolean = false): List<ResolvedMethodDeclaration> {
        val declaration = scope.asReferenceType().typeDeclaration.orElse(null) ?: return emptyList()
        // javac may fall back to a variable-arity overload when no fixed-arity one applies; with an untyped
        // argument that choice is not proven.
        if (arguments.any { it == null } && declaration.allMethods.any { it.name == call.nameAsString && it.declaration.hasVariadicParameter() }) return emptyList()
        return declaration.allMethods.map { it.declaration }.filter { method ->
            method.name == call.nameAsString && !method.hasVariadicParameter() && method.numberOfParams == arguments.size &&
                arguments.withIndex().all { (index, argument) ->
                    argument == null || runCatching {
                        val parameter = method.getParam(index).type
                        if (allowPartialTypes && argument.isReferenceType && mentionsTypeVariable(argument)) {
                            val expected = parameter.erasure()
                            expected.isReferenceType && expected.isAssignableBy(argument.erasure())
                        } else parameter.isAssignableBy(argument)
                    }.getOrDefault(false)
                }
        }.groupBy { it.signature }.values.map { overriding ->
            // An override (with its covariant return) hides the declarations it overrides.
            mostDerivedOverride(overriding) ?: return emptyList()
        }
    }

    private fun solve(call: MethodCallExpr, types: TypeSolver): ResolvedMethodDeclaration? {
        val scope = receiver(call, types) ?: return null
        val arguments = call.arguments.map { typeOf(it, types) }
        if (arguments.all { it != null }) {
            val declaration = scope.asReferenceType().typeDeclaration.orElse(null) ?: return null
            // JavaParser's inference can throw instead of answering; the overload proof below still applies.
            val solved = runCatching { MethodResolutionLogic.solveMethodInType(declaration, call.nameAsString, arguments.map { it!! }) }.getOrNull()
            if (solved != null && solved.isSolved) return solved.correspondingDeclaration
        }
        return candidates(call, scope, arguments).singleOrNull()
    }

    private fun returned(call: MethodCallExpr, types: TypeSolver): ResolvedType? {
        val scope = receiver(call, types) ?: return null
        val method = solve(call, types)
        val returns = if (method != null) listOf(method.returnType) else {
            val overloads = candidates(call, scope, call.arguments.map { typeOf(it, types) })
            if (overloads.isEmpty()) return null
            overloads.map { it.returnType }
        }
        val substituted = returns.map { scope.asReferenceType().useThisTypeParametersOnTheGivenType(it) }
            .map { type -> if (method != null) inferMethodTypeVariables(method, scope, call, type, types) ?: type else type }
        if (substituted.map { it.describe() }.toSet().size != 1) return null
        val type = substituted.first().let { if (it.isWildcard && it.asWildcard().isExtends) it.asWildcard().boundedType else it }
        return type.takeUnless { mentionsTypeVariable(it) }
    }

    private fun typeOf(expression: Expression, types: TypeSolver): ResolvedType? {
        val memo = typeMemo.get() ?: return memoized { typeOf(expression, types) }
        memo[expression]?.let { return if (it === untyped) null else it as ResolvedType }
        // A recursive request for this exact node cannot prove a receiver type.
        // Mark it before following any initializer, lambda or overload edges.
        memo[expression] = untyped
        // An operand JavaParser cannot type is unknown, which every caller handles; it must not abort its neighbours.
        val type = runCatching { typed(expression, types) }.getOrNull()?.takeUnless { leaksInference(it) }
        if (type != null) memo[expression] = type
        return type
    }

    private val typeMemo = ThreadLocal<java.util.IdentityHashMap<Expression, Any>?>()
    private val erasedMemo = ThreadLocal<java.util.IdentityHashMap<Expression, Any>?>()
    private val lambdaParamMemo = ThreadLocal<java.util.IdentityHashMap<LambdaExpr, MutableMap<Int, Any>>?>()
    private val untyped = Any()

    /**
     * Runs [block] with [typeOf], [erased], and [lambdaParamErasure] memoized per AST node. Typing a call re-types
     * its receiver chain twice (once for the receiver, once inside overload solving), which is exponential in the
     * chain length; an analysis over unchanging source (a builder-chain heavy static initializer) gets each node's
     * type once. The answers are the same: a node's type depends only on the node and the type solver.
     */
    fun <T> memoized(block: () -> T): T {
        if (typeMemo.get() != null) return block()
        typeMemo.set(java.util.IdentityHashMap())
        erasedMemo.set(java.util.IdentityHashMap())
        lambdaParamMemo.set(java.util.IdentityHashMap())
        try { return block() } finally {
            typeMemo.remove()
            erasedMemo.remove()
            lambdaParamMemo.remove()
        }
    }

    private fun typed(expression: Expression, types: TypeSolver): ResolvedType? = when {
        expression is EnclosedExpr -> typeOf(expression.inner, types)
        expression is ConditionalExpr -> runCatching { expression.calculateResolvedType() }.getOrNull() ?: conditionalType(expression, types)
        // JLS 15.18: `+` is string concatenation, of type String, when either operand is a String.
        expression is BinaryExpr && expression.operator == BinaryExpr.Operator.PLUS &&
            listOf(expression.left, expression.right).any { operand -> typeOf(operand, types)?.let { isString(it) } == true } ->
            ReferenceTypeImpl(types.solveType("java.lang.String"))
        expression is CastExpr -> JavaParserFacade.get(types).convertToUsage(expression.type)
        expression is NameExpr -> lambdaParameter(expression, types) ?: varLocal(expression, types)
            ?: runCatching { expression.calculateResolvedType() }.getOrNull()
            ?: guardedPatternType(expression, types) ?: staticReceiver(expression, types)
        expression is FieldAccessExpr -> fieldType(expression, types) ?: runCatching { expression.calculateResolvedType() }.getOrNull() ?: staticReceiver(expression, types)
        expression is MethodCallExpr && expression.scope.isPresent -> runCatching { returned(expression, types) }.getOrNull()
        expression is MethodCallExpr -> runCatching { expression.calculateResolvedType() }.getOrNull() ?: memberReturned(expression, types)
        else -> runCatching { expression.calculateResolvedType() }.getOrNull() ?: staticReceiver(expression, types)
    }

    /** JLS 6.3.1/6.3.2.2 puts a type pattern in scope in matching positive branches and after negated early-exit guards. */
    private fun guardedPatternType(name: NameExpr, types: TypeSolver): ResolvedType? {
        fun unwrap(expression: Expression): Expression = if (expression is EnclosedExpr) unwrap(expression.inner) else expression
        fun positivePattern(condition: Expression): TypePatternExpr? = when (val expr = unwrap(condition)) {
            is InstanceOfExpr -> expr.pattern.orElse(null)?.let { it as? TypePatternExpr }?.takeIf { it.nameAsString == name.nameAsString }
            is BinaryExpr -> if (expr.operator == BinaryExpr.Operator.AND) {
                positivePattern(expr.left) ?: positivePattern(expr.right)
            } else null
            else -> null
        }
        fun negatedDisjunctPattern(condition: Expression): TypePatternExpr? = when (val expr = unwrap(condition)) {
            is UnaryExpr -> if (expr.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT) {
                (unwrap(expr.expression) as? InstanceOfExpr)?.pattern?.orElse(null)
                    ?.let { it as? TypePatternExpr }?.takeIf { it.nameAsString == name.nameAsString }
            } else null
            is BinaryExpr -> if (expr.operator == BinaryExpr.Operator.OR) {
                negatedDisjunctPattern(expr.left) ?: negatedDisjunctPattern(expr.right)
            } else null
            else -> null
        }
        var site: Node = name
        for (parent in generateSequence(name.parentNode.orElse(null)) { it.parentNode.orElse(null) }) {
            if (parent is CallableDeclaration<*> || parent is LambdaExpr || parent is TypeDeclaration<*>) break
            when {
                parent is ConditionalExpr && (parent.thenExpr === site || parent.thenExpr.isAncestorOf(site)) -> {
                    positivePattern(parent.condition)?.let { return JavaParserFacade.get(types).convertToUsage(it.type) }
                }
                parent is IfStmt && (parent.thenStmt === site || parent.thenStmt.isAncestorOf(site)) -> {
                    positivePattern(parent.condition)?.let { return JavaParserFacade.get(types).convertToUsage(it.type) }
                }
                parent is IfStmt && parent.elseStmt.map { it === site || it.isAncestorOf(site) }.orElse(false) -> {
                    negatedDisjunctPattern(parent.condition)?.let { return JavaParserFacade.get(types).convertToUsage(it.type) }
                }
                parent is BinaryExpr && parent.operator == BinaryExpr.Operator.AND && (parent.right === site || parent.right.isAncestorOf(site)) -> {
                    positivePattern(parent.left)?.let { return JavaParserFacade.get(types).convertToUsage(it.type) }
                }
                parent is BinaryExpr && parent.operator == BinaryExpr.Operator.OR && (parent.right === site || parent.right.isAncestorOf(site)) -> {
                    negatedDisjunctPattern(parent.left)?.let { return JavaParserFacade.get(types).convertToUsage(it.type) }
                }
                parent is BlockStmt -> {
                    val index = parent.statements.indexOfFirst { it === site }
                    for (previous in index - 1 downTo 0) {
                        val guard = parent.statements[previous] as? IfStmt ?: continue
                        val pattern = negatedDisjunctPattern(guard.condition) ?: continue
                        val then = guard.thenStmt
                        val exit = if (then is BlockStmt) then.statements.singleOrNull() else then
                        if (exit is ReturnStmt || exit is ThrowStmt || exit is ContinueStmt || exit is BreakStmt) {
                            return JavaParserFacade.get(types).convertToUsage(pattern.type)
                        }
                    }
                }
            }
            site = parent
        }
        return null
    }

    /** JavaParser can lose the result type of a reference conditional with a captured covariant arm. */
    private fun conditionalType(expression: ConditionalExpr, types: TypeSolver): ResolvedType? {
        fun upper(arm: Expression): ResolvedType? {
            val type = typeOf(arm, types) ?: return null
            val bound = if (type.isWildcard && type.asWildcard().isExtends) type.asWildcard().boundedType else type
            return bound.takeIf { it.isReferenceType && !mentionsTypeVariable(it) }
        }
        // Only reference types survive upper(); no numeric conditional or null unboxing is introduced.
        if (expression.elseExpr is NullLiteralExpr) return upper(expression.thenExpr)
        if (expression.thenExpr is NullLiteralExpr) return upper(expression.elseExpr)
        val thenType = upper(expression.thenExpr) ?: return null
        val elseType = upper(expression.elseExpr) ?: return null
        // Leave numeric and boolean conditionals to JavaParser, including their boxed forms.
        if (thenType.asReferenceType().isUnboxable || elseType.asReferenceType().isUnboxable) return null
        return when {
            thenType.isAssignableBy(elseType) -> thenType
            elseType.isAssignableBy(thenType) -> elseType
            else -> null
        }
    }

    /** A field is read in its receiver's instantiated declaring supertype, not the functional call's inference variables. */
    private fun fieldType(access: FieldAccessExpr, types: TypeSolver): ResolvedType? {
        val receiver = typeOf(access.scope, types)?.let { scope ->
            if (scope.isReferenceType) scope.asReferenceType() else declaredTypeParameterErasure(scope)
        } ?: erased(access.scope, types) ?: return null
        val field = runCatching { receiver.typeDeclaration.orElse(null)?.getField(access.nameAsString) }.getOrNull() ?: return null
        val declaration = field.declaringType().qualifiedName
        val owner = (listOf(receiver) + receiver.allAncestors).firstOrNull { it.qualifiedName == declaration } ?: return null
        return owner.useThisTypeParametersOnTheGivenType(field.type).takeUnless { mentionsTypeVariable(it) }
    }

    /**
     * The result type of an unqualified call. It names a method of the innermost enclosing type that has a member
     * method of that name (JLS 15.12.1; such members shadow static imports). When every same-arity overload there
     * that accepts the typed arguments returns the same type, the call has that type whatever overload javac picks.
     */
    private fun memberReturned(call: MethodCallExpr, types: TypeSolver): ResolvedType? {
        var node: com.github.javaparser.ast.Node? = call.parentNode.orElse(null)
        while (node != null) {
            val type = when (node) {
                is com.github.javaparser.ast.body.TypeDeclaration<*> -> node.resolve()
                is ObjectCreationExpr -> if (node.anonymousClassBody.isPresent) node.type.resolve().asReferenceType().typeDeclaration.orElse(null) else null
                else -> null
            }
            if (type != null && type.allMethods.any { it.name == call.nameAsString }) {
                val recv = ReferenceTypeImpl(type)
                val overloads = candidates(call, recv, call.arguments.map { typeOf(it, types) })
                if (overloads.isEmpty()) return null
                val returns = overloads.map { method ->
                    val raw = substituteOwnerTypeParameters(recv, method.declaringType().qualifiedName, method.returnType)
                    val resolved = inferMethodTypeVariables(method, recv, call, raw, types) ?: raw
                    if (resolved.isWildcard && resolved.asWildcard().isExtends) resolved.asWildcard().boundedType else resolved
                }
                if (returns.map { it.describe() }.toSet().size != 1) return null
                return returns.first().takeUnless { mentionsTypeVariable(it) }
            }
            node = node.parentNode.orElse(null)
        }
        val unit = call.findCompilationUnit().orElse(null) ?: return null
        val staticImports = unit.imports.filter { it.isStatic }
        val exactOwners = staticImports
            .filter { !it.isAsterisk && it.nameAsString.substringAfterLast('.') == call.nameAsString }
            .map { it.nameAsString.substringBeforeLast('.') }
        val ownerNames = if (exactOwners.isNotEmpty()) exactOwners else staticImports.filter { it.isAsterisk }.map { it.nameAsString }
        if (ownerNames.isEmpty()) return null
        val context = JavaParserFactory.getContext(call, types)
        val argTypes = call.arguments.map { typeOf(it, types) }
        val returns = mutableListOf<ResolvedType>()
        for (ownerName in ownerNames.distinct()) {
            val decl = solveStaticType(context, ownerName)
                ?: types.tryToSolveType(ownerName).takeIf { it.isSolved }?.correspondingDeclaration?.takeIf { it.isReferenceType }?.asReferenceType()
                ?: continue
            val recv = ReferenceTypeImpl(decl)
            val overloads = candidates(call, recv, argTypes).filter { it.isStatic }
            for (method in overloads) {
                val raw = substituteOwnerTypeParameters(recv, method.declaringType().qualifiedName, method.returnType)
                val resolved = inferMethodTypeVariables(method, recv, call, raw, types) ?: raw
                returns += if (resolved.isWildcard && resolved.asWildcard().isExtends) resolved.asWildcard().boundedType else resolved
            }
        }
        if (returns.isEmpty() || returns.map { it.describe() }.toSet().size != 1) return null
        return returns.first().takeUnless { mentionsTypeVariable(it) }
    }

    /** A type name used as a call receiver: `SimpleCookingRecipeBuilder.smelting(...)`. */
    /**
     * A generic method's own type variables in [type], bound as javac's first-order inference binds them from the
     * typed arguments: a parameter that is the variable (or a wildcard bounded by it) binds it to the argument's
     * type, and a parameterized parameter binds through the argument's matching supertype. Conflicting or missing
     * bindings leave the variables unbound, so the caller keeps refusing.
     */
    private fun inferMethodTypeVariables(method: ResolvedMethodDeclaration, scope: ResolvedType, call: MethodCallExpr,
                                         type: ResolvedType, types: TypeSolver, ignoredArgument: Int? = null): ResolvedType? {
        val variables = method.typeParameters.map { it.name }.toSet()
        if (variables.isEmpty() || !mentionsTypeVariable(type)) return null
        val bindings = mutableMapOf<String, ResolvedType>()
        fun bind(parameter: ResolvedType, argument: ResolvedType): Boolean {
            if (parameter.isTypeVariable && parameter.asTypeParameter().name in variables) {
                if (argument.isPrimitive) return false
                val name = parameter.asTypeParameter().name
                val existing = bindings[name] ?: run { bindings[name] = argument; return true }
                return existing.describe() == argument.describe()
            }
            if (parameter.isWildcard && parameter.asWildcard().isBounded) return bind(parameter.asWildcard().boundedType, argument)
            if (parameter.isReferenceType && argument.isReferenceType) {
                val target = (listOf(argument.asReferenceType()) + argument.asReferenceType().allAncestors)
                    .firstOrNull { it.qualifiedName == parameter.asReferenceType().qualifiedName } ?: return true
                return parameter.asReferenceType().typeParametersValues().zip(target.typeParametersValues()).all { (p, a) -> bind(p, a) }
            }
            return true
        }
        for ((index, argument) in call.arguments.withIndex()) {
            if (index == ignoredArgument) continue
            if (index >= method.numberOfParams) return null
            val parameterType = scope.asReferenceType().useThisTypeParametersOnTheGivenType(method.getParam(index).type)
            // `X.class::cast` (Class<X>#cast returns X, JLS 15.13.2) is a function whose result binds the functional
            // method's return type: Stream#map(Button.class::cast) is a Stream<Button>.
            val cast = (argument as? MethodReferenceExpr)?.takeIf { it.identifier == "cast" && it.scope is ClassExpr }
            if (cast != null) {
                val target = runCatching { JavaParserFacade.get(types).convertToUsage((cast.scope as ClassExpr).type) }.getOrNull() ?: return null
                if (!target.isReferenceType || target.asReferenceType().typeParametersValues().isNotEmpty() || !parameterType.isReferenceType) return null
                val functional = parameterType.asReferenceType()
                val declaration = functional.typeDeclaration.orElse(null) ?: return null
                val abstract = declaration.allMethods.map { it.declaration }.filter { it.isAbstract && it.name !in setOf("equals", "hashCode", "toString") }
                val returns = abstract.singleOrNull()?.returnType ?: return null
                if (!bind(functional.useThisTypeParametersOnTheGivenType(returns), target)) return null
                continue
            }
            if (argument is ClassExpr) {
                val concrete = runCatching { JavaParserFacade.get(types).convertToUsage(argument.type) }.getOrNull()
                if (concrete != null && !concrete.isPrimitive && !concrete.isVoid && !mentionsTypeVariable(concrete) &&
                    parameterType.isReferenceType && parameterType.asReferenceType().qualifiedName == "java.lang.Class"
                ) {
                    val token = parameterType.asReferenceType().typeParametersValues().singleOrNull()
                    if (token != null) {
                        if (!bind(token, concrete)) return null
                        continue
                    }
                }
            }
            val argumentType = typeOf(argument, types) ?: if (ignoredArgument != null) {
                // The callback does not participate in this inference. Other arguments can already be fully typed
                // by javac's invocation rules even when our receiver-chain fallback cannot reconstruct their types.
                runCatching { argument.calculateResolvedType() }.getOrNull()
                    ?.takeUnless { it.isNull || mentionsTypeVariable(it) }
            } else null
            if (argumentType == null) continue
            if (!bind(parameterType, argumentType)) return null
        }
        var result = type
        for (variable in method.typeParameters) {
            val value = bindings[variable.name] ?: continue
            result = result.replaceTypeVariables(variable, value)
        }
        return result.takeUnless { mentionsTypeVariable(it) }
    }

    /** JLS 9.9: the non-wildcard parameterization of a functional interface type (`? extends X`/`? super X` -> X). */
    private fun nonWildcard(type: ResolvedType): ResolvedType {
        if (!type.isReferenceType) return type
        val reference = type.asReferenceType()
        val declaration = reference.typeDeclaration.orElse(null) ?: return type
        val parameters = declaration.typeParameters
        val values = reference.typeParametersValues()
        if (values.none { it.isWildcard }) return type
        val replaced = values.mapIndexed { index, value ->
            when {
                !value.isWildcard -> value
                value.asWildcard().isBounded -> value.asWildcard().boundedType
                else -> parameters.getOrNull(index)?.bounds?.singleOrNull()?.type ?: return type
            }
        }
        return ReferenceTypeImpl(declaration, replaced)
    }

    /**
     * The concrete result of a source-declared static method reference used as [functionalType]. The reference must
     * resolve to the only source method of that name and SAM arity in its owner. Its own type variables are inferred
     * only from the SAM input types, through matching reference supertypes; every variable, bound and parameter must
     * then be concrete and compatible. This proves Registrate's `transform(TestMod::applyDiamondDrop)` result without
     * treating arbitrary method variables as erasures or assuming that a helper returns its receiver.
     */
    private fun sourceStaticReferenceResult(reference: MethodReferenceExpr, functionalType: ResolvedType): ResolvedType? = runCatching {
        val ground = nonWildcard(functionalType)
        if (!ground.isReferenceType) return@runCatching null
        val functional = ground.asReferenceType()
        val sam = FunctionalInterfaceLogic.getFunctionalMethod(functional).orElse(null) ?: return@runCatching null
        if (sam.returnType().isVoid) return@runCatching null

        val resolved = reference.resolve()
        fun source(method: ResolvedMethodDeclaration) =
            runCatching { method.toAst().orElse(null) }.getOrNull() is com.github.javaparser.ast.body.MethodDeclaration
        if (!resolved.isStatic || resolved.numberOfParams != sam.noParams || resolved.hasVariadicParameter() || !source(resolved)) {
            return@runCatching null
        }
        val declarations = resolved.declaringType().declaredMethods.filter { method ->
            method.name == reference.identifier && method.isStatic && method.numberOfParams == sam.noParams &&
                !method.hasVariadicParameter() && source(method)
        }
        val declaration = declarations.singleOrNull() ?: return@runCatching null
        if (declaration.qualifiedSignature != resolved.qualifiedSignature) return@runCatching null

        val variables = declaration.typeParameters.associateBy { it.name }
        val bindings = mutableMapOf<ResolvedTypeParameterDeclaration, ResolvedType>()
        fun bind(parameter: ResolvedType, argument: ResolvedType): Boolean {
            if (parameter.isTypeVariable) {
                val variable = parameter.asTypeParameter()
                val owned = variables[variable.name]?.takeIf { it.containerId == variable.containerId } ?: return false
                if (!argument.isReferenceType || mentionsTypeVariable(argument)) return false
                val existing = bindings[owned] ?: run { bindings[owned] = argument; return true }
                return existing.describe() == argument.describe()
            }
            if (parameter.isWildcard && parameter.asWildcard().isBounded) return bind(parameter.asWildcard().boundedType, argument)
            if (parameter.isReferenceType && argument.isReferenceType) {
                val expected = parameter.asReferenceType()
                val matches = (listOf(argument.asReferenceType()) + argument.asReferenceType().allAncestors)
                    .filter { it.qualifiedName == expected.qualifiedName }
                val actual = matches.singleOrNull() ?: return false
                val expectedValues = expected.typeParametersValues()
                val actualValues = actual.typeParametersValues()
                return expectedValues.size == actualValues.size && expectedValues.zip(actualValues).all { (p, a) -> bind(p, a) }
            }
            return parameter.describe() == argument.describe()
        }
        fun substitute(type: ResolvedType): ResolvedType {
            var result = type
            for ((variable, value) in bindings) result = result.replaceTypeVariables(variable, value)
            return result
        }

        for (index in 0 until sam.noParams) {
            val input = functional.useThisTypeParametersOnTheGivenType(sam.getParamType(index))
            if (mentionsTypeVariable(input) || !bind(declaration.getParam(index).type, input)) return@runCatching null
        }
        if (bindings.size != variables.size) return@runCatching null
        for (variable in declaration.typeParameters) {
            val value = bindings[variable] ?: return@runCatching null
            if (variable.bounds.size > 1) return@runCatching null
            for (bound in variable.bounds) {
                if (!bound.isExtends) return@runCatching null
                val expected = substitute(bound.type)
                if (mentionsTypeVariable(expected) ||
                    expected.isReferenceType && expected.asReferenceType().qualifiedName == "java.lang.Object" ||
                    !runCatching { expected.isAssignableBy(value) }.getOrDefault(false)) return@runCatching null
            }
        }
        for (index in 0 until sam.noParams) {
            val input = functional.useThisTypeParametersOnTheGivenType(sam.getParamType(index))
            val expected = substitute(declaration.getParam(index).type)
            if (mentionsTypeVariable(expected) || !runCatching { expected.isAssignableBy(input) }.getOrDefault(false)) {
                return@runCatching null
            }
        }
        substitute(declaration.returnType).takeIf { it.isReferenceType && !mentionsTypeVariable(it) }
    }.getOrNull()

    internal fun solveStaticType(
        context: com.github.javaparser.resolution.Context,
        name: String
    ): com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration? {
        runCatching { context.solveType(name) }.getOrNull()?.takeIf {
            it.isSolved && it.correspondingDeclaration.isReferenceType
        }?.correspondingDeclaration?.asReferenceType()?.let { return it }
        val parts = name.split('.')
        if (parts.size < 2) return null
        fun findInternal(
            owner: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration,
            segment: String
        ): com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration? {
            val queue = ArrayDeque<com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration>()
            val seen = mutableSetOf<String>()
            queue.add(owner)
            while (queue.isNotEmpty()) {
                val cur = queue.removeFirst()
                if (!seen.add(cur.qualifiedName)) continue
                cur.internalTypes().firstOrNull { it.name == segment && it.isReferenceType }?.asReferenceType()?.let { return it }
                runCatching { cur.getAncestors(true) }.getOrDefault(emptyList())
                    .mapNotNull { it.typeDeclaration.orElse(null) }
                    .forEach { queue.addLast(it) }
            }
            return null
        }
        for (split in parts.size - 1 downTo 1) {
            val prefix = parts.subList(0, split).joinToString(".")
            val outer = runCatching { context.solveType(prefix) }.getOrNull()
                ?.takeIf { it.isSolved && it.correspondingDeclaration.isReferenceType }
                ?.correspondingDeclaration?.asReferenceType() ?: continue
            var current: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration = outer
            var matched = true
            for (segment in parts.subList(split, parts.size)) {
                val next = findInternal(current, segment)
                if (next == null) {
                    matched = false
                    break
                }
                current = next
            }
            if (matched) return current
        }
        return null
    }

    private fun staticReceiver(expression: Expression, types: TypeSolver): ResolvedType? {
        if (expression !is NameExpr && expression !is FieldAccessExpr) return null
        val context = JavaParserFactory.getContext(expression, types)
        if (expression is NameExpr && context.solveSymbol(expression.nameAsString).isSolved) return null
        if (expression is FieldAccessExpr) {
            val head = generateSequence<Expression>(expression) { (it as? FieldAccessExpr)?.scope }.lastOrNull() as? NameExpr
            if (head != null && context.solveSymbol(head.nameAsString).isSolved) return null
        }
        val solved = solveStaticType(context, expression.toString()) ?: return null
        return ReferenceTypeImpl(solved)
    }

    private fun substituteOwnerTypeParameters(
        receiver: com.github.javaparser.resolution.types.ResolvedReferenceType,
        declaringTypeName: String,
        type: ResolvedType
    ): ResolvedType {
        if (receiver.qualifiedName == declaringTypeName) return receiver.useThisTypeParametersOnTheGivenType(type)
        runCatching { receiver.allAncestors.firstOrNull { it.qualifiedName == declaringTypeName } }.getOrNull()
            ?.let { return it.useThisTypeParametersOnTheGivenType(type) }
        val queue = ArrayDeque<com.github.javaparser.resolution.types.ResolvedReferenceType>()
        val seen = mutableSetOf<String>()
        queue.add(receiver)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!seen.add(cur.qualifiedName)) continue
            if (cur.qualifiedName == declaringTypeName) return cur.useThisTypeParametersOnTheGivenType(type)
            runCatching { cur.directAncestors }.getOrDefault(emptyList()).forEach { queue.addLast(it) }
        }
        return receiver.useThisTypeParametersOnTheGivenType(type)
    }

    /**
     * A lambda passed as an argument: the receiver type's methods of that name and arity (none variadic) must all
     * take, at that position, a functional interface whose parameter there has one type after the receiver's type
     * arguments are applied; that is the lambda parameter's type, as javac infers it.
     */
    private fun argumentLambdaParameter(call: MethodCallExpr, lambda: LambdaExpr, index: Int, types: TypeSolver): ResolvedType? {
        val value = enclosingPolyExpression(lambda)
        val position = call.arguments.indexOfFirst { it === value }.takeIf { it >= 0 } ?: return null
        val receiver = (if (call.scope.isPresent) typeOf(call.scope.get(), types) else enclosingOwner(call))
            ?.takeIf { it.isReferenceType } ?: return null
        val methods = receiver.asReferenceType().typeDeclaration.orElse(null)?.getAllMethods()
            ?.map { it.declaration }?.filter {
                it.name == call.nameAsString &&
                    (if (it.hasVariadicParameter()) call.arguments.size >= it.numberOfParams - 1 else it.numberOfParams == call.arguments.size)
            }.orEmpty()
        if (methods.isEmpty()) return null
        val candidates = methods.mapNotNull { method ->
            var parameter = nonWildcard(substituteOwnerTypeParameters(receiver.asReferenceType(), method.declaringType().qualifiedName, parameterAt(method, position)))
            if (parameter.isTypeVariable) {
                val bindings = inferMethodTypeVariablesFromReturn(method, receiver.asReferenceType(), call, types)
                if (bindings.isNotEmpty()) {
                    parameter = substituteMethodTypeVariables(parameter, bindings)
                }
            }
            if (parameter.isTypeVariable) return null
            if (!parameter.isReferenceType) return@mapNotNull null
            val functional = FunctionalInterfaceLogic.getFunctionalMethod(parameter).orElse(null) ?: return@mapNotNull null
            if (functional.noParams != lambda.parameters.size) return@mapNotNull null
            var result = parameter.asReferenceType().useThisTypeParametersOnTheGivenType(functional.getParamType(index))
            if (mentionsTypeVariable(result)) {
                val bindings = inferMethodTypeVariablesFromReturn(method, receiver.asReferenceType(), call, types)
                if (bindings.isNotEmpty()) {
                    result = substituteMethodTypeVariables(result, bindings)
                }
            }
            val fromLiteral = classLiteralParameter(result, method, call, receiver)
            if (mentionsTypeVariable(fromLiteral)) {
                inferMethodTypeVariables(method, receiver, call, fromLiteral, types, ignoredArgument = position) ?: fromLiteral
            } else fromLiteral
        }
        val type = candidates.distinctBy { it.describe() }.singleOrNull() ?: return null
        return type.takeUnless { mentionsTypeVariable(it) }
    }

    private fun inferMethodTypeVariablesFromReturn(method: ResolvedMethodDeclaration,
                                                   receiver: com.github.javaparser.resolution.types.ResolvedReferenceType,
                                                   call: MethodCallExpr,
                                                   types: TypeSolver,
                                                   allowEnclosingTypeVariables: Boolean = false,
                                                   depth: Int = 0): Map<ResolvedTypeParameterDeclaration, ResolvedType> {
        if (method.typeParameters.isEmpty() || depth > 8) return emptyMap()
        val expected = expectedExpressionType(call, types, depth) ?: return emptyMap()
        val returnType = nonWildcard(substituteOwnerTypeParameters(receiver, method.declaringType().qualifiedName, method.returnType))
        val variables = method.typeParameters.toList()
        val bindings = mutableMapOf<ResolvedTypeParameterDeclaration, ResolvedType>()
        fun sameVar(a: ResolvedTypeParameterDeclaration, b: ResolvedTypeParameterDeclaration) =
            a.name == b.name && (a.containerId == b.containerId || (a.declaredOnMethod() && b.declaredOnMethod()))
        fun unify(formal: ResolvedType, actual: ResolvedType): Boolean {
            if (formal.isTypeVariable) {
                val tp = formal.asTypeParameter()
                val match = variables.firstOrNull { sameVar(it, tp) } ?: return true
                val existing = bindings[match]
                if (existing == null) {
                    if (allowEnclosingTypeVariables || !mentionsTypeVariable(actual)) bindings[match] = actual
                    return true
                }
                return existing.describe() == actual.describe()
            }
            if (formal.isWildcard && formal.asWildcard().isBounded) {
                return unify(formal.asWildcard().boundedType, nonWildcard(actual))
            }
            if (formal.isReferenceType && actual.isReferenceType) {
                val formalRef = formal.asReferenceType()
                val actualRef = actual.asReferenceType()
                val alignedActual = (listOf(actualRef) + actualRef.allAncestors).firstOrNull { it.qualifiedName == formalRef.qualifiedName }
                if (alignedActual != null) {
                    val fArgs = formalRef.typeParametersValues()
                    val aArgs = alignedActual.typeParametersValues()
                    return fArgs.size == aArgs.size && fArgs.zip(aArgs).all { (f, a) -> unify(f, a) }
                }
                val alignedFormal = (listOf(formalRef) + formalRef.allAncestors).firstOrNull { it.qualifiedName == actualRef.qualifiedName }
                    ?: return true
                val fArgs = alignedFormal.typeParametersValues()
                val aArgs = actualRef.typeParametersValues()
                return fArgs.size == aArgs.size && fArgs.zip(aArgs).all { (f, a) -> unify(f, a) }
            }
            return true
        }
        return if (unify(returnType, expected)) bindings else emptyMap()
    }

    private fun substituteMethodTypeVariables(type: ResolvedType,
                                              bindings: Map<ResolvedTypeParameterDeclaration, ResolvedType>): ResolvedType {
        var current = type
        for ((variable, bound) in bindings) {
            current = replaceTypeVarRecursive(current, variable, bound)
        }
        return nonWildcard(current)
    }

    private fun replaceTypeVarRecursive(type: ResolvedType,
                                        variable: ResolvedTypeParameterDeclaration,
                                        bound: ResolvedType): ResolvedType = when {
        type.isTypeVariable -> {
            val tp = type.asTypeParameter()
            if (tp.name == variable.name && (tp.containerId == variable.containerId || (tp.declaredOnMethod() && variable.declaredOnMethod()))) bound
            else type
        }
        type.isWildcard -> {
            val w = type.asWildcard()
            if (w.isBounded) {
                val inner = replaceTypeVarRecursive(w.boundedType, variable, bound)
                if (inner === w.boundedType) type
                else if (w.isExtends) com.github.javaparser.resolution.types.ResolvedWildcard.extendsBound(inner)
                else com.github.javaparser.resolution.types.ResolvedWildcard.superBound(inner)
            } else type
        }
        type.isReferenceType -> {
            val ref = type.asReferenceType()
            val args = ref.typeParametersValues()
            if (args.isEmpty()) type
            else {
                val updated = args.map { replaceTypeVarRecursive(it, variable, bound) }
                val decl = ref.typeDeclaration.orElse(null)
                if (decl != null && updated.indices.any { updated[it] !== args[it] }) ReferenceTypeImpl(decl, updated)
                else type.replaceTypeVariables(variable, bound)
            }
        }
        else -> type.replaceTypeVariables(variable, bound)
    }

    private fun resolveObjectCreationTarget(creation: ObjectCreationExpr, types: TypeSolver, depth: Int): ResolvedReferenceType? {
        val raw = runCatching { creation.type.resolve().asReferenceType() }.getOrNull() ?: return null
        val isDiamond = creation.type.typeArguments.map { it.isEmpty() }.orElse(false)
        if (!isDiamond) return raw
        val expected = expectedExpressionType(creation, types, depth + 1)
            ?.takeIf { it.isReferenceType }?.asReferenceType() ?: return raw
        val aligned = (listOf(expected) + runCatching { expected.allAncestors }.getOrDefault(emptyList()))
            .firstOrNull { it.qualifiedName == raw.qualifiedName } ?: return raw
        if (aligned.typeParametersValues().isEmpty()) return raw
        val decl = raw.typeDeclaration.orElse(null) ?: return raw
        return if (aligned.typeParametersValues().size == decl.typeParameters.size) {
            ReferenceTypeImpl(decl, aligned.typeParametersValues())
        } else raw
    }

    private fun expectedExpressionType(expression: Expression, types: TypeSolver, depth: Int = 0): ResolvedType? = runCatching {
        if (depth > 8) return@runCatching null
        val value = generateSequence<Expression>(expression) { expr ->
            (expr.parentNode.orElse(null) as? EnclosedExpr)?.takeIf { it.inner === expr }
        }.last()
        val parent = value.parentNode.orElse(null) ?: return@runCatching null
        when (parent) {
            is VariableDeclarator -> if (parent.initializer.orElse(null) === value) {
                nonWildcard(JavaParserFacade.get(types).convertToUsage(parent.type))
            } else null
            is com.github.javaparser.ast.stmt.ReturnStmt -> if (parent.expression.orElse(null) === value) {
                val owner = generateSequence(parent.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                    .firstOrNull { it is LambdaExpr || it is MethodDeclaration || it is com.github.javaparser.ast.body.ConstructorDeclaration }
                when (owner) {
                    is MethodDeclaration -> if (!owner.type.isVoidType) nonWildcard(JavaParserFacade.get(types).convertToUsage(owner.type)) else null
                    is LambdaExpr -> {
                        val returns = lambdaTargetErasures(owner, types, depth + 1).mapNotNull { outerType ->
                            if (!outerType.isReferenceType) return@mapNotNull null
                            val sam = FunctionalInterfaceLogic.getFunctionalMethod(outerType).orElse(null) ?: return@mapNotNull null
                            if (sam.noParams != owner.parameters.size) return@mapNotNull null
                            nonWildcard(outerType.asReferenceType().useThisTypeParametersOnTheGivenType(sam.returnType()))
                        }
                        returns.distinctBy { it.describe() }.singleOrNull()
                    }
                    else -> null
                }
            } else null
            is com.github.javaparser.ast.body.EnumConstantDeclaration -> {
                val pos = parent.arguments.indexOfFirst { it === value }.takeIf { it >= 0 } ?: return@runCatching null
                val enumAst = parent.findAncestor(com.github.javaparser.ast.body.EnumDeclaration::class.java).orElse(null)
                    ?: return@runCatching null
                val astCtors = enumAst.constructors.filter { it.parameters.none { p -> p.isVarArgs } && it.parameters.size == parent.arguments.size }
                val candidates = if (astCtors.isNotEmpty()) {
                    astCtors.map { nonWildcard(JavaParserFacade.get(types).convertToUsage(it.getParameter(pos).type)) }
                } else {
                    val decl = enumAst.resolve()
                    decl.constructors.filter { !it.hasVariadicParameter() && it.numberOfParams == parent.arguments.size }
                        .map { nonWildcard(it.getParam(pos).type) }
                }
                candidates.distinctBy { it.describe() }.singleOrNull()?.takeUnless { mentionsTypeVariable(it) }
            }
            is ObjectCreationExpr -> {
                if (parent.scope.isPresent) return@runCatching null
                val pos = parent.arguments.indexOfFirst { it === value }.takeIf { it >= 0 } ?: return@runCatching null
                val target = parent.type.resolve().asReferenceType()
                val decl = target.typeDeclaration.orElse(null)?.takeUnless { it.isInterface } ?: return@runCatching null
                val ctors = decl.constructors.filter { !it.hasVariadicParameter() && it.numberOfParams == parent.arguments.size }
                val candidates = ctors.map { nonWildcard(target.useThisTypeParametersOnTheGivenType(it.getParam(pos).type)) }
                candidates.distinctBy { it.describe() }.singleOrNull()?.takeUnless { mentionsTypeVariable(it) }
            }
            is MethodCallExpr -> {
                if (parent.scope.orElse(null) === value) {
                    return@runCatching inferReceiverTypeFromChainedCall(value, parent, types, depth + 1)
                }
                val pos = parent.arguments.indexOfFirst { it === value }.takeIf { it >= 0 } ?: return@runCatching null
                val recv = (if (parent.scope.isPresent) typeOf(parent.scope.get(), types) else enclosingOwner(parent))
                    ?.takeIf { it.isReferenceType }?.asReferenceType() ?: return@runCatching null
                val methods = recv.typeDeclaration.orElse(null)?.getAllMethods().orEmpty().map { it.declaration }
                    .filter { it.name == parent.nameAsString && it.numberOfParams == parent.arguments.size }
                if (methods.isEmpty() || methods.any { it.hasVariadicParameter() }) return@runCatching null
                val candidates = methods.map { nonWildcard(substituteOwnerTypeParameters(recv, it.declaringType().qualifiedName, it.getParam(pos).type)) }
                candidates.distinctBy { it.describe() }.singleOrNull()
            }
            else -> null
        }
    }.getOrNull()

    /**
     * Infers the parameterized receiver type of a chained call such as
     * `expr.xmap(..., m -> m.values()).forGetter((Owner o) -> o.field)` when the outer call's
     * argument uniquely binds the receiver declaration's type parameters (without leaking inference variables).
     */
    private fun inferReceiverTypeFromChainedCall(receiverExpr: Expression,
                                                 outerCall: MethodCallExpr,
                                                 types: TypeSolver,
                                                 depth: Int): ResolvedType? {
        if (depth > 8 || outerCall.arguments.isEmpty()) return null
        val recvRaw = erased(receiverExpr, types, depth + 1) ?: return null
        val recvDecl = recvRaw.typeDeclaration.orElse(null) ?: return null
        if (recvDecl.typeParameters.isEmpty()) return null
        val methods = recvDecl.getAllMethods().orEmpty().map { it.declaration }
            .filter { it.name == outerCall.nameAsString && !it.hasVariadicParameter() && it.numberOfParams == outerCall.arguments.size }
        if (methods.isEmpty()) return null
        val classVars = recvDecl.typeParameters.toList()
        fun sameVar(a: ResolvedTypeParameterDeclaration, b: ResolvedTypeParameterDeclaration) =
            a.name == b.name && a.containerId == b.containerId
        val candidates = mutableListOf<ResolvedReferenceType>()
        for (method in methods) {
            val ownerBindings = mutableMapOf<ResolvedTypeParameterDeclaration, ResolvedType>()
            var ok = true
            fun unifyOwner(formal: ResolvedType, actual: ResolvedType): Boolean {
                if (formal.isTypeVariable) {
                    val tp = formal.asTypeParameter()
                    val match = classVars.firstOrNull { sameVar(it, tp) } ?: return true
                    if (leaksInference(actual) || actual.isTypeVariable || actual.isWildcard) return true
                    val existing = ownerBindings[match]
                    if (existing == null) {
                        ownerBindings[match] = actual
                        return true
                    }
                    return existing.describe() == actual.describe()
                }
                if (formal.isWildcard && formal.asWildcard().isBounded) {
                    return unifyOwner(formal.asWildcard().boundedType, nonWildcard(actual))
                }
                if (formal.isReferenceType && actual.isReferenceType) {
                    val fRef = formal.asReferenceType()
                    val aRef = actual.asReferenceType()
                    val aligned = (listOf(aRef) + aRef.allAncestors).firstOrNull { it.qualifiedName == fRef.qualifiedName }
                        ?: return true
                    val fArgs = fRef.typeParametersValues()
                    val aArgs = aligned.typeParametersValues()
                    return fArgs.size == aArgs.size && fArgs.zip(aArgs).all { (f, a) -> unifyOwner(f, a) }
                }
                return true
            }
            for ((index, arg) in outerCall.arguments.withIndex()) {
                val paramType = nonWildcard(method.getParam(index).type)
                val sam = paramType.takeIf { it.isReferenceType }?.let { FunctionalInterfaceLogic.getFunctionalMethod(it).orElse(null) }
                if (arg is LambdaExpr && sam != null && sam.noParams == arg.parameters.size) {
                    if (arg.parameters.any { it.type is UnknownType || it.type.isVarType }) continue
                    val retType = explicitLambdaReturnType(arg, types) ?: continue
                    val formalRet = nonWildcard(paramType.asReferenceType().useThisTypeParametersOnTheGivenType(sam.returnType()))
                    if (!unifyOwner(formalRet, retType)) { ok = false; break }
                } else {
                    val actualArg = typeOf(arg, types) ?: continue
                    if (!unifyOwner(paramType, actualArg)) { ok = false; break }
                }
            }
            if (!ok) continue
            val boundArgs = classVars.map { ownerBindings[it] }
            if (boundArgs.any { it == null }) continue
            candidates += ReferenceTypeImpl(recvDecl, boundArgs.filterNotNull())
        }
        return candidates.distinctBy { it.describe() }.singleOrNull()
    }

    private fun explicitLambdaReturnType(lambda: LambdaExpr, types: TypeSolver): ResolvedType? {
        val expr = lambda.expressionBody.orElse(null)
            ?: lambda.body.findAll(ReturnStmt::class.java).singleOrNull()?.expression?.orElse(null)
            ?: return null
        return runCatching { expr.calculateResolvedType() }.getOrNull()?.takeUnless { leaksInference(it) }
            ?: typeOf(expr, types)?.takeUnless { leaksInference(it) }
    }

    /** An invariant Class<T> parameter and a class literal give the invoked method's T one exact type. */
    private fun classLiteralParameter(result: ResolvedType, method: ResolvedMethodDeclaration, call: MethodCallExpr,
                                      receiver: ResolvedType): ResolvedType {
        if (!result.isTypeVariable) return result
        val variable = result.asTypeParameter()
        fun sameParameter(other: ResolvedTypeParameterDeclaration) = other.declaredOnMethod() &&
            other.name == variable.name && other.containerId == variable.containerId
        if (!variable.declaredOnMethod() || method.typeParameters.none(::sameParameter)) return result
        val bindings = call.arguments.mapIndexedNotNull { index, argument ->
            val literal = argument as? ClassExpr ?: return@mapIndexedNotNull null
            val parameter = receiver.asReferenceType().useThisTypeParametersOnTheGivenType(method.getParam(index).type)
            if (!parameter.isReferenceType || parameter.asReferenceType().qualifiedName != "java.lang.Class") return@mapIndexedNotNull null
            val token = parameter.asReferenceType().typeParametersValues().singleOrNull() ?: return@mapIndexedNotNull null
            if (!token.isTypeVariable || !sameParameter(token.asTypeParameter())) return@mapIndexedNotNull null
            val concrete = literal.type.resolve()
            if (concrete.isPrimitive || concrete.isVoid || mentionsTypeVariable(concrete)) return result
            concrete
        }
        return bindings.distinctBy { it.describe() }.singleOrNull() ?: result
    }

    /**
     * A `var` local: the type of its initializer, or for `for (var x : iterable)` the element type of the array or of
     * the `java.lang.Iterable` it implements. The name must be declared exactly once in its callable or lambda.
     */
    private fun varLocal(name: NameExpr, types: TypeSolver): ResolvedType? {
        val scope = name.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null) ?: return null
        val declarations = scope.findAll(VariableDeclarator::class.java).filter { it.nameAsString == name.nameAsString }
        val declarator = declarations.singleOrNull()?.takeIf { it.type.isVarType } ?: return null
        val declaration = declarator.parentNode.orElse(null) as? VariableDeclarationExpr ?: return null
        val parent = declaration.parentNode.orElse(null)
        val type = if (parent is com.github.javaparser.ast.stmt.ForEachStmt && parent.variable === declaration) {
            val loop = parent
            if (!loop.body.isAncestorOf(name)) return null
            val iterable = copiedList(loop.iterable, types) ?: typeOf(loop.iterable, types) ?: return null
            when {
                iterable.isArray -> iterable.asArrayType().componentType
                iterable.isReferenceType -> iterable.asReferenceType().getAllAncestors().plus(iterable.asReferenceType())
                    .firstOrNull { it.qualifiedName == "java.lang.Iterable" }?.typeParametersValues()?.singleOrNull() ?: return null
                else -> return null
            }
        } else {
            // A same-named field or pattern in an earlier/sibling statement must
            // not follow this local's initializer back to the original use.
            when (parent) {
                is com.github.javaparser.ast.stmt.ExpressionStmt -> {
                    val block = parent.parentNode.orElse(null) as? BlockStmt ?: return null
                    val use = block.statements.indexOfFirst { it.isAncestorOf(name) }
                    val start = block.statements.indexOfFirst { it === parent }
                    if (start < 0 || use <= start) return null
                }
                is com.github.javaparser.ast.stmt.ForStmt -> {
                    if (!parent.isAncestorOf(name) || declaration.isAncestorOf(name)) return null
                }
                else -> return null
            }
            val value = declarator.initializer.orElse(null) ?: return null
            copiedList(value, types) ?: typeOf(value, types) ?: return null
        }
        return type.takeUnless { mentionsTypeVariable(it) || it.isWildcard }
    }

    /** With no target type, List.copyOf(Collection<? extends E>) infers the concrete
     * element type of its argument. Do not carry the unbound E into a stream callback. */
    private fun copiedList(value: Expression, types: TypeSolver): ResolvedType? {
        val call = value as? MethodCallExpr ?: return null
        if (call.nameAsString != "copyOf" || call.arguments.size != 1 || call.typeArguments.isPresent) return null
        val scope = call.scope.orElse(null) ?: return null
        val context = JavaParserFactory.getContext(call, types)
        if (scope.toString() !in setOf("List", "java.util.List") ||
            context.solveSymbol(scope.toString().substringBefore('.')).isSolved ||
            solveStaticType(context, scope.toString())?.qualifiedName != "java.util.List") return null
        val source = typeOf(call.getArgument(0), types)?.takeIf { it.isReferenceType }?.asReferenceType() ?: return null
        val collection = (listOf(source) + source.allAncestors).firstOrNull { it.qualifiedName == "java.util.Collection" }
            ?: return null
        val element = collection.typeParametersValues().singleOrNull() ?: return null
        if (element.isWildcard || mentionsTypeVariable(element)) return null
        return ReferenceTypeImpl(types.solveType("java.util.List"), listOf(element))
    }

    /**
     * The erasure (JLS 4.6) of an implicitly typed lambda parameter's static type, for callers that only need its class
     * or interface: whether it is a RecipeProvider and which public members it declares. Builder chains (Registrate's
     * `block(name, p -> ...).transform(...).recipe((c, p) -> ...)`) infer their type arguments from lambda and method
     * reference arguments that JavaParser cannot type, so the exact parameter type stays unknown, but every link still
     * has a proven erasure ([erased]). A qualified call searches its receiver's erasure, an unqualified one the type
     * JLS 15.12.1 searches ([enclosingOwner]), and construction searches the declared type's constructors. Every
     * matching fixed-arity overload whose parameter there is a functional interface of the lambda's
     * arity (JLS 15.12.2.1; other overloads are not applicable to the lambda) takes, at [index], a type whose erasure is
     * the same class or interface once the receiver's and the interface's type arguments are applied. A parameter that
     * is a type variable there, or overloads that disagree, leave it unknown.
     */
    fun lambdaParameterErasure(lambda: LambdaExpr, index: Int, types: TypeSolver): ResolvedType? =
        lambdaParamErasure(lambda, index, types, 0)

    private fun lambdaParamErasure(lambda: LambdaExpr, index: Int, types: TypeSolver, depth: Int): ResolvedType? {
        if (depth > 8 || lambda.getParameter(index).type !is UnknownType) return null
        val memo = lambdaParamMemo.get() ?: return memoized { lambdaParamErasure(lambda, index, types, depth) }
        val perLambda = memo.getOrPut(lambda) { mutableMapOf() }
        if (index in perLambda) return perLambda[index].let { if (it === untyped) null else it as ResolvedType }
        perLambda[index] = untyped
        val computed = runCatching {
            val value = enclosingPolyExpression(lambda)
            val directCall = value.parentNode.orElse(null) as? MethodCallExpr
            val directReceiver = directCall?.let { if (it.scope.isPresent) erased(it.scope.get(), types, depth + 1) else enclosingOwner(it) }
            val targets = lambdaTargetErasures(lambda, types, depth)
            val names = mutableListOf<ResolvedType>()
            for (parameter in targets) {
                val functional = FunctionalInterfaceLogic.getFunctionalMethod(parameter).orElse(null) ?: continue
                if (functional.noParams != lambda.parameters.size) continue
                var type = parameter.asReferenceType().useThisTypeParametersOnTheGivenType(functional.getParamType(index))
                if (type.isWildcard) type = if (type.asWildcard().isBounded) type.asWildcard().boundedType else return@runCatching null
                if (type.isTypeVariable && directCall != null && directReceiver != null) {
                    val methods = directReceiver.typeDeclaration.orElse(null)?.allMethods.orEmpty().map { it.declaration }
                        .filter { it.name == directCall.nameAsString && it.numberOfParams == directCall.arguments.size }
                    val bound = methods.mapNotNull { m -> lexicalClassTokenBound(type, m, directCall, directReceiver) }
                        .distinctBy { it.describe() }.singleOrNull()
                    if (bound != null) type = bound
                }
                if (type.isTypeVariable) declaredTypeParameterErasure(type, lambda)?.let { type = it }
                if (type.isTypeVariable || leaksInference(type) && !type.isReferenceType) return@runCatching null
                names += type
            }
            val distinct = names.map { if (it.isReferenceType) it.asReferenceType().qualifiedName else it.describe() }.toSet()
            if (distinct.size == 1) names.first() else null
        }.getOrNull()
        if (computed != null) perLambda[index] = computed
        return computed
    }

    private fun lambdaTargetErasures(lambda: LambdaExpr, types: TypeSolver, depth: Int): List<ResolvedType> {
        if (depth > 8) return emptyList()
        val value = enclosingPolyExpression(lambda)
        enclosingReturnLambda(value)?.let { outer ->
            val outerTargets = lambdaTargetErasures(outer, types, depth + 1)
            return outerTargets.mapNotNull { outerType ->
                if (!outerType.isReferenceType) return@mapNotNull null
                val sam = FunctionalInterfaceLogic.getFunctionalMethod(outerType).orElse(null) ?: return@mapNotNull null
                if (sam.noParams != outer.parameters.size) return@mapNotNull null
                var returned = nonWildcard(outerType.asReferenceType().useThisTypeParametersOnTheGivenType(sam.returnType()))
                if (returned.isWildcard && returned.asWildcard().isExtends) returned = returned.asWildcard().boundedType
                returned.takeIf { it.isReferenceType && !leaksInference(it) }
            }
        }
        val call = value.parentNode.orElse(null) as? NodeWithArguments<*>
            ?: return listOfNotNull(declaredTargetType(value, types)?.let { if (it.isReferenceType) it else declaredTypeParameterErasure(it) })
        val position = call.arguments.indexOfFirst { it === value }.takeIf { it >= 0 } ?: return emptyList()
        val (receiver, candidates) = when (call) {
            is MethodCallExpr -> {
                val target = if (call.scope.isPresent) erased(call.scope.get(), types, depth + 1) else enclosingOwner(call)
                target ?: return emptyList()
                val methods = target.typeDeclaration.orElse(null)?.allMethods.orEmpty().map { it.declaration }
                    .filter { it.name == call.nameAsString }
                target to methods
            }
            is ObjectCreationExpr -> {
                if (call.scope.isPresent) return emptyList()
                val target = resolveObjectCreationTarget(call, types, depth) ?: return emptyList()
                val declaration = target.typeDeclaration.orElse(null)
                if (declaration == null || declaration.isInterface) target to emptyList()
                else target to declaration.constructors.orEmpty()
            }
            is com.github.javaparser.ast.body.EnumConstantDeclaration -> {
                val owner = call.findAncestor(com.github.javaparser.ast.body.EnumDeclaration::class.java).orElse(null)
                    ?: return emptyList()
                val declaration = runCatching { owner.resolve() }.getOrNull() ?: return emptyList()
                ReferenceTypeImpl(declaration) to declaration.constructors.orEmpty()
            }
            is com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt -> {
                if (call.isThis || call.expression.isPresent) return emptyList()
                val constructor = call.findAncestor(com.github.javaparser.ast.body.ConstructorDeclaration::class.java).orElse(null)
                    ?: return emptyList()
                val owner = constructor.parentNode.orElse(null) as? com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
                    ?: return emptyList()
                val target = owner.extendedTypes.singleOrNull()?.resolve()?.asReferenceType() ?: return emptyList()
                target to target.typeDeclaration.orElse(null)?.constructors.orEmpty()
            }
            else -> return emptyList()
        }
        if (candidates.any { it.hasVariadicParameter() && call.arguments.size >= it.numberOfParams - 1 }) return emptyList()
        val methods = candidates.filter { it.numberOfParams == call.arguments.size }
        if (methods.isEmpty()) return emptyList()
        val resolved = mutableListOf<ResolvedType>()
        for (method in methods) {
            var parameter = nonWildcard(substituteOwnerTypeParameters(receiver, method.declaringType().qualifiedName, method.getParam(position).type))
            if (!parameter.isReferenceType) {
                if (parameter.isTypeVariable) return emptyList()
                continue
            }
            if (call is MethodCallExpr && method is ResolvedMethodDeclaration && mentionsTypeVariable(parameter)) {
                val fromReturn = {
                    val bindings = inferMethodTypeVariablesFromReturn(method, receiver, call, types, allowEnclosingTypeVariables = true, depth = depth + 1)
                    if (bindings.isEmpty()) null
                    else substituteMethodTypeVariables(parameter, bindings).takeIf { it.isReferenceType && it != parameter }
                }
                parameter = inferMethodTypeVariables(method, receiver, call, parameter, types, ignoredArgument = position)
                    ?: fromReturn()
                    ?: lexicalClassTokenBound(parameter, method, call, receiver) ?: parameter
            }
            resolved += parameter
        }
        return resolved
    }

    /**
     * An invariant Class<R> argument can bind a callback's type variable to a variable of the enclosing method.
     * For member lookup the latter contributes its declared upper bound, with its enclosing type arguments intact.
     */
    private fun lexicalClassTokenBound(type: ResolvedType, method: ResolvedMethodDeclaration,
                                       call: MethodCallExpr, receiver: ResolvedReferenceType): ResolvedType? {
        if (!type.isTypeVariable) return null
        val formal = type.asTypeParameter()
        fun same(first: ResolvedTypeParameterDeclaration, second: ResolvedTypeParameterDeclaration): Boolean =
            first.name == second.name && first.containerId == second.containerId
        if (method.typeParameters.none { same(it, formal) }) return null
        val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null)?.resolve() ?: return null
        val variables = call.arguments.mapIndexedNotNull { index, argument ->
            val parameter = receiver.useThisTypeParametersOnTheGivenType(method.getParam(index).type)
            val slot = parameter.takeIf { it.isReferenceType && it.asReferenceType().qualifiedName == "java.lang.Class" }
                ?.asReferenceType()?.typeParametersValues()?.singleOrNull() ?: return@mapIndexedNotNull null
            if (!slot.isTypeVariable || !same(slot.asTypeParameter(), formal)) return@mapIndexedNotNull null
            val actual = runCatching { argument.calculateResolvedType() }.getOrNull() ?: return null
            val token = actual.takeIf { it.isReferenceType && it.asReferenceType().qualifiedName == "java.lang.Class" }
                ?.asReferenceType()?.typeParametersValues()?.singleOrNull()?.takeIf { it.isTypeVariable }
                ?.asTypeParameter() ?: return null
            token.takeIf { variable -> enclosing.typeParameters.any { same(it, variable) } } ?: return null
        }
        val bound = variables.distinctBy { it.containerId to it.name }.singleOrNull()?.bounds?.singleOrNull()
            ?.takeIf { it.isExtends }?.type ?: return null
        return bound.takeIf { it.isReferenceType && it.asReferenceType().qualifiedName != "java.lang.Object" }
    }

    /**
     * The type an unqualified call searches (JLS 15.12.1): the innermost enclosing class or interface that has a member
     * method of that name, declared or inherited; such members shadow static imports. An anonymous class or enum constant
     * body that declares the name itself is not resolved here, so the owner stays unknown.
     */
    private fun enclosingOwner(call: MethodCallExpr): com.github.javaparser.resolution.types.ResolvedReferenceType? {
        var node: com.github.javaparser.ast.Node? = call.parentNode.orElse(null)
        while (node != null) {
            val body = when (node) {
                is ObjectCreationExpr -> node.anonymousClassBody.orElse(null)
                is com.github.javaparser.ast.body.EnumConstantDeclaration -> node.classBody.takeIf { it.isNonEmpty }
                else -> null
            }
            if (body != null && body.any { it is com.github.javaparser.ast.body.MethodDeclaration && it.nameAsString == call.nameAsString }) return null
            val type = when (node) {
                is com.github.javaparser.ast.body.TypeDeclaration<*> -> node.resolve()
                is ObjectCreationExpr -> if (node.anonymousClassBody.isPresent) node.type.resolve().asReferenceType().typeDeclaration.orElse(null) else null
                else -> null
            }
            if (type != null && type.allMethods.any { it.name == call.nameAsString }) return ReferenceTypeImpl(type)
            node = node.parentNode.orElse(null)
        }
        return null
    }

    /**
     * The static type of [expression] with a proven top-level class or interface (its erasure); its type arguments may
     * still be free type variables. A call's type is its declared return type with the receiver's type arguments applied
     * and the method's own type variables bound first-order from the arguments' types as [inferMethodTypeVariables] binds
     * them; every plausible same-name overload (by arity and the arguments that are typed) must give the same erasure,
     * the most derived override standing for those it overrides. An unbound type variable as the result is unknown.
     */
    fun erased(expression: Expression, types: TypeSolver): com.github.javaparser.resolution.types.ResolvedReferenceType? =
        erased(expression, types, 0)

    private fun erased(expression: Expression, types: TypeSolver, depth: Int): com.github.javaparser.resolution.types.ResolvedReferenceType? {
        if (depth > 64) return null
        val memo = erasedMemo.get() ?: return memoized { erased(expression, types, depth) }
        memo[expression]?.let { return if (it === untyped) null else it as ResolvedReferenceType }
        memo[expression] = untyped
        val computed = typeOf(expression, types)?.let { if (it.isReferenceType) it.asReferenceType() else null }
            ?: when (expression) {
                is NameExpr -> if (depth <= 8) lambdaReceiver(expression, types, depth + 1)?.takeIf { it.isReferenceType }?.asReferenceType() else null
                is EnclosedExpr -> erased(expression.inner, types, depth + 1)
                is MethodCallExpr -> runCatching { erasedCall(expression, types, depth) }.getOrNull()
                else -> null
            }
        if (computed != null) memo[expression] = computed
        return computed
    }

    /**
     * The JLS 4.6 erasure proved by a class or interface type parameter's single declared extends bound. Builder self
     * types such as `AbstractRegistrate<S extends AbstractRegistrate<S>>#object(): S` retain that bound even when their
     * exact instantiation is unavailable. Method inference variables, unbounded/Object-only parameters, intersection
     * bounds and unresolved bounds stay unknown.
     */
    private fun declaredTypeParameterErasure(type: ResolvedType, site: com.github.javaparser.ast.Node? = null): com.github.javaparser.resolution.types.ResolvedReferenceType? {
        if (!type.isTypeVariable) return null
        val variable = type.asTypeParameter()
        val inEnclosingMethod = variable.declaredOnMethod() && site != null &&
            generateSequence(site.findAncestor(MethodDeclaration::class.java).orElse(null)) {
                it.findAncestor(MethodDeclaration::class.java).orElse(null)
            }.any { m ->
                runCatching { m.resolve().typeParameters.any { p -> p.name == variable.name && p.containerId == variable.containerId } }.getOrDefault(false)
            }
        if (!variable.declaredOnType() && !inEnclosingMethod) return null
        val bound = variable.bounds.singleOrNull()?.takeIf { it.isExtends }?.type ?: return null
        if (!bound.isReferenceType || leaksInference(bound)) return null
        val reference = bound.asReferenceType()
        if (reference.qualifiedName == "java.lang.Object") return null
        val declaration = reference.typeDeclaration.orElse(null) ?: return null
        return ReferenceTypeImpl(declaration)
    }

    private fun erasedCall(call: MethodCallExpr, types: TypeSolver, depth: Int): com.github.javaparser.resolution.types.ResolvedReferenceType? {
        val receiver = if (call.scope.isPresent) erased(call.scope.get(), types, depth + 1) ?: return null else null
        val arguments = call.arguments.map { argument -> typeOf(argument, types) ?: erased(argument, types, depth + 1) }
        val methods = if (receiver == null) listOf(runCatching { call.resolve() }.getOrNull() ?: return null) else {
            val declaration = receiver.typeDeclaration.orElse(null) ?: return null
            val plausible = declaration.allMethods.map { it.declaration }.filter { method ->
                val count = method.numberOfParams
                method.name == call.nameAsString &&
                    (if (method.hasVariadicParameter()) arguments.size >= count - 1 else arguments.size == count) &&
                    arguments.indices.all { index ->
                        // Only a typed argument against a parameter free of type variables can rule an overload out;
                        // JavaParser answers false for generic parameters that javac would infer.
                        val strict = typeOf(call.getArgument(index), types)
                        val component = receiver.useThisTypeParametersOnTheGivenType(parameterAt(method, index))
                        val whole = receiver.useThisTypeParametersOnTheGivenType(method.getParam(minOf(index, count - 1)).type)
                        strict == null || mentionsTypeVariable(component) || mentionsTypeVariable(whole) || runCatching {
                            component.isAssignableBy(strict) || method.hasVariadicParameter() && index == count - 1 && whole.isAssignableBy(strict)
                        }.getOrDefault(true)
                    }
            }
            plausible.groupBy { it.signature }.values.map { overriding ->
                mostDerivedOverride(overriding) ?: return null
            }
        }
        if (methods.isEmpty()) return null
        val results = methods.map { method ->
            fun applied(type: ResolvedType) = receiver?.useThisTypeParametersOnTheGivenType(type) ?: type
            val variables = method.typeParameters.map { it.name }.toSet()
            val bindings = mutableMapOf<String, ResolvedType>()
            fun erasure(type: ResolvedType) = if (type.isReferenceType) type.asReferenceType().qualifiedName else type.describe()
            fun bind(parameter: ResolvedType, argument: ResolvedType): Boolean {
                if (parameter.isTypeVariable && parameter.asTypeParameter().declaredOnMethod() && parameter.asTypeParameter().name in variables) {
                    if (argument.isPrimitive || argument.isTypeVariable || leaksInference(argument) && !argument.isReferenceType) return true
                    val name = parameter.asTypeParameter().name
                    val existing = bindings[name] ?: run { bindings[name] = argument; return true }
                    if (erasure(existing) != erasure(argument)) return false
                    // Same class, different type arguments: only the erasure is proven, so later links cannot read them.
                    if (existing.describe() != argument.describe() && existing.isReferenceType) {
                        bindings[name] = ReferenceTypeImpl(existing.asReferenceType().typeDeclaration.orElse(null) ?: return false)
                    }
                    return true
                }
                if (parameter.isWildcard && parameter.asWildcard().isBounded) return bind(parameter.asWildcard().boundedType, argument)
                if (parameter.isReferenceType && argument.isReferenceType) {
                    val target = (listOf(argument.asReferenceType()) + argument.asReferenceType().allAncestors)
                        .firstOrNull { it.qualifiedName == parameter.asReferenceType().qualifiedName } ?: return true
                    val values = target.typeParametersValues()
                    return values.isEmpty() || parameter.asReferenceType().typeParametersValues().zip(values).all { (p, a) -> bind(p, a) }
                }
                return true
            }
            for ((index, argument) in arguments.withIndex()) {
                if (argument != null && !bind(applied(parameterAt(method, index)), argument)) return null
            }
            val directResult = applied(method.returnType)
            val resultVariable = directResult.takeIf { result ->
                result.isTypeVariable && result.asTypeParameter().declaredOnMethod() &&
                    result.asTypeParameter().name in variables && result.asTypeParameter().name !in bindings
            }?.asTypeParameter()
            if (resultVariable != null) {
                for ((index, argument) in arguments.withIndex()) {
                    if (argument != null) continue
                    val argExpr = call.getArgument(index)
                    if (argExpr !is MethodReferenceExpr && argExpr !is LambdaExpr) continue
                    val functional = nonWildcard(applied(parameterAt(method, index)))
                    if (!functional.isReferenceType) continue
                    val sam = FunctionalInterfaceLogic.getFunctionalMethod(functional).orElse(null) ?: continue
                    val rawExpected = functional.asReferenceType().useThisTypeParametersOnTheGivenType(sam.returnType())
                    val expectedResult = if (rawExpected.isWildcard && rawExpected.asWildcard().isExtends) {
                        rawExpected.asWildcard().boundedType
                    } else {
                        rawExpected
                    }
                    if (!expectedResult.isTypeVariable) continue
                    val functionalVariable = expectedResult.asTypeParameter()
                    if (!functionalVariable.declaredOnMethod() || functionalVariable.name != resultVariable.name ||
                        functionalVariable.containerId != resultVariable.containerId) continue
                    if (argExpr is MethodReferenceExpr) {
                        val referencedResult = sourceStaticReferenceResult(argExpr, functional) ?: return null
                        if (!bind(expectedResult, referencedResult)) return null
                    } else if (argExpr is LambdaExpr) {
                        val returnExprs = mutableListOf<Expression>()
                        val exprBody = argExpr.expressionBody.orElse(null)
                        if (exprBody != null) {
                            returnExprs += exprBody
                        } else {
                            val returnsInLambda = argExpr.body.findAll(ReturnStmt::class.java).filter { ret ->
                                var cur: Node? = ret.parentNode.orElse(null)
                                var owner: Node? = null
                                while (cur != null) {
                                    if (cur is LambdaExpr || cur is CallableDeclaration<*> || cur is TypeDeclaration<*> ||
                                        (cur is ObjectCreationExpr && cur.anonymousClassBody.isPresent)) {
                                        owner = cur
                                        break
                                    }
                                    cur = cur.parentNode.orElse(null)
                                }
                                owner === argExpr
                            }
                            if (returnsInLambda.any { !it.expression.isPresent }) return null
                            returnExprs.addAll(returnsInLambda.mapNotNull { it.expression.orElse(null) })
                        }
                        for (retExpr in returnExprs) {
                            if (retExpr is NullLiteralExpr) continue
                            val retType = typeOf(retExpr, types) ?: erased(retExpr, types, depth + 1) ?: return null
                            val normalized = if (retType.isReferenceType && mentionsTypeVariable(retType)) {
                                val decl = retType.asReferenceType().typeDeclaration.orElse(null) ?: return null
                                ReferenceTypeImpl(decl)
                            } else {
                                retType
                            }
                            if (!bind(expectedResult, normalized)) return null
                        }
                    }
                }
            }
            var result = directResult
            for (variable in method.typeParameters) bindings[variable.name]?.let { result = result.replaceTypeVariables(variable, it) }
            if (result.isWildcard && result.asWildcard().isExtends) result = result.asWildcard().boundedType
            if (result.isReferenceType) result.asReferenceType() else declaredTypeParameterErasure(result) ?: return null
        }
        return results.takeIf { list -> list.map { it.qualifiedName }.toSet().size == 1 }?.first()
    }

    /**
     * The method [call] invokes when JavaParser cannot resolve it but its receiver has a proven class or interface: an
     * implicitly typed lambda parameter by its erasure ([lambdaParameterErasure]; Registrate's `.recipe((ctx, prov) -> ...
     * prov.has(item))`) or a typed expression. Among the receiver type's same-name, same-arity methods (none variadic, the most
     * derived declaration standing for those of the same signature it hides or overrides) exactly one accepts every argument
     * whose type is known; otherwise unknown.
     */
    fun methodOnErasure(call: MethodCallExpr, types: TypeSolver): ResolvedMethodDeclaration? = runCatching {
        val scope = call.scope.orElse(null) ?: return@runCatching null
        val lambda = lambdaReceiver(scope, types)
        if (lambda != null) return@runCatching lambdaChainCandidates(call, lambda, types).singleOrNull()
        val receiver = typeOf(scope, types) ?: return@runCatching null
        if (!receiver.isReferenceType) return@runCatching null
        candidates(call, receiver, call.arguments.map { typeOf(it, types) }).singleOrNull()
    }.getOrNull()

    /** The enclosing lambda declaring [name] as an implicitly typed parameter, with its index. */
    private fun enclosingLambdaParameter(use: Node, name: String): Pair<LambdaExpr, Int>? {
        var child: Node = use
        var node = use.parentNode.orElse(null)
        while (node != null) {
            if (node is CallableDeclaration<*> || node is TypeDeclaration<*> ||
                node is ObjectCreationExpr && node.anonymousClassBody.orElse(null)?.any { it === child || it.isAncestorOf(child) } == true ||
                node is EnumConstantDeclaration && node.classBody.any { it === child || it.isAncestorOf(child) }) return null
            if (node is LambdaExpr) {
                val index = node.parameters.indexOfFirst { it.nameAsString == name }
                if (index >= 0) return if (node.getParameter(index).type is UnknownType) node to index else null
            }
            child = node
            node = node.parentNode.orElse(null)
        }
        return null
    }

    /**
     * The static type of [expression] in which the type variables in scope there stand for themselves (JLS 6.3: a class's
     * type parameters inside its instance members, lambdas included), for callers that read a type variable's bounds (an
     * entry of type `T extends Block` is a Block). The other typings refuse every type variable. javac types the receiver of
     * an unqualified call as `this` (JLS 15.12.1, 15.8.3): inside Registrate's `BlockBuilder<T extends Block, P>`, the call
     * `setData(ProviderType.LOOT, (ctx, prov) -> ... ctx.getEntry() ...)` invokes Builder#setData(ProviderType<? extends D>,
     * NonNullBiConsumer<DataGenContext<R, T>, D>) on BlockBuilder<T, P>, so `ctx` is a DataGenContext<Block, T> and
     * `ctx.getEntry()` a T. Proven links only:
     * - an implicitly typed lambda parameter of a call argument: every same-name, same-arity method of the receiver's type
     *   (none variadic) whose parameter there is a functional interface of the lambda's arity takes, at that index, the same
     *   type once the receiver's and the interface's type arguments are applied; a parameter that is a type variable (the
     *   lambda may target it, JLS 15.12.2.1) or a type mentioning the invoked method's own type variables (javac infers
     *   them) leaves it unknown;
     * - a call: its same-name, same-arity methods of the receiver's type (a type variable's single class or interface bound,
     *   JLS 4.4), none variadic or generic, return one type once the receiver's type arguments are applied, the most derived
     *   override standing for those it overrides;
     * - the result mentions only type parameters of types that enclose [expression] in their instance context.
     * Anything else is unknown (null).
     */
    fun scopedType(expression: Expression, types: TypeSolver): ResolvedType? =
        runCatching { scoped(expression, types, 0) }.getOrNull()?.takeIf { inScope(it, expression) }

    private fun scoped(expression: Expression, types: TypeSolver, depth: Int): ResolvedType? {
        if (depth > 32) return null
        // A lambda parameter is typed from its call first: JavaParser can answer the declaring interface's own type
        // variables for it (`DataGenContext<R, T>` of Builder instead of BlockBuilder's), which are not in scope here.
        return when (expression) {
            is EnclosedExpr -> scoped(expression.inner, types, depth + 1)
            is NameExpr -> (if (implicitLambdaParameter(expression)) scopedLambdaParameter(expression, types, depth) else null) ?: typeOf(expression, types)
            is MethodCallExpr -> typeOf(expression, types) ?: scopedCall(expression, types, depth)
            else -> typeOf(expression, types)
        }
    }

    /** True when [name] names an implicitly typed parameter of an enclosing lambda. */
    private fun implicitLambdaParameter(name: NameExpr): Boolean {
        var node = name.parentNode.orElse(null)
        while (node != null) {
            if (node is LambdaExpr) node.parameters.firstOrNull { it.nameAsString == name.nameAsString }?.let { return it.type is UnknownType }
            node = node.parentNode.orElse(null)
        }
        return false
    }

    /** The receiver whose members [call] searches: its typed scope, else `this` of the type JLS 15.12.1 searches. */
    private fun scopedReceiver(call: MethodCallExpr, types: TypeSolver, depth: Int): com.github.javaparser.resolution.types.ResolvedReferenceType? {
        if (!call.scope.isPresent) return enclosingOwner(call)
        val scope = scoped(call.scope.get(), types, depth + 1) ?: return null
        if (scope.isReferenceType) return scope.asReferenceType()
        if (!scope.isTypeVariable) return null
        val bound = scope.asTypeParameter().bounds.singleOrNull()?.takeIf { it.isExtends }?.type ?: return null
        return if (bound.isReferenceType) bound.asReferenceType() else null
    }

    private fun scopedLambdaParameter(name: NameExpr, types: TypeSolver, depth: Int): ResolvedType? {
        var node = name.parentNode.orElse(null)
        while (node != null) {
            if (node is LambdaExpr) {
                val index = node.parameters.indexOfFirst { it.nameAsString == name.nameAsString }
                if (index >= 0) {
                    if (node.body.findFirst(VariableDeclarator::class.java) { it.nameAsString == name.nameAsString }.isPresent) return null
                    if (node.getParameter(index).type !is UnknownType) return JavaParserFacade.get(types).convertToUsage(node.getParameter(index).type)
                    val lambda: LambdaExpr = node
                    return scopedLambdaParamByIndex(lambda, index, types, depth)
                }
            }
            node = node.parentNode.orElse(null)
        }
        return null
    }

    private fun scopedLambdaParamByIndex(lambda: LambdaExpr, index: Int, types: TypeSolver, depth: Int): ResolvedType? {
        if (depth > 8) return null
        val targets = scopedLambdaTargets(lambda, types, depth) ?: return null
        val candidates = mutableListOf<ResolvedType>()
        for (parameter in targets) {
            val functional = FunctionalInterfaceLogic.getFunctionalMethod(parameter).orElse(null) ?: continue
            if (functional.noParams != lambda.parameters.size) continue
            val type = parameter.asReferenceType().useThisTypeParametersOnTheGivenType(functional.getParamType(index))
            if (leaksInference(type) || methodVariables(type).isNotEmpty()) return null
            candidates += type
        }
        return candidates.distinctBy { it.describe() }.singleOrNull()
    }

    private fun scopedLambdaTargets(lambda: LambdaExpr, types: TypeSolver, depth: Int): List<ResolvedType>? {
        if (depth > 8) return null
        val value = enclosingPolyExpression(lambda)
        enclosingReturnLambda(value)?.let { outer ->
            val outerTargets = scopedLambdaTargets(outer, types, depth + 1) ?: return null
            return outerTargets.mapNotNull { outerType ->
                if (!outerType.isReferenceType) return@mapNotNull null
                val sam = FunctionalInterfaceLogic.getFunctionalMethod(outerType).orElse(null) ?: return@mapNotNull null
                if (sam.noParams != outer.parameters.size) return@mapNotNull null
                val returned = nonWildcard(outerType.asReferenceType().useThisTypeParametersOnTheGivenType(sam.returnType()))
                returned.takeIf { it.isReferenceType && !leaksInference(it) }
            }
        }
        val call = value.parentNode.orElse(null) as? MethodCallExpr
            ?: return declaredTargetType(value, types)?.let { listOf(it) }
        val position = call.arguments.indexOfFirst { it === value }.takeIf { it >= 0 } ?: return null
        val receiver = scopedReceiver(call, types, depth) ?: return null
        val methods = receiver.typeDeclaration.orElse(null)?.allMethods.orEmpty().map { it.declaration }
            .filter { it.name == call.nameAsString && it.numberOfParams == call.arguments.size }
        if (methods.isEmpty() || methods.any { it.hasVariadicParameter() }) return null
        val targets = mutableListOf<ResolvedType>()
        for (method in methods) {
            val parameter = nonWildcard(receiver.useThisTypeParametersOnTheGivenType(method.getParam(position).type))
            if (!parameter.isReferenceType) {
                if (parameter.isTypeVariable) return null
                continue
            }
            targets += parameter
        }
        return targets
    }

    private fun scopedCall(call: MethodCallExpr, types: TypeSolver, depth: Int): ResolvedType? {
        val receiver = scopedReceiver(call, types, depth) ?: return null
        val methods = receiver.typeDeclaration.orElse(null)?.allMethods.orEmpty().map { it.declaration }
            .filter { it.name == call.nameAsString && it.numberOfParams == call.arguments.size }
        if (methods.isEmpty() || methods.any { it.hasVariadicParameter() || it.typeParameters.isNotEmpty() }) return null
        val declarations = methods.groupBy { it.signature }.values.map { overriding ->
            mostDerivedOverride(overriding) ?: return null
        }
        val returns = declarations.map { method ->
            receiver.useThisTypeParametersOnTheGivenType(method.returnType).let { if (it.isWildcard && it.asWildcard().isExtends) it.asWildcard().boundedType else it }
        }
        val type = returns.distinctBy { it.describe() }.singleOrNull() ?: return null
        return type.takeUnless { leaksInference(it) || methodVariables(it).isNotEmpty() }
    }

    private fun typeVariables(type: ResolvedType): List<com.github.javaparser.resolution.declarations.ResolvedTypeParameterDeclaration> = when {
        type.isTypeVariable -> listOf(type.asTypeParameter())
        type.isReferenceType -> type.asReferenceType().typeParametersValues().flatMap { typeVariables(it) }
        type.isWildcard -> if (type.asWildcard().isBounded) typeVariables(type.asWildcard().boundedType) else emptyList()
        type.isArray -> typeVariables(type.asArrayType().componentType)
        else -> emptyList()
    }

    private fun methodVariables(type: ResolvedType) = typeVariables(type).filter { !it.declaredOnType() }

    /**
     * True when every type variable [type] mentions is a type parameter of a class or interface enclosing [at] in its instance
     * context: a static member (method, field, initializer or member type, interfaces, enums and records included) leaves the
     * type parameters of the types outside it (JLS 8.1.3).
     */
    private fun inScope(type: ResolvedType, at: com.github.javaparser.ast.Node): Boolean {
        val variables = typeVariables(type)
        if (variables.isEmpty()) return true
        if (variables.any { !it.declaredOnType() }) return false
        val visible = mutableSetOf<String>()
        var instance = true
        var node: com.github.javaparser.ast.Node? = at.parentNode.orElse(null)
        while (node != null) {
            when (node) {
                is com.github.javaparser.ast.body.MethodDeclaration -> if (node.isStatic) instance = false
                is com.github.javaparser.ast.body.FieldDeclaration -> if (node.isStatic) instance = false
                is com.github.javaparser.ast.body.InitializerDeclaration -> if (node.isStatic) instance = false
                is com.github.javaparser.ast.body.TypeDeclaration<*> -> {
                    if (instance) visible += node.resolve().qualifiedName
                    // Interfaces, enums and records (member or local) and member types of interfaces are implicitly static.
                    val parent = node.parentNode.orElse(null)
                    val implicitlyStatic = node !is com.github.javaparser.ast.body.ClassOrInterfaceDeclaration || node.isInterface ||
                        parent is com.github.javaparser.ast.body.ClassOrInterfaceDeclaration && parent.isInterface
                    if (node.isStatic || implicitlyStatic || node.isTopLevelType) instance = false
                }
            }
            node = node.parentNode.orElse(null)
        }
        return variables.all { it.containerQualifiedName in visible }
    }

    /** The declared type a call argument at [index] is passed to (the component type past a variadic parameter's start). */
    private fun parameterAt(method: ResolvedMethodDeclaration, index: Int): ResolvedType {
        val last = method.numberOfParams - 1
        if (method.hasVariadicParameter() && index >= last) {
            val type = method.getParam(last).type
            return if (type.isArray) type.asArrayType().componentType else type
        }
        return method.getParam(index).type
    }

    private fun lambdaParameter(name: NameExpr, types: TypeSolver): ResolvedType? {
        var node = name.parentNode.orElse(null)
        while (node != null) {
            if (node is LambdaExpr) {
                val index = node.parameters.indexOfFirst { it.nameAsString == name.nameAsString }
                if (index >= 0) {
                    if (node.body.findFirst(VariableDeclarator::class.java) { it.nameAsString == name.nameAsString }.isPresent) return null
                    if (node.getParameter(index).type !is UnknownType && !node.getParameter(index).type.isVarType)
                        return JavaParserFacade.get(types).convertToUsage(node.getParameter(index).type)
                    val lambda: LambdaExpr = node
                    return strictLambdaParameter(lambda, index, types, 0)
                }
            }
            node = node.parentNode.orElse(null)
        }
        return null
    }

    private fun strictLambdaParameter(lambda: LambdaExpr, index: Int, types: TypeSolver, depth: Int): ResolvedType? {
        if (depth > 8) return null
        val value = enclosingPolyExpression(lambda)
        enclosingReturnLambda(value)?.let { outer ->
            val targets = strictLambdaTargets(outer, types, depth + 1) ?: return null
            val candidates = targets.mapNotNull { outerType ->
                if (!outerType.isReferenceType) return@mapNotNull null
                val sam = FunctionalInterfaceLogic.getFunctionalMethod(outerType).orElse(null) ?: return@mapNotNull null
                if (sam.noParams != outer.parameters.size) return@mapNotNull null
                val returned = nonWildcard(outerType.asReferenceType().useThisTypeParametersOnTheGivenType(sam.returnType()))
                if (!returned.isReferenceType) return@mapNotNull null
                val innerSam = FunctionalInterfaceLogic.getFunctionalMethod(returned).orElse(null) ?: return@mapNotNull null
                if (innerSam.noParams != lambda.parameters.size) return@mapNotNull null
                returned.asReferenceType().useThisTypeParametersOnTheGivenType(innerSam.getParamType(index))
            }
            val single = candidates.distinctBy { it.describe() }.singleOrNull() ?: return null
            return single.takeUnless { mentionsTypeVariable(it) }
        }
        (value.parentNode.orElse(null) as? MethodCallExpr)?.let { call -> return argumentLambdaParameter(call, lambda, index, types) }
        (value.parentNode.orElse(null) as? ObjectCreationExpr)?.let { creation ->
            if (creation.scope.isPresent) return null
            val position = creation.arguments.indexOfFirst { it === value }.takeIf { it >= 0 } ?: return null
            val target = resolveObjectCreationTarget(creation, types, depth) ?: return null
            val decl = target.typeDeclaration.orElse(null)?.takeUnless { it.isInterface } ?: return null
            val constructors = decl.constructors.filter { it.numberOfParams == creation.arguments.size }
            if (constructors.isEmpty() || decl.constructors.any { it.hasVariadicParameter() && creation.arguments.size >= it.numberOfParams - 1 }) return null
            val candidates = constructors.mapNotNull { ctor ->
                val parameter = nonWildcard(target.useThisTypeParametersOnTheGivenType(ctor.getParam(position).type))
                if (!parameter.isReferenceType) return@mapNotNull null
                val functional = FunctionalInterfaceLogic.getFunctionalMethod(parameter).orElse(null) ?: return@mapNotNull null
                if (functional.noParams != lambda.parameters.size) return@mapNotNull null
                parameter.asReferenceType().useThisTypeParametersOnTheGivenType(functional.getParamType(index))
            }
            return candidates.distinctBy { it.describe() }.singleOrNull()?.takeUnless { mentionsTypeVariable(it) }
        }
        (value.parentNode.orElse(null) as? com.github.javaparser.ast.body.EnumConstantDeclaration)?.let { constant ->
            val position = constant.arguments.indexOfFirst { it === value }.takeIf { it >= 0 } ?: return null
            val enumAst = constant.findAncestor(com.github.javaparser.ast.body.EnumDeclaration::class.java).orElse(null)
                ?: return null
            val astCtors = enumAst.constructors.filter { it.parameters.none { p -> p.isVarArgs } && it.parameters.size == constant.arguments.size }
            val paramTypes = if (astCtors.isNotEmpty()) {
                astCtors.map { nonWildcard(JavaParserFacade.get(types).convertToUsage(it.getParameter(position).type)) }
            } else {
                val decl = runCatching { enumAst.resolve() }.getOrNull() ?: return null
                val target = ReferenceTypeImpl(decl)
                val constructors = decl.constructors.filter { it.numberOfParams == constant.arguments.size }
                if (constructors.isEmpty() || decl.constructors.any { it.hasVariadicParameter() && constant.arguments.size >= it.numberOfParams - 1 }) return null
                constructors.map { nonWildcard(target.useThisTypeParametersOnTheGivenType(it.getParam(position).type)) }
            }
            val candidates = paramTypes.mapNotNull { parameter ->
                if (!parameter.isReferenceType) return@mapNotNull null
                val functional = FunctionalInterfaceLogic.getFunctionalMethod(parameter).orElse(null) ?: return@mapNotNull null
                if (functional.noParams != lambda.parameters.size) return@mapNotNull null
                parameter.asReferenceType().useThisTypeParametersOnTheGivenType(functional.getParamType(index))
            }
            return candidates.distinctBy { it.describe() }.singleOrNull()?.takeUnless { mentionsTypeVariable(it) }
        }
        return declaredLambdaParameter(lambda, value, index, types)
    }

    private fun strictLambdaTargets(lambda: LambdaExpr, types: TypeSolver, depth: Int): List<ResolvedType>? {
        if (depth > 8) return null
        val value = enclosingPolyExpression(lambda)
        enclosingReturnLambda(value)?.let { outer ->
            val outerTargets = strictLambdaTargets(outer, types, depth + 1) ?: return null
            return outerTargets.mapNotNull { outerType ->
                if (!outerType.isReferenceType) return@mapNotNull null
                val sam = FunctionalInterfaceLogic.getFunctionalMethod(outerType).orElse(null) ?: return@mapNotNull null
                if (sam.noParams != outer.parameters.size) return@mapNotNull null
                nonWildcard(outerType.asReferenceType().useThisTypeParametersOnTheGivenType(sam.returnType()))
                    .takeIf { it.isReferenceType && !leaksInference(it) }
            }
        }
        val call = value.parentNode.orElse(null) as? MethodCallExpr
            ?: return declaredTargetType(value, types)?.let { listOf(it) }
        val position = call.arguments.indexOfFirst { it === value }.takeIf { it >= 0 } ?: return null
        val receiver = (if (call.scope.isPresent) typeOf(call.scope.get(), types) else null)?.takeIf { it.isReferenceType } ?: return null
        val methods = receiver.asReferenceType().typeDeclaration.orElse(null)?.getAllMethods()
            ?.map { it.declaration }?.filter { it.name == call.nameAsString && it.numberOfParams == call.arguments.size }.orEmpty()
        if (methods.isEmpty() || methods.any { it.hasVariadicParameter() }) return null
        val targets = mutableListOf<ResolvedType>()
        for (method in methods) {
            var raw = nonWildcard(receiver.asReferenceType().useThisTypeParametersOnTheGivenType(method.getParam(position).type))
            if (!raw.isReferenceType) {
                if (raw.isTypeVariable) return null
                continue
            }
            if (mentionsTypeVariable(raw)) {
                val fromLit = classLiteralParameter(raw, method, call, receiver)
                raw = if (mentionsTypeVariable(fromLit)) inferMethodTypeVariables(method, receiver, call, fromLit, types, ignoredArgument = position) ?: fromLit
                else fromLit
            }
            targets += raw
        }
        return targets
    }

    private fun enclosingReturnLambda(value: Expression): LambdaExpr? {
        val parent = value.parentNode.orElse(null) ?: return null
        if (parent is com.github.javaparser.ast.stmt.ExpressionStmt && parent.expression === value) {
            return parent.parentNode.orElse(null) as? LambdaExpr
        }
        if (parent is ReturnStmt && parent.expression.orElse(null) === value) {
            var node = parent.parentNode.orElse(null)
            while (node != null) {
                if (node is CallableDeclaration<*> || node is TypeDeclaration<*>) return null
                if (node is LambdaExpr) return node
                node = node.parentNode.orElse(null)
            }
        }
        return null
    }

    /** Parentheses and reference conditional arms inherit the outer expression's functional target. */
    private fun enclosingPolyExpression(expression: Expression): Expression = generateSequence<Expression>(expression) { current ->
        when (val parent = current.parentNode.orElse(null)) {
            is EnclosedExpr -> parent.takeIf { it.inner === current }
            is ConditionalExpr -> parent.takeIf { it.thenExpr === current || it.elseExpr === current }
            else -> null
        }
    }.last()

    /**
     * Resolves the concrete functional-interface parameter type at [index] for a functional [expression]
     * (lambda or method reference) of [arity] parameters, when uniquely determined by its enclosing call,
     * constructor, cast, or declared variable/return type.
     */
    fun functionalParamType(
        expression: Expression,
        arity: Int,
        index: Int,
        types: TypeSolver,
        allowTypeVarArguments: Boolean = false
    ): String? {
        val value = enclosingPolyExpression(expression)
        fun extractParam(target: ResolvedType): String? {
            val raw = nonWildcard(target)
            if (!raw.isReferenceType) return null
            val sam = FunctionalInterfaceLogic.getFunctionalMethod(raw).orElse(null) ?: return null
            if (sam.noParams != arity || index !in 0 until arity) return null
            val p = nonWildcard(raw.asReferenceType().useThisTypeParametersOnTheGivenType(sam.getParamType(index)))
            val acceptable = p.isReferenceType && !leaksInference(p) && (allowTypeVarArguments || !mentionsTypeVariable(p))
            return if (acceptable) p.asReferenceType().qualifiedName else null
        }
        val candidates = when (val parent = value.parentNode.orElse(null)) {
            is MethodCallExpr -> {
                val position = parent.arguments.indexOfFirst { it === value }.takeIf { it >= 0 } ?: return null
                val receiver = if (parent.scope.isPresent) {
                    typeOf(parent.scope.get(), types)
                } else {
                    parent.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)?.let {
                        runCatching { ReferenceTypeImpl(it.resolve()) }.getOrNull()
                    }
                }
                val receiverRef = receiver?.takeIf { it.isReferenceType }?.asReferenceType()
                val methods = receiverRef?.typeDeclaration?.orElse(null)?.allMethods
                    ?.map { it.declaration }
                    ?.filter { it.name == parent.nameAsString && it.numberOfParams == parent.arguments.size }
                    .orEmpty()
                    .ifEmpty { listOfNotNull(runCatching { method(parent, types) }.getOrNull()) }
                methods.mapNotNull { m ->
                    val pType = receiverRef?.useThisTypeParametersOnTheGivenType(m.getParam(position).type) ?: m.getParam(position).type
                    extractParam(pType)
                }
            }
            is ObjectCreationExpr -> {
                if (parent.scope.isPresent) return null
                val position = parent.arguments.indexOfFirst { it === value }.takeIf { it >= 0 } ?: return null
                val target = runCatching { parent.type.resolve().asReferenceType() }.getOrNull() ?: return null
                val decl = target.typeDeclaration.orElse(null)?.takeUnless { it.isInterface } ?: return null
                decl.constructors.filter { it.numberOfParams == parent.arguments.size }.mapNotNull { ctor ->
                    extractParam(target.useThisTypeParametersOnTheGivenType(ctor.getParam(position).type))
                }
            }
            is CastExpr -> listOfNotNull(runCatching { JavaParserFacade.get(types).convertToUsage(parent.type) }.getOrNull()?.let { extractParam(it) })
            else -> listOfNotNull(declaredTargetType(value, types)?.let { extractParam(it) })
        }
        return candidates.distinct().singleOrNull()
    }

    private fun declaredTargetType(expression: Expression, types: TypeSolver): ResolvedType? {
        val declaredType = when (val parent = expression.parentNode.orElse(null)) {
            is VariableDeclarator -> parent.type.takeIf { parent.initializer.orElse(null) === expression }
            is ReturnStmt -> {
                val owner = generateSequence(parent.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                    .firstOrNull { it is CallableDeclaration<*> || it is LambdaExpr } as? MethodDeclaration
                owner?.type
            }
            else -> null
        } ?: return null
        return nonWildcard(JavaParserFacade.get(types).convertToUsage(declaredType)).takeIf { it.isReferenceType }
    }

    private fun declaredLambdaParameter(lambda: LambdaExpr, expression: Expression, index: Int, types: TypeSolver): ResolvedType? {
        val declared = declaredTargetType(expression, types) ?: return null
        val functional = FunctionalInterfaceLogic.getFunctionalMethod(declared).orElse(null) ?: return null
        if (functional.noParams != lambda.parameters.size) return null
        return declared.asReferenceType().useThisTypeParametersOnTheGivenType(functional.getParamType(index))
    }

    /**
     * JavaParser can leave an unsolved inference variable (`InferenceVariable_1`) in a computed type, for example in
     * a lambda parameter of a generic call it could not infer. Such a type is unknown, not a type to compare against.
     */
    private fun isString(type: ResolvedType) = type.isReferenceType && type.asReferenceType().qualifiedName == "java.lang.String"

    private fun leaksInference(type: ResolvedType): Boolean = when {
        type.javaClass.simpleName == "InferenceVariableType" -> true
        type.isConstraint && mentionsTypeVariable(type.asConstraintType().bound) -> true
        type.isReferenceType -> type.asReferenceType().typeParametersValues().any { leaksInference(it) }
        type.isWildcard -> type.asWildcard().isBounded && leaksInference(type.asWildcard().boundedType)
        type.isArray -> leaksInference(type.asArrayType().componentType)
        else -> false
    }

    private fun mentionsTypeVariable(type: ResolvedType): Boolean = when {
        leaksInference(type) -> true
        type.isTypeVariable -> true
        type.isReferenceType -> type.asReferenceType().typeParametersValues().any { mentionsTypeVariable(it) }
        type.isWildcard -> type.asWildcard().isBounded && mentionsTypeVariable(type.asWildcard().boundedType)
        type.isArray -> mentionsTypeVariable(type.asArrayType().componentType)
        else -> false
    }
}
