package com.modporter.rules.forge1165to1182

import com.sun.source.tree.BinaryTree
import com.sun.source.tree.ExpressionStatementTree
import com.sun.source.tree.LambdaExpressionTree
import com.sun.source.tree.MemberSelectTree
import com.sun.source.tree.MethodInvocationTree
import com.sun.source.tree.Tree
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.Trees
import javax.lang.model.element.Element
import javax.lang.model.element.ElementKind
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.element.VariableElement
import javax.lang.model.type.TypeKind

/** Only direct enum identity and immediate starts of native Forge thread factories. */
internal class Forge1165LogicalThreadBindings(
    private val task: JavacTask, private val trees: Trees, old: Boolean, private val side: TypeElement,
) {
    val owner = if (old) oldOwner else targetOwner
    private fun native(name: String) = requireNotNull(task.elements.getTypeElement(name)).also {
        require(trees.getPath(it) == null && it.kind == ElementKind.CLASS &&
            it.modifiers.containsAll(setOf(Modifier.PUBLIC, Modifier.FINAL))) { "Authored or changed Forge thread type" }
    }
    private val groups = native(owner)
    private val group = native(if (old) oldGroup else targetGroup)
    private val thread = requireNotNull(task.elements.getTypeElement("java.lang.Thread"))
    private val action = requireNotNull(task.elements.getTypeElement("java.lang.Runnable"))
    private val sides = setOf("CLIENT", "SERVER")
    private fun constants(type: TypeElement, valueType: TypeElement, kind: ElementKind) =
        sides.associateWith { name ->
            type.enclosedElements.filterIsInstance<VariableElement>().single {
                it.kind == kind && it.simpleName.contentEquals(name) &&
                    it.modifiers.containsAll(setOf(Modifier.PUBLIC, Modifier.FINAL, Modifier.STATIC)) &&
                    task.types.isSameType(it.asType(), valueType.asType())
            }
        }
    private val enumValues = constants(side, side, ElementKind.ENUM_CONSTANT)
    private val factories = constants(groups, group, ElementKind.FIELD)
    private val create = group.enclosedElements.filterIsInstance<ExecutableElement>().single {
        it.kind == ElementKind.METHOD && it.simpleName.contentEquals("newThread") &&
            it.parameters.size == 1 && task.types.isSameType(it.parameters.single().asType(), action.asType()) &&
            Modifier.PUBLIC in it.modifiers && Modifier.STATIC !in it.modifiers && !it.isVarArgs &&
            it.typeParameters.isEmpty() && task.types.isSameType(it.returnType, thread.asType())
    }
    private val start = thread.enclosedElements.filterIsInstance<ExecutableElement>().single {
        it.kind == ElementKind.METHOD && it.simpleName.contentEquals("start") && it.parameters.isEmpty() &&
            it.returnType.kind == TypeKind.VOID && Modifier.PUBLIC in it.modifiers && Modifier.STATIC !in it.modifiers
    }

    fun belongsToThreadType(e: Element?): Boolean = e == groups || e == group ||
        e?.enclosingElement == groups || e?.enclosingElement == group

    /** Preserve operator, operand order, chosen enum constant and all surrounding control flow. */
    fun identity(readerPath: TreePath): String? {
        val parent = readerPath.parentPath ?: return null
        val comparison = parent.leaf as? BinaryTree ?: return null
        if (comparison.kind != Tree.Kind.EQUAL_TO && comparison.kind != Tree.Kind.NOT_EQUAL_TO) return null
        val first = comparison.leftOperand === readerPath.leaf
        val other = if (first) comparison.rightOperand else comparison.leftOperand
        val constant = other as? MemberSelectTree ?: return null
        val path = TreePath(parent, constant)
        val name = constant.identifier.toString()
        val value = enumValues[name] ?: return null
        if (trees.getElement(path) != value || trees.getElement(TreePath(path, constant.expression)) != side) return null
        return "identity:${comparison.kind}:$first:$name"
    }

    data class Launch(val ownerTree: Tree, val field: Tree, val method: Tree, val role: String)

    /** Recognize Group.CLIENT/SERVER.newThread(() -> ...).start() without moving the lambda. */
    fun launch(path: TreePath): Launch? {
        val call = path.leaf as? MethodInvocationTree ?: return null
        val select = call.methodSelect as? MemberSelectTree ?: return null
        if (!select.identifier.contentEquals("start") || call.arguments.isNotEmpty() || call.typeArguments.isNotEmpty() ||
            path.parentPath?.leaf !is ExpressionStatementTree || trees.getElement(path) != start) return null
        val created = select.expression as? MethodInvocationTree ?: return null
        val method = created.methodSelect as? MemberSelectTree ?: return null
        val factory = method.expression as? MemberSelectTree ?: return null
        val name = factory.identifier.toString()
        val field = factories[name] ?: return null
        val lambda = created.arguments.singleOrNull() as? LambdaExpressionTree ?: return null
        if (created.typeArguments.isNotEmpty() || lambda.parameters.isNotEmpty()) return null
        val createdPath = TreePath(TreePath(path, select), created)
        val factoryPath = TreePath(TreePath(createdPath, method), factory)
        if (trees.getElement(createdPath) != create || trees.getElement(factoryPath) != field ||
            trees.getElement(TreePath(factoryPath, factory.expression)) != groups ||
            !task.types.isSameType(trees.getTypeMirror(TreePath(createdPath, lambda)), action.asType())) return null
        return Launch(factory.expression, factory, method, "launch:$name")
    }

    companion object {
        const val oldOwner = "net.minecraftforge.fml.common.thread.SidedThreadGroups"
        const val targetOwner = "net.minecraftforge.fml.util.thread.SidedThreadGroups"
        private const val oldGroup = "net.minecraftforge.fml.common.thread.SidedThreadGroup"
        private const val targetGroup = "net.minecraftforge.fml.util.thread.SidedThreadGroup"
        val binaryNames = setOf(oldOwner, targetOwner, oldGroup, targetGroup)
    }
}
