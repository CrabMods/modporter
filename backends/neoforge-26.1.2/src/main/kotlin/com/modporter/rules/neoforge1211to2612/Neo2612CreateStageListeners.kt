package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt

/** Bind the two Create AFTER_PARTICLES subscribers and its opt-in transparency warning. */
internal class Neo2612CreateStageListeners(private val enabled: Boolean) {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val owner = unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null)
        return when (owner) {
            "com.simibubi.create.foundation.events.ClientEvents",
            "com.simibubi.create.content.equipment.symmetryWand.SymmetryHandler" -> planStage(unit)
            "com.simibubi.create.CreateClient" -> planWarning(unit)
            else -> emptyList()
        }
    }

    private fun planStage(unit: CompilationUnit): List<() -> Unit> {
        val method = unit.findAll(MethodDeclaration::class.java).single { it.nameAsString == "onRenderWorld" }
        val event = method.parameters.single()
        val guard = method.body.orElseThrow().statements.first().asIfStmt()
        require(event.type.resolve().describe() == EVENT && guard.elseStmt.isEmpty && guard.thenStmt is ReturnStmt &&
            guard.condition.toString() == "${event.nameAsString}.getStage() != Stage.AFTER_PARTICLES") {
            "Create's world render callback no longer selects only AFTER_PARTICLES"
        }
        val stageImport = unit.imports.single { it.nameAsString == "$EVENT.Stage" && !it.isStatic }
        return listOf({
            // A specialized render rule can already own the stage and its drawing operations.
            if (guard.parentNode.isPresent) {
                event.setType("RenderLevelStageEvent.AfterTranslucentParticles")
                check(guard.remove())
                stageImport.remove()
            }
        })
    }

    private fun planWarning(unit: CompilationUnit): List<() -> Unit> {
        val owner = unit.primaryType.orElseThrow().asClassOrInterfaceDeclaration()
        val warning = owner.getMethodsByName("checkGraphicsFanciness").single()
        val guard = warning.findAll(IfStmt::class.java).single {
            it.condition.toString() == "mc.options.graphicsMode().get() != GraphicsStatus.FABULOUS"
        }
        val graphics = unit.imports.single { it.nameAsString == "net.minecraft.client.GraphicsStatus" }
        // The dedicated 26.1.2 boolean is the saved option. Per-frame transparency also depends on camera mode.
        return listOf({
            guard.setCondition(StaticJavaParser.parseExpression("!mc.options.improvedTransparency().get()"))
            graphics.remove()
        })
    }

    private companion object {
        const val EVENT = "net.neoforged.neoforge.client.event.RenderLevelStageEvent"
    }
}
