package com.modporter.rules.fabric1192toforge1192

import com.modporter.registry.PhysicalIdentity
import com.modporter.registry.PublicationLease
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions

/** Pin the workspace and all live parents before the first publication callback. */
internal class Journal(private val dir: Path, paths: Collection<Path>) : AutoCloseable {
    private val root = dir.parent
    private val parents = linkedMapOf<Path, Any>()
    private val slots = linkedMapOf<Path, Any>()
    private val windows = dir.fileSystem.separator == "\\"
    private val lease: PublicationLease
    private var lost = false

    private fun key(attrs: BasicFileAttributes, directory: Boolean): Any {
        check(if (directory) attrs.isDirectory else attrs.isRegularFile)
        val id = requireNotNull(attrs.fileKey())
        // Some providers report last-modified time for an unavailable birth time.
        return if (directory) id else id to attrs.creationTime()
    }

    private fun identity(path: Path, directory: Boolean = false): Any {
        check(path.toRealPath() == path)
        val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (!windows) return key(attrs, directory)
        check(if (directory) attrs.isDirectory else attrs.isRegularFile)
        val fileId = PhysicalIdentity.key(path)
        return if (directory) fileId else fileId to attrs.creationTime()
    }

    init {
        parents[root] = identity(root, true)
        lease = PublicationLease(root, parents.getValue(root))
        try {
            for (path in paths) {
                checkProjectPath(root, path)
                var parent = path.parent
                while (parent != root) {
                    if (Files.exists(parent, NOFOLLOW_LINKS)) parents[parent] = identity(parent, true)
                    parent = parent.parent
                }
            }
            val created = if ("posix" in dir.fileSystem.supportedFileAttributeViews()) {
                Files.createDirectory(dir, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
            } else Files.createDirectory(dir)
            parents[dir] = identity(created, true)
            verify()
        } catch (failure: Throwable) {
            lease.close()
            throw failure
        }
    }

    override fun close() = lease.close()

    fun verify() {
        lease.requireHeld()
        check(!lost) { "Journal ownership lost" }
        try {
            for ((path, expected) in parents) check(identity(path, true) == expected)
        } catch (failure: Exception) {
            lost = true
            throw IOException("Publication directory replaced. Retain recovery files", failure)
        }
    }

    fun createParent(path: Path): Path {
        verify()
        check(path.parent in parents && path !in parents)
        parents[path] = identity(Files.createDirectory(path), true)
        return path
    }

    // Reopen only a handle that proves the original directory identity. Windows
    // has no SecureDirectoryStream and uses non-replacing native moves.
    private fun <T> relative(parent: Path, action: (SecureDirectoryStream<Path>?) -> T): T {
        verify()
        val expected = parents.getValue(parent)
        if (parent.fileSystem.separator == "\\") return action(null)
        return Files.newDirectoryStream(parent).use { stream ->
            check(stream is SecureDirectoryStream<Path>)
            val attrs = stream.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes()
            check(key(attrs, true) == expected)
            action(stream)
        }
    }

    fun stage(path: Path, text: String) {
        check(path.parent == dir && path !in slots)
        verify()
        val bytes = text.toByteArray()
        if (windows) {
            // Deny delete sharing until the native ID is captured from the protected name.
            Files.newByteChannel(path, CREATE_NEW, WRITE, com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE).use {
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) it.write(buffer)
                verify()
                slots[path] = identity(path)
            }
        } else {
            val id = lease.stage(path, parents.getValue(dir), bytes)
            val observed = identity(path)
            check((observed as Pair<*, *>).first == id) { "Staging name replaced" }
            slots[path] = observed
        }
        owned(path)
        check(Files.readString(path) == text)
        owned(path)
    }

    fun owned(path: Path) {
        verify()
        check(path.parent == dir && identity(path) == slots.getValue(path)) { "Journal entry replaced" }
    }

    fun verifyAll() {
        verify()
        slots.keys.forEach(::owned)
        Files.list(dir).use { entries -> check(entries.toList().toSet() == slots.keys) }
        verify()
    }

    /** No reservation gap. A competing destination is never overwritten. */
    fun claim(path: Path, slot: Path, review: () -> Unit) {
        check(slot.parent == dir && slot !in slots)
        verify()
        val expected = identity(path)
        review()
        verify()
        check(identity(path) == expected)
        lease.withdraw(path, parents.getValue(path.parent), slot, parents.getValue(dir))
        verify()
        if (identity(slot) != expected) {
            lost = true
            throw IOException("Concurrent edit during withdrawal. Retain journal")
        }
        slots[slot] = expected
    }

    fun link(path: Path, slot: Path): Path {
        owned(slot)
        check(path.parent in parents)
        if (windows) Files.createLink(path, slot)
        else lease.install(slot, parents.getValue(dir), requireNotNull((slots.getValue(slot) as Pair<*, *>).first),
            path, parents.getValue(path.parent))
        verify()
        check(identity(path) == slots.getValue(slot))
        if (path.parent == dir) slots[path] = slots.getValue(slot)
        return path
    }

    fun remove(path: Path, before: (Path) -> Unit = {}) {
        owned(path)
        before(path)
        relative(dir) { handle ->
            owned(path)
            if (handle == null) Files.delete(path)
            else {
                val attrs = handle.getFileAttributeView(path.fileName,
                    BasicFileAttributeView::class.java, NOFOLLOW_LINKS).readAttributes()
                check(key(attrs, false) == slots.getValue(path))
                handle.deleteFile(path.fileName)
            }
            slots.remove(path)
        }
    }

    fun removeDirectory(path: Path = dir) {
        if (path == dir) check(slots.isEmpty())
        relative(path.parent) { parent ->
            verify()
            check(path in parents && path != root)
            if (parent == null) Files.delete(path)
            else {
                val attrs = parent.getFileAttributeView(path.fileName,
                    BasicFileAttributeView::class.java, NOFOLLOW_LINKS).readAttributes()
                check(key(attrs, true) == parents.getValue(path))
                parent.deleteDirectory(path.fileName)
            }
            parents.remove(path)
        }
    }
}
