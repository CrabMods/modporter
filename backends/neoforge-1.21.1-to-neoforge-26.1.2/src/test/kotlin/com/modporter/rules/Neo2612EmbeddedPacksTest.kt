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
import kotlin.io.path.*
import kotlin.test.*

class Neo2612EmbeddedPacksTest {
    @TempDir
    lateinit var temp: Path

    @Test
    fun `embedded packs under resources and jar task inputs migrate pack metadata and item definitions`() {
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        temp.resolve("gradle.properties").writeText("mod_id=example\n")
        temp.resolve("src/main/resources/assets/example/lang").createDirectories()
        temp.resolve("src/main/resources/data/example/tags").createDirectories()
        val nestedPack = temp.resolve("src/main/resources/resourcepacks/nested_pack").createDirectories()
        nestedPack.resolve("pack.mcmeta").writeText("""{"pack":{"pack_format":34,"description":"nested"}}""")
        nestedPack.resolve("assets/example/models/item").createDirectories()
        nestedPack.resolve("assets/example/models/item/nested_badge.json")
            .writeText("""{"parent":"minecraft:item/generated","textures":{"layer0":"example:item/nested_badge"}}""")

        temp.resolve("build.gradle").writeText(
            """
            def builtinPacksDir = file('builtin/default-packs')
            tasks.named('jar', Jar).configure {
                from(builtinPacksDir) { into 'META-INF/example/builtin-packs' }
            }
            """.trimIndent()
        )
        val builtInA = temp.resolve("builtin/default-packs/unit-a-resources").createDirectories()
        builtInA.resolve("pack.mcmeta").writeText("""{"pack":{"pack_format":34,"description":"unit a"}}""")
        builtInA.resolve("assets/example/models/item").createDirectories()
        builtInA.resolve("assets/example/models/item/unit_a.json")
            .writeText("""{"parent":"minecraft:item/generated","textures":{"layer0":"example:item/unit_a"}}""")

        // Unreferenced, build/, and test/ pack.mcmeta files must be left untouched.
        val unreferenced = temp.resolve("extra/unreferenced").createDirectories()
        val unreferencedMeta = """{"pack":{"pack_format":34,"description":"skip"}}"""
        unreferenced.resolve("pack.mcmeta").writeText(unreferencedMeta)
        val testPack = temp.resolve("src/test/resources/fixture_pack").createDirectories()
        testPack.resolve("pack.mcmeta").writeText(unreferencedMeta)
        val buildPack = temp.resolve("build/staging_pack").createDirectories()
        buildPack.resolve("pack.mcmeta").writeText(unreferencedMeta)

        val result = Neo2612ResourcesPass(context).apply(temp)
        assertTrue(result.errors.isEmpty(), result.errors.toString())

        for (packDir in listOf(nestedPack, builtInA)) {
            val packObj = Json.parseToJsonElement(packDir.resolve("pack.mcmeta").readText()).jsonObject.getValue("pack").jsonObject
            assertNull(packObj["pack_format"], "pack_format should migrate to min/max_format in $packDir")
            assertEquals(84, packObj.getValue("min_format").jsonArray[0].jsonPrimitive.content.toInt())
            assertEquals(101, packObj.getValue("max_format").jsonArray[0].jsonPrimitive.content.toInt())
        }
        val nestedItem = Json.parseToJsonElement(nestedPack.resolve("assets/example/items/nested_badge.json").readText()).jsonObject
        assertEquals("minecraft:model", nestedItem.getValue("model").jsonObject.getValue("type").jsonPrimitive.content)
        val builtInItem = Json.parseToJsonElement(builtInA.resolve("assets/example/items/unit_a.json").readText()).jsonObject
        assertEquals("minecraft:model", builtInItem.getValue("model").jsonObject.getValue("type").jsonPrimitive.content)
        assertEquals(unreferencedMeta, unreferenced.resolve("pack.mcmeta").readText())
        assertEquals(unreferencedMeta, testPack.resolve("pack.mcmeta").readText())
        assertEquals(unreferencedMeta, buildPack.resolve("pack.mcmeta").readText())
    }
}
