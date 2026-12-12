package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import javax.lang.model.element.*
import javax.lang.model.type.ExecutableType
import javax.lang.model.type.TypeKind

/** Nullable IInventory ingress only. Never write the AT field or mutate a target sentinel. */
internal class ForgeTypedInventoryIngress(
    private val scope: ForgeTypedRegistryFieldPlanner.Scope,
    private val text: String,
    private val target: Boolean,
    private val edit: (Tree, Int, Int, String, String?) -> Unit,
) {
    companion object {
        const val profile = "forge1122-typed-nullable-inventory-setter-v1"
        private const val stack = "net.minecraft.item.ItemStack"
        private const val inventory = "net.minecraft.inventory.IInventory"
        private const val abi = ForgeTypedStackCountPass.abi
        private const val read = ForgeTypedStackCountPass.helper + ".read(\"$abi\", "
    }

    private class Input(val argument: VariableElement, val store: ExpressionTree, val guard: Tree?,
                        val storage: VariableElement, val storageUse: ExpressionTree) {
        var reads = 0
        var writes = 0
    }

    private val trees = scope.trees
    private val unit = scope.unit
    private var active: Input? = null
    private var captured: Tree? = null
    private fun start(t: Tree) = trees.sourcePositions.getStartPosition(unit, t).toInt()
    private fun end(t: Tree) = trees.sourcePositions.getEndPosition(unit, t).toInt()
    private fun body(t: Tree) = text.substring(start(t), end(t))
    private fun path(t: Tree) = TreePath.getPath(unit, t) ?: hold(t, "Detached inventory syntax")
    private fun symbol(t: Tree) = trees.getElement(path(t))
    private fun binary(e: Element?, owner: String) = e is TypeElement &&
        e.qualifiedName.contentEquals(owner) && trees.getPath(e) == null
    private fun hold(t: Tree, why: String): Nothing =
        throw ForgeTypedRegistryFieldPlanner.HeldField(scope.file,
            unit.lineMap.getLineNumber(start(t).toLong()).toInt().coerceAtLeast(1), why)
    private fun need(t: Tree) = active ?: hold(t, "Signed mutation requires a proven inventory setter")

    fun enter(node: MethodTree, method: ExecutableElement): Boolean {
        if (active != null) hold(node, "Nested executable in inventory setter")
        val block = node.body ?: return false
        if (!method.simpleName.contentEquals("setInventorySlotContents") ||
            (!body(block).contains(".stackSize") && !body(block).contains("$stack.EMPTY"))) return false
        val host = method.enclosingElement as? TypeElement ?: hold(node, "Missing inventory owner")
        val api = scope.elements.getTypeElement(inventory)
        val expected = listOf("int", stack)
        val original = api?.enclosedElements?.filterIsInstance<ExecutableElement>()?.singleOrNull {
            it.simpleName == method.simpleName && it.parameters.map { x -> x.asType().toString() } == expected &&
                it.returnType.kind == TypeKind.VOID
        }
        if (!binary(api, inventory) || original == null || method.returnType.kind != TypeKind.VOID ||
            method.parameters.map { it.asType().toString() } != expected ||
            !scope.elements.overrides(method, original, host)) hold(node, "Expected the binary IInventory setter override")
        val item = method.parameters[1]
        if (Modifier.FINAL in item.modifiers) hold(node, "Cannot normalize a final inventory parameter")
        val name = item.simpleName.toString()
        // A null argument must not initialize ItemStack. Invalid non-sentinel stacks retain their identity.
        val marker = " if ($name != null && $name == $stack.EMPTY) $name = null;"
        val at = start(block) + 1
        val first = block.statements.firstOrNull()
        val guard = if (target) {
            if (first !is IfTree || text.substring(at, end(first)) != marker) hold(block, "Missing nullable ingress guard")
            val comparison = (first.condition as? ParenthesizedTree)?.expression as? BinaryTree
            val empty = (comparison?.rightOperand as? BinaryTree)?.rightOperand as? MemberSelectTree
                ?: hold(first, "Unknown inventory sentinel")
            val field = symbol(empty) as? VariableElement ?: hold(empty, "Unresolved inventory sentinel")
            if (!binary(symbol(empty.expression), stack) || !binary(field.enclosingElement, stack) ||
                !field.simpleName.contentEquals("EMPTY") || field.asType().toString() != stack ||
                !field.modifiers.containsAll(setOf(Modifier.STATIC, Modifier.FINAL, Modifier.PUBLIC)))
                hold(empty, "Wrong inventory sentinel binding")
            first
        } else null
        val store = (block.statements.getOrNull(if (target) 1 else 0) as? ExpressionStatementTree)?.expression as? AssignmentTree
            ?: hold(block, "Expected initial storage in an author-owned nullable array")
        val array = store.variable as? ArrayAccessTree ?: hold(store, "Unverified inventory storage")
        val field = symbol(array.expression) as? VariableElement ?: hold(array, "Unknown inventory array")
        if (field.kind != ElementKind.FIELD || field.enclosingElement != host || Modifier.STATIC in field.modifiers ||
            field.asType().toString() != "$stack[]" || array.expression !is IdentifierTree ||
            array.index !is IdentifierTree || symbol(array.index) != method.parameters[0] ||
            store.expression !is IdentifierTree || symbol(store.expression) != item)
            hold(store, "The first store must preserve the argument in the owning array and slot")
        active = Input(item, store.expression, guard, field, array.expression)
        edit(block, at, guard?.let { end(it) } ?: at, if (target) "" else marker, "ingress:$name")
        return true
    }

    fun finish(node: MethodTree) {
        val input = need(node)
        if (input.reads == 0 || input.writes == 0 || captured != null)
            hold(node, "Expected guarded reads and updates of the same nullable argument")
        active = null
    }

    fun isGuard(node: IfTree) = active?.guard === node

    // A later vanilla inventory uses NonNullList. A stored null may not be forwarded to it,
    // including via a second array read, an accessor, an erased adapter or a method reference.
    fun boundary(kind: String, path: TreePath, e: Element) {
        // Even a void callback can delegate to a stock inventory from a different source unit.
        // Do not approve an isolated ingress when that contract is called elsewhere in the graph.
        if (kind != "declaration" && e is ExecutableElement &&
            e.simpleName.contentEquals("setInventorySlotContents") &&
            e.parameters.map { it.asType().toString() } == listOf("int", stack)) {
            val owner = e.enclosingElement as? TypeElement ?: hold(path.leaf, "Missing forwarded setter owner")
            val api = scope.elements.getTypeElement(inventory)
            if (api == null || !binary(api, inventory) || api.enclosedElements.filterIsInstance<ExecutableElement>().any {
                    it.simpleName == e.simpleName && (e == it || scope.elements.overrides(e, it, owner))
                }) hold(path.leaf, "A forwarded IInventory setter requires a separate outbound contract")
        }
        val input = active ?: return
        if (e == input.storage && path.leaf !== input.storageUse)
            hold(path.leaf, "Legacy nullable storage must not escape the setter")
        if (e !is ExecutableElement) return
        val signature = trees.getTypeMirror(path) as? ExecutableType
        if (kind != "invocation" || signature == null || e.isVarArgs ||
            signature.parameterTypes.any { !it.kind.isPrimitive } ||
            e.parameters.any { !it.asType().kind.isPrimitive } ||
            (!signature.returnType.kind.isPrimitive && signature.returnType.kind != TypeKind.VOID) ||
            (!e.returnType.kind.isPrimitive && e.returnType.kind != TypeKind.VOID))
            hold(path.leaf, "Only primitive callback signatures may cross a nullable inventory boundary")
    }

    fun argument(path: TreePath, e: Element?) {
        val input = active ?: return
        if (e != input.argument || path.leaf === input.store) return
        val parent = path.parentPath.leaf as? BinaryTree
        if (parent?.kind != Tree.Kind.NOT_EQUAL_TO || parent.leftOperand !== path.leaf ||
            parent.rightOperand.kind != Tree.Kind.NULL_LITERAL)
            hold(path.leaf, "Do not reassign, alias or export an inventory argument")
    }

    private fun nonnull(node: ExpressionTree, item: VariableElement): Boolean = when (node) {
        is ParenthesizedTree -> nonnull(node.expression, item)
        is BinaryTree -> when (node.kind) {
            Tree.Kind.CONDITIONAL_AND -> nonnull(node.leftOperand, item)
            Tree.Kind.NOT_EQUAL_TO -> node.leftOperand is IdentifierTree && symbol(node.leftOperand) == item &&
                node.rightOperand.kind == Tree.Kind.NULL_LITERAL
            else -> false
        }
        else -> false
    }

    private fun guarded(p: TreePath, receiver: ExpressionTree): Input {
        val input = need(receiver)
        if (receiver !is IdentifierTree || symbol(receiver) != input.argument)
            hold(receiver, "Expected the unaliased inventory argument")
        var child = p
        var found = false
        while (child.parentPath != null) {
            when (val parent = child.parentPath.leaf) {
                is IfTree -> if (child.leaf === parent.thenStatement && nonnull(parent.condition, input.argument)) found = true
                is BinaryTree -> if (parent.kind == Tree.Kind.CONDITIONAL_AND && child.leaf === parent.rightOperand &&
                    nonnull(parent.leftOperand, input.argument)) found = true
                is MethodTree -> break
                is LambdaExpressionTree, is ClassTree -> hold(receiver, "Delayed inventory mutation")
            }
            child = child.parentPath
        }
        if (!found) hold(receiver, "A signed access must be dominated by a positive null check")
        return input
    }

    fun read(p: TreePath, receiver: ExpressionTree) {
        guarded(p, receiver).reads++
    }

    fun capture(node: MethodInvocationTree): Boolean {
        if (captured !== node) return false
        captured = null
        return true
    }

    private fun statement(p: TreePath) {
        if (p.parentPath.leaf !is ExpressionStatementTree ||
            p.parentPath.parentPath.leaf.let { it !is BlockTree && it !is IfTree })
            hold(p.leaf, "A result-bearing update cannot become a void call")
    }

    fun write(p: TreePath, lhs: ExpressionTree, value: ExpressionTree?): Boolean {
        if (target || lhs !is MemberSelectTree || !lhs.identifier.contentEquals("stackSize")) return false
        val slot = symbol(lhs) as? VariableElement ?: return false
        if (!binary(slot.enclosingElement, stack)) return false
        if (slot.asType().kind != TypeKind.INT || slot.modifiers != setOf(Modifier.PUBLIC))
            hold(lhs, "Not the binary public signed slot")
        val input = guarded(p, lhs.expression)
        statement(p)
        val op = when (p.leaf.kind) {
            Tree.Kind.ASSIGNMENT -> "="
            Tree.Kind.PLUS_ASSIGNMENT -> "+="
            Tree.Kind.MINUS_ASSIGNMENT -> "-="
            Tree.Kind.POSTFIX_INCREMENT -> "++"
            Tree.Kind.POSTFIX_DECREMENT -> "--"
            else -> hold(lhs, "Unsupported inventory update")
        }
        replace(p.leaf, input, op, value)
        return true
    }

    fun call(p: TreePath, node: MethodInvocationTree, method: ExecutableElement): Boolean {
        if (!target || !binary(method.enclosingElement, stack)) return false
        val select = node.methodSelect as? MemberSelectTree ?: hold(node, "Missing signed update receiver")
        val input = guarded(p, select.expression)
        statement(p)
        if (Modifier.STATIC in method.modifiers || method.returnType.kind != TypeKind.VOID ||
            method.parameters.singleOrNull()?.asType()?.kind != TypeKind.INT || node.arguments.size != 1)
            hold(node, "Unexpected native signed update descriptor")
        val value = node.arguments.single()
        val (op, rhs) = when (method.simpleName.toString()) {
            "grow" -> "++" to null
            "shrink" -> "--" to null
            "setCount" -> when (value) {
                is ParenthesizedTree -> "=" to value.expression
                is BinaryTree -> {
                    val readCall = value.leftOperand as? MethodInvocationTree ?: hold(node, "Missing old signed read")
                    val right = value.rightOperand as? ParenthesizedTree ?: hold(node, "Unprotected signed operand")
                    if (readCall.arguments.size != 2 || symbol(readCall.arguments.last()) != input.argument || captured != null)
                        hold(node, "Wrong captured inventory parameter")
                    captured = readCall
                    val kind = when (value.kind) {
                        Tree.Kind.PLUS -> "+="
                        Tree.Kind.MINUS -> "-="
                        else -> hold(value, "Unverified signed operator")
                    }
                    kind to right.expression
                }
                else -> hold(node, "Unverified signed assignment")
            }
            else -> hold(node, "Other ItemStack methods are outside the ingress contract")
        }
        replace(node, input, op, rhs)
        return true
    }

    private fun replace(node: Tree, input: Input, op: String, value: ExpressionTree?) {
        val name = input.argument.simpleName.toString()
        val old = "$name.stackSize$op"
        val next = if (op == "++") "$name.grow(1)" else "$name.shrink(1)"
        if (value == null) {
            if (body(node) != (if (target) next else old)) hold(node, "Noncanonical standalone mutation")
            edit(node, start(node), end(node), if (target) old else next, "update:$op")
        } else {
            if (trees.getTypeMirror(path(value))?.kind != TypeKind.INT)
                hold(value, "Only primitive int right operands have a proven promotion")
            val original = "$name.stackSize $op "
            // Capture before evaluating a possibly re-entrant RHS. grow(rhs) would read the mutated value.
            val capturedRead = if (op == "=") "" else "$read$name) ${op.first()} "
            val before = "$name.setCount($capturedRead("
            if (text.substring(start(node), start(value)) != (if (target) before else original) ||
                text.substring(end(value), end(node)) != (if (target) "))" else ""))
                hold(node, "Preserve assignment comments and noncanonical token boundaries")
            edit(node, start(node), start(value), if (target) original else before, "update:$op")
            edit(node, end(value), end(node), if (target) "" else "))", null)
        }
        input.writes++
    }
}
