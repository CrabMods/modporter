package com.modporter.rules.fabric2612toneoforge2612

import com.modporter.core.io.FileKey
import com.modporter.core.io.PhysicalFileIdentity
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.CREATE_NEW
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

private data class Identity(val key: FileKey, val modified: FileTime?, val digest: String?)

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

/** Only entries created or transferred by this transaction may be retired.
 * Never discover cleanup candidates by walking a possibly substituted tree. */
internal class FabricPrivateTree private constructor(val base: Path, private val parentKey: FileKey) {
    private val owned = linkedMapOf(base to identity(base))

    companion object {
        fun create(parent: Path, prefix: String): FabricPrivateTree {
            val key = PhysicalFileIdentity.requireDirectory(parent).key
            val dir = Files.createTempDirectory(parent, prefix)
            return FabricPrivateTree(dir, key).also { it.verify(dir) }
        }
    }

    private fun requireOwnedChild(path: Path) {
        require(path.startsWith(base) && path != base && path == path.normalize())
    }

    fun verify(path: Path) {
        require(path.startsWith(base) && path == path.normalize())
        check(PhysicalFileIdentity.requireDirectory(base.parent).key == parentKey)
        var current = base
        check(identity(base) == owned.getValue(base))
        if (path == base) return
        for (part in base.relativize(path)) {
            current = current.resolve(part)
            check(identity(current) == owned.getValue(current)) { "Private entry changed" }
        }
    }

    fun directory(path: Path) {
        require(path.startsWith(base) && path == path.normalize())
        if (path !in owned) {
            directory(path.parent)
            verify(path.parent)
            Files.createDirectory(path)
            owned[path] = Identity(PhysicalFileIdentity.requireDirectory(path).key, null, null)
        }
        verify(path)
        check(owned.getValue(path).digest == null)
    }

    fun write(path: Path, text: String) {
        requireOwnedChild(path)
        if (path in owned) delete(path)
        directory(path.parent)
        Files.writeString(path, text, CREATE_NEW, NOFOLLOW_LINKS)
        owned[path] = identity(path)
        verify(path)
        check(PhysicalFileIdentity.readVerifiedBytes(path).bytes.contentEquals(text.toByteArray()))
    }

    fun copy(source: Path, destination: Path, digest: String) {
        requireOwnedChild(destination)
        directory(destination.parent)
        Files.copy(source, destination, NOFOLLOW_LINKS)
        val copied = identity(destination)
        check(copied.digest == digest)
        owned[destination] = copied
        verify(destination)
    }

    fun trackBackup(path: Path, original: Path, key: FileKey, digest: String) {
        requireOwnedChild(path)
        directory(path.parent)
        val pin = identity(original)
        check(pin.key == key && pin.digest == digest)
        check(owned.putIfAbsent(path, pin) == null)
        Files.move(original, path)
        verify(path)
    }

    fun transferred(path: Path) {
        verify(path.parent)
        check(Files.notExists(path, NOFOLLOW_LINKS))
        check(owned.remove(path) != null)
    }

    fun delete(path: Path) {
        verify(path)
        Files.delete(path)
        owned.remove(path)
    }

    fun verifyInventory() {
        owned.keys.forEach(::verify)
        for ((path, pin) in owned) if (pin.digest == null) {
            verify(path)
            Files.list(path).use { entries -> check(entries.allMatch { it in owned }) }
        }
    }

    fun retire(beforeDelete: (Path) -> Unit = {}) {
        for (path in owned.keys.toList().asReversed()) {
            beforeDelete(path)
            delete(path)
        }
    }
}

/** Journal original directory entries on the project filesystem. No installation or restoration
 * replaces an existing name. A displaced original is checked again before accepting the move. */
