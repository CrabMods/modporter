package com.modporter.rules.forge1165to1182

import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.Trees
import javax.lang.model.element.*
import javax.lang.model.type.TypeKind

internal object Forge1165DeferredSound {
    const val profile = "forge-native-java-deferred-sound-events-v1"
    const val sound = "net.minecraft.sounds.SoundEvent"
}

/**
 * A shared, symbol-bound registrar grammar. Sound, block and feature
 * registrars have disjoint profiles; all must preserve lazy suppliers,
 * registration order, IDs and the exact attachment call. The caller and
 * runtime resources outside each profile remain separate obligations.
 */
internal class Forge1165DeferredRegistrar(
    private val task: JavacTask, private val trees: Trees, private val old: Boolean,
    private val unit: CompilationUnitTree, private val owner: TypeElement,
    private val producer: Forge1165AnnotationOwner, private val id: String,
    private val paths: MutableSet<String>,
    private val attachment: TypeElement? = null,
    private val configured: FeatureBindings? = null,
) {
    data class FeatureBindings(
        val codec: VariableElement,
        val constructors: Map<TypeElement, ExecutableElement>,
    )

    companion object {
        private const val feature = "net.minecraft.world.level.levelgen.feature.Feature"
        private val featureMoves = linkedMapOf(
            "net.minecraft.world.gen.feature.Feature" to feature,
            "net.minecraftforge.fml.RegistryObject" to "net.minecraftforge.registries.RegistryObject",
        )
        private const val sound = Forge1165DeferredSound.sound
        private const val location = "net.minecraft.resources.ResourceLocation"
        private const val handle = "net.minecraftforge.registries.RegistryObject"
        private const val context = "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext"
        private const val bus = "net.minecraftforge.eventbus.api.IEventBus"
        private const val deferred = "net.minecraftforge.registries.DeferredRegister"
        private const val registries = "net.minecraftforge.registries.ForgeRegistries"
        private const val registry = "net.minecraftforge.registries.IForgeRegistry"
        private const val supplier = "java.util.function.Supplier"
        private const val block = "net.minecraft.world.level.block.Block"
        private const val blocks = "net.minecraft.world.level.block.Blocks"
        private const val behaviour = "net.minecraft.world.level.block.state.BlockBehaviour"
        private const val properties = "$behaviour.Properties"
        private val blockMoves = linkedMapOf(
            "net.minecraft.block.AbstractBlock.Properties" to properties,
            "net.minecraft.block.Block" to block,
            "net.minecraft.block.Blocks" to blocks,
            "net.minecraftforge.fml.RegistryObject" to handle,
        )
        private val soundMoves = linkedMapOf(
            "net.minecraft.util.SoundEvent" to sound,
            "net.minecraft.util.ResourceLocation" to location,
            "net.minecraftforge.fml.RegistryObject" to handle,
        )
    }

    private val public = setOf(Modifier.PUBLIC)
    private val fixed = public + Modifier.STATIC + Modifier.FINAL
    private val moves = when {
        configured != null -> featureMoves
        attachment != null -> blockMoves
        else -> soundMoves
    }
    private val asset = if (configured != null) feature else if (attachment == null) sound else block
    private val registryKey = if (configured != null) "FEATURES" else if (attachment == null) "SOUND_EVENTS" else "BLOCKS"
    private val registered = mutableSetOf<TypeElement>()
    private val trace = mutableListOf(registryKey + ":" + owner.qualifiedName + ":" + id)
    private val tools = sortedSetOf<String>()
    val pickaxes: Set<String> get() = tools.toSet()
    private var constructorReferences = 0
    private val replacements = mutableMapOf<Int, Pair<Int, String>>()
    private lateinit var code: String
    private lateinit var holder: VariableElement
    private lateinit var field: VariableElement

    private fun type(name: String): TypeElement {
        val resolved = when {
            !old -> name
            name == behaviour -> "net.minecraft.block.AbstractBlock"
            else -> moves.entries.singleOrNull { it.value == name }?.key ?: name
        }
        return requireNotNull(task.elements.getTypeElement(resolved)).also {
            require(trees.getPath(it) == null && Modifier.PUBLIC in it.modifiers)
        }
    }
    private fun path(n: Tree) = requireNotNull(TreePath.getPath(unit, n))
    private fun sym(n: Tree) = requireNotNull(trees.getElement(path(n)))
    private fun exact(n: Tree, expected: Element) =
        require(n is IdentifierTree && sym(n) == expected) { "Expected a direct stock registration receiver" }

    private fun replace(n: Tree, from: String, to: String) {
        val lo = trees.sourcePositions.getStartPosition(unit, n).toInt()
        val hi = trees.sourcePositions.getEndPosition(unit, n).toInt()
        require(lo >= 0 && hi > lo && code.substring(lo, hi) == from)
        require(replacements.put(lo, hi to to) == null)
    }
    private fun declaration(n: VariableTree, name: String, flags: Set<Modifier>,
                            argument: TypeElement = type(asset)): VariableElement {
        val v = sym(n) as VariableElement
        require(v.kind == ElementKind.FIELD && v.enclosingElement == owner && v.modifiers == flags &&
            n.modifiers.annotations.isEmpty() && n.initializer != null)
        val generic = n.type as ParameterizedTypeTree
        exact(generic.type, type(name))
        val binding = if (configured != null && name == deferred) {
            val shape = generic.typeArguments.single() as ParameterizedTypeTree
            exact(shape.type, type(feature))
            require(shape.typeArguments.single().kind == Tree.Kind.UNBOUNDED_WILDCARD)
            featureType()
        } else {
            exact(generic.typeArguments.single(), argument)
            argument.asType()
        }
        require(task.types.isSameType(v.asType(), task.types.getDeclaredType(type(name), binding)))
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
        require(value == field) { "A registration uses a different constant producer" }
        replace(n, cls.simpleName.toString() + "." + field.simpleName, "\"" + id + "\"")
    }

    private fun featureType() = task.types.getDeclaredType(type(feature), task.types.getWildcardType(null, null))

    private fun selectRegistry(n: VariableTree) {
        val flags = if (attachment != null) fixed else setOf(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)
        holder = declaration(n, deferred, flags)
        val create = invocation(n.initializer, deferred, "create", true, registry, "java.lang.String")
        exact(receiver(create), type(deferred))
        val selected = create.arguments.first() as MemberSelectTree
        exact(selected.expression, type(registries))
        val key = sym(selected)
        require(key.kind == ElementKind.FIELD && key.modifiers == fixed && key.enclosingElement == type(registries) &&
            key.simpleName.contentEquals(registryKey) && task.types.isSameType(key.asType(),
                task.types.getDeclaredType(type(registry), if (configured == null) type(asset).asType() else featureType()))) {
            "The deferred receiver must be the selected stock registry"
        }
        namespace(create.arguments.last(), true)
        trace.add("registry:" + holder.simpleName)
    }

    private fun register(n: VariableTree) {
        val call = invocation(n.initializer, deferred, "register", false, "java.lang.String", supplier)
        exact(receiver(call), holder)
        val key = (call.arguments[0] as LiteralTree).value as String
        require(Regex("[a-z0-9_.-]+(/[a-z0-9_.-]+)*").matches(key) &&
            key.split('/').none { it == "." || it == ".." } && paths.add(key)) {
            "Expected a unique registration path in the selected namespace"
        }
        if (attachment != null) {
            registerBlock(n, key, call.arguments[1], attachment)
            return
        }
        if (configured != null) {
            registerFeature(n, key, call.arguments[1], configured)
            return
        }
        val variable = declaration(n, handle, fixed)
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

    private fun registerFeature(n: VariableTree, key: String, value: ExpressionTree, bindings: FeatureBindings) {
        require(value is LambdaExpressionTree && value.parameters.isEmpty() &&
            value.bodyKind == LambdaExpressionTree.BodyKind.EXPRESSION)
        val instance = value.body
        require(instance is NewClassTree) { "Expected direct construction of the registered feature" }
        require(instance.classBody == null && instance.typeArguments.isEmpty() && instance.enclosingExpression == null)
        val local = sym(instance.identifier) as TypeElement
        exact(instance.identifier, local)
        val variable = declaration(n, handle, fixed, local)
        require(sym(instance) == bindings.constructors.getValue(local)) {
            "Only a bound feature constructor can be registered"
        }
        val arg = instance.arguments.single()
        require(arg is MemberSelectTree) { "Use the codec field of the bound feature data" }
        exact(arg.expression, bindings.codec.enclosingElement)
        require(sym(arg) == bindings.codec) { "The lazy supplier must use the bound configuration codec" }
        registered.add(local)
        trace.add("feature:" + variable.simpleName + ":" + key + ":" + local.qualifiedName)
    }

    private fun registerBlock(n: VariableTree, key: String, value: ExpressionTree, local: TypeElement) {
        require(key.length <= 128)
        if (value is MemberReferenceTree) {
            val variable = declaration(n, handle, fixed, local)
            require(value.mode == MemberReferenceTree.ReferenceMode.NEW && value.typeArguments.isNullOrEmpty())
            exact(value.qualifierExpression, local)
            val constructor = sym(value) as ExecutableElement
            require(constructor.kind == ElementKind.CONSTRUCTOR && constructor.enclosingElement == local &&
                constructor.parameters.isEmpty() && constructor.modifiers == public && !constructor.isVarArgs &&
                trees.getPath(constructor) != null) { "Expected the bound attachment's own constructor" }
            constructorReferences++
            trace.add("attachment:" + variable.simpleName + ":" + key + ":" + local.qualifiedName)
            return
        }
        val variable = declaration(n, handle, fixed)
        require(value is LambdaExpressionTree && value.parameters.isEmpty() &&
            value.bodyKind == LambdaExpressionTree.BodyKind.EXPRESSION)
        val made = fresh(value.body, block, properties)
        val copy = invocation(made.arguments.single(), properties, "copy", true, behaviour)
        exact(receiver(copy), type(properties))
        val donor = copy.arguments.single() as MemberSelectTree
        exact(donor.expression, type(blocks))
        val iron = sym(donor)
        require(iron.kind == ElementKind.FIELD && iron.enclosingElement == type(blocks) &&
            iron.modifiers == fixed && iron.simpleName.contentEquals("IRON_BLOCK") &&
            task.types.isSameType(iron.asType(), type(block).asType())) { "Not the stock iron-properties copy" }
        // This is a new metal block, not the vanilla iron block. Keep pickaxe
        // speed and correctness without raising the minimum harvesting tier.
        require(tools.add(id + ":" + key))
        trace.add("iron-copy:" + variable.simpleName + ":" + key)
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
        val expected = moved + setOf(context, deferred, registries) +
            listOfNotNull(attachment?.qualifiedName?.toString()) +
            configured?.let { bindings ->
                (bindings.constructors.keys + (bindings.codec.enclosingElement as TypeElement))
                    .filter { task.elements.getPackageOf(it) != task.elements.getPackageOf(owner) }
                    .map { it.qualifiedName.toString() }
            }.orEmpty()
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
        require(attachment == null || configured == null)
        if (attachment != null || configured != null) require(id !in setOf("minecraft", "forge"))
        require(c.kind == Tree.Kind.CLASS && c.extendsClause == null && c.implementsClause.isEmpty() &&
            c.typeParameters.isEmpty() && c.modifiers.annotations.isEmpty() &&
            owner.modifiers in setOf(public, public + Modifier.FINAL) && owner.nestingKind == NestingKind.TOP_LEVEL)
        imports()
        val methods = c.members.filterIsInstance<MethodTree>()
        val fields = c.members.filterIsInstance<VariableTree>()
        require(fields.size in 2..129 && methods.size == 2 && methods.size + fields.size == c.members.size) {
            "Expected one deferred registry, its handles and its attachment method"
        }
        val ctor = methods.single { it.returnType == null }
        require(trees.sourcePositions.getEndPosition(unit, ctor) == -1L)
        selectRegistry(fields.first())
        for (variable in fields.drop(1)) register(variable)
        if (attachment != null) require(constructorReferences > 0 && tools.isNotEmpty()) {
            "Both a bound attachment constructor and an iron-properties block must be present"
        }
        if (configured != null) require(registered == configured.constructors.keys) {
            "Every declared feature must be consumed by this registrar"
        }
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
