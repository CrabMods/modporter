package com.modporter.core.pipeline

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/** Validate every existing component before dereferencing the next one, including Windows junctions. */
object OwnedPaths {
    private inline fun requireOwned(ok: Boolean, message: () -> String) {
        if (!ok) throw ProjectRefusal(message())
    }

    fun check(path: Path): Path {
        val absolute = path.toAbsolutePath().normalize()
        var current = requireNotNull(absolute.root)
        for (part in absolute) {
            current = current.resolve(part)
            val attrs = try {
                Files.readAttributes(current, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            } catch (_: NoSuchFileException) {
                break
            }
            checkEntry(current, attrs)
        }
        return path
    }

    internal fun checkEntry(path: Path, attrs: BasicFileAttributes) {
        requireOwned(!attrs.isSymbolicLink && !attrs.isOther && (attrs.isDirectory || attrs.isRegularFile)) {
            "Linked or special project entry refused"
        }
        if (path.fileSystem.separator == "\\") {
            val flags = Files.getAttribute(path, "dos:attributes", NOFOLLOW_LINKS) as Int
            requireOwned(flags and 0x400 == 0) { "Project reparse point refused" }
        }
    }

    fun validateInputs(root: Path) = ProjectCopy.copyInputs(root, null, strict = true)

    fun resolve(root: Path, name: String): Path {
        val parts = name.split('/', '\\')
        requireOwned(name.isNotBlank() && !name.startsWith('/') && !name.startsWith('\\') &&
            ':' !in name && '$' !in name && '\u0000' !in name &&
            parts.none { it == ".." || (it != "." && it.trimEnd(' ', '.') != it) }) {
            "Expected a static project-relative path without traversal"
        }
        val relative = Path.of(parts.joinToString("/")).normalize()
        requireOwned(relative.root == null && relative.toString().isNotEmpty()) { "Invalid project-relative path" }
        val path = root.resolve(relative)
        requireOwned(path.normalize().startsWith(root.normalize())) { "Path escapes the project" }
        return check(path)
    }
}
