package com.modporter.core.pipeline

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

/** Single-writer project transaction. Atomic sibling moves and hard links are prerequisites.
 * Refusals stage nothing. Recovery never replaces an unknown destination. */
class ProjectFileTransaction(private val root: Path) {
    private data class Snapshot(val key: Any, val modified: FileTime, val text: String)
    private val originals = linkedMapOf<Path, Snapshot>()

    fun checkPath(file: Path) {
        require(root.isAbsolute && root.normalize() == root && root.toRealPath() == root &&
            Files.isDirectory(root, NOFOLLOW_LINKS) && file.startsWith(root) && file.normalize() == file) {
            "Unsafe project path"
        }
        var path = root
        for (part in root.relativize(file)) {
            path = path.resolve(part)
            if (!Files.notExists(path, NOFOLLOW_LINKS)) {
                require(!Files.isSymbolicLink(path) && path.toRealPath() == path) { "Indirect project input" }
            }
        }
    }

    private fun attributes(path: Path): BasicFileAttributes {
        checkPath(path)
        val a = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        require(a.isRegularFile && a.fileKey() != null) { "Cannot establish project file identity" }
        return a
    }

    private fun snapshot(file: Path): Snapshot {
        val before = attributes(file)
        val text = Files.newInputStream(file, NOFOLLOW_LINKS).use { it.readBytes().decodeToString(throwOnInvalidSequence = true) }
        val after = attributes(file)
        require(before.fileKey() == after.fileKey() && before.lastModifiedTime() == after.lastModifiedTime() &&
            before.size() == after.size()) { "Project file changed during read" }
        return Snapshot(requireNotNull(after.fileKey()), after.lastModifiedTime(), text)
    }

    fun read(file: Path): String = originals.getOrPut(file) { snapshot(file) }.text

    fun publish(
        edits: Map<Path, String>,
        inventory: (Set<Path>) -> Unit,
        current: (Path) -> Unit,
        install: (Path, Path) -> Unit,
        cleanup: (Path) -> Unit,
        cleanupFailed: (Path, Exception, Exception?) -> Unit,
        recoveryFailed: (Path, Path, Exception, Exception) -> Unit,
        restore: (Path, Path) -> Unit = { backup, file -> Files.createLink(file, backup) },
    ) {
        val temporary = linkedMapOf<Path, Any>()
        val staged = linkedMapOf<Path, Path>()
        val backups = linkedMapOf<Path, Path>()
        val expected = mutableMapOf<Path, Snapshot>()
        val anchors = mutableMapOf<Path, Path>()
        val journal = linkedMapOf<Path, Snapshot>()
        var primary: Exception? = null
        fun verify(file: Path, old: Snapshot) {
            check(snapshot(file) == old) { "Input changed during migration" }
        }
        fun validate() {
            inventory(temporary.keys)
            for ((file, old) in originals) {
                current(file)
                verify(file, journal[file] ?: old)
                if (file in journal) require(Files.isSameFile(file, anchors.getValue(file))) {
                    "Installed file changed ownership"
                }
            }
        }
        fun temp(file: Path, suffix: String): Path {
            checkPath(file)
            val path = Files.createTempFile(file.parent, ".modporter-", suffix)
            temporary[path] = requireNotNull(attributes(path).fileKey())
            return path
        }
        fun copy(file: Path, suffix: String, text: String): Path {
            val path = temp(file, suffix)
            Files.copy(file, path, REPLACE_EXISTING, COPY_ATTRIBUTES, NOFOLLOW_LINKS)
            temporary[path] = requireNotNull(attributes(path).fileKey())
            if (suffix == ".new") Files.writeString(path, text, TRUNCATE_EXISTING, NOFOLLOW_LINKS)
            val state = snapshot(path)
            require(state.text == text) { "Staged file differs from plan" }
            expected[path] = state
            return path
        }
        fun rollback(file: Path, installed: Snapshot, failure: Exception) {
            val backup = backups.getValue(file)
            try {
                val live = snapshot(file)
                if (live == originals.getValue(file)) return
                require(live == installed && Files.isSameFile(file, anchors.getValue(file))) { "Destination changed after installation" }
                verify(backup, expected.getValue(backup))
                val displaced = temp(file, ".displaced")
                Files.move(file, displaced, ATOMIC_MOVE, REPLACE_EXISTING)
                temporary[displaced] = installed.key
                try {
                    verify(displaced, installed)
                    require(Files.isSameFile(displaced, anchors.getValue(file)))
                    restore(backup, file)
                } catch (problem: Exception) {
                    try {
                        Files.createLink(file, displaced)
                    } catch (conflict: Exception) {
                        temporary.remove(displaced)
                        recoveryFailed(file, displaced, conflict, failure)
                    }
                    throw problem
                }
            } catch (problem: Exception) {
                temporary.remove(backup)
                recoveryFailed(file, backup, problem, failure)
            }
        }
        try {
            validate()
            for ((file, text) in edits) {
                current(file)
                val old = originals.getValue(file)
                verify(file, old)
                backups[file] = copy(file, ".old", old.text)
                val stage = copy(file, ".new", text)
                staged[file] = stage
                // Keep the inode alive so a replaced file cannot reuse its file key.
                val anchor = Files.createLink(stage.resolveSibling("${stage.fileName}.identity"), stage)
                anchors[file] = anchor
                temporary[anchor] = expected.getValue(stage).key
            }
            validate()
            for ((file, stage) in staged) {
                inventory(temporary.keys)
                current(file)
                val backup = backups.getValue(file)
                verify(backup, expected.getValue(backup))
                val next = expected.getValue(stage)
                verify(stage, next)
                require(Files.isSameFile(stage, anchors.getValue(file))) { "Staged file changed ownership" }
                verify(file, originals.getValue(file))
                // A mover can throw after the kernel has already performed the rename.
                journal[file] = next
                install(stage, file)
                temporary.remove(stage)
            }
            validate()
        } catch (failure: Exception) {
            primary = failure
            for ((file, state) in journal.entries.toList().asReversed()) rollback(file, state, failure)
            throw failure
        } finally {
            for ((file, key) in temporary) {
                try {
                    checkPath(file)
                    if (Files.notExists(file, NOFOLLOW_LINKS)) continue
                    require(attributes(file).fileKey() == key) { "Temporary file changed ownership" }
                    if (file in anchors.values) Files.delete(file) else cleanup(file)
                } catch (problem: Exception) {
                    cleanupFailed(file, problem, primary)
                }
            }
        }
    }
}
