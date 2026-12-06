package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr

/** Keep the first port's minecart kinds and constructor initialization in the mounted contraption code. */
internal class Neo2612CreateMinecartFactories(private val enabled: Boolean) {
    fun replacement(unit: CompilationUnit): String? {
        if (!enabled || unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null) != FACTORIES) return null
        return requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyCreateMinecartFactories.java.template"))
            .bufferedReader().use { it.readText() }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val owner = unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null)
        if (owner == SCENES) return planScenes(unit)
        if (owner != ITEM) return emptyList()
        val field = unit.getClassByName("MinecartContraptionItem").orElseThrow()
            .getFieldByName("minecartType").orElseThrow().getVariable(0)
        val call = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "getMinecartType" && it.arguments.isEmpty() }
        require(unit.imports.any { it.nameAsString == SOURCE_TYPE } && field.type.asString() == "AbstractMinecart.Type" &&
            call.resolve().declaringType().qualifiedName == "net.minecraft.world.entity.vehicle.AbstractMinecart")
        return listOf({
            val query = MethodCallExpr(StaticJavaParser.parseExpression(FACTORIES), "typeOf")
                .addArgument(call.scope.orElseThrow().clone())
            check(call.replace(query)) { "Minecart kind query left its original receiver" }
        })
    }

    private fun planScenes(unit: CompilationUnit): List<() -> Unit> {
        val references = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "createCart" }.map { call ->
            val method = call.resolve()
            require(call.arguments.size == 3 && method.getParam(2).type.describe() ==
                "net.createmod.ponder.api.element.MinecartElement.MinecartConstructor") { "Unexpected Create Ponder cart factory: $call" }
            val reference = call.getArgument(2) as MethodReferenceExpr
            require(reference.identifier == "new") { "Expected a Create Ponder cart constructor: $reference" }
            val type = reference.scope.asTypeExpr().type.resolve().describe()
            reference to PONDER_FACTORIES.getValue(type)
        }
        require(references.groupingBy { it.second }.eachCount() == mapOf("rideable" to 6, "chest" to 1, "furnace" to 1))
        val imports = unit.imports.filter { it.nameAsString in PONDER_FACTORIES }
        return listOf({
            for ((reference, method) in references) {
                check(reference.replace(StaticJavaParser.parseExpression("$FACTORIES::$method")))
            }
            imports.forEach { it.remove() }
        })
    }

    companion object {
        const val RULE = "neo2612-create-minecart-factories"
        const val SOURCE_TYPE = "net.minecraft.world.entity.vehicle.AbstractMinecart.Type"
        const val TARGET_TYPE = "com.modporter.generated.create.compat.LegacyMinecartFactories.Type"
        private const val FACTORIES = "com.modporter.generated.create.compat.LegacyMinecartFactories"
        private const val ITEM = "com.simibubi.create.content.contraptions.mounted.MinecartContraptionItem"
        private const val SCENES = "com.simibubi.create.infrastructure.ponder.scenes.CartAssemblerScenes"
        private val PONDER_FACTORIES = mapOf("net.minecraft.world.entity.vehicle.Minecart" to "rideable",
            "net.minecraft.world.entity.vehicle.MinecartChest" to "chest", "net.minecraft.world.entity.vehicle.MinecartFurnace" to "furnace")
    }
}
