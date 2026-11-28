package com.modporter.rules

import com.modporter.rules.neoforge1211to2612.Neo2612BlockModelAtlases
import com.modporter.rules.neoforge1211to2612.Neo2612CutoutAtlas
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
}
