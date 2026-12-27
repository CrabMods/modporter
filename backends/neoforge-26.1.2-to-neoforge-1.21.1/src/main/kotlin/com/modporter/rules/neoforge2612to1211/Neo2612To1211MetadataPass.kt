package com.modporter.rules.neoforge2612to1211

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.platforms.PlatformCoordinate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
    override val registeredRuleIds = setOf(
        "backport-literal-mod-metadata",
        "backport-access-transformer-types",
        "backport-mixin-compatibility-level"
    )
    override val order = 19
    override val migratesBuildRoot = true

    private val excluded = setOf(".git", ".gradle", "build", "out", "run", "runs")
    private val key = Regex("""^[ \t]*([A-Za-z_][A-Za-z_0-9]*)[ \t]*=[ \t]*(.*)$""")
    private val header = Regex("""^[ \t]*\[\[[ \t]*((?:[A-Za-z_0-9.]|"[A-Za-z_0-9.-]+"|'[A-Za-z_0-9.-]+'|"?\$\{[ \t]*[A-Za-z_][A-Za-z_0-9]*[ \t]*}"?|'?\$\{[ \t]*[A-Za-z_][A-Za-z_0-9]*[ \t]*}'?)+)[ \t]*]][ \t]*(?:#.*)?$""")
    private val literal = Regex("""^(["'])([A-Za-z0-9_.,()\[\]-]+|\*)\1[ \t]*(?:#.*)?$""")
    private val idPattern = Regex("[a-z][a-z0-9_]{1,63}")
    private val quotedText = Regex("""^(?:"((?:[^"\\\x00-\x08\x0A-\x1F\x7F]|\\[btnfr"\\])*)"|'([^'\x00-\x08\x0A-\x1F\x7F]*)')[ \t]*(?:#.*)?$""")
    private val resourceName = Regex("""^[a-zA-Z_0-9./-]+$""")
    private val bool = Regex("""^(?:true|false)[ \t]*(?:#.*)?$""")
    private val depKeys = setOf("modId", "type", "versionRange", "ordering", "side")
    private val externalLowerBound = Regex("""\[(?:0|[1-9][0-9]*)(?:\.(?:0|[1-9][0-9]*)){0,3},\)""")
    private val loaderLowerBound = Regex("""^\[26(?:\.1(?:\.\d+(?:\.\d+)?)?)?(?:-[A-Za-z0-9._-]+)?,\)$""")

    private val propInterpolation = Regex("""^\$\{[ \t]*([A-Za-z_][A-Za-z_0-9]*)[ \t]*}$""")
    private val anyInterpolation = Regex("""\$\{[ \t]*([A-Za-z_][A-Za-z_0-9]*)[ \t]*}""")

    private fun extractQuotedValue(raw: String): String? {
        val m = quotedText.matchEntire(raw.trim()) ?: return null
        return m.groups[1]?.value ?: m.groups[2]?.value
    }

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

    override fun analyze(projectDir: Path): PassResult = run(projectDir, apply = false).report(projectDir)
    override fun apply(projectDir: Path): PassResult = run(projectDir, apply = true).report(projectDir, staging)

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
        val pendingDependencies: List<String>,
        val accessTransformerFiles: List<Path> = emptyList(),
        val mixinFiles: List<Path> = emptyList()
    )

    private val relocatedTypeMap: Map<String, String> by lazy {
        val stream = javaClass.getResourceAsStream("/rules/neoforge2612to1211/api-types.json")
            ?: return@lazy mapOf("net.minecraft.resources.Identifier" to "net.minecraft.resources.ResourceLocation")
        val root = Json.parseToJsonElement(stream.use { it.readBytes().toString(Charsets.UTF_8) }).jsonObject
        val map = linkedMapOf<String, String>()
        map["net.minecraft.resources.Identifier"] = "net.minecraft.resources.ResourceLocation"
        map["net.minecraft.world.entity.vehicle.boat.Boat"] = "net.minecraft.world.entity.vehicle.Boat"
        for (el in root.getValue("types").jsonArray) {
            val obj = el.jsonObject
            val srcType = obj.getValue("from").jsonPrimitive.content
            val dstType = obj.getValue("to").jsonPrimitive.content
            if (srcType != "net.neoforged.neoforge.data.event.GatherDataEvent.Client") {
                map.putIfAbsent(srcType, dstType)
            }
        }
        map
    }

    private fun rewriteMixinConfig(before: String, resourcesRoot: Path, project: Path): Pair<String, String?> {
        val root = runCatching { Json.parseToJsonElement(before).jsonObject }.getOrElse {
            throw IllegalArgumentException("Malformed Mixin config JSON: ${it.message}")
        }
        var current = before
        var removedRefmap: String? = null
        val compatEl = root["compatibilityLevel"]
        if (compatEl != null) {
            val prim = compatEl.jsonPrimitive
            require(prim.isString) { "Mixin compatibilityLevel must be a string" }
            val level = prim.content
            if (level == "JAVA_25") {
                val re = Regex("""("compatibilityLevel"\s*:\s*")JAVA_25(")""")
                val replaced = re.replace(current) { m -> "${m.groupValues[1]}JAVA_21${m.groupValues[2]}" }
                require(replaced != current) { "Failed to rewrite Mixin compatibilityLevel JAVA_25 -> JAVA_21" }
                current = replaced
            } else {
                val major = Regex("""^JAVA_(\d+)$""").matchEntire(level)?.groupValues?.get(1)?.toIntOrNull()
                if (major != null && major > 21) {
                    throw IllegalArgumentException("Unsupported Mixin compatibilityLevel '$level' for NeoForge 1.21.1 (max JAVA_21)")
                }
            }
        }
        // In Mojang-mapped NeoForge (26.1.2 and 1.21.1 ModDevGradle), no Mixin AP refmap is generated.
        // If a Mixin config declares a dangling `"refmap"` whose file does not exist in resources or generated
        // resources (and build scripts do not configure a refmap generator), remove the dead key so Mixin does
        // not emit a false warning at runtime. Preserve `"refmap"` untouched whenever the file exists.
        val refmapEl = root["refmap"]
        if (refmapEl != null && refmapEl.jsonPrimitive.isString) {
            val refmapName = refmapEl.jsonPrimitive.content
            val safePath = resourceName.matches(refmapName) && refmapName.split('/').none { it in setOf("", ".", "..") }
            val existsInResources = safePath && listOf(
                resourcesRoot,
                project.resolve("src/main/resources"),
                project.resolve("src/generated/resources")
            ).any { dir -> Files.isRegularFile(dir.resolve(refmapName), NOFOLLOW_LINKS) }
            val buildMentionsRefmap = listOf("build.gradle", "build.gradle.kts").any { bn ->
                val bf = project.resolve(bn)
                Files.isRegularFile(bf, NOFOLLOW_LINKS) && "refmap" in bf.readText()
            }
            if (safePath && !existsInResources && !buildMentionsRefmap) {
                val lineRe = Regex("""(?m)^[ \t]*"refmap"[ \t]*:[ \t]*"${Regex.escape(refmapName)}"[ \t]*,?[ \t]*\r?\n""")
                val next = lineRe.replace(current, "")
                if (next != current && runCatching { Json.parseToJsonElement(next).jsonObject }.isSuccess) {
                    current = next
                    removedRefmap = refmapName
                }
            }
        }
        return current to removedRefmap
    }

    private fun rewriteAccessTransformerText(before: String): String {
        val atLineRe = Regex("""^([ \t]*(?:public|protected|private|default)(?:[+-]f)?[ \t]+)([A-Za-z0-9_.$]+)(.*)$""")
        val descTypeRe = Regex("""L(net/(?:minecraft|neoforged/neoforge)/[^;$]+)""")
        val nl = if ("\r\n" in before) "\r\n" else "\n"
        val trailingNl = before.endsWith("\n") || before.endsWith("\r")
        val lines = before.split(Regex("\r\n|\n|\r")).let { if (trailingNl && it.last().isEmpty()) it.dropLast(1) else it }
        val out = lines.map { line ->
            val trimmed = line.trimStart()
            if (trimmed.isEmpty() || trimmed.startsWith('#')) return@map line
            val m = atLineRe.matchEntire(line) ?: return@map line
            val prefix = m.groupValues[1]
            val rawTarget = m.groupValues[2]
            val rest = m.groupValues[3]
            val dollarIdx = rawTarget.indexOf('$')
            val outer = if (dollarIdx >= 0) rawTarget.substring(0, dollarIdx) else rawTarget
            val suffix = if (dollarIdx >= 0) rawTarget.substring(dollarIdx) else ""
            val mappedOuter = relocatedTypeMap[outer] ?: outer
            val mappedRest = descTypeRe.replace(rest) { dm ->
                val slashOwner = dm.groupValues[1]
                val dotOwner = slashOwner.replace('/', '.')
                val mappedDot = relocatedTypeMap[dotOwner]
                if (mappedDot != null) "L" + mappedDot.replace('.', '/') else dm.value
            }
            prefix + mappedOuter + suffix + mappedRest
        }
        return out.joinToString(nl) + if (trailingNl) nl else ""
    }

    private fun run(project: Path, apply: Boolean): PassResult {
        val errors = mutableListOf<String>()
        val edits = mutableListOf<Edit>()
        val atEdits = mutableListOf<Triple<Path, String, String>>()
        val mixinEdits = mutableListOf<Triple<Path, String, String>>()
        val removedRefmapNotes = mutableListOf<String>()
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
                        for (atFile in translated.accessTransformerFiles.distinct()) {
                            val atBefore = atFile.readText()
                            val atAfter = rewriteAccessTransformerText(atBefore)
                            if (atBefore != atAfter) {
                                atEdits += Triple(atFile, atBefore, atAfter)
                            }
                        }
                        for (mixinFile in translated.mixinFiles.distinct()) {
                            val mixinBefore = mixinFile.readText()
                            val (mixinAfter, removedRefmap) = rewriteMixinConfig(mixinBefore, src.parent.parent, project)
                            if (mixinBefore != mixinAfter) {
                                mixinEdits += Triple(mixinFile, mixinBefore, mixinAfter)
                            }
                            if (removedRefmap != null) {
                                removedRefmapNotes += "${project.relativize(mixinFile).invariantSeparatorsPathString}: removed unbacked Mojang-mapped refmap '$removedRefmap'"
                            }
                        }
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
        val uniqueAtEdits = atEdits.distinctBy { it.first.toAbsolutePath().normalize() }
        val uniqueMixinEdits = mixinEdits.distinctBy { it.first.toAbsolutePath().normalize() }
        if (apply && errors.isEmpty()) {
            if (staging != null) {
                changed.forEach { staging.stageTextWrite(it.file, it.before, it.after) }
                uniqueAtEdits.forEach { (f, b, a) -> staging.stageTextWrite(f, b, a) }
                uniqueMixinEdits.forEach { (f, b, a) -> staging.stageTextWrite(f, b, a) }
            } else {
                changed.forEach { it.file.writeText(it.after) }
                uniqueAtEdits.forEach { (f, _, a) -> f.writeText(a) }
                uniqueMixinEdits.forEach { (f, _, a) -> f.writeText(a) }
            }
        }
        val notes = buildList {
            if (errors.isEmpty() && edits.singleOrNull()?.file == project.resolve("src/main/resources/META-INF/neoforge.mods.toml")) {
                add(ReportNote("backport-javafml-owner", edits.single().owner))
            }
            pending.forEach { add(ReportNote("backport-external-dependency", it)) }
            removedRefmapNotes.distinct().forEach { add(ReportNote("backport-mixin-refmap", it)) }
        }
        return PassResult(
            name,
            changed.map {
                Change(
                    it.file, 1,
                    "Translate required platform dependencies in neoforge.mods.toml to 1.21.1",
                    it.before, it.after, Confidence.HIGH, "backport-literal-mod-metadata"
                )
            } + uniqueAtEdits.map { (f, b, a) ->
                Change(
                    f, 1,
                    "Translate relocated 26.1.2 class names in Access Transformer to 1.21.1",
                    b, a, Confidence.HIGH, "backport-access-transformer-types"
                )
            } + uniqueMixinEdits.map { (f, b, a) ->
                Change(
                    f, 1,
                    "Downgrade Mixin compatibilityLevel JAVA_25 -> JAVA_21 for NeoForge 1.21.1",
                    b, a, Confidence.HIGH, "backport-mixin-compatibility-level"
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
                    title.startsWith("dependencies.") -> {
                        val rawOwner = title.removePrefix("dependencies.")
                        val unquoted = rawOwner.removeSurrounding("\"").removeSurrounding("'")
                        Block(Table.DEP, unquoted)
                    }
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

        val bracketPropRange = Regex("""^\[(?:[A-Za-z0-9_.-]+|\$\{[ \t]*[A-Za-z_][A-Za-z_0-9]*[ \t]*})(?:,(?:[A-Za-z0-9_.-]+|\$\{[ \t]*[A-Za-z_][A-Za-z_0-9]*[ \t]*})?)?[\])]$""")

        fun Block.read(k: String): String? = rows[k]?.let { field ->
            val v = field.value.value
            val stripped = extractQuotedValue(v)
            literal.matchEntire(v)?.groupValues?.get(2)
                ?: stripped?.takeIf { propInterpolation.matches(it) || ("\${" in it && bracketPropRange.matches(it)) }
                ?: throw IllegalArgumentException("Expected a simple literal or property interpolation for $k")
        }

        val changes = mutableListOf<Triple<Int, Int, String>>()
        fun Block.setIfLiteral(k: String, expected: Set<String>, next: String) {
            val field = rows[k] ?: throw IllegalArgumentException("Missing metadata field: $k")
            val raw = literal.matchEntire(field.value.value) ?: run {
                val stripped = extractQuotedValue(field.value.value) ?: ""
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
            val m = propInterpolation.matchEntire(raw) ?: return raw
            val keyName = m.groupValues[1]
            return gradleProps[keyName]
                ?: throw IllegalArgumentException("Unresolved template interpolation in metadata: $raw")
        }

        fun resolvePathTemplate(raw: String, ownerName: String): String {
            if ("\${" !in raw) return raw
            val resolved = anyInterpolation.replace(raw) { m ->
                val keyName = m.groupValues[1]
                gradleProps[keyName]
                    ?: throw IllegalArgumentException("Unresolved template interpolation in $ownerName path: ${m.value}")
            }
            require("\${" !in resolved) { "Malformed template interpolation in $ownerName path: $raw" }
            return resolved
        }

        val root = blocks.first()
        require("license" in root.rows) { "Missing mod license metadata" }
        require(root.read("modLoader") in setOf(null, "javafml", "lowcodefml")) { "Unsupported modLoader (expected javafml or lowcodefml)" }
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
        val external = pairs.filter { (id, _) -> id != "neoforge" && id != "minecraft" }
        val pendingDependencies = external.mapNotNull { (id, dep) ->
            val range = dep.read("versionRange")
            if (range != null && (externalLowerBound.matches(range) || propInterpolation.matches(range))) id
            else id
        }

        val accessTransformerFiles = mutableListOf<Path>()
        val mixinFiles = mutableListOf<Path>()
        for (builtin in blocks.filter { it.kind == Table.BUILTIN }) {
            val k = if (builtin.owner == "mixins") "config" else "file"
            val path = builtin.rows[k]?.value?.value
            val resolvedPath = path?.let { extractQuotedValue(it) }?.let { resolvePathTemplate(it, builtin.owner ?: k) }
            val segments = resolvedPath?.takeIf { resourceName.matches(it) }?.split('/')
            require(builtin.rows.keys == setOf(k) && segments != null && segments.none { it in setOf("", ".", "..") }) {
                "Unverified ${builtin.owner} resource path"
            }
            val candidateRoots = buildList {
                add(resources)
                if (resources.fileName?.toString() == "templates") {
                    resources.parent?.resolve("resources")?.let { add(it) }
                }
            }
            var foundPath: Path? = null
            for (rootDir in candidateRoots) {
                var resource = rootDir
                for (segment in segments) {
                    resource = resource.resolve(segment)
                    require(!Files.isSymbolicLink(resource)) { "Linked ${builtin.owner} resource: ${segments.joinToString("/")}" }
                }
                if (Files.isRegularFile(resource, NOFOLLOW_LINKS)) {
                    foundPath = resource
                    break
                }
            }
            val resolvedFile = requireNotNull(foundPath) {
                "Missing ${builtin.owner} file in this source set: ${segments.joinToString("/")}"
            }
            if (builtin.owner == "accessTransformers") {
                accessTransformerFiles.add(resolvedFile)
            } else if (builtin.owner == "mixins") {
                mixinFiles.add(resolvedFile)
            }
        }

        val lineBreak = if ("\r\n" in input) "\r\n" else if ("\r" in input) "\r" else "\n"
        val insert = mutableListOf<String>()
        if (root.read("modLoader") == null) insert += "modLoader = \"javafml\""
        if (root.read("loaderVersion") == null) insert += "loaderVersion = \"[1,)\""
        else {
            val rawLoader = root.read("loaderVersion")
            val loaderVersions = buildSet {
                addAll(listOf("[1,)", "[2,)", "[4,)", "[10,)", "[11,)"))
                if (rawLoader != null && Regex("""^\[(?:10|11)(?:\.\d+)*,\)$""").matches(rawLoader)) add(rawLoader)
            }
            root.setIfLiteral("loaderVersion", loaderVersions, "[1,)")
        }
        if (insert.isNotEmpty()) changes += Triple(0, 0, insert.joinToString(lineBreak, postfix = lineBreak))
        val loaderRange = loader.read("versionRange")
        val loaderExpected = buildSet {
            add("[26.1.2.126,)")
            add("[26.1.2,)")
            add("[26.1,)")
            add("[26,)")
            add("[21.1,)")
            if (loaderRange != null && (loaderLowerBound.matches(loaderRange) || Regex("""^\[26\.1\.2[^\]]*,\)$""").matches(loaderRange))) add(loaderRange)
        }
        loader.setIfLiteral("versionRange", loaderExpected, "[21.1,)")
        game?.setIfLiteral(
            "versionRange",
            setOf(
                "[26.1.2]", "[26.1.2,)", "[26.1.2,26.2)", "[26.1.2,26.2]",
                "[26.1.1,)", "[26.1.1,26.2)", "[26.1.1,26.2]",
                "[26.1,26.2)", "[26.1,26.2]", "[26.1,)", "[1.21.1,1.22)"
            ),
            "[1.21.1,1.22)"
        )

        val output = StringBuilder(input).also { out ->
            changes.sortedByDescending { it.first }.forEach { (start, end, text) -> out.replace(start, end, text) }
        }.toString()
        return Translation(output, mod, pendingDependencies, accessTransformerFiles, mixinFiles)
    }

    companion object {
        internal const val EXTERNAL_BINDING_PENDING = "backport-external-dependency-binding-pending:"
    }
}
