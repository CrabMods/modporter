package com.modporter.core.pipeline

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat

/** One guard owns preflight for all passes in the same pipeline, including outcome gates. */
interface TransactionalProjectPass : ProjectScopedPass {
    fun preflight(project: Path)
}

class ProjectRefusal(message: String) : IllegalArgumentException(message)
internal class RecoveryRequired(message: String, cause: Throwable) : IllegalStateException(message, cause)

/** The live tree is never a pass workspace. Existing generated trees are excluded from in-place publication. */
internal class ProjectTransaction(
    source: Path, destination: Path, private val preview: Boolean,
    private val afterMove: (Int) -> Unit = {},
) {
    private val root = source.toAbsolutePath().normalize()
    private val target = destination.toAbsolutePath().normalize()
    private val inPlace = root == target
    private var moves = 0
    private var retain = false

    fun execute(preflight: (Path) -> Unit, migrate: (Path) -> PipelineResult): PipelineResult {
        OwnedPaths.validateInputs(root)
        preflight(root)
        val parent = if (preview) {
            Path.of(System.getProperty("java.io.tmpdir")).toRealPath()
        } else {
            OwnedPaths.check(target)
            require(inPlace || (!target.startsWith(root) && !root.startsWith(target))) { "Overlapping output refused" }
            if (!inPlace) requireEmptyOutput()
            generateSequence(requireNotNull(target.parent)) { it.parent }
                .first { Files.isDirectory(it, NOFOLLOW_LINKS) }
        }
        require(!parent.toRealPath().startsWith(root.toRealPath())) { "Staging inside the source is unsafe" }
        val scratch = Files.createTempDirectory(parent, ".modporter-transaction-")
        val stage = scratch.resolve("project")
        try {
            ProjectCopy.copyInputs(root, stage, strict = true)
            val baseline = if (inPlace && !preview) Files.walk(stage).use { paths ->
                paths.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) }.toList()
                    .associate { stage.relativize(it) to digest(it) }
            } else emptyMap()
            val result = migrate(stage)
            if (result.totalErrors != 0 || result.totalSkipped != 0) {
                val blocked = result.passResults.map { pass ->
                    pass.copy(changes = emptyList(), hiddenRuleChanges = emptyMap(), acceptedMatches = emptyList(),
                        fallbacks = emptyList())
                }
                return result.copy(passResults = blocked, publicationVetoed = true)
            }
            if (!preview) {
                OwnedPaths.validateInputs(stage)
                publish(stage, scratch.resolve("backup"), baseline)
            }
            return result
        } finally {
            if (!retain) {
                try {
                    Files.walk(scratch).use { it.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
                } catch (failure: Exception) {
                    throw RecoveryRequired("Transaction cleanup failed. Inspect " + scratch.fileName, failure)
                }
            }
        }
    }

    private fun requireEmptyOutput() {
        if (Files.exists(target, NOFOLLOW_LINKS)) {
            require(Files.isDirectory(target, NOFOLLOW_LINKS) && Files.list(target).use { it.findAny().isEmpty }) {
                "Output directory must be empty"
            }
        }
    }

    private fun digest(file: Path): String {
        val hash = MessageDigest.getInstance("SHA-256")
        DigestInputStream(Files.newInputStream(file, NOFOLLOW_LINKS), hash).use {
            it.transferTo(java.io.OutputStream.nullOutputStream())
        }
        return HexFormat.of().formatHex(hash.digest())
    }

    private fun publish(stage: Path, backup: Path, baseline: Map<Path, String>) {
        val undo = ArrayDeque<() -> Unit>()
        fun move(from: Path, to: Path) {
            Files.move(from, to, ATOMIC_MOVE)
            undo.addFirst { Files.move(to, from, ATOMIC_MOVE) }
            afterMove(++moves)
        }
        fun ensureDirectory(dir: Path) {
            OwnedPaths.check(dir)
            if (Files.isDirectory(dir, NOFOLLOW_LINKS)) return
            ensureDirectory(requireNotNull(dir.parent))
            Files.createDirectory(dir)
            undo.addFirst { Files.delete(dir) }
        }
        try {
            OwnedPaths.check(target)
            if (!inPlace) {
                requireEmptyOutput()
                ensureDirectory(requireNotNull(target.parent))
                if (Files.exists(target, NOFOLLOW_LINKS)) move(target, backup)
                move(stage, target)
                return
            }
            // This pack only adds or replaces files. Never mirror deletions from a filtered copy.
            Files.walk(stage).use { paths ->
                paths.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) }.sorted().forEach { file ->
                    val rel = stage.relativize(file)
                    val originalHash = baseline[rel]
                    if (originalHash == digest(file)) return@forEach
                    val live = OwnedPaths.check(target.resolve(rel))
                    if (Files.exists(live, NOFOLLOW_LINKS) != (originalHash != null)) {
                        throw ProjectRefusal("A project path changed during migration")
                    }
                    if (Files.exists(live, NOFOLLOW_LINKS)) {
                        require(Files.isRegularFile(live, NOFOLLOW_LINKS))
                        if (digest(live) != originalHash) throw ProjectRefusal("A project file changed during migration")
                        val original = backup.resolve(rel)
                        Files.createDirectories(original.parent)
                        move(live, original)
                    } else ensureDirectory(live.parent)
                    move(file, live)
                }
            }
        } catch (failure: Throwable) {
            for (restore in undo) {
                try {
                    restore()
                } catch (rollback: Throwable) {
                    retain = true
                    failure.addSuppressed(rollback)
                }
            }
            if (retain) throw RecoveryRequired("Rollback incomplete. Recover originals from " +
                backup.parent.fileName + "/backup", failure)
            throw failure
        }
    }
}
