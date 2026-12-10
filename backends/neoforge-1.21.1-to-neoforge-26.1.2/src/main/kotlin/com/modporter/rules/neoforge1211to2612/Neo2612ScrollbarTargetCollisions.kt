package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.resolution.logic.FunctionalInterfaceLogic
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserAnonymousClassDeclaration

/** In the source SDK the eventual scrollBarX() slot is unoccupied by the vanilla list hierarchy. */
internal object Neo2612ScrollbarTargetCollisions {
    const val LEGACY = "getScrollbarPosition"
    const val TARGET = "scrollBarX"
    private const val OWNER = "net.minecraft.client.gui.components.AbstractSelectionList"

    /**
     * Refuse a rename that would merge two project slots, even through a call or reference typed to a
     * superclass. Run once over the bound project, before any edits. A foreign or target-only method is
     * not a collision, and neither an unresolved spelling nor an overload is evidence of a collision.
     */
    fun verify(units: Collection<CompilationUnit>, types: TypeSolver) {
        // Avoid asking the source solver for the complete unrelated type graph on every project.
        if (units.none { unit -> unit.findAll(MethodDeclaration::class.java).any { it.nameAsString == LEGACY } ||
                unit.findAll(MethodCallExpr::class.java).any { it.nameAsString == LEGACY && it.arguments.isEmpty() } ||
                unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == LEGACY } }) return
        val declarations = units.flatMap { it.findAll(MethodDeclaration::class.java) }
        // JavaParser gives each newly resolved anonymous owner a random qualified name. Keep an
        // invocation-local canonical declaration for each exact source object expression.
        val anonymous = java.util.IdentityHashMap<ObjectCreationExpr, ResolvedReferenceTypeDeclaration>()
        fun declarationFor(node: Node): ResolvedReferenceTypeDeclaration? =
            if (node is ObjectCreationExpr && node.anonymousClassBody.isPresent) {
                anonymous[node] ?: declaration(node, types)?.also { anonymous[node] = it }
            } else declaration(node, types)
        fun canonical(type: ResolvedReferenceTypeDeclaration): ResolvedReferenceTypeDeclaration =
            (runCatching { type.toAst().orElse(null) }.getOrNull() as? ObjectCreationExpr)?.let(::declarationFor) ?: type
        fun declaredBy(method: MethodDeclaration) = method.parentNode.orElse(null)?.let(::declarationFor)
        fun enclosing(node: Node) = generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }
            .mapNotNull(::declarationFor).firstOrNull(::inList)
        val candidates = declarations.asSequence().filter { it.nameAsString == TARGET && it.parameters.isEmpty() }
            .mapNotNull { declaredBy(it) }
            .filter { inList(it) || it.isInterface }
            .distinctBy { it.qualifiedName }.toList()
        val occupiedVarargs = mutableListOf<ResolvedReferenceTypeDeclaration>()
        fun callReceiver(call: MethodCallExpr): ResolvedReferenceTypeDeclaration? {
            val scope = call.scope.orElse(null)
            return if (scope == null || scope is SuperExpr) enclosing(call) else runCatching {
                Neo2612Resolution.receiverType(call, types).asReferenceType().typeDeclaration.orElse(null)
            }.getOrNull()
        }
        fun refReceiver(ref: MethodReferenceExpr): ResolvedReferenceTypeDeclaration? =
            if (ref.scope is SuperExpr) enclosing(ref)
            else runCatching { Neo2612Resolution.referenceScopeWithErasure(ref.scope, types)
                ?.asReferenceType()?.typeDeclaration?.orElse(null) }.getOrNull()
        fun variableArity(method: ResolvedMethodDeclaration) =
            method.numberOfParams == 1 && method.getParam(0).isVariadic
        fun adaptsToZeroArguments(ref: MethodReferenceExpr): Boolean {
            val declared = ref.parentNode.orElse(null) as? VariableDeclarator
            val type = runCatching { ref.calculateResolvedType() }.getOrNull()
                ?: declared?.let { runCatching { it.type.resolve() }.getOrNull() }
            val arity = type?.let {
                runCatching { FunctionalInterfaceLogic.getFunctionalMethod(it).map { sam -> sam.paramTypes.size }.orElse(null) }.getOrNull()
            }
            // Unknown is not silently lowered to fixed-arity dispatch. Type-expression qualifiers can
            // denote a value; only arity 2+ guarantees that the zero-argument method is not applicable.
            return arity == null || arity == 0 || (arity == 1 && ref.scope is TypeExpr)
        }

        // Once the fixed slot is present, Java overload selection changes previously bound zero-argument
        // varargs calls. For references prove nonzero receiver-adjusted arity or fail closed on a
        // potentially ambiguous binding.
        for (unit in units) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != TARGET || call.arguments.isNotEmpty()) continue
                val bound = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                if (variableArity(bound)) callReceiver(call)?.takeIf(::inList)?.let(occupiedVarargs::add)
            }
            for (ref in unit.findAll(MethodReferenceExpr::class.java)) {
                if (ref.identifier != TARGET) continue
                val bound = runCatching { ref.resolve() }.getOrNull() ?: continue
                if (variableArity(bound) && adaptsToZeroArguments(ref)) refReceiver(ref)?.takeIf(::inList)?.let(occupiedVarargs::add)
            }
        }
        // A source parent/interface can come from a compiled library. Classify its declarations only
        // through an already established list ancestry, not through an unresolved or bare method name.
        val inheritedSlots = mutableListOf<ResolvedReferenceTypeDeclaration>()
        fun considerInheritedSlot(receiver: ResolvedReferenceTypeDeclaration) {
            val declaration = runCatching {
                (sequenceOf(receiver) + receiver.allAncestors.asSequence().mapNotNull { it.typeDeclaration.orElse(null) })
                    .firstOrNull { parent -> parent.declaredMethods.any { m -> m.name == TARGET && m.numberOfParams == 0 } }
            }.getOrNull()
            if (declaration != null) inheritedSlots += receiver
        }
        val localListTypes by lazy {
            units.asSequence().flatMap { unit ->
                unit.findAll(TypeDeclaration::class.java).asSequence() + unit.findAll(ObjectCreationExpr::class.java).asSequence()
            }.mapNotNull(::declarationFor).filter(::inList).toList()
        }
        for (owner in localListTypes) considerInheritedSlot(owner)
        val targetOwners = (candidates + occupiedVarargs + inheritedSlots).distinctBy { it.qualifiedName }
        if (targetOwners.isEmpty()) return

        // Interface defaults can occupy a slot on a list even though the interface itself is not a list.
        // Retain only a receiver that inherits both the bound list family and that interface; unrelated interface
        // members and siblings do not make this project fail. Descending scope is used only for virtual dispatch.
        fun check(boundReceiver: ResolvedReferenceTypeDeclaration, descends: Boolean) {
            val receiver = canonical(boundReceiver)
            val collision = targetOwners.firstOrNull { decl ->
                isA(receiver, decl.qualifiedName) || (descends &&
                    (isA(decl, receiver.qualifiedName) ||
                        (decl.isInterface && localListTypes.any { isA(it, receiver.qualifiedName) && isA(it, decl.qualifiedName) })))
            } ?: return
            throw IllegalArgumentException(
                "Selection-list scrollbar migration collides with existing ${collision.qualifiedName}.$TARGET(): " +
                    "the bound $LEGACY() receiver ${receiver.qualifiedName} may dispatch to it"
            )
        }

        for (method in declarations) {
            if (method.nameAsString != LEGACY || method.parameters.isNotEmpty() || method.isStatic || method.isPrivate) continue
            if (!method.type.isPrimitiveType || method.typeAsString != "int") continue
            declaredBy(method)?.takeIf(::inList)?.let { check(it, true) }
        }
        for (unit in units) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != LEGACY || call.arguments.isNotEmpty()) continue
                val source = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                if (!legacy(source)) continue
                check(callReceiver(call) ?: source.declaringType(), call.scope.orElse(null) !is SuperExpr)
            }
            for (ref in unit.findAll(MethodReferenceExpr::class.java)) {
                if (ref.identifier != LEGACY) continue
                val source = runCatching { ref.resolve() }.getOrNull() ?: continue
                if (!legacy(source)) continue
                check(refReceiver(ref) ?: source.declaringType(), ref.scope !is SuperExpr)
            }
        }
    }

    private fun legacy(method: ResolvedMethodDeclaration): Boolean =
        !method.isStatic && method.numberOfParams == 0 && method.name == LEGACY &&
            method.returnType.describe() == "int" && inList(method.declaringType())

    private fun declaration(node: Node, types: TypeSolver): ResolvedReferenceTypeDeclaration? = runCatching {
        when (node) {
            is TypeDeclaration<*> -> node.resolve()
            is ObjectCreationExpr -> if (node.anonymousClassBody.isPresent) JavaParserAnonymousClassDeclaration(node, types) else null
            else -> null
        }
    }.getOrNull()

    private fun inList(type: ResolvedReferenceTypeDeclaration) = isA(type, OWNER)
    private fun isA(type: ResolvedReferenceTypeDeclaration, owner: String): Boolean =
        type.qualifiedName == owner || runCatching { type.allAncestors.any { it.qualifiedName == owner } }.getOrDefault(false)
}
