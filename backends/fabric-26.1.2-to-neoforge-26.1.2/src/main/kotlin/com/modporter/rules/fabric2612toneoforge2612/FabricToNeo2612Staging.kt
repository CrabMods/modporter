package com.modporter.rules.fabric2612toneoforge2612

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import com.modporter.routes.MigrationContext
import java.nio.file.Path

/** Keep diagnostics visible during staging. Only a committed session supplies applied outcomes. */
internal class FabricToNeo2612Staging(
    private val sdk: FabricToNeo2612SdkContext,
    private val beforeOperation: (Path, Boolean) -> Unit = { _, _ -> },
) {
    private class Session(val root: Path) {
        val scratch = FabricPrivateTree.create(root.parent, ".modporter-fabric2612-")
        val project: Path = scratch.base.resolve("project")
        lateinit var publication: FabricToNeo2612Publication
        val pending = mutableMapOf<Int, PassResult>()
        var blocked = false
        var committed = false
        var nextOrder = 10
    }

    private val current = ThreadLocal<Session>()

    private fun close() {
        val session = current.get() ?: return
        current.remove()
        sdk.forget(session.project)
        try {
            session.scratch.retire()
        } catch (failure: Exception) {
            // Publication is already resolved. A scratch cleanup issue must not change its outcome.
            System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "Private project cleanup pending")
        }
    }

    fun wrap(pass: Pass): Pass = object : Pass by pass, ProjectScopedPass {
        override val registeredRuleIds = pass.registeredRuleIds.toSet().also { ids ->
            require(ids.isNotEmpty() && ids.all { RULE_ID.matches(it) }) {
                "Missing or malformed Fabric rule registration for ${pass.name}"
            }
        }

        private fun checked(result: PassResult): PassResult {
            if (result.registeredRuleIds != registeredRuleIds || result.ruleOutcomes().any { !it.registered }) {
                return error("Unregistered Fabric rule outcome for ${pass.name}")
            }
            return result
        }

        override val abortOnErrors = false
        override fun finishProject(projectDir: Path) = close()

        // Never inspect untrusted metadata during dispatch. The registered route must diagnose it.
        override fun isApplicable(projectDir: Path) = true
        override fun isApplicable(projectDir: Path, context: MigrationContext) =
            context.source.platform == "fabric@26.1.2" && context.target.platform == "neoforge@26.1.2"

        private fun error(reason: String) = PassResult(name, emptyList(), errors = listOf(reason),
            registeredRuleIds = registeredRuleIds)

        override fun analyze(projectDir: Path): PassResult {
            val root = projectDir.toAbsolutePath().normalize()
            return try {
                checked(pass.analyze(root)).portable(root)
            } catch (failure: Exception) {
                error("Cannot analyze project inputs (${failure.javaClass.simpleName}).")
            }
        }

        override fun apply(projectDir: Path): PassResult {
            val root = projectDir.toAbsolutePath().normalize()
            if (pass is FabricToNeo2612ApiPass) {
                close()
                try {
                    val session = Session(root)
                    current.set(session)
                    session.publication = FabricToNeo2612Publication(root, session.scratch, beforeOperation = beforeOperation)
                } catch (failure: Exception) {
                    close()
                    return error("Cannot snapshot stable project inputs (${failure.javaClass.simpleName}).")
                }
            }
            val session = current.get()
            if (session == null || session.root != root || session.nextOrder != order) {
                close()
                return error("Expected all Fabric passes in order on one project.")
            }
            val result = try {
                session.scratch.verifyInventory()
                sdk.withScratch(session.scratch) {
                    checked(pass.apply(session.project)).portable(session.project)
                }.also { session.scratch.verifyInventory() }
            } catch (failure: Exception) {
                error("Cannot process project inputs (${failure.javaClass.simpleName}).")
            }
            session.nextOrder += 10
            if (result.errorCount != 0 || result.skipped.isNotEmpty() || result.fallbacks.isNotEmpty()) {
                session.blocked = true
                session.pending.clear()
            }
            if (!session.blocked) session.pending[order] = result
            if (pass is FabricToNeo2612ValidationPass && !session.blocked) {
                try {
                    session.publication.publish()
                } catch (failure: Exception) {
                    session.pending.clear()
                    val detail = if (session.publication.recoveryRequired)
                        "Recovery conflict. Original entries retained in the sibling publication journal."
                    else "Project changed or write failed. Completed operations rolled back."
                    return error("Publication failed (${failure.javaClass.simpleName}). $detail")
                }
                session.committed = true
                val ordered = session.pending.entries.sortedBy { it.key }.map { it.value }
                val hidden = linkedMapOf<String, Int>()
                for (staged in ordered) {
                    for ((ruleId, count) in staged.hiddenRuleChanges) {
                        hidden[ruleId] = (hidden[ruleId] ?: 0) + count
                    }
                }
                val cleanupNotes = if (session.publication.cleanupPending) {
                    listOf(ReportNote("Publication", "Committed. Private backup cleanup pending."))
                } else emptyList()
                return result.copy(
                    changes = ordered.flatMap { it.changes },
                    acceptedMatches = ordered.flatMap { it.acceptedMatches },
                    hiddenRuleChanges = hidden,
                    notes = ordered.flatMap { it.notes } + cleanupNotes,
                    registeredRuleIds = ordered.fold(registeredRuleIds) { acc, staged -> acc + staged.registeredRuleIds },
                )
            }
            return result.copy(changes = emptyList(), acceptedMatches = emptyList(), hiddenRuleChanges = emptyMap())
        }
    }

    private fun PassResult.portable(base: Path): PassResult {
        fun relative(path: Path): Path {
            val resolved = base.resolve(path).normalize()
            check(resolved.startsWith(base))
            return base.relativize(resolved).ifEmptyPath()
        }
        fun clean(value: String): String {
            val local = value.replace(base.toString(), ".").replace(base.toString().replace('\\', '/'), ".")
            return HOST_PATH.replace(local, "[host path]")
        }
        return copy(
            changes = changes.map { it.copy(file = relative(it.file), description = clean(it.description),
                before = clean(it.before), after = clean(it.after)) },
            refusals = refusals.map { it.copy(file = relative(it.file), reason = clean(it.reason)) },
            fallbacks = fallbacks.map { it.copy(file = relative(it.file), reason = clean(it.reason)) },
            errors = errors.map(::clean), skipped = skipped.map(::clean),
            notes = notes.map { it.copy(text = clean(it.text)) },
        )
    }

    private fun Path.ifEmptyPath() = if (toString().isEmpty()) Path.of(".") else this

    private companion object {
        val RULE_ID = Regex("""fabric2612-neo2612\.[a-z0-9-]+\.[a-z0-9-]+""")
        val HOST_PATH = Regex("""(?i)(?:file:/+|(?<!\w)[a-z]:[\\/]+|\\\\|(?<![\w./:])/+(?=[\w.-]+/))[^\s"'<>]*""")
    }
}
