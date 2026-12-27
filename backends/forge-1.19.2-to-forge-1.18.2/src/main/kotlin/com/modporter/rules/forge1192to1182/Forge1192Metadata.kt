package com.modporter.rules.forge1192to1182

import com.modporter.core.pipeline.ProjectRefusal
import org.tomlj.Toml
import org.tomlj.TomlArray
import org.tomlj.TomlTable

/** Only TOML-owned string spans are edited. Preserve comments, quoting, ordering and other tables. */
internal object Forge1192Metadata {
    private const val TARGET_MC = Forge1192ToForge1182GradleBuildPass.TARGET_MC_VERSION
    private val placeholder = Regex("""\$\{([A-Za-z0-9_.-]+)\}""")
    private val number = Regex("""\d+(?:\.\d+)*""")
    private fun reject(reason: String): Nothing = throw ProjectRefusal("mods.toml: $reason")

    private fun resolve(value: String, properties: String): String {
        val resolved = placeholder.replace(value) { match ->
            val key = Regex.escape(match.groupValues[1])
            val values = Regex("""(?m)^[ \t]*$key[ \t]*=[ \t]*([^\r\n]*)""")
                .findAll(properties).map { it.groupValues[1].trim() }.distinct().toList()
            values.singleOrNull()?.takeIf { it.isNotEmpty() }
                ?: reject("missing or conflicting version property")
        }
        if ('$' in resolved) reject("unresolved version placeholder")
        return resolved.trim()
    }

    private fun compare(left: String, right: String): Int {
        if (!number.matches(left) || !number.matches(right)) reject("unsupported numeric version")
        val a = left.split('.').map { it.toBigInteger() }
        val b = right.split('.').map { it.toBigInteger() }
        for (i in 0 until maxOf(a.size, b.size)) {
            val delta = (a.getOrNull(i) ?: java.math.BigInteger.ZERO).compareTo(b.getOrNull(i) ?: java.math.BigInteger.ZERO)
            if (delta != 0) return delta
        }
        return 0
    }

    fun accepts(raw: String, version: String, properties: String = ""): Boolean {
        val value = resolve(raw, properties)
        if (value == "*") return true
        if (number.matches(value)) return compare(value, version) == 0
        if (value.length < 3 || value.first() !in "[(" || value.last() !in "])") return false
        val parts = value.substring(1, value.lastIndex).split(',').map { it.trim() }
        if (parts.size == 1) return value.first() == '[' && value.last() == ']' &&
            number.matches(parts[0]) && compare(parts[0], version) == 0
        if (parts.size != 2 || parts.all { it.isEmpty() }) return false
        val (low, high) = parts
        val lower = if (low.isEmpty()) value.first() == '(' else compare(version, low).let {
            it > 0 || (it == 0 && value.first() == '[')
        }
        val upper = if (high.isEmpty()) value.last() == ')' else compare(version, high).let {
            it < 0 || (it == 0 && value.last() == ']')
        }
        return lower && upper
    }

    fun process(source: String, properties: String, migrate: Boolean,
                sdk: Forge1192BackportSdkContext = Forge1192BackportSdkContext()): String {
        val parsed = Toml.parse(source)
        if (parsed.hasErrors()) reject("invalid or ambiguous TOML tables")
        val lines = listOf(0) + source.indices.filter { source[it] == '\n' }.map { it + 1 }
        val edits = mutableMapOf<IntRange, String>()
        fun check(table: TomlTable, key: String, minecraft: Boolean) {
            val value = table.get(key) as? String ?: reject("missing or non-string $key")
            val target = if (minecraft) TARGET_MC else sdk.targetForge
            if (!migrate) {
                if (!accepts(value, target, properties)) reject("$key excludes $target")
                return
            }
            val from = if (minecraft) "1.19.2" else sdk.sourceForge
            if (!accepts(value, from, properties)) reject("$key excludes source $from")
            if (accepts(value, target, properties)) return
            val position = table.inputPositionOf(key) ?: reject("missing $key position")
            val start = lines[position.line() - 1]
            val line = source.substring(start, source.indexOf('\n', start).let { if (it < 0) source.length else it })
            val assignment = Regex("""^[ \t]*(?:$key|"$key"|'$key')[ \t]*=[ \t]*(["'])([^"'\r\n]*)\1[ \t]*(?:#.*)?\r?$""")
                .matchEntire(line) ?: reject("unsupported $key assignment")
            val token = requireNotNull(assignment.groups[2])
            if (token.value != value) reject("escaped $key value requires explicit review")
            edits[(start + token.range.first)..(start + token.range.last)] =
                if (minecraft) "[1.18.2,1.19)" else "[40,)"
        }
        if (parsed.contains("loaderVersion") || !migrate) check(parsed, "loaderVersion", false)
        val dependencies = parsed.get("dependencies")
        if (dependencies != null) {
            val owners = dependencies as? TomlTable ?: reject("invalid dependencies table")
            for (owner in owners.keySet()) {
                val rows = owners.get(listOf(owner)) as? TomlArray ?: reject("expected dependency array")
                for (i in 0 until rows.size()) {
                    val row = rows.get(i) as? TomlTable ?: reject("expected dependency table")
                    val id = row.get("modId") as? String ?: reject("missing dependency modId")
                    when (resolve(id, properties)) {
                        "minecraft" -> check(row, "versionRange", true)
                        "forge" -> check(row, "versionRange", false)
                    }
                }
            }
        }
        return edits.entries.sortedByDescending { it.key.first }.fold(source) { text, (range, value) ->
            text.replaceRange(range, value)
        }
    }
}
