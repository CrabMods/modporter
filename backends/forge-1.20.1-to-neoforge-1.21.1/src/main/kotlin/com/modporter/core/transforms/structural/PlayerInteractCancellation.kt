package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.transforms.util.JavaSourceText

/**
 * NeoForge 1.21 moved `setCancellationResult` from `PlayerInteractEvent` down to the four
 * subevents that can be cancelled with a result. A handler written against the base event
 * dispatches on the concrete subevent instead of calling a method the base type no longer has.
 *
 * The same holds for `setCanceled`: the base event no longer is a cancellable event; only the
 * subevents that implement `ICancellableEvent` are. Forge 1.20.1 cancelled exactly those (its base
 * setCanceled refused a non-cancelable event), so a base-typed call cancels through that interface.
 */
internal object PlayerInteractCancellation {
    private const val EVENT = "net.neoforged.neoforge.event.entity.player.PlayerInteractEvent"
    private const val CANCELLABLE = "net.neoforged.bus.api.ICancellableEvent"
    private val subevents = listOf("EntityInteractSpecific", "EntityInteract", "RightClickBlock", "RightClickItem")

    fun migrate(source: String): String {
        if (!source.contains("PlayerInteractEvent") ||
            !source.contains("setCancellationResult") && !source.contains("setCanceled") &&
            !source.contains("isCancelable")
        ) {
            return source
        }
        val masked = JavaSourceText.maskCommentsAndLiterals(source)
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
        val parsed = parser.parse(source)
        if (!parsed.isSuccessful) return source
        val unit = parsed.result.get()
        if (unit.findAll(TypeParameter::class.java).any { it.nameAsString == "PlayerInteractEvent" }) return source
        val typing = SourceValueTypes(StructuralRefactorPass(), source)
        val starts = buildList { add(0); source.forEachIndexed { i, c -> if (c == '\n') add(i + 1) } }
        fun range(node: Node): IntRange = node.range.get().let {
            (starts[it.begin.line - 1] + it.begin.column - 1)..(starts[it.end.line - 1] + it.end.column - 1)
        }
        val newline = if (source.contains("\r\n")) "\r\n" else "\n"
        fun fresh(prefix: String): String {
            var name = prefix
            while (Regex("""\b${Regex.escape(name)}\b""").containsMatchIn(masked)) name += "_"
            return name
        }
        val edits = mutableListOf<Pair<IntRange, String>>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in setOf("isCancelable", "setCanceled", "setCancellationResult")) continue
            val event = (call.scope.orElse(null) as? NameExpr)?.nameAsString ?: continue
            if (typing.typeOf(event, range(call).first) != EVENT) continue
            if (call.nameAsString == "isCancelable") {
                if (call.arguments.isEmpty()) {
                    // A null receiver used to throw. A bare instanceof would silently return false.
                    edits += range(call) to "(java.util.Objects.requireNonNull($event) instanceof $CANCELLABLE)"
                }
                continue
            }
            val statement = call.parentNode.orElse(null) as? ExpressionStmt ?: continue
            val argument = call.arguments.singleOrNull() ?: continue
            val value = source.substring(range(argument))
            val indent = source.substring(starts[statement.begin.get().line - 1], range(statement).first)
                .takeWhile { it == ' ' || it == '\t' }
            // Java captures the receiver before evaluating (and possibly unboxing) the
            // argument, but checks for null only afterwards. The argument can even
            // reassign the original receiver. Keep both values local to this statement.
            val receiver = fresh("modporterEvent")
            val valueName = fresh("modporterValue")
            val result = call.nameAsString == "setCancellationResult"
            val valueType = if (result) "net.minecraft.world.InteractionResult" else "boolean"
            val inner = "$indent    "
            val dispatch = if (result) {
                val local = fresh(if (event == "e") "sub" else "e")
                val type = if (typing.isTypeName("PlayerInteractEvent", EVENT)) "PlayerInteractEvent" else EVENT
                val cases = subevents.joinToString(newline) {
                    "$inner    case $type.$it $local -> $local.setCancellationResult($valueName);"
                }
                // A switch without a null label throws on null. Other interactions
                // do not consume a result, but have already evaluated the argument.
                "switch ($receiver) {$newline$cases$newline$inner    default -> {}$newline$inner}"
            } else {
                val local = fresh("modporterCancellable")
                "if (!(java.util.Objects.requireNonNull($receiver) instanceof $CANCELLABLE $local)) {$newline" +
                    "$inner    throw new java.lang.UnsupportedOperationException(" +
                    "\"Attempted to call Event#setCanceled() on a non-cancelable event of type: \" + " +
                    "$receiver.getClass().getCanonicalName());$newline$inner}$newline" +
                    "$inner$local.setCanceled($valueName);"
            }
            val replacement = "{$newline$inner" + "final var $receiver = $event;$newline$inner" +
                "final $valueType $valueName = $value;$newline$inner$dispatch$newline$indent}"
            edits += range(statement) to replacement
        }
        val ordered = edits.sortedBy { it.first.first }
        require(ordered.zipWithNext().none { (a, b) -> a.first.last >= b.first.first }) {
            "Overlapping PlayerInteractEvent cancellation operations"
        }
        return ordered.asReversed().fold(source) { text, (span, replacement) -> text.replaceRange(span, replacement) }
    }
}
