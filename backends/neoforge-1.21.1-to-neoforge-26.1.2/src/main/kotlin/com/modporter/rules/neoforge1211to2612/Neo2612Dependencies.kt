package com.modporter.rules.neoforge1211to2612

import com.modporter.core.pipeline.ReportNote
import com.modporter.dependencies.PinnedPortCandidate
import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.SourceMask
import com.modporter.platforms.neoforge.ResolvedMissingJar
import com.modporter.platforms.neoforge.ResolvedSourceModule
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Properties
import kotlin.io.path.*

@Serializable private data class DependencyPins(val target: String, val pins: List<DependencyPin>,
    val unavailable: List<UnavailableModule> = emptyList(), val stagedRuntime: List<StagedRuntime> = emptyList())
@Serializable private data class StagedRuntime(val id: String, val sourceCoordinate: String, val sourceSha256: String,
    val sourceBlockSha256: String, val targetSha256: String, val nestedEntries: Map<String, String>)
@Serializable private data class RuntimeExclusion(val group: String, val module: String, val reason: String)
@Serializable private data class DependencyPin(val module: String, val coordinate: String, val repository: String, val evidence: String,
    val stability: String = "release", val note: String = "", val runtimeExclusions: List<RuntimeExclusion> = emptyList(),
    val runtimeDependencies: List<String> = emptyList(), val apiInMainArtifact: Boolean = false,
    val sourceAliases: List<String> = emptyList())
/** A surveyed module with no NeoForge 26.1.2 build: the evidence of the survey, never a rewrite rule. */
@Serializable private data class UnavailableModule(val module: String, val checked: String, val evidence: List<String>, val note: String = "")

/**
 * Versioned upstream pins and surveyed unavailable modules are data. Explicit verified ModPorter candidates
 * remain a separate local catalog. A declaration of a module without a 26.1.2 build is decided by its
 * configuration, the project's references and its guards (see [Neo2612OptionalIntegrations]).
 */
internal class Neo2612Dependencies(target: PlatformCoordinate, candidates: PortCandidateCatalog) {
    class Pin(val module: String, val coordinate: String, val repository: String, val transitive: Boolean = true,
        internal val runtimeExclusions: List<Pair<String, String>> = emptyList(), internal val runtimeDependencies: List<String> = emptyList(),
        val evidence: String, val stability: String, val note: String, val candidate: Boolean,
        val apiInMainArtifact: Boolean = false)
    private class Unavailable(val module: String, val checked: String, val evidence: List<String>, val note: String)

    private val pins: Map<String, Pin>
    private val candidatePins: List<Pair<PinnedPortCandidate, Pin>>
    private val unavailable: Map<String, Unavailable>
    private val stagedRuntime: List<StagedRuntime>
    init {
        val document = Json.decodeFromString<DependencyPins>(requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/dependencies.json"))
            .bufferedReader().use { it.readText() })
        require(document.target == target.toString())
        val sourcePins = document.pins.flatMap { pin ->
            require(pin.sourceAliases.all { it.matches(Regex("[A-Za-z0-9_.-]+:[A-Za-z0-9_.+-]+")) })
            listOf(pin) + pin.sourceAliases.map { pin.copy(module = it, sourceAliases = emptyList()) }
        }
        require(sourcePins.map { it.module }.distinct().size == sourcePins.size)
        require(document.unavailable.map { it.module }.distinct().size == document.unavailable.size)
        require(document.unavailable.none { record -> sourcePins.any { it.module == record.module } }) { "A module is both pinned and unavailable" }
        val upstream = sourcePins.associate { pin ->
            require(pin.evidence.startsWith("https://") && pin.repository.startsWith("https://"))
            require(pin.stability in setOf("release", "beta", "alpha", "snapshot"))
            require(pin.coordinate.split(':').size in 3..4)
            require(!pin.apiInMainArtifact || pin.coordinate.split(':').size == 3)
            require(pin.runtimeExclusions.all { it.group.matches(Regex("[A-Za-z0-9_.-]+")) && it.module.matches(Regex("[A-Za-z0-9_.+-]+")) && it.reason.isNotBlank() })
            pin.module to Pin(pin.module, pin.coordinate, pin.repository, runtimeExclusions = pin.runtimeExclusions.map { it.group to it.module },
                runtimeDependencies = pin.runtimeDependencies,
                evidence = pin.evidence, stability = pin.stability, note = pin.note, candidate = false,
                apiInMainArtifact = pin.apiInMainArtifact)
        }
        val verifiedCandidates = candidates.verifyFor(target)
        val explicit = linkedMapOf<String, Pin>()
        candidatePins = verifiedCandidates.map { candidate ->
            fun toPin(module: String) = Pin(
                module,
                candidate.entry.coordinate,
                candidate.repository.toUri().toASCIIString(),
                candidate.entry.transitive,
                evidence = candidate.entry.validationReceipt,
                stability = "candidate",
                note = "ModPorter port candidate of ${candidate.entry.upstreamUrl}@${candidate.entry.sourceRevision}",
                candidate = true,
                apiInMainArtifact = candidate.entry.apiInMainArtifact
            )
            val primary = toPin(candidate.entry.sourceModule)
            for (module in candidate.entry.sourceModules()) {
                require(module !in explicit) { "Ambiguous port candidate pins for $module on $target" }
                explicit[module] = if (module == candidate.entry.sourceModule) primary else toPin(module)
            }
            candidate to primary
        }
        pins = upstream + explicit
        fun checkClosure(module: String, path: Set<String>) {
            require(module !in path) { "Cyclic runtime dependency pin: ${(path + module).joinToString(" -> ")}" }
            val pin = requireNotNull(pins[module]) { "Unpinned runtime dependency: $module" }
            require(pin.runtimeDependencies.distinct() == pin.runtimeDependencies)
            pin.runtimeDependencies.forEach {
                val child = requireNotNull(pins[it]) { "Unpinned runtime dependency: $it" }
                require(child.transitive && child.runtimeExclusions.isEmpty()) { "Runtime dependency $it needs an explicit settings policy" }
                checkClosure(it, path + module)
            }
        }
        pins.keys.forEach { checkClosure(it, emptySet()) }
        stagedRuntime = document.stagedRuntime
        require(stagedRuntime.map { it.id }.distinct().size == stagedRuntime.size)
        stagedRuntime.forEach { stage ->
            require(stage.id.matches(Regex("[a-z][a-z0-9]*")) && stage.sourceCoordinate.split(':').size == 3)
            require(listOf(stage.sourceSha256, stage.sourceBlockSha256, stage.targetSha256).all { it.matches(Regex("[0-9a-f]{64}")) })
        }
        unavailable = document.unavailable.associate { record ->
            require(record.evidence.isNotEmpty() && record.evidence.all { it.startsWith("https://") } && record.checked.matches(Regex("""\d{4}-\d{2}-\d{2}""")))
            record.module to Unavailable(record.module, record.checked, record.evidence, record.note)
        }
    }

    fun selectsUpstream(module: String, coordinate: String): Boolean =
        pins[module]?.let { !it.candidate && it.coordinate == coordinate } == true

