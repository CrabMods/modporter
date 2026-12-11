package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType

/** Rename only a proven stock material used directly by a stock one-argument block constructor. */
internal object ForgeTypedBlockConstructorMaterial {
    private const val material="net.minecraft.block.material.Material"
    private val bases=setOf("net.minecraft.block.Block","net.minecraft.block.BlockRotatedPillar")
    private val equivalents=mapOf("wood" to "WOOD","rock" to "ROCK","iron" to "IRON")
    private data class Site(val offset: Int,val end: Int,val line: Int,val token: String,val owner: String,val targetToken: String)
    private data class Plan(val sites: List<Site>)

    fun prepare(p: ForgeTypedRegistryFieldPlanner,sources: Map<Path,String>,old: Path,target: Path,write: Boolean):
        List<ForgeTypedRegistryFieldPlanner.Prepared> {
        require(sources.values.none { "\\u" in it }) { "Escaped Java is outside the exact constructor-material profile" }
        val before=try {
            p.analyze(sources,listOf(old),"old") { graph ->
                graph.associate { it.file to inspect(it,sources.getValue(it.file),false) }
            }
        } catch (failed: ForgeTypedRegistryFieldPlanner.AttributionFailure) {
            try { p.analyze(sources,listOf(target),"target") {} }
            catch (_: ForgeTypedRegistryFieldPlanner.AttributionFailure) { throw failed }
            return emptyList()
        }.filterValues { it.sites.isNotEmpty() }
        if(before.isEmpty()) return emptyList()
        require(!write || before.size==1) { "The exact constructor-material profile writes only one guarded Java unit" }
        val staged=sources.toMutableMap()
        val expected=before.mapValues { (file,plan) ->
            val byOffset=plan.sites.sortedBy(Site::offset)
            require(byOffset.zipWithNext().none { (a,b) -> a.end>b.offset })
            staged[file]=StringBuilder(sources.getValue(file)).apply {
                byOffset.asReversed().forEach { replace(it.offset,it.end,it.targetToken) }
            }.toString()
            byOffset.map { Triple(it.offset,it.owner,it.targetToken) }
        }
        p.analyze(staged,listOf(target),"target") { graph ->
            graph.filter { it.file in expected }.forEach {
                val sites=inspect(it,staged.getValue(it.file),true).sites.sortedBy(Site::offset)
                require(sites.map { site -> Triple(site.offset,site.owner,site.token) }==expected.getValue(it.file)) {
                    "Target no longer proves the same explicit stock constructor and material position"
                }
            }
        }
        return before.map { (f,plan) -> ForgeTypedRegistryFieldPlanner.Prepared(f,staged.getValue(f),plan.sites.map(Site::line)) }
    }

