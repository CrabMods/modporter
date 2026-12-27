package com.modporter.rules.fabric1165to1171

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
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

    internal fun passes(load: () -> Fabric1165Sdk): List<Pass> {
        val session = Session(load)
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

private class Session(val load: () -> Fabric1165Sdk) {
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
            if (order == 30 && apply) plan.publish()
            // A refused apply must not report any planned edits as applied.
            val reported = when {
                !apply -> plan.changes.drop(offset)
                order == 30 -> plan.changes.toList()
                else -> emptyList()
            }
            return PassResult(name, reported, registeredRuleIds = registeredRuleIds)
        } catch (failure: Exception) {
            val path = session.plan?.current ?: root
            session.plan = null
            val reason = failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.name
            return PassResult(name, emptyList(), refusals = listOf(RuleRefusal(rule, path, 1, reason)),
                registeredRuleIds = registeredRuleIds)
        }
    }
}

/** No file is staged on disk until every planner and both compiler analyses accept. */
internal class Fabric1165Plan(val root: Path, val apply: Boolean, val sdk: Fabric1165Sdk) {
    var next = 10
    var rule = ""
    var current: Path = root
    val changes = mutableListOf<Change>()
    private val originals = linkedMapOf<Path, String>()
    private val replacements = linkedMapOf<Path, String>()
    val files = inventory()

    private fun inventory(): List<String> {
        require(root.toRealPath() == root.toAbsolutePath().normalize()) { "Indirect project root" }
        val result = mutableListOf<String>()
        fun visit(dir: Path) {
            Files.newDirectoryStream(dir).use { children ->
                for (path in children) {
                    val rel = root.relativize(path).joinToString("/")
                    if (rel in setOf(".git", ".gradle", "build", "out", "run")) continue
                    require(!Files.isSymbolicLink(path) && path.toRealPath() == path.toAbsolutePath().normalize()) {
                        "Indirect project path: $rel"
                    }
                    if (Files.isDirectory(path)) visit(path)
                    else {
                        require(Files.isRegularFile(path)) { "Unsupported project file: $rel" }
                        result += rel
                    }
                }
            }
        }
        visit(root)
        return result.sorted()
    }

    fun read(file: String): String {
        current = root.resolve(file)
        require(file in files) { "Missing $file" }
        return originals.getOrPut(current) { Files.readString(current) }
    }

    fun edit(file: String, after: String, description: String) {
        val before = read(file)
        if (before == after) return
        require(replacements.putIfAbsent(current, after) == null) { "Competing edits to $file" }
        val line = before.commonPrefixWith(after).count { it == '\n' } + 1
        // Keep full input text (including unrelated properties) out of migration reports.
        changes += Change(current, line, description, "1.16.5", "1.17.1", Confidence.HIGH, rule)
    }

    fun publish(move: (Path, Path) -> Unit = { from, to -> Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING) }) {
        check(apply && next == 40 && files == inventory()) { "Incomplete or changed project" }
        val ready = linkedMapOf<Path, Path>()
        val backup = linkedMapOf<Path, Path>()
        val written = mutableListOf<Path>()
        val temporary = mutableListOf<Path>()
        fun copy(path: Path): Path {
            val temp = Files.createTempFile(path.parent, ".modporter-", ".tmp")
            temporary.add(temp)
            return Files.copy(path, temp, REPLACE_EXISTING, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES)
        }
        try {
            for ((path, text) in replacements) {
                backup[path] = copy(path)
                ready[path] = Files.writeString(copy(path), text)
            }
            for ((path, text) in originals) {
                current = path
                check(Files.readString(path) == text) { "Input changed during planning: $path" }
            }
            for ((path, temp) in ready) {
                current = path
                move(temp, path)
                written.add(path)
            }
        } catch (failure: Exception) {
            val retained = mutableListOf<Path>()
            for (path in written.asReversed()) {
                val saved = backup.getValue(path)
                try {
                    Files.move(saved, path, ATOMIC_MOVE, REPLACE_EXISTING)
                } catch (rollback: Exception) {
                    temporary.remove(saved)
                    retained.add(saved)
                    failure.addSuppressed(rollback)
                }
            }
            if (retained.isNotEmpty()) throw IllegalStateException("Rollback incomplete. Originals retained at $retained", failure)
            throw failure
        } finally {
            temporary.forEach { Files.deleteIfExists(it) }
        }
    }
}
