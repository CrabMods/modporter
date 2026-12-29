package com.modporter.core.pipeline

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.win32.StdCallLibrary
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/** Object identity survives renames. Never treat two null file keys as proof of ownership. */
internal data class EntryIdentity private constructor(val key: Any, val directory: Boolean) {
    fun verify(path: Path) {
        require(this == read(path)) { "Transaction entry replaced during migration" }
    }

    companion object {
        fun read(path: Path): EntryIdentity {
            StagedProject.checkComponents(path)
            val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            return EntryIdentity(identityKey(path, attrs.fileKey()), attrs.isDirectory)
        }

        internal fun identityKey(path: Path, key: Any?): Any {
            // Windows JDK 21 may expose a null BasicFileAttributes.fileKey().
            if (path.fileSystem.separator == "\\") return WindowsIdentity.read(path)
            if (key != null) return key
            return Files.readAttributes(path, "unix:dev,ino", NOFOLLOW_LINKS)
        }
    }
}

private object WindowsIdentity {
    private interface Kernel : StdCallLibrary {
        fun CreateFileW(name: WString, access: Int, share: Int, security: Pointer?, disposition: Int,
                        flags: Int, template: Pointer?): Pointer?
        fun GetFileInformationByHandle(handle: Pointer, info: Pointer): Int
        fun CloseHandle(handle: Pointer): Int
    }

    private val kernel = Native.load("kernel32", Kernel::class.java)

    fun read(path: Path): Any {
        // Share read/write/delete, OPEN_EXISTING, BACKUP_SEMANTICS | OPEN_REPARSE_POINT.
        val handle = kernel.CreateFileW(WString(path.toString()), 0, 7, null, 3, 0x02200000, null)
        if (handle == null || Pointer.nativeValue(handle) == -1L) throw IOException("Cannot open transaction entry")
        try {
            Memory(52).use { info ->
                if (kernel.GetFileInformationByHandle(handle, info) == 0) throw IOException("Cannot identify transaction entry")
                require(info.getInt(0) and 0x400 == 0) { "Reparse point in transaction" }
                // BY_HANDLE_FILE_INFORMATION: volume serial, file index high/low.
                return Triple(info.getInt(28), info.getInt(44), info.getInt(48))
            }
        } finally {
            kernel.CloseHandle(handle)
        }
    }
}
