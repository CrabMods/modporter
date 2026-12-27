package com.modporter.rules.fabric1192to1182

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/** Supported Fabric predicate subset. Unknown syntax is never treated as a match, even in an OR. */
internal object Fabric1192Predicates {
    private val version = Regex("""(\d+(?:\.\d+)*)(?:\+[A-Za-z0-9.-]+)?""")
    private val term = Regex("""(>=|<=|>|<|=|~|\^)?(.+)""")

    private fun components(text: String): List<Int>? {
        val core = version.matchEntire(text)?.groupValues?.get(1) ?: return null
        return core.split('.').map { it.toIntOrNull() ?: return null }
    }

    private fun matchesTerm(actual: String, condition: String): Boolean? {
        if (condition == "*") return true
        val match = term.matchEntire(condition) ?: return null
        val (op, raw) = match.destructured
        val lhs = components(actual) ?: return null
        val wildcard = raw.substringAfterLast('.') in setOf("x", "X", "*")
        val rhs = components(if (wildcard) raw.substringBeforeLast('.') else raw) ?: return null
        fun samePrefix(length: Int) = (0 until length).all { lhs.getOrNull(it) == rhs.getOrNull(it) }
        if (wildcard) {
            if (op !in setOf("", "=") || rhs.size !in 1..2) return null
            return samePrefix(rhs.size)
        }
        val comparison = (0 until maxOf(lhs.size, rhs.size)).firstNotNullOfOrNull {
            (lhs.getOrElse(it) { 0 }).compareTo(rhs.getOrElse(it) { 0 }).takeIf { c -> c != 0 }
        } ?: 0
        return when (op) {
            "", "=" -> comparison == 0
            ">" -> comparison > 0
            "<" -> comparison < 0
            ">=" -> comparison >= 0
            "<=" -> comparison <= 0
            "~" -> comparison >= 0 && samePrefix(2)
            "^" -> comparison >= 0 && samePrefix(1)
            else -> null
        }
    }

    fun accepts(predicate: JsonElement, actual: String): Boolean {
        val branches = if (predicate is JsonArray) predicate.toList() else listOf(predicate)
        return branches.map { branch ->
            val expression = (branch as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim() ?: return false
            expression.split(Regex("""\s+""")).map { matchesTerm(actual, it) ?: return false }.all { it }
        }.any { it }
    }

    /** Retarget only the reviewed, single-release input forms. Preserve compatible wider ranges. */
    fun minecraft(predicate: JsonElement): JsonElement? {
        if (!accepts(predicate, "1.19.2")) return null
        if (accepts(predicate, "1.18.2")) return predicate
        val sourcePin = if (predicate is JsonArray) predicate.singleOrNull() else predicate
        val pin = (sourcePin as? JsonPrimitive)?.content
        if (pin == null || pin !in setOf("1.19.2", "=1.19.2", "~1.19.2")) return null
        return JsonPrimitive(pin.removeSuffix("1.19.2") + "1.18.2")
    }
}
