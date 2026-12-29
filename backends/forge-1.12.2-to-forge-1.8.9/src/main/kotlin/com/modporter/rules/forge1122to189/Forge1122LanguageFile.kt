package com.modporter.rules.forge1122to189

import com.modporter.core.pipeline.ProjectFileJournal
import com.sun.jna.Native
import com.sun.jna.WString
import com.sun.jna.win32.StdCallLibrary
import java.io.IOException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** The only alias allowed by this route is a region-case change in one language directory. */
internal object Forge1122LanguageFile {
    private val language = Regex("""^([a-z]{2,3})_([a-z]{2})\.lang$""")

    fun targetName(name: String): String? = language.matchEntire(name)?.let {
        it.groupValues[1] + "_" + it.groupValues[2].uppercase() + ".lang"
    }

    fun available(source: Path, target: Path): Boolean {
        ProjectFileJournal.checked(target)
        if (source != target) return Files.notExists(target, NOFOLLOW_LINKS)
        // Windows Path equality (and the isSameFile fast path) also folds names in
        // case-sensitive directories. Require one actual directory entry and two live lookups.
        return source.fileSystem === FileSystems.getDefault() && source.fileSystem.separator == "\\" &&
            source.parent.toString() == target.parent.toString() &&
            targetName(source.fileName.toString()) == target.fileName.toString() &&
            hasSpelling(source) && Files.isRegularFile(target, NOFOLLOW_LINKS) &&
            Files.isSameFile(source, target) && source.toRealPath().toString() == target.toRealPath().toString()
    }

    private fun hasSpelling(path: Path): Boolean {
        val name = path.fileName.toString()
        return Files.list(path.parent).use { entries ->
            entries.map { it.fileName.toString() }.filter { it.equals(name, ignoreCase = true) }
                .toList().singleOrNull() == name
        }
    }

    private interface RenameApi : StdCallLibrary {
        fun MoveFileExW(source: WString, target: WString, flags: Int): Int
    }

    private val api by lazy { Native.load("kernel32", RenameApi::class.java) }

    private fun nativeName(path: Path): WString {
        val name = path.toString()
        return WString(if (name.startsWith("\\\\")) "\\\\?\\UNC\\" + name.drop(2) else "\\\\?\\$name")
    }

    /** Called only inside the journal's rollback boundary, on the just-installed source slot. */
    fun recase(source: Path, target: Path) {
        require(source == target && available(source, target)) { "Language alias changed during publication" }
        // NIO's ordinary move can silently do nothing for the same file. Flags zero
        // forbid replacing a foreign entry and forbid a cross-volume copy.
        if (api.MoveFileExW(nativeName(source), nativeName(target), 0) == 0) {
            throw IOException("Language case rename failed (Windows error " + Native.getLastError() + ")")
        }
        require(hasSpelling(target)) { "Language destination spelling was not installed" }
    }
}
