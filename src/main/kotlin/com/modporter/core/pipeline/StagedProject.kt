package com.modporter.core.pipeline

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.BasicFileAttributes

/** Opt-in only. A pipeline must never mix staged and immediate writers. */
interface StagedPass : Pass {
    fun stage(project: StagedProject): PassResult

    override fun analyze(projectDir: Path): PassResult =
        Pipeline(listOf(this), dryRun = true).run(projectDir).passResults.single()

    override fun apply(projectDir: Path): PassResult =
        Pipeline(listOf(this)).run(projectDir).passResults.single()
}

/** Existing text inputs only. Preview and validation share an in-memory overlay. */
class StagedProject internal constructor(
    val root: Path,
    private val move: (Path, Path) -> Unit = { from, to -> Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING) },
) {
    private data class Edit(val original: ByteArray, val text: String)
    private val edits = linkedMapOf<Path, Edit>()

    fun text(file: Path): String = edits[owned(root, file)]?.text ?: Files.readString(file)

    fun replace(file: Path, text: String) {
        val path = owned(root, file)
        require(Files.isRegularFile(path, NOFOLLOW_LINKS)) { "Expected an owned regular file" }
        val edit = edits[path]
        require(edit == null || edit.text == text) { "Conflicting staged edits" }
        if (edit == null) edits[path] = Edit(Files.readAllBytes(path), text)
    }

    internal fun publish(output: Path?) {
        for ((path, edit) in edits) {
            require(Files.readAllBytes(owned(root, path)).contentEquals(edit.original)) { "Project changed during migration" }
        }
        if (output == null) publishInPlace() else publishCopy(output.toAbsolutePath().normalize())
    }

    private fun publishInPlace() {
        val prepared = linkedMapOf<Path, Path>()
        val backups = linkedMapOf<Path, Path>()
        val published = mutableListOf<Path>()
        try {
            for ((file, edit) in edits) {
                owned(root, file)
                val backup = Files.createTempFile(file.parent, ".modporter-original-", ".bak")
                backups[file] = backup
                Files.copy(file, backup, REPLACE_EXISTING, COPY_ATTRIBUTES, NOFOLLOW_LINKS)
                val next = Files.createTempFile(file.parent, ".modporter-next-", ".tmp")
                prepared[file] = next
                Files.copy(backup, next, REPLACE_EXISTING, COPY_ATTRIBUTES)
                Files.writeString(next, edit.text)
            }
            for ((file, next) in prepared) {
                owned(root, file)
                move(next, file)
                published.add(file)
            }
        } catch (failure: Exception) {
            for (file in published.asReversed()) {
                val backup = backups.remove(file)!!
                try {
                    move(backup, owned(root, file))
                } catch (restore: Exception) {
                    // Never discard the only recovery copy, even if another restore fails too.
                    failure.addSuppressed(restore)
                }
            }
            if (failure.suppressed.isNotEmpty()) {
                throw IllegalStateException("Rollback incomplete. Retained .modporter-original-*.bak beside affected files.", failure)
            }
            throw failure
        } finally {
            cleanup(prepared.values + backups.values)
        }
    }

    private fun publishCopy(destination: Path) {
        require(!destination.startsWith(root) && !root.startsWith(destination)) { "Overlapping source and output" }
        val parent = requireNotNull(destination.parent)
        checkComponents(destination)
        val existed = Files.exists(destination, NOFOLLOW_LINKS)
        require(!existed || Files.isDirectory(destination, NOFOLLOW_LINKS) &&
            Files.list(destination).use { it.findAny().isEmpty }) { "Output must be new or empty" }
        val missing = generateSequence(parent) { it.parent }.takeWhile { Files.notExists(it, NOFOLLOW_LINKS) }.toList()
        val created = mutableListOf<Path>()
        var scratch: Path? = null
        var complete = false
        try {
            for (dir in missing.asReversed()) created.add(Files.createDirectory(dir))
            val work = Files.createTempDirectory(parent, ".modporter-port-")
            scratch = work
            val copy = work.resolve("project")
            ProjectCopy.copy(root, copy, ::checkEntry)
            for ((file, edit) in edits) {
                val target = owned(copy, copy.resolve(root.relativize(file)))
                require(Files.readAllBytes(target).contentEquals(edit.original)) { "Copy does not match input" }
                Files.writeString(target, edit.text)
            }
            val saved = work.resolve("original")
            checkComponents(destination)
            if (existed) move(destination, saved)
            try {
                if (existed) {
                    checkEntry(saved)
                    require(Files.list(saved).use { it.findAny().isEmpty }) { "Output is no longer empty" }
                }
                require(Files.notExists(destination, NOFOLLOW_LINKS)) { "Output changed during migration" }
                move(copy, destination)
                complete = true
            } catch (failure: Exception) {
                if (existed) {
                    try {
                        move(saved, destination)
                    } catch (restore: Exception) {
                        scratch = null
                        failure.addSuppressed(restore)
                        throw IllegalStateException("Output rollback incomplete. Retained .modporter-port-*/original.", failure)
                    }
                }
                throw failure
            }
        } finally {
            scratch?.let { dir ->
                val files = try {
                    Files.walk(dir).use { it.sorted(Comparator.reverseOrder()).toList() }
                } catch (failure: IOException) {
                    throw IllegalStateException("Cannot inspect transaction cleanup directory.", failure)
                }
                cleanup(files)
            }
            if (!complete) cleanup(created.asReversed())
        }
    }

    // A cleanup failure after publication cannot truthfully be reported as a zero-write veto.
    private fun cleanup(files: Collection<Path>) {
        try {
            files.forEach { Files.deleteIfExists(it) }
        } catch (failure: IOException) {
            throw IllegalStateException("Transaction cleanup incomplete. Inspect retained temporary files.", failure)
        }
    }

    companion object {
        /** Check each existing component before inspecting its child, including Windows junctions. */
        fun checkEntry(path: Path) {
            val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            require(!attrs.isSymbolicLink && !attrs.isOther && (attrs.isDirectory || attrs.isRegularFile)) {
                "Linked or special project entry"
            }
            if (path.fileSystem.separator == "\\") {
                val flags = Files.getAttribute(path, "dos:attributes", NOFOLLOW_LINKS) as Int
                require(flags and 0x400 == 0) { "Reparse point in project path" }
            }
        }

        fun checkComponents(path: Path) {
            var current = requireNotNull(path.root)
            for (part in path) {
                current = current.resolve(part)
                try {
                    checkEntry(current)
                } catch (_: NoSuchFileException) {
                    break
                }
            }
        }

        fun owned(root: Path, path: Path): Path {
            require(path.isAbsolute && path == path.normalize() && path.startsWith(root)) { "Path outside project" }
            checkComponents(path)
            return path
        }
    }
}
