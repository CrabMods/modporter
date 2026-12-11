package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind

/** Opt-in raw countdown slot only; count, emptiness, and animation scheduling are not part of the rule. */
internal object ForgeTypedItemAnimation {
    private const val owner = "net.minecraft.item.ItemStack"
    private const val fieldName = "animationsToGo"
    private const val getter = "getAnimationsToGo"
    private const val setter = "setAnimationsToGo"

    private data class Edit(val start: Int, val end: Int, val text: String)
    private data class Site(val start: Int, val line: Int, val write: Boolean, val edits: List<Edit> = emptyList())

    fun prepare(planner: ForgeTypedRegistryFieldPlanner, sources: Map<Path, String>, old: Path,
                target: Path, write: Boolean): List<ForgeTypedRegistryFieldPlanner.Prepared> {
        require(sources.values.none { "\\u" in it }) { "Escaped Java is outside the exact animation slot profile" }
        val sites = try {
            planner.analyze(sources, listOf(old), "old") { graph ->
                graph.associate { it.file to inspect(it, sources.getValue(it.file), false) }
            }
        } catch (failure: ForgeTypedRegistryFieldPlanner.AttributionFailure) {
            try { planner.analyze(sources, listOf(target), "target") {} }
            catch (_: ForgeTypedRegistryFieldPlanner.AttributionFailure) { throw failure }
            return emptyList()
        }.filterValues { it.isNotEmpty() }
        require(!write || sites.size <= 1) { "The animation slot rule can write only one guarded Java unit" }
        if (sites.isEmpty()) return emptyList()
        val staged = sources.toMutableMap()
        val expected = sites.mapValues { (file, matches) ->
            val edits = matches.flatMap(Site::edits).sortedWith(compareBy(Edit::start, Edit::end))
            require(edits.zipWithNext().none { (a, b) -> a.end > b.start }) { "Overlapping animation slot edits" }
            staged[file] = StringBuilder(sources.getValue(file)).apply {
                edits.asReversed().forEach { replace(it.start, it.end, it.text) }
            }.toString()
            matches.map { site ->
                site.start + edits.filter { it.start < site.start }.sumOf { it.text.length - (it.end - it.start) } to site.write
            }.sortedWith(compareBy({ it.first }, { it.second }))
        }
        planner.analyze(staged, listOf(target), "target") { graph ->
            graph.filter { it.file in expected }.forEach {
                val observed = inspect(it, staged.getValue(it.file), true).map { site -> site.start to site.write }
                    .sortedWith(compareBy({ it.first }, { it.second }))
                require(observed == expected.getValue(it.file)) { "Target animation slot owner, primitive role or source position changed" }
            }
        }
        return sites.map { (file, matches) ->
            ForgeTypedRegistryFieldPlanner.Prepared(file, staged.getValue(file), matches.map(Site::line))
        }
    }

