package com.modporter.rules.neoforge1211tofabric1211

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatementKind
import com.modporter.core.pipeline.GradleDslToken
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.core.pipeline.GradleStringQuoteStyle
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.relativeTo

/**
 * Discovers a NeoForge 1.21.1 Gradle project's layout, metadata (`neoforge.mods.toml`),
 * access transformers, coremods, mixin configs, and source/resource roots.
 */
internal object NeoForgeToFabricProjectLayout {
    data class ModTomlEntry(
        val modId: String,
        val version: String?,
        val displayName: String,
        val description: String,
        val authors: List<String>,
        val license: String?,
        val logoFile: String?,
        val issueTrackerUrl: String?,
        val displayUrl: String?,
    )

    data class ModTomlDependency(
        val modId: String,
        val type: String, // required, optional, incompatible, discouraged
        val versionRange: String?,
        val side: String, // BOTH, CLIENT, SERVER
    )

    data class ParsedNeoForgeModsToml(
        val license: String?,
        val issueTrackerUrl: String?,
        val displayUrl: String?,
        val mods: List<ModTomlEntry>,
        val dependenciesByMod: Map<String, List<ModTomlDependency>>,
        val mixins: List<String>,
        val accessTransformers: List<String>,
    )

    data class ProjectInfo(
        val root: Path,
        val javaRoots: List<Path>,
        val resourceRoots: List<Path>,
        val buildGradle: Path?,
        val buildGradleText: String?,
        val isKotlinDsl: Boolean,
        val modsToml: Path?,
        val parsedToml: ParsedNeoForgeModsToml?,
        val coremodsJson: Path?,
        val properties: Map<String, String>,
    ) {
        val primaryJavaRoot: Path
            get() = javaRoots.firstOrNull() ?: root.resolve("src/main/java")

        val primaryResourceRoot: Path
            get() = resourceRoots.firstOrNull() ?: root.resolve("src/main/resources")

        // Templates supply metadata, not packaged files. A declaration must name
        // exactly one physical input, even when generated resources are present.
        fun accessTransformers(metadata: ParsedNeoForgeModsToml?): List<OriginalFile> {
            val declared = metadata?.accessTransformers.orEmpty()
            val conventional = "META-INF/accesstransformer.cfg"
            require(declared.distinct().size == declared.size) { "Duplicate access transformer declaration" }
            val inputs = mutableListOf<OriginalFile>()
            for (name in (declared + conventional).distinct()) {
                require(name.isNotBlank() && name == name.trim() && '\\' !in name && ':' !in name &&
                    name.split('/').none { it.isEmpty() || it == "." || it == ".." } &&
                    !name.contains("\${")) { "Invalid relative access transformer name: $name" }
                val candidates = resourceRoots.mapNotNull { dir ->
                    val path = dir.resolve(name)
                    require(path.startsWith(dir) && path != dir && path.normalize() == path)
                    OriginalFile.capture(root, path).takeIf { it.bytes != null }
                }
                if (candidates.isEmpty() && name !in declared) continue
                val input = requireNotNull(candidates.singleOrNull()) { "Missing or ambiguous access transformer: $name" }
                require(inputs.none { Files.isSameFile(it.path, input.path) }) { "Aliased access transformer: $name" }
                inputs.add(input)
            }
            return inputs
        }

        val primaryModId: String?
            get() = if (modsToml != null) {
                parsedToml?.mods?.firstOrNull()?.modId?.takeIf { it.isNotBlank() && !it.contains("\${") }
            } else {
                properties["mod_id"]?.takeIf { it.isNotBlank() && !it.contains("\${") }
            }

        val explicitBuildVersion: String?
            get() {
                if (buildGradleText == null || usesHostEnvironment(buildGradleText)) return null
                return extractGradleLiteralAssignment(buildGradleText, "version")
                    ?: extractGradleVersionExpression(buildGradleText, properties)
            }

        val explicitBuildGroup: String?
            get() = extractGradleLiteralAssignment(buildGradleText, "group")
                ?.takeIf { it.isNotBlank() && !it.contains("\${") }

        val allJavaFiles: List<Path>
            get() = javaRoots.filter { it.isDirectory() }.flatMap { dir ->
                Files.walk(dir).use { stream ->
                    stream.filter { it.isRegularFile() && it.extension == "java" }
                        .sorted()
                        .toList()
                }
            }.distinct()

        val mixinConfigs: List<Path>
            get() {
                val found = linkedSetOf<Path>()
                val declared = parsedToml?.mixins.orEmpty()
                for (name in declared) {
                    for (res in resourceRoots) {
                        val candidate = res.resolve(name)
                        if (candidate.isRegularFile()) found.add(candidate)
                    }
                }
                for (res in resourceRoots) {
                    if (!res.isDirectory()) continue
                    Files.list(res).use { stream ->
                        stream.filter { it.isRegularFile() && it.fileName.toString().endsWith(".mixins.json") }
                            .sorted()
                            .forEach { found.add(it) }
                    }
                }
                return found.toList()
            }

        fun relativeUnix(path: Path): String =
            path.toAbsolutePath().normalize().relativeTo(root.toAbsolutePath().normalize()).toString().replace('\\', '/')
    }

