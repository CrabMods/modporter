package com.modporter.rules.fabric2612toneoforge2612

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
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
        val configPath: Path,
        val config: JsonObject,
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
        val invalidMixin: Path?,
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

        val script = buildFile?.let { GradleDslParser.parse(checkNotNull(buildText), GradleDslDialect.fromFileName(it.fileName.toString())) }
        val hasSplitClient = script?.blocks("loom")?.any { block ->
            block.statements.any { it.words == listOf("splitEnvironmentSourceSets", "(", ")") }
        } == true ||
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
        for (stmt in script?.topLevelStatements.orEmpty()) {
            val target = when (stmt.headName) {
                "sourceSets.main.java.srcDirs" -> javaRels
                "sourceSets.main.resources.srcDirs" -> resRels
                else -> continue
            }
            if (stmt.tokens.getOrNull(7)?.text != "+=") continue
            val values = stmt.tokens.drop(8)
            val items = if (values.firstOrNull()?.text == "[" && values.last().text == "]")
                values.drop(1).dropLast(1) else values
            require(items.size % 2 == 1)
            for ((i, token) in items.withIndex()) {
                if (i % 2 == 1) require(token.text == ",")
                else target.add(requireNotNull(token.unquotedLiteralOrNull()))
            }
        }
        val javaRoots = javaRels.map { confined(root, it) }.filter { it.isDirectory() }.ifEmpty { listOf(root.resolve("src/main/java")) }
        val resRoots = resRels.map { confined(root, it) }.filter { it.isDirectory() }.ifEmpty { listOf(root.resolve("src/main/resources")) }

        val props = parseProperties(root)
        val fmj = resRoots.map { it.resolve("fabric.mod.json") }.firstOrNull { it.isRegularFile() }
        var metadata: FabricModMetadata? = null
        var parseError: String? = null
        val mixins = mutableListOf<MixinDeclaration>()
        var invalidMixin: Path? = null

        if (fmj != null) {
            val parsed = runCatching { Json.parseToJsonElement(fmj.readText()).jsonObject }
            if (parsed.isFailure) {
                parseError = "Invalid fabric.mod.json"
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
                val environment = if ("environment" in obj) string(obj["environment"]).orEmpty() else "*"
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

                if ("mixins" in obj) {
                    val declarations = obj["mixins"] as? JsonArray
                    if (declarations == null) invalidMixin = fmj
                    for (declaration in declarations.orEmpty()) {
                        val entry = declaration as? JsonObject
                        val cfgName = string(if (entry == null) declaration else entry["config"])
                        val env = if (entry != null && "environment" in entry) string(entry["environment"]) else "*"
                        if (cfgName == null || env == null || env !in setOf("*", "client", "server") ||
                            cfgName.split('/').any { it.isBlank() || it == "." || it == ".." || '\\' in it || ':' in it } ||
                            mixins.any { it.configName == cfgName }
                        ) {
                            invalidMixin = fmj
                            break
                        }
                        val file = resRoots.map { it.resolve(cfgName) }.singleOrNull { it.isRegularFile() }
                        if (file == null) {
                            invalidMixin = fmj
                            break
                        }
                        val config = readMixin(file)
                        if (config == null) {
                            invalidMixin = file
                            break
                        }
                        fun names(key: String) = (config[key] as? JsonArray).orEmpty().map { it.jsonPrimitive.content }
                        mixins.add(MixinDeclaration(cfgName, env, file, config, string(config["package"]),
                            config["required"]?.jsonPrimitive?.booleanOrNull ?: true,
                            names("mixins"), names("client"), names("server")))
                    }
                }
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
            invalidMixin = invalidMixin,
            properties = props,
        )
    }

    private fun string(value: JsonElement?) =
        (value as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content

    fun readMixin(file: Path): JsonObject? {
        val obj = runCatching { Json.parseToJsonElement(file.readText()).jsonObject }.getOrNull() ?: return null
        if (string(obj["package"]) == null) return null
        for (key in listOf("refmap", "compatibilityLevel", "plugin", "minVersion", "target", "parent")) {
            if (key in obj && string(obj[key]) == null) return null
        }
        for (key in listOf("required", "verbose", "setSourceFile")) {
            if (key !in obj) continue
            val flag = obj[key] as? JsonPrimitive ?: return null
            if (flag.isString || flag.booleanOrNull == null) return null
        }
        for (key in listOf("mixins", "client", "server")) {
            if (key !in obj) continue
            val names = obj[key] as? JsonArray ?: return null
            if (names.any { string(it) == null }) return null
        }
        if (listOf("injectors", "overwrites").any { it in obj && obj[it] !is JsonObject }) return null
        return obj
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
        return FabricToNeo2612Properties.placeholder.replace(raw) { m ->
            val key = m.groupValues[1]
            props[key] ?: when (key) {
                "version" -> props["mod_version"]
                else -> null
            } ?: m.value
        }
    }
}
