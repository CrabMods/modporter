package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt

/** Transport the pinned schedule editor's depth layers to the target's ordered GUI extraction. */
internal class Neo2612LegacySchedule(private val targetPonderPinned: Boolean) {
    fun plan(unit: CompilationUnit,
             planar: (CompilationUnit, Set<MethodDeclaration>) -> List<() -> Unit>): List<() -> Unit> {
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return planar(unit, emptySet())
        if (!targetPonderPinned) return planar(unit, emptySet())
        return when {
            isScheduleScreen(owner) -> schedule(unit, owner, planar)
            isOverlayWidget(owner) -> overlay(unit, owner, planar)
            isSimiContainerScreen(owner) -> planar(unit, emptySet()) + container(owner)
            else -> planar(unit, emptySet())
        }
    }

    private fun isScheduleScreen(owner: ClassOrInterfaceDeclaration): Boolean {
        if (owner.getMethodsByName("renderSchedule").isEmpty()) return false
        val render = owner.getMethodsByName("render").singleOrNull()?.body?.orElse(null) ?: return false
        val branch = render.statements.getOrNull(1) as? IfStmt ?: return false
        val editor = owner.getMethodsByName("renderBg").singleOrNull()?.body?.orElse(null) ?: return false
        return branch.condition.toString() == "menu.slotsActive" &&
            editor.statements.getOrNull(5)?.let { it as? IfStmt }?.condition?.toString() == "editingCondition == null && editingDestination == null"
    }

    private fun isOverlayWidget(owner: ClassOrInterfaceDeclaration): Boolean {
        val render = owner.getMethodsByName("render").singleOrNull() ?: return false
        val body = render.body.orElse(null) ?: return false
        return body.statements.map(Any::toString) == listOf(
            "graphics.pose().pushPose();", "graphics.pose().translate(0, 0, this.zOffset);",
            "super.render(graphics, mouseX, mouseY, partialTicks);", "graphics.pose().popPose();")
    }

    private fun isSimiContainerScreen(owner: ClassOrInterfaceDeclaration): Boolean {
        if (owner.getMethodsByName("renderForeground").isEmpty()) return false
        val body = owner.getMethodsByName("render").singleOrNull()?.body?.orElse(null) ?: return false
        return body.statements.size == 4 &&
            body.statements[2].toString() == "super.render(graphics, mouseX, mouseY, partialTicks);" &&
            body.statements[3].toString() == "renderForeground(graphics, mouseX, mouseY, partialTicks);"
    }

    private fun container(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val body = owner.getMethodsByName("render").single().body.orElseThrow()
        return {
            // Other container screens still use the existing explicit background call.
            body.statements.removeAt(3)
            body.statements[2] = StaticJavaParser.parseStatement("extractContainerForeground(graphics, mouseX, mouseY, partialTicks);")
            owner.addMember(StaticJavaParser.parseMethodDeclaration("""
                protected final void extractContainerForeground($GRAPHICS graphics, int mouseX, int mouseY, float partialTicks) {
                    super.extractRenderState(graphics, mouseX, mouseY, partialTicks);
                    renderForeground(graphics, mouseX, mouseY, partialTicks);
                }
            """.trimIndent()))
        }
    }

    private fun overlay(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration,
                        planar: (CompilationUnit, Set<MethodDeclaration>) -> List<() -> Unit>): List<() -> Unit> {
        val render = owner.getMethodsByName("render").single()
        return planar(unit, setOf(render)) + {
            // Keep registration as an event listener and narratable entry. ScheduleScreen draws this after its slots.
            render.setBody(BlockStmt())
            owner.addMember(StaticJavaParser.parseMethodDeclaration("""
                public void extractOverlay($GRAPHICS graphics, int mouseX, int mouseY, float partialTicks) {
                    graphics.nextStratum();
                    super.extractRenderState(graphics, mouseX, mouseY, partialTicks);
                }
            """.trimIndent()))
        }
    }