internal class FabricToNeo2612Publication(
    private val root: Path,
    private val scratch: FabricPrivateTree,
    private val beforeCleanup: (Path) -> Unit = {},
    private val beforeOperation: (Path, Boolean) -> Unit,
) {
    val project: Path = scratch.base.resolve("project")
    private val originals = inventory(root)
    private val expected = originals.toMutableMap()
    private val undo = mutableListOf<() -> Unit>()
    private val backups = mutableMapOf<Path, Identity>()
    var recoveryRequired = false
        private set
    var cleanupPending = false
        private set

    init {
        require(!project.startsWith(root))
        scratch.directory(project)
        for ((relative, pin) in originals) {
            val to = project.resolve(relative)
            if (pin.digest == null) scratch.directory(to)
            else scratch.copy(root.resolve(relative), to, pin.digest)
        }
        check(originals == inventory(root))
        check(contents(originals) == contents(inventory(project)))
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

    private fun ensureParent(relative: Path, journal: FabricPrivateTree) {
        val parent = relative.parent ?: return
        if (parent in expected) return
        ensureParent(parent, journal)
        checkParents(parent)
        val dir = root.resolve(parent)
        val candidate = journal.base.resolve("dir-${java.util.UUID.randomUUID()}")
        journal.directory(candidate)
        val created = identity(candidate)
        undo += {
            if (Files.notExists(candidate, NOFOLLOW_LINKS)) {
                journal.verify(candidate.parent)
                removeCreatedDirectory(parent, created)
            } else journal.verify(candidate)
        }
        journal.verify(candidate)
        checkParents(parent)
        Files.move(candidate, dir)
        journal.transferred(candidate)
        check(identity(dir) == created)
        expected[parent] = created
    }

    private fun removeCreatedDirectory(relative: Path, created: Identity) {
        checkParents(relative)
        val dir = root.resolve(relative)
        check(identity(dir) == created)
        // An editor may have filled a new directory since we created it.
        if (Files.list(dir).use { it.findAny().isEmpty }) {
            checkParents(relative)
            check(identity(dir) == created)
            Files.delete(dir)
        }
    }

    private fun displace(relative: Path, journal: FabricPrivateTree) {
        val backup = journal.base.resolve("original").resolve(relative)
        val original = originals.getValue(relative)
        val target = root.resolve(relative)
        journal.directory(backup.parent)
        checkParents(relative)
        requireOriginal(target, original)
        undo += {
            checkParents(relative)
            journal.verify(backup.parent)
            if (Files.notExists(backup, NOFOLLOW_LINKS)) {
                requireOriginal(target, original)
            } else {
                journal.verify(backup)
                requireOriginal(backup, original)
                PhysicalFileIdentity.Default.installJournalFile(backup, target, original.key) {
                    journal.verify(backup.parent)
                    checkParents(relative)
                }
                journal.transferred(backup)
                requireOriginal(target, original)
            }
        }
        journal.trackBackup(backup, target, original.key, requireNotNull(original.digest))
        backups[backup] = original
        requireOriginal(backup, original)
        expected.remove(relative)
    }

    private fun requireOriginal(backup: Path, original: Identity) {
        check(identity(backup) == original) { "Original changed during retirement" }
    }

    private fun install(relative: Path, prepared: Path, replacement: Identity, journal: FabricPrivateTree) {
        journal.verify(prepared)
        ensureParent(relative, journal)
        checkParents(relative)
        val target = root.resolve(relative)
        undo += {
            checkParents(relative)
            if (!Files.notExists(target, NOFOLLOW_LINKS)) {
                if (relative in originals) journal.verify(journal.base.resolve("original").resolve(relative))
                check(identity(target) == replacement)
                Files.delete(target)
            }
        }
        journal.verify(prepared)
        PhysicalFileIdentity.Default.installJournalFile(prepared, target, replacement.key) {
            journal.verify(prepared.parent)
            checkParents(relative)
        }
        journal.transferred(prepared)
        expected[relative] = replacement
    }

    fun publish() {
        scratch.verifyInventory()
        val outputs = inventory(project).filterValues { it.digest != null }
        val writes = outputs.keys.filter { outputs.getValue(it).digest != originals[it]?.digest }.sorted()
        val retired = (originals.filterValues { it.digest != null }.keys - outputs.keys).sorted()
        check(inventory(root) == originals)
        // Sibling staging keeps the journal outside the project inventory, on the same file store.
        val journal = FabricPrivateTree.create(root.parent, ".modporter-publication-")
        try {
            check(Files.getFileStore(journal.base) == Files.getFileStore(root))
            val prepared = writes.map { path ->
                val staged = journal.base.resolve("replacement").resolve(path)
                scratch.verify(project.resolve(path))
                journal.copy(project.resolve(path), staged, requireNotNull(outputs.getValue(path).digest))
                val replacement = identity(staged)
                check(replacement.digest == outputs.getValue(path).digest)
                staged to replacement
            }
            check(inventory(root) == originals)
            for ((index, path) in writes.withIndex()) {
                beforeOperation(path, false)
                scratch.verify(project.resolve(path))
                val (file, replacement) = prepared[index]
                journal.verify(file)
                if (path in originals) displace(path, journal)
                install(path, file, replacement, journal)
            }
            for (path in retired) {
                beforeOperation(path, true)
                displace(path, journal)
            }
            scratch.verifyInventory()
            check(inventory(root) == expected)
            journal.verifyInventory()
            backups.forEach { (path, original) -> requireOriginal(path, original) }
        } catch (failure: Throwable) {
            try {
                journal.verifyInventory()
            } catch (conflict: Exception) {
                recoveryRequired = true
                failure.addSuppressed(conflict)
            }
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
                    journal.retire(beforeCleanup)
                } catch (cleanup: Exception) {
                    cleanupPending = true
                }
            }
        }
    }
}
