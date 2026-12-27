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
    private val relatives = listOf("vehicle", "passenger", "targeted_entity")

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
            checkEntity(obj["predicate"], id)
        }
        obj.entrySet().forEach { visit(it.value, id) }
    }

    // Only follow EntityPredicate codec fields. Equipment, custom components
    // and foreign sub-predicates can contain identically named keys.
    private fun checkEntity(element: JsonElement?, id: String) {
        if (element == null) return
        require(element.isJsonObject) { "$id: Expected an entity predicate" }
        val entity = element.asJsonObject
        for (key in entity.getAsJsonObject("components")?.keySet().orEmpty()) {
            require(key.removePrefix("minecraft:") !in variants) {
                "$id: Entity variant component $key has no 1.21.1 counterpart"
            }
        }
        relatives.forEach { checkEntity(entity[it], id) }
        val specific = entity.getAsJsonObject("type_specific") ?: return
        when (specific["type"]?.asString?.removePrefix("minecraft:")) {
            "player" -> checkEntity(specific["looking_at"], id)
            "lightning" -> checkEntity(specific["entity_struck"], id)
        }
    }
}
