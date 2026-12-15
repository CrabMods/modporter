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
    private var solidQuads = false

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
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (!requiresEntityQuad(call)) continue
                val layer = (call.getArgument(1) as MethodCallExpr).getArgument(0) as MethodCallExpr
                if (Neo2612Resolution.method(layer, types).declaringType().qualifiedName != "net.minecraft.client.renderer.Sheets") continue
                solidQuads = true
                edits += {
                    val receiver = call.scope.orElseThrow()
                    call.setScope(StaticJavaParser.parseExpression(target.substringBeforeLast('.') + ".LegacySolidQuads"))
                    call.setName("render")
                    call.arguments.addFirst(receiver)
                }
            }
        }
        return edits
    }

    internal fun requiresEntityQuad(call: MethodCallExpr): Boolean {
        if (call.nameAsString != "renderInto" || call.arguments.size != 2) return false
        val light = call.scope.orElse(null) as? MethodCallExpr ?: return false
        val unshaded = light.scope.orElse(null) as? MethodCallExpr ?: return false
        if (light.nameAsString != "light" || light.arguments.size != 1 ||
            unshaded.nameAsString != "disableDiffuse" || unshaded.arguments.isNotEmpty()) return false
        val source = unshaded.scope.orElse(null) as? com.github.javaparser.ast.expr.NameExpr ?: return false
        val enclosing = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null) ?: return false
        val local = enclosing.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
            .singleOrNull { it.nameAsString == source.nameAsString } ?: return false
        val factory = local.initializer.orElse(null) as? MethodCallExpr ?: return false
        if (factory.nameAsString !in methods || factory.scope.orElse(null)?.toString() !in setOf("CachedBuffers", SOURCE)) return false
        val target = call.getArgument(1) as? MethodCallExpr ?: return false
        if (target.nameAsString != "getBuffer" || target.arguments.size != 1) return false
        val layer = target.getArgument(0) as? MethodCallExpr ?: return false
        return layer.nameAsString == "solidBlockSheet" && layer.arguments.isEmpty()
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
        val file = project.resolve("src/main/java/${target.replace('.', '/')}.java")
        if (!solidQuads) return mapOf(file to source)
        val quads = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacySolidQuads.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", target.substringBeforeLast('.'))
        return mapOf(file to source, file.resolveSibling("LegacySolidQuads.java") to quads)
    }

    private companion object {
        const val SOURCE = "net.createmod.catnip.render.CachedBuffers"
        val PONDER_CLIENTS = setOf("net.createmod.ponder.PonderClient", "net.createmod.ponder.impl.client.PonderClient")
        val methods = mapOf("partial" to setOf(2, 3), "partialFacing" to setOf(2, 3),
            "partialFacingVertical" to setOf(3), "partialDirectional" to setOf(4))
    }
}
