package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path
import java.util.IdentityHashMap

/** Wraps CreativeModeTab.Builder#displayItems generators to preserve 1.21.1 idempotent duplicate-entry semantics. */
internal class Neo2612CreativeTabDisplay(
    private val project: Path,
    private val types: TypeSolver
) {
    private val pkg = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.item"
    private val helper = "$pkg.LegacyCreativeTabDisplay"
    private val matched = IdentityHashMap<CompilationUnit, MutableList<MethodCallExpr>>()
    private var used = false

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "displayItems" || call.arguments.size != 1) continue
            val arg = call.arguments[0]
            if (arg is MethodCallExpr && arg.nameAsString == "wrap" && arg.scope.orElse(null)?.toString() == helper) continue
            if (!isBuilderDisplayItemsGenerator(call)) continue
            matched.getOrPut(unit) { mutableListOf() } += call
            used = true
        }
        return emptyList()
    }

    fun hasLateEdit(unit: CompilationUnit): Boolean = !matched[unit].isNullOrEmpty()

    fun lateActions(unit: CompilationUnit): List<() -> Unit> =
        matched[unit].orEmpty().map { call ->
            {
                val arg = call.arguments[0]
                call.setArgument(0, MethodCallExpr(StaticJavaParser.parseExpression(helper), "wrap", NodeList(arg.clone())))
            }
        }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val template = requireNotNull(
            Neo2612CreativeTabDisplay::class.java.getResourceAsStream("/rules/neoforge1211to2612/LegacyCreativeTabDisplay.java.template")
        ).bufferedReader().use { it.readText() }
        return mapOf(
            project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyCreativeTabDisplay.java") to
                template.replace("@PACKAGE@", pkg)
        )
    }

    private fun isBuilderDisplayItemsGenerator(call: MethodCallExpr): Boolean {
        val builderFqn = "net.minecraft.world.item.CreativeModeTab.Builder"
        val generatorFqn = "net.minecraft.world.item.CreativeModeTab.DisplayItemsGenerator"
        val resolvedCall = runCatching { call.resolve() }.getOrNull()
        val scope = call.scope.orElse(null)
        val isBuilder = (resolvedCall != null && resolvedCall.declaringType().qualifiedName == builderFqn) ||
            (scope != null && runCatching { Neo2612Resolution.type(scope, types).asReferenceType().qualifiedName }.getOrNull() == builderFqn)
        if (!isBuilder) return false
        if (resolvedCall != null && resolvedCall.numberOfParams == 1) {
            val paramType = runCatching { resolvedCall.getParam(0).type.asReferenceType().qualifiedName }.getOrNull()
            return paramType == generatorFqn
        }
        val arg = call.arguments[0]
        if (arg is LambdaExpr) {
            return arg.parameters.size == 2
        }
        val argType = runCatching { arg.calculateResolvedType().asReferenceType() }.getOrNull() ?: return false
        return argType.qualifiedName == generatorFqn ||
            runCatching { argType.allAncestors.any { it.qualifiedName == generatorFqn } }.getOrDefault(false)
    }

    companion object {
        val names = listOf("CreativeModeTab", "displayItems")
    }
}
