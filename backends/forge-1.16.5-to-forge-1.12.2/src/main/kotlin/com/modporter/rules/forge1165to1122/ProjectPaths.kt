package com.modporter.rules.forge1165to1122

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/** Validate the original spelling before normalization and every existing component before use. */
internal class ProjectPaths(project: Path) {
    val root: Path = project.toAbsolutePath().normalize()
    // Windows JDK 21 returns fileKey() == null. Fail closed pending shared PhysicalFileIdentity
    // adoption for the project root, journal, directories and file snapshots.
    private val identity = requireNotNull(attributes(root).fileKey()) { "Missing project root identity" }

    init {
        require(root.toRealPath() == root && attributes(root).isDirectory) { "Invalid project root: $project" }
        var current = root.root
        for (part in root) {
            current = current.resolve(part)
            require(attributes(current).isDirectory) { "Linked project ancestor: $current" }
        }
    }

    private fun attributes(path: Path): BasicFileAttributes =
        Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)

    fun resolve(name: String): Path {
        require(name.isNotBlank() && '\\' !in name && ':' !in name && !Path.of(name).isAbsolute) {
            "Expected relative project path: $name"
        }
        return check(root.resolve(name))
    }

    fun check(path: Path): Path {
        val absolute = path.toAbsolutePath()
        require(absolute.startsWith(root) && absolute == absolute.normalize()) { "Unsafe project path: $path" }
        require(root.toRealPath() == root && attributes(root).let { it.isDirectory && it.fileKey() == identity }) {
            "Project root changed: $root"
        }
        var current = root
        if (absolute != root) for (part in root.relativize(absolute)) {
            current = current.resolve(part)
            if (Files.notExists(current, NOFOLLOW_LINKS)) break
            val attrs = attributes(current)
            require((attrs.isDirectory || (current == absolute && attrs.isRegularFile)) &&
                !attrs.isSymbolicLink && !attrs.isOther && current.toRealPath() == current) {
                "Linked or unsupported project path: $current"
            }
        }
        return absolute
    }
}