    private fun parseProperties(text: String?): Map<String, String> {
        if (text == null) return emptyMap()
        val decoded = object : java.util.Properties() {
            override fun put(key: Any, value: Any): Any? {
                require(!containsKey(key)) { "Duplicate project property" }
                return super.put(key, value)
            }
        }
        decoded.load(text.reader())
        return decoded.stringPropertyNames().associateWith { decoded.getProperty(it).trim() }
    }

    private fun unquoteToml(raw: String): String {
        val t = raw.trim()
        if (t.length >= 2 && ((t.startsWith("\"") && t.endsWith("\"")) || (t.startsWith("'") && t.endsWith("'")))) {
            return t.substring(1, t.length - 1)
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
                .replace("\\n", "\n")
        }
        return t
    }

    private fun stripTomlComment(line: String): String {
        var inDouble = false
        var inSingle = false
        var escaped = false
        for (i in line.indices) {
            val c = line[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (inDouble && c == '\\') {
                escaped = true
                continue
            }
            if (c == '"' && !inSingle) inDouble = !inDouble
            else if (c == '\'' && !inDouble) inSingle = !inSingle
            else if (c == '#' && !inDouble && !inSingle) return line.substring(0, i)
        }
        return line
    }

    fun parseModsToml(text: String, props: Map<String, String> = emptyMap()): ParsedNeoForgeModsToml {
        fun interpolate(value: String): String =
            Regex("""\$\{\s*([A-Za-z0-9_.-]+)\s*}""").replace(value) { m -> props[m.groupValues[1]] ?: m.value }

        var section = ""
        val rootFields = linkedMapOf<String, String>()
        val modTables = mutableListOf<MutableMap<String, String>>()
        val depTables = mutableListOf<Pair<String, MutableMap<String, String>>>()
        val mixins = mutableListOf<String>()
        val ats = mutableListOf<String?>()

        var multilineKey: String? = null
        var multilineDelim: String? = null
        var multilineTarget: MutableMap<String, String>? = null
        val multilineBuf = StringBuilder()

        for (rawLine in text.lineSequence()) {
            if (multilineKey != null && multilineDelim != null) {
                val endIdx = rawLine.indexOf(multilineDelim)
                if (endIdx >= 0) {
                    multilineBuf.append(rawLine.substring(0, endIdx))
                    multilineTarget?.put(multilineKey, interpolate(multilineBuf.toString().trim()))
                    multilineKey = null
                    multilineDelim = null
                    multilineTarget = null
                    multilineBuf.setLength(0)
                } else {
                    multilineBuf.append(rawLine).append('\n')
                }
                continue
            }
            val line = stripTomlComment(rawLine).trim()
            if (line.isEmpty()) continue
            if (line.startsWith("[[") && line.endsWith("]]")) {
                section = line.substring(2, line.length - 2).trim()
                if (section == "mods") {
                    modTables.add(linkedMapOf())
                } else if (section.startsWith("dependencies.")) {
                    val modId = section.removePrefix("dependencies.").trim().let(::unquoteToml)
                    depTables.add(modId to linkedMapOf())
                } else if (section == "mixins") {
                    // handled below
                } else if (section == "accessTransformers") {
                    ats.add(null) // Missing or unsupported file declarations must fail ownership validation.
                }
                continue
            }
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length - 1).trim()
                continue
            }
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim()
            val rawVal = line.substring(eq + 1).trim()

            val targetMap: MutableMap<String, String>? = when {
                section.isEmpty() -> rootFields
                section == "mods" -> modTables.lastOrNull()
                section.startsWith("dependencies.") -> depTables.lastOrNull()?.second
                else -> null
            }

            val delim = when {
                rawVal.startsWith("\"\"\"") -> "\"\"\""
                rawVal.startsWith("'''") -> "'''"
                else -> null
            }
            if (delim != null) {
                val rest = rawVal.substring(3)
                val close = rest.indexOf(delim)
                if (close >= 0) {
                    targetMap?.put(key, interpolate(rest.substring(0, close).trim()))
                } else {
                    multilineKey = key
                    multilineDelim = delim
                    multilineTarget = targetMap
                    multilineBuf.append(rest).append('\n')
                }
                continue
            }

            val value = interpolate(unquoteToml(rawVal))
            when {
                section == "mixins" && key == "config" -> mixins.add(value)
                section == "accessTransformers" && key == "file" -> {
                    if (ats.isNotEmpty() && ats.last() == null) ats[ats.lastIndex] = value
                    else ats.add("") // Duplicate file key or missing array-of-tables header.
                }
                else -> targetMap?.put(key, value)
            }
        }

