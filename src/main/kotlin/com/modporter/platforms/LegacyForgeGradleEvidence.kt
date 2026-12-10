package com.modporter.platforms

import java.util.Properties

/** Read the declared Forge SDK without evaluating Gradle or plugin code. */
internal object LegacyForgeGradleEvidence {
    private val legacyPlugin = Regex("""\bapply\s+plugin\s*:\s*["'](?:forge|net\.minecraftforge\.gradle\.forge)["']""")
    private val legacyClasspath = Regex("""\bclasspath\s*(?:\(\s*)?["']net\.minecraftforge\.gradle:ForgeGradle:[12]\.[^"'\r\n]+["']""")
    private val targetBlock = Regex("""(?m)^[ \t]*minecraft[ \t]*\{""")
    private val versionWrite = Regex("""\bversion[ \t]*=(?!=)""")
    private val versionAssignment = Regex("""\bversion[ \t]*=[ \t]*(?:(['"])([^"'\r\n]*)\1|([A-Za-z_]\w*))[ \t]*(?=[\r\n;}]|$)""")
    private val loaderVersion = Regex("""(1\.7\.10|1\.8\.9)-([0-9]+(?:\.[0-9]+){2,})(?:-(1\.7\.10|1\.8\.9))?""")
    private val numericLiteral = Regex("""[0-9][\w.-]*""")
    private val deferred = Regex("""\$\{([A-Za-z_]\w*(?:\.[A-Za-z_]\w*)*)\}""")
    private val constDeclaration = Regex("""(?m)^[ \t]*(?:final[ \t]+)?def[ \t]+([A-Za-z_]\w*)[ \t]*=[ \t]*(['"])([0-9][\w.-]*)\2[ \t]*$""")
    private val propertyInput = Regex(
        """(?m)^[ \t]*(?:def[ \t]+|ext\.)([A-Za-z_]\w*)[ \t]*=[ \t]*file[ \t]+(['"])gradle\.properties\2[ \t]*$"""
    )

    data class Sdk(val range: IntRange, val minecraft: String)
    data class Facts(val isLegacyForgeBuild: Boolean, val minecraftVersions: Set<String>, val sdk: Sdk? = null)

