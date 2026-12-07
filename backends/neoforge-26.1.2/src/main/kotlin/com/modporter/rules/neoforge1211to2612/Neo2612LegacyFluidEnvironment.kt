package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt

/** Transport legacy fluid environment decisions through the matching target environment and fluid APIs. */
internal class Neo2612LegacyFluidEnvironment {
    fun usesCylindricalFog(unit: CompilationUnit): Boolean {
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString != "modifyFogRender" || method.parameters.size != 7) continue
            val body = method.body.orElse(null) ?: continue
            val calls = body.findAll(MethodCallExpr::class.java).filter {
                runCatching { it.resolve().declaringType().qualifiedName == RENDER_SYSTEM }.getOrDefault(false) &&
                    it.nameAsString.contains("Fog")
            }
            val shapeCalls = calls.filter { it.nameAsString == "setShaderFogShape" }
            val startCalls = calls.filter { it.nameAsString == "setShaderFogStart" }
            val endCalls = calls.filter { it.nameAsString == "setShaderFogEnd" }
            if (shapeCalls.size == 1 && startCalls.size == 1 && endCalls.size == 1) {
                val shapeCall = shapeCalls.single()
                val shapeArg = shapeCall.getArgument(0)
                val isCylinder = runCatching {
                    val resolved = (shapeArg as? FieldAccessExpr)?.resolve()
                    resolved != null && resolved.isEnumConstant &&
                        resolved.asEnumConstant().type.describe() == FOG_SHAPE &&
                        resolved.name == "CYLINDER"
                }.getOrDefault(false)
                val block = shapeCall.parentNode.orElse(null)?.parentNode?.orElse(null)
                if (isCylinder && block != null &&
                    (startCalls + endCalls).all { it.parentNode.orElse(null)?.parentNode?.orElse(null) === block }) {
                    return true
                }
            }
        }
        return false
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        if (usesCylindricalFog(unit)) {
            actions += { unit.imports.removeIf { it.nameAsString == FOG_MODE } }
        }
        actions += planTankComparisons(unit)
        actions += planAtlasInsets(unit)
        actions += planFluidPoses(unit)
        actions += planEyeFluids(unit)
        return actions
    }

    private fun planFluidPoses(unit: CompilationUnit): List<() -> Unit> {
        val calls = unit.findAll(MethodCallExpr::class.java).filter { call ->
            call.nameAsString in setOf("renderStillTiledFace", "renderTiledFace") &&
                call.arguments.size in 11..12 &&
                runCatching { call.getArgument(7).calculateResolvedType().describe() == POSE_STACK }.getOrDefault(false)
        }
        return calls.map { call ->
            val arg = call.getArgument(7)
            ({ call.setArgument(7, StaticJavaParser.parseExpression("$arg.last()")) })
        }
    }

    private fun planAtlasInsets(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (owner in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (owner.parentNode.orElse(null) !is CompilationUnit) continue
            val sites = owner.findAll(MethodCallExpr::class.java).filter { call ->
                call.nameAsString == "uvShrinkRatio" && call.arguments.isEmpty() && call.scope.isPresent &&
                    runCatching { call.resolve().declaringType().qualifiedName == ATLAS_SPRITE }.getOrDefault(false)
            }
            if (sites.isEmpty()) continue
            actions += {
                for (call in sites) {
                    val sprite = call.scope.orElseThrow().clone()
                    call.removeScope()
                    call.setName("modporterUvShrinkRatio").addArgument(sprite)
                }
                if (owner.getMethodsByName("modporterUvShrinkRatio").isEmpty()) {
                    owner.addMember(StaticJavaParser.parseMethodDeclaration("""
                        private static float modporterUvShrinkRatio($ATLAS_SPRITE sprite) {
                            float width = (float) sprite.contents().width() / (sprite.getU1() - sprite.getU0());
                            float height = (float) sprite.contents().height() / (sprite.getV1() - sprite.getV0());
                            return 4.0F / Math.max(height, width);
                        }
                    """.trimIndent()))
                }
            }
        }
        return actions
    }

    private fun planTankComparisons(unit: CompilationUnit): List<() -> Unit> {
        val calls = unit.findAll(MethodCallExpr::class.java).filter { call ->
            call.nameAsString == "isFluidStackIdentical" && call.arguments.size == 1 && call.scope.isPresent &&
                runCatching { call.resolve().declaringType().qualifiedName == FLUID_STACK }.getOrDefault(false)
        }
        return calls.map { call ->
            val receiver = call.scope.orElseThrow()
            require(receiver is NameExpr || receiver is FieldAccessExpr) {
                "FluidStack#isFluidStackIdentical receiver requires side-effect-free expression: $call"
            }
            ({
                call.setScope(StaticJavaParser.parseExpression(FLUID_STACK)).setName("matches")
                call.arguments.addFirst(receiver.clone())
            })
        }
    }

    private fun planEyeFluids(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            val body = method.body.orElse(null) ?: continue
            val eyes = body.findAll(MethodCallExpr::class.java).filter { call ->
                call.nameAsString == "getEyeInFluidType" && call.arguments.isEmpty() && call.scope.isPresent &&
                    runCatching { call.resolve().declaringType().qualifiedName == ENTITY }.getOrDefault(false)
            }
            if (eyes.isEmpty()) continue
            val drowns = body.findAll(MethodCallExpr::class.java).filter { call ->
                call.nameAsString == "canDrownInFluidType" && call.arguments.size == 1 &&
                    call.scope.isPresent && call.getArgument(0) in eyes &&
                    runCatching { call.resolve().declaringType().qualifiedName == LIVING_EXT }.getOrDefault(false)
            }
            if (drowns.size != 1 || eyes.size != 2) continue
            val drown = drowns.single()
            val eyeForDrown = eyes.single { it === drown.getArgument(0) }
            val air = eyes.single { it !== eyeForDrown }
            if ((air.parentNode.orElse(null) as? MethodCallExpr)?.nameAsString != "isAir") continue
            val playerExpr = drown.scope.orElseThrow()
            if (playerExpr !is NameExpr && playerExpr !is FieldAccessExpr) continue
            if (air.scope.orElse(null)?.toString() != playerExpr.toString()) continue
            val statement = drown.findAncestor(ExpressionStmt::class.java).orElse(null) ?: continue
            val stmtBlock = statement.parentNode.orElse(null) as? BlockStmt ?: continue
            actions += {
                air.setName("getFirstEyeInFluidType")
                val eyeVar = "modporterEyeFluid"
                stmtBlock.addStatement(stmtBlock.statements.indexOf(statement),
                    StaticJavaParser.parseStatement("var $eyeVar = $playerExpr.getFirstEyeInFluidType();"))
                check(drown.replace(StaticJavaParser.parseExpression(
                    "($eyeVar == net.neoforged.neoforge.common.NeoForgeMod.WATER_TYPE.value() " +
                        "? !$playerExpr.is(net.minecraft.tags.EntityTypeTags.CAN_BREATHE_UNDER_WATER) : $eyeVar.canDrownIn($playerExpr))")))
            }
        }
        return actions
    }

    private fun planUltraWarmQueries(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "ultraWarm" || call.arguments.isNotEmpty()) continue
            val source = runCatching { call.resolve() }.getOrNull() ?: continue
            if (source.declaringType().qualifiedName != DIMENSION) continue
            val dimension = call.scope.orElse(null) as? MethodCallExpr ?: continue
            if (dimension.nameAsString != "dimensionType" || dimension.arguments.isNotEmpty()) continue
            val level = dimension.scope.orElse(null) ?: continue
            if (runCatching { level.calculateResolvedType().describe() != LEVEL }.getOrDefault(true)) continue
            val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
            val pos = inferBlockPosForLevel(method, call, level)
                ?: throw IllegalArgumentException("Fluid evaporation decision needs an affected block position: $call")
            actions += {
                check(call.replace(StaticJavaParser.parseExpression("$level.environmentAttributes().getValue($WATER_EVAPORATES, $pos)")))
            }
        }
        return actions
    }

    private fun inferBlockPosForLevel(method: MethodDeclaration, call: MethodCallExpr, level: Expression): String? {
        val body = method.body.orElse(null) ?: return null
        val enclosingClass = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
        val inScope = mutableSetOf<String>()
        method.parameters.forEach { p ->
            if (runCatching { p.type.resolve().describe() == BLOCK_POS }.getOrDefault(false)) inScope += p.nameAsString
        }
        enclosingClass?.fields?.forEach { f ->
            f.variables.forEach { v ->
                if (runCatching { v.type.resolve().describe() == BLOCK_POS }.getOrDefault(false)) inScope += v.nameAsString
            }
        }
        val callPos = call.begin.orElse(null)
        body.findAll(VariableDeclarator::class.java).forEach { v ->
            val vPos = v.begin.orElse(null)
            if (callPos != null && vPos != null && (vPos.line < callPos.line || (vPos.line == callPos.line && vPos.column < callPos.column)) &&
                runCatching { v.type.resolve().describe() == BLOCK_POS }.getOrDefault(false)) {
                var block: Node? = v.findAncestor(BlockStmt::class.java).orElse(null)
                while (block != null && block !== body) {
                    if (block.isAncestorOf(call)) break
                    block = block.parentNode.orElse(null)
                }
                if (block != null && block.isAncestorOf(call)) inScope += v.nameAsString
            }
        }
        val levelText = level.toString()
        val levelMethods = setOf("getBlockState", "getFluidState", "getBlockEntity", "isLoaded", "setBlock")
        val usedPositions = body.findAll(MethodCallExpr::class.java).mapNotNull { m ->
            if (m.nameAsString in levelMethods && m.scope.orElse(null)?.toString() == levelText && m.arguments.isNotEmpty()) {
                val arg = m.getArgument(0) as? NameExpr
                arg?.nameAsString?.takeIf { it in inScope }
            } else null
        }.distinct()
        return usedPositions.singleOrNull() ?: inScope.singleOrNull()
    }

    private companion object {
        const val FLUID_STACK = "net.neoforged.neoforge.fluids.FluidStack"
        const val DIMENSION = "net.minecraft.world.level.dimension.DimensionType"
        const val LEVEL = "net.minecraft.world.level.Level"
        const val BLOCK_POS = "net.minecraft.core.BlockPos"
        const val WATER_EVAPORATES = "net.minecraft.world.attribute.EnvironmentAttributes.WATER_EVAPORATES"
        const val RENDER_SYSTEM = "com.mojang.blaze3d.systems.RenderSystem"
        const val FOG_SHAPE = "com.mojang.blaze3d.shaders.FogShape"
        const val FOG_MODE = "net.minecraft.client.renderer.FogRenderer.FogMode"
        const val POSE_STACK = "com.mojang.blaze3d.vertex.PoseStack"
        const val ATLAS_SPRITE = "net.minecraft.client.renderer.texture.TextureAtlasSprite"
        const val ENTITY = "net.minecraft.world.entity.Entity"
        const val LIVING_EXT = "net.neoforged.neoforge.common.extensions.ILivingEntityExtension"
    }
}
