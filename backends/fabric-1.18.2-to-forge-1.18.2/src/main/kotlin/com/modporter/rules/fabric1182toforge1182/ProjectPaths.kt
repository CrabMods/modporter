package com.modporter.rules.fabric1182toforge1182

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

// Additional root scripts can conflict with the single-project build even when not applied yet.
internal fun verifyBuildRoot(root: Path) {
    Files.walk(root).use { entries ->
        entries.forEach { path ->
            if (path == root) return@forEach
            val top = root.relativize(path).getName(0).toString()
            if (top in setOf("src", "gradle") && path.parent != root) return@forEach
            if (top in setOf(".git", ".gradle", "build", "out", "run") && path.parent != root) return@forEach
            val name = path.fileName.toString()
            val lower = name.lowercase()
            require(!Files.isSymbolicLink(path)) { "Indirect project input" }
            if (lower.endsWith(".gradle") || lower.endsWith(".gradle.kts") || lower.endsWith(".gradle.dcl") ||
                lower in setOf("gradle.properties", "buildsrc", "build-logic", "src", "gradle")) {
                require(path.parent == root && (name in setOf("build.gradle", "settings.gradle", "gradle.properties", "src", "gradle") ||
                    (name == ".gradle" && Files.isDirectory(path, NOFOLLOW_LINKS)))) { "Unowned build input" }
            }
        }
    }
}
