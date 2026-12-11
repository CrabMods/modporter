package com.modporter.rules.forge189to1122

import com.sun.source.tree.ImportTree
import com.sun.source.tree.IdentifierTree
import com.sun.source.tree.MemberSelectTree
import com.sun.source.tree.MethodInvocationTree
import com.sun.source.tree.NewClassTree
import com.sun.source.tree.Tree
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap
import javax.lang.model.element.Element
import javax.lang.model.element.ElementKind
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.type.TypeKind

/** Relocate only a fresh double position that feeds the same native combined-light invocation. */
internal class ForgeTypedCombinedLightPositionPass(inputs: Path) : ForgeTypedRegistryFieldPass(
    inputs,TypedRegistryFieldSchema(world,"combined light position",emptyList()),profile,
    "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1",
    explicitPlanner=::prepare,
    explicitDescription="Relocate a fresh native double position for the same combined-light call" to
        "Both compilers bind the stock constructor and the same World lookup; all arguments, virtual lookup and primitive light result stay in place."
) {
    override val name = "Forge compiler-bound combined-light fresh double coordinate (opt-in)"

    companion object {
        const val profile="forge1122-typed-stock-combined-light-position-v1"
        private const val world="net.minecraft.world.World"
        private const val oldPos="net.minecraft.util.BlockPos"
        private const val newPos="net.minecraft.util.math.BlockPos"
        private data class Edit(val start:Int,val end:Int,val text:String)
        private data class Inspection(val calls:List<Pair<Int,Int>>,val edits:List<Edit>)

        private fun prepare(planner:ForgeTypedRegistryFieldPlanner,sources:Map<Path,String>,old:Path,target:Path,
            writing:Boolean):List<ForgeTypedRegistryFieldPlanner.Prepared> {
            require(sources.values.none { "\\u" in it }) { "Escaped Java is outside the combined-light coordinate profile" }
            val accepted=try {
                planner.analyze(sources,listOf(old),"old"){ graph ->
                    graph.associate { it.file to inspect(it,sources.getValue(it.file),false) }
                }.filterValues { it.calls.isNotEmpty() }
            }catch(failure:ForgeTypedRegistryFieldPlanner.AttributionFailure){
                try{planner.analyze(sources,listOf(target),"target"){}}
                catch(_:ForgeTypedRegistryFieldPlanner.AttributionFailure){throw failure}
                return emptyList()
            }
            require(!writing || accepted.size<=1) { "Combined-light coordinates can be written in one guarded source file only" }
            if(accepted.isEmpty())return emptyList()
            val staged=sources.toMutableMap()
            val expected=accepted.mapValues { (file,observed) ->
                val edits=observed.edits.sortedBy(Edit::start)
                require(edits.zipWithNext().none { (a,b)->a.end>b.start }) { "Overlapping native coordinate tokens" }
                staged[file]=StringBuilder(sources.getValue(file)).apply {
                    edits.asReversed().forEach { replace(it.start,it.end,it.text) }
                }.toString()
                observed.calls.map { (offset,_) ->
                    offset+edits.filter { it.end<=offset }.sumOf { it.text.length-(it.end-it.start) }
                }.sorted()
            }
            planner.analyze(staged,listOf(target),"target") { graph ->
                require(graph.filter { it.file in expected }.associate {
                    it.file to inspect(it,staged.getValue(it.file),true).calls.map { c->c.first }.sorted()
                }==expected) { "The staged position or combined-light target changed" }
            }
            return accepted.map{ (file,observed) ->
                ForgeTypedRegistryFieldPlanner.Prepared(file,staged.getValue(file),observed.calls.map { it.second })
            }
        }

        private fun inspect(scope:ForgeTypedRegistryFieldPlanner.Scope,text:String,target:Boolean):Inspection=with(scope){
            val pos=if(target)newPos else oldPos
            val allowed=Collections.newSetFromMap(IdentityHashMap<Tree,Boolean>())
            val calls=mutableListOf<Pair<Int,Int>>()
            val edits=mutableListOf<Edit>()
            fun start(t:Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
            fun end(t:Tree)=trees.sourcePositions.getEndPosition(unit,t).toInt()
            fun line(t:Tree)=unit.lineMap.getLineNumber(start(t).toLong()).toInt()
            fun hold(t:Tree,why:String):Nothing=throw ForgeTypedRegistryFieldPlanner.HeldField(file,line(t),why)
            fun native(e:Element?,name:String)=e is TypeElement && e.qualifiedName.contentEquals(name) && trees.getPath(e)==null
            fun type(path:TreePath)=native(trees.getElement(path),pos)
            fun record(t:Tree,qualified:Boolean){
                if(!allowed.add(t))return
                val a=start(t);val b=end(t)
                if(a<0 || b !in (a+1)..text.length)hold(t,"No canonical native coordinate source span")
                when(text.substring(a,b)){
                    pos -> if(!target)edits+=Edit(a,b,newPos)
                    "BlockPos" -> if(qualified)hold(t,"Expected the fully qualified native coordinate import")
                    else -> hold(t,"Alternate coordinate source spelling is outside the exact profile")
                }
            }
            object:TreePathScanner<Unit,Unit>(){
                override fun visitImport(t:ImportTree,u:Unit?){
                    if(!t.isStatic && type(TreePath(currentPath,t.qualifiedIdentifier)))record(t.qualifiedIdentifier,true)
                    super.visitImport(t,u)
                }
                override fun visitMethodInvocation(t:MethodInvocationTree,u:Unit?){
                    val path=currentPath
                    val m=trees.getElement(path) as? ExecutableElement
                    if(m!=null && m.kind==ElementKind.METHOD && m.simpleName.contentEquals("getCombinedLight") &&
                        native(m.enclosingElement,world) && m.modifiers==setOf(Modifier.PUBLIC) &&
                        m.parameters.map { it.asType().toString() }==listOf(pos,"int") && m.returnType.kind==TypeKind.INT){
                        val ctor=t.arguments.firstOrNull() as? NewClassTree
                            ?:hold(t,"Expected a fresh inline stock coordinate at the combined-light call")
                        val cp=TreePath(path,ctor)
                        val binding=trees.getElement(cp) as? ExecutableElement
                        if(t.methodSelect !is MemberSelectTree || t.arguments.size!=2 || t.typeArguments.isNotEmpty() ||
                            trees.getTypeMirror(TreePath(path,t.arguments[1]))?.kind!=TypeKind.INT ||
                            !type(TreePath(cp,ctor.identifier)) || ctor.classBody!=null || ctor.enclosingExpression!=null ||
                            ctor.typeArguments.isNotEmpty() || binding?.kind!=ElementKind.CONSTRUCTOR ||
                            !native(binding.enclosingElement,pos) || binding.modifiers!=setOf(Modifier.PUBLIC) ||
                            binding.parameters.map { it.asType().kind }!=List(3){TypeKind.DOUBLE} ||
                            ctor.arguments.size!=3 || ctor.arguments.any { trees.getTypeMirror(TreePath(cp,it))?.kind!=TypeKind.DOUBLE })
                            hold(t,"Only the direct native combined-light call with exact (double,double,double) coordinate and int minimum is supported")
                        record(ctor.identifier,false)
                        calls+=start(t) to line(t)
                    }
                    super.visitMethodInvocation(t,u)
                }
            }.scan(unit,null)
            if(calls.isEmpty())return Inspection(emptyList(),emptyList())
            object:TreePathScanner<Unit,Unit>(){
                private fun fence(t:Tree){
                    if(t !in allowed && type(currentPath))
                        hold(t,"Open stock BlockPos use is outside the exact combined-light position profile")
                }
                override fun visitIdentifier(t:IdentifierTree,u:Unit?){fence(t);super.visitIdentifier(t,u)}
                override fun visitMemberSelect(t:MemberSelectTree,u:Unit?){fence(t);super.visitMemberSelect(t,u)}
            }.scan(unit,null)
            return Inspection(calls,edits)
        }
    }
}
