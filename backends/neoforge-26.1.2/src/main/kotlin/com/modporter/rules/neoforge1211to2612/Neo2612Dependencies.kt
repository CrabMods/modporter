package com.modporter.rules.neoforge1211to2612

import com.modporter.core.pipeline.ReportNote
import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.SourceMask
import com.modporter.platforms.neoforge.ResolvedSourceModule
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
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
    val runtimeDependencies: List<String> = emptyList())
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
        val evidence: String, val stability: String, val note: String, val candidate: Boolean)
    private class Unavailable(val module: String, val checked: String, val evidence: List<String>, val note: String)

    private val pins: Map<String, Pin>
    private val unavailable: Map<String, Unavailable>
    private val stagedRuntime: List<StagedRuntime>
    init {
        val document = Json.decodeFromString<DependencyPins>(requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/dependencies.json"))
            .bufferedReader().use { it.readText() })
        require(document.target == target.toString())
        require(document.pins.map { it.module }.distinct().size == document.pins.size)
        require(document.unavailable.map { it.module }.distinct().size == document.unavailable.size)
        require(document.unavailable.none { record -> document.pins.any { it.module == record.module } }) { "A module is both pinned and unavailable" }
        val upstream = document.pins.associate { pin ->
            require(pin.evidence.startsWith("https://") && pin.repository.startsWith("https://"))
            require(pin.stability in setOf("release", "beta", "alpha", "snapshot"))
            require(pin.coordinate.split(':').size in 3..4)
            require(pin.runtimeExclusions.all { it.group.matches(Regex("[A-Za-z0-9_.-]+")) && it.module.matches(Regex("[A-Za-z0-9_.+-]+")) && it.reason.isNotBlank() })
            pin.module to Pin(pin.module, pin.coordinate, pin.repository, runtimeExclusions = pin.runtimeExclusions.map { it.group to it.module },
                runtimeDependencies = pin.runtimeDependencies,
                evidence = pin.evidence, stability = pin.stability, note = pin.note, candidate = false)
        }
        val explicit = candidates.verifyFor(target).associate { pin ->
            pin.entry.sourceModule to Pin(pin.entry.sourceModule, pin.entry.coordinate, pin.repository.toUri().toASCIIString(), pin.entry.transitive,
                evidence = pin.entry.validationReceipt, stability = "candidate", note = "ModPorter port candidate of ${pin.entry.upstreamUrl}@${pin.entry.sourceRevision}",
                candidate = true)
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

    private class Declaration(val start: Int, val end: Int, val literal: Literal, val configurations: List<String>, val parts: List<Part>,
        /** One configuration call around the literal, with nothing after it on the line. */
        val simple: Boolean,
        /** The statement occupies whole lines that can be removed. */
        val removable: Boolean,
        val addSyntax: Boolean = false,
        /** Token span passed as the dependency argument (either the literal itself or a bound local variable name). */
        val argumentRange: IntRange = literal.start until literal.end,
        /** Whole-statement span of `def/val varName = "..."` inside the dependencies block when bound via a local variable. */
        val bindingRange: IntRange? = null)

    private class LocalBinding(val block: IntRange, val name: String, val nameRange: IntRange, val literal: Literal, val range: IntRange)

    private val configurationName = Regex("""compileOnly|runtimeOnly|implementation|api|compileOnlyApi|localRuntime|annotationProcessor|modImplementation|modCompileOnly|modRuntimeOnly|modApi|modLocalRuntime|jarJar|platform|enforcedPlatform|[a-z][A-Za-z0-9]*(?:CompileOnly|RuntimeOnly|Implementation|Api|CompileOnlyApi|LocalRuntime|AnnotationProcessor)""")
    private val wrappers = setOf("platform", "enforcedPlatform")
    private fun runtimeOnly(name: String) = name in setOf("runtimeOnly", "localRuntime", "modRuntimeOnly", "modLocalRuntime") || name.endsWith("RuntimeOnly") || name.endsWith("LocalRuntime")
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
        return { expression ->
            call.matchEntire(expression)?.groupValues?.get(1)
                ?: path.matchEntire(expression)?.groupValues?.get(1)?.takeIf { !kotlinDsl || it in delegated || expression.startsWith("project.") || expression.startsWith("rootProject.") }
        }
    }

    private fun declarations(source: String, blocks: List<IntRange>, kotlinDsl: Boolean): List<Declaration> {
        val code = SourceMask.mask(source)
        val names = propertyNames(source, kotlinDsl)
        val out = mutableListOf<Declaration>()
        val stringLiterals = literals(source)
        fun parseCall(argStart: Int, argEnd: Int, literal: Literal, bindingRange: IntRange?): Declaration? {
            var i = argStart - 1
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
                if (calls.isEmpty() && i + 1 < argStart && (code[i + 1] == ' ' || code[i + 1] == '\t')) {
                    identifier()?.let { calls += it; commandSyntax = true }
                }
                break
            }
            if (calls.isEmpty() || calls.any { !configurationName.matches(it.first) }) return null
            val (outer, start) = calls.last()
            var before = start - 1
            while (before >= 0 && (code[before] == ' ' || code[before] == '\t')) before--
            if (before >= 0 && code[before] !in "\n\r{;") return null
            var end: Int
            if (commandSyntax) end = argEnd
            else {
                var p = start + if (addSyntax) 3 else outer.length
                while (p < code.length && code[p].isWhitespace()) p++
                if (p >= code.length || code[p] != '(') return null
                end = matching(code, p, '(', ')') + 1
            }
            var q = end
            while (q < code.length && (code[q] == ' ' || code[q] == '\t')) q++
            if (q < code.length && code[q] == '{') { end = matching(code, q, '{', '}') + 1; q = end }
            while (q < code.length && (code[q] == ' ' || code[q] == '\t' || code[q] == ';')) q++
            val lineEnds = q >= code.length || code[q] == '\n' || code[q] == '\r'
            val content = source.substring(literal.contentStart, literal.contentEnd)
            val parts = parts(content, literal.quote == '"', names)
            val innerClosure = !commandSyntax && code.substring(argEnd, end).trim().trimEnd(')').trim().isNotEmpty()
            return Declaration(start, end, literal, calls.reversed().map { it.first }, parts,
                simple = calls.size == 1 && !innerClosure && lineEnds, removable = lineEnds, addSyntax = addSyntax,
                argumentRange = argStart until argEnd, bindingRange = bindingRange)
        }

        val candidates = mutableListOf<LocalBinding>()
        for (literal in stringLiterals) {
            val block = blocks.firstOrNull { literal.start in it } ?: continue
            val direct = parseCall(literal.start, literal.end, literal, bindingRange = null)
            if (direct != null) {
                out += direct
                continue
            }
            var i = literal.start - 1
            fun skipHorizBack() { while (i >= block.first && (code[i] == ' ' || code[i] == '\t')) i-- }
            fun identBack(): Pair<String, Int>? {
                val end = i + 1
                while (i >= block.first && (code[i].isLetterOrDigit() || code[i] == '_')) i--
                return if (i + 1 < end && (code[i + 1].isLetter() || code[i + 1] == '_')) code.substring(i + 1, end) to i + 1 else null
            }
            skipHorizBack()
            if (i < block.first || code[i] != '=' || (i > 0 && code[i - 1] == '=')) continue
            i--
            skipHorizBack()
            val varEnd = i + 1
            val (varName, varStart) = identBack() ?: continue
            skipHorizBack()
            val (kw, kwStart) = identBack() ?: continue
            if (kw !in setOf("def", "val", "var", "String")) continue
            var stmtStart = kwStart
            skipHorizBack()
            val prevMark = i
            val optFinal = identBack()
            if (optFinal != null && optFinal.first == "final") {
                stmtStart = optFinal.second
                skipHorizBack()
            } else {
                i = prevMark
            }
            if (i >= 0 && code[i] !in "\n\r{;") continue
            var q = literal.end
            while (q <= block.last && (code[q] == ' ' || code[q] == '\t')) q++
            var stmtEnd = literal.end
            if (q <= block.last && code[q] == ';') {
                stmtEnd = q + 1
                q++
                while (q <= block.last && (code[q] == ' ' || code[q] == '\t')) q++
            }
            if (q <= block.last && code[q] != '\n' && code[q] != '\r') continue
            candidates += LocalBinding(block, varName, varStart until varEnd, literal, stmtStart until stmtEnd)
        }

        for ((_, group) in candidates.groupBy { it.block to it.name }) {
            val binding = group.singleOrNull() ?: continue
            val blockCode = code.substring(binding.block.first, binding.block.last + 1)
            val word = Regex("""(?<![A-Za-z0-9_.])${Regex.escape(binding.name)}(?![A-Za-z0-9_])""")
            val uses = mutableListOf<IntRange>()
            var invalid = false
            for (match in word.findAll(blockCode)) {
                val start = binding.block.first + match.range.first
                val endExclusive = binding.block.first + match.range.last + 1
                val span = start until endExclusive
                if (span == binding.nameRange) continue
                if (endExclusive < code.length && code[endExclusive] == '.') { invalid = true; break }
                if (start <= binding.range.last && endExclusive - 1 >= binding.range.first) { invalid = true; break }
                uses += span
            }
            if (invalid || uses.isEmpty()) continue
            val parsed = uses.mapNotNull { span -> parseCall(span.first, span.last + 1, binding.literal, binding.range) }
            if (parsed.size != uses.size) continue
            out += parsed
        }
        return out.sortedBy { it.start }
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
            if (placeholders.isEmpty() || placeholders.any { it.property!!.startsWith("\u0000") || (it.property in managed && managed[it.property] == null) }) { output += wanted; continue }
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
            val block = Regex("""\bversion\s*\{""").find(code.substring(0, declaration.end), declaration.argumentRange.last + 1)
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
        internal val managedProperties: Map<String, String?> = emptyMap()
    ) {
        val finalProperties get() = sourceProperties + propertyUpdates
    }

    private class Script(val file: Path, val text: String, val kotlinDsl: Boolean, val declarations: List<Declaration>)

    fun properties(modules: List<Path>): Map<String, String> {
        val properties = linkedMapOf<String, String>()
        modules.map { it.resolve("gradle.properties") }.filter { it.isRegularFile() }.forEach { file ->
            Properties().apply { file.inputStream().use { load(it) } }.forEach { (key, value) -> properties[key.toString()] = value.toString().trim() }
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
                    if (declaration.bindingRange != null) placeholderSites += script to declaration.argumentRange
                    placeholderSites += script to (declaration.argumentRange.last + 1 until declaration.end)
                }
                is Dropped -> {
                    placeholderSites += script to (declaration.start until declaration.end)
                    declaration.bindingRange?.let { placeholderSites += script to it }
                }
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
        return Plan(decisions, properties, updates, sourceEdits, deletions, errors.distinct(), if (errors.isEmpty()) notes else emptyList(), carried, managed)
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
        fun settingsFor(declaration: Declaration, pin: Pin): List<String> {
            val settings = mutableListOf<String>()
            if (!pin.transitive) settings += "setTransitive(false)"
            if (declaration.configurations.size == 1 && runtimeOnly(declaration.configurations.single())) {
                settings += pin.runtimeExclusions.map { (group, name) ->
                    if (kotlinDsl) "exclude(group = \"$group\", module = \"$name\")" else "exclude(group: \"$group\", module: \"$name\")"
                }
            }
            return settings
        }
        fun wholeLineRemoval(startOffset: Int, endExclusive: Int): IntRange {
            var s = startOffset
            while (s > 0 && (source[s - 1] == ' ' || source[s - 1] == '\t')) s--
            var e = endExclusive
            while (e < source.length && source[e] != '\n') e++
            return s until minOf(source.length, e + 1)
        }

        val edits = mutableListOf<Pair<IntRange, String>>()
        for (declaration in declared) {
            if (declaration.bindingRange != null) continue
            val module = module(declaration.parts, plan.sourceProperties) ?: continue
            when (val decision = plan.decisions[module]) {
                is Dropped -> {
                    require(declaration.removable) { "Dependency declaration of $module shares its line with other code" }
                    edits += wholeLineRemoval(declaration.start, declaration.end) to ""
                }
                is Pinned -> {
                    val pin = decision.pin
                    val rewrite = rewrite(source, declaration, pin, plan.sourceProperties, plan.finalProperties, plan.managedProperties)
                    require(rewrite.errors.isEmpty()) { rewrite.errors.joinToString() }
                    val settings = settingsFor(declaration, pin)
                    if (settings.isEmpty()) {
                        edits += rewrite.edits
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
                        edits += (declaration.start until declaration.end) to "$call { ${settings.joinToString("; ")} }"
                    }
                    if (rewrite.edits.isNotEmpty() || settings.isNotEmpty()) repositories += pin.repository
                }
                null -> Unit
            }
        }
        for ((bindingRange, uses) in declared.filter { it.bindingRange != null }.groupBy { it.bindingRange!! }) {
            val representative = uses.first()
            val module = module(representative.parts, plan.sourceProperties) ?: continue
            when (val decision = plan.decisions[module]) {
                is Dropped -> {
                    for (use in uses) {
                        require(use.removable) { "Dependency declaration of $module shares its line with other code" }
                        edits += wholeLineRemoval(use.start, use.end) to ""
                    }
                    edits += wholeLineRemoval(bindingRange.first, bindingRange.last + 1) to ""
                }
                is Pinned -> {
                    val pin = decision.pin
                    val hasAnySettings = uses.any { settingsFor(it, pin).isNotEmpty() }
                    if (!hasAnySettings) {
                        val repRewrite = rewrite(source, representative, pin, plan.sourceProperties, plan.finalProperties, plan.managedProperties)
                        require(repRewrite.errors.isEmpty()) { repRewrite.errors.joinToString() }
                        val literalEdits = repRewrite.edits.filter { it.first.first >= representative.literal.contentStart && it.first.last < representative.literal.contentEnd }
                        edits += literalEdits
                        var anyChange = literalEdits.isNotEmpty()
                        for (use in uses) {
                            val r = rewrite(source, use, pin, plan.sourceProperties, plan.finalProperties, plan.managedProperties)
                            require(r.errors.isEmpty()) { r.errors.joinToString() }
                            val outsideEdits = r.edits.filter { it.first.first < representative.literal.contentStart || it.first.last >= representative.literal.contentEnd }
                            if (outsideEdits.isNotEmpty()) anyChange = true
                            edits += outsideEdits
                        }
                        if (anyChange) repositories += pin.repository
                    } else {
                        val repRewrite = rewrite(source, representative, pin, plan.sourceProperties, plan.finalProperties, plan.managedProperties)
                        require(repRewrite.errors.isEmpty()) { repRewrite.errors.joinToString() }
                        val literalEdits = repRewrite.edits.filter { it.first.first >= representative.literal.contentStart && it.first.last < representative.literal.contentEnd }
                        val literal = literalEdits.singleOrNull()?.second ?: source.substring(representative.literal.contentStart, representative.literal.contentEnd)
                        val quote = representative.literal.quote
                        edits += wholeLineRemoval(bindingRange.first, bindingRange.last + 1) to ""
                        for (use in uses) {
                            val r = rewrite(source, use, pin, plan.sourceProperties, plan.finalProperties, plan.managedProperties)
                            require(r.errors.isEmpty()) { r.errors.joinToString() }
                            val outsideEdits = r.edits.filter { it.first.first < representative.literal.contentStart || it.first.last >= representative.literal.contentEnd }
                            val settings = settingsFor(use, pin)
                            if (settings.isEmpty()) {
                                edits += use.argumentRange to "$quote$literal$quote"
                                edits += outsideEdits
                            } else {
                                require(use.simple && outsideEdits.isEmpty()) {
                                    "Dependency settings need a complete simple declaration: ${source.substring(use.start, use.end)}"
                                }
                                val call = if (use.addSyntax) "add(\"${use.configurations.single()}\", $quote$literal$quote)"
                                    else "${use.configurations.single()}($quote$literal$quote)"
                                edits += (use.start until use.end) to "$call { ${settings.joinToString("; ")} }"
                            }
                        }
                        repositories += pin.repository
                    }
                }
                null -> Unit
            }
        }
        val sortedEdits = edits.sortedByDescending { it.first.first }
        for (i in 1 until sortedEdits.size) {
            require(sortedEdits[i].first.last < sortedEdits[i - 1].first.first) { "Overlapping dependency rewrite edits" }
        }
        var result = source
        for ((range, replacement) in sortedEdits) {
            result = result.replaceRange(range, replacement)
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
