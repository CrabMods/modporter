package com.modporter.rules.neoforge2612to1211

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

/**
 * Updates `META-INF/neoforge.mods.toml` version ranges for `neoforge@26.1.2 -> neoforge@1.21.1`.
 * Preserves Gradle property interpolations (updated by BuildPass) and reports external dependencies cleanly.
 */
internal class Neo2612To1211MetadataPass(
    from: PlatformCoordinate,
    to: PlatformCoordinate,
    private val staging: NeoBackportStagingBuffer? = null
) : Pass {
    override val name = "Backport NeoForge 26.1.2 mod metadata to 1.21.1"
    override val order = 19
    override val migratesBuildRoot = true

    private val excluded = setOf(".git", ".gradle", "build", "out", "run", "runs")
    private val key = Regex("""^[ \t]*([A-Za-z_][A-Za-z_0-9]*)[ \t]*=[ \t]*(.*)$""")
    private val header = Regex("""^[ \t]*\[\[[ \t]*((?:[A-Za-z_0-9.]|\$\{[A-Za-z_][A-Za-z_0-9]*})+)[ \t]*]][ \t]*(?:#.*)?$""")
    private val literal = Regex("""^(["'])([A-Za-z0-9_.,()\[\]-]+)\1[ \t]*(?:#.*)?$""")
    private val idPattern = Regex("[a-z][a-z0-9_]{1,63}")
    private val quotedText = Regex("""^(?:"(?:[^"\\\x00-\x08\x0A-\x1F\x7F]|\\[btnfr"\\])*"|'[^'\x00-\x08\x0A-\x1F\x7F]*')[ \t]*(?:#.*)?$""")
    private val resourceName = Regex("""^(["'])([a-zA-Z_0-9./-]+)\1[ \t]*(?:#.*)?$""")
    private val bool = Regex("""^(?:true|false)[ \t]*(?:#.*)?$""")
    private val depKeys = setOf("modId", "type", "versionRange", "ordering", "side")
    private val externalLowerBound = Regex("""\[(?:0|[1-9][0-9]*)(?:\.(?:0|[1-9][0-9]*)){0,3},\)""")
    private val loaderLowerBound = Regex("""^\[26\.1\.2(?:\.\d+)?,\)$""")

    private val propInterpolation = Regex("""^\$\{[A-Za-z_][A-Za-z_0-9]*}$""")

    private fun readGradleProps(project: Path): Map<String, String> {
        val file = project.resolve("gradle.properties")
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) return emptyMap()
        val props = linkedMapOf<String, String>()
        val lineRe = Regex("""^[ \t]*([A-Za-z_][A-Za-z_0-9.-]*)[ \t]*=[ \t]*(.*?)[ \t]*$""")
        val text = staging?.readText(file) ?: file.readText()
        text.lineSequence().forEach { line ->
            if (line.trimStart().startsWith('#')) return@forEach
            lineRe.matchEntire(line)?.let { m -> props[m.groupValues[1]] = m.groupValues[2] }
        }
        return props
    }

    init {
        require(from.toString() == "neoforge@26.1.2" && to.toString() == "neoforge@1.21.1") {
            "Neo2612To1211MetadataPass applies only to neoforge@26.1.2 -> neoforge@1.21.1 (got $from -> $to)"
        }
    }

    override fun analyze(projectDir: Path): PassResult = run(projectDir, apply = false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, apply = true)

    private enum class Table { ROOT, MOD, DEP, BUILTIN }
    private data class Row(val text: String, val offset: Int)
    private data class Field(val row: Row, val match: MatchResult) {
        val value get() = match.groups[2]!!
    }
    private data class Block(
        val kind: Table,
        val owner: String? = null,
        val rows: MutableMap<String, Field> = linkedMapOf()
    )
    private data class Edit(
        val file: Path,
        val before: String,
        val after: String,
        val owner: String,
        val pendingDependencies: List<String>
    )
    private data class Translation(
        val text: String,
        val owner: String,
        val pendingDependencies: List<String>
    )

    private fun run(project: Path, apply: Boolean): PassResult {
        val errors = mutableListOf<String>()
        val edits = mutableListOf<Edit>()
        val gradleProps = readGradleProps(project)
        val foundFiles = mutableListOf<Path>()
        if (Files.isDirectory(project)) {
            Files.walk(project).use { paths ->
                paths.filter { it.fileName.toString() == "neoforge.mods.toml" }.sorted().forEach { src ->
                    val parts = project.relativize(src).map { it.toString() }
                    if (parts.size < 5 || parts.takeLast(5).let { it[0] != "src" || it[2] !in setOf("resources", "templates") || it[3] != "META-INF" } ||
                        parts.dropLast(5).any { it in excluded }
                    ) return@forEach
                    foundFiles.add(src)
                    try {
                        require(Files.isRegularFile(src, NOFOLLOW_LINKS)) { "Metadata input is not a regular file" }
                        val before = src.readText()
                        val translated = translate(before, src.parent.parent, gradleProps)
                        edits += Edit(src, before, translated.text, translated.owner, translated.pendingDependencies)
                    } catch (err: IllegalArgumentException) {
                        errors += "${project.relativize(src)}: ${err.message}"
                    }
                }
            }
        }
        if (foundFiles.isEmpty()) {
            // Source-only unit-test fixture without META-INF/neoforge.mods.toml.
            return PassResult(name, emptyList())
        }
        val pending = edits.flatMap { edit ->
            edit.pendingDependencies.map { dep ->
                "${project.relativize(edit.file).invariantSeparatorsPathString}: $EXTERNAL_BINDING_PENDING $dep"
            }
        }
        val changed = edits.filter { it.before != it.after }
        if (apply && errors.isEmpty()) {
            if (staging != null) {
                changed.forEach { staging.stageTextWrite(it.file, it.before, it.after) }
            } else {
                changed.forEach { it.file.writeText(it.after) }
            }
        }
        val notes = buildList {
            if (errors.isEmpty() && edits.singleOrNull()?.file == project.resolve("src/main/resources/META-INF/neoforge.mods.toml")) {
                add(ReportNote("backport-javafml-owner", edits.single().owner))
            }
            pending.forEach { add(ReportNote("backport-external-dependency", it)) }
        }
        return PassResult(
            name,
            changed.map {
                Change(
                    it.file, 1,
                    "Translate required platform dependencies in neoforge.mods.toml to 1.21.1",
                    it.before, it.after, Confidence.HIGH, "backport-literal-mod-metadata"
                )
            },
            errors = errors,
            notes = notes
        )
    }

    private fun translate(input: String, resources: Path, gradleProps: Map<String, String>): Translation {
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
                    title.startsWith("dependencies.") ->
                        Block(Table.DEP, title.removePrefix("dependencies."))
                    title in setOf("mixins", "accessTransformers") -> Block(Table.BUILTIN, title)
                    else -> throw IllegalArgumentException("Metadata table $title needs an explicit loader contract")
                }
                continue
            }
            val field = Field(row, key.matchEntire(row.text) ?: throw IllegalArgumentException("Unsupported metadata field: $t"))
            val fieldKey = field.match.groupValues[1]
            val block = blocks.last()
            require(block.rows.putIfAbsent(fieldKey, field) == null) { "Duplicate metadata key: $fieldKey" }
            val value = field.value.value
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
            val v = field.value.value
            val stripped = v.trim().removeSurrounding("\"").removeSurrounding("'")
            literal.matchEntire(v)?.groupValues?.get(2)
                ?: stripped.takeIf { propInterpolation.matches(it) || ("\${" in it && Regex("""^\[[^\]]*[\])]$""").matches(it)) }
                ?: throw IllegalArgumentException("Expected a simple literal or property interpolation for $k")
        }

        val changes = mutableListOf<Triple<Int, Int, String>>()
        val propInterpolation = Regex("""^\$\{[A-Za-z_][A-Za-z_0-9]*}$""")
        val bracketPropRange = Regex("""^\[(?:[A-Za-z0-9_.-]+|\$\{[A-Za-z_][A-Za-z_0-9]*})(?:,(?:[A-Za-z0-9_.-]+|\$\{[A-Za-z_][A-Za-z_0-9]*})?)?[\])]$""")
        fun Block.setIfLiteral(k: String, expected: Set<String>, next: String) {
            val field = rows[k] ?: throw IllegalArgumentException("Missing metadata field: $k")
            val raw = literal.matchEntire(field.value.value) ?: run {
                val stripped = field.value.value.trim().removeSurrounding("\"").removeSurrounding("'")
                if (propInterpolation.matches(stripped) || ("\${" in stripped && bracketPropRange.matches(stripped))) return
                throw IllegalArgumentException("Expected literal $k")
            }
            val part = raw.groups[2]!!
            if ("\${" in part.value && bracketPropRange.matches(part.value)) return
            require(part.value in expected) { "Unverified $k value: ${part.value}" }
            val start = field.row.offset + field.value.range.first + part.range.first
            changes += Triple(start, start + part.value.length, next)
        }

        fun resolveTemplate(raw: String): String {
            if (!propInterpolation.matches(raw)) return raw
            val keyName = raw.removePrefix("\${").removeSuffix("}")
            return gradleProps[keyName]
                ?: throw IllegalArgumentException("Unresolved template interpolation in metadata: $raw")
        }

        val root = blocks.first()
        require("license" in root.rows) { "Missing mod license metadata" }
        require(root.read("modLoader") in setOf(null, "javafml")) { "Not a Java FML mod" }
        val modBlock = requireNotNull(blocks.filter { it.kind == Table.MOD }.singleOrNull()) {
            "Exactly one mod declaration is required"
        }
        val rawMod = requireNotNull(modBlock.read("modId")) { "Missing modId" }
        val mod = resolveTemplate(rawMod)
        require(idPattern.matches(mod)) { "Invalid modId: $rawMod" }

        val platform = blocks.filter { it.kind == Table.DEP }
        require(platform.all { dep ->
            val owner = dep.owner ?: return@all false
            owner == rawMod || resolveTemplate(owner) == mod
        }) { "Dependency section does not belong to the declared mod" }
        val pairs = platform.map { dependency ->
            val id = requireNotNull(dependency.read("modId")) { "Missing modId in dependency section" }
            id to dependency
        }
        require(pairs.map { it.first }.distinct().size == pairs.size) { "Repeated dependency id" }
        val loader = pairs.singleOrNull { it.first == "neoforge" }?.second
            ?: throw IllegalArgumentException("Missing required neoforge dependency")
        val game = pairs.singleOrNull { it.first == "minecraft" }?.second
            ?: throw IllegalArgumentException("Missing required minecraft dependency")
        val external = pairs.filter { (id, _) -> id != "neoforge" && id != "minecraft" }
        val pendingDependencies = external.mapNotNull { (id, dep) ->
            val range = dep.read("versionRange")
            if (range != null && (externalLowerBound.matches(range) || propInterpolation.matches(range))) id
            else id
        }

        for (builtin in blocks.filter { it.kind == Table.BUILTIN }) {
            val k = if (builtin.owner == "mixins") "config" else "file"
            val path = builtin.rows[k]?.value?.value
            val segments = path?.let { resourceName.matchEntire(it)?.groupValues?.get(2) }?.split('/')
            require(builtin.rows.keys == setOf(k) && segments != null && segments.none { it in setOf("", ".", "..") }) {
                "Unverified ${builtin.owner} resource path"
            }
            val candidateRoots = buildList {
                add(resources)
                if (resources.fileName?.toString() == "templates") {
                    resources.parent?.resolve("resources")?.let { add(it) }
                }
            }
            var foundResource = false
            for (rootDir in candidateRoots) {
                var resource = rootDir
                for (segment in segments) {
                    resource = resource.resolve(segment)
                    require(!Files.isSymbolicLink(resource)) { "Linked ${builtin.owner} resource: ${segments.joinToString("/")}" }
                }
                if (Files.isRegularFile(resource, NOFOLLOW_LINKS)) {
                    foundResource = true
                    break
                }
            }
            require(foundResource) {
                "Missing ${builtin.owner} file in this source set: ${segments.joinToString("/")}"
            }
        }

        val lineBreak = if ("\r\n" in input) "\r\n" else if ("\r" in input) "\r" else "\n"
        val insert = mutableListOf<String>()
        if (root.read("modLoader") == null) insert += "modLoader = \"javafml\""
        if (root.read("loaderVersion") == null) insert += "loaderVersion = \"[1,)\""
        else root.setIfLiteral("loaderVersion", setOf("[1,)", "[4,)", "[2,)"), "[1,)")
        if (insert.isNotEmpty()) changes += Triple(0, 0, insert.joinToString(lineBreak, postfix = lineBreak))
        val loaderRange = loader.read("versionRange")
        val loaderExpected = buildSet {
            add("[26.1.2.126,)")
            add("[26.1.2,)")
            add("[26.1,)")
            add("[21.1,)")
            if (loaderRange != null && (loaderLowerBound.matches(loaderRange) || Regex("""^\[26\.1\.2[^\]]*,\)$""").matches(loaderRange))) add(loaderRange)
        }
        loader.setIfLiteral("versionRange", loaderExpected, "[21.1,)")
        game.setIfLiteral("versionRange", setOf("[26.1.2]", "[26.1.2,26.2)", "[26.1,)", "[1.21.1,1.22)"), "[1.21.1,1.22)")

        val output = StringBuilder(input).also { out ->
            changes.sortedByDescending { it.first }.forEach { (start, end, text) -> out.replace(start, end, text) }
        }.toString()
        return Translation(output, mod, pendingDependencies)
    }

    companion object {
        internal const val EXTERNAL_BINDING_PENDING = "backport-external-dependency-binding-pending:"
    }
}
