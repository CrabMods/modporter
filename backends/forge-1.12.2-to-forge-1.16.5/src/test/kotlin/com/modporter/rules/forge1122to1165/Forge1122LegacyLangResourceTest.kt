package com.modporter.rules.forge1122to1165

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122LegacyLangResourceTest {
    @Test fun rawValuesAndStockLineSemantics() {
        val input = "# comment\r\nletters=  x=y §😀  \rmixed=%06X %3$.2f\nrepeat=before\rrepeat=after\nempty=\nmalformed"
        val actual = Json.parseToJsonElement(Forge1122LegacyLangResourceStage.parse(input.toByteArray())).jsonObject
        assertEquals(4, actual.size)
        assertEquals("  x=y §😀  ", actual["letters"]!!.jsonPrimitive.content)
        assertEquals("%06X %3$.2f", actual["mixed"]!!.jsonPrimitive.content)
        assertEquals("after", actual["repeat"]!!.jsonPrimitive.content)
        assertEquals("", actual["empty"]!!.jsonPrimitive.content)
    }

    @Test fun refusesEnhancedPropertiesBomAndMalformedBytes() {
        assertThrows(IllegalArgumentException::class.java) {
            Forge1122LegacyLangResourceStage.parse("x=before\n#   PARSE_ESCAPES \ny=after".toByteArray())
        }
        assertThrows(IllegalArgumentException::class.java) {
            Forge1122LegacyLangResourceStage.parse("\uFEFFname=value".toByteArray())
        }
        assertThrows(java.nio.charset.CharacterCodingException::class.java) {
            Forge1122LegacyLangResourceStage.parse(byteArrayOf(0xc3.toByte(),0x28))
        }
    }

    @Test fun scopedStagingDoesNotOverwriteOrFollowLinks(@TempDir temp: Path) {
        val source = Files.createDirectory(temp.resolve("source"))
        val dir = Files.createDirectories(source.resolve("src/main/resources/assets/example/lang"))
        val input = dir.resolve("en_us.lang")
        val bytes = "x=last\n".toByteArray()
        Files.write(input,bytes)
        val out = temp.resolve("out")
        val stage = Forge1122LegacyLangResourceStage(input,out)
        assertEquals(1, stage.analyze(source).changeCount)
        assertFalse(Files.exists(out))
        assertEquals(1, stage.apply(source).changeCount)
        assertArrayEquals(bytes, Files.readAllBytes(input))
        assertEquals("{\"x\":\"last\"}\n", Files.readString(out.resolve("src/main/resources/assets/example/lang/en_us.json")))
        val existing = dir.resolve("en_us.json")
        Files.writeString(existing, "{\"x\":\"existing\"}")
        val second = temp.resolve("second")
        assertEquals(1, Forge1122LegacyLangResourceStage(input,second).apply(source).refusals.size)
        assertFalse(Files.exists(second))
        assertEquals("{\"x\":\"existing\"}", Files.readString(existing))
        val link = try {
            Files.createSymbolicLink(dir.resolve("es_es.lang"),input)
        } catch (e: Exception) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "Symbolic-link creation unavailable: ${e.message}")
            return
        }
        assertEquals(1, Forge1122LegacyLangResourceStage(link,second).apply(source).refusals.size)
        assertFalse(Files.exists(second))
    }
}
