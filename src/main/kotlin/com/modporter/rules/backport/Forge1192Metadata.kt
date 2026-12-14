package com.modporter.rules.backport

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** The official target MDK uses a combined JavaFML resource and data pack with independent format numbers. */
internal object Forge1192Metadata : Pass {
    override val name = "Forge 1.19.2 metadata"
    override val order = 20
    private val minecraftSourceRange = Regex("""[\[(]1\.20(?:\.1)?[ \t]*(?:,[ \t]*[0-9A-Za-z.+-]*)?[\])]""")
    private val forgeSourceRange = Regex("""[\[(]4[67](?:\.\d+){0,2}[ \t]*(?:,[ \t]*[0-9A-Za-z.+-]*)?[\])]""")
    private val keyValue = Regex("""^[ \t]*([A-Za-z][A-Za-z0-9]*)[ \t]*=[ \t]*(["'])([^"']*)\2[ \t]*(?:#.*)?$""")
    private val header = Regex("""^[ \t]*(\[\[?)([A-Za-z0-9_.-]+)(\]\]?)[ \t]*(?:#.*)?$""")
    private val packKeys = mapOf("pack_format" to 9, "forge:resource_pack_format" to 9, "forge:data_pack_format" to 10)
    private val sourcePackKeys = mapOf("pack_format" to 15, "forge:resource_pack_format" to 15, "forge:data_pack_format" to 15)
    private val packFormat = Regex("""("pack_format"[ \t\r\n]*:[ \t\r\n]*)15\b""")

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private data class Planned(val path: Path, val before: String, val after: String, val changes: List<Change>)

    private fun run(project: Path, write: Boolean): PassResult {
        val resources = project.resolve("src/main/resources")
        val toml = resources.resolve("META-INF/mods.toml")
        val pack = resources.resolve("pack.mcmeta")
        return try {
            val files = listOf(toml to { path: Path, text: String -> planToml(project, path, text) }, pack to ::planPack)
            val plans = files.mapNotNull { (path, plan) ->
                if (!path.exists(LinkOption.NOFOLLOW_LINKS)) return@mapNotNull null
                require(path.isRegularFile(LinkOption.NOFOLLOW_LINKS)) { "Non-regular native metadata: $path" }
                plan(path, path.readText())
            }
            if (write) plans.filter { it.before != it.after }.forEach { it.path.writeText(it.after) }
            PassResult(name, plans.flatMap { it.changes })
        } catch (e: IllegalArgumentException) {
            PassResult(name, emptyList(), errors = listOf(e.message ?: "Unsupported Forge metadata"))
        }
    }

    private fun change(path: Path, text: String, start: Int, from: String, to: String, id: String) =
        Change(path, text.take(start).count { it == '\n' } + 1, "Retarget native Forge metadata", from, to, Confidence.HIGH, id)

