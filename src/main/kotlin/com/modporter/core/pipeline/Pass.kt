package com.modporter.core.pipeline

import java.nio.file.Path

/**
 * Confidence level for a transformation.
 * HIGH = transformation with a verified source-shape contract
 * MEDIUM = pattern-based, expected to validate under strict gates
 * LOW = heuristic/AI-based, blocks strict success until covered by an automated gate
 */
enum class Confidence { HIGH, MEDIUM, LOW }

/**
 * A single change made by a pass.
 */
data class Change(
    val file: Path,
    val line: Int,
    val description: String,
    val before: String,
    val after: String,
    val confidence: Confidence,
    val ruleId: String
) {
    init {
        require(ruleId.isNotBlank()) { "A migration change must identify its rule" }
    }
}

/** A report entry under a named section, for decisions that are not themselves file changes. */
data class ReportNote(val section: String, val text: String)

/** Remove workstation-specific paths before diagnostics cross the reporting boundary. */
object ReportText {
    private val absolute = Regex("""(?i)(?:\b[a-z]:[\\/]|\\\\|file:/+|(?<![a-z0-9_./])/(?!/))[^\r\n`"<>|]*""")
    fun clean(value: String): String = absolute.replace(value, "<path>")
    fun display(path: Path): String {
        val portable = path.toString().replace('\\', '/')
        return if (path.isAbsolute || ':' in portable || portable.startsWith('/'))
            portable.substringAfterLast('/').ifBlank { "<project>" } else portable
    }
}

/** A rule matched a source construct but could not preserve its contract. */
data class RuleRefusal(val ruleId: String, val file: Path, val line: Int, val reason: String) {
    init {
        require(ruleId.isNotBlank() && reason.isNotBlank())
    }

    override fun toString() = "${ReportText.display(file)}:$line [$ruleId] ${ReportText.clean(reason)}"
}

/** The rule emitted an explicit default when the source did not establish an exact mapping. */
data class RuleFallback(val ruleId: String, val file: Path, val line: Int, val reason: String)

/**
 * Result of running a pass on the entire project.
 */
data class PassResult(
    val passName: String,
    val changes: List<Change>,
    val errors: List<String> = emptyList(),
    val skipped: List<String> = emptyList(),
    /** Decisions the report must show with their evidence (for example excluded integrations). */
    val notes: List<ReportNote> = emptyList(),
    val refusals: List<RuleRefusal> = emptyList(),
    val acceptedMatches: List<String> = emptyList(),
    val registeredRuleIds: Set<String> = emptySet(),
    val hiddenRuleChanges: Map<String, Int> = emptyMap(),
    val fallbacks: List<RuleFallback> = emptyList()
) {
    val errorCount get() = errors.size + refusals.size
    val changeCount get() = changes.size
    val highConfidence get() = changes.count { it.confidence == Confidence.HIGH }
    val mediumConfidence get() = changes.count { it.confidence == Confidence.MEDIUM }
    val lowConfidence get() = changes.count { it.confidence == Confidence.LOW }

    fun ruleOutcomes(): List<RuleOutcome> {
        val visible = changes.groupingBy { it.ruleId }.eachCount()
        val accepted = acceptedMatches.groupingBy { it }.eachCount()
        val refused = refusals.groupingBy { it.ruleId }.eachCount()
        val fallbackCounts = fallbacks.groupingBy { it.ruleId }.eachCount()
        return (registeredRuleIds + visible.keys + hiddenRuleChanges.keys + accepted.keys + refused.keys + fallbackCounts.keys)
            .sorted().map { id ->
                RuleOutcome(id, id in registeredRuleIds, visible[id] ?: 0, hiddenRuleChanges[id] ?: 0,
                    accepted[id] ?: 0, refused[id] ?: 0, fallbackCounts[id] ?: 0)
            }
    }
}

/**
 * Interface for all transformation passes.
 * Each pass is responsible for one category of transformations.
 */
interface Pass {
    val name: String
    val order: Int
    /** IDs already known from this pass's rule definitions, even if this input produces no changes. */
    val registeredRuleIds: Set<String> get() = emptySet()

    /**
     * Analyze the project and return proposed changes without applying them.
     */
    fun analyze(projectDir: Path): PassResult

    /**
     * Apply the transformations to the project.
     * Returns the result with all changes made.
     */
    fun apply(projectDir: Path): PassResult

    /**
     * Check if this pass is applicable to the given project.
     */
    fun isApplicable(projectDir: Path): Boolean = true

    /** Version-aware entry point. Existing implementations remain scoped by their rule pack. */
    fun isApplicable(projectDir: Path, context: com.modporter.routes.MigrationContext): Boolean = isApplicable(projectDir)

    /**
     * Whether the pass migrates the build root (settings, plugin classpath, wrapper) rather than
     * the mod module; the two differ in a multi-project build (see [GradleModLayout]).
     */
    val migratesBuildRoot: Boolean get() = false
}
