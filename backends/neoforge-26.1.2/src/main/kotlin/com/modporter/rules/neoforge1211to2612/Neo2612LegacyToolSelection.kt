package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt

/** Carry the schematic tray and value settings cursor texture modulation into the target GUI extractor. */
internal class Neo2612LegacyToolSelection(private val targetPonderPinned: Boolean) {
    private val ownedScreenInits = java.util.Collections.newSetFromMap(
        java.util.IdentityHashMap<MethodCallExpr, Boolean>()
    )

    fun ownsScreenInit(call: MethodCallExpr): Boolean = call in ownedScreenInits
    fun matches(unit: CompilationUnit): Boolean {
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        return isToolSelectionScreen(owner) || isIconTable(owner) || isValueSettingsScreen(owner)
    }

    fun plan(unit: CompilationUnit): List<() -> Unit>? {
        if (!targetPonderPinned) return null
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        return when {
            isToolSelectionScreen(owner) -> listOf(tray(unit, owner))
            isIconTable(owner) -> listOf(icons(unit, owner))
            else -> null
        }
    }

    private fun statement(call: MethodCallExpr) = call.parentNode.orElseThrow() as ExpressionStmt

    fun planValueSettings(unit: CompilationUnit): List<() -> Unit> {
        if (!targetPonderPinned) return emptyList()
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        if (!isValueSettingsScreen(owner)) return emptyList()
        val calls = owner.getMethodsByName("renderWindow").single().findAll(MethodCallExpr::class.java)
        val draw = calls.single { it.nameAsString == "render" && it.scope.orElse(null)?.toString() == "cursorIcon" }
        val drawStatement = statement(draw)
        val block = drawStatement.parentNode.orElseThrow() as BlockStmt
        val index = block.statements.indexOf(drawStatement)
        val tint = block.statements[index - 1]
        val reset = block.statements[index + 1]
        val iconFqn = resolveIconFqn(unit, owner, draw.scope.orElseThrow())
        return listOf({
            drawStatement.setExpression(StaticJavaParser.parseExpression("""
                modporter${'$'}renderTintedIcon(cursorIcon, graphics, cursorX + 1, cursorY - 1,
                    net.minecraft.util.ARGB.colorFromFloat(1, 0.265625f, 0.125f, 0))
            """.trimIndent()))
            check(tint.remove())
            reset.remove() // The shared GUI text rule can already remove this opaque-white reset.
            unit.imports.removeIf { it.nameAsString == "com.mojang.blaze3d.systems.RenderSystem" }
            addTintedIcon(owner, iconFqn)
        })
    }

