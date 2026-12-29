package com.modporter.rules.fabric1192toforge1192

import com.modporter.core.pipeline.ReportNote
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.attribute.BasicFileAttributes

private class InputDrift(val path: Path) : IOException("Reviewed file identity or bytes changed")

/** The text consumed by a rule and the bytes checked at publication share one read. */
internal class ReviewedFile private constructor(private val identity: Any, private val bytes: ByteArray) {
    val text: String get() = bytes.decodeToString(throwOnInvalidSequence = true)

    fun verify(path: Path) {
        if (key(path) != identity || !Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readBytes() }.contentEquals(bytes) || key(path) != identity) {
            throw InputDrift(path)
        }
    }

    companion object {
        private fun key(path: Path): Any {
            val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            require(attrs.isRegularFile && path.toRealPath() == path) { "Expected a physical regular file" }
            return requireNotNull(attrs.fileKey()) { "Filesystem does not expose stable file identities" }
        }

        fun capture(path: Path): ReviewedFile {
            val identity = key(path)
            val bytes = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readBytes() }
            require(key(path) == identity) { "File replaced while reading" }
            return ReviewedFile(identity, bytes)
        }
    }
}

internal class PublicationFailure(val errors: List<String>, cause: Exception) : IOException(errors.first(), cause)

internal class ProjectTransaction(
    private val beforePublish: (Path) -> Unit = {},
    private val deleteBackup: (Path) -> Unit = { Files.delete(it) },
    private val beforeUndo: (Path) -> Unit = {},
) {
    fun publish(
        root: Path, inputs: Map<Path, ReviewedFile>, outputs: Map<Path, String?>,
        verifyPlan: (Map<Path, ReviewedFile>, List<Path>) -> Unit,
    ): List<ReportNote> {
        // Exclusive create is the project lock. Never reuse or remove another
        // writer's staging directory, even after a crash or incomplete recovery.
        val work = root.resolve(".modporter-f2f-1192")
        val staged = linkedMapOf<Path, Path>()
        val backups = linkedMapOf<Path, Path>()
        val created = mutableListOf<Path>()
        val published = linkedMapOf<Path, ReviewedFile>()
        fun relative(path: Path) = root.relativize(path).joinToString("/")
        try {
            for (path in inputs.keys + outputs.keys) checkProjectPath(root, path)
            require(outputs.all { (path, text) -> text != null || path in inputs }) { "Unreviewed retirement" }
            require(root.toRealPath() == root)
            Files.createDirectory(work)
        } catch (failure: Exception) {
            throw PublicationFailure(listOf("Cannot acquire ${relative(work)} (${failure.javaClass.simpleName})"), failure)
        }

        var current = work
        try {
            for ((path, text) in outputs) {
                current = path
                if (text == null) {
                    require(path in inputs)
                    continue
                }
                val tmp = work.resolve("${staged.size}.tmp")
                Files.newOutputStream(tmp, java.nio.file.StandardOpenOption.CREATE_NEW).use { stream ->
                    staged[path] = tmp
                    stream.write(text.toByteArray())
                }
            }
            // Both publication and non-overwriting recovery require hard links.
            // Prove support before moving the first original out of the tree.
            current = work
            val probe = Files.createLink(work.resolve("link-probe"), staged.values.first())
            Files.delete(probe)
            // Staging can take time. Repeat the full review under the lock,
            // then check each original again on both sides of the atomic move.
            verifyPlan(published, created)
            for (path in outputs.keys.sortedBy { outputs[it] == null }) {
                current = path
                beforePublish(path)
                checkProjectPath(root, path)
                // Retirement is the last destructive step. Include edits and
                // additions made while the earlier outputs were being linked.
                if (outputs.getValue(path) == null) verifyPlan(published, created)
                if (Files.notExists(path.parent, NOFOLLOW_LINKS)) {
                    require(path.parent.parent.toRealPath() == path.parent.parent)
                    created.add(Files.createDirectory(path.parent))
                }
                require(path.parent.toRealPath() == path.parent)
                inputs[path]?.let { original ->
                    original.verify(path)
                    val backup = work.resolve("${backups.size}-${path.fileName}.bak")
                    require(Files.notExists(backup, NOFOLLOW_LINKS))
                    Files.move(path, backup, ATOMIC_MOVE)
                    backups[path] = backup
                    original.verify(backup)
                }
                staged[path]?.let { tmp ->
                    val replacement = ReviewedFile.capture(tmp)
                    require(replacement.text == outputs.getValue(path))
                    // A hard link publishes without replacing a racing editor's
                    // file. The staged name also pins the identity for rollback.
                    Files.createLink(path, tmp)
                    published[path] = replacement
                }
            }
            for ((path, original) in inputs) {
                current = path
                original.verify(backups[path] ?: path)
                if (path in outputs && outputs[path] == null) require(Files.notExists(path, NOFOLLOW_LINKS))
            }
            for ((path, replacement) in published) {
                current = path
                replacement.verify(path)
            }
        } catch (failure: Exception) {
            val reason = if (failure is InputDrift) {
                "Reviewed file identity or bytes changed at ${relative(failure.path)}"
            } else {
                "Publication aborted at ${relative(current)} (${failure.javaClass.simpleName})"
            }
            val errors = mutableListOf(reason)
            fun recover(path: Path, action: () -> Unit) {
                try {
                    action()
                } catch (error: Exception) {
                    errors.add("Recovery failed at ${relative(path)} (${error.javaClass.simpleName})")
                }
            }
            for ((index, entry) in published.entries.reversed().withIndex()) {
                val (path, replacement) = entry
                val undo = work.resolve("$index-${path.fileName}.undo")
                recover(path) {
                    replacement.verify(path)
                    require(Files.notExists(undo, NOFOLLOW_LINKS))
                    beforeUndo(path)
                    checkProjectPath(root, path)
                    Files.move(path, undo, ATOMIC_MOVE)
                    // A save can win between the live check and the move.
                    // Only unlink a verified publication in private storage.
                    try {
                        replacement.verify(undo)
                    } catch (changed: Exception) {
                        recover(undo) {
                            Files.createLink(path, undo)
                            Files.delete(undo)
                        }
                        throw changed
                    }
                    Files.delete(undo)
                }
            }
            for ((path, backup) in backups.entries.reversed()) recover(backup) {
                // Restore the actual moved file, including any intervening edit.
                // On a collision keep the backup for recovery, never overwrite.
                checkProjectPath(root, path)
                Files.createLink(path, backup)
                Files.delete(backup)
            }
            for (tmp in staged.values) recover(tmp) { Files.delete(tmp) }
            for (dir in created.asReversed()) recover(dir) { Files.delete(dir) }
            recover(work) { Files.delete(work) }
            throw PublicationFailure(errors, failure)
        }

        // Committed. No cleanup error can change the reported outcome.
        val warnings = mutableListOf<ReportNote>()
        fun cleanup(path: Path, action: () -> Unit) {
            try {
                action()
            } catch (error: Exception) {
                warnings.add(ReportNote("Cleanup warnings",
                    "Migration committed. Retained ${relative(path)} (${error.javaClass.simpleName})."))
            }
        }
        for (tmp in staged.values) cleanup(tmp) { Files.delete(tmp) }
        for ((path, backup) in backups) cleanup(backup) {
            inputs.getValue(path).verify(backup)
            deleteBackup(backup)
        }
        if (warnings.isEmpty()) cleanup(work) { Files.delete(work) }
        return warnings
    }
}
