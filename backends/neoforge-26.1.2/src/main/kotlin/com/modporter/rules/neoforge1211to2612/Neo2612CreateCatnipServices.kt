package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.resolution.TypeSolver
import com.modporter.platforms.neoforge.ResolvedSourceModule

/** Use the pinned Catnip replacements for platform queries and the NeoForge fluid renderer. */
internal class Neo2612CreateCatnipServices(private val enabled: Boolean, sourceModules: () -> List<ResolvedSourceModule>) {
    private val renderElementBound by lazy {
        Neo2612CreateSourceSnapshot.matchesSourcePonderClass(sourceModules(), RENDER_ELEMENT,
            "3113dcfc5b37c42245fbe8544886528dc5edc5232119dc326ab94cac3da6be71")
    }

    fun plan(unit: CompilationUnit, types: TypeSolver, guiOwnsFluidBox: (MethodCallExpr) -> Boolean): List<() -> Unit> {
        if (!enabled) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        val ownerName = unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null)
        if (unit.primaryType.orElse(null)?.nameAsString in GUI_SUBMISSIONS) {
            require(renderElementBound) { "Create's old Catnip RenderElement differs from the reviewed API" }
            for (draw in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "render" && it.arguments.size == 1 }) {
                val signature = runCatching { Neo2612Resolution.method(draw, types).qualifiedSignature }.getOrNull()
                if (signature == RENDER_ELEMENT + ".render(net.minecraft.client.gui.GuiGraphics)" ||
                    signature == null && ownerName == FILTER_SCREEN && draw.toString() == FILTER_PREVIEW) {
                    actions += { submitLegacyElement(draw) }
                }
            }
        }
        if (ownerName == "com.simibubi.create.foundation.mixin.CustomItemUseEffectsMixin") {
            val guarded = unit.findAll(IfStmt::class.java).single { it.condition.toString() == "result != TriState.DEFAULT" }
            val read = guarded.thenStmt.findAll(MethodCallExpr::class.java).single { it.nameAsString == "getValue" &&
                it.arguments.isEmpty() && it.scope.orElse(null)?.toString() == "result" }
            // Catnip getValue() throws for DEFAULT. This branch only reads TRUE or FALSE.
            actions += { read.setName("isTrue") }
        }
        val textures = unit.primaryType.orElse(null) as? EnumDeclaration
        val textureOwner = textures?.fullyQualifiedName?.orElse(null)
        if (textures != null && textureOwner in TEXTURE_ENUMS) {
            val location = textures.getMethodsByName("getLocation").single()
            val legacyImport = unit.imports.singleOrNull { it.nameAsString == "net.createmod.catnip.render.BindableTexture" }
            actions += {
                legacyImport?.setName("net.createmod.catnip.api.client.render.BindableTexture")
                location.annotations.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") }
                textures.addMember(StaticJavaParser.parseBodyDeclaration("""
                    @Override
                    public net.minecraft.resources.Identifier getId() { return getLocation(); }
                """.trimIndent()))
            }
        }
        if (ownerName == "com.simibubi.create.foundation.gui.AllGuiTextures") {
            val colored = unit.findAll(MethodCallExpr::class.java).single {
                it.nameAsString == "drawColoredTexture" && it.scope.orElse(null)?.toString() == "UIRenderHelper"
            }
            val body = colored.findAncestor(MethodDeclaration::class.java).orElseThrow().body.orElseThrow()
            val bind = body.statements.first().asExpressionStmt()
            val texture = bind.expression.asMethodCallExpr()
            require(texture.toString() == "bind()" &&
                colored.arguments.map(Any::toString) == listOf("graphics", "c", "x", "y", "startX", "startY", "width", "height"))
            actions += {
                check(bind.remove())
                colored.arguments.add(1, texture)
            }
        }
        // ScheduleScreen transports every stretch and its depth together with the editor's strata.
        if (ownerName != "com.simibubi.create.content.trains.schedule.ScheduleScreen" &&
            unit.imports.any { it.nameAsString == "net.createmod.catnip.gui.UIRenderHelper" }) {
            for (call in unit.findAll(MethodCallExpr::class.java).filter {
                it.nameAsString in setOf("drawStretched", "drawCropped") && it.arguments.size == 7 &&
                    it.scope.orElse(null)?.toString() == "UIRenderHelper"
            }) {
                if ((call.getArgument(5) as? IntegerLiteralExpr)?.value != "0") {
                    if (ownerName != VALUE_SETTINGS) continue
                    val enclosing = call.findAncestor(MethodDeclaration::class.java).orElseThrow()
                    val depth = enclosing.findAll(VariableDeclarator::class.java).single { it.nameAsString == "zLevel" }
                    require(depth.typeAsString == "int" && depth.initializer.orElseThrow().toString() == "0")
                    // The pinned source's bottom edge passes zLevel in the width slot. It is still zero-width on target.
                    require(call.getArgument(5).toString() == "zLevel" || call.nameAsString == "drawStretched" &&
                        call.getArgument(3).toString() == "zLevel" && call.getArgument(5).toString() == "1")
                }
                actions += { call.arguments.removeAt(5) }
            }
        }
        for (imported in unit.imports.filter { !it.isAsterisk && !it.isStatic && it.nameAsString in SERVICES }) {
            val owner = imported.nameAsString
            val simple = owner.substringAfterLast('.')
            val entries = unit.findAll(FieldAccessExpr::class.java).filter {
                it.scope.toString() == simple && it.nameAsString == SERVICES.getValue(owner)
            }
            val replacements = mutableListOf<() -> Unit>()
            for (entry in entries) {
                if (owner == LEGACY_PLATFORM) {
                    replacements += {
                        check(entry.replace(StaticJavaParser.parseExpression("net.createmod.catnip.api.platform.services.PlatformHelper.INSTANCE")))
                    }
                    continue
                }
                val call = entry.parentNode.orElse(null) as? MethodCallExpr
                require(call != null && call.scope.orElse(null) === entry && call.nameAsString == "renderFluidBox" &&
                    call.arguments.size == 12) { "Create's Catnip fluid renderer call changed: $entry" }
                if (!guiOwnsFluidBox(call)) {
                    replacements += {
                        call.setScope(StaticJavaParser.parseExpression("net.createmod.catnip.api.client.render.FluidRenderHelper"))
                    }
                }
            }
            if (replacements.isEmpty()) continue
            actions += replacements
            actions += {
                if (unit.findAll(NameExpr::class.java).none { it.nameAsString == simple }) imported.remove()
            }
        }
        return actions
    }

    companion object {
        /** The GUI batch rule may already have consumed the original graphics argument. */
        internal fun submitLegacyElement(draw: MethodCallExpr) {
            if (draw.nameAsString == "render" && draw.arguments.size == 1) draw.setName("submit")
        }

        private const val RENDER_ELEMENT = "net.createmod.catnip.gui.element.RenderElement"
        private const val FILTER_SCREEN = "com.simibubi.create.content.logistics.filter.AbstractFilterScreen"
        // The pinned screen's menu type parameter extends AbstractFilterMenu, which inherits the ItemStack
        // content holder through HeldItemGhostItemMenu. The solver cannot follow that inherited generic field.
        private const val FILTER_PREVIEW = "GuiGameElement.of(menu.contentHolder).<GuiGameElement.GuiRenderBuilder>" +
            "at(x + background.getWidth() + 8, y + background.getHeight() - 52, -200).scale(4).render(graphics)"
        private val GUI_SUBMISSIONS = setOf("AnimatedMillstone", "PolishingCategory", "ElevatorContactScreen", "GoggleConfigScreen",
            "SymmetryWandScreen", "ZapperScreen", "SequencedGearshiftScreen", "AbstractFilterScreen", "PackagePortScreen",
            "StockKeeperCategoryScreen", "LinkedControllerScreen", "ThresholdSwitchScreen", "SchematicannonScreen",
            "SchematicEditScreen", "SchematicPromptScreen", "SchematicTableScreen")
        private const val VALUE_SETTINGS = "com.simibubi.create.foundation.blockEntity.behaviour.ValueSettingsScreen"
        private const val LEGACY_PLATFORM = "net.createmod.catnip.platform.CatnipServices"
        private const val LEGACY_NEOFORGE = "net.createmod.catnip.platform.NeoForgeCatnipServices"
        private val SERVICES = mapOf(LEGACY_PLATFORM to "PLATFORM", LEGACY_NEOFORGE to "FLUID_RENDERER")
        private val TEXTURE_ENUMS = setOf("com.simibubi.create.AllSpecialTextures", "com.simibubi.create.foundation.gui.AllGuiTextures")
    }
}
