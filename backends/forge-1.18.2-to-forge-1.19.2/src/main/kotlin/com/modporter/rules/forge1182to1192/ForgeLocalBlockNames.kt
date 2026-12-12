package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Explicit opt-in; the legacy blocknames library must be linked by every participant. */
internal class ForgeLocalBlockNames(private val evidence: String) : ProjectScopedPass {
    companion object {
        const val property = "modporter.forge1182.localExplicitBlockNameEvidence"
        const val rule = "forge-typed-local-explicit-block-name"
    }
    override val name = "Method-local explicit block names"
    override val order = -5
    override val registeredRuleIds = setOf(rule)
    internal val conflictingProfile get() = System.getProperties().stringPropertyNames().any {
        it.startsWith("modporter.forge1182.") && it != property
    }
    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, write: Boolean): PassResult {
        val root = project.resolve("src/main/java").toAbsolutePath().normalize()
        return try {
            require(!conflictingProfile) { "Overlapping experimental local block profiles" }
            if (Files.notExists(root, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
            val parts = evidence.split('\t')
            require(parts.size == 8) { "Expected three independent named manifests and the blocknames runtime" }
            fun admit(): Triple<List<Path>, NamedResourceClasspath.Pair, Path> {
                val main = NamedResourceClasspath.admit(parts.subList(2,6).joinToString("\t"))
                val original = NamedResourceClasspath.admitOriginal(parts.take(2).joinToString("\t"), main)
                val runtime = TypedFreshBlockNames.runtime(parts[6], parts[7])
                return Triple(original, main, runtime)
            }
            val roles = admit()
            val graph = freezeNamedJavaGraph(root)
            fun inspect(cp: List<Path>) = HistoricJavaAttribution.compile(
                root, cp, graph, true, "Explicit block source graph did not compile"
            ) { TypedFreshBlockNames.inspect(it) }
            val plan = inspect(roles.first)
            require(plan == inspect(roles.second.old())) { "Different historical block overloads" }
            val proposed = plan.staged()
            val target = roles.second.target() + listOf(roles.third)
            require(HistoricJavaAttribution.compilePostimage(
                root, target, graph, proposed, "Explicit block postimage did not compile against target and shared runtime"
            ) { TypedFreshBlockNames.verify(it, plan) }) { "Unproved explicit block mappings" }
            val changes = plan.edits().groupBy { it.path() }.map { (path, steps) ->
                Change(root.resolve(path), steps.minOf { it.line() },
                    "Keep explicit naming on a fresh local block after registry freeze",
                    plan.sources().getValue(path), proposed.getValue(path).source(), Confidence.HIGH, rule)
            }
            val notes = listOf(ReportNote(name,
                "Requires the separate shared blocknames runtime and normal Forge lifecycle. " +
                    "Confined fresh stock blocks only. No registry writes, ambient names, loader hooks or client acceptance inferred."))
            require(!conflictingProfile && System.getProperty(property) == evidence &&
                roles == admit() && graph == freezeNamedJavaGraph(root)) { "Stale block graph, classpath, runtime or profile" }
            if (!write) return PassResult(name, changes, notes = notes, acceptedMatches = plan.edits().map { rule })
            val installed = AtomicOldSourceWrites.commit(root, changes.map {
                AtomicOldSourceWrites.Pending(root.relativize(it.file), it.before, it.after)
            }, graph, true)
            val completed = installed.installed().toSet()
            PassResult(name, changes.filter { root.relativize(it.file) in completed },
                errors = installed.failures(), notes = notes,
                acceptedMatches = plan.edits().filter { Path.of(it.path()) in completed }.map { rule })
        } catch (e: Exception) {
            PassResult(name, emptyList(), refusals = listOf(RuleRefusal(rule, root, 1,
                e.message?.takeIf { it.isNotBlank() } ?: "Local block name evidence not proved")))
        }
    }
}
