package com.modporter.rules.backport

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PlannedChangesAwarePass
import com.modporter.core.pipeline.PassResult
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Narrow Forge→Forge version-property rule. It deliberately does not update
 * dependency pins, mod IDs, arbitrary mentions of 1.20.1, or unsupported mapping channels.
 */
internal object Forge1192VersionProperties : PlannedChangesAwarePass {
    override val name = "Forge 1.19.2 version properties"
    override val order = 10
    override val migratesBuildRoot = true
    private val literal = Regex("""(?m)^([ \t]*)([A-Za-z][A-Za-z0-9_.-]*)([ \t]*=[ \t]*)([^\r\n]*?)([ \t]*)(?=\r?$)""")
    private val recognised = mapOf(
        "minecraft" to listOf("minecraft_version", "mc_version", "minecraftVersion", "mcversion"),
        "forge" to listOf("forge_version", "forgeVersion", "forgeversion"),
        "channel" to listOf("mapping_channel", "mcp_channel", "mappingChannel"),
        "mapping" to listOf("mapping_version", "mcp_mappings", "mappingVersion"),
        "minecraftRange" to listOf("minecraft_version_range", "minecraftVersionRange"),
        "forgeRange" to listOf("forge_version_range", "forgeVersionRange"),
        "loaderRange" to listOf("loader_version_range", "loaderVersionRange")
    )
    private val sourceVersion = "1.20.1"
    private val targetVersion = "1.19.2"
    private val targetForge = "43.5.0"

    // This is a veto on conflicting Groovy consumers, not an interpreter or another
    // mapping channel. An official property alone cannot retarget a literal or a call
    // that reads different keys. Use the same historical-owner snapshot as GradlePins.
    private val mappingsWord = Regex("""(?<![\w$])mappings(?![\w$])""")
    private val minecraftBlock = Regex("""(?m)^[ \t]*minecraft[ \t]*\{""")
    private val mappingRead = """(?:project\.)?[A-Za-z_]\w*"""
    private val mappingCall = Regex(
        """mappings(?:[ \t]+|[ \t]*(\()\s*)channel\s*:\s*('official'|"official"|$mappingRead)\s*,\s*""" +
            """version\s*:\s*('1\.19\.2'|"1\.19\.2"|$mappingRead)[ \t]*(\))?[ \t]*(?=[;\r\n}]|\z)"""
    )

    internal fun mappingConsumerMatches(script: String, properties: String): Boolean {
        if (!mappingsWord.containsMatchIn(script) && "\\u" !in script) return true
        val rows = literal.findAll(properties).toList()
        fun role(key: String) = rows.filter { it.groupValues[2] in recognised.getValue(key) }
        val channels = role("channel")
        // Other property families are handled (or refused) by the version pass.
        if (channels.none { it.groupValues[4] == "official" }) return true
        val code = mappingCode(script) ?: return false
        val uses = mappingsWord.findAll(code).toList()
        if (uses.isEmpty()) return true
        val start = uses.singleOrNull()?.range?.first ?: return false
        val open = minecraftBlock.findAll(code).singleOrNull()?.range?.last ?: return false
        var depth = 0
        var inside = false
        for ((index, c) in code.withIndex()) {
            if (index == start && (!inside || depth != 1)) return false
            if (c == '{') {
                if (index == open) {
                    if (depth != 0) return false
                    inside = true
                }
                depth++
            } else if (c == '}') {
                if (--depth < 0) return false
                if (depth == 0) inside = false
            }
        }
        if (depth != 0 || code.take(start).trimEnd(' ', '\t').lastOrNull() !in listOf('\r', '\n', '{', ';')) return false
        val call = mappingCall.matchAt(code, start) ?: return false
        if ((call.groups[1] == null) != (call.groups[4] == null)) return false
        val next = code.substring(call.range.last + 1).trimStart().firstOrNull()
        if (next != null && next !in "};" && !next.isJavaIdentifierStart()) return false
        if (Regex("""\bproject\s*(?:=(?!=)|->)|\b(?:def|var|final)\s+project\b""").containsMatchIn(code)) return false
        val channel = channels.singleOrNull() ?: return false
        val mapping = role("mapping").singleOrNull() ?: return false
        fun bound(expression: String, row: MatchResult): Boolean {
            val key = row.groupValues[2]
            if (expression.removePrefix("project.") != key) return false
            // A second active occurrence may declare, shadow or override this property.
            return Regex("""(?<![\w$])$key(?![\w$])""").findAll(code).singleOrNull() != null
        }
        val (_, source, version) = call.destructured
        if (source !in setOf("'official'", "\"official\"") && !bound(source, channel)) return false
        return if (version in setOf("'1.19.2'", "\"1.19.2\"")) mapping.groupValues[4] == targetVersion
        else bound(version, mapping)
    }

