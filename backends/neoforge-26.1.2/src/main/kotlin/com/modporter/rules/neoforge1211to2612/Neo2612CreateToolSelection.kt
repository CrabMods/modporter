package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import java.nio.file.Path

/** Carry the schematic tray and value settings cursor texture modulation into the target GUI extractor. */
internal class Neo2612CreateToolSelection(private val project: Path, private val targetPonderPinned: Boolean) {
    private val snapshot = Neo2612CreateSourceSnapshot()

    fun plan(unit: CompilationUnit): List<() -> Unit>? {
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        val name = owner.fullyQualifiedName.orElse(null)
        if (name !in setOf(TRAY, ICONS) || !targetPonderPinned || !snapshot.matches(project)) return null
        return listOf(if (name == TRAY) tray(unit, owner) else icons(unit, owner))
    }

    private fun statement(call: MethodCallExpr) = call.parentNode.orElseThrow() as ExpressionStmt

    fun planValueSettings(unit: CompilationUnit): List<() -> Unit> {
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        if (owner.fullyQualifiedName.orElse(null) != VALUE_SETTINGS || !targetPonderPinned || !snapshot.matches(project)) return emptyList()
        val calls = owner.getMethodsByName("renderWindow").single().findAll(MethodCallExpr::class.java)
        val draw = calls.single { it.nameAsString == "render" && it.scope.orElse(null)?.toString() == "cursorIcon" }
        val drawStatement = statement(draw)
        val block = drawStatement.parentNode.orElseThrow() as BlockStmt
        val index = block.statements.indexOf(drawStatement)
        val tint = block.statements[index - 1]
        val reset = block.statements[index + 1]
        require(tint.toString() == "RenderSystem.setShaderColor(0.265625f, 0.125f, 0, 1);" &&
            reset.toString() == "RenderSystem.setShaderColor(1, 1, 1, 1);" &&
            draw.arguments.map(Any::toString) == listOf("graphics", "cursorX + 1", "cursorY - 1"))
        return listOf({
            drawStatement.setExpression(StaticJavaParser.parseExpression("""
                modporter${'$'}renderTintedIcon(cursorIcon, graphics, cursorX + 1, cursorY - 1,
                    net.minecraft.util.ARGB.colorFromFloat(1, 0.265625f, 0.125f, 0))
            """.trimIndent()))
            check(tint.remove())
            reset.remove() // The shared GUI text rule can already remove this opaque-white reset.
            unit.imports.removeIf { it.nameAsString == "com.mojang.blaze3d.systems.RenderSystem" }
            addTintedIcon(owner)
        })
    }

    private fun tray(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
        val method = owner.getMethodsByName("draw").single()
        val body = method.body.orElseThrow()
        val pose = body.findAll(VariableDeclarator::class.java).single { it.nameAsString == "matrixStack" }
        require(pose.initializer.orElseThrow().toString() == "graphics.pose()")
        val calls = body.findAll(MethodCallExpr::class.java)
        val moves = calls.filter { it.scope.orElse(null)?.toString() == "matrixStack" }
        val shifts = moves.filter { it.nameAsString == "translate" }
        require(shifts.map { it.arguments.map(Any::toString) } ==
            listOf(listOf("0", "-yOffset", "focused ? 100 : 0"), listOf("0", "-10", "0")))
        val textures = calls.filter { it.nameAsString == "blit" }
        val icons = calls.filter { it.nameAsString == "render" && it.scope.orElse(null)?.toString()?.endsWith(".getIcon()") == true }
        require(textures.size == 2 && textures.all { it.arguments.size == 9 } && icons.size == 2 && icons.all { it.arguments.size == 3 })
        val tintDraws = textures + icons
        val coloredDraws = tintDraws.map { draw ->
            val drawStatement = statement(draw)
            val ownerBlock = drawStatement.parentNode.orElseThrow() as BlockStmt
            val prior = ownerBlock.statements[ownerBlock.statements.indexOf(drawStatement) - 1].asExpressionStmt().expression.asMethodCallExpr()
            require(prior.scope.orElse(null)?.toString() == "RenderSystem" && prior.nameAsString == "setShaderColor" && prior.arguments.size == 4)
            draw to prior.arguments.map(Any::toString)
        }
        val init = calls.single { it.nameAsString == "init" }
        require(init.arguments.size == 3 && init.getArgument(0).toString() == "minecraft")
        val minecraftAssignment = owner.constructors.single().body.statements.single { it.toString() == "this.minecraft = Minecraft.getInstance();" }
        val states = calls.filter { it.scope.orElse(null)?.toString() == "RenderSystem" }
        require(states.all { it.nameAsString in setOf("setShaderColor", "enableBlend", "disableBlend") })
        val gl = states.map(::statement)
        return {
            check(minecraftAssignment.remove()) // Screen's target constructor initializes its final Minecraft field.
            init.arguments.removeAt(0)
            pose.setType("org.joml.Matrix3x2fStack")
            for (move in moves) when (move.nameAsString) {
                "pushPose" -> move.setName("pushMatrix")
                "popPose" -> move.setName("popMatrix")
                "translate" -> move.arguments.removeLast()
            }
            // A focused tray used a raised z across all of its elements. It now has its own GUI stratum.
            val shift = statement(shifts.first())
            body.addStatement(body.statements.indexOf(shift), StaticJavaParser.parseStatement("if (focused) graphics.nextStratum();"))
            for ((draw, color) in coloredDraws) {
                val (red, green, blue, alpha) = color
                val tint = "net.minecraft.util.ARGB.colorFromFloat($alpha, $red, $green, $blue)"
                if (draw.nameAsString == "blit") {
                    // The shared blit rule normally added this pipeline already.
                    if (draw.arguments.size == 9) draw.arguments.addFirst(StaticJavaParser.parseExpression(PIPELINE))
                    check(draw.arguments.size == 10 && draw.getArgument(0).toString() == PIPELINE)
                    draw.addArgument(tint)
                } else {
                    val icon = draw.scope.orElseThrow()
                    val args = draw.arguments.joinToString(", ")
                    statement(draw).setExpression(StaticJavaParser.parseExpression("modporter\$renderTintedIcon($icon, $args, $tint)"))
                }
            }
            // GuiText handles some opaque-white resets independently. Those statements may already be detached.
            gl.forEach { it.remove() }
            addTintedIcon(owner)
            unit.imports.removeIf { it.nameAsString in UNUSED_TRAY_IMPORTS }
        }
    }

