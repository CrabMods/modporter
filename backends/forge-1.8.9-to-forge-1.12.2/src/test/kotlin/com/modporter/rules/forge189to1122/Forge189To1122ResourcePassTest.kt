package com.modporter.rules.forge189to1122

import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Forge189To1122ResourcePassTest {
    @Test
    fun `emits the builtin entity item parent only for unambiguous inventory declarations`() {
        val dir = createTempDirectory("fg189-entity")
        try {
            val assets = dir.resolve("src/main/resources/assets/example")
            val states = Files.createDirectories(assets.resolve("blockstates"))
            val items = Files.createDirectories(assets.resolve("models/item"))
            val state = """{"forge_marker":1,"variants":{"inventory":[{"model":"builtin/entity"}]}}"""
            Files.writeString(states.resolve("DisplayCase.json"), state)
            Files.writeString(states.resolve("existing.json"), state)
            Files.writeString(states.resolve("custom.json"), state.replace("""{"model":""", """{"y":90,"model":"""))
            val existing = """{"parent":"item/generated"}"""
            Files.writeString(items.resolve("existing.json"), existing)
            val pass = Forge189To1122ResourcePass()
            val created = items.resolve("displaycase.json")
            pass.analyze(dir)
            assertFalse(Files.exists(created))
            assertTrue(pass.apply(dir).errors.isEmpty())
            assertTrue(Files.readString(created).trim() == """{"parent":"builtin/entity"}""")
            assertTrue(Files.readString(items.resolve("existing.json")) == existing)
            assertFalse(Files.exists(items.resolve("custom.json")))
            assertTrue(pass.apply(dir).errors.isEmpty())
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `lowercases asset paths, updates mcmod and pack_format, and relocates AT classes`() {
        val dir = createTempDirectory("fg189-res")
        try {
            val res = dir.resolve("src/main/resources")
            Files.createDirectories(res.resolve("assets/example/lang"))
            Files.createDirectories(res.resolve("assets/example/models/item"))
            Files.createDirectories(res.resolve("META-INF"))
            Files.writeString(res.resolve("assets/example/lang/en_US.lang"), "item.test.name=Test\n")
            Files.writeString(res.resolve("assets/example/models/item/TestItem.json"),
                """{"textures":{"layer0":"example:items/TestItem"}}""")
            Files.writeString(res.resolve("assets/example/sounds.json"),
                """{"entity.foo.hit":{"category":"neutral","sounds":["entity/Foo/Bar1","minecraft:dig/wood1",{"name":"entity/Foo/Obj1","stream":true}]}}""")
            Files.writeString(res.resolve("mcmod.info"), """[{"modid":"example","mcversion":"1.8.9"}]""")
            Files.writeString(res.resolve("pack.mcmeta"), """{"pack":{"pack_format":1,"description":"test"}}""")
            Files.writeString(res.resolve("META-INF/example_at.cfg"), "public net.minecraft.util.BlockPos field_12345_a\n")
            Files.writeString(res.resolve("legacy_top_at.cfg"),
                "public net.minecraft.client.resources.model.ModelBakery func_177578_a(Lnet/minecraft/client/renderer/block/model/ModelBlock;Lnet/minecraft/client/resources/model/ModelRotation;Z)Lnet/minecraft/client/resources/model/IBakedModel; # bakeModel\n")

            val result = Forge189To1122ResourcePass().apply(dir)
            assertTrue(result.errors.isEmpty(), result.errors.toString())
            assertTrue(Files.isRegularFile(res.resolve("assets/example/lang/en_us.lang")))
            assertTrue(Files.isRegularFile(res.resolve("assets/example/models/item/testitem.json")))
            assertTrue("example:items/testitem" in Files.readString(res.resolve("assets/example/models/item/testitem.json")))
            val soundsJson = Files.readString(res.resolve("assets/example/sounds.json"))
            assertTrue("\"example:entity/foo/bar1\"" in soundsJson, soundsJson)
            assertTrue("\"minecraft:dig/wood1\"" in soundsJson, soundsJson)
            assertTrue("\"example:entity/foo/obj1\"" in soundsJson, soundsJson)
            assertTrue("\"category\":\"neutral\"" in soundsJson, soundsJson)
            assertTrue("\"entity.foo.hit\"" in soundsJson, soundsJson)
            assertTrue("\"mcversion\":\"1.12.2\"" in Files.readString(res.resolve("mcmod.info")))
            assertTrue("\"pack_format\":3" in Files.readString(res.resolve("pack.mcmeta")))
            assertTrue("net.minecraft.util.math.BlockPos" in Files.readString(res.resolve("META-INF/example_at.cfg")))
            val topAt = Files.readString(res.resolve("legacy_top_at.cfg"))
            assertTrue("net.minecraft.client.renderer.block.model.ModelBakery" in topAt, topAt)
            assertTrue("Lnet/minecraft/client/renderer/block/model/ModelRotation;" in topAt, topAt)
            assertTrue("Lnet/minecraft/client/renderer/block/model/IBakedModel;" in topAt, topAt)
            assertFalse("en_US.lang" in res.resolve("assets/example/lang").toFile().list()!!.toList())
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `synthesizes pack_format 3 when absent, lowercases nested mixed-case dirs, lowercases mcmod modid, and sanitizes blockstate keys`() {
        val dir = createTempDirectory("fg189-res-stage6")
        try {
            val res = dir.resolve("src/main/resources")
            Files.createDirectories(res.resolve("assets/MyMod/blockstates"))
            Files.createDirectories(res.resolve("assets/MyMod/textures/Blocks/MySubDir"))
            Files.writeString(
                res.resolve("dependencies.info"),
                """{"repo":"https://example.invalid/","file":"DepLib-1.8.9-1.0.0.jar","class":"dep.Lib"}"""
            )
            Files.writeString(
                res.resolve("assets/MyMod/blockstates/TestPump.json"),
                """{"forge_marker":1,"variants":{"tier":{"tier-0":{"textures":{"all":"MyMod:Model/Pump_Low"}}}}}"""
            )
            Files.write(res.resolve("assets/MyMod/textures/Blocks/MySubDir/SampleTex.png"), byteArrayOf(1, 2, 3))
            Files.writeString(res.resolve("mcmod.info"), """[{"modid":"MyMod","mcversion":"1.8.9"}]""")

            val result = Forge189To1122ResourcePass().apply(dir)
            assertTrue(result.errors.isEmpty(), result.errors.toString())
            assertFalse(Files.exists(res.resolve("dependencies.info")), "Expected 1.8.x dependencies.info to be removed")

            val mcmeta = res.resolve("pack.mcmeta")
            assertTrue(Files.isRegularFile(mcmeta), "Expected synthesized pack.mcmeta")
            assertTrue("\"pack_format\": 3" in Files.readString(mcmeta), Files.readString(mcmeta))

            val mcmod = Files.readString(res.resolve("mcmod.info"))
            assertTrue("\"modid\":\"mymod\"" in mcmod, mcmod)
            assertTrue("\"mcversion\":\"1.12.2\"" in mcmod, mcmod)

            val bs = res.resolve("assets/mymod/blockstates/testpump.json")
            assertTrue(Files.isRegularFile(bs))
            val bsReal = bs.toRealPath().toString().replace('\\', '/')
            assertTrue(bsReal.endsWith("/assets/mymod/blockstates/testpump.json"), bsReal)
            val bsText = Files.readString(bs)
            assertTrue("\"tier_0\"" in bsText, bsText)
            assertFalse("\"tier-0\"" in bsText, bsText)
            assertTrue("\"mymod:model/pump_low\"" in bsText, bsText)

            val tex = res.resolve("assets/mymod/textures/blocks/mysubdir/sampletex.png")
            assertTrue(Files.isRegularFile(tex))
            val texReal = tex.toRealPath().toString().replace('\\', '/')
            assertTrue(texReal.endsWith("/assets/mymod/textures/blocks/mysubdir/sampletex.png"), texReal)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `normalizes lenient JSON syntax and rewrites 1_8_9 vanilla parent models`() {
        val dir = createTempDirectory("fg189-res-strict-json")
        try {
            val res = dir.resolve("src/main/resources")
            Files.createDirectories(res.resolve("assets/example/models/block"))
            Files.createDirectories(res.resolve("assets/example/models/item"))
            Files.writeString(
                res.resolve("assets/example/models/block/ear.json"),
                """
                {
                  // opl model creator header
                  ambientocclusion: false,
                  "note": "keep // inside down string",
                  "scale": 1.0e-5,
                  "flag": true,
                  "extra": null,
                  "elements": [
                    {
                      "from": [0, 0, 0],
                      "to": [16, 16, 16],
                      "faces": {
                        "down": { "texture": "#top", "cullface": down }, /* trailing comment */
                      }
                    },
                  ]
                }
                """.trimIndent()
            )
            Files.writeString(
                res.resolve("assets/example/models/block/plant_a.json"),
                """{"parent":"block/tallgrass","textures":{"cross":"example:blocks/PlantA"}}"""
            )
            Files.writeString(
                res.resolve("assets/example/models/item/plant_b.json"),
                """{"parent":"minecraft:block/tallgrass","textures":{"layer0":"example:items/PlantB"}}"""
            )

            val result = Forge189To1122ResourcePass().apply(dir)
            assertTrue(result.errors.isEmpty(), result.errors.toString())

            val ear = Files.readString(res.resolve("assets/example/models/block/ear.json"))
            assertTrue("\"ambientocclusion\": false" in ear, ear)
            assertTrue("\"cullface\": \"down\"" in ear, ear)
            assertTrue("\"note\": \"keep // inside down string\"" in ear, ear)
            assertTrue("\"scale\": 1.0e-5" in ear, ear)
            assertTrue("\"flag\": true" in ear, ear)
            assertTrue("\"extra\": null" in ear, ear)
            assertFalse("opl model creator" in ear, ear)
            assertFalse("trailing comment" in ear, ear)
            assertFalse(Regex(""",\s*[}\]]""").containsMatchIn(ear), ear)

            val plantA = Files.readString(res.resolve("assets/example/models/block/plant_a.json"))
            assertTrue("\"parent\":\"block/tall_grass\"" in plantA, plantA)
            assertTrue("\"example:blocks/planta\"" in plantA, plantA)

            val plantB = Files.readString(res.resolve("assets/example/models/item/plant_b.json"))
            assertTrue("\"parent\":\"minecraft:block/tall_grass\"" in plantB, plantB)
            assertTrue("\"example:items/plantb\"" in plantB, plantB)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
