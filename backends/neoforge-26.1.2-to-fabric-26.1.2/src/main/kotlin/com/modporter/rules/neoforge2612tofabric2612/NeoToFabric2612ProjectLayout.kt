package com.modporter.rules.neoforge2612tofabric2612

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Inspects a NeoForge 26.1.2 project layout: Gradle scripts, `gradle.properties`,
 * `META-INF/neoforge.mods.toml`, mixin configs, `META-INF/accesstransformer.cfg`,
 * NeoForge biome modifier JSONs, and source/resource roots.
 *
 * Strictly fail-closed: never invents default values for `modId`, `version`, or `license`.
 */
internal object NeoToFabric2612ProjectLayout {
    data class DependencyDecl(
        val modId: String,
        val required: Boolean,
        val versionRange: String,
        val side: String,
    )

    data class NeoForgeModMetadata(
        val modId: String,
        val version: String,
        val displayName: String,
        val description: String,
        val authors: List<String>,
        val license: String,
        val modLoader: String,
        val logoFile: String?,
        val displayURL: String?,
        val issueTrackerURL: String?,
        val mixinConfigs: List<String>,
        val accessTransformers: List<String>,
        val dependencies: List<DependencyDecl>,
        val modsBlockCount: Int,
    )

    data class MixinDeclaration(
        val configName: String,
        val configPath: Path?,
        val packageName: String?,
        val required: Boolean,
        val commonMixins: List<String>,
        val clientMixins: List<String>,
        val serverMixins: List<String>,
    )

    data class ProjectInfo(
        val root: Path,
        val buildFile: Path?,
        val isKotlinDsl: Boolean,
        val buildGradleText: String?,
        val appliedGradleFiles: List<Path>,
        val settingsFile: Path?,
        val javaRoots: List<Path>,
        val resourceRoots: List<Path>,
        val hasGeneratedResources: Boolean,
        val modsTomlFile: Path?,
        val metadata: NeoForgeModMetadata?,
        val modsTomlParseError: String?,
        val mixinDeclarations: List<MixinDeclaration>,
        val accessTransformerFiles: List<Path>,
        val biomeModifierFiles: List<Path>,
        val properties: Map<String, String>,
    ) {
        val primaryJavaRoot: Path get() = javaRoots.firstOrNull() ?: root.resolve("src/main/java")
        val primaryResourceRoot: Path get() = root.resolve("src/main/resources")

        val allJavaFiles: List<Path> by lazy {
            javaRoots.filter { it.isDirectory() }
                .flatMap { dir ->
                    Files.walk(dir).use { s ->
                        s.filter { it.isRegularFile() && it.fileName.toString().endsWith(".java") }
                            .toList()
                    }
                }
                .distinctBy { it.toAbsolutePath().normalize() }
                .sortedBy { it.toString() }
        }
    }

    private val SRC_DIR_RX = Regex("""(java|resources)\.srcDir[s]?\s*\(?\s*['"]([^'"]+)['"]\s*\)?""")
    private val AT_FILE_RX = Regex("""accessTransformers\.from\s*\(\s*file\s*\(\s*['"]([^'"]+)['"]\s*\)\s*\)""")
    private val APPLY_FROM_RX = Regex("""apply\s+from\s*:\s*['"]([^'"]+\.gradle(?:\.kts)?)['"]""")

