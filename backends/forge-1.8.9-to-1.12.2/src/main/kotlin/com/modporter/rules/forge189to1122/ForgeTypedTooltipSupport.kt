package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import javax.lang.model.element.*

/** The support here is intentionally smaller than general translation or coordinate migration.
 * Forward a whole varargs parameter or one final primitive int with unchanged boxing.
 * No position constructor, lookup or implementation
 * is changed. The same attributed graph has to contain a client tooltip override.
 */
internal class ForgeTypedTooltipSupport(
    val scope: ForgeTypedRegistryFieldPlanner.Scope, val source: String, val target: Boolean
) {
    data class Edit(val from: Int, val to: Int, val after: String)
    val edits = mutableListOf<Edit>()
    val lines = mutableListOf<Int>()
    private val trees = scope.trees
    private val unit = scope.unit
    private val oldPosition = "net.minecraft.util.BlockPos"
    private val newPosition = "net.minecraft.util.math.BlockPos"
    private val position = if (target) newPosition else oldPosition
    private val facade = if (target) ForgeLegacyTranslationFacadePass.target else ForgeLegacyTranslationFacadePass.owner
    private val formatting = if (target) "net.minecraft.util.text.TextFormatting" else "net.minecraft.util.EnumChatFormatting"
    private val worldRead = "net.minecraft.world.IBlockAccess"
    private val string = "java.lang.String"
    fun start(t: Tree) = trees.sourcePositions.getStartPosition(unit, t).toInt()
    fun end(t: Tree) = trees.sourcePositions.getEndPosition(unit, t).toInt()
    fun line(t: Tree) = unit.lineMap.getLineNumber(start(t).toLong()).toInt().coerceAtLeast(1)
    fun reject(t: Tree, reason: String): Nothing =
        throw ForgeTypedRegistryFieldPlanner.HeldField(scope.file, line(t), reason)
    fun check(t: Tree, ok: Boolean, reason: String) { if (!ok) reject(t, reason) }
    fun path(t: Tree): TreePath = TreePath.getPath(unit, t) ?: reject(t, "Missing attributed path")
    fun symbol(t: Tree) = trees.getElement(path(t))
    fun binary(e: Element?, name: String) =
        e is TypeElement && e.qualifiedName.contentEquals(name) && trees.getPath(e) == null
    fun owner(e: Element?): String = (e as? TypeElement)?.qualifiedName?.toString().orEmpty()
    fun logical(name: String) = when (name) {
        facade -> "<translation>"
        formatting -> "<formatting>"
        position -> "<position>"
        else -> name
    }
    fun patch(node: Tree, expected: String, next: String) {
        val a = start(node)
        val b = end(node)
        check(node, a >= 0 && b in (a + 1)..source.length && source.substring(a,b) == expected, "Noncanonical support spelling")
        if (!target) edits += Edit(a, b, next)
    }
    fun render(a: Int, b: Int): String {
        require(a in 0..b && b <= source.length)
        val text = StringBuilder(source.substring(a,b))
        val spans = edits.filter { it.from >= a && it.to <= b }.sortedByDescending { it.from }
        var limit = b
        for (e in spans) {
            require(e.from <= e.to && e.to <= limit) { "Overlapping tooltip edit" }
            text.replace(e.from-a, e.to-a, e.after)
            limit = e.from
        }
        return text.toString()
    }

    private fun abstractParameter(id: IdentifierTree, path: TreePath) {
        val p = path.parentPath
        val variable = p.leaf as? VariableTree ?: reject(id, "Position use is not a parameter")
        val method = p.parentPath.leaf as? MethodTree ?: reject(id, "Expected an interface parameter")
        val m = symbol(method) as? ExecutableElement ?: reject(id, "No method binding for the position")
        val host = m.enclosingElement as? TypeElement ?: reject(id, "No declaring interface")
        val result = scope.elements.getTypeElement(m.returnType.toString())
        check(id, variable.type === id && method.body == null && method.parameters.lastOrNull() === variable &&
            host.kind == ElementKind.INTERFACE && host.interfaces.isEmpty() && host.typeParameters.isEmpty() &&
            host.nestingKind == NestingKind.TOP_LEVEL && m.typeParameters.isEmpty() &&
            m.modifiers == setOf(Modifier.PUBLIC, Modifier.ABSTRACT) && !m.isVarArgs && m.thrownTypes.isEmpty() &&
            m.parameters.map { it.asType().toString() } == listOf(worldRead, position) &&
            result?.kind == ElementKind.ENUM && trees.getPath(result) != null,
            "Only an abstract (IBlockAccess, BlockPos) declaration returning a source enum is supported")
    }

    private fun translation(node: MethodInvocationTree, m: ExecutableElement): IdentifierTree {
        val select = node.methodSelect as? MemberSelectTree ?: reject(node, "Static translation import")
        val id = select.expression as? IdentifierTree ?: reject(node, "Expected a stock translation type")
        val descriptor = m.parameters.map { it.asType().toString() }
        val plain = m.simpleName.contentEquals("translateToLocal") && !m.isVarArgs &&
            descriptor == listOf(string) && node.arguments.size == 1
        val array = m.simpleName.contentEquals("translateToLocalFormatted") && m.isVarArgs &&
            descriptor == listOf(string, "java.lang.Object[]") && node.arguments.size == 2
        check(node, binary(symbol(id), facade) && m.modifiers == setOf(Modifier.PUBLIC, Modifier.STATIC) &&
            m.returnType.toString() == string && node.typeArguments.isEmpty() && (plain || array) &&
            trees.getTypeMirror(path(node.arguments.first())).toString() == string, "Unsupported translation call or evaluated qualifier")
        if (array) {
            val arg = node.arguments[1] as? IdentifierTree ?: reject(node, "Expected one attributed formatter input")
            val input = symbol(arg) as? VariableElement ?: reject(node, "No formatter input binding")
            val caller = generateSequence(path(node)) { it.parentPath }.map { it.leaf }
                .filterIsInstance<MethodTree>().firstOrNull()?.let { symbol(it) as? ExecutableElement }
                ?: reject(node, "No enclosing source method for formatter input")
            val forwarded = caller.isVarArgs && caller.parameters.lastOrNull() == input &&
                input.asType().toString() == "java.lang.Object[]" && input.kind == ElementKind.PARAMETER
            val boxed = input.kind == ElementKind.FIELD && input.enclosingElement == caller.enclosingElement &&
                input.asType().kind == javax.lang.model.type.TypeKind.INT && Modifier.FINAL in input.modifiers &&
                Modifier.STATIC !in input.modifiers && trees.getPath(input) != null
            check(arg, forwarded || boxed, "Only an Object... parameter or one own final int may reach the formatter")
        }
        patch(id, facade.substringAfterLast('.'), "I18n")
        lines += line(node)
        return id
    }

    fun inspect() {
        val colors = ForgeTypedFormattingStringsPass.inspect(scope, source, target)
        edits += colors.edits.map { Edit(it.start, it.end, it.next) }
        lines += colors.uses.map { it.line }
        val allowed = mutableSetOf<Tree>()
        val imported = mutableSetOf<String>()
        for (i in unit.imports) {
            val q = i.qualifiedIdentifier
            val raw = q.toString()
            for (name in listOf(position, facade, formatting)) {
                check(i, !i.isStatic || !raw.startsWith("$name."), "Static stock support import")
                if (raw != name) continue
                check(i, imported.add(name) && !i.isStatic && binary(symbol(q), name), "Ambiguous support import")
                when (name) {
                    position -> patch(q, name, newPosition)
                    facade -> patch(q, name, ForgeLegacyTranslationFacadePass.target)
                }
            }
        }
        val used = mutableSetOf<String>()
        object : TreePathScanner<Unit, Unit>() {
            override fun visitImport(node: ImportTree, x: Unit?) = Unit
            override fun visitMethodInvocation(node: MethodInvocationTree, x: Unit?) {
                val callee = trees.getElement(currentPath) as? ExecutableElement
                if (callee != null && binary(callee.enclosingElement, facade)) {
                    allowed += translation(node, callee)
                    used += facade
                }
                super.visitMethodInvocation(node, x)
            }
            override fun visitIdentifier(node: IdentifierTree, x: Unit?) {
                val e = trees.getElement(currentPath)
                if (binary(e, position)) {
                    abstractParameter(node, currentPath)
                    used += position
                    lines += line(node)
                }
                if (binary(e, facade) && node !in allowed) reject(node, "Translation class identity escapes")
                super.visitIdentifier(node, x)
            }
            override fun visitMemberSelect(node: MemberSelectTree, x: Unit?) {
                val e = trees.getElement(currentPath)
                if (binary(e, facade) || binary(e, position)) reject(node, "Unverified support owner qualification")
                super.visitMemberSelect(node, x)
            }
        }.scan(unit, null)
        check(unit, used == imported.filter { it != formatting }.toSet(), "Unsupported or unused support import")
        check(unit, formatting !in imported || colors.uses.isNotEmpty(), "Unused formatting import")
    }
}
