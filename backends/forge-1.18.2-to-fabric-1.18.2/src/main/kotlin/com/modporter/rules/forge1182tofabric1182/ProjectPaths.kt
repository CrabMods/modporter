package com.modporter.rules.forge1182tofabric1182

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Validate the original spelling before resolving or probing any project entry. */
internal fun projectPath(root: Path, key: String): Path {
    require(key.split('/').all { part ->
        part.isNotEmpty() && part != "." && part != ".." &&
            part.none { it == '\\' || it == ':' || it.isISOControl() }
    }) { "Unsafe project path" }
    return root.resolve(key).also { checkProjectPath(root, it) }
}

internal fun checkProjectPath(root: Path, path: Path) {
    require(root.isAbsolute && root.normalize() == root && root.toRealPath() == root &&
        path != root && path.startsWith(root) && path.normalize() == path) { "Outside physical project root" }
    require(root.relativize(path).none { part ->
        part.toString().any { it == '\\' || it == ':' || it.isISOControl() }
    }) { "Unsafe project entry" }
    var parent = root
    for (part in root.relativize(path)) {
        parent = parent.resolve(part)
        if (Files.notExists(parent, NOFOLLOW_LINKS)) break
        require(!Files.isSymbolicLink(parent) && parent.toRealPath() == parent) { "Indirect project entry" }
    }
}

// Check names again after linking. A newly added compilation unit was never attributed.
internal fun verifyJavaInventory(root: Path, reviewed: Set<String>) {
    val expected = reviewed.filterTo(mutableSetOf()) { it.endsWith(".java") }
    Files.walk(projectPath(root, "src/main/java")).use { paths ->
        paths.forEach { path ->
            checkProjectPath(root, path)
            if (!Files.isDirectory(path, NOFOLLOW_LINKS)) {
                val key = root.relativize(path).joinToString("/")
                require(expected.remove(key)) { "Unreviewed source during publication" }
            }
        }
    }
    require(expected.isEmpty()) { "Missing source during publication" }
}
