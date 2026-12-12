package com.modporter.rules.legacy

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.platforms.SourceMask
import java.nio.charset.MalformedInputException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** Discover declared Java roots without running the input build. */
internal object Forge1710To189JavaLayout {
    private val rootStatement = Regex(
        """(?m)^[ \t]*((?:(?:sourceSets\.(?:main|test)\.)?java\.)?srcDirs?|sourceSets\.(?:main|test)\.java\.setSrcDirs|setSrcDirs|source)\b[ \t]*(.*)$"""
    )
    private val closureLabel = Regex("""([A-Za-z_]\w*(?:\.[A-Za-z_]\w*)*)[ \t]*$""")
    private val quoted = Regex("""(['"])([^"'\\$]+)\1""")
    private val mainScopes = setOf(listOf("sourceSets", "main"), listOf("sourceSets.main"))
    private val javaScopes = setOf(listOf("sourceSets", "main", "java"), listOf("sourceSets.main", "java"),
        listOf("sourceSets.main.java"))

    fun javaFiles(project: Path): List<Path> = javaFiles(project, includeTests = false)

    fun javaFiles(project: Path, includeTests: Boolean): List<Path> {
        val build = project.resolve("build.gradle")
        val sources = roots(if (Files.isRegularFile(build)) Files.readString(build) else "", includeTests)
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

    /** Some Forge 1.x builds ran scalac in Make before javac on the same source roots.
     * Only supply the missing step for plain Java source sets with actual Scala sources. */
    fun scalaRoots(project: Path, source: String): List<Path> {
        val base = project.toRealPath()
        return (roots(source, false) + "src/main/scala").distinct().mapNotNull { name ->
            val relative = Path.of(name)
            require(!relative.isAbsolute && relative.none { it.toString() in setOf(".", "..") }) {
                "Scala source root must stay inside the project: $name"
            }
            val folder = project.resolve(relative)
            if (!Files.exists(folder, LinkOption.NOFOLLOW_LINKS)) return@mapNotNull null
            require(Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS) && folder.toRealPath().startsWith(base)) {
                "Scala source is outside this project: $name"
            }
            val found = Files.walk(folder).use { files ->
                files.filter { it.fileName.toString().endsWith(".scala") }.peek { path ->
                    require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && path.toRealPath().startsWith(base)) {
                        "Nonregular Scala file: $path"
                    }
                }.count() > 0
            }
            folder.takeIf { found }
        }
    }

    private fun roots(source: String, includeTests: Boolean): List<String> {
        val code = SourceMask.mask(source)
        val text = SourceMask.mask(source, literals = false)
        val main = linkedSetOf("src/main/java")
        val extra = linkedSetOf("src/api/java")
        val test = linkedSetOf("src/test/java")
        for (statement in rootStatement.findAll(text)) {
            val member = statement.groups[1] ?: continue
            if (!code.startsWith(member.value, member.range.first)) continue
            val scope = owners(code, member.range.first)
            val method = member.value.substringAfterLast('.')
            val isTest = member.value.startsWith("sourceSets.test.java.") ||
                scope.any { it == "test" || it == "sourceSets.test" || it == "sourceSets.test.java" || it == "compileTestJava" }
            if (isTest && !includeTests) continue
            val normalized = scope.map { it.replace("test", "main") }
            val accepted = when {
                method == "source" -> scope == listOf(if (isTest) "compileTestJava" else "compileJava")
                member.value.startsWith("sourceSets.") -> scope.isEmpty()
                member.value.startsWith("java.") -> normalized in mainScopes
                else -> normalized in javaScopes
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
            val roots = if (method == "source") extra else if (isTest) test else main
            if (replaced) roots.clear()
            roots.addAll(paths)
        }
        return (if (includeTests) main + extra + test else main + extra).toList()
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

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(projectDir: Path, apply: Boolean): PassResult = try {
        val found = Forge1710To189JavaLayout.javaFiles(projectDir)
        require(found.isNotEmpty()) { "No Java sources in the declared production roots" }
        val converted = linkedMapOf<Path, String>()
        for (file in found) {
            try {
                Files.readString(file)
            } catch (_: MalformedInputException) {
                val source = Files.readString(file, Charsets.ISO_8859_1)
                val code = SourceMask.mask(source, literals = false)
                // Isolated Latin-1 accents in comments are unambiguous. Reject mixed encodings,
                // non-ASCII literals and identifiers instead of silently changing source semantics.
                require(code.all { it.code in 1..127 } && source.none { it.code in 128..159 } &&
                    !adjacentHighBytes.containsMatchIn(source)) {
                    "${projectDir.relativize(file)}: cannot safely decode non-UTF-8 Java source"
                }
                converted[file] = source
            }
        }
        val changes = converted.map { (file, source) ->
            Change(projectDir.relativize(file), source.takeWhile { it.code < 128 }.count { it == '\n' } + 1,
                "Transcode legacy Java comments to UTF-8", "ISO-8859-1", "UTF-8",
                Confidence.HIGH, "forge1710-189-comment-encoding")
        }
        if (apply) converted.forEach { (file, source) -> Files.writeString(file, source) }
        PassResult(name, changes)
    } catch (e: IllegalArgumentException) {
        PassResult(name, emptyList(), listOf(e.message ?: "Unsupported Java source layout"))
    }

    private val adjacentHighBytes = Regex("[\u0080-\u00ff]{2}")
}
