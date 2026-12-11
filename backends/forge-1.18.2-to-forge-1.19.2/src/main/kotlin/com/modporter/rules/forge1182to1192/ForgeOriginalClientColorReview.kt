package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Does not move client lifecycle, expose an event ABI, or write any migration source. */
internal class ForgeOriginalClientColorReview(private val evidence: String) : ProjectScopedPass {
    private val rule = "forge-client-color-custody-review"
    override val name = "Forge original client color custody review"
    override val order = -1
    override val abortOnErrors = false
    override val registeredRuleIds = setOf(rule)
    override fun finishProject(projectDir: Path) {}
    override fun analyze(projectDir: Path) = review(projectDir)
    override fun apply(projectDir: Path) = review(projectDir)

    private fun review(projectDir: Path): PassResult {
        val root = projectDir.resolve("src/main/java").toAbsolutePath().normalize()
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val fields = evidence.split('\t')
        if (fields.size != 2 || !fields[0].matches(Regex("[0-9a-f]{64}")))
            return PassResult(name, emptyList(), errors = listOf("Invalid explicit historical client color review evidence"))
        return try {
            val rows = TypedClientColorReviewProfile(Path.of(fields[1]), fields[0]).inspect(root)
            val refusals = rows.map { row ->
                val file = root.resolve(row.path()).normalize()
                require(file.startsWith(root))
                val reason = when (row.state()) {
                    TypedClientColorHandlersReview.State.COMMITTED_STOCK_OPERANDS_ONLY ->
                        "Direct, committed stock color operands proved. Listener ABI and native client dispatch are not certified."
                    TypedClientColorHandlersReview.State.HOLD_OPEN_OPERANDS -> row.reason()
                }
                RuleRefusal(rule, file, Math.toIntExact(row.line()), reason)
            }
            val notes = if (rows.isEmpty()) emptyList() else listOf(ReportNote(name,
                "Reviewed ${rows.size} historical client color listener(s); " +
                "${rows.count { it.state() == TypedClientColorHandlersReview.State.COMMITTED_STOCK_OPERANDS_ONLY }} " +
                "have attributed direct stock color operands. Read-only review; no gameplay or client acceptance claimed."))
            PassResult(name, emptyList(), refusals = refusals, notes = notes)
        } catch (error: Exception) {
            PassResult(name, emptyList(), errors = listOf(error.message ?: "Historical client color review failed"))
        }
    }
}