        val rootLicense = rootFields["license"]?.takeIf { it.isNotBlank() && !it.contains("\${") }
        val rootIssueUrl = rootFields["issueTrackerURL"]?.takeIf { it.isNotBlank() && !it.contains("\${") }
        val rootDisplayUrl = rootFields["displayURL"]?.takeIf { it.isNotBlank() && !it.contains("\${") }

        val mods = modTables.mapNotNull { tbl ->
            val modId = tbl["modId"]?.takeIf { it.isNotBlank() && !it.contains("\${") } ?: return@mapNotNull null
            val authors = tbl["authors"]
                ?.takeIf { !it.contains("\${") }
                ?.split(',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
            ModTomlEntry(
                modId = modId,
                version = tbl["version"]?.takeIf { it.isNotBlank() && !it.contains("\${") }
                    ?: props["mod_version"]?.takeIf { it.isNotBlank() && !it.contains("\${") }
                    ?: props["version"]?.takeIf { it.isNotBlank() && !it.contains("\${") },
                displayName = tbl["displayName"]?.takeIf { it.isNotBlank() && !it.contains("\${") } ?: modId,
                description = tbl["description"]?.takeIf { !it.contains("\${") } ?: "",
                authors = authors,
                license = tbl["license"]?.takeIf { it.isNotBlank() && !it.contains("\${") } ?: rootLicense,
                logoFile = tbl["logoFile"]?.takeIf { it.isNotBlank() && !it.contains("\${") },
                issueTrackerUrl = tbl["issueTrackerURL"]?.takeIf { it.isNotBlank() && !it.contains("\${") } ?: rootIssueUrl,
                displayUrl = tbl["displayURL"]?.takeIf { it.isNotBlank() && !it.contains("\${") } ?: rootDisplayUrl,
            )
        }

        val depsByMod = linkedMapOf<String, MutableList<ModTomlDependency>>()
        for ((modId, tbl) in depTables) {
            val depModId = tbl["modId"]?.takeIf { it.isNotBlank() } ?: continue
            val type = tbl["type"]?.lowercase()
                ?: if (tbl["mandatory"]?.lowercase() == "true") "required" else "optional"
            depsByMod.computeIfAbsent(modId) { mutableListOf() }.add(
                ModTomlDependency(
                    modId = depModId,
                    type = type,
                    versionRange = tbl["versionRange"]?.takeIf { it.isNotBlank() },
                    side = tbl["side"]?.uppercase() ?: "BOTH",
                )
            )
        }

        return ParsedNeoForgeModsToml(
            license = rootLicense,
            issueTrackerUrl = rootIssueUrl,
            displayUrl = rootDisplayUrl,
            mods = mods,
            dependenciesByMod = depsByMod,
            mixins = mixins.distinct(),
            accessTransformers = ats.map { it.orEmpty() },
        )
    }

