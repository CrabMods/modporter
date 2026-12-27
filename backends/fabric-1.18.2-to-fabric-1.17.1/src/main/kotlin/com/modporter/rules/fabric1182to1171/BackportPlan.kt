package com.modporter.rules.fabric1182to1171

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

internal data class Edit(val offset: Int, val before: String, val after: String)

internal class BackportPlan(val root: Path, val write: Boolean) {
    lateinit var sdk: YarnSdk
    var apiDependency = false
    var location = root
    var line = 1
    var rule = BUILD
    var next = 10
    val changes = mutableListOf<Change>()
    private val original = linkedMapOf<Path, String>()
    private val pending = linkedMapOf<Path, String>()
    private val absent = mutableSetOf<Path>()
    private lateinit var sources: List<Path>

    private fun checkPath(file: Path) {
        require(file.startsWith(root) && file.normalize() == file && !Files.isSymbolicLink(root))
        var path = root
        for (segment in root.relativize(file)) {
            path = path.resolve(segment)
            require(!Files.isSymbolicLink(path)) { "Symlink in project input $path" }
        }
    }

    fun exists(file: Path): Boolean {
        checkPath(file)
        if (Files.notExists(file, NOFOLLOW_LINKS)) {
            absent.add(file)
            return false
        }
        require(Files.exists(file, NOFOLLOW_LINKS)) { "Inaccessible input $file" }
        return true
    }

    fun read(file: Path): String {
        location = file
        line = 1
        checkPath(file)
        require(Files.isRegularFile(file, NOFOLLOW_LINKS)) { "Expected a regular file at $file" }
        return original.getOrPut(file) { Files.readString(file) }
    }

    private fun inventory(): List<Path> {
        val src = root.resolve("src")
        checkPath(src)
        return Files.walk(src).use { paths ->
            paths.peek { require(!Files.isSymbolicLink(it)) { "Linked source $it" } }
                .filter { !Files.isDirectory(it, NOFOLLOW_LINKS) }.sorted().toList()
        }
    }

    fun files(): List<Path> {
        if (!::sources.isInitialized) sources = inventory()
        return sources
    }

    fun stage(file: Path, edits: List<Edit>): String {
        val source = read(file)
        if (edits.isEmpty()) return source
        require(file !in pending) { "Competing write to $file" }
        val result = StringBuilder(source)
        var limit = source.length
        for ((offset, before, after) in edits.sortedByDescending { it.offset }) {
            val end = offset + before.length
            require(offset >= 0 && end <= limit && source.substring(offset, end) == before) {
                "Overlapping or unbound edit at offset $offset"
            }
            limit = offset
            if (before == after) continue
            result.replace(offset, end, after)
            changes += Change(file, source.take(offset).count { it == '\n' } + 1, "Backport to Fabric 1.17.1",
                before, after, Confidence.HIGH, rule)
        }
        return result.toString().also { if (it != source) pending[file] = it }
    }

    private fun preflight() {
        require(inventory() == files()) { "Source inventory changed during analysis" }
        for (file in absent) {
            checkPath(file)
            require(Files.notExists(file, NOFOLLOW_LINKS)) { "New input $file appeared during analysis" }
        }
        for ((file, text) in original) {
            location = file
            checkPath(file)
            require(Files.isRegularFile(file, NOFOLLOW_LINKS) && Files.readString(file) == text) {
                "Project input changed during analysis: $file"
            }
            if (write && file in pending) require(Files.isWritable(file) && Files.isWritable(file.parent)) {
                "Cannot replace $file"
            }
        }
    }

    // No filesystem writes on analysis or semantic refusal. Prepare all replacements and
    // rollback copies before publishing. This is not a crash-safe multi-file filesystem transaction.
    fun publish() {
        preflight()
        if (!write) return
        val temps = mutableSetOf<Path>()
        val replacements = linkedMapOf<Path, Path>()
        val backups = linkedMapOf<Path, Path>()
        val moved = mutableListOf<Path>()
        fun temp(file: Path): Path = Files.createTempFile(file.parent, ".mp-", ".tmp").also {
            temps.add(it)
            Files.copy(file, it, REPLACE_EXISTING, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES)
        }
        try {
            for ((file, content) in pending) {
                location = file
                backups[file] = temp(file)
                replacements[file] = Files.writeString(temp(file), content)
            }
            for ((file, replacement) in replacements) {
                location = file
                checkPath(file)
                require(Files.readString(file) == original.getValue(file)) { "Concurrent input change: $file" }
                Files.move(replacement, file, ATOMIC_MOVE, REPLACE_EXISTING)
                moved.add(file)
            }
        } catch (failure: Exception) {
            for (file in moved.asReversed()) {
                val backup = backups.getValue(file)
                try {
                    Files.move(backup, file, ATOMIC_MOVE, REPLACE_EXISTING)
                } catch (rollback: Exception) {
                    temps.remove(backup)
                    failure.addSuppressed(IllegalStateException("Recovery copy retained at $backup", rollback))
                }
            }
            if (failure.suppressed.isNotEmpty()) {
                error("Failed to roll back publication: " + failure.suppressed.joinToString { it.message.orEmpty() })
            }
            throw failure
        } finally {
            for (path in temps) Files.deleteIfExists(path)
        }
    }
}
