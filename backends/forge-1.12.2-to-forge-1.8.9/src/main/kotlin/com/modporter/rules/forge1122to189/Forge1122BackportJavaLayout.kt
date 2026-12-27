package com.modporter.rules.forge1122to189

import com.modporter.platforms.SourceMask
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.streams.toList

/** Discovers Java source and resource roots for Forge 1.12.2 Gradle projects. */
internal object Forge1122BackportJavaLayout {
    private val rootStatement = Regex(
        """(?m)^[ \t]*((?:(?:sourceSets\.(?:main|api|test)\.)?(?:java|resources)\.)?srcDirs?|sourceSets\.(?:main|api|test)\.(?:java|resources)\.setSrcDirs|setSrcDirs)\b[ \t]*(.*)$"""
    )
    private val closureLabel = Regex("""([A-Za-z_]\w*(?:\.[A-Za-z_]\w*)*)[ \t]*$""")
    private val quoted = Regex("""(['"])([^"'\\]+)\1""")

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
        val buildText = if (Files.isRegularFile(build)) readUtf8(build) else ""
        val kind = if (resources) "resources" else "java"
        val mainDefaults = if (resources) listOf("src/main/resources", "resources") else listOf("src/main/java", "java")
        val configured = linkedSetOf<String>()
        val apiDefaults = if (resources) emptyList() else listOf("src/api/java")
        val test = linkedSetOf("src/test/$kind")
        var replacedMain = false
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
            val isPlusEq = rawArgs.startsWith("+=")
            val replaced = method == "setSrcDirs" || (rawArgs.startsWith("=") && !isPlusEq)
            val values = rawArgs.removePrefix("+=").removePrefix("=").trim()
                .removeSurrounding("(", ")").trim().removeSurrounding("[", "]")
            val paths = sourceNames(values) ?: continue
            val target = if (isTest) test else configured
            if (replaced) {
                target.clear()
                if (!isTest) replacedMain = true
            }
            target.addAll(paths)
        }

        val ordered = linkedSetOf<String>()
        if (!replacedMain) {
            for (d in mainDefaults) {
                if (Files.isDirectory(project.resolve(d))) ordered += d
            }
        }
        ordered += configured
        for (d in apiDefaults) {
            if (Files.isDirectory(project.resolve(d))) ordered += d
        }
        if (includeTests) {
            for (d in test) {
                if (Files.isDirectory(project.resolve(d))) ordered += d
            }
        }
        if (ordered.isEmpty()) {
            ordered += mainDefaults.first()
        }
        return ordered.toList()
    }

    private fun owners(code: String, offset: Int): List<String> {
        val stack = ArrayDeque<String>()
        var i = 0
        while (i < offset) {
            when (code[i]) {
                '{' -> {
                    val before = code.substring(0, i).trimEnd()
                    val label = closureLabel.find(before)?.groupValues?.get(1).orEmpty()
                    stack.addLast(label)
                }
                '}' -> if (stack.isNotEmpty()) stack.removeLast()
            }
            i++
        }
        return stack.toList()
    }

    private fun sourceNames(raw: String): List<String>? {
        val out = mutableListOf<String>()
        for (q in quoted.findAll(raw)) {
            val cleaned = q.groupValues[2].trim().replace('\\', '/')
            if (cleaned.isNotEmpty() && !cleaned.startsWith("$")) out += cleaned
        }
        return out.takeIf { it.isNotEmpty() }
    }

    private fun collectFiles(project: Path, roots: List<String>, suffix: String): List<Path> {
        val realProject = project.toRealPath()
        val found = linkedSetOf<Path>()
        for (relStr in roots) {
            val rel = Path.of(relStr)
            if (rel.isAbsolute || rel.any { it.toString() == ".." }) continue
            val root = project.resolve(rel)
            if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) continue
            if (!root.toRealPath().startsWith(realProject)) continue
            Files.walk(root).use { stream ->
                stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(suffix) }
                    .sorted()
                    .toList()
                    .forEach { found.add(it) }
            }
        }
        return found.toList()
    }

    fun readUtf8(path: Path): String {
        val bytes = Files.readAllBytes(path)
        for (charset in listOf(StandardCharsets.UTF_8, Charset.forName("windows-1252"), StandardCharsets.ISO_8859_1)) {
            val decoder = charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            val decoded = runCatching { decoder.decode(ByteBuffer.wrap(bytes)).toString() }.getOrNull()
            if (decoded != null) return decoded.removePrefix("\uFEFF")
        }
        return String(bytes, StandardCharsets.UTF_8).removePrefix("\uFEFF")
    }
}
