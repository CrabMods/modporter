package com.modporter.rules.forge1192tofabric1192

import com.modporter.core.pipeline.ReportNote
import com.modporter.registry.PhysicalIdentity
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

private const val RESOURCES = "src/main/resources"
internal fun isResource(key: String) = key == RESOURCES || key.startsWith("$RESOURCES/")

/** ByteBuffer equality compares the remaining bytes. Decode a duplicate to keep the snapshot immutable. */
internal data class FileImage private constructor(val identity: Any, private val bytes: ByteBuffer?) {
    fun text(): String = Charsets.UTF_8.newDecoder().decode(requireNotNull(bytes).duplicate()).toString()

    companion object {
        fun read(path: Path): FileImage {
            val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            require(path.toRealPath() == path && (attrs.isRegularFile || attrs.isDirectory)) { "Indirect or special file" }
            val identity = PhysicalIdentity.key(path)
            val bytes = if (attrs.isDirectory) null else Files.newInputStream(path, NOFOLLOW_LINKS).use {
                ByteBuffer.wrap(it.readAllBytes()).asReadOnlyBuffer()
            }
            require(PhysicalIdentity.key(path) == identity) {
                "Input replaced while reading"
            }
            return FileImage(identity, bytes)
        }
    }
}

internal class PublicationConflict(val key: String) : IOException("Project changed during publication")

/**
 * The journal verifies each private slot. Public installs and recovery never replace existing names.
 */
