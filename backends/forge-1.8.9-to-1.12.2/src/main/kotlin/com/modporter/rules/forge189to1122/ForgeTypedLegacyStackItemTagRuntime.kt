package com.modporter.rules.forge189to1122

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.dependencies.PinnedPortCandidate
import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap
import javax.lang.model.element.*

/** Port the exact jointly used old raw-item and attached-tag comparison without reordering operands. */
internal object ForgeTypedLegacyStackItemTagRuntime {
    const val profile = "forge1122-typed-shared-legacy-stack-item-tag-comparison-v1"
    const val abi = "forge1122-legacy-stack-item-tag-comparison/1"
    const val runtime = "com.modporter.runtime.forge1122.legacy.LegacyStackItemTagComparison"
    const val stack = "net.minecraft.item.ItemStack"
    private const val item = "isItemEqual"
    private const val tags = "areItemStackTagsEqual"
    private val planner=ForgeTypedRegistryFieldPlanner(TypedRegistryFieldSchema(stack,"",emptyList()))

    fun plan(sources:Map<Path,String>, selector:Path, pin:PinnedPortCandidate):ForgeTypedLegacyNbtRuntime.Planned {
        val cap=ForgeTypedLegacyNbtRuntime.Capability.STACK_ITEM_TAG_COMPARISON
        val inputs=ForgeTypedLegacyNbtRuntime.Inputs(selector.toAbsolutePath().normalize(),cap)
        inputs.verify()
        val edits=planner.analyze(sources,listOf(inputs.old),"old"){ graph ->
            graph.associate{ it.file to inspect(it,sources.getValue(it.file),cap) }
        }.filterValues{ it.isNotEmpty() }
        return ForgeTypedLegacyNbtRuntime.Planned(edits,inputs,pin,cap)
    }

    fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope, text: String,
                capability: ForgeTypedLegacyNbtRuntime.Capability): List<ForgeTypedLegacyNbtRuntime.Edit> = with(scope) {
        require(capability == ForgeTypedLegacyNbtRuntime.Capability.STACK_ITEM_TAG_COMPARISON ||
            capability == ForgeTypedLegacyNbtRuntime.Capability.NATIVE_EVENT_STACK)
        val selectedRuntime = capability.namespace
        val selectedToken = capability.token
        require("\\u" !in text) { "Escaped Java is outside the exact joint ItemStack comparison" }
        fun start(t:Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
        fun end(t:Tree)=trees.sourcePositions.getEndPosition(unit,t).toInt()
        fun line(t:Tree)=unit.lineMap.getLineNumber(start(t).toLong()).toInt()
        fun hold(t:Tree,reason:String):Nothing=throw ForgeTypedRegistryFieldPlanner.HeldField(file,line(t),reason)
        fun stock(e:Element?)=e is TypeElement && e.qualifiedName.contentEquals(stack) && trees.getPath(e)==null
        fun symbol(e:Element?):String? {
            val m=e as? ExecutableElement ?: return null
            if(!stock(m.enclosingElement)||m.returnType.toString()!="boolean")return null
            val name=m.simpleName.toString()
            return when {
                name==item && m.modifiers==setOf(Modifier.PUBLIC) &&
                    m.parameters.map { it.asType().toString() }==listOf(stack) -> name
                name==tags && m.modifiers==setOf(Modifier.PUBLIC,Modifier.STATIC) &&
                    m.parameters.map { it.asType().toString() }==listOf(stack,stack) -> name
                else -> null
            }
        }
        fun unwrap(path:TreePath):TreePath {
            val n=path.leaf as? ParenthesizedTree ?: return path
            return unwrap(TreePath(path,n.expression))
        }
        fun variable(p:TreePath): VariableElement? {
            if(p.leaf !is IdentifierTree)return null
            val e=trees.getElement(p) as? VariableElement ?: return null
            return e.takeIf { it.kind in setOf(ElementKind.LOCAL_VARIABLE,ElementKind.PARAMETER) &&
                it.asType().toString()==stack }
        }
        data class Candidate(val path:TreePath,val call:MethodInvocationTree,val selector:MemberSelectTree)
        fun call(p:TreePath,expected:String):Candidate?{
            val q=unwrap(p)
            val n=q.leaf as? MethodInvocationTree ?: return null
            if(symbol(trees.getElement(q))!=expected||n.typeArguments.isNotEmpty())return null
            val m=n.methodSelect as? MemberSelectTree ?: return null
            return Candidate(q,n,m)
        }
        fun prefix(c:Candidate,replacement:String,exact:Set<String>):ForgeTypedLegacyNbtRuntime.Edit{
            val a=start(c.call);val e=end(c.selector);val first=start(c.call.arguments.first())
            if(a<0 || e !in (a+1)..first || first>text.length ||
                text.substring(a,e) !in exact || !Regex("\\s*\\(\\s*").matches(text.substring(e,first)))
                hold(c.call,"Cannot preserve the exact original selector and argument boundary")
            return ForgeTypedLegacyNbtRuntime.Edit(a,Change(file,line(c.call),
                "Preserve one existing operand of the old raw-item and tag comparison",text.substring(a,first),
                replacement,Confidence.HIGH,capability.selector))
        }
        val seen=Collections.newSetFromMap(IdentityHashMap<Tree,Boolean>())
        val edits=mutableListOf<ForgeTypedLegacyNbtRuntime.Edit>()
        object:TreePathScanner<Unit,Unit>(){
            override fun visitBinary(tree:BinaryTree,p:Unit?){
                if(tree.kind==Tree.Kind.CONDITIONAL_AND){
                    val bp=currentPath
                    val tag=call(TreePath(bp,tree.rightOperand),tags)
                    if(tag!=null){
                        val lhs=unwrap(TreePath(bp,tree.leftOperand))
                        val guard=lhs.leaf as? BinaryTree
                        val raw=if(guard?.kind==Tree.Kind.CONDITIONAL_AND)
                            call(TreePath(lhs,guard.rightOperand),item)
                        else call(lhs,item)
                        if(raw==null)hold(tag.call,"Expected the exact raw item equality to control the following old tag comparison")
                        val rawRecv=TreePath(TreePath(raw.path,raw.selector),raw.selector.expression)
                        val rawLeft=variable(rawRecv)
                        val rawRight=raw.call.arguments.singleOrNull()?.let { variable(TreePath(raw.path,it)) }
                        val tagQualifier=TreePath(TreePath(tag.path,tag.selector),tag.selector.expression)
                        val tagArgs=tag.call.arguments.map { variable(TreePath(tag.path,it)) }
                        if(rawLeft==null || rawRight==null || !stock(trees.getElement(tagQualifier)) ||
                            tagArgs!=listOf(rawLeft,rawRight))
                            hold(tag.call,"Expected the same two closed native ItemStack locals or parameters in the same order")
                        if(guard!=null){
                            val guardPath=unwrap(TreePath(lhs,guard.leftOperand))
                            val cond=guardPath.leaf as? BinaryTree
                            if(cond?.kind!=Tree.Kind.NOT_EQUAL_TO || variable(TreePath(guardPath,cond.leftOperand))!=rawRight ||
                                cond.rightOperand.kind!=Tree.Kind.NULL_LITERAL)
                                hold(guardPath.leaf,"Only the exact right-operand null guard may precede the joint comparison")
                        }
                        val host=generateSequence(bp.parentPath){it.parentPath}.firstOrNull{
                            it.leaf is MethodTree || it.leaf.kind==Tree.Kind.LAMBDA_EXPRESSION
                        }
                        val method=host?.let(trees::getElement) as? ExecutableElement
                        if(method?.kind!=ElementKind.METHOD || Modifier.STATIC in method.modifiers)
                            hold(tree,"Expected an ordinary instance method, outside constructor, lambda and static setup")
                        val identifier=rawLeft.simpleName.toString()
                        edits+=prefix(raw,"$selectedRuntime.sameItem(\"$selectedToken\", $identifier, ",setOf("$identifier.$item"))
                        edits+=prefix(tag,"$selectedRuntime.sameTags(\"$selectedToken\", ",setOf("ItemStack.$tags","$stack.$tags"))
                        seen.add(raw.call)
                        seen.add(tag.call)
                    }
                }
                super.visitBinary(tree,p)
            }
            override fun visitMethodInvocation(tree:MethodInvocationTree,p:Unit?){
                if(symbol(trees.getElement(currentPath))!=null && tree !in seen)
                    hold(tree,"An independent old item or tag comparison is outside this joint selector")
                super.visitMethodInvocation(tree,p)
            }
            override fun visitMemberReference(tree:MemberReferenceTree,p:Unit?){
                if(symbol(trees.getElement(currentPath))!=null)
                    hold(tree,"An escaped comparison method reference is outside this joint selector")
                super.visitMemberReference(tree,p)
            }
        }.scan(unit,null)
        val sorted=edits.sortedBy(ForgeTypedLegacyNbtRuntime.Edit::offset)
        require(sorted.zipWithNext().none { (a,b)->a.offset+a.change.before.length>b.offset }) {
            "Overlapping raw and tag selector prefixes cannot be applied"
        }
        return sorted
    }
}
