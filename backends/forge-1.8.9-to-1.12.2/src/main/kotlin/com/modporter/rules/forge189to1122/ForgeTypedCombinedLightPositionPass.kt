package com.modporter.rules.forge189to1122

import com.sun.source.tree.MethodInvocationTree
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.type.TypeKind

/** The old public virtual slot is not inherited by the target JVM. Do not rewrite its callers. */
internal class ForgeTypedCombinedLightPositionPass(inputs: Path) : ForgeTypedRegistryFieldPass(
    inputs, TypedRegistryFieldSchema(world, "combined light position", emptyList()), profile,
    "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1",
    explicitPlanner = ::inspect
) {
    override val name = "Forge combined-light virtual receiver ABI hold (opt-in)"

    companion object {
        const val profile = "forge1122-typed-stock-combined-light-position-v1"
        private const val world = "net.minecraft.world.World"

        @Suppress("UNUSED_PARAMETER")
        private fun inspect(
            planner: ForgeTypedRegistryFieldPlanner,
            sources: Map<Path, String>,
            old: Path,
            target: Path,
            writing: Boolean
        ): List<ForgeTypedRegistryFieldPlanner.Prepared> {
            try {
                planner.analyze(sources, listOf(old), "old") { graph ->
                    for (scope in graph) with(scope) {
                        object : TreePathScanner<Unit, Unit>() {
                            override fun visitMethodInvocation(tree: MethodInvocationTree, unused: Unit?) {
                                val method = trees.getElement(currentPath) as? ExecutableElement
                                val owner = method?.enclosingElement as? TypeElement
                                if (owner != null && owner.qualifiedName.contentEquals(world) &&
                                    trees.getPath(owner) == null &&
                                    method.simpleName.contentEquals("getCombinedLight") &&
                                    method.modifiers == setOf(Modifier.PUBLIC) &&
                                    method.parameters.map { it.asType().toString() } ==
                                        listOf("net.minecraft.util.BlockPos", "int") &&
                                    method.returnType.kind == TypeKind.INT) {
                                    val offset = trees.sourcePositions.getStartPosition(unit, tree)
                                    throw ForgeTypedRegistryFieldPlanner.HeldField(file,
                                        unit.lineMap.getLineNumber(offset).toInt(),
                                        "The BlockPos parameter moved to a different JVM descriptor; " +
                                            "an external override of the old World.getCombinedLight slot can be lost. " +
                                            "No unchanged runtime receiver or descendant closure is proven.")
                                }
                                super.visitMethodInvocation(tree, unused)
                            }
                        }.scan(unit, null)
                    }
                }
            } catch (failure: ForgeTypedRegistryFieldPlanner.AttributionFailure) {
                // Already-target source stays unchanged, but an unresolved source cohort still fails closed.
                try { planner.analyze(sources, listOf(target), "target") {} }
                catch (_: ForgeTypedRegistryFieldPlanner.AttributionFailure) { throw failure }
            }
            return emptyList()
        }
    }
}
