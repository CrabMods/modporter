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
    private fun plan(extra: List<Path> = emptyList()): Map<Path, String> {
        val updates = linkedMapOf<Path, String>()
        Neo2612LegacyModelMaterialDefaults.migrate(listOf(root) + extra, { updates[it] ?: it.readText() }) { p, text -> updates[p] = text }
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
    @Test fun `a model with no geometry serializes the 1_21_1 missing particle explicitly`() {
        val empty = put("assets/example/models/block/invisible.json", "{}")
        val updated = Json.parseToJsonElement(plan().getValue(empty)).jsonObject
        assertEquals(setOf("textures"), updated.keys)
        assertEquals(JsonPrimitive("minecraft:missingno"), updated.getValue("textures").jsonObject["particle"])
        empty.writeText(updated.toString())
        assertTrue(plan().isEmpty())
    }

    @Test fun `particle-only block model keeps its particle without the removed builtin entity marker`() {
        val particle = """{"particle":"example:block/planks"}"""
        val marker = put("assets/example/models/block/chest.json", """{"parent":"minecraft:builtin/entity","textures":$particle}""")
        val custom = put("assets/example/models/block/custom_chest.json", """{"parent":"builtin/entity","loader":"example:custom","textures":$particle}""")
        val changes = plan()
        assertEquals(setOf(marker), changes.keys)
        assertEquals(Json.parseToJsonElement("""{"textures":$particle}"""), Json.parseToJsonElement(changes.getValue(marker)))
        assertFalse(custom in changes)
        marker.writeText(changes.getValue(marker))
        assertTrue(plan().isEmpty())
    }

    @Test fun `a malformed material object is refused rather than repaired`() {
        put("assets/example/models/block/test.json", """{"parent":"block/cube_all","textures":[]}""")
        assertFailsWith<IllegalArgumentException> { plan() }
    }
    @Test fun `rootless element models and particleless vanilla parents receive missingno particle while display-only parents stay untouched`() {
        val rootlessEl = put("assets/example/models/block/rootless_el.json", """{"elements":[{"from":[0,0,0],"to":[1,1,1]}]}""")
        val displayOnly = put("assets/example/models/block/display_only.json", """{"display":{"gui":{"scale":[1,1,1]}}}""")
        val thin = put("assets/example/models/block/thin.json", """{"parent":"block/thin_block","textures":{"side":"example:block/side"}}""")
        val obj = put("assets/example/models/block/mesh.json", """{"loader":"neoforge:obj","model":"example:models/block/mesh.obj"}""")
        val changes = plan()
        assertEquals(setOf(rootlessEl, thin, obj), changes.keys)
        assertFalse(displayOnly in changes)
        for (file in listOf(rootlessEl, thin, obj)) {
            val objJson = Json.parseToJsonElement(changes.getValue(file)).jsonObject
            assertEquals(JsonPrimitive("minecraft:missingno"), objJson.getValue("textures").jsonObject["particle"])
        }
    }
    @Test fun `generated child inherits particle added to main element parent and composite inline children get particle`() {
        val mainParent = put("assets/example/models/block/parent_el.json", """{"elements":[{"from":[0,0,0],"to":[2,2,2]}]}""")
        val generated = temp.resolve("src/generated/resources")
        val genChild = generated.resolve("assets/example/models/block/gen_child.json").also {
            it.parent.createDirectories(); it.writeText("""{"parent":"example:block/parent_el","textures":{"0":"example:block/tex"}}""")
        }
        val composite = put("assets/example/models/block/comp.json", """{"loader":"neoforge:composite","children":{"a":{"elements":[{"from":[0,0,0],"to":[1,1,1]}]}}}""")
        val changes = plan(extra = listOf(generated))
        assertEquals(setOf(mainParent, composite), changes.keys)
        assertFalse(genChild in changes)
        val compJson = Json.parseToJsonElement(changes.getValue(composite)).jsonObject
        assertEquals(JsonPrimitive("minecraft:missingno"), compJson.getValue("textures").jsonObject["particle"])
        val childJson = compJson.getValue("children").jsonObject.getValue("a").jsonObject
        assertEquals(JsonPrimitive("minecraft:missingno"), childJson.getValue("textures").jsonObject["particle"])
        for ((p, text) in changes) p.writeText(text)
        assertTrue(plan(extra = listOf(generated)).isEmpty())
    }

    @Test fun `elements with #missing face texture bind missingno once on parent and stay idempotent`() {
        val parent = put("assets/example/models/block/pod.json",
            """{"textures":{"0":"example:block/pod"},"elements":[{"from":[0,0,0],"to":[1,1,1],"faces":{"west":{"texture":"#missing"}}}]}""")
        val child = put("assets/example/models/item/pod.json", """{"parent":"example:block/pod"}""")
        val explicit = put("assets/example/models/block/pod_explicit.json",
            """{"textures":{"0":"example:block/pod","particle":"example:block/pod","missing":"example:block/custom"},"elements":[{"from":[0,0,0],"to":[1,1,1],"faces":{"west":{"texture":"#missing"}}}]}""")
        val changes = plan()
        assertEquals(setOf(parent), changes.keys)
        assertFalse(child in changes)
        assertFalse(explicit in changes)
        val parentJson = Json.parseToJsonElement(changes.getValue(parent)).jsonObject
        assertEquals(JsonPrimitive("minecraft:missingno"), parentJson.getValue("textures").jsonObject["missing"])
        assertEquals(JsonPrimitive("minecraft:missingno"), parentJson.getValue("textures").jsonObject["particle"])
        parent.writeText(changes.getValue(parent))
        assertTrue(plan().isEmpty())
    }
}
