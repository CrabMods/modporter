package com.modporter.rules.neoforge2612to1211

import com.modporter.core.pipeline.OutcomeGatePass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * In-memory staging buffer shared across all passes of one `neoforge@26.1.2 -> neoforge@1.21.1`
 * pipeline run so that any refusal, error, or skipped shape in ANY pass leaves the output tree
 * completely untouched on disk (0 created, 0 modified, 0 deleted files).
 */
internal class NeoBackportStagingBuffer {
    private data class StagedText(val originalBefore: String?, val after: String)
    private data class StagedBinary(val bytes: ByteArray, val allowOverwrite: Boolean)
    private data class StagedDelete(val pruneEmptyParentNamed: String?)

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
        binaryWrites[key] = StagedBinary(bytes.copyOf(), allowOverwrite)
    }

    fun stageDelete(file: Path, pruneEmptyParentNamed: String? = null) {
        val key = normalize(file)
        require(!Files.isSymbolicLink(key)) { "Refusing to stage delete of symbolic link: $file" }
        textWrites.remove(key)
        binaryWrites.remove(key)
        deletes[key] = StagedDelete(pruneEmptyParentNamed)
    }

    fun commit(projectRoot: Path) {
        val root = projectRoot.toAbsolutePath().normalize()
        fun verifyOwned(target: Path) {
            require(target.startsWith(root)) { "Staged path escapes project root: $target" }
            var cur: Path? = target
            while (cur != null && cur != root) {
                require(!Files.isSymbolicLink(cur)) { "Symbolic link on staged path: $cur" }
                cur = cur.parent
            }
        }

        // Phase 1: Validate every staged mutation before touching disk.
        for ((target, staged) in textWrites) {
            verifyOwned(target)
            if (staged.originalBefore == null) {
                require(!Files.exists(target, NOFOLLOW_LINKS)) {
                    "New staged file already exists before commit: $target"
                }
            } else {
                require(Files.isRegularFile(target, NOFOLLOW_LINKS)) {
                    "Target file disappeared before commit: $target"
                }
                require(target.readText() == staged.originalBefore) {
                    "Target file changed after planning before commit: $target"
                }
            }
        }
        for ((target, staged) in binaryWrites) {
            verifyOwned(target)
            if (!staged.allowOverwrite) {
                require(!Files.exists(target, NOFOLLOW_LINKS)) {
                    "New staged binary file already exists before commit: $target"
                }
            }
        }
        for (target in deletes.keys) {
            verifyOwned(target)
            require(!Files.exists(target, NOFOLLOW_LINKS) || Files.isRegularFile(target, NOFOLLOW_LINKS)) {
                "Refusing to delete non-regular staged file: $target"
            }
        }

        // Phase 2: Commit all validated writes and deletes atomically in deterministic order.
        fun ensureParentDirs(target: Path) {
            val relParent = root.relativize(target).parent ?: return
            var cur = root
            for (segment in relParent) {
                cur = cur.resolve(segment)
                if (!Files.exists(cur, NOFOLLOW_LINKS)) {
                    Files.createDirectory(cur)
                }
                require(Files.isDirectory(cur, NOFOLLOW_LINKS)) {
                    "Staged parent path is not an ordinary directory: $cur"
                }
            }
        }

        for ((target, staged) in textWrites) {
            ensureParentDirs(target)
            target.writeText(staged.after)
        }
        for ((target, staged) in binaryWrites) {
            ensureParentDirs(target)
            Files.write(target, staged.bytes)
        }
        for ((target, staged) in deletes) {
            Files.deleteIfExists(target)
            val pruneName = staged.pruneEmptyParentNamed
            if (pruneName != null) {
                val parent = target.parent
                if (parent != null && parent.startsWith(root) && parent != root &&
                    parent.fileName?.toString() == pruneName && Files.isDirectory(parent, NOFOLLOW_LINKS)
                ) {
                    val empty = Files.list(parent).use { it.findAny().isEmpty }
                    if (empty) Files.deleteIfExists(parent)
                }
            }
        }
        clear()
    }

    fun clear() {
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
    override val name = "Commit staged NeoForge 1.21.1 backport changes"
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
            staging.commit(projectDir)
            PassResult(name, emptyList())
        } catch (err: Exception) {
            staging.clear()
            PassResult(name, emptyList(), errors = listOf("Atomic commit failed: ${err.message ?: err.javaClass.simpleName}"))
        }
    }

    override fun finishProject(projectDir: Path) {
        staging.clear()
    }
}
