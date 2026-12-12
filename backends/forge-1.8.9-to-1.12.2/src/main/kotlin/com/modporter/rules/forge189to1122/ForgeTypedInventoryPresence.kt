package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import java.util.Collections
import java.util.IdentityHashMap
import javax.lang.model.element.Element
import javax.lang.model.element.ElementKind
import javax.lang.model.element.ExecutableElement
import javax.lang.model.type.TypeKind

/** Keep getter dispatch at its original evaluation point; zero-count objects are still objects. */
internal class ForgeTypedInventoryPresence(
    private val scope: ForgeTypedRegistryFieldPlanner.Scope,
    private val text: String,
    private val target: Boolean,
    private val contract: ForgeTypedInventoryProjection,
    private val edit: (Tree, Int, Int, String, String?) -> Unit,
) {
    companion object {
        const val profile = "forge1122-typed-inventory-slot-presence-v1"
        private const val local = "modporter\$slotPresence"
        private const val stack = "net.minecraft.item.ItemStack"
        private const val empty = "$stack.EMPTY"
        private const val declaration = " $stack $local;"
        private val peers = setOf("getStackInSlot", "setInventorySlotContents", "removeStackFromSlot", "decrStackSize")
    }

    private val unit = scope.unit
    private val trees = scope.trees
    private val bodies = Collections.newSetFromMap(IdentityHashMap<BlockTree, Boolean>())
    private val markers = Collections.newSetFromMap(IdentityHashMap<MemberSelectTree, Boolean>())

    private fun start(t: Tree) = trees.sourcePositions.getStartPosition(unit, t).toInt()
    private fun end(t: Tree) = trees.sourcePositions.getEndPosition(unit, t).toInt()
    private fun hold(t: Tree, why: String): Nothing = throw ForgeTypedRegistryFieldPlanner.HeldField(
        scope.file, unit.lineMap.getLineNumber(start(t).toLong().coerceAtLeast(0)).toInt().coerceAtLeast(1), why)
    private fun symbol(t: Tree) = trees.getElement(TreePath.getPath(unit, t) ?: hold(t, "Detached slot test"))
        ?: hold(t, "Unresolved slot test")
    private fun code(t: Tree): String {
        val a = start(t)
        val b = end(t)
        if (a !in 0..b || b > text.length) hold(t, "Missing slot test span")
        return text.substring(a, b)
    }

    fun unpaired(t: Tree, e: Element) {
        if (e is ExecutableElement && e.simpleName.toString() in peers)
            hold(t, "Slot presence cannot adapt inventory implementations, references or other slot consumers")
    }

    fun identifier(t: IdentifierTree) {
        if (!target && t.name.contentEquals(local)) hold(t, "Reserved slot test name")
    }

    fun marker(t: MemberSelectTree) = markers.remove(t)
    fun finish() {
        if (markers.isNotEmpty()) hold(unit, "Unaccounted inventory marker")
    }

    private fun host(path: TreePath): BlockTree {
        var p = path
        while (p.parentPath?.leaf?.kind in setOf(Tree.Kind.PARENTHESIZED, Tree.Kind.LOGICAL_COMPLEMENT,
                Tree.Kind.CONDITIONAL_AND, Tree.Kind.CONDITIONAL_OR)) p = p.parentPath
        val statement = p.parentPath?.leaf
        val returns = statement is ReturnTree && statement.expression === p.leaf
        if (!returns && !(statement is IfTree && statement.condition === p.leaf))
            hold(path.leaf, "A slot test must guard an if or a direct boolean return")
        while (true) {
            p = p.parentPath ?: hold(path.leaf, "No method body for slot test")
            when (val owner = p.leaf) {
                is MethodTree -> {
                    val e = symbol(owner) as? ExecutableElement ?: hold(owner, "Unresolved method")
                    if (e.kind != ElementKind.METHOD || returns && e.returnType.kind != TypeKind.BOOLEAN)
                        hold(owner, "Unsupported slot test host")
                    return owner.body ?: hold(owner, "Missing method body")
                }
                is ClassTree, is LambdaExpressionTree -> hold(owner, "Slot test cannot cross this scope")
            }
        }
    }

    private fun temp(body: BlockTree): Element? {
        val a = start(body) + 1
        if (a < 1 || text.getOrNull(a - 1) != '{') hold(body, "Missing method opening brace")
        if (!target) {
            if (local in text) hold(body, "Slot test temporary collides with source")
            if (bodies.add(body)) edit(body, a, a, declaration, null)
            return null
        }
        val first = body.statements.firstOrNull() as? VariableTree ?: hold(body, "Missing slot test temporary")
        if (!text.startsWith(declaration, a) || first.initializer != null || !first.name.contentEquals(local) ||
            start(first) != a + 1 || end(first) != a + declaration.length)
            hold(body, "Changed slot test temporary")
        if (bodies.add(body)) edit(body, a, a + declaration.length, "", null)
        return symbol(first)
    }

    fun observe(path: TreePath, call: MethodInvocationTree, e: ExecutableElement): Boolean {
        if (!e.simpleName.contentEquals("getStackInSlot")) return false
        if (!contract.isReader(call, e)) hold(call, "Unproven inventory getter")
        val captured = if (!target) null else {
            path.parentPath.leaf as? AssignmentTree ?: hold(call, "Missing getter capture")
        }
        val value = if (captured == null) path else path.parentPath.parentPath
        if (target && (value.leaf !is ParenthesizedTree || code(value.leaf) != "($local = " + code(call) + ")"))
            hold(call, "Changed getter capture")
        val test = value.parentPath
        val binary = test.leaf as? BinaryTree ?: hold(call, "Only direct null comparisons are supported")
        val (op, join) = when (binary.kind) {
            Tree.Kind.EQUAL_TO -> "==" to "||"
            Tree.Kind.NOT_EQUAL_TO -> "!=" to "&&"
            else -> hold(binary, "Unexpected inventory comparison")
        }
        val left = binary.leftOperand === value.leaf
        val other = if (left) binary.rightOperand else binary.leftOperand
        if (other.kind != Tree.Kind.NULL_LITERAL) hold(binary, "Inventory getter escapes its null test")
        val tag = "$op:$left"
        val arm = code(binary)
        val a = start(value.leaf) - start(binary)
        val b = end(value.leaf) - start(binary)
        if (a !in 0..b || b > arm.length) hold(binary, "Missing inventory comparison span")
        if (captured == null) {
            temp(host(test))
            val once = arm.replaceRange(a, b, "($local = " + code(call) + ")")
            edit(call, start(binary), end(binary), "($once $join $local $op $empty)", tag)
        } else {
            val pair = test.parentPath
            val both = pair.leaf as? BinaryTree ?: hold(binary, "Missing singleton comparison")
            val rhs = both.rightOperand as? BinaryTree ?: hold(both, "Changed singleton comparison")
            val outer = pair.parentPath
            if (both.leftOperand !== binary || outer.leaf !is ParenthesizedTree ||
                code(outer.leaf) != "($arm $join $local $op $empty)") hold(both, "Changed slot test")
            val binding = temp(host(outer))
            if (symbol(captured.variable) != binding || symbol(rhs.leftOperand) != binding)
                hold(binary, "Slot capture binding changed")
            val marker = rhs.rightOperand as? MemberSelectTree ?: hold(rhs, "Missing inventory marker")
            contract.sentinel(marker)
            markers.add(marker)
            edit(call, start(outer.leaf), end(outer.leaf), arm.replaceRange(a, b, code(call)), tag)
        }
        return true
    }
}
