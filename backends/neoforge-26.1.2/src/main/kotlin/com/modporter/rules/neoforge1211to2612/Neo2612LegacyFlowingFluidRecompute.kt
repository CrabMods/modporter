package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr

/** Keep virtual pipe worlds while binding real levels to the target server-only flowing-fluid calculation. */
internal object Neo2612LegacyFlowingFluidRecompute {
    private const val MIXIN = "org.spongepowered.asm.mixin.Mixin"
    private const val INVOKER = "org.spongepowered.asm.mixin.gen.Invoker"
    private const val FLOWING_FLUID = "net.minecraft.world.level.material.FlowingFluid"
    private const val LEVEL = "net.minecraft.world.level.Level"
    private const val SERVER_LEVEL = "net.minecraft.server.level.ServerLevel"
    private const val WALL_INVOKER = "modporter\$canPassThroughWall"
    private const val DROP_OFF_INVOKER = "modporter\$getDropOff"

    fun plan(unit: CompilationUnit, helper: String): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val invoker = newLiquidInvoker(type) ?: continue
            require(invoker.parameters.size == 3 &&
                runCatching { invoker.getParameter(0).type.resolve().describe() == LEVEL }.getOrDefault(false)) {
                "FlowingFluid invoker changed its source level parameter: $invoker"
            }
            actions += {
                invoker.getParameter(0).setType(SERVER_LEVEL)
                unit.imports.filter { it.nameAsString == LEVEL }.forEach { it.remove() }
                if (type.getMethodsByName(WALL_INVOKER).isEmpty()) {
                    type.addMember(StaticJavaParser.parseMethodDeclaration("""
                        @Invoker("canPassThroughWall")
                        static boolean $WALL_INVOKER(net.minecraft.core.Direction direction, net.minecraft.world.level.BlockGetter level,
                            BlockPos source, BlockState sourceState, BlockPos target, BlockState targetState) {
                            throw new AssertionError("FlowingFluid wall invoker was not applied");
                        }
                    """.trimIndent()))
                }
                if (type.getMethodsByName(DROP_OFF_INVOKER).isEmpty()) {
                    type.addMember(StaticJavaParser.parseMethodDeclaration("""
                        @Invoker("getDropOff")
                        int $DROP_OFF_INVOKER(net.minecraft.world.level.LevelReader level);
                    """.trimIndent()))
                }
            }
        }

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.arguments.size != 3 || call.scope.isEmpty) continue
            val method = runCatching { call.resolve() }.getOrNull() ?: continue
            val ownerDecl = runCatching { method.declaringType().toAst().orElse(null) as? ClassOrInterfaceDeclaration }.getOrNull()
                ?: continue
            val invoker = newLiquidInvoker(ownerDecl) ?: continue
            if (method.name != invoker.nameAsString) continue
            val accessorFqn = ownerDecl.fullyQualifiedName.orElse(null) ?: continue
            val receiver = call.scope.orElseThrow().clone()
            val arg0 = call.getArgument(0).clone()
            val arg1 = call.getArgument(1).clone()
            val arg2 = call.getArgument(2).clone()
            val invokerName = invoker.nameAsString
            actions += {
                val replacement = StaticJavaParser.parseExpression<MethodCallExpr>(
                    "$helper.recompute(($FLOWING_FLUID) (Object) $receiver, $arg0, $arg1, $arg2, " +
                        "(f, s, p, st) -> (($accessorFqn) (Object) f).$invokerName(s, p, st), " +
                        "$accessorFqn::$WALL_INVOKER, " +
                        "(f, l) -> (($accessorFqn) (Object) f).$DROP_OFF_INVOKER(l))"
                )
                check(call.replace(replacement))
            }
        }
        return actions
    }

    private fun newLiquidInvoker(type: ClassOrInterfaceDeclaration): MethodDeclaration? {
        if (!type.isInterface) return null
        val isFlowingMixin = type.annotations.any { ann ->
            val fqn = runCatching { ann.resolve().qualifiedName }.getOrNull()
            val target = (ann as? SingleMemberAnnotationExpr)?.memberValue as? ClassExpr
            fqn == MIXIN && target != null &&
                runCatching { target.type.resolve().describe() == FLOWING_FLUID }.getOrDefault(false)
        }
        if (!isFlowingMixin) return null
        return type.methods.singleOrNull { m ->
            m.annotations.any { ann ->
                val fqn = runCatching { ann.resolve().qualifiedName }.getOrNull()
                val value = (ann as? SingleMemberAnnotationExpr)?.memberValue as? StringLiteralExpr
                fqn == INVOKER && value?.value == "getNewLiquid"
            }
        }
    }
}
