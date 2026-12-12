package com.modporter.rules.forge1165to1182

import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.Trees
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind

/** Closed map inventory, one clear/rebuild and one exact getter per value
 * class. Never evaluate an empty ItemStack, merge duplicate IDs, expose a map,
 * or switch the first-valid policy to last-valid. Source order is observable. */
internal class Forge1165ConfigSlotLookups(
    private val task: JavacTask, private val trees: Trees,
    private val u: CompilationUnitTree, private val index: TypeElement,
    private val records: Set<TypeElement>, private val roots: Forge1165ConfigSlotDefinitions,
    private val id: String, private val stack: String, private val entity: String,
) {
    private val roles = mutableListOf<String>()
    private val maps = linkedMapOf<Element, TypeElement>()
    private val rebuilt = mutableSetOf<Element>()
    private val observed = mutableSetOf<Element>()
    private val config = mutableSetOf<Element>()
    private val plain = setOf(Modifier.PUBLIC, Modifier.STATIC)
    private val fixed = setOf(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)
    private val map = "java.util.Map"
    private fun sym(t: Tree) = requireNotNull(trees.getElement(requireNotNull(TreePath.getPath(u, t))))
    private fun ref(t: Tree): Element {
        require(t is IdentifierTree)
        return sym(t)
    }
    private fun call(t: Tree?, owner: String, key: String, arity: Int): MethodInvocationTree {
        val n = requireNotNull(t as? MethodInvocationTree)
        val m = sym(n) as ExecutableElement
        require(n.methodSelect is MemberSelectTree && n.typeArguments.isEmpty() &&
            m.enclosingElement == task.elements.getTypeElement(owner) && trees.getPath(m) == null &&
            m.simpleName.contentEquals(key) && m.parameters.size == arity && n.arguments.size == arity &&
            Modifier.PUBLIC in m.modifiers && Modifier.STATIC !in m.modifiers && !m.isVarArgs) {
            "Unexpected lookup declaration: " + m.enclosingElement + "#" + m.simpleName
        }
        return n
    }
    private fun receiver(n: MethodInvocationTree) = (n.methodSelect as MemberSelectTree).expression
    private fun expression(s: StatementTree) = (s as ExpressionStatementTree).expression
    private fun guard(s: StatementTree): IfTree {
        val n = s as IfTree
        require(n.elseStatement == null && (n.thenStatement as BlockTree).statements.size == 1)
        return n
    }

    fun bind(): List<String> {
        val c = u.typeDecls.single() as ClassTree
        require(index.modifiers == setOf(Modifier.PUBLIC) || index.modifiers == setOf(Modifier.PUBLIC, Modifier.FINAL))
        require(c.typeParameters.isEmpty() && c.extendsClause == null && c.implementsClause.isEmpty() &&
            c.members.all { it is VariableTree || it is MethodTree })
        val concrete = records.filter { Modifier.ABSTRACT !in it.modifiers }.toSet()
        for (field in c.members.filterIsInstance<VariableTree>()) {
            val symbol = sym(field)
            val type = symbol.asType() as DeclaredType
            val fresh = field.initializer as NewClassTree
            require(symbol.modifiers == fixed && field.modifiers.annotations.isEmpty() &&
                type.asElement() == task.elements.getTypeElement(map) &&
                type.typeArguments.size == 2 && type.typeArguments.first().toString() == id &&
                fresh.classBody == null && fresh.enclosingExpression == null &&
                fresh.arguments.isEmpty() && fresh.typeArguments.isEmpty() &&
                sym(fresh).enclosingElement == task.elements.getTypeElement("java.util.HashMap"))
            val value = (type.typeArguments.last() as DeclaredType).asElement() as TypeElement
            require(value in concrete && maps.put(symbol, value) == null)
            roles.add("map:" + field.name + ":" + value.qualifiedName)
        }
        require(maps.size in 2..48 && maps.values.toSet() == concrete && maps.size == concrete.size)
        var reload = false
        var constructors = 0
        for (n in c.members.filterIsInstance<MethodTree>()) {
            val m = sym(n) as ExecutableElement
            if (m.kind == ElementKind.CONSTRUCTOR) {
                require(trees.sourcePositions.getEndPosition(u, n) == -1L)
                constructors++
                continue
            }
            require(m.modifiers == plain && m.thrownTypes.isEmpty() && m.typeParameters.isEmpty() &&
                !m.isVarArgs && n.receiverParameter == null)
            val code = requireNotNull(n.body).statements
            if (m.returnType.kind == TypeKind.VOID) {
                require(!reload && m.parameters.isEmpty() && m.annotationMirrors.isEmpty() && code.size == 2 * maps.size)
                roles.add("reload:" + m.simpleName)
                for (i in code.indices step 2) fill(code[i], code[i + 1])
                reload = true
            } else getter(m, code)
        }
        require(constructors == 1 && reload && rebuilt == maps.keys && observed == maps.keys &&
            roles.any { it.startsWith("entity:") } && roles.any { it.startsWith("item:") })
        return roles
    }

    private fun fill(clear: StatementTree, loop: StatementTree) {
        val key = ref(receiver(call(expression(clear), map, "clear", 0)))
        val record = maps.getValue(key)
        require(rebuilt.add(key))
        val each = loop as EnhancedForLoopTree
        val getter = call(each.expression, "net.minecraftforge.common.ForgeConfigSpec.ConfigValue", "get", 0)
        val list = receiver(getter) as MemberSelectTree
        val root = list.expression as MemberSelectTree
        val field = sym(list)
        require(ref(root.expression) == roots.owner && config.add(field))
        roots.source(sym(root), field)
        val token = sym(each.variable)
        require(token.asType().toString() == "java.lang.String" && token.annotationMirrors.isEmpty())
        val block = (each.statement as BlockTree).statements
        require(block.size == 2)
        val local = block.first() as VariableTree
        val value = sym(local)
        val factory = local.initializer as MethodInvocationTree
        val m = sym(factory) as ExecutableElement
        require(task.types.isSameType(value.asType(), record.asType()) && value.annotationMirrors.isEmpty() &&
            factory.typeArguments.isEmpty() && ref(receiver(factory)) == record &&
            ref(factory.arguments.single()) == token && m.enclosingElement == record &&
            Modifier.STATIC in m.modifiers && m.parameters.single().asType().toString() == "java.lang.String" &&
            task.types.isSameType(m.returnType, record.asType()))
        val test = guard(block.last())
        val binary = (test.condition as ParenthesizedTree).expression as BinaryTree
        require(binary.kind == Tree.Kind.NOT_EQUAL_TO && ref(binary.leftOperand) == value &&
            binary.rightOperand.kind == Tree.Kind.NULL_LITERAL)
        val statement = (test.thenStatement as BlockTree).statements.single()
        val insert = call(expression(statement), map, "computeIfAbsent", 2)
        val registry = insert.arguments.first() as MemberSelectTree
        val entry = sym(registry)
        val fn = insert.arguments.last() as LambdaExpressionTree
        require(ref(receiver(insert)) == key && ref(registry.expression) == value &&
            entry.enclosingElement in records && entry.modifiers == setOf(Modifier.PUBLIC, Modifier.FINAL) &&
            entry.asType().toString() == id && fn.parameters.size == 1 && ref(fn.body) == value)
        roles.add("insert:" + key.simpleName + ":" + field.enclosingElement + "#" + field.simpleName +
            ":" + m.simpleName + ":" + entry.enclosingElement + "#" + entry.simpleName)
    }

    private fun getter(m: ExecutableElement, code: List<StatementTree>) {
        val param = m.parameters.single()
        require(m.annotationMirrors.single().annotationType.toString() == "javax.annotation.Nullable" &&
            param.annotationMirrors.isEmpty())
        val lookup = call((code.last() as ReturnTree).expression, map, "get", 1)
        val key = ref(receiver(lookup))
        require(observed.add(key) && task.types.isSameType(m.returnType, maps.getValue(key).asType()))
        val name = call(lookup.arguments.single(), "net.minecraftforge.registries.ForgeRegistryEntry", "getRegistryName", 0)
        require((sym(name) as ExecutableElement).returnType.toString() == id)
        val kind = when (param.asType().toString()) {
            entity -> {
                require(code.size == 1)
                val access = call(receiver(name), entity, "getType", 0)
                require(ref(receiver(access)) == param)
                "entity"
            }
            stack -> {
                require(code.size == 2)
                val test = guard(code.first())
                val check = call((test.condition as ParenthesizedTree).expression, stack, "isEmpty", 0)
                val empty = (test.thenStatement as BlockTree).statements.single() as ReturnTree
                require(ref(receiver(check)) == param && empty.expression.kind == Tree.Kind.NULL_LITERAL)
                val access = call(receiver(name), stack, "getItem", 0)
                require(ref(receiver(access)) == param)
                "item"
            }
            else -> error("Unbound registry projection")
        }
        roles.add(kind + ":" + key.simpleName + ":" + m.simpleName + ":" + m.returnType)
    }
}
