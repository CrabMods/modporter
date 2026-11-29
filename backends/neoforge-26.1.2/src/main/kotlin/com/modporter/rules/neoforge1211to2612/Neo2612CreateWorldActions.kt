package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.ExpressionStmt

/** Preserve track portal eligibility and the clone command's container clearing order. */
internal object Neo2612CreateWorldActions {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        return when (unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null)) {
            "com.simibubi.create.content.trains.track.AllPortalTracks" -> trackGates(unit)
            "com.simibubi.create.infrastructure.command.CloneCommand" -> listOf(clearContainer(unit))
            else -> emptyList()
        }
    }

    private fun trackGates(unit: CompilationUnit): List<() -> Unit> {
        val owner = unit.primaryType.orElseThrow()
        return listOf("nether" to "netherLevel", "fromProbe" to "portalInfo.newLevel()").map { (name, destination) ->
            val method = owner.getMethodsByName(name).single()
            val call = method.findAll(MethodCallExpr::class.java).single { it.nameAsString == "isLevelEnabled" }
            val resolved = call.resolve()
            require(resolved.declaringType().qualifiedName == "net.minecraft.server.MinecraftServer" &&
                call.scope.orElseThrow().toString() == "minecraftServer" && call.arguments.map(Any::toString) == listOf(destination) &&
                method.getParameter(0).nameAsString == "level" &&
                method.getParameter(0).type.resolve().describe() == "net.minecraft.server.level.ServerLevel")
            val update: () -> Unit = { call.setScope(NameExpr("level")).setName("isAllowedToEnterPortal") }
            update
        }
    }

    private fun clearContainer(unit: CompilationUnit): () -> Unit {
        val call = unit.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "tryClear" && it.scope.orElseThrow().toString() == "Clearable" &&
                it.arguments.map(Any::toString) == listOf("be")
        }
        require(call.resolve().declaringType().qualifiedName == "net.minecraft.world.Clearable")
        val statement = call.parentNode.orElseThrow() as ExpressionStmt
        return {
            check(statement.replace(StaticJavaParser.parseStatement(
                "if (be instanceof Clearable) ((Clearable) be).clearContent();")))
        }
    }
}
