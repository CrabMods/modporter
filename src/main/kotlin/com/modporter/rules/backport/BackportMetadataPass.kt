package com.modporter.rules.backport

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.platforms.PlatformCoordinate
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Literal Java FML metadata only; preserved third-party declarations are not native binding proof. */
internal class BackportMetadataPass(from: PlatformCoordinate, to: PlatformCoordinate) : Pass {
    override val name = "Backport literal Java mod metadata"
    override val order = 19
    override val migratesBuildRoot = true
    private val forge = from.toString() == "neoforge@1.21.1" && to.toString() == "forge@1.20.1"
    private val excluded = setOf(".git", ".gradle", "build", "out", "run", "runs")
    private val key = Regex("""^[ \t]*([A-Za-z_][A-Za-z_0-9]*)[ \t]*=[ \t]*(.*)$""")
    private val header = Regex("""^[ \t]*\[\[[ \t]*([A-Za-z_0-9.]+)[ \t]*]][ \t]*(?:#.*)?$""")
    private val literal = Regex("""^(["'])([A-Za-z0-9_.,()\[\]-]+)\1[ \t]*(?:#.*)?$""")
    private val idPattern = Regex("[a-z][a-z0-9_]{1,63}")
    // Admit only standard short TOML escapes; other valid escape forms are outside this narrow pass.
    private val quotedText = Regex("""^(?:"(?:[^"\\\x00-\x08\x0A-\x1F\x7F]|\\[btnfr"\\])*"|'[^'\x00-\x08\x0A-\x1F\x7F]*')[ \t]*(?:#.*)?$""")
    private val resourceName = Regex("""^(["'])([a-zA-Z_0-9./-]+)\1[ \t]*(?:#.*)?$""")
    private val bool = Regex("""^(?:true|false)[ \t]*(?:#.*)?$""")
    private val depKeys = setOf("modId", "type", "versionRange", "ordering", "side")
    // Same required dependency schema on both JavaFML 26.1.2 and 1.21.1. Deliberately
    // admit only canonical numeric lower bounds; the actual installed artifact is separate.
    private val externalLowerBound = Regex("""\[(?:0|[1-9][0-9]*)(?:\.(?:0|[1-9][0-9]*)){0,3},\)""")

    init {
        require(forge || (from.toString() == "neoforge@26.1.2" && to.toString() == "neoforge@1.21.1")) {
            "Unsupported metadata backport $from -> $to"
        }
    }

    override fun analyze(projectDir: Path): PassResult = run(projectDir, false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, true)
    private data class Edit(val from: Path, val to: Path, val before: String, val after: String, val owner: String,
                            val pendingDependencies: List<String>)
    private data class Translation(val text: String, val owner: String, val pendingDependencies: List<String>)
    private enum class Table { ROOT, MOD, DEP, BUILTIN }
    private data class Row(val text: String, val offset: Int)
    private data class Field(val row: Row, val match: MatchResult) {
        val value get() = match.groups[2]!!
    }
    private data class Block(val kind: Table, val owner: String? = null, val rows: MutableMap<String, Field> = linkedMapOf())

    private fun run(project: Path, apply: Boolean): PassResult {
        val errors = mutableListOf<String>()
        val edits = mutableListOf<Edit>()
        Files.walk(project).use { paths ->
            paths.filter { it.fileName.toString() == "neoforge.mods.toml" }.sorted().forEach { src ->
                val parts = project.relativize(src).map { it.toString() }
                if (parts.size < 5 || parts.takeLast(5).let { it[0] != "src" || it[2] != "resources" || it[3] != "META-INF" } ||
                    parts.dropLast(5).any { it in excluded }) return@forEach
                try {
                    require(Files.isRegularFile(src, NOFOLLOW_LINKS)) { "Metadata input is not a regular file" }
                    val oldName = src.resolveSibling("mods.toml")
                    require(!Files.exists(oldName, NOFOLLOW_LINKS)) { "Existing mods.toml collides with native loader metadata" }
                    val before = src.readText()
                    val translated = translate(before, src.parent.parent)
                    edits += Edit(src, if (forge) oldName else src, before, translated.text, translated.owner, translated.pendingDependencies)
                } catch (err: IllegalArgumentException) {
                    errors += "${project.relativize(src)}: ${err.message}"
                }
            }
        }
        if (edits.isEmpty() && errors.isEmpty()) errors += "No literal neoforge.mods.toml source sets found"
        // Inspection may show candidate edits in other source sets, but a refused apply did not write them.
        val pending = edits.flatMap { edit -> edit.pendingDependencies.map { dependency ->
            "${project.relativize(edit.from).invariantSeparatorsPathString}: $EXTERNAL_BINDING_PENDING $dependency"
        } }
        if (apply && (errors.isNotEmpty() || pending.isNotEmpty())) return PassResult(name, emptyList(), errors, skipped = pending)
        if (apply) edits.forEach {
            if (it.to == it.from) it.to.writeText(it.after)
            else {
                // CREATE_NEW disallows any pre-existing target, including a path arriving after planning.
                Files.writeString(it.to, it.after, java.nio.file.StandardOpenOption.CREATE_NEW)
                Files.delete(it.from)
            }
        }
        return PassResult(name, edits.map {
            Change(it.from, 1, "Translate required platform dependencies to ${it.to.fileName}", it.before, it.after,
                Confidence.HIGH, "backport-literal-mod-metadata")
        }, errors, skipped = pending, notes = if (forge || errors.isNotEmpty() ||
            edits.singleOrNull()?.from != project.resolve("src/main/resources/META-INF/neoforge.mods.toml")) emptyList()
            else listOf(ReportNote("backport-javafml-owner", edits.single().owner)))
    }

