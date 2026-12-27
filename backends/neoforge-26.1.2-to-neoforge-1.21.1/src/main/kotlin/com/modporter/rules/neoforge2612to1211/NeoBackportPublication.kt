package com.modporter.rules.neoforge2612to1211

import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** One project, one ordered publication. No destination is opened for writing. */
internal class NeoBackportPublication(
    project: Path,
    private val checkpoint: (Step, Path) -> Unit
) {
    enum class Step { PREPARE, WRITE, DELETE, PRUNE, RESTORE }
    class IncompleteRecovery(cause: Exception) : Exception("Incomplete publication recovery", cause)

    private class Entry(val path: Path, val before: ByteArray?, val after: ByteArray?, val prune: Boolean) {
        var recovery: Path? = null
        var replacement: Path? = null
    }

    private val root = project.toAbsolutePath().normalize()
    private val entries = mutableListOf<Entry>()
    private val temporary = linkedSetOf<Path>()
    private val created = mutableListOf<Path>()
    private val journal = mutableListOf<() -> Unit>()

    fun add(path: Path, before: ByteArray?, after: ByteArray?, prune: String? = null) {
        require(path.startsWith(root) && path != root && path == path.normalize()) { "Unowned staged path" }
        entries += Entry(path, before, after, path.parent != root && path.parent.fileName.toString() == prune)
    }

    private fun checkDirectory(dir: Path, missingAllowed: Boolean = false) {
        require(Files.isDirectory(root, NOFOLLOW_LINKS) && root.toRealPath() == root) { "Invalid project root" }
        var current = root
        for (part in root.relativize(dir)) {
            current = current.resolve(part)
            require(Files.isDirectory(current, NOFOLLOW_LINKS) ||
                (missingAllowed && Files.notExists(current, NOFOLLOW_LINKS))) { "Invalid staged directory chain" }
        }
    }

    private fun verify(path: Path, expected: ByteArray?) {
        checkDirectory(path.parent, missingAllowed = expected == null)
        require(if (expected == null) Files.notExists(path, NOFOLLOW_LINKS)
            else Files.isRegularFile(path, NOFOLLOW_LINKS) && Files.readAllBytes(path).contentEquals(expected)
        ) { "Staged file changed or is not an ordinary file" }
    }

    private fun prepare(entry: Entry) {
        val target = entry.path
        checkpoint(Step.PREPARE, target)
        verify(target, entry.before)
        if (entry.before == null && entry.after == null) return
        var dir = root
        for (part in root.relativize(target.parent)) {
            checkDirectory(dir)
            dir = dir.resolve(part)
            if (Files.notExists(dir, NOFOLLOW_LINKS)) {
                Files.createDirectory(dir)
                created.add(dir)
            }
            checkDirectory(dir)
        }
        fun sibling(parent: Path, role: String): Path {
            checkDirectory(parent)
            return Files.createTempFile(parent, ".modporter-$role-", ".tmp").also { temporary.add(it) }
        }
        if (entry.before != null) {
            // A prunable directory must be empty at the last journal step.
            val recovery = sibling(if (entry.prune) dir.parent else dir, "recovery")
            Files.copy(target, recovery, NOFOLLOW_LINKS, COPY_ATTRIBUTES, REPLACE_EXISTING)
            verify(recovery, entry.before)
            entry.recovery = recovery
        }
        if (entry.after != null) {
            val next = sibling(dir, "replacement")
            if (entry.before != null) Files.copy(target, next, NOFOLLOW_LINKS, COPY_ATTRIBUTES, REPLACE_EXISTING)
            Files.write(next, entry.after, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING, NOFOLLOW_LINKS)
            verify(next, entry.after)
            entry.replacement = next
        }
    }

    private fun apply(entry: Entry) {
        if (entry.before == null && entry.after == null) return
        val target = entry.path
        checkpoint(if (entry.after == null) Step.DELETE else Step.WRITE, target)
        verify(target, entry.before)
        entry.recovery?.let { verify(it, entry.before) }
        if (entry.after == null) {
            Files.delete(target)
        } else {
            val next = requireNotNull(entry.replacement)
            verify(next, entry.after)
            Files.move(next, target, ATOMIC_MOVE, REPLACE_EXISTING)
            temporary.remove(next)
        }
        journal += {
            checkpoint(Step.RESTORE, target)
            verify(target, entry.after)
            val copy = entry.recovery
            if (copy == null) Files.delete(target) else {
                verify(copy, entry.before)
                Files.move(copy, target, ATOMIC_MOVE, REPLACE_EXISTING)
                temporary.remove(copy)
            }
            verify(target, entry.before)
        }
        verify(target, entry.after)
    }

    private fun prune(dir: Path) {
        checkpoint(Step.PRUNE, dir)
        checkDirectory(dir)
        if (Files.list(dir).use { it.findAny().isEmpty }) {
            Files.delete(dir)
            journal += {
                checkDirectory(dir.parent)
                Files.createDirectory(dir)
            }
        }
    }

    fun install(): List<ReportNote> {
        entries.forEach { verify(it.path, it.before) }
        try {
            entries.forEach(::prepare)
            entries.forEach(::apply)
            entries.filter { it.prune && it.before != null }.map { it.path.parent }.distinct().forEach(::prune)
        } catch (failure: Exception) {
            var incomplete = false
            fun undo(action: () -> Unit) {
                try {
                    action()
                } catch (recovery: Exception) {
                    incomplete = true
                    failure.addSuppressed(recovery)
                }
            }
            journal.asReversed().forEach(::undo)
            val retained = if (incomplete) entries.mapNotNull { it.recovery }.toSet() else emptySet()
            for (file in temporary - retained) undo { checkDirectory(file.parent); Files.deleteIfExists(file) }
            for (dir in created.asReversed()) undo { checkDirectory(dir); Files.delete(dir) }
            if (incomplete) throw IncompleteRecovery(failure)
            throw failure
        }

        // Cleanup cannot invalidate a completed journal after backup disposal has begun.
        return temporary.mapNotNull { file ->
            try {
                checkDirectory(file.parent)
                Files.delete(file)
                null
            } catch (_: Exception) {
                ReportNote("Atomic staging", "Committed changes. A temporary recovery copy could not be removed.")
            }
        }
    }
}
