package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.expr.ObjectCreationExpr

/** The native Flywheel builder still samples the full-dark air view at BlockPos.ZERO. */
internal class Neo2612CreateFlywheelModels(private val enabled: Boolean) {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val owner = unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null)
        if (owner !in setOf(WATER_WHEEL, SPECIAL_MODELS)) return emptyList()
        val imported = unit.imports.single { !it.isStatic && !it.isAsterisk && it.nameAsString == SOURCE }
        val build = unit.findAll(ObjectCreationExpr::class.java).single {
            it.type.nameWithScope == "BakedModelBuilder" && it.type.resolve().asReferenceType().qualifiedName == SOURCE
        }
        val wheel = owner == WATER_WHEEL
        val input = build.arguments.single()
        require(input.toString() == if (wheel) "model" else "it.partial.get()") {
            "Create's Flywheel model builder source changed: $build"
        }
        return listOf({
            imported.setName(TARGET)
            build.setType("BlockModelBuilder")
            if (wheel) {
                val bridge = ObjectCreationExpr(null, StaticJavaParser.parseClassOrInterfaceType(
                    "com.modporter.generated.create.v2612.client.model.LegacyBlockModelBridge"),
                    NodeList(input.clone(), StaticJavaParser.parseExpression("net.minecraft.world.level.block.Blocks.AIR.defaultBlockState()")))
                build.setArgument(0, bridge)
            }
        })
    }

    companion object {
        const val SOURCE_API = "dev.engine-room.flywheel:flywheel-neoforge-api-1.21.1"
        const val TARGET_API = "dev.engine-room.flywheel:flywheel-neoforge:1.0.7-mc26.1-16:api"
        private const val SOURCE = "dev.engine_room.flywheel.lib.model.baked.BakedModelBuilder"
        private const val TARGET = "dev.engine_room.flywheel.lib.model.baked.BlockModelBuilder"
        private const val WATER_WHEEL = "com.simibubi.create.content.kinetics.waterwheel.WaterWheelVisual"
        private const val SPECIAL_MODELS = "com.simibubi.create.foundation.render.SpecialModels"
    }
}
