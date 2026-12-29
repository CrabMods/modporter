package com.modporter.rules.forge1122to189

import com.modporter.core.pipeline.ProjectFileJournal
import com.modporter.platforms.SourceMask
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

    fun resourceRoots(project: Path): List<Path> =
        sourceRoots(project, includeTests = false, resources = true)
            .map { ProjectFileJournal.child(project, it) }
            .filter { Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }

    fun sourceRoots(project: Path, includeTests: Boolean = false, resources: Boolean = false): List<String> {
        val build = ProjectFileJournal.child(project, "build.gradle")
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
            val paths = requireNotNull(sourceNames(values)) { "Unproven Gradle source root" }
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
                if (Files.isDirectory(ProjectFileJournal.child(project, d), LinkOption.NOFOLLOW_LINKS)) ordered += d
            }
        }
        ordered += configured
        for (d in apiDefaults) {
            if (Files.isDirectory(ProjectFileJournal.child(project, d), LinkOption.NOFOLLOW_LINKS)) ordered += d
        }
        if (includeTests) {
            for (d in test) {
                if (Files.isDirectory(ProjectFileJournal.child(project, d), LinkOption.NOFOLLOW_LINKS)) ordered += d
            }
        }
        if (ordered.isEmpty()) {
            ordered += mainDefaults.first()
        }
        ordered.forEach { ProjectFileJournal.child(project, it) }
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
        val names = quoted.findAll(raw).map { it.groupValues[2] }.toList()
        require(quoted.replace(raw, "").all { it.isWhitespace() || it == ',' }) { "Computed Gradle source root" }
        return names.takeIf { it.isNotEmpty() }
    }

    private fun collectFiles(project: Path, roots: List<String>, suffix: String): List<Path> {
        val found = linkedSetOf<Path>()
        for (relStr in roots) {
            val root = ProjectFileJournal.child(project, relStr)
            if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) continue
            Files.walk(root).use { stream ->
                stream.filter { Files.isRegularFile(ProjectFileJournal.checked(it), LinkOption.NOFOLLOW_LINKS) && it.fileName.toString().endsWith(suffix) }
                    .sorted()
                    .toList()
                    .forEach { found.add(it) }
            }
        }
        return found.toList()
    }

    /** A UTF-8 BOM is metadata. Preserve it on output, reject undecodable or binary input. */
    fun decodeUtf8(bytes: ByteArray): String {
        val text = bytes.decodeToString(throwOnInvalidSequence = true)
        require('\u0000' !in text) { "Binary or unsupported project encoding" }
        return text.removePrefix("\uFEFF")
    }

    fun readUtf8(path: Path): String =
        Files.newInputStream(ProjectFileJournal.checked(path), LinkOption.NOFOLLOW_LINKS).use {
            decodeUtf8(it.readBytes())
        }
}
