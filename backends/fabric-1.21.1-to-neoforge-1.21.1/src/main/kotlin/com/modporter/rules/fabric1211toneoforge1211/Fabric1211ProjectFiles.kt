package com.modporter.rules.fabric1211toneoforge1211

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission

/** Only fixed diagnostics from this exception may enter the public reports. */
internal class FabricProjectProblem(message: String) : IOException(message)

internal fun owned(condition: Boolean, message: String) {
    if (!condition) throw FabricProjectProblem(message)
}

/** A project transaction owns a single physical tree, including previously absent destinations. */
internal class Fabric1211ProjectFiles(val root: Path) {
    private data class Snapshot(val key: Any, val bytes: ByteArray, val permissions: Set<PosixFilePermission>?)
    private val directories = linkedMapOf<Path, Any?>()
    private val originals = linkedMapOf<Path, Snapshot?>()
    private val names = mutableMapOf<String, Path>()
    private val identities = mutableMapOf<Any, Path>()

    init {
        owned(root.isAbsolute && root == root.normalize() && root.toRealPath().toString() == root.toString(),
            "Project root is not a physical directory")
        owned(directory(root), "Missing project directory")
    }

    fun child(base: Path, name: String): Path {
        owned(name.split('/').all { part ->
            part.isNotBlank() && part != "." && part != ".." && !part.endsWith('.') &&
                part == part.trim() && part.none { it in "\\:\u0000" || it.isISOControl() }
        }, "Unsafe relative project path")
        return base.resolve(name).also { checkPath(it) }
    }

    private fun checkPath(path: Path) {
        owned(path.startsWith(root) && path == path.normalize(), "Path outside the owned project")
        val spelling = path.toString()
        owned(names.getOrPut(spelling.lowercase()) { path }.toString() == spelling, "Aliased project path")
    }

    private data class Entry(val directory: Boolean, val key: Any)

    private fun attributes(path: Path): Entry? {
        checkPath(path)
        val a = try {
            Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            return null
        }
        owned(!a.isSymbolicLink && !a.isOther && (a.isRegularFile || a.isDirectory) &&
            path.toRealPath().toString() == path.toString(), "Linked or unverifiable project path")
        if (a.isRegularFile && "unix" in path.fileSystem.supportedFileAttributeViews()) {
            owned(Files.getAttribute(path, "unix:nlink", NOFOLLOW_LINKS) == 1, "Hard-linked project file")
        }
        val key = if (path.fileSystem.separator == "\\") {
            WindowsProjectIdentity.key(path, a.isDirectory)
        } else {
            a.fileKey() ?: throw FabricProjectProblem("Missing project file identity")
        }
        return Entry(a.isDirectory, key)
    }

    fun directory(path: Path): Boolean {
        checkPath(path)
        if (path != root) directory(path.parent)
        val a = attributes(path)
        owned(a == null || a.directory, "Expected a project directory")
        val key = a?.key
        if (path in directories) owned(directories[path] == key, "Project directory changed")
        else directories[path] = key
        if (key != null) owned(identities.getOrPut(key) { path } == path, "Aliased project directory")
        return key != null
    }

