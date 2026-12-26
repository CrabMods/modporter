package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612BlockModelAtlases
import com.modporter.rules.neoforge1211to2612.Neo2612CutoutAtlas
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612BlockModelAtlasesTest {
    @TempDir lateinit var temp: Path
    private val root get() = temp.resolve("src/main/resources")
    private val base get() = root.resolve("assets/example/models/block/base.json")
    private fun put(relative: String, text: String) = root.resolve(relative).also { it.parent.createDirectories(); it.writeText(text) }
    private fun fixture() {
        temp.resolve("gradle.properties").writeText("mod_id=example\n")
        put("assets/example/blockstates/test.json", """{"multipart":[{"apply":[{"model":"example:block/test"}]}]}""")
        put("assets/example/models/block/test.json", """{"parent":"example:block/base","textures":{"side":"#image"}}""")
        put("assets/example/models/block/base.json", """
            {"textures":{"image":"example:item/food","unused":"example:item/unused","particle":"example:block/stone"},
             "elements":[{"from":[0,0,0],"to":[16,8,16],"faces":{"north":{"texture":"#side","uv":[1,2,3,4],"cullface":"north"}}}]}
        """.trimIndent())
        val png = root.resolve("assets/example/textures/item/food.png"); png.parent.createDirectories(); png.writeBytes(byteArrayOf(1,2,3,4))
        put("assets/example/textures/item/food.png.mcmeta", """{"animation":{"frametime":3}}""")
    }
    private fun plan(cutout: Neo2612CutoutAtlas? = null, extra: List<Path> = emptyList()): Map<Path, String> {
        val updates = linkedMapOf<Path, String>()
        Neo2612BlockModelAtlases.migrate(temp, listOf(root) + extra, { updates[it] ?: it.readText() }, { it in updates || it.isRegularFile() }, cutout) { p, text -> updates[p] = text }
        return updates
    }
    @Test fun `reached inherited texture slot gets one unique native sprite alias with original png animation and geometry intact`() {
        fixture()
        val before = Json.parseToJsonElement(base.readText()).jsonObject
        val png = root.resolve("assets/example/textures/item/food.png").readBytes()
        val animation = root.resolve("assets/example/textures/item/food.png.mcmeta").readText()
        val changes = plan()
        val after = Json.parseToJsonElement(changes.getValue(base)).jsonObject
        assertEquals(before - "textures", after - "textures")
        assertEquals(before.getValue("textures").jsonObject - "image", after.getValue("textures").jsonObject - "image")
        val alias = "example:block/modporter_legacy_atlas/example/item/food"
        assertEquals(JsonPrimitive(alias), after.getValue("textures").jsonObject["image"])
        assertEquals(2, changes.size)
        val atlas = Json.parseToJsonElement(changes.getValue(root.resolve(Neo2612CutoutAtlas.ATLAS))).jsonObject
        assertEquals(Json.parseToJsonElement("""[{"type":"minecraft:single","resource":"example:item/food","sprite":"$alias"}]"""), atlas["sources"])
        assertContentEquals(png, root.resolve("assets/example/textures/item/food.png").readBytes())
        assertEquals(animation, root.resolve("assets/example/textures/item/food.png.mcmeta").readText())
        for ((p, text) in changes) { p.parent.createDirectories(); p.writeText(text) }
        assertTrue(plan().isEmpty())
    }
    @Test fun `overridden or unused item textures do not allocate sprites or change their declarations`() {
        fixture()
        put("assets/example/models/block/test.json", """{"parent":"example:block/base","textures":{"side":"#image","image":"example:block/stone"}}""")
        assertTrue(plan().isEmpty())
    }
    @Test fun `existing atlas sources keep their order and aliases precede the reviewed cutout copy source`() {
        fixture()
        val type = "example:modporter_cutout_copies"
        val atlas = put(Neo2612CutoutAtlas.ATLAS, """{"credit":"source","sources":[{"type":"minecraft:filter","pattern":{"path":"unused"}},{"type":"$type"}]}""")
        val cutout = Neo2612CutoutAtlas().also { it.request(temp, type) }
        val output = Json.parseToJsonElement(plan(cutout).getValue(atlas)).jsonObject
        assertEquals(JsonPrimitive("source"), output["credit"])
        assertEquals(listOf("minecraft:filter","minecraft:single",type), output.getValue("sources").jsonArray.map { it.jsonObject.getValue("type").jsonPrimitive.content })
    }
    @Test fun `unknown atlas effects and authored alias collisions refuse before emitting any partial rewrite`() {
        fixture()
        put(Neo2612CutoutAtlas.ATLAS, """{"sources":[{"type":"other:unknown"}]}""")
        assertFailsWith<IllegalArgumentException> { plan() }
        put(Neo2612CutoutAtlas.ATLAS, """{"sources":[{"type":"minecraft:single","resource":"example:block/x","sprite":"example:block/modporter_legacy_atlas/example/item/food"}]}""")
        assertFailsWith<IllegalArgumentException> { plan() }
        assertTrue(base.readText().contains("example:item/food"))
    }
    @Test fun `custom geometry and regenerated model slots need explicit transport rather than an unstable alias edit`() {
        fixture()
        base.writeText(base.readText().replace("\"textures\"", "\"loader\":\"example:custom\",\"textures\""))
        assertFailsWith<IllegalArgumentException> { plan() }
        fixture()
        val generated = temp.resolve("src/generated/resources")
        val target = generated.resolve(root.relativize(base)); target.parent.createDirectories(); java.nio.file.Files.move(base, target)
        assertFailsWith<IllegalArgumentException> { plan(extra = listOf(generated)) }
    }
    @Test fun `mixed atlas cuboid item models rewrite item faces while leaving single atlas items untouched`() {
        temp.resolve("gradle.properties").writeText("mod_id=example\n")
        put("assets/example/models/item/gadget/item.json", """
            {"parent":"block/block","textures":{"casing":"example:block/casing","grip":"example:item/grip"},
             "elements":[{"from":[0,0,0],"to":[16,16,16],"faces":{"north":{"texture":"#casing"},"south":{"texture":"#grip"}}}]}
        """.trimIndent())
        put("assets/example/models/item/sword_trim.json", """{"parent":"item/generated","textures":{"layer0":"example:item/sword","layer1":"trims/items/chestplate_trim"}}""")
        val png = root.resolve("assets/example/textures/item/grip.png"); png.parent.createDirectories(); png.writeBytes(byteArrayOf(1, 2, 3))
        val swordPng = root.resolve("assets/example/textures/item/sword.png"); swordPng.writeBytes(byteArrayOf(4, 5, 6))
        val changes = plan()
        val gadget = root.resolve("assets/example/models/item/gadget/item.json")
        val trim = root.resolve("assets/example/models/item/sword_trim.json")
        assertTrue(gadget in changes)
        assertFalse(trim in changes)
        val after = Json.parseToJsonElement(changes.getValue(gadget)).jsonObject
        val alias = "example:block/modporter_legacy_atlas/example/item/grip"
        assertEquals(JsonPrimitive(alias), after.getValue("textures").jsonObject["grip"])
        val atlas = Json.parseToJsonElement(changes.getValue(root.resolve(Neo2612CutoutAtlas.ATLAS))).jsonObject
        assertEquals(Json.parseToJsonElement("""[{"type":"minecraft:single","resource":"example:item/grip","sprite":"$alias"}]"""), atlas["sources"])
        for ((p, text) in changes) { p.parent.createDirectories(); p.writeText(text) }
        assertTrue(plan().isEmpty())
    }
    @Test fun `standalone partial models stitch generated model item sprites and register baker mixin idempotently`() {
        temp.resolve("gradle.properties").writeText("mod_id=example\n")
        val java = temp.resolve("src/main/java/example/AllPartials.java")
        java.parent.createDirectories()
        java.writeText("package example; public class AllPartials { PartialModel BOX; }")
        val generated = temp.resolve("src/generated/resources")
        val pkgModel = generated.resolve("assets/example/models/item/package/box.json")
        pkgModel.parent.createDirectories()
        pkgModel.writeText("""{"textures":{"0":"example:item/package_box"}}""")
        val png = root.resolve("assets/example/textures/item/package_box.png"); png.parent.createDirectories(); png.writeBytes(byteArrayOf(7, 8, 9))
        assertTrue(Neo2612BlockModelAtlases.hasStandaloneUsers(temp))
        val standalone = Neo2612BlockModelAtlases.standaloneItemAliases(temp, listOf(root, generated))
        val alias = "example:block/modporter_legacy_atlas/example/item/package_box"
        assertEquals(mapOf("example:item/package_box" to alias), standalone)
        val updates = linkedMapOf<Path, String>()
        Neo2612BlockModelAtlases.migrate(temp, listOf(root, generated), { updates[it] ?: it.readText() }, { it in updates || it.isRegularFile() }, null, standalone) { p, text -> updates[p] = text }
        val atlasFile = root.resolve(Neo2612CutoutAtlas.ATLAS)
        assertEquals(setOf(atlasFile), updates.keys)
        atlasFile.parent.createDirectories(); atlasFile.writeText(updates.getValue(atlasFile))
        val mixins = Neo2612GeneratedMixins()
        Neo2612BlockModelAtlases.registerStandaloneMixinIfNeeded(temp, mixins)
        val registered = mixins.registered(temp).single()
        assertEquals("LegacyStandaloneBlockAtlasMixin", registered.name)
        val renderedMixin = registered.source.replace("@PACKAGE@", "com.modporter.generated.example.v2612.mixin")
        assertTrue(renderedMixin.contains(""""example:item/package_box", "$alias""""))
        assertEquals(2, Regex("""@Redirect\(""").findAll(renderedMixin).count())
        assertTrue(renderedMixin.contains("getTopGeometry().bake("))
        assertTrue(renderedMixin.contains("ResolvedModel.resolveParticleMaterial("))
        assertTrue(renderedMixin.contains("key.compute(this)"))
        val parsed = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)).parse(renderedMixin)
        assertTrue(parsed.isSuccessful, parsed.problems.joinToString("\n"))
        val rerunUpdates = linkedMapOf<Path, String>()
        val rerunStandalone = Neo2612BlockModelAtlases.standaloneItemAliases(temp, listOf(root, generated))
        assertEquals(standalone, rerunStandalone)
        Neo2612BlockModelAtlases.migrate(temp, listOf(root, generated), { rerunUpdates[it] ?: it.readText() }, { it in rerunUpdates || it.isRegularFile() }, null, rerunStandalone) { p, text -> rerunUpdates[p] = text }
        assertTrue(rerunUpdates.isEmpty())
    }
    @Test fun `mixed atlas checked-in item models use their aliases without datagen`() {
        temp.resolve("gradle.properties").writeText("mod_id=example\n")
        val generated = temp.resolve("src/generated/resources")
        val flask = generated.resolve("assets/example/models/item/flask.json")
        flask.parent.createDirectories()
        flask.writeText("""{"parent":"minecraft:item/generated","textures":{"layer0":"example:block/blank","layer1":"example:item/flask_overlay"}}""")
        val png = root.resolve("assets/example/textures/item/flask_overlay.png")
        png.parent.createDirectories(); png.writeBytes(byteArrayOf(1, 2, 3))
        val updates = plan(extra = listOf(generated))
        val atlasFile = root.resolve(Neo2612CutoutAtlas.ATLAS)
        assertEquals(setOf(atlasFile, flask), updates.keys)
        val alias = "example:block/modporter_legacy_atlas/example/item/flask_overlay"
        val textures = Json.parseToJsonElement(updates.getValue(flask)).jsonObject.getValue("textures").jsonObject
        assertEquals(JsonPrimitive("example:block/blank"), textures["layer0"])
        assertEquals(JsonPrimitive(alias), textures["layer1"])
        val atlas = Json.parseToJsonElement(updates.getValue(atlasFile)).jsonObject
        assertEquals(Json.parseToJsonElement("""[{"type":"minecraft:single","resource":"example:item/flask_overlay","sprite":"$alias"}]"""), atlas["sources"])
    }
    @Test fun `embedded pack texture override and single-atlas item model do not break base atlas uniqueness`() {
        fixture()
        val embedded = root.resolve("resourcepacks/alt_textures").createDirectories()
        embedded.resolve("pack.mcmeta").writeText("""{"pack":{"pack_format":34,"description":"alt"}}""")
        val embeddedPng = embedded.resolve("assets/example/textures/item/food.png")
        embeddedPng.parent.createDirectories()
        val embeddedBytes = byteArrayOf(9, 8, 7, 6)
        embeddedPng.writeBytes(embeddedBytes)
        val embeddedItem = embedded.resolve("assets/example/models/item/alt_handheld.json")
        embeddedItem.parent.createDirectories()
        embeddedItem.writeText("""{"parent":"minecraft:item/handheld","textures":{"layer0":"example:item/food"}}""")

        val updates = linkedMapOf<Path, String>()
        Neo2612BlockModelAtlases.migrate(
            temp, listOf(root), { updates[it] ?: it.readText() },
            { it in updates || it.isRegularFile() }, null, emptyMap(), listOf(embedded)
        ) { p, text -> updates[p] = text }
        val alias = "example:block/modporter_legacy_atlas/example/item/food"
        val atlas = Json.parseToJsonElement(updates.getValue(root.resolve(Neo2612CutoutAtlas.ATLAS))).jsonObject
        assertEquals(Json.parseToJsonElement("""[{"type":"minecraft:single","resource":"example:item/food","sprite":"$alias"}]"""), atlas["sources"])
        assertContentEquals(embeddedBytes, embeddedPng.readBytes())

        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        val passResult = Neo2612ResourcesPass(context).apply(temp)
        assertTrue(passResult.errors.isEmpty(), passResult.errors.toString())
        assertContentEquals(embeddedBytes, embeddedPng.readBytes())
        assertTrue(root.resolve(Neo2612CutoutAtlas.ATLAS).isRegularFile())
    }
    @Test fun `embedded pack block model referencing item sprite fails closed`() {
        fixture()
        val embedded = root.resolve("resourcepacks/alt_models").createDirectories()
        embedded.resolve("pack.mcmeta").writeText("""{"pack":{"pack_format":34,"description":"alt"}}""")
        val overrideModel = embedded.resolve("assets/example/models/block/override.json")
        overrideModel.parent.createDirectories()
        overrideModel.writeText("""{"textures":{"side":"example:item/food"}}""")
        val error = assertFailsWith<IllegalArgumentException> {
            Neo2612BlockModelAtlases.migrate(
                temp, listOf(root), { it.readText() }, { it.isRegularFile() }, null, emptyMap(), listOf(embedded)
            ) { _, _ -> }
        }
        assertTrue(error.message!!.contains("embedded-pack block-atlas transport is not proved"), error.message)
    }
    @Test fun `duplicate item texture across two base roots still fails closed`() {
        fixture()
        val generated = temp.resolve("src/generated/resources")
        val dupPng = generated.resolve("assets/example/textures/item/food.png")
        dupPng.parent.createDirectories()
        dupPng.writeBytes(byteArrayOf(5, 4, 3, 2))
        assertFailsWith<IllegalArgumentException> {
            plan(extra = listOf(generated))
        }
    }
}