    private fun isToolSelectionScreen(owner: ClassOrInterfaceDeclaration): Boolean {
        val method = owner.getMethodsByName("draw").singleOrNull() ?: return false
        val body = method.body.orElse(null) ?: return false
        val pose = body.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == "matrixStack" } ?: return false
        if (pose.initializer.orElse(null)?.toString() != "graphics.pose()") return false
        val calls = body.findAll(MethodCallExpr::class.java)
        val shifts = calls.filter { it.scope.orElse(null)?.toString() == "matrixStack" && it.nameAsString == "translate" }
        if (shifts.map { it.arguments.map(Any::toString) } !=
            listOf(listOf("0", "-yOffset", "focused ? 100 : 0"), listOf("0", "-10", "0"))
        ) return false
        val textures = calls.filter { it.nameAsString == "blit" }
        val icons = calls.filter { it.nameAsString == "render" && it.scope.orElse(null)?.toString()?.endsWith(".getIcon()") == true }
        val init = calls.singleOrNull { it.nameAsString == "init" } ?: return false
        val hasMcInit = owner.constructors.singleOrNull()?.body?.statements
            ?.any { it.toString() == "this.minecraft = Minecraft.getInstance();" } == true
        return textures.size == 2 && textures.all { it.arguments.size == 9 } &&
            icons.size == 2 && icons.all { it.arguments.size == 3 } &&
            init.arguments.size == 3 && init.getArgument(0).toString() == "minecraft" && hasMcInit
    }

    private fun isIconTable(owner: ClassOrInterfaceDeclaration): Boolean {
        val fieldNames = owner.fields.flatMap { it.variables }.map { it.nameAsString }.toSet()
        if ("ICON_ATLAS" !in fieldNames || "ICON_ATLAS_SIZE" !in fieldNames) return false
        val gui = owner.getMethodsByName("render").singleOrNull {
            it.parameters.size == 3 && it.getParameter(0).typeAsString == "GuiGraphics"
        } ?: return false
        val blit = gui.body.orElse(null)?.statements?.singleOrNull()?.let { it as? ExpressionStmt }
            ?.expression as? MethodCallExpr ?: return false
        return blit.nameAsString == "blit" && blit.arguments.map(Any::toString) ==
            listOf("ICON_ATLAS", "x", "y", "0", "iconX", "iconY", "16", "16", "256", "256")
    }

    private fun isValueSettingsScreen(owner: ClassOrInterfaceDeclaration): Boolean {
        val window = owner.getMethodsByName("renderWindow").singleOrNull() ?: return false
        val draw = window.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "render" && it.scope.orElse(null)?.toString() == "cursorIcon"
        } ?: return false
        val drawStatement = draw.parentNode.orElse(null) as? ExpressionStmt ?: return false
        val block = drawStatement.parentNode.orElse(null) as? BlockStmt ?: return false
        val index = block.statements.indexOf(drawStatement)
        if (index <= 0 || index + 1 >= block.statements.size) return false
        return block.statements[index - 1].toString() == "RenderSystem.setShaderColor(0.265625f, 0.125f, 0, 1);" &&
            block.statements[index + 1].toString() == "RenderSystem.setShaderColor(1, 1, 1, 1);" &&
            draw.arguments.map(Any::toString) == listOf("graphics", "cursorX + 1", "cursorY - 1")
    }

    private fun resolveIconFqn(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, iconExpr: com.github.javaparser.ast.expr.Expression): String {
        val resolved = runCatching { iconExpr.calculateResolvedType().describe() }.getOrNull()
        if (resolved != null && !resolved.contains(' ')) return resolved
        val simple = owner.fields.flatMap { it.variables }
            .firstOrNull { it.nameAsString == iconExpr.toString() }?.typeAsString?.substringAfterLast('.')
            ?: error("Cannot determine icon field type for $iconExpr in ${owner.nameAsString}")
        return unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString.endsWith(".$simple") }?.nameAsString
            ?: simple
    }

    private fun tray(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
        val method = owner.getMethodsByName("draw").single()
        val body = method.body.orElseThrow()
        val pose = body.findAll(VariableDeclarator::class.java).single { it.nameAsString == "matrixStack" }
        val calls = body.findAll(MethodCallExpr::class.java)
        val moves = calls.filter { it.scope.orElse(null)?.toString() == "matrixStack" }
        val shifts = moves.filter { it.nameAsString == "translate" }
        val textures = calls.filter { it.nameAsString == "blit" }
        val icons = calls.filter { it.nameAsString == "render" && it.scope.orElse(null)?.toString()?.endsWith(".getIcon()") == true }
        val tintDraws = textures + icons
        val coloredDraws = tintDraws.map { draw ->
            val drawStatement = statement(draw)
            val ownerBlock = drawStatement.parentNode.orElseThrow() as BlockStmt
            val prior = ownerBlock.statements[ownerBlock.statements.indexOf(drawStatement) - 1].asExpressionStmt().expression.asMethodCallExpr()
            require(prior.scope.orElse(null)?.toString() == "RenderSystem" && prior.nameAsString == "setShaderColor" && prior.arguments.size == 4)
            draw to prior.arguments.map(Any::toString)
        }
        val init = calls.single { it.nameAsString == "init" }
        ownedScreenInits += init
        val minecraftAssignment = owner.constructors.single().body.statements.single { it.toString() == "this.minecraft = Minecraft.getInstance();" }
        val states = calls.filter { it.scope.orElse(null)?.toString() == "RenderSystem" }
        require(states.all { it.nameAsString in setOf("setShaderColor", "enableBlend", "disableBlend") })
        val gl = states.map(::statement)
        val iconFqn = resolveIconFqn(unit, owner, icons.first().scope.orElseThrow())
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
            addTintedIcon(owner, iconFqn)
            unit.imports.removeIf { it.nameAsString in UNUSED_TRAY_IMPORTS }
        }
    }

    private fun addTintedIcon(owner: ClassOrInterfaceDeclaration, iconFqn: String) {
        owner.addMember(StaticJavaParser.parseBodyDeclaration("""
            private static void modporter${'$'}renderTintedIcon($iconFqn icon,
                    net.minecraft.client.gui.GuiGraphicsExtractor graphics, int x, int y, int tint) {
                graphics.blit($PIPELINE, $iconFqn.ICON_ATLAS, x, y,
                    icon.modporter${'$'}atlasX(), icon.modporter${'$'}atlasY(), 16, 16,
                    $iconFqn.ICON_ATLAS_SIZE,
                    $iconFqn.ICON_ATLAS_SIZE, tint);
            }
        """.trimIndent()))
    }

    private fun icons(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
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
        const val PIPELINE = "net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED"
        val UNUSED_TRAY_IMPORTS = setOf("com.mojang.blaze3d.vertex.PoseStack", "com.mojang.blaze3d.systems.RenderSystem",
            "net.minecraft.client.Minecraft")
        val MOVED_ICON_ELEMENTS = setOf("net.createmod.catnip.gui.element.ScreenElement", "net.createmod.catnip.gui.element.DelegatedStencilElement")
    }
}
