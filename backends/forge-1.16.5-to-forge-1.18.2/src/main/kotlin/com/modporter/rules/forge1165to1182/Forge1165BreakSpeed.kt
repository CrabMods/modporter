package com.modporter.rules.forge1165to1182

import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.Trees
import javax.lang.model.element.*
import javax.lang.model.type.TypeKind

/**
 * One standard Forge break-speed subscriber. The map reader, declaration and
 * configuration reload are already checked in this same javac task. Preserve
 * each original expression and only replace proven names and a compile-time
 * annotation constant. No synthesized speed formula or event bus.
 */
internal class Forge1165BreakSpeed(
    private val task: JavacTask,
    private val trees: Trees,
    private val unit: CompilationUnitTree,
    private val owner: TypeElement,
    private val definitions: Forge1165ConfigSlotDefinitions,
    private val reader: TypeElement,
    private val producer: Forge1165AnnotationOwner,
    private val id: String,
    private val old: Boolean,
) {
    companion object {
        const val profile = "forge-native-java-break-speed-v1"
        const val subscribe = "net.minecraftforge.eventbus.api.SubscribeEvent"
        private const val parent = "net.minecraftforge.event.entity.player.PlayerEvent"
        private const val mod = "net.minecraftforge.fml.common.Mod"
        private const val fluid = "net.minecraft.tags.FluidTags"
        private val aliases = Forge1165EquippedState.aliases + mapOf(
            Forge1165ConfigSlotLoadout.oldPlayer to Forge1165ConfigSlotLoadout.newPlayer,
            "net.minecraft.inventory.EquipmentSlotType" to "net.minecraft.world.entity.EquipmentSlot",
        )
    }

    private val public = setOf(Modifier.PUBLIC)
    private val exposed = public + Modifier.STATIC
    private val fixed = exposed + Modifier.FINAL
    private val event = native(parent + ".BreakSpeed")
    private val player = native(if (old) Forge1165ConfigSlotLoadout.oldPlayer else Forge1165ConfigSlotLoadout.newPlayer)
    private val entity = native(if (old) "net.minecraft.entity.Entity" else "net.minecraft.world.entity.Entity")
    private val slot = native(if (old) "net.minecraft.inventory.EquipmentSlotType" else "net.minecraft.world.entity.EquipmentSlot")
    private val item = native(if (old) "net.minecraft.item.ItemStack" else "net.minecraft.world.item.ItemStack")
    private val levels = native(if (old) Forge1165EquippedState.oldHelper else Forge1165EquippedState.newHelper)
    private val names = native(levels.qualifiedName.toString().substringBeforeLast('.') + ".Enchantments")
    private val value = native("net.minecraftforge.common.ForgeConfigSpec.ConfigValue")
    private val trace = mutableListOf("block-speed:" + owner.qualifiedName + ":" + id)
    private val edits = mutableMapOf<Int, Pair<Int, String>>()
    private lateinit var code: String
    private lateinit var root: Element
    private lateinit var section: Element
    private fun native(key: String) = requireNotNull(task.elements.getTypeElement(key)).also {
        require(trees.getPath(it) == null && Modifier.PUBLIC in it.modifiers)
    }
    private fun path(n: Tree) = requireNotNull(TreePath.getPath(unit, n))
    private fun sym(n: Tree) = requireNotNull(trees.getElement(path(n)))
    private fun kind(n: Tree, which: TypeKind) = require(trees.getTypeMirror(path(n)).kind == which)
    private fun exact(n: Tree, e: Element) = require(n is IdentifierTree && sym(n) == e)
    private fun text(n: Tree, from: String, to: String) {
        val left = trees.sourcePositions.getStartPosition(unit, n).toInt()
        val right = trees.sourcePositions.getEndPosition(unit, n).toInt()
        require(left >= 0 && right > left && code.substring(left, right) == from)
        if (from != to) require(edits.put(left, right to to) == null)
    }
    private fun type(n: Tree, expected: TypeElement) {
        exact(n, expected)
        val alias = aliases[expected.qualifiedName.toString()]
        if (old && alias != null) text(n, expected.simpleName.toString(), alias.substringAfterLast('.'))
    }
    private fun constant(n: Tree, cls: TypeElement, name: String, enum: Boolean = false) {
        require(n is MemberSelectTree)
        type(n.expression, cls)
        val member = sym(n)
        require(member.enclosingElement == cls && member.modifiers == fixed &&
            member.kind == (if (enum) ElementKind.ENUM_CONSTANT else ElementKind.FIELD) &&
            member.simpleName.contentEquals(name)) { "Expected the native constant " + cls.qualifiedName + "." + name }
    }
    private fun call(n: Tree, cls: TypeElement, name: String, count: Int, static: Boolean = false): MethodInvocationTree {
        require(n is MethodInvocationTree && n.typeArguments.isEmpty() && n.arguments.size == count)
        val member = sym(n) as ExecutableElement
        require(member.enclosingElement == cls && member.simpleName.contentEquals(name) &&
            member.parameters.size == count && Modifier.PUBLIC in member.modifiers && !member.isVarArgs &&
            (Modifier.STATIC in member.modifiers) == static && trees.getPath(member) == null) {
            "Expected the native method " + cls.qualifiedName + "." + name
        }
        return n
    }
    private fun receiver(n: MethodInvocationTree) = (n.methodSelect as MemberSelectTree).expression
    private fun annotation(c: ClassTree) {
        val ann = c.modifiers.annotations.single()
        val role = ann.annotationType as MemberSelectTree
        exact(role.expression, native(mod))
        require(sym(role) == native(mod + ".EventBusSubscriber"))
        require(ann.arguments.size == 1) { "An explicit bus or side selection is outside this subscriber proof" }
        val setting = ann.arguments.single() as AssignmentTree
        require(sym(setting.variable).enclosingElement == sym(role) && setting.variable.toString() == "modid")
        val v = setting.expression
        if (old) {
            val original = native(producer.name)
            require(original.kind == ElementKind.CLASS && original.enclosingElement.kind == ElementKind.PACKAGE &&
                original.superclass.toString() == "java.lang.Object" && original.interfaces.isEmpty())
            val marker = original.annotationMirrors.single { it.annotationType.asElement() == native(mod) }
            val entry = marker.elementValues.entries.single()
            require(entry.key.simpleName.contentEquals("value") && entry.value.value == id)
            require(v is MemberSelectTree) { "Expected an annotation constant from the compiled legacy owner" }
            exact(v.expression, original)
            val field = sym(v) as VariableElement
            require(field.enclosingElement == original && field.modifiers == fixed &&
                field.kind == ElementKind.FIELD && field.asType().toString() == "java.lang.String" &&
                field.constantValue == id) { "The old subscriber must refer directly to its owner's constant ID" }
            text(v, original.simpleName.toString() + "." + field.simpleName, "\"" + id + "\"")
        } else {
            require(v is LiteralTree && v.value == id)
        }
        val expected = (if (old) aliases.keys else aliases.values).toSet() +
            setOf(parent, subscribe, mod, fluid, definitions.owner.qualifiedName.toString(),
                reader.qualifiedName.toString()) + if (old) setOf(producer.name) else emptySet()
        require(unit.imports.map { it.qualifiedIdentifier.toString() }.toSet() == expected)
        if (old) for (imp in unit.imports) {
            val name = imp.qualifiedIdentifier.toString()
            if (name == producer.name) {
                // No legacy owner reference is needed at run time. Do not eat a trailing comment.
                val start = trees.sourcePositions.getStartPosition(unit, imp).toInt()
                val end = trees.sourcePositions.getEndPosition(unit, imp).toInt()
                require(code.substring(start, end) == "import " + name + ";")
                val width = when {
                    code.startsWith("\r\n", end) -> 2
                    code.startsWith("\n", end) -> 1
                    else -> 0
                }
                require(edits.put(start, (end + width) to "") == null)
            } else aliases[name]?.let { text(imp.qualifiedIdentifier, name, it) }
        }
    }
    private fun local(n: StatementTree, cls: TypeElement? = null, primitive: TypeKind? = null): Pair<Element, Tree> {
        require(n is VariableTree && n.modifiers.annotations.isEmpty())
        val e = sym(n)
        require(e.kind == ElementKind.LOCAL_VARIABLE && e.modifiers.all { it == Modifier.FINAL })
        if (cls != null) {
            type(n.type, cls)
            require(task.types.isSameType(e.asType(), cls.asType()))
        } else require(e.asType().kind == primitive && n.type is PrimitiveTypeTree)
        return e to requireNotNull(n.initializer)
    }
    private fun binary(t: Tree, op: Tree.Kind): BinaryTree {
        require(t is BinaryTree && t.kind == op)
        return t
    }
    private fun literal(t: Tree, expected: Any) = require(t is LiteralTree && t.value == expected)
    private fun condition(line: StatementTree, inverse: Boolean, otherwise: Boolean = false): Tree {
        require(line is IfTree && (line.elseStatement != null) == otherwise)
        val c = (line.condition as ParenthesizedTree).expression
        if (!inverse) return c
        require(c is UnaryTree && c.kind == Tree.Kind.LOGICAL_COMPLEMENT)
        return c.expression
    }
    private fun body(line: StatementTree, otherwise: Boolean = false): List<StatementTree> {
        require(line is IfTree)
        return ((if (otherwise) line.elseStatement else line.thenStatement) as BlockTree).statements
    }
    private fun multiplier(line: StatementTree, factor: Element): Tree {
        val change = (line as ExpressionStatementTree).expression as CompoundAssignmentTree
        require(change.kind == Tree.Kind.MULTIPLY_ASSIGNMENT)
        exact(change.variable, factor)
        kind(change, TypeKind.FLOAT)
        return change.expression
    }
    private fun flag(t: Tree) {
        val read = call(t, value, "get", 0)
        val attr = receiver(read) as MemberSelectTree
        val location = attr.expression as MemberSelectTree
        exact(location.expression, definitions.owner)
        root = sym(location)
        definitions.eventFlag(root, sym(attr))
        trace.add("flag:" + root.simpleName + ":" + sym(attr).simpleName)
    }
    private fun number(t: Tree, first: Boolean): Element {
        val read = call(t, value, "get", 0)
        val attr = receiver(read) as MemberSelectTree
        val part = attr.expression as MemberSelectTree
        val location = part.expression as MemberSelectTree
        exact(location.expression, definitions.owner)
        require(sym(location) == root)
        if (first) section = sym(part) else require(sym(part) == section)
        definitions.eventDouble(root, section, sym(attr))
        trace.add("number:" + section.simpleName + ":" + sym(attr).simpleName)
        return sym(attr)
    }
    private fun water(lines: List<StatementTree>, playerLocal: Element, factor: Element) {
        require(lines.size == 4)
        val (head, init) = local(lines[0], item)
        val query = call(init, player, "getItemBySlot", 1)
        exact(receiver(query), playerLocal)
        constant(query.arguments.single(), slot, "HEAD", true)
        val (level, amount) = local(lines[1], primitive = TypeKind.INT)
        val get = call(amount, levels, "getItemEnchantmentLevel", 2, true)
        type(receiver(get), levels)
        constant(get.arguments[0], names, "AQUA_AFFINITY")
        exact(get.arguments[1], head)
        val a = number(multiplier(lines[2], factor), true)
        val high = binary(condition(lines[3], false, true), Tree.Kind.GREATER_THAN)
        exact(high.leftOperand, level)
        literal(high.rightOperand, 0)
        val product = binary(multiplier(body(lines[3]).single(), factor), Tree.Kind.MULTIPLY)
        kind(product, TypeKind.DOUBLE)
        val b = number(product.leftOperand, false)
        require(a != b) { "The base and per-level settings must be distinct" }
        exact(product.rightOperand, level)
        literal(multiplier(body(lines[3], true).single(), factor), 5.0f)
    }
    private fun effects(lines: List<StatementTree>, playerLocal: Element, input: Element) {
        require(lines.size == 4)
        val (factor, start) = local(lines[0], primitive = TypeKind.FLOAT)
        val initial = binary(start, Tree.Kind.PLUS)
        kind(start, TypeKind.FLOAT)
        literal(initial.leftOperand, 1.0f)
        val cast = initial.rightOperand as TypeCastTree
        require(cast.type is PrimitiveTypeTree)
        kind(cast, TypeKind.FLOAT)
        val sum = cast.expression as MethodInvocationTree
        val m = sym(sum) as ExecutableElement
        require(m.enclosingElement == reader && m.modifiers == exposed && m.returnType.kind == TypeKind.DOUBLE &&
            sum.typeArguments.isEmpty() && task.types.isSameType(m.parameters.single().asType(), player.asType()))
        exact(receiver(sum), reader)
        exact(sum.arguments.single(), playerLocal)
        trace.add("total:" + reader.qualifiedName + "#" + m.simpleName)
        val submerged = call(condition(lines[1], false), entity, "isEyeInFluid", 1)
        exact(receiver(submerged), playerLocal)
        constant(submerged.arguments.single(), native(fluid), "WATER")
        water(body(lines[1]), playerLocal, factor)
        val standing = call(condition(lines[2], true), entity, "isOnGround", 0)
        exact(receiver(standing), playerLocal)
        literal(multiplier(body(lines[2]).single(), factor), 5.0f)
        val write = call((lines[3] as ExpressionStatementTree).expression, event, "setNewSpeed", 1)
        exact(receiver(write), input)
        val output = binary(write.arguments.single(), Tree.Kind.MULTIPLY)
        kind(output, TypeKind.FLOAT)
        exact(receiver(call(output.leftOperand, event, "getNewSpeed", 0)), input)
        exact(output.rightOperand, factor)
    }
    private fun consume(method: MethodTree) {
        val e = sym(method) as ExecutableElement
        require(e.kind == ElementKind.METHOD && e.modifiers == exposed && e.returnType.kind == TypeKind.VOID &&
            !e.isVarArgs && method.typeParameters.isEmpty() && method.throws.isEmpty() && method.receiverParameter == null)
        val mark = method.modifiers.annotations.single()
        exact(mark.annotationType, native(subscribe))
        require(mark.arguments.isEmpty()) { "Requires the default subscribed priority and cancellation behavior" }
        val parameter = method.parameters.single()
        val input = sym(parameter)
        require(parameter.modifiers.annotations.isEmpty() && task.types.isSameType(input.asType(), event.asType()))
        val argument = parameter.type as MemberSelectTree
        type(argument.expression, native(parent))
        require(sym(argument) == event)
        trace.add("callback:" + e.simpleName)
        val rows = method.body.statements
        require(rows.size == 3)
        flag(condition(rows[0], true))
        require((body(rows[0]).single() as ReturnTree).expression == null)
        val (here, init) = local(rows[1], player)
        exact(receiver(call(init, native(parent), "getPlayer", 0)), input)
        exact(receiver(call(condition(rows[2], false), entity, "isInWater", 0)), here)
        effects(body(rows[2]), here, input)
    }
    fun bind(source: String): Pair<String, List<String>> {
        code = source
        val c = unit.typeDecls.single() as ClassTree
        require(c.kind == Tree.Kind.CLASS && c.extendsClause == null && c.implementsClause.isEmpty() &&
            owner.modifiers in setOf(public, public + Modifier.FINAL) && c.typeParameters.isEmpty() &&
            c.members.size == 2 && c.members.all { it is MethodTree })
        annotation(c)
        val methods = c.members.filterIsInstance<MethodTree>()
        val ctor = methods.single { it.returnType == null }
        require(trees.sourcePositions.getEndPosition(unit, ctor) == -1L)
        consume(methods.single { it !== ctor })
        var end = code.length
        var result = source
        for ((left, edit) in edits.toSortedMap(compareByDescending { it })) {
            val (right, replacement) = edit
            require(right <= end)
            result = result.replaceRange(left, right, replacement)
            end = left
        }
        require(old == edits.isNotEmpty())
        return result to trace
    }
}
