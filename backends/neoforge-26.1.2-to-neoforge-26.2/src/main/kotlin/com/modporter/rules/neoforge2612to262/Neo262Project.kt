package com.modporter.rules.neoforge2612to262

import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.*
import kotlin.io.path.*

/** This route replaces or removes existing files only. Never create missing project paths. */
internal class Neo262Project(
    private val root: Path,
    private val checkpoint: (Step, Path) -> Unit = { _, _ -> },
) {
    enum class Step { PREPARE, INSTALL, INSTALLED, RESTORE }

    private val original = linkedMapOf<Path, ByteArray>()
    private val pending = linkedMapOf<Path, String?>()

    fun read(file: Path): String {
        if (file in pending) return checkNotNull(pending[file])
        val bytes = original.getOrPut(file) {
            verifyPath(file)
            file.readBytes()
        }
        return bytes.decodeToString(throwOnInvalidSequence = true)
    }

    fun stage(edits: Map<Path, String>, deletions: Set<Path> = emptySet()) {
        fun put(path: Path, value: String?) {
            check(path in original && path !in pending) { "Missing source or conflicting NeoForge 26.2 edits" }
            pending[path] = value
        }
        edits.forEach { (path, value) -> put(path, value) }
        deletions.forEach { put(it, null) }
    }

    private fun verifyPath(file: Path) {
        val path = file.toAbsolutePath().normalize()
        if (!path.startsWith(root.toAbsolutePath().normalize()) || path.toRealPath() != path || !path.isRegularFile()) {
            throw IOException("Unsafe NeoForge 26.2 input")
        }
    }

    private fun verifySource(path: Path) {
        verifyPath(path)
        if (!path.readBytes().contentEquals(original.getValue(path))) throw IOException("Changed input")
    }

    private data class Entry(val file: Path, val backup: Path, val replacement: Path?)

    /** Prepare and verify every sibling first. Keep the backup if restoring it fails. */
    private fun publish(): List<ReportNote> {
        val temporary = mutableSetOf<Path>()
        val installed = mutableListOf<Entry>()
        var cleanupFailed = false
        fun sibling(file: Path, suffix: String): Path {
            val tmp = Files.createTempFile(file.parent, ".neo262-", suffix)
            temporary.add(tmp)
            Files.copy(file, tmp, REPLACE_EXISTING, COPY_ATTRIBUTES)
            return tmp
        }
        try {
            val prepared = pending.map { (file, content) ->
                checkpoint(Step.PREPARE, file)
                verifySource(file)
                val backup = sibling(file, ".bak")
                if (!backup.readBytes().contentEquals(original.getValue(file))) throw IOException("Backup mismatch")
                val replacement = content?.let {
                    val tmp = sibling(file, ".new")
                    tmp.writeText(it)
                    if (tmp.readText() != it) throw IOException("Replacement mismatch")
                    tmp
                }
                Entry(file, backup, replacement)
            }
            original.keys.forEach(::verifySource)
            for (entry in prepared) {
                val file = entry.file
                checkpoint(Step.INSTALL, file)
                verifySource(file)
                if (entry.replacement == null) Files.delete(file)
                else Files.move(entry.replacement, file, ATOMIC_MOVE, REPLACE_EXISTING)
                installed.add(entry)
                checkpoint(Step.INSTALLED, file)
            }
        } catch (failure: Exception) {
            throw rollback(installed, temporary, failure)
        } finally {
            for (tmp in temporary) {
                try {
                    Files.deleteIfExists(tmp)
                } catch (_: IOException) {
                    cleanupFailed = true
                }
            }
        }
        return if (cleanupFailed) listOf(ReportNote("Cleanup", "A temporary NeoForge 26.2 sibling remains.")) else emptyList()
    }

    private fun rollback(installed: List<Entry>, temporary: MutableSet<Path>, failure: Exception): Exception {
        var incomplete = false
        for (entry in installed.asReversed()) {
            try {
                checkpoint(Step.RESTORE, entry.file)
                Files.move(entry.backup, entry.file, ATOMIC_MOVE, REPLACE_EXISTING)
            } catch (restore: Exception) {
                incomplete = true
                temporary.remove(entry.backup)
                failure.addSuppressed(restore)
            }
        }
        return if (incomplete) RecoveryFailure(failure) else failure
    }

    private class RecoveryFailure(cause: Exception) : IOException(cause)

    fun finish(results: List<PassResult>, write: Boolean): List<PassResult> {
        if (!write) return results
        val cleared = results.map { it.copy(changes = emptyList(), hiddenRuleChanges = emptyMap()) }
        if (results.any { it.errorCount != 0 || it.skipped.isNotEmpty() }) return cleared
        if (pending.isEmpty()) return results
        return try {
            val notes = publish()
            results.dropLast(1) + results.last().let { it.copy(notes = it.notes + notes) }
        } catch (failure: IOException) {
            val error = if (failure is RecoveryFailure) {
                "NeoForge 26.2 rollback incomplete. Inspect retained .neo262-*.bak siblings before retrying."
            } else {
                "NeoForge 26.2 publication failed. No edits committed."
            }
            cleared.dropLast(1) + cleared.last().copy(errors = listOf(error))
        }
    }

    fun single(write: Boolean, plan: (Path, Neo262Project) -> PassResult): PassResult =
        finish(listOf(plan(root, this)), write).single()
}
