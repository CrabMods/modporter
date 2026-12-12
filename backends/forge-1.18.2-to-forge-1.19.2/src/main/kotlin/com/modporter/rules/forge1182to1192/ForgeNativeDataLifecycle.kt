package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Explicit pinned stock hook scope. No implicit dispatch permission is granted by an annotation. */
internal class ForgeNativeDataLifecycle(
    val evidence: String,
    val scheduling: Boolean = true,
    val interactions: Boolean = false,
    val notices: Boolean = false
) : ProjectScopedPass {
    override val name = if (interactions) "Forge stock publisher lifecycle" else "Forge native data lifecycle"
    override val order = -3
    companion object {
        const val ownerRule = "forge-native-data-subscriber-event"
        const val providerRule = "forge-native-data-provider-schedule"
        const val noticeRule = "forge-stock-block-use-notice"
        const val interactionRule = "forge-stock-interaction-virtual-world"

        fun describe(rule: String): String = when (rule) {
            noticeRule -> "Preserve server-only non-overlay delivery and the stock fake-player suppression"
            interactionRule -> "Keep the player's virtual world selection for the stock interaction"
            providerRule -> "Enable the provider only inside its original side arm"
            ownerRule -> "Use the verified native GatherDataEvent on the same MOD bus"
            else -> error("Unexpected native publisher site")
        }
    }

    fun rulesFor(old: TypedNativeInteraction.Bundle): List<Pair<TypedNativeDataSchedule.Edit, String>> {
        val data = old.data()
        val clicks = old.clicks()
        val messages = old.notices()
        require((messages != null) == notices)
        if (notices) require(messages != null && messages.edits().size ==
            messages.bindings().size + messages.affected().size)
        val displays = messages?.edits().orEmpty().toSet()
        require((data != null) == scheduling && (clicks != null) == interactions)
        if (scheduling) require(data != null && data.edits().size == data.bindings().size + 1)
        if (interactions) require(clicks != null && clicks.edits().size == clicks.bindings().size)
        val worlds = clicks?.edits().orEmpty().toSet()
        return old.edits().map { edit ->
            val rule = when {
                edit in displays -> noticeRule
                edit in worlds -> interactionRule
                edit.start() == edit.end() -> providerRule
                else -> ownerRule
            }
            edit to rule
        }
    }
    override val registeredRuleIds = buildSet {
        if (scheduling) { add(ownerRule); add(providerRule) }
        if (interactions) add(interactionRule)
        if (notices) add(noticeRule)
    }
    override fun finishProject(projectDir: Path) {}
    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.resolve("src/main/java").toAbsolutePath().normalize()
        if (Files.notExists(root, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        return try {
            require(!notices) { "Stock notice requires the complete original named graph" }
            val cp = NamedResourceClasspath.admit(evidence)
            val graph = freezeNamedJavaGraph(root)
            val old = HistoricJavaAttribution.compile(root, cp.old(), graph, true,
                "Stock publishers require a complete original named Java graph") {
                TypedNativeInteraction.Bundle.inspect(it, false, scheduling, interactions)
            }
            val rules = rulesFor(old).toMap()
            require(rules.size == old.edits().size)
            val changes = mutableListOf<Change>()
            val post = sortedMapOf<String, HistoricJavaAttribution.Postimage>()
            val pending = old.edits().groupBy { it.path() }.toSortedMap().map { (path, edits) ->
                val file = root.resolve(path).normalize()
                require(file.startsWith(root) && root.relativize(file).toString() == path)
                val first = edits.first()
                val before = first.original()
                val after = buildString {
                    var cursor = 0
                    for (edit in edits.sortedBy { it.start() }) {
                        require(edit.sha() == first.sha() && edit.original() == before &&
                            edit.start() >= cursor && edit.end() in edit.start()..before.length)
                        append(before, cursor, edit.start())
                        append(edit.text())
                        val rule = rules.getValue(edit)
                        val message = describe(rule)
                        changes += Change(file, edit.line(), message, before.substring(edit.start(), edit.end()),
                            edit.text(), Confidence.HIGH, rule)
                        cursor = edit.end()
                    }
                    append(before, cursor, before.length)
                }
                post[path] = HistoricJavaAttribution.Postimage(first.sha(), after)
                AtomicOldSourceWrites.Pending(root.relativize(file), before, after)
            }
            val count = NamedJeiTargetBindings.verifyPublishers(cp.target(), old, post)
            require(cp == NamedResourceClasspath.admit(evidence) && freezeNamedJavaGraph(root) == graph) {
                "Named publisher sources or SDK roles changed"
            }
            val notes = listOf(ReportNote("Stock publisher scope",
                "Pinned stock publisher only. Selected callback and provider units have no target errors. " +
                    "Other units still have " + count + " errors at this stage. Custom event subclasses, " +
                    "external callers, rendering and gameplay equivalence are not inferred."))
            if (!write) return PassResult(name, changes, notes = notes, acceptedMatches = changes.map { it.ruleId })
            val result = AtomicOldSourceWrites.commit(root, pending, graph, true)
            val installed = changes.filter { root.relativize(it.file) in result.installed() }
            PassResult(name, installed, errors = result.failures(), notes = notes,
                acceptedMatches = installed.map { it.ruleId })
        } catch (error: Exception) {
            PassResult(name, emptyList(), refusals = listOf(RuleRefusal(
                if (notices) noticeRule else if (interactions) interactionRule else providerRule, root, 1,
                error.message?.takeIf { it.isNotBlank() } ?: "Incomplete native publisher proof")))
        }
    }
}
