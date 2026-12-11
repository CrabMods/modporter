package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.*

internal class ForgeTypedCanonicalModelKeyPass(inputs:Path) : ForgeTypedRegistryFieldPass(
    inputs,TypedRegistryFieldSchema(oldOwner,"",emptyList()),profile,
    "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1",
    explicitPlanner=::prepare,stagedOwner=newOwner,
    explicitDescription="Preserve a canonical inventory model key projection" to
        "Both compilers bind the stock constructor and immediate scalar access, preserving canonical lower-case model resource identity as a String."
){
    companion object {
        const val profile="forge1122-typed-canonical-model-key-v1"
        private const val oldOwner="net.minecraft.client.resources.model.ModelResourceLocation"
        private const val newOwner="net.minecraft.client.renderer.block.model.ModelResourceLocation"
        private val canonical=Regex("[a-z0-9_.-]+:[a-z0-9_./-]+")
        private data class Edit(val a:Int,val b:Int,val text:String)
        private data class Site(val start:Int,val line:Int,val consumer:String)
        private data class Proof(val edits:List<Edit>,val sites:List<Site>)

        private fun prepare(p:ForgeTypedRegistryFieldPlanner,src:Map<Path,String>,old:Path,target:Path,write:Boolean):
            List<ForgeTypedRegistryFieldPlanner.Prepared>{
            require(src.values.none{"\\u" in it}){"Escaped Java is outside the canonical-model-key profile"}
            val before=try{p.analyze(src,listOf(old),"old"){g->g.associate{it.file to inspect(it,src.getValue(it.file),false)}}}
            catch(e:ForgeTypedRegistryFieldPlanner.AttributionFailure){
                try{p.analyze(src,listOf(target),"target"){}}
                catch(_:ForgeTypedRegistryFieldPlanner.AttributionFailure){throw e}
                return emptyList()
            }.filterValues{it.sites.isNotEmpty()}
            if(before.isEmpty())return emptyList()
            require(!write||before.size==1){"One edited Java unit is required for canonical-model-key migration"}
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
                require(actual==expected){"Staged canonical-model-key call does not bind the exact native canonical model key role"}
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
                    hold(t,"Missing exact native canonical-model-key token")
                if(!target)edits+=Edit(start,end,to)
            }
            fun constant(t:Tree,p:TreePath):String?=when(t){
                is LiteralTree -> t.value as? String
                is ParenthesizedTree -> constant(t.expression,TreePath(p,t.expression))
                is BinaryTree -> if(t.kind!=Tree.Kind.PLUS) null else {
                    val left=constant(t.leftOperand,TreePath(p,t.leftOperand))
                    val right=constant(t.rightOperand,TreePath(p,t.rightOperand))
                    if(left==null||right==null) null else left+right
                }
                is IdentifierTree,is MemberSelectTree -> (trees.getElement(p) as? VariableElement)?.constantValue as? String
                else -> null
            }
            val imported=unit.imports.filter{!it.isStatic&&it.qualifiedIdentifier.toString()==owner}
            if(imported.size>1)hold(imported[1],"Repeated native model location imports are outside this profile")
            object:TreePathScanner<Unit,Unit>(){
                override fun visitMemberReference(t:MemberReferenceTree,u:Unit?){
                    val e=trees.getElement(currentPath)
                    if(e is ExecutableElement && stock(e.enclosingElement))
                        hold(t,"Native model location constructor references are not direct allocations")
                    super.visitMemberReference(t,u)
                }
                override fun visitNewClass(t:NewClassTree,u:Unit?){
                    val p=currentPath;val q=t.identifier
                    val nativeType=trees.getElement(TreePath(p,q))
                    if(stock(nativeType)){
                        val m=trees.getElement(p) as? ExecutableElement
                        if(m==null || m.kind!=ElementKind.CONSTRUCTOR||!stock(m.enclosingElement)||
                            m.parameters.map{it.asType().toString()}!=listOf("java.lang.String","java.lang.String")||
                            m.modifiers!=setOf(Modifier.PUBLIC)||t.arguments.size!=2||
                            t.typeArguments.isNotEmpty()||t.enclosingExpression!=null||t.classBody!=null)
                            hold(t,"Only the native two-String constructor is supported")
                        val key=t.arguments[0]
                        val value=constant(key,TreePath(p,key))
                        if(value==null || !canonical.matches(value)||
                            (t.arguments[1] as? LiteralTree)?.value!="inventory")
                            hold(t,"Expected a constant canonical lower-ASCII namespaced key and literal inventory variant")
                        val selectPath=p.parentPath ?: hold(t,"Native model location must not escape")
                        val select=selectPath.leaf as? MemberSelectTree ?: hold(t,"Native model location must not escape")
                        val consumer=selectPath.parentPath?.leaf as? MethodInvocationTree
                            ?: hold(t,"Native model location must not escape")
                        val called=trees.getElement(selectPath) as? ExecutableElement
                        val op=called?.simpleName?.toString()
                        if(select.expression!==t||consumer.methodSelect!==select||consumer.arguments.isNotEmpty()||
                            consumer.typeArguments.isNotEmpty()||called==null||!stock(called.enclosingElement)||
                            op !in setOf("toString","getVariant")||called.parameters.isNotEmpty()||
                            called.returnType.toString()!="java.lang.String"||called.modifiers!=setOf(Modifier.PUBLIC))
                            hold(select,"Expected native getVariant or toString returning String")
                        when(q.toString()){
                            owner->edit(q,owner,newOwner)
                            short->{
                                if(imported.isEmpty())hold(q,"An explicit native model location import is required")
                                edit(q,short,newOwner.substringAfterLast('.'))
                            }
                            else->hold(q,"Unsupported native model location type syntax")
                        }
                        permit(q)
                        sites+=Site(a(t),ln(t),requireNotNull(op))
                    }
                    super.visitNewClass(t,u)
                }
            }.scan(unit,null)
            if(sites.isEmpty())return Proof(emptyList(),emptyList())
            imported.singleOrNull()?.let{permit(it.qualifiedIdentifier);edit(it.qualifiedIdentifier,owner,newOwner)}
            object:TreePathScanner<Unit,Unit>(){
                private fun check(t:Tree){
                    if(stock(trees.getElement(currentPath))&&t !in typeNodes)
                        hold(t,"Unrelated nominal model location use would change with the import")
                }
                override fun visitIdentifier(t:IdentifierTree,u:Unit?){check(t);super.visitIdentifier(t,u)}
                override fun visitMemberSelect(t:MemberSelectTree,u:Unit?){check(t);super.visitMemberSelect(t,u)}
            }.scan(unit,null)
            return Proof(edits,sites)
        }
    }
}
