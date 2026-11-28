package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import java.nio.file.Path

/** Catnip retains the screen type but removed its legacy window, widget and frame hooks. */
internal class Neo2612CreateSimiScreens(private val project: Path, private val targetPonderPinned: Boolean) {
    private val snapshot = Neo2612CreateSourceSnapshot()
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.gui" }
    private var used = false

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val mapped = unit.imports.filter { !it.isStatic && !it.isAsterisk &&
            (it.nameAsString == SOURCE || it.nameAsString in MOVED) }
        if (mapped.isEmpty() || !targetPonderPinned || !snapshot.matches(project)) return emptyList()
        val owner = unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null)
        val ownsWindow = owner != FTB_TYPES && mapped.any { it.nameAsString == SOURCE }
        if (ownsWindow) used = true
        val actions = mapped.map { imported ->
            val replacement = if (imported.nameAsString == SOURCE) {
                if (ownsWindow) "$pkg.AbstractSimiScreen" else "net.createmod.catnip.api.client.gui.AbstractSimiScreen"
            } else MOVED.getValue(imported.nameAsString)
            val action: () -> Unit = { imported.setName(replacement) }
            action
        }.toMutableList()
        if (ownsWindow) {
            // The target Screen calls extractBackground before the layout. Source overrides belong inside the window.
            for (method in unit.findAll(MethodDeclaration::class.java).filter { it.nameAsString == "renderBackground" }) {
                require(method.parameters.size == 4 && method.getParameter(0).type.resolve().describe() == "net.minecraft.client.gui.GuiGraphics")
                actions += { method.setName("legacyWindowBackground") }
            }
            for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "keyPressed" && it.arguments.size == 3 }) {
                val scope = call.scope.orElse(null) ?: continue
                val resolved = runCatching { call.resolve() }.getOrNull() ?: continue
                if (!scope.isSuperExpr && resolved.declaringType().qualifiedName !in KEY_WIDGETS) continue
                val args = call.arguments.joinToString(", ")
                actions += {
                    val event = StaticJavaParser.parseExpression<Expression>("new net.minecraft.client.input.KeyEvent($args)")
                    call.setArguments(NodeList(event))
                }
            }
        }
        return actions
    }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val resource = "/rules/neoforge1211to2612/AbstractSimiScreen.java.template"
        val source = requireNotNull(javaClass.getResourceAsStream(resource)).bufferedReader().use { it.readText() }
        return mapOf(project.resolve("src/main/java/${pkg.replace('.', '/')}/AbstractSimiScreen.java") to source.replace("@PACKAGE@", pkg))
    }

    private companion object {
        const val SOURCE = "net.createmod.catnip.gui.AbstractSimiScreen"
        const val FTB_TYPES = "com.simibubi.create.compat.ftb.FTBIntegration"
        val KEY_WIDGETS = setOf("net.minecraft.client.gui.components.EditBox", "net.createmod.catnip.gui.widget.AbstractSimiWidget")
        val MOVED = mapOf(
            "net.createmod.catnip.gui.TickableGuiEventListener" to "net.createmod.catnip.api.client.gui.TickableGuiEventListener",
            "net.createmod.catnip.gui.widget.AbstractSimiWidget" to "net.createmod.catnip.api.client.gui.widget.AbstractSimiWidget",
            "net.createmod.catnip.gui.ScreenOpener" to "net.createmod.catnip.api.client.gui.ScreenOpener",
            "net.createmod.catnip.data.IntAttached" to "net.createmod.catnip.api.data.IntAttached",
            "net.createmod.catnip.theme.Color" to "net.createmod.catnip.api.theme.Color"
        )
    }
}
