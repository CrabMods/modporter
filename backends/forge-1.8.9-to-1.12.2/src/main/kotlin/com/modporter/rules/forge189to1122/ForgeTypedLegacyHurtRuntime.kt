package com.modporter.rules.forge189to1122

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.dependencies.PinnedPortCandidate
import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.util.Collections
import java.util.IdentityHashMap
import javax.lang.model.element.*
import javax.lang.model.type.TypeKind
import java.nio.file.Path

/** Do not widen direct legacy field access into an overridable getter or setter. */
internal object ForgeTypedLegacyHurtRuntime {
    const val profile="forge1122-typed-shared-legacy-hurt-v1"
    const val abi="forge1122-legacy-hurt-amount/1"
    const val stock="net.minecraftforge.event.entity.living.LivingHurtEvent"
    const val runtime="com.modporter.runtime.forge1122.legacy.LegacyHurtAmount"
    private const val field="ammount"
    private val planner=ForgeTypedRegistryFieldPlanner(TypedRegistryFieldSchema(stock,"",emptyList()))

    fun plan(sources: Map<Path,String>, inputPath: Path, artifact: PinnedPortCandidate,
             capability: ForgeTypedLegacyNbtRuntime.Capability = ForgeTypedLegacyNbtRuntime.Capability.HURT): ForgeTypedLegacyNbtRuntime.Planned {
        require(capability==ForgeTypedLegacyNbtRuntime.Capability.HURT || capability==ForgeTypedLegacyNbtRuntime.Capability.HURT_ON_V18)
        val inputs=ForgeTypedLegacyNbtRuntime.Inputs(inputPath.toAbsolutePath().normalize(),capability)
        inputs.verify()
        val edits=planner.analyze(sources,listOf(inputs.old),"old") { graph ->
            graph.associate { s -> s.file to inspect(s,sources.getValue(s.file)) }
        }.filterValues { it.isNotEmpty() }
        return ForgeTypedLegacyNbtRuntime.Planned(edits,inputs,artifact,capability)
    }

    internal fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope,text: String): List<ForgeTypedLegacyNbtRuntime.Edit> = with(scope) {
        require("\\u" !in text) { "Unicode escape outside exact legacy hurt slot scope" }
        val edits=mutableListOf<ForgeTypedLegacyNbtRuntime.Edit>()
        val written=Collections.newSetFromMap(IdentityHashMap<Tree,Boolean>())
        fun start(t: Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
        fun end(t: Tree)=trees.sourcePositions.getEndPosition(unit,t).toInt()
        fun line(t: Tree)=unit.lineMap.getLineNumber(start(t).toLong()).toInt()
        fun hold(t: Tree,why: String): Nothing=throw ForgeTypedRegistryFieldPlanner.HeldField(file,line(t),why)
        fun legacy(p0: TreePath): Boolean {
            var p=p0
            while(p.leaf is ParenthesizedTree) p=TreePath(p,(p.leaf as ParenthesizedTree).expression)
            val e=trees.getElement(p) as? VariableElement ?: return false
            val d=e.enclosingElement as? TypeElement ?: return false
            return e.kind==ElementKind.FIELD && e.simpleName.contentEquals(field) && e.asType().kind==TypeKind.FLOAT &&
                e.modifiers==setOf(Modifier.PUBLIC) && d.qualifiedName.contentEquals(stock) && trees.getPath(d)==null
        }
        fun receive(t: MemberSelectTree): String {
            val outer=start(t)
            val a=start(t.expression)
            val b=end(t.expression)
            val e=end(t)
            if(outer!=a || a<0 || b !in (a+1)..text.length || e !in (b+1)..text.length || text.substring(b,e)!=".$field" ||
                t.expression.toString()=="super" || t.expression.toString().endsWith(".super"))
                hold(t,"Cannot preserve exact legacy hurt field receiver source")
            return text.substring(a,b)
        }
        fun record(t: Tree, a: Int, b: Int, after: String, match: Boolean=true) {
            if(a<0 || b !in a..text.length) hold(t,"No exact legacy hurt source interval")
            edits+=ForgeTypedLegacyNbtRuntime.Edit(a,Change(file,line(t),
                "Preserve the exact native legacy hurt float slot without virtual getter or setter",
                text.substring(a,b),after,Confidence.HIGH,profile),match)
        }
        object : TreePathScanner<Unit,Unit>() {
            override fun visitAssignment(t: AssignmentTree,u: Unit?) {
                val p=currentPath
                if(legacy(TreePath(p,t.variable))) {
                    val lhs=t.variable as? MemberSelectTree ?: hold(t,"Legacy hurt writes require an explicit native event receiver")
                    val beginRhs=start(t.expression)
                    val finishRhs=end(t.expression)
                    val receiver=receive(lhs)
                    if(trees.getTypeMirror(TreePath(p,t.expression)).kind!=TypeKind.FLOAT ||
                        beginRhs !in (end(lhs)+1)..text.length ||
                        !Regex("[ \\t\\r\\n]*=[ \\t\\r\\n]*").matches(text.substring(end(lhs),beginRhs)) ||
                        finishRhs !in (beginRhs+1)..text.length)
                        hold(t,"Only simple legacy hurt assignment with an exact already-float RHS is qualified")
                    written.add(lhs)
                    record(t,start(lhs),beginRhs,"$runtime.assign(\"$abi\", $receiver, ")
                    record(t,finishRhs,finishRhs,")",false)
                }
                super.visitAssignment(t,u)
            }
            override fun visitCompoundAssignment(t: CompoundAssignmentTree,u: Unit?) {
                if(legacy(TreePath(currentPath,t.variable)))
                    hold(t,"Legacy hurt compound writes are not simple assignment; preserve original until proved")
                super.visitCompoundAssignment(t,u)
            }
            override fun visitUnary(t: UnaryTree,u: Unit?) {
                if(t.kind in setOf(Tree.Kind.PREFIX_INCREMENT,Tree.Kind.PREFIX_DECREMENT,
                        Tree.Kind.POSTFIX_INCREMENT,Tree.Kind.POSTFIX_DECREMENT) && legacy(TreePath(currentPath,t.expression)))
                    hold(t,"Legacy hurt increment/decrement is not a qualified field read or write")
                super.visitUnary(t,u)
            }
            override fun visitIdentifier(t: IdentifierTree,u: Unit?) {
                if(legacy(currentPath)) hold(t,"Legacy hurt fields require an explicit native event receiver")
                super.visitIdentifier(t,u)
            }
            override fun visitMemberSelect(t: MemberSelectTree,u: Unit?) {
                if(t !in written && legacy(currentPath)) {
                    val r=receive(t)
                    record(t,start(t),end(t),"$runtime.read(\"$abi\", $r)")
                }
                super.visitMemberSelect(t,u)
            }
        }.scan(unit,null)
        return edits
    }
}
