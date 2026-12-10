package com.modporter.rules

import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.DoubleLiteralExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.Statement
import com.modporter.rules.neoforge1211to2612.Neo2612FuseBlockEntityRenderers
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.math.max
import kotlin.math.min
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Executes the arithmetic nodes in the actual source and transformed ASTs; no copied migrated formula is used. */
class Neo2612FuseBlockDifferentialTest {
    @TempDir lateinit var temp: Path

    private sealed interface Value {
        data class IntValue(val value: Int) : Value
        data class FloatValue(val value: Float) : Value
        data class BooleanValue(val value: Boolean) : Value
    }

    private data class Frame(val scaleBits: Int, val white: Boolean)
    private data class Bodies(val source: MethodDeclaration, val migrated: MethodDeclaration)

    private class BodyInterpreter(private val rawFuse: Int, partialTick: Float) {
        private val values = mutableMapOf<String, Value>()
        private var scale = 1.0F
        private var white: Boolean? = null
        private val partial = partialTick

        fun execute(method: MethodDeclaration): Frame {
            values[method.getParameter(2).nameAsString] = Value.FloatValue(partial)
            visit(method.body.orElseThrow())
            return Frame(scale.toRawBits(), requireNotNull(white) { "No TNT white-overlay submission in ${method.nameAsString}" })
        }

        private fun visit(statement: Statement) {
            when (statement) {
                is BlockStmt -> statement.statements.forEach(::visit)
                is IfStmt -> {
                    if (bool(eval(statement.condition))) visit(statement.thenStmt)
                    else statement.elseStmt.ifPresent(::visit)
                }
                is ExpressionStmt -> when (val body = statement.expression) {
                    is VariableDeclarationExpr -> body.variables.forEach { variable ->
                        values[variable.nameAsString] = eval(variable.initializer.orElseThrow())
                    }
                    else -> eval(body)
                }
                else -> Unit
            }
        }

        private fun eval(expression: Expression): Value = when (expression) {
            is EnclosedExpr -> eval(expression.inner)
            is IntegerLiteralExpr -> Value.IntValue(expression.asInt())
            is DoubleLiteralExpr -> Value.FloatValue(
                expression.value.removeSuffix("F").removeSuffix("f").removeSuffix("D").removeSuffix("d").toFloat()
            )
            is NameExpr -> requireNotNull(values[expression.nameAsString]) { "Unknown local ${expression.nameAsString}" }
            is FieldAccessExpr -> when (expression.nameAsString) {
                "modporterRawFuse" -> Value.IntValue(rawFuse)
                else -> error("Unsupported field expression $expression")
            }
            is CastExpr -> when (expression.type.toString()) {
                "float" -> Value.FloatValue(number(eval(expression.expression)))
                "int" -> Value.IntValue(integer(eval(expression.expression)))
                else -> error("Unsupported cast $expression")
            }
            is UnaryExpr -> when (expression.operator) {
                UnaryExpr.Operator.MINUS -> when (val value = eval(expression.expression)) {
                    is Value.IntValue -> Value.IntValue(-value.value)
                    is Value.FloatValue -> Value.FloatValue(-value.value)
                    else -> error("Cannot negate $value")
                }
                UnaryExpr.Operator.PLUS -> eval(expression.expression)
                else -> error("Unsupported unary expression $expression")
            }
            is BinaryExpr -> binary(expression)
            is AssignExpr -> assignment(expression)
            is MethodCallExpr -> call(expression)
            else -> error("Unsupported arithmetic expression ${expression.javaClass.simpleName}: $expression")
        }

        private fun binary(binary: BinaryExpr): Value {
            val left = eval(binary.left)
            val right = eval(binary.right)
            return when (binary.operator) {
                BinaryExpr.Operator.PLUS -> arithmetic(left, right, { a, b -> a + b }, { a, b -> a + b })
                BinaryExpr.Operator.MINUS -> arithmetic(left, right, { a, b -> a - b }, { a, b -> a - b })
                BinaryExpr.Operator.MULTIPLY -> arithmetic(left, right, { a, b -> a * b }, { a, b -> a * b })
                BinaryExpr.Operator.DIVIDE -> arithmetic(left, right, { a, b -> a / b }, { a, b -> a / b })
                BinaryExpr.Operator.REMAINDER -> arithmetic(left, right, { a, b -> a % b }, { a, b -> a % b })
                BinaryExpr.Operator.LESS -> Value.BooleanValue(number(left) < number(right))
                BinaryExpr.Operator.EQUALS -> Value.BooleanValue(
                    if (left is Value.IntValue && right is Value.IntValue) left.value == right.value else number(left) == number(right)
                )
                else -> error("Unsupported binary expression $binary")
            }
        }

        private fun assignment(assignment: AssignExpr): Value {
            val target = assignment.target as? NameExpr ?: error("Unsupported assignment target ${assignment.target}")
            val right = eval(assignment.value)
            val result = when (assignment.operator) {
                AssignExpr.Operator.ASSIGN -> right
                AssignExpr.Operator.MULTIPLY -> arithmetic(requireNotNull(values[target.nameAsString]), right, { a, b -> a * b }, { a, b -> a * b })
                AssignExpr.Operator.DIVIDE -> arithmetic(requireNotNull(values[target.nameAsString]), right, { a, b -> a / b }, { a, b -> a / b })
                AssignExpr.Operator.REMAINDER -> arithmetic(requireNotNull(values[target.nameAsString]), right, { a, b -> a % b }, { a, b -> a % b })
                AssignExpr.Operator.PLUS -> arithmetic(requireNotNull(values[target.nameAsString]), right, { a, b -> a + b }, { a, b -> a + b })
                AssignExpr.Operator.MINUS -> arithmetic(requireNotNull(values[target.nameAsString]), right, { a, b -> a - b }, { a, b -> a - b })
                else -> error("Unsupported assignment $assignment")
            }
            values[target.nameAsString] = result
            return result
        }

