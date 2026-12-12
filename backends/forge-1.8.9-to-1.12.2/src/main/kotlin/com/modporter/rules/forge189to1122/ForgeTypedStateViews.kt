package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import javax.lang.model.element.*
import javax.lang.model.type.ArrayType
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind
import javax.lang.model.type.TypeMirror

/**
 * Boundary for standalone data records. No arbitrary game consumers, Object sinks or
 * external state producers. Public IBlockState is an isolated data ABI, never a game ABI.
 */
internal object ForgeTypedStateViews {
    const val profile = "forge1122-typed-isolated-state-views-v1"
    const val module = "forge1122-isolated-state-view-runtime/1"
    const val scopeRole = "forge189-data-records-only/no-game-state-transport/1"
    const val sha = "2103ec750a21e8af588e6d8d57b529742438d4c2fc8f47cbbfb6381da57c371e"
    const val prefix = "stateView|"
    const val helper = "com.modporter.runtime.forge1122.stateview.NativeStateViews"
    const val abi = "forge1122-block-state-view/1"
    private const val block = "net.minecraft.block.Block"
    private const val state = "net.minecraft.block.state.IBlockState"
    private const val blocks = "net.minecraft.init.Blocks"
    private const val location = "net.minecraft.util.ResourceLocation"
    private const val registry = "net.minecraftforge.fml.common.registry.GameRegistry"
    private const val data = "net.minecraftforge.fml.common.registry.GameData"
    private const val controlled = "net.minecraftforge.fml.common.registry.FMLControlledNamespacedRegistry"
    private const val str = "java.lang.String"
    private const val builder = "java.lang.StringBuilder"

    data class Site(val from: Int, val to: Int, val line: Int, val role: String, val binding: String)
    fun replacement(role: String): String {
        val parts = role.removePrefix(prefix).split('|')
        require(parts.first() in setOf("initial", "from", "meta"))
        return helper + "." + parts.first() + "(\"$abi\", " + parts.drop(1).joinToString(", ") + ")"
    }

    fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope, text: String, old: Boolean): List<Site> {
        val (file, unit, trees) = scope
        val sites = mutableListOf<Site>()
        fun start(t: Tree) = trees.sourcePositions.getStartPosition(unit, t).toInt()
        fun end(t: Tree) = trees.sourcePositions.getEndPosition(unit, t).toInt()
        fun line(t: Tree) = unit.lineMap.getLineNumber(start(t).toLong().coerceAtLeast(0)).toInt()
        fun hold(t: Tree): Nothing = throw ForgeTypedRegistryFieldPlanner.HeldField(
            file, line(t), "State views require isolated data records; no native world or unknown state transport")
        fun check(t: Tree, valid: Boolean) { if (!valid) hold(t) }
        fun path(t: Tree) = TreePath.getPath(unit, t) ?: hold(t)
        fun symbol(t: Tree) = trees.getElement(path(t)) ?: hold(t)
        fun exact(t: Tree, content: String) {
            val a = start(t)
            val b = end(t)
            check(t, a >= 0 && b in (a + 1)..text.length && text.substring(a, b) == content)
        }
        fun binary(e: Element?, name: String) = e is TypeElement && e.qualifiedName.contentEquals(name) &&
            trees.getPath(e) == null
        fun same(t: Tree, name: String): Boolean {
            val type = trees.getTypeMirror(path(t)) ?: return false
            return if (name == "int") type.kind == TypeKind.INT
                else type is DeclaredType && binary(type.asElement(), name) && type.typeArguments.isEmpty()
        }

        val declaration = unit.typeDecls.singleOrNull() as? ClassTree ?: hold(unit)
        val owner = symbol(declaration) as? TypeElement ?: hold(declaration)
        check(declaration, owner.kind == ElementKind.CLASS && owner.nestingKind == NestingKind.TOP_LEVEL &&
            owner.superclass.toString() == "java.lang.Object" && owner.interfaces.isEmpty() && owner.typeParameters.isEmpty() &&
            declaration.modifiers.annotations.isEmpty() && owner.modifiers.none { it == Modifier.ABSTRACT })
        if (old) check(declaration, "modporter_state_view_1122" !in text && helper !in text)
        val allowed = setOf(block, state, blocks, registry, location, str, builder, "java.lang.Integer", "java.lang.Override") +
            if (old) setOf(data) else setOf(helper, ForgeTypedBlockKeys.helper)
        for (imp in unit.imports) check(imp, !imp.isStatic && imp.qualifiedIdentifier.toString() in allowed)
        fun admissible(type: TypeMirror): Boolean = when (type) {
            is ArrayType -> type.componentType.toString() in setOf(str, block, owner.qualifiedName.toString())
            is DeclaredType -> type.typeArguments.isEmpty() && (type.asElement() == owner ||
                setOf(block, state, str, builder, location).any { binary(type.asElement(), it) })
            else -> type.kind in setOf(TypeKind.BOOLEAN, TypeKind.INT, TypeKind.VOID)
        }
        fun privateField(e: VariableElement) = e.kind == ElementKind.FIELD && e.enclosingElement == owner &&
            e.modifiers - Modifier.FINAL == setOf(Modifier.PRIVATE)
        fun thisOnly(t: Tree) = t is IdentifierTree || t is MemberSelectTree &&
            t.expression is IdentifierTree && (t.expression as IdentifierTree).name.contentEquals("this")

        fun paired(p: TreePath, receiver: VariableElement, input: VariableElement, method: MethodTree) {
            val statements = method.body?.statements ?: hold(p.leaf)
            val here = generateSequence(p) { it.parentPath }.firstOrNull { it.parentPath?.leaf === method.body }
                ?: hold(p.leaf)
            var i = statements.indexOf(here.leaf) - 1
            fun assignment(): AssignmentTree? = (statements.getOrNull(i) as? ExpressionStatementTree)?.expression as? AssignmentTree
            // One optional store of the exact incoming parameter to the record's private state slot.
            assignment()?.let { a ->
                if (same(a.variable, state) && thisOnly(a.variable) && privateField(symbol(a.variable) as? VariableElement ?: hold(a)) &&
                    a.expression is IdentifierTree && symbol(a.expression) == input) i--
            }
            val site = statements.getOrNull(i) ?: hold(p.leaf)
            val expression = if (site is VariableTree) {
                check(site, symbol(site) == receiver)
                site.initializer
            } else {
                val assign = assignment() ?: hold(site)
                check(site, thisOnly(assign.variable) && symbol(assign.variable) == receiver)
                assign.expression
            }
            val call = expression as? MethodInvocationTree ?: hold(site)
            val select = call.methodSelect as? MemberSelectTree ?: hold(site)
            check(site, binary(symbol(call).enclosingElement, state) && select.identifier.contentEquals("getBlock") &&
                select.expression is IdentifierTree && symbol(select.expression) == input && call.arguments.isEmpty())
        }

        fun record(t: MethodInvocationTree, p: TreePath, m: ExecutableElement, op: String) {
            val selector = t.methodSelect as? MemberSelectTree ?: hold(t)
            val declarationPath = generateSequence(p.parentPath) { it.parentPath }.firstOrNull { it.leaf is MethodTree }
                ?: hold(t)
            val host = trees.getElement(declarationPath) as? ExecutableElement ?: hold(t)
            val names = when (op) {
                "meta" -> listOf(state)
                "from" -> listOf("int")
                "initial" -> emptyList()
                else -> hold(t)
            }
            val result = if (op == "meta") "int" else state
            val signature = if (old) names else listOf(str, block) + names
            check(t, m.parameters.map { it.asType().toString() } == signature && t.arguments.size == signature.size &&
                m.returnType.toString() == result && same(t, result) && t.typeArguments.isEmpty() && !m.isVarArgs &&
                m.typeParameters.isEmpty() && host.enclosingElement == owner && !host.isVarArgs &&
                (if (old) Modifier.STATIC !in m.modifiers else Modifier.STATIC in m.modifiers &&
                    binary(symbol(selector.expression), helper) && (t.arguments[0] as? LiteralTree)?.value == abi))
            val edges = mutableListOf<String>()
            fun value(arg: ExpressionTree, type: String): Pair<VariableElement, String> {
                val ref = symbol(arg) as? VariableElement ?: hold(arg)
                check(arg, thisOnly(arg) && ref.asType().toString() == type && same(arg, type))
                if (!privateField(ref)) check(arg, arg is IdentifierTree && ref.enclosingElement == host &&
                    ref.kind in setOf(ElementKind.PARAMETER, ElementKind.LOCAL_VARIABLE))
                val name = (if (arg is MemberSelectTree) "this." else "") + ref.simpleName
                exact(arg, name)
                edges += listOf(ref.kind, ref.simpleName, type, host.parameters.indexOf(ref)).joinToString("/")
                return ref to name
            }
            val (receiver, root) = value(if (old) selector.expression else t.arguments[1], block)
            val args = names.map { type ->
                val (ref, name) = value(t.arguments.last(), type)
                if (op == "meta") {
                    check(t, ref.kind == ElementKind.PARAMETER)
                    paired(p, receiver, ref, declarationPath.leaf as MethodTree)
                }
                name
            }
            val role = "$prefix$op|" + (listOf(root) + args).joinToString("|")
            exact(t, if (old) root + "." + m.simpleName + "(" + args.joinToString() + ")" else replacement(role))
            val sink = when (val dest = p.parentPath.leaf) {
                is AssignmentTree -> {
                    check(t, dest.expression === t && p.parentPath.parentPath.leaf is ExpressionStatementTree)
                    "assign/" + value(dest.variable, result).second
                }
                is VariableTree -> {
                    val local = symbol(dest) as? VariableElement ?: hold(dest)
                    check(t, dest.initializer === t && local.kind == ElementKind.LOCAL_VARIABLE &&
                        local.enclosingElement == host && same(dest.type, result))
                    "local/" + local.simpleName
                }
                is ReturnTree -> {
                    check(t, dest.expression === t && host.returnType.toString() == result)
                    "return"
                }
                else -> hold(t)
            }
            val binding = listOf(owner.qualifiedName, host.simpleName, host.parameters.map { it.asType() },
                host.returnType, edges, sink).joinToString("/")
            sites += Site(start(t), end(t), line(t), role, binding)
        }

        object : TreePathScanner<Unit, Unit>() {
            override fun visitClass(t: ClassTree, v: Unit?) {
                check(t, t === declaration)
                super.visitClass(t, v)
            }
            override fun visitMethod(t: MethodTree, v: Unit?) {
                val method = trees.getElement(currentPath) as? ExecutableElement ?: hold(t)
                check(t, t.body != null && t.throws.isEmpty() && method.typeParameters.isEmpty() &&
                    admissible(method.returnType) && method.parameters.all { admissible(it.asType()) } &&
                    t.modifiers.annotations.all { binary(symbol(it.annotationType), "java.lang.Override") })
                super.visitMethod(t, v)
            }
            override fun visitVariable(t: VariableTree, v: Unit?) {
                val variable = trees.getElement(currentPath) as? VariableElement ?: hold(t)
                check(t, admissible(variable.asType()) && t.modifiers.annotations.isEmpty() &&
                    (variable.kind != ElementKind.FIELD || privateField(variable)))
                super.visitVariable(t, v)
            }
            override fun visitNewClass(t: NewClassTree, v: Unit?) {
                val method = trees.getElement(currentPath) as? ExecutableElement ?: hold(t)
                check(t, binary(method.enclosingElement, builder) && method.parameters.map { it.asType().toString() } == listOf(str))
                super.visitNewClass(t, v)
            }
            override fun visitNewArray(t: NewArrayTree, v: Unit?) = hold(t)
            override fun visitTypeCast(t: TypeCastTree, v: Unit?) = hold(t)
            override fun visitMemberReference(t: MemberReferenceTree, v: Unit?) = hold(t)
            override fun visitLambdaExpression(t: LambdaExpressionTree, v: Unit?) = hold(t)
            override fun visitMethodInvocation(t: MethodInvocationTree, v: Unit?) {
                val m = trees.getElement(currentPath) as? ExecutableElement ?: hold(t)
                val o = m.enclosingElement
                val n = m.simpleName.toString()
                val op = when {
                    !old && binary(o, helper) -> n
                    old && binary(o, block) && n == "getStateFromMeta" -> "from"
                    old && binary(o, block) && n == "getMetaFromState" -> "meta"
                    old && binary(o, block) && n == "getDefaultState" -> "initial"
                    else -> null
                }
                if (op != null) record(t, currentPath, m, op)
                else check(t, when {
                    o == owner -> m.returnType.toString() != state && m.parameters.none { it.asType().toString() == state }
                    binary(o, "java.lang.Object") -> n == "<init>" && t.arguments.isEmpty()
                    binary(o, state) -> n == "getBlock" && t.arguments.isEmpty()
                    binary(o, str) -> n == "split" || n == "toString"
                    binary(o, location) -> n == "toString"
                    binary(o, "java.lang.Integer") -> n == "parseInt"
                    binary(o, builder) -> n == "toString" || n == "append" &&
                        m.parameters.singleOrNull()?.asType()?.toString() in setOf(str, "int")
                    old && binary(o, registry) -> n == "findBlock"
                    old && binary(o, block) -> n == "getBlockFromName"
                    old && binary(o, data) -> n == "getBlockRegistry"
                    old && binary(o, controlled) -> n == "getNameForObject"
                    else -> !old && binary(o, ForgeTypedBlockKeys.helper)
                })
                super.visitMethodInvocation(t, v)
            }
            private fun verify(t: Tree) {
                when (val e = trees.getElement(currentPath)) {
                    is TypeElement -> check(t, e == owner || allowed.any { binary(e, it) })
                    is VariableElement -> if (e.kind == ElementKind.FIELD)
                        check(t, e.enclosingElement == owner || binary(e.enclosingElement, blocks) ||
                            e.simpleName.contentEquals("length") && t is MemberSelectTree &&
                            trees.getTypeMirror(path(t.expression))?.kind == TypeKind.ARRAY)
                }
            }
            override fun visitIdentifier(t: IdentifierTree, v: Unit?) {
                verify(t)
                super.visitIdentifier(t, v)
            }
            override fun visitMemberSelect(t: MemberSelectTree, v: Unit?) {
                verify(t)
                super.visitMemberSelect(t, v)
            }
        }.scan(unit, Unit)
        check(declaration, sites.isNotEmpty())
        return sites
    }
}
