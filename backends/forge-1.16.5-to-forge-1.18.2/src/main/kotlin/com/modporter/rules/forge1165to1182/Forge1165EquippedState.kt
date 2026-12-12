package com.modporter.rules.forge1165to1182

import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.Trees
import javax.lang.model.element.*
import javax.lang.model.type.TypeKind

/**
 * A live capacity read, not a cached enchantment or a raw NBT shortcut.
 * Preserve both guard edges, the two separate config reads, single-slot
 * provenance and stock helper's first matching tag and numeric clamp.
 */
internal class Forge1165EquippedState(
    private val task: JavacTask,
    private val trees: Trees,
    private val unit: CompilationUnitTree,
    private val definitions: Forge1165ConfigSlotDefinitions,
    private val player: TypeElement,
    private val slot: TypeElement,
    private val wearer: Element,
    private val named: (Tree, TypeElement) -> Unit,
    private val old: Boolean,
) {
    companion object {
        const val profile = "forge-native-java-equipped-state-v1"
        const val oldHelper = "net.minecraft.enchantment.EnchantmentHelper"
        const val newHelper = "net.minecraft.world.item.enchantment.EnchantmentHelper"
        val aliases = mapOf(
            "net.minecraft.item.ItemStack" to "net.minecraft.world.item.ItemStack",
            oldHelper to newHelper,
            "net.minecraft.enchantment.Enchantments" to "net.minecraft.world.item.enchantment.Enchantments",
        )
    }
    private val types = task.types
    private val stack = external(if (old) "net.minecraft.item.ItemStack" else "net.minecraft.world.item.ItemStack")
    private val helper = external(if (old) oldHelper else newHelper)
    private val family = helper.qualifiedName.toString().substringBeforeLast('.')
    private val catalog = external(family + ".Enchantments")
    private val enchantment = external(family + ".Enchantment")
    private val value = external("net.minecraftforge.common.ForgeConfigSpec.ConfigValue")
    private val trace = mutableListOf<String>()
    private fun external(key: String) = requireNotNull(task.elements.getTypeElement(key)).also {
        require(trees.getPath(it) == null)
    }
    private fun path(t: Tree) = requireNotNull(TreePath.getPath(unit, t))
    private fun sym(t: Tree) = requireNotNull(trees.getElement(path(t)))
    private fun same(t: Tree, kind: TypeKind) = require(trees.getTypeMirror(path(t)).kind == kind)
    private fun variable(t: Tree, expected: Element) {
        require(t is IdentifierTree && sym(t) == expected)
    }
    private fun intVariable(n: VariableTree): Element {
        val e = sym(n)
        require(e.kind == ElementKind.LOCAL_VARIABLE && e.asType().kind == TypeKind.INT &&
            n.modifiers.annotations.isEmpty() && n.type.kind == Tree.Kind.PRIMITIVE_TYPE)
        return e
    }
    private fun call(t: Tree, owner: TypeElement, name: String, static: Boolean, size: Int): MethodInvocationTree {
        require(t is MethodInvocationTree && t.arguments.size == size && t.typeArguments.isEmpty())
        val m = sym(t) as ExecutableElement
        require(m.enclosingElement == owner && m.parameters.size == size && m.simpleName.contentEquals(name) &&
            Modifier.PUBLIC in m.modifiers && (Modifier.STATIC in m.modifiers) == static &&
            !m.isVarArgs && trees.getPath(m) == null)
        return t
    }
    private fun receiver(t: MethodInvocationTree) = (t.methodSelect as MemberSelectTree).expression
    private fun readConfig(t: Tree): Element {
        val getter = call(t, value, "get", false, 0)
        require(types.isSameType(trees.getTypeMirror(path(getter)), external("java.lang.Integer").asType()))
        val read = receiver(getter) as MemberSelectTree
        val section = read.expression as MemberSelectTree
        val root = section.expression as MemberSelectTree
        named(root.expression, definitions.owner)
        val entries = listOf(sym(root), sym(section), sym(read))
        definitions.equippedInteger(entries[0], entries[1], entries[2])
        trace.add("config:" + entries.joinToString(":") { it.enclosingElement.toString() + "#" + it.simpleName })
        return entries.last()
    }

    private fun equipped(n: VariableTree): Element {
        val e = sym(n)
        named(n.type, stack)
        require(e.kind == ElementKind.LOCAL_VARIABLE && n.modifiers.annotations.isEmpty() &&
            types.isSameType(e.asType(), stack.asType()))
        val lookup = call(n.initializer, player, "getItemBySlot", false, 1)
        val m = sym(lookup) as ExecutableElement
        require(types.isSameType(m.parameters.single().asType(), slot.asType()) &&
            types.isSameType(m.returnType, stack.asType()))
        val self = receiver(lookup) as MemberSelectTree
        require(sym(self) == wearer && self.expression is IdentifierTree && self.expression.toString() == "this")
        val place = lookup.arguments.single() as MemberSelectTree
        named(place.expression, slot)
        val constant = sym(place)
        require(constant.kind == ElementKind.ENUM_CONSTANT && constant.enclosingElement == slot)
        trace.add("equipped:" + wearer.simpleName + ":" + constant.simpleName)
        return e
    }
    private fun nonempty(line: StatementTree, item: Element): List<StatementTree> {
        val test = line as IfTree
        require(test.elseStatement == null)
        val guard = (test.condition as ParenthesizedTree).expression as UnaryTree
        require(guard.kind == Tree.Kind.LOGICAL_COMPLEMENT)
        val probe = call(guard.expression, stack, "isEmpty", false, 0)
        variable(receiver(probe), item)
        same(probe, TypeKind.BOOLEAN)
        return (test.thenStatement as BlockTree).statements
    }
    private fun level(n: VariableTree, item: Element): Element {
        val number = intVariable(n)
        val read = call(n.initializer, helper, "getItemEnchantmentLevel", true, 2)
        val m = sym(read) as ExecutableElement
        require(m.returnType.kind == TypeKind.INT && types.isSameType(m.parameters.first().asType(), enchantment.asType()) &&
            types.isSameType(m.parameters.last().asType(), stack.asType()))
        named(receiver(read), helper)
        val constant = read.arguments.first() as MemberSelectTree
        named(constant.expression, catalog)
        val identity = sym(constant)
        require(identity.kind == ElementKind.FIELD && identity.enclosingElement == catalog &&
            identity.modifiers == setOf(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL) &&
            types.isSameType(identity.asType(), enchantment.asType()))
        variable(read.arguments.last(), item)
        trace.add("enchantment:" + identity.simpleName)
        return number
    }
    fun bind(method: ExecutableElement, body: List<StatementTree>): List<String> {
        require(method.parameters.isEmpty() && method.returnType.kind == TypeKind.INT && body.size == 4)
        val seed = body.first() as VariableTree
        val amount = intVariable(seed)
        val original = readConfig(seed.initializer)
        val item = equipped(body[1] as VariableTree)
        val lookup = nonempty(body[2], item)
        require(lookup.size == 2)
        val depth = level(lookup.first() as VariableTree, item)
        val gated = lookup.last() as IfTree
        val guard = (gated.condition as ParenthesizedTree).expression as BinaryTree
        require(gated.elseStatement == null && guard.kind == Tree.Kind.GREATER_THAN &&
            (guard.rightOperand as LiteralTree).value == 0)
        variable(guard.leftOperand, depth)
        val line = (gated.thenStatement as BlockTree).statements.single() as ExpressionStatementTree
        val add = line.expression as CompoundAssignmentTree
        require(add.kind == Tree.Kind.PLUS_ASSIGNMENT)
        variable(add.variable, amount)
        val product = add.expression as BinaryTree
        require(product.kind == Tree.Kind.MULTIPLY)
        same(product, TypeKind.INT)
        require(readConfig(product.leftOperand) != original)
        variable(product.rightOperand, depth)
        variable((body.last() as ReturnTree).expression, amount)
        return trace
    }
}
