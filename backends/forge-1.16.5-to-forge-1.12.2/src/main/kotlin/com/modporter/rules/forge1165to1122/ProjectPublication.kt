package com.modporter.rules.forge1165to1122

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

internal class FileSnapshot(val key: Any, private val modified: FileTime, val bytes: ByteArray) {
    fun matches(other: FileSnapshot?) = other != null && key == other.key && modified == other.modified &&
        bytes.contentEquals(other.bytes)
}

private fun fileAttributes(path: Path) = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)

internal fun ProjectPaths.snapshot(path: Path): FileSnapshot? {
    if (Files.notExists(check(path), NOFOLLOW_LINKS)) return null
    val stat = fileAttributes(path)
    require(stat.isRegularFile) { "Expected regular file: $path" }
    val key = requireNotNull(stat.fileKey()) { "Missing file identity: $path" }
    val bytes = Files.newInputStream(check(path), NOFOLLOW_LINKS).use { it.readBytes() }
    val end = fileAttributes(check(path))
    require(end.fileKey() == key && end.lastModifiedTime() == stat.lastModifiedTime()) { "Unstable input: $path" }
    return FileSnapshot(key, stat.lastModifiedTime(), bytes)
}

/** Never infer ownership from a path. Record both possible move outcomes before issuing the move. */
internal class ProjectPublication(
    private val paths: ProjectPaths,
    private val beforePublish: (Path) -> Unit,
    private val afterEffect: (String, Path) -> Unit,
) {
    private val undo = ArrayDeque<() -> Unit>()
    private val staged = linkedMapOf<Path, Pair<Path, FileSnapshot>>()
    // A vacated name can be reused even by a hard link to the same file.
    private val ownedStaging = linkedMapOf<Path, FileSnapshot>()
    private val acquiredBackups = linkedMapOf<Path, FileSnapshot>()
    private val directories = linkedMapOf<Path, Any>()
    private val created = linkedMapOf<Path, Any>()
    private val journal = Files.createTempDirectory(paths.check(paths.root), ".mp-journal-")
    private val journalKey = directoryKey(journal)
    private var handle: SecureDirectoryStream<Path>? = null

    private fun directoryKey(path: Path): Any {
        val stat = fileAttributes(paths.check(path))
        check(stat.isDirectory) { "Expected directory: $path" }
        return checkNotNull(stat.fileKey()) { "No directory identity: $path" }
    }

    private fun owned(): Path {
        check(directoryKey(journal) == journalKey) { "Publication journal replaced" }
        return journal
    }

    private fun child(path: Path): Path {
        check(path.parent == owned())
        return paths.check(path)
    }

    private fun destination(path: Path): Path {
        for ((dir, key) in created) if (path.startsWith(dir)) {
            check(directoryKey(dir) == key) { "Created parent replaced: $dir" }
        }
        return paths.check(path)
    }

    private fun childAttributes(path: Path): BasicFileAttributes {
        val checked = child(path)
        val stream = handle ?: return fileAttributes(checked)
        return checkNotNull(stream.getFileAttributeView(checked.fileName, BasicFileAttributeView::class.java, NOFOLLOW_LINKS))
            .readAttributes()
    }

    private fun journalSnapshot(path: Path): FileSnapshot {
        val stream = handle ?: return checkNotNull(paths.snapshot(child(path)))
        val before = childAttributes(path)
        check(before.isRegularFile)
        val key = checkNotNull(before.fileKey())
        val options = setOf<java.nio.file.OpenOption>(READ, NOFOLLOW_LINKS)
        val bytes = stream.newByteChannel(child(path).fileName, options).use { Channels.newInputStream(it).readBytes() }
        val end = childAttributes(path)
        check(end.fileKey() == key && end.lastModifiedTime() == before.lastModifiedTime())
        return FileSnapshot(key, end.lastModifiedTime(), bytes)
    }

    private fun verifyChild(path: Path, expected: FileSnapshot) {
        check(expected.matches(journalSnapshot(path))) { "Journal file changed: ${path.fileName}" }
        owned()
    }

    private fun move(from: Path, to: Path) {
        val source = if (from.parent == journal) child(from) else destination(from)
        val target = if (to.parent == journal) child(to) else destination(to)
        check(Files.notExists(target, NOFOLLOW_LINKS)) { "Occupied destination: $target" }
        check(Files.getFileStore(source) == Files.getFileStore(target.parent)) { "Cross-device publication" }
        owned()
        // SecureDirectoryStream.move may overwrite an occupied target. Use non-replacing moves.
        Files.move(source, target)
    }

    private fun stage(path: Path, text: String) {
        val temp = owned().resolve("new-${staged.size}")
        val expected = text.toByteArray(Charsets.UTF_8)
        val options = setOf<java.nio.file.OpenOption>(CREATE_NEW, WRITE, NOFOLLOW_LINKS)
        val stream = handle
        child(temp)
        val output = if (stream != null) stream.newByteChannel(temp.fileName, options)
            else Files.newByteChannel(child(temp), options)
        val key = output.use { channel ->
            val id = checkNotNull(childAttributes(temp).fileKey())
            val buffer = ByteBuffer.wrap(expected)
            while (buffer.hasRemaining()) channel.write(buffer)
            id
        }
        afterEffect("stage", temp)
        val written = journalSnapshot(temp)
        check(written.key == key && written.bytes.contentEquals(expected)) { "Substituted staging file: $path" }
        staged[path] = temp to written
        ownedStaging[temp] = written
    }

    private fun ensureParent(dir: Path) {
        if (Files.isDirectory(destination(dir), NOFOLLOW_LINKS)) return
        ensureParent(dir.parent)
        // Create privately first. No project directory can appear before its identity is known.
        val temp = owned().resolve("parent-${created.size}")
        Files.createDirectory(child(temp))
        val key = directoryKey(child(temp))
        afterEffect("private-parent", temp)
        check(directoryKey(child(temp)) == key) { "Private parent replaced: $dir" }
        directories[temp] = key
        undo.addFirst {
            created.remove(dir)
            if (!Files.notExists(destination(dir), NOFOLLOW_LINKS)) {
                check(directoryKey(dir) == key) { "Refusing to remove substituted directory: $dir" }
                Files.delete(destination(dir))
            }
        }
        move(temp, dir)
        afterEffect("parent", dir)
        check(directoryKey(dir) == key)
        directories.remove(temp)
        created[dir] = key
    }

    private fun installStaged(tmp: Path, path: Path) {
        move(tmp, path)
        ownedStaging.remove(tmp)
    }

    private fun returnToStaging(path: Path, tmp: Path, current: FileSnapshot) {
        move(path, tmp)
        check(Files.notExists(destination(path), NOFOLLOW_LINKS)) { "Rollback did not vacate: $path" }
        verifyChild(tmp, current)
        ownedStaging[tmp] = current
    }

    private fun install(path: Path, prior: FileSnapshot?) {
        val replacement = staged[path]
        val backup = prior?.let { owned().resolve("original-${acquiredBackups.size}") }
        undo.addFirst {
            val current = paths.snapshot(destination(path))
            if (backup != null && prior != null && !prior.matches(current)) {
                // Check recovery *before* vacating the installed name. Keep the output if proof is lost.
                verifyChild(backup, prior)
                var vacateFault: Throwable? = null
                try {
                    if (current != null) {
                        check(replacement != null && replacement.second.matches(current)) { "Output changed: $path" }
                        try {
                            returnToStaging(path, replacement.first, current)
                            afterEffect("rollback-vacate", replacement.first)
                        } catch (failure: Throwable) {
                            // Continue restoration only after proving the move took effect.
                            vacateFault = failure
                            if (paths.snapshot(destination(path)) != null) throw failure
                            verifyChild(replacement.first, current)
                        }
                    }
                    verifyChild(backup, prior)
                    move(backup, path)
                    acquiredBackups.remove(backup)
                    check(prior.matches(paths.snapshot(destination(path))))
                } catch (failure: Throwable) {
                    if (vacateFault != null && vacateFault !== failure) failure.addSuppressed(vacateFault)
                    if (current != null && replacement != null) try {
                        val actual = paths.snapshot(destination(path))
                        if (actual == null) {
                            verifyChild(replacement.first, current)
                            installStaged(replacement.first, path)
                            check(current.matches(paths.snapshot(destination(path))))
                        } else {
                            check(prior.matches(actual) || current.matches(actual)) { "Output changed: $path" }
                        }
                    } catch (repair: Throwable) {
                        failure.addSuppressed(repair)
                    }
                    throw failure
                }
                // Preserve the rollback fault and journal even after a verified repair.
                vacateFault?.let { throw it }
            } else if (prior == null && current != null) {
                check(replacement != null && replacement.second.matches(current)) { "Output changed: $path" }
                returnToStaging(path, replacement.first, current)
            }
        }
        if (backup != null && prior != null) {
            // Undo knows the planned slot. Cleanup only owns a completed transfer:
            // a pre-existing hard link can match every field of the input snapshot.
            move(path, backup)
            check(Files.notExists(destination(path), NOFOLLOW_LINKS)) { "Backup did not vacate: $path" }
            verifyChild(backup, prior)
            acquiredBackups[backup] = prior
            afterEffect("backup", backup)
            verifyChild(backup, prior)
        }
        if (replacement != null) {
            verifyChild(replacement.first, replacement.second)
            installStaged(replacement.first, path)
            afterEffect("install", path)
            check(replacement.second.matches(paths.snapshot(destination(path)))) { "Installed output changed: $path" }
        }
    }

    private fun retire(dir: Path, key: Any) {
        check(directoryKey(dir) == key)
        if (Files.list(destination(dir)).use { it.findAny().isPresent }) return
        val backup = owned().resolve("directory-${directories.size}")
        directories[backup] = key
        undo.addFirst {
            if (Files.notExists(destination(dir), NOFOLLOW_LINKS)) {
                check(directoryKey(child(backup)) == key)
                move(backup, dir)
            }
            check(directoryKey(dir) == key)
        }
        move(dir, backup)
        afterEffect("retire", backup)
        check(directoryKey(child(backup)) == key && Files.list(child(backup)).use { !it.findAny().isPresent })
    }

    private fun cleanup(committed: Boolean) {
        for ((path, expected) in ownedStaging + acquiredBackups) {
            if (Files.notExists(child(path), NOFOLLOW_LINKS)) {
                check(!committed || path !in acquiredBackups) { "Missing backup: ${path.fileName}" }
                continue
            }
            verifyChild(path, expected)
            val stream = handle
            if (stream != null) stream.deleteFile(path.fileName) else Files.delete(child(path))
        }
        for ((dir, key) in directories) {
            if (Files.notExists(child(dir), NOFOLLOW_LINKS)) {
                check(!committed) { "Missing directory backup: ${dir.fileName}" }
                continue
            }
            check(directoryKey(child(dir)) == key)
            val stream = handle
            if (stream != null) stream.deleteDirectory(dir.fileName) else Files.delete(child(dir))
        }
        Files.delete(owned())
    }

    private fun recoveryState(): String = try {
        "Journal retained: ${owned()}"
    } catch (_: Exception) {
        "Recovery unresolved: original journal location unknown (identity $journalKey)"
    }

    fun publish(
        inputs: Map<Path, FileSnapshot?>,
        writes: Map<Path, String?>,
        prune: Map<Path, Any> = emptyMap(),
    ) {
        fun verify(path: Path) {
            val actual = paths.snapshot(destination(path))
            val expected = inputs.getValue(path)
            check(if (expected == null) actual == null else expected.matches(actual)) { "Input changed: $path" }
        }
        Files.newDirectoryStream(owned()).use { stream ->
            if (stream is SecureDirectoryStream<Path>) {
                val view = checkNotNull(stream.getFileAttributeView(BasicFileAttributeView::class.java))
                check(view.readAttributes().fileKey() == journalKey)
                handle = stream
            }
            try {
                for ((path, text) in writes) if (text != null) stage(path, text)
                inputs.keys.forEach(::verify)
                for ((path, text) in writes.entries.sortedBy { it.value == null }) {
                    beforePublish(path)
                    owned()
                    verify(path)
                    if (text != null) ensureParent(path.parent)
                    verify(path)
                    install(path, inputs.getValue(path))
                }
                for ((dir, key) in prune.entries.sortedByDescending { it.key.nameCount }) retire(dir, key)
                for (path in inputs.keys) {
                    if (path !in writes) verify(path) else {
                        val output = paths.snapshot(destination(path))
                        val expected = staged[path]?.second
                        check(if (expected == null) output == null else expected.matches(output)) { "Output changed: $path" }
                    }
                }
                for ((path, expected) in acquiredBackups) verifyChild(path, expected)
                for ((dir, key) in directories) check(directoryKey(child(dir)) == key)
                owned()
            } catch (failure: Throwable) {
                for (restore in undo) try {
                    restore()
                } catch (error: Throwable) {
                    failure.addSuppressed(error)
                }
                if (failure.suppressed.isEmpty()) try {
                    cleanup(committed = false)
                } catch (error: Throwable) {
                    failure.addSuppressed(error)
                }
                if (failure.suppressed.isNotEmpty()) failure.addSuppressed(IOException(recoveryState()))
                throw failure
            }
            // Irreversible cleanup starts only after the entire plan has passed verification.
            try {
                afterEffect("committed", owned())
                cleanup(committed = true)
            } catch (error: Exception) {
                throw IOException("Project committed, cleanup failed. ${recoveryState()}", error)
            }
        }
    }
}
