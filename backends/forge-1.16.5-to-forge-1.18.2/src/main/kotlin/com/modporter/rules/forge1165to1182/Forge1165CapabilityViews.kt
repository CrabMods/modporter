package com.modporter.rules.forge1165to1182

import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.Trees
import javax.lang.model.element.*
import javax.lang.model.type.TypeMirror

/**
 * Rebuild an identity-dispatched, side-independent generic provider. Keep
 * the original lazy handle and reference equality, even for a null key.
 * This is not permission to adapt the owner of a token or storage codec.
 */
internal class Forge1165CapabilityViews(
    private val task: JavacTask,
    private val trees: Trees,
    private val unit: CompilationUnitTree,
    private val owner: TypeElement,
    old: Boolean,
) {
    companion object {
        const val profile = "forge-native-java-capability-view-v1"
        const val provider = "net.minecraftforge.common.capabilities.ICapabilityProvider"
        const val oldDirection = "net.minecraft.util.Direction"
        const val newDirection = "net.minecraft.core.Direction"
        private const val token = "net.minecraftforge.common.capabilities.Capability"
        private const val option = "net.minecraftforge.common.util.LazyOptional"
        private const val supplier = "net.minecraftforge.common.util.NonNullSupplier"
    }

    private val direction = if (old) oldDirection else newDirection
    private val types = task.types
    private val symbols = setOf(provider, token, option, supplier, direction,
        "java.lang.Object", "java.lang.Override").associateWith {
        requireNotNull(task.elements.getTypeElement(it)).also { symbol -> require(trees.getPath(symbol) == null) }
    }
    private fun path(tree: Tree) = requireNotNull(TreePath.getPath(unit, tree))
    private fun symbol(tree: Tree) = requireNotNull(trees.getElement(path(tree)))
    private fun type(tree: Tree) = requireNotNull(trees.getTypeMirror(path(tree)))
    private fun same(a: TypeMirror, b: TypeMirror) = require(types.isSameType(a, b))
    private fun ref(t: Tree, value: Element) {
        require(t is IdentifierTree && symbol(t) == value)
    }
    private fun named(t: Tree, name: String) = ref(t, symbols.getValue(name))

    private fun parameter(t: TypeParameterTree, e: TypeParameterElement) {
        require(t.annotations.isEmpty() && t.bounds.isEmpty() && t.name == e.simpleName)
        same(e.bounds.single(), symbols.getValue("java.lang.Object").asType())
    }
    private fun applied(t: Tree, raw: String, arg: TypeParameterElement) {
        require(t is ParameterizedTypeTree)
        named(t.type, raw)
        ref(t.typeArguments.single(), arg)
        same(type(t), types.getDeclaredType(symbols.getValue(raw), arg.asType()))
    }
    private fun field(t: Tree, e: Element) {
        require(t is MemberSelectTree && symbol(t) == e)
        val self = t.expression
        require(self is IdentifierTree && self.name.contentEquals("this"))
        same(type(self), owner.asType())
    }
    private fun call(t: ExpressionTree, name: String, arity: Int, result: TypeMirror): MethodInvocationTree {
        require(t is MethodInvocationTree && t.typeArguments.isEmpty() && t.arguments.size == arity)
        val method = symbol(t) as ExecutableElement
        require(method.enclosingElement == symbols.getValue(option) && method.simpleName.contentEquals(name))
        require(method.parameters.size == arity && !method.isVarArgs &&
            (Modifier.STATIC in method.modifiers) == (name != "cast"))
        same(type(t), result)
        return t
    }
    private fun signature(n: MethodTree, m: ExecutableElement) {
        require(n.receiverParameter == null && n.throws.isEmpty() && n.defaultValue == null && !m.isVarArgs)
        require(n.parameters.size == 2 && n.parameters.all {
            it.modifiers.annotations.isEmpty() && it.modifiers.flags.all { flag -> flag == Modifier.FINAL }
        })
    }

    fun bind(code: String): Pair<String, List<String>> {
        val c = unit.typeDecls.single() as ClassTree
        require(c.kind == Tree.Kind.CLASS && c.extendsClause == null && c.modifiers.annotations.isEmpty())
        require(Modifier.PUBLIC in owner.modifiers && owner.modifiers.all {
            it == Modifier.PUBLIC || it == Modifier.ABSTRACT || it == Modifier.FINAL
        })
        named(c.implementsClause.single(), provider)
        require(unit.imports.size == 5 && unit.imports.map { it.qualifiedIdentifier.toString() }.toSet() ==
            setOf(direction, token, option, provider, supplier))
        val payload = owner.typeParameters.single()
        parameter(c.typeParameters.single(), payload)
        require(c.members.size == 4)
        val fields = c.members.filterIsInstance<VariableTree>()
        require(fields.size == 2)
        fun member(name: String): VariableElement {
            val wanted = types.getDeclaredType(symbols.getValue(name), payload.asType())
            val tree = fields.single { types.isSameType(symbol(it).asType(), wanted) }
            val element = symbol(tree) as VariableElement
            require(element.kind == ElementKind.FIELD && tree.initializer == null &&
                tree.modifiers.annotations.isEmpty() && element.modifiers.size == 2 &&
                Modifier.FINAL in element.modifiers && element.modifiers.any {
                    it == Modifier.PUBLIC || it == Modifier.PROTECTED || it == Modifier.PRIVATE
                })
            applied(tree.type, name, payload)
            return element
        }
        val key = member(token)
        val handle = member(option)

        val ctor = c.members.filterIsInstance<MethodTree>().single { it.returnType == null }
        val init = symbol(ctor) as ExecutableElement
        signature(ctor, init)
        require(init.kind == ElementKind.CONSTRUCTOR && init.typeParameters.isEmpty() &&
            ctor.modifiers.annotations.isEmpty() && init.modifiers.single() in setOf(Modifier.PROTECTED, Modifier.PUBLIC))
        applied(ctor.parameters[0].type, token, payload)
        applied(ctor.parameters[1].type, supplier, payload)
        val statements = ctor.body.statements
        require(statements.size == 3)
        val implicit = (statements.first() as ExpressionStatementTree).expression as MethodInvocationTree
        require(implicit.methodSelect.toString() == "super" && implicit.arguments.isEmpty() &&
            trees.sourcePositions.getEndPosition(unit, implicit) == -1L &&
            symbol(implicit).enclosingElement == symbols.getValue("java.lang.Object"))
        fun write(index: Int, to: Element): ExpressionTree {
            val assign = (statements[index] as ExpressionStatementTree).expression as AssignmentTree
            field(assign.variable, to)
            return assign.expression
        }
        ref(write(1, key), init.parameters[0])
        val of = call(write(2, handle), "of", 1, handle.asType())
        named((of.methodSelect as MemberSelectTree).expression, option)
        ref(of.arguments.single(), init.parameters[1])

        val lookup = c.members.filterIsInstance<MethodTree>().single { it.returnType != null }
        val method = symbol(lookup) as ExecutableElement
        signature(lookup, method)
        require(method.modifiers.single() == Modifier.PUBLIC)
        val annotation = lookup.modifiers.annotations.single()
        require(annotation.arguments.isEmpty())
        named(annotation.annotationType, "java.lang.Override")
        val overridden = symbols.getValue(provider).enclosedElements.filterIsInstance<ExecutableElement>()
            .single { task.elements.overrides(method, it, owner) }
        require(overridden.simpleName.contentEquals("getCapability") && overridden.parameters.size == 2)
        val queried = method.typeParameters.single()
        parameter(lookup.typeParameters.single(), queried)
        applied(lookup.returnType, option, queried)
        applied(lookup.parameters[0].type, token, queried)
        named(lookup.parameters[1].type, direction)
        val branch = (lookup.body.statements.single() as ReturnTree).expression as ConditionalExpressionTree
        val test = branch.condition as BinaryTree
        require(test.kind == Tree.Kind.EQUAL_TO)
        ref(test.leftOperand, method.parameters.first())
        field(test.rightOperand, key)
        val hit = call(branch.trueExpression, "cast", 0, method.returnType)
        field((hit.methodSelect as MemberSelectTree).expression, handle)
        val miss = call(branch.falseExpression, "empty", 0, method.returnType)
        named((miss.methodSelect as MemberSelectTree).expression, option)

        val trace = listOf("queried-provider:" + owner.qualifiedName, "key:" + key, "handle:" + handle,
            "generic:" + payload + ":" + queried, "direct-identity:of:cast:empty")
        val full = unit.imports.single { it.qualifiedIdentifier.toString() == direction }.qualifiedIdentifier
        val start = trees.sourcePositions.getStartPosition(unit, full).toInt()
        val end = trees.sourcePositions.getEndPosition(unit, full).toInt()
        require(start >= 0 && end > start && code.substring(start, end) == direction)
        return code.replaceRange(start, end, newDirection) to trace
    }
}
