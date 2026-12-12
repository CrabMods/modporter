package com.modporter.rules.forge1165to1182

import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import javax.lang.model.element.*
import javax.lang.model.type.TypeKind
import javax.lang.model.type.TypeMirror

/**
 * A stock builder records an empty String comment as "No comment", but reports it
 * as malformed. A user subclass can observe the original argument. Only opt in a
 * fresh, direct configure(C::new) graph. The public constructors still pass "".
 * No new builder subtype: ConfigValue.next() exposes the original receiver.
 */
internal class Forge1165ConfigDeclarationBindings(
    private val task: JavacTask, private val trees: Trees, private val old: Boolean,
) {
    data class Edit(val start: Int, val end: Int, val replacement: String)
    data class Binding(val site: Tree, val role: String?, val edits: List<Edit>)

    // These are exact field symbols from this task, not names. A new
    // direct definition is admissible only if the subscriber reads it.
    class SubscriberFields {
        val directRates = mutableSetOf<Element>()
        val directFlags = mutableSetOf<Element>()
        val declaredFlags = mutableSetOf<Element>()
    }

    private val builder = native("net.minecraftforge.common.ForgeConfigSpec.Builder")
    private val string = native("java.lang.String")
    private val base = native("java.lang.Object")
    private val function = native("java.util.function.Function")
    private fun native(key: String) = requireNotNull(task.elements.getTypeElement(key)).also {
        require(trees.getPath(it) == null && Modifier.PUBLIC in it.modifiers)
    }
    private fun same(t: TypeMirror, type: TypeElement) =
        t.kind == TypeKind.DECLARED && task.types.isSameType(t, type.asType())

    private fun stock(symbol: Element?, name: String) =
        symbol is ExecutableElement && symbol.enclosingElement == builder &&
            symbol.simpleName.contentEquals(name) && Modifier.PUBLIC in symbol.modifiers &&
            Modifier.STATIC !in symbol.modifiers

    private val comment = builder.enclosedElements.filterIsInstance<ExecutableElement>().single {
        stock(it, "comment") && !it.isVarArgs && it.parameters.size == 1 &&
            same(it.parameters[0].asType(), string) && same(it.returnType, builder)
    }
    private val configure = builder.enclosedElements.filterIsInstance<ExecutableElement>().single {
        stock(it, "configure") && it.parameters.size == 1 &&
            task.types.isSameType(task.types.erasure(it.parameters[0].asType()), task.types.erasure(function.asType()))
    }

    fun inspect(unit: CompilationUnitTree, text: String): Binding? = inspect(unit, text, false)

    fun inspect(unit: CompilationUnitTree, text: String, allowDirectInteger: Boolean): Binding? =
        inspect(unit, text, allowDirectInteger, null)

    fun inspect(unit: CompilationUnitTree, text: String, allowDirectInteger: Boolean,
                subscriber: SubscriberFields?): Binding? {
        val constructors = linkedMapOf<TypeElement, MutableList<TreePath>>()
        val uses = linkedMapOf<Element, MutableList<TreePath>>()
        val references = mutableListOf<TreePath>()
        val allocations = mutableListOf<TreePath>()
        val blank = mutableListOf<TreePath>()
        val roots = mutableListOf<TreePath>()
        object : TreePathScanner<Unit, Unit>() {
            override fun visitMethod(t: MethodTree, x: Unit) {
                val ctor = trees.getElement(currentPath) as? ExecutableElement
                if (ctor?.kind == ElementKind.CONSTRUCTOR &&
                    ctor.parameters.firstOrNull()?.let { same(it.asType(), builder) } == true) {
                    constructors.getOrPut(ctor.enclosingElement as TypeElement) { mutableListOf() }.add(currentPath)
                }
                super.visitMethod(t, x)
            }
            override fun visitNewClass(t: NewClassTree, x: Unit) {
                allocations.add(currentPath)
                super.visitNewClass(t, x)
            }
            override fun visitMemberReference(t: MemberReferenceTree, x: Unit) {
                if (t.mode == MemberReferenceTree.ReferenceMode.NEW) references.add(currentPath)
                super.visitMemberReference(t, x)
            }
            override fun visitIdentifier(t: IdentifierTree, x: Unit) {
                val symbol = trees.getElement(currentPath)
                if (symbol?.kind == ElementKind.PARAMETER) uses.getOrPut(symbol) { mutableListOf() }.add(currentPath)
                super.visitIdentifier(t, x)
            }
            override fun visitMethodInvocation(t: MethodInvocationTree, x: Unit) {
                val method = trees.getElement(currentPath)
                if (method == configure) roots.add(currentPath)
                val arg = t.arguments.singleOrNull()
                if (method == comment && if (old) (arg as? LiteralTree)?.value == ""
                    else (arg as? IdentifierTree)?.name?.contentEquals(parameter) == true) blank.add(currentPath)
                super.visitMethodInvocation(t, x)
            }
        }.scan(unit, Unit)
        val site = blank.firstOrNull()?.leaf ?: return null
        val plan = Planner(unit, text, constructors, uses, blank, roots, references, allocations, allowDirectInteger, subscriber)
        return try {
            plan.prove(site)
        } catch (failure: IllegalArgumentException) {
            if (subscriber != null) throw failure
            Binding(site, null, emptyList())
        }
    }

    private inner class Planner(
        val unit: CompilationUnitTree, val text: String,
        val ctors: Map<TypeElement, List<TreePath>>, val uses: Map<Element, List<TreePath>>,
        val blanks: List<TreePath>, val roots: List<TreePath>, val references: List<TreePath>,
        val allocations: List<TreePath>, val allowDirectInteger: Boolean,
        val subscriber: SubscriberFields?,
    ) {
        private val edits = mutableListOf<Edit>()
        private val linked = linkedMapOf<TypeElement, ExecutableElement>()
        private val edges = linkedMapOf<TypeElement, MutableList<TypeElement>>()
        private val blanksSeen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree, Boolean>())
        private val creations = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree, Boolean>())
        private val proof = mutableListOf<String>()
        private fun begin(t: Tree) = trees.sourcePositions.getStartPosition(unit, t).toInt().also { require(it in text.indices) }
        private fun end(t: Tree) = trees.sourcePositions.getEndPosition(unit, t).toInt().also { require(it in 1..text.length) }
        private fun raw(t: Tree) = text.substring(begin(t), end(t))
        private fun sym(path: TreePath) = requireNotNull(trees.getElement(path))
        private fun method(path: TreePath) = requireNotNull(sym(path) as? ExecutableElement)
        private fun name(type: TypeElement) = task.elements.getBinaryName(type).toString()
        private fun parent(path: TreePath) = requireNotNull(path.parentPath)

        fun prove(site: Tree): Binding {
            require(roots.isNotEmpty() && ctors.isNotEmpty() && ctors.size <= 64 && blanks.size <= 1024)
            if (old) require(parameter !in text && argument !in text && "\\u" !in text)
            for ((owner, paths) in ctors) {
                require(owner.kind == ElementKind.CLASS && owner.nestingKind == NestingKind.MEMBER &&
                    Modifier.STATIC in owner.modifiers && Modifier.ABSTRACT !in owner.modifiers &&
                    owner.typeParameters.isEmpty() && same(owner.superclass, base) && owner.interfaces.isEmpty() &&
                    owner.enclosedElements.count { it.kind == ElementKind.CONSTRUCTOR } == paths.size &&
                    paths.size == if (old) 1 else 2)
                edges[owner] = mutableListOf()
                val public = requireNotNull(paths.singleOrNull { Modifier.PUBLIC in method(it).modifiers })
                val actual = if (old) public else requireNotNull(paths.singleOrNull { Modifier.PRIVATE in method(it).modifiers })
                val ctor = method(actual)
                require(ctor.parameters.size in (if (old) 1..23 else 2..24) && !ctor.isVarArgs && ctor.typeParameters.isEmpty() &&
                    ctor.thrownTypes.isEmpty() && ctor.annotationMirrors.isEmpty() &&
                    ctor.parameters.all { it.annotationMirrors.isEmpty() } &&
                    (actual.leaf as MethodTree).receiverParameter == null)
                linked[owner] = ctor
                val original = method(public)
                proof.add(name(owner) + original.parameters.joinToString(",", "(", ")") { it.asType().toString() })
                if (old) overload(owner, public, original) else verifyOverload(public, ctor)
            }
            val entries = roots.mapTo(linkedSetOf()) { entry(it) }
            // A second constructor reference in the same nest could gain an overload
            // and silently select a different functional-interface consumer.
            for (reference in references) {
                if (method(reference).enclosingElement in linked.keys) {
                    require(old && roots.any { (it.leaf as MethodInvocationTree).arguments.single() === reference.leaf })
                }
            }
            for ((owner, ctor) in linked) {
                val path = requireNotNull(ctors[owner]?.singleOrNull { method(it) == ctor })
                val body = requireNotNull((path.leaf as MethodTree).body)
                val calls = uses[ctor.parameters.first()].orEmpty()
                require(calls.isNotEmpty())
                for (call in calls) follow(owner, ctor, call, body)
            }
            // A bypassed public constructor still owns its caller-supplied behavior;
            // it cannot be used as evidence that a stock declaration is closed.
            require(allocations.all { method(it).enclosingElement !in linked.keys || it.leaf in creations })
            val reached = mutableSetOf<TypeElement>()
            val path = mutableSetOf<TypeElement>()
            fun verify(owner: TypeElement) {
                require(path.add(owner))
                if (reached.add(owner)) for (child in edges.getValue(owner)) verify(child)
                path.remove(owner)
            }
            entries.forEach(::verify)
            require(reached == linked.keys && blanksSeen.size == blanks.size && blanks.all { it.leaf in blanksSeen })
            return Binding(site, "stock-declarations:" + proof.joinToString("|"), edits)
        }

        private fun overload(owner: TypeElement, path: TreePath, ctor: ExecutableElement) {
            val declaration = path.leaf as MethodTree
            val brace = begin(requireNotNull(declaration.body))
            val line = text.lastIndexOf('\n', begin(declaration)).let { if (it < 0) 0 else it + 1 }
            val indent = text.substring(line, begin(declaration)).takeWhile { it == ' ' || it == '\t' }
            val newline = if ("\r\n" in text) "\r\n" else "\n"
            val args = ctor.parameters.joinToString(", ") { it.simpleName.toString() }
            val signature = text.substring(begin(declaration.parameters.first()), end(declaration.parameters.last()))
            require(text[brace] == '{' && signature.none { it in "/\\@{}" })
            val prefix = "{" + newline + indent + "    this(" + args + ", \"\");" + newline + indent + "}" +
                newline + indent + "private " + owner.simpleName + "(" + signature +
                ", java.lang.String " + parameter + ") {"
            edits.add(Edit(brace, brace + 1, prefix))
        }

        private fun verifyOverload(public: TreePath, privateCtor: ExecutableElement) {
            val original = method(public)
            val args = privateCtor.parameters
            require(args.size == original.parameters.size + 1 && same(args.last().asType(), string) &&
                args.last().simpleName.contentEquals(parameter) &&
                original.parameters.indices.all { task.types.isSameType(original.parameters[it].asType(), args[it].asType()) })
            val body = requireNotNull((public.leaf as MethodTree).body)
            val line = requireNotNull(body.statements.singleOrNull() as? ExpressionStatementTree)
            val call = requireNotNull(line.expression as? MethodInvocationTree)
            val target = TreePath(TreePath(TreePath(public, body), line), call)
            require(sym(target) == privateCtor && call.arguments.size == args.size &&
                raw(call.arguments.last()) == "\"\"" && original.parameters.indices.all {
                    sym(TreePath(target, call.arguments[it])) == original.parameters[it]
                })
        }

        private fun entry(path: TreePath): TypeElement {
            val call = path.leaf as MethodInvocationTree
            val selection = requireNotNull(call.methodSelect as? MemberSelectTree)
            val fresh = requireNotNull(selection.expression as? NewClassTree)
            require(fresh.arguments.isEmpty() && fresh.classBody == null && fresh.enclosingExpression == null &&
                method(TreePath(TreePath(path, selection), fresh)).enclosingElement == builder &&
                call.arguments.size == 1 && call.typeArguments.isEmpty())
            val local = parent(path)
            require((local.leaf as? VariableTree)?.initializer === call &&
                (parent(local).leaf as? BlockTree)?.isStatic == true)
            val fn = TreePath(path, call.arguments.single())
            val ctr = if (old) {
                val ref = requireNotNull(fn.leaf as? MemberReferenceTree)
                require(ref.mode == MemberReferenceTree.ReferenceMode.NEW && ref.typeArguments.isNullOrEmpty() &&
                    ref.qualifierExpression is IdentifierTree)
                val constructor = method(fn)
                val type = constructor.enclosingElement as TypeElement
                require(raw(ref) == type.simpleName.toString() + "::new")
                val explicit = argument + " -> new " + type.simpleName + "(" + argument + ", \"No comment\")"
                edits.add(Edit(begin(ref), end(ref), explicit))
                constructor
            } else {
                val lambda = requireNotNull(fn.leaf as? LambdaExpressionTree)
                val formal = requireNotNull(lambda.parameters.singleOrNull())
                val body = requireNotNull(lambda.body as? NewClassTree)
                val create = TreePath(fn, body)
                require(body.arguments.size == 2 && body.classBody == null &&
                    sym(TreePath(create, body.arguments.first())) == sym(TreePath(fn, formal)) &&
                    raw(body.arguments.last()) == "\"No comment\"")
                creations.add(body)
                method(create)
            }
            val owner = ctr.enclosingElement as TypeElement
            require(ctr == linked[owner] && ctr.parameters.size == if (old) 1 else 2)
            proof.add("entry:" + name(owner))
            return owner
        }

        private fun follow(owner: TypeElement, ctor: ExecutableElement, use: TreePath, body: BlockTree) {
            val step = parent(use)
            when (val token = step.leaf) {
                is NewClassTree -> {
                    val childCtor = method(step)
                    val child = childCtor.enclosingElement as TypeElement
                    require(childCtor == linked[child] && token.arguments.firstOrNull() === use.leaf &&
                        token.enclosingExpression == null && token.classBody == null && token.typeArguments.isEmpty())
                    assigned(parent(step), token, body, owner)
                    creations.add(token)
                    if (old) {
                        val last = end(token) - 1
                        require(text[last] == ')')
                        edits.add(Edit(last, last, ", " + parameter))
                    } else require(sym(TreePath(step, token.arguments.last())) == ctor.parameters.last())
                    edges.getValue(owner).add(child)
                    proof.add(name(owner) + ">" + name(child))
                }
                is MemberSelectTree -> {
                    val invoke = parent(step)
                    val call = requireNotNull(invoke.leaf as? MethodInvocationTree)
                    require(token.expression === use.leaf && call.methodSelect === token && call.typeArguments.isEmpty())
                    if (stock(sym(invoke), "pop") && call.arguments.isEmpty()) {
                        statement(parent(invoke), call, body)
                        proof.add("pop")
                        return
                    }
                    // A direct double is admitted only for a field whose live read
                    // will be bound by the subscriber in this same compiler task.
                    if (subscriber != null && stock(sym(invoke), "defineInRange") &&
                        method(invoke).returnType.toString() == "net.minecraftforge.common.ForgeConfigSpec.DoubleValue") {
                        val definition = method(invoke)
                        require(!definition.isVarArgs && definition.parameters.size == 4 &&
                            same(definition.parameters.first().asType(), string) &&
                            definition.parameters.drop(1).all { it.asType().kind == TypeKind.DOUBLE } &&
                            same(definition.returnType, native("net.minecraftforge.common.ForgeConfigSpec.DoubleValue")) &&
                            call.arguments.size == 4 && (call.arguments.first() as? LiteralTree)?.value is String &&
                            call.arguments.drop(1).all { (it as? LiteralTree)?.value is Double }) {
                            "A direct rate needs a literal key, default, lower and upper bound"
                        }
                        val field = assigned(parent(invoke), call, body, owner)
                        require(subscriber.directRates.add(field))
                        proof.add(name(owner) + ":defineInRange:direct-double:" + field.simpleName)
                        return
                    }
                    if (subscriber != null && stock(sym(invoke), "define")) {
                        require(literalFlag(invoke)) { "A direct flag needs a literal key and boolean default" }
                        val field = assigned(parent(invoke), call, body, owner)
                        require(subscriber.declaredFlags.add(field) && subscriber.directFlags.add(field))
                        proof.add(name(owner) + ":define:direct-boolean:" + field.simpleName)
                        return
                    }
                    // Some leaf sections define an integer with no preceding comment.
                    // Preserve that absence; never synthesize a comment call for it.
                    if (allowDirectInteger && stock(sym(invoke), "defineInRange")) {
                        val definition = method(invoke)
                        require(!definition.isVarArgs && definition.parameters.size == 4 &&
                            same(definition.parameters.first().asType(), string) &&
                            definition.parameters.drop(1).all { it.asType().kind == TypeKind.INT } &&
                            same(definition.returnType, native("net.minecraftforge.common.ForgeConfigSpec.IntValue")) &&
                            call.arguments.size == 4 && (call.arguments.first() as? LiteralTree)?.value is String &&
                            call.arguments.drop(1).all { (it as? LiteralTree)?.value is Int })
                        assigned(parent(invoke), call, body, owner)
                        proof.add(name(owner) + ":defineInRange:direct-int")
                        return
                    }
                    require(sym(invoke) == comment)
                    val arg = call.arguments.single()
                    val blank = if (old) (arg as? LiteralTree)?.value == "" else arg is IdentifierTree &&
                        sym(TreePath(invoke, arg)) == ctor.parameters.last()
                    if (blank) {
                        blanksSeen.add(call)
                        if (old) {
                            require(raw(arg) == "\"\"")
                            edits.add(Edit(begin(arg), end(arg), parameter))
                        }
                    } else require((arg as? LiteralTree)?.value is String)
                    val select = parent(invoke)
                    val member = requireNotNull(select.leaf as? MemberSelectTree)
                    val terminal = parent(select)
                    val method = requireNotNull(terminal.leaf as? MethodInvocationTree)
                    val op = member.identifier.toString()
                    require(member.expression === call && method.methodSelect === member && stock(sym(terminal), op))
                    if (op == "push") statement(parent(terminal), method, body) else {
                        require(op in setOf("define", "defineList", "defineInRange"))
                        val field = assigned(parent(terminal), method, body, owner)
                        if (subscriber != null && op == "define" && literalFlag(terminal)) {
                            require(subscriber.declaredFlags.add(field))
                        }
                    }
                    proof.add(name(owner) + ":" + op + ":" + if (blank) "empty" else "literal")
                }
                else -> throw IllegalArgumentException("Builder alias or escape")
            }
        }

        private fun literalFlag(path: TreePath): Boolean {
            val definition = method(path)
            val args = (path.leaf as MethodInvocationTree).arguments
            return stock(definition, "define") && !definition.isVarArgs &&
                definition.parameters.size == 2 && same(definition.parameters.first().asType(), string) &&
                definition.parameters.last().asType().kind == TypeKind.BOOLEAN &&
                same(definition.returnType, native("net.minecraftforge.common.ForgeConfigSpec.BooleanValue")) &&
                args.size == 2 && (args.first() as? LiteralTree)?.value is String &&
                (args.last() as? LiteralTree)?.value is Boolean
        }

        private fun statement(path: TreePath, value: Tree, body: BlockTree) {
            require((path.leaf as? ExpressionStatementTree)?.expression === value && parent(path).leaf === body)
        }

        private fun assigned(path: TreePath, value: Tree, body: BlockTree, owner: TypeElement): Element {
            val assignment = requireNotNull(path.leaf as? AssignmentTree)
            val field = requireNotNull(assignment.variable as? MemberSelectTree)
            val receiver = requireNotNull(field.expression as? IdentifierTree)
            val symbol = sym(TreePath(path, field))
            require(assignment.expression === value && receiver.name.contentEquals("this") &&
                symbol.kind == ElementKind.FIELD && symbol.enclosingElement == owner && Modifier.FINAL in symbol.modifiers)
            statement(parent(path), assignment, body)
            return symbol
        }
    }

    private companion object {
        const val parameter = "__mpConfigComment"
        const val argument = "__mpConfigBuilder"
    }
}
