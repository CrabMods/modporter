package com.modporter.rules.forge1165to1182

import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.Trees
import java.nio.file.Path
import javax.lang.model.element.*
import javax.lang.model.type.TypeKind

/**
 * Bound sound registrars only. Preserve the declared order, fresh lazy
 * supplier, registry and location IDs and exact mod-bus attachment. This
 * does not claim that a caller exists or that the audio catalogue is complete.
 */
internal class Forge1165DeferredSound(
    private val task: JavacTask, private val trees: Trees, private val old: Boolean,
    private val unit: CompilationUnitTree, private val owner: TypeElement,
    private val producer: Forge1165AnnotationOwner, private val id: String,
    private val paths: MutableSet<String>,
) {
    companion object {
        const val profile = "forge-native-java-deferred-sound-events-v1"
        const val sound = "net.minecraft.sounds.SoundEvent"
        const val location = "net.minecraft.resources.ResourceLocation"
        const val handle = "net.minecraftforge.registries.RegistryObject"
        private const val context = "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext"
        private const val bus = "net.minecraftforge.eventbus.api.IEventBus"
        private const val deferred = "net.minecraftforge.registries.DeferredRegister"
        private const val registries = "net.minecraftforge.registries.ForgeRegistries"
        private const val registry = "net.minecraftforge.registries.IForgeRegistry"
        private const val supplier = "java.util.function.Supplier"
        private val moves = linkedMapOf(
            "net.minecraft.util.SoundEvent" to sound,
            "net.minecraft.util.ResourceLocation" to location,
            "net.minecraftforge.fml.RegistryObject" to handle,
        )
    }

    private val public = setOf(Modifier.PUBLIC)
    private val fixed = public + Modifier.STATIC + Modifier.FINAL
    private val trace = mutableListOf("deferred-sounds:" + owner.qualifiedName + ":" + id)
    private val replacements = mutableMapOf<Int, Pair<Int, String>>()
    private lateinit var code: String
    private lateinit var holder: VariableElement
    private lateinit var field: VariableElement

    private fun type(name: String): TypeElement {
        val resolved = if (old) moves.entries.singleOrNull { it.value == name }?.key ?: name else name
        return requireNotNull(task.elements.getTypeElement(resolved)).also {
            require(trees.getPath(it) == null && Modifier.PUBLIC in it.modifiers)
        }
    }
    private fun path(n: Tree) = requireNotNull(TreePath.getPath(unit, n))
    private fun sym(n: Tree) = requireNotNull(trees.getElement(path(n)))
    private fun exact(n: Tree, expected: Element) =
        require(n is IdentifierTree && sym(n) == expected) { "Expected a direct sound registration receiver" }

    private fun replace(n: Tree, from: String, to: String) {
        val lo = trees.sourcePositions.getStartPosition(unit, n).toInt()
        val hi = trees.sourcePositions.getEndPosition(unit, n).toInt()
        require(lo >= 0 && hi > lo && code.substring(lo, hi) == from)
        require(replacements.put(lo, hi to to) == null)
    }
    private fun declaration(n: VariableTree, name: String, flags: Set<Modifier>): VariableElement {
        val v = sym(n) as VariableElement
        require(v.kind == ElementKind.FIELD && v.enclosingElement == owner && v.modifiers == flags &&
            n.modifiers.annotations.isEmpty() && n.initializer != null)
        val generic = n.type as ParameterizedTypeTree
        exact(generic.type, type(name))
        exact(generic.typeArguments.single(), type(sound))
        require(task.types.isSameType(v.asType(), task.types.getDeclaredType(type(name), type(sound).asType())))
        return v
    }

    private fun invocation(n: Tree, parent: String, name: String, static: Boolean,
                           vararg params: String): MethodInvocationTree {
        require(n is MethodInvocationTree && n.typeArguments.isEmpty() && n.arguments.size == params.size)
        val m = sym(n) as ExecutableElement
        require(m.enclosingElement == type(parent) && m.simpleName.contentEquals(name) &&
            m.kind == ElementKind.METHOD && (Modifier.STATIC in m.modifiers) == static &&
            Modifier.PUBLIC in m.modifiers && !m.isVarArgs && trees.getPath(m) == null &&
            m.parameters.map { task.types.erasure(it.asType()).toString() } ==
                params.map { type(it).qualifiedName.toString() }) { "Expected the stock registration overload " + parent + "." + name }
        return n
    }

    private fun receiver(n: MethodInvocationTree) = (n.methodSelect as MemberSelectTree).expression
    private fun fresh(n: Tree, parent: String, vararg params: String): NewClassTree {
        require(n is NewClassTree && n.classBody == null && n.enclosingExpression == null &&
            n.typeArguments.isEmpty() && n.arguments.size == params.size)
        exact(n.identifier, type(parent))
        val m = sym(n) as ExecutableElement
        require(m.kind == ElementKind.CONSTRUCTOR && m.enclosingElement == type(parent) &&
            Modifier.PUBLIC in m.modifiers && !m.isVarArgs && trees.getPath(m) == null &&
            m.parameters.size == params.size && m.parameters.indices.all {
                task.types.isSameType(m.parameters[it].asType(), type(params[it]).asType())
            })
        return n
    }

    private fun namespace(n: Tree, first: Boolean) {
        if (!old) {
            require(n is LiteralTree && n.value == id) { "A rechecked registration uses a different namespace" }
            return
        }
        val cls = type(producer.name)
        require(n is MemberSelectTree)
        exact(n.expression, cls)
        val value = sym(n) as VariableElement
        if (first) {
            require(cls.kind == ElementKind.CLASS && cls.enclosingElement.kind == ElementKind.PACKAGE &&
                cls.superclass.toString() == "java.lang.Object" && cls.interfaces.isEmpty())
            val annotation = type("net.minecraftforge.fml.common.Mod")
            val marker = cls.annotationMirrors.single { it.annotationType.asElement() == annotation }
            val key = marker.elementValues.entries.single()
            require(key.key.simpleName.contentEquals("value") && key.value.value == id &&
                value.enclosingElement == cls && value.modifiers == fixed && value.kind == ElementKind.FIELD &&
                task.types.isSameType(value.asType(), type("java.lang.String").asType()) &&
                value.constantValue == id) { "Expected the constant field of the declared legacy mod" }
            field = value
        }
        require(value == field) { "A sound registration uses a different constant producer" }
        replace(n, cls.simpleName.toString() + "." + field.simpleName, "\"" + id + "\"")
    }

    private fun selectRegistry(n: VariableTree) {
        holder = declaration(n, deferred, setOf(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL))
        val create = invocation(n.initializer, deferred, "create", true, registry, "java.lang.String")
        exact(receiver(create), type(deferred))
        val selected = create.arguments.first() as MemberSelectTree
        exact(selected.expression, type(registries))
        val key = sym(selected)
        require(key.kind == ElementKind.FIELD && key.modifiers == fixed && key.enclosingElement == type(registries) &&
            key.simpleName.contentEquals("SOUND_EVENTS") && task.types.isSameType(key.asType(),
                task.types.getDeclaredType(type(registry), type(sound).asType()))) {
            "The deferred receiver must be the stock sound-event registry"
        }
        namespace(create.arguments.last(), true)
        trace.add("registry:" + holder.simpleName)
    }

    private fun register(n: VariableTree) {
        val variable = declaration(n, handle, fixed)
        val call = invocation(n.initializer, deferred, "register", false, "java.lang.String", supplier)
        exact(receiver(call), holder)
        val key = (call.arguments[0] as LiteralTree).value as String
        require(Regex("[a-z0-9_.-]+(/[a-z0-9_.-]+)*").matches(key) &&
            key.split('/').none { it == "." || it == ".." } && paths.add(key)) {
            "Expected a unique sound-event path in the selected namespace"
        }
        val lambda = call.arguments[1] as LambdaExpressionTree
        require(lambda.parameters.isEmpty() && lambda.bodyKind == LambdaExpressionTree.BodyKind.EXPRESSION)
        val event = fresh(lambda.body, sound, location)
        val id = fresh(event.arguments.single(), location, "java.lang.String", "java.lang.String")
        namespace(id.arguments.first(), false)
        require((id.arguments.last() as? LiteralTree)?.value == key) {
            "The deferred key and sound location must agree"
        }
        trace.add("entry:" + variable.simpleName + ":" + key)
    }

    private fun attach(n: MethodTree) {
        val m = sym(n) as ExecutableElement
        require(m.modifiers == public + Modifier.STATIC && m.returnType.kind == TypeKind.VOID &&
            n.parameters.isEmpty() && n.throws.isEmpty() && n.typeParameters.isEmpty() &&
            n.modifiers.annotations.isEmpty() && n.receiverParameter == null)
        val row = n.body.statements.single() as ExpressionStatementTree
        val call = invocation(row.expression, deferred, "register", false, bus)
        exact(receiver(call), holder)
        val events = invocation(call.arguments.single(), context, "getModEventBus", false)
        val root = invocation(receiver(events), context, "get", true)
        exact(receiver(root), type(context))
        trace.add("attach:" + m.simpleName)
    }

    private fun imports() {
        val moved = if (old) moves.keys + producer.name else moves.values.toSet()
        val expected = moved + setOf(context, deferred, registries)
        require(unit.imports.size == expected.size && unit.imports.all {
            !it.isStatic && it.qualifiedIdentifier.toString() in expected
        })
        if (!old) return
        for (imp in unit.imports) {
            val key = imp.qualifiedIdentifier.toString()
            if (key == producer.name) {
                val start = trees.sourcePositions.getStartPosition(unit, imp).toInt()
                val end = trees.sourcePositions.getEndPosition(unit, imp).toInt()
                require(code.substring(start, end) == "import " + key + ";")
                val width = when {
                    code.startsWith("\r\n", end) -> 2
                    code.startsWith("\n", end) -> 1
                    else -> 0
                }
                require(replacements.put(start, (end + width) to "") == null)
            } else moves[key]?.let { replace(imp.qualifiedIdentifier, key, it) }
        }
    }

    fun bind(source: String): Pair<String, List<String>> {
        code = source
        val c = unit.typeDecls.single() as ClassTree
        require(c.kind == Tree.Kind.CLASS && c.extendsClause == null && c.implementsClause.isEmpty() &&
            c.typeParameters.isEmpty() && c.modifiers.annotations.isEmpty() &&
            owner.modifiers in setOf(public, public + Modifier.FINAL) && owner.nestingKind == NestingKind.TOP_LEVEL)
        imports()
        val methods = c.members.filterIsInstance<MethodTree>()
        val fields = c.members.filterIsInstance<VariableTree>()
        require(fields.size in 2..129 && methods.size == 2 && methods.size + fields.size == c.members.size) {
            "Expected one deferred sound registry, its handles and its attachment method"
        }
        val ctor = methods.single { it.returnType == null }
        require(trees.sourcePositions.getEndPosition(unit, ctor) == -1L)
        selectRegistry(fields.first())
        for (variable in fields.drop(1)) register(variable)
        attach(methods.single { it !== ctor })
        var limit = source.length
        var output = source
        for ((from, change) in replacements.toSortedMap(compareByDescending { it })) {
            require(change.first <= limit)
            output = output.replaceRange(from, change.first, change.second)
            limit = from
        }
        require(old == replacements.isNotEmpty())
        return output to trace
    }
}
