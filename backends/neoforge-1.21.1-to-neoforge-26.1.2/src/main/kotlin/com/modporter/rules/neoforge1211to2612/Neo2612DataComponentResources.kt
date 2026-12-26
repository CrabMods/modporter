// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

/**
 * Migrates 1.21.1 JSON data-component representations removed in 26.1.2 across all `data/**/*.json` resources.
 *
 * Specifically: 1.21.1 `ItemEnchantments.FULL_CODEC` encoded `minecraft:enchantments` and
 * `minecraft:stored_enchantments` as `{"levels": {<id>: <int>, ...}, "show_in_tooltip"?: <bool>}`.
 * In 26.1.2, `ItemEnchantments.CODEC` accepts only the flat `<id> -> <int>` map and tooltip hiding moved
 * to the sibling `minecraft:tooltip_display` component (`hidden_components`).
 */
internal object Neo2612DataComponentResources {
    const val RULE = "neo2612-data-component-format"
    private val ENCHANTMENT_COMPONENTS = setOf("minecraft:enchantments", "minecraft:stored_enchantments")
    private val ENCHANTMENT_ID = Regex("""^([a-z0-9_.-]+:)?[a-z0-9_./-]+$""")

    fun plan(roots: List<Path>, read: (Path) -> String, parse: (String) -> JsonElement): Map<Path, JsonElement> =
        buildMap {
            for (root in roots) {
                val dataDir = root.resolve("data")
                if (!dataDir.isDirectory()) continue
                val files = Files.walk(dataDir).use { stream ->
                    stream.filter { it.isRegularFile() && it.extension == "json" }.sorted().toList()
                }
                for (file in files) {
                    val raw = read(file)
                    if (!raw.contains("minecraft:stored_enchantments") && !raw.contains("minecraft:enchantments")) continue
                    val parsed = parse(raw)
                    val (updated, changed) = rewriteElement(parsed, file)
                    if (changed) put(file, updated)
                }
            }
        }

    private fun rewriteElement(element: JsonElement, file: Path): Pair<JsonElement, Boolean> = when (element) {
        is JsonArray -> {
            var changed = false
            val items = element.map { child ->
                val (next, c) = rewriteElement(child, file)
                if (c) changed = true
                next
            }
            (if (changed) JsonArray(items) else element) to changed
        }
        is JsonObject -> rewriteObject(element, file)
        else -> element to false
    }

    private fun rewriteObject(obj: JsonObject, file: Path): Pair<JsonObject, Boolean> {
        var changed = false
        val out = linkedMapOf<String, JsonElement>()
        val hideInTooltip = linkedSetOf<String>()
        for ((key, value) in obj) {
            if (key in ENCHANTMENT_COMPONENTS && value is JsonObject && "levels" in value) {
                val unknown = value.keys - setOf("levels", "show_in_tooltip")
                require(unknown.isEmpty()) {
                    "Unsupported 1.21.1 $key fields ${unknown.sorted()} in $file"
                }
                val levels = value["levels"] as? JsonObject
                    ?: throw IllegalArgumentException("Malformed 1.21.1 $key levels object in $file")
                for ((enchId, levelEl) in levels) {
                    val prim = levelEl as? JsonPrimitive
                    require(ENCHANTMENT_ID.matches(enchId) && prim != null && !prim.isString && prim.intOrNull != null) {
                        "Malformed 1.21.1 $key level entry '$enchId' in $file"
                    }
                }
                value["show_in_tooltip"]?.let { showEl ->
                    val prim = showEl as? JsonPrimitive
                    val show = prim?.takeIf { !it.isString }?.booleanOrNull
                        ?: throw IllegalArgumentException("Malformed 1.21.1 $key show_in_tooltip in $file")
                    if (!show) hideInTooltip += key
                }
                out[key] = levels
                changed = true
            } else {
                val (next, c) = rewriteElement(value, file)
                if (c) changed = true
                out[key] = next
            }
        }
        if (hideInTooltip.isNotEmpty()) {
            val existing = out["minecraft:tooltip_display"]
            val mergedDisplay = if (existing == null) {
                buildJsonObject {
                    putJsonArray("hidden_components") { hideInTooltip.forEach { add(it) } }
                }
            } else {
                val displayObj = existing as? JsonObject
                    ?: throw IllegalArgumentException("Cannot merge show_in_tooltip=false into non-object minecraft:tooltip_display in $file")
                val existingHidden = displayObj["hidden_components"]
                val hiddenList = if (existingHidden == null) {
                    emptyList()
                } else {
                    val arr = existingHidden as? JsonArray
                        ?: throw IllegalArgumentException("Cannot merge show_in_tooltip=false into non-array hidden_components in $file")
                    arr.map { el ->
                        val p = el as? JsonPrimitive
                        require(p != null && p.isString) {
                            "Non-string entry in minecraft:tooltip_display.hidden_components in $file"
                        }
                        p.content
                    }
                }
                val combined = (hiddenList + hideInTooltip).distinct()
                JsonObject(displayObj + ("hidden_components" to JsonArray(combined.map(::JsonPrimitive))))
            }
            out["minecraft:tooltip_display"] = mergedDisplay
        }
        return (if (changed) JsonObject(out) else obj) to changed
    }
}
