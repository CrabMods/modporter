package com.modporter.rules.neoforge262to2612

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** No destination changes until every sibling and recovery copy has been verified. */
internal class Neo262Transaction(
    private val boundary: (Step, Path) -> Unit = { _, _ -> },
) {
    enum class Step { PREPARED, INSTALL, INSTALLED, DELETE, CLEANUP, RESTORE }

    private data class Edit(
        val file: Path,
        val original: ByteArray?,
        val recovery: Path?,
        val replacement: Path?,
        val bytes: ByteArray?,
    )

    fun publish(root: Path, edits: Map<Path, String?>) {
        val base = root.toAbsolutePath().normalize()
        val created = mutableListOf<Path>()
        val temporary = linkedSetOf<Path>()
        val journal = mutableListOf<Edit>()
        val prepared = linkedMapOf<Path, Edit>()

        fun sibling(file: Path, role: String): Path =
            Files.createTempFile(file.parent, ".modporter-$role-", ".tmp").also { temporary.add(it) }

        fun verified(file: Path, bytes: ByteArray) {
            check(Files.isRegularFile(file, NOFOLLOW_LINKS) && Files.readAllBytes(file).contentEquals(bytes)) {
                "File changed during migration"
            }
        }

        fun move(from: Path, to: Path) {
            Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING)
            temporary.remove(from)
        }

        try {
            require(Files.isDirectory(base, NOFOLLOW_LINKS))
            for ((path, text) in edits) {
                val file = path.toAbsolutePath().normalize()
                require(file != base && file.startsWith(base) && file !in prepared)
                var dir = base
                for (part in base.relativize(file.parent)) {
                    dir = dir.resolve(part)
                    if (Files.notExists(dir, NOFOLLOW_LINKS)) {
                        Files.createDirectory(dir)
                        created.add(dir)
                    }
                    require(Files.isDirectory(dir, NOFOLLOW_LINKS)) { "Unsafe migration directory" }
                }
                val original = if (Files.notExists(file, NOFOLLOW_LINKS)) null else {
                    require(Files.isRegularFile(file, NOFOLLOW_LINKS)) { "Unsafe migration destination" }
                    Files.readAllBytes(file)
                }
                require(original != null || text != null) { "Missing deletion source" }
                val recovery = original?.let {
                    val copy = sibling(file, "recovery")
                    Files.copy(file, copy, REPLACE_EXISTING, COPY_ATTRIBUTES)
                    verified(copy, it)
                    copy
                }
                val bytes = text?.toByteArray()
                val replacement = bytes?.let {
                    val copy = sibling(file, "stage")
                    if (original != null) Files.copy(file, copy, REPLACE_EXISTING, COPY_ATTRIBUTES)
                    Files.write(copy, it)
                    verified(copy, it)
                    copy
                }
                prepared[file] = Edit(file, original, recovery, replacement, bytes)
                boundary(Step.PREPARED, file)
            }
            for ((file, edit) in prepared) {
                if (edit.original == null) check(Files.notExists(file, NOFOLLOW_LINKS))
                else {
                    verified(file, edit.original)
                    verified(requireNotNull(edit.recovery), edit.original)
                }
                if (edit.replacement == null) {
                    boundary(Step.DELETE, file)
                    Files.delete(file)
                } else {
                    boundary(Step.INSTALL, file)
                    verified(edit.replacement, requireNotNull(edit.bytes))
                    move(edit.replacement, file)
                }
                journal.add(edit)
                boundary(Step.INSTALLED, file)
            }
            // The byte journal remains live through deletion of the very last backup.
            for (edit in journal) {
                val backup = edit.recovery ?: continue
                boundary(Step.CLEANUP, edit.file)
                Files.delete(backup)
                temporary.remove(backup)
            }
        } catch (failure: Throwable) {
            fun attempt(action: () -> Unit) {
                try {
                    action()
                } catch (problem: Throwable) {
                    failure.addSuppressed(problem)
                }
            }
            for (edit in journal.asReversed()) attempt {
                if (edit.original == null) {
                    boundary(Step.RESTORE, edit.file)
                    Files.delete(edit.file)
                } else {
                    val backup = requireNotNull(edit.recovery)
                    // Never dispose of this copy if restoration fails.
                    temporary.remove(backup)
                    if (Files.notExists(backup, NOFOLLOW_LINKS)) Files.write(backup, edit.original)
                    verified(backup, edit.original)
                    boundary(Step.RESTORE, edit.file)
                    move(backup, edit.file)
                }
            }
            for (file in temporary) attempt { Files.deleteIfExists(file) }
            for (dir in created.asReversed()) attempt { Files.delete(dir) }
            throw failure
        }
    }
}
