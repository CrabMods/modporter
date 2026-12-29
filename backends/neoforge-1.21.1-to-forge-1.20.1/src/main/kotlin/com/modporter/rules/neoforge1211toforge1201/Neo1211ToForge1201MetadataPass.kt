package com.modporter.rules.neoforge1211toforge1201

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.platforms.PlatformCoordinate
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Renames META-INF/neoforge.mods.toml (in both resources and templates source sets)
 * to META-INF/mods.toml and translates dependency entries for Forge 1.20.1-47.4.0.
 */
internal class Neo1211ToForge1201MetadataPass(
    from: PlatformCoordinate,
    to: PlatformCoordinate
) : Pass {
    override val name = "Backport NeoForge 1.21.1 mod metadata to Forge 1.20.1"
    override val order = 19
    override val migratesBuildRoot = true

    private val excluded = setOf(".git", ".gradle", "build", "out", "run", "runs")

    init {
        require(from.toString() == "neoforge@1.21.1" && to.toString() == "forge@1.20.1") {
            "Neo1211ToForge1201MetadataPass applies only to neoforge@1.21.1 -> forge@1.20.1 (got $from -> $to)"
        }
    }

    override fun analyze(projectDir: Path): PassResult = run(projectDir, apply = false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, apply = true)

    private fun run(project: Path, apply: Boolean): PassResult {
        if (!project.isDirectory(NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()

        Files.walk(project).use { paths ->
            paths.filter { it.fileName.toString() == "neoforge.mods.toml" }.sorted().forEach { src ->
                val parts = project.relativize(src).map { it.toString() }
                if (parts.size < 5 || parts.takeLast(5).let { it[0] != "src" || it[2] !in setOf("resources", "templates") || it[3] != "META-INF" } ||
                    parts.dropLast(5).any { it in excluded }
                ) return@forEach
                try {
                    require(src.isRegularFile(NOFOLLOW_LINKS)) { "Metadata input is not a regular file" }
                    val before = src.readText()
                    val after = translate(before, project)
                    val dst = src.resolveSibling("mods.toml")
                    require(!Files.exists(dst, NOFOLLOW_LINKS)) { "Target META-INF/mods.toml already exists" }
                    if (apply) {
                        dst.writeText(after)
                        Files.delete(src)
                    }
                    changes += Change(
                        dst, 1,
                        "Translate META-INF/neoforge.mods.toml -> META-INF/mods.toml for Forge 1.20.1",
                        before, after, Confidence.HIGH, "backport-mods-toml-1201"
                    )
                } catch (e: IllegalArgumentException) {
                    errors += "${project.relativize(src)}: ${e.message}"
                }
            }
        }
        return PassResult(name, changes, errors)
    }

    private fun translate(input: String, project: Path): String {
        val mixinConfigs = mutableListOf<String>()
        val nl = if ("\r\n" in input) "\r\n" else "\n"
        var inDep = false
        var inMixins = false
        var depModId: String? = null
        val outLines = mutableListOf<String>()
        for (rawLine in input.split(Regex("\r?\n"))) {
            val trimmed = rawLine.trim()
            when {
                Regex("""^\[\[mixins]]""").containsMatchIn(trimmed) -> {
                    inDep = false
                    inMixins = true
                    depModId = null
                }
                inMixins && Regex("""^config[ \t]*=[ \t]*["']([^"']+)["']""").containsMatchIn(trimmed) -> {
                    val m = Regex("""^config[ \t]*=[ \t]*["']([^"']+)["']""").find(trimmed)!!
                    val rawCfg = m.groupValues[1]
                    val cfg = expandGradlePlaceholders(rawCfg, readGradleProperties(project))
                    require("${"$"}{" !in cfg) {
                        "[[mixins]] references unexpanded placeholder mixin config '$rawCfg'"
                    }
                    require(
                        project.resolve("src/main/resources/$cfg").isRegularFile(NOFOLLOW_LINKS) ||
                            project.resolve("src/main/templates/$cfg").isRegularFile(NOFOLLOW_LINKS)
                    ) {
                        "[[mixins]] references missing mixin config '$cfg' in src/main/resources/"
                    }
                    mixinConfigs += cfg
                }
                inMixins && (trimmed.isEmpty() || trimmed.startsWith('#')) -> Unit
                inMixins && !trimmed.startsWith("[[") && !trimmed.startsWith("[") -> {
                    throw IllegalArgumentException("Unsupported [[mixins]] entry in neoforge.mods.toml: $trimmed")
                }
                trimmed.startsWith("[[dependencies.") -> {
                    inMixins = false
                    inDep = true
                    depModId = null
                    outLines += rawLine
                }
                trimmed.startsWith("[[") -> {
                    inMixins = false
                    inDep = false
                    depModId = null
                    outLines += rawLine
                }
                trimmed.startsWith("[") -> {
                    inMixins = false
                    outLines += rawLine
                }
                Regex("""^loaderVersion[ \t]*=""").containsMatchIn(trimmed) -> {
                    outLines += "loaderVersion=\"[47,)\""
                }
                inDep && Regex("""^modId[ \t]*=[ \t]*["']neoforge["']""").containsMatchIn(trimmed) -> {
                    depModId = "neoforge"
                    outLines += rawLine.replace(Regex("""(["'])neoforge\1"""), "\"forge\"")
                }
                inDep && Regex("""^modId[ \t]*=[ \t]*["']minecraft["']""").containsMatchIn(trimmed) -> {
                    depModId = "minecraft"
                    outLines += rawLine
                }
                inDep && Regex("""^type[ \t]*=[ \t]*["']required["']""").containsMatchIn(trimmed) -> {
                    val indent = rawLine.takeWhile { it == ' ' || it == '\t' }
                    outLines += "${indent}mandatory=true"
                }
                inDep && Regex("""^type[ \t]*=[ \t]*["']optional["']""").containsMatchIn(trimmed) -> {
                    val indent = rawLine.takeWhile { it == ' ' || it == '\t' }
                    outLines += "${indent}mandatory=false"
                }
                inDep && Regex("""^type[ \t]*=[ \t]*["'](?:incompatible|discouraged)["']""").containsMatchIn(trimmed) -> {
                    throw IllegalArgumentException("Unsupported NeoForge dependency type in 1.20.1 mods.toml: $trimmed")
                }
                inDep && depModId == "neoforge" && Regex("""^versionRange[ \t]*=""").containsMatchIn(trimmed) -> {
                    val indent = rawLine.takeWhile { it == ' ' || it == '\t' }
                    outLines += "${indent}versionRange=\"[47,)\""
                }
                inDep && depModId == "minecraft" && Regex("""^versionRange[ \t]*=""").containsMatchIn(trimmed) -> {
                    val indent = rawLine.takeWhile { it == ' ' || it == '\t' }
                    outLines += "${indent}versionRange=\"[1.20.1,1.21)\""
                }
                else -> outLines += rawLine
            }
        }
        return outLines.joinToString(nl)
    }
}

internal fun readGradleProperties(project: Path): Map<String, String> {
    val file = project.resolve("gradle.properties")
    if (!file.isRegularFile(NOFOLLOW_LINKS)) return emptyMap()
    val map = linkedMapOf<String, String>()
    val re = Regex("""^[ \t]*([A-Za-z_][A-Za-z_0-9.-]*)[ \t]*=[ \t]*(.*?)[ \t]*$""")
    file.readText().lineSequence().forEach { line ->
        if (line.trimStart().startsWith('#')) return@forEach
        re.matchEntire(line)?.let { map[it.groupValues[1]] = it.groupValues[2] }
    }
    return map
}

internal fun expandGradlePlaceholders(raw: String, props: Map<String, String>): String {
    val re = Regex("""\$\{([A-Za-z0-9_.-]+)\}""")
    var current = raw
    repeat(3) {
        val next = re.replace(current) { m -> props[m.groupValues[1]] ?: m.value }
        if (next == current) return current
        current = next
    }
    return current
}
