package com.modporter.rules

import com.modporter.rules.neoforge1211to2612.Neo2612LegacyModelMaterialDefaults
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612LegacyModelMaterialDefaultsTest {
    @TempDir lateinit var temp: Path
    private val root get() = temp.resolve("src/main/resources")
    private fun put(name: String, text: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(text) }
    private fun plan(): Map<Path, String> {
        val updates = linkedMapOf<Path, String>()
        Neo2612LegacyModelMaterialDefaults.migrate(listOf(root), { updates[it] ?: it.readText() }) { p, text -> updates[p] = text }
        return updates
    }
    @Test fun `old missing material becomes explicit without changing geometry particle or parent`() {
        val model = put("assets/example/models/block/test.json", """{"parent":"block/cube_all","textures":{"particle":"minecraft:block/cobblestone"},"display":{"gui":{"scale":[1,1,1]}}}""")
        val original = Json.parseToJsonElement(model.readText()).jsonObject
        val result = Json.parseToJsonElement(plan().getValue(model)).jsonObject
        assertEquals(original - "textures", result - "textures")
        assertEquals(JsonPrimitive("minecraft:missingno"), result.getValue("textures").jsonObject["all"])
        assertEquals(original.getValue("textures").jsonObject["particle"], result.getValue("textures").jsonObject["particle"])
        model.writeText(result.toString()); assertTrue(plan().isEmpty())
    }
    @Test fun `authored materials custom loaders and project parent overrides keep their own semantics`() {
        val explicit = put("assets/example/models/block/a.json", """{"parent":"minecraft:block/cube_all","textures":{"all":"#custom"}}""")
        val custom = put("assets/example/models/block/b.json", """{"parent":"block/cube_all","loader":"example:custom"}""")
        assertTrue(plan().isEmpty())
        put("assets/example/models/block/c.json", """{"parent":"block/cube_all"}""")
        put("assets/minecraft/models/block/cube_all.json", """{"textures":{"all":"minecraft:block/stone"}}""")
        assertTrue(plan().isEmpty())
        assertTrue(explicit.readText().contains("#custom")); assertTrue(custom.readText().contains("example:custom"))
    }
    @Test fun `a malformed material object is refused rather than repaired`() {
        put("assets/example/models/block/test.json", """{"parent":"block/cube_all","textures":[]}""")
        assertFailsWith<IllegalArgumentException> { plan() }
    }
}
