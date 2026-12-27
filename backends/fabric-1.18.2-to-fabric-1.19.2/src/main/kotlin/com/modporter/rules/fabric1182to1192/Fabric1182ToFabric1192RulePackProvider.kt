package com.modporter.rules.fabric1182to1192

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import kotlin.io.path.readText
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/**
 * Rule pack migrating native Yarn Fabric 1.18.2 mods to Yarn Fabric 1.19.2
 * using paired SDK locks, JavaParser symbol resolution, and Javassist bytecode contracts.
 */
class Fabric1182ToFabric1192RulePackProvider : RulePackProvider {
    override val id = "fabric1182-fabric1192"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> =
        passes(Fabric1182SdkContext(options.sdkPair))

    internal fun passes(sdk: Fabric1182SdkContext): List<Pass> {
        val edits = Fabric1182Edits()
        return listOf(
            Fabric1182GradleBuildPass(sdk, edits),
            Fabric1182TypedApiPass(sdk, edits),
            Fabric1182ResourceAndValidationPass(sdk, edits),
        )
    }
}

/** Hold proposed changes until every pass has accepted this project, including Java validation. */
internal class Fabric1182Edits {
    private var buildRoot: Path? = null
    private val pending = mutableListOf<PassResult>()

    fun root(project: Path): Path = buildRoot ?: project.toAbsolutePath().normalize().also { buildRoot = it }

    fun record(result: PassResult, commit: Boolean): PassResult {
        if (result.errorCount != 0) {
            clear()
            return result.copy(changes = emptyList(), acceptedMatches = emptyList(), notes = emptyList())
        }
        pending.add(result)
        if (!commit) return result.copy(changes = emptyList(), acceptedMatches = emptyList(), notes = emptyList())
        val cleanup = publish(checkNotNull(buildRoot))
        val committed = result.copy(
            changes = pending.flatMap { it.changes },
            acceptedMatches = pending.flatMap { it.acceptedMatches },
            registeredRuleIds = pending.flatMapTo(linkedSetOf()) { it.registeredRuleIds },
            notes = pending.flatMap { it.notes } + cleanup,
        )
        clear()
        return committed
    }

    private val replacements = linkedMapOf<Path, String>()
    private data class Relocation(val source: Path, val target: Path, val content: String)
    private val relocations = mutableListOf<Relocation>()

    fun replace(path: Path, content: String) {
        replacements[path.normalize()] = content
    }

    fun effectiveText(path: Path): String = replacements[path.normalize()] ?: path.readText()

    fun relocate(source: Path, target: Path, content: String) {
        relocations.add(Relocation(source.normalize(), target.normalize(), content))
    }

