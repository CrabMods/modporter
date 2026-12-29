package com.modporter.rules.fabric1211toneoforge1211

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.win32.StdCallLibrary
import java.nio.file.FileSystems
import java.nio.file.Path

/** Windows NIO can return a null fileKey even on local NTFS volumes. */
private data class WindowsFileId(val volume: Long, val low: Long, val high: Long)

private interface FileApi : StdCallLibrary {
    fun CreateFileW(
        path: WString, access: Int, share: Int, security: Pointer?, disposition: Int,
        flags: Int, template: Pointer?,
    ): Pointer?

    fun GetFileInformationByHandle(file: Pointer, info: Pointer): Int
    fun GetFileInformationByHandleEx(file: Pointer, kind: Int, info: Pointer, size: Int): Int
    fun CloseHandle(file: Pointer): Int
}

internal object WindowsProjectIdentity {
    private const val SHARE_READ_WRITE_DELETE = 7
    private const val OPEN_EXISTING = 3
    private const val OPEN_REPARSE_POINT = 0x00200000
    private const val BACKUP_SEMANTICS = 0x02000000
    private const val REPARSE_POINT = 0x400
    private const val DIRECTORY = 0x10
    private const val FILE_ID_INFO = 18
    private const val UNKNOWN = "Unverifiable Windows project path"

    private val api by lazy { Native.load("kernel32", FileApi::class.java) }

    fun key(path: Path, directory: Boolean): Any {
        owned(path.fileSystem === FileSystems.getDefault() && path.isAbsolute, UNKNOWN)
        val filename = path.toString()
        val extended = if (filename.startsWith("\\\\")) "\\\\?\\UNC\\" + filename.drop(2)
            else "\\\\?\\" + filename
        // Open the entry itself, with metadata-only access. Check its type, link
        // count and 128-bit ID on the same handle, including for directories.
        val file = api.CreateFileW(
            WString(extended), 0, SHARE_READ_WRITE_DELETE, null, OPEN_EXISTING,
            BACKUP_SEMANTICS or OPEN_REPARSE_POINT, null,
        ) ?: throw FabricProjectProblem(UNKNOWN)
        owned(Pointer.nativeValue(file) != -1L, UNKNOWN)
        try {
            Memory(52L).use { info ->
                owned(api.GetFileInformationByHandle(file, info) != 0, UNKNOWN)
                // BY_HANDLE_FILE_INFORMATION: attributes and nNumberOfLinks.
                val flags = info.getInt(0L)
                owned(flags and REPARSE_POINT == 0 && (flags and DIRECTORY != 0) == directory, UNKNOWN)
                owned(directory || info.getInt(40L) == 1, "Hard-linked project file")
                // FILE_ID_INFO: volume serial followed by FILE_ID_128.
                owned(api.GetFileInformationByHandleEx(file, FILE_ID_INFO, info, 24) != 0, UNKNOWN)
                val low = info.getLong(8L)
                val high = info.getLong(16L)
                owned(low != 0L || high != 0L, UNKNOWN)
                return WindowsFileId(info.getLong(0L), low, high)
            }
        } finally {
            api.CloseHandle(file)
        }
    }
}
