package com.modporter.rules.fabric1182to1171

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

internal data class Edit(val offset: Int, val before: String, val after: String)

/** The report SPI renders Path.toString(), including on Windows. Never use this view for I/O. */
private data class ReportPath(val relative: Path) : Path by relative {
    override fun toString() = relative.joinToString("/")
}

internal fun reportFile(root: Path, file: Path): Path {
    if (file == root || !file.startsWith(root) || file != file.normalize()) return Path.of(".")
    val relative = root.relativize(file)
    if (relative.any { part -> part.toString().any { it == '\\' || it == ':' || it.isISOControl() } }) {
        return Path.of(".")
    }
    return if (relative.fileSystem.separator == "/") relative else ReportPath(relative)
}

internal open class PublicationFiles {
    open fun move(from: Path, to: Path) {
        Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING)
    }

    open fun cleanup(path: Path) {
        Files.deleteIfExists(path)
    }
}

internal class BackportPlan(val root: Path, val write: Boolean) {
    lateinit var sdk: YarnSdk
    var apiDependency = false
    var location = root
    var line = 1
    var rule = BUILD
    var next = 10
    val changes = mutableListOf<Change>()
    val notes = mutableListOf<ReportNote>()
    var verifiedCalls = 0
    private val original = linkedMapOf<Path, String>()
    private val pending = linkedMapOf<Path, String>()
    private val absent = mutableSetOf<Path>()
    private lateinit var sources: List<Path>

    private fun checkPath(file: Path) {
        require(file.startsWith(root) && file.normalize() == file && !Files.isSymbolicLink(root))
        var path = root
        for (segment in root.relativize(file)) {
            path = path.resolve(segment)
            if (Files.isSymbolicLink(path)) throw BackportRefusal("Symlink in project input")
        }
    }

    fun exists(file: Path): Boolean {
        location = file
        line = 1
        checkPath(file)
        if (Files.notExists(file, NOFOLLOW_LINKS)) {
            absent.add(file)
            return false
        }
        if (!Files.exists(file, NOFOLLOW_LINKS)) throw BackportRefusal("Inaccessible project input")
        return true
    }

    fun read(file: Path): String {
        location = file
        line = 1
        checkPath(file)
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) throw BackportRefusal("Expected a regular project file")
        return original.getOrPut(file) { Files.readString(file) }
    }

    private fun inventory(): List<Path> {
        val src = root.resolve("src")
        checkPath(src)
        return Files.walk(src).use { paths ->
            paths.peek {
                if (Files.isSymbolicLink(it)) {
                    location = it
                    throw BackportRefusal("Linked project source")
                }
            }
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
        if (file in pending) throw BackportRefusal("Competing writes to a project file")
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
            changes += Change(reportFile(root, file), source.take(offset).count { it == '\n' } + 1,
                "Backport to Fabric 1.17.1", excerpt(before), excerpt(after), Confidence.HIGH, rule)
        }
        return result.toString().also { if (it != source) pending[file] = it }
    }

    // Only bounded version/identifier tokens belong in the public record. Never echo URLs,
    // property lines, escaped JSON or arbitrary text from SDK metadata.
    private fun excerpt(text: String): String =
        if (text.length <= 80 && text.all { it.isLetterOrDigit() || it in "._+-<>= \"" }) text else "[redacted]"

    private fun preflight() {
        if (inventory() != files()) throw BackportRefusal("Source inventory changed during analysis")
        for (file in absent) {
            location = file
            checkPath(file)
            if (!Files.notExists(file, NOFOLLOW_LINKS)) throw BackportRefusal("New or inaccessible project input")
        }
        for ((file, text) in original) {
            location = file
            verifyDestination(file, text)
            if (write && file in pending && (!Files.isWritable(file) || !Files.isWritable(file.parent))) {
                throw BackportRefusal("Cannot replace a read-only project input")
            }
        }
    }

    private fun prepareCopy(file: Path, temps: MutableSet<Path>, replacement: String? = null): Path {
        checkPath(file)
        val copy = Files.createTempFile(file.parent, ".mp-", ".tmp")
        temps.add(copy)
        Files.copy(file, copy, REPLACE_EXISTING, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES)
        if (replacement != null) Files.writeString(copy, replacement)
        return copy
    }

    // No filesystem writes on analysis or semantic refusal. Prepare all replacements and
    // rollback copies before publishing. This is not a crash-safe multi-file filesystem transaction.
    fun publish(files: PublicationFiles) {
        preflight()
        if (!write) return
        val temps = mutableSetOf<Path>()
        val replacements = linkedMapOf<Path, Path>()
        val backups = linkedMapOf<Path, Path>()
        val moved = mutableListOf<Path>()
        var primary: Exception? = null
        try {
            for ((file, content) in pending) {
                location = file
                verifyDestination(file, original.getValue(file))
                backups[file] = prepareCopy(file, temps)
                replacements[file] = prepareCopy(file, temps, content)
            }
            for ((file, replacement) in replacements) {
                location = file
                verifyDestination(file, original.getValue(file))
                files.move(replacement, file)
                moved.add(file)
                temps.remove(replacement)
            }
        } catch (failure: Exception) {
            primary = failure
            for (file in moved.asReversed()) {
                val backup = backups.getValue(file)
                temps.remove(backup)
                try {
                    verifyDestination(file, pending.getValue(file))
                    files.move(backup, file)
                } catch (rollback: Exception) {
                    failure.addSuppressed(IllegalStateException("Recovery copy retained at $backup", rollback))
                    notes += ReportNote("Publication recovery",
                        "Rollback failed for " + reportFile(root, file) + ". Recovery copy retained at " + reportFile(root, backup))
                }
            }
            throw failure
        } finally {
            // All moves completed, or the original failure is already propagating. Neither
            // outcome may be replaced by a failure to remove a private sibling.
            for (path in temps) {
                try {
                    files.cleanup(path)
                } catch (cleanup: Exception) {
                    primary?.addSuppressed(IllegalStateException("Temporary copy retained at $path", cleanup))
                    notes += ReportNote("Publication cleanup warning",
                        "Could not remove temporary copy " + reportFile(root, path))
                }
            }
        }
    }

    private fun verifyDestination(file: Path, expected: String) {
        checkPath(file)
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.readString(file) != expected) {
            throw BackportRefusal("Concurrent input change")
        }
    }
}
