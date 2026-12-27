package com.modporter.rules.forge1165to1122

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Shared cross-pass in-memory staging workspace for a single `forge-1.16.5-to-forge-1.12.2` pipeline run.
 * Buffers all file writes, deletions, and empty-directory prunes across Passes 1-4 and flushes to disk
 * strictly once at the end of the final pass if and only if ALL 4 passes completed with zero errors.
 */
internal class Forge1165To1122StagedWorkspace {
    var anyErrors: Boolean = false
        private set

    private val pendingWrites = linkedMapOf<Path, String>()
    private val pendingDeletes = linkedSetOf<Path>()
    private val shimSnapshots = linkedMapOf<Path, String>()
    private val pendingPruneDirs = linkedSetOf<Path>()

    fun reset() {
        anyErrors = false
        pendingWrites.clear()
        pendingDeletes.clear()
        shimSnapshots.clear()
        pendingPruneDirs.clear()
    }

    fun markFailed() {
        anyErrors = true
    }

    fun stageWrite(path: Path, content: String) {
        val norm = path.toAbsolutePath().normalize()
        pendingDeletes.remove(norm)
        pendingWrites[norm] = content
    }

    fun stageDelete(path: Path) {
        val norm = path.toAbsolutePath().normalize()
        pendingWrites.remove(norm)
        pendingDeletes.add(norm)
    }

    fun stageShimDelete(path: Path, verifiedSource: String) {
        stageDelete(path)
        shimSnapshots[path.toAbsolutePath().normalize()] = verifiedSource
    }

    fun stagePruneEmptyDir(dir: Path) {
        pendingPruneDirs.add(dir.toAbsolutePath().normalize())
    }

    fun existsInOverlay(path: Path): Boolean {
        val norm = path.toAbsolutePath().normalize()
        if (norm in pendingWrites) return true
        if (norm in pendingDeletes) return false
        return Files.exists(path, NOFOLLOW_LINKS)
    }

    fun readCurrentText(path: Path): String? {
        val norm = path.toAbsolutePath().normalize()
        pendingWrites[norm]?.let { return it }
        if (norm in pendingDeletes) return null
        return if (path.isRegularFile(NOFOLLOW_LINKS)) path.readText(UTF_8) else null
    }

    fun commitIfClean() {
        if (anyErrors) return
        // Recheck all approved Java deletions before the first disk mutation.
        for ((path, expected) in shimSnapshots) {
            require(path in pendingDeletes && matchesShimSnapshot(path, expected)) {
                "Generated shim changed before commit: " + path.fileName
            }
        }
        for ((dst, content) in pendingWrites) {
            dst.parent?.let { Files.createDirectories(it) }
            Files.writeString(dst, content, UTF_8)
        }
        for (src in pendingDeletes) {
            Files.deleteIfExists(src)
        }
        for (dir in pendingPruneDirs) {
            pruneEmptyDirs(dir)
        }
    }

    private fun pruneEmptyDirs(dir: Path) {
        if (!dir.isDirectory(NOFOLLOW_LINKS)) return
        Files.list(dir).use { children ->
            children.forEach { child ->
                if (child.isDirectory(NOFOLLOW_LINKS)) pruneEmptyDirs(child)
            }
        }
        val empty = Files.list(dir).use { !it.findFirst().isPresent }
        if (empty) Files.deleteIfExists(dir)
    }
}

/**
 * Rule pack migrating Forge 1.16.5 (36.2.42, MCP snapshot_20210309-1.16.5, Gradle 6.8.3 / FG4)
 * source projects back to Forge 1.12.2 (14.23.5.2860, MCP stable_39-1.12, Gradle 4.9 / FG3).
 */
class Forge1165To1122RulePackProvider : RulePackProvider {
    override val id = "forge1165-forge1122"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(
            context.route.id == "forge-1.16.5-to-forge-1.12.2" &&
                context.route.from == "forge@1.16.5" &&
                context.route.to == "forge@1.12.2" &&
                context.allowExperimental
        ) {
            "Forge1165To1122RulePackProvider requires --experimental on forge@1.16.5 -> forge@1.12.2"
        }
        val staging = Forge1165To1122StagedWorkspace()
        return listOf(
            Forge1165To1122GradleBuildPass(staging),
            Forge1165To1122MetadataPass(staging),
            Forge1165To1122TypedApiPass(staging),
            Forge1165To1122ResourcePass(staging),
        )
    }
}
