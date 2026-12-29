package com.modporter.rules.neoforge262tofabric262

import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration

private const val LIFE = "net.fabricmc.fabric.api.event.lifecycle.v1"
private const val COMMAND = "net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback"
private const val CLIENT = "net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents"
private const val EVENT = "Lnet/fabricmc/fabric/api/event/Event;"
private const val NEO = "net.neoforged.neoforge"
private const val SERVER = "net.minecraft.server.MinecraftServer"

private data class Binding(val source: String, val api: String, val field: String, val rule: Rule = Rule.EVENT)

private val bindings = mapOf(
    "ServerStartingEvent" to Binding("$NEO.event.server.ServerStartingEvent", "$LIFE.ServerLifecycleEvents", "SERVER_STARTING"),
    "ServerStartedEvent" to Binding("$NEO.event.server.ServerStartedEvent", "$LIFE.ServerLifecycleEvents", "SERVER_STARTED"),
    "ServerStoppingEvent" to Binding("$NEO.event.server.ServerStoppingEvent", "$LIFE.ServerLifecycleEvents", "SERVER_STOPPING"),
    "ServerStoppedEvent" to Binding("$NEO.event.server.ServerStoppedEvent", "$LIFE.ServerLifecycleEvents", "SERVER_STOPPED"),
    "ServerTickEvent.Pre" to Binding("$NEO.event.tick.ServerTickEvent", "$LIFE.ServerTickEvents", "START_SERVER_TICK"),
    "ServerTickEvent.Post" to Binding("$NEO.event.tick.ServerTickEvent", "$LIFE.ServerTickEvents", "END_SERVER_TICK"),
    "ClientTickEvent.Pre" to Binding("$NEO.client.event.ClientTickEvent", CLIENT, "START_CLIENT_TICK", Rule.CLIENT),
    "ClientTickEvent.Post" to Binding("$NEO.client.event.ClientTickEvent", CLIENT, "END_CLIENT_TICK", Rule.CLIENT),
    "RegisterCommandsEvent" to Binding("$NEO.event.RegisterCommandsEvent", COMMAND, "EVENT", Rule.COMMAND),
)

internal class EventPass {
    private data class Callback(val owner: String, val name: String, val parameter: String)
    private val rewritten = mutableSetOf<Callback>()
    private val listenerRefs = mutableListOf<MethodReferenceExpr>()

    fun subscriber(file: JavaSource, client: Boolean): List<String> {
        val calls = mutableListOf<String>()
        for (method in file.owner.methods) {
            val annotations = method.annotations.filter { it.nameAsString == "SubscribeEvent" }
            if (annotations.isEmpty()) continue
            val marker = annotations.single()
            file.bind(SUBSCRIBE, marker)
            file.locate(Rule.EVENT, method)
            require(marker is MarkerAnnotationExpr && method.annotations.size == 1 &&
                method.isPublic && method.isStatic && !method.isSynchronized) {
                "Subscriber needs an unprioritized public static handler"
            }
            val binding = rewrite(file, method, client)
            file.edit(marker, "", binding.rule)
            calls.add("${binding.api}.${binding.field}.register(${file.owner.nameAsString}::${method.nameAsString});")
        }
        require(calls.isNotEmpty()) { "No supported static subscriber handlers" }
        return calls
    }

    fun listeners(file: JavaSource, ctor: ConstructorDeclaration, client: Boolean): List<Statement> {
        val registrations = mutableListOf<Statement>()
        for (statement in ctor.body.statements) {
            if (!statement.isExpressionStmt) continue
            val call = statement.asExpressionStmt().expression as? MethodCallExpr ?: continue
            if (call.nameAsString != "addListener") continue
            val bus = call.scope.orElse(null)?.unwrap() as? FieldAccessExpr ?: continue
            if (bus.scope.unwrap().toString() != "NeoForge" || bus.nameAsString != "EVENT_BUS") continue
            file.bind("$NEO.common.NeoForge", call)
            file.locate(Rule.EVENT, call)
            val ref = call.arguments.single().unwrap() as? MethodReferenceExpr
            require(ref != null && ref.scope.toString() == "this" && !ref.typeArguments.isPresent &&
                !call.typeArguments.isPresent) { "Expected a direct this::handler listener" }
            val method = file.owner.methods.single { it.nameAsString == ref.identifier }
            require(method.isPrivate && !method.isStatic && method.annotations.isEmpty()) { "Ambiguous listener ownership" }
            listenerRefs.add(ref)
            val binding = rewrite(file, method, client)
            file.edit(call, "${binding.api}.${binding.field}.register(this::${ref.identifier})", binding.rule)
            registrations.add(statement)
        }
        return registrations
    }

