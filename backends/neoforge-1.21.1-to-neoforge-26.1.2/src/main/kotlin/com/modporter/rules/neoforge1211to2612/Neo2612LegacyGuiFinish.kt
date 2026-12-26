package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import java.nio.file.Path

/** Finish callback, tooltip and input contracts of legacy GUI screens and overlays. */
internal class Neo2612LegacyGuiFinish(
    private val project: Path,
    private val enabled: Boolean = true,
    private val units: List<CompilationUnit> = emptyList()
) {
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.gui" }
    private val helper get() = "$pkg.LegacyGuiTooltips"
    private var used = false

    fun matches(unit: CompilationUnit): Boolean {
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        return isMainMenu(owner) || isOpenMenuButton(owner) || isPasteScreen(owner) ||
            isValueReleaseScreen(owner) || isHeldItemMenu(owner) || isLinkedTooltipHandler(owner) ||
            isPanelRecipeScreen(owner) || iconBind(unit) != null || isDisplayWidgetScreen(owner) ||
            isDepthRestoreDraw(owner, "draw") || isDepthRestoreDraw(owner, "renderOn") ||
            (isDepthRestoreDraw(owner, "renderOverlay") && hasToolboxPick(owner)) ||
            hasToolboxPick(owner) || matchingTooltipCalls(owner).isNotEmpty()
    }

    fun iconBind(unit: CompilationUnit): MethodDeclaration? {
        if (!enabled) return null
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        if (owner.fields.flatMap { it.variables }.none { it.nameAsString == "ICON_ATLAS" }) return null
        val method = owner.getMethodsByName("bind").singleOrNull() ?: return null
        if (method.parameters.isNotEmpty()) return null
        if (method.body.orElse(null)?.statements?.singleOrNull()?.toString() != "RenderSystem.setShaderTexture(0, ICON_ATLAS);") return null
        val hasRenderType = owner.findAll(MethodCallExpr::class.java).any {
            it.nameAsString == "text" && it.scope.orElse(null)?.toString() == "RenderType" &&
                it.arguments.map(Any::toString) == listOf("ICON_ATLAS")
        }
        return if (hasRenderType) method else null
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        return when {
            isMainMenu(owner) -> listOf(menu(unit, owner))
            isOpenMenuButton(owner) -> listOf(openMenuButton(unit, owner))
            isPasteScreen(owner) -> listOf(paste(owner))
            isValueReleaseScreen(owner) -> listOf(mouseRelease(owner))
            isHeldItemMenu(owner) -> listOf(heldItem(owner))
            isLinkedTooltipHandler(owner) -> listOf(linkedTooltip(owner))
            isPanelRecipeScreen(owner) -> listOf(panelRecipe(owner))
            iconBind(unit) != null -> listOf(iconTexture(unit, owner))
            isDisplayWidgetScreen(owner) -> listOf(displayWidgets(owner))
            isDepthRestoreDraw(owner, "draw") -> listOf(depthRestore(unit, owner, "draw"))
            isDepthRestoreDraw(owner, "renderOn") -> listOf(depthRestore(unit, owner, "renderOn"))
            isDepthRestoreDraw(owner, "renderOverlay") && hasToolboxPick(owner) ->
                listOf(depthRestore(unit, owner, "renderOverlay"), toolboxPick(owner))
            hasToolboxPick(owner) -> listOf(toolboxPick(owner))
            else -> tooltip(owner)
        }
    }

    private fun isMainMenu(owner: ClassOrInterfaceDeclaration): Boolean {
        if (owner.members.filterIsInstance<ClassOrInterfaceDeclaration>().none { it.nameAsString == "PlatformIconButton" }) return false
        val hasSides = owner.findAll(ForEachStmt::class.java).any { it.iterable.toString() == "Iterate.positiveAndNegative" }
        val hasTip = owner.findAll(MethodCallExpr::class.java).any {
            it.nameAsString == "cutTextComponent" && it.scope.orElse(null)?.toString() == "FontHelper" &&
                it.arguments.size == 2 && it.getArgument(0).toString().endsWith(".translateDirect(\"menu.only_ingame\")") &&
                it.getArgument(1).toString() == "Palette.ALL_GRAY"
        }
        return hasSides && hasTip
    }

    private fun isOpenMenuButton(owner: ClassOrInterfaceDeclaration): Boolean {
        val label = owner.getMethodsByName("renderString").singleOrNull() ?: return false
        val body = label.body.orElse(null) ?: return false
        return label.parameters.map { it.nameAsString } == listOf("graphics", "pFont", "pColor") &&
            body.findAll(MethodCallExpr::class.java).any {
                it.nameAsString == "renderItem" && it.scope.orElse(null)?.toString() == "graphics" &&
                    it.arguments.map(Any::toString) == listOf("icon", "getX() + 2", "getY() + 2")
            }
    }

    private fun isPasteScreen(owner: ClassOrInterfaceDeclaration): Boolean {
        val key = owner.getMethodsByName("keyPressed").singleOrNull() ?: return false
        return key.findAll(MethodCallExpr::class.java).any {
            it.nameAsString == "isPaste" && it.scope.isEmpty && it.arguments.map(Any::toString) == listOf("code")
        }
    }

    private fun isValueReleaseScreen(owner: ClassOrInterfaceDeclaration): Boolean {
        val release = owner.getMethodsByName("mouseReleased").singleOrNull() ?: return false
        return release.findAll(MethodCallExpr::class.java).any {
            it.nameAsString == "matchesMouse" && it.scope.orElse(null)?.toString() == "minecraft.options.keyUse" &&
                it.arguments.map(Any::toString) == listOf("pButton")
        }
    }

    private fun isHeldItemMenu(owner: ClassOrInterfaceDeclaration): Boolean {
        val valid = owner.getMethodsByName("stillValid").singleOrNull() ?: return false
        val selected = valid.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "getSelected" && it.scope.orElse(null)?.toString() == "playerInventory" && it.arguments.isEmpty()
        } ?: return false
        return runCatching { selected.resolve().declaringType().qualifiedName }.getOrNull() ==
            "net.minecraft.world.entity.player.Inventory"
    }

    private fun isLinkedTooltipHandler(owner: ClassOrInterfaceDeclaration): Boolean {
        val overlay = owner.getMethodsByName("renderOverlay").singleOrNull() ?: return false
        val init = overlay.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "init" && it.scope.orElse(null)?.toString() == "tooltipScreen"
        } ?: return false
        return init.arguments.map(Any::toString) == listOf("mc", "width1", "height1") &&
            runCatching { init.resolve().declaringType().qualifiedName }.getOrNull() ==
            "net.minecraft.client.gui.screens.Screen"
    }

    private fun isPanelRecipeScreen(owner: ClassOrInterfaceDeclaration): Boolean {
        val ctor = owner.constructors.singleOrNull()?.body ?: return false
        if (ctor.statements.none { it.toString() == "minecraft = Minecraft.getInstance();" }) return false
        val search = owner.getMethodsByName("searchForCraftingRecipe").singleOrNull() ?: return false
        return search.findAll(MethodCallExpr::class.java).any {
            it.nameAsString == "getResultItem" && it.scope.orElse(null)?.toString() == "r" &&
                it.arguments.map(Any::toString) == listOf("level.registryAccess()")
        }
    }

    private fun isDisplayWidgetScreen(owner: ClassOrInterfaceDeclaration): Boolean {
        val icons = owner.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "of" && it.scope.orElse(null)?.toString() == "GuiGameElement" &&
                it.arguments.singleOrNull()?.toString() in setOf("sourceIcon", "targetIcon")
        }
        return icons.map { it.arguments.single().toString() } == listOf("sourceIcon", "targetIcon") &&
            icons.all { (it.parentNode.orElse(null) as? MethodCallExpr)?.nameAsString == "showingElement" }
    }

    private fun isDepthRestoreDraw(owner: ClassOrInterfaceDeclaration, methodName: String): Boolean {
        val method = owner.getMethodsByName(methodName).singleOrNull() ?: return false
        if (method.parameters.none { it.typeAsString.substringAfterLast('.') in setOf("GuiGraphics", "GuiGraphicsExtractor") }) {
            return false
        }
        return method.findAll(MethodCallExpr::class.java).any {
            it.nameAsString == "enableDepthTest" && it.scope.orElse(null)?.toString() == "RenderSystem" &&
                it.arguments.isEmpty() && it.parentNode.orElse(null) is ExpressionStmt
        }
    }

    private fun hasToolboxPick(owner: ClassOrInterfaceDeclaration): Boolean =
        owner.findAll(MethodCallExpr::class.java).any {
            it.nameAsString == "getCloneItemStack" && it.scope.orElse(null)?.toString() == "state" &&
                it.arguments.map(Any::toString) == listOf("hitResult", "level", "pos", "player")
        }

    private fun matchingTooltipCalls(owner: ClassOrInterfaceDeclaration): List<MethodCallExpr> {
        val isLegacyScreen = owner.getMethodsByName("renderForeground").isNotEmpty() ||
            owner.getMethodsByName("renderWindow").isNotEmpty() ||
            owner.extendedTypes.any { it.nameAsString in setOf("AbstractSimiScreen", "AbstractSimiContainerScreen") }
        if (!isLegacyScreen) return emptyList()
        return owner.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "renderTooltip" && it.scope.orElse(null)?.toString() == "graphics" &&
                it.arguments.size in 4..5 && it.getArgument(0).toString() == "font" &&
                it.getArgument(1).toString() in TOOLTIP_ARGS
        }
    }

    private fun menu(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
        val parent = owner.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "render" && it.scope.orElse(null)?.isSuperExpr == true &&
                it.arguments.map(Any::toString) == listOf("graphics", "mouseX", "mouseY", "partialTicks")
        }
        val sides = owner.findAll(ForEachStmt::class.java).single { it.iterable.toString() == "Iterate.positiveAndNegative" }
        val tip = owner.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "cutTextComponent" && it.scope.orElse(null)?.toString() == "FontHelper" &&
                it.arguments.size == 2 && it.getArgument(1).toString() == "Palette.ALL_GRAY"
        }
        val icon = owner.members.filterIsInstance<ClassOrInterfaceDeclaration>().single { it.nameAsString == "PlatformIconButton" }
        val contents = icon.methods.single { it.nameAsString in setOf("renderWidget", "extractWidgetRenderState") }
        val oldChrome = contents.body.orElseThrow().statements.first().asExpressionStmt().expression.asMethodCallExpr()
        require(oldChrome.scope.orElse(null)?.isSuperExpr == true && oldChrome.nameAsString == contents.nameAsString &&
            oldChrome.arguments.map(Any::toString) == listOf("graphics", "pMouseX", "pMouseY", "pt"))
        used = true
        return {
            parent.setName("extractRenderState")
            sides.setIterable(StaticJavaParser.parseExpression("new int[] { 1, -1 }"))
            tip.setScope(StaticJavaParser.parseExpression(helper)).setName("gray")
            tip.arguments.removeAt(1)
            if (contents.nameAsString != "extractContents") {
                contents.setName("extractContents")
                val body = contents.body.orElseThrow()
                body.statements[0] = StaticJavaParser.parseStatement("this.extractDefaultSprite(graphics);")
                body.addStatement(1, StaticJavaParser.parseStatement("this.extractDefaultLabel(graphics.textRendererForWidget(" +
                    "this, net.minecraft.client.gui.GuiGraphicsExtractor.HoveredTextEffects.NONE));"))
            }
            unit.imports.removeIf { it.nameAsString in MENU_IMPORTS }
        }
    }

    /** The loading overlay can draw the title screen before a registry holder has its
     * components. A proven Registrate ItemEntry creates a new stack on each frame.
     * Defer only that icon while it is unbound, retaining normal errors after loading. */
    private fun loadingIconEntry(unit: CompilationUnit, label: MethodDeclaration): String? {
        val first = label.body.orElse(null)?.statements?.firstOrNull() as? ExpressionStmt ?: return null
        val local = first.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr ?: return null
        val icon = local.variables.singleOrNull()?.takeIf { it.nameAsString == "icon" } ?: return null
        val call = icon.initializer.orElse(null) as? MethodCallExpr ?: return null
        if (call.nameAsString != "asStack" || call.arguments.isNotEmpty()) return null
        val entry = call.scope.orElse(null) as? com.github.javaparser.ast.expr.FieldAccessExpr ?: return null
        val owner = entry.scope as? NameExpr ?: return null
        val imported = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk &&
            it.name.identifier == owner.nameAsString } ?: return null
        val declaration = units.asSequence().flatMap { it.types.asSequence() }
            .singleOrNull { it.fullyQualifiedName.orElse("") == imported.nameAsString } ?: return null
        val field = declaration.getFieldByName(entry.nameAsString).orElse(null) ?: return null
        if (!field.isStatic || !field.isFinal) return null
        val type = field.variables.singleOrNull()?.type?.asString()?.substringBefore('<') ?: return null
        val itemEntry = "com.tterrag.registrate.util.entry.ItemEntry"
        if (type != itemEntry && !(type == "ItemEntry" && declaration.findCompilationUnit().orElseThrow().imports.any {
                !it.isStatic && !it.isAsterisk && it.nameAsString == itemEntry })) return null
        return entry.toString()
    }

    private fun openMenuButton(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
        val label = owner.getMethodsByName("renderString").single()
        val body = label.body.orElseThrow()
        val icon = loadingIconEntry(unit, label)
        return {
            label.setName("extractContents")
            label.parameters.removeLast()
            label.parameters.removeLast()
            label.addParameter("int", "mouseX")
            label.addParameter("int", "mouseY")
            label.addParameter("float", "partialTick")
            if (icon != null) body.addStatement(0, StaticJavaParser.parseStatement(
                "if (net.minecraft.client.Minecraft.getInstance().getOverlay() instanceof net.minecraft.client.gui.screens.LoadingOverlay " +
                    "&& !$icon.get().builtInRegistryHolder().areComponentsBound()) return;"))
            body.addStatement(0, StaticJavaParser.parseStatement("this.extractDefaultSprite(graphics);"))
            unit.imports.removeIf { it.nameAsString == "net.minecraft.client.gui.Font" }
        }
    }

    private fun tooltip(owner: ClassOrInterfaceDeclaration): List<() -> Unit> {
        val calls = matchingTooltipCalls(owner)
        if (calls.isEmpty()) return emptyList()
        used = true
        return calls.map { call ->
            {
                val receiver = call.scope.orElseThrow()
                call.setScope(StaticJavaParser.parseExpression(helper)).setName("render")
                call.arguments.addFirst(receiver)
            }
        }
    }

    private fun paste(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val call = owner.getMethodsByName("keyPressed").single().findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "isPaste" && it.scope.isEmpty && it.arguments.map(Any::toString) == listOf("code")
        }
        return {
            call.setScope(NameExpr("modporterInput"))
            call.arguments.clear()
        }
    }

    private fun mouseRelease(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val call = owner.getMethodsByName("mouseReleased").single().findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "matchesMouse" && it.scope.orElse(null)?.toString() == "minecraft.options.keyUse" &&
                it.arguments.map(Any::toString) == listOf("pButton")
        }
        return { call.setArgument(0, NameExpr("modporterInput")) }
    }

    private fun heldItem(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val selected = owner.getMethodsByName("stillValid").single().findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "getSelected" && it.scope.orElse(null)?.toString() == "playerInventory" && it.arguments.isEmpty()
        }
        return {
            val read = StaticJavaParser.parseExpression<com.github.javaparser.ast.expr.Expression>(
                "(net.minecraft.world.entity.player.Inventory.isHotbarSlot(playerInventory.getSelectedSlot()) " +
                    "? playerInventory.getSelectedItem() : net.minecraft.world.item.ItemStack.EMPTY)")
            check(selected.replace(read))
        }
    }

    private fun linkedTooltip(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val init = owner.getMethodsByName("renderOverlay").single().findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "init" && it.scope.orElse(null)?.toString() == "tooltipScreen"
        }
        return { init.arguments.removeAt(0) }
    }

    private fun panelRecipe(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val minecraft = owner.constructors.single().body.statements.single {
            it.toString() == "minecraft = Minecraft.getInstance();"
        }
        val result = owner.getMethodsByName("searchForCraftingRecipe").single().findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "getResultItem" && it.scope.orElse(null)?.toString() == "r" &&
                it.arguments.map(Any::toString) == listOf("level.registryAccess()")
        }
        return {
            check(minecraft.remove())
            val recipes = "${pkg.substringBeforeLast('.')}.recipes.LegacyRecipeResults"
            check(result.replace(StaticJavaParser.parseExpression("$recipes.getResultItemInLevel(r, level)")))
        }
    }

    private fun iconTexture(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
        val bind = requireNotNull(iconBind(unit))
        val text = owner.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "text" && it.scope.orElse(null)?.toString() == "RenderType" &&
                it.arguments.map(Any::toString) == listOf("ICON_ATLAS")
        }
        return {
            check(bind.remove())
            owner.addImplementedType("net.createmod.catnip.api.client.render.BindableTexture")
            owner.addMember(StaticJavaParser.parseMethodDeclaration(
                "@Override public net.minecraft.resources.Identifier getId() { return ICON_ATLAS; }"))
            text.setScope(StaticJavaParser.parseExpression("net.minecraft.client.renderer.rendertype.RenderTypes"))
            unit.imports.removeIf { it.nameAsString in setOf("com.mojang.blaze3d.systems.RenderSystem",
                "net.minecraft.client.renderer.RenderType", "net.minecraft.client.renderer.rendertype.RenderType") }
        }
    }

    private fun displayWidgets(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val icons = owner.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "of" && it.scope.orElse(null)?.toString() == "GuiGameElement" &&
                it.arguments.singleOrNull()?.toString() in setOf("sourceIcon", "targetIcon")
        }
        return {
            icons.forEach { it.setScope(StaticJavaParser.parseExpression("net.createmod.catnip.api.client.gui.element.GuiGameElement")) }
        }
    }

    private fun depthRestore(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, method: String): () -> Unit {
        val statements = owner.getMethodsByName(method).single().findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "enableDepthTest" && it.scope.orElse(null)?.toString() == "RenderSystem" &&
                it.arguments.isEmpty() && it.parentNode.orElse(null) is ExpressionStmt
        }.map { it.parentNode.orElseThrow() as ExpressionStmt }
        require(statements.isNotEmpty())
        return {
            // GUI extraction applies depth state on each draw's native pipeline.
            statements.forEach { it.remove() }
            if (unit.findAll(NameExpr::class.java).none { it.nameAsString == "RenderSystem" })
                unit.imports.removeIf { it.nameAsString == "com.mojang.blaze3d.systems.RenderSystem" }
        }
    }

    private fun toolboxPick(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val pick = owner.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "getCloneItemStack" && it.scope.orElse(null)?.toString() == "state" &&
                it.arguments.map(Any::toString) == listOf("hitResult", "level", "pos", "player")
        }
        return {
            // The old default block-pick path used the same state/position without copying block entity data.
            pick.arguments.removeAt(0)
            pick.setArgument(2, StaticJavaParser.parseExpression("false"))
        }
    }

    fun generated(): Map<Path, String> = if (used) mapOf(
        project.resolve("src/main/java/${helper.replace('.', '/')}.java") to
            requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyGuiTooltips.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
    ) else emptyMap()

    private companion object {
        val MENU_IMPORTS = setOf("net.createmod.catnip.data.Iterate", "net.createmod.catnip.lang.FontHelper",
            "net.createmod.catnip.lang.FontHelper.Palette")
        val TOOLTIP_ARGS = setOf("entry.stack", "this.hoveredSlot.getItem()", "tooltip", "be.missingItem", "listPrinter")
    }
}