        private fun call(call: MethodCallExpr): Value = when (call.nameAsString) {
            "getFuse" -> Value.IntValue(rawFuse)
            "clamp" -> Value.FloatValue(max(number(eval(call.getArgument(1))), min(number(eval(call.getArgument(2))), number(eval(call.getArgument(0))))))
            "scale" -> Value.FloatValue(number(eval(call.getArgument(0))).also { scale = it })
            "renderWhiteSolidBlock" -> Value.BooleanValue(bool(eval(call.getArgument(5))).also { white = it })
            "submitWhiteSolidBlock" -> Value.BooleanValue(bool(eval(call.getArgument(4))).also { white = it })
            else -> Value.IntValue(0) // Pose operations and the base render do not participate in the frame arithmetic.
        }

        private fun arithmetic(left: Value, right: Value, integers: (Int, Int) -> Int, floats: (Float, Float) -> Float): Value =
            if (left is Value.FloatValue || right is Value.FloatValue) Value.FloatValue(floats(number(left), number(right)))
            else Value.IntValue(integers(integer(left), integer(right)))

        private fun number(value: Value): Float = when (value) {
            is Value.IntValue -> value.value.toFloat()
            is Value.FloatValue -> value.value
            is Value.BooleanValue -> error("Boolean is not numeric")
        }

        private fun integer(value: Value): Int = when (value) {
            is Value.IntValue -> value.value
            is Value.FloatValue -> value.value.toInt()
            is Value.BooleanValue -> error("Boolean is not integral")
        }

        private fun bool(value: Value): Boolean = (value as? Value.BooleanValue)?.value ?: error("Value is not boolean: $value")
    }

    private fun bodies(name: String): Bodies {
        val fixture = Neo2612FuseBlockEntityRenderersTest().also { it.temp = temp }.fixture(name)
        val sourceUnit = fixture.parser.parse(fixture.source).result.orElseThrow()
        val migratedUnit = fixture.parser.parse(fixture.source).result.orElseThrow()
        val source = sourceUnit.findAll(MethodDeclaration::class.java).single { it.nameAsString == "render" && it.parameters.size == 6 }
        val rule = Neo2612FuseBlockEntityRenderers(fixture.project, listOf(migratedUnit), fixture.solver)
        rule.plan(migratedUnit).forEach { it() }
        rule.late(migratedUnit).forEach { it() }
        val migrated = migratedUnit.findAll(MethodDeclaration::class.java).single { it.nameAsString == "modporterSubmitRenderState" }
        return Bodies(source, migrated)
    }

    private fun vanilla2612(rawFuse: Int, partialTick: Float): Frame {
        val fuseRemaining = rawFuse.toFloat() - partialTick + 1.0F
        var scale = 1.0F
        if (fuseRemaining < 10.0F) {
            var pulse = 1.0F - fuseRemaining / 10.0F
            pulse = max(0.0F, min(1.0F, pulse))
            pulse *= pulse
            pulse *= pulse
            scale = 1.0F + pulse * 0.3F
        }
        return Frame(scale.toRawBits(), fuseRemaining.toInt() / 5 % 2 == 0)
    }

    @Test fun `transformed AST executes bit exact scale and integer blink arithmetic from the source AST`() {
        val bodies = bodies("ast-differential")
        val fuses = listOf(Int.MIN_VALUE, -101, -11, -10, -9, -6, -5, -4, -1, 0, 1, 4, 5, 6, 9, 10, 11, 79, 80, 199, 200, Int.MAX_VALUE)
        val partialTicks = listOf(0.0F, 0.0001F, 0.25F, 0.5F, 0.9999F, 1.0F)
        for (fuse in fuses) for (partialTick in partialTicks) {
            val source = BodyInterpreter(fuse, partialTick).execute(bodies.source)
            val migrated = BodyInterpreter(fuse, partialTick).execute(bodies.migrated)
            assertEquals(source, migrated, "fuse=$fuse partial=$partialTick")
        }
    }

    @Test fun `target interpolated fuse cast is deliberately not used for the white flash`() {
        val source = BodyInterpreter(4, 0.0F).execute(bodies("target-difference").source)
        val target = vanilla2612(rawFuse = 4, partialTick = 0.0F)
        assertTrue(source.white)
        assertTrue(!target.white)
        assertEquals(source.scaleBits, target.scaleBits, "the scale already uses raw - partial + 1 in both SDKs")
        assertNotEquals(source, target)
    }

    @Test fun `submission consumes the extracted integer and contains no live fuse call`() {
        val bodies = bodies("snapshot")
        assertTrue(bodies.migrated.findAll(MethodCallExpr::class.java).none { it.nameAsString == "getFuse" })
        val extracted = BodyInterpreter(4, 0.75F).execute(bodies.migrated)
        val laterEntityValue = BodyInterpreter(79, 0.75F).execute(bodies.source)
        val originalFrame = BodyInterpreter(4, 0.75F).execute(bodies.source)
        assertEquals(originalFrame, extracted)
        assertNotEquals(laterEntityValue, extracted)
    }
}