    // Only veto direct Forge dependency declarations. Do not edit a coordinate or
    // treat a matching property as evidence that a literal follows that property.
    private val dependenciesBlock = Regex("""(?m)^[ \t]*dependencies[ \t]*\{""")
    private val minecraftDependency = Regex("""(?<![\w$])minecraft(?:[ \t]+|[ \t]*(\()\s*)(@\d+@|\[)""")
    private val forgeMap = Regex(
        """\[\s*group\s*:\s*(@\d+@)\s*,\s*name\s*:\s*(@\d+@)\s*,\s*version\s*:\s*(@\d+@)\s*,?\s*]"""
    )

    internal fun forgeCoordinateMatches(script: String, properties: String): Boolean {
        if ("net.minecraftforge:forge:" !in script && ("'net.minecraftforge'" !in script && "\"net.minecraftforge\"" !in script)) return true
        val tokens = mutableListOf<String>()
        val code = mappingCode(script, tokens) ?: return false
        fun token(mark: String) = tokens[mark.substring(1, mark.lastIndex).toInt()]
        fun exact(mark: String, word: String) = token(mark) in setOf("'$word'", "\"$word\"")
        var declaration = -1
        for (call in minecraftDependency.findAll(code)) {
            val argument = call.groupValues[2]
            val prefix: String
            val version: String
            var end = call.range.last + 1
            if (argument == "[") {
                val fields = forgeMap.matchAt(code, call.range.last) ?: return false
                if (!exact(fields.groupValues[1], "net.minecraftforge") || !exact(fields.groupValues[2], "forge")) continue
                prefix = ""
                version = token(fields.groupValues[3])
                end = fields.range.last + 1
            } else {
                prefix = "net.minecraftforge:forge:"
                version = token(argument)
                if (prefix !in version) continue
            }
            if (declaration != -1) return false
            declaration = call.range.first
            if (code.take(declaration).trimEnd(' ', '\t').lastOrNull() !in listOf('\r', '\n', '{', ';')) return false
            if (call.groups[1] != null) {
                while (end < code.length && code[end].isWhitespace()) end++
                if (code.getOrNull(end++) != ')') return false
            }
            while (end < code.length && code[end] in " \t") end++
            if (end < code.length && code[end] !in ";\r\n}") return false
            val next = code.substring(end).trimStart().firstOrNull()
            if (next != null && next !in "};" && !next.isJavaIdentifierStart()) return false
            if (!boundForgeVersion(version, prefix, properties, code, tokens)) return false
        }
        if (declaration < 0) return true
        val owners = dependenciesBlock.findAll(code).map { it.range.last }.toSet()
        var depth = 0
        var owner = false
        for ((index, c) in code.withIndex()) {
            if (index == declaration && (!owner || depth != 1)) return false
            when (c) {
                '{' -> if (depth++ == 0) owner = index in owners
                '}' -> if (--depth < 0) return false
            }
        }
        return depth == 0
    }

