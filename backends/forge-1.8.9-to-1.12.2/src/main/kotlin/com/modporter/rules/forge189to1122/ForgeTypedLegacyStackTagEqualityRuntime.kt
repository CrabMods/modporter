package com.modporter.rules.forge189to1122

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.dependencies.PinnedPortCandidate
import com.sun.source.tree.BinaryTree
import com.sun.source.tree.MemberSelectTree
import com.sun.source.tree.MemberReferenceTree
import com.sun.source.tree.MethodInvocationTree
import com.sun.source.tree.MethodTree
import com.sun.source.tree.Tree
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.Element
import javax.lang.model.element.ElementKind
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement

/** Isolate the old tag-only predicate from the modern empty-stack and capability checks. */
internal object ForgeTypedLegacyStackTagEqualityRuntime {
    const val onV115Profile = "forge1122-typed-shared-legacy-stack-tag-equality-on-v115-v1"
    const val profile = "forge1122-typed-shared-legacy-stack-tag-equality-v1"
    const val abi = "forge1122-legacy-stack-tag-equality/1"
    const val runtime = "com.modporter.runtime.forge1122.legacy.LegacyStackTagEquality"
    const val stack = "net.minecraft.item.ItemStack"
    private const val predicate = "areItemStackTagsEqual"
    private val planner=ForgeTypedRegistryFieldPlanner(TypedRegistryFieldSchema(stack,"",emptyList()))

    fun plan(sources:Map<Path,String>, selector:Path, pin:PinnedPortCandidate,
        cap:ForgeTypedLegacyNbtRuntime.Capability=ForgeTypedLegacyNbtRuntime.Capability.STACK_TAG_EQUALITY
    ):ForgeTypedLegacyNbtRuntime.Planned {
        require(cap in setOf(ForgeTypedLegacyNbtRuntime.Capability.STACK_TAG_EQUALITY,
            ForgeTypedLegacyNbtRuntime.Capability.STACK_TAG_EQUALITY_ON_V115))
        val inputs=ForgeTypedLegacyNbtRuntime.Inputs(selector.toAbsolutePath().normalize(),cap)
        inputs.verify()
        val edits=planner.analyze(sources,listOf(inputs.old),"old"){ graph ->
            graph.associate{ it.file to inspect(it,sources.getValue(it.file),cap.selector) }
        }.filterValues{ it.isNotEmpty() }
        return ForgeTypedLegacyNbtRuntime.Planned(edits,inputs,pin,cap)
    }

    private fun inspect(scope:ForgeTypedRegistryFieldPlanner.Scope,text:String,ruleId:String):List<ForgeTypedLegacyNbtRuntime.Edit> = with(scope){
        require("\\u" !in text) { "Escaped Java is outside the legacy ItemStack tag comparison selector" }
        fun start(t:Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
        fun end(t:Tree)=trees.sourcePositions.getEndPosition(unit,t).toInt()
        fun line(t:Tree)=unit.lineMap.getLineNumber(start(t).toLong()).toInt()
        fun hold(t:Tree,reason:String):Nothing=throw ForgeTypedRegistryFieldPlanner.HeldField(file,line(t),reason)
        fun stock(e:Element?)=e is TypeElement && e.qualifiedName.contentEquals(stack) && trees.getPath(e)==null
        fun matches(m:Element?)=m is ExecutableElement && stock(m.enclosingElement) &&
            m.simpleName.contentEquals(predicate) && m.modifiers==setOf(Modifier.PUBLIC,Modifier.STATIC) &&
            m.parameters.map { it.asType().toString() }==listOf(stack,stack) && m.returnType.toString()=="boolean"
        val edits=mutableListOf<ForgeTypedLegacyNbtRuntime.Edit>()
        object:TreePathScanner<Unit,Unit>(){
            override fun visitMemberReference(t:MemberReferenceTree,v:Unit?){
                if(matches(trees.getElement(currentPath)))hold(t,"A method reference can escape the runtime initialization proof")
                super.visitMemberReference(t,v)
            }
            override fun visitMethodInvocation(t:MethodInvocationTree,v:Unit?){
                val p=currentPath
                if(matches(trees.getElement(p))){
                    val select=t.methodSelect as? MemberSelectTree ?: hold(t,"Expected an explicitly type-qualified old ItemStack predicate")
                    if(!stock(trees.getElement(TreePath(TreePath(p,select),select.expression))) ||
                        t.arguments.size!=2 || t.typeArguments.isNotEmpty())
                        hold(t,"An evaluated or non-stock ItemStack qualifier must not be removed")
                    val context=generateSequence(p.parentPath){it.parentPath}
                        .takeWhile { it.leaf is BinaryTree || it.leaf.kind==Tree.Kind.PARENTHESIZED }
                        .filter { it.leaf.kind==Tree.Kind.CONDITIONAL_AND || it.leaf.kind==Tree.Kind.CONDITIONAL_OR }
                        .lastOrNull()
                    if(context!=null) {
                        var itemEquality = false
                        object:TreePathScanner<Unit,Unit>(){
                            override fun visitMethodInvocation(call:MethodInvocationTree,u:Unit?){
                                val e=trees.getElement(currentPath) as? ExecutableElement
                                if(e!=null && stock(e.enclosingElement) && e.simpleName.contentEquals("isItemEqual") &&
                                    e.parameters.map { it.asType().toString() }==listOf(stack) && e.returnType.toString()=="boolean") {
                                    itemEquality = true
                                }
                                super.visitMethodInvocation(call,u)
                            }
                        }.scan(context,null)
                        if(itemEquality)hold(t,"The enclosing Boolean condition also uses ItemStack.isItemEqual with different empty-stack behavior")
                    }
                    val host=generateSequence(p.parentPath){it.parentPath}.firstOrNull{
                        it.leaf is MethodTree || it.leaf.kind==Tree.Kind.LAMBDA_EXPRESSION
                    }
                    val method=host?.let(trees::getElement) as? ExecutableElement
                    if(method?.kind!=ElementKind.METHOD || Modifier.STATIC in method.modifiers)
                        hold(t,"Expected an ordinary instance method, not a constructor, lambda or static initializer")
                    val a=start(t);val first=start(t.arguments[0]);val calleeEnd=end(select)
                    if(a<0 || calleeEnd !in a..first || first>text.length ||
                        !Regex("\\s*\\(\\s*").matches(text.substring(calleeEnd,first)))
                        hold(t,"Cannot preserve exact ItemStack comparison call prefix and arguments")
                    edits+=ForgeTypedLegacyNbtRuntime.Edit(a,Change(file,line(t),
                        "Compare the old nullable attached tags without the target empty/capability policy",
                        text.substring(a,first),"$runtime.same(\"$abi\", ",Confidence.HIGH,ruleId))
                }
                super.visitMethodInvocation(t,v)
            }
        }.scan(unit,null)
        val sorted=edits.sortedBy(ForgeTypedLegacyNbtRuntime.Edit::offset)
        require(sorted.zipWithNext().none { (a,b)->a.offset+a.change.before.length>b.offset }) {
            "Overlapping ItemStack tag comparison tokens cannot be applied"
        }
        return sorted
    }
}
