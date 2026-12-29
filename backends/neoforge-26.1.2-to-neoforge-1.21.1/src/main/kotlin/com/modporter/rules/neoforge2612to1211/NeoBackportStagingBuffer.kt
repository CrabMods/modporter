package com.modporter.rules.neoforge2612to1211

import com.modporter.core.pipeline.OutcomeGatePass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.readText
import com.modporter.core.pipeline.Change

/**
 * In-memory staging buffer shared across all passes of one `neoforge@26.1.2 -> neoforge@1.21.1`
 * pipeline run so that any refusal, error, or skipped shape in ANY pass leaves the output tree
 * completely untouched on disk (0 created, 0 modified, 0 deleted files).
 */
internal class NeoBackportStagingBuffer(
    private val checkpoint: (NeoBackportPublication.Step, Path) -> Unit = { _, _ -> }
) {
    private val planned = mutableListOf<Change>()

    fun defer(result: PassResult): PassResult {
        if (result.errorCount == 0 && result.skipped.isEmpty()) planned += result.changes
        return result.copy(changes = emptyList())
    }

    private data class StagedText(val originalBefore: String?, val after: String)
    private data class StagedBinary(val bytes: ByteArray, val original: ByteArray?)
    private data class StagedDelete(val pruneEmptyParentNamed: String?, val original: ByteArray)

    private val textWrites = linkedMapOf<Path, StagedText>()
    private val binaryWrites = linkedMapOf<Path, StagedBinary>()
    private val deletes = linkedMapOf<Path, StagedDelete>()

    private fun normalize(file: Path): Path = file.toAbsolutePath().normalize()

    fun pendingCount(): Int = textWrites.size + binaryWrites.size + deletes.size

    fun isDeleted(file: Path): Boolean = normalize(file) in deletes

    fun readText(file: Path): String {
        val key = normalize(file)
        require(key !in deletes) { "Staged file was deleted: $file" }
        textWrites[key]?.let { return it.after }
        return file.readText()
    }

    fun stageTextWrite(file: Path, before: String, after: String, isNewFile: Boolean = false) {
        val key = normalize(file)
        require(!Files.isSymbolicLink(key)) { "Refusing to stage write through symbolic link: $file" }
        deletes.remove(key)
        binaryWrites.remove(key)
        val existing = textWrites[key]
        val originalBefore = when {
            existing != null -> existing.originalBefore
            isNewFile -> null
            else -> before
        }
        textWrites[key] = StagedText(originalBefore, after)
    }

    fun stageBinaryWrite(file: Path, bytes: ByteArray, allowOverwrite: Boolean = false) {
        val key = normalize(file)
        require(!Files.isSymbolicLink(key)) { "Refusing to stage binary write through symbolic link: $file" }
        deletes.remove(key)
        textWrites.remove(key)
        binaryWrites[key] = StagedBinary(bytes.copyOf(), if (allowOverwrite) snapshot(key) else null)
    }

    fun stageDelete(file: Path, before: String, pruneEmptyParentNamed: String? = null) {
        val key = normalize(file)
        require(!Files.isSymbolicLink(key)) { "Refusing to stage delete of symbolic link: $file" }
        textWrites.remove(key)
        binaryWrites.remove(key)
        deletes[key] = StagedDelete(pruneEmptyParentNamed, before.toByteArray())
    }

    private fun snapshot(path: Path): ByteArray? {
        if (Files.notExists(path, NOFOLLOW_LINKS)) return null
        require(Files.isRegularFile(path, NOFOLLOW_LINKS)) { "Expected an ordinary staged file" }
        return Files.readAllBytes(path)
    }

    fun commit(projectRoot: Path): PassResult {
        val publication = NeoBackportPublication(projectRoot, checkpoint)
        for ((path, text) in textWrites) {
            publication.add(path, text.originalBefore?.toByteArray(), text.after.toByteArray())
        }
        for ((path, binary) in binaryWrites) publication.add(path, binary.original, binary.bytes)
        for ((path, delete) in deletes) publication.add(path, delete.original, null, delete.pruneEmptyParentNamed)
        val notes = publication.install()
        val result = PassResult(NeoBackportCommitGatePass.NAME, planned.toList(), notes = notes)
        clear()
        return result
    }

    fun clear() {
        planned.clear()
        textWrites.clear()
        binaryWrites.clear()
        deletes.clear()
    }
}

/**
 * Final outcome gate that commits staged writes across BuildPass, ApiPass, ResourcesPass, and
 * MetadataPass ONLY when every preceding pass completed with zero errors, zero refusals, and
 * zero skipped shapes.
 */
internal class NeoBackportCommitGatePass(
    private val staging: NeoBackportStagingBuffer
) : OutcomeGatePass, ProjectScopedPass {
    companion object {
        const val NAME = "Commit staged NeoForge 1.21.1 backport changes"
        const val RULE = "backport-atomic-commit"
    }
    override val name = NAME
    override val registeredRuleIds = setOf(RULE)
    override val order = 100
    override val migratesBuildRoot = true
    override val abortOnErrors = false

    override fun analyze(projectDir: Path): PassResult = analyze(projectDir, emptyList())
    override fun apply(projectDir: Path): PassResult = apply(projectDir, emptyList())

    override fun analyze(projectDir: Path, precedingResults: List<PassResult>): PassResult {
        staging.clear()
        return PassResult(name, emptyList())
    }

    override fun apply(projectDir: Path, precedingResults: List<PassResult>): PassResult {
        val blocked = precedingResults.any { it.errorCount > 0 || it.skipped.isNotEmpty() }
        val count = staging.pendingCount()
        if (blocked) {
            staging.clear()
            val notes = if (count > 0) {
                listOf(
                    ReportNote(
                        "Atomic staging",
                        "Aborted commit of $count staged file mutation(s) due to preceding pass errors or skipped shapes; zero files modified on disk."
                    )
                )
            } else emptyList()
            return PassResult(name, emptyList(), notes = notes)
        }
        return try {
            staging.commit(projectDir).let { result ->
                result.copy(registeredRuleIds = result.changes.mapTo(mutableSetOf()) { it.ruleId })
            }
        } catch (err: Exception) {
            staging.clear()
            val reason = if (err is NeoBackportPublication.IncompleteRecovery) {
                "Atomic commit failed. Recovery incomplete. Preserve .modporter-recovery-* files for manual recovery."
            } else "Atomic commit failed (${err.javaClass.simpleName}). No staged changes committed."
            PassResult(name, emptyList(), refusals = listOf(
                com.modporter.core.pipeline.RuleRefusal(RULE, Path.of("."), 1, reason)
            ))
        }
    }

    override fun finishProject(projectDir: Path) {
        staging.clear()
    }
}
