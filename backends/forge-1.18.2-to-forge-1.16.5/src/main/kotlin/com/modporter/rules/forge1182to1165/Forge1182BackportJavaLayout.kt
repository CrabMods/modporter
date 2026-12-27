package com.modporter.rules.forge1182to1165

import com.modporter.platforms.SourceMask
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** Discovers Java source and resource roots across standard and custom ForgeGradle 1.18.2 layouts. */
internal object Forge1182BackportJavaLayout {
    private val rootStatement = Regex(
        """(?m)^[ \t]*((?:(?:sourceSets\.(?:main|test)\.)?(?:java|resources)\.)?srcDirs?|sourceSets\.(?:main|test)\.(?:java|resources)\.setSrcDirs|setSrcDirs)\b[ \t]*(.*)$"""
    )
    private val closureLabel = Regex("""([A-Za-z_]\w*(?:\.[A-Za-z_]\w*)*)[ \t]*$""")
    private val quoted = Regex("""(['"])([^"'\\]+)\1""")
    private val rootDirPrefix = Regex("""^\$(?:\{(?:rootDir|projectDir)\}|(?:rootDir|projectDir))/""")

    fun javaFiles(project: Path, includeTests: Boolean = false): List<Path> =
        collectFiles(project, sourceRoots(project, includeTests, resources = false), ".java")

