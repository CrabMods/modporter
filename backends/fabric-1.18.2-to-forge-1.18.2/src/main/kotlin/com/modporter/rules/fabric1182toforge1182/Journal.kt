package com.modporter.rules.fabric1182toforge1182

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
internal class Journal(private val dir: Path, paths: Collection<Path>) {
    private val root = dir.parent
    private val parents = linkedMapOf<Path, Any>()
    private val slots = linkedMapOf<Path, Any>()
    private var lost = false

    private fun key(attrs: BasicFileAttributes, directory: Boolean): Any {
        check(if (directory) attrs.isDirectory else attrs.isRegularFile)
        val id = requireNotNull(attrs.fileKey())
        // Some providers report last-modified time for an unavailable birth time.
        return if (directory) id else id to attrs.creationTime()
    }

    private fun identity(path: Path, directory: Boolean = false): Any {
        check(path.toRealPath() == path)
        return key(Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS), directory)
    }

    init {
        parents[root] = identity(root, true)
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
    }

    fun verify() {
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
        relative(dir) { handle ->
            val options = setOf(CREATE_NEW, WRITE)
            val channel = if (handle == null) Files.newByteChannel(path, options)
                else handle.newByteChannel(path.fileName, options)
            channel.use {
                verify()
                slots[path] = identity(path)
                val bytes = ByteBuffer.wrap(text.toByteArray())
                while (bytes.hasRemaining()) it.write(bytes)
            }
            owned(path)
            check(Files.readString(path) == text)
            owned(path)
        }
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

    /** No move into an absent, predictable slot. On Unix reserve it exclusively,
     * then verify both directory handles and the reservation before renameat. */
    fun claim(path: Path, slot: Path, review: () -> Unit) {
        check(slot.parent == dir && slot !in slots)
        relative(path.parent) { source ->
            relative(dir) { target ->
                val expected = identity(path)
                review()
                if (target != null) stage(slot, "")
                verify()
                check(identity(path) == expected)
                if (target == null) {
                    Files.move(path, slot)
                } else {
                    owned(slot)
                    val reservation = target.getFileAttributeView(slot.fileName,
                        BasicFileAttributeView::class.java, NOFOLLOW_LINKS).readAttributes()
                    check(key(reservation, false) == slots.getValue(slot))
                    requireNotNull(source).move(path.fileName, target, slot.fileName)
                }
                slots.remove(slot)
                verify()
                val actual = identity(slot)
                if (actual != expected) {
                    // Never install an unverified slot under a public name.
                    lost = true
                    throw IOException("Concurrent edit during withdrawal. Retain journal")
                }
                slots[slot] = expected
            }
        }
    }

    fun link(path: Path, slot: Path): Path {
        owned(slot)
        check(path.parent in parents)
        Files.createLink(path, slot)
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
            if (parent == null) Files.delete(path) else parent.deleteDirectory(path.fileName)
            parents.remove(path)
        }
    }
}
