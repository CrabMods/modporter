package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.*

internal class ForgeTypedStructureBoxContainsPass(inputs:Path) : ForgeTypedRegistryFieldPass(
    inputs,TypedRegistryFieldSchema(box,"",emptyList()),profile,explicitPlanner=::prepare,
    explicitDescription="Preserve stock structure-box containment with a fresh native integer point" to
        "The box allocation, non-reassigned receiver, fresh Vec3i, and the native inclusive predicate are attributed on both SDKs."
){
    companion object {
        const val profile="forge1122-typed-structure-box-contains-v1"
        private const val box="net.minecraft.world.gen.structure.StructureBoundingBox"
        private const val oldVector="net.minecraft.util.Vec3i"
        private const val newVector="net.minecraft.util.math.Vec3i"
        private val three=List(3){"int"}
        private val boxConstructors=setOf(listOf("int[]"),List(6){"int"})
        private data class Edit(val a:Int,val b:Int,val text:String)
        private data class Site(val a:Int,val line:Int,val role:String)
        private data class Proof(val edits:List<Edit>,val sites:List<Site>)

        private fun prepare(p:ForgeTypedRegistryFieldPlanner,src:Map<Path,String>,old:Path,target:Path,write:Boolean):
            List<ForgeTypedRegistryFieldPlanner.Prepared>{
            require(src.values.none{"\\u" in it}){"Escaped Java is outside the structure box containment profile"}
            val before=try{p.analyze(src,listOf(old),"old"){g->g.associate{it.file to inspect(it,src.getValue(it.file),false)}}}
            catch(e:ForgeTypedRegistryFieldPlanner.AttributionFailure){
                try{p.analyze(src,listOf(target),"target"){}}
                catch(_:ForgeTypedRegistryFieldPlanner.AttributionFailure){throw e}
                return emptyList()
            }.filterValues{it.sites.isNotEmpty()}
            if(before.isEmpty())return emptyList()
            require(!write||before.size==1){"One edited Java unit is required for structure containment"}
            val staged=src.toMutableMap()
            val expected=before.mapValues{(f,r)->
                val edits=r.edits.sortedBy(Edit::a);require(edits.zipWithNext().none{(l,v)->l.b>v.a})
                staged[f]=StringBuilder(src.getValue(f)).apply{edits.asReversed().forEach{replace(it.a,it.b,it.text)}}.toString()
                r.sites.map{s->s.a+edits.filter{it.b<=s.a}.sumOf{it.text.length-(it.b-it.a)} to s.role}.sortedBy{it.first}
            }
            p.analyze(staged,listOf(target),"target"){g->
                val actual=g.associate{it.file to inspect(it,staged.getValue(it.file),true).sites.map{s->s.a to s.role}.sortedBy{it.first}}
                    .filterValues{it.isNotEmpty()}
                require(actual==expected){"Staged structure box containment lost an exact native allocation, predicate, or source site"}
            }
            return before.map{(path,r)->ForgeTypedRegistryFieldPlanner.Prepared(path,staged.getValue(path),r.sites.map(Site::line))}
        }

        private fun inspect(g:ForgeTypedRegistryFieldPlanner.Scope,text:String,target:Boolean):Proof=with(g){
            val vector=if(target)newVector else oldVector
            val edits=mutableListOf<Edit>();val sites=mutableListOf<Site>()
            val admitted=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
            val owned=mutableMapOf<Element,Pair<Tree,String>>();val written=mutableMapOf<Element,Tree>()
            val used=mutableSetOf<Element>()
            fun a(t:Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
            fun b(t:Tree)=trees.sourcePositions.getEndPosition(unit,t).toInt()
            fun ln(t:Tree)=unit.lineMap.getLineNumber(a(t).toLong()).toInt()
            fun hold(t:Tree,msg:String):Nothing=throw ForgeTypedRegistryFieldPlanner.HeldField(file,ln(t),msg)
            fun stock(e:Element?,q:String)=e is TypeElement&&e.qualifiedName.contentEquals(q)&&trees.getPath(e)==null
            fun rename(t:Tree){
                val start=a(t);val end=b(t)
                if(start<0||end !in (start+1)..text.length||text.substring(start,end)!=vector)
                    hold(t,"The exact native Vec3i type token is not available")
                if(!target)edits+=Edit(start,end,newVector)
            }
            fun ctor(p:TreePath,owner:String,descriptors:Set<List<String>>):List<String>?{
                val n=p.leaf as? NewClassTree ?: return null
                val e=trees.getElement(p) as? ExecutableElement ?: return null
                val args=e.parameters.map{it.asType().toString()}
                if(n.classBody!=null||n.enclosingExpression!=null||n.typeArguments.isNotEmpty()||
                    !stock(e.enclosingElement,owner)||e.modifiers!=setOf(Modifier.PUBLIC)||args !in descriptors)
                    return null
                return args
            }
            val imported=unit.imports.filter{!it.isStatic&&it.qualifiedIdentifier.toString()==vector}
            if(imported.size>1)hold(imported[1],"Repeated native Vec3i imports are outside this profile")
            object:TreePathScanner<Unit,Unit>(){
                override fun visitVariable(t:VariableTree,u:Unit?){
                    val p=currentPath;val e=trees.getElement(p)
                    if(e?.kind==ElementKind.LOCAL_VARIABLE && p.parentPath?.leaf is BlockTree){
                        val shape=t.initializer?.let{ctor(TreePath(p,it),box,boxConstructors)}
                        if(shape!=null && stock(t.type?.let{trees.getElement(TreePath(p,it))},box))
                            owned[e]=p.parentPath.leaf to shape.joinToString(",")
                    }
                    super.visitVariable(t,u)
                }
                override fun visitAssignment(t:AssignmentTree,u:Unit?){
                    var lhs=t.variable
                    var p=TreePath(currentPath,lhs)
                    while(lhs is ParenthesizedTree){lhs=lhs.expression;p=TreePath(p,lhs)}
                    trees.getElement(p)?.let{written[it]=lhs}
                    super.visitAssignment(t,u)
                }
            }.scan(unit,null)
            object:TreePathScanner<Unit,Unit>(){
                override fun visitMethodInvocation(t:MethodInvocationTree,u:Unit?){
                    val p=currentPath;val e=trees.getElement(p) as? ExecutableElement
                    if(e!=null&&stock(e.enclosingElement,box)&&e.simpleName.contentEquals("isVecInside")){
                        val s=t.methodSelect as? MemberSelectTree ?: hold(t,"Predicate requires its explicit stock box receiver")
                        val receiver=s.expression
                        val sp=TreePath(p,s);val rp=TreePath(sp,receiver)
                        val shape=if(receiver is IdentifierTree){
                            val bind=trees.getElement(rp);val local=owned[bind]
                                ?: hold(receiver,"Borrowed or subclassed boxes may override the native predicate")
                            val contexts=generateSequence(rp.parentPath){it.parentPath}.toList()
                            if(contexts.none{it.leaf===local.first}||contexts.takeWhile{it.leaf!==local.first}
                                .any{it.leaf is ClassTree||it.leaf is LambdaExpressionTree||it.leaf is MethodTree})
                                hold(receiver,"The exact receiver cannot be deferred or captured")
                            used+=bind;local.second
                        }else ctor(rp,box,boxConstructors)?.joinToString(",")
                            ?: hold(receiver,"Only a fresh exact int-array or six-int native box is allowed")
                        if(e.parameters.map{it.asType().toString()}!=listOf(vector)||e.returnType.toString()!="boolean"||
                            e.modifiers!=setOf(Modifier.PUBLIC)||t.typeArguments.isNotEmpty()||t.arguments.size!=1)
                            hold(t,"The exact native inclusive box predicate is required")
                        val point=t.arguments.single() as? NewClassTree ?: hold(t,"The native point must be freshly allocated")
                        val np=TreePath(p,point)
                        if(ctor(np,vector,setOf(three))==null)hold(point,"Only the exact stock three-int Vec3i constructor is supported")
                        val id=point.identifier
                        when(id.toString()){
                            vector->rename(id)
                            "Vec3i"->if(imported.isEmpty())hold(id,"Explicit native Vec3i import is required")
                            else->hold(id,"Unknown native Vec3i type spelling")
                        }
                        admitted+=id;sites+=Site(a(t),ln(t),"contains-"+shape)
                    }
                    super.visitMethodInvocation(t,u)
                }
            }.scan(unit,null)
            if(sites.isEmpty())return Proof(emptyList(),emptyList())
            written.entries.firstOrNull{it.key in used}?.let{hold(it.value,"Reassigned box could dispatch to a different predicate")}
            imported.singleOrNull()?.let{admitted+=it.qualifiedIdentifier;rename(it.qualifiedIdentifier)}
            object:TreePathScanner<Unit,Unit>(){
                private fun check(t:Tree){
                    if(stock(trees.getElement(currentPath),vector)&&t !in admitted)
                        hold(t,"Unrelated native Vec3i use would change with the import")
                }
                override fun visitIdentifier(t:IdentifierTree,u:Unit?){check(t);super.visitIdentifier(t,u)}
                override fun visitMemberSelect(t:MemberSelectTree,u:Unit?){check(t);super.visitMemberSelect(t,u)}
            }.scan(unit,null)
            return Proof(edits,sites)
        }
    }
}
