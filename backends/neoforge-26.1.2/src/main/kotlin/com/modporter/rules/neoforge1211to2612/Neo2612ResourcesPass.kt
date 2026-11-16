package com.modporter.rules.neoforge1211to2612

import com.modporter.core.pipeline.*
import com.modporter.routes.MigrationContext
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/** Item definitions and pack metadata changed independently of Java API names. */
class Neo2612ResourcesPass(private val context: MigrationContext, private val visuals: Neo2612ItemVisuals? = null) : ProjectScopedPass {
    override val name = "NeoForge 26.1.2 resources"
    override val order = 3
    private val json = Json { prettyPrint = true }
    init { require(context.target.platform == "neoforge@26.1.2") }
    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)

    private fun process(project: Path, write: Boolean): PassResult {
        val updates = linkedMapOf<Path, String>()
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        fun update(file: Path, after: String, rule: String) {
            val before = if (file.exists()) file.readText() else ""
            if (before == after) return
            updates[file] = after
            changes += Change(file, 1, "Update resource contract for ${context.target.platform}", before, after, if (rule.contains("predicate") || (rule == "neo2612-item-definition" && visuals != null && (visuals.hasColors || visuals.properties.isNotEmpty()))) Confidence.MEDIUM else Confidence.HIGH, rule)
        }
        val roots = listOf(project.resolve("src/main/resources"), project.resolve("src/generated/resources"))
        val hasAssets = roots.any { it.resolve("assets").isDirectory() }
        val hasData = roots.any { it.resolve("data").isDirectory() }
        val tintCount = if (visuals?.hasColors == true) roots.filter { it.resolve("assets").isDirectory() }.maxOfOrNull { root ->
            Files.walk(root.resolve("assets")).use { files -> files.filter { it.isRegularFile() && it.extension == "json" && it.toString().replace('\\', '/').contains("/models/") }.mapToInt { file ->
                val text = file.readText()
                val layers = Regex(""""layer(\d+)"\s*:""").findAll(text).map { it.groupValues[1].toInt() }
                val indices = Regex(""""tintindex"\s*:\s*(\d+)""").findAll(text).map { it.groupValues[1].toInt() }
                (layers + indices).maxOrNull()?.plus(1) ?: 0
            }.max().orElse(0) }
        }?.coerceAtLeast(1) ?: 0 else 0
        fun modelReference(id: String): JsonObject = buildJsonObject {
            put("type", "minecraft:model"); put("model", id)
            if (tintCount > 0) putJsonArray("tints") {
                repeat(tintCount) { layer -> add(buildJsonObject { put("type", requireNotNull(visuals).tintType); put("layer", layer) }) }
            }
        }
        for (root in roots) {
            if (!root.isDirectory()) continue
            try {
                val metadata = root.resolve("pack.mcmeta")
                if (metadata.exists()) {
                    val document = Json.parseToJsonElement(metadata.readText()).jsonObject
                    require("overlays" !in document) { "Pack overlays require separately migrated format contracts: $metadata" }
                    val pack = document.getValue("pack").jsonObject
                    val profile = context.target
                    val resourceFormat = buildJsonArray { add(requireNotNull(profile.resourcePackFormat)); add(profile.resourcePackMinor ?: 0) }
                    val dataFormat = buildJsonArray { add(requireNotNull(profile.dataPackFormat)); add(profile.dataPackMinor ?: 0) }
                    val migratedPack = JsonObject(pack.filterKeys { it !in setOf("pack_format", "supported_formats", "min_format", "max_format") } +
                        mapOf("min_format" to if (hasAssets || !hasData) resourceFormat else dataFormat,
                            "max_format" to if (hasData) dataFormat else resourceFormat))
                    val migrated = JsonObject(document + ("pack" to migratedPack))
                    if (migrated != document) update(metadata, json.encodeToString(JsonObject.serializer(), migrated) + "\n", "neo2612-pack-format")
                }
                val assets = root.resolve("assets")
                if (assets.isDirectory()) Files.list(assets).use { namespaces ->
                    namespaces.filter { it.isDirectory() }.sorted().forEach { namespace ->
                        val models = namespace.resolve("models/item")
                        if (models.isDirectory()) Files.walk(models).use { files ->
                            files.filter { it.isRegularFile() && it.extension == "json" }.sorted().forEach modelLoop@ { model ->
                                val relative = models.relativize(model)
                                val output = namespace.resolve("items").resolve(relative)
                                if (output.exists()) {
                                    require("model" in Json.parseToJsonElement(output.readText()).jsonObject) { "Invalid existing item definition: $output" }
                                    return@modelLoop
                                }
                                val content = Json.parseToJsonElement(model.readText()).jsonObject
                                val overrides = content["overrides"]?.jsonArray.orEmpty()
                                require(content["parent"]?.jsonPrimitive?.content != "builtin/entity") { "Special item renderer requires an explicit target definition: $model" }
                                val id = "${namespace.name}:item/${relative.toString().replace('\\', '/').removeSuffix(".json")}"
                                var selected: JsonObject = modelReference(id)
                                if (overrides.isNotEmpty()) {
                                    require(overrides.size == 1) { "Multiple item overrides need a source evaluation-order contract: $model" }
                                    val override = overrides.single().jsonObject
                                    val predicates = override.getValue("predicate").jsonObject
                                    require(predicates.size == 1) { "Multiple predicates need a source evaluation-order contract: $model" }
                                    val (key, threshold) = predicates.entries.single()
                                    val property = if (':' in key) key else "minecraft:$key"
                                    require(visuals != null && (property in visuals.properties || visuals.requireVanillaProperty(project, property))) {
                                        "Item predicate overrides require a source-bound callback or pinned vanilla contract: $model ($property)"
                                    }
                                    require(threshold.jsonPrimitive.floatOrNull?.isFinite() == true)
                                    val fallback = selected
                                    selected = buildJsonObject {
                                        put("type", "minecraft:range_dispatch"); put("property", visuals.propertyType); put("id", property)
                                        put("fallback", fallback)
                                        putJsonArray("entries") { add(buildJsonObject { put("threshold", threshold); put("model", modelReference(override.getValue("model").jsonPrimitive.content)) }) }
                                    }
                                    update(model, json.encodeToString(JsonObject.serializer(), JsonObject(content - "overrides")) + "\n", "neo2612-item-predicate-source")
                                }
                                val definition = buildJsonObject { put("model", selected) }
                                update(output, json.encodeToString(JsonObject.serializer(), definition) + "\n", "neo2612-item-definition")
                            }
                        }
                    }
                }
                val toml = root.resolve("META-INF/neoforge.mods.toml")
                if (toml.exists()) {
                    var dependency: String? = null
                    val result = toml.readText().lineSequence().mapNotNull { line ->
                        if (line.trimStart().startsWith('#')) return@mapNotNull line
                        if (line.trimStart().startsWith("[[")) dependency = null
                        Regex("""^\s*modId\s*=\s*["']([^"']+)["']""").find(line)?.let { dependency = it.groupValues[1] }
                        when {
                            Regex("""^\s*modLoader\s*=""").containsMatchIn(line) -> {
                                require(Regex("""["']javafml["']""").containsMatchIn(line)) { "Unsupported language loader: $line" }
                                null
                            }
                            Regex("""^\s*loaderVersion\s*=""").containsMatchIn(line) -> null
                            dependency in setOf("minecraft", "neoforge") && line.contains("versionRange") && !line.contains("${'$'}{") -> {
                                val range = if (dependency == "minecraft") context.target.minecraftRange else context.target.loaderRange
                                line.replace(Regex("""versionRange\s*=\s*["'][^"']*["']"""), "versionRange=\"$range\"")
                            }
                            else -> line.replace(Regex("""^(\s*version\s*=\s*["'])1\.21\.1(?=-)""")) {
                                it.groupValues[1] + context.target.coordinate.minecraft
                            }
                        }
                    }.joinToString("\n")
                    update(toml, result, "neo2612-mod-metadata")
                }
            } catch (error: IllegalArgumentException) {
                errors += error.message ?: "Unsupported resource contract in $root"
            }
        }
        if (errors.isEmpty()) for ((file, content) in visuals?.generated(project).orEmpty()) {
            require(!file.exists() || file.readText() == content) { "Generated item visual helper conflicts with an input file: $file" }
            if (!file.exists()) update(file, content, "neo2612-item-predicate-helper")
        }
        if (write && errors.isEmpty()) updates.forEach { (file, content) -> file.parent.createDirectories(); file.writeText(content) }
        return PassResult(name, if (errors.isEmpty()) changes else emptyList(), errors)
    }
}
