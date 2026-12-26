// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules

import com.modporter.rules.neoforge1211to2612.Neo2612BiomeTags
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Neo2612BiomeTagsTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, rel: String, text: String): Path = root.resolve(rel).also {
        it.parent.createDirectories()
        it.writeText(text.trimIndent() + "\n")
    }

    @Test fun `marks absent vanilla and own-mod biomes optional while preserving valid foreign and tag refs`() {
        val root = temp.resolve("biome-tags").createDirectories()
        val res = root.resolve("src/main/resources")
        put(root, "gradle.properties", "mod_id=samplemod")
        put(res, "META-INF/neoforge.mods.toml", """
            [[mods]]
            modId = "samplemod"
        """)
        put(res, "data/samplemod/worldgen/biome/real_biome.json", "{}")
        val tagFile = put(res, "data/samplemod/tags/worldgen/biome/targets.json", """
            {
              "values": [
                "minecraft:plains",
                "minecraft:banboo_typo",
                "samplemod:real_biome",
                "samplemod:missing_biome",
                "otheraddon:custom_biome",
                "#minecraft:is_forest",
                { "id": "minecraft:groove_typo", "required": true },
                { "id": "minecraft:already_opt", "required": false }
              ]
            }
        """)

        val plan = Neo2612BiomeTags.plan(root, listOf(res), { it.readText() }, { Json.parseToJsonElement(it) })
        assertEquals(setOf(tagFile), plan.updates.keys)
        val values = plan.updates.getValue(tagFile)["values"]!!.jsonArray
        assertEquals(JsonPrimitive("minecraft:plains"), values[0])
        assertEquals(buildJsonObject { put("id", "minecraft:banboo_typo"); put("required", false) }, values[1])
        assertEquals(JsonPrimitive("samplemod:real_biome"), values[2])
        assertEquals(buildJsonObject { put("id", "samplemod:missing_biome"); put("required", false) }, values[3])
        assertEquals(JsonPrimitive("otheraddon:custom_biome"), values[4])
        assertEquals(JsonPrimitive("#minecraft:is_forest"), values[5])
        assertEquals(buildJsonObject { put("id", "minecraft:groove_typo"); put("required", false) }, values[6])
        assertEquals(buildJsonObject { put("id", "minecraft:already_opt"); put("required", false) }, values[7])
    }

    @Test fun `leaves own-mod biome entries untouched when project has RegistrySetBuilder biome bootstrap`() {
        val root = temp.resolve("biome-bootstrap").createDirectories()
        val res = root.resolve("src/main/resources")
        put(root, "gradle.properties", "mod_id=samplemod")
        put(res, "META-INF/neoforge.mods.toml", """
            [[mods]]
            modId = "samplemod"
        """)
        put(root, "src/main/java/samplemod/WorldGen.java", """
            package samplemod;
            class WorldGen {
                Object b = new RegistrySetBuilder().add(Registries.BIOME, null);
            }
        """)
        put(res, "data/samplemod/tags/worldgen/biome/targets.json", """
            { "values": ["samplemod:generated_biome", "minecraft:plains"] }
        """)

        val plan = Neo2612BiomeTags.plan(root, listOf(res), { it.readText() }, { Json.parseToJsonElement(it) })
        assertTrue(plan.updates.isEmpty())
    }
}
