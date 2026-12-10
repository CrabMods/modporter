package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import java.nio.file.Path

/** Preserve custom tooltip layouts, including the colored layer above the host GUI. */
internal class Neo2612LegacyTooltips(private val project: Path, private val targetPonderPinned: Boolean) {
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.gui" }
    private var colorEventUsed = false

    fun matches(unit: CompilationUnit): Boolean {
        val body = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        return isTooltipUtils(unit, body) || isGoggleOverlay(body)
    }

    fun plan(unit: CompilationUnit): List<() -> Unit>? {
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        return when {
            isTooltipUtils(unit, owner) -> listOf(tooltip(unit, owner))
            targetPonderPinned && isGoggleOverlay(owner) -> listOf(goggles(unit, owner))
            else -> null
        }
    }

    private fun isTooltipUtils(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): Boolean {
        val hover = owner.getMethodsByName("drawHoveringText").singleOrNull { it.parameters.size == 12 } ?: return false
        val body = hover.body.orElse(null) ?: return false
        val calls = body.findAll(MethodCallExpr::class.java)
        val fills = calls.filter { it.nameAsString == "fillGradient" }
        val text = calls.singleOrNull { it.nameAsString == "renderText" } ?: return false
        val defaults = unit.findAll(FieldAccessExpr::class.java).filter { it.scope.toString() == "IGuiGraphicsExtension" }
        return fills.size == 9 && fills.all { it.arguments.size == 7 && it.getArgument(4).toString() == "zLevel" } &&
            text.arguments.map(Any::toString) == listOf("font", "tooltipX", "tooltipY", "mat", "renderType") &&
            defaults.size == 6 && defaults.all { it.nameAsString in DEFAULTS }
    }

