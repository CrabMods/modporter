package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.resolution.TypeSolver

/** Stable 26.1.2 reload ids and ordering for Create's existing listener instances. */
internal class Neo2612CreateReloadListeners(private val enabled: Boolean) {
    fun plan(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        if (!enabled) return emptyList()
        val owner = unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null)
        val contract = CONTRACTS[owner] ?: return emptyList()
        val method = unit.findAll(MethodDeclaration::class.java).single { it.nameAsString == contract.callback }
        val parameter = method.parameters.single()
        require(parameter.type.resolve().describe() == contract.source) { "Create's reload event type changed" }
        val body = method.body.orElseThrow()
        val registrations = body.statements.map { it.asExpressionStmt().expression.asMethodCallExpr() }
        require(registrations.size == contract.listeners.size && registrations.zip(contract.listeners).all { (call, listener) ->
            val resolved = Neo2612Resolution.method(call, types)
            call.scope.orElse(null)?.toString() == parameter.nameAsString && call.nameAsString == contract.registration &&
                resolved.declaringType().qualifiedName == contract.source && call.arguments.single().toString() == listener.first
        }) { "Create's reload listener list changed in ${contract.callback}" }
        val oldImport = unit.imports.single { !it.isStatic && !it.isAsterisk && it.nameAsString == contract.source }
        fun id(name: String) = "net.minecraft.resources.Identifier.fromNamespaceAndPath(\"create\", \"$name\")"
        return listOf({
            oldImport.setName(contract.target)
            parameter.setType(contract.target.substringAfterLast('.'))
            for ((registration, listener) in registrations.zip(contract.listeners)) {
                registration.setName("addListener")
                registration.arguments.addFirst(StaticJavaParser.parseExpression(id(listener.second)))
            }
            for ((before, after) in contract.listeners.zipWithNext()) {
                body.addStatement(StaticJavaParser.parseStatement(
                    "${parameter.nameAsString}.addDependency(${id(before.second)}, ${id(after.second)});"))
            }
        })
    }

    private data class Contract(val callback: String, val source: String, val target: String, val registration: String,
                                val listeners: List<Pair<String, String>>)

    private companion object {
        val CONTRACTS = mapOf(
            "com.simibubi.create.foundation.events.ClientEvents" to Contract(
                "registerClientReloadListeners",
                "net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent",
                "net.neoforged.neoforge.client.event.AddClientReloadListenersEvent",
                "registerReloadListener",
                listOf("CreateClient.RESOURCE_RELOAD_LISTENER" to "client_resources",
                    "TrainHatInfoReloadListener.LISTENER" to "train_hat_info")),
            "com.simibubi.create.foundation.events.CommonEvents" to Contract(
                "addReloadListeners",
                "net.neoforged.neoforge.event.AddReloadListenerEvent",
                "net.neoforged.neoforge.event.AddServerReloadListenersEvent",
                "addListener",
                listOf("RecipeFinder.LISTENER" to "recipe_finder", "RecipeTrieFinder.LISTENER" to "recipe_trie_finder",
                    "BeltHelper.LISTENER" to "belt_upright_cache"))
        )
    }
}
