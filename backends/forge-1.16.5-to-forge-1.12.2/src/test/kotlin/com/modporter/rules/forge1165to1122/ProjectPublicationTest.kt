package com.modporter.rules.forge1165to1122

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

class ProjectPublicationTest {
    @TempDir
    lateinit var root: Path

    private fun key(file: Path) = Files.readAttributes(file, BasicFileAttributes::class.java).fileKey()

    private fun journal() = Files.list(root).use { stream ->
        stream.filter { it.fileName.toString().startsWith(".mp-journal-") }.toList().single()
    }

    private fun publish(
        writes: Map<Path, String?>,
        before: (Path) -> Unit = {},
        after: (String, Path) -> Unit = { _, _ -> },
    ) {
        val plan = Forge1165To1122StagedWorkspace(afterEffect = after, beforePublish = before)
        plan.bind(root)
        for ((file, text) in writes) {
            if (text == null) plan.stageDelete(file) else plan.stageWrite(file, text)
        }
        plan.commitIfClean()
    }

    @Test
    fun failureAfterEachMoveRestoresTheOriginalObjects() {
        val first = Files.writeString(root.resolve("first"), "original")
        val last = Files.writeString(root.resolve("last"), "obsolete")
        val ids = listOf(key(first), key(last))
        for (point in listOf("backup", "install", "parent", "delete")) {
            val error = assertThrows(IOException::class.java) {
                publish(linkedMapOf(first to "edited", root.resolve("new/child") to "created", last to null)) { step, path ->
                    if (step == point || (point == "delete" && step == "backup" && path.fileName.toString() == "original-1")) {
                        throw IOException(point)
                    }
                }
            }
            assertEquals(point, error.message)
            assertTrue(error.suppressed.isEmpty())
            assertEquals(ids, listOf(key(first), key(last)))
            assertEquals("original", Files.readString(first))
            assertEquals("obsolete", Files.readString(last))
            assertEquals(setOf(first, last), Files.list(root).use { it.toList().toSet() })
        }
    }

    @Test
    fun committedHardLinkInVacatedStagingSlotSurvivesCleanup() {
        val file = Files.writeString(root.resolve("one"), "old")
        val error = assertThrows(IOException::class.java) {
            publish(mapOf(file to "new")) { step, dir ->
                if (step == "committed") Files.createLink(dir.resolve("new-0"), file)
            }
        }
        assertTrue("Project committed, cleanup failed" in error.message.orEmpty())
        assertTrue("Journal retained" in error.message.orEmpty())
        assertEquals("new", Files.readString(file))
        assertTrue(Files.isSameFile(file, journal().resolve("new-0")))
        assertFalse(Files.exists(journal().resolve("original-0")))
    }

    @Test
    fun occupiedHardLinkBackupIsNeverAcquiredByCleanup() {
        val file = Files.writeString(root.resolve("one"), "old")
        val original = key(file)
        val error = assertThrows(IllegalStateException::class.java) {
            publish(mapOf(file to "new"), before = {
                Files.createLink(journal().resolve("original-0"), file)
            })
        }
        assertTrue("Occupied destination" in error.message.orEmpty())
        assertTrue(error.suppressed.any { "Journal retained" in it.message.orEmpty() })
        assertEquals(original, key(file))
        assertTrue(Files.isSameFile(file, journal().resolve("original-0")))
        assertEquals("old", Files.readString(file))
        assertFalse(Files.exists(journal().resolve("new-0")))
    }

    @Test
    fun occupiedOrdinaryBackupIsNeverAcquiredByCleanup() {
        val file = Files.writeString(root.resolve("one"), "old")
        val original = key(file)
        val error = assertThrows(IllegalStateException::class.java) {
            publish(mapOf(file to "new"), before = {
                Files.writeString(journal().resolve("original-0"), "foreign")
            })
        }
        assertTrue("Occupied destination" in error.message.orEmpty())
        assertEquals(original, key(file))
        assertEquals("old", Files.readString(file))
        assertEquals("foreign", Files.readString(journal().resolve("original-0")))
    }

