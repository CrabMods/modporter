package com.modporter.rules.fabric262toneoforge262

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

/** A single in-process commit. No weakened copy-over-destination mode on unsupported filesystems. */
internal class FabricToNeo262Publication(
    private val root: Path,
    private val project: Path,
    private val checkpoint: (Step, Path) -> Unit = { _, _ -> },
) {
    enum class Step { PREPARED, WRITE, DELETE, RESTORE, CLEANUP }

    private data class Stamp(val key: Any?, val sha: String)
    private data class Edit(
        val relative: Path,
        val original: Stamp?,
        val recovery: Path?,
        val replacement: Path?,
        val output: Stamp?,
    )

    private val inputs = inventory().associateWith { relative ->
        val original = stamp(root.resolve(relative))
        check(original.sha == digest(project.resolve(relative)))
        original
    }

    // Snapshot direct children of copied directories, without descending into
    // excluded trees. A new user of a retired class also invalidates the plan.
    private val children = Files.walk(project).use { paths ->
        paths.filter { Files.isDirectory(it, NOFOLLOW_LINKS) }.toList().associate { dir ->
            val live = root.resolve(project.relativize(dir))
            live to names(live)
        }
    }

    private fun names(directory: Path): Set<Path> {
        check(Files.isDirectory(directory, NOFOLLOW_LINKS) && directory.toRealPath() == directory)
        return Files.list(directory).use { files -> files.map { it.fileName }.toList().toSet() }
    }

    private fun inventory(): Set<Path> = Files.walk(project).use { paths ->
        paths.filter { !Files.isDirectory(it, NOFOLLOW_LINKS) }.map {
            check(Files.isRegularFile(it, NOFOLLOW_LINKS))
            project.relativize(it)
        }.toList().toSet()
    }

    private fun digest(file: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(file, NOFOLLOW_LINKS).use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return java.util.HexFormat.of().formatHex(digest.digest())
    }

    private fun stamp(path: Path): Stamp {
        val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        check(attributes.isRegularFile && path.toRealPath() == path)
        return Stamp(attributes.fileKey(), digest(path))
    }

    private fun verify(path: Path, expected: Stamp?) {
        check(path.startsWith(root) && path.parent.toRealPath() == path.parent)
        if (expected == null) check(Files.notExists(path, NOFOLLOW_LINKS))
        else check(stamp(path) == expected)
    }

    private val directories = mutableListOf<Path>()
    private val temporary = linkedSetOf<Path>()
    private val journal = mutableListOf<Edit>()
    private val retained = linkedSetOf<Path>()

    private fun ensureParent(parent: Path) {
        require(parent.startsWith(root))
        if (parent == root || !Files.notExists(parent, NOFOLLOW_LINKS)) {
            check(Files.isDirectory(parent, NOFOLLOW_LINKS) && parent.toRealPath() == parent)
            return
        }
        ensureParent(parent.parent)
        Files.createDirectory(parent)
        directories.add(parent)
    }

    private fun sibling(target: Path, source: Path, suffix: String): Path {
        val path = Files.createTempFile(target.parent, ".modporter-", suffix)
        temporary.add(path)
        Files.copy(source, path, REPLACE_EXISTING, COPY_ATTRIBUTES, NOFOLLOW_LINKS)
        return path
    }

    private fun prepare(relative: Path, write: Boolean): Edit {
        val target = root.resolve(relative)
        ensureParent(target.parent)
        val original = inputs[relative]
        verify(target, original)
        val backup = original?.let {
            sibling(target, target, ".recovery").also { copy -> check(stamp(copy).sha == it.sha) }
        }
        val source = project.resolve(relative)
        val replacement = if (write) sibling(target, source, ".new") else null
        val output = replacement?.let(::stamp)
        if (output != null) check(output.sha == digest(source))
        return Edit(relative, original, backup, replacement, output)
    }

    private fun install(edit: Edit) {
        val target = root.resolve(edit.relative)
        val next = edit.replacement
        if (next != null) verify(next, edit.output)
        if (edit.recovery != null) check(stamp(edit.recovery).sha == requireNotNull(edit.original).sha)
        verify(target, edit.original)
        when {
            next == null -> Files.delete(target)
            // ATOMIC_MOVE may overwrite a racing creator even without REPLACE_EXISTING.
            edit.original == null -> Files.createLink(target, next)
            else -> Files.move(next, target, ATOMIC_MOVE, REPLACE_EXISTING)
        }
        journal.add(edit)
        if (next != null && edit.original != null) temporary.remove(next)
    }

    private fun restore(edit: Edit) {
        checkpoint(Step.RESTORE, edit.relative)
        val target = root.resolve(edit.relative)
        val backup = edit.recovery
        if (backup != null) check(stamp(backup).sha == requireNotNull(edit.original).sha)
        // A concurrent writer owns any bytes other than the ones we installed.
        verify(target, edit.output)
        when {
            backup == null -> Files.delete(target)
            edit.output == null -> Files.createLink(target, backup)
            else -> {
                // Keep the verified backup through the post-restore readback.
                val link = backup.resolveSibling("${backup.fileName}.restore")
                Files.createLink(link, backup)
                temporary.add(link)
                Files.move(link, target, ATOMIC_MOVE, REPLACE_EXISTING)
                temporary.remove(link)
            }
        }
    }

    private fun cleanTemporary(warnings: MutableList<String>) {
        for (path in temporary - retained) {
            try {
                checkpoint(Step.CLEANUP, root.relativize(path))
                check(path.parent.toRealPath() == path.parent)
                Files.deleteIfExists(path)
            } catch (failure: Exception) {
                warnings.add("Could not clean ${root.relativize(path).joinToString("/")} (${failure.javaClass.simpleName}).")
            }
        }
    }

    data class Outcome(val error: String?, val warnings: List<String>)

    fun publish(): Outcome {
        var error: String? = null
        val warnings = mutableListOf<String>()
        try {
            val outputs = inventory()
            children.forEach { (directory, expected) -> check(names(directory) == expected) }
            inputs.forEach { (relative, original) -> verify(root.resolve(relative), original) }
            // Never retire excluded files (build outputs, worlds, etc.).
            val writes = outputs.filter { inputs[it]?.sha != digest(project.resolve(it)) }.sorted()
            val deletes = (inputs.keys - outputs).sorted()
            val edits = writes.map { prepare(it, true) } + deletes.map { prepare(it, false) }
            edits.forEach { checkpoint(Step.PREPARED, it.relative) }
            for (edit in edits) {
                install(edit)
                checkpoint(if (edit.output == null) Step.DELETE else Step.WRITE, edit.relative)
                verify(root.resolve(edit.relative), edit.output)
            }
        } catch (failure: Exception) {
            error = "Publication failed (${failure.javaClass.simpleName})."
            for (edit in journal.asReversed()) {
                try {
                    restore(edit)
                    val target = root.resolve(edit.relative)
                    if (edit.original == null) verify(target, null)
                    else check(stamp(target).sha == edit.original.sha)
                } catch (restoreFailure: Exception) {
                    val backup = edit.recovery
                    if (backup != null) retained.add(backup)
                    val recovery = if (backup == null) "new path needs inspection" else
                        "recovery sibling ${backup.fileName} retained"
                    error += " Rollback failed (${restoreFailure.javaClass.simpleName}) for " +
                        "${edit.relative.joinToString("/")}, $recovery."
                }
            }
        }
        // Cleanup is outside the commit decision. Never erase a failed recovery or mask its cause.
        cleanTemporary(warnings)
        if (error != null) for (dir in directories.asReversed()) {
            try {
                check(dir.toRealPath() == dir)
                Files.delete(dir)
            } catch (failure: Exception) {
                error += " Could not remove created directory ${root.relativize(dir).joinToString("/")}."
            }
        }
        return Outcome(error, warnings)
    }
}
