package com.modporter.rules.forge189to1122

import com.sun.source.tree.BinaryTree
import com.sun.source.tree.BlockTree
import com.sun.source.tree.ReturnTree
import com.sun.source.tree.VariableTree
import com.sun.source.tree.LiteralTree
import com.sun.source.tree.MemberSelectTree
import com.sun.source.tree.MethodInvocationTree
import com.sun.source.tree.ParenthesizedTree
import com.sun.source.tree.Tree
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.element.VariableElement
import javax.lang.model.type.TypeKind

internal class ForgeTypedDispenserFacingPass(inputs: Path) : ForgeTypedRegistryFieldPass(
    inputs, TypedRegistryFieldSchema(oldOwner, "dispenser facing bits", emptyList()), profile,
    "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1",
    explicitPlanner = ::prepare, stagedOwner = facing,
    explicitDescription = "Preserve exact stock dispenser metadata facing bits" to
        "Keep the original static initializer in front, read the int once and retain native mask 7."
) {
    companion object {
        const val profile = "forge1122-typed-dispenser-facing-bits-v1"
        private const val oldOwner = "net.minecraft.block.BlockDispenser"
        private const val facing = "net.minecraft.util.EnumFacing"
        private data class Site(val start: Int, val end: Int, val line: Int, val operand: String)
        private fun prepare(planner: ForgeTypedRegistryFieldPlanner, sources: Map<Path,String>,
                            old: Path, target: Path, writing: Boolean): List<ForgeTypedRegistryFieldPlanner.Prepared> {
            require(sources.values.none { "\\u" in it }) { "Escaped Java is outside exact dispenser attribution" }
            val matches = try {
                planner.analyze(sources,listOf(old),"old") { graph ->
                    graph.associate { scope -> scope.file to scan(scope,sources.getValue(scope.file),false) }
                }
            } catch (e: ForgeTypedRegistryFieldPlanner.AttributionFailure) {
                try { planner.analyze(sources,listOf(target),"target") {} }
                catch (_: ForgeTypedRegistryFieldPlanner.AttributionFailure) { throw e }
                return emptyList()
            }.filterValues { it.isNotEmpty() }
            if(matches.isEmpty()) return emptyList()
            require(!writing || matches.size==1) { "Dispenser proof permits exactly one edited Java unit" }
            val staged=sources.toMutableMap()
            val expected=matches.mapValues { (p,rows) ->
                val sorted=rows.sortedBy(Site::start)
                require(sorted.zipWithNext().none { (a,b) -> a.end>b.start }) { "Overlapping dispenser operations" }
                val edits=sorted.map { "$facing.getFront((${it.operand}) & 7)" }
                staged[p]=StringBuilder(sources.getValue(p)).apply {
                    sorted.indices.reversed().forEach { i -> replace(sorted[i].start,sorted[i].end,edits[i]) }
                }.toString()
                sorted.mapIndexed { i,row ->
                    row.start+ (0 until i).sumOf { k -> edits[k].length-(sorted[k].end-sorted[k].start) } to row.operand
                }
            }
            planner.analyze(staged,listOf(target),"target") { graph ->
                graph.filter { it.file in expected }.forEach { scope ->
                    val all=scan(scope,staged.getValue(scope.file),true)
                    val rows=expected.getValue(scope.file)
                    require(all.filter { row -> rows.any { it.first==row.start } }.map { it.start to it.operand }.sortedBy { it.first }==rows) {
                        "Target cannot prove exact facing lookup and unchanged single-evaluation operand"
                    }
                }
            }
            return matches.map { (p,rows) -> ForgeTypedRegistryFieldPlanner.Prepared(p,staged.getValue(p),rows.map(Site::line)) }
        }
        // One exact, complete preceding initializer is required. No conditional reads, lambdas or inferred control flow.
        private fun priorActiveUse(scope: ForgeTypedRegistryFieldPlanner.Scope, call: TreePath, t: MethodInvocationTree): Boolean = with(scope) {
            val statement = call.parentPath ?: return false
            when (val leaf = statement.leaf) {
                is VariableTree -> if (leaf.initializer !== t) return false
                is ReturnTree -> if (leaf.expression !== t) return false
                else -> return false
            }
            val outer = statement.parentPath ?: return false
            val block = outer.leaf as? BlockTree ?: return false
            val i = block.statements.indexOfFirst { it === statement.leaf }
            val previous = block.statements.getOrNull(i-1) as? VariableTree ?: return false
            val init = previous.initializer ?: return false
            val initPath = TreePath(TreePath(outer,previous),init)
            val selection = if(init is MethodInvocationTree) init.methodSelect else init
            val member=selection as? MemberSelectTree ?: return false
            val selected=if(init===member) initPath else TreePath(initPath,member)
            val declaration=trees.getElement(selected)
            fun stock(e:Any?)=e is TypeElement && e.qualifiedName.contentEquals(oldOwner) && trees.getPath(e)==null
            if(!stock(trees.getElement(TreePath(selected,member.expression))) || !stock(declaration?.enclosingElement)) return false
            return when(declaration) {
                is VariableElement -> init===member && declaration.simpleName.contentEquals("FACING") &&
                    declaration.modifiers==setOf(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL) &&
                    declaration.asType().toString()=="net.minecraft.block.properties.PropertyDirection" &&
                    declaration.constantValue==null
                is ExecutableElement -> init is MethodInvocationTree && init.arguments.size==1 && init.typeArguments.isEmpty() &&
                    declaration.simpleName.contentEquals("getDispensePosition") &&
                    declaration.modifiers==setOf(Modifier.PUBLIC,Modifier.STATIC) && !declaration.isVarArgs &&
                    declaration.parameters.singleOrNull()?.asType()?.toString()=="net.minecraft.dispenser.IBlockSource" &&
                    declaration.returnType.toString()=="net.minecraft.dispenser.IPosition"
                else -> false
            }
        }

        private fun scan(scope: ForgeTypedRegistryFieldPlanner.Scope, s: String, target: Boolean): List<Site> = with(scope) {
            val owner=if(target) facing else oldOwner
            val method=if(target) "getFront" else "getFacing"
            val result=mutableListOf<Site>()
            fun start(t:Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
            fun end(t:Tree)=trees.sourcePositions.getEndPosition(unit,t).toInt()
            fun stock(e:Any?)=e is TypeElement && e.qualifiedName.contentEquals(owner) && trees.getPath(e)==null
            object:TreePathScanner<Unit,Unit>() {
                override fun visitMethodInvocation(t: MethodInvocationTree, u: Unit?) {
                    val call=currentPath
                    val select=t.methodSelect
                    val callee=trees.getElement(TreePath(call,select)) as? ExecutableElement
                    if(callee!=null && stock(callee.enclosingElement) && callee.simpleName.contentEquals(method) &&
                        callee.modifiers==setOf(Modifier.PUBLIC,Modifier.STATIC) && !callee.isVarArgs &&
                        callee.returnType.toString()==facing && callee.parameters.singleOrNull()?.asType()?.kind==TypeKind.INT) {
                        fun hold(reason: String): Nothing = throw ForgeTypedRegistryFieldPlanner.HeldField(
                            file,unit.lineMap.getLineNumber(start(t).toLong()).toInt(),reason)
                        if(select !is MemberSelectTree ||
                            !stock(trees.getElement(TreePath(TreePath(call,select),select.expression))) ||
                            t.arguments.size!=1 || t.typeArguments.isNotEmpty()) {
                            if(target) return super.visitMethodInvocation(t,u)
                            hold("Static imports and evaluated receivers cannot be substituted")
                        }
                        if (!priorActiveUse(scope, call, t)) {
                            if(target) return super.visitMethodInvocation(t,u)
                            hold("Exact dispenser class initialization must already dominate the call in the same block")
                        }
                        val arg=t.arguments.single()
                        val path=TreePath(call,arg)
                        val operand=if(target) {
                            val mask=arg as? BinaryTree
                            val left=mask?.leftOperand as? ParenthesizedTree
                            if(mask?.kind!=Tree.Kind.AND || left==null || (mask.rightOperand as? LiteralTree)?.value!=7)
                                return super.visitMethodInvocation(t,u)
                            TreePath(TreePath(path,left),left.expression)
                        } else path
                        if(trees.getTypeMirror(operand)?.kind!=TypeKind.INT)
                            hold("Expected an exact int without overload-changing conversions")
                        if(start(t)<0 || end(t)>s.length || end(t)<=start(t) || start(operand.leaf)<start(t) ||
                            end(operand.leaf)>end(t) || end(operand.leaf)<=start(operand.leaf))
                            hold("No exact source span for native dispenser role")
                        result+=Site(start(t),end(t),unit.lineMap.getLineNumber(start(t).toLong()).toInt(),
                            s.substring(start(operand.leaf),end(operand.leaf)))
                    }
                    super.visitMethodInvocation(t,u)
                }
            }.scan(unit,null)
            result
        }
    }
}