    fun parseProperties(root: Path): Map<String, String> {
        val f = root.resolve("gradle.properties")
        if (!f.isRegularFile()) return emptyMap()
        val out = linkedMapOf<String, String>()
        for (raw in f.readText().lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) continue
            val eq = line.indexOf('=').takeIf { it >= 0 } ?: line.indexOf(':')
            if (eq <= 0) continue
            out[line.substring(0, eq).trim()] = line.substring(eq + 1).trim()
        }
        return out
    }

    fun inspect(projectDir: Path): ProjectInfo {
        val root = projectDir.toAbsolutePath().normalize()
        val buildGroovy = root.resolve("build.gradle")
        val buildKts = root.resolve("build.gradle.kts")
        val buildFile = when {
            buildGroovy.isRegularFile() -> buildGroovy
            buildKts.isRegularFile() -> buildKts
            else -> null
        }
        val isKotlinDsl = buildFile?.fileName?.toString() == "build.gradle.kts"
        val buildText = buildFile?.readText()
        val settingsFile = listOf("settings.gradle", "settings.gradle.kts")
            .map { root.resolve(it) }
            .firstOrNull { it.isRegularFile() }

        val javaRels = linkedSetOf("src/main/java")
        val resRels = linkedSetOf("src/main/resources")
        val hasGenerated = root.resolve("src/main/generated").isDirectory() || root.resolve("src/generated/resources").isDirectory()
        if (root.resolve("src/main/generated").isDirectory()) resRels.add("src/main/generated")
        if (root.resolve("src/generated/resources").isDirectory()) resRels.add("src/generated/resources")
        if (root.resolve("src/main/templates").isDirectory()) resRels.add("src/main/templates")
        val appliedGradleFiles = mutableListOf<Path>()
        if (buildText != null) {
            for (m in APPLY_FROM_RX.findAll(buildText)) {
                val rel = m.groupValues[1].trim()
                val f = root.resolve(rel).toAbsolutePath().normalize()
                if (f.isRegularFile() && f.startsWith(root)) appliedGradleFiles.add(f)
            }
            for (m in SRC_DIR_RX.findAll(buildText)) {
                val target = if (m.groupValues[1] == "java") javaRels else resRels
                val rel = m.groupValues[2].trim()
                if (rel.isNotEmpty()) target.add(rel)
            }
        }
        val javaRoots = javaRels.map { root.resolve(it) }.filter { it.isDirectory() }.ifEmpty { listOf(root.resolve("src/main/java")) }
        val resRoots = resRels.map { root.resolve(it) }.filter { it.isDirectory() }.ifEmpty { listOf(root.resolve("src/main/resources")) }

        val props = parseProperties(root)
        val modsToml = resRoots.map { it.resolve("META-INF/neoforge.mods.toml") }.firstOrNull { it.isRegularFile() }
        var metadata: NeoForgeModMetadata? = null
        var parseError: String? = null
        val mixins = mutableListOf<MixinDeclaration>()

        if (modsToml != null) {
            val parsed = runCatching { parseNeoForgeModsToml(modsToml.readText(), props) }
            if (parsed.isFailure) {
                parseError = parsed.exceptionOrNull()?.message ?: "Invalid META-INF/neoforge.mods.toml"
            } else {
                metadata = parsed.getOrThrow()
                for (cfgName in metadata.mixinConfigs) {
                    val cfgPath = resRoots.map { it.resolve(cfgName) }.firstOrNull { it.isRegularFile() }
                    val cfgObj = cfgPath?.let { p -> runCatching { Json.parseToJsonElement(p.readText()).jsonObject }.getOrNull() }
                    mixins.add(
                        MixinDeclaration(
                            configName = cfgName,
                            configPath = cfgPath,
                            packageName = (cfgObj?.get("package") as? JsonPrimitive)?.takeIf { it.isString }?.content,
                            required = cfgObj?.get("required")?.jsonPrimitive?.booleanOrNull ?: true,
                            commonMixins = (cfgObj?.get("mixins") as? JsonArray)
                                ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }.orEmpty(),
                            clientMixins = (cfgObj?.get("client") as? JsonArray)
                                ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }.orEmpty(),
                            serverMixins = (cfgObj?.get("server") as? JsonArray)
                                ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }.orEmpty(),
                        )
                    )
                }
            }
        }

        val atFiles = linkedSetOf<Path>()
        for (rel in metadata?.accessTransformers.orEmpty()) {
            resRoots.map { it.resolve(rel) }.firstOrNull { it.isRegularFile() }?.let { atFiles.add(it.toAbsolutePath().normalize()) }
        }
        if (buildText != null) {
            for (m in AT_FILE_RX.findAll(buildText)) {
                val cand = root.resolve(m.groupValues[1].trim())
                if (cand.isRegularFile()) atFiles.add(cand.toAbsolutePath().normalize())
            }
        }
        resRoots.map { it.resolve("META-INF/accesstransformer.cfg") }
            .firstOrNull { it.isRegularFile() }
            ?.let { atFiles.add(it.toAbsolutePath().normalize()) }

        val biomeMods = mutableListOf<Path>()
        for (resRoot in resRoots) {
            val dataDir = resRoot.resolve("data")
            if (!dataDir.isDirectory()) continue
            Files.walk(dataDir).use { stream ->
                stream.filter { p ->
                    p.isRegularFile() &&
                        p.fileName.toString().endsWith(".json") &&
                        p.toString().replace('\\', '/').contains("/neoforge/biome_modifier/")
                }.forEach { biomeMods.add(it.toAbsolutePath().normalize()) }
            }
        }

        return ProjectInfo(
            root = root,
            buildFile = buildFile,
            isKotlinDsl = isKotlinDsl,
            buildGradleText = buildText,
            appliedGradleFiles = appliedGradleFiles.distinct(),
            settingsFile = settingsFile,
            javaRoots = javaRoots,
            resourceRoots = resRoots,
            hasGeneratedResources = hasGenerated,
            modsTomlFile = modsToml,
            metadata = metadata,
            modsTomlParseError = parseError,
            mixinDeclarations = mixins,
            accessTransformerFiles = atFiles.toList(),
            biomeModifierFiles = biomeMods.distinct().sortedBy { it.toString() },
            properties = props,
        )
    }

    fun isNeoForgeProject(projectDir: Path): Boolean {
        val root = projectDir.toAbsolutePath().normalize()
        if (!root.resolve("build.gradle").isRegularFile() && !root.resolve("build.gradle.kts").isRegularFile()) {
            return false
        }
        val info = inspect(root)
        return info.modsTomlFile != null || (info.buildGradleText?.contains("net.neoforged.moddev") == true)
    }

    fun resolvePropertyTemplate(raw: String, props: Map<String, String>): String {
        val rx = Regex("""\$\{\s*(?:project\.)?([A-Za-z0-9_.-]+)\s*\}""")
        return rx.replace(raw) { m ->
            val key = m.groupValues[1]
            props[key] ?: when (key) {
                "version", "file.jarVersion" -> props["version"] ?: props["mod_version"]
                else -> null
            } ?: m.value
        }
    }

    /**
     * Parses NeoForge `META-INF/neoforge.mods.toml` cleanly (handling single-line strings,
     * multi-line `'''...'''` and `"""..."""`, comments, `[[mods]]`, `[[mixins]]`,
     * `[[accessTransformers]]`, and `[[dependencies.<modId>]]`).
     */
    fun parseNeoForgeModsToml(text: String, props: Map<String, String>): NeoForgeModMetadata {
        val top = linkedMapOf<String, String>()
        val mods = mutableListOf<MutableMap<String, String>>()
        val mixins = mutableListOf<MutableMap<String, String>>()
        val ats = mutableListOf<MutableMap<String, String>>()
        val deps = mutableListOf<Pair<String, MutableMap<String, String>>>()

        var currentMap: MutableMap<String, String> = top
        val lines = text.split(Regex("""\r?\n"""))
        var i = 0
        while (i < lines.size) {
            val raw = lines[i]
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                i++
                continue
            }
            val headerCandidate = trimmed.substringBefore('#').trim()
            if (headerCandidate.startsWith("[[") && headerCandidate.endsWith("]]")) {
                val section = headerCandidate.removePrefix("[[").removeSuffix("]]").trim()
                val m = linkedMapOf<String, String>()
                when {
                    section == "mods" -> mods.add(m)
                    section == "mixins" -> mixins.add(m)
                    section == "accessTransformers" -> ats.add(m)
                    section.startsWith("dependencies.") -> deps.add(section.removePrefix("dependencies.").trim('"', '\'') to m)
                }
                currentMap = m
                i++
                continue
            }
            if (headerCandidate.startsWith("[") && headerCandidate.endsWith("]")) {
                // Other table section: isolate so keys don't pollute previous table
                currentMap = linkedMapOf()
                i++
                continue
            }
            val eq = trimmed.indexOf('=')
            if (eq <= 0) {
                i++
                continue
            }
            val key = trimmed.substring(0, eq).trim().trim('"', '\'')
            val rhs = trimmed.substring(eq + 1).trim()
            val value: String
            if (rhs.startsWith("'''") || rhs.startsWith("\"\"\"")) {
                val delim = rhs.substring(0, 3)
                val afterOpen = rhs.substring(3)
                val closeIdx = afterOpen.indexOf(delim)
                if (closeIdx >= 0) {
                    value = afterOpen.substring(0, closeIdx)
                } else {
                    val sb = StringBuilder()
                    if (afterOpen.isNotEmpty()) sb.appendLine(afterOpen)
                    i++
                    while (i < lines.size) {
                        val ln = lines[i]
                        val idx = ln.indexOf(delim)
                        if (idx >= 0) {
                            sb.append(ln.substring(0, idx))
                            break
                        }
                        sb.appendLine(ln)
                        i++
                    }
                    value = sb.toString().trim('\r', '\n')
                }
            } else {
                value = parseTomlScalar(rhs)
            }
            currentMap[key] = value
            i++
        }

        val firstMod = mods.firstOrNull().orEmpty()
        val rawModId = firstMod["modId"].orEmpty()
        val modId = resolvePropertyTemplate(rawModId, props).trim()
        val rawVersion = firstMod["version"].orEmpty().trim()
        val version = resolvePropertyTemplate(rawVersion, props).trim()
        val displayName = resolvePropertyTemplate(firstMod["displayName"].orEmpty(), props).trim()
        val description = resolvePropertyTemplate(firstMod["description"].orEmpty(), props).trim()
        val authorsRaw = resolvePropertyTemplate(firstMod["authors"].orEmpty(), props).trim()
        val authors = authorsRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val license = resolvePropertyTemplate(top["license"].orEmpty(), props).trim()
        val modLoader = resolvePropertyTemplate(top["modLoader"].orEmpty(), props).trim()
        val logoFile = firstMod["logoFile"]?.let { resolvePropertyTemplate(it, props).trim() }?.takeIf { it.isNotEmpty() }
        val displayURL = firstMod["displayURL"]?.let { resolvePropertyTemplate(it, props).trim() }?.takeIf { it.isNotEmpty() }
        val issueTrackerURL = top["issueTrackerURL"]?.let { resolvePropertyTemplate(it, props).trim() }?.takeIf { it.isNotEmpty() }

        val mixinConfigs = mixins.mapNotNull { it["config"]?.let { c -> resolvePropertyTemplate(c, props).trim() }?.takeIf { c -> c.isNotEmpty() } }
        val atList = ats.mapNotNull { it["file"]?.let { f -> resolvePropertyTemplate(f, props).trim() }?.takeIf { f -> f.isNotEmpty() } }
        val depList = deps.mapNotNull { (_, dm) ->
            val depModId = dm["modId"]?.trim().orEmpty()
            if (depModId.isEmpty()) return@mapNotNull null
            val typeStr = dm["type"]?.trim()?.lowercase()
            val mandatoryStr = dm["mandatory"]?.trim()?.lowercase()
            val required = when {
                typeStr != null -> typeStr == "required"
                mandatoryStr != null -> mandatoryStr == "true"
                else -> true
            }
            DependencyDecl(
                modId = depModId,
                required = required,
                versionRange = resolvePropertyTemplate(dm["versionRange"].orEmpty(), props).trim(),
                side = dm["side"]?.trim()?.uppercase() ?: "BOTH",
            )
        }

        return NeoForgeModMetadata(
            modId = modId,
            version = version,
            displayName = displayName,
            description = description,
            authors = authors,
            license = license,
            modLoader = modLoader,
            logoFile = logoFile,
            displayURL = displayURL,
            issueTrackerURL = issueTrackerURL,
            mixinConfigs = mixinConfigs,
            accessTransformers = atList,
            dependencies = depList,
            modsBlockCount = mods.size,
        )
    }

    private fun parseTomlScalar(rhs: String): String {
        val s = rhs.trim()
        if (s.startsWith("\"")) {
            val sb = StringBuilder()
            var i = 1
            while (i < s.length) {
                val c = s[i]
                if (c == '\\' && i + 1 < s.length) {
                    val n = s[++i]
                    when (n) {
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        else -> sb.append(n)
                    }
                } else if (c == '"') {
                    break
                } else {
                    sb.append(c)
                }
                i++
            }
            return sb.toString()
        }
        if (s.startsWith("'")) {
            val end = s.indexOf('\'', 1)
            return if (end >= 1) s.substring(1, end) else s.removePrefix("'")
        }
        // Unquoted boolean/number: strip trailing comment
        return s.substringBefore('#').trim()
    }
}
