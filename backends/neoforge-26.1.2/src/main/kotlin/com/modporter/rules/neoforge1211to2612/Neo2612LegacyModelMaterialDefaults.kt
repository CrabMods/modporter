package com.modporter.rules.neoforge1211to2612

import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/** Serialize the old resolver's undefined-material default where the pinned vanilla parent requires that leaf. */
internal object Neo2612LegacyModelMaterialDefaults {
    const val RULE = "neo2612-legacy-model-material-defaults"
    private val contract by lazy { Json.parseToJsonElement(requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/legacy-model-material-defaults.json"))
        .bufferedReader().use { it.readText() }).jsonObject }
    fun migrate(roots: List<Path>, read: (Path) -> String, update: (Path, String) -> Unit) {
        val parents = contract.getValue("vanillaParents").jsonObject
        for (root in roots.distinct()) {
            val assets = root.resolve("assets")
            if (!assets.isDirectory()) continue
            for (namespace in assets.listDirectoryEntries().filter { it.isDirectory() }) {
                val models = namespace.resolve("models")
                if (!models.isDirectory()) continue
                Files.walk(models).use { files -> files.filter { it.isRegularFile() && it.extension == "json" }.sorted().forEach { file ->
                    val model = Json.parseToJsonElement(read(file)).jsonObject
                    if ("loader" in model) return@forEach
                    val raw = (model["parent"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@forEach
                    val parent = if (':' in raw) raw else "minecraft:$raw"
                    val leaves = parents[parent]?.jsonArray ?: return@forEach
                    // A project-supplied parent has its own contract; do not assume vanilla's slot aliases.
                    if (roots.any { it.resolve("assets/${parent.substringBefore(':')}/models/${parent.substringAfter(':')}.json").isRegularFile() }) return@forEach
                    require(model["textures"] == null || model["textures"] is JsonObject) { "Legacy material defaults require a source textures object: $file" }
                    val textures = (model["textures"] as? JsonObject).orEmpty().toMutableMap()
                    var changed = false
                    for (leaf in leaves) if (leaf.jsonPrimitive.content !in textures) {
                        textures[leaf.jsonPrimitive.content] = contract.getValue("fallbackSprite"); changed = true
                    }
                    if (changed) update(file, Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), JsonObject(model + ("textures" to JsonObject(textures)))) + "\n")
                } }
            }
        }
    }
}