    private fun boundForgeVersion(token: String, prefix: String, properties: String, code: String, tokens: List<String>): Boolean {
        val entries = literal.findAll(properties).toList()
        fun single(key: String) = entries.singleOrNull { it.groupValues[2] in recognised.getValue(key) }
        val mc = single("minecraft") ?: return false
        val forge = single("forge") ?: return false
        val value = token.substring(1, token.lastIndex)
        if (value == "$prefix$targetVersion-$targetForge") {
            return mc.groupValues[4] == targetVersion && forge.groupValues[4] == targetForge
        }
        if (token.first() != '"') return false
        val left = mc.groupValues[2]
        val right = forge.groupValues[2]
        val assign = Regex("""(?<![\w$])(?:$left|$right|project)\s*(?:=(?!=)|->)""")
        if (assign.containsMatchIn(code)) return false
        val setter = Regex("""(?:\[\s*(@\d+@)\s*]\s*=(?!=)|\b(?:setProperty|set)\s*\(?\s*(@\d+@)\s*,)""")
        for (hit in setter.findAll(code)) {
            val mark = hit.groupValues[1].ifEmpty { hit.groupValues[2] }
            val name = tokens[mark.substring(1, mark.lastIndex).toInt()]
            if (name in setOf("'$left'", "\"$left\"", "'$right'", "\"$right\"")) return false
        }
        fun reads(key: String) = listOf("\${$key}", "\${project.$key}", "\$$key", "\$project.$key")
        return reads(left).any { a -> reads(right).any { b -> value == "$prefix$a-$b" } }
    }

