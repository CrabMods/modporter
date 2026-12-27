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
        // Exclusive creation also keeps another publisher out while recovery is pending.
        // Keep staging and any retained backups outside the packaged resource tree.
        val transaction = Files.createDirectory(root.resolve(".modporter-fabric1165.lock"))
        val staged = linkedMapOf<Path, Path>()
        val backups = linkedMapOf<Path, Path>()
        val created = mutableListOf<Path>()
        val published = linkedMapOf<Path, ReviewedFile>()
        val order = outputs.keys.sortedBy { outputs[it] == null }
        try {
            for ((path, text) in outputs) {
                if (text == null) continue
                val tmp = transaction.resolve("stage-" + staged.size)
                staged[path] = tmp
                Files.writeString(tmp, text, CREATE_NEW)
            }
            verify()
            for (path in order) {
                if (Files.notExists(path.parent, NOFOLLOW_LINKS)) {
                    require(path.parent.parent.toRealPath() == path.parent.parent) { "Output ancestor changed" }
                    created.add(Files.createDirectory(path.parent))
                }
                require(Files.isDirectory(path.parent, NOFOLLOW_LINKS) && path.parent.toRealPath() == path.parent) {
                    "Output parent changed during publication"
                }
                val original = inputs[path]
                if (original != null) {
                    require(original.matches(path)) { "Reviewed input changed before publication" }
                    val backup = transaction.resolve("original-" + backups.size + "-" + path.fileName + ".bak")
                    moveOriginal(path, backup)
                    backups[path] = backup
                    // Check what the rename actually captured, even if an editor saved
                    // between the preceding check and the move. Never unlink by source name.
                    require(original.matches(backup)) { "Reviewed input changed during publication" }
                }
                val tmp = staged[path] ?: continue
                val candidate = ReviewedFile.read(tmp)
                require(candidate.text() == outputs.getValue(path)) { "Staged output changed" }
                // Atomic create-if-absent. ATOMIC_MOVE alone can replace a racing destination.
                Files.createLink(path, tmp)
                published[path] = candidate
            }
            for ((path, original) in inputs) {
                require(original.matches(backups[path] ?: path)) { "Reviewed input changed before commit" }
            }
            for ((path, candidate) in published) {
                require(candidate.matches(path)) { "Published output changed before commit" }
            }
            verifyPublishedLayout(created)
        } catch (failure: Exception) {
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
            recover { Files.delete(transaction) }
            throw failure
        }

        // Publication is committed. No cleanup exception may turn it into a zero-edit failure.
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
        if (warnings.isEmpty()) clean(transaction) { Files.delete(transaction) }
        return warnings
    }
}
