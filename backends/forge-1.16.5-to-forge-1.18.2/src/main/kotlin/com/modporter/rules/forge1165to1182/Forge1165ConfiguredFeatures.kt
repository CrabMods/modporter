package com.modporter.rules.forge1165to1182

import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.Trees
import java.nio.file.Path
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType

/**
 * Resolve a complete graph of live configuration, attachment, feature data
 * and its direct Feature implementations. Identity and argument order matter:
 * the height accessor must be the very level used for placement. Do not
 * substitute a new random source or conflate a generator height with a read
 * of the already modified column.
 */
internal class Forge1165ConfiguredFeatures(
    private val task: JavacTask,
    private val trees: Trees,
    private val old: Boolean,
    private val producer: Forge1165AnnotationOwner,
    private val id: String,
) {
    companion object {
        const val profile = "forge-native-java-configured-features-v1"
        const val api = "net.minecraft.world.level.levelgen.feature.configurations.FeatureConfiguration"
        private const val root = "net.minecraft.world.level."
        private const val feature = root + "levelgen.feature.Feature"
        private const val context = feature + "PlaceContext"
        private const val height = root + "levelgen.Heightmap"
        private const val types = height + ".Types"
        private const val level = root + "WorldGenLevel"
        private const val reader = root + "LevelReader"
        private const val generator = root + "chunk.ChunkGenerator"
        private const val pos = "net.minecraft.core.BlockPos"
        private const val state = root + "block.state.BlockState"
        private const val direction = "net.minecraft.core.Direction"
        private const val properties = root + "block.state.properties.BlockStateProperties"
        private const val codec = "com.mojang.serialization.Codec"
        private const val spec = "net.minecraftforge.common.ForgeConfigSpec"
        private const val random = "java.util.Random"
        private const val marker = "__mpPlace"
        private val rename = mapOf(
            api to "net.minecraft.world.gen.feature.IFeatureConfig",
            feature to "net.minecraft.world.gen.feature.Feature",
            height to "net.minecraft.world.gen.Heightmap",
            types to "net.minecraft.world.gen.Heightmap.Type",
            level to "net.minecraft.world.ISeedReader",
            reader to "net.minecraft.world.IWorldReader",
            generator to "net.minecraft.world.gen.ChunkGenerator",
            pos to "net.minecraft.util.math.BlockPos",
            state to "net.minecraft.block.BlockState",
            root + "block.Block" to "net.minecraft.block.Block",
            root + "block.Blocks" to "net.minecraft.block.Blocks",
            direction to "net.minecraft.util.Direction",
            properties to "net.minecraft.state.properties.BlockStateProperties",
        )
        private val libraries = setOf(random, "java.util.ArrayList", "java.util.List", "java.util.Collections", codec)
    }

    private val pub = setOf(Modifier.PUBLIC)
    private val fixed = pub + Modifier.STATIC + Modifier.FINAL
    private val hidden = setOf(Modifier.PRIVATE, Modifier.FINAL)
    private val typesByName = if (old) rename.entries.associate { it.value to it.key } else emptyMap()
    private fun local(name: String) = if (old) rename[name] ?: name else name
    private fun key(type: TypeElement): String = type.qualifiedName.toString().let { typesByName[it] ?: it }
    private fun external(name: String) = requireNotNull(task.elements.getTypeElement(local(name))).also {
        require(trees.getPath(it) == null) { "A required platform owner is declared in the input" }
    }
    private fun type(e: Element) = (e.asType() as DeclaredType).asElement() as TypeElement
    private fun member(e: Element) = e.simpleName.toString()

    private lateinit var holder: TypeElement
    private lateinit var block: TypeElement
    private lateinit var data: TypeElement
    private lateinit var section: TypeElement
    private lateinit var configuration: VariableElement
    private lateinit var attachment: VariableElement
    private lateinit var readSection: ExecutableElement
    private lateinit var readAttachment: ExecutableElement
    private lateinit var draw: ExecutableElement
    private lateinit var codecField: VariableElement
    private val constructors = linkedMapOf<TypeElement, ExecutableElement>()

    // A syntactically valid but unsupported tree is not a javac failure.
    // Retain the underlying exception for debugging; report the owner and role.
    private inline fun <T> checked(owner: TypeElement, role: String, operation: () -> T): T {
        try {
            return operation()
        } catch (cause: RuntimeException) {
            val detail = when (cause) {
                is ClassCastException, is NoSuchElementException, is IndexOutOfBoundsException ->
                    "unexpected expression or declaration"
                is IllegalArgumentException -> cause.message?.takeUnless {
                    it == "Failed requirement." || it.contains("more than one element")
                } ?: "declarations or arguments do not match the required form"
                else -> throw cause
            }
            val side = if (old) "Legacy" else "Target"
            throw IllegalArgumentException("$side $role in ${owner.qualifiedName}: $detail", cause)
        }
    }

    var pickaxes: Set<String> = emptySet()
        private set

    fun bind(
        units: Map<CompilationUnitTree, TypeElement>,
        inputs: Map<Path, String>,
        file: (CompilationUnitTree) -> Path,
        biomes: Boolean = false,
    ): Map<Path, Pair<String, List<String>>> {
        require(units.size >= 5) { "Expected a complete feature registry, data, block and live configuration graph" }
        fun imported(fqn: String) = requireNotNull(units.keys.singleOrNull { u ->
            u.imports.any { it.qualifiedIdentifier.toString() == fqn }
        }) { "Expected exactly one declaration importing $fqn in the feature graph" }
        val definition = imported(spec)
        val water = imported(if (old) "net.minecraft.block.IWaterLoggable" else Forge1165WaterAttachment.targetInterface)
        val record = imported(local(api))
        val deferred = "net.minecraftforge.registries.DeferredRegister"
        val subscriber = if (biomes) imported(Forge1165BiomeFeatures.event) else null
        val blockRegistry = if (biomes) units.keys.single { unit ->
            val names = unit.imports.map { it.qualifiedIdentifier.toString() }
            deferred in names && local(root + "block.Block") in names
        } else null
        val registry = if (!biomes) imported(deferred) else units.keys.single { unit ->
            unit !== blockRegistry && unit.imports.any { it.qualifiedIdentifier.toString() == deferred }
        }
        if (biomes) require(setOf(definition, water, record, registry, subscriber, blockRegistry).size == 6)
        require(setOf(definition, water, record, registry).size == 4)
        holder = units.getValue(definition)
        block = units.getValue(water)
        data = units.getValue(record)

        val result = linkedMapOf<Path, Pair<String, List<String>>>()
        val a = file(definition)
        val b = file(water)
        val schema = Forge1165ConfigSlotDefinitions(task, trees, old, definition, holder, true)
        val stock = checked(holder, "configuration holder") { schema.materialRoot(inputs.getValue(a)) }
        val patches = stock.edits.sortedByDescending { it.start }
        require(patches.zipWithNext().all { (x, y) -> y.end <= x.start })
        val live = patches.fold(inputs.getValue(a)) { s, e -> s.replaceRange(e.start, e.end, e.replacement) }
        result[a] = live to (listOf(requireNotNull(stock.role)) + schema.roles)
        result[b] = checked(block, "attachment block") {
            Forge1165WaterAttachment(task, trees, old, water, block).bind(inputs.getValue(b))
        }
        fun read(u: CompilationUnitTree, config: Boolean) {
            val f = file(u)
            val owner = units.getValue(u)
            result[f] = checked(owner, if (config) "feature data" else "feature placement") {
                val proof = UnitProof(u, inputs.getValue(f), owner)
                if (config) proof.record() else proof.placement()
                proof.finish()
            }
        }
        read(record, true)
        for (u in units.keys) if (u !== registry && u !== subscriber && u !== blockRegistry && file(u) !in result)
            read(u, false)
        val r = file(registry)
        val bindings = Forge1165DeferredRegistrar.FeatureBindings(codecField, constructors)
        val registrar = units.getValue(registry)
        result[r] = checked(registrar, "feature registration") {
            Forge1165DeferredRegistrar(task, trees, old, registry, registrar, producer, id,
                mutableSetOf(), configured = bindings).bind(inputs.getValue(r))
        }
        if (subscriber != null) {
            requireNotNull(blockRegistry)
            val owner = units.getValue(blockRegistry)
            val blocks = Forge1165DeferredRegistrar(task, trees, old, blockRegistry, owner, producer, id, mutableSetOf(), block)
            val s = file(blockRegistry)
            result[s] = checked(owner, "block registration") { blocks.bind(inputs.getValue(s)) }
            pickaxes = blocks.pickaxes
            val eventOwner = units.getValue(subscriber)
            val f = file(subscriber)
            result[f] = checked(eventOwner, "biome subscriber") {
                Forge1165BiomeFeatures(task, trees, old, subscriber, eventOwner, producer, id,
                    data, section, holder, block, registrar, owner).bind(inputs.getValue(f))
            }
        }
        return result
    }

    private inner class UnitProof(val unit: CompilationUnitTree, val body: String, val owner: TypeElement) {
        private val node = unit.typeDecls.single() as ClassTree
        private val edits = sortedMapOf<Int, Pair<Int, String>>()
        private val trace = mutableListOf("owner:" + owner.qualifiedName)
        private fun path(t: Tree) = requireNotNull(TreePath.getPath(unit, t))
        private fun element(t: Tree) = requireNotNull(trees.getElement(path(t)))
        private fun start(t: Tree) = trees.sourcePositions.getStartPosition(unit, t).toInt()
        private fun end(t: Tree) = trees.sourcePositions.getEndPosition(unit, t).toInt()
        private fun source(t: Tree) = body.substring(start(t), end(t))
        private fun direct(t: Tree, e: Element) {
            require(t is IdentifierTree && element(t) == e && source(t) == member(e))
        }
        private fun edit(a: Int, b: Int, value: String) {
            require(old && a >= 0 && b >= a && b <= body.length)
            require(edits.put(a, b to value) == null)
        }
        private fun replace(t: Tree, value: String) {
            if (old) edit(start(t), end(t), value) else require(source(t) == value)
        }
        fun finish(): Pair<String, List<String>> {
            val changes = edits.entries.toList().asReversed()
            require(changes.zipWithNext().all { (x, y) -> y.value.first <= x.key })
            val text = changes.fold(body) { s, e -> s.replaceRange(e.key, e.value.first, e.value.second) }
            return text to trace.toList()
        }
        private fun plain(c: ClassTree) {
            require(c.kind == Tree.Kind.CLASS && c.modifiers.flags == pub && c.modifiers.annotations.isEmpty() &&
                c.typeParameters.isEmpty() && c.permitsClause.isEmpty() && element(c) == owner)
            require(c.members.all { it is VariableTree || it is MethodTree })
        }
        private fun imports(allowed: Set<String>, required: Set<String>, needsContext: Boolean) {
            val used = unit.imports.map { i ->
                val t = i.qualifiedIdentifier
                val name = t.toString()
                val role = typesByName[name] ?: name
                require(!i.isStatic && source(i) == "import $name;" && role in allowed && local(role) == name)
                require(requireNotNull(task.elements.getTypeElement(name)).qualifiedName.contentEquals(name))
                if (old && role in rename) replace(t, role)
                if (old && needsContext && role == feature) {
                    val line = if ("\r\n" in body) "\r\n" else "\n"
                    edit(end(i), end(i), line + "import $context;")
                }
                role
            }.toSet()
            require(used.containsAll(required) && (context in used) == (needsContext && !old))
            trace.add("imports:" + (used - context).sorted())
        }
        private fun plainMethod(m: MethodTree, count: Int, override: Boolean = false): ExecutableElement {
            require(m.defaultValue == null && m.throws.isEmpty() && m.typeParameters.isEmpty() &&
                m.receiverParameter == null && m.modifiers.flags == pub && m.body != null &&
                m.parameters.size == count && m.parameters.all { it.modifiers.flags.isEmpty() && it.modifiers.annotations.isEmpty() })
            val e = element(m) as ExecutableElement
            require(!e.isVarArgs && e.enclosingElement == owner)
            if (override) {
                val ann = m.modifiers.annotations.single()
                require(element(ann.annotationType) == external("java.lang.Override") && ann.arguments.isEmpty())
            } else require(m.modifiers.annotations.isEmpty())
            return e
        }
        private fun generic(t: Tree, raw: String, arg: TypeElement) {
            require(t is ParameterizedTypeTree)
            direct(t.type, external(raw))
            direct(t.typeArguments.single(), arg)
        }

        private fun boundField(n: MemberSelectTree): VariableElement {
            val selected = element(n) as VariableElement
            require(selected.enclosingElement == section && selected.modifiers == pub + Modifier.FINAL &&
                type(selected) in setOf(external("$spec.IntValue"), external("$spec.BooleanValue")))
            return selected
        }
        private fun withinHolder(section: TypeElement) {
            var value = section
            while (value != holder) {
                val declaring = value.enclosingElement as TypeElement
                require(value.modifiers == pub + Modifier.STATIC && value.typeParameters.isEmpty() &&
                    trees.getPath(value)?.compilationUnit === trees.getPath(holder)?.compilationUnit)
                val expected = if (declaring == holder) fixed else pub + Modifier.FINAL
                require(declaring.enclosedElements.any {
                    it.kind == ElementKind.FIELD && it.modifiers == expected && task.types.isSameType(it.asType(), value.asType())
                }) { "Configuration section is not reachable through the bound live graph" }
                value = declaring
            }
        }
        private fun codec(n: VariableTree) {
            codecField = element(n) as VariableElement
            require(codecField.modifiers == fixed && n.modifiers.annotations.isEmpty())
            generic(n.type, codec, data)
            val source = n.initializer as MethodInvocationTree
            require(source.typeArguments.isEmpty())
            direct((source.methodSelect as MemberSelectTree).expression, external(codec))
            val m = element(source) as ExecutableElement
            require(m.enclosingElement == external(codec) && member(m) == "unit" &&
                Modifier.STATIC in m.modifiers &&
                task.types.asElement(m.parameters.single().asType()) == external("java.util.function.Supplier")) {
                "Expected Codec.unit(Supplier), not an eagerly supplied value"
            }
            val supplier = source.arguments.single()
            require(supplier is LambdaExpressionTree) { "Expected a direct codec supplier" }
            // This is not a data-driven serializer. Do not invent a default
            // instance: original encode/decode behavior is observable.
            require(supplier.parameters.isEmpty() && supplier.body.kind == Tree.Kind.NULL_LITERAL) {
                "Only the original lazy null codec is supported"
            }
            trace.add("unit-null:" + codecField.simpleName)
        }
        fun record() {
            plain(node)
            require(node.extendsClause == null)
            val contract = node.implementsClause.single()
            direct(contract, external(api))
            replace(contract, "FeatureConfiguration")
            val vars = node.members.filterIsInstance<VariableTree>()
            require(vars.size == 3)
            codec(vars.single { element(it).modifiers == fixed })
            val actions = node.members.filterIsInstance<MethodTree>()
            require(actions.size == 4)
            val ctor = actions.single { it.returnType == null }
            val create = plainMethod(ctor, 2)
            val fields = vars.filterNot { element(it) == codecField }.map {
                val f = element(it) as VariableElement
                require(f.modifiers == hidden && it.modifiers.annotations.isEmpty() && it.initializer == null)
                direct(it.type, type(f))
                f
            }
            attachment = fields.single { type(it) == block }
            configuration = fields.single { it != attachment }
            section = type(configuration)
            require(section != holder)
            withinHolder(section)
            val mandatory = mutableSetOf(api, random, codec, key(section))
            if (task.elements.getPackageOf(block) != task.elements.getPackageOf(owner)) mandatory += key(block)
            imports(mandatory, mandatory, false)
            val statements = requireNotNull(ctor.body).statements
            require(statements.size == 3 && end(statements.first()) == -1)
            val copied = statements.drop(1).map {
                val operation = (it as ExpressionStatementTree).expression as AssignmentTree
                val lhs = operation.variable as MemberSelectTree
                val f = element(lhs) as VariableElement
                require(lhs.expression is IdentifierTree && source(lhs.expression) == "this" && f in fields)
                val arg = create.parameters.single { p -> task.types.isSameType(p.asType(), f.asType()) }
                direct(operation.expression, arg)
                trace.add("capture:" + f.simpleName + ":" + member(arg))
                f
            }
            require(copied.toSet() == fields.toSet())
            fun getter(field: VariableElement): ExecutableElement {
                val method = actions.single { it.returnType != null && it.parameters.isEmpty() &&
                    task.types.isSameType((element(it) as ExecutableElement).returnType, field.asType()) }
                val e = plainMethod(method, 0)
                val read = requireNotNull((requireNotNull(method.body).statements.single() as ReturnTree).expression)
                direct(read, field)
                trace.add("read:" + field.simpleName + ":" + member(e))
                return e
            }
            readSection = getter(configuration)
            readAttachment = getter(attachment)
            sampling(actions.single { it.returnType != null && it.parameters.isNotEmpty() })
        }

        private fun sampling(n: MethodTree) {
            draw = plainMethod(n, 1)
            require(draw.returnType.kind == javax.lang.model.type.TypeKind.INT)
            direct(n.parameters.single().type, external(random))
            val lines = requireNotNull(n.body).statements
            require(lines.size == 3)
            val seen = mutableSetOf<VariableElement>()
            fun read(line: StatementTree): Element {
                val v = line as VariableTree
                require(v.modifiers.flags.isEmpty() && v.modifiers.annotations.isEmpty() && element(v).asType().toString() == "int")
                val call = v.initializer
                require(call is MethodInvocationTree) { "The sample bounds must be live configuration reads" }
                val method = element(call) as ExecutableElement
                require(member(method) == "get" && method.enclosingElement == external("$spec.ConfigValue") &&
                    call.arguments.isEmpty() && call.typeArguments.isEmpty())
                val ref = (call.methodSelect as MemberSelectTree).expression as MemberSelectTree
                direct(ref.expression, configuration)
                val field = boundField(ref)
                require(type(field) == external("$spec.IntValue") && seen.add(field))
                trace.add("range:" + member(element(v)) + ":" + member(field))
                return element(v)
            }
            val lower = read(lines[0])
            val upper = read(lines[1])
            fun binary(t: Tree, expected: Tree.Kind) = (t as BinaryTree).also { require(it.kind == expected) }
            val choice = (lines[2] as ReturnTree).expression as ConditionalExpressionTree
            val test = binary(choice.condition, Tree.Kind.GREATER_THAN_EQUAL)
            direct(test.leftOperand, lower)
            direct(test.rightOperand, upper)
            direct(choice.trueExpression, lower)
            val sum = binary(choice.falseExpression, Tree.Kind.PLUS)
            direct(sum.leftOperand, lower)
            val call = sum.rightOperand as MethodInvocationTree
            val method = element(call) as ExecutableElement
            require(member(method) == "nextInt" && method.enclosingElement == external(random) &&
                method.parameters.single().asType().toString() == "int" && call.typeArguments.isEmpty())
            direct((call.methodSelect as MemberSelectTree).expression, draw.parameters.single())
            val bound = binary(call.arguments.single(), Tree.Kind.PLUS)
            require((bound.rightOperand as LiteralTree).value == 1)
            val width = binary(bound.leftOperand, Tree.Kind.MINUS)
            direct(width.leftOperand, upper)
            direct(width.rightOperand, lower)
            trace.add("sample:" + member(draw))
        }

        private lateinit var args: List<Element>
        private val roles = listOf(level, generator, random, pos)
        private val access = listOf("level", "chunkGenerator", "random", "origin", "config")
        private fun parameter(i: Int) = if (i == roles.size) data else external(roles[i])

        fun placement() {
            plain(node)
            require(node.implementsClause.isEmpty() && node.members.size == 2)
            generic(requireNotNull(node.extendsClause), feature, data)
            val required = mutableSetOf(level, generator, random, pos, feature, codec)
            if (task.elements.getPackageOf(owner) != task.elements.getPackageOf(data)) required += key(data)
            imports((rename.keys - api - (root + "block.Block")) + libraries + setOf(context, key(data)), required, true)
            val methods = node.members.map { it as MethodTree }
            val ctor = methods.single { it.returnType == null }
            val constructor = plainMethod(ctor, 1)
            generic(ctor.parameters.single().type, codec, data)
            val delegate = (requireNotNull(ctor.body).statements.single() as ExpressionStatementTree).expression as MethodInvocationTree
            val superCtor = element(delegate) as ExecutableElement
            require(delegate.typeArguments.isEmpty() && source(delegate.methodSelect) == "super" &&
                superCtor.enclosingElement == external(feature) && superCtor.kind == ElementKind.CONSTRUCTOR &&
                type(superCtor.parameters.single()) == external(codec))
            direct(delegate.arguments.single(), constructor.parameters.single())
            require(constructors.put(owner, constructor) == null)
            val method = methods.single { it.returnType != null }
            val place = plainMethod(method, if (old) access.size else 1, true)
            require(member(place) == "place" && place.returnType.toString() == "boolean" &&
                external(feature).enclosedElements.filterIsInstance<ExecutableElement>().count {
                    it.kind == ElementKind.METHOD && Modifier.ABSTRACT in it.modifiers &&
                        task.elements.overrides(place, it, owner)
                } == 1)
            val bodyTree = requireNotNull(method.body)
            val lines = bodyTree.statements
            if (old) {
                require(marker !in body && "FeaturePlaceContext" !in body)
                args = place.parameters
                val params = method.parameters
                params.forEachIndexed { i, p -> direct(p.type, parameter(i)) }
                val start = start(params.first())
                val end = end(params.last())
                val signature = body.substring(start, end)
                require("/*" !in signature && "//" !in signature && '@' !in signature)
                edit(start, end, "FeaturePlaceContext<" + member(data) + "> " + marker)
                val anchor = trees.sourcePositions.getStartPosition(unit, bodyTree).toInt() + 1
                require(body[anchor - 1] == '{')
                val line = if ("\r\n" in body) "\r\n" else "\n"
                val indent = body.substring(anchor, trees.sourcePositions.getStartPosition(unit, lines.first()).toInt())
                    .substringAfterLast('\n').takeIf { it.isNotEmpty() && it.all { c -> c == ' ' || c == '\t' } } ?: "        "
                edit(anchor, anchor, args.indices.joinToString("") { i ->
                    val name = if (i == roles.size) member(data) else roles[i].substringAfterLast('.')
                    line + indent + name + " " + member(args[i]) + " = " + marker + "." + access[i] + "();"
                })
            } else {
                val input = place.parameters.single()
                generic(method.parameters.single().type, context, data)
                require(member(input) == marker)
                args = access.indices.map { i ->
                    val v = lines[i] as VariableTree
                    require(v.modifiers.flags.isEmpty() && v.modifiers.annotations.isEmpty())
                    direct(v.type, parameter(i))
                    val call = v.initializer as MethodInvocationTree
                    val m = element(call)
                    direct((call.methodSelect as MemberSelectTree).expression, input)
                    require(m.enclosingElement == external(context) && member(m) == access[i] &&
                        call.arguments.isEmpty() && call.typeArguments.isEmpty())
                    element(v)
                }
            }
            trace.add("parameters:" + args.map { member(it) })
            val steps = if (old) lines else lines.drop(access.size)
            require(steps.isNotEmpty())
            val checks = PlacementBody()
            steps.forEach { checks.scan(it, Unit) }
            checks.complete()
        }

        /** Restrict all mutations to local scalar state, the fresh direction
         * list and a direct write through the incoming level. Traversal order
         * forms the cross-side trace, including the original draw order. */
        private inner class PlacementBody : com.sun.source.util.TreeScanner<Unit, Unit>() {
            private val locals = mutableSetOf<Element>()
            private val localTypes = setOf("int", "boolean", state, pos, direction, "java.util.List")
            private val operations = mutableSetOf<String>()
            private fun receiver(t: Tree): String {
                val mirror = trees.getTypeMirror(path(t))
                val symbol = task.types.asElement(mirror) as? TypeElement ?: return mirror.toString()
                return key(symbol)
            }
            private fun local(n: Tree) {
                require(n is IdentifierTree && element(n) in locals && receiver(n) in setOf("int", "boolean"))
            }
            private fun heightType(t: Tree) {
                if (t is MemberSelectTree) {
                    direct(t.expression, external(height))
                    require(source(t) == "Heightmap." + member(external(types)))
                    replace(t, "Heightmap.Types")
                } else {
                    direct(t, external(types))
                    replace(t, "Types")
                }
            }
            override fun visitIdentifier(n: IdentifierTree, p: Unit) {
                val e = element(n)
                require(e in args || e in locals) { "Unbound feature value: " + n.name }
                trace.add("read:" + member(e))
            }
            override fun visitMemberSelect(n: MemberSelectTree, p: Unit) {
                val field = element(n) as VariableElement
                if (field.enclosingElement == section) {
                    boundField(n)
                    val call = n.expression as MethodInvocationTree
                    require(element(call) == readSection)
                    trace.add("section:" + member(field))
                    scan(call, p)
                    return
                }
                val own = field.enclosingElement as TypeElement
                val k = key(own)
                require(own == external(k) && Modifier.STATIC in field.modifiers && Modifier.FINAL in field.modifiers)
                if (k == types) heightType(n.expression) else direct(n.expression, own)
                require(when (k) {
                    types -> member(field) == "OCEAN_FLOOR"
                    direction -> field.kind == ElementKind.ENUM_CONSTANT
                    properties -> member(field) == "FACING"
                    root + "block.Blocks" -> member(field) == "WATER"
                    else -> false
                })
                trace.add("constant:" + k + ":" + member(field))
            }
            override fun visitVariable(n: VariableTree, p: Unit) {
                val v = element(n)
                require(v.kind == ElementKind.LOCAL_VARIABLE && n.modifiers.annotations.isEmpty() &&
                    n.modifiers.flags.all { it == Modifier.FINAL })
                val kind = receiver(n.type)
                require(kind in localTypes)
                when (kind) {
                    "int", "boolean" -> require(n.type is PrimitiveTypeTree)
                    "java.util.List" -> {
                        generic(n.type, "java.util.List", external(direction))
                        require(n.initializer is NewClassTree)
                    }
                    else -> direct(n.type, external(kind))
                }
                trace.add("local:" + member(v) + ":" + kind)
                n.initializer?.let { scan(it, p) }
                require(locals.add(v))
            }
            override fun visitNewClass(n: NewClassTree, p: Unit) {
                val constructor = element(n) as ExecutableElement
                val own = constructor.enclosingElement as TypeElement
                require(n.enclosingExpression == null && n.classBody == null && n.typeArguments.isEmpty() &&
                    constructor.kind == ElementKind.CONSTRUCTOR && !constructor.isVarArgs && trees.getPath(constructor) == null)
                when (val k = key(own)) {
                    pos -> {
                        direct(n.identifier, external(pos))
                        require(constructor.parameters.map { it.asType().toString() } == listOf("int", "int", "int"))
                    }
                    "java.util.ArrayList" -> {
                        val id = n.identifier as ParameterizedTypeTree
                        direct(id.type, external(k))
                        require(id.typeArguments.isEmpty() && n.arguments.isEmpty() && constructor.parameters.isEmpty())
                    }
                    else -> error("Unsupported construction in feature placement")
                }
                trace.add("new:" + key(own))
                n.arguments.forEach { scan(it, p) }
            }
            override fun visitTypeCast(n: TypeCastTree, p: Unit) {
                direct(n.type, external(reader))
                direct(n.expression, args[0])
                replace(n.type, "LevelReader")
                trace.add("view:" + member(args[0]))
            }

            override fun visitMethodInvocation(n: MethodInvocationTree, p: Unit) {
                val method = element(n) as ExecutableElement
                val expression = (n.methodSelect as MemberSelectTree).expression
                val name = member(method)
                val arity = n.arguments.size
                val kind = receiver(expression)
                val isStatic = Modifier.STATIC in method.modifiers
                val params = method.parameters
                require(n.typeArguments.isEmpty() && params.size == arity && !method.isVarArgs &&
                    method.kind == ElementKind.METHOD && Modifier.PUBLIC in method.modifiers)
                if (kind != key(data)) {
                    require(trees.getPath(method) == null)
                    require(isStatic == (kind == "java.lang.Math" || kind == "java.util.Collections"))
                }
                var retained = arity
                fun signature(vararg names: String) {
                    require(params.map { task.types.erasure(it.asType()).toString() } == names.map { local(it) })
                }
                fun stock(t: Tree, role: String) {
                    require(t is MemberSelectTree && element(t).enclosingElement == external(role))
                }
                when (kind) {
                    key(data) -> {
                        direct(expression, args[4])
                        require(method in listOf(readSection, readAttachment, draw))
                        if (method == draw) direct(n.arguments.single(), args[2])
                    }
                    "$spec.IntValue", "$spec.BooleanValue" -> {
                        require(name == "get" && arity == 0 && method.enclosingElement == external("$spec.ConfigValue"))
                        boundField(expression as MemberSelectTree)
                    }
                    random -> {
                        direct(expression, args[2])
                        require(name == "nextInt" && method.enclosingElement == external(random))
                        signature("int")
                    }
                    pos -> require(name in setOf("getX", "getY", "getZ") && arity == 0)
                    generator -> {
                        direct(expression, args[1])
                        require(name == "getBaseHeight" && method.enclosingElement == external(generator))
                        stock(n.arguments[2], types)
                        if (old) {
                            signature("int", "int", types)
                            val last = end(n.arguments.last())
                            edit(last, last, ", " + member(args[0]))
                        } else {
                            signature("int", "int", types, root + "LevelHeightAccessor")
                            direct(n.arguments.last(), args[0])
                        }
                        retained = 3
                    }
                    level -> {
                        direct(expression, args[0])
                        when (name) {
                            "getHeight" -> {
                                signature(types, "int", "int")
                                stock(n.arguments[0], types)
                            }
                            "getBlockState" -> signature(pos)
                            "setBlock" -> {
                                signature(pos, state, "int")
                                require((n.arguments[2] as LiteralTree).value == 2)
                                require(element(n.arguments[0]) in locals && element(n.arguments[1]) in locals)
                            }
                            else -> error("Unsupported world access in placement")
                        }
                    }
                    key(block) -> {
                        require(name == "defaultBlockState" && arity == 0 && element(expression) == readAttachment)
                    }
                    state -> when (name) {
                        "setValue" -> {
                            require(arity == 2 && receiver(n.arguments[1]) == direction)
                            stock(n.arguments[0], properties)
                        }
                        "canSurvive" -> {
                            signature(reader, pos)
                            require(n.arguments[0] is TypeCastTree)
                        }
                        "is" -> {
                            signature(root + "block.Block")
                            stock(n.arguments.single(), root + "block.Blocks")
                        }
                        else -> error("Unsupported block state operation in placement")
                    }
                    "java.util.List" -> {
                        require(expression is IdentifierTree && element(expression) in locals)
                        when (name) {
                            "add" -> stock(n.arguments.single(), direction)
                            "get" -> signature("int")
                            "size" -> signature()
                            else -> error("Only a fresh direction candidate list can be used in placement")
                        }
                    }
                    "java.util.Collections" -> {
                        require(name == "shuffle" && element(n.arguments.single()) in locals)
                        signature("java.util.List")
                    }
                    "java.lang.Math" -> {
                        require(name == "min" || name == "max")
                        signature("int", "int")
                    }
                    else -> error("Unsupported feature operation " + kind + "." + name)
                }
                operations.add(kind + "#" + name)
                trace.add("call:" + kind + ":" + name + ":" + retained)
                if (isStatic) direct(expression, external(kind)) else scan(expression, p)
                n.arguments.take(retained).forEach { scan(it, p) }
            }

            override fun scan(tree: Tree?, p: Unit) {
                if (tree == null) return
                when (tree) {
                    is ExpressionStatementTree -> require(tree.expression is MethodInvocationTree ||
                        tree.expression is AssignmentTree || tree.expression is UnaryTree)
                    is MethodInvocationTree, is IdentifierTree, is MemberSelectTree, is VariableTree, is TypeCastTree,
                    is NewClassTree, is ConditionalExpressionTree, is BlockTree, is IfTree, is ParenthesizedTree,
                    is BinaryTree, is ForLoopTree -> Unit
                    is EnhancedForLoopTree -> require(receiver(tree.expression) == "java.util.List" &&
                        receiver(tree.variable.type) == direction && element(tree.expression) in locals)
                    is UnaryTree -> when (tree.kind) {
                        Tree.Kind.POSTFIX_INCREMENT, Tree.Kind.PREFIX_INCREMENT -> local(tree.expression)
                        Tree.Kind.UNARY_MINUS, Tree.Kind.LOGICAL_COMPLEMENT -> Unit
                        else -> error("Unsupported local mutation in placement")
                    }
                    is AssignmentTree -> local(tree.variable)
                    is LiteralTree -> {
                        require(tree.value is Int || tree.value is Boolean)
                        trace.add("literal:" + tree.value)
                    }
                    is ContinueTree -> require(tree.label == null)
                    is BreakTree -> require(tree.label == null)
                    is ReturnTree -> require(tree.expression != null)
                    else -> error("Unsupported feature placement tree: " + tree.kind)
                }
                trace.add(tree.kind.name)
                super.scan(tree, p)
            }
            fun complete() {
                val required = setOf(
                    level + "#getHeight", level + "#getBlockState", level + "#setBlock",
                    state + "#canSurvive", state + "#setValue", state + "#is",
                    key(data) + "#" + member(draw), random + "#nextInt",
                    "$spec.IntValue#get", "$spec.BooleanValue#get",
                )
                require(operations.containsAll(required)) { "Incomplete live placement protocol" }
            }
        }
    }
}
