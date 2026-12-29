package com.modporter.registry

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.win32.StdCallLibrary
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.StandardOpenOption.WRITE

private interface LinuxFiles : Library {
    fun open(path: String, flags: Int): Int
    fun openat(parent: Int, name: String, flags: Int, mode: Int): Int
    fun close(fd: Int): Int
    fun flock(fd: Int, operation: Int): Int
    fun renameat2(src: Int, from: String, dst: Int, to: String, flags: Int): Int
    fun linkat(src: Int, from: String, dst: Int, to: String, flags: Int): Int
}

private interface WindowsLease : StdCallLibrary {
    fun MoveFileExW(source: WString, target: WString, flags: Int): Int
    fun CreateSemaphoreW(attributes: Pointer?, initial: Int, maximum: Int, name: WString): Pointer?
    fun WaitForSingleObject(handle: Pointer, milliseconds: Int): Int
    fun ReleaseSemaphore(handle: Pointer, count: Int, previous: Pointer?): Int
    fun CloseHandle(handle: Pointer): Int
}

/**
 * A local, single-writer workspace. Every participating publisher locks the physical root,
 * independent of route, journal spelling, JVM or temporary directory. No lock file to unlink.
 * Arbitrary external writers must be quiescent throughout publication and recovery.
 */
class PublicationLease(root: Path, expected: Any) : AutoCloseable {
    private val windows = root.fileSystem.separator == "\\"
    private val linux by lazy { Native.load("c", LinuxFiles::class.java) }
    private val win by lazy { Native.load("kernel32", WindowsLease::class.java) }
    private var sem: Pointer? = null
    private var fd = -1

    private fun checked(result: Int, operation: String): Int {
        if (result < 0) throw IOException("$operation failed (errno ${Native.getLastError()})")
        return result
    }

    private fun descriptor(n: Int) = Path.of("/proc/self/fd/$n")
    private fun id(n: Int, directory: Boolean): Any {
        val attrs = Files.readAttributes(descriptor(n), BasicFileAttributes::class.java)
        check(if (directory) attrs.isDirectory else attrs.isRegularFile)
        return requireNotNull(attrs.fileKey())
    }

    init {
        require(root.fileSystem === java.nio.file.FileSystems.getDefault())
        if (windows) {
            val handle = win.CreateSemaphoreW(null, 1, 1, WString("Global\\ModPorter-$expected"))
                ?: throw IOException("Cannot open project semaphore")
            if (win.WaitForSingleObject(handle, 0) != 0) {
                win.CloseHandle(handle)
                throw IOException("Project already in use")
            }
            sem = handle
        } else {
            require(System.getProperty("os.name") == "Linux") { "Unsupported publication platform" }
            val handle = checked(linux.open(root.toString(), CLOEXEC), "open root")
            try {
                check(id(handle, true) == expected)
                checked(linux.flock(handle, 2 or 4), "exclusive nonblocking project lock")
                fd = handle
            } catch (failure: Throwable) {
                linux.close(handle)
                throw failure
            }
        }
    }

    fun requireHeld() = check(fd >= 0 || sem != null) { "Publication lease closed" }

    override fun close() {
        if (fd >= 0) {
            linux.close(fd)
            fd = -1
        }
        sem?.let {
            win.ReleaseSemaphore(it, 1, null)
            win.CloseHandle(it)
            sem = null
        }
    }

    private fun <T> directory(path: Path, expected: Any, action: (Int) -> T): T {
        requireHeld()
        val handle = checked(linux.open(path.toString(), CLOEXEC), "open parent")
        try {
            check(id(handle, true) == expected)
            return action(handle)
        } finally {
            linux.close(handle)
        }
    }

    /** Linux only. The open file description supplies the ID and the bytes. */
    fun stage(path: Path, parent: Any, bytes: ByteArray): Any = directory(path.parent, parent) { dir ->
        val file = checked(linux.openat(dir, path.fileName.toString(), CLOEXEC or 1 or 64 or 128, 384),
            "exclusive staging create")
        try {
            val key = id(file, false)
            Files.write(descriptor(file), bytes, WRITE)
            key
        } finally {
            linux.close(file)
        }
    }

    fun withdraw(path: Path, parent: Any, slot: Path, journal: Any) {
        requireHeld()
        if (windows) {
            check(PhysicalIdentity.key(path.parent) == parent && PhysicalIdentity.key(slot.parent) == journal)
            // Neither MOVEFILE_REPLACE_EXISTING nor MOVEFILE_COPY_ALLOWED.
            if (win.MoveFileExW(WString(path.toString()), WString(slot.toString()), 0) == 0)
                throw IOException("Non-replacing withdrawal failed (Windows ${Native.getLastError()})")
            return
        }
        directory(path.parent, parent) { src ->
            directory(slot.parent, journal) { dst ->
                checked(linux.renameat2(src, path.fileName.toString(), dst, slot.fileName.toString(), 1),
                    "RENAME_NOREPLACE")
            }
        }
    }

    fun install(slot: Path, journal: Any, expected: Any, path: Path, parent: Any) {
        directory(slot.parent, journal) { src ->
            directory(path.parent, parent) { dst ->
                val file = checked(linux.openat(src, slot.fileName.toString(), CLOEXEC, 0), "open slot")
                try {
                    check(id(file, false) == expected)
                    // AT_SYMLINK_FOLLOW resolves only our pinned proc descriptor. linkat never replaces.
                    checked(linux.linkat(-100, descriptor(file).toString(), dst, path.fileName.toString(), 0x400),
                        "linkat")
                } finally {
                    linux.close(file)
                }
            }
        }
    }

    private companion object {
        const val CLOEXEC = 0x80000
    }
}
