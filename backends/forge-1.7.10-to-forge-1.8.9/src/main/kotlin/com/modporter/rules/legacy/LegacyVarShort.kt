package com.modporter.rules.legacy

import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.Statement

/** MCDataIO encodes a VarShort as 15 payload bits and, when flagged, a single unsigned byte. */
internal object LegacyVarShort {
    fun wideExtension(method: MethodDeclaration): MethodCallExpr? {
        val body = method.body.orElse(null) ?: return null
        if (body.statements.size != 4) return null
        val prefix = local(body.getStatement(0)) ?: return null
        val high = local(body.getStatement(1)) ?: return null
        if (!high.initializer.orElse(null).isNumber(0)) return null
        val initialRead = prefix.initializer.orElse(null) as? MethodCallExpr ?: return null
        if (!initialRead.isWordRead()) return null

        val branch = body.getStatement(2) as? IfStmt ?: return null
        val condition = branch.condition.binary(BinaryExpr.Operator.NOT_EQUALS) ?: return null
        if (branch.elseStmt.isPresent || !condition.right.isNumber(0)) return null
        if (!condition.left.masked(prefix, 0x8000)) return null
        val extension = branch.thenStmt as? BlockStmt ?: return null
        if (extension.statements.size != 2) return null
        val clear = assignment(extension.getStatement(0), prefix, AssignExpr.Operator.BINARY_AND) ?: return null
        if (!clear.isNumber(0x7fff)) return null
        val read = assignment(extension.getStatement(1), high, AssignExpr.Operator.ASSIGN) as? MethodCallExpr ?: return null
        if (!read.isWordRead()) return null

        val result = body.getStatement(3) as? ReturnStmt ?: return null
        val combined = result.expression.orElse(null).binary(BinaryExpr.Operator.BINARY_OR) ?: return null
        val shifted = combined.left.binary(BinaryExpr.Operator.LEFT_SHIFT) ?: return null
        if (!combined.right.names(prefix) || !shifted.right.isNumber(15) || !shifted.left.masked(high, 0xff)) return null
        return read
    }

    private fun local(statement: Statement): VariableDeclarator? {
        val declaration = (statement as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: return null
        return declaration.variables.singleOrNull()?.takeIf { it.typeAsString == "int" }
    }

    private fun assignment(statement: Statement, local: VariableDeclarator, operator: AssignExpr.Operator): Expression? {
        val assignment = (statement as? ExpressionStmt)?.expression as? AssignExpr ?: return null
        return assignment.value.takeIf { assignment.operator == operator && assignment.target.names(local) }
    }

    private fun MethodCallExpr.isWordRead() = nameAsString == "readUShort" && arguments.isEmpty() &&
        scope.map { it.isThisExpr && !it.asThisExpr().typeName.isPresent }.orElse(true)

    private fun Expression?.binary(operator: BinaryExpr.Operator): BinaryExpr? {
        val unwrapped = if (this is EnclosedExpr) inner else this
        return (unwrapped as? BinaryExpr)?.takeIf { it.operator == operator }
    }

    private fun Expression.masked(local: VariableDeclarator, mask: Int): Boolean {
        val and = binary(BinaryExpr.Operator.BINARY_AND) ?: return false
        return and.left.names(local) && and.right.isNumber(mask)
    }

    private fun Expression.names(local: VariableDeclarator) = this is NameExpr && nameAsString == local.nameAsString
    private fun Expression?.isNumber(value: Int) = this is IntegerLiteralExpr && asNumber().toLong() == value.toLong()
}
