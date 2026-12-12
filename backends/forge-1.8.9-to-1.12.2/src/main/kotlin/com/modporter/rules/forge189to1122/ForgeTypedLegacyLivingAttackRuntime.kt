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
import javax.lang.model.type.TypeKind

/** Reads the native DamageSource and immutable primitive attack amount without invoking new virtual getters. */
internal object ForgeTypedLegacyLivingAttackRuntime {
    const val profile = "forge1122-typed-shared-legacy-living-attack-v1"
    const val onV112Profile = "forge1122-typed-shared-legacy-living-attack-on-v112-v1"
    const val abi = "forge1122-legacy-living-attack-slots/1"
    const val stock = "net.minecraftforge.event.entity.living.LivingAttackEvent"
    const val runtime = "com.modporter.runtime.forge1122.legacy.LegacyLivingAttackSlots"
    const val damageSource = "net.minecraft.util.DamageSource"
    private val planner = ForgeTypedRegistryFieldPlanner(TypedRegistryFieldSchema(stock,"",emptyList()))

    fun plan(sources: Map<Path,String>, path: Path, pin: PinnedPortCandidate,
        capability: ForgeTypedLegacyNbtRuntime.Capability = ForgeTypedLegacyNbtRuntime.Capability.LIVING_ATTACK): ForgeTypedLegacyNbtRuntime.Planned {
        require(capability == ForgeTypedLegacyNbtRuntime.Capability.LIVING_ATTACK ||
            capability == ForgeTypedLegacyNbtRuntime.Capability.LIVING_ATTACK_ON_V112)
        val inputs = ForgeTypedLegacyNbtRuntime.Inputs(path.toAbsolutePath().normalize(),capability)
        inputs.verify()
        val edits = planner.analyze(sources,listOf(inputs.old),"old") { graph ->
            graph.associate { it.file to inspect(it,sources.getValue(it.file),capability.selector) }
        }.filterValues { it.isNotEmpty() }
        return ForgeTypedLegacyNbtRuntime.Planned(edits,inputs,pin,capability)
    }

    internal fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope, source: String, selectedProfile: String): List<ForgeTypedLegacyNbtRuntime.Edit> = with(scope) {
        require("\\u" !in source) { "Unicode escapes are outside the exact legacy living attack source profile" }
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
            val selected = (value.asType() as? DeclaredType)?.asElement()
            return when {
                value.simpleName.contentEquals("source") && stockType(selected,damageSource) ->
                    "source" to "source"
                value.simpleName.contentEquals("ammount") && value.asType().kind == TypeKind.FLOAT ->
                    "ammount" to "amount"
                else -> null
            }
        }
        fun hold(t: Tree, message: String): Nothing =
            throw ForgeTypedRegistryFieldPlanner.HeldField(file,line(t),message)
        object : TreePathScanner<Unit,Unit>() {
            override fun visitIdentifier(t: IdentifierTree,u: Unit?) {
                if (nativeSlot(currentPath) != null)
                    hold(t,"Native living attack slot use without an explicit receiver is outside the proved shape")
                super.visitIdentifier(t,u)
            }

            override fun visitMemberSelect(t: MemberSelectTree,u: Unit?) {
                val slot = nativeSlot(currentPath)
                if (slot != null) {
                    val receiverType = trees.getTypeMirror(TreePath(currentPath,t.expression)) as? DeclaredType
                    if (!stockType(receiverType?.asElement(),stock))
                        hold(t,"Both legacy attack slots require the exact native LivingAttackEvent receiver type")
                    val a=pos(t); val b=end(t.expression); val c=end(t)
                    if (a<0 || a!=pos(t.expression) || b !in (a+1)..source.length ||
                        c !in (b+1)..source.length || source.substring(b,c)!=".${slot.first}" ||
                        t.expression.toString()=="super" || t.expression.toString().endsWith(".super"))
                        hold(t,"Cannot preserve the exact living attack receiver and field order")
                    val receiver=source.substring(a,b)
                    edits+=ForgeTypedLegacyNbtRuntime.Edit(a,Change(file,line(t),
                        "Read the exact native living attack slot exactly once without virtual dispatch",
                        source.substring(a,c),"$runtime.${slot.second}(\"$abi\", $receiver)",Confidence.HIGH,selectedProfile))
                }
                super.visitMemberSelect(t,u)
            }
        }.scan(unit,null)
        val sorted = edits.sortedBy(ForgeTypedLegacyNbtRuntime.Edit::offset)
        require(sorted.zipWithNext().none { (a,b) -> a.offset+a.change.before.length>b.offset }) {
            "Overlapping old living attack uses cannot be migrated without reordering evaluation"
        }
        sorted
    }
}
