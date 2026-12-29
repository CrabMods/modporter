package com.modporter.rules.fabric262toneoforge262

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectCopy
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.Path

/** One private tree per invocation, including the solver and final validation. */
internal class FabricToNeo262Staging(
    private val sdk: FabricToNeo262SdkContext,
    private val checkpoint: (FabricToNeo262Publication.Step, Path) -> Unit = { _, _ -> },
    private val requireSdkPair: Boolean = false,
) {
    private class Session(val root: Path, val preview: Boolean) {
        val scratch: Path = Files.createTempDirectory("modporter-fabric262-")
        val project: Path = scratch.resolve("project")
        lateinit var publication: FabricToNeo262Publication
        var blocked = false
        var nextOrder = 10
        val changes = mutableListOf<Change>()
        val accepted = mutableListOf<String>()

        // ReportGenerator uses Path.toString() for both formats. Keep the underlying
        // relative path for Path operations and render '/' even on Windows.
        private fun relative(file: Path): Path {
            val path = project.relativize(file.normalize())
            require(!path.isAbsolute && !path.startsWith("..") && path.none {
                it.toString().any { c -> c.isISOControl() || c == '\\' || c == ':' }
            })
            if (path.toString().isEmpty()) return Path.of(".")
            return if (path.fileSystem.separator == "/") path else object : Path by path {
                override fun toString() = path.joinToString("/")
            }
        }

        fun stage(result: PassResult): PassResult {
            val diagnostic = result.copy(
                changes = emptyList(), acceptedMatches = emptyList(), hiddenRuleChanges = emptyMap(),
                errors = result.errors.map(::publicText), skipped = result.skipped.map(::publicText),
                notes = result.notes.map { ReportNote(publicText(it.section), publicText(it.text)) },
                refusals = result.refusals.map { it.copy(file = relative(it.file), reason = publicText(it.reason)) },
                fallbacks = result.fallbacks.map { it.copy(file = relative(it.file), reason = publicText(it.reason)) },
            )
            if (result.errorCount != 0 || result.skipped.isNotEmpty() || result.fallbacks.isNotEmpty()) {
                blocked = true
                changes.clear()
                accepted.clear()
            }
            if (!blocked) {
                changes.addAll(result.changes.map {
                    // Raw source and property values may contain arbitrary secrets.
                    it.copy(file = relative(it.file), description = publicText(it.description),
                        before = "(source omitted)", after = "(output omitted)")
                })
                accepted.addAll(result.acceptedMatches)
            }
            return diagnostic
        }
    }

    private val current = ThreadLocal<Session>()

    private fun close(): List<ReportNote> {
        val session = current.get() ?: return emptyList()
        current.remove()
        sdk.forget(session.project)
        return try {
            Files.walk(session.scratch).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
            emptyList()
        } catch (failure: Exception) {
            listOf(ReportNote("Cleanup", "Private tree cleanup failed (${failure.javaClass.simpleName})."))
        }
    }

    fun wrap(pass: Pass): Pass = object : Pass by pass, ProjectScopedPass {
        override val abortOnErrors = false
        override fun finishProject(projectDir: Path) { close() }
        override fun analyze(projectDir: Path) = runStaged(projectDir, preview = true)
        override fun apply(projectDir: Path) = runStaged(projectDir, preview = false)

        private fun runStaged(projectDir: Path, preview: Boolean): PassResult {
            val root = projectDir.toAbsolutePath().normalize()
            if (requireSdkPair && !sdk.hasTargetSdk()) {
                return PassResult(
                    name, emptyList(),
                    errors = listOf("fabric262-neoforge262 requires the route-bound unobfuscated SDK pair."),
                    notes = close(), registeredRuleIds = registeredRuleIds,
                )
            }
            try {
                if (pass is FabricToNeo262ApiPass) {
                    close()
                    val session = Session(root, preview)
                    current.set(session)
                    ProjectCopy.copy(root, session.project)
                    session.publication = FabricToNeo262Publication(root, session.project, checkpoint)
                }
                val session = current.get()
                if (session == null || session.root != root || session.preview != preview || session.nextOrder != order) {
                    return PassResult(name, emptyList(), errors = listOf("Expected all Fabric passes in order on one project."),
                        notes = close(), registeredRuleIds = registeredRuleIds)
                }
                val diagnostic = session.stage(pass.apply(session.project))
                session.nextOrder += 10
                if (pass !is FabricToNeo262ValidationPass) return diagnostic

                val outcome = if (session.blocked || preview) null else session.publication.publish()
                val notes = diagnostic.notes + outcome?.warnings.orEmpty().map { ReportNote("Cleanup", it) } + close()
                if (session.blocked || outcome?.error != null) {
                    return diagnostic.copy(errors = diagnostic.errors + listOfNotNull(outcome?.error), notes = notes)
                }
                // Pipeline eagerly snapshots every pass. Emit the batch exactly once at
                // the commit gate, keeping each edit and match's original rule ID.
                return diagnostic.copy(changes = session.changes.toList(),
                    acceptedMatches = session.accepted.toList(), notes = notes,
                    registeredRuleIds = registeredRuleIds + session.changes.map { it.ruleId } + session.accepted)
            } catch (failure: Exception) {
                return PassResult(name, emptyList(), errors = listOf("Staging failed (${failure.javaClass.simpleName})."),
                    notes = close(), registeredRuleIds = registeredRuleIds)
            }
        }
    }

    private companion object {
        private val unsafe = Regex(
            """(?i)\b[a-z]:[\\/]|\\|(?<![\w.-])(?:/|~/|\.\./)|[\r\n]|""" +
                """%(?:userprofile|appdata|localappdata|homepath)%|\$\{?(?:env:)?(?:home|userprofile)\b|""" +
                """(?:password|secret|token|credential|api[_-]?key)["']?\s*[:=]"""
        )

        fun publicText(text: String): String {
            if (!unsafe.containsMatchIn(text)) return text.take(320)
            val category = RefusalCategory.values().firstOrNull { text.startsWith("[$it]") }
            return (category?.let { "[$it] " } ?: "") + "Unsafe diagnostic omitted. Review the indicated rule and source location."
        }
    }
}
