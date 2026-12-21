package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir

class Forge1122ClientSpriteTest {
    @TempDir lateinit var project: Path
    private val root get() = project.resolve("src/main/resources")
    private val header get() = root.resolve("pack.mcmeta")
    private val image get() = root.resolve("assets/probe/textures/items/moving.png")
    private val metadata get() = image.resolveSibling("moving.png.mcmeta")
    private val model get() = root.resolve("assets/probe/models/item/moving.json")
    private val original = """{"pack":{"description":"strip","pack_format":3}}"""
    private val updated = original.replace(":3", ":6")
    private val pass = Forge1122ProjectPackMetadataPass("closed")

    private fun clients(): Pair<Path, Path> {
        val old = System.getenv(Forge1122ProjectVariantsPass.OLD_CLIENT)
        val next = System.getenv(Forge1122ProjectVariantsPass.NEW_CLIENT)
        val abi = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        assumeTrue(listOf(old, next, abi).all { !it.isNullOrBlank() })
        return StockClientArchives(abi, old, next).verify()
    }

    private fun read(jar: ZipFile, entry: String) = jar.getInputStream(jar.getEntry("assets/minecraft/textures/$entry"))
        .use { it.readBytes() }

    @Test fun publishedRgbAndRgbaFrameBudgetIsNotCompressedSize() {
        val (old, target) = clients()
        for ((client, folder) in listOf(old to "blocks", target to "block")) {
            ZipFile(client.toFile()).use { jar ->
                for ((name, budget) in mapOf("sea_lantern" to 65 * 80, "water_still" to 65 * 512, "lava_flow" to 97 * 512)) {
                    val id = "$folder/$name.png"
                    val image = read(jar, id)
                    val metadata = read(jar, "$id.mcmeta")
                    assertEquals(budget, ClientSprite.verify(image, metadata, budget))
                    assertThrows<IllegalArgumentException> { ClientSprite.verify(image, metadata, budget - 1) }
                    assertThrows<IllegalArgumentException> { ClientSprite.verify(image, null, budget) }
                }
            }
        }
    }

    @Test fun invalidDurationsExtraFramesAndCustomMetadataStayHeld() {
        val (old, _) = clients()
        ZipFile(old.toFile()).use { jar ->
            val image = read(jar, "blocks/sea_lantern.png")
            val bad = listOf("0", "-1", "1e1", "1.0", "2147483647", "null", "true", "\"3\"",
                "2,\"frametime\":2", "1,\"frames\":[0]", "2,\"interpolate\":true",
                "2,\"height\":16", "2,\"width\":16", "1},\"custom\":{")
            for (duration in bad) {
                val metadata = """{"animation":{"frametime":$duration}}""".encodeToByteArray()
                assertThrows<RuntimeException> { ClientSprite.verify(image, metadata, 1 shl 20) }
            }
            val valid = read(jar, "blocks/sea_lantern.png.mcmeta")
            val corrupt = image.clone().apply { this[30] = (this[30].toInt() xor 1).toByte() }
            assertThrows<RuntimeException> { ClientSprite.verify(corrupt, valid, 1 shl 20) }
            assertThrows<RuntimeException> { ClientSprite.verify(image + byteArrayOf(0), valid, 1 shl 20) }
            assertThrows<RuntimeException> { ClientSprite.verify(read(jar, "items/cake.png"), valid, 1 shl 20) }
        }
    }

    private fun fixture() {
        val (old, _) = clients()
        Files.createDirectories(image.parent)
        Files.createDirectories(model.parent)
        Files.writeString(header, original)
        Files.writeString(model, """{"parent":"item/generated","textures":{"layer0":"probe:items/moving"}}""")
        ZipFile(old.toFile()).use { jar ->
            Files.write(image, read(jar, "blocks/sea_lantern.png"))
            Files.write(metadata, read(jar, "blocks/sea_lantern.png.mcmeta"))
        }
    }

    @Test fun keepEveryByteOfThePairAndRejectLooseMetadata() {
        fixture()
        val png = Files.readAllBytes(image)
        val meta = Files.readAllBytes(metadata)
        val loose = metadata.resolveSibling("loose.png.mcmeta")
        Files.write(loose, meta)
        assertTrue(pass.apply(project).refusals.isNotEmpty())
        assertEquals(original, Files.readString(header))
        Files.delete(loose)
        val result = pass.apply(project)
        assertEquals(1, result.changes.size, result.toString())
        assertEquals(updated, Files.readString(header))
        assertArrayEquals(png, Files.readAllBytes(image))
        assertArrayEquals(meta, Files.readAllBytes(metadata))
    }

    private class Late(private val action: () -> Unit) : Forge1122ProjectResourcesPass() {
        override val order = 113
        override val name = "Animation owner change"
        override val scopes = listOf(Scope("test.animation") {
            Plan(emptyList(), null, { installed, _ -> if (installed) action() }, { it() })
        })
    }

    private fun drift(action: () -> Unit) {
        fixture()
        var observed = false
        val late = Late {
            assertEquals(updated, Files.readString(header))
            action()
            observed = true
        }
        val result = Forge1122ProjectResourcesPass.combine(listOf(pass, late)).apply(project)
        assertTrue(observed && result.refusals.isNotEmpty() && result.changes.isEmpty())
        assertEquals(original, Files.readString(header))
    }

    @Test fun anExternalRetimeUnwindsTheHeaderButRetainsTheEdit() {
        val later = """{"animation":{"frametime":7}}"""
        drift { Files.writeString(metadata, later) }
        assertEquals(later, Files.readString(metadata))
    }

    @Test fun aLostSidecarUnwindsTheHeaderWithoutInventingAReplacement() {
        drift { Files.delete(metadata) }
        assertFalse(Files.exists(metadata))
    }
}
