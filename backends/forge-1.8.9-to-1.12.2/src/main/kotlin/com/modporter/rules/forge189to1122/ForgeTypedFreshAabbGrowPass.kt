package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType

/** Keeps symmetric legacy inflation for closed fresh boxes, never a target directional expansion. */
internal object ForgeTypedFreshAabbGrow {
    private const val oldOwner = "net.minecraft.util.AxisAlignedBB"
    private const val newOwner = "net.minecraft.util.math.AxisAlignedBB"
    private const val oldMethod = "expand"
    private const val newMethod = "grow"
    private val fields = setOf("minX", "minY", "minZ", "maxX", "maxY", "maxZ")
    private val ctorParameters = List(6) { "double" }
    private val methodParameters = List(3) { "double" }
    private data class Edit(val start: Int, val end: Int, val replacement: String)
    private data class Site(val method: Edit, val type: Edit?, val line: Int, val field: String)
    private data class Proof(val sites: List<Site>, val import: Edit?)

    fun prepare(planner: ForgeTypedRegistryFieldPlanner, sources: Map<Path,String>, old: Path, target: Path, write: Boolean):
        List<ForgeTypedRegistryFieldPlanner.Prepared> {
        require(sources.values.none { "\\u" in it }) { "Escaped Java is outside the exact fresh-box source profile" }
        val proofs = try {
            planner.analyze(sources,listOf(old),"old") { graph ->
                graph.associate { it.file to inspect(it,sources.getValue(it.file),false) }
            }
        } catch (failure: ForgeTypedRegistryFieldPlanner.AttributionFailure) {
            try { planner.analyze(sources,listOf(target),"target") {} }
            catch (_: ForgeTypedRegistryFieldPlanner.AttributionFailure) { throw failure }
            return emptyList()
        }.filterValues { it.sites.isNotEmpty() }
        if (proofs.isEmpty()) return emptyList()
        require(!write || proofs.size == 1) { "The exact fresh-box migration writes only one guarded Java unit" }
        val staged = sources.toMutableMap()
        val expected = proofs.mapValues { (file,proof) ->
            val edits = (proof.sites.map { it.method } + proof.sites.mapNotNull { it.type } +
                listOfNotNull(proof.import)).sortedBy(Edit::start)
            require(edits.zipWithNext().none { (a,b) -> a.end > b.start }) { "Overlapping fresh-box spans" }
            staged[file] = StringBuilder(sources.getValue(file)).apply {
                edits.asReversed().forEach { replace(it.start,it.end,it.replacement) }
            }.toString()
            proof.sites.sortedBy { it.method.start }.map { site ->
                val start = site.method.start + edits.filter { it.start < site.method.start }
                    .sumOf { it.replacement.length - (it.end - it.start) }
                start to site.field
            }
        }
        planner.analyze(staged,listOf(target),"target") { graph ->
            graph.filter { it.file in expected }.forEach {
                val got = inspect(it,staged.getValue(it.file),true).sites.sortedBy { site -> site.method.start }
                    .map { site -> site.method.start to site.field }
                require(got == expected.getValue(it.file)) { "Target fresh box, method or primitive bound no longer has the same role" }
            }
        }
        return proofs.map { (file,proof) ->
            ForgeTypedRegistryFieldPlanner.Prepared(file,staged.getValue(file),proof.sites.map(Site::line))
        }
    }

