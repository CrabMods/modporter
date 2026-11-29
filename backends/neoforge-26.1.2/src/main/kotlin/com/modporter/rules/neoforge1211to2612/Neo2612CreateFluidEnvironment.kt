package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt

/** Transport Create's fluid decisions through the matching target environment and fluid APIs. */
internal class Neo2612CreateFluidEnvironment(private val enabled: Boolean) {
    fun usesCylindricalFog(unit: CompilationUnit): Boolean = enabled &&
        unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null) == "com.simibubi.create.AllFluids"

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val owner = unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null)
        if (owner == "com.simibubi.create.content.fluids.tank.FluidTankBlock") return listOf(planTankComparison(unit))
        if (owner == "com.simibubi.create.content.fluids.FluidMesh") return listOf(planAtlasInset(unit))
        if (owner == "com.simibubi.create.foundation.fluid.FluidRenderer") return listOf(planFluidPose(unit))
        if (usesCylindricalFog(unit)) return listOf {
            unit.imports.removeIf { it.nameAsString == "net.minecraft.client.renderer.FogRenderer.FogMode" }
        }
        if (owner == "com.simibubi.create.content.equipment.armor.RemainingAirOverlay") return listOf(planEyeFluid(unit))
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

    private fun planFluidPose(unit: CompilationUnit): () -> Unit {
        val calls = unit.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString in setOf("renderStillTiledFace", "renderTiledFace") &&
                it.scope.orElse(null)?.toString() == "FluidRenderHelper"
        }
        require(calls.map { it.nameAsString }.toSet() == setOf("renderStillTiledFace", "renderTiledFace") &&
            calls.size == 2 && calls.all { it.arguments.size in 11..12 && it.getArgument(7).toString() == "ms" })
        return {
            calls.forEach { it.setArgument(7, StaticJavaParser.parseExpression("ms.last()")) }
        }
    }

    private fun planAtlasInset(unit: CompilationUnit): () -> Unit {
        val owner = unit.primaryType.orElseThrow() as ClassOrInterfaceDeclaration
        val sites = owner.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "uvShrinkRatio" && it.scope.orElse(null)?.toString() == "texture" && it.arguments.isEmpty()
        }
        require(sites.size == 2 && sites.all { it.resolve().declaringType().qualifiedName == "net.minecraft.client.renderer.texture.TextureAtlasSprite" })
        return {
            for (call in sites) {
                call.removeScope()
                call.setName("modporterUvShrinkRatio").addArgument("texture")
            }
            owner.addMember(StaticJavaParser.parseMethodDeclaration("""
                private static float modporterUvShrinkRatio(net.minecraft.client.renderer.texture.TextureAtlasSprite sprite) {
                    float width = (float) sprite.contents().width() / (sprite.getU1() - sprite.getU0());
                    float height = (float) sprite.contents().height() / (sprite.getV1() - sprite.getV0());
                    return 4.0F / Math.max(height, width);
                }
            """.trimIndent()))
        }
    }

    private fun planTankComparison(unit: CompilationUnit): () -> Unit {
        val call = unit.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "isFluidStackIdentical" && it.scope.orElseThrow().toString() == "fluidInTank" &&
                it.arguments.map(Any::toString) == listOf("prevFluidInTank")
        }
        require(call.resolve().declaringType().qualifiedName == FLUID_STACK)
        return {
            // Both values are the non-null tank snapshots. The old instance method delegated to this same comparison.
            call.setScope(StaticJavaParser.parseExpression(FLUID_STACK)).setName("matches")
            call.arguments.addFirst(StaticJavaParser.parseExpression("fluidInTank"))
        }
    }

    private fun planEyeFluid(unit: CompilationUnit): () -> Unit {
        val render = unit.primaryType.orElseThrow().getMethodsByName("render").single()
        val eyes = render.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "getEyeInFluidType" && it.scope.orElse(null)?.toString() == "player" && it.arguments.isEmpty()
        }
        val air = eyes.single { (it.parentNode.orElse(null) as? MethodCallExpr)?.nameAsString == "isAir" }
        val drown = render.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "canDrownInFluidType" && it.scope.orElse(null)?.toString() == "player" &&
                it.arguments.size == 1 && it.getArgument(0) === eyes.single { eye -> eye !== air }
        }
        require(eyes.size == 2 && eyes.all { it.resolve().declaringType().qualifiedName == "net.minecraft.world.entity.Entity" } &&
            drown.resolve().declaringType().qualifiedName == "net.neoforged.neoforge.common.extensions.ILivingEntityExtension")
        val statement = drown.findAncestor(ExpressionStmt::class.java).orElseThrow()
        val body = statement.parentNode.orElseThrow() as BlockStmt
        return {
            air.setName("getFirstEyeInFluidType")
            val eye = "modporterEyeFluid"
            // Keep the second eye-fluid read at the original breath decision. Water uses the old entity-type tag;
            // all other fluids still consult their own canDrownIn hook.
            body.addStatement(body.statements.indexOf(statement),
                StaticJavaParser.parseStatement("var $eye = player.getFirstEyeInFluidType();"))
            check(drown.replace(StaticJavaParser.parseExpression(
                "($eye == net.neoforged.neoforge.common.NeoForgeMod.WATER_TYPE.value() " +
                    "? !player.is(net.minecraft.tags.EntityTypeTags.CAN_BREATHE_UNDER_WATER) : $eye.canDrownIn(player))")))
        }
    }

    private companion object {
        const val FLUID_STACK = "net.neoforged.neoforge.fluids.FluidStack"
        const val DIMENSION = "net.minecraft.world.level.dimension.DimensionType"
        const val WATER_EVAPORATES = "net.minecraft.world.attribute.EnvironmentAttributes.WATER_EVAPORATES"
        val POSITIONS = mapOf(
            "com.simibubi.create.foundation.utility.BlockHelper" to mapOf("destroyBlockAs" to "pos", "placeSchematicBlock" to "target"),
            "com.simibubi.create.content.fluids.OpenEndedPipe" to mapOf("provideFluidToSpace" to "outputPos"),
            "com.simibubi.create.content.fluids.transfer.FluidFillingBehaviour" to mapOf("tryDeposit" to "rootPos")
        )
    }
}
