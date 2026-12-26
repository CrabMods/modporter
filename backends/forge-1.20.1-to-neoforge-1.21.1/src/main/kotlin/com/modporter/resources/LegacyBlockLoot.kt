package com.modporter.resources

import kotlinx.serialization.json.*

/** The 1.20.1 block drop predicates and container functions whose data moved to item components. */
internal object LegacyBlockLoot {
    private val containerKeys = setOf("Lock", "LootTable", "LootTableSeed")
    private val id = Regex("[a-z0-9_.-]+:[a-z0-9_./-]+")

    fun migrate(text: String): String {
        if ("minecraft:match_tool" !in text && "minecraft:set_contents" !in text) return text
        val table = Json.parseToJsonElement(text) as? JsonObject ?: return text
        if (table["type"] != JsonPrimitive("minecraft:block")) return text
        val pools = table["pools"] as? JsonArray ?: return text
        val after = JsonObject(table + ("pools" to JsonArray(pools.map { pool ->
            if (pool !is JsonObject) pool else children(conditions(pool), "entries")
        })))
        if (after == table) return text
        return Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), after) + "\n"
    }

    private fun children(obj: JsonObject, field: String): JsonObject {
        val list = obj[field] as? JsonArray ?: return obj
        val changed = list.map { entry ->
            if (entry !is JsonObject) return@map entry
            when (entry["type"]?.jsonPrimitive?.content) {
                "minecraft:alternatives", "minecraft:sequence", "minecraft:group" -> children(conditions(entry), "children")
                "minecraft:item" -> container(conditions(entry))
                else -> entry
            }
        }
        return JsonObject(obj + (field to JsonArray(changed)))
    }

    private fun conditions(element: JsonObject): JsonObject {
        val tests = element["conditions"] as? JsonArray ?: return element
        return JsonObject(element + ("conditions" to JsonArray(tests.map(::condition))))
    }

    private fun condition(test: JsonElement): JsonElement {
        if (test !is JsonObject) return test
        when (test["condition"]?.jsonPrimitive?.content) {
            "minecraft:any_of", "minecraft:all_of" -> {
                val terms = test.getValue("terms").jsonArray
                return JsonObject(test + ("terms" to JsonArray(terms.map(::condition))))
            }
            "minecraft:inverted" -> return JsonObject(test + ("term" to condition(test.getValue("term"))))
            "minecraft:match_tool" -> Unit
            else -> return test
        }
        val predicate = test["predicate"] as? JsonObject ?: return test
        if (predicate.keys != setOf("enchantments")) return test
        val entries = predicate.getValue("enchantments").jsonArray
        require(entries.isNotEmpty() && entries.all { entry ->
            entry is JsonObject && entry.keys == setOf("enchantment", "levels") &&
                entry["enchantment"]?.jsonPrimitive?.let { it.isString && id.matches(it.content) } == true &&
                entry["levels"] is JsonObject
        }) { "Ambiguous tool enchantment predicate: $predicate" }
        val typed = JsonArray(entries.map { entry ->
            JsonObject(entry.jsonObject - "enchantment" + ("enchantments" to entry.jsonObject.getValue("enchantment")))
        })
        return JsonObject(test + ("predicate" to buildJsonObject {
            putJsonObject("predicates") { put("minecraft:enchantments", typed) }
        }))
    }

    private fun container(item: JsonObject): JsonObject {
        val functions = item["functions"] as? JsonArray ?: return item
        if (functions.size != 3 || functions.any { it !is JsonObject }) return item
        val (name, copy, contents) = functions.map { it.jsonObject }
        if (name != buildJsonObject { put("function", "minecraft:copy_name"); put("source", "block_entity") } ||
            copy["function"] != JsonPrimitive("minecraft:copy_nbt") || copy["source"] != JsonPrimitive("block_entity") ||
            contents["function"] != JsonPrimitive("minecraft:set_contents") || contents["type"] != item["name"] ||
            item["name"]?.jsonPrimitive?.let { it.isString && id.matches(it.content) } != true) return item
        val entries = contents["entries"] as? JsonArray ?: return item
        val dynamic = buildJsonObject { put("type", "minecraft:dynamic"); put("name", "minecraft:contents") }
        if (entries.singleOrNull() != dynamic) return item
        val expected = containerKeys.map { key ->
            buildJsonObject { put("op", "replace"); put("source", key); put("target", "BlockEntityTag.$key") }
        }
        val ops = copy["ops"] as? JsonArray
        require(copy.keys == setOf("function", "source", "ops") &&
            contents.keys == setOf("function", "type", "entries") && ops?.size == expected.size &&
            ops.toSet() == expected.toSet()) { "Container drop has extra state or a different copy contract" }
        // Preserve the dynamic contents callback. Copying the container component
        // as well would duplicate that path and ignore the source callback.
        val changed = buildJsonArray {
            addJsonObject {
                put("function", "minecraft:copy_components")
                put("source", "block_entity")
                putJsonArray("include") { add("minecraft:custom_name"); add("minecraft:lock"); add("minecraft:container_loot") }
            }
            add(JsonObject(contents - "type" + ("component" to JsonPrimitive("minecraft:container"))))
        }
        return JsonObject(item + ("functions" to changed))
    }
}
