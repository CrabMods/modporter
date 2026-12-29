package com.modporter.rules.forge1165to1122

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/** One read set and one publication journal across all four passes, including standalone runs. */
internal class Forge1165To1122StagedWorkspace(
    private val afterEffect: (String, Path) -> Unit = { _, _ -> },
    private val beforePublish: (Path) -> Unit = {},
) {
    private val pending = mutableListOf<Change>()
    private var bound: ProjectPaths? = null
    private val paths get() = checkNotNull(bound) { "Missing project root" }
    private val inputs = linkedMapOf<Path, FileSnapshot?>()
    private val changes = linkedMapOf<Path, String?>()
    private val prune = linkedMapOf<Path, Any>()
    private var failed = false

    fun bind(project: Path, reset: Boolean = false) {
        if (reset) {
            pending.clear()
            inputs.clear()
            changes.clear()
            prune.clear()
            failed = false
            bound = null
        }
        if (bound == null) bound = ProjectPaths(project)
        require(paths.check(project) == paths.root) { "Cross-project staging is forbidden" }
    }

    fun markFailed() { failed = true }
    fun checked(path: Path) = paths.check(path)
    fun resolve(name: String) = paths.resolve(name)

    private fun attrs(path: Path) = Files.readAttributes(checked(path), BasicFileAttributes::class.java, NOFOLLOW_LINKS)

    private fun original(path: Path): FileSnapshot? {
        val key = checked(path)
        if (key !in inputs) inputs[key] = paths.snapshot(key)
        return inputs[key]
    }

    fun readInput(path: Path): String? = original(path)?.let {
        UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(it.bytes)).toString()
    }

    fun readCurrentText(path: Path): String? {
        val key = checked(path)
        return if (key in changes) changes[key] else readInput(key)
    }

    fun existsInOverlay(path: Path): Boolean {
        val key = checked(path)
        return if (key in changes) changes[key] != null else original(key) != null
    }

    fun stageWrite(path: Path, content: String) {
        val key = checked(path)
        original(key)
        require(key !in changes) { "Conflicting writes: $key" }
        changes[key] = content
    }

    fun stageDelete(path: Path) {
        val key = checked(path)
        require(original(key) != null && key !in changes) { "Missing or conflicting deletion: $key" }
        changes[key] = null
    }

    fun stageShimDelete(path: Path, verifiedSource: String) {
        require(readInput(path) == verifiedSource) { "Generated shim changed: $path" }
        stageDelete(path)
    }

    fun stagePruneEmptyDir(dir: Path) {
        require(checked(dir) == resolve("src/main/resources/data"))
        Files.walk(dir).use { stream ->
            stream.filter { attrs(it).isDirectory }.forEach { prune[it] = requireNotNull(attrs(it).fileKey()) }
        }
    }

    private fun verify(path: Path) {
        val expected = inputs.getValue(path)
        val actual = paths.snapshot(path)
        require(if (expected == null) actual == null else expected.matches(actual)) { "Input changed: $path" }
    }

    fun defer(outcomes: List<Change>): List<Change> {
        if (!failed) pending += outcomes
        return emptyList()
    }

    fun commitIfClean(outcomes: List<Change> = emptyList()): List<Change> {
        if (failed) return emptyList()
        try {
            inputs.keys.forEach(::verify)
            if (changes.isNotEmpty() || prune.isNotEmpty()) {
                ProjectPublication(paths, beforePublish, afterEffect).publish(inputs, changes, prune)
            }
            return pending + outcomes
        } catch (failure: Throwable) {
            failed = true
            throw failure
        } finally {
            pending.clear()
        }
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
