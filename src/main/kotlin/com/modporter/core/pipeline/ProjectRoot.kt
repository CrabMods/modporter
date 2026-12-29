package com.modporter.core.pipeline

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Check the caller's spelling before either normalization or real-path resolution loses it. */
object ProjectRoot {
    fun directory(input: Path): Path {
        val root = absolute(input)
        require(Files.isDirectory(root, NOFOLLOW_LINKS)) { "Expected an unlinked project directory: $input" }
        val real = try {
            root.toRealPath()
        } catch (e: IOException) {
            throw IllegalArgumentException("Cannot resolve project directory: $input", e)
        }
        // Require canonical spelling, including long names on Windows (no 8.3 aliases).
        require(real == root) { "Linked project directory refused: $input" }
        return root
    }

    /** Validate the parent as a directory, leaving overwrite policy to the file writer. */
    fun fileDestination(input: Path): Path {
        val file = absolute(input)
        destination(requireNotNull(file.parent) { "Expected an output filename: $input" })
        require(Files.notExists(file, NOFOLLOW_LINKS) ||
            (Files.isRegularFile(file, NOFOLLOW_LINKS) && file.toRealPath() == file)) {
            "Expected an unlinked output file: $input"
        }
        return file
    }

    /** A new apply destination may not exist yet. Check its existing prefix before copying. */
    fun destination(input: Path): Path {
        val root = absolute(input)
        var existing = root
        while (Files.notExists(existing, NOFOLLOW_LINKS)) {
            existing = requireNotNull(existing.parent) { "Cannot resolve output directory: $input" }
        }
        directory(existing)
        return root
    }

    internal fun absolute(input: Path): Path {
        // A Windows drive-relative path has a root (e.g. C:) but no absolute location.
        require(input.isAbsolute || input.root == null) { "Drive-relative or unrooted path refused: $input" }
        require(input.none { it.toString() == ".." }) { "Project root must not contain '..': $input" }
        return input.toAbsolutePath().normalize()
    }
}
