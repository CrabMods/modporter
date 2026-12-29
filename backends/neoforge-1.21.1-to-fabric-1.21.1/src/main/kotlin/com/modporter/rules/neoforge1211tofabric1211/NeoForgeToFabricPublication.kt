package com.modporter.rules.neoforge1211tofabric1211

import com.modporter.core.io.FileKey
import com.modporter.core.io.PhysicalFileIdentity
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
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
            val data = PhysicalFileIdentity.readVerifiedBytes(path)
            check(data.identity.key == file.key && identity(path, false) == file) { "Changed while reading: $path" }
            return OriginalFile(path, parents, file, data.bytes).also { it.verifyParents() }
        }
    }

    fun verifyParents(created: Set<Path> = emptySet()) {
        for ((dir, expected) in parents) {
            if (dir in created) continue
            val current = if (Files.notExists(dir, NOFOLLOW_LINKS)) null else identity(dir, true)
            check(current == expected) { "Parent changed during conversion: $dir" }
        }
    }

    fun verify(created: Set<Path> = emptySet()) {
        verifyParents(created)
        if (file == null) {
            check(Files.notExists(path, NOFOLLOW_LINKS)) { "New target appeared: $path" }
        } else verifyContent(path)
    }

    fun verifyContent(at: Path) {
        check(identity(at, false) == file &&
            Files.newInputStream(at, NOFOLLOW_LINKS).use { it.readBytes() }.contentEquals(bytes) &&
            identity(at, false) == file) { "File identity or content changed: $path" }
    }

    // The install moved this exact prepared file. Keep the destination's
    // verified parents and the prepared identity, never resnapshot a raced name.
    fun withInstalledContent(prepared: OriginalFile): OriginalFile =
        OriginalFile(path, parents, prepared.file, prepared.bytes)

    fun missingParents(): List<Path> = parents.filterValues { it == null }.keys.toList()
}

internal enum class PublishEffect { DIRECTORY, BACKUP, INSTALL }

/** Register an inverse before changing any destination. Each inverse distinguishes
 * failure before the move, failure after the move, and an unowned replacement. */
