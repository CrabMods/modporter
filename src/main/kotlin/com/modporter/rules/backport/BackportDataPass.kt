package com.modporter.rules.backport

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.platforms.PlatformCoordinate
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Narrow, semantic resource rules. A successful resource pass is not a complete source port. */
internal class BackportDataPass(private val source: PlatformCoordinate, private val target: PlatformCoordinate) : Pass {
    override val name = "Backport standard resource metadata and data"
    override val order = 20
    override val migratesBuildRoot = true

    private val nextToMiddle = source.toString() == "neoforge@26.1.2" && target.toString() == "neoforge@1.21.1"
    private val middleToOld = source.toString() == "neoforge@1.21.1" && target.toString() == "forge@1.20.1"
    private val json = Json { prettyPrint = true }
    private val id = Regex("[a-z0-9_.-]+:[a-z0-9_./-]+")
    private val packKeys = setOf("pack_format", "supported_formats", "min_format", "max_format")

    init { require(nextToMiddle || middleToOld) { "Unsupported resource backport: $source -> $target" } }

    override fun analyze(projectDir: Path): PassResult = run(projectDir, false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, true)

    private data class Edit(val source: Path, val target: Path, val original: String?, val result: String?, val rule: String)

    private fun run(projectDir: Path, apply: Boolean): PassResult {
        val edits = mutableListOf<Edit>()
        val errors = mutableListOf<String>()
        Files.walk(projectDir).use { stream ->
            stream.filter { Files.isRegularFile(it) }.sorted().forEach { path ->
                val parts = projectDir.relativize(path).map(Path::toString)
                // Accept main, generated, data and other explicit Gradle source sets. Never touch build output.
                val resource = parts.indices.firstOrNull {
                    parts[it] == "src" && parts.getOrNull(it + 2) == "resources"
                } ?: return@forEach
                if (parts.take(resource).any { it in setOf(".git", ".gradle", "build", "run", "out") }) return@forEach
                val rel = parts.drop(resource + 3)
                try {
                    require(!Files.isSymbolicLink(path)) { "Resource is a symbolic link" }
                    if (rel == listOf("pack.mcmeta")) {
                        val before = path.readText()
                        val document = objectOf(before)
                        val after = pack(document)
                        if (after != document) edits += Edit(path, path, before, encode(after), "backport-pack-format")
                    } else if (rel.firstOrNull() == "data" && rel.size >= 4) {
                        val type = rel[2]
                        var destination = path
                        if (middleToOld) {
                            val tail = rel.drop(2)
                            val mapping = FOLDERS.entries.firstOrNull { tail.size > it.key.size && tail.take(it.key.size) == it.key }
                            if (mapping != null) {
                                val targetParts = parts.take(resource + 5) + mapping.value + tail.drop(mapping.key.size)
                                destination = projectDir.resolve(targetParts.joinToString("/"))
                            }
                        }
                        var original: String? = null
                        var result: String? = null
                        if (path.fileName.toString().endsWith(".json") &&
                            (type == "recipe" || (middleToOld && type == "advancement"))) {
                            val before = path.readText()
                            val document = objectOf(before)
                            val after = if (type == "recipe") recipe(document) else recipeAdvancement(document)
                            if (after != document) {
                                original = before
                                result = encode(after)
                            }
                        }
                        if (path != destination || result != null)
                            edits += Edit(path, destination, original, result,
                                if (type == "recipe") "backport-standard-crafting-recipe" else "backport-datapack-folder")
                    }
                } catch (e: IllegalArgumentException) {
                    errors += "${projectDir.relativize(path)}: ${e.message}"
                }
            }
        }
        for ((targetPath, candidates) in edits.groupBy { it.target }) {
            if (candidates.size > 1 || (candidates.single().source != targetPath &&
                        Files.exists(targetPath, java.nio.file.LinkOption.NOFOLLOW_LINKS))) {
                errors += "Backport resource path collides with ${projectDir.relativize(targetPath)}"
            }
            var parent = targetPath.parent
            while (parent != null && parent != projectDir) {
                if (Files.isSymbolicLink(parent)) errors += "Backport resource path crosses a symbolic link: $parent"
                if (Files.exists(parent) && !Files.isDirectory(parent)) errors += "Backport resource parent is not a directory: $parent"
                parent = parent.parent
            }
        }
        val changes = edits.map {
            Change(it.source, 1, "Translate standard data for $target",
                it.original ?: projectDir.relativize(it.source).invariantSeparatorsPathString,
                it.result ?: projectDir.relativize(it.target).invariantSeparatorsPathString,
                Confidence.HIGH, it.rule)
        }
        if (apply && errors.isNotEmpty()) return PassResult(name, emptyList(), errors.distinct())
        if (apply) for (edit in edits) {
            if (edit.source != edit.target) {
                Files.createDirectories(edit.target.parent)
                Files.move(edit.source, edit.target)
            }
            edit.result?.let { edit.target.writeText(it) }
        }
        return PassResult(name, changes, errors.distinct())
    }