internal class ProjectPublication(
    private val root: Path,
    private val reviewed: Map<String, FileImage>,
    private val beforeMove: (Path) -> Unit,
    private val beforeLink: (Path) -> Unit,
    private val unlink: (Path) -> Unit,
    private val verifyLayout: (Path) -> Unit
) {
    private lateinit var guard: Journal
    private val journal = root.resolve(".modporter-forge1192-fabric1192")
    private val retirement = journal.resolve("mods.toml")
    private val originals = linkedMapOf<String, Path>()
    private val installed = linkedMapOf<String, FileImage>()
    private val disposable = linkedSetOf<Path>()

    fun publish(writes: Map<String, String>): List<ReportNote> {
        for (key in reviewed.keys + writes.keys) projectPath(root, key)
        require(TOML in reviewed && TOML !in writes && JSON !in reviewed && JSON in writes &&
            writes.keys.all { it == JSON || it in reviewed }) { "Unreviewed publication" }
        guard = Journal(journal, (reviewed.keys + writes.keys).map { root.resolve(it) })
        guard.use {
            var failure: IOException? = null
            try {
                val staged = writes.mapValues { (key, text) ->
                    val temp = journal.resolve("new-${disposable.size}" + if (key == JSON) ".json" else ".tmp")
                    disposable.add(temp)
                    guard.stage(temp, text)
                    val image = FileImage.read(temp)
                    check(image.text() == text) { "Staged output changed" }
                    temp to image
                }
                val probe = guard.link(journal.resolve("link-probe"), staged.getValue(JSON).first)
                disposable.add(probe)
                guard.remove(probe)
                disposable.remove(probe)
                claim(TOML)
                for ((key, output) in staged) {
                    val (temp, image) = output
                    if (key != JSON) claim(key)
                    val file = root.resolve(key)
                    beforeLink(file)
                    checkProjectPath(root, file)
                    guard.link(file, temp)
                    installed[key] = image
                }

                // Keep the actual reviewed inode recoverable even across a successful retirement unlink.
                originals[TOML] = guard.link(journal.resolve("original-toml"), retirement)
                disposable.add(retirement)
                guard.remove(retirement, unlink)
                disposable.remove(retirement)
                guard.verifyAll()
                verifyCommit()
                verifyLayout(journal)
                guard.verifyAll()
                disposable.addAll(originals.values)
            } catch (cause: Exception) {
                val error = IOException("Could not publish Forge to Fabric plan", cause)
                rollback(error)
                failure = error
            }
            val notes = cleanup(failure)
            if (failure != null) {
                val cause = failure.cause
                if (cause is PublicationConflict && failure.suppressed.isEmpty()) throw cause
                throw failure
            }
            return notes
        }
    }

    private fun claim(key: String) {
        val file = root.resolve(key)
        val saved = if (key == TOML) retirement else journal.resolve("original-${originals.size}")
        beforeMove(file)
        checkProjectPath(root, file)
        if (FileImage.read(file) != reviewed.getValue(key)) throw PublicationConflict(key)
        guard.claim(file, saved) { if (FileImage.read(file) != reviewed.getValue(key)) throw PublicationConflict(key) }
        originals[key] = saved
        if (FileImage.read(saved) != reviewed.getValue(key)) throw PublicationConflict(key)
    }

    private fun verifyCommit() {
        for ((key, image) in installed) {
            if (key != JSON && FileImage.read(root.resolve(key)) != image) throw PublicationConflict(key)
        }
        verifyJavaInventory(root, reviewed.keys)
        for ((key, image) in reviewed) {
            if (key !in originals && !isResource(key) && FileImage.read(projectPath(root, key)) != image) {
                throw PublicationConflict(key)
            }
        }
        // Compare the entire tree, including names first seen after planning. The journal is outside
        // this tree, so only the two reviewed descriptor operations change the expected inventory.
        val expected = reviewed.filterKeys(::isResource).toMutableMap()
        expected.remove(TOML)
        expected[JSON] = installed.getValue(JSON)
        Files.walk(root.resolve(RESOURCES)).use { paths ->
            paths.forEach { path ->
                val key = root.relativize(path).joinToString("/")
                val image = expected.remove(key) ?: throw PublicationConflict(key)
                if (FileImage.read(path) != image) throw PublicationConflict(key)
            }
        }
        if (expected.isNotEmpty()) throw PublicationConflict(expected.keys.first())
        // Open file handles can still modify a claimed input. Check the descriptor last.
        for ((key, saved) in originals.entries.toList().asReversed()) {
            if (FileImage.read(saved) != reviewed.getValue(key)) throw PublicationConflict(key)
        }
        if (!Files.notExists(root.resolve(TOML), NOFOLLOW_LINKS)) throw PublicationConflict(TOML)
    }

    private fun rollback(error: IOException) {
        fun recover(key: String, slot: Path, action: () -> Unit) {
            try {
                action()
            } catch (problem: Exception) {
                val relative = root.relativize(slot).joinToString("/")
                error.addSuppressed(IOException("Recovery failed for $key. Inspect $relative", problem))
            }
        }
        for ((index, entry) in installed.entries.toList().asReversed().withIndex()) {
            val (key, image) = entry
            val slot = journal.resolve("withdraw-$index")
            recover(key, slot) {
                val file = root.resolve(key)
                beforeMove(file)
                checkProjectPath(root, file)
                guard.verify()
                if (FileImage.read(file) != image) return@recover
                guard.claim(file, slot) { check(FileImage.read(file) == image) }
                disposable.add(slot)
            }
        }
        for ((key, saved) in originals.entries.toList().asReversed()) {
            recover(key, saved) {
                guard.link(projectPath(root, key), saved)
                disposable.add(saved)
            }
        }
    }

    private fun cleanup(failure: IOException?): List<ReportNote> {
        val notes = mutableListOf<ReportNote>()
        fun remove(path: Path, action: () -> Unit) {
            try {
                action()
            } catch (problem: Exception) {
                if (failure != null) failure.addSuppressed(problem)
                else notes += ReportNote("Publication cleanup",
                    "Migration committed. Could not remove " + root.relativize(path).joinToString("/"))
            }
        }
        for (path in disposable) {
            remove(path) {
                if (path == retirement) guard.remove(path)
                else guard.remove(path, unlink)
            }
        }
        if (notes.isEmpty() && (failure == null || failure.suppressed.isEmpty())) {
            remove(journal) { guard.removeDirectory() }
        }
        return notes
    }
}
