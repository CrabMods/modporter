package com.modporter.rules.fabric1211toneoforge1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.BodyDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.type.ClassOrInterfaceType

/** A mod's own single-phase event. Keep its invoker lambda, including any early return. */
internal object Fabric1211ArrayEvent {
    const val RULE = "f2n.1211.api.array-backed-event"
    private const val EVENT = "net.fabricmc.fabric.api.event.Event"
    private const val FACTORY = "net.fabricmc.fabric.api.event.EventFactory"
    private const val HOLDER = "ModPorterArrayEvent"

    class Plan(
        private val cu: CompilationUnit,
        private val owner: ClassOrInterfaceDeclaration,
        private val field: VariableDeclarator,
        private val factory: LambdaExpr,
    ) {
        val line = field.begin.map { it.line }.orElse(1)
        val key = (cu.packageDeclaration.get().nameAsString + "." + owner.nameAsString) to field.nameAsString

        // Capture in the declaration's source namespace, before the mapping pass edits imports.
        fun parameterOwners(): List<String?> = owner.methods.single().parameters.map { param ->
            val type = param.type as? ClassOrInterfaceType ?: return@map null
            if (param.isVarArgs || type.typeArguments.isPresent) return@map null
            if (type.scope.isPresent) return@map type.nameWithScope
            cu.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.name.identifier == type.nameAsString }
                ?.nameAsString
        }

