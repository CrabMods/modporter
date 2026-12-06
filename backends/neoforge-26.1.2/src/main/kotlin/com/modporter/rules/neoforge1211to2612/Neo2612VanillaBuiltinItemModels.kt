package com.modporter.rules.neoforge1211to2612

import kotlinx.serialization.json.*

/**
 * The 1.21.1 vanilla item models whose parent chain reaches `builtin/entity` (vanilla-builtin-entity-item-models.json, both
 * client jar hashes recorded). 1.21.1 ItemRenderer drew an item whose model resolved to such a chain through the stack's
 * IClientItemExtensions custom renderer after the chain's display transform; 26.1.2 dropped `builtin/entity`, so the vanilla
 * model of the same id is a plain model. [Entry.sameResolution] records whether the 26.1.2 model of that id resolves the same
 * display transforms (every 1.21.1 display context), gui_light and textures.
 */
object Neo2612VanillaBuiltinItemModels {
    data class Entry(val chain: List<String>, val sameResolution: Boolean, val added2612: List<String>)

    private val hash = Regex("[0-9a-f]{64}")
    private val entries: Map<String, Entry> by lazy {
        val document = Json.parseToJsonElement(requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/vanilla-builtin-entity-item-models.json"))
            .bufferedReader().use { it.readText() }).jsonObject
        require(document["from"]?.jsonPrimitive?.content == "neoforge@1.21.1" && document["to"]?.jsonPrimitive?.content == "neoforge@26.1.2")
        require(listOf("sourceSha256", "targetSha256").all { document[it]?.jsonPrimitive?.content?.matches(hash) == true }) { "Vanilla builtin item model table has no jar hashes" }
        document.getValue("models").jsonObject.mapValues { (id, value) ->
            val record = value.jsonObject
            val chain = record.getValue("chain1211").jsonArray.map { it.jsonPrimitive.content }
            require(chain.first() == id && chain.last() == "minecraft:builtin/entity") { "Vanilla builtin item model $id has no chain to builtin/entity" }
            Entry(chain, record.getValue("sameResolution").jsonPrimitive.boolean, record["added2612"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content })
        }
    }

    /** The table entry of a namespaced vanilla model id, or null when its 1.21.1 chain does not reach builtin/entity. */
    fun lookup(id: String): Entry? = entries[id]

    /** Namespaced 1.21.1 vanilla builtin/entity item model ids whose 26.1.2 model resolves the same display transforms and textures. */
    fun sameResolutionIds(): Set<String> = entries.filterValues { it.sameResolution }.keys.toSortedSet()
}
