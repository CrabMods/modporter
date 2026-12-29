package com.modporter.rules.fabric2612toneoforge2612

import com.modporter.core.io.FileKey
import com.modporter.core.io.PhysicalFileIdentity
import com.modporter.core.pipeline.ProjectCopy
import java.io.IOException
import java.io.OutputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.security.DigestInputStream
import java.security.MessageDigest
import kotlin.io.path.isRegularFile
import kotlin.io.path.name

/** Journal original directory entries on the project filesystem. No installation or restoration
 * replaces an existing name. A displaced original is checked again before accepting the move. */
internal class FabricToNeo2612Publication(
    private val root: Path,
    private val project: Path,
    private val beforeOperation: (Path, Boolean) -> Unit,
) {
    private data class Identity(val key: FileKey, val modified: FileTime?, val digest: String?)
    private val originals = inventory(root)
    private val expected = originals.toMutableMap()
    private val undo = mutableListOf<() -> Unit>()
    private val backups = mutableMapOf<Path, Identity>()
    var recoveryRequired = false
        private set
    var cleanupPending = false
        private set

    init {
        ProjectCopy.copy(root, project)
        check(originals == inventory(root))
        check(contents(originals) == contents(inventory(project)))
    }

    private fun identity(path: Path): Identity {
        val first = PhysicalFileIdentity.requireEntry(path)
        if (first.isDirectory) return Identity(first.key, null, null)
        val hash = MessageDigest.getInstance("SHA-256")
        val verified = PhysicalFileIdentity.readVerifiedStream(path) { stream ->
            DigestInputStream(stream, hash).transferTo(OutputStream.nullOutputStream())
        }
        check(verified.unchangedFrom(first))
        return Identity(first.key, first.lastModifiedTime, java.util.HexFormat.of().formatHex(hash.digest()))
    }

    private fun inventory(base: Path): Map<Path, Identity> {
        check(base.toRealPath() == base)
        val result = linkedMapOf<Path, Identity>()
        fun record(relative: Path) {
            result[relative] = identity(base.resolve(relative))
        }
        visitInputs(base, ::record, ::record)
        return result
    }

    private fun visitInputs(base: Path, directory: (Path) -> Unit, input: (Path) -> Unit) {
        val generated = setOf(".git", ".gradle", "build", "out", "run", "run-client", "run-server", "runs")
        Files.walkFileTree(base, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                require(!attrs.isSymbolicLink) { "Linked project input needs an explicit source copy: $dir" }
                val parentBuild = dir.parent?.resolve("build.gradle")?.isRegularFile() == true ||
                    dir.parent?.resolve("build.gradle.kts")?.isRegularFile() == true
                if (dir != base && parentBuild && dir.name in generated) return FileVisitResult.SKIP_SUBTREE
                if (dir == base.resolve(".modporter/tmp")) return FileVisitResult.SKIP_SUBTREE
                directory(base.relativize(dir))
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                require(!attrs.isSymbolicLink) { "Linked project input needs an explicit source copy: $file" }
                if (file.parent == base && file.name == ".git") return FileVisitResult.CONTINUE
                input(base.relativize(file))
                return FileVisitResult.CONTINUE
            }
        })
    }

    private fun contents(files: Map<Path, Identity>) = files.mapValues { it.value.digest }

    private fun checkParents(relative: Path) {
        check(identity(root) == originals[Path.of("")])
        var path = root
        for (part in relative.parent ?: return) {
            path = path.resolve(part)
            check(identity(path) == expected[root.relativize(path)])
        }
    }

    private fun ensureParent(relative: Path) {
        val parent = relative.parent ?: return
        if (parent in expected) return
        ensureParent(parent)
        checkParents(parent)
        val dir = Files.createDirectory(root.resolve(parent))
        val created = identity(dir)
        expected[parent] = created
        undo += { removeCreatedDirectory(parent, created) }
    }

    private fun removeCreatedDirectory(relative: Path, created: Identity) {
        checkParents(relative)
        val dir = root.resolve(relative)
        check(identity(dir) == created)
        // An editor may have filled a new directory since we created it.
        if (Files.list(dir).use { it.findAny().isEmpty }) Files.delete(dir)
    }

    private fun displace(relative: Path, journal: Path) {
        val backup = journal.resolve("original").resolve(relative)
        val original = originals.getValue(relative)
        val target = root.resolve(relative)
        checkParents(relative)
        Files.createDirectories(backup.parent)
        requireOriginal(target, original)
        Files.move(target, backup)
        undo += {
            checkParents(relative)
            // Never replace a raced-in target or restore an unverified backup.
            requireOriginal(backup, original)
            PhysicalFileIdentity.Default.installJournalFile(backup, target, original.key) {}
            requireOriginal(target, original)
        }
        backups[backup] = original
        requireOriginal(backup, original)
        expected.remove(relative)
    }

    private fun requireOriginal(backup: Path, original: Identity) {
        check(identity(backup) == original) { "Original changed during retirement" }
    }

    private fun prepare(journal: Path, relative: Path): Path {
        val destination = journal.resolve("replacement").resolve(relative)
        Files.createDirectories(destination.parent)
        return Files.copy(project.resolve(relative), destination)
    }

    private fun install(relative: Path, prepared: Path, replacement: Identity) {
        ensureParent(relative)
        checkParents(relative)
        val target = root.resolve(relative)
        PhysicalFileIdentity.Default.installJournalFile(prepared, target, replacement.key) {
            undo += {
                checkParents(relative)
                check(identity(target) == replacement)
                Files.delete(target)
            }
        }
        expected[relative] = replacement
    }

    fun publish() {
        val outputs = inventory(project).filterValues { it.digest != null }
        val writes = outputs.keys.filter { outputs.getValue(it).digest != originals[it]?.digest }.sorted()
        val retired = (originals.filterValues { it.digest != null }.keys - outputs.keys).sorted()
        check(inventory(root) == originals)
        // Sibling staging keeps the journal outside the project inventory, on the same file store.
        val journal = Files.createTempDirectory(root.parent, ".modporter-publication-")
        try {
            check(Files.getFileStore(journal) == Files.getFileStore(root))
            val prepared = writes.map { path ->
                val staged = prepare(journal, path)
                val replacement = identity(staged)
                check(replacement.digest == outputs.getValue(path).digest)
                staged to replacement
            }
            check(inventory(root) == originals)
            for ((index, path) in writes.withIndex()) {
                beforeOperation(path, false)
                if (path in originals) displace(path, journal)
                val (file, replacement) = prepared[index]
                install(path, file, replacement)
            }
            for (path in retired) {
                beforeOperation(path, true)
                displace(path, journal)
            }
            check(inventory(root) == expected)
            backups.forEach { (path, original) -> requireOriginal(path, original) }
        } catch (failure: Throwable) {
            for (reverse in undo.asReversed()) {
                try {
                    reverse()
                } catch (rollback: Exception) {
                    recoveryRequired = true
                    failure.addSuppressed(rollback)
                }
            }
            throw failure
        } finally {
            if (!recoveryRequired) {
                try {
                    removePrivateTree(journal)
                } catch (cleanup: IOException) {
                    cleanupPending = true
                }
            }
        }
    }
}

internal fun removePrivateTree(directory: Path) {
    Files.walk(directory).use { paths ->
        paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
    }
}
