package com.modporter.rules.backport

import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.platforms.SourceMask
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Path

/**
 * Developer-only declaration projection. A reverse module key is a lookup, NOT proof that an
 * upstream upgrade is reversible. Join two packaged catalogs, keep every scope and exclusion,
 * and keep every proposed edge unresolved until the actual classpaths and consumers are bound.
 * No artifact resolution, build-script execution or writes take place here.
 */
internal object NeoBackportDependencies {
    data class Proposal(val build: PassResult, val reportedLines: Set<Int> = emptySet(),
        val carriesJSpecify: Boolean = false)

    private data class Edge(val scope: String, val coordinate: String, val exclude: Pair<String, String>?)
    private data class Bundle(val repository: String, val source: List<Edge>, val target: List<String>)
    private data class Statement(val edge: Edge, val line: Int, val range: IntRange)
    private data class Block(val repository: String, val rows: List<Statement>, val close: Int)
    private val exact = Regex("""[A-Za-z0-9_.-]+:[A-Za-z0-9_.+-]+:[0-9][A-Za-z0-9_.-]*""")

    private fun document(path: String) = requireNotNull(javaClass.getResourceAsStream(path))
        .bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
    private fun JsonObject.value(key: String) = get(key)?.jsonPrimitive?.content
    private fun JsonObject.rows(key: String) = getValue(key).jsonArray.map { it.jsonObject }

    private val catalog: List<Bundle> by lazy {
        try {
            val modern = document("/rules/neoforge1211to2612/dependencies.json")
            val legacy = document("/mappings/forge2neo/neoforge-deps.json")
            require(modern.value("target") == "neoforge@26.1.2" && legacy.value("targetLoader") == "neoforge" &&
                legacy.value("targetGameVersion") == "1.21.1")
            val pins = modern.rows("pins")
            legacy.rows("dependencies").mapNotNull { group ->
                if (group.value("status") != "available" ||
                    group.keys.any { it in setOf("runtimeArtifactStaging", "removeConfigurations", "replacementFor", "replacementPolicy") })
                    return@mapNotNull null
                val repo = group.value("mavenUrl")?.takeIf { it.startsWith("https://") } ?: return@mapNotNull null
                val rows = group.rows("neoforgeCoords")
                val source = mutableListOf<Edge>()
                val target = mutableListOf<String>()
                for (row in rows) {
                    if (row.keys != setOf("config", "coord")) return@mapNotNull null
                    val scope = row.value("config")?.takeIf { it in setOf("compileOnly", "runtimeOnly") } ?: return@mapNotNull null
                    val old = row.value("coord")?.takeIf(exact::matches) ?: return@mapNotNull null
                    val pin = pins.singleOrNull { it.value("module") == old.substringBeforeLast(':') } ?: return@mapNotNull null
                    val current = pin.value("coordinate")?.takeIf(exact::matches) ?: return@mapNotNull null
                    if (pins.count { it.value("coordinate") == current } != 1 || pin.value("repository") != repo ||
                        pin.value("evidence")?.startsWith("https://") != true || "runtimeDependencies" in pin ||
                        (pin.value("stability") ?: "release") != "release") return@mapNotNull null
                    val exclusion = if (scope == "runtimeOnly" && "runtimeExclusions" in pin) {
                        val ex = pin.rows("runtimeExclusions").singleOrNull() ?: return@mapNotNull null
                        if (ex.value("reason").isNullOrBlank()) return@mapNotNull null
                        (ex.value("group") ?: return@mapNotNull null) to (ex.value("module") ?: return@mapNotNull null)
                    } else null
                    source += Edge(scope, current, exclusion)
                    target += old
                }
                if (source.none { it.scope == "compileOnly" } || source.none { it.scope == "runtimeOnly" } ||
                    source.distinct().size != source.size) null else Bundle(repo, source, target)
            }.distinct()
        } catch (_: IllegalArgumentException) {
            emptyList()
        } catch (_: NoSuchElementException) {
            emptyList()
        } catch (_: java.io.IOException) {
            emptyList()
        }
    }

    private val maven = Regex("""maven\s*\{\s*url\s*=\s*(['"])(https://[A-Za-z0-9_.:/-]+)\1\s*}""")
    private val declaration = Regex(
        """[ \t]*(compileOnly|runtimeOnly)(?:[ \t]+|[ \t]*(\()[ \t]*)(['"])([A-Za-z0-9_:+.-]+)\3[ \t]*(\))?""" +
        """(?:[ \t]*\{[ \t]*exclude\([ \t]*group:[ \t]*(['"])([A-Za-z0-9_.-]+)\6,[ \t]*""" +
        """module:[ \t]*(['"])([A-Za-z0-9_.+-]+)\8[ \t]*\)[ \t]*})?[ \t]*"""
    )

