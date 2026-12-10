package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/** Stable 26.1.2 reload ids and dependency ordering for 1.21.1 reload listener registrations. */
internal class Neo2612LegacyReloadListeners(private val project: Path? = null) {
    private val modId: String? by lazy { project?.let { Neo2612ModMetadata.modIdOrNull(it) } }

    fun plan(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.parameters.size != 1) continue
            val parameter = method.parameters.single()
            val paramType = runCatching { parameter.type.resolve().describe() }.getOrNull() ?: continue
            val contract = CONTRACTS[paramType] ?: continue
            val body = method.body.orElse(null) ?: continue
            val registrations = body.statements.mapNotNull { (it as? ExpressionStmt)?.expression as? MethodCallExpr }
            if (registrations.isEmpty() || registrations.size != body.statements.size) continue
            val allMatch = registrations.all { call ->
                call.scope.orElse(null)?.toString() == parameter.nameAsString &&
                    call.nameAsString == contract.registration &&
                    call.arguments.size == 1 &&
                    runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName == contract.source }.getOrDefault(false)
            }
            if (!allMatch) continue
            val oldImport = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == contract.source }
            val namespace = modId ?: unit.packageDeclaration.map { it.nameAsString.split('.').getOrNull(1) ?: "legacy" }.orElse("legacy")
            val listenerIds = registrations.mapIndexed { idx, call ->
                val raw = call.getArgument(0).toString()
                    .replace(Regex("[^a-zA-Z0-9]+"), "_")
                    .trim('_')
                    .lowercase()
                    .ifEmpty { "listener" }
                "${raw}_$idx"
            }
            fun id(name: String) = "net.minecraft.resources.Identifier.fromNamespaceAndPath(\"$namespace\", \"$name\")"
            actions += {
                oldImport?.setName(contract.target)
                parameter.setType(contract.target.substringAfterLast('.'))
                for ((registration, listenerId) in registrations.zip(listenerIds)) {
                    registration.setName("addListener")
                    registration.arguments.addFirst(StaticJavaParser.parseExpression(id(listenerId)))
                }
                for ((before, after) in listenerIds.zipWithNext()) {
                    body.addStatement(StaticJavaParser.parseStatement(
                        "${parameter.nameAsString}.addDependency(${id(before)}, ${id(after)});"))
                }
            }
        }
        return actions
    }

    private data class Contract(val source: String, val target: String, val registration: String)

    private companion object {
        val CONTRACTS = mapOf(
            "net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent" to Contract(
                "net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent",
                "net.neoforged.neoforge.client.event.AddClientReloadListenersEvent",
                "registerReloadListener"
            ),
            "net.neoforged.neoforge.event.AddReloadListenerEvent" to Contract(
                "net.neoforged.neoforge.event.AddReloadListenerEvent",
                "net.neoforged.neoforge.event.AddServerReloadListenersEvent",
                "addListener"
            )
        )
    }
}
