package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap
import javax.lang.model.element.Element
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement

internal class ForgeTypedInventoryDisplayNamePass(inputs: Path) : ForgeTypedRegistryFieldPass(
    inputs, TypedRegistryFieldSchema(oldTypes[0], "native inventory display name", emptyList()), profile,
    "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1",
    explicitPlanner=::prepare, stagedOwner=newTypes[0],
    explicitDescription="Preserve the exact inventory display-name override and plain component branches" to
        "Both Java compilers verify the display callback, virtual naming slots, and two exact native constructors."
) {
    companion object {
        const val profile = "forge1122-typed-inventory-display-name-v1"
        private const val owner = "net.minecraft.world.IWorldNameable"
        private const val inventory = "net.minecraft.inventory.IInventory"
        private val oldTypes = listOf("IChatComponent","ChatComponentText","ChatComponentTranslation").map{"net.minecraft.util.$it"}
        private val newTypes = listOf("ITextComponent","TextComponentString","TextComponentTranslation").map{"net.minecraft.util.text.$it"}
        private data class Edit(val a: Int,val b: Int,val text: String)
        private data class Proof(val edits: List<Edit>, val sites: List<Pair<String,Int>>)

        private fun prepare(planner: ForgeTypedRegistryFieldPlanner,sources: Map<Path,String>,old:Path,target:Path,writing:Boolean):
            List<ForgeTypedRegistryFieldPlanner.Prepared> {
            require(sources.values.none { "\\u" in it }) { "Escaped Java is outside the native display-name profile" }
            val plans=try{
                planner.analyze(sources,listOf(old),"old"){ graph ->
                    val results=graph.associate { it.file to inspect(it,sources.getValue(it.file),false) }
                    if(results.values.any{it.sites.isNotEmpty()})graph.forEach(::guardCalls)
                    results
                }
            } catch(e:ForgeTypedRegistryFieldPlanner.AttributionFailure){
                try { planner.analyze(sources,listOf(target),"target"){} }
                catch(_:ForgeTypedRegistryFieldPlanner.AttributionFailure) { throw e }
                return emptyList()
            }.filterValues{it.sites.isNotEmpty()}
            if(plans.isEmpty())return emptyList()
            require(!writing || plans.size==1) { "Display migration only writes one checked Java unit" }
            val after=sources.toMutableMap()
            plans.forEach{(p,v)->
                val edits=v.edits.sortedBy(Edit::a)
                require(edits.zipWithNext().none{(a,b)->a.b>b.a}) { "Overlapping native display-name type spans" }
                after[p]=StringBuilder(sources.getValue(p)).apply{
                    edits.asReversed().forEach{replace(it.a,it.b,it.text)}
                }.toString()
            }
            planner.analyze(after,listOf(target),"target"){graph->
                graph.forEach(::guardCalls)
                require(graph.associate{it.file to inspect(it,after.getValue(it.file),true)}.filterValues{it.sites.isNotEmpty()}
                    .mapValues{it.value.sites}==plans.mapValues{it.value.sites}) { "Target native display override or naming slots changed" }
            }
            return plans.map{(p,v)->ForgeTypedRegistryFieldPlanner.Prepared(p,after.getValue(p),v.sites.map{it.second})}
        }
        private fun guardCalls(scope: ForgeTypedRegistryFieldPlanner.Scope) = with(scope) {
            fun hold(t:Tree):Nothing{
                val at=trees.sourcePositions.getStartPosition(unit,t)
                throw ForgeTypedRegistryFieldPlanner.HeldField(file,unit.lineMap.getLineNumber(at).toInt(),
                    "An authored display-name observer is outside the exact native callback profile")
            }
            object:TreePathScanner<Unit,Unit>(){
                override fun visitMemberReference(t:MemberReferenceTree,u:Unit?){
                    if(t.name.contentEquals("getDisplayName"))hold(t)
                    super.visitMemberReference(t,u)
                }
                override fun visitMethodInvocation(t:MethodInvocationTree,u:Unit?){
                    if((trees.getElement(currentPath) as? ExecutableElement)?.simpleName?.contentEquals("getDisplayName")==true)hold(t)
                    super.visitMethodInvocation(t,u)
                }
            }.scan(unit,null)
        }

        private fun inspect(scope:ForgeTypedRegistryFieldPlanner.Scope,src:String,target:Boolean):Proof=with(scope){
            val types=if(target)newTypes else oldTypes
            val allowed=Collections.newSetFromMap(IdentityHashMap<Tree,Boolean>())
            val edits=mutableListOf<Edit>()
            val matches=mutableListOf<Pair<String,Int>>()
            val world=requireNotNull(elements.getTypeElement(owner))
            val inv=requireNotNull(elements.getTypeElement(inventory))
            require(trees.getPath(world)==null && trees.getPath(inv)==null && inv.interfaces.map{it.toString()}==listOf(owner)) {
                "Unrecognized native IInventory naming contract"
            }
            fun slot(name:String,returns:String)=world.enclosedElements.filterIsInstance<ExecutableElement>().single{
                it.simpleName.contentEquals(name) && it.returnType.toString()==returns &&
                    it.parameters.isEmpty() && it.modifiers==setOf(Modifier.PUBLIC,Modifier.ABSTRACT)
            }
            val display=slot("getDisplayName",types[0]); val custom=slot("hasCustomName","boolean"); val getName=slot("getName","java.lang.String")
            fun a(t:Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
            fun b(t:Tree)=trees.sourcePositions.getEndPosition(unit,t).toInt()
            fun ln(t:Tree)=unit.lineMap.getLineNumber(a(t).toLong()).toInt()
            fun hold(t:Tree, why:String):Nothing=throw ForgeTypedRegistryFieldPlanner.HeldField(file,ln(t),why)
            fun stock(e:Element?, fqn:String)=e is TypeElement && e.qualifiedName.contentEquals(fqn) && trees.getPath(e)==null
            fun note(p:TreePath, role:Int){
                val t=p.leaf
                if(!stock(trees.getElement(p),types[role]) || !allowed.add(t) || a(t)<0 || b(t)<=a(t) || b(t)>src.length)
                    hold(t,"Expected exact pinned native component type")
                val spelling=src.substring(a(t),b(t))
                val expected=types[role]
                val replacement=when(spelling){
                    expected->newTypes[role]
                    expected.substringAfterLast('.')->newTypes[role].substringAfterLast('.')
                    else->hold(t,"Unrecognized component type spelling")
                }
                if(!target)edits+=Edit(a(t),b(t),replacement)
            }
            fun unwrap(from:TreePath):TreePath{
                var p=from
                while(p.leaf is ParenthesizedTree)p=TreePath(p,(p.leaf as ParenthesizedTree).expression)
                return p
            }
            fun boundNaming(from:TreePath,stock:ExecutableElement,decl:TypeElement):String{
                val p=unwrap(from);val t=p.leaf as? MethodInvocationTree ?:hold(p.leaf,"Expected the native naming call")
                val symbol=trees.getElement(p) as? ExecutableElement
                val s=t.methodSelect
                if(symbol==null || !(symbol==stock || elements.overrides(symbol,stock,decl)) ||
                    t.arguments.isNotEmpty() || t.typeArguments.isNotEmpty() || !(s is IdentifierTree ||
                        s is MemberSelectTree && s.expression.toString()=="this"))
                    hold(t,"Naming slot is not a direct implicit or explicit this call")
                return (symbol.enclosingElement as TypeElement).qualifiedName.toString()
            }
            fun ctor(from:TreePath,role:Int,decl:TypeElement):String{
                val p=unwrap(from);val t=p.leaf as? NewClassTree ?:hold(p.leaf,"Expected a fresh native component")
                val ctor=trees.getElement(p) as? ExecutableElement
                if(ctor==null || !stock(ctor.enclosingElement,types[role]) ||
                    t.enclosingExpression!=null || t.classBody!=null || t.typeArguments.isNotEmpty() ||
                    t.arguments.size!=1 || ctor.parameters.map{it.asType().toString()} !=
                    if(role==1)listOf("java.lang.String") else listOf("java.lang.String","java.lang.Object[]"))
                    hold(t,"Only the exact plain text or zero-vararg translation constructor is admitted")
                if(ctor.modifiers!=setOf(Modifier.PUBLIC) || ctor.isVarArgs!=(role==2))
                    hold(t,"Unexpected native constructor contract")
                note(TreePath(p,t.identifier),role)
                return boundNaming(TreePath(p,t.arguments.single()),getName,decl)
            }
            object:TreePathScanner<Unit,Unit>(){
                override fun visitMethod(t:MethodTree,u:Unit?){
                    val p=currentPath
                    val method=trees.getElement(p) as? ExecutableElement
                    val decl=method?.enclosingElement as? TypeElement
                    if(method!=null && decl!=null && elements.overrides(method,display,decl) &&
                        decl.interfaces.map{it.toString()}==listOf(inventory)){
                        val annot=t.modifiers.annotations.singleOrNull()
                        if(annot==null || !stock(trees.getElement(TreePath(TreePath(TreePath(p,t.modifiers),annot),annot.annotationType)),"java.lang.Override") ||
                            method.modifiers!=setOf(Modifier.PUBLIC) || t.parameters.isNotEmpty() || t.typeParameters.isNotEmpty() ||
                            t.throws.isNotEmpty()) hold(t,"Unexpected inventory callback contract")
                        note(TreePath(p,t.returnType),0)
                        val body=t.body ?:hold(t,"Missing inventory name body")
                        val ret=body.statements.singleOrNull() as? ReturnTree ?:hold(t,"Only a sole direct inventory return is supported")
                        var expression=unwrap(TreePath(TreePath(TreePath(p,body),ret),ret.expression))
                        (expression.leaf as? TypeCastTree)?.let { x ->
                            note(TreePath(expression,x.type),0)
                            expression=unwrap(TreePath(expression,x.expression))
                        }
                        val test=expression.leaf as? ConditionalExpressionTree ?:hold(ret,"Expected a direct name fork")
                        val c=boundNaming(TreePath(expression,test.condition),custom,decl)
                        val y=ctor(TreePath(expression,test.trueExpression),1,decl)
                        val n=ctor(TreePath(expression,test.falseExpression),2,decl)
                        matches+=(decl.qualifiedName.toString()+"|"+c+"|"+y+"|"+n) to ln(t)
                    }
                    super.visitMethod(t,u)
                }
            }.scan(unit,null)
            if(matches.isEmpty())return Proof(emptyList(),emptyList())
            unit.imports.forEach { i ->
                val p=TreePath(TreePath(TreePath(unit),i),i.qualifiedIdentifier)
                val k=types.indexOfFirst { stock(trees.getElement(p),it) }
                if(k>=0){if(i.isStatic)hold(i,"Static component imports escape the profile");note(p,k)}
            }
            object:TreePathScanner<Unit,Unit>(){
                private fun fence(t:Tree){
                    if(t !in allowed && types.any{stock(trees.getElement(currentPath),it)})
                        hold(t,"Component escapes the exact display-name callback")
                }
                override fun visitIdentifier(t:IdentifierTree,u:Unit?){fence(t);super.visitIdentifier(t,u)}
                override fun visitMemberSelect(t:MemberSelectTree,u:Unit?){fence(t);super.visitMemberSelect(t,u)}
                override fun visitMemberReference(t:MemberReferenceTree,u:Unit?){
                    if(t.name.contentEquals("getDisplayName"))hold(t,"Display-name references are outside this profile")
                    super.visitMemberReference(t,u)
                }
                override fun visitMethodInvocation(t:MethodInvocationTree,u:Unit?){
                    if((trees.getElement(currentPath) as? ExecutableElement)?.simpleName?.contentEquals("getDisplayName")==true)
                        hold(t,"Display-name invocation escapes the exact callback")
                    super.visitMethodInvocation(t,u)
                }
            }.scan(unit,null)
            Proof(edits,matches)
        }
    }
}
