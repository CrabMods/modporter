package com.modporter.rules.forge1165tofabric1165

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.WString
import com.sun.jna.win32.StdCallLibrary
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystems
import java.nio.file.Path

// ATOMIC_MOVE permits replacement. A separate existence test (including the
// JDK Unix provider's ordinary move) cannot implement atomic no-replace.
internal object ExclusiveMove {
    private interface Linux : Library {
        fun renameat2(fromDir: Int, from: ByteArray, toDir: Int, to: ByteArray, flags: Int): Int
    }

    private interface Darwin : Library {
        fun renamex_np(from: ByteArray, to: ByteArray, flags: Int): Int
    }

    private interface Windows : StdCallLibrary {
        fun MoveFileExW(from: WString, to: WString, flags: Int): Int
    }

    private val linux by lazy { Native.load(Platform.C_LIBRARY_NAME, Linux::class.java) }
    private val darwin by lazy { Native.load(Platform.C_LIBRARY_NAME, Darwin::class.java) }
    private val windows by lazy { Native.load("kernel32", Windows::class.java) }

    private fun absolute(path: Path): String {
        val value = path.toAbsolutePath()
        if (path.fileSystem !== FileSystems.getDefault() || Path.of(value.toString()) != value) {
            throw IOException("Cannot represent publication path")
        }
        return value.toString()
    }

    fun move(source: Path, target: Path) {
        val from = absolute(source)
        val to = absolute(target)
        try {
            val ok = when {
                Platform.isLinux() -> // AT_FDCWD, RENAME_NOREPLACE
                    linux.renameat2(-100, Native.toByteArray(from, "UTF-8"), -100, Native.toByteArray(to, "UTF-8"), 1) == 0
                Platform.isMac() -> // RENAME_EXCL
                    darwin.renamex_np(Native.toByteArray(from, "UTF-8"), Native.toByteArray(to, "UTF-8"), 4) == 0
                Platform.isWindows() -> windows.MoveFileExW(WString(from), WString(to), 0) != 0
                else -> throw IOException("Atomic no-replace is unavailable on this platform")
            }
            if (!ok) {
                val code = Native.getLastError()
                val occupied = if (Platform.isWindows()) code == 80 || code == 183 else code == 17
                if (occupied) throw FileAlreadyExistsException(to)
                throw IOException("Atomic no-replace failed (OS error $code)")
            }
        } catch (missing: LinkageError) {
            throw IOException("Atomic no-replace is unavailable", missing)
        }
    }
}
