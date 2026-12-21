package com.modporter.rules.forge1122to1165

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.UnaryExpr

/** Only explicit reads of the exact source native Entity double fields. */
internal object Forge1122EntityPositionReads {
    private const val ENTITY = "net.minecraft.entity.Entity"
    const val RULE = "forge1122-1165.native-entity-position-read"
    private val aliases = mapOf("posX" to "getPosX", "posY" to "getPosY", "posZ" to "getPosZ")

    data class Edit(val field: FieldAccessExpr, val target: String)
    data class Plan(val edits: List<Edit>, val refused: List<Pair<FieldAccessExpr, String>>)

    fun inspect(unit: CompilationUnit): Plan {
        val edits = mutableListOf<Edit>()
        val refused = mutableListOf<Pair<FieldAccessExpr, String>>()
        for (field in unit.findAll(FieldAccessExpr::class.java)) {
            val target = aliases[field.nameAsString] ?: continue
            val owner = runCatching { field.resolve().asField() }.getOrNull()
            if (owner == null) {
                refused += field to "position field owner unresolved"
                continue
            }
            if (owner.declaringType().qualifiedName != ENTITY || owner.isStatic || owner.type.describe() != "double") continue
            if (writes(field)) {
                refused += field to "native position mutation requires a separately proved setter"
                continue
            }
            val scope = field.scope
            if (scope.isTypeExpr || (scope.isNameExpr && runCatching { scope.asNameExpr().resolve() }.getOrNull() == null)) {
                refused += field to "field receiver value not proved"
                continue
            }
            if (field.comment.isPresent || field.allContainedComments.isNotEmpty()) {
                refused += field to "comment-bearing position field needs separate lexical proof"
                continue
            }
            edits += Edit(field, target)
        }
        return Plan(edits, refused)
    }

    private fun writes(field: FieldAccessExpr): Boolean {
        var expr: Node = field
        var parent = expr.parentNode.orElse(null)
        while (parent is EnclosedExpr && parent.inner === expr) {
            expr = parent
            parent = parent.parentNode.orElse(null)
        }
        if (parent is AssignExpr && parent.target === expr) return true
        return parent is UnaryExpr && parent.expression === expr &&
            parent.operator in setOf(UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT,
                UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT)
    }

    fun apply(plan: Plan) {
        // The old read evaluates its receiver once; clone into the target invocation once.
        for ((field, target) in plan.edits.asReversed()) {
            check(field.replace(MethodCallExpr(field.scope.clone(), target)))
        }
    }
}
