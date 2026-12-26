// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.modporter.core.pipeline.ReportNote
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/**
 * In Minecraft 1.21.1, missing biome IDs inside `data/<ns>/tags/worldgen/biome/<id>.json` logged a non-fatal
 * `TagLoader` error and the server continued loading.
 *
 * In Minecraft 26.1.2, `ResourceManagerRegistryLoadTask` resolves biome tags eagerly via `TagLoader` against the
 * writable registry lookup, leaving unbound `Holder.Reference` entries that crash `MappedRegistry#freeze`.
 *
 * This rule marks provably absent `minecraft:*` and own-mod (when no `RegistrySetBuilder` + `Registries.BIOME`
 * bootstrap exists) biome entries as `"required": false` while leaving valid vanilla biomes, declared biomes,
 * foreign mod namespaces, and `#tag` references untouched.
 */
internal object Neo2612BiomeTags {
    const val RULE = "neo2612-biome-tags"

    private val vanillaBiomes: Set<String> by lazy {
        val resource = "/rules/neoforge1211to2612/vanilla-2612-biomes.json"
        val doc = Json.parseToJsonElement(
            requireNotNull(javaClass.getResourceAsStream(resource)) { "Missing $resource" }
                .bufferedReader().use { it.readText() }
        ).jsonObject
        require(doc.getValue("target").jsonPrimitive.content == "neoforge@26.1.2") { "Unexpected target in $resource" }
        doc.getValue("biomes").jsonArray.map { it.jsonPrimitive.content }.toSet()
    }

    data class Plan(val updates: Map<Path, JsonObject>, val notes: List<ReportNote>)

    private fun normalizeId(raw: String): String = if (':' in raw) raw else "minecraft:$raw"

    private fun hasBiomeBootstrap(project: Path): Boolean {
        val javaRoot = project.resolve("src/main/java")
        if (!javaRoot.isDirectory()) return false
        return Files.walk(javaRoot).use { stream ->
            stream.filter { it.isRegularFile() && it.extension == "java" }.anyMatch { file ->
                val text = file.readText()
                "RegistrySetBuilder" in text && "Registries.BIOME" in text
            }
        }
    }

    fun plan(
        project: Path,
        roots: List<Path>,
        readText: (Path) -> String,
        parseJson: (String) -> JsonElement
    ): Plan {
        val declaredBiomes = mutableSetOf<String>()
        val distinctRoots = roots.distinctBy { it.toAbsolutePath().normalize() }
        for (root in distinctRoots) {
            val data = root.resolve("data")
            if (!data.isDirectory()) continue
            val namespaces = Files.list(data).use { it.toList() }.filter { it.isDirectory() }.sorted()
            for (nsDir in namespaces) {
                val biomeDir = nsDir.resolve("worldgen").resolve("biome")
                if (!biomeDir.isDirectory()) continue
                Files.walk(biomeDir).use { stream ->
                    stream.filter { it.isRegularFile() && it.extension == "json" }.forEach { file ->
                        val rel = biomeDir.relativize(file).toString().replace('\\', '/').removeSuffix(".json")
                        declaredBiomes += "${nsDir.name}:$rel"
                    }
                }
            }
        }

        val ownModId = Neo2612ModMetadata.modIdOrNull(project)?.lowercase()
        val sourceHasBiomeBootstrap = hasBiomeBootstrap(project)

        fun isProvablyAbsent(raw: String): Boolean {
            if (raw.startsWith("#")) return false
            val normalized = normalizeId(raw)
            val entryNs = normalized.substringBefore(':')
            return (entryNs == "minecraft" && normalized !in vanillaBiomes && normalized !in declaredBiomes) ||
                (ownModId != null && !sourceHasBiomeBootstrap && entryNs == ownModId && normalized !in declaredBiomes)
        }

        val updates = linkedMapOf<Path, JsonObject>()
        val notes = mutableListOf<ReportNote>()
        for (root in distinctRoots) {
            val data = root.resolve("data")
            if (!data.isDirectory()) continue
            val namespaces = Files.list(data).use { it.toList() }.filter { it.isDirectory() }.sorted()
            for (nsDir in namespaces) {
                val tagBiomeDir = nsDir.resolve("tags").resolve("worldgen").resolve("biome")
                if (!tagBiomeDir.isDirectory()) continue
                val files = Files.walk(tagBiomeDir).use { stream ->
                    stream.filter { it.isRegularFile() && it.extension == "json" }.sorted().toList()
                }
                for (file in files) {
                    val element = parseJson(readText(file)) as? JsonObject ?: continue
                    val values = element["values"] as? JsonArray ?: continue
                    var changed = false
                    val marked = mutableListOf<String>()
                    val rewritten = buildJsonArray {
                        for (entry in values) {
                            when {
                                entry is JsonPrimitive && entry.isString && isProvablyAbsent(entry.content) -> {
                                    add(buildJsonObject {
                                        put("id", entry.content)
                                        put("required", false)
                                    })
                                    marked += entry.content
                                    changed = true
                                }
                                entry is JsonObject -> {
                                    val id = (entry["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                                    val req = (entry["required"] as? JsonPrimitive)?.booleanOrNull
                                    if (id != null && req != false && isProvablyAbsent(id)) {
                                        add(JsonObject(entry + ("required" to JsonPrimitive(false))))
                                        marked += id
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
                            "Biome tag lifecycle",
                            "$rel: marked provably absent biome entries optional for eager RegistryDataLoader validation (${marked.joinToString()})"
                        )
                    }
                }
            }
        }
        return Plan(updates, notes)
    }
}
