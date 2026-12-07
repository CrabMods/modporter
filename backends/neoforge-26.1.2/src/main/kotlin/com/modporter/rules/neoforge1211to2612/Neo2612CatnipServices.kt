package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.resolution.TypeSolver
import com.modporter.platforms.neoforge.ResolvedSourceModule

/** Use the pinned Catnip replacements for platform queries, GUI elements, textures, and the NeoForge fluid renderer. */
internal class Neo2612CatnipServices(private val enabled: Boolean, sourceModules: () -> List<ResolvedSourceModule>) {
    private val renderElementBound by lazy {
        Neo2612LibraryApiSurfaces.matchesSourcePonderClass(
            sourceModules(),
            RENDER_ELEMENT,
            "3113dcfc5b37c42245fbe8544886528dc5edc5232119dc326ab94cac3da6be71"
        )
    }

    fun plan(unit: CompilationUnit, types: TypeSolver, guiOwnsFluidBox: (MethodCallExpr) -> Boolean): List<() -> Unit> {
        if (!enabled) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        val hasGuiGameElementImport = unit.imports.any { !it.isAsterisk && !it.isStatic && it.nameAsString == GUI_GAME_ELEMENT }
        for (draw in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "render" && it.arguments.size == 1 }) {
            val signature = runCatching { Neo2612Resolution.method(draw, types).qualifiedSignature }.getOrNull()
            if (signature == "$RENDER_ELEMENT.render(net.minecraft.client.gui.GuiGraphics)" ||
                (signature == null && hasGuiGameElementImport && draw.toString() == FILTER_PREVIEW)) {
                require(renderElementBound) { "Source Catnip RenderElement differs from the reviewed API" }
                actions += { submitLegacyElement(draw) }
            }
        }
        if (unit.imports.any { !it.isAsterisk && !it.isStatic && it.nameAsString == CATNIP_TRI_STATE }) {
            for (guarded in unit.findAll(IfStmt::class.java)) {
                val binary = guarded.condition as? BinaryExpr ?: continue
                if (binary.operator != BinaryExpr.Operator.NOT_EQUALS) continue
                val variable = when {
                    binary.right.toString() == "TriState.DEFAULT" -> binary.left as? NameExpr
                    binary.left.toString() == "TriState.DEFAULT" -> binary.right as? NameExpr
                    else -> null
                } ?: continue
                val resolvedType = runCatching { variable.calculateResolvedType() }.getOrNull()
                if (resolvedType != null && (!resolvedType.isReferenceType || resolvedType.asReferenceType().qualifiedName != CATNIP_TRI_STATE)) {
                    continue
                }
                val reads = guarded.thenStmt.findAll(MethodCallExpr::class.java).filter {
                    it.nameAsString == "getValue" && it.arguments.isEmpty() && it.scope.orElse(null)?.toString() == variable.nameAsString
                }
                // Catnip getValue() throws for DEFAULT. This branch only reads TRUE or FALSE.
                reads.forEach { read -> actions += { read.setName("isTrue") } }
            }
        }
        val primary = unit.primaryType.orElse(null)
        if (primary != null && implementsBindableTexture(unit, primary, types)) {
            val location = primary.getMethodsByName("getLocation").singleOrNull()
            if (location != null && primary.getMethodsByName("getId").isEmpty()) {
                val legacyImport = unit.imports.singleOrNull { it.nameAsString == BINDABLE_TEXTURE }
                actions += {
                    legacyImport?.setName("net.createmod.catnip.api.client.render.BindableTexture")
                    location.annotations.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") }
                    primary.addMember(StaticJavaParser.parseBodyDeclaration("""
                        @Override
                        public net.minecraft.resources.Identifier getId() { return getLocation(); }
                    """.trimIndent()))
                }
            }
        }
        if (unit.imports.any { it.nameAsString == UI_RENDER_HELPER }) {
            for (colored in unit.findAll(MethodCallExpr::class.java).filter {
                it.nameAsString == "drawColoredTexture" && it.scope.orElse(null)?.toString() == "UIRenderHelper" && it.arguments.size == 8
            }) {
                val body = colored.findAncestor(MethodDeclaration::class.java).orElse(null)?.body?.orElse(null) ?: continue
                val firstStmt = body.statements.firstOrNull()?.asExpressionStmt() ?: continue
                val texture = firstStmt.expression as? MethodCallExpr ?: continue
                if (texture.toString() == "bind()") {
                    actions += {
                        check(firstStmt.remove())
                        colored.arguments.add(1, texture)
                    }
                }
            }
            val isScheduleDepthScreen = unit.findAll(MethodDeclaration::class.java).any { it.nameAsString == "renderSchedule" } &&
                unit.findAll(MethodCallExpr::class.java).any { it.nameAsString == "fillGradient" && it.arguments.size == 7 }
            if (!isScheduleDepthScreen) {
                for (call in unit.findAll(MethodCallExpr::class.java).filter {
                    it.nameAsString in setOf("drawStretched", "drawCropped") && it.arguments.size == 7 &&
                        it.scope.orElse(null)?.toString() == "UIRenderHelper"
                }) {
                    if ((call.getArgument(5) as? IntegerLiteralExpr)?.value != "0") {
                        val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
                        val depth = enclosing.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == "zLevel" } ?: continue
                        if (depth.typeAsString != "int" || depth.initializer.orElse(null)?.toString() != "0") continue
                        val matchesZeroDepthVar = call.getArgument(5).toString() == "zLevel" ||
                            (call.nameAsString == "drawStretched" && call.getArgument(3).toString() == "zLevel" && call.getArgument(5).toString() == "1")
                        if (!matchesZeroDepthVar) continue
                    }
                    actions += { call.arguments.removeAt(5) }
                }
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
                    call.arguments.size == 12) { "Catnip fluid renderer call changed: $entry" }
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

