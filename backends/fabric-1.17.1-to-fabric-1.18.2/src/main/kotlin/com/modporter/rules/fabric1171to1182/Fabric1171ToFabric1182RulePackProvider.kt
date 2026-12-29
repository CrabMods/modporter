package com.modporter.rules.fabric1171to1182

import com.modporter.report.publicPath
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
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

class Fabric1171ToFabric1182RulePackProvider : RulePackProvider {
    override val id = "fabric1171-fabric1182"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.route.id == "fabric-1.17.1-to-fabric-1.18.2")
        return passes { Fabric1171Sdk.load(requireNotNull(options.sdkPair) { "Missing paired Yarn SDK lock" }) }
    }

    internal fun passes(
        publish: (EditPlan) -> List<ReportNote> = { it.publish() },
        load: () -> Fabric1171Sdk,
    ): List<Pass> {
        val transaction = Transaction(publish)
        return listOf(
            Stage(transaction, 1, "loom") { plan ->
                plan.sdk = load()
                Fabric1171Gradle.plan(plan)
            },
            Stage(transaction, 2, "resources", Fabric1171Resources::plan),
            Stage(transaction, 3, "yarn") { plan ->
                val sources = plan.sources.associateWith { plan.read(it) }
                val migrated = TypedMigration.migrate(sources, plan.sdk.source, plan.sdk.target)
                migrated.forEach { (path, text) -> plan.replace(path, text) }
            },
        )
    }
}

private class Transaction(val publish: (EditPlan) -> List<ReportNote>) {
    var active: EditPlan? = null
}

private class Stage(
    private val transaction: Transaction,
    override val order: Int,
    suffix: String,
    private val collect: (EditPlan) -> Unit,
) : ProjectScopedPass {
    override val name = "fabric1171.$suffix"
    override val registeredRuleIds = setOf(name)
    override val migratesBuildRoot = true

    override fun analyze(projectDir: Path) = runStage(projectDir, true)
    override fun apply(projectDir: Path) = runStage(projectDir, false)
    override fun finishProject(projectDir: Path) { transaction.active = null }

    private fun runStage(dir: Path, preview: Boolean): PassResult {
        val root = dir.toAbsolutePath().normalize()
        try {
            if (order == 1) transaction.active = EditPlan(root, preview)
            val plan = transaction.active
            require(plan != null && plan.root == root && plan.preview == preview && plan.next == order) {
                "Incomplete or interleaved Fabric migration"
            }
            plan.rule = name
            plan.current = root
            collect(plan)
            plan.next++
            // A rejected project reports no applied changes, including earlier proposals.
            if (order < 3) return PassResult(name, emptyList())
            val notes = if (preview) emptyList() else transaction.publish(plan)
            transaction.active = null
            // A paired attribution proof is an observed match even when all names are stable.
            return PassResult(name, plan.changes, notes = notes, acceptedMatches = listOf(name),
                registeredRuleIds = plan.changes.map { it.ruleId }.toSet() + name)
        } catch (e: Exception) {
            val plan = transaction.active
            transaction.active = null
            val source = e as? TypedMigration.Rejection
            val file = reportFile(root, source?.file ?: plan?.current ?: root)
            val issues = e.suppressed.filterIsInstance<PublicationIssue>()
            val recovery = if (issues.any { it.rollback }) " Rollback incomplete. See recovery notes." else ""
            return PassResult(name, emptyList(), notes = issues.map { it.note }, refusals = listOf(
                RuleRefusal(name, file, source?.line ?: 1, publicReason(e) + recovery)
            ))
        }
    }
}

// Never forward exception text, compiler source excerpts, SDK locations or property values.
private fun publicReason(e: Exception): String {
    val reason = e.message.orEmpty()
    return when {
        e is java.io.IOException -> "Project or SDK I/O failed"
        reason.startsWith("Duplicate property ") -> "Duplicate property"
        reason == "Unsupported build input: gradle/libs.versions.toml" -> reason
        reason.startsWith("Missing Yarn binding:") -> "Missing Yarn binding"
        reason.startsWith("Ambiguous Yarn binding:") -> "Ambiguous Yarn binding"
        reason in setOf("Expected resource pack format 7", "Target changed an owner, overload, evaluation or binding",
            "Fixed vertical bound", "Unresolved vertical bound", "Java 16 attribution failed", "Java 17 attribution failed",
            "Project inventory changed", "Input changed during analysis", "Missing paired Yarn SDK lock",
            "Cannot prove installed file identity", "Unsafe project entry", "Unsafe project input", "Staged output changed",
            "Unsupported repository definition", "Unproved Java 16 target", "Incomplete Fabric Loom coordinates",
            "Unsupported property syntax", "Unverified Minecraft source range", "Unverified Java source range",
            "Custom Mixin selectors require manual review", "Missing leading plugins block") -> reason
        else -> "Cannot prove migration preconditions"
    }
}

// The shared reporters call Path.toString(), including on Windows.
private class SlashPath(private val path: Path) : Path by path {
    override fun toString() = path.joinToString("/")
}

