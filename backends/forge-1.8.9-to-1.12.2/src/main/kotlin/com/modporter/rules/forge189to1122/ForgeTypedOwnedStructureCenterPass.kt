package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.*

/** This rule never replaces a virtual getCenter call on a borrowed structure box. */
internal class ForgeTypedOwnedStructureCenterPass(inputs:Path) : ForgeTypedRegistryFieldPass(
    inputs,TypedRegistryFieldSchema(box,"",emptyList()),profile,explicitPlanner=::prepare,
    explicitDescription="Preserve the legacy centre of a locally owned structure box" to
        "Use exact inclusive integer arithmetic for a fresh six-int stock box and keep its centre confined to primitive coordinate reads."
){
    companion object {
        const val profile="forge1122-typed-owned-structure-centre-v1"
        private const val box="net.minecraft.world.gen.structure.StructureBoundingBox"
        private const val oldVector="net.minecraft.util.Vec3i"
        private const val newVector="net.minecraft.util.math.Vec3i"
        private const val newPosition="net.minecraft.util.math.BlockPos"
        private val axes=listOf("X","Y","Z")
        private data class Edit(val a:Int,val b:Int,val text:String)
        private data class Site(val a:Int,val line:Int,val role:String)
        private data class Proof(val edits:List<Edit>,val sites:List<Site>)
        private fun expression(ref:String) = "new $newPosition(" +
            axes.joinToString(", "){ axis -> "$ref.min$axis + ($ref.max$axis - $ref.min$axis + 1) / 2" } + ")"

        private fun prepare(p:ForgeTypedRegistryFieldPlanner,src:Map<Path,String>,old:Path,target:Path,write:Boolean):
            List<ForgeTypedRegistryFieldPlanner.Prepared>{
            require(src.values.none{"\\u" in it}){"Escaped Java is outside the owned structure centre profile"}
            val before=try{
                p.analyze(src,listOf(old),"old"){g->g.associate{it.file to inspect(it,src.getValue(it.file),false)}}
            }catch(e:ForgeTypedRegistryFieldPlanner.AttributionFailure){
                try{p.analyze(src,listOf(target),"target"){}}
                catch(_:ForgeTypedRegistryFieldPlanner.AttributionFailure){throw e}
                return emptyList()
            }.filterValues{it.sites.isNotEmpty()}
            if(before.isEmpty())return emptyList()
            require(!write||before.size==1){"Owned structure centre writes only one Java unit"}
            val staged=src.toMutableMap()
            val expected=before.mapValues{(f,w)->
                val edits=w.edits.sortedBy(Edit::a);require(edits.zipWithNext().none{(l,r)->l.b>r.a})
                staged[f]=StringBuilder(src.getValue(f)).apply{edits.asReversed().forEach{replace(it.a,it.b,it.text)}}.toString()
                w.sites.map{s->s.a+edits.filter{it.b<=s.a}.sumOf{it.text.length-(it.b-it.a)} to s.role}.sortedBy{it.first}
            }
            p.analyze(staged,listOf(target),"target"){g->
                val actual=g.associate{it.file to inspect(it,staged.getValue(it.file),true).sites.map{s->s.a to s.role}.sortedBy{it.first}}
                    .filterValues{it.isNotEmpty()}
                require(actual==expected){"Staged native centre roles and source ranges do not match"}
            }
            return before.map{(path,w)->ForgeTypedRegistryFieldPlanner.Prepared(path,staged.getValue(path),w.sites.map(Site::line))}
        }

        private fun inspect(g:ForgeTypedRegistryFieldPlanner.Scope,text:String,staged:Boolean):Proof=with(g){
            val vec=if(staged)newVector else oldVector
            val edits=mutableListOf<Edit>();val sites=mutableListOf<Site>()
            val prepared=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
            val consumed=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
            val typeNodes=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
            val boxes=mutableMapOf<Element,Tree>();val used=mutableSetOf<Element>();val centres=mutableMapOf<Element,Tree>()
            fun a(t:Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
            fun b(t:Tree)=trees.sourcePositions.getEndPosition(unit,t).toInt()
            fun ln(t:Tree)=unit.lineMap.getLineNumber(a(t).toLong()).toInt()
            fun hold(t:Tree,msg:String):Nothing=throw ForgeTypedRegistryFieldPlanner.HeldField(file,ln(t),msg)
            fun stock(e:Element?,q:String)=e is TypeElement&&e.qualifiedName.contentEquals(q)&&trees.getPath(e)==null
            fun permit(t:Tree){typeNodes+=t;if(t is MemberSelectTree)permit(t.expression)}
            fun textOf(t:Tree):String{
                val start=a(t);val end=b(t)
                if(start<0||end !in (start+1)..text.length)hold(t,"Missing exact centre source range")
                return text.substring(start,end)
            }
            fun exactCtor(e:Element?,owner:String,count:Int)=e is ExecutableElement&&stock(e.enclosingElement,owner)&&
                e.parameters.size==count&&e.parameters.all{it.asType().toString()=="int"}&&e.modifiers==setOf(Modifier.PUBLIC)
            fun plain(t:NewClassTree)=t.classBody==null&&t.enclosingExpression==null&&t.typeArguments.isEmpty()
            fun sameBlockUse(p:TreePath,boundary:Tree,t:Tree){
                val context=generateSequence(p.parentPath){it.parentPath}.toList()
                if(context.none{it.leaf===boundary} ||
                    context.takeWhile{it.leaf!==boundary}.any{it.leaf is ClassTree||it.leaf is LambdaExpressionTree||it.leaf is MethodTree})
                    hold(t,"Owned box or centre cannot cross a deferred or nested class boundary")
            }
            fun nativeCenter(e:Element?)=e is ExecutableElement&&stock(e.enclosingElement,box)&&e.simpleName.contentEquals("getCenter")&&
                e.parameters.isEmpty()&&e.returnType.toString()==oldVector&&e.modifiers==setOf(Modifier.PUBLIC)
            val imported=unit.imports.filter{!it.isStatic&&it.qualifiedIdentifier.toString()==vec}
            if(imported.size>1)hold(imported[1],"Repeated native Vec3i imports are outside this profile")

            object:TreePathScanner<Unit,Unit>(){
                override fun visitVariable(t:VariableTree,u:Unit?){
                    val p=currentPath;val ty=t.type ?: return super.visitVariable(t,u)
                    val v=trees.getElement(p)
                    if(v?.kind==ElementKind.LOCAL_VARIABLE && p.parentPath?.leaf is BlockTree){
                        val start=t.initializer as? NewClassTree
                        if(stock(trees.getElement(TreePath(p,ty)),box) && start!=null && plain(start) &&
                            exactCtor(trees.getElement(TreePath(p,start)),box,6))
                            boxes[v]=p.parentPath.leaf
                    }
                    super.visitVariable(t,u)
                }
            }.scan(unit,null)
            object:TreePathScanner<Unit,Unit>(){
                override fun visitVariable(t:VariableTree,u:Unit?){
                    val p=currentPath;val ty=t.type ?: return super.visitVariable(t,u)
                    val e=trees.getElement(p)
                    val init=t.initializer
                    val ip=init?.let{TreePath(p,it)}
                    if(ip!=null && !staged && nativeCenter(trees.getElement(ip))) {
                        val c=init as? MethodInvocationTree ?: hold(init,"Expected a direct native centre call")
                        val s=c.methodSelect as? MemberSelectTree ?: hold(c,"Expected the explicit native box local")
                        val r=s.expression as? IdentifierTree ?: hold(s,"Expected the owned box local")
                        val rp=TreePath(TreePath(ip,s),r)
                        val bound=trees.getElement(rp)
                        val boundary=boxes[bound] ?: hold(r,"Borrowed or subclassed box has an open getCenter contract")
                        sameBlockUse(rp,boundary,r)
                        if(c.arguments.isNotEmpty()||c.typeArguments.isNotEmpty())hold(c,"Native centre accepts no arguments")
                        consumed+=r;prepared+=c;used+=bound
                        edits+=Edit(a(c),b(c),expression(r.name.toString()))
                        register(t, ty, p, e, c)
                    } else if(ip!=null && staged && init is NewClassTree &&
                        exactCtor(trees.getElement(ip),newPosition,3) && plain(init)) {
                        val first=(init.arguments.firstOrNull() as? BinaryTree)?.leftOperand as? MemberSelectTree
                        val name=(first?.expression as? IdentifierTree)?.name?.toString()
                        if(name!=null && textOf(init)==expression(name)){
                            var bound:Element?=null
                            var count=0
                            object:TreePathScanner<Unit,Unit>(){
                                override fun visitMemberSelect(n:MemberSelectTree,u:Unit?){
                                    val f=trees.getElement(currentPath) as? VariableElement
                                    if(f!=null&&f.kind==ElementKind.FIELD&&stock(f.enclosingElement,box)){
                                        val r=n.expression as? IdentifierTree ?: hold(n,"Centre must use the exact local box")
                                        val rp=TreePath(currentPath,r);val owner=trees.getElement(rp)
                                        val boundary=boxes[owner] ?: hold(r,"No locally owned native box in target")
                                        sameBlockUse(rp,boundary,r)
                                        if(f.modifiers!=setOf(Modifier.PUBLIC)||f.asType().toString()!="int" ||
                                            f.simpleName.toString() !in axes.flatMap{listOf("min$it","max$it")} ||
                                            (bound!=null&&bound!=owner))hold(n,"Centre formula no longer reads the pinned native integer fields")
                                        bound=owner;consumed+=r;count++
                                    }
                                    super.visitMemberSelect(n,u)
                                }
                            }.scan(ip,null)
                            if(count!=9||bound==null)hold(init,"Centre formula lost a native field read")
                            used+=bound!!;register(t,ty,p,e,init)
                        }
                    }
                    super.visitVariable(t,u)
                }
                private fun register(t:VariableTree,ty:Tree,p:TreePath,e:Element?,init:Tree){
                    if(e?.kind!=ElementKind.LOCAL_VARIABLE||p.parentPath?.leaf !is BlockTree||
                        !stock(trees.getElement(TreePath(p,ty)),vec))
                        hold(t,"The native centre must be held only in a local exact Vec3i")
                    when(textOf(ty)){
                        vec->if(!staged)edits+=Edit(a(ty),b(ty),newVector)
                        "Vec3i"->if(imported.isEmpty())hold(ty,"Expected an explicit Vec3i import")
                        else->hold(ty,"Unsupported native centre type qualification")
                    }
                    permit(ty);centres[e]=p.parentPath.leaf
                    sites+=Site(a(init),ln(init),"centre")
                }
            }.scan(unit,null)
            if(centres.isNotEmpty())imported.singleOrNull()?.let{
                permit(it.qualifiedIdentifier)
                if(!staged)edits+=Edit(a(it.qualifiedIdentifier),b(it.qualifiedIdentifier),newVector)
            }
            object:TreePathScanner<Unit,Unit>(){
                override fun visitMethodInvocation(t:MethodInvocationTree,u:Unit?){
                    val p=currentPath;val m=trees.getElement(p) as? ExecutableElement
                    if(!staged&&nativeCenter(m)&&t !in prepared)hold(t,"Native structure centre is outside the owned-local scope")
                    val s=t.methodSelect as? MemberSelectTree
                    val r=s?.expression as? IdentifierTree
                    if(r!=null){
                        val rp=TreePath(TreePath(p,s),r)
                        val boundary=centres[trees.getElement(rp)]
                        if(boundary!=null){
                            sameBlockUse(rp,boundary,r)
                            if(m==null||!stock(m.enclosingElement,vec)||m.modifiers!=setOf(Modifier.PUBLIC)||
                                m.returnType.toString()!="int"||m.parameters.isNotEmpty()||
                                m.simpleName.toString() !in listOf("getX","getY","getZ")||t.typeArguments.isNotEmpty())
                                hold(t,"Only primitive native centre coordinates are supported")
                            consumed+=r;sites+=Site(a(t),ln(t),m.simpleName.toString())
                        }
                    }
                    super.visitMethodInvocation(t,u)
                }
                private fun ref(t:Tree){
                    val symbol=trees.getElement(currentPath)
                    if((symbol in used||symbol in centres)&&t !in consumed)
                        hold(t,"Owned structure box or centre escapes or has an unsupported consumer")
                    if(centres.isNotEmpty()&&stock(symbol,vec)&&t !in typeNodes)
                        hold(t,"Unrelated Vec3i use would change with the implicit import")
                }
                override fun visitIdentifier(t:IdentifierTree,u:Unit?){ref(t);super.visitIdentifier(t,u)}
                override fun visitMemberSelect(t:MemberSelectTree,u:Unit?){ref(t);super.visitMemberSelect(t,u)}
            }.scan(unit,null)
            return Proof(edits,sites)
        }
    }
}
