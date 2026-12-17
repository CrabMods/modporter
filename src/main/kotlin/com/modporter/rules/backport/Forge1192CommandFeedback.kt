package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/**
 * Modern sendSuccess checks both channels before it forces the supplier.
 * Old sendSuccess(Component, ...) instead consults the admin sink after
 * dispatch. Do not force the lambda early, replay a callback, or change
 * the identity used by the two sender exclusions.
 */
internal object Forge1192CommandFeedback : Pass {
    override val name = "Forge 1.19.2 lazy command feedback"
    override val order = 50
    private const val CALL = "forge1192-lazy-command-feedback"
    private const val BRIDGE = "forge1192-lazy-command-owner"
    override val registeredRuleIds = setOf(CALL, BRIDGE)
    private const val STACK = "net.minecraft.commands.CommandSourceStack"
    private const val CONTEXT = "com.mojang.brigadier.context.CommandContext"
    private const val COMMANDS = "net.minecraft.commands.Commands"
    private const val ENTRY = "modporter\$sendSuccess"
    private val imports = setOf(STACK, CONTEXT)
    private val owners = imports + setOf(
        COMMANDS, "com.mojang.brigadier.Command", "com.mojang.brigadier.arguments.ArgumentType",
        "com.mojang.brigadier.builder.ArgumentBuilder", "com.mojang.brigadier.builder.LiteralArgumentBuilder",
        "com.mojang.brigadier.builder.RequiredArgumentBuilder",
        "net.minecraft.commands.CommandSource", "net.minecraft.network.chat.Component",
        "net.minecraft.server.level.ServerPlayer", "net.minecraft.server.MinecraftServer",
        "net.minecraft.world.level.GameRules", "net.minecraft.ChatFormatting", "java.util.function.Supplier",
    )
    private val argumentPackages = setOf("com.mojang.brigadier.arguments", "net.minecraft.commands.arguments")
    private val argumentOwners = owners + argumentPackages + setOf(
        "net.minecraft.commands.SharedSuggestionProvider",
        "net.minecraftforge.common.extensions.IForgeCommandSourceStack",
    )
    private val virtualSlots = mapOf("sendSuccess" to 2, "withSource" to 1, "withSuppressedOutput" to 0, "getServer" to 0)
    private val protectedNames = setOf("CommandSourceStack", "CommandContext", "net", "java")
    private val bridge = """

    private static void $ENTRY(net.minecraft.commands.CommandSourceStack stack,
            java.util.function.Supplier<net.minecraft.network.chat.Component> message, boolean broadcast) {
        final net.minecraft.commands.CommandSource source = stack.source;
        final boolean deliver = source.acceptsSuccess();
        final boolean inform = broadcast && source.shouldInformAdmins();
        if (!deliver && !inform) return;

        // Probe only a native copy. NULL.alwaysAccepts() is false, so on
        // this source withSuppressedOutput returns itself iff already silent.
        final net.minecraft.commands.CommandSourceStack probe = stack.withSource(net.minecraft.commands.CommandSource.NULL);
        if (probe.withSuppressedOutput() == probe) return;
        final net.minecraft.network.chat.Component value = message.get();
        if (deliver) source.sendSystemMessage(value);
        if (!inform) return;

        // Keep the real sender identity for both exclusions. Routing the
        // message through a substitute source would notify the sender twice.
        final net.minecraft.network.chat.Component notice = net.minecraft.network.chat.Component.translatable(
            "chat.type.admin", stack.getDisplayName(), value).withStyle(
            net.minecraft.ChatFormatting.GRAY, net.minecraft.ChatFormatting.ITALIC);
        final net.minecraft.server.MinecraftServer server = stack.getServer();
        if (server.getGameRules().getBoolean(net.minecraft.world.level.GameRules.RULE_SENDCOMMANDFEEDBACK)) {
            for (net.minecraft.server.level.ServerPlayer player : server.getPlayerList().getPlayers()) {
                if (player != source && server.getPlayerList().isOp(player.getGameProfile())) {
                    player.sendSystemMessage(notice);
                }
            }
        }
        if (source != server && server.getGameRules().getBoolean(net.minecraft.world.level.GameRules.RULE_LOGADMINCOMMANDS)) {
            server.sendSystemMessage(notice);
        }
    }
""".trimEnd() + "\n"

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private data class Edit(val at: Int, val change: Change)

