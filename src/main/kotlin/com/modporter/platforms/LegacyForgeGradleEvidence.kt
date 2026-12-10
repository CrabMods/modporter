package com.modporter.platforms

/** Recognize the literal ForgeGradle 1.x/2.x DSL facts, not project/output versions. */
internal object LegacyForgeGradleEvidence {
    private val legacyPlugin = Regex("""\bapply\s+plugin\s*:\s*["'](?:forge|net\.minecraftforge\.gradle\.forge)["']""")
    private val legacyClasspath = Regex("""\bclasspath\s*(?:\(\s*)?["']net\.minecraftforge\.gradle:ForgeGradle:[12]\.[^"'\r\n]+["']""")
    private val targetBlock = Regex("""(?m)^\s*minecraft\s*\{""")
    private val loaderVersion = Regex(
        """\bversion\s*=\s*["'](1\.7\.10|1\.8\.9)-([0-9]+(?:\.[0-9]+){2,})(?:-(1\.7\.10|1\.8\.9))?["']"""
    )

    data class Facts(val isLegacyForgeBuild: Boolean, val minecraftVersions: Set<String>)

    fun inspect(source: String): Facts {
        val literals = SourceMask.mask(source, literals = false)
        val code = SourceMask.mask(source)
        // Require a real Gradle statement, not its spelling inside comments or another string.
        fun hasStatement(pattern: Regex, keyword: String) =
            pattern.findAll(literals).any { code.startsWith(keyword, it.range.first) }
        if (!hasStatement(legacyPlugin, "apply") && !hasStatement(legacyClasspath, "classpath")) return Facts(false, emptySet())

        fun directBody(open: Int): IntRange? {
            var depth = 1
            for (i in open + 1 until code.length) {
                when (code[i]) {
                    '{' -> depth++
                    '}' -> if (--depth == 0) return (open + 1) until i
                }
            }
            return null
        }
        val versions = targetBlock.findAll(code).flatMap { block ->
            val body = directBody(block.range.last) ?: return@flatMap emptySequence()
            if (body.isEmpty()) return@flatMap emptySequence()
            val start = body.first
            loaderVersion.findAll(literals.substring(start, body.last + 1)).filter { assignment ->
                val at = start + assignment.range.first
                val preceding = code.substring(start, at)
                code.startsWith("version", at) && preceding.count { it == '{' } == preceding.count { it == '}' } &&
                    // Reject assignments to an expression such as project.version.
                    (at == start || code[at - 1] != '.')
            }.mapNotNull { assignment ->
                val (minecraft, forgeNumber, suffix) = assignment.destructured
                if (suffix.isNotEmpty() && suffix != minecraft) return@mapNotNull null
                when {
                    minecraft == "1.7.10" && forgeNumber.startsWith("10.13.") -> minecraft
                    minecraft == "1.8.9" && forgeNumber.startsWith("11.15.") -> minecraft
                    else -> null
                }
            }
        }.toSet()
        return Facts(true, versions)
    }
}
