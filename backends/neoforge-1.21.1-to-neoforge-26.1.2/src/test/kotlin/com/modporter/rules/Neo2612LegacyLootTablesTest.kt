// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules

import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo2612LegacyLootTablesTest {
    @TempDir lateinit var project: Path
    private val resources get() = project.resolve("src/main/resources")

    private fun migrate() = Neo2612ResourcesPass(MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
        allowExperimental = true
    )).apply(project)

    private fun write(path: String, text: String): Path = resources.resolve(path).also {
        it.parent.createDirectories()
        it.writeText(text)
    }

    @Test fun `authored legacy resources reach the root and built-in packs directly`() {
        val old = "data/example/loot_tables/entities/fish.json"
        val new = "data/example/loot_table/entities/fish.json"
        val layout = """{"pools":[{"rolls":1,"entries":[
            {"type":"item","name":"minecraft:cod","functions":[{"function":"looting_enchant","count":{"min":1,"max":3},"limit":16}]},
            {"type":"loot_table","name":"example:entities/common"}
        ]}]}"""
        val target = Json.parseToJsonElement("""{"pools":[{"rolls":1,"entries":[
            {"type":"item","name":"minecraft:cod","functions":[{"function":"minecraft:enchanted_count_increase",
                "enchantment":"minecraft:looting","count":{"min":1,"max":3},"limit":16}]},
            {"type":"loot_table","value":"example:entities/common"}
        ]}]}""")
        write(old, layout)
        write("addon/$old", layout)
        write("addon/pack.mcmeta", """{"pack":{"pack_format":48,"description":"Addon"}}""")
        write("unregistered/$old", layout)
        val result = migrate()
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        for (prefix in listOf("", "addon/")) {
            assertFalse(resources.resolve(prefix + old).exists())
            assertEquals(target, Json.parseToJsonElement(resources.resolve(prefix + new).readText()))
        }
        assertEquals(layout, resources.resolve("unregistered/$old").readText())
        assertTrue(migrate().changes.isEmpty())
    }

    @Test fun `a legacy alias cannot overwrite a canonical table`() {
        val legacy = write("data/example/loot_tables/entities/fish.json", "{}")
        val modern = write("data/example/loot_table/entities/fish.json", """{"pools":[]}""")
        val result = migrate()
        assertTrue(result.errors.any { "conflicts with an existing target resource" in it }, result.errors.joinToString())
        assertEquals("{}", legacy.readText())
        assertEquals("""{"pools":[]}""", modern.readText())
    }
}
