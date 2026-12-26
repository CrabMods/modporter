// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/**
 * Discovers resource/data packs embedded inside a project (nested under existing resource roots or
 * packaged into the mod archive by the `jar` task) so their metadata and resource contracts migrate alongside main assets.
 */
internal object Neo2612EmbeddedPacks {
    private val variableFileBinding = Regex(
        """(?:^|[;\n\r])\s*(?:def|val|var|final)\s+([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(?:project\.)?file\(\s*["']([^"'\n\r]+)["']\s*\)"""
    )
    private val jarTaskHeader = Regex(
        """(?m)^\s*(?:jar|tasks\.jar(?:\.configure)?|tasks\.named(?:<[^>]+>)?\(\s*["']jar["'](?:\s*,\s*[A-Za-z0-9_.]+)?\s*\)(?:\.configure)?)\s*\{"""
    )
    private val fromCallStart = Regex("""\bfrom\s*\(""")
    private val fileLiteral = Regex("""^(?:project\.)?file\(\s*["']([^"'\n\r]+)["']\s*\)$""")
    private val quotedLiteral = Regex("""^["']([^"'\n\r]+)["']$""")
    private val identifier = Regex("""^[A-Za-z_][A-Za-z0-9_]*$""")
    private val skippedTopDirs = setOf("build", ".gradle", ".git", ".idea", ".modporter", "run", "logs")
    private val skippedResourceDirs = setOf("assets", "data", "META-INF")

    fun roots(project: Path, baseRoots: List<Path>): List<Path> {
        val projectRoot = project.toAbsolutePath().normalize()
        val baseSet = baseRoots.map { it.toAbsolutePath().normalize() }.toSet()
        val found = linkedMapOf<Path, Path>()

        fun record(dir: Path) {
            val normalized = dir.toAbsolutePath().normalize()
            if (normalized !in baseSet && isAllowedDir(projectRoot, normalized) && isEmbeddedPackRoot(normalized)) {
                found.putIfAbsent(normalized, normalized)
            }
        }

        for (base in baseRoots) {
            if (!base.isDirectory() || Files.isSymbolicLink(base)) continue
            val baseNorm = base.toAbsolutePath().normalize()
            Files.walk(base, 3).use { stream ->
                stream.filter { it.isDirectory() && !Files.isSymbolicLink(it) }
                    .forEach { dir ->
                        val norm = dir.toAbsolutePath().normalize()
                        if (norm == baseNorm) return@forEach
                        val rel = baseNorm.relativize(norm)
                        val parts = (0 until rel.nameCount).map { rel.getName(it).toString() }
                        if (parts.any { it in skippedResourceDirs }) return@forEach
                        record(norm)
                    }
            }
        }

        for (name in listOf("build.gradle", "build.gradle.kts")) {
            val script = project.resolve(name)
            if (!script.isRegularFile() || Files.isSymbolicLink(script)) continue
            val stripped = stripComments(script.readText())
            val bindings = linkedMapOf<String, Path>()
            for (match in variableFileBinding.findAll(stripped)) {
                val resolved = projectRoot.resolve(match.groupValues[2]).normalize()
                if (isAllowedDir(projectRoot, resolved)) bindings[match.groupValues[1]] = resolved
            }
            for (body in extractJarTaskBodies(stripped)) {
                for (arg in extractFromArguments(body)) {
                    val dir = resolveFromArgument(arg, projectRoot, bindings) ?: continue
                    if (!dir.isDirectory() || Files.isSymbolicLink(dir)) continue
                    if (isEmbeddedPackRoot(dir)) {
                        record(dir)
                    } else {
                        dir.listDirectoryEntries().sorted().forEach { child ->
                            if (child.isDirectory() && !Files.isSymbolicLink(child)) record(child)
                        }
                    }
                }
            }
        }

        return found.values.sortedBy { it.invariantSeparatorsPathString }
    }

