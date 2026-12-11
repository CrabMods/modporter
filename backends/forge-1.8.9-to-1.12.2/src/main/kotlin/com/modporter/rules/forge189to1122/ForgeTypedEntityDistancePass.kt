package com.modporter.rules.forge189to1122

import com.sun.source.tree.BinaryTree
import com.sun.source.tree.LiteralTree
import com.sun.source.tree.ParenthesizedTree
import com.sun.source.tree.ReturnTree
import com.sun.source.tree.Tree
import com.sun.source.tree.MemberSelectTree
import com.sun.source.tree.MethodInvocationTree
import com.sun.source.tree.MethodTree
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.type.TypeKind

/** Selector-only, source-name relocation of two immutable SRG dispatch slots. */
internal class ForgeTypedEntityDistancePass(inputs: Path) : ForgeTypedRegistryFieldPass(
    inputs, TypedRegistryFieldSchema(entity, "Entity distance dispatch", emptyList()), profile,
    "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1",
    explicitPlanner = ::prepare,
    explicitDescription = "Rename an exact native Entity distance call" to
        "Both compilers see the exact stock Entity descriptor; the pinned MCP mappings give both names the same SRG dispatch key."
) {
    override val name = "Forge compiler-bound Entity distance dispatch (opt-in)"

    companion object {
        const val profile = "forge1122-typed-entity-distance-dispatch-v1"
        private const val entity = "net.minecraft.entity.Entity"
        private data class Symbol(val old: String, val target: String, val kind: TypeKind)
        private val symbols = listOf(Symbol("getDistanceToEntity", "getDistance", TypeKind.FLOAT),
            Symbol("getDistanceSqToEntity", "getDistanceSq", TypeKind.DOUBLE))
        private data class Call(val offset: Int, val token: Int, val line: Int, val symbol: Symbol)
        private data class Inspection(val calls: List<Call>, val collisions: List<Int>)

        private fun prepare(
            planner: ForgeTypedRegistryFieldPlanner, sources: Map<Path, String>, old: Path, target: Path, writing: Boolean
        ): List<ForgeTypedRegistryFieldPlanner.Prepared> {
            require(sources.values.none { "\\u" in it }) { "Escaped Java is outside the native distance selector" }
            val original = try {
                planner.analyze(sources, listOf(old), "old") { graph ->
                    graph.associate { it.file to inspect(it, sources.getValue(it.file), false) }
                }
            } catch (failure: ForgeTypedRegistryFieldPlanner.AttributionFailure) {
                try { planner.analyze(sources, listOf(target), "target") {} }
                catch (_: ForgeTypedRegistryFieldPlanner.AttributionFailure) { throw failure }
                return emptyList()
            }
            val accepted = original.filterValues { it.calls.isNotEmpty() }
            if (accepted.isEmpty()) return emptyList()
            original.entries.firstOrNull { it.value.collisions.isNotEmpty() }?.let { (file, found) ->
                throw ForgeTypedRegistryFieldPlanner.HeldField(file, found.collisions.first(),
                    "An author declares an old or future distance slot in the attributed source cohort; migrating its dispatch is outside the selector.")
            }
            require(!writing || accepted.size == 1) { "Native distance writes at most one edited Java file" }
            val staged = sources.toMutableMap()
            val expected = accepted.mapValues { (file, observed) ->
                val edits = observed.calls.sortedBy { it.token }
                staged[file] = StringBuilder(sources.getValue(file)).apply {
                    edits.asReversed().forEach { c -> replace(c.token, c.token+c.symbol.old.length,c.symbol.target) }
                }.toString()
                observed.calls.associate {
                    it.offset + edits.filter { e -> e.token < it.offset }.sumOf { e -> e.symbol.target.length-e.symbol.old.length } to it.symbol
                }
            }
            planner.analyze(staged, listOf(target), "target") { graph ->
                for (scope in graph) {
                    val offsets = expected[scope.file] ?: continue
                    val observed = inspect(scope, staged.getValue(scope.file), true).calls.associate { it.offset to it.symbol }
                    for ((offset, exact) in offsets) if (observed[offset] != exact) {
                        throw ForgeTypedRegistryFieldPlanner.HeldField(scope.file,
                            scope.unit.lineMap.getLineNumber(offset.toLong()).toInt(),
                            "The staged distance invocation does not bind to the same native Entity descriptor.")
                    }
                }
            }
            return accepted.map { (file, observed) ->
                ForgeTypedRegistryFieldPlanner.Prepared(file, staged.getValue(file), observed.calls.map { it.line })
            }
        }

        private fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope, text: String, target: Boolean): Inspection = with(scope) {
            val calls = mutableListOf<Call>()
            val collisions = mutableListOf<Int>()
            fun start(t: com.sun.source.tree.Tree) = trees.sourcePositions.getStartPosition(unit, t).toInt()
            fun end(t: com.sun.source.tree.Tree) = trees.sourcePositions.getEndPosition(unit, t).toInt()
            fun line(t: com.sun.source.tree.Tree) = unit.lineMap.getLineNumber(start(t).toLong()).toInt()
            fun exactType(t: javax.lang.model.type.TypeMirror): Boolean {
                val e = (t as? javax.lang.model.type.DeclaredType)?.asElement() as? TypeElement
                return e != null && e.qualifiedName.contentEquals(entity) && trees.getPath(e) == null
            }
            object : TreePathScanner<Unit, Unit>() {
                override fun visitMethod(t: MethodTree, v: Unit?) {
                    if (!target && t.parameters.size == 1 && symbols.any { t.name.contentEquals(it.old) || t.name.contentEquals(it.target) })
                        collisions += line(t)
                    super.visitMethod(t,v)
                }
                override fun visitMethodInvocation(t: MethodInvocationTree, v: Unit?) {
                    val m = trees.getElement(currentPath) as? ExecutableElement
                    val symbol = symbols.singleOrNull { m?.simpleName?.contentEquals(if(target) it.target else it.old) == true }
                    if (symbol != null && m != null && exactType(m.enclosingElement.asType()) &&
                        m.modifiers == setOf(Modifier.PUBLIC) && m.parameters.size == 1 &&
                        exactType(m.parameters.single().asType()) && m.returnType.kind == symbol.kind) {
                        val select = t.methodSelect as? MemberSelectTree
                        val spelling = if(target) symbol.target else symbol.old
                        val offset = start(t)
                        val token = if(select == null) -1 else end(select)-spelling.length
                        if (select == null || t.arguments.size != 1 || t.typeArguments.isNotEmpty() ||
                            offset < 0 || token < offset || token+spelling.length > text.length ||
                            !text.startsWith(spelling,token)) {
                            throw ForgeTypedRegistryFieldPlanner.HeldField(file,line(t),
                                "Expected one source-visible native Entity distance receiver and an unescaped method token.")
                        }
                        var parent = currentPath.parentPath
                        var value: Tree = t
                        while (parent?.leaf is ParenthesizedTree) {
                            value = parent.leaf
                            parent = parent.parentPath
                        }
                        val context = parent?.leaf
                        val primitiveReturn = context is ReturnTree && context.expression === value &&
                            generateSequence(parent.parentPath) { it.parentPath }.map { it.leaf }
                                .firstOrNull { it is MethodTree || it.kind == Tree.Kind.LAMBDA_EXPRESSION }
                                .let { it is MethodTree && it.returnType?.kind == Tree.Kind.PRIMITIVE_TYPE }
                        val constantComparison = context is BinaryTree &&
                            context.kind in setOf(Tree.Kind.LESS_THAN, Tree.Kind.LESS_THAN_EQUAL,
                                Tree.Kind.GREATER_THAN, Tree.Kind.GREATER_THAN_EQUAL) &&
                            (if (context.leftOperand === value) context.rightOperand else context.leftOperand)
                                .let { it is LiteralTree && it.value is Number }
                        if (!primitiveReturn && !constantComparison)
                            throw ForgeTypedRegistryFieldPlanner.HeldField(file,line(t),
                                "Only a closed primitive return or numeric literal threshold preserves this call's enclosing type context.")
                        calls += Call(offset,token,line(t),symbol)
                    }
                    super.visitMethodInvocation(t,v)
                }
            }.scan(unit,null)
            return Inspection(calls, collisions)
        }
    }
}
