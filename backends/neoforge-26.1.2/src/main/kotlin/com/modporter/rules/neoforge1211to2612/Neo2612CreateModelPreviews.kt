package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import java.nio.file.Path

/** The legacy preview factories keep their model, three-axis pose, and light settings. */
internal class Neo2612CreateModelPreviews(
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
        return when (type.fullyQualifiedName.orElse(null)) {
            "com.simibubi.create.foundation.gui.CustomLightingSettings" -> listOf(lighting(unit, type))
            "com.simibubi.create.compat.jei.category.animations.AnimatedKinetics" -> listOf(animations(unit, type))
            "com.simibubi.create.content.equipment.blueprint.BlueprintScreen" -> listOf(blueprint(type))
            else -> emptyList()
        }
    }

    private fun lighting(unit: CompilationUnit, type: ClassOrInterfaceDeclaration): () -> Unit {
        val apply = type.getMethodsByName("applyLighting").single()
        val override = apply.annotations.single { it.nameAsString == "Override" }
        require(apply.parameters.isEmpty() && apply.body.orElseThrow().statements.single().toString() ==
            "RenderSystem.setShaderLights(light1, light2);")
        val lightingImport = lightingImport(unit)
        mixins.register(project, Neo2612GeneratedMixins.Mixin(
            "LegacyCreateGuiLightUniformsMixin", template("LegacyCreateGuiLightUniformsMixin").replace("@GUI_PACKAGE@", guiPackage),
            "net.minecraft.client.renderer.DynamicUniforms", "net/minecraft/client/renderer/DynamicUniforms.java",
            "931c6061aa03a4588c8d3dca6da69b2516511c05f751e992590d0f5f5abffdf7",
            Neo2612GeneratedMixins.Side.CLIENT, family = "Create model preview light directions"
        ))
        customLighting = true
        return {
            lightingImport.setName(CATNIP_LIGHTING)
            check(override.remove())
            apply.setBody(StaticJavaParser.parseBlock("{ $guiPackage.LegacyCreateGuiLighting.apply(light1, light2); }"))
            type.addMember(StaticJavaParser.parseMethodDeclaration("@Override public void apply() { applyLighting(); }"))
            unit.imports.removeIf { it.nameAsString == "com.mojang.blaze3d.systems.RenderSystem" }
        }
    }

    private fun animations(unit: CompilationUnit, type: ClassOrInterfaceDeclaration): () -> Unit {
        val lightingImport = lightingImport(unit)
        val factories = type.getMethodsByName("defaultBlockElement")
        require(factories.map { it.parameters.single().typeAsString }.toSet() == setOf("BlockState", "PartialModel") &&
            factories.size == 2)
        val previews = factories.map { method ->
            val light = method.body.orElseThrow().statements.single().asReturnStmt().expression.orElseThrow().asMethodCallExpr()
            require(light.nameAsString == "lighting" && light.arguments.singleOrNull()?.toString() == "DEFAULT_LIGHTING")
            light.scope.orElseThrow().asMethodCallExpr().also { call ->
                require(call.nameAsString == "of" && call.scope.orElse(null)?.toString() == "GuiGameElement" &&
                    call.arguments.singleOrNull()?.toString() == method.getParameter(0).nameAsString)
            }
        }
        return {
            lightingImport.setName(CATNIP_LIGHTING)
            previews.forEach { it.setScope(StaticJavaParser.parseExpression(preview)).setName("preview") }
        }
    }

    private fun blueprint(type: ClassOrInterfaceDeclaration): () -> Unit {
        val bg = type.getMethodsByName("renderBg").single()
        val factory = bg.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "of" && it.scope.orElse(null)?.toString() == "GuiGameElement" &&
                it.arguments.singleOrNull()?.toString() == "AllPartialModels.CRAFTING_BLUEPRINT_1x1"
        }
        val at = factory.parentNode.orElseThrow() as MethodCallExpr
        val rotate = at.parentNode.orElseThrow() as MethodCallExpr
        val scale = rotate.parentNode.orElseThrow() as MethodCallExpr
        val submit = scale.parentNode.orElseThrow() as MethodCallExpr
        require(at.nameAsString == "at" && rotate.nameAsString == "rotate" && scale.nameAsString == "scale" &&
            submit.nameAsString in setOf("render", "submit") &&
            at.arguments.map(Any::toString) == listOf("x + background.getWidth() + 20", "y + background.getHeight() - 32", "0") &&
            rotate.arguments.map(Any::toString) == listOf("45", "-45", "22.5f") &&
            scale.arguments.single().toString() == "40" && submit.arguments.single().toString() == "graphics")
        return {
            factory.setScope(StaticJavaParser.parseExpression(preview)).setName("preview")
            submit.setName("submit")
        }
    }

    private fun lightingImport(unit: CompilationUnit) = unit.imports.single {
        !it.isStatic && !it.isAsterisk && it.nameAsString in setOf("net.createmod.catnip.gui.ILightingSettings", CATNIP_LIGHTING)
    }

    fun generated(): Map<Path, String> {
        if (!customLighting) return emptyMap()
        val path = project.resolve("src/main/java/" + guiPackage.replace('.', '/') + "/LegacyCreateGuiLighting.java")
        return mapOf(path to template("LegacyCreateGuiLighting").replace("@PACKAGE@", guiPackage))
    }

    private fun template(name: String): String = requireNotNull(javaClass.getResourceAsStream(
        "/rules/neoforge1211to2612/$name.java.template"
    )).bufferedReader().use { it.readText() }

    private companion object {
        const val CATNIP_LIGHTING = "net.createmod.catnip.api.client.gui.ILightingSettings"
    }
}
