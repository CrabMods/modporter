package com.modporter.core.transforms.structural

import com.modporter.core.transforms.util.JavaSourceText
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Dependency classes that moved to another package between the Forge 1.20.1 and NeoForge 1.21.1
 * builds while keeping their API (`mappings/forge2neo/library-class-relocations.json`, from javap of
 * both jars). The import and any fully qualified use follow the class to its new package.
 */
internal object LibraryClassRelocations {
    private const val RESOURCE = "/mappings/forge2neo/library-class-relocations.json"

    @Serializable
    data class Relocation(val from: String, val to: String, val notes: String = "")

    @Serializable
    private data class File(val description: String = "", val relocations: List<Relocation> = emptyList())

    val relocations: List<Relocation> by lazy {
        val stream = LibraryClassRelocations::class.java.getResourceAsStream(RESOURCE) ?: return@lazy emptyList()
        Json { ignoreUnknownKeys = true }.decodeFromString(File.serializer(), stream.bufferedReader().readText()).relocations
    }

    fun migrate(source: String): String {
        var result = source
        val isMixin = result.contains("@Mixin")
        for (relocation in relocations) {
            val fromInternal = relocation.from.replace('.', '/')
            val toInternal = relocation.to.replace('.', '/')
            val hasFqn = result.contains(relocation.from)
            val hasInternal = isMixin && result.contains("L$fromInternal;")
            if (!hasFqn && !hasInternal) continue
            if (hasFqn) {
                val imported = Regex("""(?m)^\s*import\s+${Regex.escape(relocation.from)}\s*;""").containsMatchIn(result)
                val masked = JavaSourceText.maskCommentsAndLiterals(result)
                val uses = Regex("""(?<![\w$])${Regex.escape(relocation.from)}(?![\w$])""").findAll(masked).map { it.range }.toList()
                result = uses.asReversed().fold(result) { text, range -> text.replaceRange(range, relocation.to) }
                val oldSimple = relocation.from.substringAfterLast('.')
                val newSimple = relocation.to.substringAfterLast('.')
                if (imported && oldSimple != newSimple) {
                    val updatedMasked = JavaSourceText.maskCommentsAndLiterals(result)
                    val declaresSame = Regex("""\b(?:class|interface|enum|record)\s+${Regex.escape(oldSimple)}\b""").containsMatchIn(updatedMasked)
                    if (!declaresSame) {
                        val simpleUses = Regex("""(?<![\w$.])${Regex.escape(oldSimple)}(?![\w$])""").findAll(updatedMasked).map { it.range }.toList()
                        result = simpleUses.asReversed().fold(result) { text, range -> text.replaceRange(range, newSimple) }
                    }
                }
            }
            if (isMixin && (result.contains(relocation.from) || result.contains("L$fromInternal;"))) {
                result = rewriteMixinStringLiterals(result) { inner ->
                    when {
                        inner == relocation.from -> relocation.to
                        inner.contains("L$fromInternal;") -> inner.replace("L$fromInternal;", "L$toInternal;")
                        else -> inner
                    }
                }
            }
        }
        return result
    }

    private fun rewriteMixinStringLiterals(source: String, transform: (String) -> String): String {
        val out = StringBuilder(source.length)
        var i = 0
        val n = source.length
        while (i < n) {
            val ch = source[i]
            if (ch == '/' && i + 1 < n && source[i + 1] == '/') {
                val start = i
                i += 2
                while (i < n && source[i] != '\n') i++
                out.append(source, start, i)
                continue
            }
            if (ch == '/' && i + 1 < n && source[i + 1] == '*') {
                val start = i
                i += 2
                while (i < n) {
                    if (i + 1 < n && source[i] == '*' && source[i + 1] == '/') {
                        i += 2
                        break
                    }
                    i++
                }
                out.append(source, start, i)
                continue
            }
            if (ch == '\'') {
                val start = i
                i++
                while (i < n) {
                    val c = source[i]
                    if (c == '\\' && i + 1 < n) {
                        i += 2
                        continue
                    }
                    i++
                    if (c == '\'') break
                }
                out.append(source, start, i)
                continue
            }
            if (ch == '"' && !(i + 2 < n && source[i + 1] == '"' && source[i + 2] == '"')) {
                val start = i
                i++
                while (i < n) {
                    val c = source[i]
                    if (c == '\\' && i + 1 < n) {
                        i += 2
                        continue
                    }
                    i++
                    if (c == '"') break
                }
                val literal = source.substring(start, i)
                if (literal.length >= 2 && literal.endsWith('"')) {
                    val inner = literal.substring(1, literal.length - 1)
                    out.append('"').append(transform(inner)).append('"')
                } else {
                    out.append(literal)
                }
                continue
            }
            out.append(ch)
            i++
        }
        return out.toString()
    }
}
