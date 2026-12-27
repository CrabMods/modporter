package com.modporter.rules.fabric1165toforge1165

import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.attribute.BasicFileAttributes

internal class ReviewedFile private constructor(private val key: Any, private val bytes: ByteArray) {
    fun text() = bytes.decodeToString(throwOnInvalidSequence = true)

    fun matches(path: Path): Boolean {
        val current = read(path)
        return current.key == key && current.bytes.contentEquals(bytes)
    }

    companion object {
        fun read(path: Path): ReviewedFile {
            fun identity(): Any {
                val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                require(attrs.isRegularFile && path.toRealPath() == path) { "Expected a physical regular file" }
                return requireNotNull(attrs.fileKey()) { "Filesystem cannot prove file identity" }
            }
            val key = identity()
            val bytes = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readBytes() }
            require(key == identity()) { "File replaced while reading" }
            return ReviewedFile(key, bytes)
        }
    }
}

internal class Publication(
    private val moveOriginal: (Path, Path) -> Unit = { path, backup -> Files.move(path, backup, ATOMIC_MOVE) },
    private val deleteBackup: (Path) -> Unit = { Files.delete(it) },
) {
    fun commit(
        root: Path,
        inputs: Map<Path, ReviewedFile>,
        outputs: Map<Path, String?>,
        verify: () -> Unit,
        verifyPublishedLayout: (List<Path>) -> Unit,
    ): List<ReportNote> {
        // Refusals and destination checks must leave even the project directory timestamp intact.
        verify()
        val transaction = Transaction(root, inputs, outputs)
        val missingParents = transaction.preflight()
        // Exclusive acquisition is outside rollback. A pre-existing journal belongs to someone else.
        Files.createDirectory(transaction.directory)
        try {
            transaction.stage()
            transaction.publish(missingParents, verify, verifyPublishedLayout)
        } catch (failure: Exception) {
            transaction.rollback(failure)
            throw failure
        }
        return transaction.cleanupCommitted()
    }

    private inner class Transaction(
        private val root: Path,
        private val inputs: Map<Path, ReviewedFile>,
        private val outputs: Map<Path, String?>,
    ) {
        val directory = root.resolve(".modporter-fabric1165.lock")
        private val order = outputs.keys.sortedBy { outputs[it] == null }
        private val staged = linkedMapOf<Path, Path>()
        private val backups = linkedMapOf<Path, Path>()
        private val created = mutableListOf<Path>()
        private val published = linkedMapOf<Path, ReviewedFile>()

        private fun physicalDirectory(path: Path) {
            require(Files.isDirectory(path, NOFOLLOW_LINKS) && path.toRealPath() == path) {
                "Expected a physical output directory"
            }
        }

        fun preflight(): Set<Path> {
            physicalDirectory(root)
            val missing = linkedSetOf<Path>()
            for ((path, text) in outputs) {
                require(path.startsWith(root) && path != root && path.normalize() == path && !path.startsWith(directory)) {
                    "Invalid publication destination"
                }
                require(path in inputs || (text != null && Files.notExists(path, NOFOLLOW_LINKS))) {
                    "Unreviewed removal or occupied output"
                }
                val parent = path.parent
                if (Files.notExists(parent, NOFOLLOW_LINKS)) {
                    physicalDirectory(parent.parent)
                    missing.add(parent)
                } else {
                    physicalDirectory(parent)
                }
            }
            return missing
        }

        fun stage() {
            for ((path, text) in outputs) {
                if (text == null) continue
                val tmp = directory.resolve("stage-" + staged.size)
                Files.newBufferedWriter(tmp, CREATE_NEW).use { writer ->
                    // Journal only a file we created, including on a partial write or close failure.
                    staged[path] = tmp
                    writer.write(text)
                }
            }
        }

        private fun createParents(missing: Set<Path>) {
            for (parent in missing) {
                physicalDirectory(parent.parent)
                created.add(Files.createDirectory(parent))
            }
        }

        fun publish(missingParents: Set<Path>, verify: () -> Unit, verifyPublishedLayout: (List<Path>) -> Unit) {
            // Recheck under the lock and review the entire staged set before the first visible edit.
            verify()
            val candidates = staged.mapValues { (path, tmp) ->
                val candidate = ReviewedFile.read(tmp)
                require(candidate.text() == outputs.getValue(path)) { "Staged output changed" }
                candidate
            }
            createParents(missingParents)
            for (path in order) {
                physicalDirectory(path.parent)
                val original = inputs[path]
                if (original != null) {
                    require(original.matches(path)) { "Reviewed input changed before publication" }
                    val backup = directory.resolve("original-" + backups.size + "-" + path.fileName + ".bak")
                    moveOriginal(path, backup)
                    backups[path] = backup
                    // Check what the rename actually captured, even if an editor saved
                    // between the preceding check and the move. Never unlink by source name.
                    require(original.matches(backup)) { "Reviewed input changed during publication" }
                }
                if (outputs.getValue(path) == null) continue
                val tmp = staged.getValue(path)
                val candidate = candidates.getValue(path)
                require(candidate.matches(tmp)) { "Staged file changed during publication" }
                // Atomic create-if-absent. ATOMIC_MOVE alone can replace a racing destination.
                Files.createLink(path, tmp)
                published[path] = candidate
            }
            for ((path, original) in inputs) {
                val reviewed = if (path in outputs) backups.getValue(path) else path
                require(original.matches(reviewed)) { "Reviewed input changed before commit" }
            }
            for ((path, candidate) in published) {
                require(candidate.matches(path)) { "Published output changed before commit" }
            }
            verifyPublishedLayout(created)
        }

        fun rollback(failure: Exception) {
            fun recover(action: () -> Unit) {
                try {
                    action()
                } catch (error: Exception) {
                    failure.addSuppressed(error)
                }
            }
            for (path in order.asReversed()) {
                published[path]?.let { candidate ->
                    recover {
                        require(candidate.matches(path)) { "Cannot roll back an externally edited output" }
                        Files.delete(path)
                    }
                }
                // Do not overwrite an editor's new file or remove a backup if restoration fails.
                backups[path]?.let { backup -> recover { Files.move(backup, path) } }
            }
            for (tmp in staged.values) recover { Files.deleteIfExists(tmp) }
            for (dir in created.asReversed()) recover { Files.delete(dir) }
            recover { Files.delete(directory) }
        }

        // A cleanup failure cannot turn a committed migration into a zero-edit failure.
        fun cleanupCommitted(): List<ReportNote> {
            val warnings = mutableListOf<ReportNote>()
            fun clean(path: Path, original: Path? = null, action: () -> Unit) {
                try {
                    action()
                } catch (error: Exception) {
                    val relative = root.relativize(path).joinToString("/")
                    val owner = if (original == null) "" else " for " + root.relativize(original).joinToString("/")
                    warnings += ReportNote("Cleanup warnings",
                        "Migration committed. Retained $relative$owner (" + error.javaClass.simpleName + ").")
                }
            }
            for (tmp in staged.values) clean(tmp) { Files.delete(tmp) }
            for ((path, backup) in backups) clean(backup, path) {
                require(inputs.getValue(path).matches(backup)) { "Backup changed after commit" }
                deleteBackup(backup)
            }
            if (warnings.isEmpty()) clean(directory) { Files.delete(directory) }
            return warnings
        }
    }
}
