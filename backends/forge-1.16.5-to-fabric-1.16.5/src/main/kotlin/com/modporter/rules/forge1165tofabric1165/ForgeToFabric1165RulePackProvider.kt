package com.modporter.rules.forge1165tofabric1165

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

class ForgeToFabric1165RulePackProvider : RulePackProvider {
    override val id = "forge1165-fabric1165"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.route.id == "forge-1.16.5-to-fabric-1.16.5" &&
            context.source.platform == "forge@1.16.5" && context.target.platform == "fabric@1.16.5")
        return listOf(ForgeToFabricPass(context, options.sdkPair))
    }
}

internal const val TOML = "src/main/resources/META-INF/mods.toml"
internal const val JSON = "src/main/resources/fabric.mod.json"
internal const val WRAPPER = "gradle/wrapper/gradle-wrapper.properties"
internal const val GRADLE = "forge1165.fabric1165.gradle"
internal const val METADATA = "forge1165.fabric1165.metadata"
internal const val LAYOUT = "forge1165.fabric1165.layout"
internal const val SDK = "forge1165.fabric1165.sdk"

private val ROOT_RESOURCE_PNG = Regex("""src/main/resources/([A-Za-z0-9_.-]+\.png)""")
private val VANILLA_LOOT_TABLE = Regex("""src/main/resources/data/[^/]+/loot_tables/.+\.json""")
private val VANILLA_ADVANCEMENT = Regex("""src/main/resources/data/[^/]+/advancements/.+\.json""")

private data class Inspection(
    val files: Map<String, ReviewedFile>,
    val rootPngs: Set<String>,
    val hasServerData: Boolean
)

