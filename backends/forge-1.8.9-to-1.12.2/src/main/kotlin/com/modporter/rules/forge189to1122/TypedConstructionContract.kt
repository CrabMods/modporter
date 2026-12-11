package com.modporter.rules.forge189to1122

import com.sun.source.tree.CompilationUnitTree
import com.sun.source.tree.IdentifierTree
import com.sun.source.tree.ImportTree
import com.sun.source.tree.MemberSelectTree
import com.sun.source.tree.MethodInvocationTree
import com.sun.source.tree.NewClassTree
import com.sun.source.tree.Tree
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap
import javax.lang.model.element.Element
import javax.lang.model.element.ElementKind
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.element.VariableElement
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind

/** An explicitly proven native object construction, not a general textual type mapping. */
internal data class TypedConstructionContract(
    val oldOwner: String,
    val targetOwner: String,
    val parameters: List<String>,
    val connection: ConnectionConsumer
) {
    data class ConnectionConsumer(
        val declaringType: String,
        val methodName: String,
        val parameterType: String,
        val receiverOwner: String,
        val oldReceiverField: String,
        val targetReceiverField: String
    )

    enum class Kind { IMPORT, CONSTRUCTOR }
    data class Site(val start: Int, val end: Int, val replacement: String, val line: Int, val kind: Kind)

    fun select(file: Path, unit: CompilationUnitTree, trees: Trees, source: String, target: Boolean): List<Site> {
        val owner = if (target) targetOwner else oldOwner
        val replacementOwner = if (target) oldOwner else targetOwner
        val name = owner.substringAfterLast('.')
        val nextName = replacementOwner.substringAfterLast('.')
        val sites = mutableListOf<Site>()
        val accepted = Collections.newSetFromMap(IdentityHashMap<Tree, Boolean>())

        fun native(e: Element?, name: String) =
            e is TypeElement && e.qualifiedName.contentEquals(name) && trees.getPath(e) == null
        fun stock(e: Element?) = native(e, owner)
        fun nativeDirectConsumer(path: TreePath, node: NewClassTree): Boolean {
            val parent = path.parentPath ?: return false
            val call = parent.leaf as? MethodInvocationTree ?: return false
            if (call.arguments.singleOrNull() !== node || call.typeArguments.isNotEmpty()) return false
            val method = trees.getElement(parent) as? ExecutableElement ?: return false
            if (method.kind != ElementKind.METHOD || !method.simpleName.contentEquals(connection.methodName) ||
                method.modifiers != setOf(Modifier.PUBLIC) || method.isVarArgs ||
                method.returnType.kind != TypeKind.VOID || !native(method.enclosingElement, connection.declaringType))
                return false
            val param = method.parameters.singleOrNull()?.asType() as? DeclaredType ?: return false
            if (!native(param.asElement(), connection.parameterType)) return false
            val selection = call.methodSelect as? MemberSelectTree ?: return false
            val receiver = selection.expression as? MemberSelectTree ?: return false
            val field = trees.getElement(TreePath(TreePath(parent, selection), receiver)) as? VariableElement ?: return false
            val name = if (target) connection.targetReceiverField else connection.oldReceiverField
            return field.kind == ElementKind.FIELD && field.simpleName.contentEquals(name) &&
                field.modifiers == setOf(Modifier.PUBLIC) && native(field.enclosingElement, connection.receiverOwner) &&
                native((field.asType() as? DeclaredType)?.asElement(), connection.declaringType)
        }
        fun line(node: Tree): Int {
            val start = trees.sourcePositions.getStartPosition(unit, node)
            require(start in 0L until source.length.toLong()) { "No exact source position for $owner" }
            return unit.lineMap.getLineNumber(start).toInt()
        }
        fun held(node: Tree, reason: String): Nothing =
            throw ForgeTypedRegistryFieldPlanner.HeldField(file, line(node), reason)

        fun record(node: Tree, kind: Kind) {
            val start = trees.sourcePositions.getStartPosition(unit, node).toInt()
            val end = trees.sourcePositions.getEndPosition(unit, node).toInt()
            require(start >= 0 && end in (start + 1)..source.length) { "No exact source span for $owner" }
            val before = source.substring(start, end)
            val after = when {
                before == owner -> replacementOwner
                kind == Kind.CONSTRUCTOR && before == name -> nextName
                else -> held(node, "Alternate spelling of $owner is outside the exact constructor profile")
            }
            check(accepted.add(node))
            sites.add(Site(start, end, after, line(node), kind))
        }

        val rootScanner = object : TreePathScanner<Unit, Unit>() {
            override fun visitImport(node: ImportTree, ignored: Unit?) {
                val selected = node.qualifiedIdentifier
                if (!node.isStatic && stock(trees.getElement(TreePath(currentPath, selected)))) {
                    record(selected, Kind.IMPORT)
                }
                super.visitImport(node, ignored)
            }
            override fun visitNewClass(node: NewClassTree, ignored: Unit?) {
                val id = node.identifier
                if (stock(trees.getElement(TreePath(currentPath, id)))) {
                    val caller = trees.getElement(currentPath) as? ExecutableElement
                    if (node.classBody != null || node.enclosingExpression != null || node.typeArguments.isNotEmpty() ||
                        caller?.kind != ElementKind.CONSTRUCTOR || !stock(caller.enclosingElement) ||
                        caller.modifiers != setOf(Modifier.PUBLIC) ||
                        caller.parameters.map { it.asType().toString() } != parameters) {
                        held(id, "Only the public stock $owner constructor $parameters is supported; no subclass or alternate constructor")
                    }
                    if (!nativeDirectConsumer(currentPath, node)) {
                        held(id, "Stock $owner construction must be the sole direct argument to the exact native player connection sendPacket")
                    }
                    record(id, Kind.CONSTRUCTOR)
                }
                super.visitNewClass(node, ignored)
            }
        }
        rootScanner.scan(unit, null)

        object : TreePathScanner<Unit, Unit>() {
            override fun visitIdentifier(node: IdentifierTree, unused: Unit?) {
                if (node !in accepted && stock(trees.getElement(currentPath)))
                    held(node, "Non-construction stock type use is outside the exact $owner constructor profile")
                super.visitIdentifier(node, unused)
            }
            override fun visitMemberSelect(node: MemberSelectTree, unused: Unit?) {
                if (node !in accepted && stock(trees.getElement(currentPath)))
                    held(node, "Non-construction stock type use is outside the exact $owner constructor profile")
                super.visitMemberSelect(node, unused)
            }
        }.scan(unit, null)
        if (sites.any { it.kind == Kind.IMPORT } && sites.none { it.kind == Kind.CONSTRUCTOR })
            throw ForgeTypedRegistryFieldPlanner.HeldField(file, sites.first().line,
                "No eligible native $owner construction in the file importing it")
        return sites
    }
}
