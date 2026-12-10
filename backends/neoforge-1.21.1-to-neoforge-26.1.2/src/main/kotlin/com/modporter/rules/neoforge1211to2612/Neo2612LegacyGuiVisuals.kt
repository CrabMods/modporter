package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import java.nio.file.Path

/** Retain source widgets, slot tint and explicit draw colors on the target GUI pipelines. */
internal class Neo2612LegacyGuiVisuals(private val project: Path, private val enabled: Boolean = true) {
    private val pkg by lazy { "com.modporter.generated." + Neo2612Datagen().modId(project) + ".v2612.gui" }
    private val helper get() = "$pkg.LegacyGuiVisuals"
    private var used = false

    fun matches(unit: CompilationUnit): Boolean {
        val type = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        return isWidget(type) || isSlotTintScreen(type) || isRadialTooltip(type) ||
            isStationScreen(type) || isTrainIcon(type) || isBlueprintOverlay(type)
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val type = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        return when {
            isWidget(type) -> listOf(widget(type))
            isSlotTintScreen(type) -> listOf(slotTint(type))
            isRadialTooltip(type) -> listOf(radialTooltip(unit, type))
            isStationScreen(type) -> listOf(station(unit, type))
            isTrainIcon(type) -> listOf(trainIcon(type))
            isBlueprintOverlay(type) -> listOf(blueprint(unit, type))
            else -> emptyList()
        }
    }

    private fun isWidget(type: ClassOrInterfaceDeclaration): Boolean {
        if (type.extendedTypes.singleOrNull()?.nameAsString != "AbstractSimiWidget") return false
        val draw = type.getMethodsByName("renderWidget").singleOrNull() ?: return false
        return draw.isPublic && draw.type.isVoidType &&
            draw.parameters.map { it.nameAsString } == listOf("graphics", "mouseX", "mouseY", "partialTicks")
    }

