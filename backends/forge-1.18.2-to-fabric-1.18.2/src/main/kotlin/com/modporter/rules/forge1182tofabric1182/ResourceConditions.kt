package com.modporter.rules.forge1182tofabric1182

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken

/** Neither loader's resource-loading predicates have a proven equivalent on this route. */
internal object ResourceConditions {
    private val loaderKeys = setOf("fabric:load_conditions", "fabric:resource_conditions",
        "forge:conditions", "neoforge:conditions")
    private val lootResources = setOf("loot_tables", "predicates", "item_modifiers")
    private val vanillaPredicate = Regex("(?:minecraft:)?[a-z0-9_./-]+")

    fun verify(path: String, text: String) {
        val data = path.startsWith("src/main/resources/data/")
        val kind = path.removePrefix("src/main/resources/data/").substringAfter('/', "").substringBefore('/')
        // Read keys as tokens, including escaped names. A duplicate must never hide a predicate.
        JsonReader(text.reader()).use { reader ->
            fun value(parents: List<String>, lootPredicate: Boolean = false) {
                require(parents.size <= 128)
                val key = parents.lastOrNull()
                if (lootPredicate) require(reader.peek() == JsonToken.BEGIN_OBJECT)
                when (reader.peek()) {
                    JsonToken.BEGIN_OBJECT -> {
                        val seen = mutableSetOf<String>()
                        reader.beginObject()
                        while (reader.hasNext()) {
                            val name = reader.nextName()
                            require(seen.add(name) && name !in loaderKeys)
                            if (name == "conditions" && data) {
                                // Only the criterion's object or a list of vanilla loot predicates is
                                // unrelated. Forge can also gate the advancement itself at the root.
                                val criterion = kind == "advancements" && parents.size == 2 &&
                                    parents.first() == "criteria" && reader.peek() == JsonToken.BEGIN_OBJECT
                                val loot = kind in lootResources && reader.peek() == JsonToken.BEGIN_ARRAY
                                require(criterion || loot) { "Unproven resource conditions" }
                            }
                            if (lootPredicate && name == "condition") {
                                require(reader.peek() == JsonToken.STRING && vanillaPredicate.matches(reader.nextString()))
                            } else value(parents + name)
                        }
                        if (lootPredicate) require("condition" in seen)
                        reader.endObject()
                    }
                    JsonToken.BEGIN_ARRAY -> {
                        reader.beginArray()
                        val predicates = data && kind in lootResources && key == "conditions"
                        while (reader.hasNext()) value(parents + "[]", predicates)
                        reader.endArray()
                    }
                    JsonToken.STRING -> {
                        val literal = reader.nextString()
                        require(key != "type" || literal != "forge:conditional")
                        if (key == "condition") require(literal.substringBefore(':') !in setOf("forge", "fabric", "neoforge"))
                    }
                    JsonToken.NUMBER, JsonToken.BOOLEAN, JsonToken.NULL -> reader.skipValue()
                    else -> error("Invalid JSON value")
                }
            }
            value(emptyList())
            require(reader.peek() == JsonToken.END_DOCUMENT)
        }
    }
}