    private fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope, source: String, target: Boolean): List<Site> = with(scope) {
        val sites = mutableListOf<Site>()
        fun start(t: Tree) = trees.sourcePositions.getStartPosition(unit, t).toInt()
        fun end(t: Tree) = trees.sourcePositions.getEndPosition(unit, t).toInt()
        fun line(t: Tree) = unit.lineMap.getLineNumber(start(t).toLong()).toInt()
        fun hold(t: Tree, message: String): Nothing =
            throw ForgeTypedRegistryFieldPlanner.HeldField(file, line(t), message)
        fun stock(e: Element?) = e is TypeElement && e.qualifiedName.contentEquals(owner) &&
            Modifier.FINAL in e.modifiers && trees.getPath(e) == null
        fun exactReceiver(path: TreePath) = stock((trees.getTypeMirror(path) as? DeclaredType)?.asElement())
        fun span(a: Int, b: Int) = a >= 0 && b >= a && b <= source.length
        object : TreePathScanner<Unit,Unit>() {
            override fun visitMemberSelect(t: MemberSelectTree, unused: Unit?) {
                val p = currentPath
                val bound = trees.getElement(p) as? VariableElement
                if (!target && bound != null && stock(bound.enclosingElement) && bound.simpleName.contentEquals(fieldName)) {
                    val receiver = TreePath(p, t.expression)
                    if (bound.modifiers != setOf(Modifier.PUBLIC) || bound.asType().kind != TypeKind.INT || !exactReceiver(receiver))
                        hold(t, "Only the final native ItemStack receiver and raw public int slot are supported")
                    val b = end(t)
                    val a = b - fieldName.length
                    if (!span(end(t.expression), b) || a < end(t.expression) || source.substring(a, b) != fieldName ||
                        !Regex("\\s*\\.\\s*").matches(source.substring(end(t.expression), a)))
                        hold(t, "The animation field suffix is not a canonical source span")
                    var outer = p
                    while (outer.parentPath?.leaf is ParenthesizedTree) outer = outer.parentPath
                    val parentPath = outer.parentPath
                    val parent = parentPath?.leaf
                    if (parent is CompoundAssignmentTree && parent.variable === outer.leaf ||
                        parent is UnaryTree && parent.kind in setOf(Tree.Kind.PREFIX_INCREMENT, Tree.Kind.PREFIX_DECREMENT,
                            Tree.Kind.POSTFIX_INCREMENT, Tree.Kind.POSTFIX_DECREMENT))
                        hold(t, "Compound animation slot updates cannot use the primitive setter")
                    if (parent is AssignmentTree && parent.variable === outer.leaf) {
                        val rhs = parent.expression
                        val consumer = parentPath.parentPath?.leaf
                        if (outer !== p || consumer !is ExpressionStatementTree || consumer.expression !== parent ||
                            parentPath.parentPath?.parentPath?.leaf is ForLoopTree ||
                            trees.getTypeMirror(TreePath(parentPath, rhs)).kind != TypeKind.INT ||
                            !span(b, start(rhs)) || !span(start(rhs), end(rhs)) ||
                            !Regex("\\s*=\\s*").matches(source.substring(b, start(rhs))))
                            hold(t, "Only a standalone simple assignment with an exact int RHS preserves the animation slot contract")
                        sites += Site(a, line(t), true, listOf(Edit(a, start(rhs), "$setter("), Edit(end(rhs), end(rhs), ")")))
                    } else {
                        sites += Site(a, line(t), false, listOf(Edit(a, b, "$getter()")))
                    }
                }
                super.visitMemberSelect(t, unused)
            }

            override fun visitMethodInvocation(t: MethodInvocationTree, unused: Unit?) {
                if (target) {
                    val p = currentPath
                    val method = trees.getElement(p) as? ExecutableElement
                    if (method != null && stock(method.enclosingElement) && method.simpleName.toString() in setOf(getter, setter)) {
                        val write = method.simpleName.contentEquals(setter)
                        val select = t.methodSelect as? MemberSelectTree
                        val receiver = select?.let { TreePath(TreePath(p, it), it.expression) }
                        if (select == null || receiver == null || !exactReceiver(receiver) ||
                            method.modifiers != setOf(Modifier.PUBLIC) || method.isVarArgs || method.typeParameters.isNotEmpty() ||
                            method.thrownTypes.isNotEmpty() ||
                            method.parameters.map { it.asType().kind } != if (write) listOf(TypeKind.INT) else emptyList<TypeKind>())
                            hold(t, "Target animation accessor is not the exact pinned native method")
                        if (method.returnType.kind != (if (write) TypeKind.VOID else TypeKind.INT) ||
                            t.arguments.size != if (write) 1 else 0)
                            hold(t, "Target animation accessor does not retain the exact primitive descriptor")
                        if (write && (p.parentPath?.leaf !is ExpressionStatementTree ||
                            trees.getTypeMirror(TreePath(p, t.arguments.single())).kind != TypeKind.INT))
                            hold(t, "Target animation setter is not the staged standalone int write")
                        sites += Site(end(select) - method.simpleName.length, line(t), write)
                    }
                }
                super.visitMethodInvocation(t, unused)
            }
        }.scan(unit, null)
        return sites
    }
}

internal class ForgeTypedItemAnimationPass(inputs: Path):
    ForgeTypedRegistryFieldPass(inputs, schema, profile, targetAuthority, explicitPlanner = ForgeTypedItemAnimation::prepare,
        explicitDescription = "Preserve exact raw animation int reads and standalone writes through the verified stock accessors" to
            "Both exact native owners, primitive descriptors and staged source roles were verified in the closed Java cohort.") {
    companion object {
        const val profile = "forge1122-typed-item-animation-slot-v1"
        private const val targetAuthority = "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1"
        private val schema = TypedRegistryFieldSchema("net.minecraft.item.ItemStack", "", emptyList())
    }
}