    private fun isGoggleOverlay(owner: ClassOrInterfaceDeclaration): Boolean {
        val method = owner.methods.singleOrNull {
            it.findAll(MethodCallExpr::class.java).any { call -> call.nameAsString == "drawHoveringText" }
        } ?: return false
        val calls = method.findAll(MethodCallExpr::class.java)
        val pose = method.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == "poseStack" } ?: return false
        if (pose.initializer.orElse(null)?.toString() != "graphics.pose()") return false
        val moves = calls.filter { it.scope.orElse(null)?.toString() == "poseStack" }
        if (moves.map { it.nameAsString } != listOf("pushPose", "translate", "popPose", "popPose")) return false
        val icon = calls.singleOrNull {
            it.nameAsString == "render" && it.scope.orElse(null)?.toString()?.startsWith("GuiGameElement.of(item).at(") == true
        } ?: return false
        val iconAt = icon.scope.orElse(null) as? MethodCallExpr ?: return false
        return iconAt.arguments.map(Any::toString) == listOf("posX + 10", "posY - 16", "450") &&
            calls.count { it.nameAsString == "drawHoveringText" } == 2 &&
            calls.any { it.nameAsString.endsWith("\$setYPos") && it.arguments.singleOrNull()?.toString() == "cursorY" }
    }

    private fun statement(call: MethodCallExpr) = call.parentNode.orElseThrow() as ExpressionStmt

    private fun tooltip(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
        val body = owner.getMethodsByName("drawHoveringText").single { it.parameters.size == 12 }.body.orElseThrow()
        val calls = body.findAll(MethodCallExpr::class.java)
        val fills = calls.filter { it.nameAsString == "fillGradient" }
        val text = calls.single { it.nameAsString == "renderText" }
        val variables = body.findAll(VariableDeclarator::class.java).associateBy { it.nameAsString }
        val color = variables.getValue("colorEvent")
        val creation = color.initializer.orElseThrow().asObjectCreationExpr()
        require(creation.typeAsString == "RenderTooltipEvent.Color" && creation.arguments.size == 9)
        val removed = listOf("pStack", "mat", "renderType", "zLevel").map { name ->
            variables.getValue(name).findAncestor(ExpressionStmt::class.java).orElseThrow()
        }
        val push = calls.single { it.nameAsString == "pushPose" }
        val pop = calls.single { it.nameAsString == "popPose" }
        val height = calls.single { it.nameAsString == "getHeight" }
        val defaults = unit.findAll(FieldAccessExpr::class.java).filter { it.scope.toString() == "IGuiGraphicsExtension" }
        colorEventUsed = true
        return {
            for (access in defaults) check(access.replace(StaticJavaParser.parseExpression(DEFAULTS.getValue(access.nameAsString))))
            color.setType("$pkg.LegacyTooltipColorEvent")
            val colorArguments = creation.arguments.joinToString(", ")
            color.setInitializer(StaticJavaParser.parseExpression("new $pkg.LegacyTooltipColorEvent($colorArguments)"))
            check(statement(push).replace(StaticJavaParser.parseStatement("graphics.nextStratum();")))
            check(statement(pop).replace(StaticJavaParser.parseStatement("graphics.nextStratum();")))
            for (part in removed) check(part.remove())
            for (call in calls.filter { it.nameAsString in setOf("translate", "endBatch", "disableDepthTest", "enableDepthTest") }) {
                check(statement(call).remove())
            }
            for (fill in fills) fill.arguments.removeAt(4)
            text.setName("extractText")
            text.arguments.removeLast()
            text.arguments.removeLast()
            text.arguments.addFirst(StaticJavaParser.parseExpression("graphics"))
            height.addArgument("font")
            unit.imports.removeIf { it.nameAsString in UNUSED_TOOLTIP_IMPORTS }
        }
    }

    private fun goggles(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
        val method = owner.methods.single { it.findAll(MethodCallExpr::class.java).any { call -> call.nameAsString == "drawHoveringText" } }
        val calls = method.findAll(MethodCallExpr::class.java)
        val pose = method.findAll(VariableDeclarator::class.java).single { it.nameAsString == "poseStack" }
        val moves = calls.filter { it.scope.orElse(null)?.toString() == "poseStack" }
        val icon = calls.single { it.nameAsString == "render" && it.scope.orElse(null)?.toString()?.startsWith("GuiGameElement.of(item).at(") == true }
        val iconAt = icon.scope.orElseThrow().asMethodCallExpr()
        val tooltips = calls.filter { it.nameAsString == "drawHoveringText" }
        val restoreMouse = calls.single { call ->
            call.nameAsString.endsWith("\$setYPos") && call.arguments.singleOrNull()?.toString() == "cursorY"
        }
        return {
            pose.setType("org.joml.Matrix3x2fStack")
            moves.first().setName("pushMatrix")
            moves.takeLast(2).forEach { it.setName("popMatrix") }
            val translate = moves[1]
            translate.arguments.removeLast()
            translate.setArgument(0, StaticJavaParser.parseExpression<Expression>("(float) (${translate.getArgument(0)})"))
            // Both original branches painted the icon above the 400-depth tooltip, at the same faded position.
            check(statement(icon).replace(StaticJavaParser.parseStatement("var modporterTooltipIcon = $iconAt;")))
            // The ModernUI branch restores the cursor before submitting the icon, as it has its own positioning hook.
            for (call in listOf(tooltips.first(), restoreMouse)) {
                val draw = statement(call)
                val body = draw.parentNode.orElseThrow() as BlockStmt
                body.addStatement(body.statements.indexOf(draw) + 1, StaticJavaParser.parseStatement("modporterTooltipIcon.submit(graphics);"))
            }
            unit.imports.removeIf { it.nameAsString == "com.mojang.blaze3d.vertex.PoseStack" }
            for (imported in unit.imports.filter { it.nameAsString in MOVED_ELEMENTS }) {
                imported.setName(imported.nameAsString.replace("catnip.gui.element.", "catnip.api.client.gui.element."))
            }
        }
    }

    fun generated(): Map<Path, String> {
        if (!colorEventUsed) return emptyMap()
        val resource = "/rules/neoforge1211to2612/LegacyTooltipColorEvent.java.template"
        val source = requireNotNull(javaClass.getResourceAsStream(resource)).bufferedReader().use { it.readText() }
        return mapOf(project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyTooltipColorEvent.java") to source.replace("@PACKAGE@", pkg))
    }

    private companion object {
        val DEFAULTS = mapOf("DEFAULT_BACKGROUND_COLOR" to "0xf0100010", "DEFAULT_BORDER_COLOR_START" to "0x505000ff",
            "DEFAULT_BORDER_COLOR_END" to "0x5028007f")
        val UNUSED_TOOLTIP_IMPORTS = setOf("org.joml.Matrix4f", "com.mojang.blaze3d.systems.RenderSystem",
            "com.mojang.blaze3d.vertex.PoseStack", "net.minecraft.client.renderer.MultiBufferSource",
            "net.neoforged.neoforge.client.extensions.IGuiGraphicsExtension")
        val MOVED_ELEMENTS = setOf("net.createmod.catnip.gui.element.GuiGameElement", "net.createmod.catnip.gui.element.BoxElement")
    }
}