    internal fun isEmbeddedPackRoot(dir: Path): Boolean {
        if (!dir.isDirectory() || Files.isSymbolicLink(dir)) return false
        val mcmeta = dir.resolve("pack.mcmeta")
        if (!mcmeta.isRegularFile() || Files.isSymbolicLink(mcmeta)) return false
        val parsed = runCatching { Json.parseToJsonElement(mcmeta.readText().removePrefix("\uFEFF")) as? JsonObject }.getOrNull()
            ?: return false
        return parsed["pack"] is JsonObject
    }

    private fun isAllowedDir(projectRoot: Path, candidate: Path): Boolean {
        if (!candidate.startsWith(projectRoot) || candidate == projectRoot) return false
        val rel = projectRoot.relativize(candidate)
        if (rel.nameCount == 0) return false
        val top = rel.getName(0).toString()
        if (top in skippedTopDirs || top.startsWith(".")) return false
        if (top == "src" && rel.nameCount >= 2) {
            val sourceSet = rel.getName(1).toString()
            if (sourceSet.equals("test", ignoreCase = true) || sourceSet.endsWith("Test")) return false
        }
        return true
    }

    private fun resolveFromArgument(raw: String, projectRoot: Path, bindings: Map<String, Path>): Path? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("files(") || trimmed.startsWith("sourceSets.") || trimmed.startsWith("layout.")) {
            return null
        }
        fileLiteral.matchEntire(trimmed)?.let { return projectRoot.resolve(it.groupValues[1]).normalize() }
        quotedLiteral.matchEntire(trimmed)?.let { return projectRoot.resolve(it.groupValues[1]).normalize() }
        if (identifier.matches(trimmed)) return bindings[trimmed]
        return null
    }

    private fun extractJarTaskBodies(text: String): List<String> = buildList {
        for (start in jarTaskHeader.findAll(text)) {
            val open = start.range.last
            val close = findMatchingDelimiter(text, open, '{', '}') ?: continue
            add(text.substring(open + 1, close))
        }
    }

    private fun extractFromArguments(body: String): List<String> = buildList {
        for (start in fromCallStart.findAll(body)) {
            val open = start.range.last
            val close = findMatchingDelimiter(body, open, '(', ')') ?: continue
            add(body.substring(open + 1, close))
        }
    }

    private fun findMatchingDelimiter(text: String, openIndex: Int, openCh: Char, closeCh: Char): Int? {
        var depth = 0
        var i = openIndex
        var quote: Char? = null
        while (i < text.length) {
            val ch = text[i]
            if (quote != null) {
                if (ch == '\\' && i + 1 < text.length) {
                    i += 2
                    continue
                }
                if (ch == quote) quote = null
            } else {
                when (ch) {
                    '\'', '"' -> quote = ch
                    openCh -> depth++
                    closeCh -> {
                        depth--
                        if (depth == 0) return i
                    }
                }
            }
            i++
        }
        return null
    }

    private fun stripComments(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        var quote: Char? = null
        while (i < source.length) {
            val ch = source[i]
            if (quote != null) {
                out.append(ch)
                if (ch == '\\' && i + 1 < source.length) {
                    out.append(source[i + 1])
                    i += 2
                    continue
                }
                if (ch == quote) quote = null
                i++
            } else if (ch == '\'' || ch == '"') {
                quote = ch
                out.append(ch)
                i++
            } else if (ch == '/' && i + 1 < source.length && source[i + 1] == '/') {
                while (i < source.length && source[i] != '\n') i++
            } else if (ch == '/' && i + 1 < source.length && source[i + 1] == '*') {
                i += 2
                while (i + 1 < source.length && !(source[i] == '*' && source[i + 1] == '/')) i++
                if (i + 1 < source.length) i += 2
                out.append(' ')
            } else {
                out.append(ch)
                i++
            }
        }
        return out.toString()
    }
}
