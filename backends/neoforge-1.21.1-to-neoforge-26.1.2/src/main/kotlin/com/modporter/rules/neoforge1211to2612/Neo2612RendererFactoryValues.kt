package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.TypeParameter
import com.github.javaparser.ast.type.WildcardType
import com.github.javaparser.resolution.TypeSolver
import com.modporter.core.pipeline.ReportNote
import java.util.IdentityHashMap

/**
 * 1.21.1 `EntityRenderer<A>` as the result of a renderer factory type in a declared value type - a two-argument type from
 * EntityRendererProvider.Context to the renderer (the shape of 1.21.1 EntityRendererProvider), e.g. Registrate's EntityBuilder
 * `NonNullSupplier<NonNullFunction<EntityRendererProvider.Context, EntityRenderer<? super T>>>` - is 26.1.2
 * `EntityRenderer<A, ?>`: a 26.1.2 renderer of A with any render state. Every renderer such a 1.21.1 value held is one in 26.1.2: a
 * migrated project renderer is a LegacyEntityRenderer<A> (an EntityRenderer<A, LegacyEntityRenderer.State<A>>), a vanilla or another
 * mod's renderer is its own 26.1.2 class (a vanilla `PigRenderer::new` factory); the type delta's LegacyEntityRenderer<A> would refuse
 * the latter. 26.1.2 EntityRenderersEvent.RegisterRenderers#registerEntityRenderer takes such a factory as 1.21.1 did. The value
 * keeps its meaning while the unit calls no 1.21.1 EntityRenderer member on a renderer value (proven per unit: such a call, a member
 * reference, a raw type or a factory type outside a field, parameter, local or return declaration fails closed). An EntityRenderer
 * declared directly as a variable type keeps the delta.
 */
internal class Neo2612RendererFactoryValues(units: List<CompilationUnit>, private val types: TypeSolver) {
    companion object {
        const val NOTES = "Renderer factory values"
        private const val RENDERER = "net.minecraft.client.renderer.entity.EntityRenderer"
        private const val TARGET = "net.minecraft.client.renderer.entity.EntityRenderer"
        private const val CONTEXT = "net.minecraft.client.renderer.entity.EntityRendererProvider.Context"
    }

    val failures = IdentityHashMap<CompilationUnit, String>()
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val notes = mutableListOf<Pair<CompilationUnit, String>>()

