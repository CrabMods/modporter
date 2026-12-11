package com.modporter.rules.neoforge1211to2612

import kotlinx.serialization.json.*

/** JSON of the authored predicate order; do not sort it into native range-dispatch order. */
internal object Neo2612ItemOverrideModels {
    /** Vanilla 26.1.2 index 0 and 1.21.1 both default to zero. For increasing thresholds,
     * the legacy last matching entry is the native range dispatch's greatest threshold.
     */
    fun customModelData(overrides: List<JsonObject>, fallback: JsonObject, reference: (String) -> JsonObject): JsonObject? {
        val key = "minecraft:custom_model_data"
        val entries = overrides.map { override ->
            val predicates = override["predicate"] as? JsonObject ?: return null
            val entry = predicates.entries.singleOrNull() ?: return null
            if (entry.key !in setOf("custom_model_data", key)) return null
            val threshold = (entry.value as? JsonPrimitive)?.takeIf { !it.isString }?.floatOrNull
                ?.takeIf { it.isFinite() } ?: return null
            threshold to (override["model"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        }
        if (entries.isEmpty() || entries.any { it.second.isEmpty() } ||
            entries.zipWithNext().any { (previous, next) -> previous.first >= next.first }
        ) return null
        return buildJsonObject {
            put("type", "minecraft:range_dispatch")
            put("property", key)
            put("index", 0)
            put("fallback", fallback)
            putJsonArray("entries") {
                for ((threshold, model) in entries) add(buildJsonObject {
                    put("threshold", threshold)
                    put("model", reference(model))
                })
            }
        }
    }

    fun definition(owner: String, overrides: List<JsonObject>, fallback: JsonObject,
                   bound: (String) -> Boolean, reference: (String) -> JsonObject, where: String): JsonObject = buildJsonObject {
        put("type", "$owner:modporter_legacy_overrides")
        put("fallback", fallback)
        putJsonArray("overrides") {
            for (override in overrides) add(buildJsonObject {
                val predicates = override["predicate"] as? JsonObject ?: throw IllegalArgumentException("Item override has no predicate map: $where")
                putJsonArray("predicates") {
                    for ((raw, threshold) in predicates) add(buildJsonObject {
                        val id = if (':' in raw) raw else "minecraft:$raw"
                        require(bound(id)) { "Item predicate overrides require a source-bound callback or pinned vanilla contract: $where ($id)" }
                        require((threshold as? JsonPrimitive)?.floatOrNull?.isFinite() == true) { "Item predicate threshold is not a finite source float: $where" }
                        put("property", "$owner:modporter_legacy_property"); put("id", id); put("threshold", threshold)
                    })
                }
                put("model", reference(override.getValue("model").jsonPrimitive.content))
            })
        }
    }
}
