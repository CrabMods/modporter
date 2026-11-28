package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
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
            "com.simibubi.create.infrastructure.debugInfo.DebugInformation" -> planGraphicsReport(unit)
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

    private fun planGraphicsReport(unit: CompilationUnit): List<() -> Unit> {
        val fields = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "put" && it.arguments.size == 2 }
        fun read(label: String, body: String): MethodCallExpr = fields.single { field ->
            field.getArgument(0).let { it is StringLiteralExpr && it.asString() == label } && field.getArgument(1).toString() == body
        }
        val renderer = read("OpenGL Renderer", "GlUtil::getRenderer")
        val version = read("OpenGL Version", "GlUtil::getOpenGLVersion")
        val settings = read("Graphics Mode", "() -> Minecraft.getInstance().options.graphicsMode().get().name().toLowerCase(Locale.ROOT)")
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
    }
}
