package com.modporter.rules.fabric1165to1171

import com.modporter.core.pipeline.ProjectFileTransaction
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
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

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
            plan.action()
            plan.next += 10
            if (order == 30 && apply) plan.publish(cleanup = session.cleanup)
            // A refused apply must not report any planned edits as applied.
            val reported = if (order == 30) plan.changes.toList() else emptyList()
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
    val relative = publicPath(root.relativize(file))
    if (relative == Path.of(".")) return relative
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
    private val transaction = ProjectFileTransaction(root)
    private val replacements = linkedMapOf<Path, String>()
    val files = inventory()

    private fun inventory(temporary: Set<Path> = emptySet()): List<String> {
        transaction.checkPath(root)
        val result = mutableListOf<String>()
        fun visit(dir: Path) {
            Files.newDirectoryStream(dir).use { children ->
                for (path in children) {
                    val rel = root.relativize(path).joinToString("/")
                    require(rel.none { it == '\\' || it == ':' || it.isISOControl() })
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
        return transaction.read(current)
    }

    fun edit(file: String, after: String, description: String) {
        val before = read(file)
        if (before == after) return
        require(replacements.putIfAbsent(current, after) == null) { "Competing edits to $file" }
        val line = before.commonPrefixWith(after).count { it == '\n' } + 1
        // Keep full input text (including unrelated properties) out of migration reports.
        changes += Change(reportFile(), line, description, "1.16.5", "1.17.1", Confidence.HIGH, rule)
    }

    fun publish(
        cleanup: (Path) -> Unit = { Files.deleteIfExists(it) },
        move: (Path, Path) -> Unit = { from, to -> Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING) },
    ) {
        check(apply && next == 40)
        transaction.publish(replacements, inventory = { temporary ->
            if (files != inventory(temporary)) throw PublicationConflict("Project inventory changed")
        }, current = { current = it }, install = move, cleanup = cleanup,
            recoveryFailed = { path, saved, problem, failure ->
                if (failure !== problem) failure.addSuppressed(problem)
                notes += ReportNote("Recovery required",
                    "Rollback incomplete for `${reportPath(root, path)}`. Check original at `${reportPath(root, saved)}`.")
            },
            cleanupFailed = { temp, problem, primary ->
                if (primary !== problem) primary?.addSuppressed(problem)
                val status = if (primary == null) "Migration committed" else "Migration failed"
                notes += ReportNote("Cleanup warnings", "$status. Check retained file `${reportPath(root, temp)}`.")
            })
    }
}
