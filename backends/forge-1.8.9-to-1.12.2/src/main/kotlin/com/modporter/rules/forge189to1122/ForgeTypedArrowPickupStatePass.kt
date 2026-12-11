package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.*

internal class ForgeTypedArrowPickupStatePass(inputs:Path) : ForgeTypedRegistryFieldPass(
    inputs,TypedRegistryFieldSchema(owner,"",emptyList()),profile,
    "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1",
    explicitPlanner=::prepare,
    explicitDescription="Preserve direct assignments and comparisons of native arrow pickup states" to
        "Both compilers bind the exact native field and corresponding named closed state without rewriting pickup lifecycle or permissions."
){
    companion object {
        const val profile="forge1122-typed-native-arrow-pickup-state-v1"
        private const val owner="net.minecraft.entity.projectile.EntityArrow"
        private const val status=owner+".PickupStatus"
        private const val legacy="canBePickedUp"
        private const val replacement="pickupStatus"
        private val stateNames=mapOf(0 to "DISALLOWED",1 to "ALLOWED",2 to "CREATIVE_ONLY")
        private data class Edit(val a:Int,val b:Int,val text:String)
        private data class Site(val a:Int,val line:Int,val role:String)
        private data class Proof(val edits:List<Edit>,val sites:List<Site>)

        private fun prepare(p:ForgeTypedRegistryFieldPlanner,src:Map<Path,String>,old:Path,target:Path,write:Boolean):
            List<ForgeTypedRegistryFieldPlanner.Prepared>{
            require(src.values.none{"\\u" in it}){"Escaped Java is outside the arrow pickup-state profile"}
            val before=try{p.analyze(src,listOf(old),"old"){g->g.associate{it.file to inspect(it,src.getValue(it.file),false)}}}
            catch(e:ForgeTypedRegistryFieldPlanner.AttributionFailure){
                try{p.analyze(src,listOf(target),"target"){}}
                catch(_:ForgeTypedRegistryFieldPlanner.AttributionFailure){throw e}
                return emptyList()
            }.filterValues{it.sites.isNotEmpty()}
            if(before.isEmpty())return emptyList()
            require(!write||before.size==1){"Arrow pickup-state migration writes only one Java unit"}
            val after=src.toMutableMap()
            val expected=before.mapValues{(f,r)->
                val edits=r.edits.sortedBy(Edit::a)
                require(edits.zipWithNext().none{(l,v)->l.b>v.a})
                after[f]=StringBuilder(src.getValue(f)).apply{edits.asReversed().forEach{replace(it.a,it.b,it.text)}}.toString()
                r.sites.map{s->s.a+edits.filter{it.b<=s.a}.sumOf{it.text.length-(it.b-it.a)} to s.role}.sortedBy{it.first}
            }
            p.analyze(after,listOf(target),"target"){g->
                val actual=g.associate{it.file to inspect(it,after.getValue(it.file),true).sites.map{s->s.a to s.role}.sortedBy{it.first}}
                    .filterValues{it.isNotEmpty()}
                require(actual==expected){"Staged arrow pickup-state field or literal role changed"}
            }
            return before.map{(path,r)->ForgeTypedRegistryFieldPlanner.Prepared(path,after.getValue(path),r.sites.map(Site::line))}
        }

        private fun inspect(g:ForgeTypedRegistryFieldPlanner.Scope,text:String,target:Boolean):Proof=with(g){
            val name=if(target)replacement else legacy
            val expectedType=if(target)status else "int"
            val edits=mutableListOf<Edit>();val sites=mutableListOf<Site>()
            fun a(t:Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
            fun b(t:Tree)=trees.sourcePositions.getEndPosition(unit,t).toInt()
            fun ln(t:Tree)=unit.lineMap.getLineNumber(a(t).toLong()).toInt()
            fun hold(t:Tree,msg:String):Nothing=throw ForgeTypedRegistryFieldPlanner.HeldField(file,ln(t),msg)
            fun stock(e:Element?,q:String)=e is TypeElement&&e.qualifiedName.contentEquals(q)&&trees.getPath(e)==null
            fun edit(start:Int,end:Int,expected:String,new:String,t:Tree){
                if(start<0||end !in (start+1)..text.length||text.substring(start,end)!=expected)
                    hold(t,"Missing exact native arrow pickup-state token")
                if(!target)edits+=Edit(start,end,new)
            }
            object:TreePathScanner<Unit,Unit>(){
                private fun ref(t:Tree){
                    val p=currentPath
                    val e=trees.getElement(p) as? VariableElement ?: return
                    if(e.kind!=ElementKind.FIELD||!e.simpleName.contentEquals(name)||!stock(e.enclosingElement,owner))return
                    if(e.modifiers!=setOf(Modifier.PUBLIC)||e.asType().toString()!=expectedType)
                        hold(t,"Arrow pickup must bind the exact native public mutable field")
                    val parent=p.parentPath ?: hold(t,"Missing pickup-state expression")
                    val op=parent.leaf
                    val (rhs,role)=when {
                        op is AssignmentTree&&op.variable===t&&parent.parentPath?.leaf is ExpressionStatementTree ->
                            op.expression to "set"
                        op is BinaryTree&&op.kind==Tree.Kind.EQUAL_TO&&op.leftOperand===t ->
                            op.rightOperand to "equals"
                        else -> hold(t,"Only standalone literal assignment and direct left-field equality are supported")
                    }
                    val state=if(!target){
                        val v=(rhs as? LiteralTree)?.value as? Int ?: hold(rhs,"Expected a literal native pickup state")
                        val label=stateNames[v] ?: hold(rhs,"Unknown raw pickup integer cannot be represented")
                        edit(a(rhs),b(rhs),v.toString(),status+"."+label,rhs)
                        label
                    } else {
                        val q=rhs as? MemberSelectTree ?: hold(rhs,"Target pickup state is not an exact native enum constant")
                        val path=TreePath(parent,q)
                        val value=trees.getElement(path) as? VariableElement
                        if(value?.kind!=ElementKind.ENUM_CONSTANT||!stock(value.enclosingElement,status)||
                            !stock(trees.getElement(TreePath(path,q.expression)),status)||
                            value.simpleName.toString() !in stateNames.values)
                            hold(rhs,"Target pickup state is not an exact native enum constant")
                        value.simpleName.toString()
                    }
                    edit(b(t)-name.length,b(t),name,replacement,t)
                    sites+=Site(a(t),ln(t),"$role-$state")
                }
                override fun visitIdentifier(t:IdentifierTree,u:Unit?){ref(t);super.visitIdentifier(t,u)}
                override fun visitMemberSelect(t:MemberSelectTree,u:Unit?){ref(t);super.visitMemberSelect(t,u)}
            }.scan(unit,null)
            return Proof(edits,sites)
        }
    }
}
