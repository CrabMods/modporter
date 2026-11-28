package com.modporter.rules

import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
import com.modporter.rules.neoforge1211to2612.Neo2612VanillaResources
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** 1.21.1 vanilla texture and model ids that the 26.1.2 client jar lacks: proven renames only, everything else fails closed. */
class Neo2612VanillaResourcesTest {
    @TempDir lateinit var temp: Path
    private val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value) }
    private fun snapshot(root: Path) = Files.walk(root).use { it.filter { p -> p.isRegularFile() }.toList().associate { p -> root.relativize(p).toString() to p.readText(Charsets.ISO_8859_1) } }
    private fun project(name: String): Path = temp.resolve(name).createDirectories().also { put(it, "gradle.properties", "mod_id=example\n") }
    private val assets = "src/main/resources/assets/example"

    @Test fun `rename table records only proven counterparts of both client jars`() {
        val textures = Neo2612VanillaResources.textures
        val models = Neo2612VanillaResources.models
        assertEquals("499f6897d1837516680f3114072d8106e11c9adcd933fe5cf051b551089b0c99", Neo2612VanillaResources.sourceSha256)
        assertEquals("b1b3158572666445eff01e82fad8c7de2e4953db6d354f311730d77a8359d0b0", Neo2612VanillaResources.targetSha256)
        // pixel-identical, same directory and atlas source, no mcmeta in either version
        assertEquals("minecraft:block/iron_chain", textures.target("minecraft:block/chain"))
        assertEquals("minecraft:item/iron_chain", textures.target("minecraft:item/chain"))
        assertEquals("minecraft:item/elytra_broken", textures.target("minecraft:item/broken_elytra"))
        assertEquals("minecraft:block/stone", textures.target("minecraft:block/stone"))
        // moved to another directory (another atlas source) or gone
        assertNull(textures.target("minecraft:item/empty_armor_slot_boots"))
        assertNull(textures.target("minecraft:item/spawn_egg"))
        // 1.21.1 block/chain.json is a full model; 26.1.2 iron_chain.json inherits block/template_chain with other texture keys
        assertNull(models.target("minecraft:block/chain"))
        assertEquals("minecraft:item/iron_chain", models.target("minecraft:item/chain"))
        assertNull(models.target("minecraft:item/template_spawn_egg"))
        assertEquals(setOf("minecraft:block/chain", "minecraft:item/chain", "minecraft:item/broken_elytra"), textures.renamed.keys)
    }

    @Test fun `recipes the published jar leaves out are carried unchanged with a note`() {
        val root = project("unpublished")
        put(root, "build.gradle", "jar {\n    exclude('assets/**', 'data/**', '.cache/**') // generated resources\n}\n")
        val recipe = "{\"type\":\"minecraft:smelting\",\"ingredient\":{\"type\":\"testmod:data_ingredient\",\"parent\":{\"item\":\"testmod:a\"}}," +
            "\"result\":{\"id\":\"minecraft:stone\"}}\n"
        val file = put(root, "src/generated/resources/data/testmod/recipe/a.json", recipe)
        val result = Neo2612ResourcesPass(context).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertEquals(recipe, file.readText())
        assertTrue(result.notes.any { it.section == "Resources outside the published jar" && "data/testmod/recipe/a.json" in it.text &&
            "build.gradle:2 jar excludes 'data/**'" in it.text }, result.notes.joinToString { it.text })
        // A published recipe with the same ingredient keeps failing closed.
        put(root, "build.gradle", "jar {\n    exclude('assets/**')\n}\n")
        val refused = Neo2612ResourcesPass(context).apply(root)
        assertTrue(refused.errors.any { "Custom ingredient type testmod:data_ingredient" in it }, refused.errors.joinToString())
    }

    @Test fun `vanilla resources the published jar leaves out are carried unchanged with a note`() {
        val root = project("unpublished-assets")
        put(root, "build.gradle", "jar {\n    exclude('assets/**', 'data/**', '.cache/**') // generated resources\n}\n")
        val egg = "{\"parent\":\"minecraft:item/template_spawn_egg\"}\n"
        val eggFile = put(root, "src/generated/resources/assets/testmod/models/item/testentity_spawn_egg.json", egg)
        // A resource of the same root without errors is still migrated.
        val chain = put(root, "src/generated/resources/assets/testmod/models/item/hanger.json", "{\"parent\":\"minecraft:item/chain\"}\n")
        val result = Neo2612ResourcesPass(context).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertEquals(egg, eggFile.readText())
        assertEquals("{\"parent\":\"minecraft:item/iron_chain\"}\n", chain.readText())
        assertTrue(result.notes.any { it.section == "Resources outside the published jar" && "assets/testmod/models/item/testentity_spawn_egg.json" in it.text &&
            "minecraft:item/template_spawn_egg" in it.text && "build.gradle:2 jar excludes 'assets/**'" in it.text }, result.notes.joinToString { it.text })
        // The same model in a published resource keeps failing closed.
        put(root, "build.gradle", "jar {\n    exclude('data/**')\n}\n")
        val refused = Neo2612ResourcesPass(context).apply(root)
        assertTrue(refused.errors.any { "minecraft:item/template_spawn_egg" in it && "testentity_spawn_egg.json" in it }, refused.errors.joinToString())
        assertEquals(egg, eggFile.readText())
    }

    @Test fun `project resources take the proven 26_1_2 ids and keep their layout`() {
        val root = project("accepted")
        val model = "{\n  \"parent\": \"minecraft:block/block\",\n  \"textures\": {\n    \"chain\": \"minecraft:block/chain\",\n    \"links\": \"block/chain\",\n" +
            "    \"particle\": \"#chain\"\n  },\n  \"elements\": [ { \"name\": \"chain\", \"from\": [7, 0, 7], \"to\": [9, 16, 9] } ]\n}\n"
        put(root, "$assets/models/block/hanger.json", model)
        put(root, "$assets/blockstates/hanger.json", "{\"variants\":{\"\":{\"model\":\"example:block/hanger\"}}}\n")
        put(root, "$assets/blockstates/nest.json", "{\"variants\":{\"\":{\"model\":\"minecraft:block/bee_nest\"}}}\n")
        put(root, "$assets/models/item/hanger.json", "{\"parent\":\"minecraft:item/chain\"}\n")
        val result = Neo2612ResourcesPass(context).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertEquals(model.replace("\"minecraft:block/chain\"", "\"minecraft:block/iron_chain\"").replace("\"block/chain\"", "\"minecraft:block/iron_chain\""),
            root.resolve("$assets/models/block/hanger.json").readText())
        assertEquals("{\"variants\":{\"\":{\"model\":\"minecraft:block/bee_nest_empty\"}}}\n", root.resolve("$assets/blockstates/nest.json").readText())
        assertEquals("{\"variants\":{\"\":{\"model\":\"example:block/hanger\"}}}\n", root.resolve("$assets/blockstates/hanger.json").readText())
        assertEquals("{\"parent\":\"minecraft:item/iron_chain\"}\n", root.resolve("$assets/models/item/hanger.json").readText())
        assertTrue(result.changes.any { it.ruleId == "neo2612-vanilla-resource-rename" && it.file.endsWith("hanger.json") })
        // the generated 26.1.2 item definition names the project model, which already names the renamed parent
        assertTrue(root.resolve("$assets/items/hanger.json").readText().contains("\"example:item/hanger\""))
    }

    @Test fun `unproven vanilla ids and overrides of absent vanilla resources refuse atomically`() {
        val cases = mapOf(
            "removed-parent" to ("$assets/models/item/egg.json" to "{\"parent\":\"minecraft:item/template_spawn_egg\"}"),
            "restructured-model" to ("$assets/blockstates/hanger.json" to "{\"variants\":{\"\":{\"model\":\"minecraft:block/chain\"}}}"),
            "moved-texture" to ("$assets/models/item/slot.json" to "{\"parent\":\"item/generated\",\"textures\":{\"layer0\":\"minecraft:item/empty_armor_slot_boots\"}}"),
            "unclassified" to ("$assets/models/block/custom.json" to "{\"loader\":\"example:custom\",\"links\":\"minecraft:block/chain\"}"),
            "override" to ("src/main/resources/assets/minecraft/textures/block/chain.png.mcmeta" to "{\"animation\":{}}"),
            "unreadable" to ("$assets/models/block/broken.json" to "{\"parent\": \"minecraft:block/chain\",}"))
        for ((name, file) in cases) {
            val root = project(name)
            put(root, file.first, file.second)
            val before = snapshot(root)
            val result = Neo2612ResourcesPass(context).apply(root)
            assertTrue(result.errors.isNotEmpty(), "unproven vanilla id accepted: $name")
            val message = result.errors.joinToString()
            when (name) {
                "removed-parent" -> assertTrue("minecraft:item/template_spawn_egg" in message && "egg.json" in message, message)
                "restructured-model" -> assertTrue("vanilla model minecraft:block/chain" in message, message)
                "moved-texture" -> assertTrue("vanilla texture minecraft:item/empty_armor_slot_boots" in message, message)
                "unclassified" -> assertTrue("/links" in message && "cannot prove" in message, message)
                "override" -> assertTrue("overrides 1.21.1 vanilla texture minecraft:block/chain" in message && "minecraft:block/iron_chain" in message, message)
                "unreadable" -> assertTrue("cannot be read as JSON" in message, message)
            }
            assertEquals(before, snapshot(root), name)
        }
    }
}
