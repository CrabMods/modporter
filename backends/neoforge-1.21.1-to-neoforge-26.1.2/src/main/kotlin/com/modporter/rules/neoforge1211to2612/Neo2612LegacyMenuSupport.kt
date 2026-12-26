package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import java.nio.file.Path

/** Legacy menu support retains panorama passes and Catnip config entry points on the target GUI. */
internal class Neo2612LegacyMenuSupport(
    private val project: Path,
    units: List<CompilationUnit>,
    targetPonderPinned: Boolean,
    private val mixins: Neo2612GeneratedMixins
) {
    private val modId = Neo2612ModMetadata.supportOwner(project)
    private val oldPackage = modId?.let { "com.modporter.generated.$it.compat" }
    private val retiredTypes = oldPackage?.let {
        setOf("$it.LegacyPanoramaRenderer", "$it.LegacyPanoramaRendererBridge", "$it.mixin.LegacyPanoramaRendererMixin")
    }.orEmpty()
    private val types = units.mapNotNull { unit -> owner(unit)?.fullyQualifiedName?.orElse(null)?.let { it to unit } }.toMap()
    private val mainMenuUnit = if (oldPackage != null) units.singleOrNull { isMainMenuUnit(it, oldPackage) } else null
    private val mainMenuFqn = mainMenuUnit?.let { owner(it)?.fullyQualifiedName?.orElse(null) }
    private val used = targetPonderPinned && modId != null && mainMenuUnit != null && types.keys.containsAll(retiredTypes)
    private val pkg by lazy { "com.modporter.generated.$modId.v2612.gui" }
    private val panorama get() = "$pkg.LegacyPanorama"
    private val config get() = "$pkg.LegacyConfigScreen"

    init {
        if (used) {
            val menuClass = requireNotNull(mainMenuFqn)
            val menuSimple = menuClass.substringAfterLast('.')
            mixins.retire(project, "$modId.modporter-legacy-panorama.mixins.json", "LegacyPanoramaRendererMixin")
            addMixin(
                "LegacyVanillaSpin",
                "net.minecraft.client.renderer.Panorama",
                "net/minecraft/client/renderer/Panorama.java",
                "03c6ec28ebb85e832b055bc4e480795f022574c9fd577f29fcb25098a0339d82"
            )
            addMixin(
                "LegacyConfigBackground",
                "net.createmod.catnip.impl.client.gui.config.AbstractConfigScreen",
                "catnip-neoforge-1.0.52+mc26.1.2.jar!/net/createmod/catnip/impl/client/gui/config/AbstractConfigScreen.class",
                "c4c84436f9f74a408122d3541af6263925172e93c890c27b96d2ef288cd9ce6b",
                mapOf(
                    "@MODID@" to requireNotNull(modId),
                    "@MENU_CLASS@" to menuClass,
                    "@MENU_SIMPLE@" to menuSimple,
                    "@PANORAMA_FIELD@" to "PANORAMA",
                    "@OVERLAY_FIELD@" to "PANORAMA_OVERLAY_TEXTURES"
                )
            )
        }
    }

    fun retires(unit: CompilationUnit): Boolean = used && retiredTypes.any { types[it] === unit }

    /** Migrate a non-retired hop-1 LegacyPanoramaRendererMixin to 26.1.2 Panorama (only `spin` remains). */
    fun planUnretiredPanoramaMixin(unit: CompilationUnit): List<() -> Unit> {
        if (retires(unit)) return emptyList()
        val pkgName = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        if (!pkgName.startsWith("com.modporter.generated.") || !pkgName.endsWith(".compat.mixin")) return emptyList()
        val cls = owner(unit) ?: return emptyList()
        if (cls.nameAsString != "LegacyPanoramaRendererMixin") return emptyList()
        val method = cls.getMethodsByName("modporter\$renderLegacyPanoramaBase").singleOrNull { it.parameters.size == 2 } ?: return emptyList()
        val p0 = method.getParameter(0).nameAsString
        return listOf {
            cls.fields.filter { f ->
                f.variables.any { it.nameAsString in setOf("minecraft", "cubeMap", "bob") }
            }.toList().forEach { it.remove() }
            unit.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.client.renderer.CubeMap" }
            method.setBody(
                StaticJavaParser.parseBlock(
                    """
                    {
                        net.minecraft.client.Minecraft modporter${'$'}mc = net.minecraft.client.Minecraft.getInstance();
                        float step = (float) ((double) $p0 * modporter${'$'}mc.options.panoramaSpeed().get());
                        this.spin = modporter${'$'}wrapLegacyPanorama(this.spin + step * 0.1F, 360.0F);
                        modporter${'$'}mc.gameRenderer.getGameRenderState().guiRenderState.panoramaRenderState =
                            new net.minecraft.client.renderer.state.gui.PanoramaRenderState(-this.spin);
                    }
                    """.trimIndent()
                )
            )
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!used) return emptyList()
        val declaration = owner(unit) ?: return emptyList()
        val actions = mutableListOf<() -> Unit>()
        if (unit === mainMenuUnit) {
            actions += menu(unit, declaration)
        }
        if (isConfigSetup(declaration)) {
            actions += registerConfig(unit, declaration)
        }
        if (hasBaseConfigScreen(unit)) {
            actions += configOpen(unit)
        }
        return actions
    }

    private fun isMainMenuUnit(unit: CompilationUnit, compatPkg: String): Boolean {
        val owner = owner(unit) ?: return false
        val assets = owner.getFieldByName("PANORAMA_RESOURCES").orElse(null)?.variables?.singleOrNull() ?: return false
        val custom = owner.getFieldByName("PANORAMA").orElse(null)?.variables?.singleOrNull() ?: return false
        val vanilla = owner.getFieldByName("vanillaPanorama").orElse(null)?.variables?.singleOrNull() ?: return false
        if (owner.getFieldByName("PANORAMA_OVERLAY_TEXTURES").isEmpty) return false
        val texture = assets.initializer.orElse(null) as? ObjectCreationExpr ?: return false
        val constructor = owner.constructors.singleOrNull()?.body ?: return false
        val select = constructor.statements.lastOrNull() as? IfStmt ?: return false
        if (texture.type.nameAsString != "CubeMap" || texture.arguments.size != 1 ||
            custom.typeAsString != "PanoramaRenderer" || vanilla.typeAsString != "PanoramaRenderer" ||
            select.thenStmt.toString() != "vanillaPanorama = Screen.PANORAMA;" ||
            select.elseStmt.orElse(null)?.toString() != "vanillaPanorama = new PanoramaRenderer(Screen.CUBE_MAP);"
        ) return false
        val window = owner.getMethodsByName("renderWindow").singleOrNull()?.body?.orElse(null) ?: return false
        val title = window.statements.filterIsInstance<IfStmt>().singleOrNull { it.condition.toString() == "parent instanceof TitleScreen" }
            ?.thenStmt as? com.github.javaparser.ast.stmt.BlockStmt ?: return false
        val draws = title.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "render" && it.scope.orElse(null)?.toString() == "$compatPkg.LegacyPanoramaRenderer"
        }
        return draws.map { it.arguments.map(Any::toString) } ==
            listOf(listOf("vanillaPanorama", "elapsedPartials", "1"), listOf("PANORAMA", "elapsedPartials", "alpha"))
    }

    private fun isConfigSetup(owner: ClassOrInterfaceDeclaration): Boolean {
        val method = owner.getMethodsByName("setupConfigUIBackground").singleOrNull() ?: return false
        val body = method.body.orElse(null) ?: return false
        return body.statements.size == 3 &&
            body.findAll(AssignExpr::class.java).any { it.target.toString() == "ConfigScreen.shadowState" }
    }

    private fun hasBaseConfigScreen(unit: CompilationUnit): Boolean =
        unit.imports.any { it.nameAsString == "net.createmod.catnip.config.ui.BaseConfigScreen" } &&
            unit.findAll(ObjectCreationExpr::class.java).any { it.type.nameAsString == "BaseConfigScreen" && it.arguments.size == 2 }

    private fun menu(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
        fun field(name: String) = owner.getFieldByName(name).orElseThrow().variables.single()
        val assets = field("PANORAMA_RESOURCES")
        val texture = assets.initializer.orElseThrow().asObjectCreationExpr()
        val custom = field("PANORAMA")
        val vanilla = field("vanillaPanorama")
        val constructor = owner.constructors.single().body
        val select = constructor.statements.last().asIfStmt()
        val title = owner.getMethodsByName("renderWindow").single().body.orElseThrow().statements.filterIsInstance<IfStmt>()
            .single { it.condition.toString() == "parent instanceof TitleScreen" }.thenStmt.asBlockStmt()
        val draws = title.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "render" && it.scope.orElse(null)?.toString() == "$oldPackage.LegacyPanoramaRenderer"
        }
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

    private fun configOpen(unit: CompilationUnit): () -> Unit {
        val opened = unit.findAll(ObjectCreationExpr::class.java).single {
            it.type.nameAsString == "BaseConfigScreen" && it.arguments.size == 2
        }
        val imported = unit.imports.single { it.nameAsString == "net.createmod.catnip.config.ui.BaseConfigScreen" }
        return {
            val parent = opened.getArgument(0).clone()
            val modArg = opened.getArgument(1).clone()
            check(opened.replace(StaticJavaParser.parseExpression("$config.open($parent, $modArg)")))
            check(imported.remove())
        }
    }

    private fun registerConfig(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): () -> Unit {
        val method = owner.getMethodsByName("setupConfigUIBackground").single()
        val body = method.body.orElseThrow()
        val shadow = body.findAll(AssignExpr::class.java).single { it.target.toString() == "ConfigScreen.shadowState" }
        val removed = CONFIG_IMPORTS + setOfNotNull(mainMenuFqn)
        val imports = unit.imports.filter { it.nameAsString in removed }
        val ownerId = requireNotNull(modId)
        return {
            method.setBody(StaticJavaParser.parseBlock("""
                {
                    net.createmod.catnip.api.client.config.CatnipConfigScreenOptions.register("$ownerId",
                        new net.createmod.catnip.api.client.config.CatnipConfigScreenOptions(${shadow.value}));
                }
            """.trimIndent()))
            imports.forEach { it.remove() }
        }
    }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val ownerId = requireNotNull(modId)
        return listOf("LegacyPanorama", "LegacyConfigScreen").associate { name ->
            project.resolve("src/main/java/${pkg.replace('.', '/')}/$name.java") to
                template(name).replace("@PACKAGE@", pkg).replace("@MODID@", ownerId)
        }
    }

    private fun addMixin(
        name: String,
        owner: String,
        evidence: String,
        hash: String,
        extraReplacements: Map<String, String> = emptyMap()
    ) {
        var source = template(name).replace("@GUI@", pkg)
        for ((k, v) in extraReplacements) source = source.replace(k, v)
        mixins.register(project, Neo2612GeneratedMixins.Mixin(
            name, source, owner, evidence, hash, Neo2612GeneratedMixins.Side.CLIENT,
            "Legacy panorama and config screens"
        ))
    }

    private fun template(name: String) = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
        .bufferedReader().use { it.readText() }

    private fun owner(unit: CompilationUnit) = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration

    private companion object {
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
            "com.mojang.blaze3d.platform.GlStateManager", "com.mojang.blaze3d.systems.RenderSystem")
    }
}
