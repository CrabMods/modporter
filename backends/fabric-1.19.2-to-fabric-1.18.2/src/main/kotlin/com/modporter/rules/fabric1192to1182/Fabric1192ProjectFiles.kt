package com.modporter.rules.fabric1192to1182

import com.modporter.core.pipeline.ProjectCopy
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.BasicFileAttributes

internal class InvalidProjectInput(val file: Path, message: String) : IllegalArgumentException(message)

/** An input string is never a filesystem path until its portable spelling has been checked. */
internal class Fabric1192ProjectFiles(project: Path) {
    val root = project.toAbsolutePath().normalize()

    init {
        if (attributes(root)?.isDirectory != true || root.toRealPath() != root) {
            throw InvalidProjectInput(root, "Expected an unlinked project root")
        }
    }

    private fun attributes(path: Path): BasicFileAttributes? {
        val attrs = try {
            Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            return null
        }
        if (ProjectCopy.isLinkedInput(path, attrs)) {
            throw InvalidProjectInput(path, "Linked or reparse project input")
        }
        return attrs
    }

    fun resolve(base: Path, name: String, declaration: Path): Path {
        val parts = name.replace('\\', '/').split('/')
        if (parts.any { it.isBlank() || it == ".." || it == "." || ':' in it ||
                it.endsWith(' ') || it.endsWith('.') || it.any { c -> c.code < 32 } }) {
            throw InvalidProjectInput(declaration, "Expected a literal relative project path without traversal")
        }
        return checked(base.resolve(parts.joinToString("/")))
    }

    fun checked(path: Path): Path {
        val absolute = path.toAbsolutePath()
        if (!absolute.startsWith(root) || absolute.normalize() != absolute) {
            throw InvalidProjectInput(root, "Path outside the owned project")
        }
        var current = root
        if (attributes(current)?.isDirectory != true) throw InvalidProjectInput(root, "Missing project root")
        for (part in root.relativize(absolute)) {
            current = current.resolve(part)
            if (attributes(current) == null) break
        }
        return absolute
    }

    // Validate children before descending. The symbol solver can also open non-enumerated files.
    fun checkTree(directory: Path) {
        Files.newDirectoryStream(checked(directory)).use { entries ->
            for (entry in entries) {
                if (attributes(entry)?.isDirectory == true) checkTree(entry)
            }
        }
    }

    /**
     * Move originals intact into before/<project-relative path>. Backups are consumed only
     * by successful restoration or after commit. Atomic moves fail closed across filesystems.
     */
    fun publish(
        writes: Map<Path, String>,
        beforeMove: (Path, Boolean) -> Unit,
        afterMove: (Path) -> Unit,
    ) {
        if (writes.isEmpty()) return
        writes.keys.forEach { checked(it) }
        val work = Files.createTempDirectory(checked(root), ".modporter-recovery-")
        val created = mutableListOf<Path>()
        val temporary = mutableListOf<Path>()
        val journal = mutableListOf<Pair<Path, Path?>>()
        fun ensureDir(dir: Path, tracked: MutableList<Path>) {
            if (attributes(checked(dir)) != null) return
            ensureDir(dir.parent, tracked)
            Files.createDirectory(checked(dir))
            tracked.add(dir)
        }
        var failure: Throwable? = null
        var retain = false
        try {
            val prepared = writes.entries.mapIndexed { index, (path, text) ->
                val staged = checked(work.resolve("new-$index"))
                temporary.add(staged)
                val old = attributes(checked(path))
                if (old != null) {
                    if (!old.isRegularFile) throw InvalidProjectInput(path, "Expected a regular file")
                    Files.copy(checked(path), checked(staged), NOFOLLOW_LINKS, COPY_ATTRIBUTES)
                } else {
                    Files.createFile(checked(staged))
                }
                Files.writeString(checked(staged), text, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING,
                    java.nio.file.StandardOpenOption.WRITE, NOFOLLOW_LINKS)
                path to staged
            }
            for ((path, staged) in prepared) {
                ensureDir(path.parent, created)
                beforeMove(path, false)
                val backup = if (attributes(checked(path)) != null) {
                    val original = work.resolve("before").resolve(root.relativize(path))
                    ensureDir(original.parent, temporary)
                    Files.move(checked(path), checked(original), ATOMIC_MOVE)
                    temporary.add(original)
                    original
                } else null
                journal.add(path to backup)
                Files.move(checked(staged), checked(path), ATOMIC_MOVE)
                afterMove(path)
            }
        } catch (problem: Throwable) {
            failure = problem
            fun restore(action: () -> Unit) {
                try {
                    action()
                } catch (error: Throwable) {
                    retain = true
                    problem.addSuppressed(error)
                }
            }
            for ((path, backup) in journal.asReversed()) restore {
                beforeMove(path, true)
                if (backup == null) Files.deleteIfExists(checked(path))
                else Files.move(checked(backup), checked(path), ATOMIC_MOVE, REPLACE_EXISTING)
            }
            for (dir in created.asReversed()) restore { Files.delete(checked(dir)) }
            if (retain) throw IOException("Rollback incomplete. Recovery retained in ${work.fileName}", problem)
            throw problem
        } finally {
            if (!retain) {
                try {
                    for (path in temporary.asReversed()) Files.deleteIfExists(checked(path))
                    Files.delete(checked(work))
                } catch (cleanup: Throwable) {
                    if (failure != null) failure.addSuppressed(cleanup)
                    else throw IOException("Publication committed. Cleanup incomplete in ${work.fileName}", cleanup)
                }
            }
        }
    }
}
