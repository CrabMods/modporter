package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.stmt.IfStmt
import java.nio.file.Path

/** Preserve legacy address text editing and the old foreground priority of its suggestion lists. */
internal class Neo2612LegacyAddresses(
    private val project: Path,
    private val targetPonderPinned: Boolean,
    private val mixins: Neo2612GeneratedMixins
) {
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.gui" }
    private var used = false

    fun replacement(source: CompilationUnit): String? {
        if (!targetPonderPinned) return null
        val isAddress = isAddressEditBox(source)
        val isSuggestions = !isAddress && isDestinationSuggestions(source)
        if (!isAddress && !isSuggestions) return null
        val unit = source.clone()
        if (isAddress) address(unit) else suggestions(unit, "$pkg.LegacyAddressSuggestions", mixins.packageName(project))
        mixins.register(project, Neo2612GeneratedMixins.Mixin(
            "LegacyAddressSuggestionsMixin", template("LegacyAddressSuggestionsMixin").replace("@HELPER@", pkg),
            "net.minecraft.client.gui.GuiGraphicsExtractor", "net/minecraft/client/gui/GuiGraphicsExtractor.java",
            "5dc724e2ba65106e86634276c20da932a6b33a9aa59c31a59069d5981fe453cc",
            Neo2612GeneratedMixins.Side.CLIENT, family = "Legacy address suggestion overlay"
        ))
        mixins.register(project, Neo2612GeneratedMixins.Mixin(
            "LegacyAddressPopupBounds", template("LegacyAddressPopupBounds"),
            "net.minecraft.client.gui.components.CommandSuggestions.SuggestionsList",
            "net/minecraft/client/gui/components/CommandSuggestions.java",
            "6bbffb9c35beb365e83bd28e404bbd805a90f9dc3be63aa1f94b11c9fd9ac38c",
            Neo2612GeneratedMixins.Side.CLIENT, family = "Legacy address suggestion input bounds"
        ))
        used = true
        return unit.toString()
    }

    private fun template(name: String): String = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
        .bufferedReader().use { it.readText() }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val name = "LegacyAddressSuggestions"
        return mapOf(project.resolve("src/main/java/${pkg.replace('.', '/')}/$name.java") to template(name).replace("@PACKAGE@", pkg))
    }

    companion object {
        const val RULE = "neo2612-legacy-address-suggestions"
        private const val KEY = "net.minecraft.client.input.KeyEvent"
        private const val CLICK = "net.minecraft.client.input.MouseButtonEvent"
        private const val BUTTON = "net.minecraft.client.input.MouseButtonInfo"

        fun isAddressEditBox(unit: CompilationUnit): Boolean {
            val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
            if (owner.extendedTypes.none { it.nameAsString == "EditBox" }) return false
            val draw = owner.getMethodsByName("renderWidget").singleOrNull() ?: return false
            val body = draw.body.orElse(null) ?: return false
            if (body.statements.size < 6) return false
            if (body.statements.subList(1, 6).map(Any::toString) != listOf(
                    "PoseStack matrixStack = pGuiGraphics.pose();", "matrixStack.pushPose();",
                    "matrixStack.translate(0, 0, 500);", "destinationSuggestions.render(pGuiGraphics, pMouseX, pMouseY);",
                    "matrixStack.popPose();"
                )
            ) return false
            val key = owner.getMethodsByName("keyPressed").singleOrNull() ?: return false
            val click = owner.getMethodsByName("mouseClicked").singleOrNull() ?: return false
            return key.parameters.map { it.nameAsString } == listOf("pKeyCode", "pScanCode", "pModifiers") &&
                click.parameters.map { it.nameAsString } == listOf("pMouseX", "pMouseY", "pButton")
        }

        fun isDestinationSuggestions(unit: CompilationUnit): Boolean {
            val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
            if (owner.extendedTypes.none { it.nameAsString == "CommandSuggestions" }) return false
            if (unit.imports.none { it.nameAsString.endsWith(".IntAttached") }) return false
            if (owner.getMethodsByName("isMouseOverSuggestions").isNotEmpty()) return false
            val update = owner.getMethodsByName("updateCommandInfo").singleOrNull() ?: return false
            val show = owner.getMethodsByName("showSuggestions").singleOrNull() ?: return false
            val empty = owner.getMethodsByName("isEmpty").singleOrNull() ?: return false
            return update.parameters.isEmpty() && show.parameters.map { it.typeAsString } == listOf("boolean") &&
                empty.parameters.isEmpty()
        }

        private fun address(unit: CompilationUnit) {
            val owner = unit.primaryType.orElseThrow() as ClassOrInterfaceDeclaration
            val draw = owner.getMethodsByName("renderWidget").single()
            val body = draw.body.orElseThrow()
            require(body.statements.subList(1, 6).map(Any::toString) == listOf(
                "PoseStack matrixStack = pGuiGraphics.pose();", "matrixStack.pushPose();",
                "matrixStack.translate(0, 0, 500);", "destinationSuggestions.render(pGuiGraphics, pMouseX, pMouseY);",
                "matrixStack.popPose();"
            ))
            draw.setName("extractWidgetRenderState")
            draw.getParameter(0).setType("GuiGraphicsExtractor")
            for (index in listOf(5, 3, 2, 1)) body.statements.removeAt(index)
            val calls = body.findAll(MethodCallExpr::class.java)
            calls.single { it.nameAsString == "renderWidget" }.setName("extractWidgetRenderState")
            calls.single { it.nameAsString == "renderItem" }.setName("item")
            val tooltip = calls.single { it.nameAsString == "renderComponentTooltip" }
            tooltip.setName("setTooltipForNextFrame")
            tooltip.arguments.add(2, StaticJavaParser.parseExpression("java.util.Optional.empty()"))

            val key = owner.getMethodsByName("keyPressed").single()
            require(key.parameters.map { it.nameAsString } == listOf("pKeyCode", "pScanCode", "pModifiers"))
            key.setParameters(NodeList(StaticJavaParser.parseParameter("$KEY event")))
            key.body.orElseThrow().addStatement(0, StaticJavaParser.parseStatement("int pKeyCode = event.key();"))
            for (call in key.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "keyPressed" })
                call.setArguments(NodeList(StaticJavaParser.parseExpression<Expression>("event")))
            val shift = key.findAll(MethodCallExpr::class.java).single { it.nameAsString == "hasShiftDown" }
            shift.setScope(StaticJavaParser.parseExpression("event"))
            owner.addMember(StaticJavaParser.parseMethodDeclaration(
                "public boolean keyPressed(int key, int scan, int modifiers) { return keyPressed(new $KEY(key, scan, modifiers)); }"))

            val click = owner.getMethodsByName("mouseClicked").single()
            require(click.parameters.map { it.nameAsString } == listOf("pMouseX", "pMouseY", "pButton"))
            click.setParameters(NodeList(StaticJavaParser.parseParameter("$CLICK event"), StaticJavaParser.parseParameter("boolean doubleClick")))
            val clicked = click.body.orElseThrow()
            clicked.addStatement(0, StaticJavaParser.parseStatement("double pMouseX = event.x();"))
            clicked.addStatement(1, StaticJavaParser.parseStatement("double pMouseY = event.y();"))
            clicked.addStatement(2, StaticJavaParser.parseStatement("int pButton = event.button();"))
            val mouseCalls = clicked.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "mouseClicked" }
            val fieldClick = mouseCalls.single { it.scope.orElseThrow().isSuperExpr }
            fieldClick.setArguments(
                NodeList(StaticJavaParser.parseExpression<Expression>("event"), StaticJavaParser.parseExpression("doubleClick")))
            // The target container picks a child by hit test before dispatching. Keep the editor's
            // physical box distinct from the suggestion hit area advertised to that container.
            clicked.findAll(MethodCallExpr::class.java).single { it.nameAsString == "isMouseOver" }
                .setScope(SuperExpr())
            fieldClick.findAncestor(IfStmt::class.java).orElseThrow().setCondition(
                StaticJavaParser.parseExpression("super.isMouseOver(pMouseX, pMouseY) && $fieldClick"))
            mouseCalls.single { it.scope.orElseThrow().toString() == "destinationSuggestions" }
                .setArguments(NodeList(StaticJavaParser.parseExpression<Expression>("event")))
            owner.addMember(StaticJavaParser.parseMethodDeclaration("""
                @Override public boolean isMouseOver(double x, double y) {
                    return super.isMouseOver(x, y) || destinationSuggestions != null && destinationSuggestions.isMouseOverSuggestions(x, y);
                }
            """.trimIndent()))
            owner.addMember(StaticJavaParser.parseMethodDeclaration(
                "public boolean mouseClicked(double x, double y, int button) { return mouseClicked(new $CLICK(x, y, new $BUTTON(button, 0)), false); }"))
            unit.imports.removeIf { it.nameAsString == "com.mojang.blaze3d.vertex.PoseStack" }
            unit.imports.single { it.nameAsString == "net.minecraft.client.gui.GuiGraphics" }.setName("net.minecraft.client.gui.GuiGraphicsExtractor")
        }

        private fun suggestions(unit: CompilationUnit, helper: String, mixinPackage: String) {
            val owner = unit.primaryType.orElseThrow() as ClassOrInterfaceDeclaration
            unit.imports.firstOrNull { it.nameAsString == "net.createmod.catnip.data.IntAttached" }
                ?.setName("net.createmod.catnip.api.data.IntAttached")
            owner.addMember(StaticJavaParser.parseMethodDeclaration(
                "public void render(net.minecraft.client.gui.GuiGraphicsExtractor graphics, int x, int y) { $helper.defer(graphics, this, x, y); }"))
            owner.addMember(StaticJavaParser.parseMethodDeclaration("""
                public boolean isMouseOverSuggestions(double x, double y) {
                    return suggestions != null && (($mixinPackage.LegacyAddressPopupBounds) (Object) suggestions)
                        .modporter${'$'}addressPopupBounds().contains((int) x, (int) y);
                }
            """.trimIndent()))
            owner.addMember(StaticJavaParser.parseMethodDeclaration(
                "public boolean keyPressed(int key, int scan, int modifiers) { return keyPressed(new $KEY(key, scan, modifiers)); }"))
            owner.addMember(StaticJavaParser.parseMethodDeclaration(
                "public boolean mouseClicked(int x, int y, int button) { return mouseClicked(new $CLICK(x, y, new $BUTTON(button, 0))); }"))
        }
    }
}
