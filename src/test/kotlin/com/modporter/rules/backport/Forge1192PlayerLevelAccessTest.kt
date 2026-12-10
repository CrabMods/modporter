package com.modporter.rules.backport

import com.modporter.core.pipeline.Confidence
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

internal class Forge1192PlayerLevelAccessTest {
    @TempDir lateinit var project: Path
    private val cwRoot = "src/main/java/thetadev/constructionwand"
    private val paths = listOf("basics/CommonEvents.java", "client/RenderBlockPreview.java", "wand/undo/UndoHistory.java")
    private val preHashes = listOf(
        "f63fc726b8b4920fdd5a36990dab1fb558e4439630bd274d07e44178a0f8e3d6",
        "4a8889521bdd9347f095ca37c0a10f1eb3f5ca66928dd433b3df7f8e78893898",
        "1e1404754c38edd1b4a70a37ace95e522450d2ca168c2a2b6390db683205ade8",
    )
    private val postHashes = listOf(
        "755b8d76785ecc07b09bcef31cea60f762b9da2097eb1770800003666ae54a3b",
        "f0f817734054eebfb091a2ab883a21566c9624f2de50054804192b5ba7c5d497",
        "5441cb0bd2c4afcfe2c43f79d8959d42353d22a9b95c4092f3cb6d20a2fbd319",
    )
    private fun sha(b: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b))
    private fun file(rel: String) = project.resolve("$cwRoot/$rel")
    private fun hashes() = paths.map { sha(Files.readAllBytes(file(it))) }

    private fun stage() {
        for (rel in paths) {
            val out = file(rel)
            Files.createDirectories(out.parent)
            val bytes = requireNotNull(javaClass.getResourceAsStream("/forge1192-player-level-exact/$rel")) { rel }
                .use { it.readBytes() }
            Files.write(out, bytes)
        }
        assertEquals(preHashes, hashes(), "Pinned fixture bytes")
    }

    @Test fun exactThreeOriginalReceiversProduceOnlyPinnedTargetBytes() {
        stage()
        val old = paths.map { Files.readString(file(it)) }
        val analysis = Forge1192PlayerLevelAccess.analyze(project)
        assertTrue(analysis.errors.isEmpty())
        assertEquals(3, analysis.changeCount)
        assertEquals(preHashes, hashes(), "Analyze never writes")
        assertEquals(paths.map { file(it) }, analysis.changes.map { it.file })
        for ((i, c) in analysis.changes.withIndex()) {
            assertEquals("player.level()", c.before)
            assertEquals("player.getLevel()", c.after)
            assertEquals(Confidence.HIGH, c.confidence)
            assertEquals("forge1192-exact-player-level", c.ruleId)
            assertEquals(1 + old[i].substringBefore(c.before).count { it == '\n' }, c.line)
        }
        assertEquals(analysis, Forge1192PlayerLevelAccess.apply(project))
        assertEquals(postHashes, hashes(), "Pinned target bytes")
        assertEquals(old.map { it.replace("player.level()", "player.getLevel()") }, paths.map { Files.readString(file(it)) })
        val replay = Forge1192PlayerLevelAccess.apply(project)
        assertTrue(replay.errors.isEmpty())
        assertEquals(0, replay.changeCount)
        assertEquals(postHashes, hashes())
    }

    @Test fun partialDriftDoesNotWriteAnyOtherTarget() {
        stage()
        val bad = file(paths.last())
        Files.writeString(bad, Files.readString(bad) + "\n// unrelated source drift\n")
        val before = hashes()
        val result = Forge1192PlayerLevelAccess.apply(project)
        assertTrue(result.errors.single().contains("UndoHistory.java"))
        assertEquals(0, result.changeCount)
        assertEquals(before, hashes())
    }

    @Test fun missingPinnedFileIsNotTreatedAsPartialSuccess() {
        stage()
        Files.delete(file(paths.last()))
        val before = paths.dropLast(1).map { sha(Files.readAllBytes(file(it))) }
        val result = Forge1192PlayerLevelAccess.apply(project)
        assertTrue(result.errors.single().contains("UndoHistory.java"))
        assertEquals(0, result.changeCount)
        assertEquals(before, paths.dropLast(1).map { sha(Files.readAllBytes(file(it))) })
    }

    @Test fun unrelatedSameSpellingRemainsUnchanged() {
        val out = project.resolve("src/main/java/example/Unrelated.java")
        Files.createDirectories(out.parent)
        val text = "package example; class Unrelated { int get(Thing player) { return player.level(); } }"
        Files.writeString(out, text)
        val result = Forge1192PlayerLevelAccess.apply(project)
        assertTrue(result.errors.isEmpty())
        assertEquals(0, result.changeCount)
        assertEquals(text, Files.readString(out))
    }
}