    // One direct block of each kind. Ignore publishing.repositories; never search nested
    // dependencies. This is a restricted literal grammar, not a Gradle ownership assertion.
    private fun statements(script: String): Block? {
        val syntax = SourceMask.mask(script)
        if ('/' in syntax || '\\' in syntax || '\r' in syntax.replace("\r\n", "") ||
            Regex("""\b(includeBuild|buildscript|configurations|dependencySubstitution|resolutionStrategy|apply|allprojects|subprojects)\b""")
                .containsMatchIn(syntax)) return null
        val active = SourceMask.mask(script, literals = false)
        val blocks = mutableMapOf<String, IntRange>()
        var depth = 0
        var start = -1
        var name = ""
        var parens = 0
        val direct = StringBuilder(syntax.length)
        for (i in syntax.indices) {
            if (depth == 0) {
                direct.append(syntax[i])
                if (syntax[i] == '(' || syntax[i] == '[') parens++
                if (syntax[i] == ')' || syntax[i] == ']') parens--
                if (parens < 0) return null
            }
            if (syntax[i] == '{') {
                depth++
                if (depth != 1) continue
                val startOfLine = syntax.lastIndexOf('\n', i) + 1
                if (i - startOfLine > 4096) return null
                val prefix = syntax.substring(startOfLine, i).trim()
                if (prefix == "repositories" || prefix == "dependencies") {
                    if (parens != 0 || prefix in blocks) return null
                    // Do not infer a standalone owner after a dangling assignment, receiver,
                    // line continuation or condition. Require an ordinary block boundary.
                    val previous = syntax.substring(0, startOfLine).lastOrNull { !it.isWhitespace() }
                    if (previous != null && previous != '}') return null
                    start = i + 1
                    name = prefix
                }
            } else if (syntax[i] == '}') {
                if (--depth < 0) return null
                if (depth == 0 && start >= 0) {
                    blocks[name] = start until i
                    start = -1
                }
            }
        }
        if (depth != 0 || parens != 0 || Regex("""\b(if|else|for|while|switch|try|catch|def|class|ext|return)\b""").containsMatchIn(direct) ||
            Regex("""\bdependencies\b""").findAll(syntax).count() != 1) return null
        val repos = active.substring(blocks["repositories"] ?: return null)
        if (repos.length > 16_384) return null
        val urls = maven.findAll(repos).map { it.groupValues[2] }.toList()
        if (urls.isEmpty() || urls.distinct().size != urls.size || maven.replace(repos, "").isNotBlank()) return null
        val range = blocks["dependencies"] ?: return null
        val rows = mutableListOf<Statement>()
        var offset = range.first
        var line = script.take(offset).count { it == '\n' } + 1
        for (part in active.substring(range).split('\n')) {
            if (part.length > 4096) return null
            if (part.isNotBlank()) {
                val match = declaration.matchEntire(part.removeSuffix("\r")) ?: return null
                val g = match.groupValues
                if (g[2].isEmpty() != g[5].isEmpty() || g[2].isEmpty() && g[7].isNotEmpty()) return null
                val pos = requireNotNull(match.groups[4]).range
                val span = offset + pos.first..offset + pos.last
                if (script.substring(span) != g[4]) return null
                val edge = Edge(g[1], g[4], if (g[7].isNotEmpty()) g[7] to g[9] else null)
                rows += Statement(edge, line, span)
            }
            offset += part.length + 1
            line++
        }
        if (Regex("""\b(?:compileOnly|runtimeOnly)\b""").findAll(syntax).count() != rows.size) return null
        return Block(urls.first(), rows, range.last + 1)
    }

    fun propose(root: Path, bootstrap: PassResult): Proposal =
        NeoBackportJSpecify.compose(root, catalogProposal(root, bootstrap)) { statements(it)?.close }

    private fun catalogProposal(root: Path, bootstrap: PassResult): Proposal {
        val unchanged = Proposal(bootstrap)
        if (bootstrap.errors.isNotEmpty() || bootstrap.skipped.isNotEmpty()) return unchanged
        val script = bootstrap.changes.singleOrNull { it.file == root.resolve("build.gradle") } ?: return unchanged
        if (script.before.length > 1_048_576 || !script.before.contains("compileOnly")) return unchanged
        val (repo, rows) = statements(script.before) ?: return unchanged
        val group = catalog.singleOrNull { it.repository == repo && it.source == rows.map(Statement::edge) } ?: return unchanged
        val (nextRepo, nextRows) = statements(script.after) ?: return unchanged
        if (nextRepo != repo || nextRows.map(Statement::edge) != group.source ||
            nextRows.map(Statement::line) != rows.map(Statement::line)) return unchanged
        val out = StringBuilder(script.after)
        for (i in nextRows.indices.reversed()) {
            val span = nextRows[i].range
            out.replace(span.first, span.last + 1, group.target[i])
        }
        val projected = script.copy(after = out.toString(), confidence = Confidence.MEDIUM,
            ruleId = script.ruleId + "+backport-catalog-declarations")
        val pending = rows.mapIndexed { i, row ->
            "build.gradle:" + row.line + ": " + row.edge.scope + " " + row.edge.coordinate + " -> " + group.target[i] +
                (if (row.edge.exclude != null) " (exclusion retained)" else "") +
                ": catalog proposal only; unresolved binary classpath and consumer equivalence"
        }
        return Proposal(bootstrap.copy(changes = bootstrap.changes.map { if (it == script) projected else it },
            skipped = pending), rows.map(Statement::line).toSet())
    }
}
