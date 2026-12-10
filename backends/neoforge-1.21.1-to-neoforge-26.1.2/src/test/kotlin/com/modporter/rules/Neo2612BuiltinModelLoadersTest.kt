package com.modporter.rules

import com.modporter.rules.neoforge1211to2612.Neo2612LegacyGeometryResources
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.image.BufferedImage
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** NeoForge 1.21.1 built-in model loaders and face data in project model JSON (client family, task 5, round 16). */
class Neo2612BuiltinModelLoadersTest {
    @TempDir lateinit var temp: Path

    private val assets = "src/main/resources/assets/example"
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    /** A 2x2 texture: alpha 255 and 0 only, or one texel of alpha 128. */
    private fun texture(root: Path, name: String, translucent: Boolean) {
        val image = BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB)
        image.setRGB(0, 0, 0xFFFF0000.toInt()); image.setRGB(1, 0, 0x00000000); image.setRGB(0, 1, if (translucent) 0x80FF0000.toInt() else 0xFF00FF00.toInt())
        image.setRGB(1, 1, 0xFF0000FF.toInt())
        val file = root.resolve("$assets/textures/$name.png").also { it.parent.createDirectories() }
        javax.imageio.ImageIO.write(image, "png", file.toFile())
    }

    private fun project(name: String, models: Map<String, String>): Path = temp.resolve(name).createDirectories().also { root ->
        put(root, "gradle.properties", "mod_id=example\n")
        models.forEach { (path, json) -> put(root, "$assets/models/$path.json", json) }
    }

    private class Result(val updates: Map<Path, String>, val notes: List<String>)

    private fun migrate(root: Path, template: String? = null): Result {
        val previous = Neo2612LegacyGeometryResources.compositeLoaderTemplate
        Neo2612LegacyGeometryResources.compositeLoaderTemplate = { template }
        try {
            val geometry = Neo2612LegacyGeometryResources()
            val updates = linkedMapOf<Path, String>()
            geometry.migrateBlockStates(root, listOf(root.resolve("src/main/resources")), { updates[it] ?: it.readText() }) { file, text -> updates[file] = text }
            return Result(updates, geometry.notes(root).map { it.text })
        } finally {
            Neo2612LegacyGeometryResources.compositeLoaderTemplate = previous
        }
    }

    private fun model(root: Path, result: Result, path: String): JsonObject =
        Json.parseToJsonElement(requireNotNull(result.updates[root.resolve("$assets/models/$path.json")]) { result.updates.keys.joinToString() }).jsonObject

    private fun face(light: String) = """
        {"parent": "minecraft:block/block", "elements": [{"from": [0, 0, 0], "to": [16, 16, 16],
          "faces": {"north": {"texture": "#all", "neoforge_data": $light}}}], "textures": {"all": "example:block/rune"}}
    """

    @Test fun `face data takes the 26_1_2 light emission when block and sky light agree at 0 or 15`() {
        val root = project("faces", mapOf("block/rune" to face("""{"block_light": 15, "sky_light": 15, "color": -1, "light_emission": 3}""")))
        val result = migrate(root)
        val data = model(root, result, "block/rune")["elements"]!!.jsonArray[0].jsonObject["faces"]!!.jsonObject["north"]!!.jsonObject["neoforge_data"]!!.jsonObject
        assertEquals(buildJsonObject { put("color", -1); put("light_emission", 15) }, data)
        // Sub-level smooth light truncates in 26.1.2: only 0 and 15 agree; unequal lights have no single emission.
        val partial = assertFailsWith<IllegalArgumentException> { migrate(project("partial", mapOf("block/rune" to face("""{"block_light": 7, "sky_light": 7}""")))) }
        assertTrue(partial.message!!.contains("only equal lights of 0 or 15 are exact"), partial.message)
        val unequal = assertFailsWith<IllegalArgumentException> { migrate(project("unequal", mapOf("block/rune" to face("""{"block_light": 15, "sky_light": 0}""")))) }
        assertTrue(unequal.message!!.contains("block light 15 and sky light 0"), unequal.message)
    }

    private val layers = """
        {"parent": "minecraft:item/generated", "loader": "neoforge:item_layers",
         "neoforge_data": {"layers": {"0": {"block_light": 15, "sky_light": 15}}},
         "render_types": {"minecraft:translucent": [0]},
         "textures": {"layer0": "example:item/glow", "layer1": "example:item/plain"}}
    """

    @Test fun `item layers become generated layer materials with their face data, by the datagen builder's render type rule`() {
        val root = project("layers", mapOf("item/glow" to layers))
        texture(root, "item/glow", translucent = true)
        val result = migrate(root)
        val migrated = model(root, result, "item/glow")
        assertEquals(setOf("parent", "textures"), migrated.keys)
        assertEquals(buildJsonObject { put("sprite", "example:item/glow"); putJsonObject("neoforge_data") { put("light_emission", 15) } }, migrated["textures"]!!.jsonObject["layer0"])
        assertEquals(JsonPrimitive("example:item/plain"), migrated["textures"]!!.jsonObject["layer1"])
        assertTrue(result.notes.any { it.contains("layers [1] had no render type") && it.contains("platform") }, result.notes.joinToString())
        // An explicit translucent layer on a sprite without translucent texels: 26.1.2 draws it cutout (the datagen builder refuses it too).
        val binary = project("binary", mapOf("item/glow" to layers))
        texture(binary, "item/glow", translucent = false)
        val cutout = assertFailsWith<IllegalArgumentException> { migrate(binary) }
        assertTrue(cutout.message!!.contains("translucent item layer 0 uses texture example:item/glow without translucent texels"), cutout.message)
        // Geometry other than the generated root, layers beyond layer4 and other render types have no exact form.
        val elements = assertFailsWith<IllegalArgumentException> { migrate(project("elements", mapOf("item/glow" to layers.replace("minecraft:item/generated", "minecraft:block/stone")))) }
        assertTrue(elements.message!!.contains("does not reach the generated item root"), elements.message)
        val many = assertFailsWith<IllegalArgumentException> { migrate(project("many", mapOf("item/glow" to layers.replace("\"layer1\"", "\"layer5\"")))) }
        assertTrue(many.message!!.contains("beyond 26.1.2's generated layers"), many.message)
        val cutoutType = project("cutout", mapOf("item/glow" to layers.replace("minecraft:translucent", "minecraft:cutout")))
        texture(cutoutType, "item/glow", translucent = true)
        assertTrue(assertFailsWith<IllegalArgumentException> { migrate(cutoutType) }.message!!.contains("render type minecraft:cutout of layer 0 has no 26.1.2 item model contract"))
    }

    @Test fun `composites keep the 26_1_2 loader only when every child draws with the composite's render type`() {
        val kept = """
            {"parent": "minecraft:block/block", "loader": "neoforge:composite", "item_render_order": ["a", "b"],
             "children": {"a": {"parent": "minecraft:block/cube_all", "textures": {"all": "example:block/x"}},
                          "b": ${face("""{"block_light": 15, "sky_light": 15}""")}}}
        """
        val root = project("kept", mapOf("block/kept" to kept))
        val result = migrate(root)
        val migrated = model(root, result, "block/kept")
        assertEquals("neoforge:composite", migrated["loader"]!!.jsonPrimitive.content)
        assertEquals(15, migrated["children"]!!.jsonObject["b"]!!.jsonObject["elements"]!!.jsonArray[0].jsonObject["faces"]!!.jsonObject["north"]!!
            .jsonObject["neoforge_data"]!!.jsonObject["light_emission"]!!.jsonPrimitive.int)
        assertTrue(result.notes.any { it.contains("keeps neoforge:composite") }, result.notes.joinToString())
        // Children with their own render types: 26.1.2 bakes one quad collection, so the legacy composite keeps the 1.21.1 children.
        val mixed = kept.replace("\"textures\": {\"all\": \"example:block/x\"}}", "\"textures\": {\"all\": \"example:block/x\"}, \"render_type\": \"minecraft:translucent\"}")
        val closed = assertFailsWith<IllegalArgumentException> { migrate(project("mixed", mapOf("block/mixed" to mixed))) }
        assertTrue(closed.message!!.contains("child \"a\" has render type minecraft:translucent and the composite none") &&
            closed.message!!.contains("example:modporter_legacy_composite"), closed.message)
        val legacy = project("legacy", mapOf("block/mixed" to mixed))
        val rewritten = model(legacy, migrate(legacy, "\"modporter_legacy_composite\""), "block/mixed")
        assertEquals("example:modporter_legacy_composite", rewritten["loader"]!!.jsonPrimitive.content)
        // The legacy composite reads 1.21.1 children: their face data stays in the 1.21.1 form.
        assertEquals(15, rewritten["children"]!!.jsonObject["b"]!!.jsonObject["elements"]!!.jsonArray[0].jsonObject["faces"]!!.jsonObject["north"]!!
            .jsonObject["neoforge_data"]!!.jsonObject["block_light"]!!.jsonPrimitive.int)
        // An item order other than the children order is a difference too.
        val reordered = assertFailsWith<IllegalArgumentException> { migrate(project("order", mapOf("block/kept" to kept.replace("[\"a\", \"b\"]", "[\"b\", \"a\"]")))) }
        assertTrue(reordered.message!!.contains("item_render_order"), reordered.message)
    }

    @Test fun `a separate transforms item model selects on the display context with 1_21_1's gui light and particle`() {
        val paw = """
            {"parent": "minecraft:item/handheld", "loader": "neoforge:separate_transforms", "textures": {"layer0": "example:item/paw"},
             "base": {"parent": "example:item/paw_handheld"},
             "perspectives": {"gui": {"parent": "example:item/paw_item"}, "ground": {"parent": "example:item/paw_item"}, "on_shelf": {"parent": "x:y"}}}
        """
        val models = mapOf("item/paw" to paw,
            "item/paw_handheld" to """{"elements": [{"from": [0, 0, 0], "to": [1, 1, 1], "faces": {"north": {"texture": "#1"}}}], "textures": {"1": "example:item/h"}}""",
            "item/paw_item" to """{"parent": "minecraft:item/generated", "textures": {"layer0": "example:item/paw"}}""")
        val root = project("select", models)
        val geometry = Neo2612LegacyGeometryResources()
        val roots = listOf(root.resolve("src/main/resources"))
        val definition = requireNotNull(geometry.itemModel(root, roots, "example:item/paw"))
        fun ref(id: String) = buildJsonObject { put("type", "minecraft:model"); put("model", id) }
        assertEquals(buildJsonObject {
            put("type", "minecraft:select"); put("property", "minecraft:display_context")
            putJsonArray("cases") {
                add(buildJsonObject { put("when", "gui"); put("model", ref("example:item/paw_item")) })
                add(buildJsonObject { put("when", "ground"); put("model", ref("example:item/paw_modporter_ground")) })
            }
            put("fallback", ref("example:item/paw"))
        }, definition)
        val updates = linkedMapOf<Path, String>()
        geometry.migrateBlockStates(root, roots, { updates[it] ?: it.readText() }) { file, text -> updates[file] = text }
        val result = Result(updates, geometry.notes(root).map { it.text })
        // The outer file holds the base; the ground model takes 1.21.1's particle (none on either chain: the missing texture).
        assertEquals(buildJsonObject { put("parent", "example:item/paw_handheld") }, model(root, result, "item/paw"))
        assertEquals(buildJsonObject { put("parent", "example:item/paw_item"); putJsonObject("textures") { put("particle", "minecraft:missingno") } },
            model(root, result, "item/paw_modporter_ground"))
        assertTrue(result.notes.any { it.contains("drew the missing texture") } && result.notes.any { it.contains("on_shelf") }, result.notes.joinToString())
        // Item overrides and block state use keep failing closed.
        val overridden = project("overridden", models + ("item/paw" to paw.replace("\"textures\"", "\"overrides\": [{\"predicate\": {\"on\": 1}, \"model\": \"example:item/paw_item\"}], \"textures\"")))
        assertTrue(assertFailsWith<IllegalArgumentException> { Neo2612LegacyGeometryResources().itemModel(overridden, listOf(overridden.resolve("src/main/resources")), "example:item/paw") }
            .message!!.contains("has item overrides"))
        val state = project("state", models)
        put(state, "$assets/blockstates/paw.json", """{"variants": {"": {"model": "example:item/paw"}}}""")
        assertTrue(assertFailsWith<IllegalArgumentException> { Neo2612LegacyGeometryResources().itemModel(state, listOf(state.resolve("src/main/resources")), "example:item/paw") }
            .message!!.contains("is a block state model"))
    }

    @Test fun `separate transforms reaches pinned vanilla block root and project overrides keep precedence`() {
        for (projectOverride in listOf(false, true)) {
            val root = project("block-root-$projectOverride", mapOf(
                "item/rod" to """{"loader":"neoforge:separate_transforms","gui_light":"front","base":{"parent":"example:item/mesh"},"perspectives":{"ground":{"parent":"example:item/icon"}}}""",
                "item/mesh" to """{"parent":"minecraft:block/block","textures":{"all":"example:item/mesh"},"elements":[{"from":[0,0,0],"to":[1,1,1],"faces":{"north":{"texture":"#all"}}}]}""",
                "item/icon" to """{"parent":"minecraft:item/generated","textures":{"layer0":"example:item/icon"}}"""))
            if (projectOverride) put(root, "src/main/resources/assets/minecraft/models/block/block.json", """{"gui_light":"front","textures":{"particle":"example:block/override"}}""")
            val geometry = Neo2612LegacyGeometryResources()
            val roots = listOf(root.resolve("src/main/resources"))
            val definition = requireNotNull(geometry.itemModel(root, roots, "example:item/rod"))
            assertEquals(JsonPrimitive("minecraft:display_context"), definition["property"])
            val updates = linkedMapOf<Path, String>()
            geometry.migrateBlockStates(root, roots, { updates[it] ?: it.readText() }) { path, text -> updates[path] = text }
            val result = Result(updates, geometry.notes(root).map { it.text })
            val base = model(root, result, "item/rod")
            assertEquals(JsonPrimitive("example:item/mesh"), base["parent"])
            if (projectOverride) assertFalse("gui_light" in base) else assertEquals(JsonPrimitive("front"), base["gui_light"])
            val ground = model(root, result, "item/rod_modporter_ground")
            assertEquals(JsonPrimitive(if (projectOverride) "example:block/override" else "minecraft:missingno"), ground["textures"]!!.jsonObject["particle"])
            assertTrue(result.notes.any { "on_shelf" in it })
        }
    }

    @Test fun `empty models stay, separate transforms and loaders 26_1_2 lacks fail closed`() {
        val root = project("empty", mapOf("block/nothing" to """{"loader": "neoforge:empty"}"""))
        assertTrue(migrate(root).updates.isEmpty())
        val separate = assertFailsWith<IllegalArgumentException> { migrate(project("separate", mapOf("item/giant" to
            """{"parent": "minecraft:item/generated", "loader": "neoforge:separate_transforms", "base": {"parent": "minecraft:item/generated"}, "perspectives": {}}"""))) }
        assertTrue(separate.message!!.contains("26.1.2 NeoForge registers no such loader"), separate.message)
        val fluid = assertFailsWith<IllegalArgumentException> { migrate(project("fluid", mapOf("item/bucket" to """{"loader": "neoforge:fluid_container", "fluid": "minecraft:water"}"""))) }
        assertTrue(fluid.message!!.contains("names the 1.21.1 loader neoforge:fluid_container"), fluid.message)
    }

    @Test fun `separate transforms accepts any unchanged vanilla model chain such as cobblestone and stone pickaxe`() {
        val root = project("vanilla-chains", mapOf(
            "item/giant_cobblestone" to """
                {"parent": "minecraft:block/cobblestone", "loader": "neoforge:separate_transforms",
                 "base": {"parent": "minecraft:block/cube", "textures": {"all": "minecraft:block/cobblestone"}},
                 "perspectives": {"gui": {"parent": "minecraft:item/generated", "textures": {"layer0": "minecraft:block/cobblestone"}}}}
            """,
            "item/giant_pickaxe" to """
                {"parent": "minecraft:item/stone_pickaxe", "loader": "neoforge:separate_transforms",
                 "base": {"parent": "minecraft:item/generated", "textures": {"layer0": "minecraft:item/stone_pickaxe"}},
                 "perspectives": {"gui": {"elements": [{"from":[0,0,0],"to":[16,16,0],"faces":{"south":{"texture":"#all"}}}], "textures": {"all": "minecraft:item/stone_pickaxe"}}}}
            """
        ))
        val geometry = Neo2612LegacyGeometryResources()
        val roots = listOf(root.resolve("src/main/resources"))
        val cobbleDef = requireNotNull(geometry.itemModel(root, roots, "example:item/giant_cobblestone"))
        val pickaxeDef = requireNotNull(geometry.itemModel(root, roots, "example:item/giant_pickaxe"))
        assertEquals(JsonPrimitive("minecraft:display_context"), cobbleDef["property"])
        assertEquals(JsonPrimitive("minecraft:display_context"), pickaxeDef["property"])
        val updates = linkedMapOf<Path, String>()
        geometry.migrateBlockStates(root, roots, { updates[it] ?: it.readText() }) { path, text -> updates[path] = text }
        val result = Result(updates, geometry.notes(root).map { it.text })
        val pickaxeGui = model(root, result, "item/giant_pickaxe_modporter_gui")
        assertEquals(JsonPrimitive("front"), pickaxeGui["gui_light"])
        assertEquals(JsonPrimitive("minecraft:missingno"), pickaxeGui["textures"]!!.jsonObject["particle"])
    }

    @Test fun `partial and unequal face lights transport via modporter keys when face light mixins are registered`() {
        val root = project("face-light-mixins", mapOf(
            "block/lamp" to """
                {"parent": "minecraft:block/block",
                 "elements": [
                   {"from": [0, 0, 0], "to": [16, 16, 16], "faces": {"north": {"texture": "#all", "neoforge_data": {"block_light": 15, "sky_light": 15}}}},
                   {"from": [0, 0, 0], "to": [16, 16, 16], "faces": {"south": {"texture": "#all", "neoforge_data": {"block_light": 10, "sky_light": 10}}}},
                   {"from": [0, 0, 0], "to": [16, 16, 16], "faces": {"up": {"texture": "#all", "neoforge_data": {"block_light": 15, "sky_light": 0}}}}
                 ],
                 "textures": {"all": "example:block/lamp"}}
            """.trimIndent()
        ))
        val mixins = com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins()
        val datagen = com.modporter.rules.neoforge1211to2612.Neo2612Datagen()
        com.modporter.rules.neoforge1211to2612.Neo2612FaceLightMixins.registerIfNeeded(root, mixins, datagen)
        assertEquals(
            setOf("LegacyCuboidFaceLightMixin", "LegacyElementFaceLightMixin", "LegacyItemLayerFaceLightMixin", "LegacyQuadLightMixin"),
            mixins.registered(root).map { it.name }.toSet()
        )
        val geometry = Neo2612LegacyGeometryResources()
        val roots = listOf(root.resolve("src/main/resources"))
        val updates = linkedMapOf<Path, String>()
        geometry.migrateBlockStates(root, roots, { updates[it] ?: it.readText() }, mixins) { path, text -> updates[path] = text }
        val migrated = model(root, Result(updates, emptyList()), "block/lamp")
        val elements = migrated["elements"]!!.jsonArray
        assertEquals(
            buildJsonObject { put("light_emission", 15) },
            elements[0].jsonObject["faces"]!!.jsonObject["north"]!!.jsonObject["neoforge_data"]!!.jsonObject
        )
        assertEquals(
            buildJsonObject { put("modporter_block_light", 10); put("modporter_sky_light", 10) },
            elements[1].jsonObject["faces"]!!.jsonObject["south"]!!.jsonObject["neoforge_data"]!!.jsonObject
        )
        assertEquals(
            buildJsonObject { put("modporter_block_light", 15); put("modporter_sky_light", 0) },
            elements[2].jsonObject["faces"]!!.jsonObject["up"]!!.jsonObject["neoforge_data"]!!.jsonObject
        )
        // Idempotent when re-migrated with the same mixins registered.
        val second = linkedMapOf<Path, String>()
        geometry.migrateBlockStates(root, roots, { updates[it] ?: it.readText() }, mixins) { path, text -> second[path] = text }
        assertTrue(second.isEmpty(), "Expected idempotent model light migration, got updates: ${second.keys}")
    }

    @Test fun `item_layers translucent layer on binary alpha sprite uses force_translucent and generated mixin`() {
        val root = project("item-layer-force-translucent", mapOf(
            "item/glow" to """
                {"parent": "minecraft:item/generated", "loader": "neoforge:item_layers",
                 "render_types": {"minecraft:translucent": [0]},
                 "textures": {"layer0": "example:item/glow"}}
            """.trimIndent()
        ))
        texture(root, "item/glow", translucent = false)
        val mixins = com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins()
        val datagen = com.modporter.rules.neoforge1211to2612.Neo2612Datagen()
        com.modporter.rules.neoforge1211to2612.Neo2612FaceLightMixins.registerIfNeeded(root, mixins, datagen)
        assertTrue(datagen.itemLayerTranslucentMixin)
        assertTrue(mixins.registered(root).any { it.name == "LegacyItemLayerForceTranslucentMixin" })

        val geometry = Neo2612LegacyGeometryResources()
        val roots = listOf(root.resolve("src/main/resources"))
        val updates = linkedMapOf<Path, String>()
        geometry.migrateBlockStates(root, roots, { updates[it] ?: it.readText() }, mixins) { path, text -> updates[path] = text }
        val migrated = model(root, Result(updates, emptyList()), "item/glow")
        assertFalse("loader" in migrated)
        assertEquals(
            buildJsonObject { put("sprite", "example:item/glow"); put("force_translucent", true) },
            migrated["textures"]!!.jsonObject["layer0"]!!.jsonObject
        )

        // Idempotent when re-migrated.
        val second = linkedMapOf<Path, String>()
        geometry.migrateBlockStates(root, roots, { updates[it] ?: it.readText() }, mixins) { path, text -> second[path] = text }
        assertTrue(second.isEmpty(), "Expected idempotent force_translucent migration, got: ${second.keys}")
    }
}
