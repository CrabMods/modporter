package com.modporter.rules.forge1122to1165

/**
 * An explicitly bound runtime session for one authenticated config screen and storage owner.
 * Candidate creation supplies the evaluated legacy keys and exact codecs, never derives a
 * Java value type from Forge Property.Type. Unbound values are not queried, created, removed
 * or written by this session; unknown persisted keys stay with their original storage owner.
 *
 * Normal migration does not instantiate this bridge. The target client adapter must already
 * have proved its storage, original event subscriptions, receiver and widget lifecycle.
 */
internal class Forge1122DynamicConfigSession(
    private val scope: Scope,
    declared: List<Slot>,
    private val gui: GuiCompletion,
) {
    data class Scope(val modId: String, val configId: String?)
    data class Key(val category: String, val name: String)
    data class Slot(
        val key: Key,
        val readRaw: () -> List<String>,
        val command: Forge1122LegacyConfigCommand<*>,
    )
    data class Context(val owner: Scope, val worldRunning: Boolean, val gameRestart: Boolean)
    enum class Destination { PARENT, GAME_RESTART_NOTICE }
    enum class OnResult { DEFAULT, ALLOW, DENY }
    sealed interface Edited {
        data object Unbound : Edited
        data class Result(val value: Forge1122LegacyConfigCommand.Result) : Edited
    }
    data class GuiCompletion(
        val hasChanged: () -> Boolean,
        val saveConfigElements: () -> Boolean,
        val isModLoaded: (String) -> Boolean,
        val dispatchOn: (Context) -> OnResult,
        val dispatchPost: (Context) -> Unit,
        val refreshParent: () -> Unit,
        val chooseDestination: (Destination) -> Unit,
        val reportFailure: (Throwable) -> Unit,
    )

    private val slots = declared.associateBy { it.key }.also { mapping ->
        require(mapping.size == declared.size && scope.modId.isNotBlank()) { "Ambiguous config owner or key" }
    }

    /** Null means no authenticated holder, not an empty list or a default. */
    fun read(owner: Scope, key: Key): List<String>? =
        if (owner == scope) slots[key]?.readRaw?.invoke()?.toList() else null

    fun edit(owner: Scope, key: Key, proposed: Array<String>): Edited {
        val holder = if (owner == scope) slots[key] else null
        return if (holder == null) Edited.Unbound else Edited.Result(holder.command.execute(proposed))
    }

    /**
     * Ordering from the legacy GuiConfig Done handler. An On listener may already save;
     * denying On prevents Post only, not widget saving, On side effects or restart notice.
     * Nested unscoped config pages defer their save to the parent page.
     */
    fun done(owner: Scope, parentIsConfigScreen: Boolean, worldRunning: Boolean): Boolean {
        if (owner != scope) return false
        var destination = Destination.PARENT
        try {
            if ((scope.configId != null || !parentIsConfigScreen) && gui.hasChanged()) {
                val gameRestart = gui.saveConfigElements()
                if (gui.isModLoaded(scope.modId)) {
                    val context = Context(scope, worldRunning, gameRestart)
                    if (gui.dispatchOn(context) != OnResult.DENY) gui.dispatchPost(context)
                    if (gameRestart) destination = Destination.GAME_RESTART_NOTICE
                    if (destination == Destination.GAME_RESTART_NOTICE) gui.chooseDestination(destination)
                    if (parentIsConfigScreen) gui.refreshParent()
                }
            }
        } catch (failure: Throwable) {
            gui.reportFailure(failure)
        }
        if (destination == Destination.PARENT) gui.chooseDestination(destination)
        return true
    }
}
