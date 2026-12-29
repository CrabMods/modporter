package com.modporter.core.io

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.win32.StdCallLibrary
import java.io.IOException
import java.io.InputStream
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

/**
 * Fail-closed physical file-identity failure.
 *
 * Diagnostic messages are fixed, host-path-free constants so callers may surface them
 * in public reports without leaking private machine paths.
 */
class PhysicalFileIdentityException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

/**
 * Non-null, OS-backed physical identity for a canonical regular file or directory.
 *
 * Because a missing or `null` NIO `BasicFileAttributes.fileKey()` can never construct a
 * [FileKey], callers cannot accidentally treat `null == null` as proof of unchanged identity.
 */
sealed interface FileKey {
    /** Non-null NIO file key supplied by POSIX or another NIO provider (for example `(dev, ino)`). */
    data class Nio(val key: Any) : FileKey

    /** Windows NTFS/ReFS 128-bit `FILE_ID_INFO` identity verified on an open non-reparse handle. */
    data class Windows(val volumeSerial: Long, val fileIdLow: Long, val fileIdHigh: Long) : FileKey {
        init {
            require(fileIdLow != 0L || fileIdHigh != 0L) { "Windows file ID must be non-zero" }
        }
    }
}

/**
 * Cross-platform, fail-closed physical file-identity verifier.
 *
 * - Enforces canonical paths (`isAbsolute`, `normalize()`, `toRealPath() == path`), rejecting
 *   symlinked ancestors, case/short-name aliases, symlinks, reparse points, special files, and
 *   multi-link hard links (`unix:nlink != 1` on Unix; `nNumberOfLinks != 1` on Windows).
 * - On POSIX/Unix, requires a non-null `BasicFileAttributes.fileKey()`.
 * - On Windows default filesystems where `BasicFileAttributes.fileKey()` is `null` on NTFS,
 *   opens the entry itself with `FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT`
 *   and verifies reparse attributes, entry kind, link count, and 128-bit `FILE_ID_INFO` on the
 *   same handle.
 * - Fails closed with [PhysicalFileIdentityException] whenever identity cannot be proved.
 */
