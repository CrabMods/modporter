package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType

/** Change only the stock render-layer return type and constant, keeping the virtual override. */
internal object ForgeTypedBlockLayer {
    private const val owner = "net.minecraft.block.Block"
    private const val old = "net.minecraft.util.EnumWorldBlockLayer"
    private const val target = "net.minecraft.util.BlockRenderLayer"
    private val directBases = setOf(owner, "net.minecraft.block.BlockRotatedPillar")
    private val layerConstants = setOf("SOLID", "CUTOUT_MIPPED", "CUTOUT", "TRANSLUCENT")
    private data class Edit(val from: Int, val until: Int, val after: String)
    private data class Site(val offset: Int, val line: Int, val author: String, val constant: String)
    private data class Plan(val edits: List<Edit>, val sites: List<Site>, val widerUse: Int?)

    fun prepare(p: ForgeTypedRegistryFieldPlanner, sources: Map<Path,String>, o: Path, n: Path, write: Boolean):
        List<ForgeTypedRegistryFieldPlanner.Prepared> {
        require(sources.values.none { "\\u" in it }) { "Unicode-escaped Java is outside the exact block-layer profile" }
        val before = try {
            p.analyze(sources,listOf(o),"old") { graph -> val cohort=graph.associate { it.file to inspect(it,sources.getValue(it.file),false) }
                if(cohort.values.any { it.sites.isNotEmpty() }) {
                    cohort.forEach { (file,plan) -> plan.widerUse?.let {
                        throw ForgeTypedRegistryFieldPlanner.HeldField(file,it,"Open callback or competing layer gate in the analyzed cohort")
                    } }
                }
                cohort }
        } catch (failed: ForgeTypedRegistryFieldPlanner.AttributionFailure) {
            try { p.analyze(sources,listOf(n),"target") {} }
            catch (_: ForgeTypedRegistryFieldPlanner.AttributionFailure) { throw failed }
            return emptyList()
        }.filterValues { it.sites.isNotEmpty() }
        require(!write || before.size <= 1) { "The block-layer profile writes at most one guarded Java unit" }
        if (before.isEmpty()) return emptyList()
        val staged = sources.toMutableMap()
        val proof = before.mapValues { (file,plan) ->
            val edits=plan.edits.sortedBy(Edit::from)
            require(edits.zipWithNext().none { (a,b) -> a.until > b.from })
            staged[file]=StringBuilder(sources.getValue(file)).apply {
                edits.asReversed().forEach { replace(it.from,it.until,it.after) }
            }.toString()
            plan.sites.map { site ->
                Triple(site.offset+edits.filter { it.until<=site.offset }.sumOf { it.after.length-(it.until-it.from) },
                    site.author,site.constant)
            }
        }
        p.analyze(staged,listOf(n),"target") { graph ->
            graph.filter { it.file in proof }.forEach { scope ->
                val actual=inspect(scope,staged.getValue(scope.file),true).sites.map { Triple(it.offset,it.author,it.constant) }
                require(actual==proof.getValue(scope.file)) { "The staged layer override no longer binds the stock target slot and same constant" }
            }
        }
        return before.map { (file,plan) ->
            ForgeTypedRegistryFieldPlanner.Prepared(file,staged.getValue(file),plan.sites.map(Site::line))
        }
    }