    // Keep code boundaries, comments as whitespace and only the two exact supported
    // literals as text. Unknown quotes, slash forms and interpolated calls fail closed.
    private fun mappingCode(script: String, quoted: MutableList<String>? = null): String? {
        if (script.length > 1_000_000 || "\\u" in script) return null
        val code = StringBuilder()
        val keys = recognised.getValue("channel") + recognised.getValue("mapping")
        var i = 0
        while (i < script.length) {
            val c = script[i]
            when {
                script.startsWith("//", i) -> {
                    i = script.indexOfAny(charArrayOf('\r', '\n'), i).let { if (it < 0) script.length else it }
                }
                script.startsWith("/*", i) -> {
                    val end = script.indexOf("*/", i + 2)
                    if (end < 0) return null
                    code.append(' ')
                    i = end + 2
                }
                c == '\'' || c == '"' -> {
                    val first = i
                    val quote = if (script.startsWith("$c$c$c", i)) "$c$c$c" else "$c"
                    i += quote.length
                    while (i < script.length && !script.startsWith(quote, i)) {
                        if (quote.length == 1 && script[i] in "\r\n") return null
                        i += if (script[i] == '\\') 2 else 1
                    }
                    if (i >= script.length) return null
                    i += quote.length
                    val token = script.substring(first, i)
                    if (quoted != null) {
                        code.append('@').append(quoted.size).append('@')
                        quoted += token
                        continue
                    }
                    if (c == '"' && '$' in token && mappingsWord.containsMatchIn(token)) return null
                    val value = token.substring(quote.length, token.length - quote.length)
                    if (value == "mappings") return null
                    code.append(when {
                        quote.length == 1 && (value == "official" || value == targetVersion) -> token
                        value in keys -> "@$value@"
                        else -> "@"
                    })
                }
                c == '/' || c == '\\' || c == '@' && quoted != null -> return null
                else -> { code.append(c); i++ }
            }
        }
        return code.toString()
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun analyze(projectDir: Path, precedingResults: List<PassResult>) = run(projectDir, false, precedingResults)

    private fun run(projectDir: Path, write: Boolean, prior: List<PassResult> = emptyList()): PassResult {
        val file = projectDir.resolve("gradle.properties")
        fun reject(reason: String) = PassResult(name, emptyList(), errors = listOf(reason))
        if (!file.exists(LinkOption.NOFOLLOW_LINKS)) return reject("No literal Forge version properties were found")
        if (!file.isRegularFile(LinkOption.NOFOLLOW_LINKS)) return reject("gradle.properties is not a regular file")
        val content = Forge1192HistoricalBuildDispatch.preview(file,prior)
        // Java properties permits escaped keys/line continuations/alternate delimiters.
        // Reject those when they could shadow one of the exact assignments we intend to rewrite.
        val suspicious = content.lineSequence().map(String::trim).filterNot {
            it.startsWith("#") || it.startsWith("!")
        }.any { it.substringBefore('=').contains('\\') || it.endsWith('\\') }
        if (suspicious || content.startsWith('\uFEFF')) return reject("Escaped or nonstandard properties are outside this audited rule")
        val all = literal.findAll(content).toList()
        val selected = recognised.mapValues { (_, names) -> all.filter { it.groupValues[2] in names } }
        val allKeys = recognised.values.flatten().joinToString("|", transform = Regex::escape)
        val alternate = Regex("""(?m)^[ \t]*(?:$allKeys)(?:[ \t]*:|[ \t]+(?![ \t]*=)[^ \t=\r\n]|[ \t]*\r?$)""")
        if (alternate.containsMatchIn(content)) return reject("Alternate Forge version property syntax requires explicit handling")
        if (selected.values.any { it.size > 1 }) return reject("Duplicate or ambiguous Forge version property")
        fun found(k: String) = selected.getValue(k).singleOrNull()
        fun value(k: String) = found(k)?.groupValues?.get(4)
        val minecraft = value("minecraft") ?: return reject("Missing exact source Minecraft property")
        val forge = value("forge") ?: return reject("Missing exact source Forge property")
        val mapping = value("mapping") ?: return reject("Missing exact Mojang mapping version")
        if (value("channel") != "official") return reject("Only exact official Mojang mappings are supported")
        val source = minecraft == sourceVersion && forge.matches(Regex("""47\.\d+\.\d+""")) && mapping == sourceVersion
        val target = minecraft == targetVersion && forge == targetForge && mapping == targetVersion
        if (!source && !target) return reject("Mixed or unsupported Forge, Minecraft or mapping provenance")
        val build = projectDir.resolve("build.gradle")
        if (build.exists(LinkOption.NOFOLLOW_LINKS)) {
            if (!build.isRegularFile(LinkOption.NOFOLLOW_LINKS)) return reject("Cannot verify Gradle mapping consumer")
            val script = Forge1192HistoricalBuildDispatch.preview(build, prior)
            if (!mappingConsumerMatches(script, content)) return reject("Unproved ForgeGradle mapping consumer")
            if (!forgeCoordinateMatches(script, content)) return reject("Unproved Forge coordinate consumer")
        }
        val changes = mutableListOf<Change>()
        val replacements = linkedMapOf("minecraft" to targetVersion, "forge" to targetForge, "mapping" to targetVersion,
            "minecraftRange" to "[1.19.2]", "forgeRange" to "[43,)", "loaderRange" to "[43,)")
        val ranges = listOf("minecraftRange", "forgeRange", "loaderRange")
        if (ranges.any { key -> value(key)?.let { v ->
                if (target) v != replacements.getValue(key)
                // A source FML range may deliberately admit very old loader majors. Keep
                // this exact spelling scoped to the loader field after the exact source tuple
                // has been established; it is not a valid Forge dependency version range.
                else if (key == "loaderRange" && v == "[4,)") false
                else !v.matches(if (key == "minecraftRange") Regex("""[\[(]1\.20\.1(?:,[0-9A-Za-z.+-]*)?[\])]""")
                    else Regex("""[\[(]47(?:\.\d+){0,2}(?:,[0-9A-Za-z.+-]*)?[\])]"""))
            } == true
        }) return reject("A version range is incompatible with the exact source or target")
        if (target) return PassResult(name, emptyList())
        val edited = StringBuilder(content)
        val edits = replacements.mapNotNull { (role, replacement) ->
            val match = found(role) ?: return@mapNotNull null
            val old = match.groups[4] ?: return@mapNotNull null
            if (old.value == replacement) return@mapNotNull null
            changes += Change(file, content.take(old.range.first).count { it == '\n' } + 1,
                "Retarget the literal $role property", old.value, replacement, Confidence.HIGH, "forge1192-properties-$role")
            old.range to replacement
        }
        for ((location, value) in edits.sortedByDescending { it.first.first }) {
            edited.replace(location.first, location.last + 1, value)
        }
        if (write && changes.isNotEmpty()) file.writeText(edited.toString())
        return PassResult(name, changes)
    }

    override val registeredRuleIds = setOf(
        "forge1192-properties-minecraft",
        "forge1192-properties-forge",
        "forge1192-properties-mapping",
        "forge1192-properties-minecraftRange",
        "forge1192-properties-forgeRange",
        "forge1192-properties-loaderRange",
    )
}
