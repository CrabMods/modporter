package com.modporter.rules.fabric1201to1192

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.logging.Level
import java.util.logging.Logger

/** One project transaction. A null payload means an explicitly requested deletion. */
internal class Fabric1201To1192Publication(
    private val before: (Step, Path) -> Unit = { _, _ -> },
) {
    enum class Step { PREPARE, INSTALL, DELETE, RESTORE, CLEANUP }

    private data class Entry(val path: Path, val replacement: Path?, val recovery: Path?)

    // Only the private process log carries recovery paths and original exceptions.
    private val log = Logger.getLogger(javaClass.name)

    /** Returns the number of retained temporary files after a successful commit. */
    fun commit(root: Path, writes: Map<Path, String?>): Int {
        val dirs = mutableListOf<Path>()
        val temporary = linkedSetOf<Path>()
        val journal = mutableListOf<Entry>()

        fun sibling(path: Path, role: String): Path =
            Files.createTempFile(path.parent, ".modporter-$role-", ".tmp").also { temporary.add(it) }

        fun checkParents(path: Path, create: Boolean) {
            require(path.startsWith(root) && path != root && path == path.normalize())
            var dir = root
            require(Files.isDirectory(dir, NOFOLLOW_LINKS))
            for (part in root.relativize(path.parent)) {
                dir = dir.resolve(part)
                if (create && Files.notExists(dir, NOFOLLOW_LINKS)) {
                    Files.createDirectory(dir)
                    dirs.add(dir)
                }
                require(Files.isDirectory(dir, NOFOLLOW_LINKS)) { "Unsafe publication directory" }
            }
        }

        fun cleanup(cause: Throwable?): Int {
            var retained = 0
            for (path in temporary) {
                try {
                    before(Step.CLEANUP, path)
                    Files.deleteIfExists(path)
                } catch (failure: Exception) {
                    retained++
                    cause?.addSuppressed(failure)
                    log.log(Level.WARNING, "Retained temporary file $path", failure)
                }
            }
            return retained
        }

        try {
            val prepared = writes.map { (path, text) ->
                checkParents(path, create = true)
                before(Step.PREPARE, path)
                val recovery = if (Files.notExists(path, NOFOLLOW_LINKS)) {
                    require(text != null) { "Missing deletion source" }
                    null
                } else {
                    require(Files.isRegularFile(path, NOFOLLOW_LINKS)) { "Unsafe publication destination" }
                    sibling(path, "recovery").also {
                        Files.copy(path, it, REPLACE_EXISTING, COPY_ATTRIBUTES, NOFOLLOW_LINKS)
                        check(Files.isRegularFile(it, NOFOLLOW_LINKS) && Files.mismatch(path, it) == -1L)
                    }
                }
                val replacement = text?.let {
                    val bytes = it.toByteArray()
                    sibling(path, "pending").also { pending ->
                        if (recovery != null) Files.copy(recovery, pending, REPLACE_EXISTING, COPY_ATTRIBUTES)
                        Files.write(pending, bytes)
                        check(Files.readAllBytes(pending).contentEquals(bytes))
                    }
                }
                Entry(path, replacement, recovery)
            }
            for (entry in prepared) {
                val (path, replacement, recovery) = entry
                before(if (replacement == null) Step.DELETE else Step.INSTALL, path)
                checkParents(path, create = false)
                if (recovery == null) {
                    check(Files.notExists(path, NOFOLLOW_LINKS))
                } else {
                    check(Files.isRegularFile(path, NOFOLLOW_LINKS) && Files.mismatch(path, recovery) == -1L)
                }
                if (replacement == null) {
                    Files.delete(path)
                } else {
                    Files.move(replacement, path, ATOMIC_MOVE, REPLACE_EXISTING)
                    temporary.remove(replacement)
                }
                journal.add(entry)
            }
        } catch (failure: Throwable) {
            for ((path, _, recovery) in journal.asReversed()) {
                // A failed restore must never be followed by deletion of its only good copy.
                if (recovery != null) temporary.remove(recovery)
                try {
                    before(Step.RESTORE, path)
                    checkParents(path, create = false)
                    if (recovery == null) Files.delete(path)
                    else Files.move(recovery, path, ATOMIC_MOVE, REPLACE_EXISTING)
                } catch (restore: Exception) {
                    failure.addSuppressed(restore)
                    log.log(Level.SEVERE, "Restore failed for $path, recovery=$recovery", restore)
                }
            }
            cleanup(failure)
            for (dir in dirs.asReversed()) {
                try {
                    Files.delete(dir)
                } catch (restore: Exception) {
                    failure.addSuppressed(restore)
                    log.log(Level.SEVERE, "Retained publication directory $dir", restore)
                }
            }
            throw failure
        }
        // Once all destinations are installed, a cleanup warning cannot turn success into a veto.
        return cleanup(null)
    }
}
