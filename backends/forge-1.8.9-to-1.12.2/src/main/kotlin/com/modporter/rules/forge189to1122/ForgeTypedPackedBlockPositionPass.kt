package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.*
import javax.lang.model.type.TypeKind

internal class ForgeTypedPackedBlockPositionPass(inputs:Path) : ForgeTypedRegistryFieldPass(
    inputs,TypedRegistryFieldSchema(oldOwner,"",emptyList()),profile,
    "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1",
    explicitPlanner=::prepare,stagedOwner=newOwner,
    explicitDescription="Preserve exact vanilla packed BlockPos reads" to
        "Both compilers bind the same long decoder and only a direct stock primitive axis or roundtrip read."
){
    companion object {
        const val profile="forge1122-typed-packed-block-position-v1"
        private const val oldOwner="net.minecraft.util.BlockPos"
        private const val newOwner="net.minecraft.util.math.BlockPos"
        private const val method="fromLong"
        private data class Edit(val a:Int,val b:Int,val text:String)
        private data class Site(val start:Int,val line:Int,val consumer:String)
        private data class Proof(val edits:List<Edit>,val sites:List<Site>)

        private fun prepare(p:ForgeTypedRegistryFieldPlanner,src:Map<Path,String>,old:Path,target:Path,write:Boolean):
            List<ForgeTypedRegistryFieldPlanner.Prepared>{
            require(src.values.none{"\\u" in it}){"Escaped Java is outside the packed-position profile"}
            val before=try{p.analyze(src,listOf(old),"old"){g->g.associate{it.file to inspect(it,src.getValue(it.file),false)}}}
            catch(e:ForgeTypedRegistryFieldPlanner.AttributionFailure){
                try{p.analyze(src,listOf(target),"target"){}}
                catch(_:ForgeTypedRegistryFieldPlanner.AttributionFailure){throw e}
                return emptyList()
            }.filterValues{it.sites.isNotEmpty()}
            if(before.isEmpty())return emptyList()
            require(!write||before.size==1){"One edited Java unit is required for packed-position migration"}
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
                require(actual==expected){"Staged packed-position call does not bind the exact native long-to-position role"}
            }
            return before.map{(path,r)->ForgeTypedRegistryFieldPlanner.Prepared(path,after.getValue(path),r.sites.map{it.line})}
        }

        private fun inspect(g:ForgeTypedRegistryFieldPlanner.Scope,text:String,target:Boolean):Proof=with(g){
            val owner=if(target)newOwner else oldOwner
            val vector=if(target)"net.minecraft.util.math.Vec3i" else "net.minecraft.util.Vec3i"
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
                    hold(t,"Missing exact native packed-position token")
                if(!target)edits+=Edit(start,end,to)
            }
            fun native(e:Element?)=e is ExecutableElement&&stock(e.enclosingElement)&&e.simpleName.contentEquals(method)
            val imported=unit.imports.filter{!it.isStatic&&it.qualifiedIdentifier.toString()==owner}
            if(imported.size>1)hold(imported[1],"Repeated native position imports are outside this profile")
            object:TreePathScanner<Unit,Unit>(){
                override fun visitMemberReference(t:MemberReferenceTree,u:Unit?){
                    if(native(trees.getElement(currentPath)))hold(t,"Packed-position method references are not direct calls")
                    super.visitMemberReference(t,u)
                }
                override fun visitMethodInvocation(t:MethodInvocationTree,u:Unit?){
                    val p=currentPath;val m=trees.getElement(p) as? ExecutableElement
                    if(native(m)){
                        val s=t.methodSelect as? MemberSelectTree ?: hold(t,"Use an explicit native position type qualifier")
                        val q=s.expression
                        if(m!!.parameters.map{it.asType().toString()}!=listOf("long")||
                            m.returnType.toString()!=owner||m.modifiers!=setOf(Modifier.PUBLIC,Modifier.STATIC)||
                            t.arguments.size!=1||t.typeArguments.isNotEmpty()||
                            trees.getTypeMirror(TreePath(p,t.arguments.single())).kind!=TypeKind.LONG||
                            !stock(trees.getElement(TreePath(TreePath(p,s),q))))
                            hold(t,"Packed decoding requires exact native fromLong(long) and a non-evaluated type qualifier")
                        val selectPath=p.parentPath ?: hold(t,"Native position must not escape")
                        val select=selectPath.leaf as? MemberSelectTree ?: hold(t,"Native position must not escape")
                        val consumerPath=selectPath.parentPath ?: hold(t,"Native position must not escape")
                        val consumer=consumerPath.leaf as? MethodInvocationTree ?: hold(t,"Native position must not escape")
                        val cm=trees.getElement(selectPath) as? ExecutableElement
                        val op=cm?.simpleName?.toString() ?: hold(t,"Expected exact primitive stock position getter")
                        val type=when(op){
                            "getX","getY","getZ" -> vector to "int"
                            "toLong" -> owner to "long"
                            else -> hold(t,"Only native scalar axis and roundtrip reads are supported")
                        }
                        if(select.expression!==t||consumer.methodSelect!==select||consumer.arguments.isNotEmpty()||
                            consumer.typeArguments.isNotEmpty()||!stock(cm.enclosingElement,type.first)||cm.parameters.isNotEmpty()||
                            cm.returnType.toString()!=type.second||cm.modifiers!=setOf(Modifier.PUBLIC))
                            hold(t,"Expected exact native scalar consumer and descriptor")
                        when(q.toString()){
                            owner->edit(q,owner,newOwner)
                            short->{
                                if(imported.isEmpty())hold(q,"An explicit position import is required")
                                permit(q)
                            }
                            else->hold(q,"Unsupported native position type spelling")
                        }
                        permit(q)
                        sites+=Site(a(t),ln(t),op)
                    }
                    super.visitMethodInvocation(t,u)
                }
            }.scan(unit,null)
            if(sites.isEmpty())return Proof(emptyList(),emptyList())
            imported.singleOrNull()?.let{permit(it.qualifiedIdentifier);edit(it.qualifiedIdentifier,owner,newOwner)}
            object:TreePathScanner<Unit,Unit>(){
                private fun check(t:Tree){
                    if(stock(trees.getElement(currentPath))&&t !in typeNodes)
                        hold(t,"Unrelated nominal position use would change with the import")
                }
                override fun visitIdentifier(t:IdentifierTree,u:Unit?){check(t);super.visitIdentifier(t,u)}
                override fun visitMemberSelect(t:MemberSelectTree,u:Unit?){check(t);super.visitMemberSelect(t,u)}
            }.scan(unit,null)
            return Proof(edits,sites)
        }
    }
}
