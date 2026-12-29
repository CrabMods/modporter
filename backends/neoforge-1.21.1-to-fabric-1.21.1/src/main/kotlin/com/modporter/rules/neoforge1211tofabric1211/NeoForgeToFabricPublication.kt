package com.modporter.rules.neoforge1211tofabric1211

import com.modporter.core.io.FileKey
import com.modporter.core.io.PhysicalFileIdentity
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

private fun attributes(path: Path): BasicFileAttributes =
    Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)

private data class Identity(val key: FileKey, val created: FileTime)

private fun identity(path: Path, directory: Boolean): Identity {
    val entry = if (directory) PhysicalFileIdentity.requireDirectory(path)
        else PhysicalFileIdentity.requireRegularFile(path)
    return Identity(entry.key, attributes(path).creationTime())
}

/** An absent target is a precondition too. Never read through a linked ancestor. */
internal class OriginalFile private constructor(
    val path: Path,
    private val parents: Map<Path, Identity?>,
    private val file: Identity?,
    val bytes: ByteArray?,
) {
    companion object {
        fun capture(root: Path, path: Path): OriginalFile {
            require(path.startsWith(root) && path != root && path.normalize() == path) { "Unowned path: $path" }
            val parents = linkedMapOf<Path, Identity?>()
            var dir = root
            parents[dir] = identity(dir, true)
            for (part in root.relativize(path.parent)) {
                dir = dir.resolve(part)
                parents[dir] = if (Files.notExists(dir, NOFOLLOW_LINKS)) null else identity(dir, true)
            }
            if (Files.notExists(path, NOFOLLOW_LINKS)) return OriginalFile(path, parents, null, null)
            val file = identity(path, false)
            val bytes = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readBytes() }
            check(identity(path, false) == file) { "Changed while reading: $path" }
            return OriginalFile(path, parents, file, bytes)
        }
    }

    fun verify(created: Set<Path> = emptySet()) {
        for ((dir, expected) in parents) {
            if (dir in created) continue
            val current = if (Files.notExists(dir, NOFOLLOW_LINKS)) null else identity(dir, true)
            check(current == expected) { "Parent changed during conversion: $dir" }
        }
        if (file == null) {
            check(Files.notExists(path, NOFOLLOW_LINKS)) { "New target appeared: $path" }
        } else verifyContent(path)
    }

    fun verifyContent(at: Path) {
        check(identity(at, false) == file &&
            Files.newInputStream(at, NOFOLLOW_LINKS).use { it.readBytes() }.contentEquals(bytes) &&
            identity(at, false) == file) { "File identity or content changed: $path" }
    }

    fun missingParents(): List<Path> = parents.filterValues { it == null }.keys.toList()
}

/**
 * The journal records each successful filesystem step, including the gap between
 * moving an original aside and installing its replacement. Backups are the actual
 * originals so a reverse move restores metadata and file identity as well as data.
 */
internal fun publishProject(
    root: Path,
    originals: Map<Path, OriginalFile>,
    writes: Map<Path, String>,
    deletes: Set<Path>,
    beforePublish: (Path) -> Unit,
    cleanup: (Path) -> Unit = Files::delete,
): List<ReportNote> {
    val plan = (writes.keys + deletes).map { originals.getValue(it) }
    if (plan.isEmpty()) return emptyList()
    originals.values.forEach { it.verify() }
    val scratch = Files.createTempDirectory(root, ".modporter-publish-")
    val journal = mutableListOf<() -> Unit>()
    val created = linkedMapOf<Path, Identity>()
    val prepared = linkedMapOf<Path, Path>()
    val backups = mutableListOf<Path>()
    try {
        for ((target, text) in writes) {
            val next = scratch.resolve("new-${prepared.size}")
            prepared[target] = next
            Files.writeString(next, text)
        }
        originals.values.forEach { it.verify() }
        for (original in plan) {
            val target = original.path
            beforePublish(target)
            created.forEach { (dir, key) -> check(identity(dir, true) == key) }
            original.verify(created.keys)
            val next = prepared[target]
            if (next != null) {
                for (dir in original.missingParents()) {
                    if (dir in created) continue
                    Files.createDirectory(dir)
                    journal.add { Files.delete(dir) }
                    created[dir] = identity(dir, true)
                }
            }
            if (original.bytes != null) {
                val backup = scratch.resolve("old-${backups.size}")
                Files.move(target, backup)
                journal.add { Files.move(backup, target) }
                backups.add(backup)
                original.verifyContent(backup)
            }
            if (next != null) {
                val installed = identity(next, false)
                Files.move(next, target)
                journal.add {
                    check(identity(target, false) == installed) { "Published target changed: $target" }
                    Files.delete(target)
                }
            }
        }
    } catch (failure: Throwable) {
        // Try every inverse even if one fails. A backup that cannot be restored
        // stays in scratch for recovery, and the original error remains primary.
        for (undo in journal.asReversed()) runCatching(undo).onFailure(failure::addSuppressed)
        for (next in prepared.values) runCatching { Files.deleteIfExists(next) }.onFailure(failure::addSuppressed)
        runCatching { Files.delete(scratch) }.onFailure(failure::addSuppressed)
        throw failure
    }
    // All installs have committed. Cleanup is independent of rollback and must
    // attempt every entry even if an earlier backup remains locked.
    val warnings = mutableListOf<ReportNote>()
    fun retire(path: Path, kind: String) {
        try {
            cleanup(path)
        } catch (failure: Exception) {
            warnings.add(ReportNote("Publication",
                "Warning: committed changes. Private $kind cleanup pending (${failure.javaClass.simpleName})."))
        }
    }
    backups.forEach { retire(it, "backup") }
    retire(scratch, "scratch")
    return warnings
}
