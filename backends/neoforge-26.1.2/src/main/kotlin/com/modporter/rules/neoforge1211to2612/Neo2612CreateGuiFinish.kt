package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import java.nio.file.Path

/** Finish the callback, tooltip and input contracts of the audited Create screens. */
internal class Neo2612CreateGuiFinish(private val project: Path, private val enabled: Boolean) {
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.gui" }
    private val helper get() = "$pkg.LegacyCreateTooltips"
    private var used = false

    fun iconBind(unit: CompilationUnit): MethodDeclaration? {
        if (!enabled || unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null) != ICONS) return null
        val method = unit.primaryType.orElseThrow().getMethodsByName("bind").single()
        require(method.parameters.isEmpty() && method.body.orElseThrow().statements.single().toString() == "RenderSystem.setShaderTexture(0, ICON_ATLAS);")
        return method
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        val qualified = owner.fullyQualifiedName.orElse("")
        if (!qualified.startsWith("com.simibubi.create.")) return emptyList()
        return when (owner.nameAsString) {
            "CreateMainMenuScreen" -> listOf(menu(unit, owner))
            "OpenCreateMenuButton" -> listOf(openMenuButton(unit, owner))
            "SchematicEditScreen" -> listOf(paste(owner))
            "ValueSettingsScreen" -> listOf(mouseRelease(owner))
            "HeldItemGhostItemMenu" -> listOf(heldItem(owner))
            "LinkedControllerClientHandler" -> listOf(linkedTooltip(owner))
            "FactoryPanelScreen" -> listOf(panelRecipe(owner))
            "AllIcons" -> listOf(iconTexture(unit, owner))
            "DisplayLinkScreen" -> listOf(displayWidgets(owner))
            "ItemIcon" -> listOf(depthRestore(unit, owner, "draw"))
            "SchematicHotbarSlotOverlay" -> listOf(depthRestore(unit, owner, "renderOn"))
            "ToolboxHandlerClient" -> listOf(depthRestore(unit, owner, "renderOverlay"), toolboxPick(owner))
            else -> TOOLTIP_CONTENT[owner.nameAsString]?.let { tooltip(owner, it) }.orEmpty()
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
                it.arguments.map(Any::toString) == listOf("CreateLang.translateDirect(\"menu.only_ingame\")", "Palette.ALL_GRAY")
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
            contents.setName("extractContents")
            val body = contents.body.orElseThrow()
            body.statements[0] = StaticJavaParser.parseStatement("this.extractDefaultSprite(graphics);")
            body.addStatement(1, StaticJavaParser.parseStatement("this.extractDefaultLabel(graphics.textRendererForWidget(" +
                "this, net.minecraft.client.gui.GuiGraphicsExtractor.HoveredTextEffects.NONE));"))
            unit.imports.removeIf { it.nameAsString in MENU_IMPORTS }
        }
    }

    private fun openMenuButton(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
        require(owner.fullyQualifiedName.orElseThrow() == "com.simibubi.create.infrastructure.gui.OpenCreateMenuButton")
        val label = owner.getMethodsByName("renderString").single()
        val body = label.body.orElseThrow()
        require(label.parameters.map { it.nameAsString } == listOf("graphics", "pFont", "pColor") &&
            body.findAll(MethodCallExpr::class.java).any {
                it.nameAsString == "renderItem" && it.scope.orElse(null)?.toString() == "graphics" &&
                    it.arguments.map(Any::toString) == listOf("icon", "getX() + 2", "getY() + 2")
            })
        return {
            label.setName("extractContents")
            label.parameters.removeLast()
            label.parameters.removeLast()
            label.addParameter("int", "mouseX")
            label.addParameter("int", "mouseY")
            label.addParameter("float", "partialTick")
            body.addStatement(0, StaticJavaParser.parseStatement("this.extractDefaultSprite(graphics);"))
            unit.imports.removeIf { it.nameAsString == "net.minecraft.client.gui.Font" }
        }
    }

    private fun tooltip(owner: ClassOrInterfaceDeclaration, contents: List<String>): List<() -> Unit> {
        val calls = owner.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "renderTooltip" && it.scope.orElse(null)?.toString() == "graphics" &&
                it.arguments.size in 4..5 && it.getArgument(0).toString() == "font" &&
                it.getArgument(1).toString() in contents
        }
        require(calls.map { it.getArgument(1).toString() }.sorted() == contents.sorted())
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
        require(selected.resolve().declaringType().qualifiedName == "net.minecraft.world.entity.player.Inventory")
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
        require(init.arguments.map(Any::toString) == listOf("mc", "width1", "height1") &&
            init.resolve().declaringType().qualifiedName == "net.minecraft.client.gui.screens.Screen")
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
        require(icons.map { it.arguments.single().toString() } == listOf("sourceIcon", "targetIcon") &&
            icons.all { (it.parentNode.orElse(null) as? MethodCallExpr)?.nameAsString == "showingElement" })
        return {
            icons.forEach { it.setScope(StaticJavaParser.parseExpression("net.createmod.catnip.api.client.gui.element.GuiGameElement")) }
        }
    }

    private fun depthRestore(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, method: String): () -> Unit {
        val depth = owner.getMethodsByName(method).single().findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "enableDepthTest" && it.scope.orElse(null)?.toString() == "RenderSystem" && it.arguments.isEmpty()
        }
        val statement = depth.parentNode.orElseThrow() as ExpressionStmt
        return {
            // GUI extraction applies depth state on each draw's native pipeline.
            check(statement.remove())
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
            requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyCreateTooltips.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
    ) else emptyMap()

    private companion object {
        const val ICONS = "com.simibubi.create.foundation.gui.AllIcons"
        val MENU_IMPORTS = setOf("net.createmod.catnip.data.Iterate", "net.createmod.catnip.lang.FontHelper",
            "net.createmod.catnip.lang.FontHelper.Palette")
        val TOOLTIP_CONTENT = mapOf(
            "StockKeeperRequestScreen" to listOf("entry.stack"),
            "AttributeFilterScreen" to listOf("this.hoveredSlot.getItem()"),
            "StockKeeperCategoryScreen" to listOf("tooltip"),
            "ScheduleScreen" to listOf("tooltip"),
            "SchematicannonScreen" to listOf("be.missingItem", "listPrinter")
        )
    }
}
