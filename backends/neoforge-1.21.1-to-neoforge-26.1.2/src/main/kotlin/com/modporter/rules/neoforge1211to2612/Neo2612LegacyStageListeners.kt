package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt

/** Bind AFTER_PARTICLES stage subscribers, improved-transparency checks, and graphics diagnostics. */
internal class Neo2612LegacyStageListeners(
    private val enabled: Boolean = true,
    private val targetPonderPinned: Boolean = true
) {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        actions += planStage(unit)
        if (targetPonderPinned) planClientEvents(unit)?.let(actions::add)
        actions += planWarning(unit)
        actions += planGraphicsReport(unit)
        return actions
    }

    private fun planStage(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            val event = method.parameters.singleOrNull() ?: continue
            val eventType = runCatching { event.type.resolve().describe() }.getOrNull() ?: continue
            if (eventType != EVENT) continue
            val guard = method.body.orElse(null)?.statements?.firstOrNull() as? IfStmt ?: continue
            if (guard.elseStmt.isPresent || guard.thenStmt !is ReturnStmt) continue
            if (guard.condition.toString() != "${event.nameAsString}.getStage() != Stage.AFTER_PARTICLES") continue
            val stageImport = unit.imports.singleOrNull { it.nameAsString == "$EVENT.Stage" && !it.isStatic }
            actions += {
                if (guard.parentNode.isPresent) {
                    event.setType("RenderLevelStageEvent.AfterTranslucentParticles")
                    check(guard.remove())
                    if (stageImport != null && unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java)
                            .none { it.nameAsString == "Stage" }) {
                        stageImport.remove()
                    }
                }
            }
        }
        return actions
    }

    private fun planClientEvents(unit: CompilationUnit): (() -> Unit)? {
        val ponderCall = unit.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "tick" && it.arguments.isEmpty() &&
                runCatching { it.resolve().declaringType().qualifiedName }.getOrNull() == "net.createmod.ponder.foundation.PonderTooltipHandler"
        } ?: return null
        val ponderStatement = ponderCall.parentNode.orElse(null) as? ExpressionStmt ?: return null
        val cull = unit.findAll(MethodDeclaration::class.java).asSequence().flatMap { method ->
            val statements = method.body.orElse(null)?.statements ?: return@flatMap emptySequence()
            statements.asSequence().filterIndexed { index, stmt ->
                stmt.toString() == "RenderSystem.enableCull();" && index > 0 && index + 1 < statements.size &&
                    statements[index - 1].toString() == "buffer.draw();" && statements[index + 1].toString() == "ms.popPose();"
            }
        }.singleOrNull() ?: return null
        return {
            check(ponderStatement.remove())
            check(cull.remove())
            unit.imports.removeIf { it.nameAsString in REPLACED_CLIENT_IMPORTS }
        }
    }

    private fun planWarning(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (guard in unit.findAll(IfStmt::class.java)) {
            if (guard.condition.toString() != "mc.options.graphicsMode().get() != GraphicsStatus.FABULOUS") continue
            val graphics = unit.imports.singleOrNull { it.nameAsString == "net.minecraft.client.GraphicsStatus" }
            actions += {
                guard.setCondition(StaticJavaParser.parseExpression("!mc.options.improvedTransparency().get()"))
                if (graphics != null && unit.findAll(com.github.javaparser.ast.expr.NameExpr::class.java)
                        .none { it.nameAsString == "GraphicsStatus" }) {
                    graphics.remove()
                }
            }
        }
        return actions
    }

    private fun planGraphicsReport(unit: CompilationUnit): List<() -> Unit> {
        val fields = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "put" && it.arguments.size == 2 }
        fun read(label: String, body: String): MethodCallExpr? = fields.singleOrNull { field ->
            field.getArgument(0).let { it is StringLiteralExpr && it.asString() == label } && field.getArgument(1).toString() == body
        }
        val renderer = read("OpenGL Renderer", "GlUtil::getRenderer") ?: return emptyList()
        val version = read("OpenGL Version", "GlUtil::getOpenGLVersion") ?: return emptyList()
        val settings = read("Graphics Mode", "() -> Minecraft.getInstance().options.graphicsMode().get().name().toLowerCase(Locale.ROOT)")
            ?: return emptyList()
        return listOf({
            renderer.setArgument(0, StringLiteralExpr("Graphics Renderer"))
                .setArgument(1, StaticJavaParser.parseExpression("() -> com.mojang.blaze3d.systems.RenderSystem.getDevice().getRenderer()"))
            version.setArgument(0, StringLiteralExpr("Graphics Version"))
                .setArgument(1, StaticJavaParser.parseExpression("() -> com.mojang.blaze3d.systems.RenderSystem.getDevice().getVersion()"))
            settings.setArgument(0, StringLiteralExpr("Graphics Settings"))
                .setArgument(1, StaticJavaParser.parseExpression("""
                    () -> "shader transparency=" + Minecraft.getInstance().options.improvedTransparency().get()
                        + ", cutout leaves=" + Minecraft.getInstance().options.cutoutLeaves().get()
                """.trimIndent()))
            unit.imports.removeIf { it.nameAsString in setOf("com.mojang.blaze3d.platform.GlUtil", "java.util.Locale") }
        })
    }

    private companion object {
        const val EVENT = "net.neoforged.neoforge.client.event.RenderLevelStageEvent"
        val REPLACED_CLIENT_IMPORTS = setOf("com.mojang.blaze3d.systems.RenderSystem",
            "net.createmod.ponder.foundation.PonderTooltipHandler", "net.createmod.ponder.impl.client.tooltip.PonderTooltipHandler")
    }
}
