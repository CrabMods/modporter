package com.modporter.rules.fabric262toneoforge262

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

internal object FabricToNeo262ProjectLayout {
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
        val contributors: List<String> = emptyList(),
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
            val key = line.substring(0, eq).trim()
            out[key] = line.substring(eq + 1).trim()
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

    /** Validate shape before extraction. JsonObject alone would silently keep the last duplicate key. */
    private fun checkedMetadata(text: String): JsonObject {
        val obj = Json.parseToJsonElement(text).jsonObject
        val keys = ArrayDeque<MutableSet<String>>()
        for (token in FabricToNeo262Values.jsonTokens.findAll(text)) {
            when (token.value) {
                "{" -> keys.addLast(mutableSetOf())
                "}" -> keys.removeLast()
                else -> if (token.value.endsWith(':')) {
                    val key = Json.parseToJsonElement(token.value.dropLast(1).trimEnd()).jsonPrimitive.content
                    require(keys.last().add(key)) { "Duplicate metadata key: $key" }
                }
            }
        }
        fun string(value: JsonElement?) = value is JsonPrimitive && value.isString && value.content.isNotBlank()
        require(obj["schemaVersion"]?.toString() == "1") { "Expected Fabric schemaVersion 1" }
        val unsupported = obj.keys - setOf("schemaVersion", "id", "version", "name", "description", "authors",
            "contributors", "contact", "license", "icon", "environment", "entrypoints", "depends", "suggests",
            "mixins", "accessWidener")
        require(unsupported.isEmpty()) { "Unsupported Fabric metadata: $unsupported" }
        for (key in listOf("icon", "environment", "name", "license")) {
            if (key in obj) require(string(obj[key])) { "Expected one string for '$key'" }
        }
        obj["contributors"]?.let { el ->
            val validPerson = { item: JsonElement ->
                string(item) || (item is JsonObject && string(item["name"]))
            }
            require(validPerson(el) || (el is JsonArray && el.all(validPerson))) {
                "Malformed contributors metadata"
            }
        }
        obj["suggests"]?.let { el ->
            require(el is JsonObject) { "Malformed suggests metadata" }
            el.forEach { (id, range) ->
                val validRange = string(range) || (range is JsonArray && range.isNotEmpty() && range.all(::string))
                require(id.isNotBlank() && validRange) { "Unsupported suggests constraint: $id" }
            }
        }
        obj["entrypoints"]?.jsonObject?.forEach { (group, array) ->
            require(array is JsonArray) { "Malformed entrypoints for $group" }
            for (item in array) {
                val value = if (item is JsonObject) {
                    require(item.keys.all { it in setOf("adapter", "value") } &&
                        ("adapter" !in item || string(item["adapter"]))) { "Unsupported entrypoint adapter" }
                    item["value"]
                } else item
                require(string(value) && javax.lang.model.SourceVersion.isName(value!!.jsonPrimitive.content)) {
                    "Expected a class entrypoint for $group, got $value"
                }
            }
        }
        obj["depends"]?.jsonObject?.forEach { (id, range) ->
            require(string(range)) { "Unsupported dependency constraint: $id" }
        }
        obj["mixins"]?.let { mixins ->
            require(mixins is JsonArray)
            for (mixin in mixins) {
                val config = if (mixin is JsonObject) mixin["config"] else mixin
                require(string(config) && config!!.jsonPrimitive.content.split('/').all {
                    it.matches(FabricToNeo262Values.pathSegment) && it !in setOf(".", "..")
                }) { "Invalid mixin path" }
            }
        }
        return obj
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

        val document = buildText?.let {
            GradleDslParser.parse(it, if (isKotlinDsl) GradleDslDialect.KOTLIN else GradleDslDialect.GROOVY)
        }
        val hasSplitClient = document?.topLevelBlocks.orEmpty().any { block ->
            block.qualifiedHeader == "loom" && block.statements.any { statement ->
                statement.tokens.map { it.text } == listOf("splitEnvironmentSourceSets", "(", ")")
            }
        } || root.resolve("src/client/java").isDirectory()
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
        if (document != null) {
            for (statement in document.topLevelStatements) {
                val tokens = statement.tokens
                val header = tokens.take(8).joinToString("") { it.text }
                val target = when (header) {
                    "sourceSets.main.java.srcDirs+=" -> javaRels
                    "sourceSets.main.resources.srcDirs+=" -> resRels
                    else -> continue
                }
                val rhs = tokens.drop(8)
                val values = if (rhs.firstOrNull()?.text == "[" && rhs.lastOrNull()?.text == "]")
                    rhs.drop(1).dropLast(1) else rhs
                require(values.size % 2 == 1 && statement.trailingBlock == null)
                for ((index, token) in values.withIndex()) {
                    if (index % 2 == 1) require(token.text == ",")
                    else {
                        val relative = requireNotNull(token.unquotedLiteralOrNull(document.dialect))
                        require(relative.split('/').all {
                            it.matches(FabricToNeo262Values.pathSegment) && it != "." && it != ".."
                        })
                        target.add(relative)
                    }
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
            val parsed = runCatching { checkedMetadata(fmj.readText()) }
            if (parsed.isFailure) {
                parseError = "Invalid or unsupported fabric.mod.json."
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
                val contributors = extractStringList(obj["contributors"])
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
                    contributors = contributors,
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
            properties = props,
        )
    }

    fun isFabricProject(projectDir: Path): Boolean {
        val root = projectDir.toAbsolutePath().normalize()
        return root.resolve("build.gradle").isRegularFile() || root.resolve("build.gradle.kts").isRegularFile() ||
            root.resolve("src/main/resources/fabric.mod.json").isRegularFile()
    }

    fun resolvePropertyTemplate(raw: String, props: Map<String, String>): String {
        return FabricToNeo262Values.propertyTemplate.replace(raw) { m ->
            val key = m.groupValues[1]
            props[key] ?: when (key) {
                "version" -> props["mod_version"]
                else -> null
            } ?: m.value
        }
    }
}
