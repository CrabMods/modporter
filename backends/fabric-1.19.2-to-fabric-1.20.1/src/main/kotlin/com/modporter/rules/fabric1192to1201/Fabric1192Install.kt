package com.modporter.rules.fabric1192to1201

import com.modporter.core.pipeline.ReportNote
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** Per-run fault boundary. No shared state between projects. */
internal class Fabric1192Install(
    private val checkpoint: (Step, Path) -> Unit = { _, _ -> },
) {
    enum class Step { PREPARED, INSTALL, INSTALLED, RESTORE, CLEANUP }

    private data class Entry(val target: Path, val replacement: Path, val backup: Path?, val bytes: ByteArray)

    class Failure(val recovery: Map<Path, Path?>, cause: Exception) : IOException(
        if (recovery.isEmpty()) "Installation failed. All published files were restored."
        else "Installation failed. Rollback incomplete. Retained recovery files require manual review.",
        cause,
    )

    private fun prepareDirectory(path: Path, created: MutableList<Path>) {
        if (Files.notExists(path, NOFOLLOW_LINKS)) {
            Files.createDirectory(path)
            created.add(path)
        }
    }

    private fun copySibling(from: Path, to: Path) {
        Files.copy(from, to, REPLACE_EXISTING, COPY_ATTRIBUTES, NOFOLLOW_LINKS)
    }

    private fun replace(sibling: Path, target: Path) {
        Files.move(sibling, target, ATOMIC_MOVE, REPLACE_EXISTING)
    }

    private fun writePending(backup: Path?, pending: Path, bytes: ByteArray) {
        if (backup != null) copySibling(backup, pending)
        Files.write(pending, bytes)
    }

    private fun restore(entry: Entry) {
        val (target, _, backup) = entry
        checkpoint(Step.RESTORE, target)
        if (backup == null) Files.deleteIfExists(target)
        else replace(backup, target) // atomic rename needs no second copy on a full volume
    }

    fun publish(project: Path, writes: Map<Path, String>): List<ReportNote> {
        val root = project.toAbsolutePath().normalize()
        val directories = mutableListOf<Path>()
        val temporary = linkedSetOf<Path>()
        val plan = mutableListOf<Entry>()
        val journal = mutableListOf<Entry>()
        val recovery = linkedMapOf<Path, Path?>()

        fun sibling(target: Path, suffix: String): Path =
            Files.createTempFile(target.parent, ".modporter-", suffix).also { temporary.add(it) }

        fun clean(): List<Exception> {
            val errors = mutableListOf<Exception>()
            for (path in temporary) {
                if (path in recovery.values) continue
                try {
                    checkpoint(Step.CLEANUP, path)
                    Files.deleteIfExists(path)
                } catch (failure: Exception) {
                    errors.add(failure)
                }
            }
            return errors
        }

        try {
            require(Files.isDirectory(root, NOFOLLOW_LINKS))
            for ((path, content) in writes) {
                val target = path.toAbsolutePath().normalize()
                require(target.startsWith(root) && target != root && target == path)
                var parent = root
                for (part in root.relativize(target.parent)) {
                    parent = parent.resolve(part)
                    prepareDirectory(parent, directories)
                    require(Files.isDirectory(parent, NOFOLLOW_LINKS))
                }
                val backup = if (Files.notExists(target, NOFOLLOW_LINKS)) null else {
                    require(Files.isRegularFile(target, NOFOLLOW_LINKS))
                    sibling(target, ".recovery").also {
                        copySibling(target, it)
                        check(Files.mismatch(it, target) == -1L)
                    }
                }
                val replacement = sibling(target, ".pending")
                val bytes = content.toByteArray()
                writePending(backup, replacement, bytes)
                checkpoint(Step.PREPARED, replacement)
                check(Files.readAllBytes(replacement).contentEquals(bytes))
                plan.add(Entry(target, replacement, backup, bytes))
            }
            for (entry in plan) {
                val (target, replacement, backup, bytes) = entry
                checkpoint(Step.INSTALL, target)
                check(target.parent.toRealPath() == target.parent)
                if (backup == null) check(Files.notExists(target, NOFOLLOW_LINKS))
                else check(Files.isRegularFile(target, NOFOLLOW_LINKS) && Files.mismatch(target, backup) == -1L)
                replace(replacement, target)
                journal.add(entry)
                temporary.remove(replacement)
                checkpoint(Step.INSTALLED, target)
                check(Files.readAllBytes(target).contentEquals(bytes))
            }
        } catch (failure: Exception) {
            for (entry in journal.asReversed()) {
                try {
                    restore(entry)
                    entry.backup?.let(temporary::remove)
                } catch (rollback: Exception) {
                    recovery[entry.target] = entry.backup
                    failure.addSuppressed(rollback)
                }
            }
            clean().forEach(failure::addSuppressed)
            for (dir in directories.asReversed()) {
                try {
                    Files.delete(dir)
                } catch (rollback: Exception) {
                    recovery[dir] = null
                    failure.addSuppressed(rollback)
                }
            }
            throw Failure(recovery, failure)
        }
        // The commit boundary precedes cleanup. Never roll back a verified install here.
        val failures = clean()
        return if (failures.isEmpty()) emptyList() else listOf(
            ReportNote("Cleanup warning", "Installation committed. ${failures.size} temporary file(s) could not be removed.")
        )
    }
}
