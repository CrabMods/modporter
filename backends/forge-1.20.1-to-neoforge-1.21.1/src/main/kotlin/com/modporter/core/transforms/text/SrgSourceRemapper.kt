package com.modporter.core.transforms.text

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.mapping.SrgMemberNames
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Remaps Forge 1.20.1 SRG field/method member ids (`f_12345_`, `m_67890_`) in Java source files
 * to their unique Mojang names using [SrgMemberNames] (`srg-mojang-1.20.1.tsv.gz`).
 *
 * - Executable identifiers matching `^[fm]_\d+_$` are remapped when unique; unknown or ambiguous
 *   ids fail loudly with a blocking error and are never guessed.
 * - Exact string literals matching `^[fm]_\d+_$` (reflection/mixin targets) and JVM/Mixin
 *   descriptor tokens `(Lowner;|^|\.)([fm]_\d+_)(?=\(|:)` are remapped when unique; unknown SRG
 *   string literals are left intact so downstream reflection gates continue to reject them.
 * - Comments, text blocks, char literals, `p_\d+_` parameter names, and prose string literals are
 *   left verbatim.
 */
internal object SrgSourceRemapper {
    const val RULE_ID = "srg-member-names-to-mojang"

    private val srgTokenRegex = Regex("""\b[fm]_\d+_\b""")
    private val exactSrgRegex = Regex("""^[fm]_\d+_$""")
    private val descriptorSrgRegex = Regex("""(L[A-Za-z0-9_/$]+;|^|\.)([fm]_\d+_)(?=\(|:)""")
    private val mixinInjectorAnnotationNames = setOf(
        "Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable",
        "ModifyConstant", "ModifyReturnValue", "WrapOperation", "WrapWithCondition"
    )

    private fun isInsideMixinInjectorMethodAttr(source: String, literalStart: Int): Boolean {
        var i = literalStart - 1
        // Skip backwards over whitespace, commas, '{', and preceding string literals inside method = { ... }
        while (i >= 0) {
            val ch = source[i]
            when {
                ch.isWhitespace() || ch == ',' || ch == '{' -> i--
                ch == '"' -> {
                    i--
                    while (i >= 0) {
                        if (source[i] == '"' && (i == 0 || source[i - 1] != '\\')) {
                            i--
                            break
                        }
                        i--
                    }
                }
                else -> break
            }
        }
        if (i < 0 || source[i] != '=') return false
        i--
        while (i >= 0 && source[i].isWhitespace()) i--
        val wordEnd = i + 1
        while (i >= 0 && Character.isJavaIdentifierPart(source[i])) i--
        if (source.substring(i + 1, wordEnd) != "method") return false
        // Walk backwards to the enclosing annotation's '('
        var depth = 0
        var inStr = false
        while (i >= 0) {
            val ch = source[i]
            if (ch == '"' && (i == 0 || source[i - 1] != '\\')) {
                inStr = !inStr
            } else if (!inStr) {
                when (ch) {
                    ')' -> depth++
                    '(' -> {
                        if (depth == 0) {
                            var j = i - 1
                            while (j >= 0 && source[j].isWhitespace()) j--
                            val annEnd = j + 1
                            while (j >= 0 && (Character.isJavaIdentifierPart(source[j]) || source[j] == '.')) j--
                            val annName = source.substring(j + 1, annEnd).substringAfterLast('.')
                            return j >= 0 && source[j] == '@' && annName in mixinInjectorAnnotationNames
                        }
                        depth--
                    }
                }
            }
            i--
        }
        return false
    }

    data class ProjectResult(
        val changes: List<Change>,
        val errors: List<String>,
        val remappedSources: Map<Path, String>
    )

    data class FileResult(
        val content: String,
        val replacedCount: Int,
        val errors: List<String>
    )

    fun remapProject(projectDir: Path, javaFiles: List<Path>, dryRun: Boolean): ProjectResult {
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val remappedSources = linkedMapOf<Path, String>()

        for (file in javaFiles) {
            val original = file.readText()
            if (!srgTokenRegex.containsMatchIn(original)) continue
            val relativePath = projectDir.relativize(file).toString().replace('\\', '/')
            val result = remapSource(original, relativePath)
            errors.addAll(result.errors)
            if (result.replacedCount > 0 && result.content != original) {
                if (!dryRun) file.writeText(result.content)
                remappedSources[file] = result.content
                changes += Change(
                    file = file,
                    line = 1,
                    description = "Remap Forge 1.20.1 SRG member ids to Mojang names (${result.replacedCount} occurrence(s))",
                    before = "SRG member ids",
                    after = "Mojang names",
                    confidence = Confidence.HIGH,
                    ruleId = RULE_ID
                )
            }
        }
        return ProjectResult(changes, errors, remappedSources)
    }

