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

/** Identity-only read after a native lookup; never assumes the block is an exact Block.class. */
internal class ForgeBlockHolderLookup(
    private val evidence: String, private val privateArguments: Boolean, private val states: Boolean
) : ProjectScopedPass {
    constructor(evidence: String) : this(evidence, false, false)
    constructor(evidence: String, privateArguments: Boolean) : this(evidence, privateArguments, false)
    companion object {
        const val property = "modporter.forge1182.committedBlockHolderEvidence"
        const val rule = "forge-typed-committed-block-holder-location"
        const val flowProperty = "modporter.forge1182.committedBlockArgumentsEvidence"
        const val flowRule = "forge-typed-registered-block-arguments"
        const val stateProperty = "modporter.forge1182.boundBlockStateEvidence"
        const val stateRule = "forge-typed-bound-block-state"
    }
    private val selectedRule = if (states) stateRule else if (privateArguments) flowRule else rule
    private val activeProperty = if (states) stateProperty else if (privateArguments) flowProperty else property
    override val name = if (states) "Bound block state graph" else if (privateArguments) "Closed block argument graph" else "Committed block holder identity"
    override val order = -5
    override val registeredRuleIds = setOf(selectedRule)
    internal val conflictingProfile get() = System.getProperties().stringPropertyNames().any {
        it.startsWith("modporter.forge1182.") && it != activeProperty
    }
    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, write: Boolean): PassResult {
        val root = project.resolve("src/main/java").toAbsolutePath().normalize()
        return try {
            require(!conflictingProfile) { "Overlapping experimental block proof" }
            if (Files.notExists(root, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
            val parts = evidence.split('\t')
            require(parts.size == 6) { "Expected three independent named compiler manifests" }
            fun admit(): Pair<List<Path>, NamedResourceClasspath.Pair> {
                val bridge = NamedResourceClasspath.admit(parts.drop(2).joinToString("\t"))
                val source = NamedResourceClasspath.admitOriginal(parts.take(2).joinToString("\t"), bridge)
                return source to bridge
            }
            val roles = admit()
            val graph = freezeNamedJavaGraph(root)
            fun inspect(cp: List<Path>) = HistoricJavaAttribution.compile(
                root, cp, graph, true, "Historical block source graph did not compile"
            ) { TypedBlockHolderLookup.inspect(it, privateArguments, states) }
            val plan = inspect(roles.first)
            require(plan == inspect(roles.second.old())) { "Distinct historical block member graphs" }
            // In this profile an unproved sibling can be a delayed or unbound path into the same sink.
            if (plan.reads().isEmpty() || (states && plan.holds().isNotEmpty())) return PassResult(name, emptyList(), refusals = plan.holds().map {
                RuleRefusal(selectedRule, root.resolve(it.file()), it.line(), it.reason())
            })
            val remaining = NamedJeiTargetBindings.verifyBlockHolders(roles.second.target(), plan)
            val proposed = plan.staged()
            val changes = plan.reads().groupBy { it.file() }.map { (path, sites) ->
                Change(root.resolve(path), sites.minOf { it.line() },
                    if (states) "Read identity-indexed block keys for checked blocks and bound state owners"
                    else if (privateArguments) "Read identity-indexed block keys for checked local or closed private arguments"
                    else "Read the adjacent registered block's holder key by identity",
                    plan.sources().getValue(path), proposed.getValue(path), Confidence.HIGH, selectedRule)
            }
            val skipped = plan.holds().map { it.file() + ":" + it.line() + ": " + it.reason() }.toMutableList()
            if (remaining != 0) skipped += "$remaining unchanged target errors outside selected block methods."
            val notes = listOf(ReportNote(name, "Only non-null active entries obtained after registry freeze. " +
                "Unbound values, replacement, concurrent changes, arbitrary producers and wider target behavior are not certified." +
                if (states) " Requires a closed invocation surface. State-derived values need an existing active holder guard."
                else if (privateArguments) " Requires source-closed calls, no external invocations or access changes." else ""))
            require(!conflictingProfile && roles == admit() && graph == freezeNamedJavaGraph(root)) {
                "Stale block graph, classpath or evidence profile"
            }
            if (!write) return PassResult(name, changes, skipped = skipped, notes = notes,
                acceptedMatches = plan.reads().map { selectedRule })
            val result = AtomicOldSourceWrites.commit(root, changes.map {
                AtomicOldSourceWrites.Pending(root.relativize(it.file), it.before, it.after)
            }, graph, true)
            val installed = result.installed().toSet()
            return PassResult(name, changes.filter { root.relativize(it.file) in installed },
                errors = result.failures(), skipped = skipped, notes = notes,
                acceptedMatches = plan.reads().filter { Path.of(it.file()) in installed }.map { selectedRule })
        } catch (e: Exception) {
            PassResult(name, emptyList(), refusals = listOf(RuleRefusal(selectedRule, root, 1,
                e.message?.takeIf { it.isNotBlank() } ?: "Block identity evidence not proved")))
        }
    }
}
