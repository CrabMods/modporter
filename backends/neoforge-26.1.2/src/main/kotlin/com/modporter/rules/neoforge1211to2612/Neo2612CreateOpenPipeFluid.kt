package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr

/** Keep Create's virtual pipe worlds while binding real levels to the target server-only fluid calculation. */
internal object Neo2612CreateOpenPipeFluid {
    private const val PIPE = "com.simibubi.create.content.fluids.OpenEndedPipe"
    private const val ACCESSOR = "com.simibubi.create.foundation.mixin.accessor.FlowingFluidAccessor"
    val owners = setOf(PIPE, ACCESSOR)

    fun plan(unit: CompilationUnit, name: String, helper: String): () -> Unit {
        if (name == PIPE) {
            val call = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "create\$getNewLiquid" }
            require(call.resolve().declaringType().qualifiedName == ACCESSOR && call.arguments.size == 3) {
                "Create pipe changed its fluid-source recomputation: $call"
            }
            val receiver = call.scope.orElseThrow()
            val arguments = listOf(receiver) + call.arguments.toList()
            return {
                val target = MethodCallExpr(StaticJavaParser.parseExpression(helper), "recompute")
                check(call.replace(target))
                arguments.forEach { target.addArgument(it) }
            }
        }
        val owner = unit.getType(0).asClassOrInterfaceDeclaration()
        val original = owner.getMethodsByName("create\$getNewLiquid").single()
        require(original.getParameter(0).type.resolve().describe() == "net.minecraft.world.level.Level") {
            "Create fluid invoker changed its source world type: $original"
        }
        return {
            original.getParameter(0).setType("net.minecraft.server.level.ServerLevel")
            unit.imports.filter { it.nameAsString == "net.minecraft.world.level.Level" }.forEach { it.remove() }
            owner.addMember(StaticJavaParser.parseMethodDeclaration("""
                @Invoker("canPassThroughWall")
                static boolean create${'$'}canPassThroughWall(net.minecraft.core.Direction direction, net.minecraft.world.level.BlockGetter level,
                    BlockPos source, BlockState sourceState, BlockPos target, BlockState targetState) {
                    throw new AssertionError("FlowingFluid wall invoker was not applied");
                }
            """.trimIndent()))
            owner.addMember(StaticJavaParser.parseMethodDeclaration("""
                @Invoker("getDropOff")
                int create${'$'}getDropOff(net.minecraft.world.level.LevelReader level);
            """.trimIndent()))
        }
    }

}
