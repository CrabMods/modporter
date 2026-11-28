package com.modporter.rules.neoforge1211to2612

import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/** 1.21.1 TrimPatterns#getFromTemplate used the registry key of a pattern whose templateItem matched the input. */
internal class Neo2612TrimPatterns(roots: List<Path>) {
    private val byPattern = linkedMapOf<String, String>()
    init {
        val pinned = Json.parseToJsonElement(requireNotNull(javaClass.getResourceAsStream(
            "/rules/neoforge1211to2612/vanilla-trim-patterns.json")).bufferedReader().use { it.readText() }).jsonObject
        require(pinned.getValue("from").jsonPrimitive.content == "neoforge@1.21.1")
        pinned.getValue("patterns").jsonObject.forEach { (pattern, template) -> byPattern[pattern] = template.jsonPrimitive.content }
        val own = linkedMapOf<String, String>()
        for (root in roots) {
            val data = root.resolve("data")
            if (!data.isDirectory()) continue
            for (namespace in data.listDirectoryEntries().filter { it.isDirectory() }.sorted()) {
                val folder = namespace.resolve("trim_pattern")
                if (!folder.isDirectory()) continue
                Files.walk(folder).use { files -> files.filter { it.isRegularFile() && it.extension == "json" }.sorted().toList() }.forEach { file ->
                    val key = namespace.name + ":" + folder.relativize(file).invariantSeparatorsPathString.removeSuffix(".json")
                    val value = requireNotNull(Json.parseToJsonElement(file.readText()).jsonObject["template_item"] as? JsonPrimitive) {
                        "Source trim pattern $key has no literal template_item: $file"
                    }
                    require(value.isString) { "Source trim pattern $key has no literal template_item: $file" }
                    val item = identifier(value.content)
                    require(key !in own || own[key] == item) { "Source trim pattern $key has conflicting template items in resource roots" }
                    own[key] = item
                }
            }
        }
        byPattern.putAll(own) // A project's explicit minecraft namespace entry overrides the vanilla entry with that key.
    }
    private val byTemplate get() = byPattern.entries.groupBy({ Neo2612RecipeData.itemId(it.value) }, { it.key })

    fun pattern(template: JsonElement, where: String): String {
        val converted = Neo2612RecipeData.ingredient(template, "$where#template")
        require(converted is JsonPrimitive && converted.isString && !converted.content.startsWith('#')) {
            "Smithing trim pattern needs one direct template item, not a tag, union or custom ingredient: $where"
        }
        val item = identifier(converted.content)
        val patterns = byTemplate[item].orEmpty()
        require(patterns.size == 1) { "Smithing trim pattern for $item is not uniquely source-bound (${patterns.joinToString()}): $where" }
        return patterns.single()
    }

    /** Same source bindings for the generated builder adapter; unknown or ambiguous templates refuse at the data run. */
    fun javaEntries(): String = byTemplate.toSortedMap().entries.joinToString(",\n") { (template, patterns) ->
        "Map.entry(\"$template\", List.of(${patterns.sorted().joinToString(", ") { "\"$it\"" }}))"
    }

    private fun identifier(value: String): String {
        val result = if (':' in value) value else "minecraft:$value"
        require(result.matches(Regex("[a-z0-9_.-]+:[a-z0-9/._-]+"))) { "Source trim pattern has an invalid identifier: $value" }
        return result
    }
}
