package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.*
import javax.lang.model.type.TypeKind

/** Keep the uninitialized dropped-item sentinel outside the freshly constructed stock payload profile. */
internal class ForgeTypedFreshEntityItemPayloadPass(inputs:Path) : ForgeTypedRegistryFieldPass(
    inputs, TypedRegistryFieldSchema(entity,"fresh dropped-item payload",emptyList()),profile,
    "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1", explicitPlanner=::prepare,
    explicitDescription="Read the exact initialized stock EntityItem payload" to
        "Both compilers bind the same native accessor descriptor on a fresh stock allocation with an explicit nonempty stock payload."
) {
    override val name="Forge compiler-bound initialized EntityItem payload (opt-in)"

    companion object {
        const val profile="forge1122-typed-fresh-entity-item-payload-v1"
        private const val entity="net.minecraft.entity.item.EntityItem"
        private const val stack="net.minecraft.item.ItemStack"
        private const val item="net.minecraft.item.Item"
        private const val world="net.minecraft.world.World"
        private const val worldServer="net.minecraft.world.WorldServer"
        private data class Edit(val invocation:Int,val offset:Int,val line:Int)

        private fun prepare(planner:ForgeTypedRegistryFieldPlanner,sources:Map<Path,String>,old:Path,target:Path,
            writing:Boolean):List<ForgeTypedRegistryFieldPlanner.Prepared>{
            require(sources.values.none { "\\u" in it }) { "Escaped Java is outside the fresh EntityItem payload selector" }
            val edits=try{
                planner.analyze(sources,listOf(old),"old"){graph->
                    graph.associate{it.file to inspect(it,sources.getValue(it.file),false)}
                }.filterValues{it.isNotEmpty()}
            }catch(failure:ForgeTypedRegistryFieldPlanner.AttributionFailure){
                try{planner.analyze(sources,listOf(target),"target"){}}
                catch(_:ForgeTypedRegistryFieldPlanner.AttributionFailure){throw failure}
                return emptyList()
            }
            require(!writing||edits.size<=1) { "EntityItem Payload may update only one guarded Java file" }
            if(edits.isEmpty())return emptyList()
            val staged=sources.toMutableMap()
            val oldName="getEntityItem";val newName="getItem"
            val expected=edits.mapValues{(file,items)->
                val sorted=items.sortedBy(Edit::offset)
                staged[file]=StringBuilder(sources.getValue(file)).apply{
                    sorted.asReversed().forEach{replace(it.offset,it.offset+oldName.length,newName)}
                }.toString()
                items.map { x->x.invocation+sorted.count{it.offset<x.invocation}*(newName.length-oldName.length) }.sorted()
            }
            planner.analyze(staged,listOf(target),"target"){graph->
                require(graph.filter{ it.file in expected }.associate { it.file to
                    inspect(it,staged.getValue(it.file),true).map(Edit::invocation).sorted()
                }==expected) { "The staged getter no longer binds the same initialized stock EntityItem payload" }
            }
            return edits.map{(file,items)->ForgeTypedRegistryFieldPlanner.Prepared(file,staged.getValue(file),items.map(Edit::line))}
        }

        private fun inspect(scope:ForgeTypedRegistryFieldPlanner.Scope,source:String,target:Boolean):List<Edit> = with(scope){
            val name=if(target)"getItem" else "getEntityItem"
            fun native(e:Element?,owner:String)=e is TypeElement&&e.qualifiedName.contentEquals(owner)&&trees.getPath(e)==null
            fun start(t:Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
            fun end(t:Tree)=trees.sourcePositions.getEndPosition(unit,t).toInt()
            fun line(t:Tree)=unit.lineMap.getLineNumber(start(t).toLong()).toInt()
            fun hold(t:Tree,why:String):Nothing=throw ForgeTypedRegistryFieldPlanner.HeldField(file,line(t),why)
            fun exactNew(p:TreePath,owner:String,signature:List<String>):NewClassTree?{
                val n=p.leaf as? NewClassTree ?:return null
                val m=trees.getElement(p) as? ExecutableElement ?:return null
                return n.takeIf{ native(m.enclosingElement,owner)&&m.kind==ElementKind.CONSTRUCTOR &&
                    m.modifiers==setOf(Modifier.PUBLIC)&&m.parameters.map{a->a.asType().toString()}==signature &&
                    native(trees.getElement(TreePath(p,n.identifier)),owner)&&n.classBody==null&&n.enclosingExpression==null&&n.typeArguments.isEmpty()}
            }
            fun matched(m:Element?)=m is ExecutableElement && native(m.enclosingElement,entity)&&
                m.simpleName.contentEquals(name)&&m.parameters.isEmpty()&&m.returnType.toString()==stack&&m.modifiers==setOf(Modifier.PUBLIC)
            fun safeWorld(p:TreePath):Boolean{
                val call=p.leaf as? MethodInvocationTree ?:return false
                val sel=call.methodSelect as? MemberSelectTree ?:return false
                val m=trees.getElement(p) as? ExecutableElement ?:return false
                return native(m.enclosingElement,"java.util.Objects")&&m.simpleName.contentEquals("requireNonNull")&&
                    m.modifiers==setOf(Modifier.PUBLIC,Modifier.STATIC)&&native(trees.getElement(TreePath(TreePath(p,sel),sel.expression)),"java.util.Objects")&&
                    call.typeArguments.isEmpty()&&call.arguments.singleOrNull()?.let{trees.getTypeMirror(TreePath(p,it)).toString()==worldServer}==true
            }
            fun safeStack(p:TreePath):Boolean{
                val constructor=exactNew(p,stack,listOf(item,"int","int"))?:return false
                val a=constructor.arguments
                val count=(a[1] as? LiteralTree)?.value as? Int ?:return false
                val damage=(a[2] as? LiteralTree)?.value as? Int ?:return false
                if(count !in 1..64||damage !in 0..15)return false
                val lookup=a[0] as? MethodInvocationTree ?:return false
                val path=TreePath(p,lookup)
                val sel=lookup.methodSelect as? MemberSelectTree ?:return false
                val m=trees.getElement(path) as? ExecutableElement ?:return false
                return native(m.enclosingElement,item)&&m.simpleName.contentEquals("getByNameOrId")&&
                    m.modifiers==setOf(Modifier.PUBLIC,Modifier.STATIC)&&m.parameters.map{it.asType().toString()}==listOf("java.lang.String")&&
                    m.returnType.toString()==item&&native(trees.getElement(TreePath(TreePath(path,sel),sel.expression)),item)&&
                    lookup.typeArguments.isEmpty()&&(lookup.arguments.singleOrNull() as? LiteralTree)?.value=="minecraft:bow"
            }
            val edits=mutableListOf<Edit>()
            object:TreePathScanner<Unit,Unit>(){
                override fun visitMemberReference(tree:MemberReferenceTree,p:Unit?){
                    if(matched(trees.getElement(currentPath)))hold(tree,"EntityItem payload references can escape the initialized receiver scope")
                    super.visitMemberReference(tree,p)
                }
                override fun visitMethodInvocation(tree:MethodInvocationTree,p:Unit?){
                    val path=currentPath
                    if(matched(trees.getElement(path))){
                        val select=tree.methodSelect as? MemberSelectTree ?:hold(tree,"Expected direct native EntityItem receiver")
                        val receiver=TreePath(TreePath(path,select),select.expression)
                        val ctor=exactNew(receiver,entity,listOf(world,"double","double","double",stack))
                            ?:hold(tree,"No fresh initialized stock EntityItem receiver; missing/empty or external receiver is not equivalent")
                        val a=ctor.arguments
                        if(tree.arguments.isNotEmpty()||tree.typeArguments.isNotEmpty()||a.size!=5||
                            !safeWorld(TreePath(receiver,a[0]))||
                            a.subList(1,4).any{trees.getTypeMirror(TreePath(receiver,it)).kind!=TypeKind.DOUBLE}||
                            !safeStack(TreePath(receiver,a[4])))
                            hold(tree,"Only a prechecked native server world, exact double coordinates and a fresh proved stock payload are supported")
                        val offset=end(select)-name.length
                        val invocation=start(tree)
                        if(invocation<0||offset<invocation||offset+name.length>source.length||!source.startsWith(name,offset))
                            hold(tree,"No canonical original EntityItem getter token")
                        edits+=Edit(invocation,offset,line(tree))
                    }
                    super.visitMethodInvocation(tree,p)
                }
            }.scan(unit,null)
            return edits
        }
    }
}
