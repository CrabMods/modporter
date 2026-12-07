package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path

/** Add legacy humanoid armor/backtank render layers to the same renderer families during AddLayers. */
internal class Neo2612LegacyBacktankLayer(
    private val project: Path,
    private val units: List<CompilationUnit>,
    private val pkg: () -> String
) {
    private val layerClass = units.asSequence()
        .mapNotNull { it.primaryType.orElse(null) as? ClassOrInterfaceDeclaration }
        .firstOrNull { type ->
            val registerAll = type.getMethodsByName("registerOnAll").singleOrNull() ?: return@firstOrNull false
            val registerOne = type.getMethodsByName("registerOn").singleOrNull() ?: return@firstOrNull false
            val render = type.getMethodsByName("render").firstOrNull() ?: return@firstOrNull false
            registerAll.parameters.singleOrNull()?.typeAsString == "EntityRenderDispatcher" &&
                registerOne.parameters.singleOrNull()?.typeAsString == "EntityRenderer<?>" &&
                registerOne.findAll(InstanceOfExpr::class.java).map { it.toString() }.toSet().containsAll(REGISTRATION_TESTS) &&
                render.findAll(InstanceOfExpr::class.java).any { it.toString() == "entityModel instanceof HumanoidModel<?> model" }
        }
    private val layer = layerClass?.findCompilationUnit()?.orElse(null)
    private val layerSimple = layerClass?.nameAsString

    private val registrationCalls: List<Pair<CompilationUnit, MethodCallExpr>> = if (layerSimple == null) emptyList() else {
        units.flatMap { unit ->
            unit.findAll(MethodCallExpr::class.java).mapNotNull { call ->
                if (call.nameAsString != "registerOnAll" || call.arguments.size != 1) return@mapNotNull null
                if (call.scope.orElse(null)?.toString() != layerSimple) return@mapNotNull null
                val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return@mapNotNull null
                val param = enclosing.parameters.singleOrNull() ?: return@mapNotNull null
                if (param.typeAsString.substringAfterLast('.') != "AddLayers") return@mapNotNull null
                unit to call
            }
        }
    }

    val used = layer != null && registrationCalls.isNotEmpty()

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

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!used) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        if (unit === layer) actions += layer(unit)
        val unitRegistrations = registrationCalls.filter { it.first === unit }.map { it.second }
        if (unitRegistrations.isNotEmpty()) actions += listener(unitRegistrations)
        return actions
    }

    private fun listener(calls: List<MethodCallExpr>): () -> Unit = {
        for (call in calls) {
            val enclosing = call.findAncestor(MethodDeclaration::class.java).orElseThrow()
            call.setArgument(0, NameExpr(enclosing.parameters.single().nameAsString))
        }
    }

    private fun layer(unit: CompilationUnit): () -> Unit {
        val owner = unit.getType(0).asClassOrInterfaceDeclaration()
        val ownerSimple = owner.nameAsString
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
                    $packageName.LegacyVanillaLayers.livingTargets(event).forEach($ownerSimple::registerOn);
                }
            """.trimIndent()))
            one.setParameters(NodeList(StaticJavaParser.parseParameter("$target<?, ?> renderer")))
            one.setBody(StaticJavaParser.parseBlock("""
                {
                    if (renderer == null || !(renderer.legacyModel() instanceof $packageName.LegacyHumanoidModel<?>)) return;
                    (($target) renderer).addLayer(new $ownerSimple(renderer));
                }
            """.trimIndent()))
            imports.forEach { it.remove() }
        }
    }

    private companion object {
        val REGISTRATION_TESTS = setOf("entityRenderer instanceof LivingEntityRenderer<?, ?> livingRenderer",
            "livingRenderer.getModel() instanceof HumanoidModel")
    }
}
