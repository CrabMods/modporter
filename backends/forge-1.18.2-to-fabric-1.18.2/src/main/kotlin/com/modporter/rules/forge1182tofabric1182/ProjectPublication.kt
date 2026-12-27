package com.modporter.rules.forge1182tofabric1182

import com.modporter.core.pipeline.ReportNote
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

/** Bind reviewed UTF-8 bytes to a physical file. A same-content replacement is still a new input. */
internal data class FileImage(val key: Any, val created: FileTime, val text: String) {
    companion object {
        fun read(path: Path): FileImage {
            fun attributes(): BasicFileAttributes {
                require(path.toRealPath() == path)
                return Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).also {
                    require(it.isRegularFile && it.fileKey() != null) { "Missing regular file identity" }
                }
            }
            val first = attributes()
            val text = Files.readString(path)
            val last = attributes()
            require(first.fileKey() == last.fileKey() && first.creationTime() == last.creationTime() &&
                first.size() == last.size() && first.lastModifiedTime() == last.lastModifiedTime())
            return FileImage(first.fileKey(), first.creationTime(), text)
        }
    }
}

private class PublicationStep(
    val key: String, val path: Path, val original: FileImage?, dir: Path, index: Int
) {
    val staged = dir.resolve("new-$index")
    val backup = dir.resolve("old-$index")
    private val undo = dir.resolve("undo-$index")
    private var replacement: FileImage? = null
    private var detached = false
    private var installed = false

    fun stage(text: String?) {
        if (text == null) return
        Files.writeString(staged, text, CREATE_NEW)
        replacement = FileImage.read(staged).also { check(it.text == text) }
    }

    fun install() {
        check(path.parent.toRealPath() == path.parent)
        if (original != null) {
            check(FileImage.read(path) == original)
            // Atomic moves target only private, unique journal names. Verify what was actually
            // detached before installing anything, including at the final mods.toml retirement.
            Files.move(path, backup, ATOMIC_MOVE)
            detached = true
            check(FileImage.read(backup) == original)
        }
        if (replacement != null) {
            Files.createLink(path, staged) // atomic create-if-absent, including fabric.mod.json
            installed = true
        }
    }

    fun verify() {
        if (detached) check(FileImage.read(backup) == original)
        if (installed) check(FileImage.read(path) == replacement)
        else check(Files.notExists(path, NOFOLLOW_LINKS))
    }

    fun rollback() {
        if (!installed && !detached) return
        check(path.parent.toRealPath() == path.parent)
        if (installed && !Files.notExists(path, NOFOLLOW_LINKS)) {
            // A later editor owns any different identity or bytes. Never unlink it by name.
            if (FileImage.read(path) == replacement) {
                Files.move(path, undo, ATOMIC_MOVE)
                try {
                    check(FileImage.read(undo) == replacement)
                } catch (changed: Exception) {
                    Files.createLink(path, undo)
                    throw changed
                }
                Files.delete(undo)
            }
        }
        if (detached) {
            Files.createLink(path, backup)
            Files.delete(backup)
            detached = false
        }
    }

    fun cleanup() {
        Files.deleteIfExists(staged)
        if (detached) {
            check(FileImage.read(backup) == original)
            Files.delete(backup)
        }
    }
}

/** No replacement moves onto public names. An incomplete rollback keeps the recovery journal. */
internal fun publish(
    root: Path, inputs: Map<String, FileImage>, writes: Map<String, String?>, beforePublish: (String) -> Unit
): List<ReportNote> {
    check(writes.keys.last() == TOML && writes[TOML] == null && JSON !in inputs && writes[JSON] != null)
    val dir = Files.createTempDirectory(root, ".modporter-")
    // Reserve the new descriptor first. Filesystems without hard links fail before any input moves.
    val ordered = listOf(JSON) + writes.keys.filterNot { it == JSON }
    val steps = ordered.mapIndexed { index, key -> PublicationStep(key, root.resolve(key), inputs[key], dir, index) }
    fun cleanup() {
        steps.forEach { it.cleanup() }
        Files.delete(dir)
    }
    try {
        steps.forEach { it.stage(writes[it.key]) }
        for (step in steps) {
            beforePublish(step.key)
            step.install()
        }
        steps.forEach { it.verify() }
        for ((key, original) in inputs) {
            if (key !in writes) check(FileImage.read(root.resolve(key)) == original)
        }
    } catch (failure: Exception) {
        val error = IOException("Could not publish Forge to Fabric plan", failure)
        for (step in steps.asReversed()) {
            try {
                step.rollback()
            } catch (rollback: Exception) {
                error.addSuppressed(rollback)
            }
        }
        if (error.suppressed.isEmpty()) {
            try {
                cleanup()
            } catch (cleanup: Exception) {
                error.addSuppressed(cleanup)
            }
        }
        throw error
    }
    // The complete plan is committed. A locked journal cannot turn it into an unapplied migration.
    return try {
        cleanup()
        emptyList()
    } catch (failure: Exception) {
        listOf(ReportNote("Publication", "Migration committed. Recovery files remain in ${dir.fileName}."))
    }
}
