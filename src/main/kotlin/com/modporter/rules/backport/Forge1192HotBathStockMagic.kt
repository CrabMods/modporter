package com.modporter.rules.backport

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** The audited HotBath default magic source, not a generic damage registry migration. */
internal object Forge1192HotBathStockMagic : Pass {
    override val name = "Forge 1.19.2 verified HotBath stock magic damage"
    override val order = 49

    private data class Edit(val before: String, val after: String, val expected: Int)
    private data class Source(val file: String, val before: String, val after: String, val edits: List<Edit>)

    // Old DamageSource.MAGIC is the exact stock identity, including its special
    // interactions with the older native shield, armor, witch, guardian and
    // silverfish paths. No claim is made for custom modern damage-type data packs.
    private val author = listOf(
        Source("com/crabmod/hotbath/api/HotBathApi.java",
            "d9e1b4eed4ac7d96b64df1ba44afd8e7b9877882c7fb1f120bfc8aee7f1464ff",
            "3adc8f12c62469f960442e242251385ae54c6eadb47fb2b9e3e10c8d122687c5", listOf(
                Edit("entity.getLevel().damageSources().magic()", "net.minecraft.world.damagesource.DamageSource.MAGIC", 2),
            )),
        Source("com/crabmod/hotbath/custom_fluid/BuiltinBathEffects.java",
            "4f2b28575bb25aab60b8413f1d6b2738a1e30c81db5208474bde22c4f673e38f",
            "b220a05ba7825068e114172052b8e71dd6c7954edeacfcfe8d2d873931bb48d3", listOf(
                Edit("entity.level().damageSources().magic()", "net.minecraft.world.damagesource.DamageSource.MAGIC", 1),
                Edit("entity.level().isClientSide()", "entity.getLevel().isClientSide()", 3),
            )),
    )

    override fun analyze(projectDir: Path) = adapt(projectDir, false)
    override fun apply(projectDir: Path) = adapt(projectDir, true)

    private fun hash(text: String) =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))

    private fun adapt(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.resolve("src/main/java")
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val changes = mutableListOf<Change>()
        val pending = linkedMapOf<Path, String>()
        fun fail(path: Path) = PassResult(name, emptyList(), errors = listOf(
            "Unproved HotBath stock magic author source or linked path: $path"
        ))
        for (profile in author) {
            val path = root.resolve(profile.file)
            if (!Files.exists(path, NOFOLLOW_LINKS)) continue
            if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) return fail(path)
            var parent = path.parent
            while (parent != root) {
                if (Files.isSymbolicLink(parent)) return fail(parent)
                parent = parent.parent ?: return fail(path)
            }
            val original = Files.readString(path)
            val prior = hash(original)
            if (prior == profile.after) continue
            if (prior != profile.before) return fail(path)
            var output = original
            for (edit in profile.edits) {
                val offsets = Regex(Regex.escape(edit.before)).findAll(output).map { it.range.first }.toList()
                if (offsets.size != edit.expected) return fail(path)
                for (offset in offsets) {
                    val message = if (edit.before.contains(".magic()")) "Use the authentic old stock magic identity"
                        else "Read the same native entity world to check client side"
                    changes += Change(path, output.take(offset).count { it == '\n' } + 1, message,
                        edit.before, edit.after, Confidence.HIGH, "forge1192-hotbath-stock-magic")
                }
                output = output.replace(edit.before, edit.after)
            }
            if (hash(output) != profile.after) return fail(path)
            pending[path] = output
        }
        if (write) pending.forEach { (path, output) -> Files.writeString(path, output) }
        return PassResult(name, changes)
    }
}
