// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.modporter.core.pipeline.ReportNote
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/**
 * In Minecraft 1.21.1, `RegistryDataLoader` loaded `data/<ns>/dimension/<id>.json` only, and `TagManager` later
 * bound `data/<ns>/tags/dimension/<id>.json` against `finalDimensions` after `WorldDimensions.bake(...)` populated
 * built-in and `world_preset` dimensions (`overworld`, `the_nether`, `the_end`, custom preset dimensions).
 *
 * In Minecraft 26.1.2, `ResourceManagerRegistryLoadTask` eagerly loads `tags/dimension/<id>.json` during
 * `RegistryDataLoader` before `WorldDimensions.bake(...)`, crashing `MappedRegistry#freeze` with unbound
 * `Holder.Reference` errors on any required entry whose dimension comes only from built-in/world presets;
 * `WorldDimensions.bake` then creates a fresh `Registries.LEVEL_STEM` registry without dimension tags until
 * a manual `/reload`.
 *
 * This rule:
 * 1. Marks built-in/world-preset dimension entries (not backed by standalone `data/<ns>/dimension/<id>.json`)
 *    in `data/<ns>/tags/dimension/<id>.json` as `"required": false`.
 * 2. Generates a zero-reflection `LegacyDimensionTags` `ServerAboutToStartEvent` listener that binds
 *    `Registries.LEVEL_STEM` tags before levels load.
 */
internal object Neo2612DimensionTags {
    const val RULE = "neo2612-dimension-tags"

    private val BUILTIN_WORLD_PRESET_DIMENSIONS = setOf(
        "minecraft:overworld",
        "minecraft:the_nether",
        "minecraft:the_end"
    )

    data class Plan(
        val updates: Map<Path, JsonObject>,
        val supportSource: Pair<Path, String>?,
        val notes: List<ReportNote>
    )

    private fun normalizeId(raw: String): String = if (':' in raw) raw else "minecraft:$raw"

    fun plan(
        project: Path,
        roots: List<Path>,
        readText: (Path) -> String,
        parseJson: (String) -> JsonElement
    ): Plan {
        val declaredDimensions = mutableSetOf<String>()
        val worldPresetDimensions = BUILTIN_WORLD_PRESET_DIMENSIONS.toMutableSet()

        for (root in roots) {
            val data = root.resolve("data")
            if (!data.isDirectory()) continue
            val namespaces = Files.list(data).use { it.toList() }.filter { it.isDirectory() }.sorted()
            for (nsDir in namespaces) {
                val ns = nsDir.name
                val dimDir = nsDir.resolve("dimension")
                if (dimDir.isDirectory()) {
                    Files.walk(dimDir).use { stream ->
                        stream.filter { it.isRegularFile() && it.extension == "json" }.forEach { file ->
                            val rel = dimDir.relativize(file).toString().replace('\\', '/').removeSuffix(".json")
                            declaredDimensions += "$ns:$rel"
                        }
                    }
                }
                val presetDir = nsDir.resolve("world_preset")
                if (presetDir.isDirectory()) {
                    Files.walk(presetDir).use { stream ->
                        stream.filter { it.isRegularFile() && it.extension == "json" }.forEach { file ->
                            val doc = runCatching { parseJson(readText(file)) }.getOrNull() as? JsonObject ?: return@forEach
                            val dims = doc["dimensions"] as? JsonObject ?: return@forEach
                            for (key in dims.keys) {
                                worldPresetDimensions += normalizeId(key)
                            }
                        }
                    }
                }
            }
        }

        val deferredDimensions = worldPresetDimensions - declaredDimensions
        val updates = linkedMapOf<Path, JsonObject>()
        val notes = mutableListOf<ReportNote>()
        var hasAnyDimensionTag = false

        for (root in roots) {
            val data = root.resolve("data")
            if (!data.isDirectory()) continue
            val namespaces = Files.list(data).use { it.toList() }.filter { it.isDirectory() }.sorted()
            for (nsDir in namespaces) {
                val tagDimDir = nsDir.resolve("tags").resolve("dimension")
                if (!tagDimDir.isDirectory()) continue
                val tagFiles = Files.walk(tagDimDir).use { stream ->
                    stream.filter { it.isRegularFile() && it.extension == "json" }.sorted().toList()
                }
                for (file in tagFiles) {
                    hasAnyDimensionTag = true
                    val element = runCatching { parseJson(readText(file)) }.getOrNull() as? JsonObject ?: continue
                    val values = element["values"] as? JsonArray ?: continue
                    var changed = false
                    val rewritten = buildJsonArray {
                        for (entry in values) {
                            when {
                                entry is JsonPrimitive && entry.isString -> {
                                    val raw = entry.content
                                    if (!raw.startsWith("#") && normalizeId(raw) in deferredDimensions) {
                                        add(buildJsonObject {
                                            put("id", raw)
                                            put("required", false)
                                        })
                                        changed = true
                                    } else {
                                        add(entry)
                                    }
                                }
                                entry is JsonObject -> {
                                    val id = (entry["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                                    val req = (entry["required"] as? JsonPrimitive)?.booleanOrNull
                                    if (id != null && !id.startsWith("#") &&
                                        normalizeId(id) in deferredDimensions && req != false) {
                                        add(JsonObject(entry + ("required" to JsonPrimitive(false))))
                                        changed = true
                                    } else {
                                        add(entry)
                                    }
                                }
                                else -> add(entry)
                            }
                        }
                    }
                    if (changed) {
                        updates[file] = JsonObject(element + ("values" to rewritten))
                        val rel = runCatching { project.relativize(file).toString().replace('\\', '/') }
                            .getOrDefault(file.toString())
                        notes += ReportNote(
                            "Dimension tag lifecycle",
                            "$rel: marked built-in/world-preset dimension entries optional for eager RegistryDataLoader validation"
                        )
                    }
                }
            }
        }

        val supportSource = if (hasAnyDimensionTag) {
            Neo2612ModMetadata.modIdOrNull(project)?.let { modId ->
                val pkg = "com.modporter.generated.$modId.v2612.server"
                val target = project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyDimensionTags.java")
                val template = requireNotNull(
                    Neo2612DimensionTags::class.java.getResourceAsStream(
                        "/rules/neoforge1211to2612/LegacyDimensionTags.java.template"
                    )
                ) { "Missing LegacyDimensionTags.java.template resource" }
                    .bufferedReader().use { it.readText() }
                val source = template.replace("@PACKAGE@", pkg).replace("@MODID@", modId)
                notes += ReportNote(
                    "Dimension tag lifecycle",
                    "Generated `${project.relativize(target).toString().replace('\\', '/')}` to bind `Registries.LEVEL_STEM` tags on `ServerAboutToStartEvent` after `WorldDimensions.bake`."
                )
                target to source
            }
        } else null

        return Plan(updates, supportSource, notes)
    }
}
