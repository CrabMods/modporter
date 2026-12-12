package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir

class Forge1122SoundAssetsTest {
    @TempDir lateinit var project: Path
    private val root get() = project.resolve("src/main/resources")
    private val pack get() = root.resolve("pack.mcmeta")
    private val table get() = root.resolve("assets/probe/sounds.json")
    private val clip get() = root.resolve("assets/probe/sounds/ui/click.ogg")
    private val before = """{"pack":{"description":"bank","pack_format":3}}"""
    private val after = before.replace(":3", ":6")
    private val body = """{"menu.click":{"category":"master","sounds":["probe:ui/click",{"name":"probe:ui/click"}]}}"""
    private val pass = Forge1122ProjectPackMetadataPass("closed")

    private fun parse(text: String) = ClientSoundAssets.catalog(text.encodeToByteArray(), "probe")

    @Test fun orderedChoicesAreNotASetOfFilePaths() {
        assertEquals(listOf("ui/click", "ui/click"), parse(body).getValue("menu.click"))
        assertEquals(listOf("ui/a", "ui/b", "ui/a"),
            parse("""{"choose":{"sounds":["probe:ui/a","probe:ui/b","probe:ui/a"]}}""").getValue("choose"))
    }

    @Test fun duplicateKeysPlaceholdersAndCustomOrForeignBindingsAreHeld() {
        val alternatives = listOf(
            body.replace("category", "cateogry"), body.replace("category", "replace"),
            body.replace("category", "subtitle"), body.replace("master", "invalid category"),
            body.replace("probe:", "other:"), body.replace("probe:", "minecraft:"), body.replace("probe:", ""),
            body.replace("ui/click", "../click"), body.replace("ui/click", "ui/click.ogg"),
            body.replace("ui/click", "ui//click"), body.replace("ui/click", "UI/click"),
            body.replace("\"name\":", "\"type\":\"event\",\"name\":"),
            body.replace("\"name\":", "\"stream\":true,\"name\":"),
            body.replace("\"name\":", "\"name\":\"probe:ui/other\",\"name\":"),
            body.replace("\"menu.click\":", "\"menu.click\":{},\"menu.click\":"),
            """{"empty":{"sounds":[]}}""", """{"bad":{"sounds":[null]}}""",
        )
        for (text in alternatives) assertThrows<RuntimeException> { parse(text) }
    }

    private fun sample(role: String): ByteArray {
        val file = System.getProperty("modporter.test.forge1122.$role")
        assumeTrue(!file.isNullOrEmpty())
        return Files.readAllBytes(Path.of(file))
    }

    @Test fun checkOggFramingAndChecksumAndPreTerminalTiming() {
        val stable = sample("timedVorbis")
        VorbisResource.check(stable)
        val corrupt = stable.clone().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
        for (bad in listOf(corrupt, stable.copyOf(stable.size - 1), stable + stable, stable.copyOfRange(1, 43))) {
            assertThrows<IllegalArgumentException> { VorbisResource.check(bad) }
        }
        val failure = assertThrows<IllegalArgumentException> { VorbisResource.check(sample("unanchoredVorbis")) }
        assertTrue(failure.message.orEmpty().contains("duration"))
    }

    private fun prepare() {
        assumeTrue(listOf(Forge1122StatePropertiesPass.SOURCE_ABI_ENV, Forge1122ProjectVariantsPass.OLD_CLIENT,
            Forge1122ProjectVariantsPass.NEW_CLIENT).all { !System.getenv(it).isNullOrBlank() })
        Files.createDirectories(clip.parent)
        Files.writeString(pack, before)
        Files.writeString(table, body)
        Files.write(clip, sample("timedVorbis"))
    }

    @Test fun preserveDuplicateChoicesAndAdditionalLocalFilesVerbatim() {
        prepare()
        val extra = clip.resolveSibling("unused.ogg")
        Files.write(extra, sample("additionalVorbis"))
        assertEquals(1, pass.analyze(project).changes.size)
        assertEquals(before, Files.readString(pack))
        val result = pass.apply(project)
        assertEquals(1, result.changes.size, result.toString())
        assertEquals(after, Files.readString(pack))
        assertEquals(body, Files.readString(table))
        assertArrayEquals(sample("timedVorbis"), Files.readAllBytes(clip))
        assertArrayEquals(sample("additionalVorbis"), Files.readAllBytes(extra))
    }

    private class Late(private val action: () -> Unit) : Forge1122ProjectResourcesPass() {
        override val order = 113
        override val name = "External sound change"
        override val scopes = listOf(Scope("test.external") {
            Plan(emptyList(), null, { installed, _ -> if (installed) action() }, { it() })
        })
    }

    private fun drift(file: Path) {
        prepare()
        val change = "external"
        var reached = false
        val late = Late {
            assertEquals(after, Files.readString(pack))
            Files.writeString(file, change)
            reached = true
        }
        val result = Forge1122ProjectResourcesPass.combine(listOf(pass, late)).apply(project)
        assertTrue(reached && result.refusals.isNotEmpty() && result.changes.isEmpty())
        assertEquals(before, Files.readString(pack))
        assertEquals(change, Files.readString(file))
    }

    @Test fun retainAnExternalSoundEditAndUndoTheHeader() = drift(clip)
    @Test fun retainAnExternalCatalogEditAndUndoTheHeader() = drift(table)
}
