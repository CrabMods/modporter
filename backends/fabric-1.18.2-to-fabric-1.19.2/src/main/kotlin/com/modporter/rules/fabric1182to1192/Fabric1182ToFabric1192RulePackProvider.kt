package com.modporter.rules.fabric1182to1192

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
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

    // Keep the originals until all installs and source removals succeed. Use non-replacing
    // moves so even a destination that appears after planning cannot be overwritten.
    fun publish(project: Path, move: (Path, Path) -> Unit = { from, to -> Files.move(from, to) }) {
        if (relocations.isEmpty() && replacements.isEmpty()) return
        check(conflict() == null) { "Project paths changed before publication" }
        val stage = Files.createTempDirectory(project, ".modporter-")
        val undo = ArrayDeque<() -> Unit>()
        val staged = linkedMapOf<Path, Path>()
        val originals = mutableListOf<Path>()
        fun prepare(path: Path, text: String, original: Path) {
            val tmp = stage.resolve("new-${staged.size}")
            staged[path] = tmp
            Files.copy(original, tmp, COPY_ATTRIBUTES)
            Files.writeString(tmp, text)
        }
        fun backup(path: Path) {
            val tmp = stage.resolve("old-${originals.size}")
            move(path, tmp)
            originals.add(tmp)
            undo.addFirst { Files.move(tmp, path) }
        }
        fun ensureDirectory(dir: Path) {
            if (Files.isDirectory(dir, NOFOLLOW_LINKS)) return
            ensureDirectory(dir.parent)
            Files.createDirectory(dir)
            undo.addFirst { Files.delete(dir) }
        }
        try {
            for ((source, target, content) in relocations) prepare(target, content, source)
            for ((path, content) in replacements) prepare(path, content, path)
            for ((path, tmp) in staged) {
                ensureDirectory(path.parent)
                if (path in replacements) backup(path)
                move(tmp, path)
                undo.addFirst { Files.delete(path) }
            }
            for (relocation in relocations) backup(relocation.source)
        } catch (failure: Throwable) {
            // If restoration itself fails, retain its backup and report both errors.
            for (action in undo) runCatching(action).onFailure(failure::addSuppressed)
            for (tmp in staged.values) runCatching { Files.deleteIfExists(tmp) }.onFailure(failure::addSuppressed)
            runCatching { Files.delete(stage) }.onFailure(failure::addSuppressed)
            throw failure
        }
        originals.forEach { Files.delete(it) }
        Files.delete(stage)
    }

    fun clear() {
        replacements.clear()
        relocations.clear()
    }
}

/** ProjectScopedPass aborts on refusal and the pipeline always clears its state in finally. */
internal abstract class Fabric1182PlannedPass(
    private val shared: Fabric1182Edits?,
    private val last: Boolean = false,
) : ProjectScopedPass {
    protected abstract fun plan(projectDir: Path, edits: Fabric1182Edits): PassResult

    final override fun analyze(projectDir: Path): PassResult =
        plan(projectDir, shared ?: Fabric1182Edits())

    final override fun apply(projectDir: Path): PassResult {
        val edits = shared ?: Fabric1182Edits()
        val result = plan(projectDir, edits)
        if (result.errorCount == 0 && (last || shared == null)) edits.publish(projectDir)
        return result
    }

    final override fun finishProject(projectDir: Path) {
        shared?.clear()
    }
}
