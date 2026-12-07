package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/** Follow Minecraft's own 26.1.2 texture overlay extraction at NeoForge's first-person equipment hook. */
internal class Neo2612HelmetOverlay(private val project: Path, private val types: TypeSolver) {
    class Plan(val consumed: List<MethodCallExpr>, val apply: () -> Unit)

    fun plan(unit: CompilationUnit): Plan? {
        val overlay = unit.types.singleOrNull() ?: return null
        val method = overlay.getMethodsByName("renderHelmetOverlay").singleOrNull() ?: return null
        val resolved = runCatching { method.resolve() }.getOrNull() ?: return null
        if ((0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() } != OLD_SIGNATURE ||
            resolved.declaringType().allAncestors.none { it.qualifiedName == "net.neoforged.neoforge.client.extensions.common.IClientItemExtensions" }) {
            return null
        }
        val graphics = method.getParameter(2).nameAsString
        val body = method.body.orElse(null) ?: return null
        if (body.statements.size < 9) return null
        val state = body.statements.takeLast(9).mapNotNull { (it as? ExpressionStmt)?.expression as? MethodCallExpr }
        if (state.size != 9 || state.map { it.nameAsString } != STATE_SEQUENCE) return null
        val blit = state[4]
        val color = state[3]
        require((state[3].scope.orElse(null) as? NameExpr)?.nameAsString == graphics &&
            (state[8].scope.orElse(null) as? NameExpr)?.nameAsString == graphics &&
            color.arguments.size == 4 && color.arguments.take(3).all { it.toString() == "1.0F" } &&
            state[8].arguments.map { it.toString() } == List(4) { "1.0F" })
        require(color.getArgument(3) is NameExpr && (blit.scope.orElse(null) as? NameExpr)?.nameAsString == graphics &&
            blit.arguments.size == 10 && blit.arguments.drop(1).take(5).map { it.toString() } == listOf("0", "0", "-90", "0.0F", "0.0F") &&
            blit.arguments.drop(6).map { it.toString() } == listOf(
                "$graphics.guiWidth()", "$graphics.guiHeight()", "$graphics.guiWidth()", "$graphics.guiHeight()"))
        require(state.filterIndexed { index, _ -> index !in setOf(3, 4, 8) }.all {
            Neo2612Resolution.method(it, types).declaringType().qualifiedName == "com.mojang.blaze3d.systems.RenderSystem"
        } && Neo2612Resolution.method(blit, types).declaringType().qualifiedName == OLD_SIGNATURE[2])
        return Plan(state) {
            val replacement = MethodCallExpr(NameExpr(graphics), "blit")
            replacement.addArgument(StaticJavaParser.parseExpression("net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED"))
            blit.arguments.filterIndexed { index, _ -> index != 3 }.forEach { replacement.addArgument(it.clone()) }
            replacement.addArgument(MethodCallExpr(StaticJavaParser.parseExpression("net.minecraft.util.ARGB"), "white")
                .addArgument(color.getArgument(3).clone()))
            check(blit.replace(replacement))
            state.filter { it !== blit }.forEach { call ->
                val st = call.parentNode.orElse(null)
                if (st?.parentNode?.isPresent == true) check(st.remove())
            }
            method.setName("renderFirstPersonOverlay")
            method.getParameter(2).setType("net.minecraft.client.gui.GuiGraphicsExtractor")
            method.parameters.add(1, Parameter(StaticJavaParser.parseType("net.minecraft.world.entity.EquipmentSlot"), "modporterSlot"))
            body.addStatement(0, StaticJavaParser.parseStatement(
                "if (modporterSlot != net.minecraft.world.entity.EquipmentSlot.HEAD) return;"))
            unit.imports.removeIf { it.nameAsString == "com.mojang.blaze3d.systems.RenderSystem" }
            // This overlay only uses Catnip's scalar chaser API, whose methods and constants are unchanged.
            unit.imports.filter { it.nameAsString in OPACITY_IMPORTS }.forEach { imported ->
                check(imported.replace(ImportDeclaration(imported.nameAsString.replace("catnip.animation.", "catnip.api.animation."), false, false)))
            }
        }
    }

    private companion object {
        val OLD_SIGNATURE = listOf("net.minecraft.world.item.ItemStack", "net.minecraft.world.entity.player.Player",
            "net.minecraft.client.gui.GuiGraphics", "net.minecraft.client.DeltaTracker")
        val STATE_SEQUENCE = listOf("disableDepthTest", "depthMask", "enableBlend", "setColor", "blit",
            "disableBlend", "depthMask", "enableDepthTest", "setColor")
        val OPACITY_IMPORTS = setOf("net.createmod.catnip.animation.LerpedFloat", "net.createmod.catnip.animation.LerpedFloat.Chaser")
    }
}
