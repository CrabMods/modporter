package com.modporter.rules.forge1165to1182

import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.Trees
import java.nio.file.Path
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType

/**
 * Closed source contract: a stock Forge config, a concrete configured material
 * and a holder of its named instances. The old server's IArmorMaterial lacks
 * getName(), but its replacement requires it on both sides. Expose only a
 * final String field read, never an arbitrary client method or client type.
 */
internal class Forge1165ArmorMaterials(
    private val task: JavacTask,
    private val trees: Trees,
    private val old: Boolean,
    private val producer: Forge1165AnnotationOwner,
    private val id: String,
    private val server: Boolean,
) {
    companion object {
        const val profile = "forge-native-java-configured-armor-materials-v1"
        const val api = "net.minecraft.world.item.ArmorMaterial"
        private const val legacy = "net.minecraft.item.IArmorMaterial"
        private const val slot = "net.minecraft.world.entity.EquipmentSlot"
        private const val ingredient = "net.minecraft.world.item.crafting.Ingredient"
        private const val sound = "net.minecraft.sounds.SoundEvent"
        private const val only = "net.minecraftforge.api.distmarker.OnlyIn"
        private const val dist = "net.minecraftforge.api.distmarker.Dist"
        private const val spec = "net.minecraftforge.common.ForgeConfigSpec"
        private const val string = "java.lang.String"
        private val moves = mapOf(
            legacy to api, "net.minecraft.inventory.EquipmentSlotType" to slot,
            "net.minecraft.item.crafting.Ingredient" to ingredient,
            "net.minecraft.util.SoundEvent" to sound, "net.minecraft.util.SoundEvents" to sound + "s",
        )
    }

    data class Plans(
        val outputs: Map<Path, String>, val roles: Map<Path, List<String>>,
        val clientOverride: Pair<Path, IntRange>?,
    )

    private val pub = setOf(Modifier.PUBLIC)
    private val fixed = pub + Modifier.STATIC + Modifier.FINAL
    private val hidden = setOf(Modifier.PRIVATE, Modifier.FINAL)
    private val renamed = if (old) moves.entries.associate { it.value to it.key } else emptyMap()
    private val trace = mutableListOf<String>()
    private var annotation: IntRange? = null
    private lateinit var schema: Forge1165ConfigSlotDefinitions
    private lateinit var material: TypeElement
    private lateinit var data: TypeElement
    private lateinit var shortConstructor: ExecutableElement
    private lateinit var coefficients: VariableElement
    private lateinit var nameField: VariableElement
    private lateinit var configField: VariableElement
    private lateinit var repairField: VariableElement
    private val readers = linkedMapOf<String, VariableElement>()
    private val edits = mutableMapOf<Int, Pair<Int, String>>()

    private fun native(key: String): TypeElement = requireNotNull(task.elements.getTypeElement(renamed[key] ?: key)).also {
        require(trees.getPath(it) == null) { "A material API may not be supplied by the source graph" }
    }
    private fun owner(x: Element) = (x.asType() as DeclaredType).asElement() as TypeElement
    private fun original(t: Element) = requireNotNull(trees.getPath(t)).compilationUnit
    private fun text(t: Element) = t.simpleName.toString()
    private fun path(u: CompilationUnitTree, t: Tree) = requireNotNull(TreePath.getPath(u, t))
    private fun element(u: CompilationUnitTree, t: Tree) = requireNotNull(trees.getElement(path(u, t)))
    private fun start(u: CompilationUnitTree, t: Tree) = trees.sourcePositions.getStartPosition(u, t).toInt()
    private fun end(u: CompilationUnitTree, t: Tree) = trees.sourcePositions.getEndPosition(u, t).toInt()
    private fun direct(u: CompilationUnitTree, t: Tree, e: Element) {
        require(t is IdentifierTree && element(u, t) == e)
    }
    private inline fun <T> prove(role: String, action: () -> T): T = try {
        action()
    } catch (failure: RuntimeException) {
        throw IllegalArgumentException("Unsupported armor " + role + " on " +
            (if (server) "the legacy server" else if (old) "the legacy client" else "the target"), failure)
    }

    private fun plain(u: CompilationUnitTree, t: ClassTree, flags: Set<Modifier>, interfaces: Int = 0) {
        val cls = element(u, t) as TypeElement
        require(t.kind == Tree.Kind.CLASS && t.modifiers.annotations.isEmpty() && t.typeParameters.isEmpty() &&
            cls.modifiers == flags && t.extendsClause == null && t.implementsClause.size == interfaces &&
            cls.superclass.toString() == "java.lang.Object" && cls.interfaces.size == interfaces)
    }

    fun bind(
        types: Map<CompilationUnitTree, TypeElement>,
        inputs: Map<Path, String>,
        file: (CompilationUnitTree) -> Path,
    ): Plans {
        require(types.size == 3 && (!server || old))
        val definition = types.keys.single { tree -> tree.imports.any { it.qualifiedIdentifier.toString() == spec } }
        val implementation = types.keys.single { (it.typeDecls.single() as ClassTree).implementsClause.isNotEmpty() }
        val catalog = types.keys.single { it !== definition && it !== implementation }
        val a = file(definition)
        val b = file(implementation)
        val c = file(catalog)
        val out = inputs.toMutableMap()
        val schemaOwner = types.getValue(definition)
        schema = Forge1165ConfigSlotDefinitions(task, trees, old, definition, schemaOwner, true)
        val stock = prove("configuration declarations") { schema.materialRoot(inputs.getValue(a)) }
        val patches = stock.edits.sortedByDescending { it.start }
        require(patches.zipWithNext().all { (x, y) -> y.end <= x.start })
        out[a] = patches.fold(inputs.getValue(a)) { body, e -> body.replaceRange(e.start, e.end, e.replacement) }

        material = types.getValue(implementation)
        val source = inputs.getValue(b)
        val body = Implementation(implementation, source)
        prove("material implementation") { body.read() }
        val replacements = edits.entries.sortedByDescending { it.key }
        require(replacements.zipWithNext().all { (x, y) -> y.value.first <= x.key })
        out[b] = replacements.fold(source) { value, e -> value.replaceRange(e.key, e.value.first, e.value.second) }
        val declarations = prove("catalog and configuration section bindings") { instances(catalog) }
        require((annotation != null) == (old && !server))
        val roles = mapOf(a to (listOf(requireNotNull(stock.role)) + schema.roles), b to trace.toList(), c to declarations)
        require(roles.keys == inputs.keys)
        return Plans(out, roles, annotation?.let { b to it })
    }

    private inner class Implementation(private val u: CompilationUnitTree, private val source: String) {
        private fun sym(t: Tree) = element(u, t)
        private fun raw(t: Tree) = source.substring(start(u, t), end(u, t))
        private fun change(t: Tree, before: String, after: String, line: Boolean = false) {
            require(old && raw(t) == before)
            var limit = end(u, t)
            if (line) {
                if (source.startsWith("\r\n", limit)) limit += 2 else if (source.startsWith("\n", limit)) limit++
            }
            require(edits.put(start(u, t), limit to after) == null)
        }
        private fun self(t: Tree, f: VariableElement) {
            require(t is MemberSelectTree && t.expression is IdentifierTree &&
                (t.expression as IdentifierTree).name.contentEquals("this") && sym(t) == f)
        }
        private fun type(t: Tree, key: String) {
            val bound = native(key)
            direct(u, t, bound)
            if (old && bound.simpleName.toString() != key.substringAfterLast('.')) {
                change(t, text(bound), key.substringAfterLast('.'))
            }
        }
        private fun declared(t: VariableTree, flags: Set<Modifier>): VariableElement {
            val f = sym(t) as VariableElement
            require(f.kind == ElementKind.FIELD && f.enclosingElement == material &&
                f.modifiers == flags && t.modifiers.annotations.isEmpty())
            return f
        }

        fun read() {
            val top = u.typeDecls.single() as ClassTree
            plain(u, top, pub, 1)
            type(top.implementsClause.single(), api)
            val expected = if (old) moves.keys + setOf(producer.name, dist, only) else moves.values.toSet()
            val imports = u.imports.associateBy { it.qualifiedIdentifier.toString() }
            require(imports.size == u.imports.size && imports.keys == expected + schema.owner.qualifiedName.toString())
            for ((key, statement) in imports) {
                val leaf = statement.qualifiedIdentifier
                require(!statement.isStatic && (sym(leaf) as TypeElement).qualifiedName.contentEquals(key))
                if (old && key in moves) change(leaf, key, moves.getValue(key))
                if (old && key in setOf(producer.name, dist, only)) change(statement, "import $key;", "", true)
            }

            val members = top.members
            val fields = members.filterIsInstance<VariableTree>()
            val methods = members.filterIsInstance<MethodTree>()
            require(fields.size == 4 && methods.size == 10 && members.size == 14)
            coefficients = declared(fields[0], hidden + Modifier.STATIC)
            require(coefficients.asType().toString() == "int[]")
            val array = fields[0].initializer as NewArrayTree
            require(array.dimensions.isEmpty() && array.initializers.size == 4)
            val numbers = array.initializers.map { (it as LiteralTree).value as Int }
            nameField = declared(fields[1], hidden)
            configField = declared(fields[2], hidden)
            repairField = declared(fields[3], hidden)
            require(fields.drop(1).all { it.initializer == null } && owner(nameField) == native(string) &&
                owner(repairField) == native(ingredient))
            data = owner(configField)
            require(original(data) === original(schema.owner) && data.enclosingElement.enclosingElement == schema.owner)
            trace.add("material:" + material.qualifiedName + ":" + id + ":" + numbers + ":" +
                fields.map { it.name } + ":" + data.qualifiedName)
            constructors(methods.filter { it.returnType == null })
            val required = setOf("getDurabilityForSlot", "getDefenseForSlot", "getEnchantmentValue",
                "getEquipSound", "getRepairIngredient", "getName", "getToughness", "getKnockbackResistance")
            val actual = methods.filter { it.returnType != null }
            require(actual.map { it.name.toString() }.toSet() == required)
            val contract = native(api).enclosedElements.filterIsInstance<ExecutableElement>().filter { it.kind == ElementKind.METHOD }
            require(contract.size == (if (server) 7 else 8) &&
                contract.map { text(it) }.toSet() == if (server) required - "getName" else required)
            for (method in actual) readMethod(method, contract)
            require(readers.size == 5 && readers.values.toSet().size == 5)
        }

        private fun header(method: MethodTree): ExecutableElement {
            val e = sym(method) as ExecutableElement
            require(e.enclosingElement == material && e.modifiers == pub && !e.isVarArgs &&
                method.throws.isEmpty() && method.receiverParameter == null && method.typeParameters.isEmpty() &&
                method.parameters.all { it.modifiers.annotations.isEmpty() })
            return e
        }
        private fun load(n: Tree, key: String, member: String) {
            require(n is MemberSelectTree)
            val field = sym(n) as VariableElement
            val cls = native(key)
            direct(u, n.expression, cls)
            require(field.enclosingElement == cls && field.simpleName.contentEquals(member) &&
                field.kind == ElementKind.FIELD && Modifier.STATIC in field.modifiers)
        }
        private fun constructors(ctors: List<MethodTree>) {
            require(ctors.size == 2 && ctors.all { it.modifiers.annotations.isEmpty() })
            val two = ctors.single { it.parameters.size == 2 }
            val three = ctors.single { it.parameters.size == 3 }
            shortConstructor = header(two)
            val delegated = header(three)
            require(shortConstructor.parameters.map(::owner) == listOf(native(string), data) &&
                delegated.parameters.map(::owner) == listOf(native(string), data, native(ingredient)))
            val call = (two.body.statements.single() as ExpressionStatementTree).expression as MethodInvocationTree
            require(call.methodSelect.toString() == "this" && sym(call) == delegated &&
                call.typeArguments.isEmpty() && call.arguments.size == 3)
            for (i in 0..1) direct(u, call.arguments[i], shortConstructor.parameters[i])
            load(call.arguments.last(), ingredient, "EMPTY")
            val lines = three.body.statements
            require(lines.size == 4 && end(u, lines[0]) == -1)
            val fields = listOf(nameField, configField, repairField)
            for ((i, line) in lines.drop(1).withIndex()) {
                val assign = (line as ExpressionStatementTree).expression as AssignmentTree
                self(assign.variable, fields[i])
                if (i == 0) {
                    val addition = assign.expression as BinaryTree
                    val prefix = addition.leftOperand as BinaryTree
                    require(addition.kind == Tree.Kind.PLUS && prefix.kind == Tree.Kind.PLUS &&
                        (prefix.rightOperand as LiteralTree).value == ':')
                    direct(u, addition.rightOperand, delegated.parameters.first())
                    namespace(prefix.leftOperand)
                } else direct(u, assign.expression, delegated.parameters[i])
            }
        }
        private fun namespace(n: Tree) {
            if (!old) {
                require(n is LiteralTree && n.value == id)
                return
            }
            require(n is MemberSelectTree)
            val cls = native(producer.name)
            direct(u, n.expression, cls)
            val field = sym(n) as VariableElement
            val marker = cls.annotationMirrors.single {
                it.annotationType.asElement() == native("net.minecraftforge.fml.common.Mod")
            }
            val entry = marker.elementValues.entries.single()
            require(cls.kind == ElementKind.CLASS && cls.enclosingElement.kind == ElementKind.PACKAGE &&
                cls.superclass.toString() == "java.lang.Object" && cls.interfaces.isEmpty() &&
                entry.key.simpleName.contentEquals("value") && entry.value.value == id &&
                field.kind == ElementKind.FIELD && field.modifiers == fixed && field.enclosingElement == cls &&
                owner(field) == native(string) && field.constantValue == id)
            change(n, text(cls) + "." + text(field), "\"" + id + "\"")
        }

        private fun annotations(m: MethodTree, name: String) {
            val legacyGetter = name == "getName" && old
            val entries = m.modifiers.annotations
            if (!legacyGetter || !server) {
                val attr = entries.last()
                require(sym(attr.annotationType) == native("java.lang.Override") && raw(attr) == "@Override")
            }
            if (!legacyGetter) {
                require(entries.size == 1)
                return
            }
            require(entries.size == if (server) 1 else 2)
            val marker = entries.first()
            require(sym(marker.annotationType) == native(only) && raw(marker) == "@OnlyIn(Dist.CLIENT)")
            val value = marker.arguments.single().let { if (it is AssignmentTree) it.expression else it } as MemberSelectTree
            val client = sym(value)
            require(client.kind == ElementKind.ENUM_CONSTANT && client.enclosingElement == native(dist) &&
                client.simpleName.contentEquals("CLIENT"))
            direct(u, value.expression, native(dist))
            val from = end(u, marker)
            val overrideStart = source.indexOf("@Override", from)
            require(overrideStart >= from && source.substring(from, overrideStart).isBlank())
            if (!server) {
                val last = entries.last()
                require(start(u, last) == overrideStart && annotation == null)
                annotation = overrideStart until end(u, last)
            }
            // Delete only the physical-side marker and intervening whitespace.
            // @Override, the actual body and the field it reads stay intact.
            require(edits.put(start(u, marker), overrideStart to "") == null)
        }

        private fun invoke(n: Tree, key: String, parents: Set<String>, count: Int = 0): MemberSelectTree {
            require(n is MethodInvocationTree && n.arguments.size == count && n.typeArguments.isEmpty())
            val method = sym(n) as ExecutableElement
            require(method.kind == ElementKind.METHOD && method.simpleName.contentEquals(key) &&
                method.enclosingElement in parents.map { native(it) } &&
                method.parameters.size == count && Modifier.STATIC !in method.modifiers && !method.isVarArgs)
            return n.methodSelect as MemberSelectTree
        }

        private fun readValue(n: Tree, role: String, expected: String) {
            val types = setOf(spec + ".ConfigValue", spec + ".IntValue", spec + ".DoubleValue")
            val ref = invoke(n, "get", types).expression as MemberSelectTree
            self(ref.expression, configField)
            val field = sym(ref) as VariableElement
            require(field.kind == ElementKind.FIELD && field.enclosingElement == data &&
                field.modifiers == pub + Modifier.FINAL && field.asType().toString() == spec + "." + expected)
            require(readers.put(role, field) == null)
            trace.add("value:" + role + ":" + text(field))
        }

        private fun readMethod(m: MethodTree, contract: List<ExecutableElement>) {
            val method = header(m)
            val role = text(method)
            annotations(m, role)
            val model = contract.singleOrNull { text(it) == role }
            if (server && role == "getName") require(model == null && method.returnType.toString() == string)
            else require(model != null && task.elements.overrides(method, model, material) &&
                task.types.isSameType(method.returnType, model.returnType) &&
                method.parameters.map { it.asType().toString() } == model.parameters.map { it.asType().toString() })
            val indexed = role == "getDurabilityForSlot" || role == "getDefenseForSlot"
            require(method.parameters.size == if (indexed) 1 else 0)
            if (indexed) type(m.parameters.single().type, slot)
            val result = requireNotNull((m.body.statements.single() as ReturnTree).expression)
            fun index(t: Tree) {
                val select = invoke(t, "getIndex", setOf(slot))
                direct(u, select.expression, method.parameters.single())
            }
            when (role) {
                "getName" -> self(result, nameField)
                "getRepairIngredient" -> self(result, repairField)
                "getEquipSound" -> load(result, sound + "s", "ARMOR_EQUIP_GENERIC")
                "getDurabilityForSlot" -> {
                    require(result is BinaryTree && result.kind == Tree.Kind.MULTIPLY)
                    val values = result.leftOperand as ArrayAccessTree
                    direct(u, values.expression, coefficients)
                    index(values.index)
                    readValue(result.rightOperand, role, "IntValue")
                }
                "getDefenseForSlot" -> {
                    val list = invoke(result, "get", setOf("java.util.List"), 1)
                    readValue(list.expression, role, "ConfigValue<java.util.List<? extends java.lang.Integer>>")
                    index((result as MethodInvocationTree).arguments.single())
                }
                "getEnchantmentValue" -> readValue(result, role, "IntValue")
                "getToughness", "getKnockbackResistance" -> {
                    val outer = result as TypeCastTree
                    val inner = outer.expression as TypeCastTree
                    require(outer.type.toString() == "float" && inner.type.toString() == "double")
                    readValue(inner.expression, role, "DoubleValue")
                }
                else -> error("Not a stock armor operation")
            }
            trace.add("override:" + role)
        }
    }

    private fun instances(u: CompilationUnitTree): List<String> {
        val top = u.typeDecls.single() as ClassTree
        // A final catalog container has the same static member contract.
        plain(u, top, if (Modifier.FINAL in top.modifiers.flags) pub + Modifier.FINAL else pub)
        require(u.imports.size == 2 && u.imports.map {
            element(u, it.qualifiedIdentifier)
        }.toSet() == setOf(material, schema.owner))
        fun entries(tree: ClassTree): List<Tree> {
            val ctor = tree.members.filterIsInstance<MethodTree>().single()
            require(ctor.returnType == null && end(u, ctor) == -1)
            return tree.members.filter { it !== ctor }
        }
        val holder = entries(top).single() as ClassTree
        plain(u, holder, pub + Modifier.STATIC)
        val keys = mutableSetOf<String>()
        val sections = mutableSetOf<VariableElement>()
        val roles = mutableListOf("holder:" + element(u, holder))
        for (v in entries(holder)) {
            val field = element(u, v) as VariableElement
            require(v is VariableTree && field.kind == ElementKind.FIELD && field.modifiers == fixed &&
                v.modifiers.annotations.isEmpty() && owner(field) == material)
            direct(u, v.type, material)
            val make = v.initializer as NewClassTree
            require(make.enclosingExpression == null && make.classBody == null && make.typeArguments.isEmpty() &&
                element(u, make) == shortConstructor && make.arguments.size == 2)
            direct(u, make.identifier, material)
            val name = (make.arguments[0] as LiteralTree).value as String
            require(Regex("[a-z0-9_.-]{1,128}").matches(name) && keys.add(name))
            val value = make.arguments[1] as MemberSelectTree
            val section = element(u, value) as VariableElement
            val base = value.expression as MemberSelectTree
            val root = element(u, base) as VariableElement
            direct(u, base.expression, schema.owner)
            schema.materialSection(root, section)
            require(owner(section) == data && sections.add(section))
            roles.add("instance:" + text(field) + ":" + name + ":" + text(root) + ":" +
                text(section) + ":" + checkSection(section))
        }
        require(keys.isNotEmpty() && keys.size <= 128)
        return roles
    }

    // Tie each getter to the actual configured section and constructor input,
    // not to names or a coincidentally compatible generic signature.
    private fun checkSection(section: VariableElement): List<Any> {
        val unit = original(data)
        fun sym(t: Tree) = element(unit, t)
        fun assignment(f: Element): Pair<ExecutableElement, ExpressionTree> {
            val here = trees.getTree(f.enclosingElement) as ClassTree
            val (ctor, line) = here.members.filterIsInstance<MethodTree>().filter { it.returnType == null }.flatMap { n ->
                n.body.statements.mapNotNull { statement ->
                    val op = (statement as? ExpressionStatementTree)?.expression as? AssignmentTree
                    if (op != null && sym(op.variable) == f) n to op else null
                }
            }.single()
            val to = line.variable as MemberSelectTree
            require(to.expression is IdentifierTree && (to.expression as IdentifierTree).name.contentEquals("this"))
            return (sym(ctor) as ExecutableElement) to line.expression
        }
        val (outer, init) = assignment(section)
        val create = init as NewClassTree
        val ctor = sym(create) as ExecutableElement
        val args = create.arguments
        val builder = spec + ".Builder"
        val signature = listOf(builder, string, "int", "int", "java.lang.Integer[]", "double", "double") +
            if (old) emptyList() else listOf(string)
        require(create.classBody == null && ctor.enclosingElement == data &&
            ctor.parameters.map { it.asType().toString() } == signature && args.size == signature.size)
        direct(unit, args.first(), outer.parameters.first())
        val defaults = args[4] as NewArrayTree
        require(defaults.initializers.size == 4 && defaults.dimensions.isEmpty() &&
            trees.getTypeMirror(path(unit, defaults)).toString() == "java.lang.Integer[]")
        val numbers = defaults.initializers.map { (it as LiteralTree).value as Int }
        val order = listOf("getDurabilityForSlot", "getEnchantmentValue", "getDefenseForSlot",
            "getToughness", "getKnockbackResistance")
        for ((i, role) in order.withIndex()) {
            val (at, value) = assignment(readers.getValue(role))
            val call = value as MethodInvocationTree
            val method = sym(call) as ExecutableElement
            val key = (call.arguments.first() as LiteralTree).value as String
            require(at == ctor && method.enclosingElement == native(builder) && key.isNotEmpty())
            val param = ctor.parameters[i + 2]
            val given = call.arguments[1]
            if (i == 2) {
                val list = given as MethodInvocationTree
                val src = sym(list) as ExecutableElement
                require(method.simpleName.contentEquals("defineList") && call.arguments.size == 3 &&
                    src.enclosingElement == native("java.util.Arrays") && src.simpleName.contentEquals("asList") &&
                    src.isVarArgs && (list.methodSelect as MemberSelectTree).expression.let {
                        it is IdentifierTree && sym(it) == src.enclosingElement
                    } && ((call.arguments[2] as LambdaExpressionTree).body as LiteralTree).value == true)
                direct(unit, list.arguments.single(), param)
            } else {
                require(method.simpleName.contentEquals("defineInRange") && call.arguments.size == 4 &&
                    call.arguments.drop(2).all { bound ->
                        // javac represents a negative floating-point literal as
                        // unary minus, not as the literal node used for -1.
                        val atom = if (bound is UnaryTree && bound.kind == Tree.Kind.UNARY_MINUS)
                            bound.expression else bound
                        val number = (atom as? LiteralTree)?.value
                        if (i < 2) number is Int else number is Double && number.isFinite()
                    })
                direct(unit, given, param)
            }
        }
        return listOf((args[1] as LiteralTree).value as String, (args[2] as LiteralTree).value as Int,
            (args[3] as LiteralTree).value as Int, numbers, (args[5] as LiteralTree).value as Double,
            (args[6] as LiteralTree).value as Double)
    }
}
