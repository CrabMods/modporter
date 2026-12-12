package com.modporter.rules.forge1165to1182

import com.modporter.core.pipeline.RuleExecution
import com.sun.source.tree.CompilationUnitTree
import com.sun.source.util.JavacTask
import com.sun.source.util.Trees
import java.nio.file.Path

/** A single owner-preserving transaction for events whose payload depends on the current logical side. */
internal class Forge1165FmlLifecyclePass(marker: Path) : Forge1165FmlOwnerPass(
    marker, profile, 2, "Forge typed FML event and side contracts",
    "The full FML cohort must satisfy both side-predicate and mod-event ownership contracts",
    "Rebind FML stock event markers and side predicates together without changing dispatch or read order",
) {
    private val events = Forge1165ModBusEventPass(marker)
    private val predicates = Forge1165EffectiveSidePass(marker)

    override fun openInputs(source: List<Path>, target: List<Path>) =
        Forge1165TranslatableConstructorPass.openNativeModBusComponents(source[0], target[0], source[1], target[1])

    override fun binder(
        task: JavacTask, trees: Trees, old: Boolean, execution: RuleExecution, ruleId: String,
    ): (Snapshot, CompilationUnitTree) -> Row =
        combine(listOf(events, predicates), task, trees, old, execution, ruleId)

    companion object {
        const val profile = "forge-native-java-fml-lifecycle-v1"
    }
}