    private fun pack(doc: JsonObject): JsonObject {
        require("overlays" !in doc) { "Pack overlay format contracts need dedicated validation" }
        val pack = doc["pack"] as? JsonObject ?: throw IllegalArgumentException("Missing pack metadata")
        val formats = if (nextToMiddle) mapOf(
            "pack_format" to JsonPrimitive(48),
            "supported_formats" to JsonObject(mapOf("min_inclusive" to JsonPrimitive(34), "max_inclusive" to JsonPrimitive(48)))
        ) else mapOf("pack_format" to JsonPrimitive(15))
        return JsonObject(doc + ("pack" to JsonObject(pack.filterKeys { it !in packKeys } + formats)))
    }

    private fun recipe(doc: JsonObject): JsonObject {
        val type = string(doc["type"]) ?: throw IllegalArgumentException("Missing recipe serializer id")
        val family = type.removePrefix("minecraft:")
        if (family !in setOf("crafting_shaped", "crafting_shapeless")) {
            require(nextToMiddle) { "No checked Forge 1.20.1 codec for recipe serializer $type" }
            return doc
        }
        require(doc.keys.none { it.endsWith(":conditions") }) { "Conditional recipes require a route-specific loader contract" }
        val result = doc["result"] as? JsonObject ?: throw IllegalArgumentException("Not a crafting result object")
        val item = string(result["id"])
        require(item != null && id.matches(item)) { "Expected a concrete namespaced crafting result id" }
        val replacement = if (nextToMiddle) result else {
            require(result.keys.all { it == "id" || it == "count" }) { "Crafting result components need a lossless 1.20.1 NBT adapter" }
            JsonObject(result.filterKeys { it != "id" } + ("item" to JsonPrimitive(item)))
        }
        val content = if (family == "crafting_shaped") {
            val key = doc["key"] as? JsonObject ?: throw IllegalArgumentException("Missing shaped recipe key")
            "key" to JsonObject(key.mapValues { (_, entry) -> ingredient(entry) })
        } else {
            val ingredients = doc["ingredients"] as? JsonArray ?: throw IllegalArgumentException("Missing shapeless recipe ingredients")
            "ingredients" to JsonArray(ingredients.map(::ingredient))
        }
        return JsonObject(doc + ("result" to replacement) + content)
    }

    private fun ingredient(value: JsonElement): JsonElement = when {
        value is JsonArray -> {
            require(value.isNotEmpty() && value.none { it is JsonArray }) { "Empty or nested ingredient alternatives need explicit validation" }
            JsonArray(value.map(::ingredient))
        }
        nextToMiddle && value is JsonPrimitive && value.isString -> {
            val name = value.content
            val targetId = name.removePrefix("#")
            require(id.matches(targetId)) { "Unsupported ingredient identifier '$name'" }
            JsonObject(mapOf((if (name.startsWith("#")) "tag" else "item") to JsonPrimitive(targetId)))
        }
        value is JsonObject && value.size == 1 && (value.keys.single() in setOf("item", "tag")) -> {
            val only = string(value.values.single())
            require(only != null && id.matches(only)) { "Unsupported ingredient id: $value" }
            if (middleToOld && value.keys.single() == "tag")
                JsonObject(mapOf("tag" to JsonPrimitive(legacyItemTag(only))))
            else value
        }
        else -> throw IllegalArgumentException("Custom or composite ingredient codec is not yet supported: $value")
    }

