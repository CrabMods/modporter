package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** Review an explicitly supplied baseline; this pass does not authorize ordinary writes. */
internal class ForgeJeiOverrideAnnotationReview(private val config: String) : Pass {
    override val name = "Forge JEI override annotation source review"
    override val order = Int.MIN_VALUE + 20
    private val rule = "forge-typed-jei-retired-override-review"
    override val registeredRuleIds = setOf(rule)

    override fun analyze(projectDir: Path) = inspect(projectDir)
    override fun apply(projectDir: Path) = inspect(projectDir)

    private fun inspect(projectDir: Path): PassResult {
        return try {
            val fields = config.split('|')
            require(fields.size == 2 && digestText.matches(fields[0])) { "Expected exact manifest digest and path" }
            val file = canonical(Path.of(fields[1]), false)
            val raw = readLimited(file, 1024 * 1024)
            require(sha(raw) == fields[0]) { "Review manifest digest mismatch" }
            val lines = String(raw, UTF_8).lineSequence().filter { it.isNotEmpty() }.toList()
            require(lines.firstOrNull() == "modporter-jei-override-review-v1") { "Unknown review format" }
            val targetRow = lines.getOrNull(1)?.split('\t').orEmpty()
            require(targetRow.size == 2 && targetRow[0] == "target-baseline") { "Missing exact target baseline path" }
            val old = canonical(projectDir.toAbsolutePath(), true)
            val target = canonical(Path.of(targetRow[1]), true)
            require(!target.startsWith(old) && !old.startsWith(target)) { "Comparison trees must be independently rooted" }
            val fingerprints = mapOf("old-source" to sortedMapOf<String, String>(),
                "target-source" to sortedMapOf<String, String>())
            val operands = mapOf("old-jar" to mutableListOf<TypedJeiOverrideInspection.Operand>(),
                "target-jar" to mutableListOf<TypedJeiOverrideInspection.Operand>())
            for (line in lines.drop(2)) {
                val row = line.split('\t')
                require(row.size == 3 && digestText.matches(row[1])) { "Invalid evidence row" }
                if (row[0] in fingerprints) {
                    require(fingerprints.getValue(row[0]).put(row[2], row[1]) == null) { "Duplicate source role" }
                } else {
                    require(row[0] in operands) { "Unknown review evidence row" }
                    operands.getValue(row[0]).add(TypedJeiOverrideInspection.Operand(Path.of(row[2]), row[1]))
                }
            }
            val before = graph(old, fingerprints.getValue("old-source"))
            val after = graph(target, fingerprints.getValue("target-source"))
            val outcome = TypedJeiOverrideInspection().inspect(before, after, operands.getValue("old-jar"),
                operands.getValue("target-jar"))
            require(graph(old, fingerprints.getValue("old-source")) == before &&
                graph(target, fingerprints.getValue("target-source")) == after &&
                readLimited(file, 1024 * 1024).contentEquals(raw)) { "Review inputs changed before reporting" }
            val notes = mutableListOf(ReportNote("JEI override review",
                "Read-only on the manifest-selected main Java trees. " +
                if (outcome.edits().isEmpty()) "No scoped old override markers found. No edits authorized."
                else "${outcome.edits().size} annotation-only spans; compared staged target diagnostics " +
                    "${outcome.beforeErrors()} → ${outcome.afterErrors()}. No edits authorized."))
            notes += outcome.edits().map { e -> ReportNote("JEI override review candidate",
                "${e.file()}:${e.start()}..${e.end()} (UTF-16); method retained") }
            PassResult(name, emptyList(), notes = notes)
        } catch (e: Exception) {
            PassResult(name, emptyList(), refusals = listOf(RuleRefusal(rule, projectDir, 1,
                e.message?.takeIf { it.isNotBlank() } ?: "Reviewed evidence not admissible")))
        }
    }

    private fun graph(root: Path, expected: Map<String, String>): Map<String, String> {
        val src = canonical(root.resolve("src/main/java"), true)
        require(expected.isNotEmpty() && expected.size <= 10000) { "Missing listed main Java sources" }
        val graph = sortedMapOf<String, String>()
        var total = 0
        Files.walk(src).use { paths ->
            paths.forEach { p ->
                require(!Files.isSymbolicLink(p)) { "Symlink in reviewed source tree" }
                if (Files.isRegularFile(p, NOFOLLOW_LINKS) && p.fileName.toString().endsWith(".java")) {
                    val id = root.relativize(p).toString()
                    require(id in expected) { "Unexpected Java source" }
                    val data = readLimited(p, 2 * 1024 * 1024)
                    total += data.size
                    require(total <= 24 * 1024 * 1024 && sha(data) == expected[id]) { "Source inventory digest mismatch" }
                    val text = UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(data)).toString()
                    graph[id] = text
                }
            }
        }
        require(graph.keys == expected.keys) { "Incomplete source inventory" }
        return graph
    }

    private fun canonical(path: Path, dir: Boolean): Path {
        require(path.isAbsolute && path.normalize() == path && path.toRealPath() == path &&
            (if (dir) Files.isDirectory(path, NOFOLLOW_LINKS) else Files.isRegularFile(path, NOFOLLOW_LINKS))) {
            "Expected a physical canonical review path"
        }
        return path
    }

    private fun readLimited(path: Path, limit: Int): ByteArray =
        Files.newInputStream(path, NOFOLLOW_LINKS).use { stream ->
            stream.readNBytes(limit + 1).also { require(it.size <= limit) { "Oversize review input" } }
        }

    private fun sha(raw: ByteArray): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw))
    private val digestText = Regex("[0-9a-f]{64}")
}
