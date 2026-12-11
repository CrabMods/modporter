package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind

/** Retargets only scalar observations of a fresh stock normalization; the zero result is not identity-equivalent. */
internal object ForgeTypedFreshNormalizedVector {
    private const val oldOwner="net.minecraft.util.Vec3"
    private const val targetOwner="net.minecraft.util.math.Vec3d"
    private val fields=mapOf("xCoord" to "x","yCoord" to "y","zCoord" to "z")
    private data class Edit(val start:Int,val end:Int,val text:String)
    private data class Scalar(val at:Int,val axis:String)
    private data class Witness(val at:Int,val line:Int,val reads:List<Scalar>)
    private data class Plan(val edits:List<Edit>,val witnesses:List<Witness>)
    private data class Local(val at:Int,val line:Int,val method:MethodTree,val reads:MutableList<Scalar> = mutableListOf())

    fun prepare(planner:ForgeTypedRegistryFieldPlanner,sources:Map<Path,String>,old:Path,target:Path,writing:Boolean):
        List<ForgeTypedRegistryFieldPlanner.Prepared> {
        require(sources.values.none { "\\u" in it }) { "Escaped Java is outside the exact normalized vector profile" }
        val planned=try {
            planner.analyze(sources,listOf(old),"old") { graph ->
                graph.associate { it.file to inspect(it,sources.getValue(it.file),false) }
            }.filterValues { it.witnesses.isNotEmpty() }
        } catch(failure:ForgeTypedRegistryFieldPlanner.AttributionFailure) {
            try { planner.analyze(sources,listOf(target),"target") {} }
            catch(_:ForgeTypedRegistryFieldPlanner.AttributionFailure) { throw failure }
            return emptyList()
        }
        if(planned.isEmpty()) return emptyList()
        require(!writing || planned.size==1) { "Fresh scalar normalization writes only one independently guarded Java unit" }
        val staged=sources.toMutableMap()
        val expected=planned.mapValues { (file,p) ->
            val edits=p.edits.sortedBy(Edit::start)
            require(edits.zipWithNext().none { (a,b)->a.end>b.start }) { "Overlapping native normalized vector tokens" }
            staged[file]=StringBuilder(sources.getValue(file)).apply {
                edits.asReversed().forEach { replace(it.start,it.end,it.text) }
            }.toString()
            fun at(position:Int)=position+edits.filter { it.end<=position }.sumOf { it.text.length-(it.end-it.start) }
            p.witnesses.sortedBy(Witness::at).map { w-> w.copy(at=at(w.at), reads=w.reads.map { r->r.copy(at=at(r.at)) }) }
        }
        planner.analyze(staged,listOf(target),"target") { graph ->
            graph.filter { it.file in expected }.forEach {
                val witnesses=inspect(it,staged.getValue(it.file),true).witnesses.sortedBy(Witness::at)
                require(witnesses==expected.getValue(it.file)) { "Target normalization construction or scalar observation differs" }
            }
        }
        return planned.map { (file,p) -> ForgeTypedRegistryFieldPlanner.Prepared(file,staged.getValue(file),p.witnesses.map(Witness::line)) }
    }

