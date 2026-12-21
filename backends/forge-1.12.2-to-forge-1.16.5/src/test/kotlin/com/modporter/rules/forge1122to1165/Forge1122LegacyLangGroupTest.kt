package com.modporter.rules.forge1122to1165

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122LegacyLangGroupTest {
    @TempDir lateinit var temp: Path
    private val source get() = temp.resolve("source")
    private val lang get() = Files.createDirectories(source.resolve("src/main/resources/assets/demo/lang"))
    private val output get() = temp.resolve("staged")
    private val anchor get() = lang.resolve("en_us.lang")
    private fun stage() = Forge1122LegacyLangResourceStage(anchor, output, group = true)

    @Test fun closedGroupHasOneMatchAndOneChangePerLocale() {
        Files.writeString(anchor, "raw= %2" + "$" + "04d\nempty=\nkey=old\nkey=last\n")
        val second = Files.writeString(lang.resolve("ja_jp.lang"), "x=first\n# PARSE_ESCAPES \n" +
            "k\\:a\\ b=\\u96ea\\n\\uD83D\\uDE03\nx:next\\\n  line\nnoValue\n")
        val backup = Files.readAllBytes(second)
        val other = Files.createDirectories(source.resolve("src/main/resources/assets/other/lang"))
        Files.writeString(other.resolve("en_us.lang"), "foreign=notSelected\n")
        val preview = stage().analyze(source)
        assertEquals(2, preview.changeCount)
        assertEquals(listOf(Forge1122LegacyLangResourceStage.GROUP_RULE), preview.acceptedMatches)
        assertFalse(Files.exists(output))
        val result = stage().apply(source)
        assertEquals(preview, result)
        assertEquals(listOf("en_us.json", "ja_jp.json"), result.changes.map { it.file.fileName.toString() })
        val en = Json.parseToJsonElement(Files.readString(result.changes[0].file)).jsonObject
        val ja = Json.parseToJsonElement(Files.readString(result.changes[1].file)).jsonObject
        assertEquals(" %2" + "$" + "04d", en["raw"]!!.jsonPrimitive.content)
        assertEquals("last", en["key"]!!.jsonPrimitive.content)
        assertEquals("", en["empty"]!!.jsonPrimitive.content)
        assertEquals("雪\n😃", ja["k:a b"]!!.jsonPrimitive.content)
        assertEquals("nextline", ja["x"]!!.jsonPrimitive.content)
        assertEquals("", ja["noValue"]!!.jsonPrimitive.content)
        assertArrayEquals(backup, Files.readAllBytes(second))
        assertFalse(Files.exists(output.resolve(source.relativize(other))))
    }

    @Test fun numericConversionIsRefusedAfterPropertyDecoding() {
        Files.writeString(anchor, "safe=first\n")
        val sibling = lang.resolve("zz.lang")
        for (value in listOf("%d", "%1" + "$" + "04d", "%.3f", "\\u0025d", "a%\\\n  03f", "%%d")) {
            Files.writeString(sibling, "key=" + value + "\n#PARSE_ESCAPES\n")
            val result = stage().apply(source)
            assertTrue(result.refusals.single().reason.contains("numeric format"), value)
            assertTrue(result.acceptedMatches.isEmpty())
            assertEquals(0, result.changeCount)
            assertFalse(Files.exists(output))
        }
        Files.writeString(sibling, "#PARSE_ESCAPES\nkey=%08X %s\n")
        assertEquals(2, stage().apply(source).changeCount)
    }

    @Test fun malformedPropertiesAndSurrogateLossRefuseTheWholeGroup() {
        Files.writeString(anchor, "safe=first\n")
        for (raw in listOf("\\u00GG", "\\uD800", "\\uDC00", "\\u0000", "bad\\uDFFF=key")) {
            Files.writeString(lang.resolve("zz.lang"), "#PARSE_ESCAPES\n" + raw + "=test\n")
            assertEquals(1, stage().apply(source).refusals.size, raw)
            assertFalse(Files.exists(output))
        }
        Files.write(lang.resolve("zz.lang"), byteArrayOf(0xc3.toByte(), 0x28))
        assertEquals(1, stage().apply(source).refusals.size)
        assertFalse(Files.exists(output))
    }

    @Test fun changedMemberOrInventoryCannotInstallAStalePlan() {
        Files.writeString(anchor, "a=one\n")
        val sibling = Files.writeString(lang.resolve("zh_cn.lang"), "b=two\n")
        val changed = stage().prepare(source)
        Files.writeString(sibling, "b=six\n")
        assertThrows(IllegalArgumentException::class.java) { changed.install() }
        assertFalse(Files.exists(output))
        val added = stage().prepare(source)
        Files.writeString(lang.resolve("ko_kr.lang"), "c=three\n")
        assertThrows(IllegalArgumentException::class.java) { added.install() }
        assertFalse(Files.exists(output))
        val claimed = stage().prepare(source)
        Files.createDirectory(output)
        val marker = Files.writeString(output.resolve("mine"), "retain")
        assertThrows(java.nio.file.FileAlreadyExistsException::class.java) { claimed.install() }
        assertEquals("retain", Files.readString(marker))
        assertEquals(1L, Files.list(output).use { it.count() })
    }

    @Test fun rejectsUnknownConflictingOrLinkedSiblingsBeforeAnyWrite() {
        Files.writeString(anchor, "a=one\n")
        for (name in listOf("en_us.json", "ZH_CN.lang", "ja_jp.LANG", "custom.metadata")) {
            val child = Files.writeString(lang.resolve(name), "unmanaged")
            assertEquals(1, stage().apply(source).refusals.size)
            assertEquals("unmanaged", Files.readString(child))
            assertFalse(Files.exists(output))
            Files.delete(child)
        }
        val linked = try {
            Files.createSymbolicLink(lang.resolve("ja_jp.lang"), anchor)
        } catch (e: Exception) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "Symbolic-link creation unavailable: ${e.message}")
            return
        }
        assertEquals(1, stage().apply(source).refusals.size)
        assertTrue(Files.isSymbolicLink(linked))
        assertFalse(Files.exists(output))
    }

    @Test fun ambiguousJava8ContinuationNeverDropsAnAuthorKey() {
        Files.writeString(anchor, "key=first\n")
        for (body in listOf("\\\n#", "\t\\\r\n!", "  !comment\\\n\\\\\nlast", "#x\\\rnext=value")) {
            Files.writeString(lang.resolve("second.lang"), "#PARSE_ESCAPES\n" + body)
            val refusal = stage().apply(source).refusals.single()
            assertTrue(refusal.reason.contains("continuation across Java versions"))
            assertFalse(Files.exists(output))
        }
    }

    @Test fun refusesNestedSourceAndWrongResourceRole() {
        Files.writeString(anchor, "a=one\n")
        val own = source.resolve("work")
        assertEquals(1, Forge1122LegacyLangResourceStage(anchor, own, true).apply(source).refusals.size)
        assertFalse(Files.exists(own))
        val incoming = Files.writeString(source.resolve("anything.lang"), "a=one\n")
        assertEquals(1, Forge1122LegacyLangResourceStage(incoming, output, true).apply(source).refusals.size)
        assertFalse(Files.exists(output))
    }
}
