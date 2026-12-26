// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.DoubleLiteralExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.LiteralExpr
import com.github.javaparser.ast.expr.LongLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * Minecraft 26.1.2 reordered {@code Mth.clampedLerp} parameters from 1.21.1
 * {@code (start, end, delta)} to 26.1.2 {@code (factor, min, max)} while keeping identical
 * {@code (DDD)D} and {@code (FFF)F} JVM descriptors.
 *
 * Pure, non-throwing arguments are reordered in place; calls with potential side effects or
 * exceptions delegate to a zero-reflection static helper so left-to-right Java argument evaluation
 * order is preserved identically.
 */
internal class Neo2612MathContracts(
    private val project: Path,
    units: List<Pair<CompilationUnit, Path>>,
    private val types: TypeSolver
) {
    private val plans = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val reprints = IdentityHashMap<CompilationUnit, MutableList<Expression>>()
    private val helperRoots = linkedSetOf<Path>()
    private var inPlaceCalls = 0
    private var helperCalls = 0

    private val owner by lazy {
        requireNotNull(Neo2612ModMetadata.supportOwner(project)) {
            "Legacy math contracts need an owning mod id or rootProject.name"
        }
    }
    private val pkg by lazy { "com.modporter.generated.$owner.v2612.math" }
    private val helperFqn by lazy { "$pkg.LegacyMath" }

    init {
        if (types.tryToSolveType(MTH).isSolved) {
            for ((unit, root) in units) {
                for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
                    if (reference.identifier != "clampedLerp") continue
                    val resolution = runCatching { reference.resolve() }
                    if (resolution.isFailure) {
                        val scope = runCatching { Neo2612Resolution.referenceScope(reference.scope, types) }.getOrNull()
                        require(scope?.isReferenceType != true ||
                            scope.asReferenceType().typeDeclaration.orElse(null)?.qualifiedName != MTH) {
                            "Cannot bind possible Mth::clampedLerp method reference: $reference"
                        }
                        continue
                    }
                    require(!isClampedLerp(resolution.getOrThrow())) {
                        "Mth::clampedLerp method reference cannot reorder parameters without an explicit adapter: $reference"
                    }
                }
                for (call in unit.findAll(MethodCallExpr::class.java)) {
                    if (call.nameAsString != "clampedLerp" || call.arguments.size != 3) continue
                    if (Neo2612Resolution.cannotBeOwnedBy(call, setOf(MTH), types)) continue
                    val method = try {
                        Neo2612Resolution.method(call, types)
                    } catch (failure: Exception) {
                        throw IllegalArgumentException("Cannot bind possible Mth.clampedLerp call: $call", failure)
                    }
                    if (!isClampedLerp(method)) continue
                    val start = call.getArgument(0)
                    val end = call.getArgument(1)
                    val delta = call.getArgument(2)
                    if (isPureReorderable(start) && isPureReorderable(end) && isPureReorderable(delta)) {
                        reprints.getOrPut(unit) { mutableListOf() } += call
                        plans.getOrPut(unit) { mutableListOf() } += {
                            val arg0 = call.getArgument(0).clone()
                            val arg1 = call.getArgument(1).clone()
                            val arg2 = call.getArgument(2).clone()
                            call.setArgument(0, arg2)
                            call.setArgument(1, arg0)
                            call.setArgument(2, arg1)
                        }
                        inPlaceCalls++
                    } else {
                        require(!JavaParserFactory.getContext(call, types).solveSymbol("com").isSolved) {
                            "Legacy math helper package is shadowed by a source value named com: $call"
                        }
                        helperRoots.add(root.toAbsolutePath().normalize())
                        reprints.getOrPut(unit) { mutableListOf() } += call
                        plans.getOrPut(unit) { mutableListOf() } += {
                            call.setScope(StaticJavaParser.parseExpression(helperFqn))
                        }
                        helperCalls++
                    }
                }
            }
            if (helperCalls > 0) {
                for (target in targetHelperPaths()) {
                    require(!Files.exists(target)) {
                        "Legacy math helper collides with existing source $target"
                    }
                }
            }
        }
    }

    private fun isClampedLerp(method: ResolvedMethodDeclaration): Boolean {
        if (method.name != "clampedLerp" || method.declaringType().qualifiedName != MTH || method.numberOfParams != 3) {
            return false
        }
        val params = (0 until 3).map { method.getParam(it).type.erasure().describe() }
        return params == DOUBLE_PARAMS || params == FLOAT_PARAMS
    }

    /** True only when evaluating this expression has no side effects and cannot throw. */
    private fun isPureReorderable(expr: Expression): Boolean = when (expr) {
        is LiteralExpr, is NameExpr, is ThisExpr -> true
        is EnclosedExpr -> isPureReorderable(expr.inner)
        is CastExpr -> isPureReorderable(expr.expression)
        is UnaryExpr -> expr.operator in PURE_UNARY_OPS && isPureReorderable(expr.expression)
        is ConditionalExpr -> isPureReorderable(expr.condition) &&
            isPureReorderable(expr.thenExpr) &&
            isPureReorderable(expr.elseExpr)
        is BinaryExpr -> when (expr.operator) {
            in PURE_BINARY_OPS -> isPureReorderable(expr.left) && isPureReorderable(expr.right)
            BinaryExpr.Operator.DIVIDE -> isPureReorderable(expr.left) && isNonZeroNumericLiteral(expr.right)
            else -> false
        }
        is FieldAccessExpr -> when (val scope = expr.scope) {
            is ThisExpr -> true
            else -> runCatching { expr.resolve() }.getOrNull()?.let { resolved ->
                resolved.isField && resolved.asField().isStatic
            } ?: false
        }
        else -> false
    }

    private fun isNonZeroNumericLiteral(expr: Expression): Boolean = when (expr) {
        is EnclosedExpr -> isNonZeroNumericLiteral(expr.inner)
        is UnaryExpr -> expr.operator in setOf(UnaryExpr.Operator.PLUS, UnaryExpr.Operator.MINUS) &&
            isNonZeroNumericLiteral(expr.expression)
        is DoubleLiteralExpr -> runCatching { expr.asDouble() }.getOrNull()?.let { it != 0.0 && !it.isNaN() } == true
        is IntegerLiteralExpr -> runCatching { expr.asNumber().toLong() != 0L }.getOrDefault(false)
        is LongLiteralExpr -> runCatching { expr.asNumber().toLong() != 0L }.getOrDefault(false)
        else -> false
    }

    private fun targetHelperPaths(): List<Path> {
        if (helperRoots.isEmpty()) return emptyList()
        val normalizedProject = project.toAbsolutePath().normalize()
        val relPath = "${helperFqn.replace('.', '/')}.java"
        // In multiloader builds, common/src/main/java is compiled both standalone and into neoforge:
        // emit one copy in the external sibling root(s) instead of duplicating in neoforge/src/main/java.
        val externalRoots = helperRoots.filter { !it.startsWith(normalizedProject) }
        val chosenRoots = if (externalRoots.isNotEmpty()) externalRoots else listOf(project.resolve("src/main/java").toAbsolutePath().normalize())
        return chosenRoots.distinct().map { it.resolve(relPath) }
    }

    fun plan(unit: CompilationUnit, reprintTargets: MutableList<Expression>): List<() -> Unit> {
        reprints[unit]?.let { reprintTargets += it }
        return plans[unit].orEmpty()
    }

    fun generated(): Map<Path, String> {
        if (helperCalls == 0) return emptyMap()
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyMath.java.template"))
            .bufferedReader().use { it.readText() }
            .replace("@PACKAGE@", pkg)
        return targetHelperPaths().associateWith { source }
    }

    fun notes(): List<ReportNote> {
        if (inPlaceCalls == 0 && helperCalls == 0) return emptyList()
        return listOf(
            ReportNote(
                "Math parameter-order contracts",
                "Migrated ${inPlaceCalls + helperCalls} Mth.clampedLerp(start, end, delta) call(s) to 26.1.2 (factor, min, max) order ($inPlaceCalls inline, $helperCalls via LegacyMath)"
            )
        )
    }

    private companion object {
        const val MTH = "net.minecraft.util.Mth"
        val DOUBLE_PARAMS = listOf("double", "double", "double")
        val FLOAT_PARAMS = listOf("float", "float", "float")
        val PURE_UNARY_OPS = setOf(
            UnaryExpr.Operator.PLUS,
            UnaryExpr.Operator.MINUS,
            UnaryExpr.Operator.BITWISE_COMPLEMENT,
            UnaryExpr.Operator.LOGICAL_COMPLEMENT
        )
        val PURE_BINARY_OPS = setOf(
            BinaryExpr.Operator.PLUS,
            BinaryExpr.Operator.MINUS,
            BinaryExpr.Operator.MULTIPLY,
            BinaryExpr.Operator.EQUALS,
            BinaryExpr.Operator.NOT_EQUALS,
            BinaryExpr.Operator.LESS,
            BinaryExpr.Operator.GREATER,
            BinaryExpr.Operator.LESS_EQUALS,
            BinaryExpr.Operator.GREATER_EQUALS,
            BinaryExpr.Operator.AND,
            BinaryExpr.Operator.OR,
            BinaryExpr.Operator.XOR,
            BinaryExpr.Operator.BINARY_AND,
            BinaryExpr.Operator.BINARY_OR,
            BinaryExpr.Operator.LEFT_SHIFT,
            BinaryExpr.Operator.SIGNED_RIGHT_SHIFT,
            BinaryExpr.Operator.UNSIGNED_RIGHT_SHIFT
        )
    }
}
