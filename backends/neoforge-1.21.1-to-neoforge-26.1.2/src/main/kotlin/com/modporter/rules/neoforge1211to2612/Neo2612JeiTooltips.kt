package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import java.nio.file.Path

/** JEI's removed legacy callback takes a mutable Component list, not the rich tooltip builder. */
internal class Neo2612JeiTooltips {
    private var used = false
    private val owner = "mezz.jei.api.gui.builder.IRecipeSlotBuilder"
    private fun target(project: Path) = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.client.jei.LegacyJeiTooltips"

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "addTooltipCallback" && it.arguments.size == 1 }) {
            val declaration = try { Neo2612Resolution.method(call, types) } catch (failure: RuntimeException) {
                if (Neo2612Resolution.cannotBeOwnedBy(call, setOf(owner), types)) continue else throw failure
            }
            if (declaration.declaringType().qualifiedName != owner || declaration.isStatic ||
                declaration.getParam(0).type.describe() != "mezz.jei.api.gui.ingredient.IRecipeSlotTooltipCallback") continue
            require(callbackShape(call.getArgument(0))) {
                "JEI legacy tooltip callback needs an inline lambda or a source-bound static callback to preserve its mutable Component list: $call"
            }
            require(call.scope.orElse(null) !is SuperExpr) { "JEI legacy tooltip superclass dispatch needs its own provider transport: $call" }
            require(!JavaParserFactory.getContext(call, types).solveSymbol("com").isSolved) { "JEI tooltip helper package is shadowed by a source value: $call" }
            val helper = target(project)
            actions += call to {
                val receiver = call.scope.orElseGet { ThisExpr() }
                // Replacing the complete call keeps the receiver chain together. Editing its scope and argument list
                // separately can leave fluent steps after a comma and omit the helper in the lexical output.
                val replacement = MethodCallExpr(StaticJavaParser.parseExpression(helper), call.nameAsString,
                    NodeList(receiver.clone(), call.getArgument(0).clone()))
                call.comment.ifPresent { replacement.setComment(it.clone()) }
                check(call.replace(replacement)) { "Cannot replace JEI tooltip callback: $call" }
            }
            used = true
        }
        return actions
    }

    /** The replacement SAM has the same argument types, including in each arm of a poly conditional. */
    private fun callbackShape(callback: Expression): Boolean = when (callback) {
        is LambdaExpr -> callback.parameters.size == 2
        is EnclosedExpr -> callbackShape(callback.inner)
        is ConditionalExpr -> callbackShape(callback.thenExpr) && callbackShape(callback.elseExpr)
        is MethodReferenceExpr -> runCatching {
            val scope = callback.scope as? TypeExpr ?: return@runCatching false
            val method = runCatching { callback.resolve() }.getOrNull()
                ?: scope.type.resolve().asReferenceType().typeDeclaration.orElseThrow().declaredMethods
                    .singleOrNull { it.name == callback.identifier }
                ?: return@runCatching false
            method.isStatic && method.returnType.isVoid && method.numberOfParams == 2 &&
                method.getParam(0).type.erasure().describe() == "mezz.jei.api.gui.ingredient.IRecipeSlotView" &&
                method.getParam(1).type.erasure().describe() == "java.util.List"
        }.getOrDefault(false)
        else -> false
    }

    fun generated(project: Path): Map<Path, String> {
        if (!used) return emptyMap()
        val helper = target(project)
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyJeiTooltips.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", helper.substringBeforeLast('.'))
        return mapOf(project.resolve("src/main/java/${helper.replace('.', '/')}.java") to source)
    }

    companion object { val names = listOf("mezz.jei.api.gui.builder.IRecipeSlotBuilder", "addTooltipCallback") }
}
