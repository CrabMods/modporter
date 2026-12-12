package com.modporter.rules.forge189to1122

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.PosixFileAttributeView

/** A client-only slot migration, not a model, language-pack or whole-game equivalence claim. */
internal class ForgeTypedItemTooltipPass(private val manifest: Path) : Pass {
    companion object {
        const val profile = "forge1122-typed-item-tooltip-callbacks-v1"
    }
    override val name = "Forge closed item tooltip callbacks"
    override val order = Int.MIN_VALUE
    override val registeredRuleIds = setOf(profile)
    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(path: Path, write: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val decisions = RuleExecution()
        val notes = listOf(ReportNote("Closed client tooltip contract",
            "Only the attributed Item/ItemBlock hierarchy on nonempty stacks with matching registered items, metadata " +
                "and translated resources. Keep the original overload for direct calls. The new client callback neither " +
                "synthesizes a player nor invokes the added stock Block callback. Include every deployed override, " +
                "rebuild users of relocated interface descriptors and verify other mods, transforms and side stripping separately."))
        fun result(errors: List<String> = emptyList()) = decisions.recordIn(
            PassResult(name, changes, errors = errors, notes = notes))
        return try {
            val root = path.toAbsolutePath().normalize()
            val external = manifest.toAbsolutePath().normalize()
            require(!external.startsWith(root) && Files.size(external) <= 16384) { "Expected an external tooltip compiler profile" }
            val spec = Forge189SourcePreimage.capture(external)
            val rows = spec.text.removeSuffix("\n").split('\n')
            val inputs = Forge189PinnedSourceCohort.compilerPair(rows, profile)
            require((inputs.first + inputs.second).none { it.startsWith(root) }) { "Compiler inputs must be external" }
            val (before, controls) = Forge189PinnedSourceCohort.inventory(root)
            if (before.isEmpty()) return result()
            val snapshots = before.mapValues { (p, body) ->
                Forge189SourcePreimage.capture(p).also { require(it.text == body) { "Source changed during capture" } }
            }
            val plans = ForgeTypedItemTooltipPlanner.prepare(before, inputs.first, inputs.second)
            if (plans.isEmpty()) return result()
            val edits = plans.associate { it.file to it.text }
            fun verify(current: Map<Path, String>) {
                val seen = Forge189SourcePreimage.capture(external)
                require(seen.key == spec.key && seen.parentKey == spec.parentKey && seen.bytes.contentEquals(spec.bytes)) {
                    "Compiler manifest changed during tooltip attribution"
                }
                require(Forge189PinnedSourceCohort.inventory(root) == (current to controls)) {
                    "Source cohort changed during tooltip attribution"
                }
            }
            verify(before)
            require(Forge189PinnedSourceCohort.compilerPair(rows, profile) == inputs) { "Tooltip compiler inputs changed" }
            if (write) Forge189SourceBatch.publish(snapshots, edits, ::verify)
            for (plan in plans) {
                plan.lines.forEach { decisions.match(profile, plan.file, it).accept() }
                changes += Change(plan.file, plan.lines.first(), "Preserve client tooltip dispatch and typed support roles",
                    before.getValue(plan.file), plan.text, Confidence.HIGH, profile)
            }
            result()
        } catch (e: ForgeTypedRegistryFieldPlanner.HeldField) {
            decisions.match(profile, e.file, e.line).refuse(requireNotNull(e.message))
            result()
        } catch (e: IOException) {
            result(listOf(e.message ?: "Could not read or publish the physical tooltip cohort"))
        } catch (e: IllegalArgumentException) {
            result(listOf(e.message ?: "Tooltip cohort not closed"))
        }
    }
}

/** Validate all destinations first; restore our own earlier writes on a later failure.
 * This is not crash-atomic. Never overwrite somebody else's concurrent replacement on rollback.
 */
internal object Forge189SourceBatch {
    private fun same(a: Forge189SourcePreimage.Snapshot, b: Forge189SourcePreimage.Snapshot) =
        a.key == b.key && a.parentKey == b.parentKey && a.bytes.contentEquals(b.bytes)

    private fun exchange(old: Forge189SourcePreimage.Snapshot, text: String): Forge189SourcePreimage.Snapshot {
        val path = old.path
        val tmp = Files.createTempFile(path.parent, ".forge-typed-source-", ".tmp")
        try {
            Files.writeString(tmp, text, NOFOLLOW_LINKS, java.nio.file.StandardOpenOption.WRITE)
            Files.getFileAttributeView(path, PosixFileAttributeView::class.java, NOFOLLOW_LINKS)?.let {
                Files.setPosixFilePermissions(tmp, it.readAttributes().permissions())
            }
            val replacement = Forge189SourcePreimage.capture(tmp)
            require(replacement.text == text && same(old, Forge189SourcePreimage.capture(path))) {
                "Source identity or content changed before commit: $path"
            }
            Files.move(tmp, path, ATOMIC_MOVE, REPLACE_EXISTING)
            return replacement.copy(path = path)
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    fun publish(before: Map<Path, Forge189SourcePreimage.Snapshot>, edits: Map<Path, String>,
                verify: (Map<Path, String>) -> Unit) {
        val expected = before.mapValues { it.value.text }.toMutableMap()
        val identities = before.toMutableMap()
        val written = mutableListOf<Path>()
        fun check() {
            verify(expected.toMap())
            for ((path, snap) in identities) {
                require(snap.path == path && same(snap, Forge189SourcePreimage.capture(path))) {
                    "Physical source identity changed: $path"
                }
            }
        }
        try {
            require(edits.keys.all { it in before } && before.values.map { it.key }.distinct().size == before.size) {
                "Unowned destination or aliased source file"
            }
            check()
            for ((path, text) in edits) {
                identities[path] = exchange(before.getValue(path), text)
                written.add(path)
                expected[path] = text
                check()
            }
        } catch (failure: Exception) {
            val skipped = mutableListOf<Path>()
            for (file in written.asReversed()) {
                try { exchange(identities.getValue(file), before.getValue(file).text) }
                catch (rollback: Exception) { failure.addSuppressed(rollback); skipped.add(file) }
            }
            if (skipped.isNotEmpty()) throw IOException("Unrestored concurrent or inaccessible files: $skipped", failure)
            throw failure
        }
    }
}
