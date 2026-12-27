package com.modporter.rules.fabric2612toneoforge2612

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

internal object FabricToNeo2612ProjectLayout {
    data class EntrypointSpec(
        val group: String,
        val value: String,
        val adapter: String = "default",
    )

    data class MixinDeclaration(
        val configName: String,
        val environment: String,
        val configPath: Path?,
        val packageName: String?,
        val required: Boolean,
        val commonMixins: List<String>,
        val clientMixins: List<String>,
        val serverMixins: List<String>,
    )

    data class FabricModMetadata(
        val id: String,
        val version: String,
        val name: String,
        val description: String,
        val authors: List<String>,
        val license: String,
        val icon: String?,
        val homepage: String?,
        val issues: String?,
        val sources: String?,
        val environment: String,
        val entrypoints: Map<String, List<EntrypointSpec>>,
        val accessWidener: String?,
        val depends: Map<String, String>,
        val rawObject: JsonObject,
    )

    data class ProjectInfo(
        val root: Path,
        val buildFile: Path?,
        val isKotlinDsl: Boolean,
        val buildGradleText: String?,
        val settingsFile: Path?,
        val javaRoots: List<Path>,
        val resourceRoots: List<Path>,
        val hasSplitClientSourceSet: Boolean,
        val hasGeneratedResources: Boolean,
        val fabricModJson: Path?,
        val metadata: FabricModMetadata?,
        val fabricModJsonParseError: String?,
        val mixinDeclarations: List<MixinDeclaration>,
        val accessWidenerFile: Path?,
        val properties: Map<String, String>,
    ) {
        val primaryJavaRoot: Path get() = javaRoots.firstOrNull() ?: root.resolve("src/main/java")
        val primaryResourceRoot: Path get() = resourceRoots.firstOrNull() ?: root.resolve("src/main/resources")
        val allJavaFiles: List<Path>
            get() = javaRoots.filter { it.isDirectory() }.flatMap { dir ->
                Files.walk(dir).use { s ->
                    s.filter { it.isRegularFile() && it.extension == "java" }.sorted().toList()
                }
            }.distinct()
    }

    private val SRC_DIR_PLUS_EQ = Regex(
        """(?m)^\s*sourceSets\.main\.(java|resources)\.srcDirs\s*\+=\s*(?:\[\s*)?([^\]\r\n]+?)(?:\s*\])?\s*$"""
    )
    private val QUOTED = Regex("""['"]([^'"]+)['"]""")
    private val SPLIT_ENV_RX = Regex("""\bsplitEnvironmentSourceSets\s*\(\s*\)""")
    private val AW_PATH_RX = Regex("""accessWidenerPath\s*(?:=|\.set\s*\()\s*file\s*\(\s*['"]([^'"]+)['"]\s*\)""")

