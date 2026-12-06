package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.IfStmt
import java.nio.file.Path

/**
 * Identity of a behavior-free 1.21.1 property subclass that 26.1.2 merged into `EnumProperty` (type rules with a
 * `propertyValueClass`; evidence: 1.21.1 `DirectionProperty` only passes `Direction.class` to `EnumProperty`, and
 * 26.1.2 declares every former direction property as `EnumProperty<Direction>`).
 * - `x instanceof DirectionProperty` becomes `LegacyPropertyIdentity.isEnumOf(x, Direction.class)` (x evaluated once).
 * - `(DirectionProperty) x` is allowed (and becomes `(EnumProperty<Direction>) x`) only inside the then-branch of such
 *   a test on the same effectively final variable, where neither version can throw.
 * Pattern bindings, class literals and subclassing keep failing closed.
 */
class Neo2612PropertyIdentity {
    private var used = false
    private fun pkg(project: Path) = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.state"

    /** Plans the replacement of an `instanceof` test whose type is [node], or returns null when [node] is not one. */
    fun instanceTest(project: Path, node: Node, valueClass: String): (() -> Unit)? {
        val test = node.parentNode.orElse(null) as? InstanceOfExpr ?: return null
        if (test.type !== node || test.pattern.isPresent) return null
        used = true
        val helper = pkg(project) + ".LegacyPropertyIdentity"
        return {
            test.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper), "isEnumOf",
                NodeList(test.expression.clone(), ClassExpr(StaticJavaParser.parseClassOrInterfaceType(valueClass)))))
        }
    }

    /** True when the cast whose type is [node] sits in the then-branch of `v instanceof <from>` on the same variable. */
    fun dominatedCast(node: Node, from: String): Boolean {
        val cast = node.parentNode.orElse(null) as? CastExpr ?: return false
        if (cast.type !== node) return false
        val variable = (cast.expression as? NameExpr)?.nameAsString ?: return false
        val callable = cast.findAncestor(CallableDeclaration::class.java).orElse(null) ?: return false
        val written = callable.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == variable } ||
            callable.findAll(UnaryExpr::class.java).any { (it.expression as? NameExpr)?.nameAsString == variable }
        if (written) return false
        var current: Node = cast
        while (true) {
            val branch = current.findAncestor(IfStmt::class.java).orElse(null) ?: return false
            if (cast.isDescendantOf(branch.thenStmt) && conjuncts(branch.condition).any { test ->
                    test is InstanceOfExpr && !test.pattern.isPresent && (test.expression as? NameExpr)?.nameAsString == variable &&
                        runCatching { test.type.resolve().describe() == from }.getOrDefault(false)
                }) return true
            current = branch
        }
    }

    private fun conjuncts(expression: Expression): List<Expression> = when {
        expression is EnclosedExpr -> conjuncts(expression.inner)
        expression is BinaryExpr && expression.operator == BinaryExpr.Operator.AND -> conjuncts(expression.left) + conjuncts(expression.right)
        else -> listOf(expression)
    }

    fun generated(project: Path): Map<Path, String> {
        if (!used) return emptyMap()
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyPropertyIdentity.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg(project))
        return mapOf(project.resolve("src/main/java/${pkg(project).replace('.', '/')}/LegacyPropertyIdentity.java") to template)
    }
}
