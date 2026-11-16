package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt

/** Signature changes whose bodies need semantic transport, rather than a name substitution. */
internal object Neo2612ItemContracts {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val migratedUses = mutableSetOf<MethodDeclaration>()
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString !in setOf("use", "appendHoverText")) continue
            val resolved = method.resolve()
            if (resolved.declaringType().allAncestors.none { it.qualifiedName == "net.minecraft.world.item.Item" }) continue
            val parameters = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
            if (method.nameAsString == "use" && parameters == listOf("net.minecraft.world.level.Level", "net.minecraft.world.entity.player.Player", "net.minecraft.world.InteractionHand") &&
                resolved.returnType.describe() == "net.minecraft.world.InteractionResultHolder<net.minecraft.world.item.ItemStack>") {
                val player = method.getParameter(1).nameAsString
                val hand = method.getParameter(2).nameAsString
                fun heldStack(expression: Expression): Boolean {
                    if (expression !is NameExpr) return false
                    val sourceDeclaration = expression.resolve().toAst().orElse(null)
                    val declaration = when (sourceDeclaration) {
                        is VariableDeclarator -> sourceDeclaration
                        is VariableDeclarationExpr -> sourceDeclaration.variables.singleOrNull { it.nameAsString == expression.nameAsString }
                        else -> null
                    } ?: return false
                    if (method.findAll(AssignExpr::class.java).any { it.target.isNameExpr && it.target.asNameExpr().nameAsString == expression.nameAsString }) return false
                    val initial = declaration.initializer.orElse(null) as? MethodCallExpr ?: return false
                    return initial.nameAsString == "getItemInHand" && initial.arguments.size == 1 &&
                        initial.scope.orElse(null)?.toString() == player && initial.getArgument(0).toString() == hand &&
                        initial.resolve().declaringType().qualifiedName in setOf("net.minecraft.world.entity.LivingEntity", "net.minecraft.world.entity.player.Player")
                }
                fun returns(expression: Expression) {
                    when (expression) {
                        is EnclosedExpr -> returns(expression.inner)
                        is ConditionalExpr -> { returns(expression.thenExpr); returns(expression.elseExpr) }
                        is MethodCallExpr -> {
                            val target = expression.resolve()
                            if (expression.scope.orElse(null) is SuperExpr && target.declaringType().qualifiedName == "net.minecraft.world.item.Item" && target.name == "use") return
                            require(target.declaringType().qualifiedName == "net.minecraft.world.InteractionResultHolder" && expression.arguments.size == 1) {
                                "Item interaction return needs an explicit holder transport contract: $expression"
                            }
                            val name = expression.nameAsString
                            require(name in setOf("success", "consume", "pass", "fail")) { "Unsupported interaction holder factory: $expression" }
                            if (name in setOf("pass", "fail")) require(heldStack(expression.getArgument(0))) {
                                "Non-success interaction transforms or evaluates a different held stack: $expression"
                            }
                            actions += {
                                val result = StaticJavaParser.parseExpression<Expression>("net.minecraft.world.InteractionResult.${name.uppercase()}")
                                val replacement = if (name in setOf("success", "consume"))
                                    MethodCallExpr(result, "heldItemTransformedTo").addArgument(expression.getArgument(0).clone()) else result
                                expression.replace(replacement)
                            }
                        }
                        else -> throw IllegalArgumentException("Indirect interaction holder return needs source dataflow transport: $expression")
                    }
                }
                method.findAll(ReturnStmt::class.java).filter { statement ->
                    statement.findAncestor(MethodDeclaration::class.java).orElse(null) === method &&
                        statement.findAncestor(LambdaExpr::class.java).isEmpty
                }.forEach { returns(it.expression.orElseThrow()) }
                actions += { method.setType("net.minecraft.world.InteractionResult") }
                migratedUses += method
            }
            if (method.nameAsString == "appendHoverText" && parameters == listOf("net.minecraft.world.item.ItemStack", "net.minecraft.world.item.Item.TooltipContext", "java.util.List<net.minecraft.network.chat.Component>", "net.minecraft.world.item.TooltipFlag")) {
                val output = method.getParameter(2)
                val outputName = output.nameAsString
                val display = unique(method, "modporterTooltipDisplay")
                val usages = method.findAll(NameExpr::class.java).filter { it.nameAsString == outputName }
                require(method.findAll(Parameter::class.java).none { it !== output && it.nameAsString == outputName }) { "Tooltip output parameter is shadowed" }
                for (use in usages) {
                    val call = use.parentNode.orElse(null) as? MethodCallExpr
                        ?: throw IllegalArgumentException("Tooltip output is read or escapes its append-only contract: $use")
                    if (call.scope.orElse(null) === use && call.nameAsString in setOf("add", "addAll") && call.arguments.size == 1 && call.parentNode.orElse(null) is ExpressionStmt) {
                        require(call.resolve().declaringType().qualifiedName in setOf("java.util.List", "java.util.Collection"))
                        actions += {
                            if (call.nameAsString == "add") call.setName("accept")
                            else call.replace(MethodCallExpr(call.getArgument(0).clone(), "forEach").addArgument(NameExpr(outputName)))
                        }
                    } else if (call.scope.orElse(null) is SuperExpr && call.nameAsString == "appendHoverText" && call.arguments.size == 4 && call.getArgument(2) === use) {
                        require(call.resolve().declaringType().qualifiedName == "net.minecraft.world.item.Item")
                        actions += { call.arguments.add(2, NameExpr(display)) }
                    } else throw IllegalArgumentException("Tooltip output reads existing lines or needs interprocedural consumer transport: $call")
                }
                actions += {
                    output.setType("java.util.function.Consumer<net.minecraft.network.chat.Component>")
                    method.parameters.add(2, Parameter(StaticJavaParser.parseType("net.minecraft.world.item.component.TooltipDisplay"), display))
                }
            }
        }
        if (migratedUses.isNotEmpty()) {
            val remaining = unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java)
                .filter { it.nameAsString == "InteractionResultHolder" }
                .any { type -> migratedUses.none { it.type === type } }
            if (!remaining) unit.imports.filter { it.nameAsString == "net.minecraft.world.InteractionResultHolder" }
                .forEach { imported -> actions += { imported.remove() } }
        }
        return actions
    }

    private fun unique(method: MethodDeclaration, base: String): String {
        val names = method.findAll(NameExpr::class.java).map { it.nameAsString }.toSet() + method.parameters.map { it.nameAsString }
        var candidate = base
        var index = 0
        while (candidate in names) candidate = base + ++index
        return candidate
    }
}