    /** Include paths that do not exist yet. One planned file cannot be another file's parent. */
    fun conflict(): Path? {
        val files = replacements.keys.toMutableSet()
        for ((source, target) in relocations) {
            if (!files.add(source) || !Files.isRegularFile(source, NOFOLLOW_LINKS)) return source
            if (!files.add(target) || !Files.notExists(target, NOFOLLOW_LINKS)) return target
        }
        for (path in replacements.keys) if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) return path
        for (file in files) {
            var parent = file.parent
            while (parent != null) {
                if (parent in files ||
                    (!Files.notExists(parent, NOFOLLOW_LINKS) && !Files.isDirectory(parent, NOFOLLOW_LINKS))
                ) return parent
                parent = parent.parent
            }
        }
        return null
    }

    // No overwrites. Moves stay on the destination filesystem, even across mount points.
    // A verified second copy survives deletion of the final retired original.
    fun publish(
        project: Path,
        delete: (Path) -> Unit = { Files.delete(it) },
        move: (Path, Path) -> Unit = { from, to -> Files.move(from, to) },
    ): List<ReportNote> {
        if (relocations.isEmpty() && replacements.isEmpty()) return emptyList()
        check(conflict() == null) { "Project paths changed before publication" }
        val root = project.toAbsolutePath().normalize()
        val stages = linkedMapOf<Path, Path>()
        val created = ArrayDeque<Path>()
        val undo = ArrayDeque<() -> Unit>()
        val staged = linkedMapOf<Path, Path>()
        val recovery = linkedMapOf<Path, Path>()
        val retired = mutableListOf<Path>()
        val retain = mutableSetOf<Path>()
        fun ensureDirectory(dir: Path) {
            if (Files.isDirectory(dir, NOFOLLOW_LINKS)) return
            ensureDirectory(dir.parent)
            Files.createDirectory(dir)
            created.addFirst(dir)
        }
        fun stage(path: Path): Path {
            check(path.startsWith(root)) { "Publication outside the project is forbidden" }
            return stages.getOrPut(path.parent) {
                ensureDirectory(path.parent)
                Files.createTempDirectory(path.parent, ".modporter-")
            }
        }
        fun prepare(path: Path, text: String, original: Path) {
            val backup = stage(original).resolve("recover-${recovery.size}")
            recovery[original] = backup
            Files.copy(original, backup, COPY_ATTRIBUTES)
            check(Files.mismatch(original, backup) == -1L) { "Recovery copy verification failed" }
            val tmp = stage(path).resolve("new-${staged.size}")
            staged[path] = tmp
            Files.copy(original, tmp, COPY_ATTRIBUTES)
            Files.writeString(tmp, text)
            check(tmp.readText() == text) { "Replacement verification failed" }
        }
        fun transfer(from: Path, to: Path, reverse: () -> Unit) {
            try {
                move(from, to)
            } catch (failure: Throwable) {
                // A provider can report an error after completing the rename.
                if (Files.notExists(from, NOFOLLOW_LINKS)) undo.addFirst(reverse)
                throw failure
            }
            undo.addFirst(reverse)
        }
        fun retire(path: Path) {
            val backup = recovery.getValue(path)
            val old = backup.resolveSibling("old-${retired.size}")
            check(Files.mismatch(path, backup) == -1L) { "Project changed during publication" }
            transfer(path, old) {
                try {
                    Files.move(if (Files.notExists(old, NOFOLLOW_LINKS)) backup else old, path)
                } catch (failure: Throwable) {
                    retain.add(backup)
                    throw failure
                }
            }
            retired.add(old)
        }
        fun cleanup(onError: (IOException) -> Unit) {
            for (path in staged.values + recovery.values + stages.values) {
                if (path in retain) continue
                try {
                    Files.deleteIfExists(path)
                } catch (failure: IOException) {
                    onError(failure)
                }
            }
        }
        try {
            for ((source, target, content) in relocations) prepare(target, content, source)
            for ((path, content) in replacements) prepare(path, content, path)
            for ((path, tmp) in staged) {
                if (path in replacements) retire(path)
                transfer(tmp, path) { Files.delete(path) }
            }
            for (relocation in relocations) retire(relocation.source)
            for (old in retired) delete(old)
        } catch (failure: Throwable) {
            for (action in undo) runCatching(action).onFailure(failure::addSuppressed)
            cleanup(failure::addSuppressed)
            for (dir in created) runCatching { Files.delete(dir) }.onFailure(failure::addSuppressed)
            throw failure
        }
        // Only redundant recovery copies remain after commit. Do not claim a rollback
        // if the filesystem prevents garbage collection at this point.
        var incomplete = false
        cleanup { incomplete = true }
        return if (incomplete) listOf(ReportNote("Publication", "Committed edits. Inspect retained .modporter- directories after cleanup failed."))
        else emptyList()
    }

    fun clear() {
        buildRoot = null
        pending.clear()
        replacements.clear()
        relocations.clear()
    }
}

// The engine renders report locations via Path.toString(), including on Windows.
private class ReportLocation(private val path: Path) : Path by path {
    override fun toString() = path.joinToString("/")
    override fun equals(other: Any?) = other is ReportLocation && path == other.path
    override fun hashCode() = path.hashCode()
}

/** ProjectScopedPass aborts on refusal and the pipeline always clears its state in finally. */
internal abstract class Fabric1182PlannedPass(
    private val shared: Fabric1182Edits?,
    private val last: Boolean = false,
) : ProjectScopedPass {
    protected abstract fun plan(projectDir: Path, edits: Fabric1182Edits): PassResult

    private fun evaluate(projectDir: Path, edits: Fabric1182Edits): PassResult {
        val root = edits.root(projectDir)
        fun relative(path: Path): Path {
            val absolute = root.resolve(path).normalize()
            check(absolute.startsWith(root)) { "Report location outside the project" }
            val local = root.relativize(absolute)
            return if (local.fileSystem.separator == "/") local else ReportLocation(local)
        }
        val result = plan(projectDir, edits)
        return result.copy(
            changes = result.changes.map {
                it.copy(file = relative(it.file), before = excerpt(it.before), after = excerpt(it.after))
            },
            refusals = result.refusals.map { it.copy(file = relative(it.file), reason = excerpt(it.reason)) },
        )
    }

    // Keep arbitrary source literals, local settings and credentials out of excerpts.
    private val sensitive = Regex("""(?i)(?:[a-z]:[\\/]|\\\\|(?:^|[\s"'=(])/(?![/*])|file:|(?:password|token|secret)\s*[:=])""")

    private fun excerpt(text: String): String {
        val match = sensitive.find(text) ?: return text
        return text.take(match.range.first) + "[private value omitted]"
    }

    final override fun analyze(projectDir: Path): PassResult =
        evaluate(projectDir, shared ?: Fabric1182Edits())

    final override fun apply(projectDir: Path): PassResult {
        val edits = shared ?: Fabric1182Edits()
        return edits.record(evaluate(projectDir, edits), commit = last || shared == null)
    }

    final override fun finishProject(projectDir: Path) {
        shared?.clear()
    }
}
