package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ReturnStmt

/** Transport the supported material repair predicate into the target repairable component. */
internal object Neo2612RepairContracts {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (method in unit.findAll(MethodDeclaration::class.java).filter { it.nameAsString == "isValidRepairItem" && it.parameters.size == 2 }) {
            val resolved = method.resolve()
            if (resolved.declaringType().allAncestors.none { it.qualifiedName == "net.minecraft.world.item.Item" }) continue
            if (method.parameters.any { it.type.resolve().describe() != "net.minecraft.world.item.ItemStack" }) continue
            val body = method.body.orElseThrow()
            require(body.statements.size == 1 && body.getStatement(0) is ReturnStmt) { "Repair predicate needs an explicit target component contract: $method" }
            val value = (body.getStatement(0) as ReturnStmt).expression.orElseThrow()
            if (value.isBooleanLiteralExpr && !value.asBooleanLiteralExpr().value) {
                // Source 1.21.1 has no REPAIRABLE default component. Retain this method for project callers.
                actions += { method.annotations.filter { it.nameAsString in setOf("Override", "java.lang.Override") }.forEach { it.remove() } }
                continue
            }
            val test = value as? MethodCallExpr ?: throw IllegalArgumentException("Unsupported repair predicate: $method")
            val ingredient = test.scope.orElse(null) as? MethodCallExpr
            require(test.nameAsString == "test" && test.arguments.size == 1 && test.getArgument(0).toString() == method.getParameter(1).nameAsString &&
                ingredient != null && ingredient.nameAsString == "getRepairIngredient" && ingredient.arguments.isEmpty() &&
                ingredient.resolve().declaringType().qualifiedName in setOf("net.minecraft.world.item.Tier", "net.minecraft.world.item.Tiers")) {
                "Repair predicate is not a source material's ingredient test: $method"
            }
            val field = ingredient.scope.orElseThrow() as? FieldAccessExpr
                ?: throw IllegalArgumentException("Repair material needs a final constructor-owned field: $ingredient")
            val declaration = field.resolve().toAst().orElse(null)
            val finalField = when (declaration) {
                is FieldDeclaration -> declaration.isFinal
                is VariableDeclarator -> declaration.findAncestor(FieldDeclaration::class.java).map { it.isFinal }.orElse(false)
                else -> false
            }
            require(field.scope.isThisExpr && field.resolve().isField && finalField) { "Repair material is mutable or lacks source ownership: $field" }
            val type = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
            require(type.constructors.isNotEmpty())
            for (constructor in type.constructors) {
                val writes = constructor.findAll(AssignExpr::class.java).filter { it.target.toString() == field.toString() }
                require(writes.size == 1 && writes.single().operator == AssignExpr.Operator.ASSIGN && writes.single().value.isNameExpr) {
                    "Repair material needs a direct constructor parameter assignment: $constructor"
                }
                val parameter = writes.single().value.asNameExpr().nameAsString
                require(constructor.parameters.any { it.nameAsString == parameter && it.type.resolve().describe() == "net.minecraft.world.item.Tier" })
                require(constructor.findAll(AssignExpr::class.java).none { it.target.toString() == parameter }) {
                    "Repair material parameter is reassigned after the super constructor: $constructor"
                }
                val invocation = constructor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                require(invocation != null && !invocation.isThis && invocation.arguments.size == 1 &&
                    invocation.getArgument(0).calculateResolvedType().describe() == "net.minecraft.world.item.Item.Properties") {
                    "Repair material cannot be transported through this super constructor: $constructor"
                }
                actions += {
                    invocation.setArgument(0, MethodCallExpr(invocation.getArgument(0).clone(), "repairable")
                        .addArgument(MethodCallExpr(NameExpr(parameter), "repairItems")))
                }
            }
            actions += {
                test.replace(MethodCallExpr(test.getArgument(0).clone(), "is")
                    .addArgument(MethodCallExpr(field.clone(), "repairItems")))
                method.annotations.filter { it.nameAsString in setOf("Override", "java.lang.Override") }.forEach { it.remove() }
            }
        }
        return actions
    }
}
