package com.modporter.rules.forge1165to1182

import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind

/**
 * Static root -> configure(...) -> final getLeft field -> final list field.
 * Reuse the stock constructor proof, then tie the actual reader fields to it.
 * No registerConfig event, config file or side is invented by this proof.
 */
internal class Forge1165ConfigSlotDefinitions(
    private val task: JavacTask, private val trees: Trees, private val old: Boolean,
    private val u: CompilationUnitTree, val owner: TypeElement,
    private val allowDirectInteger: Boolean = false,
) : TreePathScanner<Unit, Unit>() {
    private val spec = "net.minecraftforge.common.ForgeConfigSpec"
    private val builder = spec + ".Builder"
    private val pair = "org.apache.commons.lang3.tuple.Pair"
    private val lists = "com.google.common.collect.Lists"
    private val fields = mutableSetOf<Element>()
    private val roots = mutableMapOf<Element, Tree>()
    private val left = linkedMapOf<Element, Element>()
    private val right = mutableMapOf<Element, Element>()
    val roles = mutableListOf<String>()
    private val pub = setOf(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
    private val fixed = setOf(Modifier.PUBLIC, Modifier.FINAL)
    private fun sym(p: TreePath) = requireNotNull(trees.getElement(p))
    private fun type(e: Element) = (e.asType() as DeclaredType).asElement() as TypeElement
    private fun local(e: Element) = trees.getPath(e) != null
    private fun label(e: Element) = e.enclosingElement.toString() + "#" + e.simpleName

    private val subscriber = Forge1165ConfigDeclarationBindings.SubscriberFields()

    fun bind(text: String) = bind(text, false)

    fun bind(text: String, bindSubscriber: Boolean) = bindRoot(text, bindSubscriber, true)

    // An armor profile identifies its material sections via resolved fields,
    // not by an unrelated registry name list. All other profiles still need it.
    fun materialRoot(text: String) = bindRoot(text, false, false)

    fun materialSection(root: Element, section: Element) {
        require(root in left && section.modifiers == fixed && section.enclosingElement == type(root) &&
            type(section).enclosingElement == type(root) && local(type(section))) {
            "Expected a material section belonging to the configured root"
        }
    }

    private fun bindRoot(text: String, bindSubscriber: Boolean, list: Boolean): Forge1165ConfigDeclarationBindings.Binding {
        require(u.imports.all { it.qualifiedIdentifier.toString() in setOf("java.util.Arrays", "java.util.List", lists, pair, spec) })
        val stock = requireNotNull(Forge1165ConfigDeclarationBindings(task, trees, old).inspect(
            u, text, allowDirectInteger, if (bindSubscriber) subscriber else null
        ))
        require(stock.role != null && stock.edits.isNotEmpty() == old)
        scan(u, Unit)
        require(roots.isNotEmpty() && left.values.toSet() == roots.keys && right.values.toSet() == roots.keys &&
            left.size == roots.size && right.size == roots.size && (!list || fields.isNotEmpty()))
        for ((f, v) in left) {
            val args = (v.asType() as DeclaredType).typeArguments
            require(args.size == 2 && task.types.isSameType(f.asType(), args[0]) &&
                args[1].toString() == spec && type(f).enclosingElement == owner)
            roles.add("root:" + label(f) + ":" + f.asType() + ":" + label(right.keys.single { right[it] == v }))
        }
        return stock
    }

    fun source(root: Element, field: Element) {
        require(root in left && field in fields && type(root) == field.enclosingElement) {
            "List is not on a matching stock configuration root"
        }
    }

    /** A final section created on the same builder, followed by a direct
     * stock integer definition. No null/default fallbacks or alias fields. */
    fun integer(root: Element, section: Element, field: Element) =
        checkInteger(root, section, field, false)

    fun equippedInteger(root: Element, section: Element, field: Element) =
        checkInteger(root, section, field, true)

    fun eventDouble(root: Element, section: Element, field: Element) {
        checkNumber(root, section, field, true, spec + ".DoubleValue")
        subscriber.directRates.remove(field)
    }

    fun finishSubscriber() {
        require(subscriber.directFlags.isEmpty()) { "A direct flag is not consumed by the bound subscriber" }
        require(subscriber.directRates.isEmpty()) { "A direct rate is not consumed by the bound subscriber" }
    }

    fun eventFlag(root: Element, field: Element) {
        require(root in left && field.modifiers == fixed && field.enclosingElement == type(root) &&
            field.asType().toString() == spec + ".BooleanValue" && field in subscriber.declaredFlags) {
            "The subscriber flag must be defined by its own bound configuration builder"
        }
        subscriber.directFlags.remove(field)
    }

    private fun checkInteger(root: Element, section: Element, field: Element, equipped: Boolean) =
        checkNumber(root, section, field, equipped, spec + ".IntValue")

    private fun checkNumber(root: Element, section: Element, field: Element, equipped: Boolean, value: String) {
        require(root in left && section.modifiers == fixed && field.modifiers == fixed &&
            section.enclosingElement == type(root) && field.enclosingElement == type(section) &&
            type(section).enclosingElement == type(root) && field.asType().toString() == value)
        fun element(n: Tree) = sym(requireNotNull(TreePath.getPath(u, n)))
        fun assignment(f: Element): Pair<Element, ExpressionTree> {
            val here = requireNotNull(trees.getTree(f.enclosingElement) as? ClassTree)
            val (ctor, line) = here.members.filterIsInstance<MethodTree>().filter { it.returnType == null }.flatMap { n ->
                n.body.statements.mapNotNull { statement ->
                    val op = (statement as? ExpressionStatementTree)?.expression as? AssignmentTree
                    if (op != null && element(op.variable) == f) n to op else null
                }
            }.single()
            val self = line.variable as MemberSelectTree
            val arg = element(ctor.parameters.first())
            require(self.expression.toString() == "this" && arg.asType().toString() == builder)
            return arg to line.expression
        }
        val (outer, init) = assignment(section)
        val create = init as NewClassTree
        require(create.classBody == null && element(create).enclosingElement == type(section) &&
            create.arguments.first() is IdentifierTree && element(create.arguments.first()) == outer)
        val (inner, source) = assignment(field)
        val definition = source as MethodInvocationTree
        val define = element(definition) as ExecutableElement
        require(define.enclosingElement == task.elements.getTypeElement(builder) &&
            define.simpleName.contentEquals("defineInRange") && define.returnType.toString() == value &&
            definition.arguments.size == 4 && definition.arguments.all { it is LiteralTree })
        val chain = (definition.methodSelect as MemberSelectTree).expression
        val base = if (chain is MethodInvocationTree) {
            val comment = element(chain) as ExecutableElement
            require(comment.enclosingElement == define.enclosingElement && comment.simpleName.contentEquals("comment") &&
                chain.arguments.size == 1)
            val argument = chain.arguments.single()
            if (argument !is LiteralTree) {
                // The declaration binder has already proved the fresh builder,
                // root argument, delegation and every propagation edge. Only its
                // last parameter on this exact private constructor can be used.
                require(equipped && !old && argument is IdentifierTree)
                val ctor = inner.enclosingElement as ExecutableElement
                val supplied = element(argument)
                require(ctor.kind == ElementKind.CONSTRUCTOR && ctor.modifiers == setOf(Modifier.PRIVATE) &&
                    ctor.parameters.size >= 2 && ctor.parameters.first() == inner && ctor.parameters.last() == supplied &&
                    supplied.simpleName.contentEquals("__mpConfigComment") && supplied.asType().toString() == "java.lang.String")
            }
            (chain.methodSelect as MemberSelectTree).expression
        } else chain
        require(base is IdentifierTree && element(base) == inner)
    }

    override fun visitClass(n: ClassTree, x: Unit) {
        val self = sym(currentPath) as TypeElement
        require(n.kind == Tree.Kind.CLASS && n.extendsClause == null && n.implementsClause.isEmpty() &&
            n.typeParameters.isEmpty() && n.modifiers.annotations.isEmpty() &&
            self.modifiers.all { it in setOf(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL) } &&
            (self == owner || Modifier.STATIC in self.modifiers))
        super.visitClass(n, x)
    }

    override fun visitMethod(n: MethodTree, x: Unit) {
        val m = sym(currentPath) as ExecutableElement
        require(m.annotationMirrors.isEmpty() && n.typeParameters.isEmpty() && n.throws.isEmpty())
        if (m.kind == ElementKind.CONSTRUCTOR) {
            require(m.enclosingElement == owner && trees.sourcePositions.getEndPosition(u, n) == -1L ||
                m.enclosingElement != owner && m.parameters.firstOrNull()?.asType().toString() == builder)
        } else {
            val r = requireNotNull(n.body?.statements?.singleOrNull() as? ReturnTree)
            require(m.enclosingElement == owner && m.modifiers == setOf(Modifier.PUBLIC, Modifier.STATIC) &&
                m.returnType.kind == TypeKind.BOOLEAN && m.parameters.isEmpty() && r.expression is MethodInvocationTree)
        }
        super.visitMethod(n, x)
    }

    override fun visitVariable(n: VariableTree, x: Unit) {
        val v = sym(currentPath)
        require(n.modifiers.annotations.isEmpty())
        if (v.kind == ElementKind.FIELD) {
            require(n.initializer == null && v.modifiers == (if (v.enclosingElement == owner) pub else fixed))
            val t = type(v)
            require(t.qualifiedName.toString().let { it == spec || it.startsWith(spec + ".") } ||
                local(t) && t.nestingKind == NestingKind.MEMBER && trees.getPath(t).compilationUnit === u)
        }
        super.visitVariable(n, x)
    }

    override fun visitNewClass(n: NewClassTree, x: Unit) {
        val t = sym(currentPath).enclosingElement as TypeElement
        require(n.classBody == null && n.enclosingExpression == null &&
            (t.qualifiedName.toString() == builder || local(t) && trees.getPath(t).compilationUnit === u))
        super.visitNewClass(n, x)
    }

    override fun visitMemberReference(n: MemberReferenceTree, x: Unit) {
        require(old && n.mode == MemberReferenceTree.ReferenceMode.NEW &&
            trees.getPath(sym(currentPath).enclosingElement)?.compilationUnit === u)
        super.visitMemberReference(n, x)
    }

    override fun visitLambdaExpression(n: LambdaExpressionTree, x: Unit) {
        require(n.parameters.size == 1 && ((n.body as? LiteralTree)?.value == true ||
            !old && n.body is NewClassTree))
        super.visitLambdaExpression(n, x)
    }

    override fun visitMethodInvocation(n: MethodInvocationTree, x: Unit) {
        val m = sym(currentPath) as ExecutableElement
        val t = m.enclosingElement as TypeElement
        val key = m.simpleName.toString()
        val target = t.qualifiedName.toString()
        when {
            m.kind == ElementKind.CONSTRUCTOR -> require(target == "java.lang.Object" ||
                !old && local(t) && trees.getPath(t).compilationUnit === u)
            target == builder -> {
                require(key in setOf("configure", "comment", "define", "defineList", "defineInRange", "push", "pop"))
                if (key == "configure") {
                    val local = currentPath.parentPath
                    val variable = sym(local)
                    val block = local.parentPath
                    require((local.leaf as? VariableTree)?.initializer === n &&
                        variable.kind == ElementKind.LOCAL_VARIABLE && type(variable).qualifiedName.toString() == pair &&
                        Modifier.FINAL in variable.modifiers && (block.leaf as? BlockTree)?.isStatic == true &&
                        sym(block.parentPath) == owner && roots.put(variable, block.leaf) == null)
                } else if (key == "defineList") {
                    require(n.arguments.size == 3 && n.arguments.first() is LiteralTree &&
                        n.arguments[1] is MethodInvocationTree && (n.arguments[2] as? LambdaExpressionTree)?.body is LiteralTree)
                    val assign = currentPath.parentPath
                    val set = assign.leaf as AssignmentTree
                    val field = sym(TreePath(assign, set.variable))
                    if (field.asType().toString() == spec + ".ConfigValue<java.util.List<? extends java.lang.String>>") {
                        val defaults = sym(TreePath(currentPath, n.arguments[1])) as ExecutableElement
                        require(defaults.enclosingElement.toString() == lists && defaults.simpleName.contentEquals("newArrayList") &&
                            (n.arguments[1] as MethodInvocationTree).arguments.all { (it as? LiteralTree)?.value is String } &&
                            field.modifiers == fixed && fields.add(field))
                        roles.add("list:" + label(field))
                    }
                }
            }
            target == pair -> {
                require((key == "getLeft" || key == "getRight") && n.arguments.isEmpty())
                val select = n.methodSelect as MemberSelectTree
                require(select.expression is IdentifierTree)
                val variable = sym(TreePath(TreePath(currentPath, select), select.expression))
                val assign = currentPath.parentPath
                val set = assign.leaf as AssignmentTree
                val field = sym(TreePath(assign, set.variable))
                val line = assign.parentPath
                require(set.expression === n && field.enclosingElement == owner && field.modifiers == pub &&
                    (line.leaf as? ExpressionStatementTree)?.expression === set &&
                    roots.getValue(variable) === line.parentPath.leaf)
                if (key == "getLeft") require(left.put(field, variable) == null)
                else require(field.asType().toString() == spec && right.put(field, variable) == null)
            }
            target == lists -> require(key == "newArrayList")
            target == "java.util.Arrays" -> require(key == "asList")
            target in setOf(spec + ".ConfigValue", spec + ".BooleanValue") ->
                require(key == "get" && n.arguments.isEmpty())
            else -> error("Unknown operation in the configuration declaration")
        }
        super.visitMethodInvocation(n, x)
    }
}
