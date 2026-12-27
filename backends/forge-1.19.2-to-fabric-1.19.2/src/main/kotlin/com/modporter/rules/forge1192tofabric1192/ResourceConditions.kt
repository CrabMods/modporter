package com.modporter.rules.forge1192tofabric1192

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken

/** Inspect decoded names before any map can collapse duplicates or hide a conditional branch. */
internal object ResourceConditions {
    private val loaderKeys = setOf("fabric:load_conditions", "forge:conditions", "neoforge:conditions")
    private val lootResources = setOf("loot_tables", "predicates", "item_modifiers")

    fun verify(path: String, text: String) {
        val data = path.startsWith("src/main/resources/data/")
        val kind = path.substringAfter("/data/").substringAfter('/').substringBefore('/')
        JsonReader(text.reader()).use { input ->
            fun visit(depth: Int, key: String? = null, parent: String? = null, predicate: Boolean = false) {
                require(depth <= 128) { "Resource JSON exceeds the inspection depth" }
                if (predicate) require(input.peek() == JsonToken.BEGIN_OBJECT) { "Expected a vanilla loot predicate" }
                when (input.peek()) {
                    JsonToken.BEGIN_OBJECT -> {
                        input.beginObject()
                        val keys = mutableSetOf<String>()
                        while (input.hasNext()) {
                            val name = input.nextName()
                            require(keys.add(name)) { "Duplicate resource JSON key" }
                            require(name !in loaderKeys) { "Unsupported loader resource conditions" }
                            if (data && name == "conditions") {
                                // Only vanilla advancement criteria and loot predicates use these nested shapes.
                                require((kind == "advancements" && parent == "criteria" && depth == 2 &&
                                    input.peek() == JsonToken.BEGIN_OBJECT) ||
                                    (kind in lootResources && depth > 0 && input.peek() == JsonToken.BEGIN_ARRAY)) {
                                    "Unsupported loader resource conditions"
                                }
                            }
                            if (predicate && name == "condition") {
                                require(input.peek() == JsonToken.STRING &&
                                    input.nextString().matches(Regex("""(?:minecraft:)?[a-z0-9_./-]+"""))) {
                                    "Unproven loot predicate owner"
                                }
                            } else {
                                visit(depth + 1, name, key)
                            }
                        }
                        require(!predicate || "condition" in keys) { "Missing vanilla loot predicate" }
                        input.endObject()
                    }
                    JsonToken.BEGIN_ARRAY -> {
                        input.beginArray()
                        while (input.hasNext()) visit(depth + 1, predicate = data && key == "conditions")
                        input.endArray()
                    }
                    JsonToken.STRING -> {
                        val value = input.nextString()
                        require(!(key == "type" && value == "forge:conditional") &&
                            !(key == "condition" && (value.startsWith("forge:") || value.startsWith("fabric:")))) {
                            "Unsupported loader resource predicate"
                        }
                    }
                    JsonToken.NUMBER, JsonToken.BOOLEAN, JsonToken.NULL -> input.skipValue()
                    else -> error("Invalid resource JSON")
                }
            }
            visit(0)
            require(input.peek() == JsonToken.END_DOCUMENT) { "Trailing resource JSON" }
        }
    }
}
