package com.modporter.routes

import com.modporter.rules.legacy.Forge1710To189WindmillClientAssets as Assets
import com.modporter.rules.legacy.Forge1710To189WindmillRenderer as Renderer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class Forge1710To189WindmillClientAssetsTest {
    @Test fun allTierAndMaterialVariantsPointToRealModelsAndOriginalTextureNames() {
        val files = Assets.json().mapValues { Json.parseToJsonElement(it.value).jsonObject }
        assertEquals(24, files.size)
        val wind = files.getValue("blockstates/rf_windmill.json").getValue("variants").jsonObject
        assertEquals((0..3).map { "tier=$it" }.toSet(), wind.keys)
        val rotor = files.getValue("blockstates/rf_rotor.json").getValue("variants").jsonObject
        assertEquals(7, rotor.size)
        for ((name, json) in files) {
            json["variants"]?.jsonObject?.values.orEmpty().forEach {
                val model = it.jsonObject.getValue("model").jsonPrimitive.content.substringAfter(':')
                assertTrue("models/block/$model.json" in files, name)
            }
            json["textures"]?.jsonObject?.values.orEmpty().forEach {
                val texture = it.jsonPrimitive.content.substringAfter(':') + ".png"
                assertTrue(texture in Assets.texturePaths, name)
            }
        }
    }

    @Test fun rotorSpritesUseTheBuiltinForge189ItemModelParent() {
        val rotorModels = Assets.json().filterKeys { it.startsWith("models/item/rf_rotor_") }
        assertEquals(7, rotorModels.size)
        for ((path, content) in rotorModels) {
            val model = Json.parseToJsonElement(content).jsonObject
            assertEquals("builtin/generated", model.getValue("parent").jsonPrimitive.content, path)
        }
    }

    @Test fun unknownMeshAndWrongCallbackShapesFailClosed() {
        assertFailsWith<IllegalArgumentException> { Renderer.vertices("v 0 0 0\n".toByteArray()) }
        assertFailsWith<IllegalArgumentException> {
            Assets.rewrite("proxy/CommonProxy", "package rf; class CommonProxy {}")
        }
    }

    @Test fun usesForge189GameRegistryIdentifierForTheRegisteredRotorItem() {
        val src = """
            package rf;
            public class ClientProxy extends CommonProxy {

                public void registerTileEntities() {}
            }
        """.trimIndent()
        val next = Assets.rewrite("proxy/ClientProxy", src)
        assertTrue("GameRegistry.findUniqueIdentifierFor(part)" in next)
        assertTrue("id.name.toLowerCase(java.util.Locale.ROOT)" in next)
        assertTrue("getResourcePath()" !in next)
        assertEquals(next, Assets.rewrite("proxy/ClientProxy", next))
    }

    @Test fun mapsTheExactOldPacketCallOnce() {
        val src = "package rf; class Tile { void read(Packet pPacket) { consume(pPacket.func_148857_g()); } }"
        val next = Assets.rewrite("tileentities/TileEntityRotorBlock", src)
        assertTrue("consume(pPacket.getNbtCompound())" in next)
        assertEquals(next, Assets.rewrite("tileentities/TileEntityRotorBlock", next))
    }
}
