package com.modporter.rules.fabric1211toneoforge1211

import java.io.IOException
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.path.relativeTo

/**
 * Discovers a Fabric 1.21.1 Gradle project's source roots (including splitEnvironmentSourceSets),
 * resource roots, metadata, entrypoints, mapping mode, access wideners, and mixin configurations
 * without mod-specific logic.
 */
internal object FabricToNeoForge1211ProjectLayout {
    enum class MappingMode { YARN, OFFICIAL, UNKNOWN, AMBIGUOUS }

    data class MixinDeclaration(
        val configName: String,
        val environment: String,
        val configPath: Path?,
        val packageName: String?,
        val pluginClass: String?,
        val refmap: String?,
        val required: Boolean,
        val commonMixins: List<String>,
        val clientMixins: List<String>,
        val serverMixins: List<String>,
    )

    data class FabricMetadata(
        val id: String,
        val version: String?,
        val name: String,
        val description: String,
        val authors: List<String>,
        val license: String?,
        val homepage: String?,
        val sources: String?,
        val issues: String?,
        val icon: String?,
        val environment: String,
        val mainEntrypoints: List<String>,
        val clientEntrypoints: List<String>,
        val serverEntrypoints: List<String>,
        val otherEntrypoints: Map<String, List<String>>,
        val accessWidener: String?,
        val depends: Map<String, String>,
        val suggests: Map<String, String>,
        val rawMixins: List<String>,
        val languageAdapters: Map<String, String> = emptyMap(),
        val jars: List<String> = emptyList(),
        val nonDefaultEntrypointAdapters: List<String> = emptyList(),
        val hasLoomInjectedInterfaces: Boolean = false,
    ) {
        /** NeoForge FML requires modId to match ^[a-z][a-z0-9_]{1,63}$ (hyphens are invalid). */
        val neoForgeId: String
            get() = normalizeNeoForgeModId(id)
    }

    fun normalizeNeoForgeModId(rawId: String): String {
        val sanitized = rawId.trim().lowercase().replace('-', '_')
            .replace(Regex("[^a-z0-9_]"), "_")
        val prefixed = if (sanitized.isNotEmpty() && sanitized[0] in 'a'..'z') sanitized else "m_$sanitized"
        return if (prefixed.length >= 2) prefixed.take(64) else "${prefixed}_mod"
    }

    data class ProjectInfo(
        val root: Path,
        val javaRoots: List<Path>,
        val allJavaFiles: List<Path>,
        val resourceRoots: List<Path>,
        val hasSplitClientSources: Boolean,
        val fabricModJson: Path?,
        val metadata: FabricMetadata?,
        val mappingMode: MappingMode,
        val mixinDeclarations: List<MixinDeclaration>,
        val properties: Map<String, String>,
        val buildGradleText: String?,
        val hasBuildGradleKts: Boolean,
    ) {
        val primaryJavaRoot: Path
            get() = javaRoots.firstOrNull() ?: root.resolve("src/main/java")

        val primaryResourceRoot: Path
            get() = resourceRoots.firstOrNull() ?: root.resolve("src/main/resources")

        fun relativeUnix(path: Path): String =
            path.toAbsolutePath().normalize().relativeTo(root.toAbsolutePath().normalize()).toString().replace('\\', '/')
    }

    private val SRC_DIR_PLUS_EQ = Regex(
        """(?m)^\s*sourceSets\.(?:main|client)\.(java|resources)\.srcDirs\s*\+=\s*(?:\[\s*)?([^\]\r\n]+?)(?:\s*\])?\s*$"""
    )
    private val QUOTED_LITERAL = Regex("""['"]([^'"]+)['"]""")

