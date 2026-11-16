package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory

/** A directional property becomes EnumProperty<Direction>; factory arguments and duplicate rejection are retained. */
internal object Neo2612PropertyContracts {
    private const val SOURCE = "net.minecraft.world.level.block.state.properties.DirectionProperty"
    private const val TARGET = "net.minecraft.world.level.block.state.properties.EnumProperty"
    fun plan(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "create" }) {
            val scope = call.scope.orElse(null) ?: continue
            if (scope.toString() !in setOf(SOURCE, "DirectionProperty")) continue
            if (JavaParserFactory.getContext(scope, types).solveSymbol(scope.toString().substringBefore('.')).isSolved) continue
            val resolved = call.resolve()
            if (resolved.declaringType().qualifiedName != SOURCE) continue
            val parameters = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
            require(parameters in listOf(listOf("java.lang.String"),
                listOf("java.lang.String", "java.util.function.Predicate<net.minecraft.core.Direction>"),
                listOf("java.lang.String", "net.minecraft.core.Direction[]"),
                listOf("java.lang.String", "java.util.Collection<net.minecraft.core.Direction>"))) {
                "Directional property factory overload is not bound: $call"
            }
            require(!JavaParserFactory.getContext(call, types).solveSymbol("net").isSolved) {
                "Directional property target namespace is shadowed by a value: $call"
            }
            val collection = parameters.last() == "java.util.Collection<net.minecraft.core.Direction>"
            actions += {
                call.setScope(StaticJavaParser.parseExpression(TARGET))
                if (collection) {
                    val original = call.getArgument(1)
                    val values = MethodCallExpr(StaticJavaParser.parseExpression("java.util.List"), "copyOf").addArgument(original.clone())
                    call.setArgument(1, values)
                }
                call.arguments.add(1, ClassExpr(StaticJavaParser.parseType("net.minecraft.core.Direction")))
            }
        }
        return actions
    }
}
