package com.modporter.rules.forge189to1122

import com.modporter.platforms.SourceMask
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** Discovers Java source and resource roots across standard, flat, and custom ForgeGradle layouts. */
internal object Forge189JavaLayout {
    private val rootStatement = Regex(
        """(?m)^[ \t]*((?:(?:sourceSets\.(?:main|test)\.)?(?:java|resources)\.)?srcDirs?|sourceSets\.(?:main|test)\.(?:java|resources)\.setSrcDirs|setSrcDirs)\b[ \t]*(.*)$"""
    )
    private val closureLabel = Regex("""([A-Za-z_]\w*(?:\.[A-Za-z_]\w*)*)[ \t]*$""")
    private val quoted = Regex("""(['"])([^"'\\$]+)\1""")

    fun javaFiles(project: Path, includeTests: Boolean = false): List<Path> =
        collectFiles(project, sourceRoots(project, includeTests, resources = false), ".java")

    fun resourceRoots(project: Path): List<Path> {
        val realProject = project.toRealPath()
        return sourceRoots(project, includeTests = false, resources = true).mapNotNull { name ->
            val rel = Path.of(name)
            if (rel.isAbsolute || rel.any { it.toString() == ".." }) return@mapNotNull null
            val path = project.resolve(rel)
            if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) && path.toRealPath().startsWith(realProject)) path else null
        }
    }

    fun sourceRoots(project: Path, includeTests: Boolean = false, resources: Boolean = false): List<String> {
        val build = project.resolve("build.gradle")
        val buildText = if (Files.isRegularFile(build)) Files.readString(build) else ""
        val kind = if (resources) "resources" else "java"
        val mainDefaults = if (resources) {
            listOf("src/main/resources", "resources")
        } else {
            listOf("src/main/java", "java", "src")
        }
        val configured = linkedSetOf<String>()
        val extra = linkedSetOf<String>()
        val test = linkedSetOf("src/test/$kind")
        val code = SourceMask.mask(buildText)
        val text = SourceMask.mask(buildText, literals = false)

        for (statement in rootStatement.findAll(text)) {
            val member = statement.groups[1] ?: continue
            if (!code.startsWith(member.value, member.range.first)) continue
            val scope = owners(code, member.range.first)
            val method = member.value.substringAfterLast('.')
            val isResourceStmt = ".resources." in member.value || "resources" in scope
            if (isResourceStmt != resources) continue
            val isTest = ".test." in member.value || scope.any { "test" in it.split('.') }
            if (isTest && !includeTests) continue
            val rawArgs = statement.groupValues[2].trim()
                .replace(Regex("""\s+(?:\.?\s*(?:include|exclude)\b.*)$"""), "")
                .trim()
            val replaced = method == "setSrcDirs" || rawArgs.startsWith("=")
            val values = rawArgs.removePrefix("=").trim().removeSurrounding("(", ")").trim().removeSurrounding("[", "]")
            val paths = sourceNames(values) ?: continue
            val target = if (isTest) test else configured
            if (replaced) target.clear()
            target.addAll(paths)
        }

        if (configured.isEmpty()) {
            // Pick the primary standard layout if present; avoid walking duplicate subtrees if src/ contains main/java.
            val primary = if (Files.isDirectory(project.resolve(mainDefaults.first()))) {
                listOf(mainDefaults.first())
            } else {
                mainDefaults.filter { Files.isDirectory(project.resolve(it)) }
            }
            configured.addAll(primary.ifEmpty { listOf(mainDefaults.first()) })
        }
        if (!resources) {
            listOf("src/api/java", "api").filter { Files.isDirectory(project.resolve(it)) }.forEach { api ->
                if (api !in configured && configured.none { Path.of(api).startsWith(Path.of(it)) }) {
                    extra.add(api)
                }
            }
        }
        return (if (includeTests) configured + extra + test else configured + extra).distinct()
    }

    private fun collectFiles(project: Path, roots: List<String>, extension: String): List<Path> {
        val realProject = project.toRealPath()
        val files = linkedSetOf<Path>()
        for (name in roots) {
            val relative = Path.of(name)
            if (relative.isAbsolute || relative.any { it.toString() == ".." }) continue
            val path = project.resolve(relative)
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) continue
            if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) || !path.toRealPath().startsWith(realProject)) continue
            Files.walk(path).use { tree ->
                tree.filter { it.fileName.toString().endsWith(extension) }.forEach { file ->
                    if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && file.toRealPath().startsWith(realProject)) {
                        files.add(file)
                    }
                }
            }
        }
        return files.sorted()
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

    private fun sourceNames(arguments: String): List<String>? {
        val parsed = arguments.split(',').mapNotNull { part ->
            quoted.matchEntire(part.trim())?.groupValues?.get(2)?.takeIf { it.isNotEmpty() && ':' !in it }
        }
        return parsed.takeIf { it.isNotEmpty() }
    }
}
