// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules

import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612DimensionTags
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Neo2612DimensionTagsTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, relative: String, content: String): Path = root.resolve(relative).also {
        it.parent.createDirectories()
        it.writeText(content.trimIndent() + "\n")
    }

    private fun resourcesPass() = Neo2612ResourcesPass(
        MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
    )

    @Test
    fun `marks deferred built-in and world_preset dimensions optional while keeping standalone, unknown, tag refs and optional entries untouched`() {
        val root = temp.resolve("dim-tags-unit").createDirectories()
        put(root, "src/main/resources/META-INF/neoforge.mods.toml", """
            modLoader = "javafml"
            loaderVersion = "[4,)"
            license = "MIT"
            [[mods]]
            modId = "samplemod"
            version = "1.0.0"
        """)
        put(root, "src/main/resources/data/samplemod/dimension/standalone.json", """{"type": "minecraft:overworld"}""")
        put(root, "src/main/resources/data/samplemod/world_preset/custom.json", """
            {
              "dimensions": {
                "minecraft:overworld": {},
                "samplemod:preset_only": {}
              }
            }
        """)
        val tagFile = put(root, "src/main/resources/data/samplemod/tags/dimension/space_maps.json", """
            {
              "replace": false,
              "values": [
                "minecraft:the_end",
                "overworld",
                {"id": "minecraft:the_nether", "required": true},
                "samplemod:preset_only",
                "samplemod:standalone",
                "#samplemod:other_group",
                {"id": "minecraft:overworld", "required": false},
                "samplemod:typo_missing"
              ]
            }
        """)

        val plan = Neo2612DimensionTags.plan(
            root,
            listOf(root.resolve("src/main/resources")),
            { it.readText() },
            { Json.parseToJsonElement(it) }
        )

        val updated = plan.updates.getValue(tagFile)
        assertFalse(updated["replace"]!!.jsonPrimitive.boolean)
        val values = updated["values"]!!.jsonArray
        assertEquals(8, values.size)

        // Built-in / world_preset-only dimensions -> optional objects
        assertEquals("minecraft:the_end", values[0].jsonObject["id"]!!.jsonPrimitive.content)
        assertFalse(values[0].jsonObject["required"]!!.jsonPrimitive.boolean)
        assertEquals("overworld", values[1].jsonObject["id"]!!.jsonPrimitive.content)
        assertFalse(values[1].jsonObject["required"]!!.jsonPrimitive.boolean)
        assertEquals("minecraft:the_nether", values[2].jsonObject["id"]!!.jsonPrimitive.content)
        assertFalse(values[2].jsonObject["required"]!!.jsonPrimitive.boolean)
        assertEquals("samplemod:preset_only", values[3].jsonObject["id"]!!.jsonPrimitive.content)
        assertFalse(values[3].jsonObject["required"]!!.jsonPrimitive.boolean)

        // Standalone JSON dimension, tag ref, already-optional entry, and unknown typo remain untouched
        assertEquals("samplemod:standalone", values[4].jsonPrimitive.content)
        assertEquals("#samplemod:other_group", values[5].jsonPrimitive.content)
        assertEquals("minecraft:overworld", values[6].jsonObject["id"]!!.jsonPrimitive.content)
        assertFalse(values[6].jsonObject["required"]!!.jsonPrimitive.boolean)
        assertEquals("samplemod:typo_missing", values[7].jsonPrimitive.content)

        val support = assertNotNull(plan.supportSource)
        assertEquals(
            root.resolve("src/main/java/com/modporter/generated/samplemod/v2612/server/LegacyDimensionTags.java"),
            support.first
        )
        assertTrue("package com.modporter.generated.samplemod.v2612.server;" in support.second)
        assertTrue("@EventBusSubscriber(modid = \"samplemod\")" in support.second)
        assertTrue("TagLoader.loadTagsForExistingRegistries(server.getResourceManager(), layer)" in support.second)
    }

    @Test
    fun `emits LegacyDimensionTags even when dimension tag only lists standalone or empty entries and stays idempotent in ResourcesPass`() {
        val root = temp.resolve("dim-tags-pass").createDirectories()
        put(root, "src/main/resources/META-INF/neoforge.mods.toml", """
            modLoader = "javafml"
            loaderVersion = "[4,)"
            license = "MIT"
            [[mods]]
            modId = "samplemod"
            version = "1.0.0"
        """)
        val tagFile = put(root, "src/main/resources/data/samplemod/tags/dimension/end_like.json", """
            {
              "replace": false,
              "values": [
                "minecraft:the_end"
              ]
            }
        """)

        val first = resourcesPass().apply(root)
        assertTrue(first.errors.isEmpty(), first.errors.toString())
        val helper = root.resolve("src/main/java/com/modporter/generated/samplemod/v2612/server/LegacyDimensionTags.java")
        assertTrue(helper.exists(), "Expected generated LegacyDimensionTags helper")
        val parsed = Json.parseToJsonElement(tagFile.readText()).jsonObject
        val elem = parsed["values"]!!.jsonArray.single().jsonObject
        assertEquals("minecraft:the_end", elem["id"]!!.jsonPrimitive.content)
        assertFalse(elem["required"]!!.jsonPrimitive.boolean)

        val second = resourcesPass().apply(root)
        assertTrue(second.errors.isEmpty(), second.errors.toString())
        assertTrue(second.changes.isEmpty(), "Expected idempotency on second pass, got: ${second.changes}")

        // Standalone-only dimension tag still gets helper emitted
        val standaloneOnly = temp.resolve("dim-tags-standalone").createDirectories()
        put(standaloneOnly, "src/main/resources/META-INF/neoforge.mods.toml", """
            modLoader = "javafml"
            loaderVersion = "[4,)"
            license = "MIT"
            [[mods]]
            modId = "solomod"
            version = "1.0.0"
        """)
        put(standaloneOnly, "src/main/resources/data/solomod/dimension/arena.json", """{"type": "minecraft:overworld"}""")
        put(standaloneOnly, "src/main/resources/data/solomod/tags/dimension/arenas.json", """
            {
              "replace": false,
              "values": ["solomod:arena"]
            }
        """)
        val soloPlan = Neo2612DimensionTags.plan(
            standaloneOnly,
            listOf(standaloneOnly.resolve("src/main/resources")),
            { it.readText() },
            { Json.parseToJsonElement(it) }
        )
        assertTrue(soloPlan.updates.isEmpty())
        assertNotNull(soloPlan.supportSource)

        // No dimension tags -> no changes and no support source
        val noTags = temp.resolve("dim-tags-none").createDirectories()
        put(noTags, "src/main/resources/META-INF/neoforge.mods.toml", """
            modLoader = "javafml"
            loaderVersion = "[4,)"
            license = "MIT"
            [[mods]]
            modId = "baremod"
            version = "1.0.0"
        """)
        val barePlan = Neo2612DimensionTags.plan(
            noTags,
            listOf(noTags.resolve("src/main/resources")),
            { it.readText() },
            { Json.parseToJsonElement(it) }
        )
        assertTrue(barePlan.updates.isEmpty())
        assertNull(barePlan.supportSource)
    }
}
