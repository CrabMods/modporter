package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.resolution.TypeSolver
import com.modporter.core.pipeline.ReportNote
import com.modporter.platforms.neoforge.ResolvedSourceModule
import java.nio.file.Path

/**
 * The GUI family of the API pass: HUD layers ([Neo2612GuiLayers]), the GUI pose and item decorators ([Neo2612GuiPose]),
 * and screen/widget members whose 26.1.2 shape changed ([Neo2612GuiScreens]). Every refusal of a unit is reported
 * together, each naming its file line and the 1.21.1 behaviour that is not proven.
 */
class Neo2612GuiContracts(project: Path, types: TypeSolver, mixins: Neo2612GeneratedMixins, targetPonderPinned: Boolean = false,
                          sourceModules: () -> List<ResolvedSourceModule> = { emptyList() },
                          targetFtbPinned: Boolean = false,
                          units: List<CompilationUnit> = emptyList(),
                          fileOf: (CompilationUnit) -> String) {
    private val layers = Neo2612GuiLayers(types, fileOf)
    private val pose = Neo2612GuiPose(project, types, units, fileOf)
    private val signs = Neo2612SignEditors(project)
    private val blockAnimations = Neo2612GuiBlockAnimations(project, fileOf)
    private val simi = Neo2612LegacySimiScreens(project, targetPonderPinned)
    private val tooltips = Neo2612LegacyTooltips(project, targetPonderPinned)
    private val toolSelection = Neo2612LegacyToolSelection(targetPonderPinned)
    private val trainHud = Neo2612LegacyTrainHud(project, sourceModules, targetPonderPinned, mixins)
    private val trainMap = Neo2612FtbMapOverlay(project, targetPonderPinned, targetFtbPinned)
    private val screens = Neo2612GuiScreens(project, types, mixins, fileOf) { call ->
        blockAnimations.ownsBufferSource(call) || trainMap.ownsBufferSource(call)
    }
    private val schedule = Neo2612LegacySchedule(targetPonderPinned)
    private val cannonDecorator = Neo2612LegacyCannonDecorator(project, mixins, units)
    private val wrenchMenu = Neo2612LegacyWrenchMenu(project, targetPonderPinned, mixins)

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val failures = mutableListOf<String>()
        val guiPose: (CompilationUnit) -> List<() -> Unit> = { candidate ->
            signs.plan(candidate, pose::plan) ?: trainMap.plan(candidate) ?: trainHud.plan(candidate) ?: toolSelection.plan(candidate)
                ?: tooltips.plan(candidate) ?: blockAnimations.plan(candidate) ?: cannonDecorator.plan(candidate)
                ?: wrenchMenu.plan(candidate) ?: schedule.plan(candidate, pose::plan)
        }
        for (family in listOf<(CompilationUnit) -> List<() -> Unit>>(layers::plan, guiPose, toolSelection::planValueSettings, screens::plan, simi::plan)) {
            try { actions += family(unit) } catch (failure: IllegalArgumentException) { failures += failure.message.orEmpty() }
        }
        require(failures.isEmpty()) { "GUI contracts: ${failures.joinToString("; ")}" }
        return actions
    }

    internal fun ownsFluidBox(call: MethodCallExpr): Boolean = blockAnimations.ownsFluidBox(call)

    internal fun claimedDispatcherCalls(): Set<MethodCallExpr> = pose.claimedDispatcherCalls

    internal fun ownsInventoryCall(call: MethodCallExpr): Boolean = pose.ownsInventoryCall(call)

    internal fun markQuadsUsed() { pose.markQuadsUsed() }

    fun generated(): Map<Path, String> = screens.generated() + blockAnimations.generated() + pose.generated() + simi.generated() +
        tooltips.generated() + trainMap.generated() + wrenchMenu.generated() + signs.generated()

    fun notes(): List<ReportNote> = layers.notes + pose.notes + screens.notes + blockAnimations.notes

    companion object {
        /** Source APIs this family migrates, for the per-file symbol gate. */
        val names = Neo2612GuiLayers.names + Neo2612GuiPose.names + Neo2612GuiScreens.names
    }
}
