package com.modporter.core.pipeline

import kotlinx.serialization.Serializable
import java.nio.file.Path

/** One invocation's source matches. A pass resolves a match only after producing its output. */
class RuleExecution {
    private val matches = mutableListOf<Match>()

    fun match(ruleId: String, file: Path, line: Int): Match =
        Match(ruleId, file, line).also(matches::add)

    fun recordIn(result: PassResult): PassResult = result.copy(
        refusals = result.refusals + matches.mapNotNull { it.refusal() },
        acceptedMatches = result.acceptedMatches + matches.filter { it.accepted }.map { it.ruleId },
        fallbacks = result.fallbacks + matches.mapNotNull { it.fallback() }
    )

    class Match internal constructor(val ruleId: String, private val file: Path, private val line: Int) {
        internal var accepted = false
            private set
        private var reason: String? = null
        private var fallbackReason: String? = null

        fun accept() {
            check(!accepted && reason == null) { "Rule match already resolved at $file:$line [$ruleId]" }
            accepted = true
        }

        fun refuse(reason: String) {
            check(!accepted && this.reason == null) { "Rule match already resolved at $file:$line [$ruleId]" }
            require(reason.isNotBlank())
            this.reason = ReportText.clean(reason)
        }

        fun acceptFallback(reason: String) {
            require(reason.isNotBlank())
            accept()
            fallbackReason = ReportText.clean(reason)
        }

        internal fun fallback() = fallbackReason?.let { RuleFallback(ruleId, file, line, it) }

        internal fun refusal(): RuleRefusal? =
            if (accepted) null else RuleRefusal(ruleId, file, line, reason ?: "Matched source has no completed migration outcome")
    }
}

/** Change counts describe emitted edits. Match counts describe source contracts. */
@Serializable
data class RuleOutcome(
    val ruleId: String,
    val registered: Boolean,
    val changes: Int,
    val hiddenChanges: Int,
    val accepted: Int,
    val refused: Int,
    val fallbacks: Int = 0
)
