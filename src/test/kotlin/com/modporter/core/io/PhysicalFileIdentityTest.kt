package com.modporter.core.io

import com.modporter.core.io.PhysicalFileIdentity.DefaultSystemProbe
import com.modporter.core.io.PhysicalFileIdentity.ExpectedKind
import com.modporter.core.io.PhysicalFileIdentity.SystemProbe
import com.modporter.core.io.PhysicalFileIdentity.WindowsHandleInfo
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.time.Instant
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PhysicalFileIdentityTest {
    @TempDir
    lateinit var temp: Path

    private fun canonicalTemp(): Path = temp.toRealPath()

    private class NullFileKeyAttributes(private val delegate: BasicFileAttributes) : BasicFileAttributes by delegate {
        override fun fileKey(): Any? = null
    }

    private class OtherKindAttributes(private val delegate: BasicFileAttributes) : BasicFileAttributes by delegate {
        override fun isOther(): Boolean = true
    }

    private class SimulatedWindowsProbe(
        private val onHandle: (Path, Boolean) -> WindowsHandleInfo,
    ) : SystemProbe {
        override fun isWindowsFileSystem(path: Path): Boolean = true
        override fun toRealPath(path: Path): Path = DefaultSystemProbe.toRealPath(path)
        override fun readBasicAttributes(path: Path): BasicFileAttributes =
            NullFileKeyAttributes(DefaultSystemProbe.readBasicAttributes(path))
        override fun unixLinkCount(path: Path): Long? = null
        override fun probeWindowsHandle(path: Path, expectedDirectory: Boolean): WindowsHandleInfo =
            onHandle(path, expectedDirectory)
    }

    private class NullFileKeyNonWindowsProbe(
        private val hideFileKeyFor: (Path) -> Boolean = { true },
    ) : SystemProbe {
        override fun isWindowsFileSystem(path: Path): Boolean = false
        override fun toRealPath(path: Path): Path = DefaultSystemProbe.toRealPath(path)
        override fun readBasicAttributes(path: Path): BasicFileAttributes {
            val real = DefaultSystemProbe.readBasicAttributes(path)
            return if (hideFileKeyFor(path)) NullFileKeyAttributes(real) else real
        }
        override fun unixLinkCount(path: Path): Long = 1L
        override fun probeWindowsHandle(path: Path, expectedDirectory: Boolean): WindowsHandleInfo =
            error("Windows handle probe must not be called for non-Windows filesystems")
    }

    @Test
    fun `ordinary file and directory succeed with non-null POSIX fileKey and absent path returns null`() {
        val root = canonicalTemp()
        val file = root.resolve("ordinary.txt").apply { writeText("hello world\n") }
        val absent = root.resolve("does-not-exist.txt")

        assertNull(PhysicalFileIdentity.inspectOrNull(absent))
        assertFailsWith<PhysicalFileIdentityException> { PhysicalFileIdentity.requireRegularFile(absent) }

        val dirId = PhysicalFileIdentity.requireDirectory(root)
        assertTrue(dirId.isDirectory)
        if (DefaultSystemProbe.isWindowsFileSystem(root)) assertIs<FileKey.Windows>(dirId.key)
        else assertIs<FileKey.Nio>(dirId.key)

        val fileId = PhysicalFileIdentity.requireRegularFile(file)
        assertTrue(fileId.isRegularFile)
        if (DefaultSystemProbe.isWindowsFileSystem(file)) assertIs<FileKey.Windows>(fileId.key)
        else assertIs<FileKey.Nio>(fileId.key)
        assertEquals(12L, fileId.size)

        val verified = PhysicalFileIdentity.readVerifiedBytes(file)
        assertEquals(fileId, verified.identity)
        assertContentEquals("hello world\n".encodeToByteArray(), verified.bytes)
        assertEquals(fileId, PhysicalFileIdentity.verifyUnchanged(file, fileId))
    }

    @Test
    fun `simulated Windows NTFS null fileKey commits cleanly with 128-bit handle identity`() {
        val root = canonicalTemp()
        val file = root.resolve("build.gradle").apply { writeText("plugins {}\n") }
        val ids = mutableMapOf(
            root to WindowsHandleInfo(
                isDirectory = true, isReparsePoint = false, linkCount = 1,
                volumeSerial = 0x11223344L, fileIdLow = 100L, fileIdHigh = 0L,
            ),
            file to WindowsHandleInfo(
                isDirectory = false, isReparsePoint = false, linkCount = 1,
                volumeSerial = 0x11223344L, fileIdLow = 200L, fileIdHigh = 1L,
            ),
        )
        val winIdentity = PhysicalFileIdentity(SimulatedWindowsProbe { path, _ -> ids.getValue(path) })

        val dirEntry = winIdentity.requireDirectory(root)
        assertEquals(FileKey.Windows(0x11223344L, 100L, 0L), dirEntry.key)

        val fileEntry = winIdentity.requireRegularFile(file)
        assertEquals(FileKey.Windows(0x11223344L, 200L, 1L), fileEntry.key)

        val read = winIdentity.readVerifiedBytes(file)
        assertEquals(fileEntry, read.identity)
        assertEquals("plugins {}\n", read.bytes.decodeToString())
    }

    @Test
    fun `same-bytes file replacement is detected on POSIX non-null inode and simulated Windows FILE_ID_128`() {
        val root = canonicalTemp()
        val file = root.resolve("config.toml").apply { writeText("same=bytes\n") }
        val replacement = root.resolve("replacement.toml").apply { writeText("same=bytes\n") }
        val fixedTime = FileTime.from(Instant.ofEpochSecond(1_700_000_000L))
        Files.setLastModifiedTime(file, fixedTime)
        Files.setLastModifiedTime(replacement, fixedTime)

        val before = PhysicalFileIdentity.requireRegularFile(file)
        Files.move(replacement, file, ATOMIC_MOVE, REPLACE_EXISTING)
        val after = PhysicalFileIdentity.requireRegularFile(file)

        assertEquals(before.size, after.size)
        assertEquals(before.lastModifiedTime, after.lastModifiedTime)
        assertNotEquals(before.key, after.key)
        assertFalse(before.sameEntityAs(after))
        assertFailsWith<PhysicalFileIdentityException> {
            PhysicalFileIdentity.verifyUnchanged(file, before)
        }

        // Simulated Windows NTFS: same bytes, same timestamp, new 128-bit FILE_ID_128.
        var fileIdLow = 500L
        val winIdentity = PhysicalFileIdentity(SimulatedWindowsProbe { _, isDir ->
            WindowsHandleInfo(
                isDirectory = isDir, isReparsePoint = false, linkCount = 1,
                volumeSerial = 0xABCDL, fileIdLow = fileIdLow, fileIdHigh = 0L,
            )
        })
        val winBefore = winIdentity.requireRegularFile(file)
        fileIdLow = 501L
        val winAfter = winIdentity.requireRegularFile(file)
        assertNotEquals(winBefore.key, winAfter.key)
        assertFalse(winBefore.sameEntityAs(winAfter))
        assertFailsWith<PhysicalFileIdentityException> {
            winIdentity.verifyUnchanged(file, winBefore)
        }
    }

    @Test
    fun `raw null fileKey without provable Windows identity fails closed instead of matching null to null`() {
        val root = canonicalTemp()
        val file = root.resolve("archive.jar").apply { writeText("payload") }
        val nullIdentity = PhysicalFileIdentity(NullFileKeyNonWindowsProbe())

        val failure = assertFailsWith<PhysicalFileIdentityException> {
            nullIdentity.requireRegularFile(file)
        }
        assertEquals(PhysicalFileIdentity.ERR_MISSING_IDENTITY, failure.message)
        assertFailsWith<PhysicalFileIdentityException> {
            nullIdentity.readVerifiedBytes(file)
        }
    }

    @Test
    fun `symlinks broken symlinks symlink ancestors and non-canonical paths are refused`() {
        val root = canonicalTemp()
        val realDir = Files.createDirectory(root.resolve("real"))
        val realFile = realDir.resolve("data.txt").apply { writeText("secret") }
        val fileLink = root.resolve("file-link.txt")
        val dirLink = root.resolve("dir-link")
        val brokenLink = root.resolve("broken-link.txt")
        Files.createSymbolicLink(fileLink, realFile)
        Files.createSymbolicLink(dirLink, realDir)
        Files.createSymbolicLink(brokenLink, root.resolve("nonexistent-target"))

        assertFailsWith<PhysicalFileIdentityException> { PhysicalFileIdentity.inspectOrNull(fileLink) }
        assertFailsWith<PhysicalFileIdentityException> { PhysicalFileIdentity.inspectOrNull(dirLink) }
        assertFailsWith<PhysicalFileIdentityException> { PhysicalFileIdentity.inspectOrNull(brokenLink) }
        assertFailsWith<PhysicalFileIdentityException> {
            PhysicalFileIdentity.inspectOrNull(dirLink.resolve("data.txt"))
        }
        assertFailsWith<PhysicalFileIdentityException> {
            PhysicalFileIdentity.inspectOrNull(Path.of("relative.txt"))
        }
        assertFailsWith<PhysicalFileIdentityException> {
            PhysicalFileIdentity.inspectOrNull(realDir.resolve("../real/data.txt"))
        }
    }

    @Test
    fun `journal transfer consumes exactly one private link and never overwrites another destination`() {
        val root = canonicalTemp()
        val staged = root.resolve("staged").apply { writeText("new") }
        val target = root.resolve("target").apply { writeText("editor") }
        val pinned = PhysicalFileIdentity.requireRegularFile(staged)
        val identity = PhysicalFileIdentity.Default
        assertFailsWith<java.nio.file.FileAlreadyExistsException> {
            identity.installJournalFile(staged, target, pinned.key) { error("must not link") }
        }
        assertEquals("editor", target.readText())
        Files.delete(target)
        var recorded = false
        identity.installJournalFile(staged, target, pinned.key) {
            recorded = true
            assertFailsWith<PhysicalFileIdentityException> { identity.requireRegularFile(target) }
        }
        assertTrue(recorded)
        assertFalse(Files.exists(staged))
        assertEquals(pinned, identity.requireRegularFile(target))
    }

    @Test
    fun `Windows journal pairs need matching handle IDs even when both NIO keys are null`() {
        val root = canonicalTemp()
        for (sameId in listOf(true, false)) {
            val source = root.resolve("staged-$sameId").apply { writeText("new") }
            val target = root.resolve("target-$sameId")
            val windows = PhysicalFileIdentity(SimulatedWindowsProbe { path, directory ->
                val count = if (Files.exists(source) && Files.exists(target)) 2 else 1
                WindowsHandleInfo(directory, false, count, 1L, if (path == target && !sameId) 3L else 2L, 0L)
            })
            val key = windows.requireRegularFile(source).key
            if (sameId) {
                windows.installJournalFile(source, target, key) {}
                assertEquals(key, windows.requireRegularFile(target).key)
            } else {
                assertFailsWith<PhysicalFileIdentityException> { windows.installJournalFile(source, target, key) {} }
                assertTrue(Files.exists(source))
            }
        }
    }

    @Test
    fun `journal refuses preexisting aliases third links and unknown link counts`() {
        val root = canonicalTemp()
        val source = root.resolve("original").apply { writeText("original") }
        val target = root.resolve("target")
        val alias = root.resolve("external")
        val key = PhysicalFileIdentity.requireRegularFile(source).key
        Files.createLink(alias, source)
        assertFailsWith<PhysicalFileIdentityException> {
            PhysicalFileIdentity.Default.installJournalFile(source, target, key) { error("must not link") }
        }
        assertFalse(Files.exists(target))
        Files.delete(alias)
        assertFailsWith<PhysicalFileIdentityException> {
            PhysicalFileIdentity.Default.installJournalFile(source, target, key) { Files.createLink(alias, source) }
        }
        assertEquals("original", alias.readText())
        assertTrue(Files.exists(source))
        val unknown = PhysicalFileIdentity(object : SystemProbe by DefaultSystemProbe {
            override fun isWindowsFileSystem(path: Path) = false
            override fun unixLinkCount(path: Path): Long? = null
        })
        assertEquals(PhysicalFileIdentity.ERR_UNVERIFIABLE_LINK_COUNT,
            assertFailsWith<PhysicalFileIdentityException> { unknown.requireRegularFile(source) }.message)
    }

    @Test
    fun `hard links are refused on Unix and on simulated Windows handle probe`() {
        val root = canonicalTemp()
        val original = root.resolve("orig.txt").apply { writeText("shared") }
        val hardLink = root.resolve("hard.txt")
        Files.createLink(hardLink, original)

        val unixError = assertFailsWith<PhysicalFileIdentityException> {
            PhysicalFileIdentity.requireRegularFile(original)
        }
        assertEquals(PhysicalFileIdentity.ERR_HARD_LINKED, unixError.message)
        assertFailsWith<PhysicalFileIdentityException> {
            PhysicalFileIdentity.requireRegularFile(hardLink)
        }

        // Remove the extra Unix link so we can test simulated Windows nNumberOfLinks == 2 independently.
        Files.delete(hardLink)
        val winHardLink = PhysicalFileIdentity(SimulatedWindowsProbe { _, isDir ->
            WindowsHandleInfo(
                isDirectory = isDir, isReparsePoint = false, linkCount = 2,
                volumeSerial = 1L, fileIdLow = 10L, fileIdHigh = 0L,
            )
        })
        val winError = assertFailsWith<PhysicalFileIdentityException> {
            winHardLink.requireRegularFile(original)
        }
        assertEquals(PhysicalFileIdentity.ERR_HARD_LINKED, winError.message)
    }

    @Test
    fun `reparse points special entries zero Windows file IDs and native errors fail closed without leaking host paths`() {
        val root = canonicalTemp()
        val file = root.resolve("CANARY_PRIVATE_FILE.txt").apply { writeText("body") }

        val otherAttrProbe = object : SystemProbe by DefaultSystemProbe {
            override fun readBasicAttributes(path: Path): BasicFileAttributes =
                OtherKindAttributes(DefaultSystemProbe.readBasicAttributes(path))
        }
        val otherErr = assertFailsWith<PhysicalFileIdentityException> {
            PhysicalFileIdentity(otherAttrProbe).requireRegularFile(file)
        }
        assertFalse("CANARY_PRIVATE_FILE" in otherErr.message.orEmpty())
        assertFalse(root.toString() in otherErr.message.orEmpty())

        val reparseIdentity = PhysicalFileIdentity(SimulatedWindowsProbe { _, isDir ->
            WindowsHandleInfo(
                isDirectory = isDir, isReparsePoint = true, linkCount = 1,
                volumeSerial = 1L, fileIdLow = 10L, fileIdHigh = 0L,
            )
        })
        assertEquals(
            PhysicalFileIdentity.ERR_REPARSE_POINT,
            assertFailsWith<PhysicalFileIdentityException> { reparseIdentity.requireRegularFile(file) }.message,
        )

        val zeroIdIdentity = PhysicalFileIdentity(SimulatedWindowsProbe { _, isDir ->
            WindowsHandleInfo(
                isDirectory = isDir, isReparsePoint = false, linkCount = 1,
                volumeSerial = 1L, fileIdLow = 0L, fileIdHigh = 0L,
            )
        })
        assertEquals(
            PhysicalFileIdentity.ERR_WINDOWS_UNVERIFIABLE,
            assertFailsWith<PhysicalFileIdentityException> { zeroIdIdentity.requireRegularFile(file) }.message,
        )

        val kindMismatchIdentity = PhysicalFileIdentity(SimulatedWindowsProbe { _, isDir ->
            WindowsHandleInfo(
                isDirectory = !isDir, isReparsePoint = false, linkCount = 1,
                volumeSerial = 1L, fileIdLow = 10L, fileIdHigh = 0L,
            )
        })
        assertEquals(
            PhysicalFileIdentity.ERR_CHANGED_DURING_VERIFY,
            assertFailsWith<PhysicalFileIdentityException> { kindMismatchIdentity.requireRegularFile(file) }.message,
        )

        val linkageFailureIdentity = PhysicalFileIdentity(SimulatedWindowsProbe { _, _ ->
            throw UnsatisfiedLinkError("simulated kernel32 load failure at $file")
        })
        val linkageErr = assertFailsWith<PhysicalFileIdentityException> {
            linkageFailureIdentity.requireRegularFile(file)
        }
        assertEquals(PhysicalFileIdentity.ERR_WINDOWS_UNVERIFIABLE, linkageErr.message)
        assertFalse("CANARY_PRIVATE_FILE" in linkageErr.message.orEmpty())

        val ioFailureIdentity = PhysicalFileIdentity(SimulatedWindowsProbe { _, _ ->
            throw IOException("access denied: $file")
        })
        val ioErr = assertFailsWith<PhysicalFileIdentityException> {
            ioFailureIdentity.requireRegularFile(file)
        }
        assertEquals(PhysicalFileIdentity.ERR_WINDOWS_UNVERIFIABLE, ioErr.message)
        assertFalse("CANARY_PRIVATE_FILE" in ioErr.message.orEmpty())

        assertFailsWith<IllegalArgumentException> { FileKey.Windows(1L, 0L, 0L) }
    }

    @Test
    fun `mid-read concurrent external modification and replacement are rejected and leave original recovery intact`() {
        val root = canonicalTemp()
        val file = root.resolve("streamed.txt").apply { writeText("original-content") }

        // 1. Concurrent replacement with identical bytes during read.
        val replacement = root.resolve("swap.txt").apply { writeText("original-content") }
        val fixedTime = FileTime.from(Instant.ofEpochSecond(1_700_000_000L))
        Files.setLastModifiedTime(file, fixedTime)
        Files.setLastModifiedTime(replacement, fixedTime)
        assertFailsWith<PhysicalFileIdentityException> {
            PhysicalFileIdentity.readVerifiedStream(
                path = file,
                postReadVerify = { Files.move(replacement, file, ATOMIC_MOVE, REPLACE_EXISTING) },
            ) { stream ->
                assertEquals("original-content", stream.readBytes().decodeToString())
            }
        }

        // 2. Concurrent content mutation during read.
        assertFailsWith<PhysicalFileIdentityException> {
            PhysicalFileIdentity.readVerifiedStream(
                path = file,
                postReadVerify = { file.writeText("mutated-concurrently") },
            ) { stream ->
                stream.readBytes()
            }
        }
        assertEquals("mutated-concurrently", file.readText())

        // 3. Concurrent deletion during read.
        assertFailsWith<PhysicalFileIdentityException> {
            PhysicalFileIdentity.readVerifiedStream(
                path = file,
                postReadVerify = { Files.delete(file) },
            ) { stream ->
                stream.readBytes()
            }
        }
        assertNull(PhysicalFileIdentity.inspectOrNull(file, ExpectedKind.REGULAR_FILE))
    }
}