    private fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope,src: String,staged: Boolean): Plan = with(scope) {
        val byName=if(staged) equivalents.values.associateWith { it } else equivalents
        val allowed=Collections.newSetFromMap(IdentityHashMap<Tree,Boolean>())
        val foreign=mutableListOf<Tree>()
        val sites=mutableListOf<Site>()
        fun stock(e: Element?,q: String)=e is TypeElement && e.qualifiedName.contentEquals(q) && trees.getPath(e)==null
        fun symbol(p: TreePath)=trees.getElement(p)
        fun start(t: Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
        fun end(t: Tree)=trees.sourcePositions.getEndPosition(unit,t).toInt()
        fun line(t: Tree)=unit.lineMap.getLineNumber(start(t).toLong()).toInt()
        fun hold(t: Tree,why: String): Nothing=throw ForgeTypedRegistryFieldPlanner.HeldField(file,line(t),why)
        fun nativeField(e: Element?): VariableElement? = (e as? VariableElement)?.takeIf {
            it.kind==ElementKind.FIELD && stock(it.enclosingElement,material) && it.asType().toString()==material &&
                it.modifiers==setOf(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL)
        }
        object : TreePathScanner<Unit,Unit>() {
            override fun visitMethodInvocation(t: MethodInvocationTree,u: Unit?) {
                val p=currentPath
                val selection=t.methodSelect as? IdentifierTree
                if(selection?.name?.contentEquals("super")==true) {
                    val inputs=t.arguments.map { it to nativeField(symbol(TreePath(p,it))) }.filter { it.second!=null }
                    if(inputs.isNotEmpty()) {
                        val arg=t.arguments.singleOrNull() as? MemberSelectTree
                            ?: hold(t,"Expected one directly qualified native material in stock super constructor")
                        val ap=TreePath(p,arg)
                        val field=nativeField(symbol(ap)) ?: hold(arg,"Material expression is not an exact static stock field")
                        val name=field.simpleName.toString()
                        val mapped=byName[name] ?: hold(arg,"Material is outside the proven stock constructor subset")
                        if(!stock(symbol(TreePath(ap,arg.expression)),material))
                            hold(arg,"Material must be qualified by its native type, not a value receiver")
                        val constructor=symbol(TreePath(p,selection)) as? ExecutableElement ?: hold(t,"No exact super constructor binding")
                        val parent=constructor.enclosingElement as? TypeElement ?: hold(t,"No exact stock constructor owner")
                        val owner=parent.qualifiedName.toString()
                        val stmt=p.parentPath?.leaf as? ExpressionStatementTree
                        val body=p.parentPath?.parentPath?.leaf as? BlockTree
                        val enclosing=p.parentPath?.parentPath?.parentPath
                        val authorCtor=enclosing?.let(::symbol) as? ExecutableElement
                        val author=authorCtor?.enclosingElement as? TypeElement
                        if(owner !in bases || !stock(parent,owner) || constructor.kind!=ElementKind.CONSTRUCTOR ||
                            constructor.parameters.map { it.asType().toString() }!=listOf(material) ||
                            constructor.modifiers!=(if(owner in bases && owner.endsWith(".Block")) setOf(Modifier.PUBLIC) else setOf(Modifier.PROTECTED)) ||
                            stmt==null || body?.statements?.firstOrNull()!==stmt || authorCtor?.kind!=ElementKind.CONSTRUCTOR ||
                            (author?.superclass as? DeclaredType)?.asElement()!=parent)
                            hold(t,"Expected the first explicit super statement bound to the one-material stock Block/Pillar constructor")
                        val e=end(arg)
                        val a=e-name.length
                        if(a<=end(arg.expression) || e>src.length || src.substring(a,e)!=name ||
                            src.substring(end(arg.expression),a)!=".")
                            hold(arg,"Material suffix is not an exact unescaped member selection")
                        allowed.add(arg)
                        sites.add(Site(a,e,line(arg),name,owner,mapped))
                    }
                }
                super.visitMethodInvocation(t,u)
            }
            override fun visitMemberSelect(t: MemberSelectTree,u: Unit?) {
                if(nativeField(symbol(currentPath))!=null) foreign.add(t)
                super.visitMemberSelect(t,u)
            }
            override fun visitIdentifier(t: IdentifierTree,u: Unit?) {
                if(nativeField(symbol(currentPath))!=null) foreign.add(t)
                super.visitIdentifier(t,u)
            }
        }.scan(unit,null)
        foreign.firstOrNull { it !in allowed }?.let { hold(it,"Native material used outside the closed stock super invocation") }
        return Plan(sites)
    }
}

internal class ForgeTypedBlockConstructorMaterialPass(inputs: Path):
    ForgeTypedRegistryFieldPass(inputs,schema,profile,targetAuthority,explicitPlanner=ForgeTypedBlockConstructorMaterial::prepare) {
    companion object {
        const val profile="forge1122-typed-stock-super-material-v1"
        private const val targetAuthority="99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1"
        private val schema=TypedRegistryFieldSchema("net.minecraft.block.material.Material","",emptyList())
    }
}
