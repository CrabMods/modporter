package com.modporter.rules.forge1201to1192

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.ast.type.TypeParameter
import com.github.javaparser.ast.type.UnknownType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/**
 * SDK-verified Forge 1.20.1 -> Forge 1.19.2 GUI and client widget rewrites:
 *  - `GuiGraphics` -> `PoseStack` + `GuiComponent` / `RenderSystem`
 *  - `AbstractWidget.renderWidget` -> `renderButton`
 *  - `EditBox.setFocused(boolean)` -> `setFocus(boolean)`
 *  - `Button.builder(msg, onPress).pos/.size/.bounds/.tooltip/.build()` + `Tooltip` + `setTooltip`
 *    -> Forge 1.19.2 `new Button(x, y, w, h, msg, onPress, onTooltip)` with a screen-local
 *    `IdentityHashMap<Button, Component>` so dynamic tooltip updates work with zero leaks or reflection.
 */
internal object Forge1201GuiAndClientRewriters {
    const val RULE_GUI_GRAPHICS = "forge1201-1192.gui-graphics"
    const val RULE_BUTTON_BUILDER = "forge1201-1192.button-builder"
    const val RULE_EDITBOX_FOCUS = "forge1201-1192.editbox-focus"

    private const val GUI_GRAPHICS_FQN = "net.minecraft.client.gui.GuiGraphics"
    private const val POSE_STACK_FQN = "com.mojang.blaze3d.vertex.PoseStack"
    private const val GUI_COMPONENT_FQN = "net.minecraft.client.gui.GuiComponent"
    private const val RENDER_SYSTEM_FQN = "com.mojang.blaze3d.systems.RenderSystem"
    private const val BUTTON_FQN = "net.minecraft.client.gui.components.Button"
    private const val TOOLTIP_FQN = "net.minecraft.client.gui.components.Tooltip"
    private const val EDIT_BOX_FQN = "net.minecraft.client.gui.components.EditBox"
    private const val SCREEN_FQN = "net.minecraft.client.gui.screens.Screen"
    private const val WIDGET_FQN = "net.minecraft.client.gui.components.AbstractWidget"
    private const val SPRITE_FQN = "net.minecraft.client.renderer.texture.TextureAtlasSprite"
    private const val ARMOR_LAYER_FQN = "net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer"
    private const val ITEM_RENDERER_FQN = "net.minecraft.client.renderer.entity.ItemRenderer"
    private const val TOOLTIP_MAP_FIELD = "modporter\$buttonTooltips"

    data class RewriteOutcome(
        val updatedSource: String? = null,
        val changes: List<Change> = emptyList(),
        val refusals: List<RuleRefusal> = emptyList(),
    )

