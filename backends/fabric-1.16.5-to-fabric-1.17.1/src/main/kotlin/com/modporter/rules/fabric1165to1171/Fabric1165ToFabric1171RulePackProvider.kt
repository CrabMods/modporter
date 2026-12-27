package com.modporter.rules.fabric1165to1171

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

class Fabric1165ToFabric1171RulePackProvider : RulePackProvider {
    override val id = "fabric1165-fabric1171"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.source.platform == "fabric@1.16.5" && context.target.platform == "fabric@1.17.1")
        return passes { Fabric1165Sdk.load(requireNotNull(options.sdkPair) { "Missing paired Yarn SDK lock" }) }
    }

    internal fun passes(
        cleanup: (Path) -> Unit = { Files.deleteIfExists(it) },
        load: () -> Fabric1165Sdk,
    ): List<Pass> {
        val session = Session(load, cleanup)
        return listOf(
            Stage(session, 10, "build") { Fabric1165Build(this).plan() },
            Stage(session, 20, "resources") { Fabric1165Resources(this).plan() },
            Stage(session, 30, "java") {
                val sources = files.filter { it.endsWith(".java") }.associateWith { read(it) }
                require(sources.isNotEmpty()) { "Expected native Java sources" }
                val result = Fabric1165Java.plan(sources, sdk.source, sdk.target, sdk.types, sdk.methods)
                for ((path, text) in result) edit(path, text, "Bound Yarn and Fabric API references")
            },
        )
    }
}

private class Session(val load: () -> Fabric1165Sdk, val cleanup: (Path) -> Unit) {
    var plan: Fabric1165Plan? = null
}

private class Stage(
    private val session: Session,
    override val order: Int,
    private val phase: String,
    private val action: Fabric1165Plan.() -> Unit,
) : ProjectScopedPass {
    override val name = "Fabric 1.16.5 to 1.17.1 / $phase"
    override val migratesBuildRoot = order == 10
    private val rule = "fabric.1165.$phase"
    override val registeredRuleIds = setOf(rule)
    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) { session.plan = null }

    private fun run(root: Path, apply: Boolean): PassResult {
        try {
            if (order == 10) {
                check(session.plan == null) { "Unfinished Fabric migration" }
                session.plan = Fabric1165Plan(root, apply, session.load())
            }
            val plan = checkNotNull(session.plan) { "Missing build preflight" }
            check(plan.root == root && plan.apply == apply && plan.next == order) {
                "Cannot combine projects, analysis modes or out-of-order passes"
            }
            plan.rule = rule
            val offset = plan.changes.size
            plan.action()
            plan.next += 10
            if (order == 30 && apply) plan.publish(cleanup = session.cleanup)
            // A refused apply must not report any planned edits as applied.
            val reported = when {
                !apply -> plan.changes.drop(offset)
                order == 30 -> plan.changes.toList()
                else -> emptyList()
            }
            return PassResult(name, reported, notes = plan.notes.toList(), registeredRuleIds = registeredRuleIds)
        } catch (failure: Exception) {
            val plan = session.plan
            session.plan = null
            // Compiler, SDK and filesystem messages can contain arbitrary source text and host paths.
            val path = plan?.reportFile() ?: Path.of(".")
            val reason = when {
                failure is PublicationConflict -> failure.reason
                plan == null -> "Cannot establish the project inventory and paired SDK"
                plan.next == 40 -> "Failed to install the planned changes"
                failure is java.io.IOException -> "I/O failure during $phase migration"
                else -> "Unsupported or unverified $phase input"
            }
            return PassResult(name, emptyList(), refusals = listOf(RuleRefusal(rule, path, 1, reason)),
                notes = plan?.notes.orEmpty().toList(), registeredRuleIds = registeredRuleIds)
        }
    }
}

private class PublicationConflict(val reason: String) : IllegalStateException(reason)

// The shared report API prints Path.toString() verbatim, including on Windows.
private class ReportPath(private val relative: Path) : Path by relative {
    override fun toString() = relative.joinToString("/")
}

private fun reportPath(root: Path, file: Path): Path {
    val relative = root.relativize(file)
    if (relative.toString().isEmpty()) return Path.of(".")
    require(!relative.isAbsolute && relative.none {
        it.toString() in setOf(".", "..") || it.toString().any { c -> c.isISOControl() || c == '\\' || c == ':' }
    }) { "Unsafe project path" }
    return if (relative.fileSystem.separator == "/") relative else ReportPath(relative)
}

/** No file is staged on disk until every planner and both compiler analyses accept. */
internal class Fabric1165Plan(val root: Path, val apply: Boolean, val sdk: Fabric1165Sdk) {
    var next = 10
    var rule = ""
    private var current: Path = root
    fun reportFile(): Path = reportPath(root, current)
    val changes = mutableListOf<Change>()
    val notes = mutableListOf<ReportNote>()
    private val originals = linkedMapOf<Path, Snapshot>()
    private val replacements = linkedMapOf<Path, String>()
    val files = inventory()

    private fun inventory(temporary: Set<Path> = emptySet()): List<String> {
        require(root.toRealPath() == root.toAbsolutePath().normalize()) { "Indirect project root" }
        val result = mutableListOf<String>()
        fun visit(dir: Path) {
            Files.newDirectoryStream(dir).use { children ->
                for (path in children) {
                    val rel = reportPath(root, path).toString()
                    if (rel in setOf(".git", ".gradle", "build", "out", "run")) continue
                    require(!Files.isSymbolicLink(path) && path.toRealPath() == path.toAbsolutePath().normalize()) {
                        "Indirect project path: $rel"
                    }
                    if (Files.isDirectory(path)) visit(path)
                    else {
                        require(Files.isRegularFile(path)) { "Unsupported project file: $rel" }
                        if (path !in temporary) result += rel
                    }
                }
            }
        }
        visit(root)
        return result.sorted()
    }

