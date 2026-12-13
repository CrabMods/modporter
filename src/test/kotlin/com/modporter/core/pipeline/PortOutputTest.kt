package com.modporter.core.pipeline

import com.modporter.registry.PipelineOptions
import java.nio.charset.CharacterCodingException
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.PosixFilePermission.OWNER_WRITE
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class PortOutputTest {
    private val names = listOf("active", "untouched", "replace", "remove", "move", "ordinary")

    private fun inputs(temp: Path): Path {
        assumeTrue(Files.getFileStore(temp).supportsFileAttributeView("posix"))
        val src = Files.createDirectory(temp.resolve("inputs"))
        for (name in names) {
            val file = Files.writeString(src.resolve(name), "old: $name")
            if (name != "ordinary") Files.setPosixFilePermissions(file, mode(file) - OWNER_WRITE)
        }
        return src
    }

    private fun mode(path: Path) = Files.getPosixFilePermissions(path)
    private fun modes(dir: Path) = names.associateWith { mode(dir.resolve(it)) }
    private fun originals(src: Path) {
        for (name in names) {
            assertEquals("old: $name", Files.readString(src.resolve(name)))
            assertEquals(name == "ordinary", OWNER_WRITE in mode(src.resolve(name)))
        }
    }

    @Test
    fun `direct edits restore immediately and truncate shorter replacements`(@TempDir temp: Path) {
        val src = inputs(temp)
        val plain = temp.resolve("plain")
        ProjectCopy.copy(src, plain)
        val expected = modes(plain)
        assertFalse(OWNER_WRITE in expected.getValue("active"))
        val out = temp.resolve("port")
        val files = PipelineOptions().portOutput
        files.copyForPort(src, out).use {
            assertEquals(expected, modes(out))
            files.writeString(out.resolve("active"), "x")
            assertEquals("x", Files.readString(out.resolve("active")))
            assertEquals(expected, modes(out))
            files.writeString(out.resolve("active"), "next")
            files.writeString(out.resolve("ordinary"), "ok")
            assertEquals(expected, modes(out))
            assertEquals(expected, modes(plain))
        }
        assertEquals("next", Files.readString(out.resolve("active")))
        assertEquals("ok", Files.readString(out.resolve("ordinary")))
        assertEquals("old: untouched", Files.readString(out.resolve("untouched")))
        assertEquals(expected, modes(out))
        originals(src)
    }

    @Test
    fun `a failed direct encoding restores the copy before scope exit`(@TempDir temp: Path) {
        val src = inputs(temp)
        val out = temp.resolve("port")
        val files = PipelineOptions().portOutput
        files.copyForPort(src, out).use {
            val expected = modes(out)
            val error = assertThrows(CharacterCodingException::class.java) {
                files.writeString(out.resolve("active"), 0xd800.toChar().toString())
            }
            assertEquals(0, error.suppressed.size)
            assertEquals(expected, modes(out))
            assertEquals("old: active", Files.readString(out.resolve("active")))
        }
        originals(src)
    }

    @Test
    fun `ordinary replacement deletion and move need no output-wide cleanup`(@TempDir temp: Path) {
        val src = inputs(temp)
        val out = temp.resolve("port")
        val files = PipelineOptions().portOutput
        files.copyForPort(src, out).use {
            val target = out.resolve("replace")
            val prior = mode(target)
            assertFalse(OWNER_WRITE in prior)
            val staged = Files.createTempFile(out, "stage", ".tmp")
            Files.writeString(staged, "atomic")
            Files.setPosixFilePermissions(staged, prior)
            Files.move(staged, target, ATOMIC_MOVE, REPLACE_EXISTING)
            Files.delete(out.resolve("remove"))
            Files.move(out.resolve("move"), out.resolve("moved"))
            files.writeString(out.resolve("active"), "x")
            assertEquals(prior, mode(target))
            assertEquals(prior, mode(out.resolve("untouched")))
            assertEquals(prior, mode(out.resolve("moved")))
        }
        assertEquals("atomic", Files.readString(out.resolve("replace")))
        assertEquals("old: move", Files.readString(out.resolve("moved")))
        assertFalse(Files.exists(out.resolve("remove")))
        assertFalse(Files.exists(out.resolve("move")))
        assertFalse(OWNER_WRITE in mode(out.resolve("replace")))
        assertFalse(OWNER_WRITE in mode(out.resolve("moved")))
        originals(src)
    }

    @Test
    fun `a writable atomic replacement still accepts a direct edit`(@TempDir temp: Path) {
        val src = inputs(temp)
        val out = temp.resolve("port")
        val target = out.resolve("replace")
        val files = PipelineOptions().portOutput
        val expected = files.copyForPort(src, out).use {
            assertFalse(OWNER_WRITE in mode(target))
            val staged = Files.createTempFile(out, "replacement", ".tmp")
            val intended = mode(staged)
            assertTrue(OWNER_WRITE in intended)
            Files.writeString(staged, "prepared by another pass")
            Files.move(staged, target, ATOMIC_MOVE, REPLACE_EXISTING)
            assertEquals(intended, mode(target))
            assertEquals("prepared by another pass", Files.readString(target))
            files.writeString(target, "ok")
            assertEquals("ok", Files.readString(target))
            assertEquals(intended, mode(target))
            assertFalse(OWNER_WRITE in mode(out.resolve("untouched")))
            intended
        }
        assertEquals("ok", Files.readString(target))
        assertEquals(expected, mode(target))
        originals(src)
    }

    @Test
    fun `copies of options and ordinary destinations do not inherit an edit scope`(@TempDir temp: Path) {
        val src = inputs(temp)
        val plain = temp.resolve("plain")
        ProjectCopy.copy(src, plain)
        assumeFalse(Files.isWritable(plain.resolve("active")))
        val out = temp.resolve("port")
        val options = PipelineOptions()
        val files = options.portOutput
        files.copyForPort(src, out).use {
            val other = options.copy()
            assertNotSame(files, other.portOutput)
            assertThrows(AccessDeniedException::class.java) {
                other.portOutput.writeString(out.resolve("active"), "not this copy")
            }
            assertThrows(AccessDeniedException::class.java) {
                files.writeString(plain.resolve("active"), "not registered")
            }
            files.writeString(out.resolve("active"), "yes")
        }
        assertThrows(AccessDeniedException::class.java) {
            files.writeString(out.resolve("active"), "already closed")
        }
        assertEquals("old: active", Files.readString(plain.resolve("active")))
        assertEquals("yes", Files.readString(out.resolve("active")))
        originals(src)
    }
}
