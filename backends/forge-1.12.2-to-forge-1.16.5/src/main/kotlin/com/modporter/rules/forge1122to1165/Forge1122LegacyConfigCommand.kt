package com.modporter.rules.forge1122to1165

/**
 * Synchronous source-compatible config command. The caller must supply the authenticated
 * event receiver, original codec and the two independent original storage writes. An
 * absent or ambiguous binding must be refused by the caller, never replaced with no-ops.
 */
internal class Forge1122LegacyConfigCommand<T>(
    private val online: Boolean,
    private val postPre: (Array<String>) -> Pre,
    private val parse: (Array<String>) -> T,
    private val setLive: (T) -> Unit,
    private val postPost: () -> Unit,
    private val setProperty: (Array<String>) -> Unit,
    private val setText: (Array<String>) -> Unit,
) {
    sealed interface Pre {
        data object Cancelled : Pre
        data class Accept(val proposed: Array<String>) : Pre
    }

    enum class Result { CANCELLED, ONLINE, OFFLINE }

    fun execute(proposed: Array<String>): Result {
        val accepted = when (val pre = postPre(proposed)) {
            is Pre.Cancelled -> return Result.CANCELLED
            is Pre.Accept -> pre.proposed
        }
        val parsed = parse(accepted)
        if (online) setLive(parsed)
        // Old Post observes the new live value but the previous Property and shadow text.
        // No exception swallowing, cloning, lock, rollback, or deferred dispatch here:
        // exceptions and synchronously reentrant calls are part of that boundary.
        postPost()
        setProperty(accepted)
        setText(accepted)
        return if (online) Result.ONLINE else Result.OFFLINE
    }
}
