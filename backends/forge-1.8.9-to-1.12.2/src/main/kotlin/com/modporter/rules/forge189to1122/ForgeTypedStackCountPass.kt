package com.modporter.rules.forge189to1122

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import com.modporter.dependencies.PinnedPortCandidate
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/** Separate explicit selectors share the same checked two-graph source transaction. */
internal class ForgeTypedStackCountPass(private val manifest: Path, private val pin: PinnedPortCandidate?,
                                        private val selector: String) : Pass {
    companion object {
        const val profile = "forge1122-typed-signed-stack-count-v1"
        const val version = "2.3.0"
        const val coordinate = "com.modporter:forge1122-legacy-runtime:$version"
        const val helper = ForgeNativeEventSlots.prefix + "LegacyStackCount"
        const val abi = "forge1122-native-stack-count/2"
    }

    private val guardedSnapshots = selector == ForgeTypedInventoryPresence.snapshots
    private val presence = guardedSnapshots || selector == ForgeTypedInventoryPresence.profile
    private val projection = selector == ForgeTypedInventoryProjection.plainProfile ||
        selector == ForgeTypedInventoryProjection.signedProfile
    private val inventorySetter = selector == ForgeTypedInventoryIngress.profile ||
        selector == ForgeTypedInventoryProjection.signedProfile

    init {
        require(projection || presence || inventorySetter || selector == profile) { "Unsupported stack profile" }
        require((pin == null) == (presence || selector == ForgeTypedInventoryProjection.plainProfile)) {
            "Only unsigned storage and slot presence run without the count runtime"
        }
    }

    override val name = when {
        guardedSnapshots -> "Forge guarded inventory snapshots"
        presence -> "Forge inventory slot presence comparisons"
        projection -> "Forge nullable inventory storage boundary"
        inventorySetter -> "Forge nullable inventory setter"
        else -> "Forge signed stack count reads"
    }
    override val order = Int.MIN_VALUE
    override val registeredRuleIds = setOf(selector)
    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(path: Path, write: Boolean): PassResult {
        val decisions = RuleExecution()
        val changes = mutableListOf<Change>()
        val notes = if (guardedSnapshots) listOf(ReportNote("Guarded inventory slot snapshots",
            "Only use with a producer whose absent slot is null or the canonical EMPTY reference. " +
                "An immediately guarded local sees legacy null; other stack identities are retained. " +
                "This does not port producers, item operations, or storage."))
        else if (presence) listOf(ReportNote("Inventory presence comparisons only",
            "Require a paired producer where legacy absence becomes the canonical EMPTY reference or null. " +
                "Other references, even zero-count ones, mean present. This does not port storage or splitting."))
        else if (projection) listOf(ReportNote("Nullable inventory storage boundary",
            (if (inventorySetter) "Install $coordinate on both sides; the AT widens field visibility globally. " else "") +
                "The singleton means legacy null, not a zero or invalid object. Local getters and paired removal " +
                "preserve virtual calls and identity; other callers, isEmpty, splitting and persistence are not adapted."))
        else if (inventorySetter) listOf(ReportNote("Nullable inventory ingress only",
            "Install $coordinate on both sides; the AT widens mutable field visibility globally. " +
                "Only canonical EMPTY enters the legacy array as null. Count updates use native setters, not the AT. " +
                "Inventory reads back to Minecraft, other stack operations and container integration are not adapted."))
        else listOf(ReportNote("Signed stack count deployment",
            "Compile and install the exact $coordinate on both sides. Its AT widens visibility of a mutable field " +
                "globally. This pass installs nothing. Supply the same receiver including null semantics; cached " +
                "emptiness, inventory ownership, splitting, and updates are not adapted."))
        fun result(errors: List<String> = emptyList()) = decisions.recordIn(
            PassResult(name, changes, errors = errors, notes = notes))
        return try {
            val root = path.toAbsolutePath().normalize()
            val external = manifest.toAbsolutePath().normalize()
            require(!external.startsWith(root) && Files.size(external) <= 16384) { "Expected an external count profile" }
            val spec = Forge189SourcePreimage.capture(external)
            val rows = spec.text.removeSuffix("\n").split('\n')
            val pair = Forge189PinnedSourceCohort.compilerPair(rows, selector)
            require((pair.first + pair.second + listOfNotNull(pin?.artifact, pin?.receipt)).none { it.startsWith(root) }) {
                "The count runtime, its proof and both SDKs must be external"
            }
            fun inputs() {
                val current = Forge189SourcePreimage.capture(external)
                require(current.key == spec.key && current.parentKey == spec.parentKey &&
                    current.bytes.contentEquals(spec.bytes)) { "Signed count manifest changed" }
                require(Forge189PinnedSourceCohort.compilerPair(rows, selector) == pair) { "Changed count compiler inputs" }
                if (pin != null) ForgeNativeEventSlots.verifyCount(pin)
            }
            fun inventory(): Pair<Map<Path, String>, Map<Path, String>> {
                val cohort = Forge189PinnedSourceCohort.inventory(root)
                Files.walk(root).use { files ->
                    require(files.noneMatch {
                        val n = it.fileName.toString()
                        n.endsWith(".class", true) || n.endsWith(".jar", true)
                    }) { "An embedded class or competing runtime is outside the count graph" }
                }
                return cohort
            }
            inputs()
            val (before, controls) = inventory()
            if (before.isEmpty()) return result()
            val snapshots = before.mapValues { (p, body) ->
                Forge189SourcePreimage.capture(p).also { require(it.text == body) { "Changed count source" } }
            }
            val plan = ForgeTypedStackCountPlanner.prepare(before, pair.first,
                pair.second + listOfNotNull(pin?.artifact), inventorySetter, projection, presence, guardedSnapshots)
            inputs()
            fun verify(expected: Map<Path, String>) {
                require(inventory() == (expected to controls)) { "Signed count source graph changed" }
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
                edit.lines.forEach { decisions.match(selector, edit.file, it).accept() }
                val message = if (guardedSnapshots) "Project slot absence at each direct guard or guarded initializer"
                    else if (presence) "Evaluate each inventory getter once at its original null test"
                    else if (projection) "Preserve inventory storage, null projection and dispatch"
                    else if (inventorySetter) "Preserve nullable inventory input and signed update order"
                    else "Read the raw signed ItemStack count exactly once"
                changes += Change(edit.file, edit.lines.first(), message,
                    before.getValue(edit.file), edit.text, Confidence.HIGH, selector)
            }
            result()
        } catch (e: ForgeTypedRegistryFieldPlanner.HeldField) {
            decisions.match(selector, e.file, e.line).refuse(requireNotNull(e.message))
            result()
        } catch (e: IOException) {
            result(listOf(e.message ?: "Could not read or publish count sources"))
        } catch (e: IllegalArgumentException) {
            result(listOf(e.message ?: "Incomplete signed count proof"))
        }
    }
}