    @Test
    fun faultAfterRollbackVacatesOutputRestoresOriginalAndRetainsFailure() {
        val file = Files.writeString(root.resolve("one"), "old")
        val original = key(file)
        var installed: Any? = null
        val error = assertThrows(IOException::class.java) {
            publish(mapOf(file to "new")) { step, path ->
                when (step) {
                    "install" -> {
                        installed = key(path)
                        throw IOException("forward fault")
                    }
                    "rollback-vacate" -> throw IOException("vacated")
                    else -> Unit
                }
            }
        }
        assertEquals("forward fault", error.message)
        assertTrue(error.suppressed.any { it.message == "vacated" })
        assertTrue(error.suppressed.any { "Journal retained" in it.message.orEmpty() })
        assertEquals(original, key(file))
        assertEquals("old", Files.readString(file))
        assertEquals(installed, key(journal().resolve("new-0")))
        assertFalse(Files.exists(journal().resolve("original-0")))
    }

    @Test
    fun rollbackVacateFaultCannotOverwriteAnInterveningFile() {
        val file = Files.writeString(root.resolve("one"), "old")
        val original = key(file)
        val error = assertThrows(IOException::class.java) {
            publish(mapOf(file to "new")) { step, _ ->
                when (step) {
                    "install" -> throw IOException("forward fault")
                    "rollback-vacate" -> {
                        Files.writeString(file, "foreign")
                        throw IOException("vacated")
                    }
                    else -> Unit
                }
            }
        }
        assertTrue(error.suppressed.any { it.message == "vacated" })
        assertEquals("foreign", Files.readString(file))
        assertEquals(original, key(journal().resolve("original-0")))
        assertEquals("new", Files.readString(journal().resolve("new-0")))
    }

    @Test
    fun swappedJournalCannotInstallEvenAnIdenticalMovedStage() {
        val file = root.resolve("new")
        val saved = root.resolve("saved")
        val error = assertThrows(IllegalStateException::class.java) {
            publish(mapOf(file to "planned"), before = {
                val original = journal()
                Files.move(original, saved)
                Files.createDirectory(original)
                Files.move(saved.resolve("new-0"), original.resolve("new-0"))
            })
        }
        assertFalse(Files.exists(file))
        assertEquals("planned", Files.readString(journal().resolve("new-0")))
        assertTrue(error.suppressed.any { "location unknown" in it.message.orEmpty() })
    }

    @Test
    fun finalCleanupCannotDeleteAnEmptySubstituteJournal() {
        val file = root.resolve("new")
        val saved = root.resolve("saved")
        val error = assertThrows(IOException::class.java) {
            publish(mapOf(file to "installed")) { step, path ->
                if (step == "committed") {
                    Files.move(path, saved)
                    Files.createDirectory(path)
                }
            }
        }
        assertTrue("location unknown" in error.message.orEmpty())
        assertTrue(Files.isDirectory(journal()))
        assertTrue(Files.isDirectory(saved))
        assertEquals("installed", Files.readString(file))
    }

    @Test
    fun lostRecoveryDirectoryLeavesInstalledNameAndOriginalIntact() {
        val file = Files.writeString(root.resolve("one"), "old")
        val originalKey = key(file)
        val saved = root.resolve("saved")
        val next = root.resolve("two")
        val error = assertThrows(IOException::class.java) {
            publish(linkedMapOf(file to "new", next to "two"), before = {
                if (it == next) {
                    val original = journal()
                    Files.move(original, saved)
                    Files.createDirectory(original)
                    Files.writeString(original.resolve("original-0"), "foreign")
                    throw IOException("later fault")
                }
            })
        }
        assertEquals("new", Files.readString(file))
        assertEquals("foreign", Files.readString(journal().resolve("original-0")))
        assertEquals(originalKey, key(saved.resolve("original-0")))
        assertTrue(error.suppressed.any { "location unknown" in it.message.orEmpty() })
        assertFalse(error.suppressed.any { "Journal retained:" in it.message.orEmpty() })
    }

