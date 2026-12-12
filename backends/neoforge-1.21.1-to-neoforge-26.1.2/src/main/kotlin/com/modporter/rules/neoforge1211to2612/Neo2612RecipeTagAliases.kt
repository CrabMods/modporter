// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import kotlinx.serialization.json.*
import java.nio.file.Path
import kotlin.io.path.isRegularFile

/** Preserve a removed NeoForge common tag's original members when a bound recipe uses it. */
internal object Neo2612RecipeTagAliases {
    const val RULE = "neo2612-recipe-tag-alias"
    private val aliases by lazy {
        val resource = "/rules/neoforge1211to2612/legacy-recipe-item-tags.json"
        Json.parseToJsonElement(requireNotNull(javaClass.getResourceAsStream(resource))
            .bufferedReader().use { it.readText() }).jsonObject
    }

    fun legacyTag(reference: String): String? = reference.removePrefix("#").takeIf { reference.startsWith('#') && it in aliases }

    fun plan(project: Path, roots: List<Path>, tags: Set<String>, read: (Path) -> String): Map<Path, JsonObject> =
        buildMap {
            for (tag in tags) {
                val relative = "data/${tag.substringBefore(':')}/tags/item/${tag.substringAfter(':')}.json"
                val authored = roots.distinct().map { it.resolve(relative) }.filter { it.isRegularFile() }
                require(authored.size <= 1) { "Legacy recipe tag $tag has several authored definitions" }
                val defaults = aliases.getValue(tag).jsonObject.getValue("values").jsonArray
                val file = authored.singleOrNull()
                if (file == null) {
                    put(project.resolve("src/main/resources").resolve(relative), JsonObject(mapOf("values" to defaults)))
                } else {
                    val current = Json.parseToJsonElement(read(file)).jsonObject
                    if (current["replace"] == JsonPrimitive(true)) continue
                    val values = current.getValue("values").jsonArray
                    val merged = JsonArray((defaults + values).distinct())
                    if (merged != values) put(file, JsonObject(current + ("values" to merged)))
                }
            }
        }
}
