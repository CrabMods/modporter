package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import java.nio.file.Path

/** Keep a shared source helper's List API when its only use of the list is appending individual components. */
internal class Neo2612TooltipAppenders(private val project: Path, units: List<CompilationUnit>, private val types: TypeSolver) {
    private val owners = units.flatMap { unit -> unit.types.mapNotNull { it.fullyQualifiedName.orElse(null) } }.toSet()
    private var used = false
    private fun helper() = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.tooltip.LegacyTooltipAppenders"

    fun plan(call: MethodCallExpr, output: NameExpr): (() -> Unit)? {
        val index = call.arguments.indexOfFirst { it === output }
        if (index < 0 || call.parentNode.orElse(null) !is ExpressionStmt) return null
        val target = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: return null
        if (!target.isStatic || !target.returnType.isVoid || target.declaringType().qualifiedName !in owners ||
            target.numberOfParams != call.arguments.size ||
            target.getParam(index).type.describe() != "java.util.List<net.minecraft.network.chat.Component>") return null
        val declaration = target.toAst().orElse(null) as? MethodDeclaration ?: return null
        if (!provesAppends(declaration, index)) return null
        require(!JavaParserFactory.getContext(call, types).solveSymbol("com").isSolved) {
            "Tooltip appender package is shadowed: $call"
        }
        val owner = helper()
        used = true
        return {
            val bridge = MethodCallExpr(StaticJavaParser.parseExpression(owner), "asList").addArgument(output.clone())
            check(output.replace(bridge)) { "Cannot replace tooltip output in $call" }
        }
    }

    private fun provesAppends(method: MethodDeclaration, index: Int): Boolean {
        val body = method.body.orElse(null) ?: return false
        val name = method.getParameter(index).nameAsString
        val uses = body.findAll(NameExpr::class.java).filter { it.nameAsString == name }
        return uses.isNotEmpty() && uses.all { use ->
            val nested = generateSequence(use.parentNode.orElse(null)) { it.parentNode.orElse(null) }.takeWhile { it !== method }
            if (nested.any { it is LambdaExpr || it is TypeDeclaration<*> ||
                    it is ObjectCreationExpr && it.anonymousClassBody.isPresent }) return@all false
            val call = use.parentNode.orElse(null) as? MethodCallExpr ?: return@all false
            if (call.parentNode.orElse(null) !is ExpressionStmt) return@all false
            val singleAppend = call.scope.orElse(null) === use && call.nameAsString == "add" && call.arguments.size == 1
            singleAppend || Neo2612ItemContracts.catnipAppend(call, use, types)
        }
    }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val owner = helper()
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyTooltipAppenders.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", owner.substringBeforeLast('.'))
        return mapOf(project.resolve("src/main/java/${owner.replace('.', '/')}.java") to source)
    }
}
