package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.DoubleLiteralExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.LiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.ThrowStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path

/**
 * Removes obsolete global GL blend/depth/matrix state in general GUI methods and `Model#renderToBuffer` overrides,
 * and preserves 1.21.1 `GuiGraphics#setColor` / GUI `RenderSystem.setShaderColor` tint across GUI draws via
 * [LegacyGuiTint] on 26.1.2 `GuiGraphicsExtractor` (`RenderPipelines.GUI_TEXTURED`).
 */
internal class Neo2612GuiTintContracts(
    private val project: Path,
    private val units: Collection<CompilationUnit>,
    private val types: TypeSolver
) {
    private val legacyVisuals by lazy { Neo2612LegacyGuiVisuals(project) }
    private val legacyToolSelection by lazy { Neo2612LegacyToolSelection(true) }
    private val legacyGuiWindows by lazy { Neo2612LegacyGuiWindows(project) { "" } }
    private val legacyTooltips by lazy { Neo2612LegacyTooltips(project, true) }
    private val legacyGuiFinish by lazy { Neo2612LegacyGuiFinish(project) }
    private val blockAnimations by lazy { Neo2612GuiBlockAnimations(project) { "" } }

    private val owner by lazy {
        requireNotNull(Neo2612ModMetadata.supportOwner(project)) {
            "GUI tint contracts need a literal mod_id or rootProject.name"
        }
    }
    private val helperPkg by lazy { "com.modporter.generated.$owner.v2612.client" }
    val tintHelperFqn: String by lazy { "$helperPkg.LegacyGuiTint" }

    val tintedProject: Boolean by lazy {
        units.any { !isOwnedByDedicatedGuiAdapter(it) && unitHasNonWhiteGuiTint(it) }
    }

    var used = false
        private set
    private val notes = linkedSetOf<ReportNote>()
    private val strippedGlUnits = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<CompilationUnit, Boolean>())

    companion object {
        private const val RENDER_SYSTEM = "com.mojang.blaze3d.systems.RenderSystem"
        private const val GL_STATE_MANAGER = "com.mojang.blaze3d.platform.GlStateManager"
        private const val GUI_GRAPHICS = "net.minecraft.client.gui.GuiGraphics"
        private const val GUI_GRAPHICS_EXTRACTOR = "net.minecraft.client.gui.GuiGraphicsExtractor"
        private const val SCREEN = "net.minecraft.client.gui.screens.Screen"
        private const val RENDER_GUI_LAYER_EVENT = "net.neoforged.neoforge.client.event.RenderGuiLayerEvent"
        private const val RENDER_LEVEL_STAGE_EVENT = "net.neoforged.neoforge.client.event.RenderLevelStageEvent"
        private const val MODEL = "net.minecraft.client.model.Model"
        private const val TESSELATOR = "com.mojang.blaze3d.vertex.Tesselator"
        private const val BUFFER_UPLOADER = "com.mojang.blaze3d.vertex.BufferUploader"
        private val ENTITY_RENDER_SUPER_TYPES = setOf(
            "net.minecraft.client.renderer.entity.EntityRenderer",
            "net.minecraft.client.renderer.entity.layers.RenderLayer",
            "net.minecraft.client.renderer.blockentity.BlockEntityRenderer",
            "net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer"
        )
        private val LEGACY_ENTITY_RENDER_SUFFIXES = setOf(
            ".LegacyEntityRenderer",
            ".LegacyLivingEntityRenderer",
            ".LegacyMobRenderer",
            ".LegacyHumanoidMobRenderer",
            ".LegacyRenderLayer",
            ".LegacyBlockEntityRenderer",
            ".LegacyItemStackRenderer"
        )
        private val GUI_SUPER_TYPES = setOf(
            SCREEN,
            "net.minecraft.client.gui.screens.inventory.AbstractContainerScreen",
            "net.minecraft.client.gui.components.AbstractWidget",
            "net.minecraft.client.gui.components.Renderable"
        )
        private val REDUNDANT_GUI_GL_CALLS = setOf(
            "enableBlend",
            "disableBlend",
            "defaultBlendFunc",
            "enableDepthTest",
            "disableDepthTest",
            "applyModelViewMatrix"
        )
        val names = listOf(
            "RenderSystem",
            "setShaderColor",
            "setColor",
            "enableBlend",
            "disableBlend",
            "defaultBlendFunc",
            "enableDepthTest",
            "disableDepthTest",
            "applyModelViewMatrix",
            "blendFunc"
        )
    }

    private fun isOwnedByDedicatedGuiAdapter(unit: CompilationUnit): Boolean {
        if (legacyVisuals.matches(unit) ||
            legacyToolSelection.matches(unit) ||
            Neo2612LegacyClipboard.isClipboardScreen(unit) ||
            legacyGuiWindows.matches(unit) ||
            Neo2612LegacyWrenchMenu.isWrenchMenu(unit) ||
            legacyTooltips.matches(unit) ||
            legacyGuiFinish.matches(unit) ||
            blockAnimations.matches(unit)
        ) {
            return true
        }
        val primary = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration
        if (primary != null &&
            primary.getMethodsByName("renderAndPick").isNotEmpty() &&
            primary.getMethodsByName("drawPoints").isNotEmpty() &&
            primary.getMethodsByName("drawTrains").isNotEmpty() &&
            primary.getMethodsByName("renderToggleWidget").isNotEmpty()
        ) {
            return true
        }
        return unit.findAll(MethodDeclaration::class.java).any { method ->
            val names = method.findAll(MethodCallExpr::class.java).map { it.nameAsString }
            names.containsAll(listOf("disableDepthTest", "depthMask", "enableBlend", "setColor", "blit", "disableBlend", "enableDepthTest")) &&
                method.parameters.size == 4
        }
    }

    private fun isOneConst(expr: Expression): Boolean = when (expr) {
        is IntegerLiteralExpr -> expr.asNumber().toInt() == 1
        is DoubleLiteralExpr -> expr.asDouble() == 1.0
        is EnclosedExpr -> isOneConst(expr.inner)
        else -> false
    }

    private fun hasImmediateTesselatorOrUploader(method: MethodDeclaration): Boolean =
        method.findAll(MethodCallExpr::class.java).any { call ->
            val name = call.nameAsString
            if (name != "begin" && name != "drawWithShader") return@any false
            val ownerFqn = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
            ownerFqn == TESSELATOR || ownerFqn == BUFFER_UPLOADER
        }

    private fun isGuiClass(decl: ClassOrInterfaceDeclaration): Boolean {
        val resolved = runCatching { decl.resolve() }.getOrNull() ?: return false
        if (resolved.qualifiedName in GUI_SUPER_TYPES) return true
        return runCatching { resolved.allAncestors.any { it.qualifiedName in GUI_SUPER_TYPES } }.getOrDefault(false)
    }

    private fun isBufferedEntityRenderClass(decl: ClassOrInterfaceDeclaration): Boolean {
        val extNames = decl.extendedTypes.map { it.nameAsString } + decl.implementedTypes.map { it.nameAsString }
        if (extNames.any { n -> LEGACY_ENTITY_RENDER_SUFFIXES.any { s -> n == s.removePrefix(".") || n.endsWith(s) } }) return true
        val resolved = runCatching { decl.resolve() }.getOrNull() ?: return false
        if (resolved.qualifiedName in ENTITY_RENDER_SUPER_TYPES) return true
        return runCatching { resolved.allAncestors.any { it.qualifiedName in ENTITY_RENDER_SUPER_TYPES } }.getOrDefault(false)
    }

    private fun isBufferedEntityRenderMethod(method: MethodDeclaration): Boolean {
        if (hasImmediateTesselatorOrUploader(method)) return false
        var cur: Node? = method.parentNode.orElse(null)
        while (cur != null) {
            if (cur is ClassOrInterfaceDeclaration && isBufferedEntityRenderClass(cur)) return true
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun isSimpleTintArg(expr: Expression): Boolean = when (expr) {
        is LiteralExpr, is NameExpr, is ThisExpr -> true
        is FieldAccessExpr -> isSimpleTintArg(expr.scope)
        is EnclosedExpr -> isSimpleTintArg(expr.inner)
        is UnaryExpr -> isSimpleTintArg(expr.expression)
        is BinaryExpr -> isSimpleTintArg(expr.left) && isSimpleTintArg(expr.right)
        else -> false
    }

    private fun isModelRenderToBuffer(method: MethodDeclaration): Boolean {
        if (method.nameAsString != "renderToBuffer" || method.isStatic) return false
        val ownerClass = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        val resolved = runCatching { ownerClass.resolve() }.getOrNull() ?: return false
        return resolved.qualifiedName == MODEL ||
            runCatching { resolved.allAncestors.any { it.qualifiedName == MODEL } }.getOrDefault(false)
    }

    private fun isGuiMethod(method: MethodDeclaration): Boolean {
        if (method.parameters.any { p ->
                val desc = runCatching { p.type.resolve().describe() }.getOrNull()
                desc == RENDER_LEVEL_STAGE_EVENT
            }
        ) {
            return false
        }
        if (hasImmediateTesselatorOrUploader(method)) return false
        val hasGuiParam = method.parameters.any { p ->
            val desc = runCatching { p.type.resolve().describe() }.getOrNull()
            desc in setOf(GUI_GRAPHICS, GUI_GRAPHICS_EXTRACTOR, RENDER_GUI_LAYER_EVENT) ||
                desc?.startsWith("$RENDER_GUI_LAYER_EVENT.") == true
        }
        if (hasGuiParam) return true
        var cur: Node? = method.parentNode.orElse(null)
        while (cur != null) {
            if (cur is ClassOrInterfaceDeclaration && isGuiClass(cur)) return true
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun isGlBlendFuncRedundant(call: MethodCallExpr): Boolean {
        if (call.nameAsString != "blendFunc" || call.arguments.size != 2) return false
        val a0 = call.getArgument(0).toString()
        val a1 = call.getArgument(1).toString()
        return a0.endsWith("SourceFactor.SRC_ALPHA") && a1.endsWith("DestFactor.ONE_MINUS_SRC_ALPHA")
    }

    private fun unitHasNonWhiteGuiTint(unit: CompilationUnit): Boolean {
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (!isGuiMethod(method)) continue
            for (call in method.findAll(MethodCallExpr::class.java)) {
                if (call.arguments.size != 4) continue
                if (call.nameAsString != "setColor" && call.nameAsString != "setShaderColor") continue
                if (call.arguments.all(::isOneConst)) continue
                val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                val ownerFqn = resolved.declaringType().qualifiedName
                if (call.nameAsString == "setColor" && ownerFqn == GUI_GRAPHICS) return true
                if (call.nameAsString == "setShaderColor" && resolved.isStatic && ownerFqn == RENDER_SYSTEM) return true
            }
        }
        return false
    }

    fun plan(unit: CompilationUnit, ownedRenderState: (MethodCallExpr) -> Boolean = { false }): List<() -> Unit> {
        if (isOwnedByDedicatedGuiAdapter(unit)) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        var strippedHere = false
        var unitUsesTintSetter = false

        for (method in unit.findAll(MethodDeclaration::class.java)) {
            val guiCtx = isGuiMethod(method)
            val modelCtx = !guiCtx && isModelRenderToBuffer(method)
            val entityCtx = !guiCtx && !modelCtx && isBufferedEntityRenderMethod(method)
            if (!guiCtx && !modelCtx && !entityCtx) continue

            var methodSetsTint = false
            for (call in method.findAll(MethodCallExpr::class.java)) {
                if (ownedRenderState(call)) continue
                val stmt = call.parentNode.orElse(null) as? ExpressionStmt ?: continue
                val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                val ownerFqn = resolved.declaringType().qualifiedName
                if (resolved.isStatic && ownerFqn == RENDER_SYSTEM) {
                    if (call.nameAsString in REDUNDANT_GUI_GL_CALLS && call.arguments.isEmpty() ||
                        isGlBlendFuncRedundant(call)
                    ) {
                        strippedHere = true
                        actions += {
                            if (stmt.parentNode.isPresent) stmt.remove()
                        }
                        continue
                    }
                    if (entityCtx && call.nameAsString == "setShaderColor" && call.arguments.size == 4 &&
                        call.arguments.all(::isSimpleTintArg)
                    ) {
                        strippedHere = true
                        actions += {
                            if (stmt.parentNode.isPresent) stmt.remove()
                        }
                        continue
                    }
                }
                if (!guiCtx || !tintedProject || call.arguments.size != 4) continue
                val isGuiSetColor = call.nameAsString == "setColor" && ownerFqn == GUI_GRAPHICS &&
                    call.scope.map { it is NameExpr || it is ThisExpr || (it is FieldAccessExpr && it.scope.isThisExpr) }.orElse(false)
                val isGuiShaderColor = call.nameAsString == "setShaderColor" && resolved.isStatic && ownerFqn == RENDER_SYSTEM
                if (!isGuiSetColor && !isGuiShaderColor) continue

                used = true
                if (call.arguments.all(::isOneConst)) {
                    actions += {
                        call.setScope(StaticJavaParser.parseExpression(tintHelperFqn))
                        call.setName("reset")
                        call.arguments.clear()
                    }
                } else {
                    unitUsesTintSetter = true
                    methodSetsTint = true
                    actions += {
                        val args = call.arguments.map { it.clone() }
                        call.setScope(StaticJavaParser.parseExpression(tintHelperFqn))
                        call.setName("setColor")
                        call.setArguments(NodeList(args))
                    }
                }
            }

            if (methodSetsTint && method.body.isPresent && (
                    method.nameAsString == "render" ||
                        method.annotations.any { it.nameAsString.endsWith("SubscribeEvent") } ||
                        method.parameters.any { p ->
                            runCatching { p.type.resolve().describe() }.getOrNull()?.startsWith(RENDER_GUI_LAYER_EVENT) == true
                        }
                    )
            ) {
                val body = method.body.get()
                val helperFqn = tintHelperFqn
                actions += {
                    if (body.statements.isNotEmpty()) {
                        val returns = body.findAll(ReturnStmt::class.java)
                        for (ret in returns) {
                            val block = ret.parentNode.orElse(null) as? BlockStmt ?: continue
                            val idx = block.statements.indexOfFirst { it === ret }
                            if (idx >= 0) {
                                block.addStatement(idx, StaticJavaParser.parseStatement("$helperFqn.reset();"))
                            }
                        }
                        val last = body.statements.lastOrNull()
                        if (last !is ReturnStmt && last !is ThrowStmt) {
                            body.addStatement(StaticJavaParser.parseStatement("$helperFqn.reset();"))
                        }
                    }
                }
            }
        }

        if (strippedHere || unitUsesTintSetter) {
            strippedGlUnits += unit
            notes += ReportNote(
                "GUI render state",
                "Removed obsolete global GL blend/depth state in 26.1.2 GUI/model methods" +
                    if (unitUsesTintSetter) " and migrated GUI color tinting via LegacyGuiTint" else ""
            )
        }
        return actions
    }

    fun lateActions(unit: CompilationUnit): List<() -> Unit> {
        if (isOwnedByDedicatedGuiAdapter(unit)) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        if (tintedProject) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                val n = call.nameAsString
                val argc = call.arguments.size
                val match = (n == "blit" && (argc == 10 || argc == 12)) ||
                    (n == "blitSprite" && (argc == 6 || argc == 10))
                if (!match) continue
                val firstArg = call.getArgument(0).toString()
                if (!firstArg.contains("RenderPipelines.GUI_TEXTURED")) continue
                val scopeText = call.scope.orElse(null)?.toString() ?: continue
                if (scopeText.endsWith("LegacyGuiCalls")) continue
                used = true
                val helperFqn = tintHelperFqn
                actions += {
                    call.addArgument(StaticJavaParser.parseExpression("$helperFqn.currentColor()"))
                }
            }
        }
        if (unit in strippedGlUnits || tintedProject) {
            actions += {
                if (unit.findAll(NameExpr::class.java).none { it.nameAsString == "RenderSystem" } &&
                    unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "RenderSystem" }
                ) {
                    unit.imports.removeIf { !it.isStatic && it.nameAsString == RENDER_SYSTEM }
                }
                if (unit.findAll(NameExpr::class.java).none { it.nameAsString == "GlStateManager" } &&
                    unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "GlStateManager" }
                ) {
                    unit.imports.removeIf { !it.isStatic && it.nameAsString == GL_STATE_MANAGER }
                }
            }
        }
        return actions
    }

    fun generated(project: Path): Map<Path, String> {
        if (!used && !tintedProject) return emptyMap()
        val text = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyGuiTint.java.template")) {
            "Missing template LegacyGuiTint.java.template"
        }.bufferedReader().use { it.readText() }.replace("@PACKAGE@", helperPkg)
        return mapOf(project.resolve("src/main/java/${tintHelperFqn.replace('.', '/')}.java") to text)
    }

    fun notes(): List<ReportNote> = notes.toList()
}
