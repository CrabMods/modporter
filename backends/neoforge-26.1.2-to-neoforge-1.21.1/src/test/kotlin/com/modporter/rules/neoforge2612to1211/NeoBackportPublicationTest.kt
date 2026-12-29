package com.modporter.rules.neoforge2612to1211

import com.modporter.rules.neoforge2612to1211.NeoBackportPublication.Step
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NeoBackportPublicationTest {
    @TempDir
    lateinit var root: Path

    private fun snapshot() = Files.walk(root).use { paths ->
        paths.toList().associate { root.relativize(it) to if (Files.isDirectory(it)) null else Files.readAllBytes(it).toList() }
    }

    private fun interrupt(step: Step, index: Int) {
        var count = 0
        val restored = mutableListOf<String>()
        val buffer = NeoBackportStagingBuffer { current, path ->
            if (current == Step.RESTORE) restored.add(path.fileName.toString())
            if (current == step && ++count == index) throw IOException("injected fault")
        }
        val first = root.resolve("first.txt")
        first.writeText("original")
        buffer.stageTextWrite(first, "original", "replacement")
        buffer.stageTextWrite(root.resolve("new/sub/file"), "", "new", true)
        val binary = root.resolve("binary")
        Files.write(binary, byteArrayOf(0, -1))
        buffer.stageBinaryWrite(binary, byteArrayOf(4), true)
        for (dir in listOf("a/items", "b/items")) {
            val old = root.resolve(dir).createDirectories().resolve("old.json")
            old.writeText(dir)
            buffer.stageDelete(old, dir, "items")
        }
        val before = snapshot()
        assertFailsWith<IOException> { buffer.commit(root) }
        assertEquals(index, count)
        assertEquals(before, snapshot())
        if (step == Step.WRITE) assertEquals(listOf("first.txt"), restored)
        if (step == Step.DELETE) assertEquals(listOf("old.json", "binary", "file", "first.txt"), restored)
    }

    @Test
    fun racedNewDestinationIsNeverReplacedOrRemoved() {
        val target = root.resolve("new")
        val buffer = NeoBackportStagingBuffer { step, path ->
            if (step == Step.LINK) Files.createFile(path).writeText("external")
        }
        buffer.stageTextWrite(target, "", "output", true)
        assertFailsWith<java.nio.file.FileAlreadyExistsException> { buffer.commit(root) }
        assertEquals("external", target.readText())
        assertEquals(listOf(target), Files.list(root).use { it.toList() })
    }

    @Test
    fun racedDeletedDestinationRetainsBothExternalFileAndRecoveryCopy() {
        val target = root.resolve("removed")
        target.writeText("original")
        val buffer = NeoBackportStagingBuffer { step, path ->
            if (step == Step.DELETED) throw IOException("force rollback")
            if (step == Step.LINK) Files.createFile(path).writeText("external")
        }
        buffer.stageDelete(target, "original")
        assertFailsWith<NeoBackportPublication.IncompleteRecovery> { buffer.commit(root) }
        assertEquals("external", target.readText())
        val backup = Files.list(root).use { it.toList().single { path -> path != target } }
        assertTrue(backup.fileName.toString().startsWith(".modporter-recovery-"))
        assertEquals("original", backup.readText())
    }

    @Test
    fun itemEditBetweenPlanningAndStagingCannotBecomeDeletionBaseline() {
        val assets = root.resolve("src/main/resources/assets/example")
        val item = assets.resolve("items").createDirectories().resolve("tool.json")
        val original = """{"model":{"type":"minecraft:model","model":"example:item/tool"}}"""
        item.writeText(original)
        assets.resolve("models/item").createDirectories().resolve("tool.json").writeText("{}")
        val plan = NeoBackportItemModelResources.plan(root)
        item.writeText("external")
        val buffer = NeoBackportStagingBuffer()
        val before = plan.restorableItemJsons.getValue(item)
        assertEquals(original, before)
        buffer.stageDelete(item, before, "items")
        assertFailsWith<IllegalArgumentException> { buffer.commit(root) }
        assertEquals("external", item.readText())
    }

    @Test fun directoryIdentityFailureAfterCreation() = interrupt(Step.CREATED, 2)
    @Test fun replacementMoveCompletedBeforeFailure() = interrupt(Step.WRITTEN, 1)
    @Test fun newFileMoveCompletedBeforeFailure() = interrupt(Step.WRITTEN, 2)
    @Test fun deleteCompletedBeforeFailure() = interrupt(Step.DELETED, 2)
    @Test fun pruneCompletedBeforeFailure() = interrupt(Step.PRUNED, 2)

    @Test
    fun substitutedDirectoryIsNeverRemoved() {
        val buffer = NeoBackportStagingBuffer { step, path ->
            if (step == Step.CREATED) {
                Files.move(path, root.resolve("saved"))
                Files.createDirectory(path)
                path.resolve("sentinel").writeText("external")
                throw IOException("post-create conflict")
            }
        }
        buffer.stageTextWrite(root.resolve("new/file"), "", "output", true)
        assertFailsWith<NeoBackportPublication.IncompleteRecovery> { buffer.commit(root) }
        assertEquals("external", root.resolve("new/sentinel").readText())
    }

    @Test fun secondWriteRestoresFirstAndRemovesNewDirectories() = interrupt(Step.WRITE, 2)
    @Test fun lastDeleteRestoresBinaryTextAndDeletedFiles() = interrupt(Step.DELETE, 2)
    @Test fun pruneFailureRestoresRemovedDirectories() = interrupt(Step.PRUNE, 2)
    @Test fun preparationFailureLeavesNoTemporaryFiles() = interrupt(Step.PREPARE, 4)

    @Test
    fun failedRestorationRetainsTheOriginalBytes() {
        val first = root.resolve("first")
        first.writeText("original")
        val buffer = NeoBackportStagingBuffer { step, path ->
            if (step == Step.RESTORE || step == Step.WRITE && path != first) throw IOException("private $root")
        }
        buffer.stageTextWrite(first, "original", "changed")
        buffer.stageTextWrite(root.resolve("second"), "", "other", true)
        val result = NeoBackportCommitGatePass(buffer).apply(root)
        assertEquals(0, result.changeCount)
        assertTrue("Recovery incomplete" in result.refusals.single().reason)
        assertFalse(root.toString() in result.refusals.single().reason)
        val copy = Files.list(root).use { files -> files.filter { it.fileName.toString().startsWith(".modporter-recovery-") }.toList().single() }
        assertEquals("original", copy.readText())
    }

    @Test
    fun preflightRejectsInvalidAncestorsAndDriftBeforeCreatingDirectories() {
        val buffer = NeoBackportStagingBuffer()
        val blocker = root.resolve("not-a-directory")
        blocker.writeText("plain")
        buffer.stageTextWrite(root.resolve("nested/path/file"), "", "new", true)
        buffer.stageTextWrite(blocker.resolve("file"), "", "new", true)
        val before = snapshot()
        assertFailsWith<IllegalArgumentException> { buffer.commit(root) }
        assertEquals(before, snapshot())
        buffer.clear()
        buffer.stageDelete(blocker, "plain")
        blocker.writeText("newer")
        assertFailsWith<IllegalArgumentException> { buffer.commit(root) }
        assertEquals("newer", blocker.readText())
    }
}
