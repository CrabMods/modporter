package com.modporter.rules.neoforge1211to2612

import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/**
 * `gamerule` commands in the project's 1.21.1 function files (`data/<namespace>/function/<path>.mcfunction`, the directory
 * 1.21.1 ServerFunctionLibrary loads). 26.1.2 GameRuleCommand (GameRuleCommand.java:15-26) has a `/gamerule` literal only
 * for each registered rule id, so a 1.21.1 vanilla rule name no longer parses: the whole function fails to load and the
 * reload logs an error (lead decision, data round 4: option (a)).
 *
 * Each `gamerule <name> [value]` command line is rewritten with the vanilla GameRuleRegistryFix mapping that 26.1.2 applies to
 * the same rule's saved world value ([Neo2612GameRules.renamed]): the renamed id, and for the rules the fix inverts the
 * inverted value. An integer value outside the 26.1.2 rule's range (the command argument is bounded by it) becomes the bound
 * only where every 1.21.1 consumer is proven to treat both values alike ([BELOW_MINIMUM]) and the project has no reader of the
 * rule, as the fix clamps the saved value the same way. A name of a rule of this mod stays as written: its 1.21.1 name stays a
 * `/gamerule` literal of the same rule (LegacyGameRuleCommandMixin).
 *
 * The command's feedback names the 26.1.2 id with the 26.1.2 value, as vanilla 26.1.2 `/gamerule` does for every rule (each site
 * carries a report note). Everything else fails closed: a rule 26.1.2 dropped or folded, any other rule name, a query of an
 * inverted rule (its feedback and result would be negated), a value without a proven 26.1.2 counterpart, and a `gamerule`
 * command inside another command, a macro line or a continued line.
 */
class Neo2612GameRuleFunctions {
    private val modRules = mutableMapOf<Path, MutableMap<String, String>>()
    private val readers = mutableMapOf<Path, MutableSet<String>>()

    /** A rule of this mod: [legacyId] stays a `/gamerule` literal of the registered rule [id]. */
    fun modRule(project: Path, legacyId: String, id: String) {
        modRules.getOrPut(key(project)) { linkedMapOf() }[legacyId] = id
    }

    /** The project reads (or hooks a consumer of) the 1.21.1 vanilla rule [legacyId] at [site]. */
    fun reader(project: Path, legacyId: String, site: String) {
        readers.getOrPut(key(project)) { linkedSetOf() } += "$legacyId|$site"
    }

    /** Records the project's hooks of a below-minimum consumer named in [source] (a source unit's text). */
    fun scan(project: Path, source: String, site: String) {
        for ((legacyId, proof) in BELOW_MINIMUM) if (proof.consumers.any { source.contains(it) }) reader(project, legacyId, site)
    }

    /**
     * Rewrites the `gamerule` commands of the function files under [root]'s `data` directory; returns one report note per
     * rewritten or kept command. Throws IllegalArgumentException for a command without a proven 26.1.2 form.
     */
    fun migrate(project: Path, root: Path, read: (Path) -> String, update: (Path, String) -> Unit): List<ReportNote> {
        val data = root.resolve("data")
        if (!data.isDirectory()) return emptyList()
        val files = Files.list(data).use { namespaces ->
            namespaces.filter { it.resolve("function").isDirectory() }.sorted().toList().flatMap { namespace ->
                Files.walk(namespace.resolve("function")).use { walk -> walk.filter { it.isRegularFile() && it.extension == "mcfunction" }.sorted().toList() }
            }
        }
        val notes = mutableListOf<ReportNote>()
        for (file in files) {
            val text = read(file)
            if (!COMMAND.containsMatchIn(text)) continue
            val site = runCatching { project.relativize(file) }.getOrDefault(file).toString().replace('\\', '/')
            val lines = text.split("\n")
            var continued = false
            val output = lines.mapIndexed { index, physical ->
                val line = physical.removeSuffix("\r")
                val trimmed = line.trim()
                val where = "`$site:${index + 1}` `$trimmed`"
                val inside = continued
                continued = trimmed.endsWith("\\")
                if (!COMMAND.containsMatchIn(trimmed) || trimmed.startsWith("#") && !inside) return@mapIndexed physical
                require(!inside && !continued) { "$CHANGED: $where continues over several lines, which has no proven rewrite" }
                require(!trimmed.startsWith("$")) { "$CHANGED: $where is a macro line, whose rule name or value is substituted at run time" }
                require(trimmed.startsWith("gamerule ") || trimmed == "gamerule") {
                    "$CHANGED: $where runs gamerule inside another command, which has no proven rewrite"
                }
                val (rewritten, note) = command(project, trimmed, where)
                notes += ReportNote(SECTION, note)
                line.substring(0, line.indexOf(trimmed)) + rewritten + physical.substring(line.length)
            }.joinToString("\n")
            if (output != text) update(file, output)
        }
        return notes
    }

