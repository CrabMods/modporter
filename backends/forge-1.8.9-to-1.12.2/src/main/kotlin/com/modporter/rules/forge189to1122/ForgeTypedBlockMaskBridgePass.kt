package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType

/** Keep the old public virtual method, and bridge the new stock state slot to it once. */
internal object ForgeTypedBlockMaskBridge {
    private const val block = "net.minecraft.block.Block"
    private const val state = "net.minecraft.block.state.IBlockState"
    private val nativeParents = setOf(block,"net.minecraft.block.BlockRotatedPillar")
    private val names = setOf("isOpaqueCube","isFullCube")
    private val reflection = setOf("getMethod","getDeclaredMethod","getMethods","getDeclaredMethods",
        "findVirtual","findSpecial","findStatic","unreflect","unreflectSpecial")
    private data class Edit(val from: Int,val until: Int,val replacement: String)
    private data class Match(val author: String,val name: String,val value: Boolean)
    private data class Plan(val edits: List<Edit>,val matches: List<Match>,val lines: List<Int>,val unsupported: Int?)

    fun prepare(p: ForgeTypedRegistryFieldPlanner, src: Map<Path,String>, from: Path, to: Path, write: Boolean):
        List<ForgeTypedRegistryFieldPlanner.Prepared> {
        require(src.values.none { "\\u" in it }) { "Unicode escapes are outside the block-mask bridge profile" }
        val before=try {
            p.analyze(src,listOf(from),"old") { graph ->
                val plans=graph.associate { it.file to inspect(it,src.getValue(it.file),false) }
                if(plans.values.any { it.matches.isNotEmpty() }) {
                    plans.forEach { (f,plan) -> plan.unsupported?.let {
                        throw ForgeTypedRegistryFieldPlanner.HeldField(f,it,"Competing block-mask methods, consumers or reflection in source cohort")
                    } }
                }
                plans
            }
        } catch(failed: ForgeTypedRegistryFieldPlanner.AttributionFailure) {
            try { p.analyze(src,listOf(to),"target") {} }
            catch (_: ForgeTypedRegistryFieldPlanner.AttributionFailure) { throw failed }
            return emptyList()
        }.filterValues { it.matches.isNotEmpty() }
        if(before.isEmpty()) return emptyList()
        require(!write || before.size==1) { "Block-mask bridge edits a single guarded Java unit" }
        val staged=src.toMutableMap()
        before.forEach { (file,plan) ->
            val ordered=plan.edits.sortedBy(Edit::from)
            require(ordered.zipWithNext().none { (a,b) -> a.until > b.from })
            staged[file]=StringBuilder(src.getValue(file)).apply {
                ordered.asReversed().forEach { replace(it.from,it.until,it.replacement) }
            }.toString()
        }
        p.analyze(staged,listOf(to),"target") { graph ->
            graph.filter { it.file in before }.forEach {
                val achieved=inspect(it,staged.getValue(it.file),true)
                require(achieved.matches==before.getValue(it.file).matches && achieved.unsupported==null) {
                    "Target failed to prove the same public legacy method and one native state bridge"
                }
            }
        }
        return before.map { (f,plan) -> ForgeTypedRegistryFieldPlanner.Prepared(f,staged.getValue(f),plan.lines) }
    }

