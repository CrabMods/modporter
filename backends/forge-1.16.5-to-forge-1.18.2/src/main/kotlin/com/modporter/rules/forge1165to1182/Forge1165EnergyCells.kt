package com.modporter.rules.forge1165to1182

import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.Trees
import java.nio.file.Path
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType

/**
 * Stack-backed storage keyed by a typed lazy provider. The two opt-in profiles
 * share the identity checks, not the storage protocols or their tag payloads.
 * Legacy injection writes a static nullable field. The new token exists during
 * construction, even before registration. Preserve the captured value, not a
 * fresh test at lookup time. Do not infer a general serializer or attachment.
 */
internal class Forge1165EnergyCells(
    private val task: JavacTask,
    private val trees: Trees,
    private val old: Boolean,
    private val producer: Forge1165AnnotationOwner,
    private val id: String,
    private val inventory: Boolean = false,
) {
    companion object {
        const val profile = "forge-native-java-energy-cells-v1"
        const val inventoryProfile = "forge-native-java-stack-inventories-v1"
        private const val handler = "net.minecraftforge.items.ItemStackHandler"
        private const val standard = "net.minecraftforge.energy.EnergyStorage"
        private const val capability = "net.minecraftforge.common.capabilities.Capability"
        private const val supplier = "net.minecraftforge.common.util.NonNullSupplier"
        private const val string = "java.lang.String"
        private const val stack = "net.minecraft.world.item.ItemStack"
        private const val key = "net.minecraft.resources.ResourceLocation"
        private const val tag = "net.minecraft.nbt.Tag"
        private const val compound = "net.minecraft.nbt.CompoundTag"
        private const val math = "net.minecraft.util.Mth"
        private val legacy = mapOf(
            stack to "net.minecraft.item.ItemStack", key to "net.minecraft.util.ResourceLocation",
            compound to "net.minecraft.nbt.CompoundNBT", math to "net.minecraft.util.math.MathHelper",
            tag to "net.minecraftforge.common.util.Constants",
        )
    }

    private val api = if (inventory) "net.minecraftforge.items.IItemHandler" else "net.minecraftforge.energy.IEnergyStorage"
    private val token = if (inventory) "net.minecraftforge.items.CapabilityItemHandler" else "net.minecraftforge.energy.CapabilityEnergy"
    private val member = if (inventory) "ITEM_HANDLER_CAPABILITY" else "ENERGY"
    private val pub = setOf(Modifier.PUBLIC)
    private val fixed = pub + Modifier.STATIC + Modifier.FINAL
    private lateinit var contract: TypeElement
    private lateinit var setter: ExecutableElement
    private lateinit var ratio: ExecutableElement
    private lateinit var view: TypeElement
    private lateinit var handle: TypeElement
    private lateinit var identity: VariableElement
    private fun spell(name: String) = if (old) legacy[name] ?: name else name
    private fun native(name: String) = requireNotNull(task.elements.getTypeElement(spell(name))).also {
        require(trees.getPath(it) == null) { "Expected a binary storage API" }
    }
    private fun text(t: Element) = t.simpleName.toString()
    private fun owner(t: Element) = (t.asType() as DeclaredType).asElement() as TypeElement
    private fun descriptor(m: ExecutableElement) = m.parameters.map { it.asType().toString() }
    private fun extendsType(t: TypeElement, parent: TypeElement) =
        task.types.isSameType(task.types.erasure(t.superclass), task.types.erasure(parent.asType()))

    fun bind(
        types: Map<CompilationUnitTree, TypeElement>,
        inputs: Map<Path, String>,
        file: (CompilationUnitTree) -> Path,
    ): Map<Path, Pair<String, List<String>>> {
        val units = types.values
        view = units.single { t -> t.interfaces.singleOrNull()?.toString() == Forge1165CapabilityViews.provider }
        handle = units.single { it.kind == ElementKind.CLASS && extendsType(it, view) }
        val item: TypeElement
        val ordered: List<TypeElement>
        if (inventory) {
            require(units.size == 3 && units.all { it.kind == ElementKind.CLASS })
            item = units.single { it != view && it != handle }
            ordered = listOf(view, handle, item)
        } else {
            contract = units.single { it.kind == ElementKind.INTERFACE }
            val stores = units.filter { it.interfaces.singleOrNull()?.toString() == contract.qualifiedName.toString() }
            item = stores.single { it.superclass.toString() == "java.lang.Object" }
            val stock = (stores - item).let { if (it.isEmpty()) null else it.single() }
            ordered = listOfNotNull(contract, view, handle, item, stock)
        }
        require(ordered.size == types.size && ordered.toSet() == units.toSet())
        return ordered.associateWith { t ->
            val u = types.entries.single { it.value == t }.key
            val source = inputs.getValue(file(u))
            if (t == view) Forge1165CapabilityViews(task, trees, u, view, old).bind(source)
            else UnitProof(u, t, source).apply {
                when {
                    t == handle -> provider()
                    inventory -> inventoryCell()
                    t == item -> cell()
                    t == contract -> extension()
                    else -> stockCell()
                }
            }.finish()
        }.mapKeys { (t, _) -> file(types.entries.single { it.value == t }.key) }
    }

    private inner class UnitProof(
        private val u: CompilationUnitTree, private val cls: TypeElement, private val source: String,
    ) {
        private val c = u.typeDecls.single() as ClassTree
        private val fields = c.members.filterIsInstance<VariableTree>()
        private val methods = c.members.filterIsInstance<MethodTree>()
        private val edits = sortedMapOf<Int, Pair<Int, String>>()
        private val trace = mutableListOf(cls.qualifiedName.toString())
        private val constructors get() = methods.filter { it.returnType == null }
        private val overrides = mutableMapOf<String, MethodTree>()
        private fun path(t: Tree) = requireNotNull(TreePath.getPath(u, t))
        private fun sym(t: Tree) = requireNotNull(trees.getElement(path(t)))
        private fun direct(t: Tree, e: Element) = require(t is IdentifierTree && sym(t) == e)
        private fun change(t: Tree, before: String, after: String, line: Boolean = false) {
            val start = trees.sourcePositions.getStartPosition(u, t).toInt()
            var end = trees.sourcePositions.getEndPosition(u, t).toInt()
            require(old && source.substring(start, end) == before)
            if (line) {
                if (source.startsWith("\r\n", end)) end += 2 else if (source.startsWith("\n", end)) end++
            }
            require(edits.put(start, end to after) == null)
        }
        fun finish(): Pair<String, List<String>> {
            var result = source
            var limit = source.length
            for ((start, edit) in edits.entries.reversed()) {
                require(edit.first <= limit)
                result = result.replaceRange(start, edit.first, edit.second)
                limit = start
            }
            return result to trace.toList()
        }

        init {
            require(c.typeParameters.isEmpty() && c.permitsClause.isEmpty() && c.modifiers.annotations.isEmpty())
            require(fields.size + methods.size == c.members.size)
            if (!inventory && cls == contract) require(cls.modifiers == pub + Modifier.ABSTRACT && c.extendsClause == null)
            else require(cls.modifiers == pub || cls.modifiers == pub + Modifier.FINAL)
            for (m in methods) {
                val e = sym(m) as ExecutableElement
                require(m.receiverParameter == null && m.throws.isEmpty() && m.typeParameters.isEmpty() &&
                    m.defaultValue == null && !e.isVarArgs && m.parameters.all {
                        it.modifiers.annotations.isEmpty() && it.modifiers.flags.all { flag -> flag == Modifier.FINAL }
                    })
                if (!inventory && cls == contract) require(m.body == null && e.modifiers == pub + Modifier.ABSTRACT)
                else require(m.body != null && e.modifiers == pub)
                if (m.returnType == null || !inventory && cls == contract) require(m.modifiers.annotations.isEmpty())
                else {
                    val a = m.modifiers.annotations.single()
                    direct(a.annotationType, native("java.lang.Override"))
                    require(a.arguments.isEmpty())
                }
            }
        }

        private fun imports(vararg expected: String) {
            val names = expected.associateBy { spell(it) }
            require(u.imports.size == names.size && u.imports.map { it.qualifiedIdentifier.toString() }.toSet() == names.keys)
            if (old) for (i in u.imports) {
                val fqn = i.qualifiedIdentifier.toString()
                val replacement = names.getValue(fqn)
                if (fqn == producer.name) change(i, "import " + fqn + ";", "", line = true)
                else if (replacement != fqn) change(i.qualifiedIdentifier, fqn, replacement)
            }
        }
        private fun type(t: Tree, role: String) {
            direct(t, native(role))
            val name = spell(role).substringAfterLast('.')
            val next = role.substringAfterLast('.')
            if (name != next) change(t, name, next)
        }
        private fun applied(t: Tree, raw: TypeElement) {
            require(t is ParameterizedTypeTree)
            direct(t.type, raw)
            direct(t.typeArguments.single(), native(api))
            require(task.types.isSameType(trees.getTypeMirror(path(t)), task.types.getDeclaredType(raw, native(api).asType())))
        }
        private fun local(t: VariableTree, role: String): VariableElement {
            val v = sym(t) as VariableElement
            require(v.kind == ElementKind.LOCAL_VARIABLE && v.asType().toString() == spell(role) &&
                t.modifiers.annotations.isEmpty() && v.modifiers.all { it == Modifier.FINAL })
            if (role != "int") type(t.type, role)
            return v
        }
        private fun self(t: Tree) = require(t is IdentifierTree && t.name.contentEquals("this") &&
            task.types.isSameType(trees.getTypeMirror(path(t)), cls.asType()))
        private fun field(t: Tree, f: VariableElement) {
            require(t is MemberSelectTree && sym(t) == f)
            self(t.expression)
        }
        private fun expr(t: StatementTree) = (t as ExpressionStatementTree).expression
        private fun zero(t: Tree) = require(t is LiteralTree && t.value == 0)
        private fun nil(t: Tree) = require(t is LiteralTree && t.kind == Tree.Kind.NULL_LITERAL)
        private fun not(t: Tree): Tree {
            require(t is UnaryTree && t.kind == Tree.Kind.LOGICAL_COMPLEMENT)
            return t.expression
        }
        private fun binary(t: Tree, op: Tree.Kind): BinaryTree {
            require(t is BinaryTree && t.kind == op)
            return t
        }
        private fun branch(t: StatementTree): Pair<Tree, StatementTree> {
            require(t is IfTree && t.elseStatement == null)
            return (t.condition as ParenthesizedTree).expression to (t.thenStatement as BlockTree).statements.single()
        }
        private fun call(t: Tree, parent: TypeElement, name: String, result: String,
                         vararg args: String, static: Boolean = false): MethodInvocationTree {
            require(t is MethodInvocationTree && t.typeArguments.isEmpty() && t.arguments.size == args.size &&
                t.methodSelect is MemberSelectTree)
            val method = sym(t) as ExecutableElement
            require(method.enclosingElement == parent && text(method) == name && method.returnType.toString() == spell(result) &&
                descriptor(method) == args.map(::spell) && !method.isVarArgs && (Modifier.STATIC in method.modifiers) == static)
            return t
        }
        private fun receiver(t: MethodInvocationTree) = (t.methodSelect as MemberSelectTree).expression
        private fun base(m: MethodTree, parent: TypeElement, arity: Int): List<ExpressionTree> {
            val call = expr(m.body.statements.first()) as MethodInvocationTree
            val ctor = sym(call) as ExecutableElement
            require(call.methodSelect.toString() == "super" && call.typeArguments.isEmpty() && call.arguments.size == arity &&
                ctor.kind == ElementKind.CONSTRUCTOR && ctor.enclosingElement == parent && ctor.parameters.size == arity && !ctor.isVarArgs)
            return call.arguments
        }
        fun extension() {
            imports(api)
            direct(c.implementsClause.single(), native(api))
            require(fields.isEmpty() && methods.size == 2)
            val functions = methods.map { sym(it) as ExecutableElement }
            setter = functions.single { it.returnType.toString() == "void" && descriptor(it) == listOf("int") }
            ratio = functions.single { it.returnType.toString() == "double" && descriptor(it).isEmpty() }
            require(functions.none { f -> native(api).enclosedElements.any { it.simpleName == f.simpleName } })
            trace.addAll(listOf("extension", text(setter), text(ratio)))
        }
        private fun namespace(n: Tree) {
            if (!old) {
                require(n is LiteralTree && n.value == id)
                return
            }
            require(n is MemberSelectTree)
            val cls = native(producer.name)
            direct(n.expression, cls)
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

        fun provider() {
            val required = listOf(view.qualifiedName.toString(), supplier, token, key, api)
            imports(*(if (old) required + producer.name else required).toTypedArray())
            applied(c.extendsClause, view)
            require(c.implementsClause.isEmpty() && methods.size == 1)
            val f = fields.single()
            identity = sym(f) as VariableElement
            require(identity.modifiers == fixed && f.modifiers.annotations.isEmpty())
            type(f.type, key)
            val create = f.initializer as NewClassTree
            val ctor = sym(create) as ExecutableElement
            require(create.classBody == null && create.enclosingExpression == null && create.typeArguments.isEmpty() &&
                ctor.enclosingElement == native(key) && descriptor(ctor) == listOf(string, string))
            type(create.identifier, key)
            namespace(create.arguments.first())
            val path = (create.arguments[1] as LiteralTree).value as String
            require(path.split('/').all { Regex("[a-z0-9_.-]+").matches(it) && it != "." && it != ".." })
            val m = constructors.single()
            applied(m.parameters.single().type, native(supplier))
            require(m.body.statements.size == 1)
            val args = base(m, view, 2)
            direct(args[1], sym(m.parameters.single()))
            fun tokenValue(t: Tree) {
                require(t is MemberSelectTree && t.identifier.contentEquals(member))
                direct(t.expression, native(token))
                val entry = sym(t) as VariableElement
                require(entry.enclosingElement == native(token) &&
                    entry.modifiers == (if (old) fixed - Modifier.FINAL else fixed) &&
                    task.types.isSameType(entry.asType(), task.types.getDeclaredType(native(capability), native(api).asType())))
            }
            if (old) {
                tokenValue(args[0])
                val access = token.substringAfterLast('.') + "." + member
                change(args[0], access, access + ".isRegistered() ? " + access + " : null")
            } else {
                val guard = args[0] as ConditionalExpressionTree
                tokenValue(receiver(call(guard.condition, native(capability), "isRegistered", "boolean")))
                tokenValue(guard.trueExpression)
                nil(guard.falseExpression)
            }
            trace.addAll(listOf("registration-time snapshot", text(identity), id + ":" + path))
        }

        private fun implementation(stock: Boolean) {
            direct(c.implementsClause.single(), contract)
            val slots = mutableListOf(setter, ratio)
            if (!stock) {
                val functions = native(api).enclosedElements.filterIsInstance<ExecutableElement>()
                require(functions.map(::text).toSet() == setOf("receiveEnergy", "extractEnergy",
                    "canReceive", "canExtract", "getEnergyStored", "getMaxEnergyStored"))
                slots.addAll(functions)
            }
            require(methods.size == slots.size + 1 && constructors.size == 1)
            for (member in slots) {
                val m = methods.single { t ->
                    t.returnType != null && task.elements.overrides(sym(t) as ExecutableElement, member, cls)
                }
                val e = sym(m) as ExecutableElement
                require(descriptor(e) == descriptor(member) && e.returnType.toString() == member.returnType.toString())
                require(overrides.put(text(member), m) == null)
            }
            val fraction = binary(returned(text(ratio)), Tree.Kind.DIVIDE)
            fun operand(t: Tree, name: String) {
                require(t is TypeCastTree && t.type.toString() == "double")
                getter(t.expression, name)
            }
            operand(fraction.leftOperand, "getEnergyStored")
            operand(fraction.rightOperand, "getMaxEnergyStored")
        }
        private fun returned(name: String) =
            (overrides.getValue(name).body.statements.single() as ReturnTree).expression
        private fun getter(t: Tree, name: String) {
            val parent = if (c.extendsClause == null) cls else native(standard)
            self(receiver(call(t, parent, name, if (name.startsWith("can")) "boolean" else "int")))
        }
        private fun write(t: StatementTree): Tree {
            val call = call(expr(t), cls, text(setter), "void", "int")
            self(receiver(call))
            return call.arguments.single()
        }
        private fun clamp(t: Tree) {
            val bound = call(t, native(math), "clamp", "int", "int", "int", "int", static = true)
            type(receiver(bound), math)
            direct(bound.arguments[0], sym(overrides.getValue(text(setter)).parameters.single()))
            zero(bound.arguments[1])
            getter(bound.arguments[2], "getMaxEnergyStored")
        }
        fun stockCell() {
            imports(contract.qualifiedName.toString(), standard, math)
            direct(c.extendsClause, native(standard))
            require(fields.isEmpty())
            implementation(true)
            val m = constructors.single()
            require(descriptor(sym(m) as ExecutableElement) == List(4) { "int" } && m.body.statements.size == 1)
            base(m, native(standard), 4).forEachIndexed { i, t -> direct(t, sym(m.parameters[i])) }
            val assignment = expr(overrides.getValue(text(setter)).body.statements.single()) as AssignmentTree
            val value = native(standard).enclosedElements.filterIsInstance<VariableElement>().single { text(it) == "energy" }
            require(value.modifiers == setOf(Modifier.PROTECTED) && value.asType().toString() == "int")
            field(assignment.variable, value)
            clamp(assignment.expression)
            trace.add("native energy field")
        }

        private fun tagField(t: Tree) {
            val access = receiver(call(t, native(key), "toString", string))
            require(access is MemberSelectTree && sym(access) == identity)
            direct(access.expression, handle)
        }
        private fun tagKind(t: Tree) {
            require(t is MemberSelectTree && t.identifier.contentEquals(if (inventory) "TAG_COMPOUND" else "TAG_INT"))
            val cls = if (old) native(spell(tag) + ".NBT") else native(tag)
            val integer = sym(t) as VariableElement
            require(integer.enclosingElement == cls && integer.modifiers == fixed &&
                (integer.constantValue as Number).toInt() == (if (inventory) 10 else 3))
            if (old) {
                val nbt = t.expression as MemberSelectTree
                require(sym(nbt) == cls)
                direct(nbt.expression, native(tag))
                change(nbt, "Constants.NBT", "Tag")
            } else direct(t.expression, cls)
        }
        private fun tagLocal(statement: StatementTree, create: Boolean): VariableElement {
            val local = statement as VariableTree
            val method = if (create) "getOrCreateTag" else "getTag"
            field(receiver(call(local.initializer, native(stack), method, compound)), stackField)
            return this.local(local, compound)
        }
        private lateinit var stackField: VariableElement
        private lateinit var capacity: VariableElement
        private lateinit var incoming: VariableElement
        private lateinit var outgoing: VariableElement
        /** Only the explicit stack-backed get/serialize/deserialize/change protocol.
         * In particular the argument to deserialize is intentionally ignored, the
         * first read can reload an externally changed tag, and serialize returns null.
         */
        fun inventoryCell() {
            imports(stack, compound, tag, handler)
            val parent = native(handler)
            direct(c.extendsClause, parent)
            require(c.implementsClause.isEmpty() && fields.size == 2 && methods.size == 5)
            val slot = fields.single { sym(it).asType().toString() == spell(stack) }
            val state = fields.single { sym(it).asType().toString() == "boolean" }
            stackField = sym(slot) as VariableElement
            val ready = sym(state) as VariableElement
            require(fields.all { it.modifiers.annotations.isEmpty() } && slot.initializer == null &&
                stackField.modifiers == setOf(Modifier.PRIVATE, Modifier.FINAL) &&
                ready.modifiers == setOf(Modifier.PRIVATE) && (state.initializer as LiteralTree).value == false)
            type(slot.type, stack)

            fun overrideOf(name: String, result: String, vararg args: String): MethodTree {
                val original = parent.enclosedElements.filterIsInstance<ExecutableElement>().single {
                    text(it) == name && descriptor(it) == args.map(::spell) && it.returnType.toString() == spell(result)
                }
                return methods.single { m ->
                    val e = sym(m) as ExecutableElement
                    m.returnType != null && task.elements.overrides(e, original, cls) &&
                        descriptor(e) == descriptor(original) && e.returnType.toString() == original.returnType.toString()
                }
            }
            val read = overrideOf("getStackInSlot", stack, "int")
            val write = overrideOf("serializeNBT", compound)
            val load = overrideOf("deserializeNBT", "void", compound)
            val changed = overrideOf("onContentsChanged", "void", "int")
            type(read.returnType, stack)
            type(write.returnType, compound)
            type(load.parameters.single().type, compound)
            fun fromBase(t: Tree, name: String, result: String, vararg args: String): List<ExpressionTree> {
                val invoke = call(t, parent, name, result, *args)
                val base = receiver(invoke)
                require(base is IdentifierTree && base.name.contentEquals("super") &&
                    task.types.isSameType(trees.getTypeMirror(path(base)), parent.asType()))
                return invoke.arguments
            }
            fun reload(t: StatementTree) {
                val invoke = call(expr(t), cls, "deserializeNBT", "void", compound)
                self(receiver(invoke))
                nil(invoke.arguments.single())
            }
            fun save(t: StatementTree) = self(receiver(call(expr(t), cls, "serializeNBT", compound)))

            val ctor = constructors.single()
            val init = ctor.body.statements
            require(init.size == 4 && descriptor(sym(ctor) as ExecutableElement) == listOf(spell(stack), "int"))
            type(ctor.parameters[0].type, stack)
            direct(base(ctor, parent, 1).single(), sym(ctor.parameters[1]))
            val bind = expr(init[1]) as AssignmentTree
            field(bind.variable, stackField)
            direct(bind.expression, sym(ctor.parameters[0]))
            val sourceTag = tagLocal(init[2], true)
            val existing = init[3] as IfTree
            val test = call((existing.condition as ParenthesizedTree).expression,
                native(compound), "contains", "boolean", string, "int")
            direct(receiver(test), sourceTag)
            tagField(test.arguments[0])
            tagKind(test.arguments[1])
            reload((existing.thenStatement as BlockTree).statements.single())
            save((existing.elseStatement as BlockTree).statements.single())

            val get = read.body.statements
            require(get.size == 2)
            val (condition, firstRead) = branch(get[0])
            field(not(condition), ready)
            reload(firstRead)
            direct(fromBase((get[1] as ReturnTree).expression, "getStackInSlot", stack, "int").single(),
                sym(read.parameters.single()))

            val serialize = write.body.statements
            require(serialize.size == 3)
            val out = tagLocal(serialize[0], true)
            val wire = if (old) "net.minecraft.nbt.INBT" else tag
            val put = call(expr(serialize[1]), native(compound), "put", wire, string, wire)
            direct(receiver(put), out)
            tagField(put.arguments[0])
            fromBase(put.arguments[1], "serializeNBT", compound)
            nil((serialize[2] as ReturnTree).expression)

            val deserialize = load.body.statements
            require(deserialize.size == 3)
            val stored = tagLocal(deserialize[0], true)
            val payload = fromBase(expr(deserialize[1]), "deserializeNBT", "void", compound).single()
            val mounted = call(payload, native(compound), "getCompound", compound, string)
            direct(receiver(mounted), stored)
            tagField(mounted.arguments.single())
            val set = expr(deserialize[2]) as AssignmentTree
            field(set.variable, ready)
            require((set.expression as LiteralTree).value == true)
            save(changed.body.statements.single())
            trace.addAll(listOf("stack-compound", text(identity), text(stackField), text(ready)))
        }

        private fun initialize() {
            val init = constructors.single()
            require(descriptor(sym(init) as ExecutableElement) == listOf(spell(stack), "int", "int", "int", "int"))
            type(init.parameters[0].type, stack)
            val body = init.body.statements
            require(body.size == 7)
            base(init, native("java.lang.Object"), 0)
            val assigned = (1..4).map { n ->
                val assignment = expr(body[n]) as AssignmentTree
                val f = sym(assignment.variable) as VariableElement
                field(assignment.variable, f)
                direct(assignment.expression, sym(init.parameters[n - 1]))
                require(f.enclosingElement == cls && f.asType().toString() == (if (n == 1) spell(stack) else "int"))
                require(f.modifiers == if (n == 1) setOf(Modifier.PRIVATE, Modifier.FINAL) else setOf(Modifier.PROTECTED))
                f
            }
            require(fields.size == 4 && fields.map(::sym).toSet() == assigned.toSet() &&
                fields.all { it.initializer == null && it.modifiers.annotations.isEmpty() })
            stackField = assigned[0]
            capacity = assigned[1]
            incoming = assigned[2]
            outgoing = assigned[3]
            type(fields.single { sym(it) == stackField }.type, stack)
            val nbt = tagLocal(body[5], false)
            val (condition, action) = branch(body[6])
            val either = binary(condition, Tree.Kind.CONDITIONAL_OR)
            val absent = binary(either.leftOperand, Tree.Kind.EQUAL_TO)
            direct(absent.leftOperand, nbt)
            nil(absent.rightOperand)
            val test = call(not(either.rightOperand), native(compound), "contains", "boolean", string, "int")
            direct(receiver(test), nbt)
            tagField(test.arguments[0])
            tagKind(test.arguments[1])
            direct(write(action), sym(init.parameters[4]))
            trace.addAll(assigned.map(::text))
        }

        private fun stored() {
            val read = overrides.getValue("getEnergyStored").body.statements
            require(read.size == 2)
            val source = tagLocal(read[0], false)
            val check = (read[1] as ReturnTree).expression as ConditionalExpressionTree
            val present = binary(check.condition, Tree.Kind.NOT_EQUAL_TO)
            direct(present.leftOperand, source)
            nil(present.rightOperand)
            val get = call(check.trueExpression, native(compound), "getInt", "int", string)
            direct(receiver(get), source)
            tagField(get.arguments.single())
            zero(check.falseExpression)
            val write = overrides.getValue(text(setter)).body.statements
            require(write.size == 2)
            val destination = tagLocal(write[0], true)
            val put = call(expr(write[1]), native(compound), "putInt", "void", string, "int")
            direct(receiver(put), destination)
            tagField(put.arguments.first())
            clamp(put.arguments.last())
        }
        private fun minimum(t: Tree): List<ExpressionTree> {
            val math = native("java.lang.Math")
            val min = call(t, math, "min", "int", "int", "int", static = true)
            direct(receiver(min), math)
            return min.arguments
        }
        private fun transfer(receive: Boolean) {
            val bound = if (receive) incoming else outgoing
            val enabled = if (receive) "canReceive" else "canExtract"
            val positive = binary(returned(enabled), Tree.Kind.GREATER_THAN)
            field(positive.leftOperand, bound)
            zero(positive.rightOperand)
            val m = overrides.getValue(if (receive) "receiveEnergy" else "extractEnergy")
            val requested = sym(m.parameters.first())
            val simulate = sym(m.parameters.last())
            val body = m.body.statements
            require(body.size == 4)
            val (condition, failure) = branch(body[0])
            val either = binary(condition, Tree.Kind.CONDITIONAL_OR)
            getter(not(either.leftOperand), enabled)
            val empty = binary(either.rightOperand, Tree.Kind.LESS_THAN_EQUAL)
            direct(empty.leftOperand, requested)
            zero(empty.rightOperand)
            zero((failure as ReturnTree).expression)
            val limit = body[1] as VariableTree
            val amount = local(limit, "int")
            val outer = minimum(limit.initializer)
            direct(outer.first(), requested)
            val inner = minimum(outer.last())
            field(inner.last(), bound)
            if (receive) {
                val space = binary(inner.first(), Tree.Kind.MINUS)
                getter(space.leftOperand, "getMaxEnergyStored")
                getter(space.rightOperand, "getEnergyStored")
            } else getter(inner.first(), "getEnergyStored")
            val (commit, action) = branch(body[2])
            direct(not(commit), simulate)
            val update = binary(write(action), if (receive) Tree.Kind.PLUS else Tree.Kind.MINUS)
            getter(update.leftOperand, "getEnergyStored")
            direct(update.rightOperand, amount)
            direct((body.last() as ReturnTree).expression, amount)
        }
        fun cell() {
            imports(contract.qualifiedName.toString(), stack, math, compound, tag)
            require(c.extendsClause == null)
            implementation(false)
            initialize()
            field(returned("getMaxEnergyStored"), capacity)
            stored()
            transfer(true)
            transfer(false)
            trace.addAll(listOf("stack-int", text(identity)))
        }
    }
}