    fun remapSource(source: String, relativePath: String): FileResult {
        if (!srgTokenRegex.containsMatchIn(source)) {
            return FileResult(source, 0, emptyList())
        }

        val out = StringBuilder(source.length)
        val errors = mutableListOf<String>()
        val isMixinSource = source.contains("@Mixin(")
        var replacedCount = 0
        var line = 1
        var i = 0
        val n = source.length

        while (i < n) {
            val ch = source[i]
            // Line comment
            if (ch == '/' && i + 1 < n && source[i + 1] == '/') {
                val start = i
                i += 2
                while (i < n && source[i] != '\n') i++
                out.append(source, start, i)
                continue
            }
            // Block comment
            if (ch == '/' && i + 1 < n && source[i + 1] == '*') {
                val start = i
                i += 2
                while (i < n) {
                    if (source[i] == '\n') line++
                    if (i + 1 < n && source[i] == '*' && source[i + 1] == '/') {
                        i += 2
                        break
                    }
                    i++
                }
                out.append(source, start, i)
                continue
            }
            // Text block (""" ... """)
            if (ch == '"' && i + 2 < n && source[i + 1] == '"' && source[i + 2] == '"') {
                val start = i
                i += 3
                while (i < n) {
                    val c = source[i]
                    if (c == '\n') line++
                    if (c == '\\' && i + 1 < n) {
                        if (source[i + 1] == '\n') line++
                        i += 2
                        continue
                    }
                    if (c == '"' && i + 2 < n && source[i + 1] == '"' && source[i + 2] == '"') {
                        i += 3
                        break
                    }
                    i++
                }
                out.append(source, start, i)
                continue
            }
            // Char literal ('...')
            if (ch == '\'') {
                val start = i
                i++
                while (i < n) {
                    val c = source[i]
                    if (c == '\n') line++
                    if (c == '\\' && i + 1 < n) {
                        if (source[i + 1] == '\n') line++
                        i += 2
                        continue
                    }
                    i++
                    if (c == '\'') break
                }
                out.append(source, start, i)
                continue
            }
            // Double-quoted string literal ("...")
            if (ch == '"') {
                val start = i
                i++
                while (i < n) {
                    val c = source[i]
                    if (c == '\n') line++
                    if (c == '\\' && i + 1 < n) {
                        if (source[i + 1] == '\n') line++
                        i += 2
                        continue
                    }
                    if (c == '"') {
                        i++
                        break
                    }
                    i++
                }
                val literal = source.substring(start, i)
                if (literal.length >= 2 && literal.endsWith('"')) {
                    val inner = literal.substring(1, literal.length - 1)
                    if (exactSrgRegex.matches(inner)) {
                        val selector = if (isMixinSource && isInsideMixinInjectorMethodAttr(source, start)) {
                            SrgMemberNames.uniqueOverloadedMethodSelector(inner)
                        } else {
                            null
                        }
                        val mapped = selector ?: SrgMemberNames.uniqueMojangName(inner)
                        if (mapped != null) {
                            out.append('"').append(mapped).append('"')
                            replacedCount++
                        } else {
                            // Leave unknown SRG string literals untouched so reflection gates report them.
                            out.append(literal)
                        }
                    } else if (descriptorSrgRegex.containsMatchIn(inner)) {
                        var innerReplaced = 0
                        val rewritten = descriptorSrgRegex.replace(inner) { match ->
                            val prefix = match.groupValues[1]
                            val srg = match.groupValues[2]
                            val mapped = SrgMemberNames.uniqueMojangName(srg)
                            if (mapped != null) {
                                innerReplaced++
                                prefix + mapped
                            } else {
                                match.value
                            }
                        }
                        if (innerReplaced > 0) {
                            replacedCount += innerReplaced
                            out.append('"').append(rewritten).append('"')
                        } else {
                            out.append(literal)
                        }
                    } else {
                        out.append(literal)
                    }
                } else {
                    out.append(literal)
                }
                continue
            }
            // Executable Java identifier
            if (Character.isJavaIdentifierStart(ch)) {
                val start = i
                i++
                while (i < n && Character.isJavaIdentifierPart(source[i])) i++
                val token = source.substring(start, i)
                if (exactSrgRegex.matches(token)) {
                    val mapped = SrgMemberNames.uniqueMojangName(token)
                    if (mapped != null) {
                        out.append(mapped)
                        replacedCount++
                    } else {
                        out.append(token)
                        errors += "Unmapped Forge 1.20.1 SRG member id '$token' in $relativePath:$line"
                    }
                } else {
                    out.append(token)
                }
                continue
            }
            if (ch == '\n') line++
            out.append(ch)
            i++
        }

        return FileResult(out.toString(), replacedCount, errors)
    }
}
