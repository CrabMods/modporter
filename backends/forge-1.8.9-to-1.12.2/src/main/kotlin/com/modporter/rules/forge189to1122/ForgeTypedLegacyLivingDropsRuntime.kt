package com.modporter.rules.forge189to1122

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.dependencies.PinnedPortCandidate
import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType

/** Preserves the non-virtual identity of the mutable native drops list. */
internal object ForgeTypedLegacyLivingDropsRuntime {
    const val profile = "forge1122-typed-shared-legacy-living-drops-v1"
    const val abi = "forge1122-legacy-living-drops-slot/1"
    const val stock = "net.minecraftforge.event.entity.living.LivingDropsEvent"
    const val runtime = "com.modporter.runtime.forge1122.legacy.LegacyLivingDropsSlot"
    const val item = "net.minecraft.entity.item.EntityItem"
    const val listType = "java.util.List<$item>"
    private val planner = ForgeTypedRegistryFieldPlanner(TypedRegistryFieldSchema(stock,"",emptyList()))

    fun plan(sources: Map<Path,String>, path: Path, pin: PinnedPortCandidate): ForgeTypedLegacyNbtRuntime.Planned {
        val capability = ForgeTypedLegacyNbtRuntime.Capability.LIVING_DROPS
        val inputs = ForgeTypedLegacyNbtRuntime.Inputs(path.toAbsolutePath().normalize(),capability)
        inputs.verify()
        val edits = planner.analyze(sources,listOf(inputs.old),"old") { graph ->
            graph.associate { it.file to inspect(it,sources.getValue(it.file)) }
        }.filterValues { it.isNotEmpty() }
        return ForgeTypedLegacyNbtRuntime.Planned(edits,inputs,pin,capability)
    }

    internal fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope, source: String): List<ForgeTypedLegacyNbtRuntime.Edit> = with(scope) {
        require("\\u" !in source) { "Unicode escapes are outside the exact legacy living drops source profile" }
        val edits = mutableListOf<ForgeTypedLegacyNbtRuntime.Edit>()
        fun pos(t: Tree) = trees.sourcePositions.getStartPosition(unit,t).toInt()
        fun end(t: Tree) = trees.sourcePositions.getEndPosition(unit,t).toInt()
        fun line(t: Tree) = unit.lineMap.getLineNumber(pos(t).toLong()).toInt()
        fun stockType(e: Element?,name: String) =
            e is TypeElement && e.qualifiedName.contentEquals(name) && trees.getPath(e) == null
        fun nativeSlot(path: TreePath): Pair<String,String>? {
            val value = trees.getElement(path) as? VariableElement ?: return null
            if (value.kind != ElementKind.FIELD || value.modifiers != setOf(Modifier.PUBLIC,Modifier.FINAL))
                return null
            if (!stockType(value.enclosingElement,stock)) return null
            val selected = value.asType() as? DeclaredType ?: return null
            val element = selected.typeArguments.singleOrNull() as? DeclaredType ?: return null
            return if (value.simpleName.contentEquals("drops") && stockType(selected.asElement(),"java.util.List") &&
                stockType(element.asElement(),item)) "drops" to "read" else null
        }
        fun hold(t: Tree, message: String): Nothing =
            throw ForgeTypedRegistryFieldPlanner.HeldField(file,line(t),message)
        object : TreePathScanner<Unit,Unit>() {
            override fun visitIdentifier(t: IdentifierTree,u: Unit?) {
                if (nativeSlot(currentPath) != null)
                    hold(t,"Native living drops slot use without an explicit receiver is outside the proved shape")
                super.visitIdentifier(t,u)
            }

            override fun visitMemberSelect(t: MemberSelectTree,u: Unit?) {
                val slot = nativeSlot(currentPath)
                if (slot != null) {
                    val receiverType = trees.getTypeMirror(TreePath(currentPath,t.expression)) as? DeclaredType
                    if (!stockType(receiverType?.asElement(),stock))
                        hold(t,"The legacy drops slot requires the exact native LivingDropsEvent receiver type")
                    val a=pos(t); val b=end(t.expression); val c=end(t)
                    if (a<0 || a!=pos(t.expression) || b !in (a+1)..source.length ||
                        c !in (b+1)..source.length || source.substring(b,c)!=".${slot.first}" ||
                        t.expression.toString()=="super" || t.expression.toString().endsWith(".super"))
                        hold(t,"Cannot preserve the exact living drops receiver and field order")
                    val receiver=source.substring(a,b)
                    edits+=ForgeTypedLegacyNbtRuntime.Edit(a,Change(file,line(t),
                        "Read the exact native living drops slot exactly once without virtual dispatch",
                        source.substring(a,c),"$runtime.${slot.second}(\"$abi\", $receiver)",Confidence.HIGH,profile))
                }
                super.visitMemberSelect(t,u)
            }
        }.scan(unit,null)
        val sorted = edits.sortedBy(ForgeTypedLegacyNbtRuntime.Edit::offset)
        require(sorted.zipWithNext().none { (a,b) -> a.offset+a.change.before.length>b.offset }) {
            "Overlapping old living drops uses cannot be migrated without reordering evaluation"
        }
        sorted
    }
}
