// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules

import com.modporter.rules.neoforge1211to2612.Neo2612RemovedVanillaTags
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Neo2612RemovedVanillaTagsTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, rel: String, text: String): Path = root.resolve(rel).also {
        it.parent.createDirectories()
        it.writeText(text.trimIndent() + "\n")
    }

    @Test fun `restores removed vanilla block tag when referenced and leaves unrelated tags empty`() {
        val root = temp.resolve("create").createDirectories()
        val res = root.resolve("src/main/resources")
        put(res, "data/samplemod/tags/block/custom.json", """
            {
              "replace": false,
              "values": ["#minecraft:flowers", "#minecraft:tall_flowers"]
            }
        """)
        val plan = Neo2612RemovedVanillaTags.plan(root, listOf(res), { it.readText() }, { Json.parseToJsonElement(it) })
        val expected = res.resolve("data/minecraft/tags/block/tall_flowers.json")
        assertEquals(setOf(expected), plan.keys)
        val obj = plan.getValue(expected)
        assertEquals(JsonPrimitive(false), obj["replace"])
        assertEquals(
            listOf("minecraft:sunflower", "minecraft:lilac", "minecraft:peony", "minecraft:rose_bush", "minecraft:pitcher_plant"),
            obj["values"]!!.jsonArray.map { it.jsonPrimitive.content }
        )

        val unrelated = temp.resolve("unrelated").createDirectories()
        val unrelatedRes = unrelated.resolve("src/main/resources")
        put(unrelatedRes, "data/samplemod/tags/block/custom.json", """
            { "values": ["#minecraft:flowers"] }
        """)
        assertTrue(
            Neo2612RemovedVanillaTags.plan(unrelated, listOf(unrelatedRes), { it.readText() }, { Json.parseToJsonElement(it) }).isEmpty()
        )
    }

    @Test fun `merges with replace false and skips replace true`() {
        val mergeRoot = temp.resolve("merge").createDirectories()
        val mergeRes = mergeRoot.resolve("src/main/resources")
        put(mergeRes, "data/samplemod/tags/item/custom.json", """
            { "values": [{ "id": "#minecraft:tall_flowers", "required": true }] }
        """)
        val existing = put(mergeRes, "data/minecraft/tags/item/tall_flowers.json", """
            { "replace": false, "values": ["samplemod:giant_lily", "minecraft:sunflower"] }
        """)
        val mergedPlan = Neo2612RemovedVanillaTags.plan(mergeRoot, listOf(mergeRes), { it.readText() }, { Json.parseToJsonElement(it) })
        assertEquals(setOf(existing), mergedPlan.keys)
        assertEquals(
            listOf(
                "minecraft:sunflower",
                "minecraft:lilac",
                "minecraft:peony",
                "minecraft:rose_bush",
                "minecraft:pitcher_plant",
                "samplemod:giant_lily"
            ),
            mergedPlan.getValue(existing)["values"]!!.jsonArray.map { it.jsonPrimitive.content }
        )

        val replaceRoot = temp.resolve("replace-true").createDirectories()
        val replaceRes = replaceRoot.resolve("src/main/resources")
        put(replaceRes, "data/samplemod/tags/item/custom.json", """
            { "values": ["#minecraft:tall_flowers"] }
        """)
        put(replaceRes, "data/minecraft/tags/item/tall_flowers.json", """
            { "replace": true, "values": ["samplemod:giant_lily"] }
        """)
        assertTrue(
            Neo2612RemovedVanillaTags.plan(replaceRoot, listOf(replaceRes), { it.readText() }, { Json.parseToJsonElement(it) }).isEmpty()
        )
    }
}