    private fun hasImport(unit: CompilationUnit, fqn: String): Boolean =
        unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }

    private fun ensureImport(unit: CompilationUnit, fqn: String) {
        if (!hasImport(unit, fqn)) unit.addImport(fqn)
    }

    private fun isShadowedType(unit: CompilationUnit, simpleName: String): Boolean =
        unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == simpleName } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString == simpleName }

    private fun resolveRefTypeFqn(expr: Expression): String? = runCatching {
        val t = expr.calculateResolvedType()
        if (t.isReferenceType) t.asReferenceType().qualifiedName else null
    }.getOrNull()

    private fun isExprSubtype(expr: Expression, ancestor: String, sdkIndex: Forge1201BackportSdkIndex?): Boolean =
        runCatching {
            val t = expr.calculateResolvedType()
            if (!t.isReferenceType) return@runCatching false
            val rt = t.asReferenceType()
            rt.qualifiedName == ancestor ||
                sdkIndex?.isSubtype(rt.qualifiedName, ancestor) == true ||
                rt.allAncestors.any { it.qualifiedName == ancestor }
        }.getOrDefault(false)

    private fun isSubtype(fqn: String?, ancestor: String, sdkIndex: Forge1201BackportSdkIndex?): Boolean {
        if (fqn == null) return false
        return fqn == ancestor || sdkIndex?.isSubtype(fqn, ancestor) == true
    }

    private fun isEnclosingClassSubtype(cls: ClassOrInterfaceDeclaration, ancestor: String, sdkIndex: Forge1201BackportSdkIndex?): Boolean =
        runCatching {
            val r = cls.resolve()
            r.qualifiedName == ancestor ||
                sdkIndex?.isSubtype(r.qualifiedName, ancestor) == true ||
                r.allAncestors.any { it.qualifiedName == ancestor }
        }.getOrDefault(false)

    private fun isEnclosingScreen(unit: CompilationUnit, srcIdx: Forge1201BackportSdkIndex?): Boolean {
        val cls = unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().firstOrNull() ?: return false
        if (cls.extendedTypes.any { it.nameAsString in setOf("Screen", "AbstractContainerScreen") }) return true
        return isEnclosingClassSubtype(cls, SCREEN_FQN, srcIdx)
    }

    private fun isEnclosingGuiComponent(unit: CompilationUnit, srcIdx: Forge1201BackportSdkIndex?): Boolean {
        val cls = unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().firstOrNull() ?: return false
        if (cls.extendedTypes.any { it.nameAsString in setOf("GuiComponent", "Screen", "AbstractContainerScreen", "AbstractWidget", "Button", "EditBox") }) return true
        return isEnclosingClassSubtype(cls, GUI_COMPONENT_FQN, srcIdx)
    }

    fun rewrite(
        file: Path,
        unit: CompilationUnit,
        sdkContext: Forge1201BackportSdkContext,
        projectTypeIndex: Forge1201NameResolution.ProjectTypeIndex? = null,
    ): RewriteOutcome {
        val srcIdx = sdkContext.sourceIndex
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        var changed = false

        val hasGuiGraphics = hasImport(unit, GUI_GRAPHICS_FQN)
        val hasButton = hasImport(unit, BUTTON_FQN)
        val hasTooltip = hasImport(unit, TOOLTIP_FQN)
        val hasEditBox = hasImport(unit, EDIT_BOX_FQN)

        if (hasGuiGraphics) {
            if (isShadowedType(unit, "GuiGraphics")) {
                val ggAnalysis = Forge1201NameResolution.analyzeSourceReferences(
                    file = file, unit = unit, srcFqn = GUI_GRAPHICS_FQN,
                    hasExplicitImport = true, hasWildcardImport = false,
                    sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
                )
                if (!ggAnalysis.hasAmbiguity && !ggAnalysis.hasMcRefs &&
                    (ggAnalysis.hasUserRefs || Forge1201NameResolution.hasAnyUnitTypeOrTypeParamDecl(unit, "GuiGraphics"))
                ) {
                    val ggImp = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == GUI_GRAPHICS_FQN }
                    if (ggImp != null) {
                        ggImp.remove()
                        changes += Change(file, ggImp.begin.map { it.line }.orElse(1),
                            "Remove unused 1.20.1 SDK import $GUI_GRAPHICS_FQN (all references bind to project declarations)",
                            GUI_GRAPHICS_FQN, "(removed)", Confidence.HIGH, RULE_GUI_GRAPHICS)
                        changed = true
                    }
                } else {
                    refusals += RuleRefusal(RULE_GUI_GRAPHICS, file, 1,
                        ggAnalysis.ambiguousNodes.firstOrNull()?.second ?: "GuiGraphics is shadowed by a project declaration")
                }
            } else {
                changed = rewriteGuiGraphics(file, unit, sdkContext, projectTypeIndex, changes, refusals) || changed
            }
        }

        if (hasButton || hasTooltip) {
            val tooltipOnlyUnused = hasTooltip && isShadowedType(unit, "Tooltip") && run {
                val ttAnalysis = Forge1201NameResolution.analyzeSourceReferences(
                    file = file, unit = unit, srcFqn = TOOLTIP_FQN,
                    hasExplicitImport = true, hasWildcardImport = false,
                    sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
                )
                if (!ttAnalysis.hasAmbiguity && !ttAnalysis.hasMcRefs &&
                    (ttAnalysis.hasUserRefs || Forge1201NameResolution.hasAnyUnitTypeOrTypeParamDecl(unit, "Tooltip"))
                ) {
                    val ttImp = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == TOOLTIP_FQN }
                    if (ttImp != null) {
                        ttImp.remove()
                        changes += Change(file, ttImp.begin.map { it.line }.orElse(1),
                            "Remove unused 1.20.1 SDK import $TOOLTIP_FQN (all references bind to project declarations)",
                            TOOLTIP_FQN, "(removed)", Confidence.HIGH, RULE_BUTTON_BUILDER)
                        changed = true
                    }
                    true
                } else false
            }
            if (isShadowedType(unit, "Button") || (hasTooltip && !tooltipOnlyUnused && isShadowedType(unit, "Tooltip"))) {
                refusals += RuleRefusal(RULE_BUTTON_BUILDER, file, 1,
                    "Button or Tooltip is shadowed by a project declaration")
            } else {
                changed = rewriteButtonAndTooltip(file, unit, sdkContext, projectTypeIndex, changes, refusals) || changed
            }
        }

        if (hasEditBox) {
            changed = rewriteEditBoxFocus(file, unit, srcIdx, changes) || changed
        }

        // General 1.20.1 -> 1.19.2 client rendering APIs (run even without GuiGraphics import)
        changed = rewriteClientRenderingApis(file, unit, srcIdx, changes) || changed

        if (!changed) return RewriteOutcome(refusals = refusals)
        return RewriteOutcome(updatedSource = unit.toString(), changes = changes, refusals = refusals)
    }

    private fun rewriteGuiGraphics(
        file: Path,
        unit: CompilationUnit,
        sdkContext: Forge1201BackportSdkContext,
        projectTypeIndex: Forge1201NameResolution.ProjectTypeIndex?,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        val srcIdx = sdkContext.sourceIndex
        val poseStackPlan = Forge1201NameResolution.planTargetType(
            file, unit, POSE_STACK_FQN, needExprPosition = false,
            srcSimpleBeingReplaced = "GuiGraphics", sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
        )
        val guiCompPlan = Forge1201NameResolution.planTargetType(
            file, unit, GUI_COMPONENT_FQN, needExprPosition = true,
            sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
        )
        val renderSysPlan = Forge1201NameResolution.planTargetType(
            file, unit, RENDER_SYSTEM_FQN, needExprPosition = true,
            sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
        )
        if (poseStackPlan.mode == Forge1201NameResolution.TargetRefMode.REFUSE) {
            refusals += RuleRefusal(RULE_GUI_GRAPHICS, file, 1, poseStackPlan.reason ?: "PoseStack is shadowed")
            return false
        }
        var changed = false
        var needsGuiComponent = false
        var needsRenderSystem = false
        val inScreen = isEnclosingScreen(unit, srcIdx)
        val inGuiComponent = isEnclosingGuiComponent(unit, srcIdx)

        // Collect GuiGraphics-typed variable/parameter names per method before renaming types
        val guiVars = mutableSetOf<String>()
        for (p in unit.findAll(Parameter::class.java)) {
            if (p.typeAsString == "GuiGraphics" || p.typeAsString == GUI_GRAPHICS_FQN) {
                guiVars += p.nameAsString
            }
        }
        for (v in unit.findAll(VariableDeclarator::class.java)) {
            if (v.typeAsString == "GuiGraphics" || v.typeAsString == GUI_GRAPHICS_FQN) {
                guiVars += v.nameAsString
            }
        }

        // Rewrite GuiGraphics method calls to PoseStack / GuiComponent / RenderSystem
        for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
            val scope = call.scope.orElse(null) ?: continue
            val isGuiReceiver = (scope is NameExpr && scope.nameAsString in guiVars) ||
                resolveRefTypeFqn(scope) == GUI_GRAPHICS_FQN
            if (!isGuiReceiver) continue
            val line = call.begin.map { it.line }.orElse(1)
            val name = call.nameAsString
            val args = call.arguments
            when (name) {
                "pose" -> if (args.isEmpty()) {
                    call.replace(scope.clone())
                    changes += Change(file, line, "Rewrite GuiGraphics.pose() -> PoseStack", "pose()", "PoseStack", Confidence.HIGH, RULE_GUI_GRAPHICS)
                    changed = true
                }
                "drawCenteredString" -> if (args.size == 5) {
                    val newArgs = NodeList<Expression>(scope.clone())
                    args.forEach { newArgs.add(it.clone()) }
                    call.setScope(NameExpr("GuiComponent"))
                    call.setArguments(newArgs)
                    needsGuiComponent = true
                    changes += Change(file, line, "Rewrite GuiGraphics.drawCenteredString -> GuiComponent.drawCenteredString",
                        "drawCenteredString", "GuiComponent.drawCenteredString", Confidence.HIGH, RULE_GUI_GRAPHICS)
                    changed = true
                }
                "drawString" -> if (args.size == 5 || args.size == 6) {
                    val fontExpr = args[0].clone()
                    val textExpr = args[1].clone()
                    val xExpr = args[2].clone()
                    val yExpr = args[3].clone()
                    val colorExpr = args[4].clone()
                    val dropShadow = if (args.size == 6) args[5].toString() != "false" else true
                    if (dropShadow) {
                        call.setScope(NameExpr("GuiComponent"))
                        call.setArguments(NodeList(scope.clone(), fontExpr, textExpr, xExpr, yExpr, colorExpr))
                        needsGuiComponent = true
                    } else {
                        call.setScope(fontExpr)
                        call.setName("draw")
                        call.setArguments(NodeList(scope.clone(), textExpr, xExpr, yExpr, colorExpr))
                    }
                    changes += Change(file, line, "Rewrite GuiGraphics.drawString for 1.19.2",
                        "drawString", if (dropShadow) "GuiComponent.drawString" else "font.draw", Confidence.HIGH, RULE_GUI_GRAPHICS)
                    changed = true
                }
                "fill" -> if (args.size == 5) {
                    val newArgs = NodeList<Expression>(scope.clone())
                    args.forEach { newArgs.add(it.clone()) }
                    call.setScope(NameExpr("GuiComponent"))
                    call.setArguments(newArgs)
                    needsGuiComponent = true
                    changes += Change(file, line, "Rewrite GuiGraphics.fill -> GuiComponent.fill",
                        "fill", "GuiComponent.fill", Confidence.HIGH, RULE_GUI_GRAPHICS)
                    changed = true
                }
                "enableScissor" -> if (args.size == 4) {
                    call.setScope(NameExpr("GuiComponent"))
                    needsGuiComponent = true
                    changes += Change(file, line, "Rewrite GuiGraphics.enableScissor -> GuiComponent.enableScissor",
                        "enableScissor", "GuiComponent.enableScissor", Confidence.HIGH, RULE_GUI_GRAPHICS)
                    changed = true
                }
                "disableScissor" -> if (args.isEmpty()) {
                    call.setScope(NameExpr("GuiComponent"))
                    needsGuiComponent = true
                    changes += Change(file, line, "Rewrite GuiGraphics.disableScissor -> GuiComponent.disableScissor",
                        "disableScissor", "GuiComponent.disableScissor", Confidence.HIGH, RULE_GUI_GRAPHICS)
                    changed = true
                }
                "setColor" -> if (args.size == 4) {
                    call.setScope(NameExpr("RenderSystem"))
                    call.setName("setShaderColor")
                    needsRenderSystem = true
                    changes += Change(file, line, "Rewrite GuiGraphics.setColor -> RenderSystem.setShaderColor",
                        "setColor", "RenderSystem.setShaderColor", Confidence.HIGH, RULE_GUI_GRAPHICS)
                    changed = true
                }
                "renderTooltip" -> if (inScreen && args.size == 4) {
                    call.removeScope()
                    call.setArguments(NodeList(scope.clone(), args[1].clone(), args[2].clone(), args[3].clone()))
                    changes += Change(file, line, "Rewrite GuiGraphics.renderTooltip -> Screen.renderTooltip",
                        "guiGraphics.renderTooltip", "renderTooltip", Confidence.HIGH, RULE_GUI_GRAPHICS)
                    changed = true
                }
                "renderItem" -> if (args.size == 3) {
                    call.setScope(MethodCallExpr(MethodCallExpr(NameExpr("net.minecraft.client.Minecraft"), "getInstance"), "getItemRenderer"))
                    call.setName("renderAndDecorateItem")
                    changes += Change(file, line, "Rewrite GuiGraphics.renderItem -> ItemRenderer.renderAndDecorateItem",
                        "renderItem", "renderAndDecorateItem", Confidence.HIGH, RULE_GUI_GRAPHICS)
                    changed = true
                }
                "fillGradient" -> if (args.size == 6) {
                    if (inGuiComponent) {
                        val fgArgs = NodeList<Expression>(scope.clone())
                        args.forEach { fgArgs.add(it.clone()) }
                        call.setScope(ThisExpr())
                        call.setArguments(fgArgs)
                        changes += Change(file, line, "Rewrite GuiGraphics.fillGradient -> this.fillGradient",
                            "fillGradient", "this.fillGradient", Confidence.HIGH, RULE_GUI_GRAPHICS)
                        changed = true
                    } else {
                        refusals += RuleRefusal(RULE_GUI_GRAPHICS, file, line,
                            "GuiGraphics.fillGradient requires an enclosing GuiComponent/Screen subclass on 1.19.2")
                    }
                }
                "blit" -> {
                    val stmt = call.parentNode.orElse(null) as? ExpressionStmt
                    var block = stmt?.parentNode?.orElse(null) as? BlockStmt
                    if (stmt != null && block == null && args.size in setOf(6, 7, 9, 10, 11)) {
                        val parentStmt = stmt.parentNode.orElse(null)
                        when (parentStmt) {
                            is com.github.javaparser.ast.stmt.IfStmt -> {
                                val wrapped = BlockStmt()
                                if (parentStmt.thenStmt === stmt) {
                                    parentStmt.setThenStmt(wrapped)
                                    wrapped.addStatement(stmt)
                                    block = wrapped
                                } else if (parentStmt.elseStmt.orElse(null) === stmt) {
                                    parentStmt.setElseStmt(wrapped)
                                    wrapped.addStatement(stmt)
                                    block = wrapped
                                }
                            }
                            is com.github.javaparser.ast.stmt.ForStmt -> if (parentStmt.body === stmt) {
                                val wrapped = BlockStmt()
                                parentStmt.setBody(wrapped)
                                wrapped.addStatement(stmt)
                                block = wrapped
                            }
                            is com.github.javaparser.ast.stmt.ForEachStmt -> if (parentStmt.body === stmt) {
                                val wrapped = BlockStmt()
                                parentStmt.setBody(wrapped)
                                wrapped.addStatement(stmt)
                                block = wrapped
                            }
                            is com.github.javaparser.ast.stmt.WhileStmt -> if (parentStmt.body === stmt) {
                                val wrapped = BlockStmt()
                                parentStmt.setBody(wrapped)
                                wrapped.addStatement(stmt)
                                block = wrapped
                            }
                        }
                    }
                    if (stmt != null && block != null && args.size in setOf(6, 7, 9, 10, 11)) {
                        val idx = block.statements.indexOf(stmt)
                        when (args.size) {
                            6 -> {
                                // blit(x, y, blitOffset, width, height, sprite)
                                val blitArgs = NodeList<Expression>(scope.clone())
                                args.forEach { blitArgs.add(it.clone()) }
                                call.setScope(NameExpr("GuiComponent"))
                                call.setArguments(blitArgs)
                                needsGuiComponent = true
                                changes += Change(file, line, "Rewrite GuiGraphics.blit(sprite) -> GuiComponent.blit",
                                    "blit", "GuiComponent.blit", Confidence.HIGH, RULE_GUI_GRAPHICS)
                                changed = true
                            }
                            10 -> {
                                val arg0Type = resolveRefTypeFqn(args[0])
                                val arg5Type = resolveRefTypeFqn(args[5])
                                val isTexBlit = arg0Type == "net.minecraft.resources.ResourceLocation"
                                val isSpriteRgba = arg5Type == "net.minecraft.client.renderer.texture.TextureAtlasSprite" || !isTexBlit
                                if (isSpriteRgba) {
                                    // blit(x, y, blitOffset, width, height, sprite, r, g, b, a)
                                    val setColor = ExpressionStmt(MethodCallExpr(
                                        NameExpr("RenderSystem"), "setShaderColor",
                                        NodeList(args[6].clone(), args[7].clone(), args[8].clone(), args[9].clone()),
                                    ))
                                    val resetColor = ExpressionStmt(MethodCallExpr(
                                        NameExpr("RenderSystem"), "setShaderColor",
                                        NodeList(
                                            com.github.javaparser.ast.expr.DoubleLiteralExpr("1.0F"),
                                            com.github.javaparser.ast.expr.DoubleLiteralExpr("1.0F"),
                                            com.github.javaparser.ast.expr.DoubleLiteralExpr("1.0F"),
                                            com.github.javaparser.ast.expr.DoubleLiteralExpr("1.0F"),
                                        ),
                                    ))
                                    val blitArgs = NodeList<Expression>(scope.clone())
                                    for (i in 0 until 6) blitArgs.add(args[i].clone())
                                    call.setScope(NameExpr("GuiComponent"))
                                    call.setArguments(blitArgs)
                                    if (idx >= 0) {
                                        block.statements.add(idx, setColor)
                                        block.statements.add(idx + 2, resetColor)
                                    }
                                    needsRenderSystem = true
                                    needsGuiComponent = true
                                    changes += Change(file, line, "Rewrite GuiGraphics.blit(sprite, rgba) -> RenderSystem.setShaderColor + GuiComponent.blit",
                                        "blit", "GuiComponent.blit", Confidence.HIGH, RULE_GUI_GRAPHICS)
                                    changed = true
                                } else {
                                    // blit(tex, x, y, blitOffset, u, v, w, h, tw, th)
                                    val texExpr = args[0].clone()
                                    val bindCall = ExpressionStmt(MethodCallExpr(
                                        NameExpr("RenderSystem"), "setShaderTexture",
                                        NodeList(com.github.javaparser.ast.expr.IntegerLiteralExpr("0"), texExpr),
                                    ))
                                    val blitArgs = NodeList<Expression>(scope.clone())
                                    for (i in 1 until 10) blitArgs.add(args[i].clone())
                                    call.setScope(NameExpr("GuiComponent"))
                                    call.setArguments(blitArgs)
                                    if (idx >= 0) block.statements.add(idx, bindCall)
                                    needsRenderSystem = true
                                    needsGuiComponent = true
                                    changes += Change(file, line, "Rewrite GuiGraphics.blit(tex, 10 args) -> RenderSystem.setShaderTexture + GuiComponent.blit",
                                        "blit", "GuiComponent.blit", Confidence.HIGH, RULE_GUI_GRAPHICS)
                                    changed = true
                                }
                            }
                            7 -> {
                                // 7 args: blit(tex, x, y, u, v, w, h) — instance method on GuiComponent in 1.19.2!
                                val texExpr = args[0].clone()
                                val bindCall = ExpressionStmt(MethodCallExpr(
                                    NameExpr("RenderSystem"), "setShaderTexture",
                                    NodeList(com.github.javaparser.ast.expr.IntegerLiteralExpr("0"), texExpr),
                                ))
                                if (inGuiComponent) {
                                    val blitArgs = NodeList<Expression>(scope.clone())
                                    for (i in 1 until 7) blitArgs.add(args[i].clone())
                                    call.setScope(ThisExpr())
                                    call.setArguments(blitArgs)
                                    if (idx >= 0) block.statements.add(idx, bindCall)
                                    needsRenderSystem = true
                                    changes += Change(file, line, "Rewrite GuiGraphics.blit(tex, 7 args) -> RenderSystem.setShaderTexture + this.blit",
                                        "blit", "this.blit", Confidence.HIGH, RULE_GUI_GRAPHICS)
                                    changed = true
                                } else {
                                    val blitArgs = NodeList<Expression>(
                                        scope.clone(),
                                        args[1].clone(),
                                        args[2].clone(),
                                        com.github.javaparser.ast.expr.IntegerLiteralExpr("0"),
                                        CastExpr(PrimitiveType.floatType(), args[3].clone()),
                                        CastExpr(PrimitiveType.floatType(), args[4].clone()),
                                        args[5].clone(),
                                        args[6].clone(),
                                        com.github.javaparser.ast.expr.IntegerLiteralExpr("256"),
                                        com.github.javaparser.ast.expr.IntegerLiteralExpr("256"),
                                    )
                                    call.setScope(NameExpr("GuiComponent"))
                                    call.setArguments(blitArgs)
                                    if (idx >= 0) block.statements.add(idx, bindCall)
                                    needsRenderSystem = true
                                    needsGuiComponent = true
                                    changes += Change(file, line, "Rewrite GuiGraphics.blit(tex, 7 args) -> RenderSystem.setShaderTexture + static GuiComponent.blit(..., 256, 256)",
                                        "blit", "GuiComponent.blit", Confidence.HIGH, RULE_GUI_GRAPHICS)
                                    changed = true
                                }
                            }
                            else -> {
                                // 9 or 11 args: blit(tex, ...)
                                val texExpr = args[0].clone()
                                val bindCall = ExpressionStmt(MethodCallExpr(
                                    NameExpr("RenderSystem"), "setShaderTexture",
                                    NodeList(com.github.javaparser.ast.expr.IntegerLiteralExpr("0"), texExpr),
                                ))
                                val blitArgs = NodeList<Expression>(scope.clone())
                                for (i in 1 until args.size) blitArgs.add(args[i].clone())
                                call.setScope(NameExpr("GuiComponent"))
                                call.setArguments(blitArgs)
                                if (idx >= 0) block.statements.add(idx, bindCall)
                                needsRenderSystem = true
                                needsGuiComponent = true
                                changes += Change(file, line, "Rewrite GuiGraphics.blit -> RenderSystem.setShaderTexture + GuiComponent.blit",
                                    "blit", "GuiComponent.blit", Confidence.HIGH, RULE_GUI_GRAPHICS)
                                changed = true
                            }
                        }
                    } else {
                        refusals += RuleRefusal(RULE_GUI_GRAPHICS, file, line,
                            "Non-statement or unsupported GuiGraphics.blit overload (${args.size} args)")
                    }
                }
            }
        }

        // Rewrite AbstractWidget.getX/getY FIRST so nested calls inside setX/setY args are lowered before cloning!
        for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
            if ((call.nameAsString == "getX" || call.nameAsString == "getY") && call.arguments.isEmpty()) {
                val scope = call.scope.orElse(null)
                val isWidget = if (scope != null && scope !is ThisExpr) {
                    isExprSubtype(scope, WIDGET_FQN, srcIdx)
                } else {
                    val cls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    cls != null && (cls.extendedTypes.any { t -> t.nameAsString in setOf("AbstractWidget", "Button", "EditBox") } ||
                        isEnclosingClassSubtype(cls, WIDGET_FQN, srcIdx))
                }
                if (isWidget) {
                    val fieldName = if (call.nameAsString == "getX") "x" else "y"
                    val recv = scope?.clone() ?: ThisExpr()
                    call.replace(FieldAccessExpr(recv, fieldName))
                    changes += Change(file, call.begin.map { it.line }.orElse(1),
                        "Rewrite AbstractWidget.${call.nameAsString}() -> .$fieldName",
                        "${call.nameAsString}()", ".$fieldName", Confidence.HIGH, RULE_GUI_GRAPHICS)
                    changed = true
                }
            }
        }
        // Rewrite AbstractWidget.renderWidget -> renderButton (super calls) and setX/setY -> field assignment
        for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString == "renderWidget" && call.arguments.size == 4 &&
                call.scope.orElse(null) is com.github.javaparser.ast.expr.SuperExpr
            ) {
                call.setName("renderButton")
                changes += Change(file, call.begin.map { it.line }.orElse(1),
                    "Rewrite super.renderWidget -> super.renderButton",
                    "super.renderWidget", "super.renderButton", Confidence.HIGH, RULE_GUI_GRAPHICS)
                changed = true
            } else if ((call.nameAsString == "setX" || call.nameAsString == "setY") && call.arguments.size == 1 &&
                call.parentNode.orElse(null) is ExpressionStmt
            ) {
                val scope = call.scope.orElse(null)
                val isWidget = if (scope != null && scope !is ThisExpr) {
                    isExprSubtype(scope, WIDGET_FQN, srcIdx)
                } else {
                    val cls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    cls != null && (cls.extendedTypes.any { t -> t.nameAsString in setOf("AbstractWidget", "Button", "EditBox") } ||
                        isEnclosingClassSubtype(cls, WIDGET_FQN, srcIdx))
                }
                if (isWidget) {
                    val fieldName = if (call.nameAsString == "setX") "x" else "y"
                    val recv = scope?.clone() ?: ThisExpr()
                    call.replace(AssignExpr(FieldAccessExpr(recv, fieldName), call.getArgument(0).clone(), AssignExpr.Operator.ASSIGN))
                    changes += Change(file, call.begin.map { it.line }.orElse(1),
                        "Rewrite AbstractWidget.${call.nameAsString}(v) -> .$fieldName = v",
                        "${call.nameAsString}()", ".$fieldName =", Confidence.HIGH, RULE_GUI_GRAPHICS)
                    changed = true
                }
            }
        }
        for (md in unit.findAll(MethodDeclaration::class.java).toList()) {
            if (md.nameAsString == "renderWidget" && md.parameters.size == 4 &&
                md.parameters[0].typeAsString.let { it == "GuiGraphics" || it == GUI_GRAPHICS_FQN }
            ) {
                val cls = md.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val ownerFqn = cls?.let { runCatching { it.resolve().qualifiedName }.getOrNull() }
                val isWidget = cls?.extendedTypes?.any { it.nameAsString in setOf("AbstractWidget", "Button", "EditBox") } == true ||
                    isSubtype(ownerFqn, WIDGET_FQN, srcIdx)
                if (isWidget) {
                    md.setName("renderButton")
                    changes += Change(file, md.begin.map { it.line }.orElse(1),
                        "Rewrite AbstractWidget.renderWidget -> renderButton",
                        "renderWidget", "renderButton", Confidence.HIGH, RULE_GUI_GRAPHICS)
                    changed = true
                }
            }
        }

        // Rename GuiGraphics type refs -> PoseStack (or FQN if PoseStack is shadowed)
        for (t in unit.findAll(ClassOrInterfaceType::class.java).toList()) {
            if (t.nameAsString == "GuiGraphics" && (!t.scope.isPresent || t.toString() == GUI_GRAPHICS_FQN)) {
                Forge1201NameResolution.applyTypeTarget(t, poseStackPlan.refText)
                changes += Change(file, t.begin.map { it.line }.orElse(1),
                    "Rename type GuiGraphics -> ${poseStackPlan.refText}", "GuiGraphics", poseStackPlan.refText, Confidence.HIGH, RULE_GUI_GRAPHICS)
                changed = true
            }
        }

        // Rebind emitted GuiComponent / RenderSystem static qualifiers to FQN when shadowed
        if (needsGuiComponent && guiCompPlan.mode == Forge1201NameResolution.TargetRefMode.REFUSE) {
            refusals += RuleRefusal(RULE_GUI_GRAPHICS, file, 1, guiCompPlan.reason ?: "GuiComponent is shadowed")
            return false
        }
        if (needsRenderSystem && renderSysPlan.mode == Forge1201NameResolution.TargetRefMode.REFUSE) {
            refusals += RuleRefusal(RULE_GUI_GRAPHICS, file, 1, renderSysPlan.reason ?: "RenderSystem is shadowed")
            return false
        }
        if (needsGuiComponent && guiCompPlan.mode == Forge1201NameResolution.TargetRefMode.USE_FQN) {
            unit.findAll(MethodCallExpr::class.java).forEach { mc ->
                val sc = mc.scope.orElse(null)
                if (sc is NameExpr && sc.nameAsString == "GuiComponent") {
                    mc.setScope(Forge1201NameResolution.parseExprNode(GUI_COMPONENT_FQN))
                }
            }
            needsGuiComponent = false
        }
        if (needsRenderSystem && renderSysPlan.mode == Forge1201NameResolution.TargetRefMode.USE_FQN) {
            unit.findAll(MethodCallExpr::class.java).forEach { mc ->
                val sc = mc.scope.orElse(null)
                if (sc is NameExpr && sc.nameAsString == "RenderSystem") {
                    mc.setScope(Forge1201NameResolution.parseExprNode(RENDER_SYSTEM_FQN))
                }
            }
            needsRenderSystem = false
        }

        val imp = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == GUI_GRAPHICS_FQN }
        if (imp != null) {
            if (poseStackPlan.mode == Forge1201NameResolution.TargetRefMode.USE_FQN) {
                imp.remove()
            } else if (!hasImport(unit, POSE_STACK_FQN)) {
                imp.setName(POSE_STACK_FQN)
            } else {
                imp.remove()
            }
            changed = true
        }
        if (needsGuiComponent) ensureImport(unit, GUI_COMPONENT_FQN)
        if (needsRenderSystem) ensureImport(unit, RENDER_SYSTEM_FQN)
        return changed
    }

    private fun rewriteButtonAndTooltip(
        file: Path,
        unit: CompilationUnit,
        sdkContext: Forge1201BackportSdkContext,
        projectTypeIndex: Forge1201NameResolution.ProjectTypeIndex?,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        val srcIdx = sdkContext.sourceIndex
        var changed = false
        val inScreen = isEnclosingScreen(unit, srcIdx)
        val screenClass = if (inScreen) unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().firstOrNull() else null

        // Collect helper methods returning Tooltip.create(expr) cleanly (e.g. private Tooltip getButtonTooltip(...))
        val tooltipHelpers = mutableMapOf<String, MethodDeclaration>()
        for (md in unit.findAll(MethodDeclaration::class.java).toList()) {
            if (md.typeAsString == "Tooltip") {
                val ret = md.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt
                val expr = ret?.expression?.orElse(null) as? MethodCallExpr
                if (expr != null && expr.scope.orElse(null)?.toString() == "Tooltip" &&
                    expr.nameAsString == "create" && expr.arguments.size == 1
                ) {
                    val compPlan = Forge1201NameResolution.planTargetType(
                        file, unit, "net.minecraft.network.chat.Component", needExprPosition = false,
                        srcSimpleBeingReplaced = "Tooltip", sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
                    )
                    if (compPlan.mode == Forge1201NameResolution.TargetRefMode.REFUSE) {
                        refusals += RuleRefusal(RULE_BUTTON_BUILDER, file, md.begin.map { it.line }.orElse(1),
                            compPlan.reason ?: "Component is shadowed")
                        continue
                    }
                    md.setType(Forge1201NameResolution.parseTypeNode(compPlan.refText))
                    ret.setExpression(expr.getArgument(0).clone())
                    tooltipHelpers[md.nameAsString] = md
                    changes += Change(file, md.begin.map { it.line }.orElse(1),
                        "Lower Tooltip helper ${md.nameAsString} -> ${compPlan.refText}",
                        "Tooltip", compPlan.refText, Confidence.HIGH, RULE_BUTTON_BUILDER)
                    changed = true
                }
            }
        }

        fun unwrapTooltipExpr(expr: Expression): Expression? = when {
            expr is MethodCallExpr && expr.scope.orElse(null)?.toString() == "Tooltip" &&
                expr.nameAsString == "create" && expr.arguments.size == 1 -> expr.getArgument(0).clone()
            expr is MethodCallExpr && !expr.scope.isPresent && expr.nameAsString in tooltipHelpers -> expr.clone()
            expr is NullLiteralExpr -> expr.clone()
            else -> null
        }

        var needsTooltipMap = false

        // Lower Button.builder(msg, onPress).pos/.size/.bounds/.tooltip/.build()
        for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "build" || call.arguments.isNotEmpty()) continue
            val chain = mutableListOf<MethodCallExpr>()
            var cur: Expression? = call.scope.orElse(null)
            while (cur is MethodCallExpr) {
                chain += cur
                cur = cur.scope.orElse(null)
            }
            val root = chain.lastOrNull() ?: continue
            if (root.nameAsString != "builder" || root.scope.orElse(null)?.toString() != "Button" || root.arguments.size != 2) {
                continue
            }
            var x: Expression? = null
            var y: Expression? = null
            var w: Expression? = null
            var h: Expression? = null
            var tip: Expression? = null
            var ok = true
            for (step in chain.dropLast(1).asReversed()) {
                when (step.nameAsString) {
                    "pos" -> if (step.arguments.size == 2) { x = step.getArgument(0); y = step.getArgument(1) } else ok = false
                    "size" -> if (step.arguments.size == 2) { w = step.getArgument(0); h = step.getArgument(1) } else ok = false
                    "bounds" -> if (step.arguments.size == 4) {
                        x = step.getArgument(0); y = step.getArgument(1); w = step.getArgument(2); h = step.getArgument(3)
                    } else ok = false
                    "tooltip" -> if (step.arguments.size == 1) {
                        val unwrapped = unwrapTooltipExpr(step.getArgument(0))
                        if (unwrapped != null) tip = unwrapped else ok = false
                    } else ok = false
                    else -> ok = false
                }
            }
            val line = call.begin.map { it.line }.orElse(1)
            if (!ok || x == null || y == null || w == null || h == null) {
                refusals += RuleRefusal(RULE_BUTTON_BUILDER, file, line,
                    "Unsupported Button.builder() chain shape for Forge 1.19.2")
                continue
            }
            val msg = root.getArgument(0).clone()
            val onPress = root.getArgument(1).clone()
            val ctorArgs = NodeList<Expression>(x.clone(), y.clone(), w.clone(), h.clone(), msg, onPress)
            if (tip != null && screenClass != null) {
                needsTooltipMap = true
                val onTooltipLambda = LambdaExpr(
                    NodeList(
                        Parameter(UnknownType(), "modporter\$btn"),
                        Parameter(UnknownType(), "modporter\$pose"),
                        Parameter(UnknownType(), "modporter\$mx"),
                        Parameter(UnknownType(), "modporter\$my"),
                    ),
                    BlockStmt(NodeList(
                        com.github.javaparser.ast.stmt.ExpressionStmt(
                            com.github.javaparser.ast.expr.VariableDeclarationExpr(
                                VariableDeclarator(
                                    ClassOrInterfaceType(null, "Component"), "modporter\$tip",
                                    MethodCallExpr(NameExpr(TOOLTIP_MAP_FIELD), "get", NodeList(NameExpr("modporter\$btn")))
                                )
                            )
                        ),
                        IfStmt(
                            BinaryExpr(NameExpr("modporter\$tip"), NullLiteralExpr(), BinaryExpr.Operator.NOT_EQUALS),
                            BlockStmt(NodeList(ExpressionStmt(MethodCallExpr(
                                null, "renderTooltip",
                                NodeList(NameExpr("modporter\$pose"), NameExpr("modporter\$tip"), NameExpr("modporter\$mx"), NameExpr("modporter\$my"))
                            )))),
                            null,
                        ),
                    )),
                    true,
                )
                ctorArgs.add(onTooltipLambda)
                val creation = ObjectCreationExpr(null, ClassOrInterfaceType(null, "Button"), ctorArgs)
                val parentVar = call.parentNode.orElse(null) as? VariableDeclarator
                val varDeclStmt = parentVar?.parentNode?.orElse(null)?.parentNode?.orElse(null) as? ExpressionStmt
                val block = varDeclStmt?.parentNode?.orElse(null) as? BlockStmt
                if (parentVar != null && varDeclStmt != null && block != null) {
                    call.replace(creation)
                    val idx = block.statements.indexOf(varDeclStmt)
                    if (idx >= 0) {
                        block.statements.add(idx + 1, ExpressionStmt(MethodCallExpr(
                            NameExpr(TOOLTIP_MAP_FIELD), "put", NodeList(NameExpr(parentVar.nameAsString), tip)
                        )))
                    }
                } else {
                    call.replace(creation)
                }
            } else {
                call.replace(ObjectCreationExpr(null, ClassOrInterfaceType(null, "Button"), ctorArgs))
            }
            changes += Change(file, line, "Rewrite Button.builder() -> new Button(...)",
                "Button.builder()", "new Button", Confidence.HIGH, RULE_BUTTON_BUILDER)
            changed = true
        }

        // Rewrite button.setTooltip(expr) inside Screen subclasses using IdentityHashMap,
        // or inside Button subclasses using a local Component field + OnTooltip lambda.
        val buttonSubclass = if (!inScreen) {
            unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().firstOrNull { cls ->
                cls.extendedTypes.any { it.nameAsString == "Button" }
            }
        } else null
        var needsButtonTooltipField = false
        for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "setTooltip" || call.arguments.size != 1) continue
            val scope = call.scope.orElse(null) ?: continue
            val unwrapped = unwrapTooltipExpr(call.getArgument(0)) ?: continue
            if (screenClass != null) {
                needsTooltipMap = true
                val replacement = MethodCallExpr(
                    NameExpr(TOOLTIP_MAP_FIELD), "put", NodeList(scope.clone(), unwrapped)
                )
                call.replace(replacement)
                changes += Change(file, call.begin.map { it.line }.orElse(1),
                    "Rewrite button.setTooltip -> screen tooltip map put",
                    "setTooltip", "$TOOLTIP_MAP_FIELD.put", Confidence.HIGH, RULE_BUTTON_BUILDER)
                changed = true
            } else if (buttonSubclass != null && scope is com.github.javaparser.ast.expr.ThisExpr) {
                needsButtonTooltipField = true
                val assign = com.github.javaparser.ast.expr.AssignExpr(
                    com.github.javaparser.ast.expr.FieldAccessExpr(com.github.javaparser.ast.expr.ThisExpr(), "modporter\$tooltip"),
                    unwrapped,
                    com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN,
                )
                call.replace(assign)
                changes += Change(file, call.begin.map { it.line }.orElse(1),
                    "Rewrite Button subclass this.setTooltip -> modporter\$tooltip field",
                    "setTooltip", "modporter\$tooltip", Confidence.HIGH, RULE_BUTTON_BUILDER)
                changed = true
            }
        }

        // Strip trailing DEFAULT_NARRATION from Button subclass super(x, y, w, h, msg, onPress, DEFAULT_NARRATION)
        if (buttonSubclass != null) {
            for (ctorCall in buttonSubclass.findAll(com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt::class.java).toList()) {
                if (!ctorCall.isThis && ctorCall.arguments.size == 7 &&
                    ctorCall.getArgument(6).toString() == "DEFAULT_NARRATION"
                ) {
                    if (needsButtonTooltipField) {
                        val subName = buttonSubclass.nameAsString
                        val castExpr = com.github.javaparser.ast.expr.EnclosedExpr(
                            CastExpr(ClassOrInterfaceType(null, subName), NameExpr("modporter\$btn"))
                        )
                        val tipAccess = FieldAccessExpr(castExpr.clone(), "modporter\$tooltip")
                        val tipCond = BinaryExpr(
                            com.github.javaparser.ast.expr.InstanceOfExpr(NameExpr("modporter\$btn"), ClassOrInterfaceType(null, subName)),
                            BinaryExpr(tipAccess.clone(), NullLiteralExpr(), BinaryExpr.Operator.NOT_EQUALS),
                            BinaryExpr.Operator.AND,
                        )
                        val onTooltip = LambdaExpr(
                            NodeList(
                                Parameter(UnknownType(), "modporter\$btn"),
                                Parameter(UnknownType(), "modporter\$pose"),
                                Parameter(UnknownType(), "modporter\$mx"),
                                Parameter(UnknownType(), "modporter\$my"),
                            ),
                            BlockStmt(NodeList(
                                IfStmt(
                                    tipCond,
                                    BlockStmt(NodeList(
                                        ExpressionStmt(com.github.javaparser.ast.expr.VariableDeclarationExpr(
                                            VariableDeclarator(
                                                ClassOrInterfaceType(null, "net.minecraft.client.gui.screens.Screen"),
                                                "modporter\$scr",
                                                com.github.javaparser.ast.expr.FieldAccessExpr(
                                                    MethodCallExpr(NameExpr("net.minecraft.client.Minecraft"), "getInstance"),
                                                    "screen"
                                                )
                                            )
                                        ))
                                    )),
                                    null,
                                )
                            )),
                            true,
                        )
                        // Properly call modporter$scr.renderTooltip if non-null
                        val tipIf = (onTooltip.body as BlockStmt).statements[0] as IfStmt
                        (tipIf.thenStmt as BlockStmt).statements.add(IfStmt(
                            BinaryExpr(NameExpr("modporter\$scr"), NullLiteralExpr(), BinaryExpr.Operator.NOT_EQUALS),
                            BlockStmt(NodeList(ExpressionStmt(MethodCallExpr(
                                NameExpr("modporter\$scr"), "renderTooltip",
                                NodeList(NameExpr("modporter\$pose"), tipAccess, NameExpr("modporter\$mx"), NameExpr("modporter\$my"))
                            )))),
                            null,
                        ))
                        ctorCall.setArgument(6, onTooltip)
                    } else {
                        ctorCall.arguments.removeAt(6)
                    }
                    changes += Change(file, ctorCall.begin.map { it.line }.orElse(1),
                        "Adapt 7-arg Button super(..., DEFAULT_NARRATION) for Forge 1.19.2",
                        "super(..., DEFAULT_NARRATION)", "super(...)", Confidence.HIGH, RULE_BUTTON_BUILDER)
                    changed = true
                }
            }
            if (needsButtonTooltipField && buttonSubclass.fields.none { f -> f.variables.any { it.nameAsString == "modporter\$tooltip" } }) {
                ensureImport(unit, "net.minecraft.network.chat.Component")
                buttonSubclass.addField(
                    "Component", "modporter\$tooltip", com.github.javaparser.ast.Modifier.Keyword.PRIVATE
                )
            }
        }

        if (needsTooltipMap && screenClass != null &&
            screenClass.fields.none { f -> f.variables.any { it.nameAsString == TOOLTIP_MAP_FIELD } }
        ) {
            ensureImport(unit, "net.minecraft.network.chat.Component")
            screenClass.addFieldWithInitializer(
                "java.util.Map<Button, Component>",
                TOOLTIP_MAP_FIELD,
                ObjectCreationExpr(null, ClassOrInterfaceType(null, "java.util.IdentityHashMap<>"), NodeList()),
                com.github.javaparser.ast.Modifier.Keyword.PRIVATE,
                com.github.javaparser.ast.Modifier.Keyword.FINAL,
            )
            changed = true
        }

        // Remove Tooltip import if no longer referenced
        if (unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == TOOLTIP_FQN }) {
            val stillUsed = unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "Tooltip" } ||
                unit.findAll(NameExpr::class.java).any { it.nameAsString == "Tooltip" }
            if (!stillUsed) {
                unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == TOOLTIP_FQN }.forEach { it.remove() }
                changed = true
            }
        }
        return changed
    }

    private fun rewriteClientRenderingApis(
        file: Path,
        unit: CompilationUnit,
        srcIdx: Forge1201BackportSdkIndex?,
        changes: MutableList<Change>,
    ): Boolean {
        var changed = false

        for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
            val name = call.nameAsString
            if ((name == "width" || name == "height") && call.arguments.isEmpty()) {
                val contentsCall = call.scope.orElse(null) as? MethodCallExpr ?: continue
                if (contentsCall.nameAsString != "contents" || contentsCall.arguments.isNotEmpty()) continue
                val spriteExpr = contentsCall.scope.orElse(null) ?: continue
                if (!isExprSubtype(spriteExpr, SPRITE_FQN, srcIdx)) continue
                val replacementName = if (name == "width") "getWidth" else "getHeight"
                call.replace(MethodCallExpr(spriteExpr.clone(), replacementName))
                changes += Change(file, call.begin.map { it.line }.orElse(1),
                    "Rewrite TextureAtlasSprite.contents().$name() -> $replacementName()",
                    "contents().$name()", "$replacementName()", Confidence.HIGH, RULE_GUI_GRAPHICS)
                changed = true
            } else if (name == "atlasLocation" && call.arguments.isEmpty()) {
                val spriteExpr = call.scope.orElse(null) ?: continue
                if (!isExprSubtype(spriteExpr, SPRITE_FQN, srcIdx)) continue
                call.replace(MethodCallExpr(MethodCallExpr(spriteExpr.clone(), "atlas"), "location"))
                changes += Change(file, call.begin.map { it.line }.orElse(1),
                    "Rewrite TextureAtlasSprite.atlasLocation() -> atlas().location()",
                    "atlasLocation()", "atlas().location()", Confidence.HIGH, RULE_GUI_GRAPHICS)
                changed = true
            }
        }

        if (hasImport(unit, ARMOR_LAYER_FQN) && !isShadowedType(unit, "HumanoidArmorLayer")) {
            for (creation in unit.findAll(ObjectCreationExpr::class.java).toList()) {
                if (creation.arguments.size != 4) continue
                val tName = creation.type.nameAsString
                if (tName != "HumanoidArmorLayer") continue
                val arg3 = creation.getArgument(3)
                val pure = arg3 is NullLiteralExpr || arg3 is NameExpr || arg3 is FieldAccessExpr ||
                    (arg3 is MethodCallExpr && arg3.nameAsString == "getModelManager" && arg3.arguments.isEmpty())
                if (!pure) continue
                creation.arguments.removeAt(3)
                changes += Change(file, creation.begin.map { it.line }.orElse(1),
                    "Lower 4-arg HumanoidArmorLayer ctor -> 3-arg 1.19.2 ctor",
                    "new HumanoidArmorLayer(4 args)", "new HumanoidArmorLayer(3 args)", Confidence.HIGH, RULE_GUI_GRAPHICS)
                changed = true
            }
        }

        for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "renderStatic" || call.arguments.size != 8) continue
            val scope = call.scope.orElse(null) ?: continue
            if (!isExprSubtype(scope, ITEM_RENDERER_FQN, srcIdx)) continue
            val levelArg = call.getArgument(6)
            val pure = levelArg is NullLiteralExpr || levelArg is NameExpr || levelArg is FieldAccessExpr ||
                (levelArg is MethodCallExpr && levelArg.nameAsString in setOf("level", "getLevel") && levelArg.arguments.isEmpty())
            if (!pure) continue
            call.arguments.removeAt(6)
            changes += Change(file, call.begin.map { it.line }.orElse(1),
                "Lower 8-arg ItemRenderer.renderStatic -> 7-arg 1.19.2 overload (drop Level)",
                "renderStatic(8 args)", "renderStatic(7 args)", Confidence.HIGH, RULE_GUI_GRAPHICS)
            changed = true
        }

        // ClientTooltipComponent.renderImage(Font, int, int, PoseStack|GuiGraphics) -> 6-arg 1.19.2 signature
        for (md in unit.findAll(MethodDeclaration::class.java).toList()) {
            if (md.nameAsString != "renderImage" || md.parameters.size != 4) continue
            val ownerCls = md.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            val isTooltipComponent = ownerCls.implementedTypes.any { it.nameAsString == "ClientTooltipComponent" } ||
                isSubtype(runCatching { ownerCls.resolve().qualifiedName }.getOrNull(), "net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent", srcIdx)
            if (!isTooltipComponent) continue
            val p3Type = md.parameters[3].typeAsString.substringAfterLast('.')
            if (p3Type != "PoseStack" && p3Type != "GuiGraphics") continue
            if (p3Type == "GuiGraphics") {
                md.parameters[3].setType("PoseStack")
                ensureImport(unit, POSE_STACK_FQN)
            }
            md.addParameter("net.minecraft.client.renderer.entity.ItemRenderer", "modporter\$itemRenderer")
            md.addParameter("int", "modporter\$blitOffset")
            changes += Change(
                file, md.begin.map { it.line }.orElse(1),
                "Lower ClientTooltipComponent.renderImage (4 args) -> 6-arg 1.19.2 signature",
                "renderImage(Font, int, int, $p3Type)", "renderImage(Font, int, int, PoseStack, ItemRenderer, int)",
                Confidence.HIGH, RULE_GUI_GRAPHICS,
            )
            changed = true
        }

        // LanguageManager.getSelected() returns LanguageInfo on 1.19.2 instead of String
        val primaryClass = unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().firstOrNull()
        var needsSelectedLangHelper = false
        for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "getSelected" || call.arguments.isNotEmpty()) continue
            val parent = call.parentNode.orElse(null)
            if (parent is MethodCallExpr && parent.scope.orElse(null) === call && parent.nameAsString == "getCode") continue
            val scope = call.scope.orElse(null) ?: continue
            val isLangMgr = isExprSubtype(scope, "net.minecraft.client.resources.language.LanguageManager", srcIdx) ||
                (scope is MethodCallExpr && scope.nameAsString == "getLanguageManager" && scope.arguments.isEmpty())
            if (!isLangMgr || primaryClass == null) continue
            call.replace(MethodCallExpr(null, "modporter\$selectedLangCode", NodeList(scope.clone())))
            needsSelectedLangHelper = true
            changes += Change(
                file, call.begin.map { it.line }.orElse(1),
                "Rewrite LanguageManager.getSelected() -> null-safe getCode() helper",
                "getSelected()", "modporter\$selectedLangCode(...)", Confidence.HIGH, RULE_GUI_GRAPHICS,
            )
            changed = true
        }
        if (needsSelectedLangHelper && primaryClass != null && primaryClass.methods.none { it.nameAsString == "modporter\$selectedLangCode" }) {
            primaryClass.addMember(com.github.javaparser.StaticJavaParser.parseMethodDeclaration(
                """private static String modporter${'$'}selectedLangCode(net.minecraft.client.resources.language.LanguageManager lm) { net.minecraft.client.resources.language.LanguageInfo info = lm == null ? null : lm.getSelected(); return info != null ? info.getCode() : null; }"""
            ))
        }

        // AbstractWidget.getX/getY/setX/setY -> .x / .y (works even without GuiGraphics import)
        val hasWidgetImport = hasImport(unit, WIDGET_FQN) || hasImport(unit, BUTTON_FQN) || hasImport(unit, EDIT_BOX_FQN) ||
            unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "net.minecraft.client.gui.components" }
        val widgetVarNames = if (hasWidgetImport) buildSet {
            for (p in unit.findAll(Parameter::class.java)) {
                val t = p.typeAsString.substringAfterLast('.')
                if (t in setOf("AbstractWidget", "Button", "EditBox") || t.endsWith("Button")) add(p.nameAsString)
            }
            for (v in unit.findAll(VariableDeclarator::class.java)) {
                val t = v.typeAsString.substringAfterLast('.')
                if (t in setOf("AbstractWidget", "Button", "EditBox") || t.endsWith("Button")) add(v.nameAsString)
            }
        } else emptySet()
        for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
            val nm = call.nameAsString
            if (nm in setOf("getX", "getY") && call.arguments.isEmpty()) {
                val scope = call.scope.orElse(null)
                val isWidget = if (scope != null && scope !is ThisExpr) {
                    isExprSubtype(scope, WIDGET_FQN, srcIdx) || (scope is NameExpr && scope.nameAsString in widgetVarNames)
                } else {
                    val cls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    cls != null && (cls.extendedTypes.any { t -> t.nameAsString in setOf("AbstractWidget", "Button", "EditBox") } ||
                        isEnclosingClassSubtype(cls, WIDGET_FQN, srcIdx))
                }
                if (isWidget) {
                    val fieldName = if (nm == "getX") "x" else "y"
                    val recv = scope?.clone() ?: ThisExpr()
                    call.replace(FieldAccessExpr(recv, fieldName))
                    changes += Change(file, call.begin.map { it.line }.orElse(1),
                        "Rewrite AbstractWidget.$nm() -> .$fieldName",
                        "$nm()", ".$fieldName", Confidence.HIGH, RULE_GUI_GRAPHICS)
                    changed = true
                }
            } else if (nm in setOf("setX", "setY") && call.arguments.size == 1 && call.parentNode.orElse(null) is ExpressionStmt) {
                val scope = call.scope.orElse(null)
                val isWidget = if (scope != null && scope !is ThisExpr) {
                    isExprSubtype(scope, WIDGET_FQN, srcIdx) || (scope is NameExpr && scope.nameAsString in widgetVarNames)
                } else {
                    val cls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    cls != null && (cls.extendedTypes.any { t -> t.nameAsString in setOf("AbstractWidget", "Button", "EditBox") } ||
                        isEnclosingClassSubtype(cls, WIDGET_FQN, srcIdx))
                }
                if (isWidget) {
                    val fieldName = if (nm == "setX") "x" else "y"
                    val recv = scope?.clone() ?: ThisExpr()
                    call.replace(AssignExpr(FieldAccessExpr(recv, fieldName), call.getArgument(0).clone(), AssignExpr.Operator.ASSIGN))
                    changes += Change(file, call.begin.map { it.line }.orElse(1),
                        "Rewrite AbstractWidget.$nm(v) -> .$fieldName = v",
                        "$nm()", ".$fieldName =", Confidence.HIGH, RULE_GUI_GRAPHICS)
                    changed = true
                }
            }
        }

        // ModelEvent.ModifyBakingResult -> ModelEvent.BakingCompleted (both qualified and direct import)
        val modelEventFqn = "net.minecraftforge.client.event.ModelEvent"
        val modifyBakingFqn = "$modelEventFqn.ModifyBakingResult"
        val bakingCompletedFqn = "$modelEventFqn.BakingCompleted"
        val hasModelEventImport = hasImport(unit, modelEventFqn) ||
            unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "net.minecraftforge.client.event" }
        val directModifyImport = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == modifyBakingFqn }
        if ((hasModelEventImport || directModifyImport != null) &&
            !isShadowedType(unit, "ModifyBakingResult") && !isShadowedType(unit, "BakingCompleted")
        ) {
            for (t in unit.findAll(ClassOrInterfaceType::class.java).toList()) {
                if (t.nameAsString != "ModifyBakingResult") continue
                val scopeText = t.scope.orElse(null)?.toString()
                val matches = (scopeText == "ModelEvent" && hasModelEventImport) ||
                    scopeText == modelEventFqn ||
                    (scopeText == null && directModifyImport != null)
                if (!matches) continue
                t.setName("BakingCompleted")
                changes += Change(
                    file, t.begin.map { it.line }.orElse(1),
                    "Rewrite ModelEvent.ModifyBakingResult -> ModelEvent.BakingCompleted",
                    "ModifyBakingResult", "BakingCompleted", Confidence.HIGH, RULE_GUI_GRAPHICS,
                )
                changed = true
            }
            if (directModifyImport != null) {
                if (hasImport(unit, bakingCompletedFqn)) {
                    directModifyImport.remove()
                } else {
                    directModifyImport.setName(bakingCompletedFqn)
                }
                changed = true
            }
        }

        return changed
    }

    private fun rewriteEditBoxFocus(
        file: Path,
        unit: CompilationUnit,
        srcIdx: Forge1201BackportSdkIndex?,
        changes: MutableList<Change>,
    ): Boolean {
        var changed = false
        for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "setFocused" || call.arguments.size != 1) continue
            val scope = call.scope.orElse(null) ?: continue
            val fqn = resolveRefTypeFqn(scope) ?: continue
            if (isSubtype(fqn, EDIT_BOX_FQN, srcIdx)) {
                call.setName("setFocus")
                changes += Change(file, call.begin.map { it.line }.orElse(1),
                    "Rewrite EditBox.setFocused -> setFocus", "setFocused", "setFocus", Confidence.HIGH, RULE_EDITBOX_FOCUS)
                changed = true
            }
        }
        return changed
    }
}