    private fun rewrite(file: JavaSource, method: MethodDeclaration, client: Boolean): Binding {
        file.locate(Rule.EVENT, method)
        val param = method.parameters.single()
        val body = method.body.get()
        require(method.type.isVoidType && method.typeParameters.isEmpty() && method.thrownExceptions.isEmpty() &&
            !param.isVarArgs && param.annotations.isEmpty() && param.modifiers.isEmpty() &&
            file.owner.methods.count { it.nameAsString == method.nameAsString } == 1 &&
            body.findAll(TypeDeclaration::class.java).isEmpty() &&
            body.findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent }) {
            "Unsupported callback signature, nested scope or overload"
        }
        val binding = requireNotNull(bindings[param.typeAsString]) { "Unmapped event ${param.typeAsString}" }
        file.bind(binding.source, param)
        file.locate(binding.rule, param)
        require(client == (binding.rule == Rule.CLIENT)) { "Event and subscriber distribution disagree" }
        file.locate(Rule.SDK, param)
        val eventType = binding.source + param.typeAsString.substringAfter('.', "").let {
            if (it.isEmpty()) "" else "$" + it
        }
        file.plan.sdk.source(eventType)
        when (binding.rule) {
            Rule.CLIENT -> file.plan.sdk.target("net.minecraft.client.Minecraft")
            Rule.COMMAND -> listOf("CommandSourceStack", "CommandBuildContext", "Commands\$CommandSelection")
                .forEach { file.plan.sdk.target("net.minecraft.commands.$it") }
            else -> file.plan.sdk.target(SERVER)
        }
        file.plan.sdk.target(binding.api, binding.field, EVENT, true)
        file.plan.sdk.target("net.fabricmc.fabric.api.event.Event", "register", "(Ljava/lang/Object;)V")
        val listener = when (binding.field) {
            "SERVER_STARTING" -> "ServerStarting"
            "SERVER_STARTED" -> "ServerStarted"
            "SERVER_STOPPING" -> "ServerStopping"
            "SERVER_STOPPED" -> "ServerStopped"
            "START_CLIENT_TICK", "START_SERVER_TICK" -> "StartTick"
            "END_CLIENT_TICK", "END_SERVER_TICK" -> "EndTick"
            "EVENT" -> null
            else -> error("Unreviewed listener")
        }
        if (listener == null) {
            val dispatcher = "Lcom/mojang/brigadier/CommandDispatcher"
            val tail = "Lnet/minecraft/commands/CommandBuildContext;Lnet/minecraft/commands/Commands\$CommandSelection;)V"
            file.plan.sdk.callback(binding.api, binding.field, COMMAND, "register", "($dispatcher;$tail",
                "($dispatcher<Lnet/minecraft/commands/CommandSourceStack;>;$tail")
        } else {
            val argument = if (binding.rule == Rule.CLIENT) "net/minecraft/client/Minecraft" else "net/minecraft/server/MinecraftServer"
            file.plan.sdk.callback(binding.api, binding.field, "${binding.api}\$$listener", "on$listener", "(L$argument;)V", null)
        }
        val name = param.nameAsString
        file.unshadowed(name, param, param)
        val getters: Map<String, String>
        val signature: String
        when (binding.rule) {
            Rule.COMMAND -> {
                val context = "mpBuildContext"
                val selection = "mpSelection"
                file.locate(Rule.COMMAND, method)
                require(file.unit.findAll(SimpleName::class.java).none { it.identifier in setOf(context, selection) }) {
                    "Generated command callback name is shadowed"
                }
                signature = "com.mojang.brigadier.CommandDispatcher<net.minecraft.commands.CommandSourceStack> $name, " +
                    "net.minecraft.commands.CommandBuildContext $context, net.minecraft.commands.Commands.CommandSelection $selection"
                getters = mapOf("getDispatcher" to name, "getBuildContext" to context, "getCommandSelection" to selection)
            }
            Rule.CLIENT -> {
                signature = "net.minecraft.client.Minecraft $name"
                getters = emptyMap()
            }
            else -> {
                signature = "$SERVER $name"
                getters = mapOf("getServer" to name)
            }
        }
        file.locate(binding.rule, param)
        require(body.findAll(MethodReferenceExpr::class.java).none { it.scope.unwrap().toString() == name }) {
            "Event captured by a method reference"
        }
        file.edit(param, signature, binding.rule)
        for (use in body.findAll(NameExpr::class.java).filter { it.nameAsString == name }) {
            file.locate(binding.rule, use)
            var receiver: Node = use
            while (receiver.parentNode.orElse(null) is EnclosedExpr) receiver = receiver.parentNode.get()
            val call = receiver.parentNode.orElse(null) as? MethodCallExpr
            require(call != null && call.scope.orElse(null) === receiver && call.arguments.isEmpty() &&
                !call.typeArguments.isPresent && call.nameAsString in getters) { "Event escapes its proven getter at $use" }
            call.requireValueContext()
            val descriptor = when (call.nameAsString) {
                "getServer" -> "()Lnet/minecraft/server/MinecraftServer;"
                "getDispatcher" -> "()Lcom/mojang/brigadier/CommandDispatcher;"
                "getBuildContext" -> "()Lnet/minecraft/commands/CommandBuildContext;"
                "getCommandSelection" -> "()Lnet/minecraft/commands/Commands\$CommandSelection;"
                else -> error("Unowned event getter")
            }
            file.locate(Rule.SDK, call)
            file.plan.sdk.getter(eventType, call.nameAsString, descriptor)
            file.edit(call, getters.getValue(call.nameAsString), binding.rule)
        }
        rewritten.add(Callback("${file.pkg}.${file.owner.nameAsString}", method.nameAsString, eventType))
        return binding
    }

    fun checkReferences(file: JavaSource, sources: List<JavaSource>) {
        // JavaParser can parse a value such as clock in clock::tick as a TypeExpr.
        // A shadowing declaration with uncertain scope must never become a type lookup.
        fun receiverType(receiver: Expression): String? {
            val id = when (receiver) {
                is NameExpr -> receiver.nameAsString
                is TypeExpr -> receiver.type.asString()
                is ObjectCreationExpr -> return if (receiver.scope.isPresent) null else receiver.type.nameWithScope
                else -> return null
            }
            if ('.' in id || file.unit.findAll(TypePatternExpr::class.java).any { it.nameAsString == id }) return null
            val variables = file.unit.findAll(VariableDeclarator::class.java).filter { it.nameAsString == id }
            val params = file.unit.findAll(Parameter::class.java).filter { it.nameAsString == id }
            if (variables.isEmpty() && params.isEmpty()) {
                val enclosing = file.unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
                if (enclosing.extendedTypes.isNotEmpty() || enclosing.implementedTypes.isNotEmpty()) return null
                return id
            }
            if (variables.size + params.size != 1) return null
            val declaration: Node = variables.singleOrNull() ?: params.single()
            val callable = declaration.findAncestor(CallableDeclaration::class.java)
            if (callable.isPresent && !callable.get().isAncestorOf(receiver)) return null
            if (declaration is Parameter && declaration.parentNode.orElse(null) !is MethodDeclaration) return null
            if (declaration is VariableDeclarator) {
                val parent = declaration.parentNode.orElse(null)
                if (parent !is FieldDeclaration &&
                    (parent !is VariableDeclarationExpr || parent.parentNode.orElse(null) !is ExpressionStmt ||
                     parent.parentNode.get().parentNode.orElse(null)?.isAncestorOf(receiver) != true ||
                     !declaration.range.get().end.isBefore(receiver.range.get().begin))) return null
            }
            return variables.singleOrNull()?.typeAsString ?: params.single().typeAsString
        }

        fun candidates(scope: Expression?, name: String, arity: Int?): List<Callback> {
            val named = rewritten.filter { it.name == name && (arity == null || arity == 1) }
            if (named.isEmpty() || scope == null || file.unit.imports.any { it.isAsterisk || it.isStatic }) return named
            if (file.unit.findAll(TypeDeclaration::class.java).size != 1 ||
                file.unit.findAll(ObjectCreationExpr::class.java).any { it.anonymousClassBody.isPresent }) return named
            val type = receiverType(scope.unwrap()) ?: return named
            if ('.' in type || file.unit.findAll(com.github.javaparser.ast.type.TypeParameter::class.java)
                    .any { it.nameAsString == type }) return named
            val imports = file.imports[type].orEmpty()
            if (imports.size > 1) return named
            val owner = if (imports.isEmpty()) "${file.pkg}.$type" else imports.single().nameAsString
            val source = sources.singleOrNull { src ->
                src.unit.types.any { "${src.pkg}.${it.nameAsString}" == owner }
            } ?: return named
            val declared = source.unit.types.singleOrNull { "${source.pkg}.${it.nameAsString}" == owner }
                as? ClassOrInterfaceDeclaration ?: return named
            if (declared.extendedTypes.isNotEmpty() || declared.implementedTypes.isNotEmpty()) return named
            val methods = declared.methods.filter { it.nameAsString == name && (arity == null || it.parameters.size == arity) }
            if (methods.isEmpty()) return named
            // Match the original declaration, including the binary nested event type.
            // For method references keep every possible arity until the owner is proven.
            return named.filter { callback ->
                callback.owner == owner && methods.any { method ->
                    val param = method.parameters.singleOrNull() ?: return@any false
                    val simple = param.typeAsString.substringBefore('.')
                    val imported = source.imports[simple]?.singleOrNull() ?: return@any true
                    val nested = param.typeAsString.removePrefix(simple).replace('.', '$')
                    callback.parameter == imported.nameAsString + nested
                }
            }
        }
        for (call in file.unit.findAll(MethodCallExpr::class.java)) {
            val candidates = candidates(call.scope.orElse(null), call.nameAsString, call.arguments.size)
            require(candidates.isEmpty()) {
                "External or ambiguous call to rewritten callback $candidates"
            }
        }
        for (ref in file.unit.findAll(MethodReferenceExpr::class.java)) {
            if (listenerRefs.any { it === ref }) continue
            val candidates = candidates(ref.scope, ref.identifier, null)
            require(candidates.isEmpty()) {
                "External or ambiguous reference to rewritten callback $candidates"
            }
        }
    }
}
