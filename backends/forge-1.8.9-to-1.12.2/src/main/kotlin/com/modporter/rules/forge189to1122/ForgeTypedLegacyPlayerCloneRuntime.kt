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

/** Reads both declared source and replacement roles in one exact Forge PlayerEvent.Clone cohort. */
internal object ForgeTypedLegacyPlayerCloneRuntime {
    const val profile = "forge1122-typed-shared-legacy-player-clone-v1"
    const val coinstallProfile = "forge1122-typed-shared-legacy-player-clone-on-v111-v1"
    const val onV112Profile = "forge1122-typed-shared-legacy-player-clone-on-v112-v1"
    const val abi = "forge1122-legacy-player-clone-slot/1"
    const val stock = "net.minecraftforge.event.entity.player.PlayerEvent"
    const val clone = "$stock.Clone"
    const val runtime = "com.modporter.runtime.forge1122.legacy.LegacyPlayerCloneSlot"
    const val player = "net.minecraft.entity.player.EntityPlayer"
    private val planner = ForgeTypedRegistryFieldPlanner(TypedRegistryFieldSchema(stock,"",emptyList()))

    fun plan(sources: Map<Path,String>, path: Path, pin: PinnedPortCandidate,
        capability: ForgeTypedLegacyNbtRuntime.Capability = ForgeTypedLegacyNbtRuntime.Capability.PLAYER_CLONE): ForgeTypedLegacyNbtRuntime.Planned {
        require(capability == ForgeTypedLegacyNbtRuntime.Capability.PLAYER_CLONE ||
            capability == ForgeTypedLegacyNbtRuntime.Capability.PLAYER_CLONE_ON_V111 ||
            capability == ForgeTypedLegacyNbtRuntime.Capability.PLAYER_CLONE_ON_V112)
        val inputs = ForgeTypedLegacyNbtRuntime.Inputs(path.toAbsolutePath().normalize(),capability)
        inputs.verify()
        val edits = planner.analyze(sources,listOf(inputs.old),"old") { graph ->
            graph.associate { it.file to inspect(it,sources.getValue(it.file),capability.selector) }
        }.filterValues { it.isNotEmpty() }
        return ForgeTypedLegacyNbtRuntime.Planned(edits,inputs,pin,capability)
    }

    internal fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope, source: String, selectedProfile: String,
                         includePlayer: Boolean = true): List<ForgeTypedLegacyNbtRuntime.Edit> = with(scope) {
        require("\\u" !in source) { "Unicode escapes are outside the exact legacy player clone source profile" }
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
            val selected = (value.asType() as? DeclaredType)?.asElement()
            if (!stockType(selected,player)) return null
            return when {
                includePlayer && value.simpleName.contentEquals("entityPlayer") && stockType(value.enclosingElement,stock) ->
                    "entityPlayer" to "player"
                value.simpleName.contentEquals("original") && stockType(value.enclosingElement,clone) ->
                    "original" to "original"
                else -> null
            }
        }
        fun hold(t: Tree, message: String): Nothing =
            throw ForgeTypedRegistryFieldPlanner.HeldField(file,line(t),message)
        object : TreePathScanner<Unit,Unit>() {
            override fun visitIdentifier(t: IdentifierTree,u: Unit?) {
                if (nativeSlot(currentPath) != null)
                    hold(t,"Native player clone slot use without an explicit receiver is outside the proved shape")
                super.visitIdentifier(t,u)
            }

            override fun visitMemberSelect(t: MemberSelectTree,u: Unit?) {
                val slot = nativeSlot(currentPath)
                if (slot != null) {
                    val receiverType = trees.getTypeMirror(TreePath(currentPath,t.expression)) as? DeclaredType
                    if (!stockType(receiverType?.asElement(),clone))
                        hold(t,"Both clone player roles require the exact native Clone receiver type")
                    val a=pos(t); val b=end(t.expression); val c=end(t)
                    if (a<0 || a!=pos(t.expression) || b !in (a+1)..source.length ||
                        c !in (b+1)..source.length || source.substring(b,c)!=".${slot.first}" ||
                        t.expression.toString()=="super" || t.expression.toString().endsWith(".super"))
                        hold(t,"Cannot preserve the exact player clone receiver and field order")
                    val receiver=source.substring(a,b)
                    edits+=ForgeTypedLegacyNbtRuntime.Edit(a,Change(file,line(t),
                        "Read the exact native player clone slot exactly once without virtual dispatch",
                        source.substring(a,c),"$runtime.${slot.second}(\"$abi\", $receiver)",Confidence.HIGH,selectedProfile))
                }
                super.visitMemberSelect(t,u)
            }
        }.scan(unit,null)
        val sorted = edits.sortedBy(ForgeTypedLegacyNbtRuntime.Edit::offset)
        require(sorted.zipWithNext().none { (a,b) -> a.offset+a.change.before.length>b.offset }) {
            "Overlapping old player clone uses cannot be migrated without reordering evaluation"
        }
        sorted
    }
}
