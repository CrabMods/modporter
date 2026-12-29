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
        require(real == root) { "Linked project directory refused: $input" }
        return root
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
        require(input.none { it.toString() == ".." }) { "Project root must not contain '..': $input" }
        return input.toAbsolutePath().normalize()
    }
}
