package com.modporter.rules

import com.modporter.rules.neoforge1211to2612.Neo2612LegacyGeometryResources
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** NeoForge 1.21.1 composites with children reaching project geometry: the legacy composite JSON (lead decision 4, round 15). */
class Neo2612LegacyCompositeResourcesTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    private val frame = """
        {"loader": "neoforge:composite", "render_type": "minecraft:cutout",
         "children": {
           "door": {"parent": "example:block/door", "render_type": "minecraft:translucent", "neoforge_data": {"block_light": 15}},
           "plain": {"parent": "minecraft:block/cube_all", "textures": {"all": "example:block/x"}, "loader": "neoforge:empty"}
         },
         "item_render_order": ["plain", "door"], "visibility": {"plain": false}, "textures": {"particle": "example:block/x"}, "gui_light": "front", "ao": false}
    """

    private fun project(name: String, composite: String = frame): Path = temp.resolve(name).also { root ->
        val assets = "src/main/resources/assets/example"
        put(root, "$assets/models/block/door.json", """{"loader": "example:door_geometry"}""")
        put(root, "$assets/models/block/frame.json", composite)
        put(root, "$assets/models/block/plain_composite.json", """{"loader": "neoforge:composite", "children": {"a": {"parent": "minecraft:block/stone"}}}""")
        put(root, "$assets/blockstates/frame.json", """{"variants": {"": {"model": "example:block/frame"}}}""")
    }

    private fun migrate(root: Path): Map<Path, String> {
        val geometry = Neo2612LegacyGeometryResources()
        geometry.request(root, Neo2612LegacyGeometryResources.Spec("example", setOf("example:door_geometry")))
        val updates = linkedMapOf<Path, String>()
        geometry.migrateBlockStates(root, listOf(root.resolve("src/main/resources")), { updates[it] ?: it.readText() }) { file, text -> updates[file] = text }
        return updates
    }

    private fun <T> withLoader(text: String?, block: () -> T): T {
        val previous = Neo2612LegacyGeometryResources.compositeLoaderTemplate
        Neo2612LegacyGeometryResources.compositeLoaderTemplate = { text }
        try { return block() } finally { Neo2612LegacyGeometryResources.compositeLoaderTemplate = previous }
    }

    private val loader = """public static final Identifier ID = Identifier.fromNamespaceAndPath("@MODID@", "modporter_legacy_composite");"""

    @Test fun `a composite with a child reaching project geometry becomes the legacy composite with every other key kept`() {
        val root = project("accepted")
        val updates = withLoader(loader) { migrate(root) }
        val model = root.resolve("src/main/resources/assets/example/models/block/frame.json")
        val rewritten = Json.parseToJsonElement(requireNotNull(updates[model])).jsonObject
        val original = Json.parseToJsonElement(frame).jsonObject
        assertEquals("example:modporter_legacy_composite", rewritten["loader"]?.jsonPrimitive?.content)
        assertEquals(original.keys.toList(), rewritten.keys.toList())
        assertEquals(original - "loader", rewritten - "loader")
        assertEquals(listOf("door", "plain"), rewritten["children"]!!.jsonObject.keys.toList())
        val state = Json.parseToJsonElement(requireNotNull(updates[root.resolve("src/main/resources/assets/example/blockstates/frame.json")])).jsonObject
        assertEquals("example:modporter_legacy_geometry", state["variants"]!!.jsonObject[""]!!.jsonObject["type"]?.jsonPrimitive?.content)
        // A composite without legacy children is task 5's (26.1.2 neoforge:composite or the legacy composite by proof), not rewritten here.
        assertFalse(updates.keys.any { it.name == "plain_composite.json" }, updates.keys.joinToString())
        // A composite whose children have mixed render types reaches legacy geometry even with empty custom Java loaders.
        val mixed = project("mixed-loaderless", frame.replace("\"parent\": \"example:block/door\", ", ""))
        val mixedGeo = Neo2612LegacyGeometryResources()
        assertTrue(withLoader(loader) { mixedGeo.reaches(listOf(mixed.resolve("src/main/resources")), Neo2612LegacyGeometryResources.Spec("example", emptySet()), "example:block/frame") })
    }

    @Test fun `the legacy composite fails closed without the baked loader and for JSON 1_21_1 could not read`() {
        withLoader(null) {
            val failure = assertFailsWith<IllegalArgumentException> { migrate(project("no-loader")) }
            assertTrue(failure.message!!.contains("example:modporter_legacy_composite, which no generated 26.1.2 loader registers in this build") &&
                failure.message!!.contains("LegacyCompositeModel.java.template is missing"), failure.message)
        }
        withLoader(loader) {
            val order = assertFailsWith<IllegalArgumentException> { migrate(project("order", frame.replace("[\"plain\", \"door\"]", "[\"plain\", \"lid\"]"))) }
            assertTrue(order.message!!.contains("item_render_order") && order.message!!.contains("347-356"), order.message)
            val child = assertFailsWith<IllegalArgumentException> { migrate(project("child", frame.replace("\"plain\": {\"parent\": \"minecraft:block/cube_all\", \"textures\": {\"all\": \"example:block/x\"}, \"loader\": \"neoforge:empty\"}",
                "\"plain\": \"minecraft:block/cube_all\""))) }
            assertTrue(child.message!!.contains("composite child \"plain\"") && child.message!!.contains("not the BlockModel JSON object"), child.message)
            // separate_transforms keeps failing closed (26.1.2 registers no such loader; round 16).
            val separate = assertFailsWith<IllegalArgumentException> { migrate(project("separate",
                """{"loader": "neoforge:separate_transforms", "base": {"parent": "example:block/door"}}""")) }
            assertTrue(separate.message!!.contains("is a neoforge:separate_transforms model: 26.1.2 NeoForge registers no such loader"), separate.message)
        }
    }
}