    private fun snapshot(path: Path): Snapshot? {
        checkPath(path)
        directory(path.parent)
        val a = attributes(path) ?: return null
        owned(!a.directory, "Expected a regular project file")
        val bytes = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readBytes() }
        val permissions = if ("posix" in path.fileSystem.supportedFileAttributeViews())
            Files.getPosixFilePermissions(path, NOFOLLOW_LINKS) else null
        owned(attributes(path)?.key == a.key, "File changed during read")
        return Snapshot(a.key, bytes, permissions)
    }

    private fun original(path: Path): Snapshot? {
        if (path !in originals) {
            val file = snapshot(path)
            if (file != null) owned(identities.getOrPut(file.key) { path } == path, "Aliased project file")
            originals[path] = file
        }
        return originals[path]
    }

    fun exists(path: Path) = original(path) != null
    fun read(path: Path) = original(path)?.bytes?.decodeToString(throwOnInvalidSequence = true)
        ?: throw FabricProjectProblem("Missing project file")

    fun resource(roots: List<Path>, name: String): Path? {
        val matches = roots.map { child(it, name) }.filter(::exists)
        owned(matches.size <= 1, "Ambiguous resource in multiple source roots")
        return matches.singleOrNull()
    }

    fun javaFiles(dir: Path): List<Path> {
        if (!directory(dir)) return emptyList()
        return Files.walk(dir).use { paths ->
            paths.filter { path ->
                owned(!Files.isSymbolicLink(path), "Linked Java source path")
                path.fileName.toString().endsWith(".java") && exists(path)
            }.sorted().toList()
        }
    }

    private fun verify(path: Path, expected: Snapshot?) {
        val actual = snapshot(path)
        owned(if (expected == null) actual == null else actual != null && actual.key == expected.key &&
            actual.bytes.contentEquals(expected.bytes) && actual.permissions == expected.permissions,
            "Project identity, contents or permissions changed")
    }

    private fun validate() {
        directories.keys.toList().forEach { directory(it) }
        originals.forEach { (path, expected) -> verify(path, expected) }
    }

    private data class Sibling(val path: Path, val state: Snapshot)
    private data class Install(val path: Path, val replacement: Sibling?, val recovery: Sibling?)

    enum class Step { PREPARED, WRITE, DELETE, INSTALLED, RESTORE }

    /** Prepare everything before installing anything. Backups stay beside paths that failed recovery. */
    fun publish(
        writes: Map<Path, String>,
        executables: Set<Path>,
        deletes: Set<Path>,
        boundary: (Step, Path) -> Unit = { _, _ -> },
    ) {
        val targets = writes.keys + deletes
        owned(writes.keys.intersect(deletes).isEmpty(), "Conflicting project edits")
        owned(targets.all { it in originals }, "Destination was not observed while planning")
        val created = mutableListOf<Path>()
        val scratch = linkedSetOf<Path>()
        val journal = mutableListOf<Install>()

        fun ensureParent(dir: Path) {
            if (directory(dir)) return
            ensureParent(dir.parent)
            Files.createDirectory(dir)
            created.add(dir)
            directories[dir] = attributes(dir)!!.key
        }

        fun sibling(path: Path, prior: Snapshot?, replacement: ByteArray?): Sibling {
            directory(path.parent)
            val temp = Files.createTempFile(path.parent, ".modporter-", if (replacement == null) ".bak" else ".new")
            scratch.add(temp)
            if (prior != null) Files.copy(path, temp, NOFOLLOW_LINKS, REPLACE_EXISTING, COPY_ATTRIBUTES)
            if (replacement != null) {
                Files.write(temp, replacement, NOFOLLOW_LINKS, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)
                if (path in executables && "posix" in path.fileSystem.supportedFileAttributeViews()) {
                    owned(temp.toFile().setExecutable(true, false), "Cannot set executable mode")
                }
            }
            val state = snapshot(temp) ?: throw FabricProjectProblem("Missing transaction sibling")
            owned(state.bytes.contentEquals(replacement ?: prior!!.bytes), "Transaction sibling verification failed")
            if (prior != null && (replacement == null || path !in executables)) {
                owned(state.permissions == prior.permissions, "Transaction permissions changed")
            }
            return Sibling(temp, state)
        }

        try {
            validate()
            val prepared = targets.map { path ->
                val prior = originals.getValue(path)
                owned(prior != null || path in writes, "Missing deletion target")
                ensureParent(path.parent)
                verify(path, prior)
                val recovery = prior?.let { sibling(path, it, null) }
                val replacement = writes[path]?.let { sibling(path, prior, it.encodeToByteArray()) }
                Install(path, replacement, recovery)
            }
            boundary(Step.PREPARED, root)
            validate()
            for (entry in prepared) {
                val (path, replacement, recovery) = entry
                boundary(if (replacement == null) Step.DELETE else Step.WRITE, path)
                recovery?.let { verify(it.path, it.state) }
                replacement?.let { verify(it.path, it.state) }
                verify(path, originals.getValue(path))
                if (replacement == null) Files.delete(path)
                else Files.move(replacement.path, path, ATOMIC_MOVE, REPLACE_EXISTING)
                journal.add(entry)
                if (replacement != null) scratch.remove(replacement.path)
                boundary(Step.INSTALLED, path)
                verify(path, replacement?.state)
            }
        } catch (failure: Throwable) {
            for ((path, replacement, recovery) in journal.asReversed()) {
                try {
                    boundary(Step.RESTORE, path)
                    verify(path, replacement?.state)
                    if (recovery == null) Files.delete(path)
                    else {
                        verify(recovery.path, recovery.state)
                        Files.move(recovery.path, path, ATOMIC_MOVE, REPLACE_EXISTING)
                        scratch.remove(recovery.path)
                    }
                    verify(path, recovery?.state)
                } catch (restore: Throwable) {
                    recovery?.let { scratch.remove(it.path) }
                    failure.addSuppressed(IOException("Recovery failed for $path, retained ${recovery?.path}", restore))
                }
            }
            cleanup(scratch, created, failure)
            if (failure.suppressed.isNotEmpty()) throw IllegalStateException("Incomplete project recovery", failure)
            throw failure
        }
        // The install has committed. Never report a cleanup failure as a veto or discard backups prematurely.
        val cleanupFailure = IllegalStateException("Committed project needs transaction cleanup")
        cleanup(scratch, emptyList(), cleanupFailure)
        if (cleanupFailure.suppressed.isNotEmpty()) throw cleanupFailure
    }

    private fun cleanup(scratch: Set<Path>, created: List<Path>, failure: Throwable) {
        for (path in scratch + created.asReversed()) {
            try {
                if (path in scratch) directory(path.parent) else directory(path)
                Files.delete(path)
            } catch (error: IOException) {
                failure.addSuppressed(error)
            }
        }
    }
}
