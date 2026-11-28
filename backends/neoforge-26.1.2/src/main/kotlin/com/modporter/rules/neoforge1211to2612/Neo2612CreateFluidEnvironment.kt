package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr

/** Read the target's water evaporation attribute at the block affected by each source decision. */
internal class Neo2612CreateFluidEnvironment(private val enabled: Boolean) {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val owner = unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null)
        val locations = POSITIONS[owner] ?: return emptyList()
        val queries = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "ultraWarm" }.map { call ->
            val source = call.resolve()
            val dimension = call.scope.orElseThrow().asMethodCallExpr()
            val level = dimension.scope.orElseThrow()
            val method = call.findAncestor(MethodDeclaration::class.java).orElseThrow().nameAsString
            require(source.declaringType().qualifiedName == DIMENSION && call.arguments.isEmpty() &&
                dimension.nameAsString == "dimensionType" && dimension.arguments.isEmpty() && level.toString() == "world" &&
                level.calculateResolvedType().describe() == "net.minecraft.world.level.Level") {
                "Create's fluid evaporation decision is no longer a dimension read of its level: $call"
            }
            require(method in locations) { "Create's fluid evaporation decision needs an affected block position: $method" }
            Triple(call, method, locations.getValue(method))
        }
        require(queries.map { it.second }.toSet() == locations.keys && queries.size == locations.size)
        return queries.map { (call, _, pos) ->
            { check(call.replace(StaticJavaParser.parseExpression("world.environmentAttributes().getValue($WATER_EVAPORATES, $pos)"))) }
        }
    }

    private companion object {
        const val DIMENSION = "net.minecraft.world.level.dimension.DimensionType"
        const val WATER_EVAPORATES = "net.minecraft.world.attribute.EnvironmentAttributes.WATER_EVAPORATES"
        val POSITIONS = mapOf(
            "com.simibubi.create.foundation.utility.BlockHelper" to mapOf("destroyBlockAs" to "pos", "placeSchematicBlock" to "target"),
            "com.simibubi.create.content.fluids.OpenEndedPipe" to mapOf("provideFluidToSpace" to "outputPos"),
            "com.simibubi.create.content.fluids.transfer.FluidFillingBehaviour" to mapOf("tryDeposit" to "rootPos")
        )
    }
}
