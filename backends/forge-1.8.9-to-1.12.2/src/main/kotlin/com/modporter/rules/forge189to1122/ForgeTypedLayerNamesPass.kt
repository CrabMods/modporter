package com.modporter.rules.forge189to1122

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/** Restore old SDK spellings before applying later migrations, never a substitute for them. */
internal class ForgeTypedLayerNamesPass(manifest: Path) : ForgeTypedPinnedSelectorPass(
    manifest, ForgeTypedLayerNamesPass.profile,
    "Forge legacy layer SDK spellings", "Restore the old mapped renderer member spelling only",
    ReportNote("Source namespace preparation only",
        "Restore the stable 22 spelling of the original renderer members. Keep every argument and evaluation. " +
            "The two-argument setLightmap call is still a 1.8.9 call: the 1.12.2 overload omits partial ticks. " +
            "No overload conversion, model port, target compilation or rendering equivalence is implied."),
    ForgeTypedLayerNames::prepare
) {
    companion object {
        const val profile = "forge1122-typed-legacy-layer-names-v1"
    }
}

/** Only commit a complete, revalidated cohort. */
internal abstract class ForgeTypedPinnedSelectorPass(
    private val manifest: Path,
    private val id: String,
    final override val name: String,
    private val summary: String,
    private val scope: ReportNote,
    private val prepare: (Map<Path, String>, List<Path>, List<Path>) -> List<ForgeTypedRegistryFieldPlanner.Prepared>
) : Pass {
    final override val order = Int.MIN_VALUE
    final override val registeredRuleIds = setOf(id)
    final override fun analyze(projectDir: Path) = run(projectDir, false)
    final override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(path: Path, write: Boolean): PassResult {
        val decisions = RuleExecution()
        val changes = mutableListOf<Change>()
        val notes = listOf(scope)
        fun result(errors: List<String> = emptyList()) = decisions.recordIn(
            PassResult(name, changes, errors = errors, notes = notes))
        return try {
            val root = path.toAbsolutePath().normalize()
            val external = manifest.toAbsolutePath().normalize()
            require(!external.startsWith(root) && Files.size(external) <= 16384) { "Expected an external client profile" }
            val spec = Forge189SourcePreimage.capture(external)
            val rows = spec.text.removeSuffix("\n").split('\n')
            val pair = Forge189PinnedSourceCohort.compilerPair(rows, id)
            require((pair.first + pair.second).none { it.startsWith(root) }) { "Both client SDKs must be external" }
            fun inputs() {
                val now = Forge189SourcePreimage.capture(external)
                require(now.key == spec.key && now.parentKey == spec.parentKey && now.bytes.contentEquals(spec.bytes)) {
                    "Client manifest changed"
                }
                require(Forge189PinnedSourceCohort.compilerPair(rows, id) == pair) { "Client compiler inputs changed" }
            }
            fun inventory(): Pair<Map<Path, String>, Map<Path, String>> {
                val graph = Forge189PinnedSourceCohort.inventory(root)
                Files.walk(root).use { files ->
                    require(files.noneMatch {
                        val n = it.fileName.toString()
                        n.endsWith(".class", true) || n.endsWith(".jar", true)
                    }) { "An embedded class or runtime is outside the client source graph" }
                }
                return graph
            }
            inputs()
            val (before, controls) = inventory()
            if (before.isEmpty()) return result()
            val snapshots = before.mapValues { (p, body) ->
                Forge189SourcePreimage.capture(p).also { require(it.text == body) { "Client source changed" } }
            }
            val plan = prepare(before, pair.first, pair.second)
            inputs()
            fun verify(expected: Map<Path, String>) {
                require(inventory() == (expected to controls)) { "Client source graph changed" }
            }
            verify(before)
            if (plan.isEmpty()) return result()
            if (write) {
                val edits = plan.associate { it.file to it.text }
                Forge189SourceBatch.publish(snapshots, edits) { expected ->
                    verify(expected)
                    if (expected == before || expected == before + edits) inputs()
                }
            }
            for (edit in plan) {
                edit.lines.forEach { decisions.match(id, edit.file, it).accept() }
                changes += Change(edit.file, edit.lines.first(), summary,
                    before.getValue(edit.file), edit.text, Confidence.HIGH, id)
            }
            result()
        } catch (e: ForgeTypedRegistryFieldPlanner.HeldField) {
            decisions.match(id, e.file, e.line).refuse(requireNotNull(e.message))
            result()
        } catch (e: IOException) {
            result(listOf(e.message ?: "Could not read or publish client sources"))
        } catch (e: IllegalArgumentException) {
            result(listOf(e.message ?: "Incomplete client compiler proof"))
        }
    }
}
