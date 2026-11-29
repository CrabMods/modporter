package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/** Keep the old partial-model and direction keys while using Catnip's target block-state model factory. */
internal class Neo2612CreateCachedBuffers(private val project: Path, private val enabled: Boolean) {
    private val target = "com.modporter.generated.create.v2612.client.render.LegacyCreateCachedBuffers"
    private var used = false

    fun plan(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        if (!enabled) return emptyList()
        if (unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null) ==
            "com.simibubi.create.infrastructure.command.ClearBufferCacheCommand") return listOf(invalidatePonder(unit))
        val edits = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val scope = call.scope.orElse(null)?.toString()
            if (call.nameAsString !in methods || scope !in setOf("CachedBuffers", SOURCE)) continue
            val declaration = Neo2612Resolution.method(call, types)
            if (declaration.declaringType().qualifiedName != SOURCE) continue
            require(declaration.isStatic && call.arguments.size in methods.getValue(call.nameAsString)) {
                "Create changed a bound partial buffer call: $call"
            }
            edits += { call.setScope(StaticJavaParser.parseExpression(target)) }
        }
        for (field in unit.findAll(FieldAccessExpr::class.java)) {
            if (field.nameAsString !in setOf("PARTIAL", "DIRECTIONAL_PARTIAL") || field.scope.toString() !in setOf("CachedBuffers", SOURCE)) continue
            val declaration = Neo2612Resolution.field(field, types)
            if (declaration.isField && declaration.asField().isStatic && declaration.asField().declaringType().qualifiedName == SOURCE) {
                edits += { field.setScope(StaticJavaParser.parseExpression(target)) }
            }
        }
        if (edits.isNotEmpty()) used = true
        return edits
    }

    private fun invalidatePonder(unit: CompilationUnit): () -> Unit {
        val legacy = unit.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "invalidateRenderers" && it.scope.orElse(null)?.toString() == "PonderClient" && it.arguments.isEmpty()
        }
        require(unit.imports.any { it.nameAsString == "net.createmod.ponder.PonderClient" })
        return {
            legacy.setScope(StaticJavaParser.parseExpression(
                "net.createmod.catnip.api.client.render.SuperByteBufferCache.getInstance()")).setName("invalidate")
            unit.imports.removeIf { it.nameAsString in setOf("net.createmod.ponder.PonderClient",
                "net.createmod.ponder.impl.client.PonderClient") }
        }
    }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyCreateCachedBuffers.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", target.substringBeforeLast('.'))
        return mapOf(project.resolve("src/main/java/${target.replace('.', '/')}.java") to source)
    }

    private companion object {
        const val SOURCE = "net.createmod.catnip.render.CachedBuffers"
        val methods = mapOf("partial" to setOf(2, 3), "partialFacing" to setOf(2, 3),
            "partialFacingVertical" to setOf(3), "partialDirectional" to setOf(4))
    }
}
