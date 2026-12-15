package com.modporter.rules.backport

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Path
import kotlin.io.path.writeText

/** A dry run must feed the lower provider gate the same Java as sequential Apply.
 *  Never trust a filename or an earlier change count to prove an output was retired. */
internal interface Forge1192DatagenSourcePass : Pass {
    fun stage(root: Path, content: Map<Path, String>, publish: (Map<Path, String>) -> Unit): PassResult

    override fun analyze(projectDir: Path) = stage(projectDir, readSources(projectDir)) {}
    override fun apply(projectDir: Path): PassResult {
        val sources = readSources(projectDir)
        return stage(projectDir, sources) { output ->
            // Unchanged peers can certify constants, inheritance or absence of a second registration.
            if (readSources(projectDir) != sources || !sources.keys.containsAll(output.keys))
                throw IllegalStateException("The native datagen source changed while planning $name")
            output.forEach { (file, text) -> file.writeText(text) }
        }
    }

    companion object {
        fun readSources(root: Path): Map<Path, String> = Forge1192JavaSources.readSources(root)

        private fun replay(
            owner: Forge1192DatagenSourcePass, root: Path, current: Map<Path, String>,
            buildPlans: List<PassResult>, publish: (Map<Path, String>) -> Unit
        ): PassResult = when (owner) {
            Forge1192ModelProvidersDatagen -> Forge1192ModelProvidersDatagen.stage(root, current, buildPlans, publish)
            Forge1192SoundDefinitionsDatagen -> Forge1192SoundDefinitionsDatagen.stage(root, current, buildPlans, publish)
            Forge1192BuiltinTagsDatagen -> Forge1192BuiltinTagsDatagen.stage(root, current, buildPlans, publish)
            Forge1192LootModifierDatagen -> Forge1192LootModifierDatagen.stage(root, current, buildPlans, publish)
            Forge1192PackMetadata -> Forge1192PackMetadata.stage(root, current, buildPlans, publish)
            else -> owner.stage(root, current, publish)
        }

        /** Recheck the exact spans against the in-memory snapshot, in pipeline order.
         *  Nothing is executed or persisted by this projection. A stale/ambiguous plan
         *  fails closed rather than hiding remaining PackOutput users. */
        fun project(root: Path, sources: Map<Path, String>, prior: List<PassResult>): Map<Path, String>? =
            project(root, sources, prior, prior)

        // A consumer can filter the set of Java stages it needs without losing
        // the independently verified Gradle plan used to certify their source roots.
        internal fun project(
            root: Path, sources: Map<Path, String>, prior: List<PassResult>, buildPlans: List<PassResult>
        ): Map<Path, String>? {
            if (prior.isEmpty()) return sources
            val owners = listOf(Forge1192ModelProvidersDatagen, Forge1192SoundDefinitionsDatagen,
                Forge1192BuiltinTagsDatagen, Forge1192LootModifierDatagen, Forge1192PackMetadata,
                Forge1192CreativeTabMembership, Forge1192CustomRecipes)
                .associateBy { it.name }
            val seen = mutableSetOf<String>()
            val current = sources.toMutableMap()
            for (planned in prior) {
                val owner = owners[planned.passName] ?: continue
                if (!seen.add(owner.name)) return null
                if (planned.errorCount != 0 || planned.changes.isEmpty()) continue
                var captured: Map<Path, String>? = null
                val checked = replay(owner, root, current, buildPlans) { captured = it }
                val post = captured ?: return null
                if (checked.errorCount != 0 || checked.changes != planned.changes ||
                    post.keys != planned.changes.map { it.file }.toSet() || !current.keys.containsAll(post.keys)) return null
                current.putAll(post)
            }
            return current
        }
    }
}
