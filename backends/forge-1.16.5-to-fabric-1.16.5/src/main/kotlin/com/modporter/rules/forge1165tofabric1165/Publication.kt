package com.modporter.rules.forge1165tofabric1165

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

internal data class ReviewedFile(val identity: Any, val text: String) {
    fun matches(path: Path) = review(path) == this
}

internal fun review(path: Path): ReviewedFile {
    fun identity(): Any {
        val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        require(attrs.isRegularFile && path.toRealPath() == path)
        return requireNotNull(attrs.fileKey()) { "Cannot establish project file identity" }
    }
    val key = identity()
    val text = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readBytes() }.decodeToString(throwOnInvalidSequence = true)
    require(identity() == key) { "Input changed while reading" }
    return ReviewedFile(key, text)
}

// A pathname is not proof of ownership. Check the directory key and the exact
// occupant before each use, including when unwinding a partially published plan.
internal class PublicationJournal(root: Path) {
    val dir: Path = Files.createTempDirectory(root, ".modporter-")
    private val key = directoryKey(dir)
    private val preimages = mutableMapOf<Path, Path>()
    private val owned = linkedMapOf<Path, ReviewedFile>()
    var retainedAt = dir
        private set
    var retain = false
        private set

    private fun directoryKey(dir: Path): Any {
        val attrs = Files.readAttributes(dir, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        check(attrs.isDirectory && dir.toRealPath() == dir.toAbsolutePath().normalize())
        return checkNotNull(attrs.fileKey()) { "Cannot verify journal identity" }
    }

    fun verify() {
        check(directoryKey(dir) == key) { "Publication journal replaced" }
    }

    fun verify(path: Path) {
        verify()
        check(path.parent == dir && owned.getValue(path).matches(path)) { "Journal occupant changed" }
        preimages[path]?.let { copy ->
            check(owned.getValue(copy).matches(copy)) { "Recovery preimage changed" }
        }
        verify()
    }

    fun stage(index: Int, text: String): Path = create("new-$index", text.toByteArray())

    private fun create(name: String, bytes: ByteArray): Path {
        verify()
        val path = dir.resolve(name)
        Files.newOutputStream(path, java.nio.file.StandardOpenOption.CREATE_NEW).use { output ->
            verify()
            val created = review(path)
            output.write(bytes)
            output.flush()
            verify()
            val expected = review(path)
            check(created.identity == expected.identity && expected.text.toByteArray().contentEquals(bytes)) { "Staged output changed" }
            owned[path] = expected
        }
        return path
    }

    fun probe(source: Path) {
        val probe = dir.resolve("probe")
        verify(source)
        Files.createLink(probe, source)
        owned[probe] = owned.getValue(source)
        verify(probe)
    }

    fun install(path: Path, source: Path): ReviewedFile {
        checkParent(path)
        verify(source)
        Files.createLink(path, source)
        return owned.getValue(source)
    }

    private fun checkParent(path: Path) {
        val parent = path.toAbsolutePath().normalize().parent
        check(parent.toRealPath() == parent) { "Project parent changed" }
    }

    // Move the actual occupant directly to its final name. Never reserve an
    // empty scratch inode that rename could subsequently overwrite.
    fun capture(path: Path, name: String, expected: ReviewedFile): Path {
        checkParent(path)
        verify()
        check(expected.matches(path)) { "Project occupant changed" }
        val backup = dir.resolve(name)
        if (name.startsWith("original-")) {
            // A writer may still hold the original open. Save the reviewed bytes
            // on a distinct inode before taking it out of the project.
            val copy = create("preimage-$name", expected.text.toByteArray())
            check(owned.getValue(copy).identity != expected.identity)
            preimages[backup] = copy
        }
        checkParent(path)
        check(expected.matches(path)) { "Project occupant changed" }
        verify()
        ExclusiveMove.move(path, backup)
        owned[backup] = expected
        try {
            verify(backup)
        } catch (changed: Exception) {
            retain = true
            throw IOException("Capture conflict, preserved recovery files in $dir", changed)
        }
        return backup
    }

    private fun inventory(directory: Path) {
        check(directoryKey(directory) == key) { "Publication journal replaced" }
        Files.newDirectoryStream(directory).use { entries ->
            check(entries.map { it.fileName }.toSet() == owned.keys.map { it.fileName }.toSet()) {
                "Unexpected journal entries"
            }
        }
        for ((path, expected) in owned) {
            check(expected.matches(directory.resolve(path.fileName))) { "Journal occupant changed" }
        }
        check(directoryKey(directory) == key)
    }

    fun cleanup(beforeDelete: (Path) -> Unit = {}, beforeDetach: () -> Unit = {}) {
        if (retain) return
        verify()
        beforeDetach()
        inventory(dir)
        val retired = dir.resolveSibling(".modporter-retired-${java.util.UUID.randomUUID()}")
        ExclusiveMove.move(dir, retired)
        retainedAt = retired
        retain = true
        inventory(retired)

        // This is the former unlink boundary. Even SecureDirectoryStream deletes
        // the current name, with no expected file key. Keep the entire journal,
        // including independent preimages. Rechecking only diagnoses interference.
        beforeDelete(retired)
        inventory(retired)
    }
}

internal fun publish(
    root: Path,
    before: Map<String, ReviewedFile>,
    edits: Map<String, String?>,
    beforePublish: (String) -> Unit
) {
    val journal = PublicationJournal(root)
    val originals = linkedMapOf<Path, Path>()
    val installed = linkedMapOf<Path, ReviewedFile>()
    var primary: IOException? = null
    var keepJournal = false
    try {
        var index = 0
        val prepared = edits.mapValues { (_, text) -> text?.let { journal.stage(index++, it) } }
        prepared.values.filterNotNull().firstOrNull()?.let { journal.probe(it) }
        for ((key, replacement) in prepared) {
            val path = root.resolve(key)
            beforePublish(key)
            val expected = before[key]
            if (expected != null) {
                originals[path] = journal.capture(path, "original-${originals.size}", expected)
            }
            if (replacement != null) {
                val output = journal.install(path, replacement)
                installed[path] = output
                check(output.matches(path))
            }
        }
        for ((key, expected) in before) {
            val path = root.resolve(key)
            val backup = originals[path]
            if (backup == null) check(expected.matches(path)) else journal.verify(backup)
        }
        for ((path, expected) in installed) check(expected.matches(path))
        check(Files.notExists(root.resolve(TOML), NOFOLLOW_LINKS))
        journal.verify()
    } catch (failure: Exception) {
        val error = IOException("Could not publish Forge to Fabric plan", failure)
        primary = error
        for ((index, path) in (originals.keys + installed.keys).reversed().withIndex()) {
            try {
                val backup = originals[path]
                if (backup != null) journal.verify(backup)
                val output = installed[path]
                if (output != null) journal.capture(path, "withdraw-$index", output)
                if (backup != null) check(journal.install(path, backup).matches(path))
            } catch (rollback: Exception) {
                keepJournal = true
                error.addSuppressed(IOException("Rollback conflict, preserved recovery files in ${journal.dir}", rollback))
            }
        }
        throw error
    } finally {
        if (!keepJournal && !journal.retain) {
            try {
                journal.cleanup()
                val notice = "Journal cleanup incomplete. Inspect ${journal.retainedAt.fileName} in the project root."
                if (primary != null) primary.addSuppressed(IOException(notice))
                else System.getLogger(PublicationJournal::class.java.name).log(System.Logger.Level.WARNING, notice)
            } catch (cleanup: Exception) {
                val failure = primary ?: throw IOException("Published but could not clean journal ${journal.retainedAt}", cleanup)
                failure.addSuppressed(IOException("Could not clean journal ${journal.retainedAt}", cleanup))
            }
        }
    }
}