class PhysicalFileIdentity(
    private val probe: SystemProbe = DefaultSystemProbe,
) {
    enum class ExpectedKind {
        REGULAR_FILE,
        DIRECTORY,
        REGULAR_FILE_OR_DIRECTORY,
    }

    /** Verified physical metadata captured for one canonical non-linked entry. */
    data class EntryIdentity(
        val isDirectory: Boolean,
        val key: FileKey,
        val size: Long,
        val lastModifiedTime: FileTime,
    ) {
        val isRegularFile: Boolean get() = !isDirectory

        /** Strict entity equality: identical kind and non-null OS file key. */
        fun sameEntityAs(other: EntryIdentity): Boolean =
            isDirectory == other.isDirectory && key == other.key

        /** Strict unchanged-entry check: same physical entity, byte size, and modification time. */
        fun unchangedFrom(other: EntryIdentity): Boolean =
            sameEntityAs(other) && size == other.size && lastModifiedTime == other.lastModifiedTime
    }

    /** Verified bytes paired with the stable physical identity observed before and after reading. */
    data class VerifiedBytes(val identity: EntryIdentity, val bytes: ByteArray) {
        override fun equals(other: Any?): Boolean =
            this === other || (other is VerifiedBytes && identity == other.identity && bytes.contentEquals(other.bytes))

        override fun hashCode(): Int = 31 * identity.hashCode() + bytes.contentHashCode()
    }

    /** Attributes observed on an open Windows handle (`BY_HANDLE_FILE_INFORMATION` + `FILE_ID_INFO`). */
    data class WindowsHandleInfo(
        val isDirectory: Boolean,
        val isReparsePoint: Boolean,
        val linkCount: Int,
        val volumeSerial: Long,
        val fileIdLow: Long,
        val fileIdHigh: Long,
    )

    /** Low-level OS observation seam; defaults to NIO + Windows Kernel32 `FILE_ID_INFO`. */
    interface SystemProbe {
        fun isWindowsFileSystem(path: Path): Boolean
        fun toRealPath(path: Path): Path
        fun readBasicAttributes(path: Path): BasicFileAttributes
        fun unixLinkCount(path: Path): Long?
        fun probeWindowsHandle(path: Path, expectedDirectory: Boolean): WindowsHandleInfo
    }

    /**
     * Inspects [path] without following links. Returns `null` only when [path] does not exist
     * at the initial attribute read; throws [PhysicalFileIdentityException] for any link,
     * reparse point, hard link, non-canonical path, kind mismatch, or unprovable identity.
     */
    fun inspectOrNull(
        path: Path,
        expectedKind: ExpectedKind = ExpectedKind.REGULAR_FILE_OR_DIRECTORY,
    ): EntryIdentity? = inspect(path, expectedKind, 1)

    private fun inspect(path: Path, expectedKind: ExpectedKind, requiredLinks: Int): EntryIdentity? {
        if (!path.isAbsolute || path != path.normalize()) {
            throw PhysicalFileIdentityException(ERR_NOT_CANONICAL)
        }
        val attrs = try {
            probe.readBasicAttributes(path)
        } catch (_: NoSuchFileException) {
            return null
        } catch (failure: PhysicalFileIdentityException) {
            throw failure
        } catch (failure: IOException) {
            throw PhysicalFileIdentityException(ERR_UNVERIFIABLE_ATTRS, failure)
        } catch (failure: RuntimeException) {
            throw PhysicalFileIdentityException(ERR_UNVERIFIABLE_ATTRS, failure)
        }

        if (attrs.isSymbolicLink || attrs.isOther || (!attrs.isRegularFile && !attrs.isDirectory)) {
            throw PhysicalFileIdentityException(ERR_LINKED_OR_UNSUPPORTED)
        }
        when (expectedKind) {
            ExpectedKind.REGULAR_FILE -> if (!attrs.isRegularFile || attrs.isDirectory) {
                throw PhysicalFileIdentityException(ERR_EXPECTED_REGULAR_FILE)
            }
            ExpectedKind.DIRECTORY -> if (!attrs.isDirectory || attrs.isRegularFile) {
                throw PhysicalFileIdentityException(ERR_EXPECTED_DIRECTORY)
            }
            ExpectedKind.REGULAR_FILE_OR_DIRECTORY -> Unit
        }

        val realPath = try {
            probe.toRealPath(path)
        } catch (failure: PhysicalFileIdentityException) {
            throw failure
        } catch (failure: NoSuchFileException) {
            throw PhysicalFileIdentityException(ERR_CHANGED_DURING_VERIFY, failure)
        } catch (failure: IOException) {
            throw PhysicalFileIdentityException(ERR_LINKED_OR_UNSUPPORTED, failure)
        } catch (failure: RuntimeException) {
            throw PhysicalFileIdentityException(ERR_LINKED_OR_UNSUPPORTED, failure)
        }
        if (realPath.toString() != path.toString()) {
            throw PhysicalFileIdentityException(ERR_LINKED_OR_UNSUPPORTED)
        }

        val key: FileKey = if (probe.isWindowsFileSystem(path)) {
            resolveWindowsKey(path, attrs.isDirectory, requiredLinks)
        } else {
            resolveNonWindowsKey(path, attrs, requiredLinks)
        }

        return EntryIdentity(
            isDirectory = attrs.isDirectory,
            key = key,
            size = attrs.size(),
            lastModifiedTime = attrs.lastModifiedTime(),
        )
    }

    /**
     * Install a pinned, single-link journal file without replacing a raced-in destination.
     * Only this operation may observe two links, and both names must be the exact entity
     * checked before createLink. Register rollback immediately via [onLinked]. If proof
     * fails, leave the names intact for the transaction's recovery checks.
     */
    fun installJournalFile(source: Path, target: Path, expected: FileKey, onLinked: () -> Unit) {
        requireDirectory(target.parent ?: throw PhysicalFileIdentityException(ERR_NOT_CANONICAL))
        if (target != target.normalize() || source == target) {
            throw PhysicalFileIdentityException(ERR_NOT_CANONICAL)
        }
        val before = requireRegularFile(source)
        if (before.key != expected) throw PhysicalFileIdentityException(ERR_CHANGED_DURING_VERIFY)
        Files.createLink(target, source)
        onLinked()
        for (entry in listOf(target, source)) {
            val linked = inspect(entry, ExpectedKind.REGULAR_FILE, 2)
            if (linked == null || !linked.unchangedFrom(before)) {
                throw PhysicalFileIdentityException(ERR_CHANGED_DURING_VERIFY)
            }
        }
        Files.delete(source)
        verifyUnchanged(target, before)
    }

    fun requireRegularFile(path: Path): EntryIdentity =
        inspectOrNull(path, ExpectedKind.REGULAR_FILE)
            ?: throw PhysicalFileIdentityException(ERR_MISSING_FILE)

    fun requireDirectory(path: Path): EntryIdentity =
        inspectOrNull(path, ExpectedKind.DIRECTORY)
            ?: throw PhysicalFileIdentityException(ERR_MISSING_DIRECTORY)

    fun requireEntry(path: Path): EntryIdentity =
        inspectOrNull(path, ExpectedKind.REGULAR_FILE_OR_DIRECTORY)
            ?: throw PhysicalFileIdentityException(ERR_MISSING_FILE)

    /**
     * Re-inspects [path] and fails closed unless it still refers to the exact same physical
     * entry (and, when [requireUnchangedMetadata] is true, identical size and modification time).
     */
    fun verifyUnchanged(
        path: Path,
        expected: EntryIdentity,
        requireUnchangedMetadata: Boolean = true,
    ): EntryIdentity {
        val kind = if (expected.isDirectory) ExpectedKind.DIRECTORY else ExpectedKind.REGULAR_FILE
        val current = inspectOrNull(path, kind)
            ?: throw PhysicalFileIdentityException(ERR_CHANGED_DURING_VERIFY)
        val ok = if (requireUnchangedMetadata) current.unchangedFrom(expected) else current.sameEntityAs(expected)
        if (!ok) {
            throw PhysicalFileIdentityException(ERR_CHANGED_DURING_VERIFY)
        }
        return current
    }

    /**
     * Streams a canonical regular file without following links into [consumer], runs optional
     * [postReadVerify] before the closing identity check, and fails closed if the file's
     * physical identity, size, or modification time changed during reading.
     */
    fun readVerifiedStream(
        path: Path,
        postReadVerify: (Path) -> Unit = {},
        consumer: (InputStream) -> Unit,
    ): EntryIdentity {
        val initial = requireRegularFile(path)
        try {
            Files.newInputStream(path, NOFOLLOW_LINKS).use(consumer)
        } catch (failure: PhysicalFileIdentityException) {
            throw failure
        } catch (failure: IOException) {
            throw PhysicalFileIdentityException(ERR_UNREADABLE_FILE, failure)
        }
        postReadVerify(path)
        return verifyUnchanged(path, initial, requireUnchangedMetadata = true)
    }

    /**
     * Reads all bytes of a canonical regular file without following links and verifies that the
     * physical identity, byte size, and modification time remained unchanged throughout.
     */
    fun readVerifiedBytes(path: Path): VerifiedBytes {
        var bytes = ByteArray(0)
        val verified = readVerifiedStream(path) { stream ->
            bytes = stream.readBytes()
        }
        if (bytes.size.toLong() != verified.size) {
            throw PhysicalFileIdentityException(ERR_CHANGED_DURING_VERIFY)
        }
        return VerifiedBytes(verified, bytes)
    }

    private fun resolveWindowsKey(path: Path, expectedDirectory: Boolean, requiredLinks: Int): FileKey.Windows {
        val info = try {
            probe.probeWindowsHandle(path, expectedDirectory)
        } catch (failure: PhysicalFileIdentityException) {
            throw failure
        } catch (failure: IOException) {
            throw PhysicalFileIdentityException(ERR_WINDOWS_UNVERIFIABLE, failure)
        } catch (failure: LinkageError) {
            throw PhysicalFileIdentityException(ERR_WINDOWS_UNVERIFIABLE, failure)
        } catch (failure: RuntimeException) {
            throw PhysicalFileIdentityException(ERR_WINDOWS_UNVERIFIABLE, failure)
        }
        if (info.isReparsePoint) {
            throw PhysicalFileIdentityException(ERR_REPARSE_POINT)
        }
        if (info.isDirectory != expectedDirectory) {
            throw PhysicalFileIdentityException(ERR_CHANGED_DURING_VERIFY)
        }
        if (!info.isDirectory && info.linkCount != requiredLinks) {
            throw PhysicalFileIdentityException(ERR_HARD_LINKED)
        }
        if (info.fileIdLow == 0L && info.fileIdHigh == 0L) {
            throw PhysicalFileIdentityException(ERR_WINDOWS_UNVERIFIABLE)
        }
        return FileKey.Windows(info.volumeSerial, info.fileIdLow, info.fileIdHigh)
    }

    private fun resolveNonWindowsKey(path: Path, attrs: BasicFileAttributes, requiredLinks: Int): FileKey.Nio {
        if (!attrs.isDirectory) {
            val links = try {
                probe.unixLinkCount(path)
            } catch (failure: PhysicalFileIdentityException) {
                throw failure
            } catch (failure: IOException) {
                throw PhysicalFileIdentityException(ERR_UNVERIFIABLE_LINK_COUNT, failure)
            } catch (failure: RuntimeException) {
                throw PhysicalFileIdentityException(ERR_UNVERIFIABLE_LINK_COUNT, failure)
            }
            if (links == null) throw PhysicalFileIdentityException(ERR_UNVERIFIABLE_LINK_COUNT)
            if (links != requiredLinks.toLong()) {
                throw PhysicalFileIdentityException(ERR_HARD_LINKED)
            }
        }
        val rawKey = attrs.fileKey() ?: throw PhysicalFileIdentityException(ERR_MISSING_IDENTITY)
        return FileKey.Nio(rawKey)
    }

    object DefaultSystemProbe : SystemProbe {
        override fun isWindowsFileSystem(path: Path): Boolean =
            path.fileSystem === FileSystems.getDefault() && path.fileSystem.separator == "\\"

        override fun toRealPath(path: Path): Path = path.toRealPath()

        override fun readBasicAttributes(path: Path): BasicFileAttributes =
            Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)

        override fun unixLinkCount(path: Path): Long? {
            if ("unix" !in path.fileSystem.supportedFileAttributeViews()) return null
            val raw = Files.getAttribute(path, "unix:nlink", NOFOLLOW_LINKS)
            if (raw !is Number) {
                throw PhysicalFileIdentityException(ERR_UNVERIFIABLE_LINK_COUNT)
            }
            return raw.toLong()
        }

        override fun probeWindowsHandle(path: Path, expectedDirectory: Boolean): WindowsHandleInfo =
            WindowsKernel32Probe.probe(path)
    }

    companion object {
        const val ERR_NOT_CANONICAL = "Path is not canonical"
        const val ERR_LINKED_OR_UNSUPPORTED = "Linked or unverifiable filesystem path"
        const val ERR_REPARSE_POINT = "Linked or reparse-point Windows path"
        const val ERR_HARD_LINKED = "Hard-linked file"
        const val ERR_EXPECTED_REGULAR_FILE = "Expected a regular file"
        const val ERR_EXPECTED_DIRECTORY = "Expected a directory"
        const val ERR_MISSING_FILE = "Missing regular file"
        const val ERR_MISSING_DIRECTORY = "Missing directory"
        const val ERR_MISSING_IDENTITY = "Missing physical file identity"
        const val ERR_WINDOWS_UNVERIFIABLE = "Unverifiable Windows file identity"
        const val ERR_UNVERIFIABLE_ATTRS = "Unverifiable physical file attributes"
        const val ERR_UNVERIFIABLE_LINK_COUNT = "Unverifiable file link count"
        const val ERR_UNREADABLE_FILE = "Unreadable regular file"
        const val ERR_CHANGED_DURING_VERIFY = "File identity or contents changed during verification"

        val Default = PhysicalFileIdentity(DefaultSystemProbe)

        fun inspectOrNull(
            path: Path,
            expectedKind: ExpectedKind = ExpectedKind.REGULAR_FILE_OR_DIRECTORY,
        ): EntryIdentity? = Default.inspectOrNull(path, expectedKind)

        fun requireRegularFile(path: Path): EntryIdentity = Default.requireRegularFile(path)

        fun requireDirectory(path: Path): EntryIdentity = Default.requireDirectory(path)

        fun requireEntry(path: Path): EntryIdentity = Default.requireEntry(path)

        fun verifyUnchanged(
            path: Path,
            expected: EntryIdentity,
            requireUnchangedMetadata: Boolean = true,
        ): EntryIdentity = Default.verifyUnchanged(path, expected, requireUnchangedMetadata)

        fun readVerifiedStream(
            path: Path,
            postReadVerify: (Path) -> Unit = {},
            consumer: (InputStream) -> Unit,
        ): EntryIdentity = Default.readVerifiedStream(path, postReadVerify, consumer)

        fun readVerifiedBytes(path: Path): VerifiedBytes = Default.readVerifiedBytes(path)
    }
}

