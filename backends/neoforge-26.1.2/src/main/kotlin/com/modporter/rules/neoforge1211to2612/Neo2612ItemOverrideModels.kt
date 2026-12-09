package com.modporter.rules.neoforge1211to2612

import kotlinx.serialization.json.*

/** JSON of the authored predicate order; do not sort it into native range-dispatch order. */
internal object Neo2612ItemOverrideModels {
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
                        require((threshold as? JsonPrimitive)?.floatOrNull?.isFinite() == true) { "Item predicate threshold is not a finite source float: $where" }
                        if (id == "minecraft:custom_model_data") {
                            // 1.21.1 ItemProperties.java:101-103 reads the generic int as a float, defaulting to 0.
                            // CustomModelDataExpandFix and the target numeric property use float slot 0 with the same default.
                            put("property", id)
                            put("index", 0)
                        } else {
                            require(bound(id)) { "Item predicate overrides require a source-bound callback or pinned vanilla contract: $where ($id)" }
                            put("property", "$owner:modporter_legacy_property")
                            put("id", id)
                        }
                        put("threshold", threshold)
                    })
                }
                put("model", reference(override.getValue("model").jsonPrimitive.content))
            })
        }
    }
}
