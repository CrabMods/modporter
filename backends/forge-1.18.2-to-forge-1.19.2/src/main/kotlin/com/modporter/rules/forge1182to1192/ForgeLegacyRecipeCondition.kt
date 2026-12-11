package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

internal class ForgeLegacyRecipeCondition(private val evidence: String) : ProjectScopedPass {
    private val rule = "forge-private-legacy-recipe-condition"
    override val name = "Forge private recipe condition context bridge"
    override val order = 0
    override val abortOnErrors = false
    override val registeredRuleIds = setOf(rule)
    override fun finishProject(projectDir: Path) {}
    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.resolve("src/main/java").toAbsolutePath().normalize()
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        return try {
            val operands = evidence.split('\t')
            require(operands.size == 4) { "Expected exact ordered old and target recipe-condition SDK manifests" }
            fun old() = LegacyRecipeConditionClasspath.admit(Path.of(operands[0]), operands[1], true)
            fun target() = LegacyRecipeConditionClasspath.admit(Path.of(operands[2]), operands[3], false)
            val a = old()
            val b = target()
            val graph = HistoricJavaAttribution.freezeAnchored(root)
            val plans = HistoricJavaAttribution.compile(root, a, graph, true,
                "Original Forge recipe conditions did not attribute") { TypedLegacyRecipeCondition.inspect(it, null) }
            val refusals = plans.filter { it.hold() != null }.map {
                RuleRefusal(rule, root.resolve(it.file()), it.line(), it.hold())
            }
            if (plans.isEmpty() || refusals.isNotEmpty()) return PassResult(name, emptyList(), refusals = refusals)
            val posts = linkedMapOf<String, HistoricJavaAttribution.Postimage>()
            val changes = plans.groupBy { it.file() }.map { (file, batch) ->
                val path = root.resolve(file).normalize()
                require(path.startsWith(root))
                val bytes = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readNBytes(4_000_001) }
                val before = bytes.toString(Charsets.UTF_8)
                require(bytes.size <= 4_000_000 && bytes.contentEquals(before.toByteArray(Charsets.UTF_8)) &&
                    batch.all { it.sha() == TypedDictionaryProof.textSha(before) }) { "Changed recipe condition source" }
                var at = before.length
                var after = before
                for (edit in batch.flatMap { it.edits() }.sortedWith(compareByDescending<TypedLegacyRecipeCondition.Edit> { it.from() }.thenByDescending { it.to() })) {
                    require(edit.from() in 0..at && edit.to() in edit.from()..at) { "Overlapping recipe condition edits" }
                    at = edit.from()
                    after = after.replaceRange(edit.from(), edit.to(), edit.text())
                }
                posts[file] = HistoricJavaAttribution.Postimage(batch.first().sha(), after)
                Change(path, batch.first().line(), "Preserve the original test() body and add the equivalent Forge context entry point",
                    before, after, Confidence.HIGH, rule)
            }
            val expected = plans.associate { it.binary() to (it.file() to it.oldBody()) }
            require(expected.size == plans.size) { "Ambiguous recipe condition type" }
            HistoricJavaAttribution.compilePostimage(root, b, graph, posts, "Target Forge recipe conditions did not attribute") {
                val landed = TypedLegacyRecipeCondition.inspect(it, expected.keys)
                require(landed.size == expected.size &&
                    landed.associate { s -> s.binary() to (s.file() to s.oldBody()) } == expected) {
                    "Target class, Forge condition override, or original source body changed"
                }
            }
            require(graph == HistoricJavaAttribution.freezeAnchored(root) && a == old() && b == target()) {
                "Recipe condition source/SDK changed before applying"
            }
            if (!write) return PassResult(name, changes, acceptedMatches = plans.map { rule })
            val outcome = AtomicOldSourceWrites.commit(root, changes.map {
                AtomicOldSourceWrites.Pending(root.relativize(it.file), it.before, it.after)
            }, graph, true)
            val installed = outcome.installed().toSet()
            PassResult(name, changes.filter { root.relativize(it.file) in installed }, errors = outcome.failures(),
                acceptedMatches = plans.filter { Path.of(it.file()) in installed }.map { rule })
        } catch (e: Exception) {
            PassResult(name, emptyList(), errors = listOf(e.message ?: "Unproved private legacy recipe condition"))
        }
    }
}

