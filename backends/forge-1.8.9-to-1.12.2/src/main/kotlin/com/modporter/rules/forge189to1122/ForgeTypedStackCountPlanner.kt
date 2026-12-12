package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind

/** Prove an int-to-int slot read on both Java graphs, including the enclosing overloads. */
internal object ForgeTypedStackCountPlanner {
    private const val owner = "net.minecraft.item.ItemStack"
    private const val helper = ForgeTypedStackCountPass.helper
    private const val token = ForgeTypedStackCountPass.abi
    private const val prefix = "$helper.read(\"$token\", "
    private const val suffix = ".stackSize"
    private val compiler = ForgeTypedRegistryFieldPlanner(TypedRegistryFieldSchema(owner, "signed count", emptyList()))

    private data class Edit(val from: Int, val to: Int, val after: String)
    private data class Audit(val text: String, val lines: List<Int>, val bindings: List<String>)

    fun prepare(sources: Map<Path, String>, old: List<Path>, target: List<Path>,
                inventorySetter: Boolean = false, projectStorage: Boolean = false,
                slotPresence: Boolean = false, snapshots: Boolean = false): List<ForgeTypedRegistryFieldPlanner.Prepared> {
        require(!snapshots || slotPresence) { "Snapshots require inventory presence" }
        require(!slotPresence || (!inventorySetter && !projectStorage)) { "Separate inventory presence profile required" }
        require(sources.values.none { "\\u" in it || "modporter_legacy_runtime_1122" in it }) {
            "Unexpected Unicode escape or competing runtime in count graph"
        }
        fun graph(body: Map<Path, String>, current: Boolean) =
            compiler.analyze(body, if (current) target else old, if (current) "target" else "old") { units ->
                units.associate { it.file to inspect(it, body.getValue(it.file), current, inventorySetter, projectStorage, slotPresence, snapshots) }
            }
        var reverse = false
        val first = try {
            graph(sources, false)
        } catch (error: ForgeTypedRegistryFieldPlanner.AttributionFailure) {
            // Validate an idempotent second application by reconstructing and rechecking the old graph.
            if (sources.values.none { prefix in it || (projectStorage || slotPresence) && "$owner.EMPTY" in it }) throw error
            reverse = true
            graph(sources, true).also { if (it.values.none { file -> file.lines.isNotEmpty() }) throw error }
        }
        if (first.values.none { it.lines.isNotEmpty() }) return emptyList()
        val second = graph(first.mapValues { it.value.text }, !reverse)
        for ((p, left) in first) {
            val right = second.getValue(p)
            if (left.lines != right.lines || left.bindings != right.bindings || right.text != sources.getValue(p)) {
                throw ForgeTypedRegistryFieldPlanner.HeldField(p, left.lines.firstOrNull() ?: 1,
                    "Signed count receiver, declaration, overload or inverse source changed")
            }
        }
        if (reverse) return emptyList()
        return first.mapNotNull { (p, file) ->
            file.lines.takeIf { it.isNotEmpty() }?.let { ForgeTypedRegistryFieldPlanner.Prepared(p, file.text, it) }
        }
    }

