package com.modporter.rules.neoforge2612tofabric2612

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes

// Same conservative leaf-name grammar is embedded in the runtime bridge.
internal val CONFIG_FILE_NAME = Regex("(?i)(?!(?:con|prn|aux|nul|com[1-9]|lpt[1-9])(?:[.]|$))[a-z0-9_-]+(?:[.][a-z0-9_-]+)*")

/** Check components before following any path, including the ancestors of the working copy. */
internal class OwnedProject(val root: Path) {
    fun resolve(base: Path, name: String): Path {
        require(name.isNotBlank() && ':' !in name && '\\' !in name &&
            name.split('/').none { it.isBlank() || it == "." || it == ".." || it.endsWith('.') || it.endsWith(' ') }
        ) { "Unsafe project-relative path" }
        return checkPath(base.resolve(name))
    }

    fun checkPath(path: Path): Path {
        require(path.isAbsolute && path == path.normalize() && path.startsWith(root)) { "Path outside owned project" }
        var current = requireNotNull(path.root)
        for (component in path) {
            current = current.resolve(component)
            val attrs = try {
                Files.readAttributes(current, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            } catch (_: NoSuchFileException) {
                break
            }
            require(!attrs.isSymbolicLink && !attrs.isOther) { "Linked or special project path" }
            if (current.fileSystem.separator == "\\") {
                val flags = Files.getAttribute(current, "dos:attributes", NOFOLLOW_LINKS) as Int
                require(flags and 0x400 == 0) { "Project path contains a reparse point" }
            }
            require(current == path || attrs.isDirectory) { "Non-directory project path component" }
        }
        return path
    }

    fun checkFile(path: Path): Path {
        require(checkPath(path) != root && (Files.notExists(path, NOFOLLOW_LINKS) || Files.isRegularFile(path, NOFOLLOW_LINKS))) {
            "Expected a regular project file"
        }
        return path
    }

    fun checkedTree(dir: Path): Path {
        if (Files.isDirectory(checkPath(dir), NOFOLLOW_LINKS)) {
            // A Windows junction can look like an ordinary directory to a tree walker.
            // Validate each child before opening it, including children below custom roots.
            Files.newDirectoryStream(dir).use { paths ->
                for (child in paths) checkedTree(child)
            }
        }
        return dir
    }

    /** Prepare all replacements on this filesystem. Move originals intact into a mirrored recovery tree. */
    fun publish(
        writes: Map<Path, String>,
        deletes: Set<Path>,
        generated: Set<Path>,
        before: (String, Path) -> Unit,
    ) {
        if (writes.isEmpty() && deletes.isEmpty()) return
        val targets = writes.keys + deletes
        targets.forEach { checkFile(it) }
        require(writes.keys.none { it in deletes })
        val work = Files.createTempDirectory(checkPath(root), ".modporter-recovery-")
        val createdDirs = mutableListOf<Path>()
        val prepared = linkedMapOf<Path, Path>()
        val undo = mutableListOf<() -> Unit>()
        var retain = false

        fun mkdirs(dir: Path) {
            if (Files.isDirectory(checkPath(dir), NOFOLLOW_LINKS)) return
            mkdirs(dir.parent)
            Files.createDirectory(checkPath(dir))
            createdDirs.add(dir)
        }

        try {
            for ((target, content) in writes) {
                val file = checkFile(work.resolve("new-${prepared.size}"))
                prepared[target] = file
                Files.writeString(file, content, CREATE_NEW, WRITE, NOFOLLOW_LINKS)
            }
            for (target in targets) {
                val replacement = prepared[target]
                before(if (replacement == null) "delete" else "write", target)
                checkFile(target)
                if (Files.exists(target, NOFOLLOW_LINKS)) {
                    if (target in generated) {
                        check(Files.mismatch(target, requireNotNull(replacement)) == -1L) { "Generated file collision during publication" }
                        continue
                    }
                    val backup = work.resolve("original").resolve(root.relativize(target))
                    mkdirs(backup.parent)
                    Files.move(checkFile(target), checkFile(backup), ATOMIC_MOVE)
                    undo.add {
                        before("restore", target)
                        check(Files.notExists(checkFile(target), NOFOLLOW_LINKS))
                        Files.move(checkFile(backup), checkFile(target), ATOMIC_MOVE)
                    }
                } else {
                    check(replacement != null) { "Retired project input disappeared" }
                }
                if (replacement != null) {
                    mkdirs(target.parent)
                    Files.move(checkFile(replacement), checkFile(target), ATOMIC_MOVE)
                    undo.add { Files.delete(checkFile(target)) }
                    before("published", target)
                }
            }
        } catch (failure: Exception) {
            for (action in undo.asReversed()) {
                try {
                    action()
                } catch (rollback: Exception) {
                    retain = true
                    failure.addSuppressed(rollback)
                }
            }
            for (dir in createdDirs.asReversed().filterNot { it.startsWith(work) }) {
                try {
                    Files.delete(checkPath(dir))
                } catch (rollback: Exception) {
                    retain = true
                    failure.addSuppressed(rollback)
                }
            }
            if (retain) throw IllegalStateException("Rollback incomplete. Recovery retained in ${work.fileName}", failure)
            throw IllegalStateException("Publication failed. Project edits rolled back", failure)
        } finally {
            if (!retain) {
                try {
                    Files.walk(checkPath(work)).use { paths ->
                        paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(checkPath(it)) }
                    }
                } catch (cleanup: Exception) {
                    throw IllegalStateException("Could not clean recovery directory ${work.fileName}", cleanup)
                }
            }
        }
    }
}
