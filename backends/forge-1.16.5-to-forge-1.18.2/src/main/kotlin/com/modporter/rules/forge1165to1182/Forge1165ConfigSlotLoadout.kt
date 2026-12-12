package com.modporter.rules.forge1165to1182

import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.Trees
import javax.lang.model.element.*
import javax.lang.model.type.ArrayType
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind

/**
 * An equipment read is not a sum over the armor list. The enum also includes
 * both hands, in a specific order. Keep every virtual read, the independent
 * nullable lookups and the exact left fold. In particular never invent a
 * record's mask test or group equal terms. Resolve every method on both APIs.
 */
internal class Forge1165ConfigSlotLoadout(
    private val task: JavacTask, private val trees: Trees,
    private val u: CompilationUnitTree, private val owner: TypeElement,
    private val index: TypeElement, private val records: Set<TypeElement>,
    private val definitions: Forge1165ConfigSlotDefinitions, private val old: Boolean,
) {
    companion object {
        const val profile = "forge-native-java-config-slot-loadout-v1"
        const val oldPlayer = "net.minecraft.entity.player.PlayerEntity"
        const val newPlayer = "net.minecraft.world.entity.player.Player"
        private const val oldSlot = "net.minecraft.inventory.EquipmentSlotType"
        private const val newSlot = "net.minecraft.world.entity.EquipmentSlot"
        private const val oldStack = "net.minecraft.item.ItemStack"
        private const val newStack = "net.minecraft.world.item.ItemStack"
        private val order = listOf("MAINHAND", "OFFHAND", "FEET", "LEGS", "CHEST", "HEAD")
    }

    private val api = mapOf(oldPlayer to newPlayer, oldSlot to newSlot, oldStack to newStack)
    private val player = external(if (old) oldPlayer else newPlayer)
    private val slot = external(if (old) oldSlot else newSlot)
    private val stack = external(if (old) oldStack else newStack)
    private val edits = sortedMapOf<Int, Pair<Int, String>>()
    private val roles = mutableListOf<String>()
    private val imported = mutableSetOf(index)
    private val projections = linkedSetOf<ExecutableElement>()
    private val totals = linkedSetOf<ExecutableElement>()
    private val heads = linkedMapOf<TypeKind, ExecutableElement>()
    private val plain = setOf(Modifier.PUBLIC, Modifier.STATIC)
    private val fixed = setOf(Modifier.PUBLIC, Modifier.FINAL)

    private fun external(name: String) =
        requireNotNull(task.elements.getTypeElement(name)).also { require(trees.getPath(it) == null) }
    private fun sym(t: Tree): Element = requireNotNull(trees.getElement(requireNotNull(TreePath.getPath(u, t))))
    private fun ref(t: Tree): Element {
        require(t is IdentifierTree)
        return sym(t)
    }
    private fun label(e: Element) = e.enclosingElement.toString() + "#" + e.simpleName
    private fun edit(t: Tree, key: String, next: String) {
        if (!old || key == next) return
        val start = trees.sourcePositions.getStartPosition(u, t).toInt()
        val end = trees.sourcePositions.getEndPosition(u, t).toInt()
        require(start >= 0 && end > start && t.toString() == key &&
            u.sourceFile.getCharContent(true).subSequence(start, end).toString() == key)
        require(edits.put(start, end to next) == null)
    }
    private fun type(t: Tree, expected: TypeElement) {
        require(ref(t) == expected)
        if (old) api[expected.qualifiedName.toString()]?.let {
            edit(t, expected.simpleName.toString(), it.substringAfterLast('.'))
        }
    }
    private fun method(n: MethodInvocationTree, owner: TypeElement, name: String, static: Boolean): ExecutableElement {
        val m = sym(n) as ExecutableElement
        require(n.methodSelect is MemberSelectTree && n.typeArguments.isEmpty() && !m.isVarArgs &&
            m.enclosingElement == owner && m.simpleName.contentEquals(name) &&
            n.arguments.size == m.parameters.size && Modifier.PUBLIC in m.modifiers &&
            (Modifier.STATIC in m.modifiers) == static && trees.getPath(m) == null)
        return m
    }
    private fun receiver(n: MethodInvocationTree) = (n.methodSelect as MemberSelectTree).expression
    private fun zero(t: Tree) {
        require(t is LiteralTree && (t.value as Double).toRawBits() == 0L)
    }
    private fun nonnull(t: Tree, value: Element) {
        val e = t as BinaryTree
        require(e.kind == Tree.Kind.NOT_EQUAL_TO && ref(e.leftOperand) == value &&
            e.rightOperand.kind == Tree.Kind.NULL_LITERAL)
    }
    private fun field(t: Tree, value: Element, kind: TypeKind): Element {
        val read = t as MemberSelectTree
        val f = sym(read)
        require(ref(read.expression) == value && f.modifiers == fixed && f.asType().kind == kind &&
            f.kind == ElementKind.FIELD && f.enclosingElement in records &&
            (value.asType() as DeclaredType).asElement() == f.enclosingElement)
        return f
    }

    fun bind(code: String): Pair<String, List<String>> {
        val c = u.typeDecls.single() as ClassTree
        require(owner.modifiers == setOf(Modifier.PUBLIC) || owner.modifiers == setOf(Modifier.PUBLIC, Modifier.FINAL))
        require(c.typeParameters.isEmpty() && c.extendsClause == null && c.implementsClause.isEmpty())
        require(slot.kind == ElementKind.ENUM &&
            slot.enclosedElements.filter { it.kind == ElementKind.ENUM_CONSTANT }.map { it.simpleName.toString() } == order)
        var constructors = 0
        for (member in c.members) {
            val n = member as MethodTree
            val m = sym(n) as ExecutableElement
            if (m.kind == ElementKind.CONSTRUCTOR) {
                require(trees.sourcePositions.getEndPosition(u, n) == -1L)
                constructors++
                continue
            }
            require(m.modifiers == plain && m.typeParameters.isEmpty() && m.thrownTypes.isEmpty() &&
                !m.isVarArgs && n.receiverParameter == null && m.annotationMirrors.isEmpty())
            val param = m.parameters.single()
            require(param.annotationMirrors.isEmpty() && n.parameters.single().modifiers.annotations.isEmpty())
            val arg = (param.asType() as DeclaredType).asElement() as TypeElement
            type(n.parameters.single().type, arg)
            val body = requireNotNull(n.body).statements
            val kind = m.returnType.kind
            roles.add("method:" + m.simpleName + ":" + kind)
            when {
                arg == stack && kind == TypeKind.DOUBLE -> project(m, param, body)
                arg == player && kind == TypeKind.DOUBLE -> total(m, param, body)
                arg == player && (kind == TypeKind.INT || kind == TypeKind.BOOLEAN) -> head(kind, param, body)
                else -> error("Unsupported equipment contract")
            }
        }
        require(constructors == 1 && totals == projections && (totals.isNotEmpty() || heads.isNotEmpty()))
        require(heads.values.toSet().size <= 1)
        val allowed = imported.filter { it.enclosingElement != owner.enclosingElement }.map { it.qualifiedName.toString() }.toSet()
        require(u.imports.map { it.qualifiedIdentifier.toString() }.toSet() ==
            allowed + (if (old) api.keys else api.values))
        if (old) for (i in u.imports) {
            val t = i.qualifiedIdentifier
            val target = api[t.toString()] ?: continue
            edit(t, t.toString(), target)
        }
        var result = code
        var limit = code.length
        for ((start, span) in edits.entries.reversed()) {
            require(span.first <= limit)
            result = result.replaceRange(start, span.first, span.second)
            limit = start
        }
        return result to roles
    }

    private fun lookup(n: StatementTree, item: Element): Pair<Element, ExecutableElement> {
        val local = n as VariableTree
        val value = sym(local)
        val record = (value.asType() as DeclaredType).asElement() as TypeElement
        val read = local.initializer as MethodInvocationTree
        val op = sym(read) as ExecutableElement
        require(value.annotationMirrors.isEmpty() && value.kind == ElementKind.LOCAL_VARIABLE &&
            record in records && ref(local.type) == record)
        imported.add(record)
        require(ref(receiver(read)) == index && op.enclosingElement == index && op.modifiers == plain &&
            op.annotationMirrors.single().annotationType.toString() == "javax.annotation.Nullable" &&
            task.types.isSameType(op.returnType, record.asType()) && read.typeArguments.isEmpty() &&
            task.types.isSameType(op.parameters.single().asType(), stack.asType()) && ref(read.arguments.single()) == item)
        roles.add("lookup:" + label(op) + ":" + record.qualifiedName)
        return value to op
    }

    private fun readSlot(t: Tree, wearer: Element, iteration: Element?) {
        val call = t as MethodInvocationTree
        val reader = method(call, player, "getItemBySlot", false)
        require(ref(receiver(call)) == wearer &&
            task.types.isSameType(reader.parameters.single().asType(), slot.asType()) &&
            task.types.isSameType(reader.returnType, stack.asType()))
        val arg = call.arguments.single()
        if (iteration != null) require(ref(arg) == iteration)
        else {
            val head = arg as MemberSelectTree
            type(head.expression, slot)
            val value = sym(arg)
            require(value.kind == ElementKind.ENUM_CONSTANT && value.enclosingElement == slot &&
                value.simpleName.contentEquals("HEAD"))
        }
    }

    private fun head(kind: TypeKind, param: Element, body: List<StatementTree>) {
        require(body.size == if (kind == TypeKind.INT) 4 else 3)
        val item = body.first() as VariableTree
        type(item.type, stack)
        require(sym(item).annotationMirrors.isEmpty())
        readSlot(item.initializer, param, null)
        val (value, op) = lookup(body[1], sym(item))
        require(heads.put(kind, op) == null)
        val result = (body.last() as ReturnTree).expression
        if (kind == TypeKind.BOOLEAN) {
            nonnull(result, value)
            return
        }
        val local = body[2] as VariableTree
        val baseline = sym(local)
        require(baseline.asType().kind == TypeKind.INT && baseline.annotationMirrors.isEmpty())
        val source = local.initializer as MethodInvocationTree
        method(source, external("net.minecraftforge.common.ForgeConfigSpec.ConfigValue"), "get", false)
        val field = receiver(source) as MemberSelectTree
        val section = field.expression as MemberSelectTree
        val root = section.expression as MemberSelectTree
        require(ref(root.expression) == definitions.owner && source.arguments.isEmpty())
        imported.add(definitions.owner)
        definitions.integer(sym(root), sym(section), sym(field))
        val check = result as ConditionalExpressionTree
        nonnull(check.condition, value)
        require(ref(check.falseExpression) == baseline)
        val maximum = check.trueExpression as MethodInvocationTree
        val math = external("java.lang.Math")
        val operation = method(maximum, math, "max", true)
        require(ref(receiver(maximum)) == math && operation.parameters.size == 2 &&
            operation.parameters.all { it.asType().kind == TypeKind.INT } &&
            operation.returnType.kind == TypeKind.INT && ref(maximum.arguments.first()) == baseline)
        val size = this.field(maximum.arguments.last(), value, TypeKind.INT)
        roles.add("bound:" + listOf(sym(root), sym(section), sym(field), size).joinToString(":") { label(it) })
    }

    private fun project(m: ExecutableElement, param: Element, body: List<StatementTree>) {
        require(body.size == 2 && projections.add(m))
        val value = lookup(body.first(), param).first
        val check = (body.last() as ReturnTree).expression as ConditionalExpressionTree
        nonnull(check.condition, value)
        zero(check.falseExpression)
        val member = field(check.trueExpression, value, TypeKind.DOUBLE)
        roles.add("project:" + label(member))
    }

    private fun total(m: ExecutableElement, param: Element, body: List<StatementTree>) {
        require(body.size == 3)
        val init = body.first() as VariableTree
        val acc = sym(init)
        require(acc.asType().kind == TypeKind.DOUBLE && acc.annotationMirrors.isEmpty() &&
            ref((body.last() as ReturnTree).expression) == acc)
        zero(init.initializer)
        val loop = body[1] as EnhancedForLoopTree
        val variable = sym(loop.variable)
        type(loop.variable.type, slot)
        require(variable.annotationMirrors.isEmpty())
        val all = loop.expression as MethodInvocationTree
        val values = method(all, slot, "values", true)
        type(receiver(all), slot)
        require(all.arguments.isEmpty() && task.types.isSameType((values.returnType as ArrayType).componentType, slot.asType()))
        val line = (loop.statement as BlockTree).statements.single() as ExpressionStatementTree
        val add = line.expression as CompoundAssignmentTree
        require(add.kind == Tree.Kind.PLUS_ASSIGNMENT && ref(add.variable) == acc)
        val invoke = add.expression as MethodInvocationTree
        val bound = ref(invoke.methodSelect) as ExecutableElement
        require(invoke.typeArguments.isEmpty() && bound.enclosingElement == owner && totals.add(bound) &&
            bound.simpleName == m.simpleName && bound.returnType.kind == TypeKind.DOUBLE &&
            task.types.isSameType(bound.parameters.single().asType(), stack.asType()))
        readSlot(invoke.arguments.single(), param, variable)
        roles.add("ordered:" + label(bound))
    }
}
