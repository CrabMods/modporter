package com.modporter.rules.neoforge2612to262

import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/** Read the complete dependency table before binding either key. Only literal values are edited. */
internal object Neo262DependencyRanges {
    const val REFUSAL = "neo262-refuse-dependency-range"

    private val table = Regex("""\[\[\s*dependencies\s*\.\s*(?:[A-Za-z0-9_-]+|\x24\{[\w.]+})\s*]]""")
    private val dependencyHeader = Regex("""^\[\[\s*["']?dependencies\b""")
    private val keys = setOf("modId", "versionRange", "type")
    private val platforms = setOf("minecraft", "neoforge")
    private val literal = Regex("""(["'])([^"'\\]*)\1""")
    private val token = Regex("""#.*|'{3}|"{3}|'[^']*'|"(?:[^"\\]|\\.)*"""")
    private val sourceVersion = Regex("""(?<![\d.])26\.1(?!\d)""")
    private val minecraft = Regex("""\[\s*26\.1(?:\.[012])?\s*,\s*(?:\)|26\.2\)|26\.1\.2])""")
    private val neoForge = Regex("""\[\s*26\.1(?:\.[012](?:\.\d+(?:-(?:alpha|beta))?)?)?\s*,\s*\)""")
    private data class Field(val line: Int, val value: String?, val start: Int)

    fun migrate(
        path: Path,
        text: String,
        minecraftRange: String,
        loaderRange: String,
        refusals: MutableList<RuleRefusal>,
    ): String {
        if (!sourceVersion.containsMatchIn(text)) return text
        val lines = text.split('\n').toMutableList()
        val fields = mutableMapOf<String, MutableList<Field>>()
        var header = ""
        var multiline: String? = null

        fun reject(line: Int, reason: String) {
            refusals += RuleRefusal(REFUSAL, path, line + 1, reason)
        }

        fun finish() {
            val ranges = fields["versionRange"].orEmpty()
            val ids = fields["modId"].orEmpty()
            val types = fields["type"].orEmpty()
            val id = ids.singleOrNull()?.value
            if (id != null && id !in platforms && !id.contains('$')) return
            val candidate = ranges.firstOrNull {
                sourceVersion.containsMatchIn(it.value ?: lines[it.line].substringBefore('#'))
            } ?: return
            if (!table.matches(header) || id !in platforms || ranges.size != 1 ||
                types.isNotEmpty() && !types.singleOrNull()?.value.equals("required", ignoreCase = true)
            ) {
                reject(candidate.line, "Expected a single required platform dependency with unambiguous modId and versionRange.")
                return
            }
            val value = candidate.value
            val game = id == "minecraft"
            val exact = if (game) "[26.1.2]" else "[26.1.2.126]"
            val pattern = if (game) minecraft else neoForge
            if (value == null || value != exact && !pattern.matches(value)) {
                reject(candidate.line, "Unverified literal $id dependency range.")
                return
            }
            val line = lines[candidate.line]
            val target = if (game) minecraftRange else loaderRange
            lines[candidate.line] = line.replaceRange(candidate.start, candidate.start + value.length, target)
        }

        for ((index, line) in lines.withIndex()) {
            val code = line.removePrefix("\uFEFF").trim()
            // A description can contain complete TOML-looking examples, including table headers.
            val delimiter = multiline
            if (delimiter != null) {
                if (delimiter in line) {
                    if (line.substringAfter(delimiter).substringBefore('#').isNotBlank() ||
                        delimiter == "\"\"\"" && line.substringBefore(delimiter).endsWith('\\')
                    ) reject(index, "Ambiguous multiline TOML string terminator.")
                    multiline = null
                }
                continue
            }
            if (code.isEmpty() || code.startsWith('#')) continue
            if (code.startsWith('[')) {
                finish()
                fields.clear()
                header = code.substringBefore('#').trimEnd()
                continue
            }
            val triple = token.findAll(line).firstOrNull { it.value == "'''" || it.value == "\"\"\"" }
            if (triple != null && triple.value !in line.substring(triple.range.last + 1)) multiline = triple.value
            if (!dependencyHeader.containsMatchIn(header)) continue
            val equals = line.indexOf('=')
            if (equals < 0 || '#' in line.substring(0, equals)) continue
            val name = line.substring(0, equals).trim().removeSurrounding("\"").removeSurrounding("'")
            val raw = line.substring(equals + 1).trimStart()
            if ('\\' in name) reject(index, "Escaped dependency keys require manual review.")
            if (name !in keys) continue
            if (triple != null) reject(index, "Multiline dependency values require manual review.")
            val value = literal.matchEntire(raw.substringBefore('#').trimEnd())?.groupValues?.get(2)
            fields.getOrPut(name) { mutableListOf() }.add(Field(index, value, line.length - raw.length + 1))
        }
        if (multiline != null) reject(lines.lastIndex, "Unterminated multiline TOML string.")
        finish()
        return lines.joinToString("\n")
    }
}
