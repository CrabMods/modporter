package com.modporter.rules.fabric1171to1182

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
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

class Fabric1171ToFabric1182RulePackProvider : RulePackProvider {
    override val id = "fabric1171-fabric1182"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.route.id == "fabric-1.17.1-to-fabric-1.18.2")
        return passes { Fabric1171Sdk.load(requireNotNull(options.sdkPair) { "Missing paired Yarn SDK lock" }) }
    }

    internal fun passes(load: () -> Fabric1171Sdk): List<Pass> {
        val transaction = Transaction()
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

private class Transaction {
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
        if (order == 1) transaction.active = EditPlan(root, preview)
        val plan = transaction.active
        try {
            require(plan != null && plan.root == root && plan.preview == preview && plan.next == order) {
                "Incomplete or interleaved Fabric migration"
            }
            plan.rule = name
            plan.current = root
            collect(plan)
            plan.next++
            // A rejected project reports no applied changes, including earlier proposals.
            if (order < 3) return PassResult(name, emptyList())
            if (!preview) plan.publish()
            transaction.active = null
            return PassResult(name, plan.changes, registeredRuleIds = plan.changes.map { it.ruleId }.toSet())
        } catch (e: Exception) {
            transaction.active = null
            val reason = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            return PassResult(name, emptyList(), refusals = listOf(
                RuleRefusal(name, plan?.current ?: root, 1, reason)
            ))
        }
    }
}

/** Every inspected input is snapshotted. No file is opened for writing during planning. */
internal class EditPlan(val root: Path, val preview: Boolean) {
    lateinit var sdk: Fabric1171Sdk
    lateinit var sources: List<Path>
    var declaresApi = false
    lateinit var rule: String
    var current: Path = root
    var next = 1
    private val originals = linkedMapOf<Path, String>()
    private val replacements = linkedMapOf<Path, String>()
    val changes = mutableListOf<Change>()

    private fun verified(path: Path): Path {
        require(path.startsWith(root) && path.normalize() == path && path.toRealPath() == path &&
            Files.isRegularFile(path, NOFOLLOW_LINKS)) { "Unsafe project input $path" }
        return path
    }

    fun read(path: Path): String {
        current = path
        return originals.getOrPut(path) { Files.readString(verified(path)) }
    }

    fun replace(path: Path, text: String) {
        val old = read(path)
        if (old == text) return
        require(replacements.putIfAbsent(path, text) == null) { "Conflicting plans for $path" }
        val offset = old.commonPrefixWith(text).length
        val line = old.take(offset).count { it == '\n' } + 1
        fun excerpt(s: String) = s.drop(offset).substringBefore('\n').take(120)
        changes += Change(root.relativize(path), line, "Retarget ${path.fileName} for Fabric 1.18.2",
            excerpt(old), excerpt(text), Confidence.HIGH, rule)
    }

    /** Refusals precede publication. Each replacement is atomic. Restore prior files on I/O failure. */
    fun publish(move: (Path, Path) -> Unit = { src, dst -> Files.move(src, dst, ATOMIC_MOVE, REPLACE_EXISTING) }) {
        require(!preview)
        val staged = linkedMapOf<Path, Path>()
        val backups = linkedMapOf<Path, Path>()
        val installed = mutableListOf<Path>()
        val temporary = mutableSetOf<Path>()
        fun copy(path: Path): Path {
            val tmp = Files.createTempFile(path.parent, ".modporter-", ".tmp")
            temporary.add(tmp)
            return Files.copy(path, tmp, REPLACE_EXISTING, COPY_ATTRIBUTES)
        }
        try {
            for ((path, old) in originals) {
                current = path
                require(Files.readString(verified(path)) == old) { "Input changed during analysis: $path" }
            }
            for ((path, text) in replacements) {
                current = path
                backups[path] = copy(path)
                staged[path] = Files.writeString(copy(path), text)
            }
            for ((path, file) in staged) {
                current = path
                move(file, path)
                installed.add(path)
            }
        } catch (failure: Exception) {
            for (path in installed.asReversed()) {
                val backup = backups.getValue(path)
                try {
                    Files.move(backup, path, ATOMIC_MOVE, REPLACE_EXISTING)
                } catch (restore: Exception) {
                    temporary.remove(backup)
                    failure.addSuppressed(IllegalStateException("Restore $path from $backup", restore))
                }
            }
            if (failure.suppressed.isNotEmpty()) {
                error("Publication failed and rollback is incomplete: " +
                    failure.suppressed.joinToString { it.message.orEmpty() })
            }
            throw failure
        } finally {
            temporary.forEach { Files.deleteIfExists(it) }
        }
    }
}
