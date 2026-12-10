package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/** Carry legacy Level#neighborChanged sender positions through the 26.1.2 queue. */
internal class Neo2612LegacyNeighborOrigins(
    private val project: Path,
    private val mixins: Neo2612GeneratedMixins,
    private val hasOriginReaders: Boolean = false
) {
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.world" }
    private val helper get() = "$pkg.LegacyNeighborOrigins"
    private var used = false
    private var registered = false

    private fun ensureMixins() {
        if (!registered) {
            registered = true
            Neo2612NeighborOriginMixins.register(project, helper, mixins)
        }
        used = true
    }

    fun generated(): Map<Path, String> = if (used) mapOf(
        project.resolve("src/main/java/${helper.replace('.', '/')}.java") to
            Neo2612NeighborOriginMixins.template("LegacyNeighborOrigins").replace("@PACKAGE@", pkg)
    ) else emptyMap()

    fun sender(unit: CompilationUnit, types: TypeSolver): MethodCallExpr? {
        if (!hasOriginReaders) return null
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "neighborChanged" || call.scope.isEmpty) continue
            if (call.arguments.size !in setOf(3, 5)) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != LEVEL) continue
            val params = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
            if (params == listOf(POS, BLOCK, POS) || params == listOf(STATE, POS, BLOCK, POS, "boolean")) {
                return call
            }
        }
        return null
    }

    fun plan(unit: CompilationUnit, sender: MethodCallExpr?): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        if (sender != null) {
            ensureMixins()
            actions += {
                val receiver = sender.scope.orElseThrow()
                sender.setScope(StaticJavaParser.parseExpression(helper))
                sender.arguments.addFirst(receiver)
            }
        }
        for (validate in unit.findAll(MethodDeclaration::class.java)) {
            if (validate.nameAsString == "validateNeighbourChange" && validate.parameters.size >= 5 &&
                validate.getParameter(4).nameAsString == "neighborPos") {
                val body = validate.body.orElse(null) ?: continue
                if (body.statements.firstOrNull() is IfStmt) {
                    actions += { body.addStatement(1, StaticJavaParser.parseStatement("if (neighborPos == null) return null;")) }
                }
            }
        }
        return actions
    }

    private companion object {
        const val POS = "net.minecraft.core.BlockPos"
        const val LEVEL = "net.minecraft.world.level.Level"
        const val BLOCK = "net.minecraft.world.level.block.Block"
        const val STATE = "net.minecraft.world.level.block.state.BlockState"
    }
}
