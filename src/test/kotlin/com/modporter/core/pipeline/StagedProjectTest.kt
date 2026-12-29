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

    @Test
    fun refusesLateContentMutationAndRestoresOnlyOurWrites() {
        val a = Files.writeString(temp.resolve("a"), "old-a")
        val b = Files.writeString(temp.resolve("b"), "old-b")
        val project = StagedProject(temp) { from, to ->
            Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING)
            if (to == a && Files.readString(a) == "new-a") Files.writeString(b, "concurrent")
        }
        project.replace(a, "new-a")
        project.replace(b, "new-b")
        assertFailsWith<IllegalArgumentException> { project.publish(null) }
        assertEquals("old-a", Files.readString(a))
        assertEquals("concurrent", Files.readString(b))
    }

    @Test
    fun refusesSameSizeInPlaceScratchEditsBeforePublishingAndRestoresOutput() {
        for (name in listOf("edited", "unchanged")) {
            val case = Files.createDirectory(temp.resolve(name))
            val root = Files.createDirectory(case.resolve("input"))
            val output = Files.createDirectory(case.resolve("output"))
            val id = EntryIdentity.read(output)
            val edited = Files.writeString(root.resolve("edited"), "old")
            val unchanged = Files.writeString(root.resolve("unchanged"), "raw")
            val project = StagedProject(root) { from, to ->
                Files.move(from, to)
                if (from == output) {
                    val file = to.parent.resolve("project").resolve(name)
                    val original = EntryIdentity.read(file)
                    Files.writeString(file, "bad")
                    original.verify(file)
                }
            }
            project.replace(edited, "new")
            val failure = assertFailsWith<IllegalArgumentException> { project.publish(output) }
            assertEquals("Staged copy content changed", failure.message)
            id.verify(output)
            assertEquals(0L, Files.list(output).use { it.count() })
            assertEquals("old", Files.readString(edited))
            assertEquals("raw", Files.readString(unchanged))
            assertEquals(setOf(root, output), Files.list(case).use { it.toList().toSet() })
        }
    }

    @Test
    fun refusesReplacementOfEmptyOutputDuringMove() {
        val root = Files.createDirectory(temp.resolve("input"))
        val output = Files.createDirectory(temp.resolve("output"))
        val original = temp.resolve("moved-aside")
        val project = StagedProject(root) { from, to ->
            if (from == output) {
                Files.move(output, original)
                Files.createDirectory(output)
            }
            Files.move(from, to)
        }
        assertFailsWith<IllegalStateException> { project.publish(output) }
        assertEquals(true, Files.isDirectory(original))
        val scratch = Files.list(temp).use { entries ->
            entries.toList().single { it.fileName.toString().startsWith(".modporter-port-") }
        }
        assertEquals(true, Files.isDirectory(scratch.resolve("original")))
    }

    @Test
    fun neverOverwritesForeignRollbackDestination() {
        val root = Files.createDirectory(temp.resolve("input"))
        val output = Files.createDirectory(temp.resolve("output"))
        val id = EntryIdentity.read(output)
        val project = StagedProject(root) { from, to ->
            if (to == output) {
                Files.createDirectory(output)
                Files.writeString(output.resolve("sentinel"), "foreign")
                throw IOException("injected conflict")
            }
            Files.move(from, to)
        }
        assertFailsWith<IllegalStateException> { project.publish(output) }
        assertEquals("foreign", Files.readString(output.resolve("sentinel")))
        val work = Files.list(temp).use { list -> list.toList().single { it != root && it != output } }
        id.verify(work.resolve("original"))
    }

    @Test
    fun neverWalksReplacedScratchDuringCleanup() {
        val root = Files.createDirectory(temp.resolve("input"))
        val sentinel = temp.resolve("kept")
        val project = StagedProject(root) { from, _ ->
            Files.move(from.parent, sentinel)
            Files.createDirectory(from.parent)
            Files.writeString(from.parent.resolve("foreign"), "untouched")
            throw IOException("scratch replaced")
        }
        assertFailsWith<IllegalStateException> { project.publish(temp.resolve("output")) }
        val work = Files.list(temp).use { list -> list.toList().single { it != root && it != sentinel } }
        assertEquals("untouched", Files.readString(work.resolve("foreign")))
        assertEquals(true, Files.isDirectory(sentinel.resolve("project")))
    }

    @Test
    fun nullFileKeyStillDistinguishesReplacedDirectories() {
        val dir = Files.createDirectory(temp.resolve("directory"))
        val id = EntryIdentity.identityKey(dir, null)
        val moved = Files.move(dir, temp.resolve("original"))
        assertEquals(id, EntryIdentity.identityKey(moved, null))
        Files.createDirectory(dir)
        kotlin.test.assertNotEquals(id, EntryIdentity.identityKey(dir, null))
    }
}
