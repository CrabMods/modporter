package com.modporter.core.pipeline

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class StagedProjectTest {
    @TempDir lateinit var temp: Path

    @Test
    fun restoresPublishedFilesInReverseOrderOnLateIoFailure() {
        val paths = listOf("a", "b", "c").map { Files.writeString(temp.resolve(it), "old-$it") }
        val moves = mutableListOf<String>()
        val project = StagedProject(temp) { from, to ->
            moves.add(to.fileName.toString())
            if (moves.size == 3) throw IOException("injected third move failure")
            Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING)
        }
        paths.forEach { project.replace(it, "replacement") }
        assertFailsWith<IOException> { project.publish(null) }
        assertEquals(listOf("a", "b", "c", "b", "a"), moves)
        assertEquals(paths.toSet(), Files.list(temp).use { it.toList().toSet() })
        paths.forEach { assertEquals("old-${it.fileName}", Files.readString(it)) }
    }

    @Test
    fun keepsRecoveryBytesWhenOneReverseMoveFails() {
        val paths = listOf("a", "b", "c").map { Files.writeString(temp.resolve(it), "old-$it") }
        var moves = 0
        val project = StagedProject(temp) { from, to ->
            if (++moves in 3..4) throw IOException("fail publication and first restore")
            Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING)
        }
        paths.forEach { project.replace(it, "replacement") }
        assertFailsWith<IllegalStateException> { project.publish(null) }
        assertEquals(5, moves)
        assertEquals("old-a", Files.readString(paths[0]))
        val backup = Files.list(temp).use { entries -> entries.toList().single { it.fileName.toString().endsWith(".bak") } }
        assertEquals("old-b", Files.readString(backup))
    }

    @Test
    fun restoresEmptyOutputOnPublishFailure() {
        val root = Files.createDirectory(temp.resolve("input"))
        val output = Files.createDirectory(temp.resolve("output"))
        val original = Files.writeString(root.resolve("file"), "original")
        val project = StagedProject(root) { from, to ->
            if (from.fileName.toString() == "project") throw IOException("injected output failure")
            Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING)
        }
        project.replace(original, "replacement")
        assertFailsWith<IOException> { project.publish(output) }
        assertEquals("original", Files.readString(original))
        assertEquals(setOf(root, output), Files.list(temp).use { it.toList().toSet() })
        assertEquals(0L, Files.list(output).use { it.count() })
    }
}
