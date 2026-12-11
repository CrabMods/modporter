package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Compose read-only historic proof plans against one untouched source state before substitution. */
internal class OriginalSourceRegistryComposite(
    private val dictionary: (String) -> Pass?,
    private val registrate: (Path, String) -> TypedRegistrateClassKeyProof.Plan,
) : ProjectScopedPass {
    override val name = "Forge attributed original registry compatibility"
    override val order = 0
    override fun finishProject(projectDir: Path) {}

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private data class Segment(val start: Int, val end: Int, val before: String, val after: String, val rule: String)
    private fun fail(message: String) = PassResult(name, emptyList(), errors = listOf(message))
    private fun migrate(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.resolve("src/main/java").toAbsolutePath().normalize()
        if (!Files.isDirectory(root, NOFOLLOW_LINKS) || root.toRealPath() != root) return fail("Unverified original Java root")
        // Both proof calls see exact old inputs; neither writes. Running one historic rule via apply()
        // before the other would invalidate javac binding against the original old SDK.
        val exactGraph = runCatching { OriginalRegistrySourceFingerprint.capture(root) }
            .getOrElse { return fail("Cannot freeze entire original Java input: ${it.message}") }
        val a = runCatching { dictionary(exactGraph)?.analyze(projectDir) ?: PassResult(name, emptyList()) }
            .getOrElse { return fail("Original dictionary source proof failed: ${it.message}") }
        if (a.errors.isNotEmpty()) return fail("Legacy dictionary source proof failed: ${a.errors.joinToString()}")
        val b = runCatching { registrate(root, exactGraph) }.getOrElse {
            return fail("Original Registrate source proof failed: ${it.message}")
        }
        val changesByFile = sortedMapOf<Path, MutableList<Segment>>()
        val snapshot = sortedMapOf<Path, String>()
        fun bound(p: Path): String {
            require(p.startsWith(root) && Files.isRegularFile(p, NOFOLLOW_LINKS) && p.toRealPath() == p)
            return snapshot.getOrPut(p) { Files.readString(p) }
        }
        return try {
            require(exactGraph == OriginalRegistrySourceFingerprint.capture(root)) {
                "The complete original Java graph changed between compiler proofs"
            }
            for (c in a.changes) {
                val file = c.file.toAbsolutePath().normalize()
                val before = bound(file)
                require(before == c.before && c.before != c.after)
                val idx = c.before.indices.firstOrNull { i -> i >= c.after.length || c.before[i] != c.after[i] }
                    ?: throw IllegalArgumentException("Unexpected dictionary delta")
                var oldEnd = c.before.length
                var newEnd = c.after.length
                while (oldEnd > idx && newEnd > idx && c.before[oldEnd - 1] == c.after[newEnd - 1]) {
                    oldEnd--; newEnd--
                }
                changesByFile.getOrPut(file) { mutableListOf() } += Segment(
                    idx, oldEnd, c.before.substring(idx, oldEnd), c.after.substring(idx, newEnd), c.ruleId
                )
            }
            for (e in b.edits()) {
                val rel = Path.of(e.path())
                require(!rel.isAbsolute && rel.normalize() == rel && rel.nameCount > 0 &&
                    rel.none { it.toString() == ".." || it.toString() == "." })
                val f = root.resolve(rel)
                val text = bound(f)
                require(e.sourceSha() == TypedDictionaryProof.textSha(text) && e.start() >= 0 &&
                    e.end() > e.start() && e.end() <= text.length &&
                    text.substring(e.start().toInt(), e.end().toInt()) == e.before())
                changesByFile.getOrPut(f) { mutableListOf() } += Segment(
                    e.start().toInt(), e.end().toInt(), e.before(), e.after(), "forge-registrate-class-key"
                )
            }
            val modifications = changesByFile.map { (p, pieces) ->
                val pre = snapshot.getValue(p)
                val post = StringBuilder(pre)
                var last = pre.length
                for (d in pieces.sortedByDescending { it.start }) {
                    require(d.start < d.end && d.end <= last && pre.substring(d.start, d.end) == d.before) {
                        "Overlapping or stale original Java edits"
                    }
                    post.replace(d.start, d.end, d.after)
                    last = d.start
                }
                Change(p, pre.take(pieces.minOf { it.start }).count { it == '\n' } + 1,
                    "Commit the checked original registry source edits on this file",
                    pre, post.toString(), Confidence.HIGH, pieces.map { it.rule }.distinct().sorted().joinToString("+"))
            }
            val notes = a.notes + ReportNote("Original registry proof",
                "Verified ${a.changes.size} dictionary spans and ${b.edits().size} Registrate spans across ${modifications.size} files.")
            if (!write || modifications.isEmpty()) {
                PassResult(name, modifications, skipped = a.skipped + b.unsupported(), notes = notes)
            } else {
                require(exactGraph == OriginalRegistrySourceFingerprint.capture(root)) {
                    "The complete original Java graph changed before source commit"
                }
                val result = AtomicOldSourceWrites.commit(root, modifications.map { c ->
                    AtomicOldSourceWrites.Pending(root.relativize(c.file), c.before, c.after)
                }, exactGraph)
                val retained = result.installed().toSet()
                PassResult(name, modifications.filter { root.relativize(it.file) in retained },
                    errors = result.failures(), skipped = a.skipped + b.unsupported(), notes = notes)
            }
        } catch (wrong: Exception) {
            fail("Cannot compose original Java compatibility plans: ${wrong.message}")
        }
    }
}