    private fun planPack(path: Path, text: String): Planned {
        val root = Json.parseToJsonElement(text) as? JsonObject
        val pack = root?.get("pack") as? JsonObject
        require(root != null && root.keys == setOf("pack") && pack != null) { "Unsupported pack.mcmeta structure" }
        require("supported_formats" !in pack && "overlays" !in pack) { "Newer pack format ranges or overlays need their own semantic backport" }
        fun value(key: String) = (pack[key] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
        val common = value("pack_format")
        val existing = packKeys.keys.filter(pack::contains)
        require(existing.all { key -> Regex("\"${Regex.escape(key)}\"[ \\t\\r\\n]*:").findAll(text).count() == 1 }) {
            "Ambiguous native pack format fields"
        }
        if (existing.size == 3 && packKeys.all { value(it.key) == it.value }) return Planned(path, text, text, emptyList())
        require(common == 15 && existing.all { value(it) == sourcePackKeys[it] }) { "Unsupported source or mixed pack format versions" }
        // Record the resulting deterministic metadata bytes. All actual description
        // and non-version fields survive as their original parsed JSON values.
        require(packFormat.findAll(text).count() == 1) { "Missing unique literal source pack_format" }
        val migrated = JsonObject(linkedMapOf("pack" to JsonObject(pack.toMutableMap().also {
            for ((key, version) in packKeys) it[key] = JsonPrimitive(version)
        }))).toString() + "\n"
        return Planned(path, text, migrated, listOf(change(path, text, packFormat.find(text)!!.range.first,
            "pack_format=15", "pack_format=9; forge:resource_pack_format=9; forge:data_pack_format=10", "forge1192-dual-native-pack")))
    }

    /**
     * Forge MDK's Groovy processResources expands a literal mod_id property in two
     * known table keys. Recognize their template forms without treating arbitrary
     * interpolation as TOML or reformatting the untouched table and dependencies.
     */
    private fun nativeModIdTemplateBinding(project: Path, toml: String): Boolean {
        val build = project.resolve("build.gradle")
        val properties = project.resolve("gradle.properties")
        if (!build.isRegularFile(LinkOption.NOFOLLOW_LINKS) ||
            !properties.isRegularFile(LinkOption.NOFOLLOW_LINKS)) return false
        val p = properties.readText()
        if (p.startsWith('\uFEFF') || p.lineSequence().map(String::trim).filterNot {
                it.startsWith("#") || it.startsWith("!")
            }.any { it.substringBefore('=').contains('\\') || it.endsWith('\\') }) return false
        val key = Regex("""(?m)^[ \t]*mod_id(?:[ \t]*[=:]|[ \t]+|\r?$)""").findAll(p).toList()
        val value = Regex("""(?m)^[ \t]*mod_id[ \t]*=[ \t]*[a-z][a-z0-9_]{1,63}[ \t]*\r?$""")
        if (key.size != 1 || value.findAll(p).count() != 1) return false
        val g = build.readText()
        val blocks = Regex("""(?m)^tasks\.named\('processResources', ProcessResources\)\.configure \{\r?\n[\s\S]+?\r?\n\}\r?$""")
            .findAll(g).toList()
        val block = blocks.singleOrNull() ?: return false
        if (!simpleTopLevelGroovyPrefix(g.substring(0, block.range.first))) return false
        val lines = block.value.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        val mapEnd = lines.indexOf("]")
        if (mapEnd < 3 || lines[1] != "var replaceProperties = [") return false
        val expand = listOf(
            "inputs.properties replaceProperties",
            "filesMatching(['META-INF/mods.toml', 'pack.mcmeta']) {",
            "expand replaceProperties + [project: project]", "}"
        )
        if (lines.drop(mapEnd + 1).take(expand.size) != expand) return false
        val tail = lines.drop(mapEnd + 1 + expand.size)
        val extra = tail != listOf("}")
        if (extra && !rootLogoCopy(project, g, toml, tail)) return false
        val parts = lines.subList(2, mapEnd).joinToString(" ").removeSuffix(",").split(',').map(String::trim)
        val pair = Regex("""([A-Za-z_][A-Za-z0-9_]*)[ \t]*:[ \t]*([A-Za-z_][A-Za-z0-9_]*)""")
        val pairs = parts.map { pair.matchEntire(it)?.groupValues ?: return false }
        if (extra && pairs.any { it[1] != it[2] }) return false
        return pairs.map { it[1] }.distinct().size == pairs.size &&
            pairs.singleOrNull { it[1] == "mod_id" }?.get(2) == "mod_id"
    }

    private const val GENERATED_ROOT = "sourceSets.main.resources { srcDir 'src/generated/resources' }"

    // A sibling copy spec can be disjoint from expansion. Prove only a
    // single unmapped project-root image named by the mods table. Do not
    // evaluate Groovy, decode the image or change any copy instructions.
    private fun rootLogoCopy(project: Path, build: String, toml: String, lines: List<String>): Boolean {
        if (lines.size != 4 || lines.first() != "from(project.projectDir) {" ||
            lines.takeLast(2) != listOf("}", "}")) return false
        val name = Regex("""include '([A-Za-z0-9][A-Za-z0-9_-]*\.png)'""")
            .matchEntire(lines[1])?.groupValues?.get(1) ?: return false
        val statements = build.lineSequence().map(String::trim).filterNot { it.startsWith("//") }.toList()
        val activeBuild = statements.joinToString("\n")
        if (Regex("""\bprocessResources\b""").findAll(activeBuild).count() != 1 ||
            Regex("""\bProcessResources\b""").findAll(activeBuild).count() != 1 ||
            Regex("""\b(?:sourceSets|mod_id|project|projectDir)\s*=""").containsMatchIn(activeBuild)) return false
        val extraRoots = statements.filter {
            Regex("""\bsrcDirs?\b""").containsMatchIn(it) ||
                Regex("""\bsourceSets\s*\.\s*main\s*\.\s*resources\b""").containsMatchIn(it)
        }.toList()
        if (extraRoots.isNotEmpty() &&
            extraRoots != listOf(GENERATED_ROOT)) return false

        // A declaration inside a comment or another value does not bind.
        val active = toml.lineSequence().map(String::trim).filter {
            it.isNotEmpty() && !it.startsWith('#')
        }.toList()
        val section = Regex("""\[\[mods\]\][ \t]*(?:#.*)?""")
        val start = active.indices.singleOrNull { section.matches(active[it]) } ?: return false
        if (active.take(start).any { !keyValue.matches(it) }) return false
        val declarations = active.drop(start + 1).takeWhile { !it.startsWith('[') }
        val fields = mutableMapOf<String, String>()
        for (line in declarations) {
            if (Regex("""description[ \t]*=[ \t]*'''\$\{mod_description\}'''[ \t]*(?:#.*)?""").matches(line)) continue
            val match = keyValue.matchEntire(line) ?: return false
            if (fields.put(match.groupValues[1], match.groupValues[3]) != null) return false
        }
        if (fields["modId"] != "\${mod_id}" || fields["logoFile"] != name) return false

        // Refuse links and case-folded duplicates in the supported roots.
        return try {
            val root = project.toAbsolutePath().normalize()
            if (generateSequence(root) { it.parent }.any(Files::isSymbolicLink)) return false
            val logo = root.resolve(name)
            if (!logo.isRegularFile(LinkOption.NOFOLLOW_LINKS)) return false
            fun copies(parent: Path): Int = Files.newDirectoryStream(parent).use { paths ->
                paths.count { it.fileName.toString().equals(name, ignoreCase = true) }
            }
            if (copies(root) != 1) return false
            roots@ for (relative in listOf("src/main/resources", "src/generated/resources")) {
                var dir = root
                for (part in relative.split('/')) {
                    dir = dir.resolve(part)
                    if (Files.notExists(dir, LinkOption.NOFOLLOW_LINKS)) continue@roots
                    if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return false
                }
                if (copies(dir) != 0) return false
            }
            val resources = root.resolve("src/main/resources")
            val meta = resources.resolve("META-INF")
            if (!Files.isDirectory(meta, LinkOption.NOFOLLOW_LINKS)) return false
            listOf(meta.resolve("mods.toml"), resources.resolve("pack.mcmeta"),
                root.resolve("build.gradle"), root.resolve("gradle.properties")).all {
                it.isRegularFile(LinkOption.NOFOLLOW_LINKS) && !Files.isSameFile(it, logo)
            }
        } catch (_: java.io.IOException) {
            false
        } catch (_: java.nio.file.DirectoryIteratorException) {
            false
        }
    }

    // Limit this rule to the simple active MDK task scope. Prefixes containing
    // opaque Groovy literal forms are left for a full build-model parser.
    private fun simpleTopLevelGroovyPrefix(prefix: String): Boolean {
        var depth = 0
        val delimiters = mutableListOf<Char>()
        var quote: Char? = null
        var i = 0
        while (i < prefix.length) {
            val c = prefix[i]
            if (quote != null) {
                when (c) {
                    '\\' -> i++
                    quote -> quote = null
                    '\n', '\r' -> return false
                }
            } else when (c) {
                '\'', '"' -> {
                    if (prefix.getOrNull(i + 1) == c && prefix.getOrNull(i + 2) == c) return false
                    quote = c
                }
                '/' -> {
                    if (prefix.getOrNull(i + 1) != '/') return false
                    val lineEnd = prefix.indexOf('\n', i)
                    i = if (lineEnd < 0) prefix.length else lineEnd
                }
                '\\' -> return false
                '{' -> { depth++; delimiters.add('}') }
                '(' -> delimiters.add(')')
                '[' -> delimiters.add(']')
                '}', ')', ']' -> {
                    if (delimiters.isEmpty() || delimiters.removeAt(delimiters.lastIndex) != c) return false
                    if (c == '}') depth--
                }
            }
            i++
        }
        val statements = prefix.lineSequence().map(String::trim)
            .filter { it.isNotEmpty() && !it.startsWith("//") }.toList()
        if (quote != null || depth != 0 || delimiters.isNotEmpty()) return false
        val previous = if (statements.lastOrNull() == GENERATED_ROOT) {
            // This one complete statement neither guards nor calls the next
            // task. Its own prefix must still end at the original boundary.
            val before = statements.dropLast(1)
            if (before.any { Regex("""\b(?:sourceSets|srcDirs?)\b""").containsMatchIn(it) }) return false
            before.lastOrNull()
        } else statements.lastOrNull()
        return previous == null || previous == "}"
    }

    private fun planToml(project: Path, path: Path, text: String): Planned {
        val mutable = StringBuilder(text)
        val changes = mutableListOf<Change>()
        val bounds = mutableListOf<Pair<IntRange, String>>()
        var mode = "root"
        var table = mutableMapOf<String, MatchResult>()
        var multiline: String? = null
        var loaderSeen = false
        var dependencyMandatory: Boolean? = null
        val mandatoryLiteral = Regex("""^[ \t]*mandatory[ \t]*=[ \t]*(true|false)[ \t]*(?:#.*)?$""")
        val typedDependencyAssignment = Regex("""^[ \t]*(?:type|mandatory)\b.*$""")
        val mdkPlaceholder = "\${mod_id}"
        val templateHeaders = mapOf(
            Regex("""^[ \t]*\[\[dependencies\.${Regex.escape(mdkPlaceholder)}\]\][ \t]*(?:#.*)?$""") to "dependencies.template",
            Regex("""^[ \t]*\[modproperties\.${Regex.escape(mdkPlaceholder)}\][ \t]*(?:#.*)?$""") to "modproperties.template",
        )
        val templateBinding by lazy { nativeModIdTemplateBinding(project, text) }
        fun plainVersion(current: String, target: String, expected: Regex, property: String): String? {
            if (current == target || current == "${'$'}{$property}") return null
            require(expected.matches(current)) { "Unsupported Forge source range $current in $path" }
            return target
        }
        fun flush() {
            fun edit(key: String, target: String, expected: Regex, property: String) {
                val match = requireNotNull(table[key]) { "Missing literal native version field $key in $path" }
                val group = match.groups[3]!!
                val replacement = plainVersion(group.value, target, expected, property) ?: return
                bounds += group.range to replacement
                changes += change(path, text, group.range.first, group.value, replacement, "forge1192-toml-$key")
            }
            if (mode == "root") {
                val loader = table["modLoader"]?.groupValues?.get(3)
                require(loader == "javafml" || loader == "lowcodefml") { "Unsupported source Forge loader $loader" }
                edit("loaderVersion", "[43,)", forgeSourceRange, "loader_version_range")
                loaderSeen = true
            } else if (mode.startsWith("dependencies.")) {
                // Forge 43 ModInfo.ModVersion reads a required Boolean mandatory and
                // does not read the modern type key. Remove only a provably redundant key.
                table["type"]?.let { typed ->
                    val meaning = when (typed.groupValues[3]) {
                        "required" -> true
                        "optional" -> false
                        else -> throw IllegalArgumentException("Unsupported native dependency type in $path")
                    }
                    require(dependencyMandatory == meaning) { "Dependency type/mandatory semantics disagree in $path" }
                    val prop = typed.groups[1]!!.range.first
                    val first = text.lastIndexOf('\n', prop - 1) + 1
                    val after = text.indexOf('\n', first).let { if (it < 0) text.length else it + 1 }
                    val line = text.substring(first, after)
                    require(line.trimEnd().substringAfter('#', "").trim() in setOf("", "mandatory")) {
                        "Unreviewed dependency type annotation in $path"
                    }
                    bounds += (first until after) to ""
                    changes += change(path, text, first, line.trimEnd(), "", "forge1192-toml-redundant-type")
                }
                when (table["modId"]?.groupValues?.get(3)) {
                    "minecraft" -> edit("versionRange", "[1.19.2]", minecraftSourceRange, "minecraft_version_range")
                    "forge" -> edit("versionRange", "[43,)", forgeSourceRange, "forge_version_range")
                    null -> require(false) { "Indirect or absent dependency modId in $path" }
                }
            }
            table = mutableMapOf()
            dependencyMandatory = null
        }
        for (line in Regex("[^\r\n]+").findAll(text)) {
            val raw = line.value
            val delim = multiline
            if (delim != null) {
                if (raw.contains(delim)) multiline = null
                continue
            }
            if (raw.trimStart().startsWith('#')) continue
            val triple = listOf("'''", "\"\"\"").map { it to raw.indexOf(it) }.filter { it.second >= 0 }.minByOrNull { it.second }
            if (triple != null) {
                if (raw.indexOf(triple.first, triple.second + 3) < 0) multiline = triple.first
                continue
            }
            val section = header.matchEntire(raw)
            val template = templateHeaders.entries.singleOrNull { (pattern, _) -> pattern.matches(raw) }?.value
            if (section != null || template != null) {
                require(template == null || templateBinding) { "Unproved MDK mod_id table expansion in $path" }
                flush()
                mode = template ?: section!!.groupValues[2]
                continue
            }
            require(!raw.trimStart().startsWith('[')) { "Unsupported TOML table in $path" }
            if (mode.startsWith("dependencies.")) {
                val mandatory = mandatoryLiteral.matchEntire(raw)
                if (mandatory != null) {
                    require(dependencyMandatory == null) { "Duplicate dependency mandatory in $path" }
                    dependencyMandatory = mandatory.groupValues[1] == "true"
                    continue
                }
                if (typedDependencyAssignment.matches(raw)) {
                    require(keyValue.matchEntire(raw)?.groupValues?.get(1) == "type") {
                        "Unsupported dependency mandatory or type assignment in $path"
                    }
                }
            }
            val local = keyValue.matchEntire(raw) ?: continue
            val key = local.groupValues[1]
            if (key !in setOf("modLoader", "loaderVersion", "versionRange", "modId") &&
                !(key == "type" && mode.startsWith("dependencies."))) continue
            // Kotlin match ranges are relative to an input string. Keep absolute
            // offsets in the table without reinterpreting any quoted string bytes.
            val absolute = absoluteGroups(local, line.range.first)
            require(table.put(key, absolute) == null) { "Duplicate Forge metadata key $key" }
        }
        require(multiline == null) { "Unclosed TOML multiline string" }
        flush()
        require(loaderSeen) { "No literal JavaFML metadata found" }
        for ((loc, value) in bounds.sortedByDescending { it.first.first }) mutable.replace(loc.first, loc.last + 1, value)
        return Planned(path, text, mutable.toString(), changes)
    }

    private fun absoluteGroups(match: MatchResult, offset: Int): MatchResult = object : MatchResult by match {
        override val groups: MatchGroupCollection = object : AbstractCollection<MatchGroup?>(), MatchGroupCollection {
            override val size = match.groups.size
            override fun iterator() = (0 until size).map { get(it) }.iterator()
            override fun get(index: Int): MatchGroup? = match.groups[index]?.let {
                MatchGroup(it.value, (it.range.first + offset)..(it.range.last + offset))
            }
        }
    }

    override val registeredRuleIds = setOf(
        "forge1192-dual-native-pack",
        "forge1192-toml-loaderVersion",
        "forge1192-toml-versionRange",
        "forge1192-toml-redundant-type",
    )
}