    internal fun resolveGradleStringToken(tok: GradleDslToken, props: Map<String, String>): String? {
        if (tok.kind != GradleDslTokenKind.STRING) return null
        if (!tok.hasInterpolation) return tok.unquotedLiteralOrNull(GradleDslDialect.GROOVY)
        if (tok.quoteStyle != GradleStringQuoteStyle.DOUBLE) return null
        if (tok.text.length < 2 || !tok.text.startsWith("\"") || !tok.text.endsWith("\"")) return null
        val inner = tok.text.substring(1, tok.text.length - 1)
        val interpRx = Regex("""\$\{([A-Za-z0-9_.-]+)\}""")
        val resolved = interpRx.replace(inner) { m -> props[m.groupValues[1]] ?: m.value }
        return resolved.takeUnless { it.contains('$') }
    }

    private fun extractGradleLiteralAssignment(buildText: String?, key: String): String? {
        if (buildText.isNullOrBlank()) return null
        val doc = GradleDslParser.parse(buildText, GradleDslDialect.GROOVY)
        val targets = setOf(key, "project.$key")
        for (stmt in doc.topLevelStatements) {
            val valueTokens = when {
                stmt.statementKind == GradleDslStatementKind.ASSIGNMENT && stmt.assignmentTarget in targets ->
                    stmt.assignmentValueSpan?.let { span ->
                        stmt.tokens.filter { it.startOffset >= span.startOffset && it.endOffset <= span.endOffset }
                    }
                stmt.statementKind == GradleDslStatementKind.CALL && stmt.callTarget in targets ->
                    stmt.callArgumentsSpan?.let { span ->
                        stmt.tokens.filter { it.startOffset >= span.startOffset && it.endOffset <= span.endOffset }
                    }
                else -> null
            } ?: continue
            if (valueTokens.size == 1 &&
                valueTokens[0].kind == GradleDslTokenKind.STRING &&
                !valueTokens[0].hasInterpolation
            ) {
                val hit = valueTokens[0].unquotedLiteralOrNull(GradleDslDialect.GROOVY)
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() && !it.contains('$') }
                if (hit != null) return hit
            }
        }
        return null
    }

    private val environmentLookup = Regex("""\b(?:getenv|environmentVariable|environmentVariablesPrefixedBy)\b""")

    // Inspect executable tokens and GString expressions, never comments or ordinary string data.
    internal fun usesHostEnvironment(text: String): Boolean {
        val tokens = GradleDslParser.parse(text, GradleDslDialect.GROOVY).tokens.filterNot { it.isTrivia }
        return tokens.withIndex().any { (i, token) ->
            val previous = tokens.getOrNull(i - 1)
            val next = tokens.getOrNull(i + 1)
            val reference = previous?.text in setOf("&", "::") ||
                (previous?.text == ":" && tokens.getOrNull(i - 2)?.text == ":")
            val qualified = reference || previous?.kind == GradleDslTokenKind.DOT ||
                previous?.kind == GradleDslTokenKind.SAFE_DOT
            val lookup = when (token.kind) {
                GradleDslTokenKind.IDENTIFIER -> environmentLookup.matches(token.text)
                GradleDslTokenKind.STRING -> qualified &&
                    token.unquotedLiteralOrNull(GradleDslDialect.GROOVY)?.let(environmentLookup::matches) == true
                else -> false
            }
            // Groovy permits both getenv("KEY") and getenv "KEY". A bare local
            // value, including a GString shorthand, performs neither operation.
            val command = next != null && (next.kind == GradleDslTokenKind.STRING ||
                next.kind == GradleDslTokenKind.IDENTIFIER && next.text !in setOf("as", "in", "instanceof"))
            // A dot also selects ordinary map/object data. Only a call or
            // method reference can turn that selection into an environment lookup.
            (lookup && (reference || next?.text == "(" || command)) ||
                token.interpolations.any { span ->
                    val expression = span.slice(text).drop(1).removeSurrounding("{", "}")
                    usesHostEnvironment(expression)
                }
        }
    }

    /** Only literal strings and project properties joined with plus are reproducible. */
    internal fun extractGradleVersionExpression(buildText: String?, props: Map<String, String>): String? {
        if (buildText.isNullOrBlank() || usesHostEnvironment(buildText)) return null
        val doc = GradleDslParser.parse(buildText, GradleDslDialect.GROOVY)
        val targets = setOf("version", "project.version")
        val stmt = doc.topLevelStatements.firstOrNull {
            it.statementKind == GradleDslStatementKind.ASSIGNMENT && it.assignmentTarget in targets
        } ?: return null
        val valueSpan = stmt.assignmentValueSpan ?: return null
        val rhsTokens = stmt.tokens.filter { it.startOffset >= valueSpan.startOffset && it.endOffset <= valueSpan.endOffset }
        if (rhsTokens.isEmpty()) return null

        val terms = splitTokensOnTopLevelPlus(rhsTokens)
        if (terms.isEmpty()) return null

        val out = StringBuilder()
        for (rawTerm in terms) {
            val term = stripOuterParens(rawTerm)
            if (term.isEmpty()) return null
            if (term.size == 1 && term[0].kind == GradleDslTokenKind.STRING) {
                val resolved = resolveGradleStringToken(term[0], props) ?: return null
                out.append(resolved)
                continue
            }
            val propName = when {
                term.size == 1 && term[0].kind == GradleDslTokenKind.IDENTIFIER -> term[0].text
                term.size == 3 &&
                    term[0].kind == GradleDslTokenKind.IDENTIFIER && term[0].text == "project" &&
                    term[1].kind == GradleDslTokenKind.DOT &&
                    term[2].kind == GradleDslTokenKind.IDENTIFIER -> term[2].text
                else -> null
            }
            if (propName != null) {
                val propVal = props[propName]?.takeIf { it.isNotBlank() } ?: return null
                out.append(propVal)
                continue
            }
            return null
        }
        return out.toString().trim().takeIf { it.isNotEmpty() && !it.contains('$') }
    }

    private fun splitTokensOnTopLevelPlus(tokens: List<GradleDslToken>): List<List<GradleDslToken>> {
        val parts = mutableListOf<List<GradleDslToken>>()
        val cur = mutableListOf<GradleDslToken>()
        var parenDepth = 0
        var bracketDepth = 0
        for (tok in tokens) {
            when (tok.kind) {
                GradleDslTokenKind.LPAREN -> { parenDepth++; cur.add(tok) }
                GradleDslTokenKind.RPAREN -> { if (parenDepth > 0) parenDepth--; cur.add(tok) }
                GradleDslTokenKind.LBRACKET -> { bracketDepth++; cur.add(tok) }
                GradleDslTokenKind.RBRACKET -> { if (bracketDepth > 0) bracketDepth--; cur.add(tok) }
                GradleDslTokenKind.OPERATOR -> {
                    if (parenDepth == 0 && bracketDepth == 0 && tok.text == "+") {
                        if (cur.isEmpty()) return emptyList()
                        parts.add(cur.toList())
                        cur.clear()
                    } else {
                        cur.add(tok)
                    }
                }
                else -> cur.add(tok)
            }
        }
        if (cur.isEmpty()) return emptyList()
        parts.add(cur.toList())
        return parts
    }

    private fun stripOuterParens(tokens: List<GradleDslToken>): List<GradleDslToken> {
        var cur = tokens
        while (cur.size >= 2 &&
            cur.first().kind == GradleDslTokenKind.LPAREN &&
            cur.last().kind == GradleDslTokenKind.RPAREN
        ) {
            var depth = 0
            var matchesEnd = true
            for (i in 0 until cur.lastIndex) {
                when (cur[i].kind) {
                    GradleDslTokenKind.LPAREN -> depth++
                    GradleDslTokenKind.RPAREN -> depth--
                    else -> Unit
                }
                if (depth == 0) {
                    matchesEnd = false
                    break
                }
            }
            if (!matchesEnd) break
            cur = cur.subList(1, cur.lastIndex)
        }
        return cur
    }

    fun inspect(
        projectDir: Path,
        capture: (Path) -> OriginalFile = { OriginalFile.capture(projectDir.toAbsolutePath().normalize(), it) },
    ): ProjectInfo {
        val root = projectDir.toAbsolutePath().normalize()
        fun text(path: Path) = capture(path).bytes?.decodeToString(throwOnInvalidSequence = true)
        val builds = listOf("build.gradle", "build.gradle.kts").mapNotNull { name ->
            val file = root.resolve(name)
            text(file)?.let { file to it }
        }
        require(builds.size <= 1) { "Ambiguous project build scripts" }
        val buildGradle = builds.singleOrNull()?.first
        val buildText = builds.singleOrNull()?.second
        val props = parseProperties(text(root.resolve("gradle.properties")))

        val javaRoots = listOf(root.resolve("src/main/java")).filter { it.isDirectory() }
            .ifEmpty { listOf(root.resolve("src/main/java")) }
        val resRoots = listOf(root.resolve("src/main/resources"), root.resolve("src/generated/resources"))
            .filter { it.isDirectory() }
            .ifEmpty { listOf(root.resolve("src/main/resources")) }
        val metadataSearchRoots = listOf("src/main/resources", "src/generated/resources", "src/main/templates")
            .map { root.resolve(it) }
        val descriptors = metadataSearchRoots.mapNotNull { dir ->
            val file = dir.resolve("META-INF/neoforge.mods.toml")
            text(file)?.let { file to it }
        }
        require(descriptors.size <= 1) { "Ambiguous NeoForge metadata" }
        val modsToml = descriptors.singleOrNull()?.first
        val parsedToml = descriptors.singleOrNull()?.let { parseModsToml(it.second, props) }
        val coremods = metadataSearchRoots.map { it.resolve("META-INF/coremods.json") }
            .firstOrNull { capture(it).bytes != null }

        return ProjectInfo(
            root = root,
            javaRoots = javaRoots,
            resourceRoots = resRoots,
            buildGradle = buildGradle,
            buildGradleText = buildText,
            isKotlinDsl = buildGradle?.fileName?.toString() == "build.gradle.kts",
            modsToml = modsToml,
            parsedToml = parsedToml,
            coremodsJson = coremods,
            properties = props,
        )
    }

    fun normalizeFabricSemver(version: String): String {
        val trimmed = version.trim()
        val m = Regex("""^(\d+(?:\.\d+)*)_(.+)$""").matchEntire(trimmed) ?: return trimmed
        return "${m.groupValues[1]}+${m.groupValues[2].replace('_', '-')}"
    }

    fun isNeoForgeProject(projectDir: Path): Boolean {
        val root = projectDir.toAbsolutePath().normalize()
        val hasBuild = root.resolve("build.gradle").isRegularFile() || root.resolve("build.gradle.kts").isRegularFile()
        if (!hasBuild) return false
        val info = inspect(root)
        if (info.modsToml != null) return true
        val txt = info.buildGradleText ?: return false
        val dialect = if (info.isKotlinDsl) GradleDslDialect.KOTLIN else GradleDslDialect.GROOVY
        val code = GradleDslParser.maskCode(txt, dialect, maskStrings = false)
        return code.contains("net.neoforged.moddev") ||
            code.contains("net.neoforged.gradle") ||
            code.contains("neoforge_version") ||
            code.contains("neo_version")
    }
}
