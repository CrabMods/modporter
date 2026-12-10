package com.modporter.rules

import kotlinx.serialization.json.*
import kotlin.test.assertEquals

/** Check the source-root guard as well as the child payload that older contracts exercised directly. */
internal fun legacyItemModelChild(definition: JsonElement, item: String, owner: String = item.substringBefore(':')): JsonObject {
    val root = definition.jsonObject.getValue("model").jsonObject
    assertEquals(setOf("type", "item", "model"), root.keys)
    assertEquals("$owner:modporter_legacy_registered_item", root.getValue("type").jsonPrimitive.content)
    assertEquals(item, root.getValue("item").jsonPrimitive.content)
    return root.getValue("model").jsonObject
}

internal fun legacyItemDefinitionPayload(text: String, item: String): String {
    val definition = Json.parseToJsonElement(text).jsonObject
    assertEquals(setOf("model"), definition.keys)
    return buildJsonObject { put("model", legacyItemModelChild(definition, item)) }.toString()
}