    private fun isSlotTintScreen(type: ClassOrInterfaceDeclaration): Boolean {
        val draw = type.getMethodsByName("renderBg").singleOrNull() ?: return false
        val tint = draw.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == "getSlotColor" } ?: return false
        return tint.scope.orElse(null)?.isThisExpr == true &&
            tint.arguments.singleOrNull()?.toString() == "baseIndex" &&
            type.fields.flatMap { it.variables }.none { it.nameAsString == "slotColor" } &&
            type.getMethodsByName("getSlotColor").isEmpty()
    }

    private fun isRadialTooltip(type: ClassOrInterfaceDeclaration): Boolean {
        val window = type.getMethodsByName("renderWindow").singleOrNull() ?: return false
        val toggles = renderSystemCalls(window)
        return toggles.map { it.nameAsString } == listOf("enableBlend", "defaultBlendFunc", "disableBlend") &&
            toggles.all { it.arguments.isEmpty() } &&
            type.getMethodsByName("renderRadialSectors").isEmpty()
    }

    private fun isStationScreen(type: ClassOrInterfaceDeclaration): Boolean {
        val window = type.getMethodsByName("renderWindow").singleOrNull() ?: return false
        val renderSystem = renderSystemCalls(window)
        val expected = listOf("enableBlend", "setShaderColor", "setShaderColor", "disableBlend")
        if (renderSystem.map { it.nameAsString } !in listOf(expected, expected + "setShaderColor")) return false
        val icons = window.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "render" && it.scope.orElse(null)?.toString() == "icon" && it.arguments.size == 4
        }
        return icons.size == 2 && icons.all { it.arguments.drop(1).map(Any::toString) == listOf("graphics", "x + offset", "y + 20") }
    }

    private fun isTrainIcon(type: ClassOrInterfaceDeclaration): Boolean {
        if (type.getMethodsByName("render").isEmpty()) return false
        val sprite = type.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "blit" && it.scope.orElse(null)?.toString() == "graphics"
        } ?: return false
        return sprite.arguments.size == 10 && sprite.arguments.takeLast(4).map(Any::toString) == listOf("width", "10", "256", "256")
    }

    private fun isBlueprintOverlay(type: ClassOrInterfaceDeclaration): Boolean {
        val overlay = type.getMethodsByName("renderOverlay").singleOrNull() ?: return false
        val background = overlay.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "renderTooltipBackground" && it.scope.orElse(null)?.toString() == "TooltipRenderUtil"
        } ?: return false
        if (background.arguments.map(Any::toString) !=
            listOf("graphics", "x - 2", "y + 1", "w + 4", "19", "0", "0x55_000000", "0x55_000000", "0", "0")
        ) return false
        val toggles = renderSystemCalls(overlay)
        return toggles.map { it.nameAsString } == listOf("enableBlend", "enableBlend", "disableBlend") &&
            toggles.all { it.arguments.isEmpty() }
    }

    private fun widget(type: ClassOrInterfaceDeclaration): () -> Unit {
        val draw = type.getMethodsByName("renderWidget").single()
        return { draw.setName("extractWidgetRenderState") }
    }

    private fun slotTint(type: ClassOrInterfaceDeclaration): () -> Unit {
        // 21.1's AbstractContainerScreen had this protected color and a public virtual lookup.
        return {
            type.addMember(StaticJavaParser.parseBodyDeclaration("protected int slotColor = 0x80FFFFFF;"))
            type.addMember(StaticJavaParser.parseMethodDeclaration("public int getSlotColor(int index) { return slotColor; }"))
        }
    }

    private fun radialTooltip(unit: CompilationUnit, type: ClassOrInterfaceDeclaration): () -> Unit {
        val toggles = renderSystemCalls(type.getMethodsByName("renderWindow").single())
        val statements = toggles.map(::statement)
        // GuiGraphicsExtractor records the alpha already supplied in the source tooltip color.
        return { discardBlend(unit, statements) }
    }

    private fun station(unit: CompilationUnit, type: ClassOrInterfaceDeclaration): () -> Unit {
        val window = type.getMethodsByName("renderWindow").single()
        val renderSystem = renderSystemCalls(window)
        val reset = renderSystem.getOrNull(4)?.let { call ->
            require(call.arguments.map(Any::toString) == listOf("1", "1", "1", "1"))
            statement(call)
        }
        val shaders = renderSystem.slice(1..2)
        require(shaders.all { call -> call.arguments.size == 4 && call.arguments.take(3).map(Any::toString) == listOf("1", "1", "1") })
        val icons = window.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "render" && it.scope.orElse(null)?.toString() == "icon" }
        require(icons.size == 2 && icons.all { it.arguments.drop(1).map(Any::toString) == listOf("graphics", "x + offset", "y + 20") })
        val blends = listOf(statement(renderSystem.first()), statement(renderSystem[3]))
        val names = listOf("modporterCarriageAlpha", "modporterEngineAlpha")
        used = true
        return {
            for (index in icons.indices) {
                val alpha = names[index]
                val shader = shaders[index]
                val expression = shader.getArgument(3).toString()
                check(statement(shader).replace(StaticJavaParser.parseStatement("float $alpha = $expression;")))
                val draw = icons[index]
                val icon = draw.scope.orElseThrow().clone()
                val args = draw.arguments.map { it.clone() }
                draw.setScope(StaticJavaParser.parseExpression(helper)).setName("fadeSprite")
                draw.arguments.clear()
                draw.addArgument(icon)
                draw.addArgument(StaticJavaParser.parseExpression("(r, k, g, px, py) -> r.render(k, g, px, py)"))
                args.forEach { draw.addArgument(it) }
                draw.addArgument(NameExpr(alpha))
            }
            if (reset?.parentNode?.isPresent == true) check(reset.remove())
            discardBlend(unit, blends)
        }
    }

    private fun trainIcon(type: ClassOrInterfaceDeclaration): () -> Unit {
        val sprite = type.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "blit" && it.scope.orElse(null)?.toString() == "graphics"
        }
        require(sprite.arguments.size == 10 && sprite.arguments.takeLast(4).map(Any::toString) == listOf("width", "10", "256", "256"))
        used = true
        return {
            // The general blit rule has already moved the source atlas region to the textured pipeline.
            require(sprite.arguments.first().toString().endsWith("RenderPipelines.GUI_TEXTURED"))
            sprite.addArgument(StaticJavaParser.parseExpression("$helper.spriteTint()"))
        }
    }

    private fun blueprint(unit: CompilationUnit, type: ClassOrInterfaceDeclaration): () -> Unit {
        val overlay = type.getMethodsByName("renderOverlay").single()
        val background = overlay.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "renderTooltipBackground" && it.scope.orElse(null)?.toString() == "TooltipRenderUtil"
        }
        val toggles = renderSystemCalls(overlay)
        val blends = toggles.map(::statement)
        used = true
        return {
            background.setScope(StaticJavaParser.parseExpression(helper)).setName("shopBackground")
            repeat(5) { background.arguments.removeLast() }
            unit.imports.removeIf { it.nameAsString == "net.minecraft.client.gui.screens.inventory.tooltip.TooltipRenderUtil" }
            discardBlend(unit, blends)
        }
    }

    private fun renderSystemCalls(method: MethodDeclaration) = method.findAll(MethodCallExpr::class.java)
        .filter { it.scope.orElse(null)?.toString() == "RenderSystem" }

    private fun statement(call: MethodCallExpr) = call.parentNode.orElseThrow() as ExpressionStmt

    private fun discardBlend(unit: CompilationUnit, statements: List<ExpressionStmt>) {
        statements.forEach { check(it.remove()) }
        unit.imports.removeIf { it.nameAsString == "com.mojang.blaze3d.systems.RenderSystem" }
    }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val source = requireNotNull(javaClass.getResourceAsStream(
            "/rules/neoforge1211to2612/LegacyGuiVisuals.java.template"
        )).bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
        return mapOf(project.resolve("src/main/java/" + pkg.replace('.', '/') + "/LegacyGuiVisuals.java") to source)
    }
}