        fun apply(parser: JavaParser) {
            val type = owner.nameAsString
            // Publish a new invoker for each registration. An invocation in progress keeps
            // the previous array even if a listener registers another listener recursively.
            val helper = parser.parseBodyDeclaration<BodyDeclaration<*>>(
                """
                public static final class $HOLDER {
                    private final java.util.function.Function<$type[], $type> factory;
                    private final java.lang.Object lock = new java.lang.Object();
                    private $type[] listeners = new $type[0];
                    private volatile $type current;

                    private $HOLDER(java.util.function.Function<$type[], $type> factory) {
                        this.factory = factory;
                        current = factory.apply(listeners);
                    }

                    public void register($type listener) {
                        java.util.Objects.requireNonNull(listener);
                        synchronized (lock) {
                            $type[] next = java.util.Arrays.copyOf(listeners, listeners.length + 1);
                            next[listeners.length] = listener;
                            listeners = next;
                            current = factory.apply(next);
                        }
                    }

                    public $type invoker() { return current; }
                }
                """.trimIndent()
            ).result.orElseThrow()
            owner.addMember(helper)
            field.setType(HOLDER)
            field.setInitializer(ObjectCreationExpr().setType(HOLDER).addArgument(factory.clone()))
            cu.imports.removeIf { it.nameAsString == EVENT || it.nameAsString == FACTORY }
        }
    }

    // Unproved shapes keep both imports and go through the existing residual API refusal.
    fun plan(cu: CompilationUnit, project: Collection<CompilationUnit>): Plan? {
        if (cu.imports.none { it.nameAsString == FACTORY }) return null
        val owner = cu.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (!owner.isInterface || owner.extendedTypes.isNotEmpty() || owner.typeParameters.isNotEmpty() ||
            owner.members.size != 2 || owner.methods.singleOrNull()?.body?.isEmpty != true) return null
        val type = owner.nameAsString
        val pkg = cu.packageDeclaration.orElse(null)?.nameAsString ?: return null
        for (fqn in listOf(EVENT, FACTORY)) {
            val imp = cu.imports.singleOrNull { it.name.identifier == fqn.substringAfterLast('.') } ?: return null
            if (imp.isAsterisk || imp.isStatic || imp.nameAsString != fqn) return null
            if (owner.findAll(SimpleName::class.java).count { it.identifier == imp.name.identifier } != 1) return null
        }
        if (owner.findAll(SimpleName::class.java).any { it.identifier == HOLDER } ||
            type in setOf("Event", "EventFactory", "java") || cu.imports.any { it.isStatic && it.isAsterisk }) return null
        val field = owner.fields.singleOrNull()?.variables?.singleOrNull() ?: return null
        val event = field.type as? ClassOrInterfaceType ?: return null
        if (event.nameWithScope != "Event" || event.typeArguments.orElse(null)?.singleOrNull()?.asString() != type ||
            event.annotations.isNotEmpty()) return null
        val call = field.initializer.orElse(null) as? MethodCallExpr ?: return null
        if ((call.scope.orElse(null) as? NameExpr)?.nameAsString != "EventFactory" ||
            call.nameAsString != "createArrayBacked" || call.typeArguments.isPresent || call.arguments.size != 2 ||
            (call.getArgument(0) as? ClassExpr)?.type?.asString() != type) return null
        val factory = call.getArgument(1) as? LambdaExpr ?: return null
        val invoker = factory.expressionBody.orElse(null) as? LambdaExpr ?: return null
        val arity = owner.methods.single().parameters.size
        if (factory.parameters.size != 1 || invoker.parameters.size != arity) return null
        if (!supportedConsumers(project, pkg, type, field.nameAsString, arity)) return null
        return Plan(cu, owner, field, factory)
    }

    private fun supportedConsumers(
        project: Collection<CompilationUnit>, pkg: String, type: String, field: String, arity: Int,
    ): Boolean {
        val fqn = "$pkg.$type"
        val owners = project.flatMap { unit ->
            val packageName = unit.packageDeclaration.orElse(null)?.nameAsString ?: return@flatMap emptyList()
            unit.types.filterIsInstance<ClassOrInterfaceDeclaration>()
                .filter { it.isInterface && it.fields.any { f -> f.variables.any { v -> v.nameAsString == field } } }
                .map { "$packageName.${it.nameAsString}" }
        }
        if (owners.count { it == fqn } != 1) return false
        for (unit in project) {
            // An implementing class can access the field through its own name or an instance.
            if (unit.findAll(ClassOrInterfaceDeclaration::class.java).any { cls ->
                    (cls.extendedTypes + cls.implementedTypes).any { it.nameAsString == type }
                }) return false
            if (unit.imports.any { it.isStatic && (it.nameAsString == "$fqn.$field" ||
                    (it.isAsterisk && it.nameAsString == fqn)) }) return false
            if (unit.findAll(NameExpr::class.java).any { it.nameAsString == field }) return false
            // JavaParser may parse Owner.FIELD in Owner.FIELD::register as a TypeExpr.
            if (unit.findAll(MethodReferenceExpr::class.java).any { ref ->
                    ref.scope.findAll(SimpleName::class.java).any { it.identifier == field }
                }) return false
            for (access in unit.findAll(FieldAccessExpr::class.java)) {
                if (access.nameAsString != field) continue
                val scope = access.scope.toString()
                // Static fields are also legal via an instance. Never assume an unknown
                // receiver is unrelated just because its spelling differs from the interface.
                val first = scope.substringBefore('.')
                if (unit.findAll(VariableDeclarator::class.java).any { it.nameAsString == first } ||
                    unit.findAll(Parameter::class.java).any { it.nameAsString == first }) return false
                val resolved = owners.singleOrNull { candidate ->
                    scope == candidate || (scope == candidate.substringAfterLast('.') &&
                        (unit.packageDeclaration.orElse(null)?.nameAsString == candidate.substringBeforeLast('.') ||
                            unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == candidate }))
                } ?: return false
                if (resolved != fqn) continue
                val use = access.parentNode.orElse(null) as? MethodCallExpr ?: return false
                if (use.scope.orElse(null) !== access || use.typeArguments.isPresent) return false
                when (use.nameAsString) {
                    "register" -> {
                        val listener = use.arguments.singleOrNull() ?: return false
                        if (listener is LambdaExpr && listener.parameters.size != arity) return false
                    }
                    "invoker" -> if (use.arguments.isNotEmpty()) return false
                    else -> return false
                }
            }
        }
        return true
    }
}