    private fun schedule(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration,
                         planar: (CompilationUnit, Set<MethodDeclaration>) -> List<() -> Unit>): List<() -> Unit> {
        val render = owner.getMethodsByName("render").single().body.orElseThrow()
        val branch = render.statements[1].asIfStmt()
        val noSlots = branch.elseStmt.orElseThrow().asBlockStmt()
        require(branch.condition.toString() == "menu.slotsActive" &&
            branch.thenStmt.toString() == "super.render(graphics, mouseX, mouseY, partialTicks);" &&
            noSlots.statements.size == 4 && noSlots.statements[1].toString() == "renderBg(graphics, partialTicks, mouseX, mouseY);")
        val editor = owner.getMethodsByName("renderBg").single()
        val bg = editor.body.orElseThrow()
        val modalStart = 5
        val editing = bg.statements[modalStart].asIfStmt()
        require(editing.condition.toString() == "editingCondition == null && editingDestination == null" &&
            editing.thenStmt.asReturnStmt().expression.isEmpty)
        val modalPose = bg.findAll(VariableDeclarator::class.java).single { it.nameAsString == "matrices" }
        val pushes = bg.callsOn("matrices")
        require(pushes.map(Any::toString) == listOf("matrices.pushPose()", "matrices.translate(0, 0, 200)",
            "matrices.pushPose()", "matrices.translate(0, getGuiTop() + 87, 0)", "matrices.popPose()", "matrices.popPose()"))
        val heading = bg.findAll(ExpressionStmt::class.java).single {
            it.expression.isAssignExpr && it.expression.asAssignExpr().target.toString() == "formattedcharsequence"
        }

        val foreground = owner.getMethodsByName("renderForeground").single()
        val fg = foreground.body.orElseThrow()
        val suggestions = fg.statements[1] as IfStmt
        val suggestionsBody = suggestions.thenStmt.asBlockStmt()
        require(fg.statements[0].toString() == "PoseStack matrixStack = graphics.pose();" &&
            suggestionsBody.statements.map(Any::toString) == listOf("matrixStack.pushPose()", "matrixStack.translate(0, 0, 500)",
                "destinationSuggestions.render(graphics, mouseX, mouseY)", "matrixStack.popPose()").map { "$it;" })
        val preview = fg.statements[3].asExpressionStmt()
        val drawPreview = preview.expression.asMethodCallExpr()
        val position = preview.findAll(MethodCallExpr::class.java).single { it.nameAsString == "at" }
        require(drawPreview.nameAsString == "render" && position.arguments.size == 3 && position.getArgument(2).toString() == "-200")

        val list = owner.getMethodsByName("renderSchedule").single().body.orElseThrow()
        val fadedEdges = list.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "fillGradient" }
        require(fadedEdges.size == 2 && fadedEdges.all { it.arguments.size == 7 && it.getArgument(4).toString() == "zLevel" })
        val conditionFades = owner.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "fillGradient" && it.arguments.size == 7 && !list.isAncestorOf(it)
        }
        require(conditionFades.size == 2 && conditionFades.all { it.arguments.size == 7 && it.getArgument(4).toString() == "zLevel" })
        val conditionDepth = conditionFades.first().findAncestor(BlockStmt::class.java).orElseThrow()
            .findAll(VariableDeclarator::class.java).single { it.nameAsString == "zLevel" }
            .findAncestor(ExpressionStmt::class.java).orElseThrow()
        val stretches = owner.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "drawStretched" && it.scope.orElse(null)?.toString() == "UIRenderHelper"
        }
        require(stretches.size == 9 && stretches.all { it.arguments.size == 7 })
        val rail = stretches.single { it.getArgument(5).toString() == "200" }.parentNode.orElseThrow() as ExpressionStmt
        val fadeDepth = list.findAll(VariableDeclarator::class.java).single { it.nameAsString == "zLevel" }
            .findAncestor(ExpressionStmt::class.java).orElseThrow()
        val uiHelper = unit.imports.single { it.nameAsString == "net.createmod.catnip.gui.UIRenderHelper" }

        return planar(unit, setOf(foreground, editor)) + {
            require(fg.statements[0].remove())
            suggestionsBody.statements.removeAt(3)
            suggestionsBody.statements.removeAt(1)
            suggestionsBody.statements.removeAt(0)
            position.arguments.removeLast()
            drawPreview.setName("submit")
            require(preview.remove())
            owner.addMember(StaticJavaParser.parseMethodDeclaration("""
                private void extractSchedulePreview($GRAPHICS graphics) {
                    $preview
                }
            """.trimIndent()))

            uiHelper.setName("net.createmod.catnip.api.client.gui.UIRenderHelper")
            stretches.forEach { it.arguments.removeAt(5) }
            fadedEdges.forEach { it.arguments.removeAt(4) }
            conditionFades.forEach { it.arguments.removeAt(4) }
            require(conditionDepth.remove())
            require(rail.remove() && fadeDepth.remove())
            val highlights = StaticJavaParser.parseMethodDeclaration("private void extractScheduleHighlights($GRAPHICS graphics) {}")
            val highlightsBody = highlights.body.orElseThrow()
            highlightsBody.addStatement(rail)
            fadedEdges.forEach { call ->
                val statement = call.parentNode.orElseThrow() as ExpressionStmt
                require(statement.remove())
                highlightsBody.addStatement(statement)
            }
            owner.addMember(highlights)

            modalPose.setType("org.joml.Matrix3x2fStack")
            require(pushes[0].parentNode.orElseThrow().remove() &&
                pushes[1].parentNode.orElseThrow().remove() && pushes[5].parentNode.orElseThrow().remove())
            pushes[2].setName("pushMatrix")
            pushes[3].arguments.removeLast()
            pushes[4].setName("popMatrix")
            require(heading.replace(StaticJavaParser.parseStatement("FormattedCharSequence ${heading.expression};")))
            val modal = StaticJavaParser.parseMethodDeclaration("""
                private void extractScheduleEditor($GRAPHICS graphics, int center) {}
            """.trimIndent())
            val modalBody = modal.body.orElseThrow()
            while (bg.statements.size > modalStart) modalBody.addStatement(bg.statements.removeAt(modalStart))
            owner.addMember(modal)

            branch.setThenStmt(StaticJavaParser.parseStatement("extractContainerForeground(graphics, mouseX, mouseY, partialTicks);"))
            noSlots.statements.removeAt(1)
            noSlots.statements.removeAt(0)
            owner.addMember(StaticJavaParser.parseMethodDeclaration("""
                @Override
                public void extractBackground($GRAPHICS graphics, int mouseX, int mouseY, float partialTicks) {
                    float tick = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false);
                    extractTransparentBackground(graphics);
                    renderBg(graphics, tick, mouseX, mouseY);
                    if (menu.slotsActive)
                        extractTransparentBackground(graphics);
                    renderBg(graphics, tick, mouseX, mouseY);
                    extractSchedulePreview(graphics);
                    graphics.nextStratum();
                    extractScheduleHighlights(graphics);
                    extractScheduleHighlights(graphics);
                    int center = leftPos + (AllGuiTextures.SCHEDULE.getWidth() - 8) / 2;
                    extractScheduleEditor(graphics, center);
                    extractScheduleEditor(graphics, center);
                }
            """.trimIndent()))
            owner.addMember(StaticJavaParser.parseMethodDeclaration("""
                @Override
                public void extractContents($GRAPHICS graphics, int mouseX, int mouseY, float partialTicks) {
                    super.extractContents(graphics, mouseX, mouseY, partialTicks);
                    editorSubWidgets.extractOverlay(graphics, mouseX, mouseY, partialTicks);
                }
            """.trimIndent()))
        }
    }

    private fun BlockStmt.callsOn(scope: String) =
        findAll(MethodCallExpr::class.java).filter { it.scope.orElse(null)?.toString() == scope }

    private companion object {
        const val GRAPHICS = "net.minecraft.client.gui.GuiGraphicsExtractor"
    }
}
