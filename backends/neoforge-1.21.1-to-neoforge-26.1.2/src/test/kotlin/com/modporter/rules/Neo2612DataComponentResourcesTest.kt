// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules

import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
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

class Neo2612DataComponentResourcesTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, relative: String, content: String): Path =
        root.resolve(relative).also { it.parent.createDirectories(); it.writeText(content.trimIndent()) }

    private fun pass() = Neo2612ResourcesPass(
        MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
    )

    @Test fun `1_21_1 ItemEnchantments FULL_CODEC components unwrap levels, preserve show_in_tooltip false, and stay idempotent`() {
        val root = temp.resolve("enchant-components").createDirectories()
        val exhibit = put(root, "src/main/resources/data/example/museumexhibits/arts/literature.json", """
            {
              "items": [
                {
                  "id": "minecraft:enchanted_book",
                  "tags": {
                    "minecraft:stored_enchantments": {
                      "levels": { "example:fire_react": 3 }
                    }
                  }
                },
                {
                  "id": "minecraft:diamond_sword",
                  "components": {
                    "minecraft:enchantments": {
                      "levels": { "minecraft:sharpness": 5 },
                      "show_in_tooltip": false
                    },
                    "minecraft:tooltip_display": {
                      "hidden_components": ["minecraft:unbreakable"]
                    }
                  }
                }
              ]
            }
        """)
        val unrelated = put(root, "src/main/resources/data/example/custom/other.json", """
            {"other": {"levels": {"foo": 1}}}
        """)
        val unrelatedBefore = unrelated.readText()

        val first = pass().apply(root)
        assertTrue(first.errors.isEmpty(), first.errors.joinToString())
        val parsed = Json.parseToJsonElement(exhibit.readText()).jsonObject
        val items = parsed["items"]!!.jsonArray
        val stored = items[0].jsonObject["tags"]!!.jsonObject["minecraft:stored_enchantments"]!!.jsonObject
        assertEquals(3, stored["example:fire_react"]!!.jsonPrimitive.content.toInt())
        assertFalse("levels" in stored)

        val swordComponents = items[1].jsonObject["components"]!!.jsonObject
        val ench = swordComponents["minecraft:enchantments"]!!.jsonObject
        assertEquals(5, ench["minecraft:sharpness"]!!.jsonPrimitive.content.toInt())
        assertFalse("levels" in ench)
        assertFalse("show_in_tooltip" in ench)
        val hidden = swordComponents["minecraft:tooltip_display"]!!.jsonObject["hidden_components"]!!.jsonArray
            .map { it.jsonPrimitive.content }
        assertEquals(listOf("minecraft:unbreakable", "minecraft:enchantments"), hidden)
        assertEquals(unrelatedBefore, unrelated.readText())

        val second = pass().apply(root)
        assertTrue(second.errors.isEmpty(), second.errors.joinToString())
        assertEquals(0, second.changeCount)
    }

    @Test fun `malformed or extended 1_21_1 ItemEnchantments component objects fail closed without mutating resources`() {
        val root = temp.resolve("enchant-components-bad").createDirectories()
        val file = put(root, "src/main/resources/data/example/museumexhibits/bad.json", """
            {
              "tags": {
                "minecraft:stored_enchantments": {
                  "levels": { "example:a": 1 },
                  "extra_key": true
                }
              }
            }
        """)
        val before = file.readText()
        val res = pass().apply(root)
        assertTrue(res.errors.any { it.contains("Unsupported 1.21.1 minecraft:stored_enchantments fields") }, res.errors.joinToString())
        assertEquals(before, file.readText())
    }
}
