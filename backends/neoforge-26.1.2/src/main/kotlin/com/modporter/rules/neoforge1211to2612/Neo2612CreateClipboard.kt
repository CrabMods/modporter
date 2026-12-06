package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt

/** Submit the clipboard's blue, inverted text selection in the target GUI's draw order. */
internal class Neo2612CreateClipboard(private val enabled: Boolean) {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled || unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null) != OWNER) return emptyList()
        val screen = unit.primaryType.orElseThrow()
        val window = screen.getMethodsByName("renderWindow").single()
        val calls = window.findAll(MethodCallExpr::class.java)
        val highlightCall = calls.single { it.nameAsString == "renderHighlight" }
        val cursor = calls.single { it.nameAsString == "renderCursor" }
        val blend = calls.single { it.nameAsString == "enableBlend" }
        val highlight = screen.getMethodsByName("renderHighlight").single()
        val body = highlight.body.orElseThrow()
        val rectangles = body.findAll(ForEachStmt::class.java).single()
        val draw = highlightCall.parentNode.orElseThrow() as ExpressionStmt
        val surrounding = draw.parentNode.orElseThrow() as BlockStmt
        require(window.getParameter(0).type.resolve().describe() == "net.minecraft.client.gui.GuiGraphics" &&
            highlightCall.arguments.map(Any::toString) == listOf("cache.selection") &&
            highlight.parameters.single().typeAsString == "Rect2i[]" && rectangles.iterable.toString() == "pSelected" &&
            blend.toString() == "RenderSystem.enableBlend()" &&
            surrounding.statements[surrounding.statements.indexOf(draw) + 1] === cursor.parentNode.orElseThrow())
        val logic = body.findAll(MethodCallExpr::class.java).single { it.nameAsString == "logicOp" }
        val color = body.findAll(MethodCallExpr::class.java).single { it.nameAsString == "setShaderColor" }
        require(logic.toString() == "RenderSystem.logicOp(GlStateManager.LogicOp.OR_REVERSE)" &&
            color.arguments.map(Any::toString) == listOf("0.0F", "0.0F", "255.0F", "255.0F")) {
            "Create clipboard selection no longer uses the vanilla inverted blue highlight"
        }
        val imports = unit.imports.filter { it.nameAsString in UNUSED_SELECTION_IMPORTS }
        return listOf({
            highlightCall.arguments.addFirst(NameExpr(window.getParameter(0).nameAsString))
            highlight.parameters.addFirst(StaticJavaParser.parseParameter("net.minecraft.client.gui.GuiGraphicsExtractor graphics"))
            highlight.setBody(StaticJavaParser.parseBlock("""{
                for (Rect2i rect : pSelected) {
                    int x = rect.getX();
                    int y = rect.getY();
                    graphics.textHighlight(x, y, x + rect.getWidth(), y + rect.getHeight(), true);
                }
            }"""))
            check(blend.parentNode.orElseThrow().remove())
            imports.forEach { it.remove() }
        })
    }

    companion object {
        const val OWNER = "com.simibubi.create.content.equipment.clipboard.ClipboardScreen"
        private val UNUSED_SELECTION_IMPORTS = setOf("com.mojang.blaze3d.platform.GlStateManager",
            "com.mojang.blaze3d.systems.RenderSystem", "com.mojang.blaze3d.vertex.BufferBuilder",
            "com.mojang.blaze3d.vertex.BufferUploader", "com.mojang.blaze3d.vertex.DefaultVertexFormat",
            "com.mojang.blaze3d.vertex.Tesselator", "com.mojang.blaze3d.vertex.VertexFormat",
            "net.minecraft.client.renderer.GameRenderer")
    }
}
