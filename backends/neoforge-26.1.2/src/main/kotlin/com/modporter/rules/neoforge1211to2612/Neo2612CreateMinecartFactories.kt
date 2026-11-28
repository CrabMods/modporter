package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr

/** Keep the first port's minecart kinds and constructor initialization in the mounted contraption code. */
internal class Neo2612CreateMinecartFactories(private val enabled: Boolean) {
    fun replacement(unit: CompilationUnit): String? {
        if (!enabled || unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null) != FACTORIES) return null
        return requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyCreateMinecartFactories.java.template"))
            .bufferedReader().use { it.readText() }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled || unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null) != ITEM) return emptyList()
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

    companion object {
        const val RULE = "neo2612-create-minecart-factories"
        const val SOURCE_TYPE = "net.minecraft.world.entity.vehicle.AbstractMinecart.Type"
        const val TARGET_TYPE = "com.modporter.generated.create.compat.LegacyMinecartFactories.Type"
        private const val FACTORIES = "com.modporter.generated.create.compat.LegacyMinecartFactories"
        private const val ITEM = "com.simibubi.create.content.contraptions.mounted.MinecartContraptionItem"
    }
}
