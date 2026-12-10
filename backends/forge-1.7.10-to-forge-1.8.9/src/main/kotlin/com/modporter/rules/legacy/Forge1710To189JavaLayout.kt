package com.modporter.rules.legacy

import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.platforms.SourceMask
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** Discover declared production Java roots without running the input build. */
internal object Forge1710To189JavaLayout {
    private val rootStatement = Regex(
        """(?m)^[ \t]*((?:(?:sourceSets\.main\.)?java\.)?srcDirs?|sourceSets\.main\.java\.setSrcDirs|setSrcDirs|source)\b[ \t]*(.*)$"""
    )
    private val closureLabel = Regex("""([A-Za-z_]\w*(?:\.[A-Za-z_]\w*)*)[ \t]*$""")
    private val quoted = Regex("""(['"])([^"'\\$]+)\1""")
    private val mainScopes = setOf(listOf("sourceSets", "main"), listOf("sourceSets.main"))
    private val javaScopes = setOf(listOf("sourceSets", "main", "java"), listOf("sourceSets.main", "java"),
        listOf("sourceSets.main.java"))

    fun javaFiles(project: Path): List<Path> {
        val build = project.resolve("build.gradle")
        val sources = if (Files.isRegularFile(build)) roots(Files.readString(build)) else listOf("src/main/java", "src/api/java")
        val realProject = project.toRealPath()
        val files = linkedSetOf<Path>()
        for (name in sources) {
            val relative = Path.of(name)
            require(!relative.isAbsolute && relative.none { it.toString() in setOf(".", "..") }) {
                "Java source root must stay inside the project: $name"
            }
            val path = project.resolve(relative)
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) continue
            require(Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) && path.toRealPath().startsWith(realProject)) {
                "Java source root is not an owned directory: $name"
            }
            Files.walk(path).use { tree ->
                tree.filter { it.fileName.toString().endsWith(".java") }.forEach { file ->
                    require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && file.toRealPath().startsWith(realProject)) {
                        "Java source is not a regular project file: ${project.relativize(file)}"
                    }
                    files.add(file)
                }
            }
        }
        return files.sorted()
    }

    private fun roots(source: String): List<String> {
        val code = SourceMask.mask(source)
        val text = SourceMask.mask(source, literals = false)
        val main = linkedSetOf("src/main/java")
        val extra = linkedSetOf("src/api/java")
        for (statement in rootStatement.findAll(text)) {
            val member = statement.groups[1] ?: continue
            if (!code.startsWith(member.value, member.range.first)) continue
            val scope = owners(code, member.range.first)
            val method = member.value.substringAfterLast('.')
            val accepted = when {
                method == "source" -> scope == listOf("compileJava")
                member.value.startsWith("sourceSets.main.java.") -> scope.isEmpty()
                member.value.startsWith("java.") -> scope in mainScopes
                else -> scope in javaScopes
            }
            if (!accepted) continue
            val args = statement.groupValues[2].trim()
            val replaced = method == "setSrcDirs" || args.startsWith("=")
            val paths = if (method == "source") {
                val file = args.removeSurrounding("(", ")").trim()
                require(file.startsWith("file(") && file.endsWith(")")) {
                    "Unsupported compileJava source declaration: $args"
                }
                sourceNames(file.substring(5, file.lastIndex))
            } else {
                val values = args.removePrefix("=").trim().removeSurrounding("(", ")").trim()
                sourceNames(values.removeSurrounding("[", "]"))
            }
            val roots = if (method == "source") extra else main
            if (replaced) roots.clear()
            roots.addAll(paths)
        }
        return (main + extra).toList()
    }

    private fun owners(code: String, limit: Int): List<String> {
        val stack = mutableListOf<String>()
        for (i in 0 until limit) {
            when (code[i]) {
                '{' -> {
                    val beginning = code.lastIndexOf('\n', i - 1) + 1
                    stack += closureLabel.find(code.substring(beginning, i))?.groupValues?.get(1).orEmpty()
                }
                '}' -> if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
            }
        }
        return stack
    }

    private fun sourceNames(arguments: String): List<String> =
        arguments.split(',').map { argument ->
            val name = quoted.matchEntire(argument.trim())?.groupValues?.get(2)
            require(!name.isNullOrEmpty() && ':' !in name) { "Unsupported Java source path: ${argument.trim()}" }
            name
        }
}

internal class Forge1710To189JavaLayoutPass : ProjectScopedPass {
    override val name = "Legacy Forge Java source layout"
    override val order = 115

    override fun analyze(projectDir: Path): PassResult = try {
        val found = Forge1710To189JavaLayout.javaFiles(projectDir)
        PassResult(name, emptyList(), if (found.isEmpty()) listOf("No Java sources in the declared production roots") else emptyList())
    } catch (e: IllegalArgumentException) {
        PassResult(name, emptyList(), listOf(e.message ?: "Unsupported Java source layout"))
    }

    override fun apply(projectDir: Path) = analyze(projectDir)
    override fun finishProject(projectDir: Path) = Unit
}
