// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Versioned predicates within native loot-table conditions. */
internal object Neo2612LootEntityPredicates {
    const val RULE = "neo2612-loot-entity-predicates"

    private fun id(value: JsonElement?): String? = (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.let {
        if (':' in it) it else "minecraft:$it"
    }

    fun migrate(value: JsonElement, where: String): JsonElement = when (value) {
        is JsonArray -> JsonArray(value.map { migrate(it, where) })
        is JsonObject -> {
            val children = JsonObject(value.mapValues { (_, child) -> migrate(child, where) })
            when (id(children["condition"])) {
                "minecraft:damage_source_properties" -> damageSource(children, where)
                "minecraft:match_tool" -> matchTool(children, where)
                else -> children
            }
        }
        else -> value
    }

    private fun matchTool(condition: JsonObject, where: String): JsonObject {
        val item = condition["predicate"] as? JsonObject ?: return condition
        val enchantments = item["enchantments"] ?: return condition
        require(enchantments is JsonArray) { "Expected a list of enchantment constraints in $where" }
        val constraints = JsonArray(enchantments.map { constraint ->
            require(constraint is JsonObject && constraint.keys.all { it in setOf("enchantment", "levels") }) {
                "Unrecognized match_tool enchantment constraint in $where: $constraint"
            }
            val enchantment = constraint["enchantment"]
            if (enchantment == null) constraint
            else JsonObject(constraint - "enchantment" + ("enchantments" to enchantment))
        })
        val predicates = item["predicates"] ?: JsonObject(emptyMap())
        val key = "minecraft:enchantments"
        require(predicates is JsonObject && predicates["enchantments"] == null &&
            (predicates[key] == null || predicates[key] == constraints)) {
            "Conflicting item enchantment predicates in $where"
        }
        val modernItem = JsonObject(item - "enchantments" +
            ("predicates" to JsonObject(predicates + (key to constraints))))
        return JsonObject(condition + ("predicate" to modernItem))
    }

    private fun damageSource(condition: JsonObject, where: String): JsonObject {
        val damage = condition["predicate"] as? JsonObject ?: return condition
        val replacements = mutableMapOf<String, JsonElement>()
        for (name in listOf("source_entity", "direct_entity")) {
            val entity = damage[name] as? JsonObject ?: continue
            val variantPredicate = entity["type_specific"] as? JsonObject ?: continue
            if (id(variantPredicate["type"]) != "minecraft:frog") continue
            val variant = id(variantPredicate["variant"])
            require(id(entity["type"]) == "minecraft:frog" && variantPredicate.keys == setOf("type", "variant") &&
                variant != null && variant.matches(Regex("[a-z0-9_.-]+:[a-z0-9_./-]+"))) {
                "Frog damage-source predicate needs a concrete frog type and one variant ID: $where#$name"
            }
            // 1.21.1 EntitySubPredicates.FROG (line 120, eb53b39f03701db06fcfe50d66384cce60fa2c72e825ef5f9af7a1496d24cb67)
            // tests Frog.getVariant. 26.1.2 Frog#get at line 144 exposes that same holder through DataComponents.FROG_VARIANT.
            val key = "minecraft:frog/variant"
            val components = entity["components"] ?: JsonObject(emptyMap())
            val expected = JsonPrimitive(variant)
            require(components is JsonObject && components.none { (name, value) ->
                (name == key || name == "frog/variant") && id(value) != variant
            }) { "Frog damage-source predicate has a conflicting exact variant component: $where#$name" }
            val exact = JsonObject((components - "frog/variant") + (key to expected))
            replacements[name] = JsonObject((entity - "type_specific") + ("components" to exact))
        }
        return if (replacements.isEmpty()) condition else JsonObject(condition + ("predicate" to JsonObject(damage + replacements)))
    }
}
