package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/** Keep old partial-model and direction cache keys while using Catnip's target block-state model factory. */
internal class Neo2612LegacyCachedBuffers(private val project: Path, private val enabled: Boolean) {
    private val target by lazy {
        "com.modporter.generated.${Neo2612ModMetadata.supportOwner(project)}.v2612.client.render.LegacyCachedBuffers"
    }
    private var used = false

    fun plan(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        if (!enabled) return emptyList()
        val edits = mutableListOf<() -> Unit>()
        invalidatePonder(unit)?.let(edits::add)
        val bufferEdits = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val scope = call.scope.orElse(null)?.toString()
            if (call.nameAsString !in methods || scope !in setOf("CachedBuffers", SOURCE)) continue
            val declaration = Neo2612Resolution.method(call, types)
            if (declaration.declaringType().qualifiedName != SOURCE) continue
            require(declaration.isStatic && call.arguments.size in methods.getValue(call.nameAsString)) {
                "Bound partial buffer call signature changed: $call"
            }
            bufferEdits += { call.setScope(StaticJavaParser.parseExpression(target)) }
        }
        for (field in unit.findAll(FieldAccessExpr::class.java)) {
            if (field.nameAsString !in setOf("PARTIAL", "DIRECTIONAL_PARTIAL") || field.scope.toString() !in setOf("CachedBuffers", SOURCE)) continue
            val declaration = Neo2612Resolution.field(field, types)
            if (declaration.isField && declaration.asField().isStatic && declaration.asField().declaringType().qualifiedName == SOURCE) {
                bufferEdits += { field.setScope(StaticJavaParser.parseExpression(target)) }
            }
        }
        if (bufferEdits.isNotEmpty()) {
            used = true
            edits += bufferEdits
        }
        return edits
    }

    private fun invalidatePonder(unit: CompilationUnit): (() -> Unit)? {
        val calls = unit.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "invalidateRenderers" && it.arguments.isEmpty() &&
                it.scope.orElse(null)?.toString() in setOf("PonderClient", "net.createmod.ponder.PonderClient", "net.createmod.ponder.impl.client.PonderClient")
        }
        if (calls.isEmpty()) return null
        if (unit.imports.none { it.nameAsString in PONDER_CLIENTS } && calls.none { it.scope.orElse(null)?.toString() in PONDER_CLIENTS }) {
            return null
        }
        return {
            calls.forEach { legacy ->
                legacy.setScope(StaticJavaParser.parseExpression(
                    "net.createmod.catnip.api.client.render.SuperByteBufferCache.getInstance()")).setName("invalidate")
            }
            unit.imports.removeIf { it.nameAsString in PONDER_CLIENTS }
        }
    }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyCachedBuffers.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", target.substringBeforeLast('.'))
        return mapOf(project.resolve("src/main/java/${target.replace('.', '/')}.java") to source)
    }

    private companion object {
        const val SOURCE = "net.createmod.catnip.render.CachedBuffers"
        val PONDER_CLIENTS = setOf("net.createmod.ponder.PonderClient", "net.createmod.ponder.impl.client.PonderClient")
        val methods = mapOf("partial" to setOf(2, 3), "partialFacing" to setOf(2, 3),
            "partialFacingVertical" to setOf(3), "partialDirectional" to setOf(4))
    }
}
