package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import java.nio.file.Path

/** Keep legacy GUI preview factories, three-axis element poses, and shader light direction settings. */
internal class Neo2612LegacyModelPreviews(
    private val project: Path,
    private val enabled: Boolean,
    private val mixins: Neo2612GeneratedMixins
) {
    private val guiPackage by lazy { "com.modporter.generated." + Neo2612Datagen().modId(project) + ".v2612.gui" }
    private val preview get() = "$guiPackage.LegacyGuiBlockBatch"
    private var customLighting = false

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val type = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        val actions = mutableListOf<() -> Unit>()
        lighting(unit, type)?.let(actions::add)
        animations(unit, type)?.let(actions::add)
        guiPreviews(type)?.let(actions::add)
        return actions
    }

    private fun lighting(unit: CompilationUnit, type: ClassOrInterfaceDeclaration): (() -> Unit)? {
        val lightingImport = lightingImportOrNull(unit) ?: return null
        val implementsLighting = type.implementedTypes.any { it.nameAsString == "ILightingSettings" }
        if (!implementsLighting) return null
        val apply = type.getMethodsByName("applyLighting").singleOrNull() ?: return null
        val override = apply.annotations.singleOrNull { it.nameAsString == "Override" } ?: return null
        val stmt = apply.body.orElse(null)?.statements?.singleOrNull() ?: return null
        val call = (stmt as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression as? MethodCallExpr ?: return null
        if (apply.parameters.isNotEmpty() || call.nameAsString != "setShaderLights" ||
            call.scope.orElse(null)?.toString() != "RenderSystem" || call.arguments.size != 2) return null
        val lightArgs = call.arguments.joinToString(", ")
        mixins.register(project, Neo2612GeneratedMixins.Mixin(
            "LegacyGuiLightUniformsMixin", template("LegacyGuiLightUniformsMixin").replace("@GUI_PACKAGE@", guiPackage),
            "net.minecraft.client.renderer.DynamicUniforms", "net/minecraft/client/renderer/DynamicUniforms.java",
            "931c6061aa03a4588c8d3dca6da69b2516511c05f751e992590d0f5f5abffdf7",
            Neo2612GeneratedMixins.Side.CLIENT, family = "model preview light directions"
        ))
        customLighting = true
        return {
            lightingImport.setName(CATNIP_LIGHTING)
            check(override.remove())
            apply.setBody(StaticJavaParser.parseBlock("{ $guiPackage.LegacyGuiLighting.apply($lightArgs); }"))
            type.addMember(StaticJavaParser.parseMethodDeclaration("@Override public void apply() { applyLighting(); }"))
            unit.imports.removeIf { it.nameAsString == "com.mojang.blaze3d.systems.RenderSystem" }
        }
    }

    private fun animations(unit: CompilationUnit, type: ClassOrInterfaceDeclaration): (() -> Unit)? {
        val lightingImport = lightingImportOrNull(unit) ?: return null
        val factories = type.getMethodsByName("defaultBlockElement")
        if (factories.isEmpty()) return null
        val previews = factories.mapNotNull { method ->
            if (method.parameters.size != 1 || method.parameters.single().typeAsString !in setOf("BlockState", "PartialModel")) return@mapNotNull null
            val light = method.body.orElse(null)?.statements?.singleOrNull()?.asReturnStmt()?.expression?.orElse(null) as? MethodCallExpr
                ?: return@mapNotNull null
            if (light.nameAsString != "lighting" || light.arguments.singleOrNull()?.toString() != "DEFAULT_LIGHTING") return@mapNotNull null
            val call = light.scope.orElse(null) as? MethodCallExpr ?: return@mapNotNull null
            if (call.nameAsString == "of" && call.scope.orElse(null)?.toString() == "GuiGameElement" &&
                call.arguments.singleOrNull()?.toString() == method.getParameter(0).nameAsString) call else null
        }
        if (previews.size != factories.size) return null
        return {
            lightingImport.setName(CATNIP_LIGHTING)
            previews.forEach { it.setScope(StaticJavaParser.parseExpression(preview)).setName("preview") }
        }
    }

    private fun guiPreviews(type: ClassOrInterfaceDeclaration): (() -> Unit)? {
        val chains = type.findAll(MethodCallExpr::class.java).mapNotNull { factory ->
            if (factory.nameAsString != "of" || factory.scope.orElse(null)?.toString() != "GuiGameElement" ||
                factory.arguments.size != 1) return@mapNotNull null
            val at = factory.parentNode.orElse(null) as? MethodCallExpr ?: return@mapNotNull null
            val rotate = at.parentNode.orElse(null) as? MethodCallExpr ?: return@mapNotNull null
            val scale = rotate.parentNode.orElse(null) as? MethodCallExpr ?: return@mapNotNull null
            val submit = scale.parentNode.orElse(null) as? MethodCallExpr ?: return@mapNotNull null
            if (at.nameAsString == "at" && at.arguments.size == 3 &&
                rotate.nameAsString == "rotate" && rotate.arguments.size == 3 &&
                scale.nameAsString == "scale" && scale.arguments.size == 1 &&
                submit.nameAsString in setOf("render", "submit") && submit.arguments.size == 1) {
                factory to submit
            } else null
        }
        if (chains.isEmpty()) return null
        return {
            chains.forEach { (factory, submit) ->
                factory.setScope(StaticJavaParser.parseExpression(preview)).setName("preview")
                submit.setName("submit")
            }
        }
    }

    private fun lightingImportOrNull(unit: CompilationUnit) = unit.imports.singleOrNull {
        !it.isStatic && !it.isAsterisk && it.nameAsString in setOf("net.createmod.catnip.gui.ILightingSettings", CATNIP_LIGHTING)
    }

    fun generated(): Map<Path, String> {
        if (!customLighting) return emptyMap()
        val path = project.resolve("src/main/java/" + guiPackage.replace('.', '/') + "/LegacyGuiLighting.java")
        return mapOf(path to template("LegacyGuiLighting").replace("@PACKAGE@", guiPackage))
    }

    private fun template(name: String): String = requireNotNull(javaClass.getResourceAsStream(
        "/rules/neoforge1211to2612/$name.java.template"
    )).bufferedReader().use { it.readText() }

    private companion object {
        const val CATNIP_LIGHTING = "net.createmod.catnip.api.client.gui.ILightingSettings"
    }
}
