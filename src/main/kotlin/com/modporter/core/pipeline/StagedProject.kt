package com.modporter.core.pipeline

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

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
    private val move: (Path, Path) -> Unit = { from, to ->
        if (Files.isDirectory(from, NOFOLLOW_LINKS)) Files.move(from, to)
        else Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING)
    },
) {
    private data class Edit(val original: ByteArray, val text: String)
    private val directories = mutableMapOf<Path, EntryIdentity>()

    private fun bindDirectory(path: Path) {
        val id = directories.getOrPut(path) { EntryIdentity.read(path) }
        require(id.directory) { "Expected a transaction directory" }
        id.verify(path)
    }

    private val edits = linkedMapOf<Path, Edit>()

    fun text(file: Path): String = edits[owned(root, file)]?.text ?: Files.readString(file)

    fun replace(file: Path, text: String) {
        val path = owned(root, file)
        require(Files.isRegularFile(path, NOFOLLOW_LINKS)) { "Expected an owned regular file" }
        bindDirectory(path.parent)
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
        val temporary = linkedMapOf<Path, EntryIdentity>()
        try {
            for ((file, edit) in edits) {
                bindDirectory(file.parent)
                owned(root, file)
                val backup = Files.createTempFile(file.parent, ".modporter-original-", ".bak")
                backups[file] = backup
                Files.copy(file, backup, REPLACE_EXISTING, COPY_ATTRIBUTES, NOFOLLOW_LINKS)
                temporary[backup] = EntryIdentity.read(backup)
                require(Files.readAllBytes(backup).contentEquals(edit.original)) { "Input changed during backup" }
                val next = Files.createTempFile(file.parent, ".modporter-next-", ".tmp")
                prepared[file] = next
                Files.copy(backup, next, REPLACE_EXISTING, COPY_ATTRIBUTES)
                temporary[next] = EntryIdentity.read(next)
                Files.writeString(next, edit.text)
            }
            for ((file, next) in prepared) {
                bindDirectory(file.parent)
                temporary.getValue(next).verify(next)
                val edit = edits.getValue(file)
                require(Files.readString(next) == edit.text &&
                    Files.readAllBytes(owned(root, file)).contentEquals(edit.original)) { "Project changed before replacement" }
                move(next, file)
                published.add(file)
            }
        } catch (failure: Exception) {
            for (file in published.asReversed()) {
                val backup = backups.remove(file)!!
                try {
                    bindDirectory(file.parent)
                    temporary.getValue(backup).verify(backup)
                    temporary.getValue(prepared.getValue(file)).verify(file)
                    val edit = edits.getValue(file)
                    require(Files.readString(file) == edit.text && Files.readAllBytes(backup).contentEquals(edit.original)) {
                        "Project changed before rollback"
                    }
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
            cleanup {
                for (path in prepared.values + backups.values) {
                    if (Files.notExists(path, NOFOLLOW_LINKS)) continue
                    bindDirectory(path.parent)
                    temporary.getValue(path).verify(path)
                    Files.delete(path)
                }
            }
        }
    }

    private fun digest(path: Path): ByteArray {
        val sha = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path, NOFOLLOW_LINKS).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                sha.update(buffer, 0, count)
            }
        }
        return sha.digest()
    }

    private fun publishCopy(destination: Path) {
        require(!destination.startsWith(root) && !root.startsWith(destination)) { "Overlapping source and output" }
        val parent = requireNotNull(destination.parent)
        checkComponents(destination)
        val original = if (Files.notExists(destination, NOFOLLOW_LINKS)) null else EntryIdentity.read(destination)
        fun verifyEmpty(path: Path, id: EntryIdentity) {
            id.verify(path)
            require(id.directory && Files.list(path).use { it.findAny().isEmpty }) { "Output must be empty" }
        }
        if (original != null) verifyEmpty(destination, original)
        val missing = generateSequence(parent) { it.parent }.takeWhile { Files.notExists(it, NOFOLLOW_LINKS) }.toList()
        val ancestor = missing.lastOrNull()?.parent ?: parent
        bindDirectory(ancestor)
        val created = linkedMapOf<Path, EntryIdentity>()
        val scratch = linkedMapOf<Path, EntryIdentity>()
        val expected = mutableMapOf<Path, ByteArray>()
        var complete = false
        var retain = false
        try {
            for (dir in missing.asReversed()) {
                bindDirectory(dir.parent)
                created[dir] = EntryIdentity.read(Files.createDirectory(dir))
                directories[dir] = created.getValue(dir)
            }
            bindDirectory(parent)
            val work = Files.createTempDirectory(parent, ".modporter-port-")
            val workId = EntryIdentity.read(work)
            scratch[work] = workId
            val copy = work.resolve("project")
            ProjectCopy.copy(root, copy, { entry ->
                checkEntry(entry)
                val target = copy.resolve(root.relativize(entry))
                scratch.getValue(target.parent).verify(target.parent)
            }) { path ->
                val id = EntryIdentity.read(path)
                scratch[path] = id
                if (!id.directory) {
                    val source = owned(root, root.resolve(copy.relativize(path)))
                    val edit = edits[source]
                    expected[path] = if (edit == null) digest(source)
                        else MessageDigest.getInstance("SHA-256").digest(edit.text.toByteArray())
                }
            }
            for ((file, edit) in edits) {
                val target = owned(copy, copy.resolve(root.relativize(file)))
                scratch.getValue(target).verify(target)
                require(Files.readAllBytes(target).contentEquals(edit.original)) { "Copy does not match input" }
                Files.writeString(target, edit.text)
            }
            val saved = work.resolve("original")
            bindDirectory(parent)
            workId.verify(work)
            if (original != null) {
                verifyEmpty(destination, original)
                require(Files.notExists(saved, NOFOLLOW_LINKS)) { "Recovery path occupied" }
                move(destination, saved)
            }
            try {
                if (original != null) verifyEmpty(saved, original)
                bindDirectory(parent)
                workId.verify(work)
                for ((path, id) in scratch) {
                    if (path == work) continue
                    id.verify(path)
                    if (id.directory) {
                        require(Files.list(path).use { entries -> entries.allMatch { it in scratch } }) {
                            "Unexpected entry in staged copy"
                        }
                    } else {
                        require(digest(path).contentEquals(expected.getValue(path))) { "Staged copy content changed" }
                    }
                }
                bindDirectory(parent)
                workId.verify(work)
                scratch.getValue(copy).verify(copy)
                require(Files.notExists(destination, NOFOLLOW_LINKS)) { "Output changed during migration" }
                move(copy, destination)
                scratch.getValue(copy).verify(destination)
                complete = true
                scratch.keys.removeIf { it.startsWith(copy) }
                if (original != null) scratch[saved] = original
            } catch (failure: Exception) {
                if (original != null) {
                    try {
                        bindDirectory(parent)
                        workId.verify(work)
                        verifyEmpty(saved, original)
                        require(Files.notExists(destination, NOFOLLOW_LINKS)) { "Rollback destination occupied" }
                        move(saved, destination)
                        original.verify(destination)
                    } catch (restore: Exception) {
                        retain = true
                        failure.addSuppressed(restore)
                        throw IllegalStateException("Output rollback incomplete. Retained .modporter-port-*/original.", failure)
                    }
                }
                throw failure
            }
        } finally {
            if (!retain) cleanup {
                // Never walk an untrusted scratch path or remove entries absent from our creation ledger.
                for ((path, id) in scratch.entries.toList().asReversed()) {
                    bindDirectory(parent)
                    scratch[path.parent]?.verify(path.parent)
                    id.verify(path)
                    Files.delete(path)
                }
                if (!complete) for ((dir, id) in created.entries.toList().asReversed()) {
                    id.verify(dir)
                    Files.delete(dir)
                }
            }
        }
    }

    // A cleanup failure after publication cannot be reported as a zero-write veto.
    private fun cleanup(action: () -> Unit) {
        try {
            action()
        } catch (failure: Exception) {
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