    fun inspect(source: String, propertiesSource: String = ""): Facts {
        val uncommented = SourceMask.mask(source, literals = false)
        val code = SourceMask.mask(source)
        fun hasStatement(pattern: Regex, keyword: String) =
            pattern.findAll(uncommented).any { code.startsWith(keyword, it.range.first) }
        if (!hasStatement(legacyPlugin, "apply") && !hasStatement(legacyClasspath, "classpath")) {
            return Facts(false, emptySet())
        }
        val declared = targetBlock.findAll(code).filter { isDirect(code, 0, it.range.first) }.flatMap { block ->
            val start = block.range.last + 1
            val end = blockEnd(code, start) ?: return@flatMap emptySequence()
            versionAssignment.findAll(uncommented.substring(start, end)).mapNotNull { assignment ->
                val at = start + assignment.range.first
                val previous = (at - 1 downTo start).firstOrNull { !code[it].isWhitespace() }
                if (!code.startsWith("version", at) || previous?.let { code[it] == '.' } == true ||
                    !isDirect(code, start, at)) null
                else assignment to (at..(start + assignment.range.last))
            }
        }.toList()
        if (declared.isEmpty()) return Facts(true, emptySet())
        val directWrites = targetBlock.findAll(code).filter { isDirect(code, 0, it.range.first) }.sumOf { block ->
            val start = block.range.last + 1
            val end = blockEnd(code, start) ?: return@sumOf 0
            versionWrite.findAll(code.substring(start, end)).count { assignment ->
                val at = start + assignment.range.first
                isDirect(code, start, at) && (at - 1 downTo start).firstOrNull { !code[it].isWhitespace() }
                    ?.let { code[it] != '.' } != false
            }
        }

        val properties = literalProperties(propertiesSource)
        val constants = constDeclaration.findAll(uncommented)
            .filter { isDirect(code, 0, it.range.first) && code.substring(it.range.first, it.range.last + 1).isNotBlank() }
            .groupBy({ it.groupValues[1] }, { it }).mapValues { (_, declarations) -> declarations.singleOrNull() }

        fun assignments(owner: String) =
            Regex("""(?<![\w.])(?:ext\.)?${Regex.escape(owner)}(?:\.[A-Za-z_]\w*)*[ \t]*(?:=(?!=)|[+\-*/]=|\+\+|--)""")
                .findAll(code).count()
        val propertyReaders = propertyInput.findAll(uncommented).filter {
            isDirect(code, 0, it.range.first) && code.substring(it.range.first, it.range.last + 1).isNotBlank()
        }.mapNotNull { input ->
            val file = input.groupValues[1]
            val body = Regex(
                """(?m)^[ \t]*${Regex.escape(file)}\.withReader[ \t]*\{\s*def[ \t]+([A-Za-z_]\w*)[ \t]*=[ \t]*new[ \t]+Properties\(\)\s+\1\.load\(it\)\s+ext\.([A-Za-z_]\w*)[ \t]*=[ \t]*new[ \t]+ConfigSlurper\(\)\.parse[ \t]*(?:\([ \t]*\1[ \t]*\)|[ \t]+\1)\s*\}"""
            ).findAll(code).singleOrNull {
                it.range.first > input.range.last && isDirect(code, 0, it.range.first)
            } ?: return@mapNotNull null
            val owner = body.groupValues[2]
            if (assignments(file) != 1 || assignments(owner) != 1) return@mapNotNull null
            owner to body.range.last
        }.toMap()

        fun lookup(identifier: String, useAt: Int): String? {
            if ('.' in identifier) {
                val loadedAt = propertyReaders[identifier.substringBefore('.')] ?: return null
                return properties[identifier.substringAfter('.')].takeIf { loadedAt < useAt }
            }
            val writes = assignments(identifier)
            if (identifier in constants) {
                val definition = constants[identifier] ?: return null
                return definition.groupValues[3].takeIf { writes == 1 && definition.range.last < useAt }
            }
            return properties[identifier].takeIf { writes == 0 }
        }

        val versions = declared.mapNotNull { (assignment, range) ->
            val value = when (assignment.groupValues[1]) {
                "" -> lookup(assignment.groupValues[3], range.first)
                "'" -> assignment.groupValues[2]
                else -> {
                    var unresolved = false
                    val replaced = deferred.replace(assignment.groupValues[2]) { token ->
                        lookup(token.groupValues[1], range.first) ?: run { unresolved = true; "" }
                    }
                    replaced.takeUnless { unresolved }
                }
            } ?: return@mapNotNull null
            val (minecraft, forge, suffix) = loaderVersion.matchEntire(value)?.destructured ?: return@mapNotNull null
            if (suffix.isNotEmpty() && suffix != minecraft) return@mapNotNull null
            when {
                minecraft == "1.7.10" && forge.startsWith("10.13.") -> Sdk(range, minecraft)
                minecraft == "1.8.9" && forge.startsWith("11.15.") -> Sdk(range, minecraft)
                else -> null
            }
        }
        if (directWrites != versions.size) return Facts(true, emptySet())
        return Facts(true, versions.map { it.minecraft }.toSet(), versions.singleOrNull())
    }

    private fun literalProperties(source: String): Map<String, String> {
        val duplicates = hashSetOf<Any>()
        val properties = object : Properties() {
            override fun put(key: Any, value: Any): Any? =
                super.put(key, value).also { if (it != null) duplicates += key }
        }
        try {
            source.reader().use { properties.load(it) }
        } catch (_: IllegalArgumentException) {
            return emptyMap()
        }
        return properties.entries.mapNotNull { (key, value) ->
            if (key !in duplicates && key is String && value is String && numericLiteral.matches(value)) key to value
            else null
        }.toMap()
    }

    private fun isDirect(code: String, start: Int, end: Int): Boolean {
        var depth = 0
        for (i in start until end) {
            when (code[i]) {
                '{' -> depth++
                '}' -> if (--depth < 0) return false
            }
        }
        return depth == 0
    }

    private fun blockEnd(code: String, start: Int): Int? {
        var depth = 1
        return (start until code.length).firstOrNull {
            when (code[it]) {
                '{' -> depth++
                '}' -> depth--
            }
            depth == 0
        }
    }
}
