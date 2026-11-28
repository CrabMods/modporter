package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path

/** Add the original backtank layer to the same humanoid renderer families during AddLayers. */
internal class Neo2612CreateBacktankLayer(project: Path, units: List<CompilationUnit>, private val pkg: () -> String) {
    private val layer = units.firstOrNull { it.primaryType.flatMap { type -> type.fullyQualifiedName }.orElse(null) == LAYER }
    private val listeners = units.firstOrNull { it.primaryType.flatMap { type -> type.fullyQualifiedName }.orElse(null) == LISTENERS }
    val used = layer != null && listeners != null && Neo2612CreateSourceSnapshot().matches(project)

    fun retargetsPattern(test: InstanceOfExpr): Boolean {
        if (!used || test.findCompilationUnit().orElse(null) !== layer) return false
        val method = test.findAncestor(MethodDeclaration::class.java).orElse(null)?.nameAsString
        return when (method) {
            "registerOn" -> test.toString() in REGISTRATION_TESTS
            "render" -> test.toString() == "entityModel instanceof HumanoidModel<?> model"
            else -> false
        }
    }

    /** This pattern reads the layer parent's legacy model, which is separate from the vanilla mixin's model. */
    fun legacyParentModel(type: ClassOrInterfaceType): Boolean {
        if (type.nameAsString != "HumanoidModel") return false
        val test = type.findAncestor(InstanceOfExpr::class.java).orElse(null) ?: return false
        return retargetsPattern(test)
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = when {
        !used -> emptyList()
        unit === layer -> listOf(layer(unit))
        unit === listeners -> listOf(listener(unit))
        else -> emptyList()
    }

    private fun listener(unit: CompilationUnit): () -> Unit {
        val method = unit.findAll(MethodDeclaration::class.java).single { it.nameAsString == "addEntityRendererLayers" }
        require(method.parameters.single().nameAsString == "event")
        val call = method.findAll(MethodCallExpr::class.java).single { it.toString() == "BacktankArmorLayer.registerOnAll(dispatcher)" }
        return { call.setArgument(0, NameExpr("event")) }
    }

    private fun layer(unit: CompilationUnit): () -> Unit {
        val owner = unit.getType(0).asClassOrInterfaceDeclaration()
        val all = owner.getMethodsByName("registerOnAll").single()
        val one = owner.getMethodsByName("registerOn").single()
        require(all.parameters.single().typeAsString == "EntityRenderDispatcher" && one.parameters.single().typeAsString == "EntityRenderer<?>")
        require(all.findAll(MethodCallExpr::class.java).count { it.nameAsString == "registerOn" } == 2)
        require(one.findAll(MethodCallExpr::class.java).count { it.nameAsString == "addLayer" } == 1)
        val imports = unit.imports.filter {
            it.nameAsString in setOf("net.minecraft.client.renderer.entity.EntityRenderDispatcher",
                "net.minecraft.client.renderer.entity.EntityRenderer", "net.minecraft.client.renderer.entity.LivingEntityRenderer",
                "net.minecraft.world.entity.player.Player")
        }
        val packageName = pkg()
        val target = "$packageName.LegacyRenderLayerParent.Target"
        return {
            all.setParameters(NodeList(StaticJavaParser.parseParameter(
                "net.neoforged.neoforge.client.event.EntityRenderersEvent.AddLayers event")))
            all.setBody(StaticJavaParser.parseBlock("""
                {
                    for (var skin : event.getSkins()) registerOn($packageName.LegacyVanillaLayers.playerTarget(event, skin));
                    $packageName.LegacyVanillaLayers.livingTargets(event).forEach(BacktankArmorLayer::registerOn);
                }
            """.trimIndent()))
            one.setParameters(NodeList(StaticJavaParser.parseParameter("$target<?, ?> renderer")))
            one.setBody(StaticJavaParser.parseBlock("""
                {
                    if (renderer == null || !(renderer.legacyModel() instanceof $packageName.LegacyHumanoidModel<?>)) return;
                    (($target) renderer).addLayer(new BacktankArmorLayer(renderer));
                }
            """.trimIndent()))
            imports.forEach { it.remove() }
        }
    }

    private companion object {
        const val LAYER = "com.simibubi.create.content.equipment.armor.BacktankArmorLayer"
        const val LISTENERS = "com.simibubi.create.foundation.events.ClientEvents"
        val REGISTRATION_TESTS = setOf("entityRenderer instanceof LivingEntityRenderer<?, ?> livingRenderer",
            "livingRenderer.getModel() instanceof HumanoidModel")
    }
}