    private fun implementsBindableTexture(unit: CompilationUnit, primary: TypeDeclaration<*>, types: TypeSolver): Boolean {
        val hasImport = unit.imports.any { !it.isAsterisk && !it.isStatic && it.nameAsString in TEXTURE_INTERFACES }
        if (!hasImport) return false
        val ancestors = runCatching {
            val decl = when (primary) {
                is EnumDeclaration -> primary.resolve()
                is com.github.javaparser.ast.body.ClassOrInterfaceDeclaration -> primary.resolve()
                else -> null
            }
            decl?.allAncestors?.map { it.qualifiedName }.orEmpty()
        }.getOrDefault(emptyList())
        if (ancestors.any { it in TEXTURE_INTERFACES }) return true
        val implemented = when (primary) {
            is EnumDeclaration -> primary.implementedTypes
            is com.github.javaparser.ast.body.ClassOrInterfaceDeclaration -> primary.implementedTypes
            else -> emptyList()
        }
        return implemented.any { it.nameAsString in setOf("BindableTexture", "TextureSheetSegment") }
    }

    companion object {
        /** The GUI batch rule may already have consumed the original graphics argument. */
        internal fun submitLegacyElement(draw: MethodCallExpr) {
            if (draw.nameAsString == "render" && draw.arguments.size == 1) draw.setName("submit")
        }

        private const val RENDER_ELEMENT = "net.createmod.catnip.gui.element.RenderElement"
        private const val GUI_GAME_ELEMENT = "net.createmod.catnip.gui.element.GuiGameElement"
        private const val CATNIP_TRI_STATE = "net.createmod.catnip.data.TriState"
        private const val UI_RENDER_HELPER = "net.createmod.catnip.gui.UIRenderHelper"
        private const val BINDABLE_TEXTURE = "net.createmod.catnip.render.BindableTexture"
        private const val TEXTURE_SHEET_SEGMENT = "net.createmod.catnip.gui.TextureSheetSegment"
        private val TEXTURE_INTERFACES = setOf(BINDABLE_TEXTURE, TEXTURE_SHEET_SEGMENT)
        // A generic menu content holder cannot always be solved across inherited type bounds.
        private const val FILTER_PREVIEW = "GuiGameElement.of(menu.contentHolder).<GuiGameElement.GuiRenderBuilder>" +
            "at(x + background.getWidth() + 8, y + background.getHeight() - 52, -200).scale(4).render(graphics)"
        private const val LEGACY_PLATFORM = "net.createmod.catnip.platform.CatnipServices"
        private const val LEGACY_NEOFORGE = "net.createmod.catnip.platform.NeoForgeCatnipServices"
        private val SERVICES = mapOf(LEGACY_PLATFORM to "PLATFORM", LEGACY_NEOFORGE to "FLUID_RENDERER")
    }
}