    @Test
    fun equalBytesCannotAuthenticateASubstitutedBackup() {
        val first = Files.writeString(root.resolve("one"), "old")
        val next = root.resolve("two")
        val oldKey = key(first)
        val saved = root.resolve("saved")
        assertThrows(IllegalStateException::class.java) {
            publish(linkedMapOf(first to "new", next to "other"), before = {
                if (it == next) {
                    val backup = journal().resolve("original-0")
                    Files.move(backup, saved)
                    Files.writeString(backup, "old")
                }
            })
        }
        assertEquals(oldKey, key(saved))
        assertEquals("new", Files.readString(first))
        assertFalse(Files.exists(next))
        assertEquals("old", Files.readString(journal().resolve("original-0")))
    }

    @Test
    fun stagingRequiresBothTheCreationIdentityAndIntendedPayload() {
        for (swap in listOf(true, false)) {
            val project = Files.createDirectory(root.resolve("project-$swap"))
            val file = project.resolve("file")
            val paths = ProjectPaths(project)
            var temp: Path? = null
            assertThrows(IllegalStateException::class.java) {
                ProjectPublication(paths, {}) { step, path ->
                    if (step == "stage") {
                        temp = path
                        if (swap) Files.move(path, project.resolve("saved"))
                        Files.writeString(path, if (swap) "expected" else "changed")
                    }
                }.publish(mapOf(file to null), mapOf(file to "expected"))
            }
            assertFalse(Files.exists(file))
            assertEquals(if (swap) "expected" else "changed", Files.readString(checkNotNull(temp)))
        }
    }

    @Test
    fun failedPrivateDirectoryIdentityReadNeverExposesAProjectParent() {
        val file = Files.writeString(root.resolve("first"), "old")
        val oldKey = key(file)
        val error = assertThrows(IOException::class.java) {
            publish(linkedMapOf(file to "new", root.resolve("generated/child") to "text")) { step, _ ->
                if (step == "private-parent") throw IOException("identity unavailable")
            }
        }
        assertFalse(Files.exists(root.resolve("generated")))
        assertEquals(oldKey, key(file))
        assertTrue(error.suppressed.any { "Journal retained" in it.message.orEmpty() })
    }

    @Test
    fun rollbackNeverDeletesAReplacementParent() {
        val parent = root.resolve("created")
        var foreign: Any? = null
        val error = assertThrows(IOException::class.java) {
            publish(mapOf(parent.resolve("child") to "planned")) { step, path ->
                if (step == "parent") {
                    Files.move(path, root.resolve("saved"))
                    foreign = key(Files.createDirectory(path))
                    throw IOException("identity read failed")
                }
            }
        }
        assertTrue(error.suppressed.isNotEmpty())
        assertEquals(foreign, key(parent))
    }

    @Test
    fun irreversibleCleanupFailureDoesNotReconstructFilesOrDeleteForeignBackup() {
        val one = Files.writeString(root.resolve("one"), "first")
        val two = Files.writeString(root.resolve("two"), "second")
        val error = assertThrows(IOException::class.java) {
            publish(linkedMapOf(one to "A", two to "B")) { step, journal ->
                if (step == "committed") {
                    val backup = journal.resolve("original-1")
                    Files.move(backup, root.resolve("saved"))
                    Files.writeString(backup, "foreign")
                }
            }
        }
        assertTrue("committed" in error.message.orEmpty())
        assertEquals("A", Files.readString(one))
        assertEquals("B", Files.readString(two))
        assertEquals("foreign", Files.readString(journal().resolve("original-1")))
        assertFalse(Files.exists(journal().resolve("original-0")))
    }

    @Test
    fun directoryRetirementIsRecoverableEvenWhenTheMoveThrowsAfterCompletion() {
        val dir = Files.createDirectories(root.resolve("src/main/resources/data"))
        val nested = Files.createDirectory(dir.resolve("nested"))
        val ids = listOf(key(dir), key(nested))
        val plan = Forge1165To1122StagedWorkspace(afterEffect = { step, path ->
            if (step == "retire" && path.fileName.toString() == "directory-1") throw IOException("retired")
        })
        plan.bind(root)
        plan.stagePruneEmptyDir(dir)
        assertThrows(IOException::class.java) { plan.commitIfClean() }
        assertEquals(ids, listOf(key(dir), key(nested)))
    }
}
