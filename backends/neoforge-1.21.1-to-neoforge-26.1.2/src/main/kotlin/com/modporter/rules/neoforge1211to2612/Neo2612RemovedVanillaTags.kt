// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

/** Restore exact 1.21.1 member sets for vanilla block/item tags removed in Minecraft 26.1.2 when referenced by data resources. */
internal object Neo2612RemovedVanillaTags {
    const val RULE = "neo2612-removed-vanilla-tags"

    private val table by lazy {
        val resource = "/rules/neoforge1211to2612/removed-vanilla-tags.json"
        val doc = Json.parseToJsonElement(
            requireNotNull(javaClass.getResourceAsStream(resource)) { "Missing $resource" }
                .bufferedReader().use { it.readText() }
        ).jsonObject
        require(
            doc.getValue("from").jsonPrimitive.content == "neoforge@1.21.1" &&
                doc.getValue("to").jsonPrimitive.content == "neoforge@26.1.2"
        ) { "Unexpected route header in $resource" }
        mapOf(
            "block" to loadKind(doc, "block"),
            "item" to loadKind(doc, "item")
        )
    }

    private fun loadKind(doc: JsonObject, kind: String): Map<String, JsonArray> =
        doc.getValue(kind).jsonObject.mapValues { (_, entry) ->
            entry.jsonObject.getValue("values").jsonArray
        }

    private fun normalizeTagId(raw: String): String? {
        if (!raw.startsWith('#')) return null
        val id = raw.removePrefix("#")
        return if (':' in id) id else "minecraft:$id"
    }

    private fun collectFromTagValues(doc: JsonObject, known: Set<String>, out: MutableSet<String>) {
        val values = doc["values"] as? JsonArray ?: return
        for (entry in values) {
            val raw = when (entry) {
                is JsonPrimitive -> if (entry.isString) entry.content else null
                is JsonObject -> (entry["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                else -> null
            } ?: continue
            val id = normalizeTagId(raw) ?: continue
            if (id in known) out += id
        }
    }

    private fun collectFromItemData(element: JsonElement, known: Set<String>, out: MutableSet<String>) {
        when (element) {
            is JsonPrimitive -> if (element.isString) {
                val id = normalizeTagId(element.content)
                if (id != null && id in known) out += id
            }
            is JsonArray -> element.forEach { collectFromItemData(it, known, out) }
            is JsonObject -> {
                val tagField = (element["tag"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (tagField != null) {
                    val normalized = if (':' in tagField) tagField else "minecraft:$tagField"
                    if (normalized in known) out += normalized
                }
                element.values.forEach { collectFromItemData(it, known, out) }
            }
            else -> Unit
        }
    }

    fun plan(
        project: Path,
        roots: List<Path>,
        readText: (Path) -> String,
        parseJson: (String) -> JsonElement
    ): Map<Path, JsonObject> {
        val blockTags = table.getValue("block")
        val itemTags = table.getValue("item")
        val blockKeys = blockTags.keys
        val itemKeys = itemTags.keys
        val blockSubstrings = blockKeys.map { it.substringAfter(':') }
        val itemSubstrings = itemKeys.map { it.substringAfter(':') }

        val referencedBlock = sortedSetOf<String>()
        val referencedItem = sortedSetOf<String>()

        val distinctRoots = roots.distinctBy { it.toAbsolutePath().normalize() }
        for (root in distinctRoots) {
            val data = root.resolve("data")
            if (!data.isDirectory()) continue
            val namespaces = Files.list(data).use { it.toList() }.filter { it.isDirectory() }.sorted()
            for (nsDir in namespaces) {
                val blockTagDir = nsDir.resolve("tags").resolve("block")
                if (blockTagDir.isDirectory() && blockSubstrings.isNotEmpty()) {
                    Files.walk(blockTagDir).use { stream ->
                        stream.filter { it.isRegularFile() && it.extension == "json" }.sorted().forEach { file ->
                            val text = readText(file)
                            if (blockSubstrings.none { it in text }) return@forEach
                            val doc = parseJson(text) as? JsonObject ?: return@forEach
                            collectFromTagValues(doc, blockKeys, referencedBlock)
                        }
                    }
                }
                val itemTagDir = nsDir.resolve("tags").resolve("item")
                if (itemTagDir.isDirectory() && itemSubstrings.isNotEmpty()) {
                    Files.walk(itemTagDir).use { stream ->
                        stream.filter { it.isRegularFile() && it.extension == "json" }.sorted().forEach { file ->
                            val text = readText(file)
                            if (itemSubstrings.none { it in text }) return@forEach
                            val doc = parseJson(text) as? JsonObject ?: return@forEach
                            collectFromTagValues(doc, itemKeys, referencedItem)
                        }
                    }
                }
                for (subdir in listOf("recipe", "loot_table", "advancement")) {
                    val dir = nsDir.resolve(subdir)
                    if (!dir.isDirectory() || itemSubstrings.isEmpty()) continue
                    Files.walk(dir).use { stream ->
                        stream.filter { it.isRegularFile() && it.extension == "json" }.sorted().forEach { file ->
                            val text = readText(file)
                            if (itemSubstrings.none { it in text }) return@forEach
                            val doc = parseJson(text)
                            collectFromItemData(doc, itemKeys, referencedItem)
                        }
                    }
                }
            }
        }

        val updates = linkedMapOf<Path, JsonObject>()
        fun emit(kind: String, referenced: Set<String>, defs: Map<String, JsonArray>) {
            for (tagId in referenced) {
                val relative = "data/minecraft/tags/$kind/${tagId.substringAfter(':')}.json"
                val authored = distinctRoots.map { it.resolve(relative) }.filter { it.isRegularFile() }
                require(authored.size <= 1) { "Removed vanilla tag $tagId ($kind) has several authored definitions: $authored" }
                val defaults = defs.getValue(tagId)
                val file = authored.singleOrNull()
                if (file == null) {
                    updates[project.resolve("src/main/resources").resolve(relative)] = JsonObject(
                        mapOf("replace" to JsonPrimitive(false), "values" to defaults)
                    )
                } else {
                    val current = parseJson(readText(file)).jsonObject
                    if (current["replace"] == JsonPrimitive(true)) continue
                    val values = (current["values"] as? JsonArray) ?: JsonArray(emptyList())
                    val merged = JsonArray((defaults + values).distinct())
                    if (merged != values) {
                        updates[file] = JsonObject(current + ("values" to merged))
                    }
                }
            }
        }

        emit("block", referencedBlock, blockTags)
        emit("item", referencedItem, itemTags)
        return updates
    }
}
