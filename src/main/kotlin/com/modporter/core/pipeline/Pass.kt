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

/** A rule matched a source construct but could not preserve its contract. */
data class RuleRefusal(val ruleId: String, val file: Path, val line: Int, val reason: String) {
    init {
        require(ruleId.isNotBlank() && reason.isNotBlank())
    }

    override fun toString() = "$file:$line [$ruleId] $reason"
}

/** The rule emitted an explicit default when the source did not establish an exact mapping. */
data class RuleFallback(val ruleId: String, val file: Path, val line: Int, val reason: String)

/** State of a group of edits that an individual backend publishes together. */
enum class PublicationStatus {
    STAGED, DISCARDED, ROLLED_BACK, COMMITTED, PREVIEW, PARTIAL_OR_UNKNOWN;

    /** Counts edit records, not files. An interrupted write can change even its first file. */
    fun committedChanges(planned: Int): Int? = when (this) {
        COMMITTED -> planned
        STAGED, DISCARDED, ROLLED_BACK, PREVIEW -> 0
        PARTIAL_OR_UNKNOWN -> null
    }
}

/** Outcome reported by a transactional file publisher. */
sealed interface PublishOutcome {
    data object Committed : PublishOutcome
    data class Discarded(val error: String) : PublishOutcome
    data class RolledBack(val error: String) : PublishOutcome
    data class PartialOrUnknown(val errors: List<String>, val recoveryBackupDir: Path? = null) : PublishOutcome
}

/** One per staged operation. Earlier results observe the outcome of the final writer. */
class EditBatch {
    internal var reportRoot: Path? = null
    var status: PublicationStatus = PublicationStatus.STAGED
        private set
    var recoveryBackupDir: Path? = null
        private set

    fun track(result: PassResult): PassResult {
        check(result.batch == null || result.batch === this)
        return result.also { it.batch = this }
    }

    fun discard() {
        check(status == PublicationStatus.STAGED || status == PublicationStatus.DISCARDED)
        status = PublicationStatus.DISCARDED
    }

    fun discard(result: PassResult): PassResult {
        discard()
        return track(result)
    }

    fun commit(result: PassResult, write: () -> Unit): PassResult {
        check(status == PublicationStatus.STAGED && result.errorCount == 0 && result.skipped.isEmpty())
        status = PublicationStatus.PARTIAL_OR_UNKNOWN
        try {
            write()
        } catch (e: Exception) {
            if (e !is java.io.IOException && e !is SecurityException) throw e
            return track(result.copy(errors = result.errors +
                "Publishing edits failed. Files may be partially written. (${e.javaClass.simpleName})"))
        }
        status = PublicationStatus.COMMITTED
        return track(result)
    }

    fun commitTransaction(result: PassResult, publish: () -> PublishOutcome): PassResult {
        check(status == PublicationStatus.STAGED && result.errorCount == 0 && result.skipped.isEmpty())
        status = PublicationStatus.PARTIAL_OR_UNKNOWN
        val outcome = try {
            publish()
        } catch (e: Exception) {
            if (e !is java.io.IOException && e !is SecurityException) throw e
            return track(result.copy(errors = result.errors +
                "Publishing edits failed. Files may be partially written. (${e.javaClass.simpleName})"))
        }
        return when (outcome) {
            PublishOutcome.Committed -> {
                status = PublicationStatus.COMMITTED
                track(result)
            }
            is PublishOutcome.Discarded -> {
                status = PublicationStatus.DISCARDED
                track(result.copy(errors = result.errors + outcome.error))
            }
            is PublishOutcome.RolledBack -> {
                status = PublicationStatus.ROLLED_BACK
                track(result.copy(errors = result.errors + outcome.error))
            }
            is PublishOutcome.PartialOrUnknown -> {
                status = PublicationStatus.PARTIAL_OR_UNKNOWN
                recoveryBackupDir = outcome.recoveryBackupDir
                track(result.copy(errors = result.errors + outcome.errors))
            }
        }
    }

    fun preview(): EditBatch {
        check(status == PublicationStatus.STAGED)
        status = PublicationStatus.PREVIEW
        return this
    }
}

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
    // Keep the constructor and copy ABI used by existing backend components.
    internal var batch: EditBatch? = null
    val publication: PublicationStatus? get() = batch?.status
    val recoveryBackupDir: Path? get() = batch?.recoveryBackupDir
    val plannedChanges get() = changes.size + hiddenRuleChanges.values.sum()

    /** Keep the publication decision and all rule observations across confidence filtering. */
    internal fun filtered(confidence: Confidence, registered: Set<String> = emptySet()): PassResult {
        val (visible, hidden) = changes.partition { it.confidence.ordinal <= confidence.ordinal }
        val counts = hidden.groupingBy { it.ruleId }.eachCountTo(hiddenRuleChanges.toMutableMap())
        return copy(changes = visible, registeredRuleIds = registeredRuleIds + registered,
            hiddenRuleChanges = counts).also { it.batch = batch }
    }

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
     * A staged backend reports planned edits. Its batch determines which edits were committed.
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