    fun javaRoots(project: Path): List<Path> {
        val realProject = project.toRealPath()
        return sourceRoots(project, includeTests = false, resources = false).mapNotNull { name ->
            val rel = Path.of(name)
            if (rel.isAbsolute || rel.any { it.toString() == ".." }) return@mapNotNull null
            val path = project.resolve(rel)
            if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) && path.toRealPath().startsWith(realProject)) path else null
        }
    }

    fun resourceRoots(project: Path): List<Path> {
        val realProject = project.toRealPath()
        return sourceRoots(project, includeTests = false, resources = true).mapNotNull { name ->
            val rel = Path.of(name)
            if (rel.isAbsolute || rel.any { it.toString() == ".." }) return@mapNotNull null
            val path = project.resolve(rel)
            if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) && path.toRealPath().startsWith(realProject)) path else null
        }
    }

    fun settingsSubprojects(project: Path): List<String> {
        val settingsFile = project.resolve("settings.gradle")
        if (!Files.isRegularFile(settingsFile)) return emptyList()
        val raw = Files.readString(settingsFile)
        val masked = SourceMask.mask(raw, literals = false)
        val out = linkedSetOf<String>()
        for (line in masked.lineSequence()) {
            val trimmed = line.trim()
            if (!trimmed.startsWith("include ") && !trimmed.startsWith("include(")) continue
            val rest = trimmed.removePrefix("include").trim().removeSurrounding("(", ")")
            for (q in quoted.findAll(rest)) {
                val colonPath = q.groupValues[2].trim().trimStart(':')
                if (colonPath.isNotEmpty() && !colonPath.startsWith("$")) {
                    out += ":$colonPath"
                }
            }
        }
        return out.toList()
    }

    fun subprojectDir(project: Path, gradlePath: String): Path {
        val parts = gradlePath.trimStart(':').split(':').filter { it.isNotEmpty() }
        var cur = project
        for (p in parts) cur = cur.resolve(p)
        return cur
    }

    fun isForgeModule(dir: Path): Boolean {
        if (!Files.isDirectory(dir)) return false
        val build = dir.resolve("build.gradle")
        if (Files.isRegularFile(build)) {
            val text = Files.readString(build)
            if ("net.minecraftforge.gradle" in text || "ForgeGradle" in text) return true
        }
        return Files.isRegularFile(dir.resolve("src/main/resources/META-INF/mods.toml"))
    }

    fun forgeModuleRoot(project: Path): Path {
        if (isForgeModule(project)) return project
        for (sp in settingsSubprojects(project)) {
            val dir = subprojectDir(project, sp)
            if (isForgeModule(dir)) return dir
        }
        return project
    }

    fun sourceRoots(project: Path, includeTests: Boolean = false, resources: Boolean = false): List<String> {
        val forgeRoot = forgeModuleRoot(project)
        val prefix = if (forgeRoot == project) "" else project.relativize(forgeRoot).toString().replace('\\', '/').trimEnd('/') + "/"
        val build = forgeRoot.resolve("build.gradle")
        val buildText = if (Files.isRegularFile(build)) Files.readString(build) else ""
        val kind = if (resources) "resources" else "java"
        val mainDefaults = if (resources) listOf("src/main/resources", "resources") else listOf("src/main/java", "java")
        val configured = linkedSetOf<String>()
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
            val values = rawArgs.removePrefix("+=").removePrefix("=").trim().removeSurrounding("(", ")").trim().removeSurrounding("[", "]")
            val paths = sourceNames(values) ?: continue
            val target = if (isTest) test else configured
            if (replaced) {
                target.clear()
                if (!isTest) replacedMain = true
            }
            target.addAll(paths)
        }

        if (!replacedMain) {
            val defaultMain = mainDefaults.first()
            if (Files.isDirectory(forgeRoot.resolve(defaultMain)) && defaultMain !in configured) {
                val combined = linkedSetOf(defaultMain)
                combined.addAll(configured)
                configured.clear()
                configured.addAll(combined)
            }
        }
        if (configured.isEmpty()) {
            configured.addAll(mainDefaults.filter { Files.isDirectory(forgeRoot.resolve(it)) }.ifEmpty { listOf(mainDefaults.first()) })
        }
        val apiDefault = "src/api/$kind"
        if (Files.isDirectory(forgeRoot.resolve(apiDefault)) && apiDefault !in configured) {
            configured.add(apiDefault)
        }
        val raw = (if (includeTests) configured + test else configured).distinct()
        return if (prefix.isEmpty()) raw else raw.map { "$prefix$it" }
    }

    fun readUtf8(file: Path): String = decodeSource(Files.readAllBytes(file))

    fun decodeSource(bytes: ByteArray): String {
        decodeStrict(bytes, StandardCharsets.UTF_8)?.let { return it.trimStart('\uFEFF') }
        for (csName in listOf("GB18030", "windows-1252")) {
            val cs = runCatching { Charset.forName(csName) }.getOrNull() ?: continue
            decodeStrict(bytes, cs)?.let { return it }
        }
        return String(bytes, StandardCharsets.ISO_8859_1)
    }

    private fun decodeStrict(bytes: ByteArray, charset: Charset): String? = runCatching {
        charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    }.getOrNull()

    private fun collectFiles(project: Path, roots: List<String>, ext: String): List<Path> {
        val realProject = project.toRealPath()
        val seen = linkedSetOf<Path>()
        for (name in roots) {
            val rel = Path.of(name)
            if (rel.isAbsolute || rel.any { it.toString() == ".." }) continue
            val root = project.resolve(rel)
            if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) || !root.toRealPath().startsWith(realProject)) continue
            Files.walk(root).use { stream ->
                stream.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) && it.fileName.toString().endsWith(ext) }
                    .sorted()
                    .forEach { seen.add(it) }
            }
        }
        return seen.toList()
    }

    private fun sourceNames(expr: String): List<String>? {
        val matches = quoted.findAll(expr).map {
            it.groupValues[2].trim().replace('\\', '/').replace(rootDirPrefix, "").trimEnd('/')
        }.filter { it.isNotEmpty() }.toList()
        return matches.ifEmpty { null }
    }

    private fun owners(code: String, offset: Int): List<String> {
        val stack = ArrayDeque<String>()
        var i = 0
        while (i < offset && i < code.length) {
            when (code[i]) {
                '{' -> {
                    val label = closureLabel.find(code.substring(0, i))?.groupValues?.get(1).orEmpty()
                    stack.addLast(label)
                }
                '}' -> if (stack.isNotEmpty()) stack.removeLast()
            }
            i++
        }
        return stack.filter { it.isNotEmpty() }
    }
}
