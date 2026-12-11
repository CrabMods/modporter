package com.modporter.rules.forge189to1122

import com.sun.source.tree.BinaryTree
import com.sun.source.tree.IdentifierTree
import com.sun.source.tree.ImportTree
import com.sun.source.tree.MemberSelectTree
import com.sun.source.tree.MethodInvocationTree
import com.sun.source.tree.ParenthesizedTree
import com.sun.source.tree.Tree
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap
import javax.lang.model.element.ElementKind
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.element.VariableElement

/** Move native formatting only when its nominal enum identity cannot escape into the result. */
internal class ForgeTypedFormattingStringsPass(inputs: Path) : ForgeTypedRegistryFieldPass(
    inputs, TypedRegistryFieldSchema(oldOwner,"formatting strings",emptyList()), profile,
    "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1",
    explicitPlanner=::prepare, stagedOwner=newOwner,
    explicitDescription="Relocate native formatting without exposing a new enum identity" to
        "The pinned compilers agree on the stock strip function and string-only concatenation; nominal enum uses are held."
) {
    override val name = "Forge compiler-bound formatting strings (opt-in)"

    companion object {
        const val profile = "forge1122-typed-formatting-strings-v1"
        private const val oldOwner = "net.minecraft.util.EnumChatFormatting"
        private const val newOwner = "net.minecraft.util.text.TextFormatting"
        private const val strip = "getTextWithoutFormattingCodes"
        private const val string = "java.lang.String"
        private val constants = setOf("BLACK","DARK_BLUE","DARK_GREEN","DARK_AQUA","DARK_RED","DARK_PURPLE","GOLD",
            "GRAY","DARK_GRAY","BLUE","GREEN","AQUA","RED","LIGHT_PURPLE","YELLOW","WHITE","OBFUSCATED",
            "BOLD","STRIKETHROUGH","UNDERLINE","ITALIC","RESET")
        internal data class Edit(val start:Int,val end:Int,val next:String)
        internal data class Use(val offset:Int,val line:Int,val role:String)
        internal data class Plan(val edits:List<Edit>,val uses:List<Use>)

        private fun prepare(
            planner:ForgeTypedRegistryFieldPlanner,sources:Map<Path,String>,old:Path,target:Path,writing:Boolean
        ):List<ForgeTypedRegistryFieldPlanner.Prepared> {
            require(sources.values.none { "\\u" in it }) { "Escaped Java is outside the typed formatting selector" }
            val plans=try {
                planner.analyze(sources,listOf(old),"old"){ graph ->
                    graph.associate { it.file to inspect(it,sources.getValue(it.file),false) }
                }.filterValues{ it.uses.isNotEmpty() }
            } catch(failure:ForgeTypedRegistryFieldPlanner.AttributionFailure) {
                try { planner.analyze(sources,listOf(target),"target") {} }
                catch(_:ForgeTypedRegistryFieldPlanner.AttributionFailure) { throw failure }
                return emptyList()
            }
            if(plans.isEmpty())return emptyList()
            require(!writing || plans.size==1) { "Formatting strings can be written in one guarded source file only" }
            val staged=sources.toMutableMap()
            val expected=plans.mapValues { (file,plan) ->
                val edits=plan.edits.sortedBy(Edit::start)
                require(edits.zipWithNext().none { (a,b)->a.end>b.start }) { "Overlapping native formatting spans" }
                staged[file]=StringBuilder(sources.getValue(file)).apply {
                    edits.asReversed().forEach { replace(it.start,it.end,it.next) }
                }.toString()
                plan.uses.map { it.offset+edits.filter { e->e.end<=it.offset }.sumOf { e->e.next.length-e.end+e.start } to it.role }.sortedBy { it.first }
            }
            planner.analyze(staged,listOf(target),"target"){ graph ->
                require(graph.filter{ it.file in expected }.associate {
                    it.file to inspect(it,staged.getValue(it.file),true).uses.map { u->u.offset to u.role }.sortedBy { u->u.first }
                }==expected) { "The staged stock formatting binding or string context changed" }
            }
            return plans.map { (file,plan)->ForgeTypedRegistryFieldPlanner.Prepared(file,staged.getValue(file),plan.uses.map(Use::line)) }
        }

        internal fun inspect(scope:ForgeTypedRegistryFieldPlanner.Scope,source:String,target:Boolean, explicitRendering: Boolean = false):Plan=with(scope){
            val owner=if(target)newOwner else oldOwner
            val allowed=Collections.newSetFromMap(IdentityHashMap<Tree,Boolean>())
            val edits=mutableListOf<Edit>()
            val uses=mutableListOf<Use>()
            fun start(t:Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
            fun end(t:Tree)=trees.sourcePositions.getEndPosition(unit,t).toInt()
            fun line(t:Tree)=unit.lineMap.getLineNumber(start(t).toLong()).toInt()
            fun hold(t:Tree,reason:String):Nothing=throw ForgeTypedRegistryFieldPlanner.HeldField(file,line(t),reason)
            fun native(e:Any?)=e is TypeElement && e.qualifiedName.contentEquals(owner) && trees.getPath(e)==null
            fun typeUse(path:TreePath)=native(trees.getElement(path))
            fun note(t:Tree,role:String)=uses.add(Use(start(t),line(t),role))
            fun qualifier(t:Tree){
                if(!allowed.add(t))return
                val a=start(t);val b=end(t)
                if(a<0 || b !in (a+1)..source.length)hold(t,"No canonical native formatting span")
                val original=source.substring(a,b)
                val replacement=when(original){
                    owner->newOwner
                    owner.substringAfterLast('.')->newOwner.substringAfterLast('.')
                    else->hold(t,"Alternate native formatting owner spelling")
                }
                if(!target)edits+=Edit(a,b,replacement)
            }
            object:TreePathScanner<Unit,Unit>(){
                override fun visitImport(t:ImportTree,u:Unit?){
                    if(!t.isStatic && typeUse(TreePath(currentPath,t.qualifiedIdentifier)))
                        qualifier(t.qualifiedIdentifier)
                    super.visitImport(t,u)
                }
                override fun visitMethodInvocation(t:MethodInvocationTree,u:Unit?){
                    val path=currentPath
                    val method=trees.getElement(path) as? ExecutableElement
                    if(method!=null && native(method.enclosingElement) && method.simpleName.contentEquals(strip) &&
                        method.modifiers==setOf(Modifier.PUBLIC,Modifier.STATIC) && method.returnType.toString()==string &&
                        method.parameters.map{it.asType().toString()}==listOf(string)){
                        val select=t.methodSelect as? MemberSelectTree ?: hold(t,"Static import is outside the formatting selector")
                        if(!typeUse(TreePath(TreePath(path,select),select.expression)) || t.arguments.size!=1 || t.typeArguments.isNotEmpty())
                            hold(t,"Expected a type-qualified stock formatting call; evaluated qualifiers are not migrated")
                        qualifier(select.expression)
                        note(t,strip)
                    }
                    super.visitMethodInvocation(t,u)
                }
                override fun visitMemberSelect(t:MemberSelectTree,u:Unit?){
                    val path=currentPath
                    val field=trees.getElement(path) as? VariableElement
                    if(field!=null && native(field.enclosingElement) && field.kind==ElementKind.ENUM_CONSTANT){
                        var p=path.parentPath
                        var operand:Tree=t
                        while(p?.leaf is ParenthesizedTree){operand=p.leaf;p=p.parentPath}
                        val binary=p?.leaf as? BinaryTree
                        val other=if(binary?.leftOperand===operand)binary.rightOperand else binary?.leftOperand
                        val select = p?.leaf as? MemberSelectTree
                        val invokePath = p?.parentPath
                        val invoke = invokePath?.leaf as? MethodInvocationTree
                        val render = if (explicitRendering && select?.expression === operand &&
                            invoke?.methodSelect === select && invoke.arguments.isEmpty() && invoke.typeArguments.isEmpty())
                            trees.getElement(invokePath) as? ExecutableElement else null
                        val direct = render != null && native(render.enclosingElement) &&
                            render.simpleName.contentEquals("toString") && render.modifiers == setOf(Modifier.PUBLIC) &&
                            render.parameters.isEmpty() && render.returnType.toString() == string
                        val concat = binary?.kind==Tree.Kind.PLUS && other!=null &&
                            trees.getTypeMirror(TreePath(p,other)).toString()==string && trees.getTypeMirror(p).toString()==string
                        if ((!direct && !concat) || !typeUse(TreePath(path,t.expression)) || field.simpleName.toString() !in constants)
                            hold(t,"Only a type-qualified stock formatting constant rendered directly to String is supported")
                        qualifier(t.expression)
                        note(t,field.simpleName.toString() + if (direct) ":toString" else "")
                    }
                    super.visitMemberSelect(t,u)
                }
            }.scan(unit,null)
            if(uses.isEmpty())return Plan(emptyList(),emptyList())
            object:TreePathScanner<Unit,Unit>(){
                private fun fence(t:Tree) {
                    val binding=trees.getElement(currentPath)
                    if(t !in allowed && (native(binding) ||
                            binding is VariableElement && native(binding.enclosingElement) && t is IdentifierTree))
                        hold(t,"Open enum identity or static import is outside the formatting strings selector")
                }
                override fun visitIdentifier(t:IdentifierTree,u:Unit?){fence(t);super.visitIdentifier(t,u)}
                override fun visitMemberSelect(t:MemberSelectTree,u:Unit?){fence(t);super.visitMemberSelect(t,u)}
            }.scan(unit,null)
            return Plan(edits,uses)
        }
    }
}
