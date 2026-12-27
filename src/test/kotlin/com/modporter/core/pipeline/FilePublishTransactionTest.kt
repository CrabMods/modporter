package com.modporter.core.pipeline

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FilePublishTransactionTest {

    @TempDir
    lateinit var tempDir: Path

    private fun isPosix(path: Path): Boolean =
        "posix" in path.fileSystem.supportedFileAttributeViews()

    private fun snapshotTree(root: Path): Map<String, Pair<String?, ByteArray?>> {
        val out = sortedMapOf<String, Pair<String?, ByteArray?>>()
        Files.walk(root).use { stream ->
            stream.forEach { p ->
                if (p == root) return@forEach
                val rel = root.relativize(p).toString().replace('\\', '/')
                val mode = if (isPosix(p)) {
                    PosixFilePermissions.toString(Files.getPosixFilePermissions(p))
                } else null
                val bytes = if (Files.isRegularFile(p)) Files.readAllBytes(p) else null
                out[rel] = mode to bytes
            }
        }
        return out
    }

    private fun assertTreesEqual(expected: Map<String, Pair<String?, ByteArray?>>, actual: Map<String, Pair<String?, ByteArray?>>) {
        assertEquals(expected.keys, actual.keys, "Tree paths differ")
        for (k in expected.keys) {
            val (em, eb) = expected.getValue(k)
            val (am, ab) = actual.getValue(k)
            assertEquals(em, am, "Permissions differ on $k")
            if (eb == null) {
                assertNull(ab, "Expected directory on $k")
            } else {
                assertNotNull(ab, "Expected file on $k")
                assertTrue(eb.contentEquals(ab), "Bytes differ on $k")
            }
        }
    }

    private fun prepareFixture(name: String): Triple<Path, Path, Map<String, Pair<String?, ByteArray?>>> {
        val project = tempDir.resolve("$name-project").also { Files.createDirectories(it) }
        val backupTmp = tempDir.resolve("$name-tmp").also { Files.createDirectories(it) }
        Files.createDirectories(project.resolve("src/pkg"))
        val a = project.resolve("src/pkg/Alpha.java")
        val b = project.resolve("src/pkg/Beta.java")
        val props = project.resolve("gradle.properties")
        val obsolete = project.resolve("src/pkg/Obsolete.java")
        val gradlew = project.resolve("gradlew")
        Files.write(a, "package pkg;\r\nclass Alpha { int x = 1; }\r\n".toByteArray(UTF_8))
        Files.write(b, "package pkg;\r\nclass Beta { int y = 2; }\r\n".toByteArray(UTF_8))
        Files.write(props, "minecraft_version=1.21.1\r\nloader_version=0.18.4\r\n".toByteArray(UTF_8))
        Files.write(obsolete, "package pkg;\nclass Obsolete {}\n".toByteArray(UTF_8))
        Files.write(gradlew, "#!/bin/sh\necho hi\n".toByteArray(UTF_8))
        if (isPosix(project)) {
            Files.setPosixFilePermissions(a, PosixFilePermissions.fromString("rw-r-----"))
            Files.setPosixFilePermissions(b, PosixFilePermissions.fromString("rw-r--r--"))
            Files.setPosixFilePermissions(props, PosixFilePermissions.fromString("rw-r--r--"))
            Files.setPosixFilePermissions(obsolete, PosixFilePermissions.fromString("rw-r-----"))
            Files.setPosixFilePermissions(gradlew, PosixFilePermissions.fromString("rw-r--r--"))
        }
        return Triple(project, backupTmp, snapshotTree(project))
    }

    private fun buildPlan(project: Path): FilePublishPlan {
        val a = project.resolve("src/pkg/Alpha.java")
        val b = project.resolve("src/pkg/Beta.java")
        val added1 = project.resolve("src/pkg/compat/GeneratedOne.java")
        val added2 = project.resolve("src/pkg/compat/sub/GeneratedTwo.java")
        val props = project.resolve("gradle.properties")
        val obsolete = project.resolve("src/pkg/Obsolete.java")
        val gradlew = project.resolve("gradlew")
        val writes = linkedMapOf(
            a to "package pkg;\r\nclass Alpha { int x = 2; }\r\n".toByteArray(UTF_8),
            added1 to "package pkg.compat;\r\nclass GeneratedOne {}\r\n".toByteArray(UTF_8),
            added2 to "package pkg.compat.sub;\r\nclass GeneratedTwo {}\r\n".toByteArray(UTF_8),
            b to "package pkg;\r\nclass Beta { int y = 3; }\r\n".toByteArray(UTF_8),
            props to "minecraft_version=26.1.2\r\nloader_version=0.19.5\r\n".toByteArray(UTF_8),
        )
        return FilePublishPlan(
            root = project,
            writes = writes,
            deletes = linkedSetOf(obsolete),
            executables = linkedSetOf(gradlew),
        )
    }

    @Test
    fun `mid-flush write fault rolls back modified added deleted files created dirs and permissions cleanly`() {
        val (project, backupTmp, before) = prepareFixture("mid-fault")
        val plan = buildPlan(project)
        val failTarget = project.resolve("gradle.properties")
        val tx = FilePublishTransaction.withObserver(backupTmp) { step, path ->
            if (step == FilePublishTransaction.StepKind.BEFORE_WRITE && path == failTarget) {
                throw IOException("Simulated mid-flush failure on $path")
            }
        }
        val outcome = tx.execute(plan)
        val rolledBack = assertIs<PublishOutcome.RolledBack>(outcome)
        assertTrue("gradle.properties" in rolledBack.error, rolledBack.error)
        assertTrue("rolled back cleanly" in rolledBack.error, rolledBack.error)
        assertFalse(project.toString() in rolledBack.error, "Must not leak host path: ${rolledBack.error}")
        assertTreesEqual(before, snapshotTree(project))
        assertFalse(Files.exists(project.resolve("src/pkg/compat")))
        assertTrue(Files.list(backupTmp).use { it.findAny().isEmpty }, "Backup dir must be cleaned up after clean rollback")

        // Same-directory retry must succeed cleanly and commit everything.
        val retry = FilePublishTransaction(backupTmp).execute(plan)
        assertEquals(PublishOutcome.Committed, retry)
        assertTrue(Files.isRegularFile(project.resolve("src/pkg/compat/sub/GeneratedTwo.java")))
        assertFalse(Files.exists(project.resolve("src/pkg/Obsolete.java")))
        assertTrue("26.1.2\r\n" in Files.readString(failTarget, UTF_8))
        if (isPosix(project)) {
            assertTrue(PosixFilePermission.OWNER_EXECUTE in Files.getPosixFilePermissions(project.resolve("gradlew")))
        }
        assertTrue(Files.list(backupTmp).use { it.findAny().isEmpty })
    }

    @Test
    fun `first write fault and last executable fault both leave zero residue`() {
        for (faultOn in listOf("first", "last-exec", "partial-stream")) {
            val (project, backupTmp, before) = prepareFixture("fault-$faultOn")
            val plan = buildPlan(project)
            val tx = FilePublishTransaction.withObserver(backupTmp) { step, path ->
                when (faultOn) {
                    "first" -> if (step == FilePublishTransaction.StepKind.BEFORE_WRITE && path.endsWith("Alpha.java")) {
                        throw IOException("first-write fault")
                    }
                    "last-exec" -> if (step == FilePublishTransaction.StepKind.BEFORE_EXECUTABLE && path.endsWith("gradlew")) {
                        throw IOException("last-executable fault")
                    }
                    "partial-stream" -> if (step == FilePublishTransaction.StepKind.AFTER_OPEN_WRITE && path.endsWith("Beta.java")) {
                        throw IOException("mid-stream disk full")
                    }
                }
            }
            val outcome = tx.execute(plan)
            if (faultOn == "first") {
                assertIs<PublishOutcome.Discarded>(outcome)
            } else {
                assertIs<PublishOutcome.RolledBack>(outcome)
            }
            assertTreesEqual(before, snapshotTree(project))
            assertTrue(Files.list(backupTmp).use { it.findAny().isEmpty })
        }
    }

    @Test
    fun `concurrent external edit during forward commit aborts without clobbering external edit`() {
        val (project, backupTmp, before) = prepareFixture("concurrent-forward")
        val plan = buildPlan(project)
        val target = project.resolve("src/pkg/Beta.java")
        val externalBytes = "package pkg;\r\nclass Beta { int externalEdit = 999; }\r\n".toByteArray(UTF_8)
        val tx = FilePublishTransaction.withObserver(backupTmp) { step, path ->
            if (step == FilePublishTransaction.StepKind.BEFORE_WRITE && path == target) {
                Files.write(target, externalBytes)
            }
        }
        val outcome = tx.execute(plan)
        val rolledBack = assertIs<PublishOutcome.RolledBack>(outcome)
        assertTrue("Concurrent modification detected" in rolledBack.error, rolledBack.error)
        // Beta.java keeps the external edit; every other file and directory is back to original!
        assertTrue(externalBytes.contentEquals(Files.readAllBytes(target)))
        assertFalse(Files.exists(project.resolve("src/pkg/compat")))
        assertTrue(before.getValue("src/pkg/Alpha.java").second!!.contentEquals(Files.readAllBytes(project.resolve("src/pkg/Alpha.java"))))
        assertTrue(Files.list(backupTmp).use { it.findAny().isEmpty })
    }

    @Test
    fun `rollback failure retains recovery backup preserves primary error and reports PARTIAL_OR_UNKNOWN`() {
        val (project, backupTmp, before) = prepareFixture("recovery-fail")
        val plan = buildPlan(project)
        val alpha = project.resolve("src/pkg/Alpha.java")
        val props = project.resolve("gradle.properties")
        val tx = FilePublishTransaction.withObserver(backupTmp) { step, path ->
            if (step == FilePublishTransaction.StepKind.BEFORE_WRITE && path == props) {
                throw IOException("Primary write failure on gradle.properties")
            }
            if (step == FilePublishTransaction.StepKind.BEFORE_ROLLBACK && path == alpha) {
                throw IOException("Simulated rollback restore failure")
            }
        }
        val batch = EditBatch()
        val result = batch.commitTransaction(PassResult("Publish", emptyList())) { tx.execute(plan) }
        assertEquals(PublicationStatus.PARTIAL_OR_UNKNOWN, batch.status)
        assertNull(batch.status.committedChanges(5))
        assertTrue(result.errors.any { "Primary write failure" in it }, result.errors.toString())
        assertTrue(result.errors.any { "Rollback did not complete cleanly" in it && "Alpha.java" in it }, result.errors.toString())
        assertTrue(result.errors.any { "<tmpdir>/modporter-recovery-" in it }, result.errors.toString())
        assertTrue(result.errors.none { project.toString() in it || backupTmp.toString() in it }, result.errors.toString())

        val recoveryDir = assertNotNull(batch.recoveryBackupDir)
        assertTrue(Files.isDirectory(recoveryDir))
        val manifestPath = recoveryDir.resolve("manifest.json")
        assertTrue(Files.isRegularFile(manifestPath))
        val manifest = Json.parseToJsonElement(Files.readString(manifestPath, UTF_8)).jsonObject
        assertTrue("Primary write failure" in manifest.getValue("primaryError").jsonPrimitive.content)
        val entries = manifest.getValue("entries").jsonArray
        val alphaEntry = entries.map { it.jsonObject }.first { it.getValue("relPath").jsonPrimitive.content == "src/pkg/Alpha.java" }
        val alphaBackup = recoveryDir.resolve(alphaEntry.getValue("backupFile").jsonPrimitive.content)
        assertTrue(before.getValue("src/pkg/Alpha.java").second!!.contentEquals(Files.readAllBytes(alphaBackup)))
        // Even though Alpha rollback failed, later items (GeneratedOne, GeneratedTwo, Beta) were still rolled back!
        assertFalse(Files.exists(project.resolve("src/pkg/compat")))
        assertTrue(before.getValue("src/pkg/Beta.java").second!!.contentEquals(Files.readAllBytes(project.resolve("src/pkg/Beta.java"))))
    }

    @Test
    fun `concurrent external edit during rollback is not clobbered and retains recovery backup`() {
        val (project, backupTmp, before) = prepareFixture("concurrent-rollback")
        val plan = buildPlan(project)
        val alpha = project.resolve("src/pkg/Alpha.java")
        val props = project.resolve("gradle.properties")
        val externalAlpha = "package pkg;\r\nclass Alpha { int fromUser = 42; }\r\n".toByteArray(UTF_8)
        val tx = FilePublishTransaction.withObserver(backupTmp) { step, path ->
            if (step == FilePublishTransaction.StepKind.BEFORE_WRITE && path == props) {
                // External editor modifies Alpha AFTER transaction wrote Alpha, right before props faults.
                Files.write(alpha, externalAlpha)
                throw IOException("Primary fault on gradle.properties")
            }
        }
        val outcome = tx.execute(plan)
        val partial = assertIs<PublishOutcome.PartialOrUnknown>(outcome)
        assertTrue(externalAlpha.contentEquals(Files.readAllBytes(alpha)), "External edit must NOT be clobbered")
        assertFalse(Files.exists(project.resolve("src/pkg/compat")), "Unaffected added files/dirs must still roll back")
        assertTrue(partial.errors.any { "Concurrent external edit detected on src/pkg/Alpha.java" in it }, partial.errors.toString())
        val recoveryDir = assertNotNull(partial.recoveryBackupDir)
        assertTrue(Files.isRegularFile(recoveryDir.resolve("manifest.json")))
        val alphaBackupBytes = Files.readAllBytes(recoveryDir.resolve("files/item-1.bak"))
        assertTrue(before.getValue("src/pkg/Alpha.java").second!!.contentEquals(alphaBackupBytes))
    }

    @Test
    fun `non-empty newly created directory is preserved when external file appears before rollback`() {
        val (project, backupTmp, _) = prepareFixture("nonempty-dir")
        val plan = buildPlan(project)
        val props = project.resolve("gradle.properties")
        val foreignFile = project.resolve("src/pkg/compat/user-note.txt")
        val tx = FilePublishTransaction.withObserver(backupTmp) { step, path ->
            if (step == FilePublishTransaction.StepKind.BEFORE_WRITE && path == props) {
                Files.writeString(foreignFile, "do not delete me", UTF_8)
                throw IOException("Primary fault on gradle.properties")
            }
        }
        val outcome = tx.execute(plan)
        val partial = assertIs<PublishOutcome.PartialOrUnknown>(outcome)
        assertTrue(Files.isRegularFile(foreignFile))
        assertEquals("do not delete me", Files.readString(foreignFile, UTF_8))
        assertFalse(Files.exists(project.resolve("src/pkg/compat/GeneratedOne.java")))
        assertFalse(Files.exists(project.resolve("src/pkg/compat/sub")))
        assertTrue(partial.errors.any { "no longer empty" in it }, partial.errors.toString())
        assertNotNull(partial.recoveryBackupDir)
    }

    @Test
    fun `preflight blocks read-only target and symlink before touching any file`() {
        val (project, backupTmp, before) = prepareFixture("preflight-readonly")
        val props = project.resolve("gradle.properties")
        if (isPosix(project)) {
            Files.setPosixFilePermissions(props, PosixFilePermissions.fromString("r--r--r--"))
        } else {
            assertTrue(props.toFile().setReadOnly())
        }
        try {
            val plan = buildPlan(project)
            val outcome = FilePublishTransaction(backupTmp).execute(plan)
            val discarded = assertIs<PublishOutcome.Discarded>(outcome)
            assertTrue("gradle.properties" in discarded.error, discarded.error)
            assertFalse(Files.exists(project.resolve("src/pkg/compat")))
            assertTrue(before.getValue("src/pkg/Alpha.java").second!!.contentEquals(Files.readAllBytes(project.resolve("src/pkg/Alpha.java"))))
            assertTrue(Files.list(backupTmp).use { it.findAny().isEmpty })
        } finally {
            if (isPosix(project)) {
                Files.setPosixFilePermissions(props, PosixFilePermissions.fromString("rw-r--r--"))
            } else {
                props.toFile().setWritable(true)
            }
        }
    }

    @Test
    fun `move and cleanupEmptyDirs roll back cleanly on mid-flush fault and prune on retry`() {
        val (project, backupTmp, _) = prepareFixture("move-cleanup")
        val oldRecipe = project.resolve("resources/data/demo/recipes/r1.json")
        Files.createDirectories(oldRecipe.parent)
        Files.write(oldRecipe, "{\"result\":{\"item\":\"minecraft:torch\"}}\r\n".toByteArray(UTF_8))
        val newRecipe = project.resolve("resources/data/demo/recipe/r1.json")
        val props = project.resolve("gradle.properties")
        val before = snapshotTree(project)

        val plan = FilePublishPlan(
            root = project,
            writes = linkedMapOf(
                newRecipe to "{\"result\":{\"id\":\"minecraft:torch\"}}\r\n".toByteArray(UTF_8),
                props to "minecraft_version=1.21.1\r\nloader_version=0.18.4\r\n".toByteArray(UTF_8),
            ),
            deletes = linkedSetOf(oldRecipe),
            cleanupEmptyDirs = linkedSetOf(oldRecipe.parent),
        )

        val failingTx = FilePublishTransaction.withObserver(backupTmp) { step, path ->
            if (step == FilePublishTransaction.StepKind.BEFORE_WRITE && path == props) {
                assertTrue(Files.isRegularFile(newRecipe))
                throw IOException("Mid-flush failure on gradle.properties")
            }
        }
        val rolledBack = assertIs<PublishOutcome.RolledBack>(failingTx.execute(plan))
        assertTrue("gradle.properties" in rolledBack.error, rolledBack.error)
        assertTreesEqual(before, snapshotTree(project))
        assertFalse(Files.exists(newRecipe.parent))
        assertTrue(Files.isRegularFile(oldRecipe))
        assertTrue(Files.list(backupTmp).use { it.findAny().isEmpty })

        val retry = FilePublishTransaction(backupTmp).execute(plan)
        assertEquals(PublishOutcome.Committed, retry)
        assertTrue(Files.isRegularFile(newRecipe))
        assertFalse(Files.exists(oldRecipe))
        assertFalse(Files.exists(oldRecipe.parent))
    }

    @Test
    fun `staged output isolates refusal and blocks reports inside source or output`() {
        val src = tempDir.resolve("staged-src").also { Files.createDirectories(it) }
        Files.writeString(src.resolve("file.txt"), "orig\n", UTF_8)
        val out = tempDir.resolve("nested/staged-out")

        kotlin.test.assertFailsWith<IllegalArgumentException> {
            ProjectCopy.checkReports(src, out, listOf(src.resolve("report.md")))
        }
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            ProjectCopy.checkReports(src, out, listOf(out.resolve("report.md")))
        }
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            val same = tempDir.resolve("same.md")
            ProjectCopy.checkReports(src, out, listOf(same, same))
        }
        ProjectCopy.checkReports(src, out, listOf(tempDir.resolve("ok.md"), tempDir.resolve("ok.json")))

        val refused = ProjectCopy.runStaged(src, out) { scratch ->
            Files.writeString(scratch.resolve("file.txt"), "mutated\n", UTF_8)
            val batch = EditBatch()
            val pass = batch.discard(PassResult("Validate", emptyList(), errors = listOf("refused")))
            PipelineResult(listOf(pass), dryRun = false)
        }
        assertEquals(PublicationStatus.DISCARDED, refused.publication)
        assertFalse(Files.exists(out.parent), "Refused staged run must not create missing output parents")
        assertEquals("orig\n", Files.readString(src.resolve("file.txt"), UTF_8))

        val committed = ProjectCopy.runStaged(src, out) { scratch ->
            Files.writeString(scratch.resolve("file.txt"), "ported\n", UTF_8)
            val batch = EditBatch()
            val pass = batch.commit(PassResult("Apply", emptyList())) {}
            PipelineResult(listOf(pass), dryRun = false)
        }
        assertEquals(PublicationStatus.COMMITTED, committed.publication)
        assertEquals("ported\n", Files.readString(out.resolve("file.txt"), UTF_8))
        assertEquals("orig\n", Files.readString(src.resolve("file.txt"), UTF_8))
    }
}
