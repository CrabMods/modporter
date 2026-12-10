package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** Supplied only by the route's verified original-source JVM compiler binding; no default publisher. */
internal fun interface VerifiedDyeSourceBinding {
    fun attest(javaSourceRoot: Path): Map<Path, List<TypedImmutableDyeDelegate.Edit>>
}

/** Apply the exact source spans from a previously authenticated, immutable native ABI closure. */
internal class ForgeTypedDyeDelegate(private val proof: VerifiedDyeSourceBinding) : Pass {
    override val name = "Forge typed immutable dye recipe delegate"
    override val order = 0 // Dedicated preflight uses untouched original sources.
    override fun analyze(projectDir: Path) = plan(projectDir, false)
    override fun apply(projectDir: Path) = plan(projectDir, true)

    private fun plan(main: Path, write: Boolean): PassResult {
        fun held(reason: String) = PassResult(name, emptyList(), skipped = listOf(reason))
        val original = main.resolve("src/main/java").toAbsolutePath().normalize()
        if (!Files.isDirectory(original, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        if (original.toRealPath() != original) return held("Original source graph has a symbolic or changed root")
        val files = runCatching { proof.attest(original) }
            .getOrElse { return held("No fresh original native source-to-symbol proof for recipe delegate") }
        val stages = mutableListOf<Change>()
        for ((path, witnessed) in files.toSortedMap()) {
            if (path.isAbsolute || path.normalize() != path || path.any { it.toString() in setOf(".", "..") } ||
                !path.fileName.toString().endsWith(".java") || witnessed.isEmpty()) {
                return held("Unproved recipe delegate source path")
            }
            val full = original.resolve(path)
            if (!full.startsWith(original) || !Files.isRegularFile(full, NOFOLLOW_LINKS) ||
                full.toRealPath() != full || Files.size(full) > 4_000_000) return held("Changed recipe delegate source path")
            val before = Files.readString(full)
            val actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(before.toByteArray(Charsets.UTF_8)))
            val replacements = StringBuilder(before)
            var last = before.length.toLong()
            for (edit in witnessed.sortedByDescending { it.begin() }) {
                val b = edit.begin()
                val e = edit.end()
                if (edit.sourceSha256() != actual || b < 0 || e <= b || e > last ||
                    before.substring(b.toInt(), e.toInt()) != edit.before()) {
                    return held("Compiler recipe delegate proof no longer matches the exact original source")
                }
                replacements.replace(b.toInt(), e.toInt(), edit.after())
                last = b
            }
            val first = witnessed.minOf { it.begin() }.toInt()
            val line = before.take(first).count { it == '\n' } + 1
            stages += Change(full, line, "Use the target Forge holder as the same live recipe input supplier",
                before, replacements.toString(), Confidence.HIGH, "forge-typed-native-dye-delegate")
        }
        if (write) {
            if (stages.any { Files.readString(it.file) != it.before }) {
                return held("Source changed before writing the verified recipe delegate edits")
            }
            stages.forEach { Files.writeString(it.file, it.after) }
        }
        return PassResult(name, stages)
    }
}
