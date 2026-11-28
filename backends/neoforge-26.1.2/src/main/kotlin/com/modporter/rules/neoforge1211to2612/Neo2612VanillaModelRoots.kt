package com.modporter.rules.neoforge1211to2612

import kotlinx.serialization.json.*

/** Plain vanilla terminal model roots whose inherited properties are pinned across this exact route. */
internal object Neo2612VanillaModelRoots {
    private val roots: Map<String, JsonObject> by lazy {
        val data = Json.parseToJsonElement(requireNotNull(javaClass.getResourceAsStream(
            "/rules/neoforge1211to2612/vanilla-model-chain-roots.json")).bufferedReader().use { it.readText() }).jsonObject
        require(data.getValue("from").jsonPrimitive.content == "neoforge@1.21.1" && data.getValue("to").jsonPrimitive.content == "neoforge@26.1.2")
        data.getValue("roots").jsonObject.mapValues { (id, value) ->
            val entry = value.jsonObject
            require(listOf("sourceSha256", "targetSha256").all { entry[it]?.jsonPrimitive?.content?.matches(Regex("[0-9a-f]{64}")) == true })
            val source = entry.getValue("source").jsonObject
            val target = entry.getValue("target").jsonObject
            require(source.keys.all { it in setOf("gui_light", "display") } && source - "display" == target - "display") {
                "Vanilla terminal model $id has an unproven geometry, texture or light change"
            }
            val oldDisplay = source["display"]?.jsonObject.orEmpty()
            val newDisplay = target["display"]?.jsonObject.orEmpty()
            require(oldDisplay.all { (context, transform) -> newDisplay[context] == transform } &&
                (newDisplay.keys - oldDisplay.keys).all { it == "on_shelf" }) { "Vanilla terminal model $id changes a legacy display transform" }
            source
        }
    }
    val ids: Set<String> get() = roots.keys
    fun lookup(id: String): JsonObject? = roots[id]
}