    private fun translate(input: String, resources: Path): Translation {
        require(!input.startsWith('\uFEFF')) { "BOM-prefixed metadata requires an explicit encoding contract" }
        require(input.none { (it < ' ' && it !in setOf('\t', '\r', '\n')) || it == '\u007F' }) {
            "Invalid unescaped control character in metadata"
        }
        val blocks = mutableListOf(Block(Table.ROOT))
        var opaque: String? = null
        for (m in Regex("[^\\r\\n]*(?:\\r\\n|\\r|\\n|$)").findAll(input).filter { it.value.isNotEmpty() }) {
            val row = Row(m.value.trimEnd('\r', '\n'), m.range.first)
            val endOfLiteral = opaque
            if (endOfLiteral != null) {
                if (endOfLiteral in row.text) {
                    val close = row.text.indexOf(endOfLiteral)
                    require(row.text.substring(close + 3).trimStart().let { it.isEmpty() || it.startsWith('#') }) {
                        "Ambiguous multiline metadata literal terminator"
                    }
                    opaque = null
                }
                continue
            }
            val t = row.text.trimStart()
            if (t.isEmpty() || t.startsWith('#')) continue
            if (t.startsWith('[')) {
                val title = header.matchEntire(row.text)?.groupValues?.get(1)
                    ?: throw IllegalArgumentException("Unsupported metadata table: $t")
                blocks += when {
                    title == "mods" -> Block(Table.MOD)
                    title.startsWith("dependencies.") && idPattern.matches(title.removePrefix("dependencies.")) ->
                        Block(Table.DEP, title.removePrefix("dependencies."))
                    title in setOf("mixins", "accessTransformers") && !forge -> Block(Table.BUILTIN, title)
                    else -> throw IllegalArgumentException("Metadata table $title needs an explicit loader contract")
                }
                continue
            }
            val field = Field(row, key.matchEntire(row.text) ?: throw IllegalArgumentException("Unsupported metadata field: $t"))
            val fieldKey = field.match.groupValues[1]
            val block = blocks.last()
            require(block.rows.putIfAbsent(fieldKey, field) == null) { "Duplicate metadata key: $fieldKey" }
            val value = field.value.value
            // A preserved basic string cannot introduce a later metadata declaration.
            if (value.startsWith("'''")) {
                require(block.kind == Table.MOD && fieldKey in setOf("description", "credits")) {
                    "Unsupported multiline metadata field: $fieldKey"
                }
                val end = value.indexOf("'''", 3)
                if (end < 0) opaque = "'''"
                else require(value.substring(end + 3).trimStart().let { it.isEmpty() || it.startsWith('#') }) {
                    "Ambiguous multiline metadata literal terminator"
                }
            } else {
                require(if (fieldKey == "logoBlur") bool.matches(value) else quotedText.matches(value)) {
                    "Unsupported metadata value: $fieldKey"
                }
            }
        }
        require(opaque == null) { "Unterminated multiline metadata string" }
        fun Block.read(k: String): String? = rows[k]?.let { field ->
            literal.matchEntire(field.value.value)?.groupValues?.get(2)
                ?: throw IllegalArgumentException("Expected a simple literal for $k")
        }
        val changes = mutableListOf<Triple<Int, Int, String>>()
        fun Block.set(k: String, expected: Set<String>, next: String) {
            val field = rows[k] ?: throw IllegalArgumentException("Missing metadata field: $k")
            val raw = literal.matchEntire(field.value.value) ?: throw IllegalArgumentException("Expected literal $k")
            val part = raw.groups[2]!!
            require(part.value in expected) { "Unverified $k value: ${part.value}" }
            val start = field.row.offset + field.value.range.first + part.range.first
            changes += Triple(start, start + part.value.length, next)
        }
        val root = blocks.first()
        require("license" in root.rows) { "Missing mod license metadata" }
        require(root.rows.keys.all { it in setOf("modLoader", "loaderVersion", "license", "issueTrackerURL") }) {
            "Unrecognized root metadata field requires an explicit loader contract"
        }
        require(root.read("modLoader") in setOf(null, "javafml")) { "Not a Java FML mod" }
        val mods = blocks.filter { it.kind == Table.MOD }
        val modBlock = requireNotNull(mods.singleOrNull()) { "Exactly one literal mod owner is required" }
        val mod = requireNotNull(modBlock.read("modId")) { "Missing literal mod owner" }
        require(idPattern.matches(mod)) { "Invalid literal mod owner: $mod" }
        require(modBlock.rows.keys.all { it in setOf("modId", "version", "displayName", "displayURL", "updateJSONURL",
            "logoFile", "logoBlur", "credits", "authors", "description") }) {
            "Unrecognized mod metadata field requires an explicit loader contract"
        }
        val platform = blocks.filter { it.kind == Table.DEP }
        require(platform.all { it.owner == mod }) { "Dependency section does not belong to the declared mod" }
        val pairs = platform.map { dependency ->
            val id = requireNotNull(dependency.read("modId")) { "Missing literal modId in dependency section" }
            require(forge || idPattern.matches(id)) { "Invalid literal dependency modId: $id" }
            id to dependency
        }
        require(pairs.map { it.first }.distinct().size == pairs.size) { "Repeated dependency id" }
        fun dep(id: String) = requireNotNull(pairs.singleOrNull { it.first == id }?.second) { "Missing required $id dependency" }
        val loader = dep("neoforge")
        val game = dep("minecraft")
        val external = pairs.filter { (id, _) -> id != "neoforge" && id != "minecraft" }
        require((!forge || external.isEmpty()) && listOf(loader, game).all { it.rows.keys == depKeys }) {
            "Nonplatform dependency or extra dependency metadata requires explicit loader binding"
        }
        val pendingDependencies = external.map { (id, dependency) ->
            require(id != mod && id !in setOf("forge", "javafml", "lowcodefml") &&
                dependency.rows.keys == depKeys &&
                dependency.read("type") == "required" &&
                dependency.read("side") == "BOTH" &&
                dependency.read("ordering") in setOf("NONE", "AFTER", "BEFORE") &&
                dependency.read("versionRange")?.matches(externalLowerBound) == true) {
                "Nonplatform dependency $id has no proved shared JavaFML declaration"
            }
            id
        }
        require(listOf(loader, game).all {
            it.read("type") == "required" && it.read("ordering") == "NONE" && it.read("side") == "BOTH"
        }) { "Unsupported platform dependency semantics" }
        for (builtin in blocks.filter { it.kind == Table.BUILTIN }) {
            val k = if (builtin.owner == "mixins") "config" else "file"
            val path = builtin.rows[k]?.value?.value
            val segments = path?.let { resourceName.matchEntire(it)?.groupValues?.get(2) }?.split('/')
            require(builtin.rows.keys == setOf(k) && segments != null &&
                segments.none { it in setOf("", ".", "..") }) { "Unverified ${builtin.owner} resource path" }
            var resource = resources
            for (segment in segments) {
                resource = resource.resolve(segment)
                require(!Files.isSymbolicLink(resource)) { "Linked ${builtin.owner} resource: ${segments.joinToString("/")}" }
            }
            require(Files.isRegularFile(resource, NOFOLLOW_LINKS)) {
                "Missing ${builtin.owner} file in this source set: ${segments.joinToString("/")}"
            }
        }
        val lineBreak = if ("\r\n" in input) "\r\n" else if ("\r" in input) "\r" else "\n"
        val insert = mutableListOf<String>()
        if (root.read("modLoader") == null) insert += "modLoader = \"javafml\""
        val targetLang = if (forge) "[47,)" else "[1,)"
        if (root.read("loaderVersion") == null) insert += "loaderVersion = \"$targetLang\""
        else root.set("loaderVersion", setOf("[1,)"), targetLang)
        if (insert.isNotEmpty()) changes += Triple(0, 0, insert.joinToString(lineBreak, postfix = lineBreak))
        if (forge) {
            loader.set("modId", setOf("neoforge"), "forge")
            loader.set("versionRange", setOf("[21.1,)"), "[47,)")
            game.set("versionRange", setOf("[1.21.1,1.22)"), "[1.20.1]")
            for (b in listOf(loader, game)) {
                val field = b.rows.getValue("type")
                val raw = literal.matchEntire(field.value.value)!!
                val indent = field.row.text.takeWhile { it == ' ' || it == '\t' }
                val contentEnd = field.row.offset + field.row.text.length
                changes += Triple(field.row.offset, contentEnd,
                    indent + "mandatory = true" + raw.value.substring(raw.groups[2]!!.range.last + 2))
            }
        } else {
            loader.set("versionRange", setOf("[26.1.2.126,)"), "[21.1,)")
            game.set("versionRange", setOf("[26.1.2]"), "[1.21.1,1.22)")
        }
        val output = StringBuilder(input).also { out ->
            changes.sortedByDescending { it.first }.forEach { (start, end, text) -> out.replace(start, end, text) }
        }.toString()
        return Translation(output, mod, pendingDependencies)
    }

    companion object {
        internal const val EXTERNAL_BINDING_PENDING = "backport-external-dependency-binding-pending:"
    }
}