    fun read(file: String): String {
        require(file in files) { "Missing $file" }
        current = root.resolve(file)
        return originals.getOrPut(current) { snapshot(current) }.text
    }

    fun edit(file: String, after: String, description: String) {
        val before = read(file)
        if (before == after) return
        require(replacements.putIfAbsent(current, after) == null) { "Competing edits to $file" }
        val line = before.commonPrefixWith(after).count { it == '\n' } + 1
        // Keep full input text (including unrelated properties) out of migration reports.
        changes += Change(reportFile(), line, description, "1.16.5", "1.17.1", Confidence.HIGH, rule)
    }

    private data class Identity(val key: Any, val modified: FileTime, val size: Long)
    private data class Snapshot(val identity: Identity, val text: String)
    private data class Staged(val file: Path, val snapshot: Snapshot)

    private fun identity(path: Path): Identity {
        val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (!attrs.isRegularFile || path.toRealPath() != path.toAbsolutePath().normalize()) {
            throw PublicationConflict("Project path changed or became indirect")
        }
        val key = attrs.fileKey() ?: throw PublicationConflict("Filesystem cannot establish file identity")
        return Identity(key, attrs.lastModifiedTime(), attrs.size())
    }

    private fun snapshot(path: Path): Snapshot {
        val before = identity(path)
        val text = Files.readString(path)
        if (identity(path) != before) throw PublicationConflict("File changed while reading")
        return Snapshot(before, text)
    }

    private fun stage(path: Path, temporary: MutableMap<Path, Any>, replacement: String? = null): Staged {
        val temp = Files.createTempFile(path.parent, ".modporter-", ".tmp")
        temporary[temp] = identity(temp).key
        Files.copy(path, temp, REPLACE_EXISTING, COPY_ATTRIBUTES, NOFOLLOW_LINKS)
        temporary[temp] = identity(temp).key
        if (replacement != null) {
            Files.writeString(temp, replacement, TRUNCATE_EXISTING, NOFOLLOW_LINKS)
        }
        return Staged(temp, snapshot(temp))
    }

    private fun verify(path: Path, expected: Snapshot) {
        if (snapshot(path) != expected) throw PublicationConflict("File changed during migration")
    }

    private fun restore(path: Path, saved: Staged, installed: Snapshot, failure: Exception) {
        try {
            verify(saved.file, saved.snapshot)
            // A rewritten or replaced destination now belongs to another writer.
            verify(path, installed)
            Files.move(saved.file, path, ATOMIC_MOVE, REPLACE_EXISTING)
        } catch (rollback: Exception) {
            failure.addSuppressed(rollback)
            notes += ReportNote("Recovery required",
                "Rollback incomplete for `${reportPath(root, path)}`. Check original at `${reportPath(root, saved.file)}`.")
        }
    }

    private fun cleanTemporary(temporary: Map<Path, Any>, cleanup: (Path) -> Unit, primary: Exception?) {
        for ((temp, key) in temporary) {
            try {
                check(identity(temp).key == key)
                cleanup(temp)
            } catch (failure: Exception) {
                if (primary !== failure) primary?.addSuppressed(failure)
                val status = if (primary == null) "Migration committed" else "Migration failed"
                notes += ReportNote("Cleanup warnings", "$status. Check retained file `${reportPath(root, temp)}`.")
            }
        }
    }

    fun publish(
        cleanup: (Path) -> Unit = { Files.deleteIfExists(it) },
        move: (Path, Path) -> Unit = { from, to -> Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING) },
    ) {
        check(apply && next == 40)
        val ready = linkedMapOf<Path, Staged>()
        val backup = linkedMapOf<Path, Staged>()
        val written = mutableListOf<Path>()
        val temporary = linkedMapOf<Path, Any>()
        fun verifyInventory() {
            if (files != inventory(temporary.keys)) throw PublicationConflict("Project inventory changed")
        }
        try {
            verifyInventory()
            for ((path, text) in replacements) {
                current = path
                verify(path, originals.getValue(path))
                backup[path] = stage(path, temporary)
                ready[path] = stage(path, temporary, text)
            }
            for ((path, original) in originals) {
                current = path
                verify(path, original)
                if (path in replacements && (backup.getValue(path).snapshot.text != original.text ||
                        ready.getValue(path).snapshot.text != replacements.getValue(path))) {
                    throw PublicationConflict("Staged file differs from the plan")
                }
            }
            for ((path, staged) in ready) {
                current = path
                verifyInventory()
                val saved = backup.getValue(path)
                verify(saved.file, saved.snapshot)
                verify(staged.file, staged.snapshot)
                verify(path, originals.getValue(path))
                move(staged.file, path)
                written.add(path)
                temporary.remove(staged.file)
            }
        } catch (failure: Exception) {
            for (path in written.asReversed()) {
                val saved = backup.getValue(path)
                temporary.remove(saved.file)
                restore(path, saved, ready.getValue(path).snapshot, failure)
            }
            cleanTemporary(temporary, cleanup, failure)
            throw failure
        }
        // All installations committed. A failed backup deletion cannot undo this outcome.
        cleanTemporary(temporary, cleanup, null)
    }
}
