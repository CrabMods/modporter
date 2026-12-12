package com.modporter.rules.forge1165to1182

import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.Trees
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind

/**
 * Closed, single-category Forge bus subscriber. The original field is mutable:
 * membership must be sampled when the event fires, not inferred from its
 * spelling or from the assignment that ran at startup. A registered placement
 * has no extra filters, offsets or random draws. Its key is the configured
 * feature's own key, not the key of the associated block.
 */
internal class Forge1165BiomeFeatures(
    private val task: JavacTask, private val trees: Trees, private val old: Boolean,
    private val unit: CompilationUnitTree, private val owner: TypeElement,
    private val producer: Forge1165AnnotationOwner, private val id: String,
    private val data: TypeElement, private val section: TypeElement, private val holder: TypeElement,
    private val block: TypeElement, private val features: TypeElement, private val blocks: TypeElement,
) {
    companion object {
        const val profile = "forge-native-java-biome-features-v1"
        const val event = "net.minecraftforge.event.world.BiomeLoadingEvent"
        private const val mod = "net.minecraftforge.fml.common.Mod"
        private const val subscribe = "net.minecraftforge.eventbus.api.SubscribeEvent"
        private const val loc = "net.minecraft.resources.ResourceLocation"
        private const val reg = "net.minecraft.core.Registry"
        private const val stock = "net.minecraft.data.BuiltinRegistries"
        private const val category = "net.minecraft.world.level.biome.Biome.BiomeCategory"
        private const val step = "net.minecraft.world.level.levelgen.GenerationStep.Decoration"
        private const val configured = "net.minecraft.world.level.levelgen.feature.ConfiguredFeature"
        private const val feature = "net.minecraft.world.level.levelgen.feature.Feature"
        private const val unused = "net.minecraftforge.event.server.ServerAboutToStartEvent"
        private const val bridge = "modporter\$placed"
        private val moves = mapOf(
            loc to "net.minecraft.util.ResourceLocation",
            reg to "net.minecraft.util.registry.Registry",
            stock to "net.minecraft.util.registry.WorldGenRegistries",
            category to "net.minecraft.world.biome.Biome.Category",
            step to "net.minecraft.world.gen.GenerationStage.Decoration",
            configured to "net.minecraft.world.gen.feature.ConfiguredFeature",
            feature to "net.minecraft.world.gen.feature.Feature",
            unused to "net.minecraftforge.fml.event.server.FMLServerAboutToStartEvent",
        )
        private val helper = """
            private static net.minecraft.core.Holder<net.minecraft.world.level.levelgen.placement.PlacedFeature> $bridge(ConfiguredFeature<?, ?> value) {
            |	if (value != null) {
            |		var key = BuiltinRegistries.CONFIGURED_FEATURE.getResourceKey(value);
            |		if (key.isPresent()) {
            |			var placed = BuiltinRegistries.PLACED_FEATURE.getHolder(net.minecraft.resources.ResourceKey.create(Registry.PLACED_FEATURE_REGISTRY, key.get().location()));
            |			if (placed.isPresent() && placed.get().value().feature().value() == value && placed.get().value().placement().isEmpty()) return placed.get();
            |		}
            |	}
            |	return net.minecraft.core.Holder.direct(new net.minecraft.world.level.levelgen.placement.PlacedFeature(net.minecraft.core.Holder.direct(value), java.util.List.of()));
            |}
        """.trimMargin().trim().replace("\n", "\n\t")
        private val pub = setOf(Modifier.PUBLIC, Modifier.STATIC)
        private val hidden = setOf(Modifier.PRIVATE, Modifier.STATIC)
        private val fixed = pub + Modifier.FINAL
        private val reserved = setOf(
            "java", "net", "BuiltinRegistries", "Registry", "ResourceLocation", "ConfiguredFeature",
            "BiomeCategory", "Decoration", bridge,
        )
    }

    private lateinit var body: String
    private val edits = sortedMapOf<Int, Pair<Int, String>>()
    private val trace = mutableListOf("subscriber:" + owner.qualifiedName + ":" + id)
    private val fields = linkedSetOf<VariableElement>()
    private var constant: Element? = null
    private fun local(q: String) = if (old) moves[q] ?: q else q
    private fun api(q: String) = requireNotNull(task.elements.getTypeElement(local(q))).also {
        require(trees.getPath(it) == null) { "Platform owner is declared by this input" }
    }
    private fun start(t: Tree) = trees.sourcePositions.getStartPosition(unit, t).toInt()
    private fun end(t: Tree) = trees.sourcePositions.getEndPosition(unit, t).toInt()
    private fun source(t: Tree) = body.substring(start(t), end(t))
    private fun sym(t: Tree) = requireNotNull(trees.getElement(requireNotNull(TreePath.getPath(unit, t))))
    private fun direct(t: Tree, symbol: Element) {
        require(t is IdentifierTree && sym(t) == symbol && source(t) == symbol.simpleName.toString()) {
            "Expected an unqualified, unevaluated symbol"
        }
    }
    private fun change(a: Int, b: Int, value: String) {
        require(old && a >= 0 && b >= a && b <= body.length && edits.put(a, b to value) == null)
    }
    private fun plain(t: Tree, expected: String) {
        require(source(t) == expected) { "Expected a direct unmodified declaration or expression" }
    }
    private fun method(n: Tree, parent: TypeElement, name: String, count: Int, static: Boolean = false): MethodInvocationTree {
        val call = n as MethodInvocationTree
        val m = sym(call) as ExecutableElement
        require(call.typeArguments.isEmpty() && call.arguments.size == count && !m.isVarArgs &&
            m.enclosingElement == parent && m.simpleName.contentEquals(name) && m.parameters.size == count &&
            static == (Modifier.STATIC in m.modifiers))
        return call
    }
    private fun receiver(n: MethodInvocationTree) = (n.methodSelect as MemberSelectTree).expression

    private fun imports() {
        val shared = setOf(event, subscribe, mod) + listOf(data, section, block, holder, features, blocks)
            .filter { it.nestingKind != NestingKind.TOP_LEVEL || task.elements.getPackageOf(it) != task.elements.getPackageOf(owner) }
            .map { it.qualifiedName.toString() }
        val required = shared + (moves.keys - unused).map(::local) + if (old) setOf(producer.name) else emptySet()
        val actual = unit.imports.map { require(!it.isStatic); it.qualifiedIdentifier.toString() }
        require(actual.size == actual.toSet().size && actual.toSet() - local(unused) == required)
        val rename = moves.entries.associate { it.value to it.key }
        for (item in unit.imports) {
            val n = item.qualifiedIdentifier
            val q = n.toString()
            plain(n, q)
            if (old && q == producer.name) {
                plain(item, "import $q;")
                val next = end(item)
                val width = if (body.startsWith("\r\n", next)) 2 else if (body.startsWith("\n", next)) 1 else 0
                change(start(item), next + width, "")
            } else if (old) rename[q]?.let { change(start(n), end(n), it) }
        }
    }

    private fun namespace(n: Tree) {
        if (!old) {
            require(n is LiteralTree && n.value == id)
            plain(n, "\"$id\"")
            return
        }
        val parent = api(producer.name)
        val select = n as MemberSelectTree
        direct(select.expression, parent)
        val e = sym(n) as VariableElement
        require(e.enclosingElement == parent && e.modifiers == fixed && e.constantValue == id &&
            (constant == null || constant == e)) { "Wrong subscriber namespace producer" }
        constant = e
        plain(n, parent.simpleName.toString() + "." + e.simpleName)
    }

    private fun annotation(c: ClassTree) {
        val annotation = c.modifiers.annotations.single()
        require(sym(annotation.annotationType) == api("$mod.EventBusSubscriber"))
        val setting = annotation.arguments.single() as AssignmentTree
        require(setting.variable.toString() == "modid")
        namespace(setting.expression)
        if (old) change(start(setting.expression), end(setting.expression), "\"$id\"")
    }

    private fun configuredType() = task.types.getDeclaredType(api(configured), data.asType(),
        task.types.getWildcardType(null, null))

    private fun factory(n: MethodTree) {
        val m = sym(n) as ExecutableElement
        require(m.modifiers == hidden && n.modifiers.annotations.isEmpty() &&
            task.types.isSameType(m.returnType, configuredType()))
        val required = listOf(api("java.lang.String").asType(), task.types.getDeclaredType(api(feature), data.asType()),
            block.asType(), section.asType())
        require(m.parameters.size == required.size && m.parameters.indices.all {
            task.types.isSameType(m.parameters[it].asType(), required[it])
        })
        val (name, f, b, live) = m.parameters.map { it.simpleName.toString() }
        require(m.parameters.none { it.simpleName.toString() in reserved + setOf("key", "configured", "value") })
        val config = data.simpleName
        val ctor = data.enclosedElements.filterIsInstance<ExecutableElement>().single { it.kind == ElementKind.CONSTRUCTOR }
        val capture = ctor.parameters.map { p ->
            when {
                task.types.isSameType(p.asType(), block.asType()) -> 2
                task.types.isSameType(p.asType(), section.asType()) -> 3
                else -> throw IllegalArgumentException("Unexpected feature capture constructor")
            }
        }
        require(capture.sorted() == listOf(2, 3))
        val arguments = capture.joinToString { if (it == 2) b else live }
        val result = """{
            |		var key = new ResourceLocation("$id", $name);
            |		var configured = Registry.register(BuiltinRegistries.CONFIGURED_FEATURE, key, new ConfiguredFeature<>($f, new $config($arguments)));
            |		var value = BuiltinRegistries.CONFIGURED_FEATURE.getHolderOrThrow(net.minecraft.resources.ResourceKey.create(Registry.CONFIGURED_FEATURE_REGISTRY, key));
            |		BuiltinRegistries.register(BuiltinRegistries.PLACED_FEATURE, key, new net.minecraft.world.level.levelgen.placement.PlacedFeature(value, java.util.List.of()));
            |		return configured;
            |	}""".trimMargin()
        trace.add("factory:" + m.simpleName + ":" + m.parameters.joinToString { it.simpleName })
        if (!old) {
            plain(n.body, result)
            return
        }
        val call = method((n.body.statements.single() as ReturnTree).expression, api(reg), "register", 3, true)
        direct(receiver(call), api(reg))
        val registry = call.arguments[0] as MemberSelectTree
        direct(registry.expression, api(stock))
        require(sym(registry).enclosingElement == api(stock) && registry.identifier.contentEquals("CONFIGURED_FEATURE"))
        val key = call.arguments[1] as NewClassTree
        direct(key.identifier, api(loc))
        namespace(key.arguments[0])
        direct(key.arguments[1], m.parameters[0])
        val make = method(call.arguments[2], api(feature), "configured", 1)
        direct(receiver(make), m.parameters[1])
        val entry = make.arguments.single() as NewClassTree
        require(sym(entry).enclosingElement == data)
        direct(entry.identifier, data)
        require(sym(entry) == ctor && entry.arguments.size == 2)
        capture.forEachIndexed { i, index -> direct(entry.arguments[i], m.parameters[index]) }
        val ns = source(key.arguments[0])
        // Replace the factory only if the complete body is known. Comments or
        // injected expressions inside it must not disappear as a side effect.
        val expected = "return Registry.register(WorldGenRegistries.CONFIGURED_FEATURE, new ResourceLocation($ns, $name), " +
            "$f.configured(new $config($arguments)));"
        require(n.body.statements.size == 1 && source(n.body).drop(1).dropLast(1).trim() == expected)
        change(start(n.body), end(n.body), result)
    }

    private fun handle(n: Tree, registrar: TypeElement): String {
        val type = api(if (old) "net.minecraftforge.fml.RegistryObject" else "net.minecraftforge.registries.RegistryObject")
        val call = method(n, type, "get", 0)
        val select = receiver(call) as MemberSelectTree
        direct(select.expression, registrar)
        val field = sym(select) as VariableElement
        val signature = field.asType() as DeclaredType
        require(field.modifiers == fixed && field.enclosingElement == registrar && signature.asElement() == type)
        val item = signature.typeArguments.single()
        if (registrar == blocks) require(task.types.isSameType(item, block.asType()))
        else require(task.types.isSubtype(item, task.types.getDeclaredType(api(feature), data.asType())))
        return registrar.qualifiedName.toString() + "." + field.simpleName
    }

    private fun live(n: Tree): String {
        fun read(t: Tree): TypeElement {
            if (t is IdentifierTree) {
                direct(t, holder)
                return holder
            }
            val select = t as MemberSelectTree
            val parent = read(select.expression)
            val v = sym(t) as VariableElement
            val flags = if (parent == holder) fixed else setOf(Modifier.PUBLIC, Modifier.FINAL)
            require(v.kind == ElementKind.FIELD && v.enclosingElement == parent && v.modifiers == flags)
            return (v.asType() as DeclaredType).asElement() as TypeElement
        }
        require(read(n) == section)
        return n.toString()
    }

    // Namespace collisions in the new placed registry cannot be detected
    // from a Java graph alone. Check every key before the first write.
    private fun guard(name: String): String {
        val key = "new ResourceLocation(\"$id\", \"$name\")"
        return "if (BuiltinRegistries.PLACED_FEATURE.containsKey($key) || " +
            "BuiltinRegistries.CONFIGURED_FEATURE.containsKey($key)) " +
            "throw new java.lang.IllegalStateException(\"Feature registry collision: $id:$name\");"
    }

    private fun init(n: MethodTree, make: Element) {
        val m = sym(n) as ExecutableElement
        require(m.modifiers == pub && n.modifiers.annotations.isEmpty() &&
            m.returnType.kind == TypeKind.VOID && m.parameters.isEmpty())
        trace.add("initialize:" + m.simpleName)
        val todo = fields.toMutableSet()
        val keys = linkedSetOf<String>()
        val statements = n.body.statements
        require(statements.size == fields.size * if (old) 1 else 2)
        for (statement in statements.takeLast(fields.size)) {
            val row = (statement as ExpressionStatementTree).expression as AssignmentTree
            val field = sym(row.variable) as VariableElement
            require(todo.remove(field)) { "Expected exactly one initialization of every configured field" }
            direct(row.variable, field)
            val call = row.expression as MethodInvocationTree
            require(sym(call) == make && call.typeArguments.isEmpty() && call.arguments.size == 4)
            direct(call.methodSelect, make)
            val key = (call.arguments[0] as LiteralTree).value as String
            plain(call.arguments[0], "\"$key\"")
            require(key.matches(Regex("[a-z0-9_.-]+(/[a-z0-9_.-]+)*")) &&
                key.split('/').none { it == "." || it == ".." } && keys.add(key)) {
                "Expected unique, direct feature registration keys"
            }
            val target = handle(call.arguments[1], features)
            val attachment = handle(call.arguments[2], blocks)
            val config = live(call.arguments[3])
            trace.add("init:" + field.simpleName + ":$key:$target:$attachment:$config")
        }
        require(todo.isEmpty())
        if (old) {
            val at = start(statements.first())
            change(at, at, keys.joinToString("") { guard(it) + "\n\t\t" })
        } else keys.forEachIndexed { i, key -> plain(statements[i], guard(key)) }
    }

    private fun enumValue(n: Tree, q: String): String {
        val select = n as MemberSelectTree
        direct(select.expression, api(q))
        val v = sym(n)
        require(v.kind == ElementKind.ENUM_CONSTANT && v.enclosingElement == api(q))
        return v.simpleName.toString()
    }

    private fun callback(n: MethodTree, helperSymbol: Element?) {
        val m = sym(n) as ExecutableElement
        require(m.modifiers == pub && m.returnType.kind == TypeKind.VOID)
        val marker = n.modifiers.annotations.single()
        require(marker.arguments.isEmpty() && sym(marker.annotationType) == api(subscribe))
        val parameter = m.parameters.single()
        require(task.types.isSameType(parameter.asType(), api(event).asType()))
        val branch = n.body.statements.single() as IfTree
        require(branch.elseStatement == null)
        val eq = (branch.condition as ParenthesizedTree).expression as BinaryTree
        require(eq.kind == Tree.Kind.EQUAL_TO)
        direct(receiver(method(eq.leftOperand, api(event), "getCategory", 0)), parameter)
        val test = eq.rightOperand as MemberSelectTree
        val value = enumValue(test, category)
        if (old) change(start(test.expression), end(test.expression), "BiomeCategory")
        trace.add("when:" + m.simpleName + ":" + parameter.simpleName + ":" + value)
        val todo = fields.toMutableSet()
        val builder = api(if (old) "net.minecraft.world.biome.BiomeGenerationSettings.Builder"
            else "net.minecraft.world.level.biome.BiomeGenerationSettings.Builder")
        for (statement in (branch.thenStatement as BlockTree).statements) {
            val add = method((statement as ExpressionStatementTree).expression, builder, "addFeature", 2)
            val get = method(receiver(add), api(event), "getGeneration", 0)
            direct(receiver(get), parameter)
            val stage = enumValue(add.arguments[0], step)
            val arg = add.arguments[1]
            val nField = if (old) arg else {
                val call = arg as MethodInvocationTree
                require(sym(call) == helperSymbol && call.typeArguments.isEmpty())
                direct(call.methodSelect, requireNotNull(helperSymbol))
                call.arguments.single()
            }
            val field = sym(nField) as VariableElement
            direct(nField, field)
            require(todo.remove(field)) { "Expected each configured field exactly once in the callback" }
            trace.add("add:$stage:" + field.simpleName)
            if (old) change(start(nField), end(nField), "$bridge(" + source(nField) + ")")
        }
        require(todo.isEmpty()) { "A registered field has no biome consumer" }
    }

    fun bind(source: String): Pair<String, List<String>> {
        body = source
        require(listOf(data, section, holder, block, features, blocks).none { it.simpleName.toString() in reserved })
        imports()
        val c = unit.typeDecls.single() as ClassTree
        require(c.kind == Tree.Kind.CLASS && sym(c) == owner && owner.simpleName.toString() !in reserved &&
            owner.modifiers in setOf(setOf(Modifier.PUBLIC), setOf(Modifier.PUBLIC, Modifier.FINAL)) &&
            c.extendsClause == null && c.implementsClause.isEmpty() && c.typeParameters.isEmpty() &&
            c.permitsClause.isEmpty() && owner.nestingKind == NestingKind.TOP_LEVEL)
        annotation(c)
        val methods = mutableListOf<MethodTree>()
        for (node in c.members) when (node) {
            is VariableTree -> {
                val f = sym(node) as VariableElement
                require(f.kind == ElementKind.FIELD && f.modifiers == pub && f.enclosingElement == owner &&
                    f.simpleName.toString() !in reserved && node.initializer == null &&
                    node.modifiers.annotations.isEmpty() && task.types.isSameType(f.asType(), configuredType()))
                require(fields.add(f))
                trace.add("slot:" + f.simpleName)
            }
            is MethodTree -> if (node.returnType == null) require(end(node) == -1) else {
                require(node.receiverParameter == null && node.body != null && node.typeParameters.isEmpty() &&
                    node.throws.isEmpty() && node.parameters.all { it.modifiers.annotations.isEmpty() &&
                        it.name.toString() !in reserved })
                methods.add(node)
            }
            else -> throw IllegalArgumentException("Unhandled subscriber member")
        }
        require(fields.size in 1..128 && methods.size == if (old) 3 else 4)
        val generated = if (old) null else methods.single { it.name.contentEquals(bridge) }.also { plain(it, helper) }
        methods.remove(generated)
        require(methods.none { it.name.toString() in reserved })
        val make = methods.single { it.parameters.size == 4 }
        factory(make)
        init(methods.single { it.parameters.isEmpty() }, sym(make))
        callback(methods.single { it.parameters.size == 1 }, generated?.let(::sym))
        if (old) {
            val at = end(c) - 1
            require(body[at] == '}')
            change(at, at, "\n\t$helper\n")
        }
        val replacements = edits.entries.toList().asReversed()
        require(replacements.zipWithNext().all { (a, b) -> b.value.first <= a.key })
        return replacements.fold(body) { s, e -> s.replaceRange(e.key, e.value.first, e.value.second) } to trace
    }
}