    fun parseProperties(projectDir: Path, files: Fabric1211ProjectFiles = Fabric1211ProjectFiles(projectDir)): Map<String, String> {
        val propsFile = projectDir.resolve("gradle.properties")
        if (!files.exists(propsFile)) return emptyMap()
        val result = linkedMapOf<String, String>()
        for (raw in files.read(propsFile).lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) continue
            val eq = line.indexOf('=').takeIf { it >= 0 } ?: line.indexOf(':')
            if (eq <= 0) continue
            result[line.substring(0, eq).trim()] = line.substring(eq + 1).trim()
        }
        return result
    }

    fun detectMappingMode(buildText: String?): MappingMode {
        if (buildText == null) return MappingMode.UNKNOWN
        val stripped = buildText.lineSequence()
            .filterNot { it.trimStart().startsWith("//") }
            .joinToString("\n")
        val hasYarn = Regex("""\bmappings\s*\(?\s*['"]net\.fabricmc:yarn:""").containsMatchIn(stripped)
        val hasOfficial = Regex("""\bofficialMojangMappings\s*\(\s*\)""").containsMatchIn(stripped)
        return when {
            hasYarn && hasOfficial -> MappingMode.AMBIGUOUS
            hasYarn -> MappingMode.YARN
            hasOfficial -> MappingMode.OFFICIAL
            else -> MappingMode.UNKNOWN
        }
    }

    private fun extractEntrypointList(obj: JsonObject?, key: String, props: Map<String, String>): List<String> {
        val arr = obj?.get(key) as? JsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            when (el) {
                is JsonPrimitive -> resolvePropertyTemplate(el.content, props)
                is JsonObject -> el["value"]?.jsonPrimitive?.content?.let { resolvePropertyTemplate(it, props) }
                else -> null
            }
        }
    }

    private fun extractNonDefaultEntrypointAdapters(epObj: JsonObject?): List<String> {
        if (epObj == null) return emptyList()
        val adapters = mutableListOf<String>()
        for ((_, v) in epObj) {
            val arr = v as? JsonArray ?: continue
            for (el in arr) {
                if (el is JsonObject) {
                    val adapter = el["adapter"]?.jsonPrimitive?.content?.trim()
                    if (!adapter.isNullOrEmpty() && adapter != "default") {
                        adapters.add(adapter)
                    }
                }
            }
        }
        return adapters
    }

    private fun extractStringMap(obj: JsonObject?, key: String): Map<String, String> {
        val mapObj = obj?.get(key) as? JsonObject ?: return emptyMap()
        val out = linkedMapOf<String, String>()
        for ((k, v) in mapObj) {
            when (v) {
                is JsonPrimitive -> out[k] = v.content
                is JsonArray -> out[k] = v.mapNotNull { (it as? JsonPrimitive)?.content }.joinToString(" || ")
                else -> {}
            }
        }
        return out
    }

    fun resolvePropertyTemplate(raw: String, props: Map<String, String>): String {
        val expanded = linkedMapOf<String, String>()
        expanded.putAll(props)
        props["mod_version"]?.let { expanded.putIfAbsent("version", it) }
        props["mod_id"]?.let { expanded.putIfAbsent("id", it) }
        props["mod_name"]?.let { expanded.putIfAbsent("name", it) }
        props["mod_desc"]?.let { expanded.putIfAbsent("description", it) }
        props["mod_description"]?.let { expanded.putIfAbsent("description", it) }
        var out = raw
        Regex("""\$\{([A-Za-z0-9_.-]+)\}""").findAll(raw).forEach { m ->
            val key = m.groupValues[1]
            val value = expanded[key]
            if (value != null) {
                out = out.replace(m.value, value)
            }
        }
        return out
    }

    fun parseMetadata(jsonText: String, props: Map<String, String>): FabricMetadata? {
        val obj = runCatching { Json.parseToJsonElement(jsonText).jsonObject }.getOrNull() ?: return null
        val id = resolvePropertyTemplate(obj["id"]?.jsonPrimitive?.content ?: return null, props)
        val rawVersion = obj["version"]?.jsonPrimitive?.content ?: props["mod_version"]
        val resolvedVersion = rawVersion?.let { resolvePropertyTemplate(it, props) }
        val version = when {
            resolvedVersion == null -> null
            resolvedVersion.contains("\${") -> props["mod_version"]?.takeIf { it.isNotBlank() && !it.contains("\${") }
            resolvedVersion.isBlank() -> null
            else -> resolvedVersion
        }
        val name = resolvePropertyTemplate(obj["name"]?.jsonPrimitive?.content ?: id, props)
        val description = resolvePropertyTemplate(obj["description"]?.jsonPrimitive?.content ?: "", props)
        val authors = (obj["authors"] as? JsonArray)?.mapNotNull { el ->
            when (el) {
                is JsonPrimitive -> resolvePropertyTemplate(el.content, props)
                is JsonObject -> el["name"]?.jsonPrimitive?.content?.let { resolvePropertyTemplate(it, props) }
                else -> null
            }
        }.orEmpty()
        val license = when (val lic = obj["license"]) {
            is JsonPrimitive -> resolvePropertyTemplate(lic.content, props).trim().takeIf { it.isNotEmpty() && !it.contains("\${") }
            is JsonArray -> lic.mapNotNull { (it as? JsonPrimitive)?.content?.let { c -> resolvePropertyTemplate(c, props).trim() } }
                .filter { it.isNotEmpty() && !it.contains("\${") }
                .joinToString(", ")
                .takeIf { it.isNotEmpty() }
            else -> null
        }
        val contact = obj["contact"] as? JsonObject
        val homepage = contact?.get("homepage")?.jsonPrimitive?.content?.let { resolvePropertyTemplate(it, props) }
        val sources = contact?.get("sources")?.jsonPrimitive?.content?.let { resolvePropertyTemplate(it, props) }
        val issues = contact?.get("issues")?.jsonPrimitive?.content?.let { resolvePropertyTemplate(it, props) }
        val icon = (obj["icon"] as? JsonPrimitive)?.content?.let { resolvePropertyTemplate(it, props) }
        val environment = (obj["environment"] as? JsonPrimitive)?.content?.let { resolvePropertyTemplate(it, props) } ?: "*"
        val epObj = obj["entrypoints"] as? JsonObject
        val mainEp = extractEntrypointList(epObj, "main", props)
        val clientEp = extractEntrypointList(epObj, "client", props)
        val serverEp = extractEntrypointList(epObj, "server", props)
        val otherEp = linkedMapOf<String, List<String>>()
        if (epObj != null) {
            for (k in epObj.keys) {
                if (k !in setOf("main", "client", "server")) {
                    otherEp[k] = extractEntrypointList(epObj, k, props)
                }
            }
        }
        val accessWidener = obj["accessWidener"]?.jsonPrimitive?.content?.let { resolvePropertyTemplate(it, props) }
        val depends = extractStringMap(obj, "depends").mapValues { (_, v) -> resolvePropertyTemplate(v, props) }
        val suggests = extractStringMap(obj, "suggests").mapValues { (_, v) -> resolvePropertyTemplate(v, props) }
        val rawMixins = (obj["mixins"] as? JsonArray)?.mapNotNull { el ->
            when (el) {
                is JsonPrimitive -> resolvePropertyTemplate(el.content, props)
                is JsonObject -> el["config"]?.jsonPrimitive?.content?.let { resolvePropertyTemplate(it, props) }
                else -> null
            }
        }.orEmpty()
        val languageAdapters = extractStringMap(obj, "languageAdapters").mapValues { (_, v) -> resolvePropertyTemplate(v, props) }
        val jars = (obj["jars"] as? JsonArray)?.mapNotNull { el ->
            when (el) {
                is JsonPrimitive -> resolvePropertyTemplate(el.content, props)
                is JsonObject -> el["file"]?.jsonPrimitive?.content?.let { resolvePropertyTemplate(it, props) }
                else -> null
            }
        }.orEmpty()
        val nonDefaultEntrypointAdapters = extractNonDefaultEntrypointAdapters(epObj)
        val customObj = obj["custom"] as? JsonObject
        val injectedIfaces = customObj?.get("loom:injected_interfaces") as? JsonObject
        val hasLoomInjectedInterfaces = injectedIfaces != null && injectedIfaces.isNotEmpty()
        return FabricMetadata(
            id = id,
            version = version,
            name = name,
            description = description,
            authors = authors,
            license = license,
            homepage = homepage,
            sources = sources,
            issues = issues,
            icon = icon,
            environment = environment,
            mainEntrypoints = mainEp,
            clientEntrypoints = clientEp,
            serverEntrypoints = serverEp,
            otherEntrypoints = otherEp,
            accessWidener = accessWidener,
            depends = depends,
            suggests = suggests,
            rawMixins = rawMixins,
            languageAdapters = languageAdapters,
            jars = jars,
            nonDefaultEntrypointAdapters = nonDefaultEntrypointAdapters,
            hasLoomInjectedInterfaces = hasLoomInjectedInterfaces,
        )
    }

    fun inspect(
        projectDir: Path,
        files: Fabric1211ProjectFiles = Fabric1211ProjectFiles(projectDir.toAbsolutePath()),
    ): ProjectInfo {
        val root = files.root
        owned(root == projectDir.toAbsolutePath(), "Project root changed during migration")
        val buildFile = root.resolve("build.gradle")
        val buildKts = root.resolve("build.gradle.kts")
        val buildText = if (files.exists(buildFile)) files.read(buildFile) else null
        val props = parseProperties(root, files)

        val javaRels = linkedSetOf("src/main/java", "src/client/java")
        val resRels = linkedSetOf("src/main/resources", "src/client/resources")
        for (m in SRC_DIR_PLUS_EQ.findAll(buildText.orEmpty())) {
            val target = if (m.groupValues[1] == "java") javaRels else resRels
            val values = m.groupValues[2].split(',')
            for (value in values) {
                val literal = value.trim()
                val rel = QUOTED_LITERAL.matchEntire(literal)?.groupValues?.get(1)
                owned(rel != null && literal.first() == literal.last() && '$' !in rel,
                    "Source directory must be a single literal")
                target.add(checkNotNull(rel))
            }
        }
        val javaDirs = javaRels.map { files.child(root, it) }
        val resourceDirs = resRels.map { files.child(root, it) }
        val dirs = javaDirs + resourceDirs
        owned(dirs.none { path -> dirs.count { path.startsWith(it) } > 1 }, "Overlapping source roots")
        val javaRoots = javaDirs.filter(files::directory).ifEmpty { listOf(javaDirs.first()) }
        val resRoots = resourceDirs.filter(files::directory).ifEmpty { listOf(resourceDirs.first()) }
        val hasSplitClient = buildText?.contains("splitEnvironmentSourceSets") == true ||
            javaDirs[1] in javaRoots || resourceDirs[1] in resRoots
        val fabricModJson = files.resource(resRoots, "fabric.mod.json")
        val metadata = fabricModJson?.let { parseMetadata(files.read(it), props) }
        val mixins = mutableListOf<MixinDeclaration>()

        if (fabricModJson != null) {
            val obj = runCatching { Json.parseToJsonElement(files.read(fabricModJson)).jsonObject }.getOrNull()
            val mixinArray = obj?.get("mixins") as? JsonArray
            if (mixinArray != null) {
                for (el in mixinArray) {
                    val (cfgName, env) = when (el) {
                        is JsonPrimitive -> resolvePropertyTemplate(el.content, props) to "*"
                        is JsonObject -> (el["config"]?.jsonPrimitive?.content?.let { resolvePropertyTemplate(it, props) } ?: continue) to
                            (el["environment"]?.jsonPrimitive?.content?.let { resolvePropertyTemplate(it, props) } ?: "*")
                        else -> continue
                    }
                    owned(cfgName != "fabric.mod.json" && cfgName.endsWith(".json") &&
                        mixins.none { it.configName == cfgName }, "Invalid or duplicate Mixin configuration")
                    val cfgPath = files.resource(resRoots, cfgName)
                    val cfgObj = cfgPath?.let { p -> runCatching { Json.parseToJsonElement(files.read(p)).jsonObject }.getOrNull() }
                    val pkg = cfgObj?.get("package")?.jsonPrimitive?.content
                    val plugin = cfgObj?.get("plugin")?.jsonPrimitive?.content
                    val refmap = cfgObj?.get("refmap")?.jsonPrimitive?.content
                    val req = cfgObj?.get("required")?.jsonPrimitive?.booleanOrNull ?: true
                    val common = (cfgObj?.get("mixins") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
                    val client = (cfgObj?.get("client") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
                    val server = (cfgObj?.get("server") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
                    mixins.add(MixinDeclaration(cfgName, env, cfgPath, pkg, plugin, refmap, req, common, client, server))
                }
            }
        }

        return ProjectInfo(
            root = root,
            javaRoots = javaRoots,
            allJavaFiles = javaRoots.flatMap(files::javaFiles),
            resourceRoots = resRoots,
            hasSplitClientSources = hasSplitClient,
            fabricModJson = fabricModJson,
            metadata = metadata,
            mappingMode = detectMappingMode(buildText),
            mixinDeclarations = mixins,
            properties = props,
            buildGradleText = buildText,
            hasBuildGradleKts = files.exists(buildKts),
        )
    }

    fun isFabricProject(projectDir: Path): Boolean = try {
        val info = inspect(projectDir)
        (info.buildGradleText != null || info.hasBuildGradleKts) &&
            (info.fabricModJson != null || info.buildGradleText?.contains("fabric-loom") == true)
    } catch (_: IOException) {
        // A path violation must reach the pass and become a blocking rule outcome.
        true
    }
}