    private fun addTintedIcon(owner: ClassOrInterfaceDeclaration) {
        owner.addMember(StaticJavaParser.parseBodyDeclaration("""
            private static void modporter${'$'}renderTintedIcon(com.simibubi.create.foundation.gui.AllIcons icon,
                    net.minecraft.client.gui.GuiGraphicsExtractor graphics, int x, int y, int tint) {
                graphics.blit($PIPELINE, com.simibubi.create.foundation.gui.AllIcons.ICON_ATLAS, x, y,
                    icon.modporter${'$'}atlasX(), icon.modporter${'$'}atlasY(), 16, 16,
                    com.simibubi.create.foundation.gui.AllIcons.ICON_ATLAS_SIZE,
                    com.simibubi.create.foundation.gui.AllIcons.ICON_ATLAS_SIZE, tint);
            }
        """.trimIndent()))
    }

    private fun icons(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
        val gui = owner.getMethodsByName("render").single { it.parameters.size == 3 && it.getParameter(0).typeAsString == "GuiGraphics" }
        val blit = gui.body.orElseThrow().statements.single().asExpressionStmt().expression.asMethodCallExpr()
        require(blit.nameAsString == "blit" && blit.arguments.map(Any::toString) ==
            listOf("ICON_ATLAS", "x", "y", "0", "iconX", "iconY", "16", "16", "256", "256"))
        return {
            // The shared icon table stays common. Only the client screen needs the new render call.
            owner.addMember(StaticJavaParser.parseBodyDeclaration("public int modporter\$atlasX() { return iconX; }"))
            owner.addMember(StaticJavaParser.parseBodyDeclaration("public int modporter\$atlasY() { return iconY; }"))
            for (imported in unit.imports.filter { it.nameAsString in MOVED_ICON_ELEMENTS }) {
                imported.setName(imported.nameAsString.replace("catnip.gui.element.", "catnip.api.client.gui.element."))
            }
        }
    }

    private companion object {
        const val TRAY = "com.simibubi.create.content.schematics.client.ToolSelectionScreen"
        const val ICONS = "com.simibubi.create.foundation.gui.AllIcons"
        const val VALUE_SETTINGS = "com.simibubi.create.foundation.blockEntity.behaviour.ValueSettingsScreen"
        const val PIPELINE = "net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED"
        val UNUSED_TRAY_IMPORTS = setOf("com.mojang.blaze3d.vertex.PoseStack", "com.mojang.blaze3d.systems.RenderSystem",
            "net.minecraft.client.Minecraft")
        val MOVED_ICON_ELEMENTS = setOf("net.createmod.catnip.gui.element.ScreenElement", "net.createmod.catnip.gui.element.DelegatedStencilElement")
    }
}
