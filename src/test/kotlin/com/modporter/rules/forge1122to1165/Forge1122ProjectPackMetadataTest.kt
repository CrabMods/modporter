package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.assertThrows

class Forge1122ProjectPackMetadataTest {
    @TempDir lateinit var project: Path
    private val resources get() = project.resolve("src/main/resources")
    private val pack get() = resources.resolve("pack.mcmeta")
    private val lang get() = resources.resolve("assets/probe/lang/en_us.lang")
    private val json get() = lang.resolveSibling("en_us.json")
    private val original = "{\r\n  \"pack\":{\"_comment\":\"3 stays 3\",\"pack_format\": 3,\"description\":\"世界 3\"}}\r\n"
    private val target = original.replace(": 3,", ": 6,")
    private fun migrate(value: String) = LiteralPackMetadata.migrate(value.encodeToByteArray()).decodeToString()

    @Test fun exactOneNumericTokenAndIdempotentWithEitherFieldOrder() {
        assertEquals(target, migrate(original))
        assertEquals(target, migrate(target))
        val other = """{"pack":{"description":"literal pack_format: 3","pack_format":3}}"""
        assertEquals(other.replace(":3}", ":6}"), migrate(other))
    }

    @Test fun noDuplicateCoercionEscapesTemplatesOrOtherSections() {
        val alternatives = listOf(
            original.replace(": 3,", ": 3, \"pack_format\": 6,"),
            original.replace(": 3,", ": 3, \"description\": \"duplicate\","),
            original.replace("pack_format", "pack_\\u0066ormat"),
            original.replace("世界 3", "@name@"), original.replace("世界 3", "\$version"),
            original.replace("\"世界 3\"", "{\"text\":\"a\"}"),
            original.replace("世界 3", " "), original + "{}",
            original.replace("}}", ",}}"), original.replace("}}", "},\"language\":{}}"),
            original.replace("pack_format", "format"), original.replace("_comment", "features"),
        ) + listOf("2", "4", "7", "3.0", "3e0", "03", "\"3\"", "null", "true").map {
            original.replace(": 3,", ": $it,")
        }
        for (bad in alternatives) assertThrows<RuntimeException>(bad) { migrate(bad) }
        assertThrows<Exception> { LiteralPackMetadata.migrate(byteArrayOf(-1, 0)) }
    }

    private fun prepare() {
        assumeTrue(listOf(Forge1122StatePropertiesPass.SOURCE_ABI_ENV, Forge1122ProjectVariantsPass.OLD_CLIENT,
            Forge1122ProjectVariantsPass.NEW_CLIENT).all { !System.getenv(it).isNullOrBlank() })
        Files.createDirectories(lang.parent)
        Files.writeString(pack, original)
        Files.writeString(lang, "title=ready\n")
    }

    private class Late(val action: () -> Unit) : Forge1122ProjectResourcesPass() {
        override val order = 113
        override val name = "Late client pack change"
        override val scopes = listOf(Scope("test.pack") {
            Plan(emptyList(), null, { installed, _ -> if (installed) action() }, { it() })
        })
    }

    private fun combined(late: (() -> Unit)? = null) = Forge1122ProjectResourcesPass.combine(
        listOfNotNull(Forge1122ProjectPackMetadataPass("closed"), Forge1122ProjectLanguagesPass("closed"), late?.let(::Late)))

    @Test fun readerAndHeaderAreOneRegisteredDecisionPerRole() {
        prepare()
        val pass = combined()
        assertEquals(2, pass.analyze(project).changes.size)
        assertEquals(original, Files.readString(pack))
        assertFalse(Files.exists(json))
        val result = pass.apply(project)
        assertEquals(2, result.acceptedMatches.size, result.toString())
        assertEquals(2, result.changes.size)
        assertEquals(target, Files.readString(pack))
        assertEquals("{\"title\":\"ready\"}\n", Files.readString(json))
        assertEquals("title=ready\n", Files.readString(lang))
        val replay = pass.apply(project)
        assertTrue(replay.changes.isEmpty())
        assertEquals(2, replay.acceptedMatches.size)
    }

    @Test fun unownedOrUnknownAssetsAndWrongPinsDoNotUpdateTheHeader() {
        prepare()
        val single = Forge1122ProjectPackMetadataPass("closed")
        assertTrue(single.apply(project).refusals.isNotEmpty())
        val foreign = resources.resolve("assets/probe/sounds.json")
        Files.writeString(foreign, "{}")
        val result = combined().apply(project)
        assertEquals(2, result.refusals.size)
        assertEquals(original, Files.readString(pack))
        assertFalse(Files.exists(json))
        Files.delete(foreign)
        val wrong = Forge1122ProjectPackMetadataPass("closed", StockClientArchives(null, null, null))
        assertTrue(Forge1122ProjectResourcesPass.combine(listOf(wrong,
            Forge1122ProjectLanguagesPass("closed"))).apply(project).refusals.isNotEmpty())
        assertFalse(Files.exists(json))
        assertEquals(original, Files.readString(pack))
    }

    @Test fun aLateAdditionalResourceUnwindsBothWritersButPreservesTheNewFile() {
        prepare()
        val late = resources.resolve("extra.json")
        var reached = false
        val result = combined {
            assertEquals(target, Files.readString(pack))
            assertTrue(Files.isRegularFile(json))
            Files.writeString(late, "external")
            reached = true
        }.apply(project)
        assertTrue(reached && result.refusals.isNotEmpty() && result.changes.isEmpty())
        assertEquals(original, Files.readString(pack))
        assertEquals("external", Files.readString(late))
        assertFalse(Files.exists(json))
    }

    @Test fun aFullyLocalModelCannotAdvertiseAnAbsentOrMalformedSprite() {
        prepare()
        assumeTrue(!System.getenv(Forge1122ProjectStockTexturesPass.ART_ENV).isNullOrBlank())
        val model = resources.resolve("assets/probe/models/block/sample.json")
        Files.createDirectories(model.parent)
        Files.writeString(model, """{"parent":"block/cube_all","textures":{"all":"probe:blocks/stone"}}""")
        val sprite = resources.resolve("assets/probe/textures/blocks/stone.png")
        val pass = Forge1122ProjectResourcesPass.combine(listOf(combined(), Forge1122ProjectStockTexturesPass("closed")))
        assertTrue(pass.apply(project).refusals.isNotEmpty())
        Files.createDirectories(sprite.parent)
        Files.writeString(sprite, "not a static PNG")
        val result = pass.apply(project)
        assertTrue(result.refusals.isNotEmpty() && result.changes.isEmpty())
        assertEquals(original, Files.readString(pack))
        assertFalse(Files.exists(json))
    }
}
