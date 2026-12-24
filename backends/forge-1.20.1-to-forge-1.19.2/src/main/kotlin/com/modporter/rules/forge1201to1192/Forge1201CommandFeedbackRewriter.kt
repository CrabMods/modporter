package com.modporter.rules.forge1201to1192

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/**
 * Rewrites Forge 1.20.1 `CommandSourceStack.sendSuccess(Supplier<Component>, boolean)` to a
 * private static helper `modporter$sendSuccess` that preserves lazy evaluation of the message
 * supplier and exact sender identity exclusions without reflection or AccessTransformers.
 *
 * Mirrors Forge 1.20.1 evaluation order:
 *   1. Check `deliver = source.acceptsSuccess()` and `inform = broadcast && source.shouldInformAdmins()`.
 *   2. Return early if `!deliver && !inform`.
 *   3. Probe `stack.withSource(CommandSource.NULL).withSuppressedOutput() == probe` (silent check).
 *      Return early if silent.
 *   4. Only NOW evaluate `message.get()`.
 *   5. Deliver to `source` if `deliver`; inform ops and server (excluding sender identity) if `inform`.
 */
internal object Forge1201CommandFeedbackRewriter {
    const val RULE_CALL = "forge1201-1192.lazy-command-feedback"
    const val RULE_BRIDGE = "forge1201-1192.lazy-command-owner"
    private const val STACK = "net.minecraft.commands.CommandSourceStack"
    private const val CONTEXT = "com.mojang.brigadier.context.CommandContext"
    private const val COMMANDS = "net.minecraft.commands.Commands"
    internal const val ENTRY = "modporter\$sendSuccess"
    private val imports = setOf(STACK, CONTEXT)
    private val protectedNames = setOf("CommandSourceStack", "CommandContext", "net", "java")
    private val virtualSlots = mapOf("sendSuccess" to 2, "withSource" to 1, "withSuppressedOutput" to 0, "getServer" to 0)