/** One invocation owns the entire plan. No shared preview state or independently flushing subpass. */
internal class ForgeToFabricPass(
    private val context: MigrationContext,
    private val sdk: SdkPair?,
    private val beforePublish: (String) -> Unit = {}
) : Pass {
    override val name = "Forge 1.16.5 to Fabric 1.16.5 (PROTOCOL_V1)"
    override val order = 10
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(LAYOUT, SDK, GRADLE, METADATA) + JavaMigration.RULES

    override fun analyze(projectDir: Path) = execute(projectDir, false)
    override fun apply(projectDir: Path) = execute(projectDir, true)

    private fun execute(dir: Path, write: Boolean): PassResult {
        val root = dir.toAbsolutePath().normalize()
        var rule = LAYOUT
        var file = "."
        fun refused(reason: String, line: Int = 1) = PassResult(name, emptyList(),
            refusals = listOf(RuleRefusal(rule, Path.of(file), line, reason)), registeredRuleIds = registeredRuleIds)

        val before: Inspection
        val edits = linkedMapOf<String, String?>()
        val changes = mutableListOf<Change>()
        val result: JavaMigration.Result
        fun change(path: String, line: Int, owner: String, old: String, new: String) {
            changes.add(Change(Path.of(path), line, "Convert $path", old, new, Confidence.MEDIUM, owner))
        }
        try {
            before = inspect(root) { file = it }
            val input = before.files.mapValues { it.value.text }
            rule = GRADLE
            file = "build.gradle"
            val build = ForgeGradlePass.plan(input, context)
            rule = METADATA
            file = TOML
            val metadata = ForgeMetadataPass.parse(input.getValue(TOML), build)
            rule = LAYOUT
            file = "src/main/resources"
            for (png in before.rootPngs) {
                require(png == "pack.png" || png == metadata.logoFile) {
                    "Unreferenced root resource PNG src/main/resources/$png"
                }
            }
            if (metadata.logoFile != null) {
                rule = METADATA
                file = TOML
                require(metadata.logoFile in before.rootPngs) { "Declared logoFile missing: ${metadata.logoFile}" }
            }
            rule = GRADLE
            file = "build.gradle"
            val buildFiles = LinkedHashMap(build.files)
            if ("settings.gradle" !in buildFiles) {
                buildFiles["settings.gradle"] = ForgeGradlePass.renderSettings(metadata.id)
            }
            buildFiles.forEach { (path, text) ->
                edits[path] = text
                change(path, 1, GRADLE, input[path].orEmpty(), text)
            }
            rule = SDK
            file = "."
            val pair = requireNotNull(sdk) { "Missing locked MCP Forge and Yarn Fabric SDK pair" }
            rule = JavaMigration.SCOPE
            file = "src/main/java"
            val sources = input.filterKeys { it.endsWith(".java") }
            result = JavaMigration.migrate(
                sources,
                metadata.id,
                listOf(pair.source) + pair.sourceClasspath,
                listOf(pair.target) + pair.targetClasspath,
                build.mappingMode == MappingMode.OFFICIAL_1165
            )
            result.edits().forEach { change(it.path(), it.line(), it.rule(), it.before(), it.after()) }
            result.sources().forEach { (path, text) -> if (text != input[path]) edits[path] = text }
            rule = METADATA
            file = TOML
            val descriptor = ForgeMetadataPass.render(metadata, result, before.hasServerData)
            edits[JSON] = descriptor
            edits[TOML] = null
            change(JSON, 1, METADATA, "", descriptor)
            change(TOML, 1, METADATA, input.getValue(TOML), "")
            rule = LAYOUT
            file = "."
            require(inspect(root) { file = it } == before) { "Project changed while planning migration" }
        } catch (e: JavaMigration.Refusal) {
            rule = e.rule
            file = e.path
            return refused(e.message!!, e.line)
        } catch (_: IOException) {
            return refused("Could not read or validate the required project or SDK input")
        } catch (_: Exception) {
            // Parser and filesystem exception messages can contain absolute host paths or input text.
            return refused("Unsupported or ambiguous input for $rule")
        }
        val notes = if (write) {
            publish(root, before.files, edits, beforePublish)
            listOf(ReportNote("Publication", "Journal cleanup incomplete. Inspect the retained " +
                "`.modporter-retired-*` directory in the project root before sharing the project."))
        } else emptyList()
        return PassResult(name, changes, notes = notes, acceptedMatches = result.matches(), registeredRuleIds = registeredRuleIds)
    }

    private fun inspect(root: Path, inspecting: (String) -> Unit): Inspection {
        require(root.toRealPath() == root && Files.isDirectory(root, NOFOLLOW_LINKS)) { "Indirect project root" }
        val read = linkedMapOf<String, ReviewedFile>()
        val rootPngs = linkedSetOf<String>()
        val seen = mutableSetOf<String>()
        val required = setOf("build.gradle", TOML, WRAPPER)
        val optionalBuild = setOf("settings.gradle", "gradle.properties")
        Files.walk(root).use { stream ->
            stream.sorted().forEach { path ->
                val key = root.relativize(path).joinToString("/")
                if (key.substringBefore('/') in setOf(".git", ".gradle", "build", "out", "run")) return@forEach
                inspecting(key.ifEmpty { "." })
                require(!Files.isSymbolicLink(path) && path.toRealPath() == path) { "Indirect path $key" }
                if (Files.isDirectory(path, NOFOLLOW_LINKS)) return@forEach
                require(seen.add(key.lowercase())) { "Case-ambiguous project path $key" }
                require(Files.isRegularFile(path, NOFOLLOW_LINKS)) { "Unexpected file $key" }
                val lower = key.lowercase()
                require(key.none { it == '\\' || it == '%' || it == '?' || it == '#' }) { "Ambiguous path $key" }
                val java = key.startsWith("src/main/java/") && key.endsWith(".java")
                val rootPng = ROOT_RESOURCE_PNG.matchEntire(key)?.groupValues?.get(1)
                when {
                    key in required || key in optionalBuild || java -> read[key] = review(path)
                    key == "gradle/wrapper/gradle-wrapper.jar" -> Unit
                    rootPng != null -> rootPngs.add(rootPng)
                    lower.endsWith(".mixins.json") || lower.endsWith(".mixin.json") ||
                        lower.endsWith("accesstransformer.cfg") || lower.endsWith("_at.cfg") ||
                        lower.endsWith("coremods.json") || lower.endsWith(".accesswidener") ||
                        lower.endsWith("mods.toml") || lower.endsWith("fabric.mod.json") ||
                        lower.endsWith("quilt.mod.json") || lower.contains("meta-inf/") ||
                        lower.startsWith("buildsrc/") || lower.startsWith("gradle/") ||
                        lower.endsWith(".gradle") || lower.endsWith(".gradle.kts") ||
                        lower.endsWith("/gradle.properties") || lower.endsWith(".jar") ||
                        lower.endsWith(".class") || lower.endsWith(".java") || lower.endsWith(".kt") ||
                        lower.endsWith(".groovy") || lower.endsWith(".scala") ->
                        error("Unsupported module, build logic or loader resource $key")
                    (key.startsWith("src/main/resources/assets/") || key.startsWith("src/main/resources/data/")) &&
                        lower.endsWith(".json") -> {
                        val resource = review(path)
                        checkResource(resource.text, key)
                        read[key] = resource
                    }
                    key.startsWith("src/") -> require(key == "src/main/resources/pack.mcmeta" ||
                        key.startsWith("src/main/resources/assets/") || key.startsWith("src/main/resources/data/")) {
                        "Unclassified source or resource $key"
                    }
                }
            }
        }
        inspecting(".")
        require(read.keys.containsAll(required)) { "Missing ${required - read.keys}" }
        require(read.keys.any { it.endsWith(".java") }) { "No Java sources" }
        require(Files.notExists(root.resolve(JSON), NOFOLLOW_LINKS)) { "Fabric descriptor already exists" }
        return Inspection(read, rootPngs, seen.any { it.startsWith("src/main/resources/data/") })
    }

    /** Inspect the token stream before a map can collapse duplicate or escaped keys. */
    private fun checkResource(text: String, key: String) {
        val data = key.startsWith("src/main/resources/data/")
        val vanillaLoot = VANILLA_LOOT_TABLE.matches(key)
        val vanillaAdvancement = VANILLA_ADVANCEMENT.matches(key)
        JsonReader(text.reader()).use { reader ->
            fun visit(depth: Int) {
                require(depth <= 128)
                when (reader.peek()) {
                    JsonToken.BEGIN_OBJECT -> {
                        reader.beginObject()
                        val keys = mutableSetOf<String>()
                        while (reader.hasNext()) {
                            val name = reader.nextName()
                            val vanillaConditionsAllowed = (vanillaLoot && depth >= 1) || (vanillaAdvancement && depth >= 2)
                            require(keys.add(name) && name !in setOf("fabric:load_conditions", "forge:conditions",
                                "neoforge:conditions") && !(data && name == "conditions" && !vanillaConditionsAllowed)) {
                                "Unverified conditional resource or duplicate property"
                            }
                            if (name == "type" && reader.peek() == JsonToken.STRING) {
                                require(reader.nextString() != "forge:conditional")
                            } else visit(depth + 1)
                        }
                        reader.endObject()
                    }
                    JsonToken.BEGIN_ARRAY -> {
                        reader.beginArray()
                        while (reader.hasNext()) visit(depth + 1)
                        reader.endArray()
                    }
                    JsonToken.STRING, JsonToken.NUMBER, JsonToken.BOOLEAN, JsonToken.NULL -> reader.skipValue()
                    else -> error("Invalid JSON resource")
                }
            }
            visit(0)
            require(reader.peek() == JsonToken.END_DOCUMENT)
        }
    }
}
