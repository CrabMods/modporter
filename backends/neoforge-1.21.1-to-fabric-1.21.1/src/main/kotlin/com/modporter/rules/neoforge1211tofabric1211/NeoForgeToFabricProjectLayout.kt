package com.modporter.rules.neoforge1211tofabric1211

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.relativeTo

/**
 * Discovers a NeoForge 1.21.1 Gradle project's layout, metadata (`neoforge.mods.toml`),
 * access transformers, coremods, mixin configs, and source/resource roots.
 */
internal object NeoForgeToFabricProjectLayout {
    data class ModTomlEntry(
        val modId: String,
        val version: String?,
        val displayName: String,
        val description: String,
        val authors: List<String>,
        val license: String?,
        val logoFile: String?,
        val issueTrackerUrl: String?,
        val displayUrl: String?,
    )

    data class ModTomlDependency(
        val modId: String,
        val type: String, // required, optional, incompatible, discouraged
        val versionRange: String?,
        val side: String, // BOTH, CLIENT, SERVER
    )

    data class ParsedNeoForgeModsToml(
        val license: String?,
        val issueTrackerUrl: String?,
        val displayUrl: String?,
        val mods: List<ModTomlEntry>,
        val dependenciesByMod: Map<String, List<ModTomlDependency>>,
        val mixins: List<String>,
        val accessTransformers: List<String>,
    )

    data class ProjectInfo(
        val root: Path,
        val javaRoots: List<Path>,
        val resourceRoots: List<Path>,
        val buildGradle: Path?,
        val buildGradleText: String?,
        val isKotlinDsl: Boolean,
        val modsToml: Path?,
        val parsedToml: ParsedNeoForgeModsToml?,
        val accessTransformers: List<Path>,
        val coremodsJson: Path?,
        val properties: Map<String, String>,
    ) {
        val primaryJavaRoot: Path
            get() = javaRoots.firstOrNull() ?: root.resolve("src/main/java")

        val primaryResourceRoot: Path
            get() = resourceRoots.firstOrNull() ?: root.resolve("src/main/resources")

        val primaryModId: String?
            get() = parsedToml?.mods?.firstOrNull()?.modId ?: properties["mod_id"]

        val explicitBuildVersion: String?
            get() = extractGradleLiteralAssignment(buildGradleText, "version")

        val explicitBuildGroup: String?
            get() = extractGradleLiteralAssignment(buildGradleText, "group")

        val allJavaFiles: List<Path>
            get() = javaRoots.filter { it.isDirectory() }.flatMap { dir ->
                Files.walk(dir).use { stream ->
                    stream.filter { it.isRegularFile() && it.extension == "java" }
                        .sorted()
                        .toList()
                }
            }.distinct()

        val mixinConfigs: List<Path>
            get() {
                val found = linkedSetOf<Path>()
                val declared = parsedToml?.mixins.orEmpty()
                for (name in declared) {
                    for (res in resourceRoots) {
                        val candidate = res.resolve(name)
                        if (candidate.isRegularFile()) found.add(candidate)
                    }
                }
                for (res in resourceRoots) {
                    if (!res.isDirectory()) continue
                    Files.list(res).use { stream ->
                        stream.filter { it.isRegularFile() && it.fileName.toString().endsWith(".mixins.json") }
                            .sorted()
                            .forEach { found.add(it) }
                    }
                }
                return found.toList()
            }

        fun relativeUnix(path: Path): String =
            path.toAbsolutePath().normalize().relativeTo(root.toAbsolutePath().normalize()).toString().replace('\\', '/')
    }