    private val BRIDGE_SOURCE = """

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

        // Keep the real sender identity for both exclusions so sender is never notified twice.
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

    data class RewriteOutcome(
        val updatedSource: String? = null,
        val changes: List<Change> = emptyList(),
        val refusals: List<RuleRefusal> = emptyList(),
    )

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

    fun hasCommandSourceStackOverride(units: List<CompilationUnit>): Boolean = units.any { unit ->
        unit.findAll(ClassOrInterfaceDeclaration::class.java).any { type ->
            type.extendedTypes.any { it.nameAsString == "CommandSourceStack" } ||
                (type.extendedTypes.isNotEmpty() && type.methods.any { m ->
                    !m.isStatic && virtualSlots[m.nameAsString] == m.parameters.size
                })
        } || unit.findAll(ObjectCreationExpr::class.java).any { expr ->
            val members = expr.anonymousClassBody.orElse(null)
            members != null && (expr.type.nameAsString == "CommandSourceStack" ||
                members.filterIsInstance<MethodDeclaration>().any { m ->
                    !m.isStatic && virtualSlots[m.nameAsString] == m.parameters.size
                })
        }
    }

    fun rewrite(file: Path, source: String, unit: CompilationUnit, allUnitsHaveShadow: Boolean): RewriteOutcome {
        val calls = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "sendSuccess" }
        val refs = unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == "sendSuccess" }
        if (calls.isEmpty() && refs.isEmpty()) return RewriteOutcome()
        if (refs.isNotEmpty()) {
            return RewriteOutcome(refusals = listOf(RuleRefusal(RULE_CALL, file, refs.first().begin.map { it.line }.orElse(1),
                "Method reference to sendSuccess cannot be safely lowered without changing lazy evaluation")))
        }
        val stackImports = unit.imports.count { it.nameAsString == STACK }
        if (stackImports == 0 && calls.none { c ->
                val r = c.scope.orElse(null) as? NameExpr
                val m = c.findAncestor(MethodDeclaration::class.java).orElse(null)
                r != null && m != null && parameter(m, r.nameAsString, STACK)
            }) {
            return RewriteOutcome()
        }
        if (allUnitsHaveShadow) {
            return RewriteOutcome(refusals = listOf(RuleRefusal(RULE_CALL, file, 1,
                "Project defines a CommandSourceStack subclass or overrides a sendSuccess probe slot")))
        }
        if (ENTRY in source || stackImports > 1 || unit.imports.any { it.nameAsString !in imports && it.name.identifier in protectedNames }) {
            return RewriteOutcome(refusals = listOf(RuleRefusal(RULE_CALL, file, 1,
                "Ambiguous or shadowed CommandSourceStack/CommandContext import")))
        }
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration
            ?: return RewriteOutcome(refusals = listOf(RuleRefusal(RULE_CALL, file, 1,
                "sendSuccess lazy helper requires a single top-level class")))
        if (type.isInterface || type.nameAsString in protectedNames) {
            return RewriteOutcome(refusals = listOf(RuleRefusal(RULE_CALL, file, 1,
                "Cannot insert lazy sendSuccess helper into interface or protected type")))
        }

        val starts = listOf(0) + source.indices.filter { source[it] == '\n' }.map { it + 1 }
        fun offset(line: Int, column: Int): Int? = starts.getOrNull(line - 1)?.plus(column - 1)
        data class SpanEdit(val at: Int, val beforeLen: Int, val after: String, val change: Change)
        val edits = mutableListOf<SpanEdit>()

        for (call in calls) {
            if (call.arguments.size != 2 || call.typeArguments.isPresent) {
                return RewriteOutcome(refusals = listOf(RuleRefusal(RULE_CALL, file, call.begin.map { it.line }.orElse(1),
                    "Unsupported sendSuccess arity or type arguments")))
            }
            val method = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                ?: return RewriteOutcome(refusals = listOf(RuleRefusal(RULE_CALL, file, call.begin.map { it.line }.orElse(1),
                    "sendSuccess outside method declaration")))
            val receiver = call.scope.orElse(null)
                ?: return RewriteOutcome(refusals = listOf(RuleRefusal(RULE_CALL, file, call.begin.map { it.line }.orElse(1),
                    "sendSuccess without explicit receiver")))
            val verified = (receiver is NameExpr && stackImports == 1 && parameter(method, receiver.nameAsString, "CommandSourceStack")) ||
                (receiver is NameExpr && parameter(method, receiver.nameAsString, STACK)) ||
                (stackImports == 1 && when (receiver) {
                    is NameExpr -> localStack(receiver.nameAsString, method, call)
                    is MethodCallExpr -> contextSource(receiver, method)
                    else -> false
                })
            if (!verified) {
                return RewriteOutcome(refusals = listOf(RuleRefusal(RULE_CALL, file, call.begin.map { it.line }.orElse(1),
                    "Cannot prove native CommandSourceStack ownership for sendSuccess receiver '$receiver'")))
            }
            val pos = call.range.orElse(null)?.begin ?: return RewriteOutcome()
            val namePos = call.name.range.orElse(null)?.begin ?: return RewriteOutcome()
            val start = offset(pos.line, pos.column) ?: return RewriteOutcome()
            val dot = (offset(namePos.line, namePos.column) ?: return RewriteOutcome()) - 1
            val member = ".sendSuccess("
            if (start !in 0 until dot || !source.startsWith(member, dot)) {
                return RewriteOutcome(refusals = listOf(RuleRefusal(RULE_CALL, file, pos.line,
                    "Cannot locate exact .sendSuccess( span")))
            }
            val before = source.substring(start, dot + member.length)
            val after = "$ENTRY(${source.substring(start, dot)}, "
            edits += SpanEdit(start, before.length, after, Change(file, pos.line,
                "Retain lazy native CommandSourceStack.sendSuccess evaluation", before, after, Confidence.HIGH, RULE_CALL))
        }

        val end = type.range.orElse(null)?.end ?: return RewriteOutcome()
        val at = offset(end.line, end.column) ?: return RewriteOutcome()
        if (source.getOrNull(at) != '}') return RewriteOutcome()
        val bridgeCode = if ("\r\n" in source) BRIDGE_SOURCE.replace("\n", "\r\n") else BRIDGE_SOURCE
        edits += SpanEdit(at, 0, bridgeCode, Change(file, end.line,
            "Bind lazy native command source and admin delivery helper", "", bridgeCode, Confidence.HIGH, RULE_BRIDGE))

        val out = StringBuilder(source)
        for (edit in edits.sortedByDescending { it.at }) {
            out.replace(edit.at, edit.at + edit.beforeLen, edit.after)
        }
        return RewriteOutcome(updatedSource = out.toString(), changes = edits.map { it.change })
    }
}