internal fun publishProject(
    root: Path,
    originals: Map<Path, OriginalFile>,
    writes: Map<Path, String>,
    deletes: Set<Path>,
    beforePublish: (Path) -> Unit,
    cleanup: (Path) -> Unit = Files::delete,
    afterEffect: (PublishEffect, Path) -> Unit = { _, _ -> },
    onVerified: (Map<Path, OriginalFile>) -> Unit = {},
): List<ReportNote> {
    require(writes.keys.none { it in deletes })
    val plan = (writes.keys + deletes).map { originals.getValue(it) }
    if (plan.isEmpty()) return emptyList()
    originals.values.forEach { it.verify() }
    val rootKey = identity(root, true)
    val scratch = Files.createTempDirectory(root, ".modporter-publish-")
    val scratchKey = identity(scratch, true)
    val journal = mutableListOf<() -> Unit>()
    val created = linkedMapOf<Path, Identity>()
    val prepared = linkedMapOf<Path, OriginalFile>()
    val backups = linkedMapOf<Path, OriginalFile>()
    fun checkScratch() {
        check(identity(root, true) == rootKey && identity(scratch, true) == scratchKey)
    }
    fun checkParents(original: OriginalFile) {
        checkScratch()
        original.verifyParents(created.keys)
        created.forEach { (dir, key) -> check(identity(dir, true) == key) }
    }
    fun verifyPublished(original: OriginalFile) {
        checkParents(original)
        val target = original.path
        val next = prepared[target]
        if (next == null) check(Files.notExists(target, NOFOLLOW_LINKS))
        else next.verifyContent(target)
    }
    try {
        for ((target, text) in writes) {
            checkScratch()
            val next = scratch.resolve("new-${prepared.size}")
            Files.writeString(next, text, CREATE_NEW, NOFOLLOW_LINKS)
            checkScratch()
            val pin = OriginalFile.capture(root, next)
            check(text.toByteArray().contentEquals(pin.bytes))
            prepared[target] = pin
        }
        originals.values.forEach { it.verify() }
        for (original in plan) {
            val target = original.path
            beforePublish(target)
            checkParents(original)
            original.verify(created.keys)
            val next = prepared[target]
            if (next != null) {
                next.verify()
                for (dir in original.missingParents()) {
                    if (dir in created) continue
                    checkParents(original)
                    // Know the key before the first fallible observation of the published name.
                    val candidate = Files.createDirectory(scratch.resolve("dir-${created.size}"))
                    val key = identity(candidate, true)
                    journal.add {
                        checkScratch()
                        val at = if (Files.notExists(candidate, NOFOLLOW_LINKS)) dir else candidate
                        original.verifyParents(created.keys + setOf(dir))
                        created.filterKeys { it != dir && dir.startsWith(it) }.forEach { (parent, expected) ->
                            check(identity(parent, true) == expected)
                        }
                        check(identity(at, true) == key)
                        Files.delete(at)
                        created.remove(dir)
                    }
                    checkParents(original)
                    check(identity(candidate, true) == key)
                    Files.move(candidate, dir)
                    afterEffect(PublishEffect.DIRECTORY, dir)
                    check(identity(dir, true) == key)
                    created[dir] = key
                }
            }
            val backup = scratch.resolve("old-${backups.size}")
            if (original.bytes != null) {
                checkParents(original)
                original.verify(created.keys)
                journal.add {
                    checkParents(original)
                    if (Files.notExists(backup, NOFOLLOW_LINKS)) original.verifyContent(target)
                    else {
                        original.verifyContent(backup)
                        check(Files.notExists(target, NOFOLLOW_LINKS))
                        Files.move(backup, target)
                        original.verifyContent(target)
                    }
                }
                backups[backup] = original
                Files.move(target, backup)
                afterEffect(PublishEffect.BACKUP, backup)
                checkScratch()
                original.verifyContent(backup)
            }
            if (next != null) {
                checkParents(original)
                next.verify()
                check(Files.notExists(target, NOFOLLOW_LINKS))
                journal.add {
                    checkParents(original)
                    if (Files.notExists(next.path, NOFOLLOW_LINKS)) {
                        if (original.bytes != null) original.verifyContent(backup)
                        next.verifyContent(target)
                        Files.delete(target)
                    } else next.verify()
                }
                Files.move(next.path, target)
                afterEffect(PublishEffect.INSTALL, target)
            }
            verifyPublished(original)
        }
        plan.forEach(::verifyPublished)
        originals.filterKeys { it !in writes && it !in deletes }.values.forEach { it.verify(created.keys) }
        backups.forEach { (path, pin) -> checkScratch(); pin.verifyContent(path) }
        onVerified(prepared)
    } catch (failure: Throwable) {
        for (undo in journal.asReversed()) runCatching(undo).onFailure(failure::addSuppressed)
        if (failure.suppressed.isEmpty()) {
            for (next in prepared.values) runCatching {
                checkScratch()
                if (!Files.notExists(next.path, NOFOLLOW_LINKS)) {
                    next.verify()
                    Files.delete(next.path)
                }
            }.onFailure(failure::addSuppressed)
            runCatching { checkScratch(); Files.delete(scratch) }.onFailure(failure::addSuppressed)
        }
        throw failure
    }
    val warnings = mutableListOf<ReportNote>()
    fun retire(path: Path, kind: String, pin: OriginalFile? = null) {
        try {
            checkScratch()
            pin?.verifyContent(path)
            cleanup(path)
        } catch (failure: Exception) {
            warnings.add(ReportNote("Publication",
                "Warning: committed changes. Private $kind cleanup pending (${failure.javaClass.simpleName})."))
        }
    }
    backups.forEach { (path, pin) -> retire(path, "backup", pin) }
    retire(scratch, "scratch")
    return warnings
}
