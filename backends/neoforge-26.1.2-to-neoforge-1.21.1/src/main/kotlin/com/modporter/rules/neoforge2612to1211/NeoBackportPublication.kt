package com.modporter.rules.neoforge2612to1211

import com.modporter.core.io.FileKey
import com.modporter.core.io.PhysicalFileIdentity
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
    enum class Step { PREPARE, WRITE, LINK, DELETE, PRUNE, RESTORE, CREATED, WRITTEN, DELETED, PRUNED }
    class IncompleteRecovery(cause: Exception) : Exception("Incomplete publication recovery", cause)

    private class Entry(val path: Path, val before: ByteArray?, val after: ByteArray?, val prune: Boolean) {
        var recovery: Path? = null
        var replacement: Path? = null
    }

    private val root = project.toAbsolutePath().normalize()
    private val entries = mutableListOf<Entry>()
    private val temporary = linkedMapOf<Path, FileKey>()
    private val created = mutableListOf<() -> Unit>()
    private val directories = mutableMapOf<Path, FileKey>()
    private fun pin(dir: Path) {
        val key = PhysicalFileIdentity.requireDirectory(dir).key
        check(directories.getOrPut(dir) { key } == key) { "Directory changed during publication" }
    }

    // Capture the directory key before exposing its final name. Even a failing
    // post-move identity read can be recovered without adopting an unknown entry.
    private fun createParent(dir: Path) {
        val candidate = Files.createTempDirectory(dir.parent, ".modporter-dir-")
        val key = PhysicalFileIdentity.requireDirectory(candidate).key
        created.add {
            checkDirectory(dir.parent)
            val at = if (Files.notExists(candidate, NOFOLLOW_LINKS)) dir else candidate
            check(PhysicalFileIdentity.requireDirectory(at).key == key)
            Files.delete(at)
        }
        directories[dir] = key
        Files.move(candidate, dir)
        checkpoint(Step.CREATED, dir)
    }

    private fun removeTemporary(file: Path) {
        checkDirectory(file.parent)
        if (Files.notExists(file, NOFOLLOW_LINKS)) return
        check(PhysicalFileIdentity.requireRegularFile(file).key == temporary.getValue(file))
        Files.delete(file)
    }
    private val journal = mutableListOf<() -> Unit>()

    fun add(path: Path, before: ByteArray?, after: ByteArray?, prune: String? = null) {
        require(path.startsWith(root) && path != root && path == path.normalize()) { "Unowned staged path" }
        entries += Entry(path, before, after, path.parent != root && path.parent.fileName.toString() == prune)
    }

    private fun checkDirectory(dir: Path, missingAllowed: Boolean = false) {
        require(Files.isDirectory(root, NOFOLLOW_LINKS) && root.toRealPath() == root) { "Invalid project root" }
        pin(root)
        var current = root
        for (part in root.relativize(dir)) {
            current = current.resolve(part)
            require(Files.isDirectory(current, NOFOLLOW_LINKS) ||
                (missingAllowed && Files.notExists(current, NOFOLLOW_LINKS))) { "Invalid staged directory chain" }
            if (Files.isDirectory(current, NOFOLLOW_LINKS)) pin(current)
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
                createParent(dir)
            }
            checkDirectory(dir)
        }
        fun sibling(parent: Path, role: String, bytes: ByteArray): Path {
            checkDirectory(parent)
            val file = parent.resolve(".modporter-$role-${java.util.UUID.randomUUID()}.tmp")
            if (entry.before != null) {
                Files.copy(target, file, NOFOLLOW_LINKS, COPY_ATTRIBUTES)
            } else Files.createFile(file)
            val key = PhysicalFileIdentity.requireRegularFile(file).key
            temporary[file] = key
            if (role == "replacement") {
                checkDirectory(parent)
                check(PhysicalFileIdentity.requireRegularFile(file).key == key)
                Files.write(file, bytes, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING, NOFOLLOW_LINKS)
            }
            verify(file, bytes)
            return file
        }
        if (entry.before != null) {
            entry.recovery = sibling(if (entry.prune) dir.parent else dir, "recovery", entry.before)
        }
        if (entry.after != null) entry.replacement = sibling(dir, "replacement", entry.after)
    }

    private fun apply(entry: Entry) {
        if (entry.before == null && entry.after == null) return
        val target = entry.path
        checkpoint(if (entry.after == null) Step.DELETE else Step.WRITE, target)
        verify(target, entry.before)
        val previous = entry.before?.let { PhysicalFileIdentity.requireRegularFile(target).key }
        val next = entry.replacement
        val installed = next?.let {
            verify(it, entry.after)
            temporary.getValue(it).also { key -> check(PhysicalFileIdentity.requireRegularFile(it).key == key) }
        }
        val copy = entry.recovery
        if (copy != null) {
            verify(copy, entry.before)
            check(PhysicalFileIdentity.requireRegularFile(copy).key == temporary.getValue(copy))
        }
        // An unsuccessful exclusive link never owned the destination.
        var mutationStarted = previous != null
        journal += undo@{
            if (!mutationStarted) return@undo
            checkDirectory(target.parent)
            val current = PhysicalFileIdentity.inspectOrNull(target)?.key
            if (current == previous) {
                verify(target, entry.before)
                return@undo
            }
            check(current == installed)
            checkpoint(Step.RESTORE, target)
            verify(target, entry.after)
            check(PhysicalFileIdentity.inspectOrNull(target)?.key == installed)
            if (copy == null) Files.delete(target) else {
                verify(copy, entry.before)
                check(PhysicalFileIdentity.requireRegularFile(copy).key == temporary.getValue(copy))
                if (installed == null) {
                    checkpoint(Step.LINK, target)
                    PhysicalFileIdentity.Default.installJournalFile(copy, target, temporary.getValue(copy)) {}
                } else {
                    Files.move(copy, target, ATOMIC_MOVE, REPLACE_EXISTING)
                }
                check(PhysicalFileIdentity.requireRegularFile(target).key == temporary.getValue(copy))
                temporary.remove(copy)
            }
            verify(target, entry.before)
        }
        verify(target, entry.before)
        check(PhysicalFileIdentity.inspectOrNull(target)?.key == previous)
        if (next == null) {
            Files.delete(target)
            checkpoint(Step.DELETED, target)
        } else {
            if (previous == null) {
                checkpoint(Step.LINK, target)
                PhysicalFileIdentity.Default.installJournalFile(next, target, checkNotNull(installed)) {
                    mutationStarted = true
                }
            } else {
                Files.move(next, target, ATOMIC_MOVE, REPLACE_EXISTING)
            }
            checkpoint(Step.WRITTEN, target)
            temporary.remove(next)
        }
        verify(target, entry.after)
        check(PhysicalFileIdentity.inspectOrNull(target)?.key == installed)
    }

    private fun prune(dir: Path) {
        checkpoint(Step.PRUNE, dir)
        checkDirectory(dir)
        if (Files.list(dir).use { it.findAny().isEmpty }) {
            journal += {
                checkDirectory(dir.parent)
                if (Files.notExists(dir, NOFOLLOW_LINKS)) {
                    Files.createDirectory(dir)
                    directories[dir] = PhysicalFileIdentity.requireDirectory(dir).key
                } else pin(dir)
            }
            Files.delete(dir)
            checkpoint(Step.PRUNED, dir)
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
            for (file in temporary.keys - retained) undo { removeTemporary(file) }
            created.asReversed().forEach(::undo)
            if (incomplete) throw IncompleteRecovery(failure)
            throw failure
        }

        // Cleanup cannot invalidate a completed journal after backup disposal has begun.
        return temporary.keys.mapNotNull { file ->
            try {
                removeTemporary(file)
                null
            } catch (_: Exception) {
                ReportNote("Atomic staging", "Committed changes. A temporary recovery copy could not be removed.")
            }
        }
    }
}
