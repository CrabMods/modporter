package com.modporter.rules.forge1165to1122

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.attribute.BasicFileAttributes

/** One read set and one publication journal across all four passes, including standalone runs. */
internal class Forge1165To1122StagedWorkspace(
    private val beforePublish: (Path) -> Unit = {},
) {
    private data class Original(val key: Any, val modified: java.nio.file.attribute.FileTime, val bytes: ByteArray) {
        fun matches(other: Original?) = other != null && key == other.key && modified == other.modified &&
            bytes.contentEquals(other.bytes)
    }

    private var bound: ProjectPaths? = null
    private val paths get() = checkNotNull(bound) { "Missing project root" }
    private val inputs = linkedMapOf<Path, Original?>()
    private val changes = linkedMapOf<Path, String?>()
    private val prune = linkedMapOf<Path, Any>()
    private var failed = false

    fun bind(project: Path, reset: Boolean = false) {
        if (reset) {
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

    private fun snapshot(path: Path): Original? {
        if (Files.notExists(checked(path), NOFOLLOW_LINKS)) return null
        val stat = attrs(path)
        require(stat.isRegularFile) { "Expected a regular project file: $path" }
        val bytes = Files.newInputStream(checked(path), NOFOLLOW_LINKS).use { it.readBytes() }
        return Original(requireNotNull(stat.fileKey()) { "No file identity: $path" }, stat.lastModifiedTime(), bytes)
    }

    private fun original(path: Path): Original? {
        val key = checked(path)
        if (key !in inputs) inputs[key] = snapshot(key)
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
        val actual = snapshot(path)
        require(if (expected == null) actual == null else expected.matches(actual)) { "Input changed: $path" }
    }

    fun commitIfClean() {
        if (failed || (changes.isEmpty() && prune.isEmpty())) return
        inputs.keys.forEach(::verify)
        val journal = Files.createTempDirectory(checked(paths.root), ".mp-journal-")
        val journalKey = requireNotNull(attrs(journal).fileKey())
        fun journalPath(name: String): Path {
            check(attrs(journal).fileKey() == journalKey) { "Journal replaced: $journal" }
            return checked(journal.resolve(name))
        }
        val undo = ArrayDeque<() -> Unit>()
        val replacements = linkedMapOf<Path, Pair<Path, Original>>()
        val backups = linkedMapOf<Path, Original>()
        val directories = linkedMapOf<Path, Any>()
        fun ensureParent(dir: Path) {
            if (Files.isDirectory(checked(dir), NOFOLLOW_LINKS)) return
            ensureParent(dir.parent)
            Files.createDirectory(checked(dir))
            val id = requireNotNull(attrs(dir).fileKey())
            undo.addFirst {
                check(attrs(dir).fileKey() == id) { "New directory replaced: $dir" }
                Files.delete(checked(dir))
            }
        }
        fun cleanup() {
            check(attrs(journal).fileKey() == journalKey) { "Journal replaced: $journal" }
            for ((temp, identity) in replacements.values) {
                if (Files.notExists(checked(temp), NOFOLLOW_LINKS)) continue
                check(identity.matches(snapshot(temp))) { "Staged file changed: $temp" }
                Files.delete(checked(temp))
            }
            for ((backup, identity) in backups) {
                check(identity.matches(snapshot(backup))) { "Backup changed: $backup" }
                Files.delete(checked(backup))
            }
            for ((dir, id) in directories) {
                check(attrs(dir).fileKey() == id)
                Files.delete(checked(dir))
            }
            Files.delete(checked(journal))
        }
        try {
            for ((path, content) in changes) {
                if (content == null) continue
                val temp = journalPath("new-${replacements.size}")
                val expected = content.toByteArray(UTF_8)
                val output = Files.newOutputStream(temp, CREATE_NEW, NOFOLLOW_LINKS)
                var createdKey: Any? = null
                val key = try {
                    output.use {
                        val id = requireNotNull(attrs(temp).fileKey())
                        createdKey = id
                        it.write(expected)
                        id
                    }
                } catch (failure: Throwable) {
                    try {
                        if (createdKey != null && attrs(temp).fileKey() == createdKey) Files.delete(checked(temp))
                    } catch (cleanupError: Throwable) {
                        failure.addSuppressed(cleanupError)
                    }
                    throw java.io.IOException("Staging failed: $temp", failure)
                }
                val written = checkNotNull(snapshot(temp))
                check(written.key == key && written.bytes.contentEquals(expected)) { "Changed staging file: $temp" }
                replacements[path] = temp to written
            }
            inputs.keys.forEach(::verify)
            for ((path, content) in changes.entries.sortedBy { it.value == null }) {
                beforePublish(path)
                verify(path)
                val prior = inputs.getValue(path)
                if (prior != null) {
                    val backup = journalPath("original-${backups.size}")
                    Files.move(checked(path), backup)
                    undo.addFirst {
                        check(prior.matches(snapshot(backup))) { "Changed backup retained: $backup" }
                        Files.move(checked(backup), checked(path))
                        backups.remove(backup)
                    }
                    check(prior.matches(snapshot(backup))) { "Changed during publication: $path" }
                    backups[backup] = prior
                }
                if (content != null) {
                    ensureParent(path.parent)
                    val (temp, replacement) = replacements.getValue(path)
                    check(replacement.matches(snapshot(temp))) { "Changed replacement: $path" }
                    Files.move(checked(temp), checked(path))
                    undo.addFirst {
                        check(replacement.matches(snapshot(path))) { "Refusing to remove replaced output: $path" }
                        Files.delete(checked(path))
                    }
                    check(replacement.matches(snapshot(path))) { "Output changed during installation: $path" }
                }
            }
            for (input in inputs.keys) {
                when {
                    input !in changes -> verify(input)
                    input in replacements -> check(replacements.getValue(input).second.matches(snapshot(input))) {
                        "Output replaced before commit: $input"
                    }
                    else -> check(snapshot(input) == null) { "Deleted input recreated: $input" }
                }
            }
            for ((dir, id) in prune.entries.sortedByDescending { it.key.nameCount }) {
                require(attrs(dir).fileKey() == id) { "Directory replaced: $dir" }
                if (Files.list(checked(dir)).use { it.findAny().isPresent }) continue
                val backup = journalPath("directory-${directories.size}")
                Files.move(checked(dir), backup)
                undo.addFirst {
                    check(attrs(backup).fileKey() == id)
                    Files.move(checked(backup), checked(dir))
                    directories.remove(backup)
                }
                check(attrs(backup).fileKey() == id && Files.list(backup).use { !it.findAny().isPresent })
                directories[backup] = id
            }
        } catch (failure: Throwable) {
            failed = true
            for (restore in undo) try {
                restore()
            } catch (error: Throwable) {
                failure.addSuppressed(error)
            }
            if (failure.suppressed.isEmpty()) try {
                cleanup()
            } catch (error: Throwable) {
                failure.addSuppressed(error)
            }
            if (failure.suppressed.isNotEmpty()) failure.addSuppressed(java.io.IOException("Journal retained: $journal"))
            throw failure
        }
        // Once backups start being discarded, rollback is no longer possible.
        try {
            cleanup()
        } catch (error: Exception) {
            throw java.io.IOException("Project committed, journal cleanup failed: $journal", error)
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
