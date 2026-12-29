package com.modporter.rules.forge1165tofabric1165

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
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
    private val key = directoryKey()
    private val owned = linkedMapOf<Path, ReviewedFile>()
    var retain = false
        private set

    private fun directoryKey(): Any {
        val attrs = Files.readAttributes(dir, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        check(attrs.isDirectory && dir.toRealPath() == dir.toAbsolutePath().normalize())
        return checkNotNull(attrs.fileKey()) { "Cannot verify journal identity" }
    }

    fun verify() {
        check(directoryKey() == key) { "Publication journal replaced" }
    }

    fun verify(path: Path) {
        verify()
        check(path.parent == dir && owned.getValue(path).matches(path)) { "Journal occupant changed" }
        verify()
    }

    fun stage(index: Int, text: String): Path {
        verify()
        val path = dir.resolve("new-$index")
        Files.newOutputStream(path, java.nio.file.StandardOpenOption.CREATE_NEW).use { output ->
            verify()
            val created = review(path)
            output.write(text.toByteArray())
            output.flush()
            verify()
            val expected = review(path)
            check(created.identity == expected.identity && expected.text == text) { "Staged output changed" }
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

    // Claim the named backup/withdrawal with link(2), which cannot replace an
    // existing entry. Never unlink a project path after just a preflight check.
    // Rename its actual occupant over our own freshly reserved scratch inode
    // and check it again so a racing replacement remains recoverable.
    fun capture(path: Path, name: String, expected: ReviewedFile): Path {
        checkParent(path)
        verify()
        check(expected.matches(path)) { "Project occupant changed" }
        val link = dir.resolve(name)
        verify()
        Files.createLink(link, path)
        owned[link] = expected
        verify(link)
        val slot = Files.createTempFile(dir, "capture-", ".tmp")
        verify()
        val empty = review(slot)
        check(empty.text.isEmpty())
        owned[slot] = empty
        checkParent(path)
        check(expected.matches(path))
        verify(link)
        verify(slot)
        Files.move(path, slot, ATOMIC_MOVE)
        owned[slot] = expected
        try {
            verify(slot)
            verify(link)
        } catch (changed: Exception) {
            retain = true
            // Keep the displaced occupant in the journal. Never restore an
            // unverified source even if the project path is now vacant.
            throw IOException("Capture conflict, preserved recovery files in $dir", changed)
        }
        return link
    }

    fun cleanup() {
        if (retain) return
        // Validate the entire inventory before retiring any recovery copy.
        owned.keys.forEach { verify(it) }
        for (path in owned.keys) {
            verify(path)
            Files.delete(path)
        }
        verify()
        Files.delete(dir)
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
        if (!keepJournal) {
            try {
                journal.cleanup()
            } catch (_: Exception) {
                // Never mask publication or rollback. Leave unverified entries in place.
            }
        }
    }
}
