package com.modporter.rules.neoforge2612to262

import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.Path
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.util.UUID
import kotlin.io.path.*

/** This route replaces or removes existing files only. Never create missing project paths. */
internal class Neo262Project(
    private val root: Path,
    private val checkpoint: (Step, Path) -> Unit = { _, _ -> },
) {
    enum class Step { PREPARE, INSTALL, INSTALLED, RESTORE, WITHDRAW, BEFORE_DELETE }

    private val original = linkedMapOf<Path, Snapshot>()
    private val pending = linkedMapOf<Path, String?>()

    fun read(file: Path): String {
        if (file in pending) return checkNotNull(pending[file])
        return original.getOrPut(file) { capture(file) }.bytes.decodeToString(throwOnInvalidSequence = true)
    }

    fun stage(edits: Map<Path, String>, deletions: Set<Path> = emptySet()) {
        fun put(path: Path, value: String?) {
            check(path in original && path !in pending) { "Missing source or conflicting NeoForge 26.2 edits" }
            pending[path] = value
        }
        edits.forEach { (path, value) -> put(path, value) }
        deletions.forEach { put(it, null) }
    }

    private class Snapshot(val key: Any, val bytes: ByteArray)

    private fun identity(file: Path): Any {
        val path = file.toAbsolutePath().normalize()
        val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (!path.startsWith(root.toAbsolutePath().normalize()) || path.toRealPath() != path || !attrs.isRegularFile) {
            throw IOException("Unsafe NeoForge 26.2 input")
        }
        // P1-W1: Windows support is pending the shared PhysicalFileIdentity implementation.
        return attrs.fileKey() ?: throw IOException("Cannot verify NeoForge 26.2 file identity")
    }

    private fun capture(path: Path): Snapshot {
        val key = identity(path)
        val bytes = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readBytes() }
        if (identity(path) != key) throw IOException("Changed input")
        return Snapshot(key, bytes)
    }

    private fun verify(path: Path, expected: Snapshot) {
        val actual = capture(path)
        if (actual.key != expected.key || !actual.bytes.contentEquals(expected.bytes)) throw IOException("Changed input")
    }

    private class Entry(val file: Path, val backup: Path, val replacement: Path?, val output: Snapshot?)

    private fun verifyOutput(entry: Entry) {
        if (entry.output != null) verify(entry.file, entry.output)
        else if (!Files.notExists(entry.file, NOFOLLOW_LINKS)) throw IOException("Deleted path occupied")
    }

    /** Prepare and verify every sibling first. Keep the backup if restoring it fails. */
    private fun publish(notes: MutableList<ReportNote>) {
        val temporary = linkedMapOf<Path, Snapshot>()
        val installed = mutableListOf<Entry>()
        fun sibling(file: Path, suffix: String): Path {
            val tmp = file.resolveSibling(".neo262-${UUID.randomUUID()}$suffix")
            Files.copy(file, tmp, COPY_ATTRIBUTES, NOFOLLOW_LINKS)
            val copy = capture(tmp)
            if (!copy.bytes.contentEquals(original.getValue(file).bytes)) throw IOException("Backup mismatch")
            temporary[tmp] = copy
            return tmp
        }
        try {
            val prepared = pending.map { (file, content) ->
                checkpoint(Step.PREPARE, file)
                verify(file, original.getValue(file))
                val backup = sibling(file, ".bak")
                val replacement = content?.let {
                    val tmp = sibling(file, ".new")
                    val key = temporary.getValue(tmp).key
                    Files.newByteChannel(tmp, WRITE, NOFOLLOW_LINKS).use { channel ->
                        verify(tmp, temporary.getValue(tmp))
                        channel.truncate(0)
                        val buffer = ByteBuffer.wrap(it.toByteArray())
                        while (buffer.hasRemaining()) channel.write(buffer)
                    }
                    val output = capture(tmp)
                    if (output.key != key || !output.bytes.contentEquals(it.toByteArray())) throw IOException("Replacement mismatch")
                    temporary[tmp] = output
                    tmp
                }
                Entry(file, backup, replacement, replacement?.let { temporary.getValue(it) })
            }
            original.forEach { (file, snapshot) -> verify(file, snapshot) }
            for (entry in prepared) {
                val file = entry.file
                checkpoint(Step.INSTALL, file)
                verify(entry.backup, temporary.getValue(entry.backup))
                entry.replacement?.let { verify(it, temporary.getValue(it)) }
                verify(file, original.getValue(file))
                val displaced = file.resolveSibling(".neo262-${UUID.randomUUID()}.original")
                ExclusiveMove.move(file, displaced)
                try {
                    verify(displaced, original.getValue(file))
                } catch (changed: Exception) {
                    temporary.remove(entry.backup)
                    throw RecoveryFailure(changed)
                }
                // Until installation succeeds rollback must expect a vacant path.
                installed.add(Entry(file, entry.backup, null, null))
                temporary[displaced] = original.getValue(file)
                if (entry.replacement != null) {
                    ExclusiveMove.move(entry.replacement, file)
                    temporary.remove(entry.replacement)
                    installed[installed.lastIndex] = entry
                }
                checkpoint(Step.INSTALLED, file)
            }
            installed.forEach(::verifyOutput)
        } catch (failure: Exception) {
            throw rollback(installed, temporary, failure)
        } finally {
            var uncertain = 0
            for ((tmp, snapshot) in temporary) {
                try {
                    verify(tmp, snapshot)
                    // Keep retired data out of source and resource trees.
                    val retired = root.resolve(".neo262-${UUID.randomUUID()}.retired")
                    ExclusiveMove.move(tmp, retired)
                    verify(retired, snapshot)
                    checkpoint(Step.BEFORE_DELETE, retired)
                    // A fresh name is still writable by a competing process.
                    // NIO has no unlink-if-identity-matches. Never unlink by name.
                } catch (_: IOException) {
                    uncertain++
                }
            }
            if (temporary.isNotEmpty()) {
                val warning = if (uncertain == 0) "" else
                    " Could not verify or move $uncertain of them. Inspect .neo262-* siblings too."
                notes += ReportNote("Cleanup", "Cleanup incomplete. Retained temporary files for review. " +
                    "Check .neo262-*.retired at the project root.$warning")
            }
        }
    }

    private fun rollback(installed: List<Entry>, temporary: MutableMap<Path, Snapshot>, failure: Exception): IOException {
        var incomplete = false
        for (entry in installed.asReversed()) {
            try {
                checkpoint(Step.RESTORE, entry.file)
                val originalCopy = temporary.getValue(entry.backup)
                verify(entry.backup, originalCopy)
                verifyOutput(entry)
                if (entry.output != null) {
                    // Capture the actual occupant before restoring. A changed occupant
                    // stays recoverable and a concurrent creation cannot be overwritten.
                    val slot = entry.file.resolveSibling(".neo262-${UUID.randomUUID()}.withdrawn")
                    checkpoint(Step.WITHDRAW, slot)
                    ExclusiveMove.move(entry.file, slot)
                    verify(slot, entry.output)
                    temporary[slot] = entry.output
                }
                verify(entry.backup, originalCopy)
                // Do not leave a retained hard link to a restored live input.
                ExclusiveMove.move(entry.backup, entry.file)
                temporary.remove(entry.backup)
                verify(entry.file, originalCopy)
            } catch (restore: Exception) {
                incomplete = true
                temporary.remove(entry.backup)
                failure.addSuppressed(restore)
            }
        }
        return if (incomplete) RecoveryFailure(failure) else failure as? IOException ?: IOException(failure)
    }

    private class RecoveryFailure(cause: Exception) : IOException(cause)

    fun finish(results: List<PassResult>, write: Boolean): List<PassResult> {
        if (!write) return results
        val cleared = results.map { it.copy(changes = emptyList(), hiddenRuleChanges = emptyMap()) }
        if (results.any { it.errorCount != 0 || it.skipped.isNotEmpty() }) return cleared
        if (pending.isEmpty()) return results
        val notes = mutableListOf<ReportNote>()
        val outcome = try {
            publish(notes)
            results
        } catch (failure: IOException) {
            val error = if (failure is RecoveryFailure) {
                "NeoForge 26.2 rollback incomplete. Inspect retained .neo262-*.bak, .original and .withdrawn siblings before retrying."
            } else {
                "NeoForge 26.2 publication failed. No edits committed."
            }
            cleared.dropLast(1) + cleared.last().copy(errors = listOf(error))
        }
        return outcome.dropLast(1) + outcome.last().let { it.copy(notes = it.notes + notes) }
    }

    fun single(write: Boolean, plan: (Path, Neo262Project) -> PassResult): PassResult =
        finish(listOf(plan(root, this)), write).single()
}
