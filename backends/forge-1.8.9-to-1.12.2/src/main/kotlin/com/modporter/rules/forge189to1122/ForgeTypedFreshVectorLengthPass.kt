package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.*
import javax.lang.model.type.TypeKind

internal class ForgeTypedFreshVectorLengthPass(inputs:Path) : ForgeTypedRegistryFieldPass(
    inputs,TypedRegistryFieldSchema(oldOwner,"",emptyList()),profile,
    "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1",
    explicitPlanner=::prepare,stagedOwner=newOwner,
    explicitDescription="Preserve an inline fresh vector positive-length test" to
        "Both compilers bind the stock three-double constructor and positive-length comparison without exposing a floating result or its NaN payload."
){
    companion object {
        const val profile="forge1122-typed-fresh-vector-positive-length-v1"
        private const val oldOwner="net.minecraft.util.Vec3"
        private const val newOwner="net.minecraft.util.math.Vec3d"
        private data class Edit(val a:Int,val b:Int,val text:String)
        private data class Site(val start:Int,val line:Int,val consumer:String)
        private data class Proof(val edits:List<Edit>,val sites:List<Site>)

        private fun prepare(p:ForgeTypedRegistryFieldPlanner,src:Map<Path,String>,old:Path,target:Path,write:Boolean):
            List<ForgeTypedRegistryFieldPlanner.Prepared>{
            require(src.values.none{"\\u" in it}){"Escaped Java is outside the fresh vector-length profile"}
            val before=try{p.analyze(src,listOf(old),"old"){g->g.associate{it.file to inspect(it,src.getValue(it.file),false)}}}
            catch(e:ForgeTypedRegistryFieldPlanner.AttributionFailure){
                try{p.analyze(src,listOf(target),"target"){}}
                catch(_:ForgeTypedRegistryFieldPlanner.AttributionFailure){throw e}
                return emptyList()
            }.filterValues{it.sites.isNotEmpty()}
            if(before.isEmpty())return emptyList()
            require(!write||before.size==1){"One edited Java unit is required for fresh vector-length migration"}
            val after=src.toMutableMap()
            val expected=before.mapValues{(f,r)->
                val edits=r.edits.sortedBy(Edit::a)
                require(edits.zipWithNext().none{(l,v)->l.b>v.a})
                after[f]=StringBuilder(src.getValue(f)).apply{edits.asReversed().forEach{replace(it.a,it.b,it.text)}}.toString()
                r.sites.map{ v-> v.start+edits.filter{it.b<=v.start}.sumOf{it.text.length-(it.b-it.a)} to v.consumer }.sortedBy{it.first}
            }
            p.analyze(after,listOf(target),"target"){g->
                val actual=g.associate{it.file to inspect(it,after.getValue(it.file),true).sites.map{site->site.start to site.consumer}.sortedBy{it.first}}
                    .filterValues{it.isNotEmpty()}
                require(actual==expected){"Staged fresh vector-length call does not bind the exact native fresh vector length role"}
            }
            return before.map{(path,r)->ForgeTypedRegistryFieldPlanner.Prepared(path,after.getValue(path),r.sites.map{it.line})}
        }

        private fun inspect(g:ForgeTypedRegistryFieldPlanner.Scope,text:String,target:Boolean):Proof=with(g){
            val owner=if(target)newOwner else oldOwner
            val short=owner.substringAfterLast('.')
            val typeNodes=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
            val edits=mutableListOf<Edit>();val sites=mutableListOf<Site>()
            fun a(t:Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
            fun b(t:Tree)=trees.sourcePositions.getEndPosition(unit,t).toInt()
            fun ln(t:Tree)=unit.lineMap.getLineNumber(a(t).toLong()).toInt()
            fun hold(t:Tree,why:String):Nothing=throw ForgeTypedRegistryFieldPlanner.HeldField(file,ln(t),why)
            fun stock(e:Element?,q:String=owner)=e is TypeElement&&e.qualifiedName.contentEquals(q)&&trees.getPath(e)==null
            fun permit(t:Tree){typeNodes+=t;if(t is MemberSelectTree)permit(t.expression)}
            fun edit(t:Tree,from:String,to:String,suffix:Boolean=false){
                val end=b(t);val start=if(suffix)end-from.length else a(t)
                if(start<0||end !in (start+1)..text.length||text.substring(start,end)!=from)
                    hold(t,"Missing exact native fresh vector-length token")
                if(!target)edits+=Edit(start,end,to)
            }
            val imported=unit.imports.filter{!it.isStatic&&it.qualifiedIdentifier.toString()==owner}
            if(imported.size>1)hold(imported[1],"Repeated native vector imports are outside this profile")
            object:TreePathScanner<Unit,Unit>(){
                override fun visitMemberReference(t:MemberReferenceTree,u:Unit?){
                    val e=trees.getElement(currentPath)
                    if(e is ExecutableElement && stock(e.enclosingElement))
                        hold(t,"Native vector constructor references are not direct allocations")
                    super.visitMemberReference(t,u)
                }
                override fun visitNewClass(t:NewClassTree,u:Unit?){
                    val p=currentPath;val q=t.identifier
                    val nativeType=trees.getElement(TreePath(p,q))
                    if(stock(nativeType)){
                        val m=trees.getElement(p) as? ExecutableElement
                        if(m==null || m.kind!=ElementKind.CONSTRUCTOR||!stock(m.enclosingElement)||
                            m.parameters.map{it.asType().toString()}!=listOf("double","double","double")||
                            m.modifiers!=setOf(Modifier.PUBLIC)||t.arguments.size!=3||
                            t.arguments.any{trees.getTypeMirror(TreePath(p,it)).kind!=TypeKind.DOUBLE}||
                            t.typeArguments.isNotEmpty()||t.enclosingExpression!=null||t.classBody!=null)
                            hold(t,"Only the native constructor with three exact double expressions is supported")
                        val selectPath=p.parentPath ?: hold(t,"Native vector must not escape")
                        val select=selectPath.leaf as? MemberSelectTree ?: hold(t,"Native vector must not escape")
                        val consumer=selectPath.parentPath?.leaf as? MethodInvocationTree
                            ?: hold(t,"Native vector must not escape")
                        val called=trees.getElement(selectPath) as? ExecutableElement
                        if(select.expression!==t||consumer.methodSelect!==select||consumer.arguments.isNotEmpty()||
                            consumer.typeArguments.isNotEmpty()||called==null||!stock(called.enclosingElement)||
                            !called.simpleName.contentEquals("lengthVector")||called.parameters.isNotEmpty()||
                            called.returnType.kind!=TypeKind.DOUBLE||called.modifiers!=setOf(Modifier.PUBLIC))
                            hold(select,"Expected immediate native lengthVector()double")
                        // Native builds can select different NaN payloads; only this exact primitive
                        // comparison is invariant, never a floating-point result or accumulation.
                        val comparison=selectPath.parentPath?.parentPath?.leaf as? BinaryTree
                            ?: hold(consumer,"The native length must be consumed only by a direct > +0.0 test")
                        val zero=(comparison.rightOperand as? LiteralTree)?.value as? Double
                        if(comparison.kind!=Tree.Kind.GREATER_THAN || comparison.leftOperand!==consumer ||
                            zero==null || java.lang.Double.doubleToRawLongBits(zero)!=0L)
                            hold(consumer,"Only the native positive-length test against literal double +0.0 is supported")
                        when(q.toString()){
                            owner->edit(q,owner,newOwner)
                            short->{
                                if(imported.isEmpty())hold(q,"An explicit native vector import is required")
                                edit(q,short,newOwner.substringAfterLast('.'))
                            }
                            else->hold(q,"Unsupported native vector type syntax")
                        }
                        permit(q)
                        sites+=Site(a(t),ln(t),"positive-length")
                    }
                    super.visitNewClass(t,u)
                }
            }.scan(unit,null)
            if(sites.isEmpty())return Proof(emptyList(),emptyList())
            imported.singleOrNull()?.let{permit(it.qualifiedIdentifier);edit(it.qualifiedIdentifier,owner,newOwner)}
            object:TreePathScanner<Unit,Unit>(){
                private fun check(t:Tree){
                    if(stock(trees.getElement(currentPath))&&t !in typeNodes)
                        hold(t,"Unrelated nominal vector use would change with the import")
                }
                override fun visitIdentifier(t:IdentifierTree,u:Unit?){check(t);super.visitIdentifier(t,u)}
                override fun visitMemberSelect(t:MemberSelectTree,u:Unit?){check(t);super.visitMemberSelect(t,u)}
            }.scan(unit,null)
            return Proof(edits,sites)
        }
    }
}