    fun migrateStagedRuntimeArtifacts(source: String): String {
        var result = source
        for (stage in stagedRuntime) {
            val id = Regex.escape(stage.id)
            val marker = "// modporter-runtime-artifact-stage:${stage.id}:"
            if (marker !in result) continue
            val matches = Regex("""(?ms)^// modporter-runtime-artifact-stage:$id:([0-9a-f]{64})\r?\n.*?^// modporter-runtime-artifact-stage:end:$id(?=\r?$)""")
                .findAll(result).toList()
            require(matches.size == 1) { "Missing or ambiguous managed runtime artifact block for ${stage.id}" }
            val block = matches.single()
            if (block.groupValues[1] == stage.targetSha256) continue
            val digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(block.value.replace("\r\n", "\n").toByteArray(Charsets.UTF_8)))
            require(digest == stage.sourceBlockSha256 && block.groupValues[1] == stage.sourceSha256) {
                "Managed runtime artifact staging changed for ${stage.id}"
            }
            val target = pins[stage.sourceCoordinate.substringBeforeLast(':')]
            require(target != null && !target.candidate) { "Missing upstream runtime artifact pin for ${stage.id}" }
            var updated = block.value.replace(stage.sourceCoordinate, target.coordinate)
                .replace(stage.sourceSha256, stage.targetSha256)
                .replace("${stage.id}-${stage.sourceSha256.take(16)}.jar", "${stage.id}-${stage.targetSha256.take(16)}.jar")
            for ((from, to) in stage.nestedEntries) {
                require(from in updated) { "Managed runtime artifact has no entry $from" }
                updated = updated.replace(from, to)
            }
            result = result.replaceRange(block.range, updated)
        }
        return result
    }

    // ---- Script syntax -------------------------------------------------------------------------

    private class Literal(val start: Int, val end: Int, val quote: Char, val triple: Boolean) {
        val contentStart get() = start + if (triple) 3 else 1
        val contentEnd get() = end - if (triple) 3 else 1
    }

    /** String literals outside comments, scanned like [SourceMask]. */
    private fun literals(source: String): List<Literal> {
        val out = mutableListOf<Literal>()
        var i = 0
        while (i < source.length) {
            when {
                source.startsWith("//", i) -> i = source.indexOf('\n', i).let { if (it < 0) source.length else it }
                source.startsWith("/*", i) -> i = source.indexOf("*/", i + 2).let { if (it < 0) source.length else it + 2 }
                source[i] == '"' || source[i] == '\'' -> {
                    val quote = source[i]
                    val triple = source.startsWith("$quote$quote$quote", i)
                    val width = if (triple) 3 else 1
                    val start = i
                    i += width
                    var closed = false
                    while (i < source.length) {
                        if (!triple && source[i] == '\\') i += 2
                        else if (source.startsWith(quote.toString().repeat(width), i)) { i += width; closed = true; break }
                        else i++
                    }
                    if (closed) out += Literal(start, i, quote, triple)
                }
                else -> i++
            }
        }
        return out
    }

    /** One part of a coordinate literal: literal text, or a `${...}`/`$name` placeholder naming a project property. */
    private class Part(val raw: String, val text: String?, val property: String?)

    private fun parts(content: String, interpolating: Boolean, propertyName: (String) -> String?): List<Part> {
        val parts = mutableListOf<Part>()
        val text = StringBuilder()
        val raw = StringBuilder()
        fun flush() { if (raw.isNotEmpty()) { parts += Part(raw.toString(), text.toString(), null); raw.clear(); text.clear() } }
        var i = 0
        while (i < content.length) {
            val c = content[i]
            if (c == '\\' && i + 1 < content.length) { raw.append(c).append(content[i + 1]); text.append(content[i + 1]); i += 2; continue }
            if (interpolating && c == '$' && i + 1 < content.length && content[i + 1] == '{') {
                val close = content.indexOf('}', i + 2)
                if (close < 0) { raw.append(c); text.append(c); i++; continue }
                flush()
                val expression = content.substring(i + 2, close).trim()
                parts += Part(content.substring(i, close + 1), null, propertyName(expression) ?: "\u0000$expression")
                i = close + 1
                continue
            }
            if (interpolating && c == '$' && i + 1 < content.length && (content[i + 1].isLetter() || content[i + 1] == '_')) {
                val match = Regex("""[A-Za-z_][A-Za-z0-9_]*(?:\.[A-Za-z_][A-Za-z0-9_]*)*""").find(content, i + 1)!!
                flush()
                parts += Part("$" + match.value, null, propertyName(match.value) ?: "\u0000${match.value}")
                i = match.range.last + 1
                continue
            }
            raw.append(c); text.append(c); i++
        }
        flush()
        return parts
    }

    private class LocalUse(
        val start: Int,
        val end: Int,
        val indent: String,
        val configuration: String,
        val variable: String,
        val alreadyNonTransitive: Boolean
    )

    private class Declaration(val start: Int, val end: Int, val literal: Literal, val configurations: List<String>, val parts: List<Part>,
        /** One configuration call around the literal, with nothing after it on the line. */
        val simple: Boolean,
        /** The statement occupies whole lines that can be removed. */
        val removable: Boolean,
        val addSyntax: Boolean = false,
        val localUses: List<LocalUse> = emptyList())

    private val configurationName = Regex("""compileOnly|runtimeOnly|implementation|api|compileOnlyApi|localRuntime|localOnlyRuntime|annotationProcessor|modImplementation|modCompileOnly|modRuntimeOnly|modApi|modLocalRuntime|jarJar|platform|enforcedPlatform|[a-z][A-Za-z0-9]*(?:CompileOnly|RuntimeOnly|Implementation|Api|CompileOnlyApi|LocalRuntime|LocalOnlyRuntime|AnnotationProcessor)""")
    private val wrappers = setOf("platform", "enforcedPlatform")
    private fun runtimeOnly(name: String) = name in setOf("runtimeOnly", "localRuntime", "localOnlyRuntime", "modRuntimeOnly", "modLocalRuntime") || name.endsWith("RuntimeOnly") || name.endsWith("LocalRuntime") || name.endsWith("LocalOnlyRuntime")
    private fun compileVisible(name: String) = name in setOf("compileOnly", "implementation", "api", "compileOnlyApi", "modImplementation", "modCompileOnly", "modApi") ||
        Regex("[a-z][A-Za-z0-9]*(?:CompileOnly|Implementation|Api|CompileOnlyApi)").matches(name)

    /** A required mod follows its parent's source set, without adding compile visibility. */
    private fun runtimeConfiguration(name: String): String? = when {
        runtimeOnly(name) -> name
        name == "implementation" || name == "api" -> "runtimeOnly"
        name.endsWith("CompileOnlyApi") || name == "compileOnlyApi" -> null
        name.endsWith("Implementation") -> name.removeSuffix("Implementation") + "RuntimeOnly"
        name.endsWith("Api") -> name.removeSuffix("Api") + "RuntimeOnly"
        else -> null
    }

    private fun runtimeClosure(pin: Pin): List<Pin> {
        val result = linkedMapOf<String, Pin>()
        fun visit(parent: Pin) { parent.runtimeDependencies.forEach { module ->
            if (module !in result) { val child = pins.getValue(module); result[module] = child; visit(child) }
        } }
        visit(pin)
        return result.values.toList()
    }

    private fun matching(code: String, open: Int, opening: Char, closing: Char): Int {
        var depth = 0
        for (i in open until code.length) {
            if (code[i] == opening) depth++ else if (code[i] == closing && --depth == 0) return i
        }
        throw IllegalArgumentException("Unclosed '$opening' in a dependencies block")
    }

    private fun propertyNames(source: String, kotlinDsl: Boolean): (String) -> String? {
        val delegated = if (kotlinDsl) Regex("""\bval\s+([A-Za-z_][A-Za-z0-9_]*)\s*(?::\s*String\s*)?by\s+project\b""").findAll(SourceMask.mask(source, literals = false))
            .map { it.groupValues[1] }.toSet() else emptySet()
        val call = Regex("""^(?:project\.|rootProject\.)?(?:property|findProperty)\(\s*["']([A-Za-z0-9_.]+)["']\s*\)$""")
        val path = Regex("""^(?:project\.|rootProject\.)?([A-Za-z_][A-Za-z0-9_]*)$""")
        val buildSrcConst = Regex("""^([A-Z][A-Za-z0-9_]*\.[A-Z][A-Za-z0-9_]*)$""")
        return { expression ->
            call.matchEntire(expression)?.groupValues?.get(1)
                ?: buildSrcConst.matchEntire(expression)?.takeIf { kotlinDsl }?.let { "buildSrc:${it.groupValues[1]}" }
                ?: path.matchEntire(expression)?.groupValues?.get(1)?.takeIf { !kotlinDsl || it in delegated || expression.startsWith("project.") || expression.startsWith("rootProject.") }
        }
    }

    /** Groovy builds can bind one Maven coordinate to a local and use it for
     * both compileOnly and runtimeOnly. Keep the local and both uses intact.
     * Never treat this assignment as a removable dependency statement. */
    private fun localCoordinate(source: String, code: String, block: IntRange, literal: Literal): Declaration? {
        val start = code.lastIndexOf('\n', literal.start - 1) + 1
        val binding = Regex("""[ \t]*def[ \t]+([a-zA-Z_][a-zA-Z0-9_]*)[ \t]*=[ \t]*""")
            .matchEntire(code.substring(start, literal.start)) ?: return null
        val name = binding.groupValues[1]
        val tail = code.indexOf('\n', literal.end).takeIf { it in block } ?: return null
        if (literal.triple || code.substring(literal.end, tail).trim().trimEnd(';').isNotEmpty()) return null
        val uses = Regex("""(?m)^([ \t]*)(compileOnly|runtimeOnly)(?:[ \t]+$name|\([ \t]*$name[ \t]*\)(?:[ \t]*\{[ \t]*(?:transitive[ \t]*=[ \t]*false|setTransitive[ \t]*\([ \t]*false[ \t]*\))[ \t]*;?[ \t]*\})?)[ \t]*;?[ \t]*\r?$""")
            .findAll(code).filter { it.range.first > tail && it.range.last in block }.toList()
        val roles = uses.map { it.groupValues[2] }
        if (roles.size != 2 || roles.toSet() != setOf("compileOnly", "runtimeOnly")) return null
        val references = Regex("""(?<![\w])$name(?![\w])""").findAll(SourceMask.mask(source, literals = false)).toList()
        if (references.size != 3 || code.substring(tail, uses.first().range.first).isNotBlank() ||
            code.substring(uses.first().range.last + 1, uses.last().range.first).isNotBlank()) return null
        val components = parts(source.substring(literal.contentStart, literal.contentEnd), literal.quote == '"', propertyNames(source, false))
        if (segments(components).size != 3) return null
        val localUses = uses.map { match ->
            var useEnd = match.range.last + 1
            while (useEnd > match.range.first && source[useEnd - 1] == '\r') useEnd--
            val useText = source.substring(match.range.first, useEnd)
            LocalUse(
                start = match.range.first,
                end = useEnd,
                indent = match.groupValues[1],
                configuration = match.groupValues[2],
                variable = name,
                alreadyNonTransitive = useText.contains('{')
            )
        }
        return Declaration(start, literal.end, literal, roles, components, simple = false, removable = false, localUses = localUses)
    }

    private fun declarations(source: String, blocks: List<IntRange>, kotlinDsl: Boolean): List<Declaration> {
        val code = SourceMask.mask(source)
        val names = propertyNames(source, kotlinDsl)
        val out = mutableListOf<Declaration>()
        val stringLiterals = literals(source)
        for (literal in stringLiterals) {
            val block = blocks.firstOrNull { literal.start in it } ?: continue
            if (!kotlinDsl && !literal.triple) {
                val local = localCoordinate(source, code, block, literal)
                if (local != null) { out += local; continue }
            }
            var i = literal.start - 1
            fun skipSpace(newlines: Boolean) { while (i >= 0 && (code[i] == ' ' || code[i] == '\t' || (newlines && (code[i] == '\n' || code[i] == '\r')))) i-- }
            fun identifier(): Pair<String, Int>? {
                val end = i + 1
                while (i >= 0 && (code[i].isLetterOrDigit() || code[i] == '_')) i--
                return if (i + 1 < end) code.substring(i + 1, end) to i + 1 else null
            }
            val calls = mutableListOf<Pair<String, Int>>()
            var commandSyntax = false
            var addSyntax = false
            while (true) {
                skipSpace(newlines = true)
                if (i >= 0 && code[i] == ',') {
                    val comma = i
                    val config = stringLiterals.lastOrNull { it.end <= comma } ?: break
                    if (code.substring(config.end, comma).isNotBlank() || config.triple) break
                    val name = source.substring(config.contentStart, config.contentEnd)
                    if (!configurationName.matches(name) || name in wrappers) break
                    i = config.start - 1; skipSpace(newlines = true)
                    if (i < 0 || code[i] != '(') break
                    i--; skipSpace(newlines = true)
                    val call = identifier() ?: break
                    if (call.first != "add") break
                    calls += name to call.second
                    addSyntax = true
                    break
                }
                if (i >= 0 && code[i] == '(') { i--; skipSpace(newlines = true); calls += identifier() ?: break; continue }
                if (calls.isEmpty() && i + 1 < literal.start && (code[i + 1] == ' ' || code[i + 1] == '\t')) {
                    identifier()?.let { calls += it; commandSyntax = true }
                }
                break
            }
            if (calls.isEmpty() || calls.any { !configurationName.matches(it.first) }) continue
            val (outer, start) = calls.last()
            var before = start - 1
            while (before >= 0 && (code[before] == ' ' || code[before] == '\t')) before--
            if (before >= 0 && code[before] !in "\n\r{;") continue
            var end: Int
            if (commandSyntax) end = literal.end
            else {
                var p = start + if (addSyntax) 3 else outer.length
                while (p < code.length && code[p].isWhitespace()) p++
                if (p >= code.length || code[p] != '(') continue
                end = matching(code, p, '(', ')') + 1
            }
            var q = end
            while (q < code.length && (code[q] == ' ' || code[q] == '\t')) q++
            if (q < code.length && code[q] == '{') { end = matching(code, q, '{', '}') + 1; q = end }
            while (q < code.length && (code[q] == ' ' || code[q] == '\t' || code[q] == ';')) q++
            val lineEnds = q >= code.length || code[q] == '\n' || code[q] == '\r'
            val content = source.substring(literal.contentStart, literal.contentEnd)
            val parts = parts(content, literal.quote == '"', names)
            val innerClosure = !commandSyntax && code.substring(literal.end, end).trim().trimEnd(')').trim().isNotEmpty()
            out += Declaration(start, end, literal, calls.reversed().map { it.first }, parts,
                simple = calls.size == 1 && !innerClosure && lineEnds, removable = lineEnds, addSyntax = addSyntax)
        }
        return out
    }

    private class FileDeclaration(
        val start: Int,
        val end: Int,
        val configuration: String,
        val path: String,
        val quote: Char
    )

    /** Simple single-file local JAR dependency declarations: `<config> files('...jar')` or `<config>(files("...jar"))`. */
    private fun fileDeclarations(source: String, blocks: List<IntRange>): List<FileDeclaration> {
        val code = SourceMask.mask(source)
        val stringLiterals = literals(source)
        val out = mutableListOf<FileDeclaration>()
        for (literal in stringLiterals) {
            if (literal.triple) continue
            val block = blocks.firstOrNull { literal.start in it } ?: continue
            val path = source.substring(literal.contentStart, literal.contentEnd)
            if (!path.endsWith(".jar", ignoreCase = true) || path.contains('$')) continue
            var i = literal.start - 1
            while (i >= 0 && code[i].isWhitespace()) i--
            if (i < 0 || code[i] != '(') continue
            val filesOpen = i
            val filesClose = runCatching { matching(code, filesOpen, '(', ')') }.getOrNull() ?: continue
            if (code.substring(literal.end, filesClose).isNotBlank()) continue
            i = filesOpen - 1
            while (i >= 0 && code[i].isWhitespace()) i--
            val fnEnd = i + 1
            while (i >= 0 && (code[i].isLetterOrDigit() || code[i] == '_')) i--
            if (code.substring(i + 1, fnEnd) != "files") continue
            while (i >= 0 && code[i].isWhitespace()) i--
            val parenWrapped = i >= 0 && code[i] == '('
            val outerOpen = if (parenWrapped) i else -1
            if (parenWrapped) {
                i--
                while (i >= 0 && code[i].isWhitespace()) i--
            }
            val cfgEnd = i + 1
            while (i >= 0 && (code[i].isLetterOrDigit() || code[i] == '_')) i--
            val cfgStart = i + 1
            val cfg = code.substring(cfgStart, cfgEnd)
            if (!configurationName.matches(cfg) || cfg in wrappers) continue
            var before = cfgStart - 1
            while (before >= 0 && (code[before] == ' ' || code[before] == '\t')) before--
            if (before >= 0 && code[before] !in "\n\r{;") continue
            val end = if (parenWrapped) {
                val outerClose = runCatching { matching(code, outerOpen, '(', ')') }.getOrNull() ?: continue
                if (code.substring(filesClose + 1, outerClose).isNotBlank()) continue
                outerClose + 1
            } else {
                filesClose + 1
            }
            if (cfgStart !in block || end - 1 !in block) continue
            var q = end
            while (q < code.length && (code[q] == ' ' || code[q] == '\t' || code[q] == ';')) q++
            if (q < code.length && code[q] != '\n' && code[q] != '\r') continue
            out += FileDeclaration(cfgStart, end, cfg, path, literal.quote)
        }
        return out
    }

    private fun matchLocalJarCandidate(
        scriptFile: Path?,
        mod: Path,
        jarPath: String,
        tomlDeps: Map<String, String>,
        javaImports: Set<String>
    ): Pair<PinnedPortCandidate?, String?> {
        if (candidatePins.isEmpty()) return null to null
        val resolved = scriptFile?.let { runCatching { it.parent.resolve(jarPath).normalize() }.getOrNull() }
        val localModIds = if (resolved != null && resolved.isRegularFile()) {
            runCatching { Neo2612OptionalIntegrations.modIds(resolved) }.getOrDefault(emptySet())
                .filter { it !in setOf("minecraft", "neoforge") }.toSet()
        } else emptySet()
        val fileName = jarPath.substringAfterLast('/').substringAfterLast('\\')
        val stem = fileName.lowercase().removeSuffix(".jar").replace(Regex("[-_]\\d.*$"), "").replace(Regex("[^a-z0-9]"), "")
        val matches = candidatePins.filter { (candidate, _) ->
            val candIds = runCatching { Neo2612OptionalIntegrations.modIds(candidate.artifact) }.getOrDefault(emptySet())
                .filter { it !in setOf("minecraft", "neoforge") }.toSet()
            if (localModIds.isNotEmpty()) {
                localModIds.any { it in candIds }
            } else {
                val stemMatches = stem.isNotEmpty() && candIds.any { it.lowercase().replace(Regex("[^a-z0-9]"), "") == stem }
                val corroborated = candIds.any { it in tomlDeps } ||
                    candidate.entry.packagePrefixes.any { prefix -> javaImports.any { imp -> imp.startsWith(prefix) } }
                stemMatches && corroborated
            }
        }
        return when (matches.size) {
            0 -> null to null
            1 -> matches.single().first to null
            else -> null to "Ambiguous port candidate match for local JAR `$jarPath`: ${matches.joinToString { it.first.entry.coordinate }}"
        }
    }

    /**
     * When a 1.21.1 project declares a relative local sibling JAR (for example `files('../Lib/build/libs/lib-1.21.1.jar')`)
     * that is absent from the copied migration worktree, resolve it fail-closed against the verified port catalog.
     * Prefer the candidate receipt's SHA-256-verified 1.21.1 input archive when present; otherwise use the verified candidate JAR.
     */
    fun resolveMissingSourceClasspathJar(mod: Path, missingJar: Path): ResolvedMissingJar? {
        if (candidatePins.isEmpty()) return null
        val toml = dependencyTypes(mod)
        val imports = importedPrefixes(mod)
        val (matched, err) = matchLocalJarCandidate(null, mod, missingJar.fileName.toString(), toml, imports)
        if (err != null) throw IllegalArgumentException(err)
        if (matched == null) return null
        val inputArchive = verifiedReceiptInputArchive(matched.receipt)
        val resolvedFile = inputArchive ?: matched.artifact
        val sourceGroup = matched.entry.sourceModule.substringBefore(':')
        val sourceArtifact = matched.entry.sourceModule.substringAfter(':')
        val version = matched.entry.coordinate.substringAfterLast(':')
        return ResolvedMissingJar(
            file = resolvedFile,
            sourceModule = ResolvedSourceModule(sourceGroup, sourceArtifact, version, resolvedFile, "compileClasspath")
        )
    }

    private fun verifiedReceiptInputArchive(receipt: Path): Path? {
        val root = runCatching { Json.parseToJsonElement(receipt.readText()).jsonObject }.getOrNull() ?: return null
        val archive = (root["licenseCarryOver"] as? kotlinx.serialization.json.JsonObject)
            ?.get("inputArchive") as? kotlinx.serialization.json.JsonObject ?: return null
        val pathStr = archive["path"]?.jsonPrimitive?.content ?: return null
        val expectedSha = archive["sha256"]?.jsonPrimitive?.content?.lowercase() ?: return null
        val file = runCatching { Path.of(pathStr) }.getOrNull() ?: return null
        if (!file.isRegularFile()) return null
        val actualSha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(file.readBytes()))
        return if (actualSha == expectedSha) file else null
    }

    private fun importedPrefixes(mod: Path): Set<String> {
        val src = mod.resolve("src")
        if (!src.isDirectory()) return emptySet()
        val out = linkedSetOf<String>()
        val rx = Regex("""(?m)^\s*import\s+(?:static\s+)?([A-Za-z_][A-Za-z0-9_.]*);""")
        Files.walk(src).use { paths ->
            paths.filter { it.isRegularFile() && it.extension == "java" }.forEach { file ->
                val text = runCatching { file.readText() }.getOrNull() ?: return@forEach
                rx.findAll(text).forEach { out += it.groupValues[1] }
            }
        }
        return out
    }

    // ---- Coordinates -------------------------------------------------------------------------

    private fun segments(parts: List<Part>): List<List<Part>> {
        val segments = mutableListOf(mutableListOf<Part>())
        for (part in parts) {
            if (part.text == null) { segments.last() += part; continue }
            val pieces = part.text.split(':')
            val rawPieces = part.raw.split(':')
            if (pieces.size != rawPieces.size) { segments.last() += part; continue }
            pieces.forEachIndexed { index, piece ->
                if (index > 0) segments += mutableListOf<Part>()
                if (piece.isNotEmpty()) segments.last() += Part(rawPieces[index], piece, null)
            }
        }
        return segments
    }

    private fun value(segment: List<Part>, properties: Map<String, String>): String? {
        val out = StringBuilder()
        for (part in segment) out.append(part.text ?: properties[part.property] ?: return null)
        return out.toString()
    }

    private fun module(parts: List<Part>, properties: Map<String, String>): String? {
        val segments = segments(parts)
        if (segments.size !in 3..4) return null
        val group = value(segments[0], properties) ?: return null
        val artifact = value(segments[1], properties) ?: return null
        if (!Regex("[A-Za-z0-9_.-]+").matches(group) || !Regex("[A-Za-z0-9_.+-]+").matches(artifact)) return null
        return "$group:$artifact"
    }

    private fun selectsExtension(declaration: Declaration, properties: Map<String, String>) =
        segments(declaration.parts).any { value(it, properties)?.contains('@') == true }

    private class Rewrite(val edits: List<Pair<IntRange, String>>, val assignments: Map<String, String>, val coordinate: String, val version: String,
        val sourceVersion: String?, val errors: List<String>)

    /** The literal and version-constraint edits that pin [declaration], solving its property placeholders where the template can express the pin. */
    private fun rewrite(source: String, declaration: Declaration, pin: Pin, properties: Map<String, String>, final: Map<String, String>?,
        managed: Map<String, String?> = emptyMap()): Rewrite {
        val errors = mutableListOf<String>()
        val template = segments(declaration.parts)
        val target = pin.coordinate.split(':')
        val sourceClassifier = template.getOrNull(3)
        val targetSegments = target.take(3).toMutableList()
        val output = mutableListOf<String>()
        val assignments = linkedMapOf<String, String>()
        for (index in 0 until 3) {
            val segment = template[index]
            val wanted = targetSegments[index]
            val placeholders = segment.filter { it.text == null }
            if (placeholders.isEmpty() || placeholders.any { it.property!!.startsWith("\u0000") || it.property.startsWith("buildSrc:") || (it.property in managed && managed[it.property] == null) }) { output += wanted; continue }
            if (placeholders.none { it.property in managed && managed[it.property] != properties[it.property] } && value(segment, properties) == wanted) {
                output += segment.joinToString("") { it.raw }
                segment.filter { it.text == null }.forEach { assignments[it.property!!] = properties.getValue(it.property!!) }
                continue
            }
            // Solve the placeholders against the pinned segment: the same property always takes the same value,
            // while build-profile managed properties keep their fixed 26.1.2 values (forcing mismatching shapes literal).
            val groups = linkedMapOf<String, Int>()
            val pattern = StringBuilder("^")
            for (part in segment) {
                if (part.text != null) pattern.append(Regex.escape(part.text))
                else if (part.property in managed) pattern.append(Regex.escape(managed.getValue(part.property!!)!!))
                else if (part.property in groups) pattern.append("\\${groups[part.property]}")
                else { groups[part.property!!] = groups.size + 1; pattern.append("(.+?)") }
            }
            pattern.append("$")
            val match = Regex(pattern.toString()).matchEntire(wanted)
            if (match == null) { output += wanted; continue } // The template cannot express the pinned shape: the segment becomes literal.
            groups.forEach { (property, group) -> assignments[property] = match.groupValues[group] }
            output += segment.joinToString("") { it.raw }
        }
        val classifier = when {
            target.size == 4 && sourceClassifier != null && value(sourceClassifier, properties) != target[3] -> {
                errors += "the pin ${pin.coordinate} and the declaration select different classifiers"; null
            }
            target.size == 4 -> target[3]
            pin.apiInMainArtifact && sourceClassifier != null && value(sourceClassifier, properties) == "api" &&
                declaration.configurations.all { it.endsWith("CompileOnly") || it.endsWith("CompileOnlyApi") ||
                    it in setOf("compileOnly", "compileOnlyApi") } -> null
            sourceClassifier != null -> sourceClassifier.joinToString("") { it.raw }
            else -> null
        }
        val literalText = (output + listOfNotNull(classifier)).joinToString(":")
        val edits = mutableListOf<Pair<IntRange, String>>()
        if (literalText != source.substring(declaration.literal.contentStart, declaration.literal.contentEnd)) {
            edits += (declaration.literal.contentStart until declaration.literal.contentEnd) to literalText
        }
        val sourceVersion = value(template[2], properties)
        val version = targetSegments[2]
        if (final != null) {
            // Version constraints of the same declaration must keep selecting the pinned version.
            val code = SourceMask.mask(source)
            val visible = SourceMask.mask(source, literals = false)
            val block = Regex("""\bversion\s*\{""").find(code.substring(0, declaration.end), declaration.literal.end)
            if (block != null) {
                val open = block.range.last
                val close = matching(code, open, '{', '}')
                // Structure comes from the masked code; constraint arguments are read from the literals.
                val body = visible.substring(open + 1, close)
                val constraint = Regex("""\b(strictly|require|prefer|reject|because)\b\s*\(?\s*""")
                val statements = body.split('\n', ';').filter { it.isNotBlank() }
                if (statements.any { !constraint.containsMatchIn(it) }) errors += "unsupported version constraint in `${source.substring(open + 1, close).trim()}`"
                for (match in constraint.findAll(body)) {
                    val kind = match.groupValues[1]
                    val at = open + 1 + match.range.last + 1
                    val literal = literals(source).firstOrNull { it.start == at }
                    val argument: String? = when {
                        literal != null -> parts(source.substring(literal.contentStart, literal.contentEnd), literal.quote == '"', propertyNames(source, false))
                            .joinToString("") { it.text ?: final[it.property] ?: "\u0000" }
                        else -> Regex("""[A-Za-z_][A-Za-z0-9_.]*""").find(visible, at)?.takeIf { it.range.first == at }?.value?.let { name ->
                            propertyNames(source, false)(name)?.let { final[it] } }
                    }
                    if (kind == "because") continue
                    if (kind == "reject" || argument == null || argument.contains('\u0000')) { errors += "cannot prove the `$kind` constraint selects $version"; continue }
                    val range = argument.startsWith("[") || argument.startsWith("(") || argument.endsWith("]") || argument.endsWith(")") || argument.contains(',')
                    when {
                        range && kind != "prefer" -> if (!GradleVersions.inRange(version, argument)) errors += "`$kind \"$argument\"` excludes the pinned version $version"
                        argument == version -> Unit
                        literal != null && argument == sourceVersion -> edits += (literal.contentStart until literal.contentEnd) to version
                        else -> errors += "`$kind $argument` does not select the pinned version $version"
                    }
                }
            }
        }
        return Rewrite(edits, assignments, (target.take(3) + listOfNotNull(classifier?.let { c -> if (target.size == 4) c else sourceClassifier?.let { value(it, properties) } })).joinToString(":"),
            version, sourceVersion, errors)
    }

    // ---- Plan ----------------------------------------------------------------------------------

    sealed interface Decision
    class Pinned(val pin: Pin) : Decision
    class Dropped(val reason: String) : Decision

    class Plan(
        internal val decisions: Map<String, Decision>,
        val sourceProperties: Map<String, String>,
        val propertyUpdates: Map<String, String>,
        val sourceEdits: Map<Path, String>,
        val deletions: Set<Path>,
        val errors: List<String>,
        val notes: List<ReportNote>,
        /** Accepted 1.21.1 outputs of skipped data generator statements, carried as static resources. */
        val carried: List<Neo2612CarriedOutputs.Output> = emptyList(),
        internal val managedProperties: Map<String, String?> = emptyMap(),
        internal val filePins: Map<String, Pin> = emptyMap()
    ) {
        val finalProperties get() = sourceProperties + propertyUpdates
    }

    private class Script(val file: Path, val text: String, val kotlinDsl: Boolean, val declarations: List<Declaration>)

    fun properties(modules: List<Path>): Map<String, String> {
        val properties = linkedMapOf<String, String>()
        modules.map { it.resolve("gradle.properties") }.filter { it.isRegularFile() }.forEach { file ->
            Properties().apply { file.inputStream().use { load(it) } }.forEach { (key, value) -> properties[key.toString()] = value.toString().trim() }
        }
        modules.map { it.resolve("buildSrc/src/main/kotlin") }.filter { it.isDirectory() }.distinct().forEach { dir ->
            Files.walk(dir).use { paths ->
                paths.filter { it.isRegularFile() && it.extension == "kt" }.forEach { file ->
                    val code = SourceMask.mask(file.readText(), literals = false)
                    for (obj in Regex("""\bobject\s+([A-Z][A-Za-z0-9_]*)\s*\{""").findAll(code)) {
                        var depth = 1
                        var end = obj.range.last + 1
                        while (end < code.length && depth > 0) when (code[end++]) { '{' -> depth++; '}' -> depth-- }
                        val body = code.substring(obj.range.last + 1, (end - 1).coerceAtLeast(obj.range.last + 1))
                        for (decl in Regex("""\bconst\s+val\s+([A-Z][A-Za-z0-9_]*)\s*(?::\s*String\s*)?=\s*"([^"\r\n]*)" """.trim()).findAll(body)) {
                            properties["buildSrc:${obj.groupValues[1]}.${decl.groupValues[1]}"] = decl.groupValues[2]
                        }
                    }
                }
            }
        }
        return properties
    }

    private fun scripts(modules: List<Path>, blocks: (String) -> List<IntRange>) = modules.flatMap { dir ->
        listOf("build.gradle", "build.gradle.kts").map { dir.resolve(it) }.filter { it.isRegularFile() }
    }.distinct().map { file ->
        val text = file.readText()
        Script(file, text, file.name.endsWith(".kts"), declarations(text, blocks(text), file.name.endsWith(".kts")))
    }

    /** Whether the build of the mod [module] declares a module whose decision needs the resolved 1.21.1 artifacts. */
    fun needsSourceEvidence(module: Path): Boolean = runCatching {
        val root = module.parent?.takeIf { parent -> listOf("settings.gradle", "settings.gradle.kts").any { parent.resolve(it).isRegularFile() } }
        needsSourceEvidence(listOfNotNull(root, module).distinct()) { source ->
            val code = SourceMask.mask(source)
            Regex("""\bdependencies\s*\{""").findAll(code).map { it.range.first..matching(code, it.range.last, '{', '}') }.toList()
        }
    }.getOrDefault(true)

    private fun needsSourceEvidence(modules: List<Path>, blocks: (String) -> List<IntRange>): Boolean {
        val properties = properties(modules)
        return scripts(modules, blocks).any { script -> script.declarations.any { declaration ->
            val module = module(declaration.parts, properties)
            module != null && !module.startsWith("net.neoforged:") && module !in pins
        } }
    }

    /** Mod id -> dependency type ("required", "optional", ...; "?" when not literal) declared by the project's mods.toml. */
    private fun dependencyTypes(module: Path): Map<String, String> {
        val types = linkedMapOf<String, String>()
        listOf("resources", "templates").flatMap { root -> listOf("neoforge.mods.toml", "mods.toml").map { module.resolve("src/main/$root/META-INF/$it") } }
            .filter { it.isRegularFile() }.forEach { file ->
                Neo2612OptionalIntegrations.tomlTables(file.readText()).filter { it.first.startsWith("[[dependencies.") }.forEach { (_, body) ->
                    fun key(name: String) = Regex("""(?m)^\s*$name\s*=\s*(.+?)\s*(?:#.*)?$""").find(body)?.groupValues?.get(1)
                    val modId = key("modId")?.let { Regex("""^["']([^"'$]+)["']$""").matchEntire(it)?.groupValues?.get(1) } ?: return@forEach
                    val type = key("type")?.let { Regex("""^["']([a-z]+)["']$""").matchEntire(it)?.groupValues?.get(1) ?: "?" }
                        ?: key("mandatory")?.let { if (it == "true") "required" else if (it == "false") "optional" else "?" } ?: "required"
                    types[modId] = if (types[modId] == "required" || type == "required") "required" else if (type == "?" || types[modId] == "?") "?" else type
                }
            }
        return types
    }

    /**
     * Decide every declared module: pin it, drop it, exclude its optional integration, or fail closed.
     * [managed] maps the gradle properties the build profile itself rewrites to their target values.
     */
    fun plan(root: Path, modules: List<Path>, mod: Path, blocks: (String) -> List<IntRange>, evidence: List<ResolvedSourceModule>,
        managed: Map<String, String?>): Plan {
        val errors = mutableListOf<String>()
        val notes = mutableListOf<ReportNote>()
        val properties = properties(modules)
        val scripts = scripts(modules, blocks)
        val declared = scripts.flatMap { script -> script.declarations.mapNotNull { d -> module(d.parts, properties)?.let { Triple(script, d, it) } } }
        val decisions = linkedMapOf<String, Decision>()
        val absent = linkedMapOf<String, List<Triple<Script, Declaration, String>>>()
        val rootPath = root.toAbsolutePath().normalize()
        fun jarsOf(module: String) = evidence.filter { it.key == module }.map { it.file }.distinct()
        for ((module, list) in declared.groupBy { it.third }) {
            if (module.startsWith("net.neoforged:")) continue
            pins[module]?.let { decisions[module] = Pinned(it); return@let }
            if (module in decisions) continue
            if (module in unavailable) { absent[module] = list; continue }
            // An unrecorded module that is itself a mod (outside the project's own files) has no proven 26.1.2 decision.
            val jars = jarsOf(module).filterNot { it.startsWith(rootPath) }
            val ids = jars.flatMap { Neo2612OptionalIntegrations.modIds(it) }.filter { it !in setOf("minecraft", "neoforge") }.toSet()
            if (ids.isNotEmpty()) errors += "No NeoForge 26.1.2 decision is recorded for $module (mods ${ids.joinToString()}): pin a 26.1.2 build or record the survey that found none"
        }

        // The no-build policy.
        val toml = dependencyTypes(mod)
        val filePins = linkedMapOf<String, Pin>()
        if (candidatePins.isNotEmpty()) {
            val fileDecls = scripts.flatMap { script ->
                fileDeclarations(script.text, blocks(script.text)).map { script to it }
            }
            if (fileDecls.isNotEmpty()) {
                val imports = importedPrefixes(mod)
                for ((script, decl) in fileDecls) {
                    val (matched, err) = matchLocalJarCandidate(script.file, mod, decl.path, toml, imports)
                    if (err != null) {
                        errors += "${script.file.fileName}:${lineOf(script.text, decl.start)}: $err"
                        continue
                    }
                    if (matched != null) {
                        val pin = pins.getValue(matched.entry.sourceModule)
                        filePins[decl.path] = pin
                        decisions.putIfAbsent(matched.entry.sourceModule, Pinned(pin))
                        notes += ReportNote("Pinned dependencies", "local file `${decl.path}` -> `${pin.coordinate}` (port candidate; ${pin.repository}; evidence ${pin.evidence})")
                    }
                }
            }
        }
        val guardIds = linkedSetOf<String>()
        val compileModules = mutableListOf<Neo2612OptionalIntegrations.Dependency>()
        val described = linkedMapOf<String, String>()
        for ((module, list) in absent) {
            val record = unavailable.getValue(module)
            val configurations = list.flatMap { it.second.configurations }.filter { it !in wrappers }
            val jars = jarsOf(module)
            val ids = jars.flatMap { Neo2612OptionalIntegrations.modIds(it) }.toSet()
            guardIds += ids
            val survey = "no NeoForge 26.1.2 build (survey ${record.checked}: ${record.evidence.joinToString(" ")}${if (record.note.isNotEmpty()) "; ${record.note}" else ""})"
            described[module] = survey
            val where = list.joinToString { "${it.first.file.fileName}:${lineOf(it.first.text, it.second.start)} ${it.second.configurations.joinToString("(")}" }
            when {
                "jarJar" in configurations -> errors += "$module is packaged with jarJar ($where) but has $survey"
                configurations.any { !runtimeOnly(it) && !compileVisible(it) && it != "jarJar" } ->
                    errors += "$module is declared in ${configurations.filter { !runtimeOnly(it) && !compileVisible(it) }.joinToString()} ($where), which this policy cannot prove; it has $survey"
                jars.isEmpty() -> errors += "$module ($where) has $survey; deciding it needs its resolved 1.21.1 artifact (run port with dependency resolution)"
                ids.any { toml[it] == "required" || toml[it] == "?" } ->
                    errors += "$module is a required dependency (mods.toml ${ids.filter { it in toml }.joinToString { "$it=${toml[it]}" }}) and has $survey"
                configurations.none { compileVisible(it) } -> {
                    decisions[module] = Dropped("development runtime only (${configurations.distinct().joinToString()}); it does not affect the built artifact")
                }
                else -> compileModules += Neo2612OptionalIntegrations.Dependency(module, jars, ids)
            }
        }
        var sourceEdits: Map<Path, String> = emptyMap()
        var deletions: Set<Path> = emptySet()
        var carried: List<Neo2612CarriedOutputs.Output> = emptyList()
        // A component that only removed declarations bring in leaves the classpath with them: its types are theirs.
        fun leaves(module: ResolvedSourceModule) = module.key in absent || (module.introducedBy.isNotEmpty() && module.introducedBy.all { it in absent })
        compileModules.replaceAll { dependency ->
            Neo2612OptionalIntegrations.Dependency(dependency.module, dependency.jars, dependency.modIds, evidence.filter {
                it.key !in absent && dependency.module in it.introducedBy && leaves(it)
            }.map { it.file }.distinct())
        }
        if (compileModules.isNotEmpty() && errors.none { error -> compileModules.any { error.startsWith(it.module) } }) {
            val other = evidence.filterNot { leaves(it) }.map { it.file }.distinct()
            val result = try {
                Neo2612OptionalIntegrations(mod).analyze(compileModules, other, guardIds)
            } catch (failure: IllegalArgumentException) {
                errors += "Cannot analyse optional integrations: ${failure.message}"; null
            }
            if (result != null) {
                errors += result.errors.map { "Optional integration without a 26.1.2 build cannot be excluded: $it" }
                sourceEdits = result.edits
                deletions = result.deletions
                carried = result.carried
                for (dependency in compileModules) {
                    val configurations = absent.getValue(dependency.module).flatMap { it.second.configurations }.distinct().joinToString()
                    val jars = dependency.jars.joinToString { "${it.fileName} sha256 ${Neo2612OptionalIntegrations.sha256(it).take(16)}" }
                    if (dependency.module in result.unreferenced) {
                        decisions[dependency.module] = Dropped("$configurations; no project source or resource names a type of its 1.21.1 artifact ($jars)")
                    } else {
                        decisions[dependency.module] = Dropped("$configurations; its optional integration is excluded (see Excluded integrations)")
                        val types = dependency.modIds.joinToString { "${it}=${toml[it] ?: "absent"}" }.ifEmpty { "no mod id" }
                        notes += ReportNote("Excluded integrations", "`${dependency.module}` ($configurations; mods.toml $types; $jars): ${described[dependency.module]}. " +
                            "Every entry is guarded by a mod without a 26.1.2 build or loaded only by the dependency.")
                        result.evidence[dependency.module].orEmpty().forEach { notes += ReportNote("Excluded integrations", "`${dependency.module}`: $it") }
                    }
                }
                result.carried.forEach {
                    notes += ReportNote("Carried data generator outputs", "`${Neo2612CarriedOutputs.ROOT}/${it.path}` (recipe ${it.recipe}) from the skipped statement ${it.statement}: " +
                        "accepted 1.21.1 output sha256 ${it.sourceSha256.take(16)}, conditioned on neoforge:mod_loaded ${it.modIds.joinToString()}; ${it.integration} has no 26.1.2 build")
                }
            }
        }
        for ((module, decision) in decisions) if (decision is Dropped) {
            notes += ReportNote("Dropped dependencies", "`$module`: ${decision.reason}; ${described[module] ?: ""}".trimEnd(' ', ';'))
        }

        // Pins: solve property placeholders; a property must take one value, and a changed value must feed nothing else.
        val required = linkedMapOf<String, MutableSet<String>>()
        val placeholderSites = mutableListOf<Pair<Script, IntRange>>()
        for ((script, declaration, module) in declared) {
            when (val decision = decisions[module]) {
                is Pinned -> {
                    val rewrite = rewrite(script.text, declaration, decision.pin, properties, null, managed)
                    errors += rewrite.errors.map { "${script.file.fileName}: $module: $it" }
                    rewrite.assignments.forEach { (property, value) -> required.getOrPut(property) { linkedSetOf() } += value }
                    placeholderSites += script to (declaration.literal.start until declaration.literal.end)
                    placeholderSites += script to (declaration.literal.end until declaration.end)
                }
                is Dropped -> placeholderSites += script to (declaration.start until declaration.end)
                null -> declaration.parts.mapNotNull { it.property }.filter { !it.startsWith("\u0000") && it !in managed }.forEach { property ->
                    properties[property]?.let { required.getOrPut(property) { linkedSetOf() } += it }
                }
            }
        }
        val updates = linkedMapOf<String, String>()
        for ((property, values) in required) {
            if (property in managed) {
                if (values.any { it != managed[property] }) errors += "Property $property is set by the 26.1.2 build profile to ${managed[property]}, but a pinned coordinate needs ${values.joinToString()}"
                continue
            }
            if (values.size > 1) { errors += "Property $property feeds dependency coordinates that need different values: ${values.joinToString()}"; continue }
            val value = values.single()
            if (properties[property] != value) updates[property] = value
        }
        for ((property, value) in updates) {
            val uses = otherUses(property, scripts, placeholderSites, modules, mod)
            if (uses.isNotEmpty()) errors += "Property $property must change to $value for its pinned coordinates but also feeds ${uses.joinToString()}"
        }
        val final = properties + updates
        for ((script, declaration, module) in declared) {
            val decision = decisions[module] as? Pinned ?: continue
            errors += rewrite(script.text, declaration, decision.pin, properties, final, managed).errors.map { "${script.file.fileName}: $module: $it" }.filter { it !in errors }
        }
        for ((module, decision) in decisions) if (decision is Pinned) {
            val pin = decision.pin
            val kind = if (pin.candidate) "port candidate" else pin.stability
            notes += ReportNote("Pinned dependencies", "`$module` -> `${pin.coordinate}` ($kind; ${pin.repository}; evidence ${pin.evidence}${if (pin.note.isNotEmpty()) "; ${pin.note}" else ""})")
        }
        for ((script, declaration, module) in declared) {
            val pin = (decisions[module] as? Pinned)?.pin ?: continue
            val closure = runtimeClosure(pin)
            if (closure.isEmpty()) continue
            val where = "${script.file.fileName}:${lineOf(script.text, declaration.start)}"
            if (declaration.configurations.any { it == "jarJar" || it in wrappers }) {
                errors += "$module ($where) has required runtime dependencies but its ${declaration.configurations.joinToString("(")} packaging is not supported"
                continue
            }
            val runtimeConfigurations = declaration.configurations.mapNotNull(::runtimeConfiguration).distinct()
            if (runtimeConfigurations.isNotEmpty() && (!declaration.simple || selectsExtension(declaration, properties) ||
                    segments(declaration.parts).size != pin.coordinate.split(':').size)) {
                errors += "$module ($where) has required runtime dependencies but its main mod artifact selection is not supported"
                continue
            }
            runtimeConfigurations.forEach { configuration ->
                closure.forEach { child ->
                    for (existing in script.declarations) {
                        val existingModule = module(existing.parts, properties) ?: continue
                        val existingPin = (decisions[existingModule] as? Pinned)?.pin ?: continue
                        if (existingPin.coordinate != child.coordinate) continue
                        if (existing.configurations.any { it == "jarJar" || it in wrappers }) {
                            errors += "Required runtime dependency ${child.module} ($where) has unsupported packaged or platform declarations"
                        } else if (existing.configurations.any { runtimeConfiguration(it) == configuration } &&
                            (!existing.simple || selectsExtension(existing, properties))) {
                            errors += "Required runtime dependency ${child.module} ($where) has unsupported artifact or dependency settings"
                        }
                    }
                    notes += ReportNote("Required runtime dependencies",
                        "`${pin.coordinate}` requires `${child.coordinate}` in `$configuration` ($where; evidence ${pin.evidence}; dependency pin ${child.evidence})")
                }
            }
        }
        updates.forEach { (property, value) -> notes += ReportNote("Pinned dependencies", "gradle property `$property`: `${properties[property]}` -> `$value` (it feeds only pinned coordinates)") }
        return Plan(decisions, properties, updates, sourceEdits, deletions, errors.distinct(), if (errors.isEmpty()) notes else emptyList(), carried, managed, filePins)
    }

    private fun lineOf(text: String, offset: Int) = text.substring(0, offset).count { it == '\n' } + 1

    /** Uses of [property] other than the pinned/dropped declarations: build scripts, settings and expanded resources. */
    private fun otherUses(property: String, scripts: List<Script>, accounted: List<Pair<Script, IntRange>>, modules: List<Path>, mod: Path): List<String> {
        val uses = mutableListOf<String>()
        val word = Regex("""(?<![A-Za-z0-9_])${Regex.escape(property)}(?![A-Za-z0-9_])""")
        for (script in scripts) {
            // Comments are documentation, not uses.
            for (match in word.findAll(SourceMask.mask(script.text, literals = false))) {
                if (accounted.any { it.first === script && match.range.first in it.second }) continue
                uses += "${script.file.fileName}:${lineOf(script.text, match.range.first)}"
            }
        }
        modules.flatMap { dir -> listOf("settings.gradle", "settings.gradle.kts").map { dir.resolve(it) } }.distinct().filter { it.isRegularFile() }.forEach { file ->
            val text = file.readText()
            word.findAll(text).forEach { uses += "${file.fileName}:${lineOf(text, it.range.first)}" }
        }
        val expansion = Regex("""\$\{?${Regex.escape(property)}\b""")
        val src = mod.resolve("src")
        if (src.isDirectory()) src.listDirectoryEntries().flatMap { set -> listOf("resources", "templates").map { set.resolve(it) } }.filter { it.isDirectory() }.forEach { root ->
            Files.walk(root).use { paths -> paths.filter { it.isRegularFile() && Files.size(it) < 4_000_000 }.toList() }.forEach { file ->
                val text = runCatching { file.readText() }.getOrNull() ?: return@forEach
                if (expansion.containsMatchIn(text)) uses += mod.relativize(file).toString().replace('\\', '/')
            }
        }
        return uses
    }

    // ---- Script migration ------------------------------------------------------------------------

    fun needsXaeroCompileView(source: String, blocks: List<IntRange>, kotlinDsl: Boolean, plan: Plan): Boolean {
        val pin = (plan.decisions[Neo2612XaeroWorldMap.MODULE] as? Pinned)?.pin ?: return false
        if (pin.candidate || pin.coordinate != Neo2612XaeroWorldMap.TARGET) return false
        return declarations(source, blocks, kotlinDsl).any { declaration ->
            module(declaration.parts, plan.sourceProperties) == Neo2612XaeroWorldMap.MODULE &&
                declaration.configurations.any { it in setOf("compileOnly", "implementation", "api", "compileOnlyApi") } &&
                !selectsExtension(declaration, plan.sourceProperties)
        }
    }

    private fun blocksOf(source: String): List<IntRange> {
        val code = SourceMask.mask(source)
        return Regex("""\bdependencies\s*\{""").findAll(code).map { it.range.first..matching(code, it.range.last, '{', '}') }.toList()
    }

    /** Apply [plan] to one build script: pin, drop, and add the pins' repositories. */
    fun migrate(source: String, dependencyBlocks: List<IntRange>, kotlinDsl: Boolean, plan: Plan): String {
        val repositories = linkedSetOf<String>()
        val declared = declarations(source, dependencyBlocks, kotlinDsl)
        val additions = linkedMapOf<Pair<String, String>, Pin>()
        for (declaration in declared) {
            val module = module(declaration.parts, plan.sourceProperties) ?: continue
            val pin = (plan.decisions[module] as? Pinned)?.pin ?: continue
            val closure = runtimeClosure(pin)
            if (closure.isEmpty()) continue
            require(declaration.configurations.none { it == "jarJar" || it in wrappers }) {
                "$module has required runtime dependencies but its packaging is not supported"
            }
            val runtimeConfigurations = declaration.configurations.mapNotNull(::runtimeConfiguration).distinct()
            require(runtimeConfigurations.isEmpty() || (declaration.simple && !selectsExtension(declaration, plan.sourceProperties) &&
                segments(declaration.parts).size == pin.coordinate.split(':').size)) {
                "$module has required runtime dependencies but its main mod artifact selection is not supported"
            }
            for (configuration in runtimeConfigurations) {
                for (child in closure) {
                    val supplied = declared.any { existing ->
                        if (!existing.simple || existing.configurations.size != 1 || runtimeConfiguration(existing.configurations.single()) != configuration) false
                        else {
                            val existingModule = module(existing.parts, plan.sourceProperties)
                            val existingPin = (existingModule?.let { plan.decisions[it] } as? Pinned)?.pin
                            val coordinate = existingPin?.let { rewrite(source, existing, it, plan.sourceProperties, plan.finalProperties, plan.managedProperties).coordinate }
                                ?: existing.parts.joinToString("") { it.text ?: plan.finalProperties[it.property].orEmpty() }
                            coordinate == child.coordinate
                        }
                    }
                    if (!supplied) additions[configuration to child.coordinate] = child
                }
            }
        }
        var result = source
        for (declaration in declared.asReversed()) {
            val module = module(declaration.parts, plan.sourceProperties) ?: continue
            when (val decision = plan.decisions[module]) {
                is Dropped -> {
                    require(declaration.removable) { "Dependency declaration of $module shares its line with other code" }
                    var start = declaration.start
                    while (start > 0 && (source[start - 1] == ' ' || source[start - 1] == '\t')) start--
                    var end = declaration.end
                    while (end < source.length && source[end] != '\n') end++
                    result = result.removeRange(start, minOf(source.length, end + 1))
                }
                is Pinned -> {
                    val pin = decision.pin
                    val rewrite = rewrite(source, declaration, pin, plan.sourceProperties, plan.finalProperties, plan.managedProperties)
                    require(rewrite.errors.isEmpty()) { rewrite.errors.joinToString() }
                    if (declaration.localUses.isNotEmpty()) {
                        val allEdits = rewrite.edits.toMutableList()
                        for (use in declaration.localUses) {
                            val useSettings = mutableListOf<String>()
                            if (!pin.transitive && !use.alreadyNonTransitive) useSettings += "setTransitive(false)"
                            if (runtimeOnly(use.configuration) && pin.runtimeExclusions.isNotEmpty()) {
                                require(!use.alreadyNonTransitive) { "Cannot append runtime exclusions to an existing closure for $module" }
                                useSettings += pin.runtimeExclusions.map { (group, name) ->
                                    if (kotlinDsl) "exclude(group = \"$group\", module = \"$name\")" else "exclude(group: \"$group\", module = \"$name\")"
                                }
                            }
                            if (useSettings.isNotEmpty()) {
                                allEdits += (use.start until use.end) to "${use.indent}${use.configuration}(${use.variable}) { ${useSettings.joinToString("; ")} }"
                            }
                        }
                        for ((range, text) in allEdits.sortedByDescending { it.first.first }) result = result.replaceRange(range, text)
                        if (allEdits.isNotEmpty()) repositories += pin.repository
                        continue
                    }
                    val settings = mutableListOf<String>()
                    // Retain an exact existing non-transitive closure, including
                    // its DSL spelling. Other settings still require independent
                    // proof and are never dropped when replacing a coordinate.
                    val alreadyNonTransitive = !pin.transitive && declaration.removable &&
                        declaration.configurations.size == 1 && !declaration.simple &&
                        Regex("""\s*\)\s*\{\s*(?:${if (kotlinDsl) "isTransitive" else "transitive"}\s*=\s*false|setTransitive\s*\(\s*false\s*\))\s*;?\s*}\s*""")
                            .matches(source.substring(declaration.literal.end, declaration.end))
                    if (!pin.transitive && !alreadyNonTransitive) settings += "setTransitive(false)"
                    require(declaration.removable || declaration.configurations.size == 1 ||
                        pin.runtimeExclusions.isEmpty() || declaration.configurations.none { runtimeOnly(it) }) {
                        "Runtime exclusions require an explicit declaration for $module"
                    }
                    if (declaration.configurations.size == 1 && runtimeOnly(declaration.configurations.single())) settings += pin.runtimeExclusions.map { (group, name) ->
                        if (kotlinDsl) "exclude(group = \"$group\", module = \"$name\")" else "exclude(group: \"$group\", module: \"$name\")"
                    }
                    if (settings.isEmpty()) {
                        for ((range, text) in rewrite.edits.sortedByDescending { it.first.first }) result = result.replaceRange(range, text)
                    } else {
                        require(declaration.simple && rewrite.edits.all { it.first.first >= declaration.literal.contentStart && it.first.last < declaration.literal.contentEnd }) {
                            "Dependency settings need a complete simple declaration: ${source.substring(declaration.start, declaration.end)}"
                        }
                        // Groovy's command notation cannot safely receive a trailing configuration closure.
                        // Normalize the complete call, retaining its configuration, indentation and quote style.
                        val literal = rewrite.edits.singleOrNull()?.second ?: source.substring(declaration.literal.contentStart, declaration.literal.contentEnd)
                        val quote = declaration.literal.quote
                        val call = if (declaration.addSyntax) "add(\"${declaration.configurations.single()}\", $quote$literal$quote)"
                            else "${declaration.configurations.single()}($quote$literal$quote)"
                        result = result.replaceRange(declaration.start, declaration.end, "$call { ${settings.joinToString("; ")} }")
                    }
                    if (rewrite.edits.isNotEmpty() || settings.isNotEmpty()) repositories += pin.repository
                }
                null -> Unit
            }
        }
        if (plan.filePins.isNotEmpty()) {
            val fileDecls = fileDeclarations(result, blocksOf(result))
            for (decl in fileDecls.asReversed()) {
                val pin = plan.filePins[decl.path] ?: continue
                val quote = if (kotlinDsl) '"' else decl.quote
                val replacement = if (!pin.transitive) {
                    "${decl.configuration}($quote${pin.coordinate}$quote) { setTransitive(false) }"
                } else if (kotlinDsl) {
                    "${decl.configuration}(\"${pin.coordinate}\")"
                } else {
                    "${decl.configuration} $quote${pin.coordinate}$quote"
                }
                result = result.replaceRange(decl.start, decl.end, replacement)
                repositories += pin.repository
            }
        }
        if (additions.isNotEmpty()) {
            result += "\ndependencies {\n" + additions.entries.joinToString("\n") { (key, pin) ->
                repositories += pin.repository
                val (configuration, coordinate) = key
                "    add(\"$configuration\", \"$coordinate\")"
            } + "\n}\n"
        }
        for (repository in repositories) {
            if (result.contains("\"$repository\"") || result.contains("'$repository'")) continue
            result += "\nrepositories { maven { url = uri(\"$repository\") } }\n"
        }
        return result
    }
}

/** Gradle's version ordering and Maven-style ranges, as Gradle compares dependency versions. */
internal object GradleVersions {
    private val special = listOf("dev", "rc", "snapshot", "final", "ga", "release", "sp")
    private fun parts(version: String): List<String> = Regex("""\d+|[A-Za-z]+""").findAll(version).map { it.value }.toList()
    fun compare(a: String, b: String): Int {
        val x = parts(a); val y = parts(b)
        for (i in 0 until minOf(x.size, y.size)) {
            val p = x[i]; val q = y[i]
            if (p == q) continue
            val pn = p.all { it.isDigit() }; val qn = q.all { it.isDigit() }
            return when {
                pn && qn -> p.toBigInteger().compareTo(q.toBigInteger())
                pn -> 1
                qn -> -1
                else -> {
                    val ps = special.indexOf(p.lowercase()); val qs = special.indexOf(q.lowercase())
                    when {
                        ps == 0 || qs == 0 -> if (ps == 0) -1 else 1
                        ps > 0 && qs > 0 -> ps.compareTo(qs)
                        ps > 0 -> 1
                        qs > 0 -> -1
                        else -> p.compareTo(q)
                    }
                }
            }
        }
        if (x.size == y.size) return 0
        val longer = if (x.size > y.size) x[y.size] else y[x.size]
        val sign = if (longer.all { it.isDigit() }) 1 else -1
        return if (x.size > y.size) sign else -sign
    }
    fun inRange(version: String, range: String): Boolean {
        val trimmed = range.trim()
        if (!(trimmed.startsWith("[") || trimmed.startsWith("(")) || !(trimmed.endsWith("]") || trimmed.endsWith(")"))) return compare(version, trimmed) == 0
        val body = trimmed.substring(1, trimmed.length - 1)
        if (!body.contains(',')) return compare(version, body.trim()) == 0
        val lower = body.substringBefore(',').trim()
        val upper = body.substringAfter(',').trim()
        val lowerOk = lower.isEmpty() || compare(version, lower).let { if (trimmed.startsWith("[")) it >= 0 else it > 0 }
        val upperOk = upper.isEmpty() || compare(version, upper).let { if (trimmed.endsWith("]")) it <= 0 else it < 0 }
        return lowerOk && upperOk
    }
}