    /** One `gamerule <name> [value]` command: its 26.1.2 text and the site's report note. */
    private fun command(project: Path, command: String, where: String): Pair<String, String> {
        val tokens = command.split(' ')
        require(tokens.size in 2..3 && tokens.none { it.isEmpty() }) { "$CHANGED: $where is not `gamerule <name> [value]` with single spaces" }
        val name = tokens[1]
        val value = tokens.getOrNull(2)
        modRules[key(project)]?.get(name)?.let { id ->
            return command to "$where names this mod's rule $id by its 1.21.1 name, which stays a `/gamerule` literal of that rule with the " +
                "1.21.1 query/set feedback (LegacyGameRuleCommandMixin)"
        }
        UNMAPPED[name]?.let { reason -> throw IllegalArgumentException("$CHANGED: $where names $name, which $reason") }
        val rule = requireNotNull(Neo2612GameRules.renamed(name)) {
            "$CHANGED: $where names no 1.21.1 vanilla rule and no rule of this mod, so its 26.1.2 id is unknown"
        }
        val renamed = "1.21.1 $name (GameRules.java:${rule.line}) is 26.1.2 minecraft:${rule.id} (GameRules.java:${rule.newLine}), renamed by " +
            "GameRuleRegistryFix.java:${rule.fixLine}"
        val feedback = "; the command's feedback names ${rule.id} with the 26.1.2 value, as vanilla 26.1.2 `/gamerule` does for every rule"
        if (value == null) {
            require(!rule.inverted) { "$CHANGED: $where queries $name, which 26.1.2 inverted into minecraft:${rule.id} (GameRuleRegistryFix.java:" +
                "${rule.fixLine}), so the query's feedback and result would be negated" }
            return "gamerule ${rule.id}" to "$where queries $renamed$feedback"
        }
        val target = if (!rule.integer) {
            require(value == "true" || value == "false") { "$CHANGED: $where sets the boolean rule $name to `$value`, which is not a literal true/false" }
            if (rule.inverted) (value != "true").toString() else value
        } else {
            val number = value.takeIf { INTEGER.matches(it) }?.toIntOrNull()
            requireNotNull(number) { "$CHANGED: $where sets the integer rule $name to `$value`, which is not an integer literal" }
            val min = rule.min ?: Int.MIN_VALUE
            val max = rule.max ?: Int.MAX_VALUE
            when {
                number in min..max -> value
                number < min && BELOW_MINIMUM.containsKey(name) -> {
                    val read = readers[key(project)].orEmpty().filter { it.substringBefore('|') == name }.map { it.substringAfter('|') }
                    require(read.isEmpty()) { "$CHANGED: $where sets $name to $number below the 26.1.2 minimum $min, and the project itself reads or hooks " +
                        "the rule (${read.joinToString()}), so the equivalence of both values is not proven for it" }
                    min.toString()
                }
                else -> throw IllegalArgumentException("$CHANGED: $where sets $name to $number, outside the 26.1.2 range $min..$max of minecraft:${rule.id} " +
                    "(GameRules.java:${rule.newLine}), and no proof shows every 1.21.1 consumer treats it like a value in range")
            }
        }
        val rewritten = "gamerule ${rule.id} $target"
        val detail = when {
            rule.inverted -> "; the fix inverts the value (convertBooleanInverted), so `$value` is `$target`"
            target != value -> "; $value is below the 26.1.2 minimum ${rule.min}, written as ${rule.min} because ${BELOW_MINIMUM.getValue(name).evidence}" +
                " and the project neither reads the rule nor hooks its consumer"
            else -> ""
        }
        return rewritten to "$where becomes `$rewritten`: $renamed$detail$feedback"
    }

    /** Evidence that every 1.21.1 consumer treats a value below the 26.1.2 minimum like the minimum; [consumers] name its hooks. */
    private class BelowMinimum(val evidence: String, val consumers: Set<String>)

    private fun key(project: Path) = project.toAbsolutePath().normalize()

    companion object {
        private const val SECTION = "26.1.2 game rule commands"
        private const val CHANGED = "26.1.2 registers /gamerule literals only for registered rule ids (GameRuleCommand.java:15-26), so a 1.21.1 " +
            "function naming a 1.21.1 rule fails to load"
        /** A `gamerule` command at the start of a (macro) line or after `run` (execute, return). */
        private val COMMAND = Regex("(^\\s*\\$?\\s*|\\brun\\s+)gamerule(\\s|$)", RegexOption.MULTILINE)
        private val INTEGER = Regex("-?[0-9]+")
        /** 1.21.1 vanilla rules GameRuleRegistryFix drops or folds into another rule (GameRuleRegistryFix.java:26-45). */
        private val UNMAPPED = mapOf(
            "doFireTick" to "26.1.2 folded with allowFireTicksAwayFromPlayer into the integer fire_spread_radius_around_player " +
                "(GameRuleRegistryFix.java:26-44), whose value depends on both rules",
            "spawnChunkRadius" to "26.1.2 removed (GameRuleRegistryFix.java:41)")
        /**
         * randomTickSpeed: 1.21.1 reads it only in ServerChunkCache.java:358, passing it to ServerLevel#tickChunk, which runs its
         * precipitation checks `for (i < speed)` and random ticks only `if (speed > 0)` (ServerLevel.java:508, :515), and prints it
         * as the ServerWatchdog.java:69 crash report detail (GameTestServer.java:67 sets 0; NeoForge 1.21.1 reads it nowhere).
         * 26.1.2 ServerChunkCache.java:381 / ServerLevel.java:512, :519 do the same with its minimum 0, and GameRuleRegistryFix.java:98
         * clamps a saved value to 0 the same way.
         */
        private val BELOW_MINIMUM = mapOf(
            "randomTickSpeed" to BelowMinimum("1.21.1 reads randomTickSpeed only in ServerChunkCache.java:358, whose ServerLevel#tickChunk runs " +
                "precipitation checks `for (i < speed)` and random ticks only `if (speed > 0)` (ServerLevel.java:508, :515), so every value <= 0 ticks " +
                "nothing, as 26.1.2's minimum 0 does (ServerChunkCache.java:381, ServerLevel.java:512, :519); ServerWatchdog.java:69 prints it only as " +
                "a crash report detail; NeoForge 1.21.1 reads it nowhere; GameRuleRegistryFix.java:98 clamps a saved value to 0 the same way",
                setOf("RULE_RANDOMTICKING", "tickChunk", "randomTickSpeed")))
    }
}
