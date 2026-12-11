package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.*

internal class ForgeTypedSinglePassBlockBoxPass(inputs: Path) : ForgeTypedRegistryFieldPass(
    inputs, TypedRegistryFieldSchema(oldPos,"",emptyList()), profile,
    explicitPlanner=::prepare, stagedOwner=newPos,
    explicitDescription="Preserve one immediate native immutable block-box traversal" to
        "Both compilers prove fresh integer stock endpoints and only primitive coordinate reads from the enhanced-for cursor."
) {
    companion object {
        const val profile="forge1122-typed-single-pass-block-box-v1"
        private const val oldPos="net.minecraft.util.BlockPos"
        private const val newPos="net.minecraft.util.math.BlockPos"
        private data class Edit(val start:Int,val end:Int,val text:String)
        private data class Site(val offset:Int,val line:Int,val role:String)
        private data class Proof(val edits:List<Edit>,val sites:List<Site>)

        private fun prepare(p:ForgeTypedRegistryFieldPlanner, src:Map<Path,String>, old:Path, target:Path, write:Boolean):
            List<ForgeTypedRegistryFieldPlanner.Prepared> {
            require(src.values.none{"\\u" in it}) { "Escaped Java is outside the single-pass box profile" }
            val before=try {
                p.analyze(src,listOf(old),"old"){ g -> g.associate{ it.file to inspect(it,src.getValue(it.file),false) } }
            } catch(e:ForgeTypedRegistryFieldPlanner.AttributionFailure) {
                try{ p.analyze(src,listOf(target),"target"){} }
                catch(_:ForgeTypedRegistryFieldPlanner.AttributionFailure){ throw e }
                return emptyList()
            }.filterValues{it.sites.isNotEmpty()}
            if(before.isEmpty())return emptyList()
            require(!write || before.size==1) { "Single-pass box writes are atomic within one Java unit only" }
            val staged=src.toMutableMap()
            val expected=before.mapValues{ (f,w) ->
                val edits=w.edits.sortedBy(Edit::start)
                require(edits.zipWithNext().none{(l,r)->l.end>r.start})
                staged[f]=StringBuilder(src.getValue(f)).apply { edits.asReversed().forEach{replace(it.start,it.end,it.text)} }.toString()
                w.sites.map{s->s.offset+edits.filter{it.end<=s.offset}.sumOf{it.text.length-(it.end-it.start)} to s.role}.sortedBy{it.first}
            }
            p.analyze(staged,listOf(target),"target"){g->
                val actual=g.associate{it.file to inspect(it,staged.getValue(it.file),true).sites.map{s->s.offset to s.role}.sortedBy{it.first}}
                    .filterValues{it.isNotEmpty()}
                require(actual==expected) { "Staged box endpoints, cursor, or scalar reads changed their attributed roles" }
            }
            return before.map{(f,w)->ForgeTypedRegistryFieldPlanner.Prepared(f,staged.getValue(f),w.sites.map(Site::line))}
        }

        private fun inspect(g:ForgeTypedRegistryFieldPlanner.Scope,text:String,staged:Boolean):Proof=with(g){
            val pos=if(staged)newPos else oldPos
            val vec=pos.substringBeforeLast('.')+".Vec3i"
            val edits=mutableListOf<Edit>()
            val sites=mutableListOf<Site>()
            val boxes=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
            val permitted=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
            val receivers=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
            val cursors=mutableMapOf<Element,Tree>()
            fun a(t:Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
            fun b(t:Tree)=trees.sourcePositions.getEndPosition(unit,t).toInt()
            fun ln(t:Tree)=unit.lineMap.getLineNumber(a(t).toLong()).toInt()
            fun hold(t:Tree,msg:String):Nothing=throw ForgeTypedRegistryFieldPlanner.HeldField(file,ln(t),msg)
            fun stock(e:Element?,q:String)=e is TypeElement && e.qualifiedName.contentEquals(q) && trees.getPath(e)==null
            fun permit(t:Tree){permitted+=t;if(t is MemberSelectTree)permit(t.expression)}
            fun edit(t:Tree,from:String,to:String){
                val s=a(t);val e=b(t)
                if(s<0 || e !in (s+1)..text.length || text.substring(s,e)!=from)hold(t,"Block-box type token is not exact")
                if(!staged)edits+=Edit(s,e,to)
            }
            val imports=unit.imports.filter{!it.isStatic && it.qualifiedIdentifier.toString()==pos}
            if(imports.size>1)hold(imports[1],"Repeated native position imports are not permitted")
            fun markType(t:Tree,p:TreePath) {
                if(!stock(trees.getElement(p),pos))hold(t,"Block-box position is not the exact native type")
                when(t.toString()){
                    pos -> edit(t,pos,newPos)
                    "BlockPos" -> if(imports.isEmpty())hold(t,"The short BlockPos name requires an explicit exact import")
                    else -> hold(t,"Unknown native position type qualification")
                }
                permit(t)
            }
            fun isBox(e:Element?):Boolean=e is ExecutableElement && stock(e.enclosingElement,pos) && e.simpleName.contentEquals("getAllInBox")

            object:TreePathScanner<Unit,Unit>(){
                override fun visitEnhancedForLoop(t:EnhancedForLoopTree,u:Unit?){
                    val p=currentPath
                    val call=t.expression as? MethodInvocationTree
                    if(call!=null){
                        val cp=TreePath(p,call)
                        val m=trees.getElement(cp) as? ExecutableElement
                        if(isBox(m)){
                            val sel=call.methodSelect as? MemberSelectTree ?: hold(call,"Use the explicit native box type qualifier")
                            if(m!!.parameters.map{it.asType().toString()}!=listOf(pos,pos) ||
                                m.returnType.toString()!="java.lang.Iterable<$pos>" ||
                                m.modifiers!=setOf(Modifier.PUBLIC,Modifier.STATIC) || call.typeArguments.isNotEmpty() ||
                                call.arguments.size!=2)hold(call,"Box iteration does not bind the exact native two-bound method")
                            markType(sel.expression,TreePath(TreePath(cp,sel),sel.expression))
                            val variable=TreePath(p,t.variable)
                            val cursor=trees.getElement(variable) ?: hold(t.variable,"Missing attributed box cursor")
                            markType(t.variable.type,TreePath(variable,t.variable.type))
                            call.arguments.forEach{
                                val n=it as? NewClassTree ?: hold(it,"Box bounds must be fresh direct integer stock positions")
                                val np=TreePath(cp,n)
                                val ctor=trees.getElement(np) as? ExecutableElement
                                if(ctor==null || !stock(ctor.enclosingElement,pos) || ctor.modifiers!=setOf(Modifier.PUBLIC) ||
                                    ctor.parameters.map{parameter->parameter.asType().toString()}!=listOf("int","int","int") ||
                                    n.arguments.size!=3 || n.typeArguments.isNotEmpty() || n.enclosingExpression!=null ||
                                    n.classBody!=null)hold(n,"Box bounds do not bind the exact stock integer constructor")
                                markType(n.identifier,TreePath(np,n.identifier))
                            }
                            boxes+=call;cursors[cursor]=t
                            sites+=Site(a(call),ln(call),"single boxed traversal")
                        }
                    }
                    super.visitEnhancedForLoop(t,u)
                }
            }.scan(unit,null)
            if(boxes.isNotEmpty())imports.singleOrNull()?.let{permit(it.qualifiedIdentifier);edit(it.qualifiedIdentifier,pos,newPos)}
            object:TreePathScanner<Unit,Unit>(){
                override fun visitMethodInvocation(t:MethodInvocationTree,u:Unit?){
                    val p=currentPath
                    val m=trees.getElement(p) as? ExecutableElement
                    if(isBox(m) && t !in boxes)hold(t,"A reusable iterable may change cross-traversal cursor identity")
                    val s=t.methodSelect as? MemberSelectTree
                    val recv=s?.expression as? IdentifierTree
                    if(recv!=null){
                        val loop=cursors[trees.getElement(TreePath(TreePath(p,s),recv))]
                        if(loop!=null){
                            if(generateSequence(p.parentPath){it.parentPath}.takeWhile{it.leaf!==loop}
                                .any{it.leaf is ClassTree || it.leaf is LambdaExpressionTree || it.leaf is MethodTree})
                                hold(t,"The box cursor cannot cross a deferred execution boundary")
                            if(m==null || !stock(m.enclosingElement,vec) || m.modifiers!=setOf(Modifier.PUBLIC) ||
                                m.simpleName.toString() !in setOf("getX","getY","getZ") || m.parameters.isNotEmpty() ||
                                m.returnType.toString()!="int" || t.typeArguments.isNotEmpty())
                                hold(t,"Only primitive native coordinate observations are admitted")
                            receivers+=recv
                            sites+=Site(a(t),ln(t),m.simpleName.toString())
                        }
                    }
                    super.visitMethodInvocation(t,u)
                }
                private fun check(t:Tree){
                    val e=trees.getElement(currentPath)
                    if(e in cursors && t !in receivers)hold(t,"The native cursor escapes or changes identity")
                    if(boxes.isNotEmpty() && stock(e,pos) && t !in permitted)
                        hold(t,"An unrelated position type use would change with the box import")
                }
                override fun visitIdentifier(t:IdentifierTree,u:Unit?){check(t);super.visitIdentifier(t,u)}
                override fun visitMemberSelect(t:MemberSelectTree,u:Unit?){check(t);super.visitMemberSelect(t,u)}
            }.scan(unit,null)
            return Proof(edits,sites)
        }
    }
}
