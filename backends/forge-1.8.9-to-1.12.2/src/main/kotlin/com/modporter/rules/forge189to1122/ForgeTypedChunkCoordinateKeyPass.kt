package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.*
import javax.lang.model.type.TypeKind

internal class ForgeTypedChunkCoordinateKeyPass(inputs:Path) : ForgeTypedRegistryFieldPass(
    inputs,TypedRegistryFieldSchema(oldOwner,"",emptyList()),profile,
    explicitPlanner=::prepare,stagedOwner=newOwner,
    explicitDescription="Preserve the exact vanilla signed X/Z chunk key" to
        "Both compiler passes attribute the native static two-int-to-long operation with unchanged argument evaluation."
){
    companion object {
        const val profile="forge1122-typed-chunk-coordinate-key-v1"
        private const val oldOwner="net.minecraft.world.ChunkCoordIntPair"
        private const val newOwner="net.minecraft.util.math.ChunkPos"
        private const val oldMethod="chunkXZ2Int"
        private const val newMethod="asLong"
        private data class Edit(val a:Int,val b:Int,val text:String)
        private data class Proof(val edits:List<Edit>,val sites:List<Pair<Int,Int>>)

        private fun prepare(p:ForgeTypedRegistryFieldPlanner,src:Map<Path,String>,old:Path,target:Path,write:Boolean):
            List<ForgeTypedRegistryFieldPlanner.Prepared>{
            require(src.values.none{"\\u" in it}){"Escaped Java is outside the chunk-key profile"}
            val before=try{p.analyze(src,listOf(old),"old"){g->g.associate{it.file to inspect(it,src.getValue(it.file),false)}}}
            catch(e:ForgeTypedRegistryFieldPlanner.AttributionFailure){
                try{p.analyze(src,listOf(target),"target"){}}
                catch(_:ForgeTypedRegistryFieldPlanner.AttributionFailure){throw e}
                return emptyList()
            }.filterValues{it.sites.isNotEmpty()}
            if(before.isEmpty())return emptyList()
            require(!write||before.size==1){"One edited Java unit is required for chunk-key migration"}
            val after=src.toMutableMap()
            val expected=before.mapValues{(f,r)->
                val edits=r.edits.sortedBy(Edit::a)
                require(edits.zipWithNext().none{(l,v)->l.b>v.a})
                after[f]=StringBuilder(src.getValue(f)).apply{edits.asReversed().forEach{replace(it.a,it.b,it.text)}}.toString()
                r.sites.map{(a,_)->a+edits.filter{it.b<=a}.sumOf{it.text.length-(it.b-it.a)}}.sorted()
            }
            p.analyze(after,listOf(target),"target"){g->
                val actual=g.associate{it.file to inspect(it,after.getValue(it.file),true).sites.map{site->site.first}.sorted()}
                    .filterValues{it.isNotEmpty()}
                require(actual==expected){"Staged chunk-key call does not bind the exact native X,Z-to-long role"}
            }
            return before.map{(path,r)->ForgeTypedRegistryFieldPlanner.Prepared(path,after.getValue(path),r.sites.map{it.second})}
        }

        private fun inspect(g:ForgeTypedRegistryFieldPlanner.Scope,text:String,target:Boolean):Proof=with(g){
            val owner=if(target)newOwner else oldOwner
            val method=if(target)newMethod else oldMethod
            val short=owner.substringAfterLast('.')
            val typeNodes=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
            val edits=mutableListOf<Edit>();val sites=mutableListOf<Pair<Int,Int>>()
            fun a(t:Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
            fun b(t:Tree)=trees.sourcePositions.getEndPosition(unit,t).toInt()
            fun ln(t:Tree)=unit.lineMap.getLineNumber(a(t).toLong()).toInt()
            fun hold(t:Tree,why:String):Nothing=throw ForgeTypedRegistryFieldPlanner.HeldField(file,ln(t),why)
            fun stock(e:Element?)=e is TypeElement&&e.qualifiedName.contentEquals(owner)&&trees.getPath(e)==null
            fun permit(t:Tree){typeNodes+=t;if(t is MemberSelectTree)permit(t.expression)}
            fun edit(t:Tree,from:String,to:String,suffix:Boolean=false){
                val end=b(t);val start=if(suffix)end-from.length else a(t)
                if(start<0||end !in (start+1)..text.length||text.substring(start,end)!=from)
                    hold(t,"Missing exact native chunk-key token")
                if(!target)edits+=Edit(start,end,to)
            }
            fun native(e:Element?)=e is ExecutableElement&&stock(e.enclosingElement)&&e.simpleName.contentEquals(method)
            val imported=unit.imports.filter{!it.isStatic&&it.qualifiedIdentifier.toString()==owner}
            if(imported.size>1)hold(imported[1],"Repeated native chunk-coordinate imports are outside this profile")
            object:TreePathScanner<Unit,Unit>(){
                override fun visitMemberReference(t:MemberReferenceTree,u:Unit?){
                    if(native(trees.getElement(currentPath)))hold(t,"Chunk-key method references are not direct calls")
                    super.visitMemberReference(t,u)
                }
                override fun visitMethodInvocation(t:MethodInvocationTree,u:Unit?){
                    val p=currentPath;val m=trees.getElement(p) as? ExecutableElement
                    if(native(m)&&(!target||m!!.parameters.size==2)){
                        val s=t.methodSelect as? MemberSelectTree ?: hold(t,"Use an explicit native chunk type qualifier")
                        val q=s.expression
                        if(m!!.parameters.map{it.asType().toString()}!=listOf("int","int")||
                            m.returnType.toString()!="long"||m.modifiers!=setOf(Modifier.PUBLIC,Modifier.STATIC)||
                            t.arguments.size!=2||t.typeArguments.isNotEmpty()||
                            t.arguments.any{trees.getTypeMirror(TreePath(p,it)).kind!=TypeKind.INT}||
                            !stock(trees.getElement(TreePath(TreePath(p,s),q))))
                            hold(t,"Chunk keys require the stock (int,int)long method and an unevaluated native type qualifier")
                        when(q.toString()){
                            owner->edit(q,owner,newOwner)
                            short->{
                                if(imported.isEmpty())hold(q,"An explicit chunk-coordinate import is required")
                                edit(q,short,newOwner.substringAfterLast('.'))
                            }
                            else->hold(q,"Unsupported native chunk type spelling")
                        }
                        permit(q);edit(s,method,newMethod,true)
                        sites+=a(t) to ln(t)
                    }
                    super.visitMethodInvocation(t,u)
                }
            }.scan(unit,null)
            if(sites.isEmpty())return Proof(emptyList(),emptyList())
            imported.singleOrNull()?.let{permit(it.qualifiedIdentifier);edit(it.qualifiedIdentifier,owner,newOwner)}
            object:TreePathScanner<Unit,Unit>(){
                private fun check(t:Tree){
                    if(stock(trees.getElement(currentPath))&&t !in typeNodes)
                        hold(t,"Unrelated nominal chunk-coordinate use would change with the import")
                }
                override fun visitIdentifier(t:IdentifierTree,u:Unit?){check(t);super.visitIdentifier(t,u)}
                override fun visitMemberSelect(t:MemberSelectTree,u:Unit?){check(t);super.visitMemberSelect(t,u)}
            }.scan(unit,null)
            return Proof(edits,sites)
        }
    }
}