    fun parseProperties(projectDir: Path): Map<String, String> {
        val propsFile = projectDir.resolve("gradle.properties")
        if (!propsFile.isRegularFile()) return emptyMap()
        val result = linkedMapOf<String, String>()
        for (raw in propsFile.readText().lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) continue
            val eq = line.indexOf('=').takeIf { it >= 0 } ?: line.indexOf(':')
            if (eq <= 0) continue
            result[line.substring(0, eq).trim()] = line.substring(eq + 1).trim()
        }
        return result
    }

    private fun unquoteToml(raw: String): String {
        val t = raw.trim()
        if (t.length >= 2 && ((t.startsWith("\"") && t.endsWith("\"")) || (t.startsWith("'") && t.endsWith("'")))) {
            return t.substring(1, t.length - 1)
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
                .replace("\\n", "\n")
        }
        return t
    }

    private fun stripTomlComment(line: String): String {
        var inDouble = false
        var inSingle = false
        var escaped = false
        for (i in line.indices) {
            val c = line[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (inDouble && c == '\\') {
                escaped = true
                continue
            }
            if (c == '"' && !inSingle) inDouble = !inDouble
            else if (c == '\'' && !inDouble) inSingle = !inSingle
            else if (c == '#' && !inDouble && !inSingle) return line.substring(0, i)
        }
        return line
    }

    fun parseModsToml(text: String, props: Map<String, String> = emptyMap()): ParsedNeoForgeModsToml {
        fun interpolate(value: String): String =
            Regex("""\$\{\s*([A-Za-z0-9_.-]+)\s*}""").replace(value) { m -> props[m.groupValues[1]] ?: m.value }

        var section = ""
        val rootFields = linkedMapOf<String, String>()
        val modTables = mutableListOf<MutableMap<String, String>>()
        val depTables = mutableListOf<Pair<String, MutableMap<String, String>>>()
        val mixins = mutableListOf<String>()
        val ats = mutableListOf<String>()

        var multilineKey: String? = null
        var multilineDelim: String? = null
        var multilineTarget: MutableMap<String, String>? = null
        val multilineBuf = StringBuilder()

        for (rawLine in text.lineSequence()) {
            if (multilineKey != null && multilineDelim != null) {
                val endIdx = rawLine.indexOf(multilineDelim)
                if (endIdx >= 0) {
                    multilineBuf.append(rawLine.substring(0, endIdx))
                    multilineTarget?.put(multilineKey, interpolate(multilineBuf.toString().trim()))
                    multilineKey = null
                    multilineDelim = null
                    multilineTarget = null
                    multilineBuf.setLength(0)
                } else {
                    multilineBuf.append(rawLine).append('\n')
                }
                continue
            }
            val line = stripTomlComment(rawLine).trim()
            if (line.isEmpty()) continue
            if (line.startsWith("[[") && line.endsWith("]]")) {
                section = line.substring(2, line.length - 2).trim()
                if (section == "mods") {
                    modTables.add(linkedMapOf())
                } else if (section.startsWith("dependencies.")) {
                    val modId = section.removePrefix("dependencies.").trim().let(::unquoteToml)
                    depTables.add(modId to linkedMapOf())
                } else if (section == "mixins") {
                    // handled below
                } else if (section == "accessTransformers") {
                    // handled below
                }
                continue
            }
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length - 1).trim()
                continue
            }
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim()
            val rawVal = line.substring(eq + 1).trim()

            val targetMap: MutableMap<String, String>? = when {
                section.isEmpty() -> rootFields
                section == "mods" -> modTables.lastOrNull()
                section.startsWith("dependencies.") -> depTables.lastOrNull()?.second
                else -> null
            }

            val delim = when {
                rawVal.startsWith("\"\"\"") -> "\"\"\""
                rawVal.startsWith("'''") -> "'''"
                else -> null
            }
            if (delim != null) {
                val rest = rawVal.substring(3)
                val close = rest.indexOf(delim)
                if (close >= 0) {
                    targetMap?.put(key, interpolate(rest.substring(0, close).trim()))
                } else {
                    multilineKey = key
                    multilineDelim = delim
                    multilineTarget = targetMap
                    multilineBuf.append(rest).append('\n')
                }
                continue
            }

            val value = interpolate(unquoteToml(rawVal))
            when {
                section == "mixins" && key == "config" -> mixins.add(value)
                section == "accessTransformers" && key == "file" -> ats.add(value)
                else -> targetMap?.put(key, value)
            }
        }

        val rootLicense = rootFields["license"]?.takeIf { it.isNotBlank() && !it.contains("\${") }
        val rootIssueUrl = rootFields["issueTrackerURL"]
        val rootDisplayUrl = rootFields["displayURL"]

        val mods = modTables.mapNotNull { tbl ->
            val modId = tbl["modId"]?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val authors = tbl["authors"]
                ?.split(',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
            ModTomlEntry(
                modId = modId,
                version = tbl["version"]?.takeIf { it.isNotBlank() && !it.contains("\${") }
                    ?: props["mod_version"]?.takeIf { it.isNotBlank() }
                    ?: props["version"]?.takeIf { it.isNotBlank() },
                displayName = tbl["displayName"]?.takeIf { it.isNotBlank() } ?: modId,
                description = tbl["description"] ?: "",
                authors = authors,
                license = tbl["license"]?.takeIf { it.isNotBlank() && !it.contains("\${") } ?: rootLicense,
                logoFile = tbl["logoFile"]?.takeIf { it.isNotBlank() },
                issueTrackerUrl = tbl["issueTrackerURL"] ?: rootIssueUrl,
                displayUrl = tbl["displayURL"] ?: rootDisplayUrl,
            )
        }

        val depsByMod = linkedMapOf<String, MutableList<ModTomlDependency>>()
        for ((modId, tbl) in depTables) {
            val depModId = tbl["modId"]?.takeIf { it.isNotBlank() } ?: continue
            val type = tbl["type"]?.lowercase()
                ?: if (tbl["mandatory"]?.lowercase() == "true") "required" else "optional"
            depsByMod.computeIfAbsent(modId) { mutableListOf() }.add(
                ModTomlDependency(
                    modId = depModId,
                    type = type,
                    versionRange = tbl["versionRange"]?.takeIf { it.isNotBlank() },
                    side = tbl["side"]?.uppercase() ?: "BOTH",
                )
            )
        }

        return ParsedNeoForgeModsToml(
            license = rootLicense,
            issueTrackerUrl = rootIssueUrl,
            displayUrl = rootDisplayUrl,
            mods = mods,
            dependenciesByMod = depsByMod,
            mixins = mixins.distinct(),
            accessTransformers = ats.distinct(),
        )
    }

    private fun extractGradleLiteralAssignment(buildText: String?, key: String): String? {
        if (buildText.isNullOrBlank()) return null
        val rx = Regex("""(?m)^\s*(?:project\.)?${Regex.escape(key)}(?:\s*=\s*|\s+)['"]([^'"$\r\n]+)['"]""")
        return rx.find(buildText)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun inspect(projectDir: Path): ProjectInfo {
        val root = projectDir.toAbsolutePath().normalize()
        val groovyBuild = root.resolve("build.gradle")
        val ktsBuild = root.resolve("build.gradle.kts")
        val buildGradle = when {
            groovyBuild.isRegularFile() -> groovyBuild
            ktsBuild.isRegularFile() -> ktsBuild
            else -> null
        }
        val buildText = buildGradle?.readText()
        val props = parseProperties(root)

        val javaRoots = listOf(root.resolve("src/main/java")).filter { it.isDirectory() }
            .ifEmpty { listOf(root.resolve("src/main/java")) }
        val resRoots = listOf(root.resolve("src/main/resources"), root.resolve("src/generated/resources"))
            .filter { it.isDirectory() }
            .ifEmpty { listOf(root.resolve("src/main/resources")) }
        val metadataSearchRoots = (resRoots + listOf(root.resolve("src/main/templates"))).distinct()

        val modsToml = metadataSearchRoots.map { it.resolve("META-INF/neoforge.mods.toml") }.firstOrNull { it.isRegularFile() }
        val parsedToml = modsToml?.let { parseModsToml(it.readText(), props) }

        val ats = linkedSetOf<Path>()
        for (decl in parsedToml?.accessTransformers.orEmpty()) {
            metadataSearchRoots.map { it.resolve(decl) }.firstOrNull { it.isRegularFile() }?.let { ats.add(it) }
        }
        metadataSearchRoots.map { it.resolve("META-INF/accesstransformer.cfg") }.firstOrNull { it.isRegularFile() }?.let { ats.add(it) }

        val coremods = metadataSearchRoots.map { it.resolve("META-INF/coremods.json") }.firstOrNull { it.isRegularFile() }

        return ProjectInfo(
            root = root,
            javaRoots = javaRoots,
            resourceRoots = resRoots,
            buildGradle = buildGradle,
            buildGradleText = buildText,
            isKotlinDsl = buildGradle?.fileName?.toString() == "build.gradle.kts",
            modsToml = modsToml,
            parsedToml = parsedToml,
            accessTransformers = ats.toList(),
            coremodsJson = coremods,
            properties = props,
        )
    }

    fun isNeoForgeProject(projectDir: Path): Boolean {
        val root = projectDir.toAbsolutePath().normalize()
        val hasBuild = root.resolve("build.gradle").isRegularFile() || root.resolve("build.gradle.kts").isRegularFile()
        if (!hasBuild) return false
        val info = inspect(root)
        if (info.modsToml != null) return true
        val txt = info.buildGradleText ?: return false
        return txt.contains("net.neoforged.moddev") ||
            txt.contains("net.neoforged.gradle") ||
            txt.contains("neoforge_version") ||
            txt.contains("neo_version")
    }
}
