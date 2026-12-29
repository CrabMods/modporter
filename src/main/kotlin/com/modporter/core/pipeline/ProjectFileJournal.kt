package com.modporter.core.pipeline

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.attribute.BasicFileAttributes
import java.util.logging.Level
import java.util.logging.Logger

/** One analysis and its publication. Absence is an explicit input, never inferred at commit. */
class ProjectFileJournal(project: Path) {
    enum class Step { PREPARE, INSTALL, DELETE, RESTORE, CLEANUP }

    companion object {
        private val log = Logger.getLogger(ProjectFileJournal::class.java.name)

        /** Check every existing prefix, including ancestors of the project itself. */
        fun checked(path: Path): Path {
            val full = path.toAbsolutePath()
            require(full == full.normalize()) { "Noncanonical project path" }
            var prefix = requireNotNull(full.root)
            for (part in full) {
                prefix = prefix.resolve(part)
                val attrs = try {
                    Files.readAttributes(prefix, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                } catch (_: NoSuchFileException) {
                    require(prefix.parent.toRealPath() == prefix.parent) { "Project path redirected" }
                    return full
                }
                require(!attrs.isSymbolicLink && (attrs.isDirectory || attrs.isRegularFile)) {
                    "Link or special file in project path"
                }
                if (full.fileSystem.separator == "\\") {
                    val flags = Files.getAttribute(prefix, "dos:attributes", NOFOLLOW_LINKS) as Int
                    require(flags and 0x400 == 0) { "Reparse point in project path" }
                }
                require(prefix == full || attrs.isDirectory) { "Invalid project directory" }
            }
            require(full.toRealPath() == full) { "Project path redirected" }
            return full
        }

        fun child(base: Path, relative: String): Path {
            require(relative.isNotBlank() && relative == relative.trim() &&
                relative.none { it == '\\' || it == ':' || it == '$' || it.code < 32 } &&
                relative.split('/').none { it.isEmpty() || it == ".." || it.endsWith(' ') || (it != "." && it.endsWith('.')) }
            ) { "Unsafe or computed project path" }
            val root = checked(base)
            val path = root.resolve(relative).normalize()
            require(path.startsWith(root) && path != root) { "Path escapes project directory" }
            return checked(path)
        }
    }

    val root = checked(project)
    private val rootKey = key(root.also { require(Files.isDirectory(it, NOFOLLOW_LINKS)) })
    private val originals = linkedMapOf<Path, Snapshot?>()

    private class Snapshot(val key: Any, val bytes: ByteArray)
    private class Entry(val path: Path, val pending: Path?, val recovery: Path?, val installed: Snapshot?)

    private fun key(path: Path): Any = requireNotNull(
        Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).fileKey()
    ) { "Cannot establish physical file identity" }

    private fun owned(path: Path): Path {
        require(path.isAbsolute && path != root && path.startsWith(root)) { "Destination outside project" }
        require(checked(path) == path && key(root) == rootKey) { "Project root changed" }
        return path
    }

