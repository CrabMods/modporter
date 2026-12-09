package com.modporter.resources

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Edits the credits string of each mod descriptor while retaining its TOML layout. */
class ModMetadataCredit(toolName: String = "ModPorter", toolUrl: String = "https://github.com/CrabMods/modporter") {
    private val credit = "Ported with $toolName: $toolUrl"
    private val basicCredit = credit.replace("\\", "\\\\").replace("\"", "\\\"")

    fun files(project: Path): List<Path> {
        val sources = project.resolve("src")
        if (!Files.isDirectory(sources, NOFOLLOW_LINKS)) return emptyList()
        return Files.list(sources).use { stream -> stream.filter { Files.isDirectory(it, NOFOLLOW_LINKS) }.sorted().toList() }
            .flatMap { sourceSet -> listOf("resources", "templates").flatMap { kind ->
                val meta = sourceSet.resolve("$kind/META-INF")
                if (!Files.isDirectory(meta, NOFOLLOW_LINKS) || !Files.isDirectory(meta.parent, NOFOLLOW_LINKS)) emptyList()
                else listOf("neoforge.mods.toml", "mods.toml").map(meta::resolve).filter { Files.isRegularFile(it, NOFOLLOW_LINKS) }
            } }
    }

    fun update(content: String, add: Boolean): String {
        // Mask TOML strings and comments so text inside descriptions cannot become a table or field.
        val literals = tokens.findAll(content).toList()
        val code = StringBuilder(content)
        for (token in literals) {
            for (i in token.range) if (code[i] != '\n' && code[i] != '\r') code.setCharAt(i, ' ')
        }
        val tables = table.findAll(code).toList()
        val edits = mutableListOf<Pair<IntRange, String>>()
        for ((index, header) in tables.withIndex()) {
            val headerEnd = content.indexOf('\n', header.range.first).takeUnless { it < 0 } ?: content.length
            if (!modsTable.matches(content.substring(header.range.first, headerEnd).trimEnd('\r'))) continue
            val blockEnd = tables.getOrNull(index + 1)?.range?.first ?: content.length
            val key = creditField.findAll(content, headerEnd).takeWhile { it.range.first < blockEnd }
                .firstOrNull { code[it.range.last] == '=' }
            if (key == null) {
                if (!add) continue
                val newline = if (headerEnd > 0 && content[headerEnd - 1] == '\r') "\r\n" else "\n"
                val insertion = if (headerEnd == content.length) headerEnd else headerEnd + 1
                val line = "credits=\"$basicCredit\"$newline"
                edits += (insertion until insertion) to (if (headerEnd == content.length) newline + line else line)
                continue
            }
            val start = key.range.last + 1
            val token = literals.firstOrNull {
                it.range.first in start until blockEnd && content.substring(start, it.range.first).all { c -> c == ' ' || c == '\t' }
            }
                ?: continue
            val text = token.value
            if (!text.startsWith('"') && !text.startsWith('\'')) continue
            val quoteLength = if (text.startsWith("\"\"\"") || text.startsWith("'''")) 3 else 1
            val value = text.substring(quoteLength, text.length - quoteLength)
            val entry = if (text.startsWith('"')) basicCredit else credit
            val marker = Regex("(^\\s*|; )${Regex.escape(entry)}(?=; |\\s*$)")
            val match = marker.find(value)
            if (add) {
                if (match != null) continue
                val separator = if (value.isBlank()) "" else "; "
                val pos = token.range.last + 1 - quoteLength
                edits += (pos until pos) to (separator + entry)
            } else if (match != null) {
                val remainder = value.substring(match.range.last + 1)
                val after = if (match.range.first == 0) remainder.removePrefix("; ")
                    else value.substring(0, match.range.first) + remainder
                val endOfLine = content.indexOf('\n', token.range.last + 1).takeUnless { it < 0 } ?: content.length
                if (after.isEmpty() && content.substring(token.range.last + 1, endOfLine).isBlank()) {
                    edits += (key.range.first until (endOfLine + 1).coerceAtMost(content.length)) to ""
                } else {
                    val valueStart = token.range.first + quoteLength
                    edits += (valueStart until valueStart + value.length) to after
                }
            }
        }
        return edits.asReversed().fold(content) { result, (range, replacement) ->
            result.replaceRange(range.first, range.last + 1, replacement)
        }
    }

    private companion object {
        private val tokens = Regex(
            "\"\"\"(?:\\\\[\\s\\S]|[^\\\\\"]|\"(?!\"\"))*+\"\"\"\"{0,2}|" +
                "'''(?:[^']|'(?!''))*+''''{0,2}|" +
                "\"(?:\\\\[^\\r\\n]|[^\\\\\"\\r\\n])*+\"|'[^'\\r\\n]*'|#[^\\r\\n]*"
        )
        private val table = Regex("""(?m)^[ \t]*\[{1,2}[A-Za-z0-9_.\- \t]+\]{1,2}[ \t]*(?=\r?$)""")
        private val modsTable = Regex("""[ \t]*\[\[[ \t]*(?:mods|"mods"|'mods')[ \t]*]][ \t]*(?:#.*)?""")
        private val creditField = Regex("""(?m)^[ \t]*(?:credits|"credits"|'credits')[ \t]*=""")
    }
}

class ModMetadataCreditPass(
    private val add: Boolean,
    toolName: String = "ModPorter",
    toolUrl: String = "https://github.com/CrabMods/modporter"
) : Pass {
    private val credit = ModMetadataCredit(toolName, toolUrl)

    override val name = "ModPorter metadata credit"
    override val order = 4
    override fun analyze(projectDir: Path) = process(projectDir, write = false)
    override fun apply(projectDir: Path) = process(projectDir, write = true)

    private fun process(project: Path, write: Boolean): PassResult {
        val changes = credit.files(project).mapNotNull { file ->
            val before = file.readText()
            val after = credit.update(before, add)
            if (after == before) return@mapNotNull null
            if (write) file.writeText(after)
            Change(file, 1, if (add) "Add ModPorter credit" else "Remove ModPorter credit",
                before, after, Confidence.HIGH, "res-tool-credit")
        }
        return PassResult(name, changes)
    }
}
