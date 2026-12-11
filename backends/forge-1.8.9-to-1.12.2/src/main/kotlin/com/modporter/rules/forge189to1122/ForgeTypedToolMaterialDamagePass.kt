package com.modporter.rules.forge189to1122

import com.sun.source.tree.MemberReferenceTree
import com.sun.source.tree.MemberSelectTree
import com.sun.source.tree.MethodInvocationTree
import com.sun.source.tree.Tree
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.ElementKind
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.type.TypeKind

/** Rename only the raw float lookup; never remap material constants or infer a weapon's final damage. */
internal class ForgeTypedToolMaterialDamagePass(inputs: Path) : ForgeTypedRegistryFieldPass(
    inputs, TypedRegistryFieldSchema("net.minecraft.item.Item", "tool material damage", emptyList()), profile,
    "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1",
    explicitPlanner = ::prepare,
    explicitDescription = "Preserve the native tool material base damage float" to
        "Both compilers bind the exact enum instance getter. Receiver evaluation and the consuming expression are unchanged."
) {
    override val name = "Forge compiler-bound tool material damage getter (opt-in)"

    companion object {
        const val profile = "forge1122-typed-native-tool-material-damage-v1"
        private const val owner = "net.minecraft.item.Item.ToolMaterial"
        private const val oldName = "getDamageVsEntity"
        private const val newName = "getAttackDamage"
        private data class Site(val offset: Int, val line: Int)

        private fun prepare(planner: ForgeTypedRegistryFieldPlanner, sources: Map<Path, String>,
            old: Path, target: Path, writing: Boolean): List<ForgeTypedRegistryFieldPlanner.Prepared> {
            require(sources.values.none { "\\u" in it }) { "Unicode escapes are outside the exact tool material profile" }
            val chosen = try {
                planner.analyze(sources, listOf(old), "old") { graph ->
                    graph.associate { it.file to inspect(it, sources.getValue(it.file), oldName) }
                }.filterValues { it.isNotEmpty() }
            } catch (failure: ForgeTypedRegistryFieldPlanner.AttributionFailure) {
                try { planner.analyze(sources, listOf(target), "target") {} }
                catch (_: ForgeTypedRegistryFieldPlanner.AttributionFailure) { throw failure }
                return emptyList()
            }
            require(!writing || chosen.size <= 1) { "Tool material damage writes at most one guarded Java unit" }
            if (chosen.isEmpty()) return emptyList()
            val staged = sources.toMutableMap()
            val expected = chosen.mapValues { (file, sites) ->
                val ordered = sites.sortedBy(Site::offset)
                require(ordered.zipWithNext().none { (a,b) -> a.offset+oldName.length>b.offset })
                staged[file] = StringBuilder(sources.getValue(file)).apply {
                    ordered.asReversed().forEach { s -> replace(s.offset, s.offset + oldName.length, newName) }
                }.toString()
                ordered.mapIndexed { i, s -> s.offset+i*(newName.length-oldName.length) }
            }
            planner.analyze(staged, listOf(target), "target") { graph ->
                require(graph.filter { it.file in expected }.associate {
                    it.file to inspect(it, staged.getValue(it.file), newName).map(Site::offset).sorted()
                } == expected) { "A target tool material getter or its declaring owner changed" }
            }
            return chosen.map { (file, sites) ->
                ForgeTypedRegistryFieldPlanner.Prepared(file, staged.getValue(file), sites.map(Site::line))
            }
        }

        private fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope, source: String, spelling: String): List<Site> = with(scope) {
            val sites = mutableListOf<Site>()
            fun start(t: Tree) = trees.sourcePositions.getStartPosition(unit, t).toInt()
            fun line(t: Tree) = unit.lineMap.getLineNumber(start(t).toLong()).toInt()
            fun hold(t: Tree, reason: String): Nothing =
                throw ForgeTypedRegistryFieldPlanner.HeldField(file, line(t), reason)
            object : TreePathScanner<Unit, Unit>() {
                private fun exact(): Boolean {
                    val m = trees.getElement(currentPath) as? ExecutableElement ?: return false
                    val e = m.enclosingElement as? TypeElement ?: return false
                    return e.qualifiedName.contentEquals(owner) && e.kind == ElementKind.ENUM && trees.getPath(e) == null &&
                        Modifier.FINAL in e.modifiers && m.simpleName.contentEquals(spelling) &&
                        m.parameters.isEmpty() && m.typeParameters.isEmpty() && m.modifiers == setOf(Modifier.PUBLIC) &&
                        m.returnType.kind == TypeKind.FLOAT
                }
                override fun visitMemberReference(t: MemberReferenceTree, p: Unit?) {
                    if (exact() && spelling == oldName) hold(t, "The native tool material method reference is not a direct invocation")
                    super.visitMemberReference(t, p)
                }
                override fun visitMethodInvocation(t: MethodInvocationTree, p: Unit?) {
                    if (exact()) {
                        val member = t.methodSelect as? MemberSelectTree ?: hold(t, "Expected an explicit tool material receiver")
                        if (t.arguments.isNotEmpty() || t.typeArguments.isNotEmpty())
                            hold(t, "Expected a direct native float getter without method type arguments")
                        val end = trees.sourcePositions.getEndPosition(unit, member).toInt()
                        val pos = end - spelling.length
                        if (pos < start(member) || end > source.length || !source.regionMatches(pos, spelling, 0, spelling.length))
                            hold(t, "Native tool material getter token is not writable")
                        sites += Site(pos, line(t))
                    }
                    super.visitMethodInvocation(t, p)
                }
            }.scan(unit, null)
            sites
        }
    }
}
