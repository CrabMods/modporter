package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.ArrayAccessExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory

/**
 * 26.1.2 expands the old integer custom-model selector into one float channel; this is also
 * the native CustomModelDataExpandFix's conversion of saved values. Both signed endpoints of
 * [-2^24, 2^24] are exactly representable. Arbitrary producers and old .value() reads are not
 * owned here: float storage alone cannot round-trip every int or distinguish all payloads.
 */
internal object Neo2612ExactCustomModelData {
    internal const val OWNER = "net.minecraft.world.item.component.CustomModelData"
    private const val LIMIT = 16_777_216L

    fun plan(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> =
        unit.findAll(ObjectCreationExpr::class.java).mapNotNull { creation ->
            if (creation.type.nameAsString != "CustomModelData" ||
                creation.arguments.size != 1 || creation.scope.isPresent || creation.anonymousClassBody.isPresent) return@mapNotNull null
            val constructor = runCatching { creation.resolve() }.getOrNull() ?: return@mapNotNull null
            if (constructor.declaringType().qualifiedName != OWNER || constructor.numberOfParams != 1 ||
                constructor.getParam(0).type.describe() != "int") return@mapNotNull null
            val value = creation.getArgument(0)
            if (creation.comment.isPresent || creation.allContainedComments.isNotEmpty() ||
                !exactInteger(value) && !exactArrayRead(value)) return@mapNotNull null
            // Fully-qualified package names must not name a local value or a nested source type.
            val context = JavaParserFactory.getContext(creation, types)
            if (listOf("java", "net").any { context.solveSymbol(it).isSolved || context.solveType(it).isSolved })
                return@mapNotNull null
            val template = "new $OWNER(java.util.List.of((float) ($value)), java.util.List.of(), java.util.List.of(), java.util.List.of())"
            val action: () -> Unit = {
                check(creation.arguments.singleOrNull() === value && creation.findCompilationUnit().orElse(null) === unit &&
                    "new $OWNER(java.util.List.of((float) ($value)), java.util.List.of(), java.util.List.of(), java.util.List.of())" == template) {
                    "CustomModelData source changed before transport: $creation"
                }
                val replacement = StaticJavaParser.parseExpression<ObjectCreationExpr>(template)
                check(creation.replace(LexicalPreservingPrinter.setup(replacement))) {
                    "Cannot print the exact CustomModelData transport"
                }
            }
            action
        }

    private fun exactInteger(expression: Expression): Boolean {
        val value = integer(unwrap(expression)) ?: return false
        return value in -LIMIT..LIMIT
    }

    private fun integer(expression: Expression): Long? = when (expression) {
        is IntegerLiteralExpr -> runCatching { expression.asNumber().toInt().toLong() }.getOrNull()
        is UnaryExpr -> {
            val operand = unwrap(expression.expression) as? IntegerLiteralExpr
            val value = operand?.let { runCatching { it.asNumber().toInt().toLong() }.getOrNull() }
            when (expression.operator) {
                UnaryExpr.Operator.MINUS -> value?.let { (-it.toInt()).toLong() }
                UnaryExpr.Operator.PLUS -> value
                else -> null
            }
        }
        else -> null
    }

    /** Direct sibling declaration and a single read of the fresh array; no aliases/writes/captures. */
    private fun exactArrayRead(expression: Expression): Boolean {
        val read = unwrap(expression) as? ArrayAccessExpr ?: return false
        val array = unwrap(read.name) as? NameExpr ?: return false
        val binding = runCatching { array.resolve() }.getOrNull() ?: return false
        if (!binding.isVariable) return false
        val node = runCatching { binding.toAst().orElse(null) }.getOrNull() ?: return false
        val local = when (node) {
            is VariableDeclarator -> node
            is VariableDeclarationExpr -> node.variables.singleOrNull()
            else -> null
        } ?: return false
        if (local.nameAsString != array.nameAsString) return false
        val declaration = local.parentNode.orElse(null) as? VariableDeclarationExpr ?: return false
        val earlier = declaration.parentNode.orElse(null) as? ExpressionStmt ?: return false
        val block = earlier.parentNode.orElse(null) as? BlockStmt ?: return false
        if (declaration.variables.size != 1 || !local.type.isArrayType ||
            local.type.asArrayType().componentType.asString() != "int") return false
        val initial = local.initializer.orElse(null) as? ArrayInitializerExpr ?: return false
        if (initial.values.isEmpty() || !initial.values.all(::exactInteger)) return false
        // Keeping scope adjacent also excludes delayed reads in captured expressions, callbacks and nested bodies.
        val index = block.statements.indexOfFirst { it === earlier }
        if (index < 0) return false
        val next = block.statements.getOrNull(index + 1) as? ExpressionStmt ?: return false
        if (!next.isAncestorOf(read)) return false
        val path = generateSequence(read.parentNode.orElse(null)) { it.parentNode.orElse(null) }.takeWhile { it !== next }
        if (path.any { it is com.github.javaparser.ast.expr.LambdaExpr ||
                        it is ObjectCreationExpr && it.anonymousClassBody.isPresent }) return false
        return block.findAll(NameExpr::class.java).none { it !== array && it.nameAsString == array.nameAsString }
    }

    private tailrec fun unwrap(expression: Expression): Expression =
        if (expression is EnclosedExpr) unwrap(expression.inner) else expression
}
