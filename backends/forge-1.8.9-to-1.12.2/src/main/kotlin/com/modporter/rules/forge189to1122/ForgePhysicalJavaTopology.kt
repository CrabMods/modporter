package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Reads only a complete declarative subset, never a Gradle program. */
internal object ForgePhysicalJavaTopology {
    data class Inventory(val roots: List<Path>, val declarations: Map<Path, String>) {
        val hasGradle get() = declarations.isNotEmpty()
    }

    fun resolve(root: Path, read: (Path, Int) -> String): Inventory {
        val build = listOf("build.gradle", "build.gradle.kts").map(root::resolve)
            .filter { Files.exists(it, NOFOLLOW_LINKS) }
        val settings = listOf("settings.gradle", "settings.gradle.kts").map(root::resolve)
            .filter { Files.exists(it, NOFOLLOW_LINKS) }
        require(build.size <= 1 && settings.size <= 1) { "Duplicate Gradle build or settings declarations" }
        require(build.isNotEmpty() || settings.isEmpty()) { "A settings-only Gradle project is outside the closed source topology" }
        if (build.isEmpty()) return Inventory(listOf(root.resolve("src/main/java")), emptyMap())
        require(!Files.exists(root.resolve("buildSrc"), NOFOLLOW_LINKS)) {
            "Gradle buildSrc can alter source discovery and is outside the closed source topology"
        }
        val scripts = (build + settings).associateWith { read(it, 65536) }
        val file = build.single()
        val parser = Parser(scripts.getValue(file), file.fileName.toString().endsWith(".kts"))
        val declared = parser.buildRoots()
        settings.singleOrNull()?.let { Parser(scripts.getValue(it), it.fileName.toString().endsWith(".kts")).settingsName() }
        val normalized = declared.map { spec ->
            require(Regex("src(?:/[A-Za-z0-9_-]+)+").matches(spec)) {
                "External or noncanonical Gradle Java source root: $spec"
            }
            root.resolve(spec)
        }
        require(normalized.distinct().size == normalized.size &&
            normalized.none { p -> normalized.any { it != p && p.startsWith(it) } }) {
            "Duplicate or overlapping Gradle Java source roots"
        }
        normalized.forEach { path ->
            // Existing ancestors cannot redirect the declared path outside the physical project.
            var prefix = path
            while (prefix != root) {
                if (Files.exists(prefix, NOFOLLOW_LINKS)) {
                    require(Files.isDirectory(prefix, NOFOLLOW_LINKS) && prefix.toRealPath() == prefix) {
                        "Nonphysical or linked Gradle Java source root: $path"
                    }
                }
                prefix = requireNotNull(prefix.parent)
            }
        }
        return Inventory(normalized, scripts)
    }

    private data class Token(val raw: String, val line: Int, val quote: Char? = null)
    private fun tokenize(source: String): List<Token> {
        val result = mutableListOf<Token>()
        var i = 0
        var line = 1
        while (i < source.length) {
            val ch = source[i]
            when {
                ch.isWhitespace() -> { if (ch == '\n') line++; i++ }
                source.startsWith("//", i) -> {
                    val end = source.indexOf('\n', i + 2)
                    i = if (end < 0) source.length else end
                }
                source.startsWith("/*", i) -> {
                    val end = source.indexOf("*/", i + 2)
                    require(end >= 0) { "Unclosed comment in declarative Gradle input" }
                    require(!source.substring(i + 2, end).contains("/*")) { "Nested Gradle comments are outside this grammar" }
                    line += source.substring(i, end + 2).count { it == '\n' }
                    i = end + 2
                }
                ch == '\'' || ch == '"' -> {
                    val end = source.indexOf(ch, i + 1)
                    require(end >= 0) { "Unclosed literal in declarative Gradle input" }
                    val value = source.substring(i + 1, end)
                    require(value.none { it == '\\' || it == '$' || it == '\r' || it == '\n' }) {
                        "Escaped or interpolated Gradle values are outside closed source discovery"
                    }
                    result.add(Token(value, line, ch))
                    i = end + 1
                }
                ch in "{}()[].,=;" -> {
                    result.add(Token(ch.toString(), line))
                    i++
                }
                ch in 'a'..'z' || ch in 'A'..'Z' || ch == '_' -> {
                    val start = i++
                    while (i < source.length && (source[i].isLetterOrDigit() || source[i] == '_')) i++
                    result.add(Token(source.substring(start, i), line))
                }
                else -> throw IllegalArgumentException("Unsupported token in closed Gradle source discovery")
            }
        }
        return result
    }

    private class Parser(source: String, private val kotlinDsl: Boolean) {
        private val tokens = tokenize(source.replace("\r\n", "\n").replace('\r', '\n').also {
            require("\\u" !in it && it.all { ch -> ch in ' '..'~' || ch == '\n' || ch == '\t' }) {
                "Non-ASCII inputs or Unicode escapes are outside closed Gradle source discovery"
            }
        })
        private var at = 0
        private fun take(raw: String): Boolean {
            val t = tokens.getOrNull(at) ?: return false
            if (t.quote != null || t.raw != raw) return false
            at++
            return true
        }
        private fun expect(raw: String) {
            require(take(raw)) { "Unsupported or duplicate Gradle declaration; expected $raw" }
        }
        private fun literal(): String {
            val token = tokens.getOrNull(at++)
            require(token != null && token.quote != null && (!kotlinDsl || token.quote == '"')) {
                "Gradle source roots must be literal strings in the selected Gradle DSL"
            }
            return token.raw
        }
        private fun end() {
            take(";")
            require(at == tokens.size) { "Unsupported or duplicate Gradle source declarations" }
        }
        private fun names(): List<String> {
            val values = mutableListOf(literal())
            while (take(",")) values.add(literal())
            return values
        }

        fun buildRoots(): List<String> {
            expect("plugins"); expect("{")
            if (!(kotlinDsl && take("java"))) {
                expect("id")
                val bracketed = take("(")
                require(!kotlinDsl || bracketed) { "Kotlin Gradle plugin declaration must be static" }
                require(literal() == "java") { "Only the built-in Gradle java plugin is qualified" }
                if (bracketed) expect(")")
            }
            take(";"); expect("}")
            val endOfPlugins = tokens[at-1].line
            val separated = take(";") || (tokens.getOrNull(at)?.let { it.line > endOfPlugins } != false)
            if (!take("sourceSets")) {
                end()
                return listOf("src/main/java")
            }
            require(separated) { "Gradle top-level declarations require a line or statement separator" }
            expect("{")
            if (kotlinDsl) {
                expect("named"); expect("(")
                require(literal() == "main") { "Only the main Java source set is qualified" }
                expect(")")
            } else expect("main")
            expect("{"); expect("java"); expect("."); expect("setSrcDirs"); expect("(")
            val values = if (kotlinDsl) {
                expect("listOf"); expect("(")
                names().also { expect(")") }
            } else {
                expect("[")
                names().also { expect("]") }
            }
            expect(")"); take(";"); expect("}"); take(";"); expect("}"); end()
            return values
        }

        fun settingsName() {
            expect("rootProject"); expect("."); expect("name"); expect("=")
            require(Regex("[A-Za-z0-9._-]+").matches(literal())) { "Unsupported Gradle root name" }
            end()
        }
    }
}
