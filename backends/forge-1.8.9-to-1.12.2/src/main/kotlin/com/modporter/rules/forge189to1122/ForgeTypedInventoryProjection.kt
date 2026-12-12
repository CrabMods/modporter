package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType

/** Cross only the non-null IInventory boundary. Storage and caller-visible ItemStack identities differ. */
internal class ForgeTypedInventoryProjection(
    private val scope: ForgeTypedRegistryFieldPlanner.Scope,
    private val text: String,
    private val target: Boolean,
    private val signed: Boolean,
    private val replace: (Tree, Tree, String, String) -> Unit,
) {
    companion object {
        const val plainProfile = "forge1122-typed-nullable-storage-v1"
        const val signedProfile = "forge1122-typed-nullable-storage-with-count-v1"
        private const val stack = "net.minecraft.item.ItemStack"
        private const val api = "net.minecraft.inventory.IInventory"
        private const val empty = "$stack.EMPTY"
        private const val local = "modporter\$slotValue"
        private const val get = "getStackInSlot"
        private const val put = "setInventorySlotContents"
        private const val remove = "removeStackFromSlot"
        private const val dirty = "markDirty"
        private val roles = setOf(get, put, remove)
    }

    private class Storage(val site: Tree) {
        var reader: ExecutableElement? = null
        var writer: ExecutableElement? = null
        var from: ExecutableElement? = null
        var to: ExecutableElement? = null
        var field: VariableElement? = null
    }

    private val trees = scope.trees
    private val unit = scope.unit
    private val groups = linkedMapOf<TypeElement, Storage>()
    private fun edit(t: Tree, after: String, tag: String) = replace(t, t, after, tag)
    private fun code(t: Tree): String {
        val a = trees.sourcePositions.getStartPosition(unit, t).toInt()
        val b = trees.sourcePositions.getEndPosition(unit, t).toInt()
        if (a !in 0..b || b > text.length) hold(t, "Missing inventory source position")
        return text.substring(a, b)
    }

    private fun hold(t: Tree, why: String): Nothing {
        val start = trees.sourcePositions.getStartPosition(unit, t)
        throw ForgeTypedRegistryFieldPlanner.HeldField(scope.file,
            unit.lineMap.getLineNumber(start.coerceAtLeast(0)).toInt().coerceAtLeast(1), why)
    }

    private fun symbol(t: Tree) = trees.getElement(TreePath.getPath(unit, t) ?: hold(t, "Detached inventory path"))
    private fun binary(e: Element?, name: String) =
        e is TypeElement && e.qualifiedName.contentEquals(name) && trees.getPath(e) == null

    private fun contract(t: Tree, method: ExecutableElement): Boolean {
        val name = method.simpleName.toString()
        if (name !in roles && name != dirty) return false
        val host = method.enclosingElement as? TypeElement ?: return false
        val owner = scope.elements.getTypeElement(api)
        if (owner == null || !binary(owner, api)) hold(t, "Expected the binary inventory interface")
        val expected = when (name) {
            dirty -> emptyList()
            put -> listOf("int", stack)
            else -> listOf("int")
        }
        val declaration = owner.enclosedElements.filterIsInstance<ExecutableElement>().singleOrNull {
            it.simpleName == method.simpleName && it.parameters.map { p -> p.asType().toString() } == expected
        } ?: hold(t, "Missing exact inventory contract")
        if (method != declaration && !scope.elements.overrides(method, declaration, host)) return false
        if (method.parameters.map { it.asType().toString() } != expected ||
            Modifier.STATIC in method.modifiers || method.returnType.toString() != declaration.returnType.toString())
            hold(t, "Inventory callback descriptor changed")
        val item = when (name) {
            put -> method.parameters[1].asType()
            dirty -> return true
            else -> method.returnType
        }
        if (!binary((item as? DeclaredType)?.asElement(), stack)) hold(t, "Unverified native ItemStack")
        return true
    }

    fun isReader(t: Tree, e: ExecutableElement) = e.simpleName.contentEquals(get) && contract(t, e)

    fun edge(t: Tree, e: Element) {
        if (e is ExecutableElement && e.simpleName.toString() in roles && contract(t, e))
            hold(t, "Another inventory call or reference needs an independent nullable boundary")
    }

    fun method(node: MethodTree, e: ExecutableElement): Boolean {
        val name = e.simpleName.toString()
        if (name !in roles || !contract(node, e)) return false
        val body = node.body ?: hold(node, "Unimplemented inventory declaration")
        val owner = e.enclosingElement as TypeElement
        val group = groups.getOrPut(owner) { Storage(node) }
        val slot = e.parameters.first()
        when (name) {
            get -> {
                group.reader = e
                getter(body, owner, group, slot)
            }
            put -> {
                group.writer = e
                if (signed) {
                    // The ingress planner checks all reads, updates, arguments and the inverse of its marker.
                    val first = body.statements.getOrNull(if (target) 1 else 0) as? ExpressionStatementTree
                    val lhs = (first?.expression as? AssignmentTree)?.variable ?: hold(body, "Expected the signed array store")
                    storage(lhs, owner, group, slot)
                    if (!target && ".stackSize" !in code(body)) hold(body, "Missing signed setter update")
                    return false
                }
                setter(body, owner, group, slot, e.parameters[1])
            }
            remove -> take(body, group, slot)
        }
        return true
    }

    fun finish() {
        for (g in groups.values) {
            if (g.reader == null || g.field == null || (signed && g.writer == null))
                hold(g.site, "Expected an owned inventory reader and the selected storage contract")
            if (g.from != null && (g.writer == null || g.from != g.reader || g.to != g.writer))
                hold(g.site, "Removal must dispatch to the paired local reader and writer")
        }
    }

    private fun storage(t: ExpressionTree, host: TypeElement, g: Storage, slot: VariableElement) {
        val receiver = if (t is ArrayAccessTree) {
            if (t.index !is IdentifierTree || symbol(t.index) != slot) hold(t, "Changed inventory index")
            t.expression
        } else t
        val field = symbol(receiver) as? VariableElement ?: hold(receiver, "Unresolved inventory storage")
        val expected = if (t is ArrayAccessTree) "$stack[]" else stack
        if (receiver !is IdentifierTree || field.kind != ElementKind.FIELD || field.enclosingElement != host ||
            field.asType().toString() != expected || Modifier.STATIC in field.modifiers ||
            (g.field != null && g.field != field)) hold(t, "Expected the same owned stack field")
        g.field = field
    }

    private fun branch(t: IfTree, slot: VariableElement): BlockTree {
        val condition = (t.condition as? ParenthesizedTree)?.expression as? BinaryTree
            ?: hold(t, "Expected an int slot guard")
        if (condition.kind !in setOf(Tree.Kind.EQUAL_TO, Tree.Kind.NOT_EQUAL_TO, Tree.Kind.LESS_THAN,
                Tree.Kind.GREATER_THAN, Tree.Kind.LESS_THAN_EQUAL, Tree.Kind.GREATER_THAN_EQUAL) ||
            condition.leftOperand !is IdentifierTree || symbol(condition.leftOperand) != slot ||
            condition.rightOperand.kind != Tree.Kind.INT_LITERAL) hold(t, "Unverified inventory range guard")
        return t.thenStatement as? BlockTree ?: hold(t, "Expected a block around the inventory guard")
    }

    fun sentinel(t: ExpressionTree) {
        val field = symbol(t) as? VariableElement ?: hold(t, "Unresolved empty inventory marker")
        if (t !is MemberSelectTree || code(t) != empty || !binary(symbol(t.expression), stack) ||
            !binary(field.enclosingElement, stack) || field.asType().toString() != stack ||
            !field.simpleName.contentEquals("EMPTY") || !field.modifiers.containsAll(setOf(
                Modifier.STATIC, Modifier.FINAL, Modifier.PUBLIC))) hold(t, "Changed empty marker owner")
    }

    private fun result(name: String) = "$name == null ? $empty : $name"

    private fun getter(body: BlockTree, host: TypeElement, g: Storage, slot: VariableElement) {
        val guard = body.statements.singleOrNull() as? IfTree
        val block = if (guard != null) {
            val yes = branch(guard, slot)
            val no = (guard.elseStatement as? BlockTree)?.statements?.singleOrNull() as? ReturnTree
                ?: hold(guard, "Expected a single empty fallback")
            val expression = no.expression ?: hold(no, "Missing empty fallback")
            if (target) sentinel(expression) else if (expression.kind != Tree.Kind.NULL_LITERAL)
                hold(no, "Expected a legacy null fallback")
            edit(expression, if (target) "null" else empty, "empty")
            yes
        } else body
        val value: ExpressionTree
        if (target) {
            if (block.statements.size != 2) hold(block, "Missing single evaluation of the storage")
            val first = block.statements.first() as? VariableTree ?: hold(block, "Expected a captured stack")
            value = first.initializer ?: hold(first, "Missing captured stack value")
            val ret = block.statements.last() as? ReturnTree ?: hold(block, "Missing projected return")
            val answer = ret.expression as? ConditionalExpressionTree ?: hold(ret, "Unknown stack projection")
            sentinel(answer.trueExpression)
            if (code(first) != "$stack $local = ${code(value)};" || code(ret) != "return ${result(local)};" ||
                symbol(answer.falseExpression) != symbol(first)) hold(block, "Changed inventory projection")
            replace(first, ret, "return ${code(value)};", "read:${code(value)}")
        } else {
            val ret = block.statements.singleOrNull() as? ReturnTree ?: hold(block, "Expected one owned stack read")
            value = ret.expression ?: hold(ret, "Missing inventory return")
            if (code(ret) != "return ${code(value)};" || local in code(block) || slot.simpleName.contentEquals(local))
                hold(ret, "Ambiguous inventory return or local name")
            edit(ret, "$stack $local = ${code(value)}; return ${result(local)};", "read:${code(value)}")
        }
        storage(value, host, g, slot)
    }

    private fun dispatch(call: MethodInvocationTree, role: String): ExecutableElement {
        val e = symbol(call) as? ExecutableElement ?: hold(call, "Unbound inventory dispatch")
        if (call.methodSelect !is IdentifierTree || !e.simpleName.contentEquals(role) || !contract(call, e))
            hold(call, "Unexpected inventory dispatch")
        return e
    }

    private fun setter(body: BlockTree, host: TypeElement, g: Storage, slot: VariableElement, arg: VariableElement) {
        val guard = body.statements.singleOrNull() as? IfTree
        val block = if (guard == null) body else {
            if (guard.elseStatement != null) hold(guard, "Unverified second storage branch")
            branch(guard, slot)
        }
        if (block.statements.size !in 1..2) hold(block, "Expected a direct nullable store")
        val first = (block.statements.first() as? ExpressionStatementTree)?.expression as? AssignmentTree
            ?: hold(block, "Expected a plain stack assignment")
        storage(first.variable, host, g, slot)
        val value = first.expression
        val name = arg.simpleName.toString()
        val marker = "$name != null && $name == $empty ? null : $name"
        if (target) {
            val conditional = value as? ConditionalExpressionTree ?: hold(value, "Missing native store marker")
            val second = (conditional.condition as? BinaryTree)?.rightOperand as? BinaryTree
                ?: hold(value, "Missing singleton check")
            sentinel(second.rightOperand)
            if (code(value) != marker || symbol(conditional.falseExpression) != arg)
                hold(value, "Unverified native store marker")
        } else if (value !is IdentifierTree || symbol(value) != arg || code(value) != name)
            hold(value, "Only an unmodified parameter may be stored")
        edit(value, if (target) name else marker, "store:$name")
        if (block.statements.size == 2) {
            val call = (block.statements.last() as? ExpressionStatementTree)?.expression as? MethodInvocationTree
                ?: hold(block, "Expected a single dirty notification")
            dispatch(call, dirty)
        }
    }

    private fun take(body: BlockTree, g: Storage, slot: VariableElement) {
        if (body.statements.size != 3) hold(body, "Removal must read once, then clear and return the original")
        val variable = body.statements[0] as? VariableTree ?: hold(body, "Missing retained inventory value")
        val saved = symbol(variable) as? VariableElement ?: hold(variable, "Unknown inventory local")
        val read = variable.initializer as? MethodInvocationTree ?: hold(variable, "Missing inventory read")
        val clear = (body.statements[1] as? ExpressionStatementTree)?.expression as? MethodInvocationTree
            ?: hold(body, "Missing inventory clear")
        val ret = (body.statements[2] as? ReturnTree)?.expression ?: hold(body, "Missing retained return")
        g.from = dispatch(read, get)
        g.to = dispatch(clear, put)
        if (saved.asType().toString() != stack ||
            listOf(read, clear).any { it.arguments.first() !is IdentifierTree || symbol(it.arguments.first()) != slot })
            hold(body, "Removal changed the original slot or value type")
        val nullArg = clear.arguments.last()
        val name = saved.simpleName.toString()
        if (target) {
            sentinel(nullArg)
            val answer = ret as? ConditionalExpressionTree ?: hold(ret, "Missing projected removal result")
            sentinel(answer.trueExpression)
            if (code(ret) != result(name) || symbol(answer.falseExpression) != saved)
                hold(ret, "Changed removal result")
        } else if (nullArg.kind != Tree.Kind.NULL_LITERAL || ret !is IdentifierTree || symbol(ret) != saved)
            hold(body, "Removal must clear explicitly and return the retained stack")
        edit(nullArg, if (target) "null" else empty, "clear")
        edit(ret, if (target) name else result(name), "take:$name")
    }
}