    private fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope,text: String,staged: Boolean): Plan = with(scope) {
        val edits=mutableListOf<Edit>()
        val matches=mutableListOf<Match>()
        val lines=mutableListOf<Int>()
        var unsupported: Int? = null
        fun stock(e: Element?,q: String)=e is TypeElement && e.qualifiedName.contentEquals(q) && trees.getPath(e)==null
        fun elem(p: TreePath)=trees.getElement(p)
        fun begin(t: Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
        fun end(t: Tree)=trees.sourcePositions.getEndPosition(unit,t).toInt()
        fun line(t: Tree)=unit.lineMap.getLineNumber(begin(t).toLong()).toInt()
        fun hold(t: Tree,why: String): Nothing=throw ForgeTypedRegistryFieldPlanner.HeldField(file,line(t),why)
        fun reject(t: Tree) { unsupported=unsupported ?: line(t) }
        fun overrideAnnotation(methodPath: TreePath,t: MethodTree): AnnotationTree? {
            val a=t.modifiers.annotations.singleOrNull() ?: return null
            return a.takeIf { it.arguments.isEmpty() &&
                stock(elem(TreePath(TreePath(TreePath(methodPath,t.modifiers),a),a.annotationType)),"java.lang.Override") }
        }
        fun bodyReturn(t: MethodTree)=t.body?.statements?.singleOrNull() as? ReturnTree
        fun enclosingStock(a: TypeElement): Boolean =
            ((a.superclass as? DeclaredType)?.asElement() as? TypeElement)?.let {
                it.qualifiedName.toString() in nativeParents && trees.getPath(it)==null
            }==true
        fun nativeSlot(name: String, author: TypeElement, target: Boolean): ExecutableElement? {
            val host=elements.getTypeElement(block)
            if(!stock(host,block)) return null
            return host.enclosedElements.filterIsInstance<ExecutableElement>().singleOrNull {
                it.simpleName.contentEquals(name) &&
                    it.parameters.map { p -> p.asType().toString() }==(if(target) listOf(state) else emptyList()) &&
                    it.modifiers==setOf(Modifier.PUBLIC) && it.returnType.toString()=="boolean"
            }
        }
        fun signature(m: ExecutableElement)=m.returnType.toString()=="boolean" &&
            m.modifiers==setOf(Modifier.PUBLIC) && m.typeParameters.isEmpty() && m.thrownTypes.isEmpty()
        val provedDelegations=mutableSetOf<Tree>()
        object : TreePathScanner<Unit,Unit>() {
            private fun examineUsage(tree: Tree,p: TreePath) {
                val called=elem(p) as? ExecutableElement ?: return
                val name=called.simpleName.toString()
                if(tree !in provedDelegations &&
                    (name in names || name in reflection &&
                        ((called.enclosingElement as? TypeElement)?.qualifiedName?.toString() in
                            setOf("java.lang.Class","java.lang.invoke.MethodHandles.Lookup"))))
                    reject(tree)
            }
            override fun visitMethodInvocation(t: MethodInvocationTree,u: Unit?) {
                examineUsage(t,TreePath(currentPath,t.methodSelect))
                super.visitMethodInvocation(t,u)
            }
            override fun visitMemberReference(t: MemberReferenceTree,u: Unit?) {
                examineUsage(t,currentPath)
                super.visitMemberReference(t,u)
            }
            override fun visitMethod(t: MethodTree,u: Unit?) {
                val name=t.name.toString()
                val p=currentPath
                val m=elem(p) as? ExecutableElement
                val author=m?.enclosingElement as? TypeElement
                if(name in names && m!=null && author!=null) {
                    val parent=author.qualifiedName.toString()
                    if(!enclosingStock(author) || parent.isEmpty() || !signature(m)) { reject(t); return super.visitMethod(t,u) }
                    if(staged && m.parameters.size==1 && m.parameters.single().asType().toString()==state) {
                        if(t.parameters.single().name.contentEquals("modPorterState")) return super.visitMethod(t,u)
                        reject(t);return super.visitMethod(t,u)
                    }
                    if(m.parameters.isNotEmpty()) { reject(t); return super.visitMethod(t,u) }
                    val value=(bodyReturn(t)?.expression as? LiteralTree)?.value as? Boolean
                    if(!staged) {
                        val slot=nativeSlot(name,author,false)
                        if(slot==null || !elements.overrides(m,slot,author)) { reject(t); return super.visitMethod(t,u) }
                        val a=overrideAnnotation(p,t)
                        if(value==null || a==null)
                            hold(t,"Legacy mask requires a plain public boolean constant override with only java.lang.Override")
                        val a1=begin(a)
                        val a2=end(a)
                        val after=end(t)
                        if(a1<0 || a2 !in (a1+1)..text.length || after !in (a2+1)..text.length)
                            hold(t,"No exact bridge edit range")
                        val indent=text.substring(text.lastIndexOf('\n',a1-1)+1,a1).takeIf { it.all(Char::isWhitespace) } ?: "    "
                        edits+=Edit(a1,a2,"")
                        edits+=Edit(after,after,"\n${indent}@Override\n${indent}public boolean $name(final $state modPorterState) { return this.$name(); }")
                        matches+=Match(parent,name,value)
                        lines+=line(t)
                    } else {
                        if(value==null || t.modifiers.annotations.isNotEmpty()) { reject(t); return super.visitMethod(t,u) }
                        val sibling=author.enclosedElements.filterIsInstance<ExecutableElement>().filter {
                            it.simpleName.contentEquals(name) && it.parameters.size==1
                        }.singleOrNull() ?: hold(t,"No unique staged native bridge")
                        val sp=trees.getPath(sibling) ?: hold(t,"Missing staged authored bridge")
                        val st=sp.leaf as? MethodTree ?: hold(t,"Unexpected native bridge shape")
                        val slot=nativeSlot(name,author,true)
                        val r=bodyReturn(st)
                        val call=r?.expression as? MethodInvocationTree
                        val q=call?.methodSelect as? MemberSelectTree
                        if(!signature(sibling) || slot==null || !elements.overrides(sibling,slot,author) ||
                            !stock((sibling.parameters.single().asType() as? DeclaredType)?.asElement(),state) ||
                            overrideAnnotation(sp,st)==null || q==null || q.expression.toString()!="this" ||
                            call.arguments.isNotEmpty() || elem(TreePath(TreePath(TreePath(TreePath(sp,st.body),r),call),q))!=m)
                            hold(t,"Staged native bridge does not invoke the exact retained virtual legacy method")
                        provedDelegations+=call
                        matches+=Match(parent,name,value)
                        lines+=line(t)
                    }
                }
                super.visitMethod(t,u)
            }
        }.scan(unit,null)
        return Plan(edits,matches,lines,unsupported)
    }
}

internal class ForgeTypedBlockMaskBridgePass(inputs: Path):
    ForgeTypedRegistryFieldPass(inputs,schema,profile,targetAuthority,explicitPlanner=ForgeTypedBlockMaskBridge::prepare) {
    companion object {
        const val profile="forge1122-typed-stock-block-mask-bridge-v1"
        private const val targetAuthority="99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1"
        private val schema=TypedRegistryFieldSchema("net.minecraft.block.Block","",emptyList())
    }
}