    private fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope,s: String,staged: Boolean): Plan = with(scope) {
        val layer=if(staged) target else old
        val permitted=Collections.newSetFromMap(IdentityHashMap<Tree,Boolean>())
        val nominal=mutableListOf<Tree>()
        val imports=mutableListOf<Tree>()
        val edits=mutableListOf<Edit>()
        val sites=mutableListOf<Site>()
        var widerUse: Int? = null
        fun element(p: TreePath)=trees.getElement(p)
        fun typeElement(p: TreePath)=(trees.getTypeMirror(p) as? DeclaredType)?.asElement() as? TypeElement
        fun isStock(e: Element?, q: String)=e is TypeElement && e.qualifiedName.contentEquals(q) && trees.getPath(e)==null
        fun start(t: Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
        fun line(t: Tree)=unit.lineMap.getLineNumber(start(t).toLong()).toInt()
        fun hold(t: Tree,reason: String): Nothing=throw ForgeTypedRegistryFieldPlanner.HeldField(file,line(t),reason)
        fun mark(t: Tree) {
            permitted.add(t)
            if(t is MemberSelectTree) mark(t.expression)
        }
        fun spelling(t: Tree, after: Map<String,String>) {
            val a=start(t)
            val b=trees.sourcePositions.getEndPosition(unit,t).toInt()
            if(a<0 || b !in (a+1)..s.length) hold(t,"Missing closed layer source range")
            val replacement=after[s.substring(a,b)] ?: hold(t,"Unrecognized layer type spelling")
            mark(t)
            if(!staged) edits.add(Edit(a,b,replacement))
        }
        object : TreePathScanner<Unit,Unit>() {
            override fun visitImport(t: ImportTree, u: Unit?) {
                val n=t.qualifiedIdentifier
                if(t.isStatic && n.toString().startsWith("$layer.")) hold(t,"Static imports of layer constants are not supported")
                if(!t.isStatic && isStock(element(TreePath(currentPath,n)),layer)) imports.add(n)
                super.visitImport(t,u)
            }
            override fun visitIdentifier(t: IdentifierTree,u: Unit?) {
                if(isStock(element(currentPath),layer)) nominal.add(t)
                super.visitIdentifier(t,u)
            }
            override fun visitMemberSelect(t: MemberSelectTree,u: Unit?) {
                val e=element(currentPath)
                if(isStock(e,layer) || (e?.kind==ElementKind.ENUM_CONSTANT && isStock(e.enclosingElement,layer))) nominal.add(t)
                super.visitMemberSelect(t,u)
            }
            override fun visitMethodInvocation(t: MethodInvocationTree,u: Unit?) {
                val m=element(TreePath(currentPath,t.methodSelect)) as? ExecutableElement
                if(m?.simpleName?.contentEquals("getBlockLayer")==true && m.returnType.toString()==layer)
                    widerUse=widerUse ?: line(t)
                super.visitMethodInvocation(t,u)
            }
            override fun visitMemberReference(t: MemberReferenceTree,u: Unit?) {
                val m=element(currentPath) as? ExecutableElement
                if(m?.simpleName?.contentEquals("getBlockLayer")==true && m.returnType.toString()==layer)
                    widerUse=widerUse ?: line(t)
                super.visitMemberReference(t,u)
            }
            override fun visitMethod(t: MethodTree,u: Unit?) {
                val p=currentPath
                val ret=t.returnType
                if(t.name.contentEquals("canRenderInLayer")) widerUse=widerUse ?: line(t)
                if(t.name.contentEquals("getBlockLayer") && ret!=null && isStock(typeElement(TreePath(p,ret)),layer)) {
                    val m=element(p) as? ExecutableElement ?: hold(t,"Cannot attribute declared override")
                    val a=m.enclosingElement as? TypeElement ?: hold(t,"Missing declaring class")
                    val parent=(a.superclass as? DeclaredType)?.asElement()
                    if(parent !is TypeElement || parent.qualifiedName.toString() !in directBases || trees.getPath(parent)!=null)
                        hold(t,"Expected direct, stock Minecraft Block or BlockRotatedPillar superclass")
                    if(m.modifiers!=setOf(Modifier.PUBLIC) || m.parameters.isNotEmpty() || m.typeParameters.isNotEmpty() ||
                        a.enclosedElements.any { it.kind==ElementKind.METHOD && it.simpleName.contentEquals("canRenderInLayer") })
                        hold(t,"Layer callback must be the ordinary public override with no competing layer gate")
                    val base=elements.getTypeElement(owner)
                    val slot=base?.enclosedElements?.filterIsInstance<ExecutableElement>()?.singleOrNull {
                        it.simpleName.contentEquals("getBlockLayer") && it.parameters.isEmpty() &&
                            it.modifiers==setOf(Modifier.PUBLIC) && it.returnType.toString()==layer
                    }
                    if(!isStock(base,owner) || slot==null || !elements.overrides(m,slot,a))
                        hold(t,"The callback does not override the exact vanilla layer slot")
                    val body=t.body ?: hold(t,"Missing fixed layer body")
                    val returns=body.statements.singleOrNull() as? ReturnTree ?: hold(t,"Layer body is not a single fixed return")
                    val choose=returns.expression as? MemberSelectTree ?: hold(t,"Use one qualified vanilla layer constant")
                    val expr=TreePath(TreePath(TreePath(p,body),returns),choose)
                    val symbol=element(expr) ?: hold(t,"Cannot bind layer constant")
                    val k=symbol.simpleName.toString()
                    if(symbol.kind!=ElementKind.ENUM_CONSTANT || k !in layerConstants || !isStock(symbol.enclosingElement,layer) ||
                        !isStock(element(TreePath(expr,choose.expression)),layer))
                        hold(t,"Only stock layer constants are supported")
                    val choices=mapOf(layer to target,layer.substringAfterLast('.') to target.substringAfterLast('.'))
                    spelling(ret,choices)
                    spelling(choose.expression,choices)
                    permitted.add(choose)
                    sites.add(Site(start(t),line(t),a.qualifiedName.toString(),k))
                }
                super.visitMethod(t,u)
            }
        }.scan(unit,null)
        if(sites.isNotEmpty()) imports.forEach { spelling(it,mapOf(layer to target)) }
        nominal.firstOrNull { it !in permitted }?.let { hold(it,"Layer use outside the fixed override") }
        return Plan(edits,sites,widerUse)
    }
}

internal class ForgeTypedBlockLayerPass(inputs: Path):
    ForgeTypedRegistryFieldPass(inputs,schema,profile,targetAuthority,explicitPlanner=ForgeTypedBlockLayer::prepare) {
    companion object {
        const val profile="forge1122-typed-stock-layer-callback-v1"
        private const val targetAuthority="99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1"
        private val schema=TypedRegistryFieldSchema("net.minecraft.block.Block","",emptyList())
    }
}
