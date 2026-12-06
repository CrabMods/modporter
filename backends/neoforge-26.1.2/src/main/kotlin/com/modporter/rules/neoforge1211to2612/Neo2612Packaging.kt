package com.modporter.rules.neoforge1211to2612

import com.modporter.platforms.SourceMask
import java.nio.file.Path
import kotlin.io.path.*

internal object Neo2612Packaging {
    fun literalProjectVersion(project: Path): String? {
        val values = listOf("build.gradle", "build.gradle.kts").map { project.resolve(it) }.filter { it.isRegularFile() }.flatMap { file ->
            val source = file.readText()
            val visible = SourceMask.mask(source, literals = false)
            val code = SourceMask.mask(source)
            Regex("""(?m)^[ \t]*(version)\s*=\s*(['"])([^'"\r\n${'$'}]+)\2[ \t]*;?[ \t]*${'$'}""").findAll(visible).filter { match ->
                val property = requireNotNull(match.groups[1])
                code.substring(property.range) == "version" &&
                    code.substring(0, property.range.first).count { it == '{' } == code.substring(0, property.range.first).count { it == '}' }
            }.map { requireNotNull(it.groups[3]).value }.toList()
        }.distinct()
        require(values.size <= 1) { "Conflicting literal project versions cannot identify the output artifact" }
        return values.singleOrNull()
    }
    fun migrate(source: String, kotlinDsl: Boolean): String {
        var result = source
        val modDev = Regex("""\bid[ \t]*\(?[ \t]*(['"])net\.neoforged\.moddev\1""")
        val visible = SourceMask.mask(source, literals = false)
        val code = SourceMask.mask(source)
        val usesModDev = modDev.findAll(visible).any { code.startsWith("id", it.range.first) }

        val version = Regex("""(?m)^[ \t]*(version)\s*=\s*(['"])(1\.21\.1)(?=-)[^'"\r\n]*\2""")
        for (match in version.findAll(visible).toList().asReversed()) {
            val property = requireNotNull(match.groups[1])
            if (code.substring(property.range) != "version") continue
            var depth = 0
            for (c in code.substring(0, property.range.first)) when (c) { '{' -> depth++; '}' -> depth-- }
            if (depth != 0) continue
            result = result.replaceRange(requireNotNull(match.groups[3]).range, "26.1.2")
        }
        if (usesModDev) result = removeLegacyJarJarFinalizer(result)
        val file = if (kotlinDsl) "packaging.gradle.kts.template" else "packaging.gradle.template"
        val block = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$file")).bufferedReader().use { it.readText() }.replace("\r\n", "\n").trimEnd()
        val normalized = result.replace("\r\n", "\n")
        val marker = "// modporter-neo2612-packaging-v1"
        if (normalized.contains(marker)) {
            require(normalized.contains(block)) { "The generated archive contract was changed; source was preserved" }
            return result
        }
        val ending = if (result.contains("\r\n")) "\r\n" else "\n"
        return result.trimEnd() + ending + ending + block.replace("\n", ending) + ending
    }

    /** ModDevGradle adds the jarJar output to jar directly and has no reobfuscation finalizer. */
    private fun removeLegacyJarJarFinalizer(source: String): String {
        val visible = SourceMask.mask(source, literals = false)
        val code = SourceMask.mask(source)
        val finalizer = Regex(
            """(?m)^[ \t]*(tasks\.jarJar\.finalizedBy[ \t]*\([ \t]*(['"])reobfJarJar\2[ \t]*\)[ \t]*;?)[ \t]*(?:\r?\n|$)"""
        )
        var result = source
        for (match in finalizer.findAll(visible).toList().asReversed()) {
            val statement = requireNotNull(match.groups[1])
            if (!code.startsWith("tasks.jarJar.finalizedBy", statement.range.first)) continue
            // Keep a trailing comment, if present, at its original indentation.
            val after = source.substring(statement.range.last + 1, match.range.last + 1)
            val range = if (after.isBlank()) match.range else statement.range
            result = result.removeRange(range)
        }
        return result
    }
}
