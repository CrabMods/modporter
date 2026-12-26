// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules

import com.modporter.rules.neoforge1211to2612.Neo2612OptionalDataConditions
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo2612OptionalDataConditionsTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, rel: String, text: String): Path = root.resolve(rel).also {
        it.parent.createDirectories()
        it.writeText(text.trimIndent() + "\n")
    }

    @Test fun `conditions unconditioned optional-integration recipes and loot tables while ignoring required deps tags and typos`() {
        val root = temp.resolve("optional-conds").createDirectories()
        put(root, "gradle.properties", "mod_id=samplemod")
        put(root, "build.gradle", """
            dependencies {
                compileOnly "example.books:guidebook:1.21-1.0"
                runtimeOnly "example.books:guidebook:1.21-1.0"
            }
        """)
        put(root, "src/main/resources/META-INF/neoforge.mods.toml", """
            [[mods]]
            modId = "samplemod"

            [[dependencies.samplemod]]
            modId = "minecraft"
            type = "required"

            [[dependencies.samplemod]]
            modId = "corelib"
            type = "required"

            [[dependencies.samplemod]]
            modId = "extraaddon"
            type = "optional"
        """)
        val optRecipe = put(root, "src/main/resources/data/samplemod/recipe/guide.json", """
            {
              "type": "minecraft:crafting_shapeless",
              "ingredients": ["minecraft:book", "minecraft:feather"],
              "result": {
                "id": "guidebook:manual",
                "components": {
                  "guidebook:entry": "samplemod:intro"
                }
              }
            }
        """)
        val optLoot = put(root, "src/main/resources/data/samplemod/loot_table/grant_guide.json", """
            {
              "type": "advancement_reward",
              "pools": [{
                "rolls": 1,
                "entries": [{
                  "type": "item",
                  "name": "guidebook:manual",
                  "functions": [{
                    "function": "set_components",
                    "components": { "guidebook:entry": "samplemod:intro" }
                  }]
                }]
              }]
            }
        """)
        val alreadyCond = put(root, "src/main/resources/data/samplemod/recipe/already.json", """
            {
              "neoforge:conditions": [{ "type": "neoforge:mod_loaded", "modid": "extraaddon" }],
              "type": "minecraft:crafting_shapeless",
              "ingredients": ["extraaddon:widget"],
              "result": { "id": "minecraft:stick" }
            }
        """)
        val requiredDepRecipe = put(root, "src/main/resources/data/samplemod/recipe/req.json", """
            {
              "type": "minecraft:crafting_shapeless",
              "ingredients": ["corelib:gear"],
              "result": { "id": "samplemod:thing" }
            }
        """)
        val tagOnlyRecipe = put(root, "src/main/resources/data/samplemod/recipe/tag_only.json", """
            {
              "type": "minecraft:crafting_shapeless",
              "ingredients": ["#extraaddon:metals"],
              "result": { "id": "samplemod:thing" }
            }
        """)
        val typoRecipe = put(root, "src/main/resources/data/samplemod/recipe/typo.json", """
            {
              "type": "minecraft:crafting_shapeless",
              "ingredients": ["minecrfat:feather"],
              "result": { "id": "samplemod:thing" }
            }
        """)

        val evidence = Neo2612OptionalDataConditions.collectOptionalNamespaces(root, listOf(root.resolve("src/main/resources")))
        val plan = Neo2612OptionalDataConditions.plan(
            root,
            listOf(root.resolve("src/main/resources")),
            { it.readText() },
            { Json.parseToJsonElement(it) }
        )

        assertEquals(setOf(optRecipe, optLoot), plan.updates.keys, "evidence=$evidence")
        for (file in listOf(optRecipe, optLoot)) {
            val conds = plan.updates.getValue(file)["neoforge:conditions"]!!.jsonArray
            assertEquals(1, conds.size)
            assertEquals("neoforge:mod_loaded", conds[0].jsonObject["type"]!!.jsonPrimitive.content)
            assertEquals("guidebook", conds[0].jsonObject["modid"]!!.jsonPrimitive.content)
        }
        assertFalse(alreadyCond in plan.updates)
        assertFalse(requiredDepRecipe in plan.updates)
        assertFalse(tagOnlyRecipe in plan.updates)
        assertFalse(typoRecipe in plan.updates)
        assertTrue(plan.notes.size == 2)
    }

    @Test fun `conditions foreign recipe serializers and compact hyphenated build deps while ignoring typos`() {
        val root = temp.resolve("foreign-serializer").createDirectories()
        put(root, "gradle.properties", "mod_id=samplemod")
        put(root, "build.gradle", """
            dependencies {
                runtimeOnly "maven.modrinth:cool-addon:1.0.0"
            }
        """)
        put(root, "src/main/resources/META-INF/neoforge.mods.toml", """
            [[mods]]
            modId = "samplemod"
        """)
        val extSerializerRecipe = put(root, "src/main/resources/data/extserializer/recipe/sample.json", """
            {
              "type": "extserializer:process",
              "ingredients": ["samplemod:seed"],
              "result": { "id": "samplemod:crop" }
            }
        """)
        val compactDepRecipe = put(root, "src/main/resources/data/samplemod/recipe/compact_dep.json", """
            {
              "type": "minecraft:crafting_shapeless",
              "ingredients": ["cooladdon:token"],
              "result": { "id": "samplemod:crop" }
            }
        """)
        val typoRecipe = put(root, "src/main/resources/data/samplemod/recipe/typo.json", """
            {
              "type": "minecraft:crafting_shapeless",
              "ingredients": ["unknowntypo:item"],
              "result": { "id": "samplemod:crop" }
            }
        """)

        val plan = Neo2612OptionalDataConditions.plan(
            root,
            listOf(root.resolve("src/main/resources")),
            { it.readText() },
            { Json.parseToJsonElement(it) }
        )

        assertEquals(setOf(extSerializerRecipe, compactDepRecipe), plan.updates.keys)
        assertEquals(
            "extserializer",
            plan.updates.getValue(extSerializerRecipe)["neoforge:conditions"]!!.jsonArray[0].jsonObject["modid"]!!.jsonPrimitive.content
        )
        assertEquals(
            "cooladdon",
            plan.updates.getValue(compactDepRecipe)["neoforge:conditions"]!!.jsonArray[0].jsonObject["modid"]!!.jsonPrimitive.content
        )
        assertFalse(typoRecipe in plan.updates)
    }

    @Test fun `does not classify project recipes as foreign optional integrations when own mod id is unproven`() {
        val root = temp.resolve("unproven-own-mod").createDirectories()
        val machine = put(root, "src/main/resources/data/example/recipe/machine.json", """
            {"type":"example:machine","input":{"tag":"c:untouched"}}
        """)
        val evidence = Neo2612OptionalDataConditions.collectOptionalNamespaces(root, listOf(root.resolve("src/main/resources")))
        val plan = Neo2612OptionalDataConditions.plan(
            root,
            listOf(root.resolve("src/main/resources")),
            { it.readText() },
            { Json.parseToJsonElement(it) }
        )
        assertTrue(evidence.isEmpty(), "evidence=$evidence")
        assertTrue(plan.updates.isEmpty(), "updates=${plan.updates}")
        assertFalse(machine in plan.updates)
    }
}
