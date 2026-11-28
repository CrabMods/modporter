package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/**
 * 1.21.1 GuiGraphics.drawString passed its color through Font.adjustColor, which drew a
 * color without alpha bits (`(color & 0xFC000000) == 0`) opaque. 26.1.2
 * GuiGraphicsExtractor.text skips a color whose alpha is zero, so the source color is
 * adjusted where it is a source constant and through a generated helper otherwise.
 */
class Neo2612GuiText {
    private var used = false

    private companion object {
        const val OWNER = "net.minecraft.client.gui.GuiGraphics"
        val TEXT = setOf("drawString", "drawCenteredString")
    }

    private fun parse(literal: IntegerLiteralExpr): Int {
        val text = literal.value.replace("_", "").lowercase().removeSuffix("l")
        return when {
            text.startsWith("0x") -> java.lang.Long.parseLong(text.substring(2), 16).toInt()
            text.startsWith("0b") -> java.lang.Long.parseLong(text.substring(2), 2).toInt()
            text.length > 1 && text.startsWith("0") -> java.lang.Long.parseLong(text.substring(1), 8).toInt()
            else -> java.lang.Long.parseLong(text).toInt()
        }
    }

    /** A source-literal int, or null when the value is only known at run time. */
    private fun constant(expression: Expression, depth: Int = 0): Int? {
        if (depth > 8) return null
        return when (expression) {
            is IntegerLiteralExpr -> parse(expression)
            is EnclosedExpr -> constant(expression.inner, depth + 1)
            is UnaryExpr -> if (expression.operator == UnaryExpr.Operator.MINUS) constant(expression.expression, depth + 1)?.let { -it } else null
            is NameExpr, is FieldAccessExpr -> {
                val declaration = runCatching { if (expression is NameExpr) expression.resolve() else (expression as FieldAccessExpr).resolve() }.getOrNull()
                if (declaration == null || !declaration.isField || !declaration.asField().isStatic) return null
                val node = declaration.asField().toAst().orElse(null)
                val variable = (node as? FieldDeclaration)?.variables?.singleOrNull { it.nameAsString == declaration.name } ?: node as? VariableDeclarator
                val field = variable?.findAncestor(FieldDeclaration::class.java)?.orElse(null)
                if (field == null || !field.isFinal) null else variable.initializer.orElse(null)?.let { constant(it, depth + 1) }
            }
            else -> null
        }
    }

    private fun one(expression: Expression): Boolean = when (expression) {
        is IntegerLiteralExpr -> parse(expression) == 1
        is DoubleLiteralExpr -> expression.asDouble() == 1.0
        is EnclosedExpr -> one(expression.inner)
        else -> false
    }

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        // 1.21.1 shader color was global render state; 26.1.2 has none and draws every GUI
        // element untinted unless the draw carries its own color. Resetting to opaque white
        // therefore has no target counterpart and no observable effect.
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in setOf("setShaderColor", "setColor") || call.arguments.size != 4 || !call.arguments.all(::one)) continue
            val statement = call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt ?: continue
            val resolved = runCatching { call.resolve() }.getOrNull() ?: continue
            val owner = resolved.declaringType().qualifiedName
            if (!(owner == "com.mojang.blaze3d.systems.RenderSystem" && resolved.isStatic || owner == OWNER)) continue
            if (owner == OWNER) require(call.scope.map { it is NameExpr || it is ThisExpr || it is FieldAccessExpr && it.scope.isThisExpr }.orElse(false)) {
                "GUI color reset receiver has evaluation effects that need a separate rule: $call"
            }
            actions += { statement.remove() }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val colorIndex = when {
                call.nameAsString == "drawWordWrap" && call.arguments.size == 6 -> 5
                call.nameAsString in TEXT && call.arguments.size in 5..6 -> 4
                else -> continue
            }
            val resolved = Neo2612Resolution.method(call, types)
            if (resolved.declaringType().qualifiedName != OWNER || resolved.getParam(colorIndex).type.describe() != "int") continue
            val color = call.getArgument(colorIndex)
            val value = constant(color)
            if (value != null) {
                val adjusted = if (value and 0xFC000000.toInt() == 0) value or 0xFF000000.toInt() else value
                if (adjusted != value) actions += { color.replace(IntegerLiteralExpr("0x%08X".format(adjusted))) }
            } else {
                used = true
                val helper = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.client.gui.LegacyGuiText"
                actions += {
                    val wrapper = MethodCallExpr(StaticJavaParser.parseExpression(helper), "textColor")
                    color.replace(wrapper)
                    wrapper.addArgument(color)
                }
            }
        }
        return actions
    }

    fun generated(project: Path): Map<Path, String> {
        if (!used) return emptyMap()
        val pkg = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.client.gui"
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyGuiText.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
        return mapOf(project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyGuiText.java") to template)
    }
}
