package com.modporter.rules.fabric2612toneoforge2612

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.StagedProjectPass
import com.modporter.routes.MigrationContext
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/** Keep diagnostics visible during staging. Only a committed session supplies applied outcomes. */
internal class FabricToNeo2612Staging(
    private val sdk: FabricToNeo2612SdkContext,
    private val beforeOperation: (Path, Boolean) -> Unit = { _, _ -> },
) {
    private class Session(val root: Path) {
        val scratch: Path = Files.createTempDirectory("modporter-fabric2612-")
        val project: Path = scratch.resolve("project")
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
            removePrivateTree(session.scratch)
        } catch (failure: IOException) {
            // Publication is already resolved. A scratch cleanup issue must not change its outcome.
            System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "Private project cleanup pending")
        }
    }

    fun wrap(pass: Pass): Pass = object : Pass by pass, StagedProjectPass {
        override val registeredRuleIds = pass.registeredRuleIds
        override val abortOnErrors = false
        override fun finishProject(projectDir: Path) = close()
        override fun committedResult() = current.get()?.takeIf { it.committed }?.pending?.get(order)

        // Never inspect untrusted metadata during dispatch. The registered route must diagnose it.
        override fun isApplicable(projectDir: Path) = true
        override fun isApplicable(projectDir: Path, context: MigrationContext) =
            context.source.platform == "fabric@26.1.2" && context.target.platform == "neoforge@26.1.2"

        private fun error(reason: String) = PassResult(name, emptyList(), errors = listOf(reason),
            registeredRuleIds = registeredRuleIds)

        override fun analyze(projectDir: Path): PassResult {
            val root = projectDir.toAbsolutePath().normalize()
            return try {
                pass.analyze(root).portable(root)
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
                    session.publication = FabricToNeo2612Publication(root, session.project, beforeOperation)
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
                pass.apply(session.project).portable(session.project)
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
                if (session.publication.cleanupPending) {
                    session.pending[order] = result.copy(notes = result.notes +
                        ReportNote("Publication", "Committed. Private backup cleanup pending."))
                }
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
        val HOST_PATH = Regex("""(?i)(?:file:/+|(?<!\w)[a-z]:[\\/]+|\\\\|(?<![\w./:])/+(?=[\w.-]+/))[^\s"'<>]*""")
    }
}
