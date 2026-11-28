package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import java.nio.file.Path

/** The pinned Create menu retains its panorama passes and config entry points on the target GUI. */
internal class Neo2612CreateMenuSupport(
    private val project: Path,
    units: List<CompilationUnit>,
    targetPonderPinned: Boolean,
    private val mixins: Neo2612GeneratedMixins
) {
    private val types = units.mapNotNull { unit -> owner(unit)?.fullyQualifiedName?.orElse(null)?.let { it to unit } }.toMap()
    private val used = targetPonderPinned && types.keys.containsAll(RETIRED + setOf(MAIN, CLIENT, EVENTS)) &&
        Neo2612CreateSourceSnapshot().matches(project)
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.gui" }
    private val panorama get() = "$pkg.LegacyCreatePanorama"
    private val config get() = "$pkg.LegacyCreateConfig"

    init {
        if (used) {
            mixins.retire(project, "create.modporter-legacy-panorama.mixins.json", "LegacyPanoramaRendererMixin")
            addMixin("LegacyCreateVanillaSpin", "net.minecraft.client.renderer.Panorama", "net/minecraft/client/renderer/Panorama.java",
                "03c6ec28ebb85e832b055bc4e480795f022574c9fd577f29fcb25098a0339d82")
            addMixin("LegacyCreateConfigBackground", "net.createmod.catnip.impl.client.gui.config.AbstractConfigScreen",
                "catnip-neoforge-1.0.52+mc26.1.2.jar!/net/createmod/catnip/impl/client/gui/config/AbstractConfigScreen.class",
                "c4c84436f9f74a408122d3541af6263925172e93c890c27b96d2ef288cd9ce6b")
        }
    }

    fun retires(unit: CompilationUnit): Boolean = used && RETIRED.any { types[it] === unit }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!used) return emptyList()
        val declaration = owner(unit) ?: return emptyList()
        return when (declaration.fullyQualifiedName.orElse(null)) {
            MAIN -> listOf(menu(unit, declaration), configOpen(unit, "this"))
            CLIENT -> listOf(registerConfig(unit, declaration))
            EVENTS -> listOf(configOpen(unit, "previousScreen"))
            else -> emptyList()
        }
    }

    private fun menu(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
        fun field(name: String) = owner.getFieldByName(name).orElseThrow().variables.single()
        val assets = field("PANORAMA_RESOURCES")
        val texture = assets.initializer.orElseThrow().asObjectCreationExpr()
        val custom = field("PANORAMA")
        val vanilla = field("vanillaPanorama")
        val constructor = owner.constructors.single().body
        val select = constructor.statements.last().asIfStmt()
        require(texture.type.nameAsString == "CubeMap" && texture.arguments.single().toString() ==
            "Create.asResource(\"textures/gui/title/background/panorama\")" &&
            custom.typeAsString == "PanoramaRenderer" && vanilla.typeAsString == "PanoramaRenderer" &&
            select.thenStmt.toString() == "vanillaPanorama = Screen.PANORAMA;" &&
            select.elseStmt.orElseThrow().toString() == "vanillaPanorama = new PanoramaRenderer(Screen.CUBE_MAP);")
        val title = owner.getMethodsByName("renderWindow").single().body.orElseThrow().statements.filterIsInstance<IfStmt>()
            .single { it.condition.toString() == "parent instanceof TitleScreen" }.thenStmt.asBlockStmt()
        val draws = title.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "render" &&
            it.scope.orElse(null)?.toString() == "$OLD_PACKAGE.LegacyPanoramaRenderer" }
        require(draws.map { it.arguments.map(Any::toString) } ==
            listOf(listOf("vanillaPanorama", "elapsedPartials", "1"), listOf("PANORAMA", "elapsedPartials", "alpha")))
        val imports = unit.imports.filter { it.nameAsString in MENU_IMPORTS }
        return {
            assets.setType("net.minecraft.resources.Identifier")
            assets.setInitializer(texture.arguments.single().clone())
            custom.setType(panorama)
            custom.setInitializer("new $panorama(PANORAMA_RESOURCES)")
            vanilla.setType(panorama)
            check(select.replace(StaticJavaParser.parseStatement("vanillaPanorama = $panorama.vanilla();")))
            title.addStatement(0, StaticJavaParser.parseStatement("var panoramaScene = new $panorama.SceneBuilder();"))
            draws.forEach { draw ->
                draw.setScope(draw.getArgument(0).clone())
                draw.setArgument(0, NameExpr("panoramaScene"))
                draw.setName("addTo")
            }
            title.statements.addAfter(StaticJavaParser.parseStatement("panoramaScene.submit(graphics, width, height);"),
                draws.last().parentNode.orElseThrow() as ExpressionStmt)
            imports.forEach { imported ->
                val target = MOVED_MENU_IMPORTS[imported.nameAsString]
                if (target == null) imported.remove() else imported.setName(target)
            }
        }
    }

    private fun configOpen(unit: CompilationUnit, parent: String): () -> Unit {
        val opened = unit.findAll(ObjectCreationExpr::class.java).single { it.type.nameAsString == "BaseConfigScreen" }
        require(opened.arguments.map(Any::toString) == listOf(parent, "Create.ID"))
        val imported = unit.imports.single { it.nameAsString == "net.createmod.catnip.config.ui.BaseConfigScreen" }
        return {
            check(opened.replace(StaticJavaParser.parseExpression("$config.open($parent)")))
            check(imported.remove())
        }
    }

    private fun registerConfig(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
        val method = owner.getMethodsByName("setupConfigUIBackground").single()
        val body = method.body.orElseThrow()
        val shadow = body.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java)
            .single { it.target.toString() == "ConfigScreen.shadowState" }
        require(body.statements.size == 3 && shadow.value.toString() ==
            "AllBlocks.LARGE_COGWHEEL.getDefaultState().setValue(CogWheelBlock.AXIS, Direction.Axis.Y)")
        val imports = unit.imports.filter { it.nameAsString in CONFIG_IMPORTS }
        return {
            method.setBody(StaticJavaParser.parseBlock("""
                {
                    net.createmod.catnip.api.client.config.CatnipConfigScreenOptions.register(Create.ID,
                        new net.createmod.catnip.api.client.config.CatnipConfigScreenOptions(${shadow.value}));
                }
            """.trimIndent()))
            imports.forEach { it.remove() }
        }
    }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        return listOf("LegacyCreatePanorama", "LegacyCreateConfig").associate { name ->
            project.resolve("src/main/java/${pkg.replace('.', '/')}/$name.java") to
                template(name).replace("@PACKAGE@", pkg)
        }
    }

    private fun addMixin(name: String, owner: String, evidence: String, hash: String) {
        mixins.register(project, Neo2612GeneratedMixins.Mixin(name, template(name).replace("@GUI@", pkg),
            owner, evidence, hash, Neo2612GeneratedMixins.Side.CLIENT, "Create panorama and config screens"))
    }

    private fun template(name: String) = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
        .bufferedReader().use { it.readText() }

    private fun owner(unit: CompilationUnit) = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration

    private companion object {
        const val MAIN = "com.simibubi.create.infrastructure.gui.CreateMainMenuScreen"
        const val CLIENT = "com.simibubi.create.CreateClient"
        const val EVENTS = "com.simibubi.create.foundation.events.ClientEvents"
        const val OLD_PACKAGE = "com.modporter.generated.create.compat"
        val RETIRED = setOf("$OLD_PACKAGE.LegacyPanoramaRenderer", "$OLD_PACKAGE.LegacyPanoramaRendererBridge",
            "$OLD_PACKAGE.mixin.LegacyPanoramaRendererMixin")
        val MOVED_MENU_IMPORTS = mapOf(
            "net.createmod.catnip.gui.element.BoxElement" to "net.createmod.catnip.api.client.gui.element.BoxElement",
            "net.createmod.catnip.lang.FontHelper" to "net.createmod.catnip.api.client.lang.FontHelper",
            "net.createmod.catnip.lang.FontHelper.Palette" to "net.createmod.catnip.api.client.lang.FontHelper.Palette",
            "net.createmod.catnip.data.Iterate" to "net.createmod.catnip.api.data.Iterate",
            "net.createmod.ponder.foundation.ui.PonderTagIndexScreen" to "net.createmod.ponder.impl.client.gui.PonderTagIndexScreen"
        )
        val MENU_IMPORTS = MOVED_MENU_IMPORTS.keys + setOf("net.minecraft.client.renderer.CubeMap",
            "net.minecraft.client.renderer.PanoramaRenderer", "com.mojang.blaze3d.platform.GlStateManager", "com.mojang.blaze3d.systems.RenderSystem")
        val CONFIG_IMPORTS = setOf("net.createmod.catnip.config.ui.BaseConfigScreen", "net.createmod.catnip.config.ui.ConfigScreen",
            "com.mojang.blaze3d.platform.GlStateManager", "com.mojang.blaze3d.systems.RenderSystem", MAIN)
    }
}