private fun reportFile(root: Path, file: Path): Path {
    if (!file.startsWith(root) || file == root || file.normalize() != file) return Path.of(".")
    val relative = publicPath(root.relativize(file))
    if (relative.any { part -> part.toString().any { it in "\\:`" || it.isISOControl() } }) return Path.of(".")
    return if (relative.fileSystem.separator == "/") relative else SlashPath(relative)
}

private class PublicationIssue(val note: ReportNote, val rollback: Boolean, cause: Exception) :
    Exception(note.text, cause)

/** Every inspected input is snapshotted. No file is opened for writing during planning. */
internal class EditPlan(val root: Path, val preview: Boolean) {
    lateinit var sdk: Fabric1171Sdk
    lateinit var sources: List<Path>
    var declaresApi = false
    lateinit var rule: String
    var current: Path = root
    var next = 1
    init {
        require(root.isAbsolute && root.normalize() == root && root.toRealPath() == root &&
            Files.isDirectory(root, NOFOLLOW_LINKS)) { "Unsafe project input" }
    }
    private val initialInventory = inventory(emptySet())
    private val originals = linkedMapOf<Path, Snapshot>()
    private val replacements = linkedMapOf<Path, String>()
    val changes = mutableListOf<Change>()

    // Some providers omit fileKey. A stamp detects inventory drift; only an isSameFile
    // comparison with a retained link can authorize rollback of an installed file.
    private data class Stamp(val key: Any?, val created: FileTime?, val modified: FileTime?, val size: Long?)
    private fun stamp(path: Path): Stamp {
        val a = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        require(!a.isSymbolicLink && path.toRealPath() == path && (a.isRegularFile || a.isDirectory)) { "Unsafe project entry" }
        return if (a.isDirectory) Stamp(a.fileKey(), null, null, null)
        else Stamp(a.fileKey(), a.creationTime(), a.lastModifiedTime(), a.size())
    }

    private fun inventory(temporary: Set<Path>) = Files.walk(root).use { paths ->
        paths.filter { it !in temporary }.toList().associateWith(::stamp)
    }

    private data class Snapshot(val stamp: Stamp, val text: String)