    private fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope, src: String, staged: Boolean): Proof = with(scope) {
        val owner = if (staged) newOwner else oldOwner
        val method = if (staged) newMethod else oldMethod
        val sites = mutableListOf<Site>()
        val constructorNames = mutableSetOf<Tree>()
        val nativeSimpleNames = mutableListOf<IdentifierTree>()
        fun pos(t: Tree) = trees.sourcePositions.getStartPosition(unit,t).toInt()
        fun end(t: Tree) = trees.sourcePositions.getEndPosition(unit,t).toInt()
        fun line(t: Tree) = unit.lineMap.getLineNumber(pos(t).toLong()).toInt()
        fun hold(t: Tree, detail: String): Nothing =
            throw ForgeTypedRegistryFieldPlanner.HeldField(file,line(t),detail)
        fun stock(e: Element?) = e is TypeElement && e.qualifiedName.contentEquals(owner) && trees.getPath(e) == null
        fun unwrap(p0: TreePath): TreePath {
            var p = p0
            while (p.leaf is ParenthesizedTree) p = TreePath(p,(p.leaf as ParenthesizedTree).expression)
            return p
        }
        val explicitImport = unit.imports.singleOrNull { !it.isStatic && it.qualifiedIdentifier.toString() == owner }
        fun nativeMethod(e: Element?) = e is ExecutableElement && stock(e.enclosingElement) &&
            e.simpleName.contentEquals(method) && e.parameters.map { it.asType().toString() } == methodParameters &&
            e.modifiers == setOf(Modifier.PUBLIC) && !e.isVarArgs && e.typeParameters.isEmpty() &&
            stock((e.returnType as? DeclaredType)?.asElement())
        object : TreePathScanner<Unit,Unit>() {
            override fun visitIdentifier(t: IdentifierTree,u: Unit?) {
                if (t.name.contentEquals("AxisAlignedBB") && stock(trees.getElement(currentPath)))
                    nativeSimpleNames += t
                super.visitIdentifier(t,u)
            }
            override fun visitMemberReference(t: MemberReferenceTree,u: Unit?) {
                if (nativeMethod(trees.getElement(currentPath)))
                    hold(t,"Open legacy box method reference cannot use the fresh-box rule")
                super.visitMemberReference(t,u)
            }
            override fun visitMethodInvocation(t: MethodInvocationTree,u: Unit?) {
                val path = currentPath
                if (nativeMethod(trees.getElement(path))) {
                    val select = t.methodSelect as? MemberSelectTree ?: hold(t,"An explicit fresh native box is required")
                    val receiver = unwrap(TreePath(TreePath(path,select),select.expression))
                    val fresh = receiver.leaf as? NewClassTree ?: hold(t,"Open receiver can override symmetric expansion")
                    val ctor = trees.getElement(receiver) as? ExecutableElement
                    if (fresh.classBody != null || fresh.enclosingExpression != null || fresh.typeArguments.isNotEmpty() ||
                        ctor == null || !stock(ctor.enclosingElement) || ctor.modifiers != setOf(Modifier.PUBLIC) ||
                        ctor.parameters.map { it.asType().toString() } != ctorParameters)
                        hold(t,"Only the exact six-double native constructor preserves corner normalization")
                    var result = path
                    while (result.parentPath?.leaf is ParenthesizedTree) result = result.parentPath
                    val consumer = result.parentPath?.leaf as? MemberSelectTree
                        ?: hold(t,"The migrated native box would escape the exact primitive bound read")
                    val field = trees.getElement(result.parentPath) as? VariableElement
                    if (consumer.expression !== result.leaf || field == null || !stock(field.enclosingElement) ||
                        field.simpleName.toString() !in fields || field.asType().toString() != "double" ||
                        field.modifiers != setOf(Modifier.PUBLIC,Modifier.FINAL))
                        hold(t,"Only the exact native final double bounds may consume the new box")
                    val id = fresh.identifier
                    val spelling = src.substring(pos(id),end(id))
                    val typeEdit = when {
                        spelling == owner -> Edit(pos(id),end(id),newOwner)
                        spelling == "AxisAlignedBB" && explicitImport != null -> {
                            constructorNames += id
                            null
                        }
                        else -> hold(t,"The native box requires an exact single-type import or fully qualified owner")
                    }
                    val b = end(select)
                    val a = b - method.length
                    if (a <= end(select.expression) || b > src.length || src.substring(a,b) != method ||
                        !Regex("\\s*\\.\\s*").matches(src.substring(end(select.expression),a)))
                        hold(t,"Exact symmetric expansion suffix was not found")
                    sites += Site(Edit(a,b,newMethod),typeEdit,line(t),field.simpleName.toString())
                }
                super.visitMethodInvocation(t,u)
            }
        }.scan(unit,null)
        if (constructorNames.isNotEmpty())
            nativeSimpleNames.firstOrNull { it !in constructorNames }?.let {
                hold(it,"Changing the native box import would also retarget an unproved type use")
            }
        val importEdit = if (staged || sites.none { it.type == null }) null else {
            val id = requireNotNull(explicitImport).qualifiedIdentifier
            require(src.substring(pos(id),end(id)) == owner) { "Noncanonical native box import spelling" }
            Edit(pos(id),end(id),newOwner)
        }
        return Proof(sites,importEdit)
    }
}

internal class ForgeTypedFreshAabbGrowPass(inputs: Path):
    ForgeTypedRegistryFieldPass(inputs,schema,profile,targetAuthority,explicitPlanner=ForgeTypedFreshAabbGrow::prepare, stagedOwner="net.minecraft.util.math.AxisAlignedBB") {
    companion object {
        const val profile="forge1122-typed-fresh-aabb-grow-v1"
        private const val targetAuthority="99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1"
        private val schema=TypedRegistryFieldSchema("net.minecraft.util.AxisAlignedBB","",emptyList())
    }
}