    private fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope, text: String, current: Boolean,
                        inventorySetter: Boolean, projectStorage: Boolean, slotPresence: Boolean,
                        snapshots: Boolean): Audit {
        val (file, unit, trees, elements) = scope
        val pkg = unit.packageName?.toString().orEmpty()
        require(listOf("java", "javax", "com.modporter").none { pkg == it || pkg.startsWith("$it.") }) {
            "Shadowed platform or runtime package in count graph"
        }
        val changes = mutableListOf<Edit>()
        val lines = mutableListOf<Int>()
        val bindings = mutableListOf<String>()
        val ingress = if (!inventorySetter) null else ForgeTypedInventoryIngress(scope, text, current) { node, a, b, after, tag ->
            changes += Edit(a, b, after)
            if (tag != null) {
                lines += unit.lineMap.getLineNumber(trees.sourcePositions.getStartPosition(unit, node)).toInt().coerceAtLeast(1)
                bindings += "nullable-setter:$tag"
            }
        }
        fun start(t: Tree) = trees.sourcePositions.getStartPosition(unit, t).toInt()
        fun end(t: Tree) = trees.sourcePositions.getEndPosition(unit, t).toInt()
        fun line(t: Tree) = unit.lineMap.getLineNumber(start(t).toLong()).toInt().coerceAtLeast(1)
        fun hold(t: Tree, reason: String): Nothing = throw ForgeTypedRegistryFieldPlanner.HeldField(file, line(t), reason)
        fun binary(e: Element?, name: String) = e is TypeElement && e.qualifiedName.contentEquals(name) && trees.getPath(e) == null
        fun stack(p: TreePath): Boolean {
            val kind = trees.getTypeMirror(p) as? DeclaredType ?: return false
            return kind.typeArguments.isEmpty() && binary(kind.asElement(), owner) &&
                Modifier.FINAL in kind.asElement().modifiers
        }
        val storage = if (!projectStorage && !slotPresence) null else ForgeTypedInventoryProjection(
            scope, text, current, inventorySetter
        ) { first, last, after, tag ->
            changes += Edit(start(first), end(last), after)
            lines += line(first)
            bindings += "nullable-storage:$tag"
        }
        val presence = if (!slotPresence) null else ForgeTypedInventoryPresence(
            scope, text, current, requireNotNull(storage), snapshots
        ) { node, a, b, after, tag ->
            changes += Edit(a, b, after)
            if (tag != null) {
                lines += line(node)
                bindings += "inventory-presence:$tag"
            }
        }
        fun binding(kind: String, e: Element, p: TreePath) {
            if (kind != "slot-presence") presence?.unpaired(p.leaf, e)
            if (!slotPresence && kind != "declaration") storage?.edge(p.leaf, e)
            ingress?.boundary(kind, p, e)
            val host = e.enclosingElement as? TypeElement ?: return
            if (binary(host, owner)) hold(p.leaf, "Other native stack operations, including splitting, require a separate proof")
            if (binary(host, helper)) hold(p.leaf, "Unrecognized use of the signed count ABI")
            val source = if (trees.getPath(host) != null) "source" else "binary"
            bindings += "$kind:$source:${elements.getBinaryName(host)}:${e.simpleName}:${e.asType()}:" +
                "${Modifier.STATIC in e.modifiers}:${trees.getTypeMirror(p)}"
        }
        fun readOnly(path: TreePath) {
            var value = path
            while (value.parentPath.leaf is ParenthesizedTree) value = value.parentPath
            val writes = when (val t = value.parentPath.leaf) {
                is AssignmentTree -> t.variable === value.leaf
                is CompoundAssignmentTree -> t.variable === value.leaf
                is UnaryTree -> t.kind in setOf(Tree.Kind.POSTFIX_INCREMENT, Tree.Kind.POSTFIX_DECREMENT,
                    Tree.Kind.PREFIX_INCREMENT, Tree.Kind.PREFIX_DECREMENT)
                else -> false
            }
            if (writes) hold(path.leaf, "A signed stack assignment or update is not a read")
        }
        fun slot(path: TreePath, receiver: ExpressionTree) {
            val node = path.leaf
            val recv = TreePath(path, receiver)
            if (trees.getTypeMirror(path)?.kind != TypeKind.INT || !stack(recv))
                hold(node, "Expected the native signed int slot and an exact ItemStack receiver")
            readOnly(path)
            if (slotPresence || projectStorage && !inventorySetter) hold(receiver, "Signed stock reads require their paired profile")
            ingress?.read(path, receiver)
            var p = recv
            while (p.leaf is ParenthesizedTree) p = TreePath(p, (p.leaf as ParenthesizedTree).expression)
            val role = trees.getElement(p)
            val supported = when (p.leaf) {
                is IdentifierTree, is MemberSelectTree -> role is VariableElement &&
                    role.kind in setOf(ElementKind.PARAMETER, ElementKind.LOCAL_VARIABLE, ElementKind.FIELD) &&
                    role.asType().toString() == owner && trees.getPath(role) != null
                is MethodInvocationTree -> role is ExecutableElement && role.kind == ElementKind.METHOD &&
                    trees.getPath(role) != null && !role.isVarArgs && role.typeParameters.isEmpty() &&
                    role.returnType.toString() == owner
                is ArrayAccessTree -> true
                else -> false
            }
            if (!supported) hold(node, "Unproven signed count producer")
            val a = start(node)
            val b = start(receiver)
            val c = end(receiver)
            val d = end(node)
            if (a !in 0..b || b !in 0 until c || c !in 1..d || d > text.length ||
                text.substring(a, b) != (if (current) prefix else "") ||
                text.substring(c, d) != (if (current) ")" else suffix)) {
                hold(node, "Noncanonical count boundary; preserve comments and aliases")
            }
            // Edit the two boundaries, not the receiver. Nested reads and side effects stay in source order.
            changes += Edit(a, b, if (current) "" else prefix)
            changes += Edit(c, d, if (current) suffix else ")")
            lines += line(node)
            bindings += "signed-count:${receiver.kind}:${role?.kind}"
        }

        object : TreePathScanner<Unit, Unit>() {
            override fun visitImport(node: ImportTree, u: Unit?) = Unit

            override fun visitMethod(node: MethodTree, u: Unit?) {
                val e = trees.getElement(currentPath) as? ExecutableElement ?: hold(node, "Unknown method declaration")
                binding("declaration", e, currentPath)
                if (!slotPresence && storage?.method(node, e) == true) return
                val selected = ingress?.enter(node, e) == true
                super.visitMethod(node, u)
                if (selected) ingress?.finish(node)
            }

            override fun visitIf(node: IfTree, u: Unit?) {
                if (ingress?.isGuard(node) != true) super.visitIf(node, u)
            }

            override fun visitAssignment(node: AssignmentTree, u: Unit?) {
                if (ingress?.write(currentPath, node.variable, node.expression) == true) scan(node.expression, u)
                else super.visitAssignment(node, u)
            }

            override fun visitCompoundAssignment(node: CompoundAssignmentTree, u: Unit?) {
                if (ingress?.write(currentPath, node.variable, node.expression) == true) scan(node.expression, u)
                else super.visitCompoundAssignment(node, u)
            }

            override fun visitUnary(node: UnaryTree, u: Unit?) {
                if (node.kind in setOf(Tree.Kind.POSTFIX_INCREMENT, Tree.Kind.POSTFIX_DECREMENT) &&
                    ingress?.write(currentPath, node.expression, null) == true) return
                super.visitUnary(node, u)
            }

            override fun visitMethodInvocation(node: MethodInvocationTree, u: Unit?) {
                val e = trees.getElement(currentPath) as? ExecutableElement ?: hold(node, "Unknown count graph invocation")
                val selected = TreePath(currentPath, node.methodSelect)
                if (ingress?.call(currentPath, node, e) == true) {
                    scan(node.arguments.single(), u)
                    return
                }
                if (binary(e.enclosingElement, helper)) {
                    val select = node.methodSelect as? MemberSelectTree ?: hold(node, "Unqualified count helper")
                    if (!current || !binary(trees.getElement(TreePath(selected, select.expression)), helper) ||
                        !e.simpleName.contentEquals("read") || Modifier.STATIC !in e.modifiers ||
                        e.parameters.map { it.asType().toString() } != listOf("java.lang.String", owner) ||
                        node.arguments.size != 2 || (node.arguments.first() as? LiteralTree)?.value != token) {
                        hold(node, "Wrong signed stack count owner, token or descriptor")
                    }
                    if (ingress?.capture(node) == true) return
                    val receiver = node.arguments.last()
                    slot(currentPath, receiver)
                    if (ingress == null) scan(receiver, u)
                    return
                }
                val slotTest = presence?.observe(currentPath, node, e) == true
                binding(if (slotTest) "slot-presence" else "invocation", e, selected)
                super.visitMethodInvocation(node, u)
            }

            override fun visitNewClass(node: NewClassTree, u: Unit?) {
                val e = trees.getElement(currentPath) ?: hold(node, "Unresolved constructor")
                binding("new", e, currentPath)
                super.visitNewClass(node, u)
            }

            override fun visitMemberReference(node: MemberReferenceTree, u: Unit?) {
                val e = trees.getElement(currentPath) ?: hold(node, "Unresolved member reference")
                binding("reference", e, currentPath)
                super.visitMemberReference(node, u)
            }

            override fun visitIdentifier(node: IdentifierTree, u: Unit?) {
                val e = trees.getElement(currentPath)
                presence?.identifier(node)
                ingress?.argument(currentPath, e)
                if (e is VariableElement && e.kind.isField) binding("field", e, currentPath)
                super.visitIdentifier(node, u)
            }

            override fun visitMemberSelect(node: MemberSelectTree, u: Unit?) {
                if (presence?.marker(node) == true) return
                val e = trees.getElement(currentPath)
                if (e is VariableElement && e.kind.isField) {
                    if (binary(e.enclosingElement, owner) && e.simpleName.contentEquals("stackSize")) {
                        if (current || e.kind != ElementKind.FIELD || e.asType().kind != TypeKind.INT ||
                            e.modifiers != setOf(Modifier.PUBLIC)) hold(node, "Unexpected native count field")
                        slot(currentPath, node.expression)
                        if (ingress == null) scan(node.expression, u)
                        return
                    }
                    binding("field", e, currentPath)
                }
                super.visitMemberSelect(node, u)
            }
        }.scan(unit, Unit)
        storage?.finish()
        presence?.finish()
        val result = StringBuilder(text)
        var edge = text.length
        for (patch in changes.sortedByDescending { it.from }) {
            if (patch.to > edge) hold(unit, "Overlapping signed count syntax")
            result.replace(patch.from, patch.to, patch.after)
            edge = patch.from
        }
        return Audit(result.toString(), lines, bindings)
    }
}
