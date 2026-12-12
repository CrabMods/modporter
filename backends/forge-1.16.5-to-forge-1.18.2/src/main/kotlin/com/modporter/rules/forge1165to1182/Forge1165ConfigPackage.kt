package com.modporter.rules.forge1165to1182

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/**
 * A single literal JavaFML descriptor and string-only translations for its owner.
 * Restrict the grammar rather than interpolating, rewriting, or loading TOML.
 * No generated roots, dependency tables, entry points, ATs or coremods are implied.
 */
internal data class Forge1165ConfigPackage(
    val owner: String, val pack: Path, val text: String, val formatAt: Int, val evidence: Map<Path, String>,
) {
    val original get() = text[formatAt] == '6'
    private val next get() = text.replaceRange(formatAt, formatAt + 1, "8")

    fun preview(name: String): PassResult {
        if (!original) return PassResult(name, emptyList())
        val change = Change(pack, text.take(formatAt).count { it == '\n' } + 1,
            "Update the pack version for a bound JavaFML language package", text, next, Confidence.HIGH, rule)
        return PassResult(name, listOf(change))
    }

    /** Metadata and resource membership are also checked at the joint writer boundary. */
    fun verify(installed: Boolean) {
        val current = Forge1165TranslatableConstructorPass.readNativeInput(pack, limit)
        require(current == if (installed) next else text) { "Package metadata drift" }
        for ((file, hash) in evidence) {
            require(digest(Forge1165TranslatableConstructorPass.readNativeInput(file, limit)) == hash) {
                "Package descriptor or language data changed"
            }
        }
    }

    companion object {
        const val profile = "forge-native-java-config-package-v1"
        const val rule = "forge-bound-language-pack-format"
        private const val limit = 1_048_576
        private val language = Regex("[a-z0-9_]+[.]json")
        private val loader = Regex("\\[([1-9][0-9]?),([1-9][0-9]?)?\\)")
        private val identifier = Regex("[a-z][a-z0-9_]{1,63}")
        private val release = Regex("[0-9]+(?:[.][0-9]+){1,3}(?:[-+][a-zA-Z0-9._-]+)?")
        private val rootKeys = setOf("modLoader", "loaderVersion", "license", "issueTrackerURL")
        private val modKeys = setOf("modId", "version", "displayName", "authors", "credits", "description")
        private fun digest(text: String) =
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))

        fun stage(from: Int?, to: Int?) = object : Pass {
            override val name = "JavaFML descriptor and language inventory"
            override val order = 1
            override fun analyze(projectDir: Path) = try {
                require(from == 6 && to == 8)
                read(projectDir.toAbsolutePath().normalize()).preview(name)
            } catch (_: Exception) {
                PassResult(name, emptyList(), skipped = listOf("Expected one compatible JavaFML descriptor and owner translations"))
            }
            override fun apply(projectDir: Path) =
                PassResult(name, emptyList(), errors = listOf("Language changes require joint JavaFML ownership"))
        }

        fun read(project: Path): Forge1165ConfigPackage {
            val root = project.resolve("src/main/resources")
            val generated = project.resolve("src/generated")
            require(root.toRealPath() == root && !Files.isSymbolicLink(generated) &&
                !Files.exists(generated.resolve("resources"), NOFOLLOW_LINKS)) { "Unexpected generated resources" }
            val pack = root.resolve("pack.mcmeta")
            val manifest = root.resolve("META-INF/mods.toml")
            val literal = Forge1165TranslatableConstructorPass.readNativeInput(manifest, 65_536)
            val id = descriptor(literal)
            val text = Forge1165TranslatableConstructorPass.readNativeInput(pack, limit)
            val at = Strings(text).pack()
            val expected = linkedMapOf(manifest to digest(literal))
            var total = 0L
            Files.walk(root).use { paths ->
                for (file in paths) {
                    if (Files.isDirectory(file, NOFOLLOW_LINKS) || file == pack || file == manifest) continue
                    require(Files.isRegularFile(file, NOFOLLOW_LINKS) && file.toRealPath() == file &&
                        file.parent == root.resolve("assets").resolve(id).resolve("lang") &&
                        language.matches(file.fileName.toString())) { "Not an owner-only JavaFML language package" }
                    total += Files.size(file)
                    require(expected.size <= 256 && total <= 8_388_608) { "Language package exceeds the declared scope" }
                    val body = Forge1165TranslatableConstructorPass.readNativeInput(file, limit)
                    Strings(body).language()
                    expected[file] = digest(body)
                }
            }
            require(expected.size > 1) { "No language data for the registered owner" }
            return Forge1165ConfigPackage(id, pack, text, at, expected)
        }

        private fun descriptor(text: String): String {
            val normalized = text.replace("\r\n", "\n")
            require(normalized.none { (it < ' ' && it != '\t' && it != '\n') || it == '\u007f' || it == '$' })
            val entries = mutableMapOf<String, String>()
            var table = false
            val lines = normalized.lineSequence().iterator()
            while (lines.hasNext()) {
                val row = lines.next().trim(' ', '\t')
                if (row.isEmpty() || row.startsWith("#")) continue
                if (row == "[[mods]]") {
                    require(!table)
                    table = true
                    continue
                }
                require('=' in row)
                val key = row.substringBefore('=').trimEnd(' ', '\t')
                require(key !in entries && key in (if (table) modKeys else rootKeys))
                val token = row.substringAfter('=').trimStart(' ', '\t')
                val value = if (key == "description" && token == "'''") {
                    val body = StringBuilder()
                    var closed = false
                    while (lines.hasNext()) {
                        val part = lines.next()
                        if (part == "'''") {
                            closed = true
                            break
                        }
                        require("'''" !in part)
                        body.appendLine(part)
                    }
                    require(closed)
                    body.toString()
                } else {
                    require(token.length >= 2 && token.first() == '"' && token.last() == '"')
                    token.drop(1).dropLast(1).also { require('"' !in it && '\\' !in it) }
                }
                entries[key] = value
            }
            require(table && entries["modLoader"] == "javafml" && !entries["license"].isNullOrBlank() &&
                !entries["displayName"].isNullOrBlank() && release.matches(entries["version"].orEmpty()))
            val interval = requireNotNull(loader.matchEntire(entries["loaderVersion"].orEmpty()))
            require(interval.groupValues[1].toInt() <= 36 && (interval.groupValues[2].toIntOrNull() ?: 41) > 40)
            val owner = entries["modId"].orEmpty()
            require(identifier.matches(owner) && owner !in setOf("minecraft", "forge"))
            return owner
        }
    }

    /** Duplicate decoded keys are ambiguous even when written with different escapes. */
    private class Strings(private val body: String) {
        private var i = 0
        private fun space() {
            while (i < body.length && body[i] in " \t\r\n") i++
        }
        private fun take(c: Char): Boolean {
            space()
            if (body.getOrNull(i) != c) return false
            i++
            return true
        }
        private fun string(): String {
            require(take('"'))
            val start = i - 1
            while (i < body.length) {
                val c = body[i++]
                require(c >= ' ')
                if (c == '\\') {
                    require(i < body.length && body[i] in "\"\\/bfnrtu")
                    if (body[i++] == 'u') repeat(4) {
                        require(i < body.length && body[i++] in "0123456789abcdefABCDEF")
                    }
                } else if (c == '"') {
                    val value = (Json.parseToJsonElement(body.substring(start, i)) as JsonPrimitive).content
                    require(value.toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8) == value)
                    return value
                }
            }
            throw IllegalArgumentException("Unterminated JSON string")
        }
        private fun entries(consume: (String) -> Unit) {
            require(take('{'))
            val seen = mutableSetOf<String>()
            do {
                val key = string()
                require(seen.add(key) && seen.size <= 32_768 && take(':'))
                consume(key)
            } while (take(','))
            require(take('}'))
        }
        fun language() {
            entries { string() }
            space()
            require(i == body.length)
        }
        fun pack(): Int {
            var format = -1
            var description = false
            entries { root ->
                require(root == "pack")
                entries { key ->
                    when (key) {
                        "pack_format" -> {
                            space()
                            format = i
                            require(take('6') || take('8'))
                        }
                        "description" -> {
                            string()
                            description = true
                        }
                        "_comment" -> string()
                        else -> throw IllegalArgumentException("Unmodeled pack metadata")
                    }
                }
            }
            space()
            require(i == body.length && format >= 0 && description)
            return format
        }
    }
}
