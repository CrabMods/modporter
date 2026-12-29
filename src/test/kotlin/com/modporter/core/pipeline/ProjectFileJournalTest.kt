package com.modporter.core.pipeline

import com.modporter.core.io.PhysicalFileIdentity
import com.modporter.core.io.PhysicalFileIdentity.DefaultSystemProbe
import com.modporter.core.io.PhysicalFileIdentity.SystemProbe
import com.modporter.core.io.PhysicalFileIdentity.WindowsHandleInfo
import com.modporter.core.io.PhysicalFileIdentityException
import com.modporter.core.pipeline.ProjectFileJournal.Step
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ProjectFileJournalTest {
    @TempDir
    lateinit var temp: Path
    private val root: Path get() = temp.toRealPath().resolve("project")
    private val next = "after".encodeToByteArray()

    private fun project(): ProjectFileJournal = ProjectFileJournal(Files.createDirectories(root))

    private fun file(name: String, text: String = "before"): Path = root.resolve(name).also {
        Files.createDirectories(it.parent)
        it.writeText(text)
    }

    private fun journals(): List<Path> = Files.list(root).use { paths ->
        paths.filter { it.fileName.toString().startsWith(".modporter-journal-") }.toList()
    }

    @Test
    fun cleanPublicationChecksBothLinksAndConsumesPrivateDirectory() {
        val tx = project()
        val input = file("src/input")
        val output = root.resolve("new/tree/output")
        val removed = file("remove")
        val moved = file("old")
        val dest = root.resolve("new/tree/renamed")
        listOf(input, removed, moved).forEach { tx.readBytes(it) }
        tx.expectAbsent(output)
        tx.expectAbsent(dest)
        val links = mutableListOf<Path>()
        val retained = tx.commit(
            linkedMapOf(input to next, output to next, removed to null), mapOf(moved to dest),
            before = { step, path ->
                if (step == Step.LINKED) {
                    links.add(path)
                    assertFailsWith<PhysicalFileIdentityException> { PhysicalFileIdentity.requireRegularFile(path) }
                }
                if (step == Step.DELETE && path == moved) assertEquals("before", dest.readText())
            },
        )
        assertEquals(6, links.size)
        assertEquals(0, retained)
        assertTrue(journals().isEmpty())
        assertEquals("after", input.readText())
        assertEquals("after", output.readText())
        assertEquals("before", dest.readText())
        listOf(input, output, dest).forEach { PhysicalFileIdentity.requireRegularFile(it) }
        assertFalse(Files.exists(removed))
        assertFalse(Files.exists(moved))
    }

    @Test
    fun rollbackRestoresOriginalIdentitiesAfterOverwriteDeleteAndCreation() {
        val tx = project()
        val a = file("a")
        val b = file("b")
        val c = root.resolve("gen/sub/c")
        val ids = listOf(a, b).associateWith { PhysicalFileIdentity.readVerifiedBytes(it) }
        ids.keys.forEach { tx.readBytes(it) }
        tx.expectAbsent(c)
        val stop = IOException("stop")
        assertSame(stop, assertFailsWith<IOException> {
            tx.commit(linkedMapOf(a to next, b to null, c to next)) { if (it == 3) throw stop }
        })
        ids.forEach { (path, old) -> assertEquals(old, PhysicalFileIdentity.readVerifiedBytes(path)) }
        assertFalse(Files.exists(root.resolve("gen")))
        assertTrue(journals().isEmpty())
        assertTrue(stop.suppressed.isEmpty())
    }

    @Test
    fun intermediateSwapDetectedEvenWithOriginalLeafAndParent() {
        val tx = project()
        val target = file("src/deep/a")
        tx.readBytes(target)
        val src = root.resolve("src")
        val saved = root.resolve("saved")
        Files.move(src, saved)
        Files.createDirectory(src)
        Files.move(saved.resolve("deep"), src.resolve("deep"))
        assertFailsWith<IllegalArgumentException> { tx.commit(mapOf(target to next)) }
        assertEquals("before", target.readText())
        assertTrue(journals().isEmpty())
    }

    @Test
    fun substitutedRootCannotBeAdoptedByLaterRead() {
        val tx = project()
        Files.move(root, temp.resolve("detached"))
        val input = file("input")
        assertFailsWith<IllegalArgumentException> { tx.readBytes(input) }
    }

    @Test
    fun createdParentSwapBlocksInstallAndDirectoryCleanup() {
        val tx = project()
        val target = root.resolve("new/dir/file")
        tx.expectAbsent(target)
        assertFailsWith<IllegalArgumentException> {
            tx.commit(mapOf(target to next), before = { step, _ ->
                if (step == Step.INSTALL) {
                    Files.move(target.parent, root.resolve("saved"))
                    Files.createDirectory(target.parent)
                }
            })
        }
        assertTrue(Files.isDirectory(target.parent))
        assertTrue(Files.isDirectory(root.resolve("saved")))
        assertFalse(Files.exists(target))
    }

    @Test
    fun journalReplacementAfterInstallLeavesRecoveryAndLookalikesIntact() {
        val tx = project()
        val target = file("a")
        tx.readBytes(target)
        val detached = root.resolve("detached")
        assertFailsWith<IllegalArgumentException> {
            tx.commit(mapOf(target to next)) {
                val dir = journals().single()
                Files.move(dir, detached)
                Files.createDirectory(dir)
                Files.writeString(dir.resolve("backup-0"), "foreign", CREATE_NEW)
            }
        }
        assertEquals("foreign", journals().single().resolve("backup-0").readText())
        assertEquals("before", detached.resolve("original-0").readText())
        assertEquals("before", detached.resolve("backup-0").readText())
        assertEquals("after", target.readText())
    }

    @Test
    fun preoccupiedPrivateSlotsAreNeverOverwrittenOrCollected() {
        for (name in listOf("pending-0", "backup-0", "original-0")) {
            val tx = project()
            val target = file(name)
            tx.readBytes(target)
            lateinit var occupied: Path
            assertFailsWith<FileAlreadyExistsException> {
                tx.commit(mapOf(target to next), before = { step, path ->
                    if (step in setOf(Step.STAGE, Step.LINK) && path.fileName.toString() == name &&
                        path.parent != root) {
                        occupied = Files.writeString(path, "foreign", CREATE_NEW)
                    }
                })
            }
            assertEquals("foreign", occupied.readText())
            assertEquals("before", target.readText())
        }
    }

    @Test
    fun equalByteSubstitutionsOfPendingAndBackupFailIdentityChecksAndCleanup() {
        for (name in listOf("pending-0", "backup-0")) {
            val tx = project()
            val target = file(name)
            tx.readBytes(target)
            lateinit var slot: Path
            assertFailsWith<IllegalArgumentException> {
                tx.commit(mapOf(target to next), before = { step, path ->
                    if (step == Step.STAGE && path.fileName.toString() == name) slot = path
                    if (step == Step.INSTALL) {
                        val saved = Files.move(slot, root.resolve("old-$name"))
                        Files.copy(saved, slot)
                        Files.setLastModifiedTime(slot, Files.getLastModifiedTime(saved))
                    }
                })
            }
            assertEquals(root.resolve("old-$name").readText(), slot.readText())
            assertEquals("before", target.readText())
        }
    }

    @Test
    fun occupantBetweenRetirementAndInstallWinsWithoutLosingOriginal() {
        val tx = project()
        val target = file("a")
        tx.readBytes(target)
        val ex = assertFailsWith<FileAlreadyExistsException> {
            tx.commit(mapOf(target to next), before = { step, path ->
                if (step == Step.LINK && path == target) Files.writeString(path, "other", CREATE_NEW)
            })
        }
        assertTrue(ex.suppressed.isNotEmpty())
        assertEquals("other", target.readText())
        assertEquals("before", journals().single().resolve("original-0").readText())
    }

    @Test
    fun concurrentOccupantAtRestoreSurvivesAndOriginalIsRetained() {
        val tx = project()
        val target = file("a")
        tx.readBytes(target)
        var restoring = false
        val stop = IOException("stop")
        assertSame(stop, assertFailsWith<IOException> {
            tx.commit(mapOf(target to next), before = { step, path ->
                if (step == Step.RESTORE) restoring = true
                if (restoring && step == Step.LINK && path == target) Files.writeString(path, "other", CREATE_NEW)
            }) { throw stop }
        })
        assertTrue(stop.suppressed.single() is FileAlreadyExistsException)
        assertEquals("other", target.readText())
        assertEquals("before", journals().single().resolve("original-0").readText())
    }

    @Test
    fun parentSwapInsideTwoLinkWindowStopsSourceUnlink() {
        val tx = project()
        val target = file("src/a")
        tx.readBytes(target)
        val detached = root.resolve("detached")
        assertFailsWith<IllegalArgumentException> {
            tx.commit(mapOf(target to next), before = { step, path ->
                if (step == Step.LINKED && path.fileName.toString() == "original-0") {
                    Files.move(target.parent, detached)
                    Files.createDirectory(target.parent)
                    Files.writeString(target, "foreign", CREATE_NEW)
                }
            })
        }
        val journal = journals().single()
        assertEquals("foreign", target.readText())
        assertEquals("before", journal.resolve("backup-0").readText())
        assertTrue(Files.isSameFile(detached.resolve("a"), journal.resolve("original-0")))
    }

    @Test
    fun thirdLinkDuringTransferLeavesEvidenceAndDoesNotRemoveAlias() {
        val tx = project()
        val path = root.resolve("out")
        val alias = temp.toRealPath().resolve("alias")
        tx.expectAbsent(path)
        val failure = assertFailsWith<PhysicalFileIdentityException> {
            tx.commit(mapOf(path to next), before = { step, linked ->
                if (step == Step.LINKED) Files.createLink(alias, linked)
            })
        }
        assertTrue(failure.suppressed.isNotEmpty())
        assertEquals("after", alias.readText())
        assertTrue(Files.isSameFile(alias, path))
        assertTrue(Files.isSameFile(alias, journals().single().resolve("pending-0")))
    }

    @Test
    fun externalHardLinkRejectedAtAnalysisAndAfterAnalysis() {
        val tx = project()
        val target = file("a")
        tx.readBytes(target)
        val alias = Files.createLink(temp.toRealPath().resolve("outside"), target)
        assertFailsWith<PhysicalFileIdentityException> { project().readBytes(target) }
        assertFailsWith<PhysicalFileIdentityException> { tx.commit(mapOf(target to next)) }
        assertEquals("before", alias.readText())
        assertTrue(journals().isEmpty())
    }

    @Test
    fun failedRollbackAndThrowingLoggerDoNotBlockEarlierRestoration() {
        val primary = IOException("install")
        val restore = IOException("restore")
        val logger = IOException("logger")
        val tx = ProjectFileJournal(Files.createDirectory(root), DefaultSystemProbe) { _, _, _ -> throw logger }
        val a = file("a")
        val b = file("b")
        tx.readBytes(a)
        tx.readBytes(b)
        assertSame(primary, assertFailsWith<IOException> {
            tx.commit(linkedMapOf(a to next, b to next), before = { step, path ->
                if (step == Step.RESTORE && path == b) throw restore
            }) { if (it == 2) throw primary }
        })
        assertSame(restore, primary.suppressed.single())
        assertSame(logger, restore.suppressed.single())
        assertEquals("before", a.readText())
        assertEquals("after", b.readText())
        assertEquals("before", journals().single().resolve("original-1").readText())
    }

    @Test
    fun cleanupAndLoggerFailuresCannotUndoSuccessOrSkipNextCleanup() {
        var logged = 0
        val tx = ProjectFileJournal(Files.createDirectory(root), DefaultSystemProbe) { _, _, _ ->
            logged++
            error("logger")
        }
        val target = file("a")
        tx.readBytes(target)
        val retained = tx.commit(mapOf(target to next), before = { step, path ->
            if (step == Step.CLEANUP && path.fileName.toString() == "backup-0") throw IOException("cleanup")
        })
        assertEquals(1, retained)
        assertEquals(1, logged)
        assertEquals("after", target.readText())
        assertEquals("before", journals().single().resolve("backup-0").readText())
        assertFalse(Files.exists(journals().single().resolve("original-0")))
    }

    @Test
    fun cleanupCannotCollectAReplacementWithIdenticalBytesAndTime() {
        val tx = project()
        val target = file("a")
        tx.readBytes(target)
        val retained = tx.commit(mapOf(target to next), before = { step, path ->
            if (step == Step.CLEANUP && path.fileName.toString() == "backup-0") {
                val saved = Files.move(path, root.resolve("saved"))
                Files.copy(saved, path)
                Files.setLastModifiedTime(path, Files.getLastModifiedTime(saved))
            }
        })
        assertEquals(1, retained)
        assertEquals("before", journals().single().resolve("backup-0").readText())
        assertEquals("after", target.readText())
    }

    @Test
    fun cleanupVerifiesDirectoryEvenWhenMatchingFilesAreMovedIntoReplacement() {
        val tx = project()
        val target = file("a")
        tx.readBytes(target)
        var swapped = false
        val retained = tx.commit(mapOf(target to next), before = { step, path ->
            if (step == Step.CLEANUP && !swapped) {
                swapped = true
                val dir = path.parent
                val saved = Files.move(dir, root.resolve("saved"))
                Files.createDirectory(dir)
                Files.move(saved.resolve(path.fileName), path)
            }
        })
        assertEquals(2, retained)
        assertEquals("before", journals().single().resolve("backup-0").readText())
        assertEquals("before", root.resolve("saved/original-0").readText())
        assertEquals("after", target.readText())
    }

    @Test
    fun readOnlyByteChangeWithSameSizeAndTimeRollsBackInstalledEdit() {
        val tx = project()
        val source = file("analysis")
        val target = file("output")
        val time = Files.getLastModifiedTime(source)
        tx.readText(source)
        tx.readBytes(target)
        assertFailsWith<IllegalArgumentException> {
            tx.commit(mapOf(target to next)) {
                source.writeText("edited")
                Files.setLastModifiedTime(source, time)
            }
        }
        assertEquals("edited", source.readText())
        assertEquals("before", target.readText())
        assertTrue(journals().isEmpty())
    }

    @Test
    fun equalByteReadOnlyReplacementAndNewlyOccupiedAbsentInputBlockCommit() {
        for (absent in listOf(false, true)) {
            val tx = project()
            val target = file("out")
            val input = root.resolve("input-$absent")
            tx.readBytes(target)
            if (absent) tx.expectAbsent(input) else tx.readBytes(file("input-$absent"))
            assertFailsWith<IllegalArgumentException> {
                tx.commit(mapOf(target to next)) {
                    if (absent) Files.createFile(input) else {
                        val saved = Files.move(input, root.resolve("old"))
                        Files.copy(saved, input)
                        Files.setLastModifiedTime(input, Files.getLastModifiedTime(saved))
                    }
                }
            }
            assertEquals("before", target.readText())
            assertTrue(Files.exists(input))
            assertTrue(journals().isEmpty())
        }
    }

    @Test
    fun foreignChangeToEarlierInstallIsPreservedAndOtherEditRestored() {
        val tx = project()
        val a = file("a")
        val b = file("b")
        tx.readBytes(a)
        tx.readBytes(b)
        assertFailsWith<IllegalArgumentException> {
            tx.commit(linkedMapOf(a to next, b to next)) { if (it == 2) a.writeText("foreign") }
        }
        assertEquals("foreign", a.readText())
        assertEquals("before", b.readText())
        assertEquals("before", journals().single().resolve("backup-0").readText())
    }

    @Test
    fun simulatedWindowsHandleMismatchRejectsUnchangedPathAndBytes() {
        val target = file("a")
        var changed = false
        val probe = object : SystemProbe by DefaultSystemProbe {
            override fun isWindowsFileSystem(path: Path) = true
            override fun probeWindowsHandle(path: Path, expectedDirectory: Boolean): WindowsHandleInfo {
                val id = if (path == target && changed) 42L else 1L
                return WindowsHandleInfo(expectedDirectory, false, 1, 7L, id, 0L)
            }
        }
        val tx = ProjectFileJournal(root, probe) { _, _, _ -> error("unexpected diagnostic") }
        assertEquals("before", tx.readText(target))
        changed = true
        assertFailsWith<IllegalArgumentException> { tx.commit(mapOf(target to next)) }
        assertEquals("before", target.readText())
        assertTrue(journals().isEmpty())
    }

    @Test
    fun rejectsUnanalysedEditsAndTraversalAndSealsInputArrays() {
        val tx = project()
        val input = file("a")
        val output = root.resolve("out")
        assertFailsWith<IllegalArgumentException> { tx.expectAbsent(root.resolve("a/../out")) }
        assertFailsWith<IllegalArgumentException> { tx.readBytes(temp.toRealPath().resolve("outside")) }
        assertFailsWith<IllegalArgumentException> { tx.commit(mapOf(output to next)) }
        val other = project()
        other.readBytes(input).fill(0)
        assertEquals("before", other.readText(input))
        other.commit(mapOf(input to next), before = { _, _ -> next.fill(0) })
        assertEquals("after", input.readText())
        assertFailsWith<IllegalStateException> { other.commit(emptyMap()) }
    }

    @Test
    fun partialStagingFailureCleansOwnedSlotWithoutTouchingForeignReplacement() {
        // 1. Post-CREATE_NEW failure on owned partial slot removes slot and empty journal cleanly.
        val ownedTarget = file("owned")
        var pendingProbes = 0
        val failingProbe = object : SystemProbe by DefaultSystemProbe {
            override fun toRealPath(path: Path): Path {
                if (path.fileName?.toString() == "pending-0" && ++pendingProbes == 2) {
                    throw IOException("simulated post-write staging failure")
                }
                return DefaultSystemProbe.toRealPath(path)
            }
        }
        val ownedTx = ProjectFileJournal(root, failingProbe) { _, _, _ -> error("unexpected diagnostic") }
        ownedTx.readBytes(ownedTarget)
        val ownedFailure = assertFailsWith<PhysicalFileIdentityException> {
            ownedTx.commit(mapOf(ownedTarget to next))
        }
        assertTrue(ownedFailure.suppressed.isEmpty())
        assertEquals("before", ownedTarget.readText())
        assertTrue(journals().isEmpty())

        // 2. If pending-0 is swapped for a foreign file before post-write failure, cleanup refuses to delete it.
        val swappedTarget = file("swapped")
        var swapProbes = 0
        val swapProbe = object : SystemProbe by DefaultSystemProbe {
            override fun toRealPath(path: Path): Path {
                if (path.fileName?.toString() == "pending-0" && ++swapProbes == 2) {
                    val saved = Files.move(path, root.resolve("detached-pending"))
                    Files.writeString(path, "foreign", CREATE_NEW)
                    assertEquals("after", saved.readText())
                }
                return DefaultSystemProbe.toRealPath(path)
            }
        }
        var diagnostics = 0
        val swappedTx = ProjectFileJournal(root, swapProbe) { _, _, _ -> diagnostics++ }
        swappedTx.readBytes(swappedTarget)
        val swapFailure = assertFailsWith<Exception> {
            swappedTx.commit(mapOf(swappedTarget to next))
        }
        assertTrue(swapFailure is IllegalArgumentException || swapFailure is PhysicalFileIdentityException)
        assertTrue(swapFailure.suppressed.isNotEmpty())
        assertTrue(diagnostics >= 1)
        assertEquals("before", swappedTarget.readText())
        assertEquals("foreign", journals().single().resolve("pending-0").readText())
    }
}
