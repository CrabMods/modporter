package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.*
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/** In-place codec scopes preserve source codec object identity and source JSON adapters. */
internal class Neo2612RecipeOps(private val project: Path, units: List<CompilationUnit>, private val types: TypeSolver) {
    private var used = false
    private val owner = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.recipes"
    private val helper = "$owner.LegacyRecipeOps"
    private val registryBuffer = "net.minecraft.network.RegistryFriendlyByteBuf"
    private fun operation(call: MethodCallExpr): Int? {
        val index = when {
            call.nameAsString in setOf("encodeStart", "decode", "parse") && call.arguments.size == 2 -> 0
            call.nameAsString == "encode" && call.arguments.size == 3 -> 1
            else -> return null
        }
        val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: return null
        return index.takeIf { method.declaringType().qualifiedName.startsWith("com.mojang.serialization.") &&
            method.numberOfParams > index && runCatching { method.getParam(index).type.asReferenceType().qualifiedName }.getOrNull() == "com.mojang.serialization.DynamicOps" }
    }
    private val enabled = units.any { unit -> unit.findAll(MethodCallExpr::class.java).any { operation(it) != null } }
    private fun qualified(type: com.github.javaparser.ast.type.Type) = runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull()
    private fun registryType(type: com.github.javaparser.resolution.types.ResolvedType?): Boolean = type?.takeIf { it.isReferenceType }?.asReferenceType()?.let { reference ->
        reference.qualifiedName == registryBuffer || reference.allAncestors.any { it.qualifiedName == registryBuffer }
    } == true
    private fun codecType(method: MethodDeclaration): Boolean {
        val parent = method.parentNode.orElse(null)
        if (parent is ObjectCreationExpr) return qualified(parent.type) == "com.mojang.serialization.MapCodec"
        return runCatching { method.resolve().declaringType().allAncestors.any { it.qualifiedName == "com.mojang.serialization.MapCodec" } }.getOrDefault(false)
    }
    private fun name(node: com.github.javaparser.ast.Node): String {
        val names = node.findAll(SimpleName::class.java).map { it.identifier }.toSet()
        var value = "modporterRecipeOps"; var suffix = 0
        while (value in names) value = "modporterRecipeOps${++suffix}"
        return value
    }
    private fun scope(body: BlockStmt, expression: String, name: String): BlockStmt {
        val statement = StaticJavaParser.parseStatement("try (var $name = $helper.push($expression)) {}").asTryStmt()
        statement.setTryBlock(body)
        return BlockStmt().addStatement(statement)
    }
    private fun buffer(lambda: LambdaExpr): Boolean {
        if (registryType(runCatching { Neo2612Resolution.lambdaParameterErasure(lambda, 0, types) }.getOrNull())) return true
        val declared = lambda.findAncestor(MethodDeclaration::class.java).orElse(null)?.type
            ?: lambda.findAncestor(VariableDeclarator::class.java).orElse(null)?.type ?: return false
        val reference = runCatching { declared.resolve().asReferenceType() }.getOrNull() ?: return false
        return reference.qualifiedName == "net.minecraft.network.codec.StreamCodec" && registryType(reference.typeParametersValues().firstOrNull())
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        for (method in unit.findAll(MethodDeclaration::class.java).filter { it.body.isPresent }) {
            val ops = method.parameters.filter { qualified(it.type) == "com.mojang.serialization.DynamicOps" }
            val buffers = method.parameters.filter { registryType(runCatching { it.type.resolve() }.getOrNull()) }
            val receiver = if (method.nameAsString in setOf("encode", "decode") && ops.size == 1 && codecType(method)) ops.single().nameAsString
                else buffers.singleOrNull()?.nameAsString ?: continue
            used = true
            val local = name(method)
            actions += { method.setBody(scope(method.body.orElseThrow(), receiver, local)) }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val index = operation(call)
            if (index != null) {
                    used = true
                    actions += {
                        val argument = call.getArgument(index)
                        call.setArgument(index, MethodCallExpr(StaticJavaParser.parseExpression(helper), "context").addArgument(argument))
                    }
            }
            if (call.nameAsString != "of" || call.arguments.size != 2 || call.arguments.any { it !is LambdaExpr }) continue
            if (runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() != "net.minecraft.network.codec.StreamCodec") continue
            call.arguments.map { it.asLambdaExpr() }.forEachIndexed { argumentIndex, lambda ->
                if (lambda.parameters.isEmpty() || !buffer(lambda)) return@forEachIndexed
                used = true
                val local = name(lambda);val receiver = lambda.getParameter(0).nameAsString
                actions += {
                    val body = lambda.body
                    val block = if (body is BlockStmt) body else BlockStmt().addStatement(
                        if (body is ExpressionStmt) {
                            if (argumentIndex == 1) ReturnStmt(body.expression) else ExpressionStmt(body.expression)
                        } else body)
                    lambda.setBody(scope(block, receiver, local))
                }
            }
        }
        return actions
    }

    fun generated(): Map<Path, String> = if (!used) emptyMap() else mapOf(
        project.resolve("src/main/java/${owner.replace('.', '/')}/LegacyRecipeOps.java") to
            requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyRecipeOps.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", owner))
}
