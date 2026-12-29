package com.modporter.rules.fabric1182toforge1182

import com.modporter.core.pipeline.ReportNote
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.attribute.BasicFileAttributes

// A filename, size or timestamp alone cannot distinguish a same-byte replacement.
internal class ReviewedFile private constructor(private val key: Any, private val bytes: ByteArray) {
    val text get() = bytes.decodeToString(throwOnInvalidSequence = true)

    fun matches(path: Path): Boolean =
        identity(path) == key && bytes.contentEquals(contents(path)) && identity(path) == key

    fun verify(path: Path) {
        if (!matches(path)) throw FileIdentityOrContentChanged()
    }

    companion object {
        private fun identity(path: Path): Any {
            val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (!attributes.isRegularFile || path.toRealPath() != path) throw IOException("Non-physical input")
            return attributes.fileKey() ?: throw MissingFileIdentity()
        }

        private fun contents(path: Path) = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readBytes() }

        fun read(path: Path): ReviewedFile {
            val key = identity(path)
            val bytes = contents(path)
            if (identity(path) != key) throw FileIdentityOrContentChanged()
            return ReviewedFile(key, bytes)
        }
    }
}

internal class MissingFileIdentity : IOException()
internal class FileIdentityOrContentChanged : IOException()

internal class Publication(
    private val beforePublish: (Path) -> Unit = {},
    private val deleteBackup: (Path) -> Unit = { Files.delete(it) },
) {
    fun publish(
        root: Path,
        inputs: Map<Path, ReviewedFile>,
        outputs: Map<Path, String?>,
        verify: () -> Unit,
        verifyInventory: (Set<Path>) -> Unit,
        visiting: (Path) -> Unit,
    ): List<ReportNote> {
        for (path in inputs.keys + outputs.keys) checkProjectPath(root, path)
        require(outputs.all { (path, text) -> text != null || path in inputs }) { "Unreviewed retirement" }
        // Exclusive creation is the project lock. Never reuse or clear a pre-existing journal.
        visiting(root)
        val journal = Files.createDirectory(root.resolve(".modporter-1182.transaction"))
        val staged = linkedMapOf<Path, Path>()
        val backups = linkedMapOf<Path, Path>()
        val created = mutableListOf<Path>()
        val published = linkedMapOf<Path, ReviewedFile>()
        // Publish new names first so a filesystem lacking hard links fails
        // before any original is moved. Retirement is always last.
        val order = outputs.keys.sortedBy { path ->
            when {
                outputs[path] == null -> 2
                path in inputs -> 1
                else -> 0
            }
        }
        try {
            for ((index, path) in order.withIndex()) {
                val text = outputs[path] ?: continue
                visiting(path)
                val tmp = journal.resolve("$index.tmp")
                Files.newOutputStream(tmp, CREATE_NEW).use { stream ->
                    staged[path] = tmp
                    stream.write(text.toByteArray())
                }
            }
            // Staging may have taken arbitrarily long. Repeat the inventory under the lock.
            verify()
            for ((index, path) in order.withIndex()) {
                visiting(path)
                beforePublish(path)
                checkProjectPath(root, path)
                if (outputs[path] == null) verifyInventory(published.keys - inputs.keys)
                if (Files.notExists(path.parent, NOFOLLOW_LINKS)) {
                    check(path.parent.parent.toRealPath() == path.parent.parent)
                    created.add(Files.createDirectory(path.parent))
                }
                check(path.parent.toRealPath() == path.parent)
                val original = inputs[path]
                if (original != null) {
                    original.verify(path)
                    // Claim the actual directory entry, then prove which file moved.
                    // Never unlink the live Fabric descriptor by pathname alone.
                    val backup = journal.resolve("$index.bak")
                    Files.move(path, backup, ATOMIC_MOVE)
                    backups[path] = backup
                    original.verify(backup)
                }
                val tmp = staged[path]
                if (tmp != null) {
                    val replacement = ReviewedFile.read(tmp)
                    check(replacement.text == outputs[path])
                    // Atomic create-if-absent, including the gap after an original moved.
                    Files.createLink(path, tmp)
                    published[path] = replacement
                    replacement.verify(path)
                } else {
                    check(original != null && Files.notExists(path, NOFOLLOW_LINKS))
                }
            }
            // Also catch changes through open file handles and edits to untouched data.
            for ((path, original) in inputs) {
                visiting(path)
                original.verify(backups[path] ?: path)
            }
            for ((path, replacement) in published) {
                visiting(path)
                replacement.verify(path)
            }
            for ((path, text) in outputs) if (text == null) {
                visiting(path)
                check(Files.notExists(path, NOFOLLOW_LINKS))
            }
        } catch (failure: Exception) {
            fun recover(action: () -> Unit) {
                try {
                    action()
                } catch (problem: Exception) {
                    failure.addSuppressed(problem)
                }
            }
            for ((index, path) in order.asReversed().withIndex()) recover {
                published[path]?.let { replacement ->
                    replacement.verify(path)
                    val removed = journal.resolve("$index.undo")
                    Files.move(path, removed, ATOMIC_MOVE)
                    try {
                        replacement.verify(removed)
                    } catch (changed: Exception) {
                        // An editor won the race. Restore their file without replacing
                        // anything else and leave our original in the journal.
                        Files.createLink(path, removed)
                        Files.delete(removed)
                        throw changed
                    }
                    Files.delete(removed)
                }
                backups[path]?.let { backup ->
                    checkProjectPath(root, path)
                    Files.createLink(path, backup)
                    Files.delete(backup)
                }
            }
            for (tmp in staged.values) recover { Files.delete(tmp) }
            for (dir in created.asReversed()) recover { Files.delete(dir) }
            recover { Files.delete(journal) }
            throw failure
        }

        // Committed. No cleanup error can turn a successful publication into zero edits.
        val warnings = mutableListOf<ReportNote>()
        fun cleanup(file: Path, original: Path? = null, action: () -> Unit) {
            try {
                action()
            } catch (problem: Exception) {
                val relative = root.relativize(file).joinToString("/")
                val owner = original?.let { " for " + root.relativize(it).joinToString("/") }.orEmpty()
                warnings += ReportNote("Cleanup warnings",
                    "Migration committed. Inspect $relative$owner after cleanup failed (${problem.javaClass.simpleName}).")
            }
        }
        for ((path, backup) in backups) cleanup(backup, path) {
            inputs.getValue(path).verify(backup)
            deleteBackup(backup)
        }
        for (tmp in staged.values) cleanup(tmp) { Files.delete(tmp) }
        if (warnings.isEmpty()) cleanup(journal) { Files.delete(journal) }
        return warnings
    }
}