    private fun legacyItemTag(name: String): String {
        if (name.startsWith("minecraft:")) return name
        require(name in COMMON_ITEM_TAGS) { "Non-vanilla tag needs an explicit Forge registry mapping: $name" }
        return "forge:" + name.removePrefix("c:")
    }

    /** Only the checked generated recipe-unlock shape. Do not relocate arbitrary modern triggers. */
    private fun recipeAdvancement(doc: JsonObject): JsonObject {
        require(string(doc["parent"]) == "minecraft:recipes/root" &&
            doc.keys == setOf("parent", "criteria", "requirements", "rewards")) {
            "No checked Forge codec for this nonstandard advancement"
        }
        val criteria = doc["criteria"] as? JsonObject ?: throw IllegalArgumentException("Missing advancement criteria")
        require(criteria.isNotEmpty()) { "Empty advancement criteria" }
        val result = criteria.mapValues { (_, criterion) ->
            val row = criterion as? JsonObject ?: throw IllegalArgumentException("Unsupported advancement criterion")
            val conditions = row["conditions"] as? JsonObject ?: throw IllegalArgumentException("Missing advancement conditions")
            require(row.keys == setOf("trigger", "conditions")) { "Unsupported additional advancement criterion fields" }
            when (string(row["trigger"])) {
                "minecraft:recipe_unlocked" -> {
                    require(conditions.keys == setOf("recipe") && string(conditions["recipe"])?.let(id::matches) == true) {
                        "Unsupported advancement recipe trigger"
                    }
                    row
                }
                "minecraft:inventory_changed" -> {
                    val items = conditions["items"] as? JsonArray ?: throw IllegalArgumentException("Missing advancement items")
                    require(conditions.keys == setOf("items") && items.isNotEmpty()) { "Unsupported advanced inventory predicates" }
                    val converted = items.map { predicate ->
                        val item = predicate as? JsonObject ?: throw IllegalArgumentException("Expected advancement item predicate")
                        val name = string(item["items"])
                        require(item.keys == setOf("items") && name != null && id.matches(name.removePrefix("#"))) {
                            "Unsupported advancement item predicate"
                        }
                        if (name.startsWith("#")) JsonObject(mapOf("tag" to JsonPrimitive(legacyItemTag(name.removePrefix("#")))))
                        else JsonObject(mapOf("items" to JsonArray(listOf(JsonPrimitive(name)))))
                    }
                    JsonObject(row + ("conditions" to JsonObject(mapOf("items" to JsonArray(converted)))))
                }
                else -> throw IllegalArgumentException("No checked Forge advancement trigger codec")
            }
        }
        return JsonObject(doc + ("criteria" to JsonObject(result)))
    }

    private fun objectOf(input: String): JsonObject = Json.parseToJsonElement(input) as? JsonObject
        ?: throw IllegalArgumentException("Expected JSON object")
    private fun encode(value: JsonObject) = json.encodeToString(JsonObject.serializer(), value) + "\n"
    private fun string(value: JsonElement?) = (value as? JsonPrimitive)?.takeIf { it.isString }?.content

    companion object {
        // Source/oracle parity for the CW cohort only. Not a blanket namespace/prefix rewrite.
        private val COMMON_ITEM_TAGS = setOf("c:feathers", "c:gems/diamond", "c:glass_panes", "c:ingots/gold",
            "c:ingots/iron", "c:nether_stars", "c:rods/wooden", "c:storage_blocks/diamond")


        // 1.20.1 only recognizes these old folders; custom and future registries are never guessed.
        private val FOLDERS = listOf(
            "advancement" to "advancements", "recipe" to "recipes", "structure" to "structures",
            "loot_table" to "loot_tables", "predicate" to "predicates", "item_modifier" to "item_modifiers",
            "function" to "functions", "tags/block" to "tags/blocks", "tags/item" to "tags/items",
            "tags/entity_type" to "tags/entity_types", "tags/fluid" to "tags/fluids",
            "tags/game_event" to "tags/game_events", "tags/damage_type" to "tags/damage_types",
            "tags/function" to "tags/functions", "tags/worldgen/biome" to "tags/worldgen/biomes",
            "tags/worldgen/structure" to "tags/worldgen/structures"
        ).associate { (from, to) -> from.split('/') to to.split('/') }
    }
}