    private fun snapshot(path: Path): Snapshot {
        require(path.startsWith(root) && path.normalize() == path && path.toRealPath() == path &&
            Files.isRegularFile(path, NOFOLLOW_LINKS)) { "Unsafe project input" }
        val before = stamp(path)
        val text = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readBytes().decodeToString(throwOnInvalidSequence = true) }
        require(before == stamp(path)) { "Input changed during analysis" }
        return Snapshot(before, text)
    }

    fun read(path: Path): String {
        current = path
        return originals.getOrPut(path) { snapshot(path) }.text
    }

    fun replace(path: Path, text: String) {
        val old = read(path)
        if (old == text) return
        require(replacements.putIfAbsent(path, text) == null) { "Conflicting plans for $path" }
        val offset = old.commonPrefixWith(text).length
        val suffix = old.commonSuffixWith(text).length.coerceAtMost(minOf(old.length, text.length) - offset)
        val line = old.take(offset).count { it == '\n' } + 1
        changes += Change(reportFile(root, path), line, "Retarget for Fabric 1.18.2",
            "Original span (${old.length - offset - suffix} characters)",
            "Migrated span (${text.length - offset - suffix} characters)", Confidence.HIGH, rule)
    }

    /** Recheck membership, identities and all inspected bytes before and after the ordered installs. */
    fun publish(
        remove: (Path) -> Unit = { Files.deleteIfExists(it) },
        move: (Path, Path) -> Unit = { src, dst -> Files.move(src, dst, ATOMIC_MOVE, REPLACE_EXISTING) },
    ): List<ReportNote> {
        require(!preview)
        val staged = linkedMapOf<Path, Path>()
        val backups = linkedMapOf<Path, Path>()
        val anchors = linkedMapOf<Path, Path>()
        val journal = linkedMapOf<Path, Snapshot>()
        // A reserved name alone never authorizes deletion. A copy can replace
        // the reservation's inode, and a failed mover can leave a new occupant.
        val temporary = linkedMapOf<Path, Snapshot?>()
        val witnesses = linkedMapOf<Path, Path>()
        val warnings = mutableListOf<ReportNote>()
        var primary: Exception? = null
        fun temp(path: Path) = Files.createTempFile(path.parent, ".modporter-", ".tmp").also {
            temporary[it] = null
            temporary[it] = snapshot(it)
        }
        fun stageCopy(path: Path): Path {
            val stage = temp(path)
            Files.copy(path, stage, REPLACE_EXISTING, COPY_ATTRIBUTES, NOFOLLOW_LINKS)
            val copy = snapshot(stage)
            require(copy.text == originals.getValue(path).text) { "Input changed during analysis" }
            temporary[stage] = copy
            return stage
        }
        fun anchor(file: Path): Path {
            val link = Files.createLink(file.resolveSibling("${file.fileName}.identity"), file)
            temporary[link] = temporary.getValue(file)
            witnesses[link] = file
            return link
        }
        fun displace(path: Path, installed: Snapshot, link: Path): Path {
            val target = temp(path)
            temporary[target] = installed
            witnesses[link] = target
            return Files.move(path, target, ATOMIC_MOVE, REPLACE_EXISTING)
        }
        fun compare(path: Path, expected: Snapshot) {
            current = path
            require(snapshot(path) == expected) { "Input changed during analysis" }
        }
        fun validateInventory(includeContents: Boolean) {
            current = root
            require(inventory(temporary.keys) == initialInventory + journal.mapValues { it.value.stamp }) {
                "Project inventory changed"
            }
            if (includeContents) for ((path, old) in originals) {
                compare(path, journal[path] ?: old)
                if (path in journal) require(Files.isSameFile(path, anchors.getValue(path))) {
                    "Cannot prove installed file identity"
                }
            }
        }
        fun retain(path: Path, backup: Path, problem: Exception, failure: Exception) {
            temporary.remove(backup)
            val note = ReportNote("Recovery", "Inspect ${reportFile(root, path)} before restoring from " +
                reportFile(root, backup))
            failure.addSuppressed(PublicationIssue(note, true, problem))
        }
        fun rollback(path: Path, installed: Snapshot, failure: Exception) {
            val backup = backups.getValue(path)
            val old = originals.getValue(path)
            try {
                val live = snapshot(path)
                if (live == old) return // A move failed before changing the destination.
                val anchor = anchors.getValue(path)
                require(live == installed && Files.isSameFile(path, anchor)) { "Destination changed after install" }
                require(snapshot(backup) == temporary.getValue(backup)) { "Recovery copy changed" }
                // A writer can arrive between the check and the rename. Inspect the displaced
                // inode, then link into an absent name only. Never REPLACE an author's new file.
                val displaced = displace(path, installed, anchor)
                try {
                    require(snapshot(displaced) == installed && Files.isSameFile(displaced, anchor)) {
                        "Destination changed during rollback"
                    }
                    Files.createLink(path, backup)
                } catch (restore: Exception) {
                    try {
                        Files.createLink(path, displaced)
                    } catch (conflict: Exception) {
                        retain(path, displaced, conflict, failure)
                    }
                    throw restore
                }
            } catch (restore: Exception) {
                retain(path, backup, restore, failure)
            }
        }
        try {
            validateInventory(includeContents = true)
            for ((path, text) in replacements) {
                current = path
                val backup = stageCopy(path)
                backups[path] = backup
                if (temporary.getValue(backup)?.stamp?.key == null) anchor(backup)
                val stage = stageCopy(path)
                staged[path] = Files.writeString(stage, text, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING, NOFOLLOW_LINKS)
                val written = snapshot(stage)
                require(written.text == text && written.stamp.key == temporary.getValue(stage)?.stamp?.key) {
                    "Staged output changed"
                }
                temporary[stage] = written
                // Prove hard-link support before any install, and keep the inode alive until cleanup.
                anchors[path] = anchor(stage)
            }
            for ((path, file) in staged) {
                validateInventory(includeContents = journal.isEmpty())
                current = path
                val replacement = snapshot(file)
                require(replacement == temporary.getValue(file) && Files.isSameFile(file, anchors.getValue(path))) {
                    "Staged output changed"
                }
                compare(path, originals.getValue(path))
                // Journal before calling the mover: it may throw after completing the rename.
                journal[path] = replacement
                move(file, path)
                witnesses[anchors.getValue(path)] = path
                temporary.remove(file)
            }
            validateInventory(includeContents = true)
        } catch (failure: Exception) {
            primary = failure
            for ((path, installed) in journal.entries.toList().asReversed()) rollback(path, installed, failure)
            throw failure
        } finally {
            fun cleanup(file: Path, witness: Path? = null) {
                var removing = file
                try {
                    if (Files.notExists(file, NOFOLLOW_LINKS) && witness == null) return
                    val expected = requireNotNull(temporary.getValue(file))
                    require(snapshot(file) == expected) { "Temporary file changed" }
                    if (witness != null) {
                        // Keyless providers need both names alive for the identity check.
                        require(snapshot(witness) == expected && Files.isSameFile(file, witness)) {
                            "Cannot prove temporary file identity"
                        }
                    } else require(expected.stamp.key != null) { "Cannot prove temporary file identity" }
                    remove(file)
                    if (witness != null && witness in temporary) {
                        removing = witness
                        require(snapshot(witness) == expected) { "Temporary file changed" }
                        remove(witness)
                    }
                } catch (cleanup: Exception) {
                    val note = ReportNote("Cleanup warnings", "Could not remove ${reportFile(root, removing)}")
                    val failure = primary
                    if (failure == null) warnings.add(note)
                    else failure.addSuppressed(PublicationIssue(note, false, cleanup))
                }
            }
            val pairs = witnesses.filterKeys { temporary[it]?.stamp?.key == null }
            val paired = pairs.values.toSet()
            for (file in temporary.keys) if (file !in paired) cleanup(file, pairs[file])
        }
        return warnings
    }
}