    fun parseProperties(projectDir: Path): Map<String, String> {
        val f = projectDir.resolve("gradle.properties")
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

    private fun extractStringList(el: JsonElement?): List<String> = when (el) {
        is JsonPrimitive -> if (el.isString) listOf(el.content) else emptyList()
        is JsonArray -> el.mapNotNull { item ->
            when (item) {
                is JsonPrimitive -> if (item.isString) item.content else null
                is JsonObject -> (item["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                else -> null
            }
        }
        else -> emptyList()
    }

    private fun parseEntrypoints(el: JsonElement?): Map<String, List<EntrypointSpec>> {
        val obj = el as? JsonObject ?: return emptyMap()
        val out = linkedMapOf<String, List<EntrypointSpec>>()
        for ((group, arrEl) in obj) {
            val arr = arrEl as? JsonArray ?: continue
            val list = mutableListOf<EntrypointSpec>()
            for (item in arr) {
                when (item) {
                    is JsonPrimitive -> list.add(EntrypointSpec(group, item.content, "default"))
                    is JsonObject -> {
                        val v = item["value"]?.jsonPrimitive?.content ?: continue
                        val adapter = item["adapter"]?.jsonPrimitive?.content ?: "default"
                        list.add(EntrypointSpec(group, v, adapter))
                    }
                    else -> Unit
                }
            }
            out[group] = list
        }
        return out
    }

    private fun parseStringMap(el: JsonElement?): Map<String, String> {
        val obj = el as? JsonObject ?: return emptyMap()
        val out = linkedMapOf<String, String>()
        for ((k, v) in obj) {
            out[k] = when (v) {
                is JsonPrimitive -> v.content
                is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.content }.joinToString(" || ")
                else -> v.toString()
            }
        }
        return out
    }

    fun inspect(projectDir: Path): ProjectInfo {
        val root = projectDir.toAbsolutePath().normalize()
        fun confined(base: Path, relative: String): Path {
            val path = base.resolve(relative).normalize()
            require(!Path.of(relative).isAbsolute && path.startsWith(root)) {
                "Fabric input path must stay inside the project: $relative"
            }
            return path
        }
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

        val hasSplitClient = (buildText != null && SPLIT_ENV_RX.containsMatchIn(buildText)) ||
            root.resolve("src/client/java").isDirectory()
        val hasGeneratedResources = root.resolve("src/main/generated").isDirectory()

        val javaRels = linkedSetOf("src/main/java")
        val resRels = linkedSetOf("src/main/resources")
        if (hasGeneratedResources) {
            resRels.add("src/main/generated")
        }
        if (hasSplitClient) {
            if (root.resolve("src/client/java").isDirectory()) javaRels.add("src/client/java")
            if (root.resolve("src/client/resources").isDirectory()) resRels.add("src/client/resources")
        }
        if (buildText != null) {
            for (m in SRC_DIR_PLUS_EQ.findAll(buildText)) {
                val target = if (m.groupValues[1] == "java") javaRels else resRels
                for (lit in QUOTED.findAll(m.groupValues[2])) {
                    val rel = lit.groupValues[1].trim()
                    if (rel.isNotEmpty()) target.add(rel)
                }
            }
        }
        val javaRoots = javaRels.map { confined(root, it) }.filter { it.isDirectory() }.ifEmpty { listOf(root.resolve("src/main/java")) }
        val resRoots = resRels.map { confined(root, it) }.filter { it.isDirectory() }.ifEmpty { listOf(root.resolve("src/main/resources")) }

        val props = parseProperties(root)
        val fmj = resRoots.map { it.resolve("fabric.mod.json") }.firstOrNull { it.isRegularFile() }
        var metadata: FabricModMetadata? = null
        var parseError: String? = null
        val mixins = mutableListOf<MixinDeclaration>()

        if (fmj != null) {
            val parsed = runCatching { Json.parseToJsonElement(fmj.readText()).jsonObject }
            if (parsed.isFailure) {
                parseError = parsed.exceptionOrNull()?.message ?: "Invalid fabric.mod.json"
            } else {
                val obj = parsed.getOrThrow()
                val id = resolvePropertyTemplate(
                    (obj["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty(),
                    props,
                ).trim()
                val version = (obj["version"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
                val name = resolvePropertyTemplate(
                    (obj["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: id,
                    props,
                )
                val description = resolvePropertyTemplate(
                    (obj["description"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty(),
                    props,
                )
                val authors = extractStringList(obj["authors"])
                val license = resolvePropertyTemplate(
                    extractStringList(obj["license"]).firstOrNull()?.trim().orEmpty(),
                    props,
                ).trim()
                val icon = obj["icon"]?.let { el -> (el as? JsonPrimitive)?.content }
                val contact = obj["contact"] as? JsonObject
                val homepage = contact?.get("homepage")?.let { (it as? JsonPrimitive)?.content }
                val issues = contact?.get("issues")?.let { (it as? JsonPrimitive)?.content }
                val sources = contact?.get("sources")?.let { (it as? JsonPrimitive)?.content }
                val environment = obj["environment"]?.let { (it as? JsonPrimitive)?.content } ?: "*"
                val entrypoints = parseEntrypoints(obj["entrypoints"])
                val awName = obj["accessWidener"]?.let { (it as? JsonPrimitive)?.content }
                val depends = parseStringMap(obj["depends"])
                metadata = FabricModMetadata(
                    id = id,
                    version = version,
                    name = name,
                    description = description,
                    authors = authors,
                    license = license,
                    icon = icon,
                    homepage = homepage,
                    issues = issues,
                    sources = sources,
                    environment = environment,
                    entrypoints = entrypoints,
                    accessWidener = awName,
                    depends = depends,
                    rawObject = obj,
                )

                val arr = obj["mixins"] as? JsonArray
                if (arr != null) {
                    for (el in arr) {
                        val (cfgName, env) = when (el) {
                            is JsonPrimitive -> el.content to "*"
                            is JsonObject -> (el["config"]?.jsonPrimitive?.content ?: continue) to
                                (el["environment"]?.jsonPrimitive?.content ?: "*")
                            else -> continue
                        }
                        val cfgPath = resRoots.map { confined(it, cfgName) }.firstOrNull { it.isRegularFile() }
                        val cfgObj = cfgPath?.let { p -> runCatching { Json.parseToJsonElement(p.readText()).jsonObject }.getOrNull() }
                        mixins.add(
                            MixinDeclaration(
                                configName = cfgName,
                                environment = env,
                                configPath = cfgPath,
                                packageName = cfgObj?.get("package")?.jsonPrimitive?.content,
                                required = cfgObj?.get("required")?.jsonPrimitive?.booleanOrNull ?: true,
                                commonMixins = (cfgObj?.get("mixins") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty(),
                                clientMixins = (cfgObj?.get("client") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty(),
                                serverMixins = (cfgObj?.get("server") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty(),
                            )
                        )
                    }
                }
            }
        }

        val awFromMetadata = metadata?.accessWidener?.let { awName ->
            resRoots.map { confined(it, awName) }.firstOrNull { it.isRegularFile() }
        }
        val awFromBuild = buildText?.let { text ->
            AW_PATH_RX.find(text)?.groupValues?.get(1)?.let { rel ->
                confined(root, rel).takeIf { it.isRegularFile() }
            }
        }

        return ProjectInfo(
            root = root,
            buildFile = buildFile,
            isKotlinDsl = isKotlinDsl,
            buildGradleText = buildText,
            settingsFile = settingsFile,
            javaRoots = javaRoots,
            resourceRoots = resRoots,
            hasSplitClientSourceSet = hasSplitClient,
            hasGeneratedResources = hasGeneratedResources,
            fabricModJson = fmj,
            metadata = metadata,
            fabricModJsonParseError = parseError,
            mixinDeclarations = mixins,
            accessWidenerFile = awFromMetadata ?: awFromBuild,
            properties = props,
        )
    }

    fun isFabricProject(projectDir: Path): Boolean {
        val root = projectDir.toAbsolutePath().normalize()
        if (!root.resolve("build.gradle").isRegularFile() && !root.resolve("build.gradle.kts").isRegularFile()) {
            return false
        }
        val info = inspect(root)
        return info.fabricModJson != null || (info.buildGradleText?.contains("fabric-loom") == true)
    }

    fun resolvePropertyTemplate(raw: String, props: Map<String, String>): String {
        val rx = Regex("""\$\{(?:project\.)?([A-Za-z0-9_.-]+)\}""")
        return rx.replace(raw) { m ->
            val key = m.groupValues[1]
            props[key] ?: when (key) {
                "version" -> props["mod_version"]
                else -> null
            } ?: m.value
        }
    }
}