    private fun assigned(method: MethodDeclaration, name: String) =
        method.findAll(AssignExpr::class.java).any { assignment ->
            assignment.target.findAll(NameExpr::class.java).any { it.nameAsString == name }
        }

    private fun parameter(method: MethodDeclaration, name: String, type: String): Boolean {
        val candidate = method.parameters.singleOrNull { it.nameAsString == name } ?: return false
        return !candidate.isVarArgs && candidate.type.toString() == type && !assigned(method, name) &&
            method.findAll(Parameter::class.java).none { it !== candidate && it.nameAsString == name } &&
            method.findAll(VariableDeclarator::class.java).none { it.nameAsString == name } &&
            method.findAll(TypePatternExpr::class.java).none { it.nameAsString == name }
    }

    // The generic type of an implicit executes parameter is supplied by
    // the receiver's factory. Never infer from a lambda's parameter name,
    // an unrelated dispatcher variable, or an intervening builder call.
    private fun inferredContext(method: MethodDeclaration, call: MethodCallExpr, name: String): Boolean {
        val unit = method.findCompilationUnit().orElse(null) ?: return false
        if (unit.imports.singleOrNull { it.name.identifier == "Commands" }?.nameAsString != COMMANDS ||
            unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == "Commands" } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString == "Commands" } ||
            unit.findAll(VariableDeclarator::class.java).any { it.nameAsString == "Commands" } ||
            unit.findAll(Parameter::class.java).any { it.nameAsString == "Commands" } ||
            unit.findAll(TypePatternExpr::class.java).any { it.nameAsString == "Commands" }) return false
        val param = method.findAll(Parameter::class.java).filter { it.nameAsString == name }
            .singleOrNull { candidate ->
                val lambda = candidate.parentNode.orElse(null) as? LambdaExpr
                lambda != null && lambda.body.isAncestorOf(call)
            } ?: return false
        val lambda = param.parentNode.get() as LambdaExpr
        if (lambda.parameters.size != 1 || !param.type.isUnknownType || param.isVarArgs || param.annotations.isNotEmpty() ||
            assigned(method, name) || method.parameters.any { it.nameAsString == name } ||
            method.findAll(VariableDeclarator::class.java).any { it.nameAsString == name } ||
            method.findAll(TypePatternExpr::class.java).any { it.nameAsString == name }) return false
        val executes = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (executes.nameAsString != "executes" || executes.arguments.singleOrNull() !== lambda ||
            executes.typeArguments.isPresent) return false
        val factory = executes.scope.orElse(null) as? MethodCallExpr ?: return false
        val owner = factory.scope.orElse(null) as? NameExpr ?: return false
        val arity = when (factory.nameAsString) {
            "literal" -> 1
            "argument" -> 2
            else -> return false
        }
        return owner.nameAsString == "Commands" && factory.typeArguments.isEmpty &&
            factory.arguments.size == arity && factory.getArgument(0).isStringLiteralExpr
    }

    private fun contextSource(call: MethodCallExpr, method: MethodDeclaration): Boolean {
        if (call.nameAsString != "getSource" || call.arguments.isNotEmpty() || call.typeArguments.isPresent) return false
        val receiver = call.scope.orElse(null) as? NameExpr ?: return false
        val unit = method.findCompilationUnit().orElse(null) ?: return false
        if (unit.imports.count { it.nameAsString == CONTEXT } == 1 &&
            parameter(method, receiver.nameAsString, "CommandContext<CommandSourceStack>")) return true
        return inferredContext(method, call, receiver.nameAsString)
    }

    private fun localStack(name: String, method: MethodDeclaration, call: MethodCallExpr): Boolean {
        if (method.findAll(Parameter::class.java).any { it.nameAsString == name } ||
            method.findAll(TypePatternExpr::class.java).any { it.nameAsString == name }) return false
        val v = method.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == name } ?: return false
        if (v.type.toString() != "CommandSourceStack") return false
        val init = v.initializer.orElse(null) as? MethodCallExpr ?: return false
        if (!contextSource(init, method)) return false
        val decl = v.parentNode.orElse(null) as? VariableDeclarationExpr ?: return false
        val stmt = decl.parentNode.orElse(null) as? ExpressionStmt ?: return false
        val block = stmt.parentNode.orElse(null) as? BlockStmt ?: return false
        val use = block.statements.indexOfFirst { it.isAncestorOf(call) }
        return decl.variables.size == 1 && block.statements.indexOfFirst { it === stmt } in 0 until use &&
            !assigned(method, name)
    }

    private fun plan(main: Path, file: Path, source: String, unit: CompilationUnit): List<Edit> {
        val calls = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "sendSuccess" }
        require(unit.findAll(MethodReferenceExpr::class.java).none { it.identifier == "sendSuccess" })
        if (calls.isEmpty()) return emptyList()
        require("\\u" !in source && '\u0000' !in source && ENTRY !in source)
        require(unit.imports.none { it.isStatic })
        val demand = unit.imports.filter { it.isAsterisk }.map { it.nameAsString }
        val stackImports = unit.imports.count { it.nameAsString == STACK }
        require(stackImports <= 1)
        require(unit.imports.none { it.nameAsString !in imports && it.name.identifier in protectedNames })
        val type = requireNotNull(unit.types.singleOrNull() as? ClassOrInterfaceDeclaration)
        require(type.isPublic && !type.isInterface && type.extendedTypes.isEmpty() && type.implementedTypes.isEmpty())
        if (demand.isNotEmpty()) {
            require(demand.all { it in argumentPackages } && demand.size == demand.distinct().size)
            require(stackImports == 1 && type.annotations.isEmpty() && type.typeParameters.isEmpty())
            val pkg = requireNotNull(unit.packageDeclaration.orElse(null)).nameAsString
            require(file == main.resolve(pkg.replace('.', '/')).resolve(type.nameAsString + ".java"))
        }
        require(unit.findAll(TypeDeclaration::class.java).size == 1 && type.nameAsString !in protectedNames)
        require(unit.findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent })
        require(unit.findAll(TypeParameter::class.java).none { it.nameAsString in protectedNames })
        require(unit.findAll(VariableDeclarator::class.java).none { it.nameAsString == "net" || it.nameAsString == "java" })
        val starts = listOf(0) + source.indices.filter { source[it] == '\n' }.map { it + 1 }
        fun offset(line: Int, column: Int) = requireNotNull(starts.getOrNull(line - 1)) + column - 1
        val edits = mutableListOf<Edit>()
        for (call in calls) {
            val parent = call.parentNode.orElse(null)
            require(parent is ExpressionStmt && parent.expression === call && call.arguments.size == 2 && call.typeArguments.isEmpty)
            val supplier = call.getArgument(0) as? LambdaExpr
            require(supplier != null && supplier.parameters.isEmpty())
            val method = requireNotNull(call.findAncestor(MethodDeclaration::class.java).orElse(null))
            require(method.parentNode.orElse(null) === type && method.isStatic && method.typeParameters.isEmpty())
            val receiver = requireNotNull(call.scope.orElse(null))
            // A fully qualified parameter identifies its owner without a simple import.
            // Keep every context/local inference behind the original direct import gate.
            val simple = receiver is NameExpr && stackImports == 1 &&
                parameter(method, receiver.nameAsString, "CommandSourceStack")
            if (demand.isNotEmpty()) {
                // Argument packages never establish ownership. Keep the
                // direct import and the parameter declaration as witnesses;
                // no builder inference or admin route is opened by a star.
                require(simple)
                require((call.getArgument(1) as? BooleanLiteralExpr)?.value == false)
            } else if (!simple && (receiver !is NameExpr || !parameter(method, receiver.nameAsString, STACK))) {
                require(stackImports == 1)
                require(when (receiver) {
                    is NameExpr -> localStack(receiver.nameAsString, method, call)
                    is MethodCallExpr -> contextSource(receiver, method)
                    else -> false
                })
            }

            val pos = requireNotNull(call.range.orElse(null)).begin
            val name = requireNotNull(call.name.range.orElse(null)).begin
            val start = offset(pos.line, pos.column)
            val dot = offset(name.line, name.column) - 1
            val member = ".sendSuccess("
            require(start in 0 until dot && source.startsWith(member, dot))
            val before = source.substring(start, dot + member.length)
            val after = "$ENTRY(${source.substring(start, dot)}, "
            edits += Edit(start, Change(file, pos.line, "Retain lazy native command feedback", before, after, Confidence.HIGH, CALL))
        }
        val end = requireNotNull(type.range.orElse(null)).end
        val at = offset(end.line, end.column)
        require(source.getOrNull(at) == '}')
        val code = if ("\r\n" in source) bridge.replace("\n", "\r\n") else bridge
        edits += Edit(at, Change(file, end.line, "Bind command source and admin delivery", "", code, Confidence.HIGH, BRIDGE))
        return edits
    }

    private fun run(root: Path, write: Boolean): PassResult {
        val files = Forge1192JavaSources.readSources(root)
        val candidates = files.filterValues { STACK in it && "sendSuccess" in it }
        if (candidates.isEmpty()) return PassResult(name, emptyList())
        var current = candidates.keys.first()
        fun held(reason: String) = PassResult(name, emptyList(), refusals = listOf(RuleRefusal(CALL, current, 1, reason)))
        // A nested project's Java files can shadow an SDK owner or a dispatch
        // slot. Include them as witnesses, never as more rewrite targets.
        val conventional = Forge1192JavaSources.snapshotWithPeers(root)
        val nested = if (conventional == null) Forge1192JavaSources.coordinateWitness(root) else null
        val graph = conventional ?: nested?.java
            ?: return held("Command feedback requires a stable, unlinked Java source-set graph")
        if (graph.filterKeys { it.startsWith(root.resolve("src/main/java")) } != files)
            return held("The Java subject changed before inspection")
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setTabSize(1).setPreprocessUnicodeEscapes(true))
        val plans = linkedMapOf<Path, List<Edit>>()
        val units = mutableMapOf<Path, CompilationUnit>()
        fun parse(path: Path): CompilationUnit = units.getOrPut(path) {
            val result = parser.parse(graph.getValue(path))
            require(result.isSuccessful && result.result.isPresent)
            result.result.get()
        }
        try {
            for ((file, text) in candidates) {
                current = file
                val edits = plan(root.resolve("src/main/java"), file, text, parse(file))
                if (edits.isNotEmpty()) plans[file] = edits
            }
            if (plans.isEmpty()) return PassResult(name, emptyList())
            val argumentScope = plans.keys.any { file -> parse(file).imports.any { it.isAsterisk } }
            if (argumentScope) require(conventional != null)
            val checked = if (argumentScope) argumentOwners else owners
            Forge1192NativeOwnerCensus.conflict(root, checked, closedJavaTree = false)?.let { return held(it) }
            for ((file, text) in graph) {
                if ("CommandSourceStack" !in text && "\\u" !in text && virtualSlots.keys.none { it in text }) continue
                current = file
                val unit = parse(file)
                // A project subclass can hide a native dispatch slot behind
                // a non-project intermediate superclass. Do not infer from
                // the spelling of that unresolved intermediate owner.
                fun overrides(method: MethodDeclaration): Boolean =
                    !method.isStatic && virtualSlots[method.nameAsString] == method.parameters.size
                require(unit.findAll(ClassOrInterfaceDeclaration::class.java).none { type ->
                    type.extendedTypes.any { it.nameAsString == "CommandSourceStack" } ||
                        type.extendedTypes.isNotEmpty() && type.methods.any(::overrides)
                })
                require(unit.findAll(ObjectCreationExpr::class.java).none { expr ->
                    val members = expr.anonymousClassBody.orElse(null)
                    members != null && (expr.type.nameAsString == "CommandSourceStack" ||
                        members.filterIsInstance<MethodDeclaration>().any(::overrides))
                })
            }
        } catch (_: IllegalArgumentException) {
            return held("Cannot establish the native command stack, static owner and supplier invocation")
        }
        val output = plans.mapValues { (path, edits) ->
            val code = StringBuilder(files.getValue(path))
            for ((start, change) in edits.sortedByDescending { it.at }) {
                code.replace(start, start + change.before.length, change.after)
            }
            code.toString()
        }
        if (write) {
            val published = if (nested != null) Forge1192JavaSources.publishCoordinates(root, nested, output)
                else Forge1192JavaSources.publishMainWithPeers(root, graph, output)
            if (!published) return held("Command source graph changed before publication")
        }
        return PassResult(name, plans.values.flatten().map { it.change })
    }
}
