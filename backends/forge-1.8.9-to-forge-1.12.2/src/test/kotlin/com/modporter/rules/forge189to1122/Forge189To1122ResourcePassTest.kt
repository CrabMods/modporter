package com.modporter.rules.forge189to1122

import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Forge189To1122ResourcePassTest {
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
}