private object WindowsKernel32Probe {
    private const val SHARE_READ_WRITE_DELETE = 7
    private const val OPEN_EXISTING = 3
    private const val OPEN_REPARSE_POINT = 0x00200000
    private const val BACKUP_SEMANTICS = 0x02000000
    private const val REPARSE_POINT = 0x400
    private const val DIRECTORY = 0x10
    private const val FILE_ID_INFO = 18
    private const val BY_HANDLE_FILE_INFO_SIZE = 52L
    private const val FILE_ID_INFO_SIZE = 24

    private interface Kernel32FileApi : StdCallLibrary {
        fun CreateFileW(
            path: WString,
            access: Int,
            share: Int,
            security: Pointer?,
            disposition: Int,
            flags: Int,
            template: Pointer?,
        ): Pointer?

        fun GetFileInformationByHandle(file: Pointer, info: Pointer): Int
        fun GetFileInformationByHandleEx(file: Pointer, kind: Int, info: Pointer, size: Int): Int
        fun CloseHandle(file: Pointer): Int
    }

    private val api: Kernel32FileApi by lazy {
        Native.load("kernel32", Kernel32FileApi::class.java)
    }

    fun probe(path: Path): PhysicalFileIdentity.WindowsHandleInfo {
        if (path.fileSystem !== FileSystems.getDefault() || !path.isAbsolute) {
            throw PhysicalFileIdentityException(PhysicalFileIdentity.ERR_WINDOWS_UNVERIFIABLE)
        }
        val filename = path.toString()
        val extended = when {
            filename.startsWith("\\\\?\\") -> filename
            filename.startsWith("\\\\") -> "\\\\?\\UNC\\" + filename.drop(2)
            else -> "\\\\?\\" + filename
        }
        // Open the entry itself with metadata-only access. Verify its reparse flags, kind,
        // link count, and 128-bit NTFS/ReFS FILE_ID_INFO on the same open handle.
        val handle = try {
            api.CreateFileW(
                WString(extended),
                0,
                SHARE_READ_WRITE_DELETE,
                null,
                OPEN_EXISTING,
                BACKUP_SEMANTICS or OPEN_REPARSE_POINT,
                null,
            )
        } catch (failure: LinkageError) {
            throw PhysicalFileIdentityException(PhysicalFileIdentity.ERR_WINDOWS_UNVERIFIABLE, failure)
        } catch (failure: RuntimeException) {
            throw PhysicalFileIdentityException(PhysicalFileIdentity.ERR_WINDOWS_UNVERIFIABLE, failure)
        } ?: throw PhysicalFileIdentityException(PhysicalFileIdentity.ERR_WINDOWS_UNVERIFIABLE)

        val rawHandle = Pointer.nativeValue(handle)
        if (rawHandle == 0L || rawHandle == -1L || rawHandle == 0xFFFFFFFFL) {
            throw PhysicalFileIdentityException(PhysicalFileIdentity.ERR_WINDOWS_UNVERIFIABLE)
        }

        try {
            Memory(BY_HANDLE_FILE_INFO_SIZE).use { info ->
                if (api.GetFileInformationByHandle(handle, info) == 0) {
                    throw PhysicalFileIdentityException(PhysicalFileIdentity.ERR_WINDOWS_UNVERIFIABLE)
                }
                // BY_HANDLE_FILE_INFORMATION: dwFileAttributes (offset 0) and nNumberOfLinks (offset 40).
                val flags = info.getInt(0L)
                val isReparsePoint = (flags and REPARSE_POINT) != 0
                val isDirectory = (flags and DIRECTORY) != 0
                val linkCount = info.getInt(40L)
                // Link policy belongs to inspect. Journal pairs also need a real FILE_ID_INFO.
                if (isReparsePoint) {
                    return PhysicalFileIdentity.WindowsHandleInfo(
                        isDirectory = isDirectory,
                        isReparsePoint = isReparsePoint,
                        linkCount = linkCount,
                        volumeSerial = 0L,
                        fileIdLow = 0L,
                        fileIdHigh = 0L,
                    )
                }
                // FILE_ID_INFO: VolumeSerialNumber (offset 0) followed by 128-bit FileId (offsets 8 and 16).
                if (api.GetFileInformationByHandleEx(handle, FILE_ID_INFO, info, FILE_ID_INFO_SIZE) == 0) {
                    throw PhysicalFileIdentityException(PhysicalFileIdentity.ERR_WINDOWS_UNVERIFIABLE)
                }
                return PhysicalFileIdentity.WindowsHandleInfo(
                    isDirectory = isDirectory,
                    isReparsePoint = false,
                    linkCount = linkCount,
                    volumeSerial = info.getLong(0L),
                    fileIdLow = info.getLong(8L),
                    fileIdHigh = info.getLong(16L),
                )
            }
        } catch (failure: PhysicalFileIdentityException) {
            throw failure
        } catch (failure: LinkageError) {
            throw PhysicalFileIdentityException(PhysicalFileIdentity.ERR_WINDOWS_UNVERIFIABLE, failure)
        } catch (failure: RuntimeException) {
            throw PhysicalFileIdentityException(PhysicalFileIdentity.ERR_WINDOWS_UNVERIFIABLE, failure)
        } finally {
            try {
                api.CloseHandle(handle)
            } catch (_: LinkageError) {
                // Close failure cannot weaken an already-computed or failed probe.
            } catch (_: RuntimeException) {
                // Close failure cannot weaken an already-computed or failed probe.
            }
        }
    }
}
