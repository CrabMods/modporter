package com.modporter.rules.fabric1211toneoforge1211

import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.CatchClause
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.stmt.TryStmt

/** Return the declaration itself, even when its type is inferred. An untyped
 * parameter still hides an outer field, and spelling does not identify a local. */
internal fun NameExpr.lexicalBinding(): Node? {
    val name = nameAsString
    fun variable(expr: Node?) = (expr as? VariableDeclarationExpr)?.variables?.firstOrNull { it.nameAsString == name }
    fun field(fields: List<FieldDeclaration>) =
        fields.firstNotNullOfOrNull { it.variables.firstOrNull { v -> v.nameAsString == name } }

    var child: Node = this
    while (true) {
        val scope = child.parentNode.orElse(null) ?: return null
        when (scope) {
            is LambdaExpr -> scope.parameters.firstOrNull { it.nameAsString == name }?.let { return it }
            is CallableDeclaration<*> -> scope.parameters.firstOrNull { it.nameAsString == name }?.let { return it }
            is CatchClause -> if (scope.parameter.nameAsString == name) return scope.parameter
            is ForEachStmt -> if (child === scope.body) variable(scope.variable)?.let { return it }
            is ForStmt -> scope.initialization.takeWhile { it !== child }.firstNotNullOfOrNull(::variable)?.let { return it }
            is TryStmt -> if (child === scope.tryBlock || scope.resources.any { it === child }) {
                scope.resources.takeWhile { it !== child }.firstNotNullOfOrNull(::variable)?.let { return it }
            }
            is VariableDeclarationExpr -> for (v in scope.variables) {
                if (v.nameAsString == name) return v
                if (v === child) break
            }
            is BlockStmt -> for (stmt in scope.statements) {
                if (stmt === child) break
                variable((stmt as? ExpressionStmt)?.expression)?.let { return it }
            }
            is TypeDeclaration<*> -> {
                field(scope.fields)?.let { return it }
                if (scope is RecordDeclaration) scope.parameters.firstOrNull { it.nameAsString == name }?.let { return it }
            }
            is ObjectCreationExpr -> if (scope.anonymousClassBody.orElse(null)?.any { it === child } == true) {
                field(scope.anonymousClassBody.get().filterIsInstance<FieldDeclaration>())?.let { return it }
            }
        }
        child = scope
    }
}
