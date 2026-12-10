package com.modporter.rules.backport

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1192MetadataTest {
    @TempDir lateinit var project: Path
    private val resources get() = project.resolve("src/main/resources")
    private val toml get() = resources.resolve("META-INF/mods.toml")
    private val pack get() = resources.resolve("pack.mcmeta")
    private val oldToml = """
        modLoader = "javafml"
        loaderVersion = "[46,)"
        license = "MIT License"
        [[mods]]
        modId = "example"
        description = '''
        [[dependencies.example]]
        modId = "minecraft"
        versionRange = "[1.20, 1.21)"
        '''
        [[dependencies.example]]
        modId = "forge"
        versionRange = "[46,)"
        [[dependencies.example]]
        modId = "minecraft"
        versionRange = "[1.20, 1.21)"
        [[dependencies.example]]
        modId = "jei"
        versionRange = "[15,)"
    """.trimIndent().replace("\n", "\r\n")
    private val oldPack = """{"pack":{"description":{"text":"Actual bundle"},"pack_format":15}}"""

    private fun input(packText: String = oldPack, tomlText: String = oldToml) {
        toml.parent.createDirectories()
        toml.writeText(tomlText)
        pack.writeText(packText)
    }

    @Test fun `backports only owning native TOML declarations and distinct resource and data formats`() {
        input()
        val dry = Forge1192Metadata.analyze(project)
        assertTrue(dry.errors.isEmpty(), dry.errors.toString())
        assertEquals(4, dry.changes.size)
        assertEquals(oldToml, toml.readText())
        assertEquals(oldPack, pack.readText())
        assertEquals(dry, Forge1192Metadata.apply(project))
        val replaced = oldToml.replace("[46,)", "[43,)")
        val last = replaced.lastIndexOf("[1.20, 1.21)")
        val expected = replaced.replaceRange(last, last + "[1.20, 1.21)".length, "[1.19.2]")
        assertEquals(expected, toml.readText())
        val result = Json.parseToJsonElement(pack.readText()).jsonObject.getValue("pack").jsonObject
        assertEquals(9, result.getValue("pack_format").jsonPrimitive.int)
        assertEquals(9, result.getValue("forge:resource_pack_format").jsonPrimitive.int)
        assertEquals(10, result.getValue("forge:data_pack_format").jsonPrimitive.int)
        assertEquals("Actual bundle", result.getValue("description").jsonObject.getValue("text").jsonPrimitive.content)
        val second = Forge1192Metadata.apply(project)
        assertTrue(second.errors.isEmpty() && second.changes.isEmpty(), second.toString())
    }

    @Test fun `rejects unsupported mixed or duplicate declarations without writing either file`() {
        val bad = listOf(oldPack.replace("15", "12"), oldPack.replace("15", "15,\"pack_format\":15"),
            oldPack.replace("15", "15,\"supported_formats\":[15,18]"))
        for (invalid in bad) {
            input(invalid)
            val result = Forge1192Metadata.apply(project)
            assertTrue(result.errors.isNotEmpty() && result.changes.isEmpty(), result.toString())
            assertEquals(oldToml, toml.readText())
            assertEquals(invalid, pack.readText())
        }
    }
}
