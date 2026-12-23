package com.modporter.rules.forge1182to1192

import com.modporter.platforms.SourceMask
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** Discovers Java source and resource roots across single-module and multi-module Forge 1.18.2 layouts. */
internal object Forge1182JavaLayout {
    private val rootStatement = Regex(
        """(?m)^[ \t]*((?:(?:sourceSets\.(?:main|test)\.)?(?:java|resources)\.)?srcDirs?|sourceSets\.(?:main|test)\.(?:java|resources)\.setSrcDirs|setSrcDirs)\b[ \t]*(.*)$"""
    )
    private val closureLabel = Regex("""([A-Za-z_]\w*(?:\.[A-Za-z_]\w*)*)[ \t]*$""")
    private val quoted = Regex("""(['"])([^"'\\]+)\1""")
    private val rootDirPrefix = Regex("""^\$(?:\{(?:rootDir|projectDir)\}|(?:rootDir|projectDir))/""")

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

    fun settingsSubprojects(project: Path): List<String> {
        val settingsFile = project.resolve("settings.gradle").takeIf { Files.isRegularFile(it) }
            ?: project.resolve("settings.gradle.kts").takeIf { Files.isRegularFile(it) }
            ?: return emptyList()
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
        val hasModsToml = Files.isRegularFile(dir.resolve("src/main/resources/META-INF/mods.toml"))
        val build = dir.resolve("build.gradle")
        if (Files.isRegularFile(build)) {
            val text = Files.readString(build)
            if ("net.minecraftforge.gradle" in text || "ForgeGradle" in text) return true
        }
        val buildKts = dir.resolve("build.gradle.kts")
        if (Files.isRegularFile(buildKts)) {
            val text = Files.readString(buildKts)
            if ("net.minecraftforge.gradle" in text || "ForgeGradle" in text) return true
            if ("dev.architectury.loom" in text) {
                val props = dir.resolve("gradle.properties")
                val propsForge = Files.isRegularFile(props) && Regex("""(?m)^\s*loom\.platform\s*=\s*forge\s*$""").containsMatchIn(Files.readString(props))
                if ("forge(" in text || propsForge || hasModsToml) return true
            }
        }
        return hasModsToml
    }

    fun isNonForgePlatformModule(dir: Path): Boolean {
        if (!Files.isDirectory(dir) || isForgeModule(dir)) return false
        val build = dir.resolve("build.gradle")
        if (Files.isRegularFile(build)) {
            val lower = Files.readString(build).lowercase()
            if (listOf("fabric-loom", "loom", "org.quiltmc", "spigot", "bukkit", "paperweight", "sponge").any { it in lower }) {
                return true
            }
        }
        val resDir = dir.resolve("src/main/resources")
        return listOf("fabric.mod.json", "quilt.mod.json", "plugin.yml", "bungee.yml", "velocity-plugin.json")
            .any { Files.isRegularFile(resDir.resolve(it)) }
    }

    fun forgeModuleRoot(project: Path): Path {
        if (isForgeModule(project)) return project
        for (sp in settingsSubprojects(project)) {
            val dir = subprojectDir(project, sp)
            if (isForgeModule(dir)) return dir
        }
        return project
    }

    fun commonModuleRoots(project: Path): List<Path> {
        val forgeRoot = forgeModuleRoot(project)
        if (forgeRoot == project) return emptyList()
        val out = mutableListOf<Path>()
        for (sp in settingsSubprojects(project)) {
            val dir = subprojectDir(project, sp)
            if (dir != forgeRoot && Files.isDirectory(dir) && !isNonForgePlatformModule(dir)) {
                out.add(dir)
            }
        }
        return out
    }

    fun nonForgePlatformSubprojects(project: Path): List<String> {
        val forgeRoot = forgeModuleRoot(project)
        if (forgeRoot == project) return emptyList()
        return settingsSubprojects(project).filter { sp -> isNonForgePlatformModule(subprojectDir(project, sp)) }
    }

    fun sharedJavaRoots(project: Path): List<Path> =
        commonModuleRoots(project).mapNotNull { dir ->
            dir.resolve("src/main/java").takeIf { Files.isDirectory(it) }
        }

    fun sourceRoots(project: Path, includeTests: Boolean = false, resources: Boolean = false): List<String> {
        val forgeRoot = forgeModuleRoot(project)
        val prefix = if (forgeRoot == project) "" else project.relativize(forgeRoot).toString().replace('\\', '/').trimEnd('/') + "/"
        val build = forgeRoot.resolve("build.gradle").takeIf { Files.isRegularFile(it) }
            ?: forgeRoot.resolve("build.gradle.kts").takeIf { Files.isRegularFile(it) }
        val buildText = if (build != null) Files.readString(build) else ""
        val kind = if (resources) "resources" else "java"
        val mainDefaults = if (resources) listOf("src/main/resources", "resources") else listOf("src/main/java", "java", "src")
        val configured = linkedSetOf<String>()
        val extra = linkedSetOf<String>()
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
            val primary = if (Files.isDirectory(forgeRoot.resolve(mainDefaults.first()))) {
                listOf(mainDefaults.first())
            } else {
                mainDefaults.filter { Files.isDirectory(forgeRoot.resolve(it)) }
            }
            configured.addAll(primary.ifEmpty { listOf(mainDefaults.first()) })
        }
        if (!resources) {
            listOf("src/api/java", "api").filter { Files.isDirectory(forgeRoot.resolve(it)) }.forEach { api ->
                if (api !in configured && configured.none { Path.of(api).startsWith(Path.of(it)) }) {
                    extra.add(api)
                }
            }
        }
        val raw = (if (includeTests) configured + extra + test else configured + extra).distinct()
        return if (prefix.isEmpty()) raw else raw.map { "$prefix$it" }
    }

    fun readUtf8(file: Path): String = readTextWithUtf8Flag(file).first

    fun readTextWithUtf8Flag(file: Path): Pair<String, Boolean> {
        val bytes = Files.readAllBytes(file)
        decodeStrict(bytes, StandardCharsets.UTF_8)?.let { return it.trimStart('\uFEFF') to !bytesHasUtf8Bom(bytes) }
        for (csName in listOf("GB18030", "windows-1252")) {
            val cs = runCatching { Charset.forName(csName) }.getOrNull() ?: continue
            decodeStrict(bytes, cs)?.let { return it to false }
        }
        return String(bytes, StandardCharsets.ISO_8859_1) to false
    }

    private fun decodeStrict(bytes: ByteArray, charset: Charset): String? = runCatching {
        charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    }.getOrNull()

    private fun bytesHasUtf8Bom(bytes: ByteArray): Boolean =
        bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()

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
            quoted.matchEntire(part.trim())?.groupValues?.get(2)
                ?.replace(rootDirPrefix, "")
                ?.takeIf { it.isNotEmpty() && '$' !in it && ':' !in it }
        }
        return parsed.takeIf { it.isNotEmpty() }
    }
}
