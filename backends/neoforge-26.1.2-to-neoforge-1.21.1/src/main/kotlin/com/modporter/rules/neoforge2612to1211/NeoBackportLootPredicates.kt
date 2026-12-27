package com.modporter.rules.neoforge2612to1211

import com.google.gson.JsonElement
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.readText

/** A 1.21.1 entity has no corresponding climate variant. Dropping the test changes the loot. */
internal object NeoBackportLootPredicates {
    private val path = Regex("src/[^/]+/resources/data/[^/]+/(loot_table|predicate)/.+[.]json")
    private val variants = setOf("cow/variant", "chicken/variant", "pig/variant")

    fun check(project: Path) {
        val src = project.resolve("src")
        if (!Files.isDirectory(src)) return
        Files.walk(src).use { paths ->
            paths.forEach { file ->
                val id = project.relativize(file).invariantSeparatorsPathString
                if (!path.matches(id)) return@forEach
                require(!Files.isSymbolicLink(file) && Files.isRegularFile(file)) { "Invalid loot input: $id" }
                require(Files.size(file) <= 1_048_576) { "Unbounded loot predicate: $id" }
                val text = file.readText()
                if ("variant" !in text && "\\u" !in text) return@forEach
                visit(NeoBackportRecipeIngredients.readDocument(text, false), id)
            }
        }
    }

    private fun visit(element: JsonElement, id: String) {
        if (element.isJsonArray) element.asJsonArray.forEach { visit(it, id) }
        if (!element.isJsonObject) return
        val obj = element.asJsonObject
        val condition = obj["condition"]
        if (condition != null && condition.isJsonPrimitive &&
            condition.asString.removePrefix("minecraft:") == "entity_properties") {
            val components = obj.getAsJsonObject("predicate")?.getAsJsonObject("components")
            for (key in components?.keySet().orEmpty()) {
                require(key.removePrefix("minecraft:") !in variants) {
                    "$id: Entity variant component $key has no 1.21.1 counterpart"
                }
            }
        }
        obj.entrySet().forEach { visit(it.value, id) }
    }
}