    private fun snapshot(path: Path): Snapshot? {
        owned(path)
        if (Files.notExists(path, NOFOLLOW_LINKS)) return null
        require(Files.isRegularFile(path, NOFOLLOW_LINKS)) { "Expected regular project file" }
        if (path.fileSystem.supportedFileAttributeViews().contains("unix")) {
            require(Files.getAttribute(path, "unix:nlink", NOFOLLOW_LINKS) == 1) { "Multiply linked file" }
        }
        val id = key(path)
        val data = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readBytes() }
        require(key(owned(path)) == id) { "File replaced during read" }
        return Snapshot(id, data)
    }

    private fun verify(path: Path, expected: Snapshot?) {
        val now = snapshot(path)
        require(if (expected == null) now == null else
            now != null && now.key == expected.key && now.bytes.contentEquals(expected.bytes)
        ) { "Project file changed since analysis" }
    }

    fun readBytes(path: Path): ByteArray {
        if (path !in originals) originals[path] = snapshot(path) else owned(path)
        val original = requireNotNull(originals[path]) { "Missing project input" }
        return original.bytes.copyOf()
    }

    fun readText(path: Path): String = readBytes(path).decodeToString(throwOnInvalidSequence = true)

    fun expectAbsent(path: Path) {
        require(path !in originals || originals[path] == null)
        verify(path, null)
        originals[path] = null
    }

    /** New files use a non-replacing move. A rename installs a verified copy before removing its source. */
    fun commit(
        writes: Map<Path, ByteArray?>,
        moves: Map<Path, Path> = emptyMap(),
        before: (Step, Path) -> Unit = { _, _ -> },
        afterInstall: (Int) -> Unit = {},
    ): Int {
        val edits = LinkedHashMap(writes)
        val copyFrom = mutableMapOf<Path, Path>()
        for ((src, dst) in moves) {
            require(src != dst && src !in edits && dst !in edits && dst in originals && originals[dst] == null) {
                "Conflicting or unverified move"
            }
            edits[dst] = requireNotNull(originals[src]).bytes
            copyFrom[dst] = src
            edits[src] = null
        }
        require(edits.keys.all { it in originals }) { "Unanalysed publication path" }
        originals.forEach { (path, original) -> verify(path, original) }
        val dirs = linkedMapOf<Path, Any>()
        val temps = linkedMapOf<Path, Snapshot>()
        val journal = mutableListOf<Entry>()

        fun sibling(path: Path, role: String, source: Path?, bytes: ByteArray): Path {
            val temp = Files.createTempFile(owned(path).parent, ".modporter-$role-", ".tmp")
            temps[temp] = requireNotNull(snapshot(temp))
            if (source != null) {
                verify(source, originals.getValue(source))
                Files.copy(source, temp, REPLACE_EXISTING, COPY_ATTRIBUTES, NOFOLLOW_LINKS)
                temps[temp] = requireNotNull(snapshot(temp))
                require(temps.getValue(temp).bytes.contentEquals(requireNotNull(originals[source]).bytes))
            }
            if (role == "pending") {
                verify(temp, temps.getValue(temp))
                Files.write(temp, bytes, WRITE, TRUNCATE_EXISTING, NOFOLLOW_LINKS)
            }
            val ready = requireNotNull(snapshot(temp))
            require(ready.key == temps.getValue(temp).key && ready.bytes.contentEquals(bytes))
            temps[temp] = ready
            return temp
        }

        fun cleanup(cause: Throwable?): Int {
            var retained = 0
            for ((temp, expected) in temps) {
                try {
                    before(Step.CLEANUP, temp)
                    verify(temp, expected)
                    Files.delete(temp)
                } catch (failure: Exception) {
                    retained++
                    cause?.addSuppressed(failure)
                    try {
                        log.log(Level.WARNING, "Retained publication file $temp", failure)
                    } catch (logging: Exception) {
                        failure.addSuppressed(logging)
                    }
                }
            }
            return retained
        }

        try {
            val prepared = edits.map { (path, bytes) ->
                before(Step.PREPARE, path)
                val original = originals.getValue(path)
                verify(path, original)
                require(original != null || bytes != null) { "Missing deletion source" }
                var dir = root
                for (part in root.relativize(path.parent)) {
                    dir = dir.resolve(part)
                    if (Files.notExists(dir, NOFOLLOW_LINKS)) {
                        Files.createDirectory(owned(dir))
                        dirs[dir] = key(dir)
                    }
                }
                val recovery = original?.let { sibling(path, "recovery", path, it.bytes) }
                val source = if (original != null) path else copyFrom[path]
                val pending = bytes?.let { sibling(path, "pending", source, it) }
                Entry(path, pending, recovery, pending?.let { temps.getValue(it) })
            }
            originals.forEach { (path, original) -> verify(path, original) }
            for (entry in prepared) {
                val path = entry.path
                val pending = entry.pending
                before(if (pending == null) Step.DELETE else Step.INSTALL, path)
                if (pending != null) verify(pending, entry.installed)
                entry.recovery?.let { verify(it, temps.getValue(it)) }
                verify(path, originals.getValue(path))
                when {
                    pending == null -> Files.delete(path)
                    entry.recovery == null -> Files.move(pending, path)
                    else -> Files.move(pending, path, ATOMIC_MOVE, REPLACE_EXISTING)
                }
                journal.add(entry)
                if (pending != null) temps.remove(pending)
                verify(path, entry.installed)
                afterInstall(journal.size)
            }
        } catch (failure: Throwable) {
            for (entry in journal.asReversed()) {
                val backup = entry.recovery
                val saved = backup?.let { temps.remove(it) }
                try {
                    before(Step.RESTORE, entry.path)
                    if (backup != null) verify(backup, requireNotNull(saved))
                    verify(entry.path, entry.installed)
                    when {
                        backup == null -> Files.delete(entry.path)
                        entry.pending == null -> Files.move(backup, entry.path)
                        else -> Files.move(backup, entry.path, ATOMIC_MOVE, REPLACE_EXISTING)
                    }
                } catch (restore: Exception) {
                    failure.addSuppressed(restore)
                    log.log(Level.SEVERE, "Rollback failed, recovery=$backup", restore)
                }
            }
            cleanup(failure)
            for ((dir, id) in dirs.entries.toList().asReversed()) {
                try {
                    require(key(owned(dir)) == id)
                    Files.delete(dir)
                } catch (restore: Exception) {
                    failure.addSuppressed(restore)
                }
            }
            throw failure
        }
        return cleanup(null)
    }
}
