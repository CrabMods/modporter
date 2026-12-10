package com.modporter.rules.neoforge1211to2612

import kotlinx.serialization.json.*
import java.util.zip.GZIPInputStream

/** Vanilla model chains whose 1.21.1 and 26.1.2 definitions agree except for target-only `on_shelf` display. */
internal object Neo2612VanillaModelRoots {
    private val models: Map<String, JsonObject> by lazy {
        val stream = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/vanilla-model-chains.json.gz")) {
            "Missing vanilla-model-chains.json.gz"
        }
        val data = GZIPInputStream(stream).bufferedReader().use { Json.parseToJsonElement(it.readText()) }.jsonObject
        require(data.getValue("from").jsonPrimitive.content == "neoforge@1.21.1" &&
            data.getValue("to").jsonPrimitive.content == "neoforge@26.1.2" &&
            data.getValue("sourceJarSha256").jsonPrimitive.content == Neo2612VanillaResources.sourceSha256 &&
            data.getValue("targetJarSha256").jsonPrimitive.content == Neo2612VanillaResources.targetSha256) {
            "Vanilla model chain table does not match pinned 1.21.1/26.1.2 client jars"
        }
        data.getValue("models").jsonObject.mapValues { (_, value) -> value.jsonObject }
    }
    val ids: Set<String> get() = models.keys
    fun lookup(id: String): JsonObject? = models[id]
}
