package com.modporter.rules.forge1165tofabric1165

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.attribute.BasicFileAttributes

internal data class ReviewedFile(val identity: Any, val text: String)

internal fun review(path: Path): ReviewedFile {
    fun identity(): Any {
        val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        require(attrs.isRegularFile && path.toRealPath() == path)
        return requireNotNull(attrs.fileKey()) { "Cannot establish project file identity" }
    }
    val key = identity()
    val text = Files.readString(path)
    require(identity() == key) { "Input changed while reading" }
    return ReviewedFile(key, text)
}

/**
 * A move captures the actual occupant for verification, including replacements made after
 * preflight. A hard link installs a prepared file only in an empty slot. The original inode
 * remains available for recovery until the final descriptor retirement has been checked.
 */
internal fun publish(
    root: Path,
    before: Map<String, ReviewedFile>,
    edits: Map<String, String?>,
    beforePublish: (String) -> Unit
) {
    val journal = Files.createTempDirectory(root, ".modporter-")
    val originals = linkedMapOf<Path, Path>()
    val installed = linkedMapOf<Path, ReviewedFile>()
    val staged = mutableListOf<Path>()
    var keepJournal = false
    try {
        val prepared = edits.mapValues { (_, text) ->
            text?.let {
                val temp = Files.createTempFile(journal, "new-", ".tmp")
                staged.add(temp)
                Files.writeString(temp, it)
                temp to review(temp)
            }
        }
        for ((key, replacement) in prepared) {
            val path = root.resolve(key)
            beforePublish(key)
            check(path.parent.toRealPath() == path.parent)
            val expected = before[key]
            if (expected != null) {
                check(review(path) == expected)
                val backup = journal.resolve("original-" + originals.size)
                Files.move(path, backup, ATOMIC_MOVE)
                originals[path] = backup
                check(review(backup) == expected)
            }
            if (replacement != null) {
                Files.createLink(path, replacement.first)
                installed[path] = replacement.second
            }
        }
        for ((key, expected) in before) {
            val path = root.resolve(key)
            check(review(originals[path] ?: path) == expected)
        }
        for ((path, expected) in installed) check(review(path) == expected)
        check(Files.notExists(root.resolve(TOML), NOFOLLOW_LINKS))
    } catch (failure: Exception) {
        val error = IOException("Could not publish Forge to Fabric plan", failure)
        for ((index, entry) in installed.entries.reversed().withIndex()) {
            val (path, expected) = entry
            try {
                // Check the captured file again after moving it. Never unlink a foreign occupant.
                val removed = journal.resolve("withdraw-$index")
                check(path.parent.toRealPath() == path.parent)
                if (Files.notExists(path, NOFOLLOW_LINKS)) continue
                Files.move(path, removed, ATOMIC_MOVE)
                try {
                    check(review(removed) == expected)
                } catch (changed: Exception) {
                    Files.createLink(path, removed)
                    throw changed
                }
                staged.add(removed)
            } catch (rollback: Exception) {
                keepJournal = true
                error.addSuppressed(rollback)
            }
        }
        for ((path, backup) in originals.entries.reversed()) {
            try {
                check(path.parent.toRealPath() == path.parent)
                Files.createLink(path, backup)
            } catch (rollback: Exception) {
                keepJournal = true
                error.addSuppressed(rollback)
            }
        }
        throw error
    } finally {
        // Never mask a completed commit or rollback with a cleanup error.
        if (!keepJournal) {
            try {
                for (path in staged + originals.values) Files.delete(path)
                Files.delete(journal)
            } catch (_: IOException) {
                // The remaining private journal is recoverable. The published tree is authoritative.
            }
        }
    }
}