    init {
        for (unit in units) {
            if (Neo2612EntityRendering.isMixinUnit(unit)) continue
            try {
                bind(unit)
            } catch (failure: IllegalArgumentException) {
                failures[unit] = failure.message ?: failure.toString()
            }
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        failures[unit]?.let { throw IllegalArgumentException(it) }
        return actions[unit].orEmpty()
    }

    fun notes(fileOf: (CompilationUnit) -> String): List<ReportNote> =
        notes.filter { (unit, _) -> unit !in failures }.map { (unit, text) -> ReportNote(NOTES, fileOf(unit) + text) }

    /**
     * Whether [type] is the result of a renderer factory type: the second type argument (or its wildcard bound) of a two-argument
     * type whose first argument is EntityRendererProvider.Context (a function from the provider context to a renderer, the shape
     * of 1.21.1 EntityRendererProvider). [resolved] checks that first argument by resolution, else by its source text (a clone).
     */
    private fun factoryArgument(type: ClassOrInterfaceType, resolved: Boolean = true): Boolean {
        val argument: Node = (type.parentNode.orElse(null) as? WildcardType)?.takeIf { wildcard ->
            wildcard.extendedType.map { it === type }.orElse(false) || wildcard.superType.map { it === type }.orElse(false) } ?: type
        val outer = argument.parentNode.orElse(null) as? ClassOrInterfaceType ?: return false
        val arguments = outer.typeArguments.orElse(null) ?: return false
        if (arguments.size != 2 || arguments[1] !== argument) return false
        val context = arguments[0] as? ClassOrInterfaceType ?: return false
        return if (resolved) runCatching { context.resolve().asReferenceType().qualifiedName }.getOrNull() == CONTEXT
        else context.nameAsString == "Context" && context.scope.map { it.nameAsString == "EntityRendererProvider" }.orElse(false)
    }

    /** The outermost type enclosing [type] (a type parameter's bound stops at the bound). */
    private fun declaredType(type: Type): Type {
        var current = type
        while (true) {
            val parent = current.parentNode.orElse(null)
            if (parent !is Type || parent is TypeParameter) return current
            current = parent
        }
    }

    private fun bind(unit: CompilationUnit) {
        val text = com.modporter.platforms.SourceMask.mask(unit.toString())
        if (!text.contains("EntityRenderer")) return
        val occurrences = unit.findAll(ClassOrInterfaceType::class.java).filter { type ->
            type.nameAsString == "EntityRenderer" && factoryArgument(type) &&
                runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() == RENDERER
        }
        if (occurrences.isEmpty()) return
        val owners = IdentityHashMap<Node, Type>()
        for (type in occurrences) {
            require(type.typeArguments.map { it.size == 1 }.orElse(false)) { "A raw 1.21.1 EntityRenderer factory type has no 26.1.2 render-state argument: $type" }
            val root = declaredType(type)
            val owner = root.parentNode.orElse(null)
            val declared = when (owner) {
                is VariableDeclarator -> owner.type === root && (owner.parentNode.orElse(null) as? com.github.javaparser.ast.nodeTypes.NodeWithVariables<*>)
                    ?.variables?.size == 1
                is Parameter -> owner.type === root
                is MethodDeclaration -> owner.type === root
                else -> false
            }
            if (owner == null || !declared) {
                throw IllegalArgumentException("A 1.21.1 EntityRenderer factory type outside a single field, parameter, local or return " +
                    "declaration has no 26.1.2 transport: ${owner ?: type}")
            }
            owners[owner] = root
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val declaring = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() ?: continue
            if (declaring != RENDERER) continue
            val scope = call.scope.orElse(null)
            require(scope == null || scope is ThisExpr || scope is SuperExpr) {
                "A 1.21.1 EntityRenderer member called on a renderer value of a factory unit has no 26.1.2 counterpart: $call"
            }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            val declaring = runCatching { reference.resolve().declaringType().qualifiedName }.getOrNull() ?: continue
            require(declaring != RENDERER) { "A 1.21.1 EntityRenderer member reference has no 26.1.2 counterpart: $reference" }
        }
        val unitActions = actions.getOrPut(unit) { mutableListOf() }
        for (owner in owners.keys) {
            // After the type delta (LegacyEntityRenderer<A>): the owner's current declared type is edited on a clone and set again whole.
            unitActions += {
                val current = when (owner) {
                    is VariableDeclarator -> owner.type
                    is Parameter -> owner.type
                    is MethodDeclaration -> owner.type
                    else -> throw IllegalStateException("Unexpected renderer factory owner: $owner")
                }
                val clone = current.clone()
                for (candidate in clone.findAll(ClassOrInterfaceType::class.java)) {
                    if (candidate.nameAsString !in setOf("LegacyEntityRenderer", "EntityRenderer") || !factoryArgument(candidate, resolved = false)) continue
                    val argument = candidate.typeArguments.orElse(null)?.singleOrNull() ?: continue
                    check(candidate.replace(StaticJavaParser.parseClassOrInterfaceType("$TARGET<$argument, ?>"))) { "Cannot replace $candidate" }
                }
                val fresh = StaticJavaParser.parseType(clone.toString())
                when (owner) {
                    is VariableDeclarator -> when (val declaration = owner.parentNode.orElse(null)) {
                        is VariableDeclarationExpr -> Neo2612EntityRendering.retypeLocal(owner, fresh as ClassOrInterfaceType)
                        is FieldDeclaration -> retypeField(declaration, owner, fresh)
                        else -> owner.setType(fresh)
                    }
                    is Parameter -> owner.setType(fresh)
                    is MethodDeclaration -> owner.setType(fresh)
                }
            }
        }
        val line = owners.keys.first().begin.map { it.line }.orElse(0)
        notes += unit to ":$line: 1.21.1 EntityRenderer factory value types (${owners.size} declarations) are 26.1.2 EntityRenderer<A, ?>: any 26.1.2 " +
            "renderer of the entity (migrated project renderers and vanilla or other mods' renderers alike), as 1.21.1 held any renderer"
    }

    /**
     * Gives the single variable of a field declaration [type]: the type delta already set the declarator's type once, and the
     * lexical printer drops a second set of a field's (phantom) variable type, so the declaration is replaced whole.
     */
    private fun retypeField(old: FieldDeclaration, declarator: VariableDeclarator, type: Type) {
        val initializer = declarator.initializer.orElse(null)
        val fresh = FieldDeclaration(old.modifiers, old.annotations, com.github.javaparser.ast.NodeList(VariableDeclarator(type, declarator.nameAsString)))
        old.comment.ifPresent { fresh.setComment(it) }
        check(old.replace(fresh)) { "The field declaration of $declarator cannot be replaced" }
        if (initializer != null) fresh.getVariable(0).setInitializer(initializer)
    }
}
