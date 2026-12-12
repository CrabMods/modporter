package com.modporter.rules.legacy

import com.modporter.platforms.SourceMask
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** Keep source preprocessing that consumes ForgeGradle 1.x's unpacked MCP name tables. */
internal object LegacyMcpSourceHook {
    data class Rewrite(val build: String, val script: Path, val before: String, val after: String)

    private val config = Regex(
        """(?m)^[ \t]*def[ \t]+(\w+)[ \t]*=[ \t]*\w+[ \t]*\+[ \t]*["']/caches/minecraft/net/minecraftforge/forge/[^"'/\r\n]+/unpacked/conf["'][ \t]*(?=\r?$)"""
    )
    private val processor = Regex(
        """(?m)^sourceMainJava\.doLast\s*\{\s*def\s+(\w+)\s*=\s*["']build/sources/java["']\s*""" +
            """exec\s*\{\s*executable\s+["']pythonw?["']\s*args\s+["']([\w-]+\.py)["']\s*,\s*""" +
            """["']--conf["']\s*,\s*(\w+)\s*,\s*["']--src["']\s*,\s*\1\s*\}\s*\}"""
    )
    private val dictionary = Regex("""(?m)^[ \t]*([A-Za-z_]\w*)[ \t]*=[ \t]*\{\}[ \t]*(?=\r?$)""")
    private val membership = Regex("""(?m)^([ \t]*(?:if|elif)[ \t]+(?:not[ \t]+)?)([A-Za-z_]\w*)\.has_key\(""")

    fun rewrite(project: Path, source: String): Rewrite? {
        val code = SourceMask.mask(source)
        val declarations = config.findAll(source).filter { code.startsWith(it.groupValues[1], it.groups[1]!!.range.first) }.toList()
        if (declarations.isEmpty()) return null
        val declaration = declarations.singleOrNull()
            ?: throw IllegalArgumentException("Ambiguous ForgeGradle mapping directories")
        val variable = declaration.groupValues[1]
        val hook = processor.findAll(source).singleOrNull {
            it.groupValues[3] == variable && code.startsWith("sourceMainJava", it.range.first)
        } ?: throw IllegalArgumentException("Unsupported consumer of the ForgeGradle mapping directory")
        require(hook.range.first > declaration.range.last && Regex("""\b${Regex.escape(variable)}\b""").findAll(code).count() == 2) {
            "The legacy mapping directory must belong to a single source processor"
        }
        val script = Path.of(hook.groupValues[2])
        val path = project.resolve(script)
        require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) { "Missing preprocessing script $script" }
        val before = Files.readString(path)
        val dictionaries = dictionary.findAll(before).map { it.groupValues[1] }.toSet()
        if (membership.containsMatchIn(before)) {
            require("'''" !in before && "\"\"\"" !in before) { "Ambiguous multiline strings in $script" }
        }
        val after = membership.replace(before) { call ->
            val receiver = call.groupValues[2]
            val assignments = Regex("""(?m)^[ \t]*${Regex.escape(receiver)}[ \t]*=(?!=)""")
            require(receiver in dictionaries && assignments.findAll(before).count() == 1) { "Cannot establish a dictionary receiver in $script" }
            call.groupValues[1] + receiver + ".__contains__("
        }
        val newline = if ("\r\n" in source) "\r\n" else "\n"
        val migrated = """
            sourceMainJava.dependsOn genSrgs
            sourceMainJava.inputs.file(file('$script'))
            sourceMainJava.inputs.files({ [genSrgs.fieldsCsv, genSrgs.methodsCsv, genSrgs.notchToSrg] })
            sourceMainJava.doLast {
                project.copy {
                    from genSrgs.fieldsCsv
                    from genSrgs.methodsCsv
                    from(genSrgs.notchToSrg) { rename { 'packaged.srg' } }
                    into $variable
                }
                project.exec {
                    executable = System.getenv('PYTHON') ?: (System.getProperty('os.name').startsWith('Windows') ? 'python' : 'python3')
                    args '$script', '--conf', $variable, '--src', sourceMainJava.output
                }
            }
        """.trimIndent().replace("\n", newline)
        val build = source.replaceRange(hook.range, migrated)
            .replaceRange(declaration.range, "def $variable = new File(buildDir, 'modporter/legacyMcp')")
        return Rewrite(build, script, before, after)
    }
}
