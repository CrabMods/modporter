package com.modporter.rules.backport

import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.TypeParameter

/**
 * A PackOutput records a root at the getter call. Re-reading the generator at registration
 * is equivalent only if it is the same local, not a field, reassignment or delayed capture.
 * Caller-specific constructor, helper/lookup provenance and registration checks still apply.
 */
internal object Forge1192DatagenOutputBinding {
    fun refuse(pass: String, id: String, file: Path, use: Node) = PassResult(pass, emptyList(),
        registeredRuleIds = setOf(id), refusals = listOf(RuleRefusal(id, file, use.begin.orElseThrow().line,
            "Unstable or out-of-order datagen launcher binding. PackOutput captures the original root; " +
                "re-reading a different DataGenerator at registration can redirect output.")))

    fun stable(
        method: MethodDeclaration, use: Node, generator: VariableDeclarator?, output: VariableDeclarator?,
        vararg companions: VariableDeclarator?
    ): Boolean {
        val body = method.body.orElse(null) ?: return false
        val event = method.parameters.singleOrNull()?.takeIf { it.typeAsString == "GatherDataEvent" } ?: return false
        if (generator == null || output == null || companions.any { it == null }) return false
        if (generator.typeAsString != "DataGenerator" || output.typeAsString != "PackOutput" ||
            generator.initializer.orElse(null)?.toString() != event.nameAsString + ".getGenerator()" ||
            output.initializer.orElse(null)?.toString() != generator.nameAsString + ".getPackOutput()") return false
        val unit = method.findCompilationUnit().orElse(null) ?: return false
        val owners = setOf("DataGenerator", "PackOutput", "GatherDataEvent", "ExistingFileHelper", "HolderLookup")
        if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in owners } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString in owners } ||
            "\\u" in (method.tokenRange.orElse(null)?.toString() ?: return false)) return false

        // Compare node identity, not JavaParser structural equality (two equal statements
        // need not be in the same scope). A branch may wrap the use, never a declaration.
        fun declarationIndex(v: VariableDeclarator): Int {
            val expression = v.parentNode.orElse(null) as? VariableDeclarationExpr ?: return -1
            if (expression.variables.singleOrNull() !== v) return -1
            val statement = expression.parentNode.orElse(null) as? ExpressionStmt ?: return -1
            return body.statements.indexOfFirst { it === statement }
        }
        var top = use
        while (top.parentNode.orElse(null) !== body) {
            if (top is LambdaExpr || top is TypeDeclaration<*> || top is MethodDeclaration ||
                (top is ObjectCreationExpr && top.anonymousClassBody.isPresent)) return false
            top = top.parentNode.orElse(null) ?: return false
        }
        val at = body.statements.indexOfFirst { it === top }
        val genAt = declarationIndex(generator)
        val outAt = declarationIndex(output)
        if (genAt < 0 || outAt <= genAt || outAt >= at ||
            companions.filterNotNull().any { declarationIndex(it) !in 0 until at }) return false

        val inputs = listOf(generator, output) + companions.filterNotNull()
        val names = inputs.map { it.nameAsString }.toSet() + event.nameAsString
        if (names.size != inputs.size + 1) return false
        val declarations = method.findAll(VariableDeclarator::class.java)
        if (inputs.any { v -> declarations.singleOrNull { it.nameAsString == v.nameAsString } !== v }) return false
        return method.findAll(AssignExpr::class.java).none {
            var target: Expression = it.target
            while (target.isEnclosedExpr) target = target.asEnclosedExpr().inner
            target is NameExpr && target.nameAsString in names
        }
    }
}
