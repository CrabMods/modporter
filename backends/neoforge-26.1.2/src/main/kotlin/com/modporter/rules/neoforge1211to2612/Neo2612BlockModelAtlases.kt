package com.modporter.rules.neoforge1211to2612

import com.modporter.core.pipeline.ReportNote
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/** Bind material aliases to the slot declarations reached by source block-state model/parent/texture references. */
internal object Neo2612BlockModelAtlases {
    const val RULE = "neo2612-block-model-item-atlas"
    private val contract by lazy { Json.parseToJsonElement(requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/block-model-atlas.json"))
        .bufferedReader().use { it.readText() }).jsonObject }
    private fun setting(name: String) = contract.getValue(name).jsonPrimitive.content
    private fun id(raw: String): String {
        val result = if (':' in raw) raw else "minecraft:$raw"
        require(result.matches(Regex("[a-z0-9_.-]+:[a-z0-9_./-]+")) && result.substringAfter(':').split('/').none { it in setOf("", ".", "..") }) { "Unsafe block model material id: $raw" }
        return result
    }
    private data class Model(val file: Path, val json: JsonObject)
    private data class Slot(val model: Model, val key: String, val value: JsonElement)

    fun migrate(project: Path, roots: List<Path>, read: (Path) -> String, exists: (Path) -> Boolean,
                cutout: Neo2612CutoutAtlas?, update: (Path, String) -> Unit): List<ReportNote> {
        val blockRoots = linkedSetOf<String>()
        fun applications(value: JsonElement) {
            if (value is JsonArray) value.forEach(::applications)
            if (value is JsonObject) (value["model"] as? JsonPrimitive)?.takeIf { it.isString }?.let { blockRoots += id(it.content) }
        }
        for (root in roots.distinct()) {
            val assets = root.resolve("assets")
            if (!assets.isDirectory()) continue
            for (namespace in assets.listDirectoryEntries().filter { it.isDirectory() }) {
                val states = namespace.resolve("blockstates")
                if (!states.isDirectory()) continue
                Files.walk(states).use { paths -> paths.filter { it.isRegularFile() && it.extension == "json" }.sorted().forEach { path ->
                    val json = Json.parseToJsonElement(read(path)).jsonObject
                    (json["variants"] as? JsonObject)?.values?.forEach(::applications)
                    (json["multipart"] as? JsonArray)?.forEach { part -> (part as? JsonObject)?.get("apply")?.let(::applications) }
                } }
            }
        }
        if (blockRoots.isEmpty()) return emptyList()
        val models = linkedMapOf<String, Model?>()
        fun model(name: String): Model? = models.getOrPut(name) {
            val candidates = roots.distinct().map { it.resolve("assets/${name.substringBefore(':')}/models/${name.substringAfter(':')}.json") }.filter { it.isRegularFile() }
            require(candidates.size <= 1) { "Block model $name has several source definitions; their pack override order needs proof" }
            candidates.singleOrNull()?.let { Model(it, Json.parseToJsonElement(read(it)).jsonObject) }
        }
        val changes = linkedMapOf<Path, MutableMap<String, JsonElement>>()
        val aliases = sortedMapOf<String, String>()
        val mod = Neo2612ModMetadata.modIdOrNull(project)
        val prefix = setting("aliasPrefix")
        val seenRoots = mutableSetOf<String>()
        for (name in blockRoots.sorted()) {
            if (!seenRoots.add(name)) continue
            val chain = mutableListOf<Model>()
            val parents = mutableSetOf<String>()
            var current: String? = name
            while (current != null) {
                require(parents.add(current)) { "Block model parent cycle: $name -> $current" }
                val value = model(current) ?: break
                chain += value
                current = (value.json["parent"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(::id)
            }
            if (chain.isEmpty()) continue
            val slots = linkedMapOf<String, Slot>()
            for (value in chain.asReversed()) for ((key, texture) in (value.json["textures"] as? JsonObject).orEmpty()) slots[key] = Slot(value, key, texture)
            val geometry = chain.firstOrNull { "elements" in it.json }
            val used = linkedSetOf("particle")
            if (geometry == null) used += slots.keys // A vanilla parent supplies the geometry; all declared slots remain in its domain.
            else for (element in (geometry.json["elements"] as? JsonArray).orEmpty()) {
                for (face in ((element as? JsonObject)?.get("faces") as? JsonObject).orEmpty().values) {
                    ((face as? JsonObject)?.get("texture") as? JsonPrimitive)?.takeIf { it.isString }?.let { used += it.content.removePrefix("#") }
                }
            }
            fun resolve(key: String, visited: MutableSet<String> = mutableSetOf()): Slot? {
                require(visited.add(key)) { "Block model texture reference cycle: $name #$key" }
                val slot = slots[key] ?: return null
                val reference = (slot.value as? JsonPrimitive)?.takeIf { it.isString }?.content
                return if (reference?.startsWith("#") == true) resolve(reference.removePrefix("#"), visited) else slot
            }
            for (key in used) {
                val slot = resolve(key) ?: continue
                val raw = when (val texture = slot.value) {
                    is JsonPrimitive -> texture.takeIf { it.isString }?.content
                    is JsonObject -> (texture["sprite"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    else -> null
                } ?: continue
                val sprite = id(raw)
                if (!sprite.substringAfter(':').startsWith(setting("legacyTexturePrefix"))) continue
                require(chain.none { "loader" in it.json }) { "Custom geometry reaching item sprite $sprite needs its own atlas/material contract: $name" }
                val owner = requireNotNull(mod) { "Block model atlas aliases need a literal owning mod id" }
                require(slot.model.file.startsWith(project.resolve("src/main/resources"))) { "Generated block model materials need datagen atlas transport before regeneration: ${slot.model.file}" }
                val texture = roots.distinct().map { it.resolve("assets/${sprite.substringBefore(':')}/textures/${sprite.substringAfter(':')}.png") }.filter { it.isRegularFile() }
                require(texture.size == 1) { "Block model item sprite $sprite needs one source-bound texture resource (or a pinned runtime resource): $name" }
                val alias = "$owner:$prefix${sprite.substringBefore(':')}/${sprite.substringAfter(':')}"
                require(roots.none { it.resolve("assets/$owner/textures/${alias.substringAfter(':')}.png").exists() }) { "Block atlas alias collides with an authored texture: $alias" }
                aliases[sprite] = alias
                changes.getOrPut(slot.model.file) { slot.model.json.toMutableMap() }
                val textures = (changes.getValue(slot.model.file)["textures"] as JsonObject).toMutableMap()
                textures[slot.key] = if (slot.value is JsonObject) JsonObject(slot.value + ("sprite" to JsonPrimitive(alias))) else JsonPrimitive(alias)
                changes.getValue(slot.model.file)["textures"] = JsonObject(textures)
            }
        }
        if (aliases.isEmpty()) return emptyList()
        val owner = requireNotNull(mod)
        val main = project.resolve("src/main/resources")
        val atlasPath = setting("atlas")
        val files = roots.distinct().map { it.resolve(atlasPath) }.filter(exists)
        require(files.size <= 1 && (files.isEmpty() || files.single() == main.resolve(atlasPath))) { "Blocks atlas outside the main resource root needs regeneration/pack-order transport" }
        val file = files.singleOrNull() ?: main.resolve(atlasPath)
        val document = if (exists(file)) Json.parseToJsonElement(read(file)).jsonObject else buildJsonObject { put("sources", JsonArray(emptyList())) }
        val sources = document["sources"] as? JsonArray ?: throw IllegalArgumentException("Blocks atlas has no sources array: $file")
        val copyType = cutout?.requested(project)
        (cutout ?: Neo2612CutoutAtlas()).proveDisjointSources(roots, file, sources, owner, prefix, copyType)
        val single = aliases.map { (resource, alias) -> buildJsonObject { put("type", setting("sourceType")); put("resource", resource); put("sprite", alias) } }
        val at = if (copyType != null && sources.lastOrNull()?.jsonObject?.get("type")?.jsonPrimitive?.content == copyType) sources.size - 1 else sources.size
        val merged = JsonObject(document + ("sources" to JsonArray(sources.take(at) + single + sources.drop(at))))
        val json = Json { prettyPrint = true }
        // Nothing is emitted until the whole graph and atlas have been proved.
        for ((path, value) in changes) update(path, json.encodeToString(JsonObject.serializer(), JsonObject(value)) + "\n")
        update(file, json.encodeToString(JsonObject.serializer(), merged) + "\n")
        return listOf(ReportNote("Block model texture atlases", "${aliases.size} source item textures reached by block-state model slots get unique blocks-atlas aliases through native SingleFile sources. Original PNG/animation resources, slot references, UVs and item-atlas ids remain intact. ${aliases.entries.joinToString { "${it.key} -> ${it.value}" }}"))
    }
}