    private fun inspect(scope:ForgeTypedRegistryFieldPlanner.Scope,source:String,target:Boolean):Plan = with(scope) {
        val owner=if(target) targetOwner else oldOwner
        val edits=mutableListOf<Edit>()
        val locals=linkedMapOf<VariableElement,Local>()
        val closedTypes=Collections.newSetFromMap(IdentityHashMap<Tree,Boolean>())
        val coveredNormalizations=Collections.newSetFromMap(IdentityHashMap<Tree,Boolean>())
        fun start(t:Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
        fun end(t:Tree)=trees.sourcePositions.getEndPosition(unit,t).toInt()
        fun line(t:Tree)=unit.lineMap.getLineNumber(start(t).toLong()).toInt()
        fun hold(t:Tree,why:String):Nothing=throw ForgeTypedRegistryFieldPlanner.HeldField(file,line(t),why)
        fun stock(e:Element?)=e is TypeElement && e.qualifiedName.contentEquals(owner) && trees.getPath(e)==null
        fun vector(e:javax.lang.model.type.TypeMirror?)=stock((e as? DeclaredType)?.asElement())
        fun unwrap(p0:TreePath):TreePath {
            var p=p0
            while(p.leaf is ParenthesizedTree)p=TreePath(p,(p.leaf as ParenthesizedTree).expression)
            return p
        }
        fun ordinaryMethod(p0:TreePath):MethodTree? {
            var p:TreePath?=p0
            while(true) {
                val current=p ?: return null
                when(val t=current.leaf) {
                    is MethodTree -> return t
                    is ClassTree, is LambdaExpressionTree -> return null
                }
                p=current.parentPath
            }
        }
        val explicit=unit.imports.singleOrNull { !it.isStatic && it.qualifiedIdentifier.toString()==owner }
        explicit?.let { closedTypes+=it.qualifiedIdentifier }
        val simple=owner.substringAfterLast('.')
        fun typeToken(t:Tree) {
            closedTypes+=t
            val a=start(t);val z=end(t)
            if(a<0 || z !in (a+1)..source.length) hold(t,"Missing exact vector source span")
            val text=source.substring(a,z)
            if(text !in setOf(owner,simple)) hold(t,"Annotated or unbound vector type spelling is outside the normalized scope")
            if(!target) edits+=Edit(a,z,if(text==simple && explicit!=null) "Vec3d" else targetOwner)
        }
        object:TreePathScanner<Unit,Unit>() {
            override fun visitVariable(t:VariableTree,u:Unit?) {
                val path=currentPath
                val local=trees.getElement(path) as? VariableElement
                if(local!=null && local.kind==ElementKind.LOCAL_VARIABLE && vector(local.asType()) && t.initializer!=null) {
                    val init=unwrap(TreePath(path,t.initializer))
                    val call=init.leaf as? MethodInvocationTree
                    val select=call?.methodSelect as? MemberSelectTree
                    val native=trees.getElement(init) as? ExecutableElement
                    if(select!=null && native!=null && stock(native.enclosingElement) && native.simpleName.contentEquals("normalize") &&
                        native.parameters.isEmpty() && vector(native.returnType)) {
                        val method=ordinaryMethod(path) ?: hold(t,"Normalized vector must be an ordinary uncaptured method local")
                        val receiver=unwrap(TreePath(TreePath(init,select),select.expression))
                        val fresh=receiver.leaf as? NewClassTree
                            ?: hold(t,"Normalized vector receiver must be fresh stock, not an open virtual receiver")
                        val ctor=trees.getElement(receiver) as? ExecutableElement
                        if(fresh.classBody!=null || fresh.enclosingExpression!=null || fresh.typeArguments.isNotEmpty() ||
                            call!!.arguments.isNotEmpty() || call.typeArguments.isNotEmpty() || native.modifiers!=setOf(Modifier.PUBLIC) ||
                            ctor==null || !stock(ctor.enclosingElement) || ctor.modifiers!=setOf(Modifier.PUBLIC) ||
                            ctor.parameters.map { it.asType().kind }!=List(3){TypeKind.DOUBLE})
                            hold(t,"Expected exact stock three-double construction and no-argument normalization")
                        typeToken(t.type)
                        typeToken(fresh.identifier)
                        locals[local]=Local(start(t.type),line(t),method)
                        coveredNormalizations+=call
                    }
                }
                super.visitVariable(t,u)
            }
        }.scan(unit,null)
        object:TreePathScanner<Unit,Unit>() {
            fun verifyType(t:Tree) {
                if(locals.isNotEmpty() && stock(trees.getElement(currentPath)) && t !in closedTypes)
                    hold(t,"Another native vector type use leaves the normalization unit open")
            }
            override fun visitMethodInvocation(t:MethodInvocationTree,u:Unit?) {
                val selected=trees.getElement(currentPath) as? ExecutableElement
                if(selected!=null && stock(selected.enclosingElement) && selected.simpleName.contentEquals("normalize") &&
                    selected.parameters.isEmpty() && vector(selected.returnType) && t !in coveredNormalizations)
                    hold(t,"Native normalized vector must not escape directly, expose identity, or bypass a closed method local")
                super.visitMethodInvocation(t,u)
            }
            override fun visitMemberSelect(t:MemberSelectTree,u:Unit?) {
                verifyType(t);super.visitMemberSelect(t,u)
            }
            override fun visitIdentifier(t:IdentifierTree,u:Unit?) {
                verifyType(t)
                val local=locals[trees.getElement(currentPath)]
                if(local!=null) {
                    var receiver=currentPath
                    while(receiver.parentPath?.leaf is ParenthesizedTree) receiver=receiver.parentPath
                    val parent=receiver.parentPath
                    val select=parent?.leaf as? MemberSelectTree
                    if(select==null || select.expression!==receiver.leaf || ordinaryMethod(currentPath)!==local.method)
                        hold(t,"Normalized vector identity, reassignment or anonymous capture is outside scalar-only scope")
                    val field=trees.getElement(parent) as? VariableElement
                    val original=select.identifier.toString()
                    val axis=if(target) original.takeIf { it in fields.values } else fields[original]
                    if(field==null || !stock(field.enclosingElement) || field.kind!=ElementKind.FIELD ||
                        field.asType().kind!=TypeKind.DOUBLE || field.modifiers!=setOf(Modifier.PUBLIC,Modifier.FINAL) || axis==null)
                        hold(t,"Normalized vector use must be an exact native immutable double coordinate")
                    val end=end(select); val begin=end-original.length
                    if(begin<start(select) || end>source.length || !source.regionMatches(begin,original,0,original.length))
                        hold(t,"Cannot retain native coordinate consumer evaluation order")
                    if(!target) edits+=Edit(begin,end,axis)
                    local.reads+=Scalar(begin,axis)
                }
                super.visitIdentifier(t,u)
            }
        }.scan(unit,null)
        if(locals.isEmpty()) return Plan(emptyList(),emptyList())
        if(!target && explicit!=null) {
            val imp=explicit.qualifiedIdentifier
            edits+=Edit(start(imp),end(imp),targetOwner)
        }
        return Plan(edits,locals.values.map { l ->
            if(l.reads.isEmpty()) throw ForgeTypedRegistryFieldPlanner.HeldField(file,l.line,"No exact scalar observation follows native normalization")
            Witness(l.at,l.line,l.reads.sortedBy(Scalar::at))
        })
    }
}

internal class ForgeTypedFreshNormalizedVectorPass(inputs:Path):ForgeTypedRegistryFieldPass(
    inputs,schema,profile,targetAuthority,explicitPlanner=ForgeTypedFreshNormalizedVector::prepare,stagedOwner="net.minecraft.util.math.Vec3d",
    explicitDescription="Retarget fresh native normalization only when all observations are scalar" to
        "Both pinned compiler graphs prove the fresh three-double native constructor, native normalize and nonescaping immutable coordinate reads."
) {
    companion object {
        const val profile="forge1122-typed-fresh-normalized-vector-v1"
        private const val targetAuthority="99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1"
        private val schema=TypedRegistryFieldSchema("net.minecraft.util.Vec3","fresh normalized vector scalars",emptyList())
    }
}
