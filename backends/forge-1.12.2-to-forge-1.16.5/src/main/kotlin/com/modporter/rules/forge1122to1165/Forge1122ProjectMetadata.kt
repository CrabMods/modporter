package com.modporter.rules.forge1122to1165

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

internal data class ModDependencySpec(
    val modId: String,
    val mandatory: Boolean,
    val ordering: String,
    val versionRange: String,
)

internal data class ExternalDependencySpec(
    val configuration: String,
    val notation: String,
)

internal data class IvyRepositorySpec(
    val url: String,
    val artifactPattern: String,
)

internal data class Forge1122ModMetadata(
    val modId: String,
    val modIdExpr: String,
    val name: String,
    val version: String,
    val description: String,
    val credits: String,
    val url: String,
    val logoFile: String,
    val license: String,
    val authors: List<String>,
    val group: String,
    val archivesBaseName: String,
    val dependencies: List<ModDependencySpec>,
    val mainModClassFqn: String?,
    val sourceReplacements: Map<String, String> = emptyMap(),
    val externalMavenUrls: List<String> = emptyList(),
    val ivyRepositories: List<IvyRepositorySpec> = emptyList(),
    val externalDependencies: List<ExternalDependencySpec> = emptyList(),
    val localProjectDependencies: List<ExternalDependencySpec> = emptyList(),
    val packageRelocations: List<Pair<String, String>> = emptyList(),
    val legacyCoreModIds: Set<String> = emptySet(),
    val importedFqns: Set<String> = emptySet(),
    val projectClassFqns: Set<String> = emptySet(),
)

internal object Forge1122ProjectMetadata {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val skippedDirs = setOf(".git", ".gradle", "build", "out", "run", "gradle")

    fun sourceRoots(moduleDir: Path): List<Path> = listOf("src/api/java", "src/main/java")
        .map { moduleDir.resolve(it) }
        .filter { it.isDirectory() }

    fun javaFiles(moduleDir: Path): List<Path> {
        val out = mutableListOf<Path>()
        for (root in sourceRoots(moduleDir)) {
            Files.walk(root).use { stream ->
                stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".java") }
                    .sorted()
                    .forEach(out::add)
            }
        }
        return out
    }

    fun inspect(moduleDir: Path, buildRoot: Path = moduleDir): Forge1122ModMetadata {
        val mcmod = readMcmodInfo(moduleDir)
        val buildProps = readProperties(buildRoot.resolve("build.properties")) +
            readProperties(buildRoot.resolve("gradle.properties")) +
            readProperties(moduleDir.resolve("build.properties")) +
            readProperties(moduleDir.resolve("gradle.properties"))
        val buildGradle = listOf("build.gradle", "build.gradle.kts")
            .map { moduleDir.resolve(it) }
            .firstOrNull { it.isRegularFile() }
            ?.readText()
            .orEmpty()

        var modId = mcmod?.get("modid")?.jsonPrimitive?.contentOrNull
        var modIdExpr: String? = null
        var name = mcmod?.get("name")?.jsonPrimitive?.contentOrNull
        var version = mcmod?.get("version")?.jsonPrimitive?.contentOrNull
        val description = mcmod?.get("description")?.jsonPrimitive?.contentOrNull
        val credits = mcmod?.get("credits")?.jsonPrimitive?.contentOrNull
        val url = mcmod?.get("url")?.jsonPrimitive?.contentOrNull
        val logoFile = mcmod?.get("logoFile")?.jsonPrimitive?.contentOrNull
        val authors = (mcmod?.get("authorList") ?: mcmod?.get("authors"))?.jsonArray
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
            ?.filter { it.isNotBlank() }
            ?: emptyList()
        var depString = ""
        var mainClassFqn: String? = null

        val parserConfig = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
        val javaList = javaFiles(moduleDir)
        val constants = collectStringConstants(javaList, parserConfig)
        val internalModIds = HashSet<String>()
        val projectClassFqns = HashSet<String>()
        val importedFqns = HashSet<String>()

        for (file in javaList) {
            val cu = runCatching {
                StaticJavaParser.setConfiguration(parserConfig)
                StaticJavaParser.parse(file)
            }.getOrNull() ?: continue
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (imp in cu.imports) {
                importedFqns += imp.nameAsString.lowercase()
            }
            for (type in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val clsFqn = if (pkg.isEmpty()) type.nameAsString else "$pkg.${type.nameAsString}"
                projectClassFqns += clsFqn
                if (type.extendedTypes.any { it.nameAsString == "DummyModContainer" }) {
                    val dummyModId = Regex("""modId\s*=\s*"([^"]+)"""").find(type.toString())?.groupValues?.get(1)
                    if (!dummyModId.isNullOrBlank()) internalModIds += dummyModId.lowercase()
                }
                if (mainClassFqn != null) continue
                val modAnn = type.annotations.firstOrNull { isModAnnotation(it) } ?: continue
                mainClassFqn = clsFqn
                val ownerFqn = clsFqn
                val pairs = when (modAnn) {
                    is NormalAnnotationExpr -> modAnn.pairs.associate { it.nameAsString to it.value }
                    is SingleMemberAnnotationExpr -> mapOf("modid" to modAnn.memberValue)
                    else -> emptyMap()
                }
                pairs["modid"]?.let { expr ->
                    modIdExpr = when (expr) {
                        is FieldAccessExpr -> {
                            val sc = expr.scope
                            if (sc is NameExpr) {
                                val resolvedOwner = when {
                                    sc.nameAsString == type.nameAsString -> clsFqn
                                    else -> cu.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.name.identifier == sc.nameAsString }?.nameAsString
                                        ?: if (pkg.isEmpty()) sc.nameAsString else "$pkg.${sc.nameAsString}"
                                }
                                "$resolvedOwner.${expr.nameAsString}"
                            } else {
                                expr.toString()
                            }
                        }
                        is NameExpr -> "$clsFqn.${expr.nameAsString}"
                        else -> expr.toString()
                    }
                    evalString(expr, ownerFqn, constants)?.let { if (modId.isNullOrBlank()) modId = it else if (it.isNotBlank()) modId = it }
                }
                pairs["name"]?.let { expr ->
                    evalString(expr, ownerFqn, constants)?.let { if (name.isNullOrBlank() && it.isNotBlank()) name = it }
                }
                pairs["version"]?.let { expr ->
                    evalString(expr, ownerFqn, constants)?.let { if (version.isNullOrBlank() || version == "\${version}") version = it }
                }
                pairs["dependencies"]?.let { expr ->
                    evalString(expr, ownerFqn, constants)?.let { if (it.isNotBlank()) depString = it }
                }
            }
        }

        val baseProjectVersion = resolveVersion(null, buildProps, buildGradle)
        val sourceReplacements = parseSourceReplacements(buildGradle, buildProps, buildRoot, baseProjectVersion)
        val expandedVersion = version?.let { v ->
            sourceReplacements.entries.fold(v) { acc, (k, rep) -> acc.replace(k, rep) }
        }
        val resolvedVersion = resolveVersion(expandedVersion, buildProps, buildGradle)
        val resolvedGroup = extractGroovyValue(buildGradle, "group", buildProps)
            ?: buildProps["modGroup"]
            ?: buildProps["mod_group_id"]
            ?: mainClassFqn?.substringBeforeLast('.', "com.example.mod")
            ?: "com.example.mod"
        val resolvedArchives = extractGroovyValue(buildGradle, "archivesBaseName", buildProps)
            ?: extractGroovyValue(buildGradle, "archivesName", buildProps)
            ?: buildProps["modBaseName"]
            ?: (modId ?: "examplemod").lowercase()
        val resolvedModId = (modId ?: resolvedArchives).lowercase().replace(Regex("[^a-z0-9_]"), "_")
        val resolvedModIdExpr = modIdExpr ?: "\"$resolvedModId\""
        val license = detectLicense(buildRoot, moduleDir) ?: "All Rights Reserved"
        val expandedDepString = sourceReplacements.entries.fold(depString) { acc, (k, rep) -> acc.replace(k, rep) }
        val parsedDeps = parseDependencies(
            expandedDepString,
            mcmod?.get("requiredMods"),
            mcmod?.get("dependencies"),
            mcmod?.get("dependants"),
        ).filter { it.modId !in internalModIds }
        val legacyCoreModIds = parseExternalLegacyCoreModIds(buildGradle, buildProps, projectClassFqns, importedFqns)
        val combinedBuildGradle = collectAppliedGradleScripts(moduleDir, buildRoot, buildGradle)
        val externalMavenUrls = parseExternalMavenUrls(combinedBuildGradle)
        val ivyRepos = parseIvyRepositories(combinedBuildGradle)
        val (externalDeps, localProjectDeps) = parseDependencySpecs(combinedBuildGradle, buildProps)
        val packageRelocations = parsePackageRelocations(buildGradle)

        return Forge1122ModMetadata(
            modId = resolvedModId,
            modIdExpr = resolvedModIdExpr,
            name = name?.takeIf { it.isNotBlank() && it != "\${mod_name}" } ?: resolvedModId,
            version = resolvedVersion,
            description = description?.takeIf { it.isNotBlank() } ?: "${name ?: resolvedModId} mod",
            credits = credits.orEmpty(),
            url = url.orEmpty(),
            logoFile = logoFile?.removePrefix("/").orEmpty(),
            license = license,
            authors = authors,
            group = resolvedGroup,
            archivesBaseName = resolvedArchives,
            dependencies = parsedDeps,
            mainModClassFqn = mainClassFqn,
            sourceReplacements = sourceReplacements,
            externalMavenUrls = externalMavenUrls,
            ivyRepositories = ivyRepos,
            externalDependencies = externalDeps,
            localProjectDependencies = localProjectDeps,
            packageRelocations = packageRelocations,
            legacyCoreModIds = legacyCoreModIds,
            importedFqns = importedFqns.toSet(),
            projectClassFqns = projectClassFqns.toSet(),
        )
    }

    private fun isModAnnotation(ann: AnnotationExpr): Boolean {
        val name = ann.nameAsString
        return name == "Mod" || name == "net.minecraftforge.fml.common.Mod"
    }

    private fun collectStringConstants(files: List<Path>, config: ParserConfiguration): Map<String, String> {
        val constants = HashMap<String, String>()
        StaticJavaParser.setConfiguration(config)
        for (file in files) {
            val cu = runCatching { StaticJavaParser.parse(file) }.getOrNull() ?: continue
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (type in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val owner = if (pkg.isEmpty()) type.nameAsString else "$pkg.${type.nameAsString}"
                for (field in type.fields) {
                    if (!field.isStatic || !field.isFinal) continue
                    for (v in field.variables) {
                        val init = v.initializer.orElse(null)
                        if (init is StringLiteralExpr) {
                            constants["$owner.${v.nameAsString}"] = init.asString()
                            constants["${type.nameAsString}.${v.nameAsString}"] = init.asString()
                        }
                    }
                }
            }
        }
        return constants
    }

    private fun evalString(expr: Expression, ownerFqn: String, constants: Map<String, String>): String? = when (expr) {
        is StringLiteralExpr -> expr.asString()
        is NameExpr -> constants["$ownerFqn.${expr.nameAsString}"]
        is FieldAccessExpr -> constants["${expr.scope}.${expr.nameAsString}"]
            ?: constants["$ownerFqn.${expr.nameAsString}"]
        is BinaryExpr -> if (expr.operator == BinaryExpr.Operator.PLUS) {
            val l = evalString(expr.left, ownerFqn, constants)
            val r = evalString(expr.right, ownerFqn, constants)
            if (l != null && r != null) l + r else null
        } else null
        else -> null
    }

    private fun readMcmodInfo(moduleDir: Path): JsonObject? {
        val candidates = listOf(
            moduleDir.resolve("src/main/resources/mcmod.info"),
            moduleDir.resolve("src/main/mcmod.info"),
        )
        val file = candidates.firstOrNull { it.isRegularFile() } ?: return null
        val parsed = runCatching { json.parseToJsonElement(file.readText()) }.getOrNull() ?: return null
        return when {
            parsed is JsonArray -> parsed.firstOrNull()?.jsonObject
            parsed is JsonObject && parsed["modList"] is JsonArray -> parsed["modList"]!!.jsonArray.firstOrNull()?.jsonObject
            parsed is JsonObject -> parsed
            else -> null
        }
    }

    private fun readProperties(file: Path): Map<String, String> {
        if (!file.isRegularFile()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        for (raw in Files.readAllLines(file, UTF_8)) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) continue
            val eq = line.indexOf('=')
            if (eq > 0) map[line.substring(0, eq).trim()] = line.substring(eq + 1).trim()
        }
        return map
    }

    private fun resolveVersion(rawVersion: String?, props: Map<String, String>, buildGradle: String): String {
        val candidate = rawVersion?.takeIf {
            it.isNotBlank() && !it.startsWith("@") && !it.startsWith("\${") && '$' !in it && '@' !in it
        }
        if (candidate != null) return candidate
        extractGroovyString(buildGradle, "version")?.takeIf { '$' !in it && !it.startsWith("@") }?.let { return it }
        props["mod_version"]?.takeIf { it.isNotBlank() }?.let { return it }
        props["modVersion"]?.takeIf { it.isNotBlank() }?.let { return it }
        props["version"]?.takeIf { it.isNotBlank() }?.let { return it }
        return "1.0.0"
    }

    private fun parseSourceReplacements(
        buildGradle: String,
        props: Map<String, String>,
        buildRoot: Path,
        projectVersion: String = "1.0.0",
    ): Map<String, String> {
        val clean = stripGroovyComments(buildGradle)
        val env = LinkedHashMap<String, String>(props)
        env["project.version"] = projectVersion

        val defRegex = Regex("""(?m)^\s*def\s+([A-Za-z_][A-Za-z0-9_]*)\s*=\s*([^\r\n]+)""")
        for (m in defRegex.findAll(clean)) {
            val varName = m.groupValues[1]
            val rhs = m.groupValues[2].trim()
            evalGroovyStringExpr(rhs, env, buildRoot)?.let { env[varName] = it }
        }

        val result = LinkedHashMap<String, String>()
        val repRegex = Regex("""(?s)(?:^|\n)\s*replace(?:\s+|\(\s*)(['"])((?:\\.|(?!\1).)+)\1\s*,\s*((?:project\([^)]+\)\.[A-Za-z0-9_]+|[^)\r\n]+))""")
        for (m in repRegex.findAll(clean)) {
            val token = unescapeGroovyString(m.groupValues[2])
            val rhs = m.groupValues[3].trim()
            val resolved = evalGroovyStringExpr(rhs, env, buildRoot)
            if (!resolved.isNullOrBlank()) {
                result[token] = resolved
            }
        }
        return result
    }

    private fun evalGroovyStringExpr(
        expr: String,
        env: Map<String, String>,
        buildRoot: Path,
    ): String? {
        val parts = splitTopLevelPlus(expr)
        if (parts.isEmpty()) return null
        val sb = StringBuilder()
        for (raw in parts) {
            val atom = raw.trim()
            val evaluated = when {
                atom.length >= 2 && ((atom.startsWith("'") && atom.endsWith("'")) || (atom.startsWith("\"") && atom.endsWith("\""))) -> {
                    val unescaped = unescapeGroovyString(atom.substring(1, atom.length - 1))
                    if (atom.startsWith("\"")) {
                        Regex("""\$\{([A-Za-z0-9_.-]+)\}""").replace(unescaped) { m -> env[m.groupValues[1]] ?: m.value }
                    } else unescaped
                }
                atom == "project.version" || atom == "version" -> env["project.version"]
                atom.startsWith("project(") -> {
                    val subName = Regex("""['"]:([^'"]+)['"]""").find(atom)?.groupValues?.get(1)
                    val propKey = atom.substringAfterLast('.')
                    if (subName != null) {
                        val subDir = buildRoot.resolve(subName)
                        val subProps = readProperties(subDir.resolve("gradle.properties")) + readProperties(subDir.resolve("build.properties"))
                        subProps[propKey]
                    } else null
                }
                atom.startsWith("project.") -> env[atom.removePrefix("project.")]
                else -> env[atom]
            } ?: return null
            sb.append(evaluated)
        }
        return sb.toString()
    }

    private fun splitTopLevelPlus(expr: String): List<String> {
        val parts = mutableListOf<String>()
        val cur = StringBuilder()
        var quote: Char? = null
        var parenDepth = 0
        var i = 0
        while (i < expr.length) {
            val c = expr[i]
            if (quote != null) {
                cur.append(c)
                if (c == '\\' && i + 1 < expr.length) {
                    cur.append(expr[i + 1])
                    i += 2
                    continue
                }
                if (c == quote) quote = null
                i++
                continue
            }
            when (c) {
                '\'', '"' -> { quote = c; cur.append(c) }
                '(' -> { parenDepth++; cur.append(c) }
                ')' -> { if (parenDepth > 0) parenDepth--; cur.append(c) }
                '+' -> if (parenDepth == 0) {
                    parts += cur.toString()
                    cur.setLength(0)
                } else {
                    cur.append(c)
                }
                else -> cur.append(c)
            }
            i++
        }
        if (cur.isNotEmpty()) parts += cur.toString()
        return parts
    }

    private fun unescapeGroovyString(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                val next = raw[i + 1]
                sb.append(
                    when (next) {
                        '"' -> '"'
                        '\'' -> '\''
                        '\\' -> '\\'
                        'n' -> '\n'
                        'r' -> '\r'
                        't' -> '\t'
                        else -> next
                    }
                )
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    private fun stripGroovyComments(text: String): String {
        val sb = StringBuilder(text.length)
        var i = 0
        var quote: Char? = null
        while (i < text.length) {
            val c = text[i]
            if (quote != null) {
                sb.append(c)
                if (c == '\\' && i + 1 < text.length) {
                    sb.append(text[i + 1])
                    i += 2
                    continue
                }
                if (c == quote) quote = null
                i++
                continue
            }
            if (c == '\'' || c == '"') {
                quote = c
                sb.append(c)
                i++
            } else if (c == '/' && i + 1 < text.length && text[i + 1] == '*') {
                val end = text.indexOf("*/", i + 2)
                if (end < 0) break
                i = end + 2
            } else if (c == '/' && i + 1 < text.length && text[i + 1] == '/') {
                val nl = text.indexOf('\n', i + 2)
                if (nl < 0) break
                sb.append('\n')
                i = nl + 1
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    private fun findNamedBlockRanges(text: String, keyword: String): List<IntRange> {
        val ranges = mutableListOf<IntRange>()
        val headerRegex = Regex("""(?<![A-Za-z0-9_])$keyword\s*\{""")
        var searchFrom = 0
        while (searchFrom < text.length) {
            val match = headerRegex.find(text, searchFrom) ?: break
            val openBrace = text.indexOf('{', match.range.first)
            var depth = 0
            var i = openBrace
            var quote: Char? = null
            var closeIdx = -1
            while (i < text.length) {
                val c = text[i]
                if (quote != null) {
                    if (c == '\\' && i + 1 < text.length) {
                        i += 2
                        continue
                    }
                    if (c == quote) quote = null
                    i++
                    continue
                }
                if (c == '\'' || c == '"') {
                    quote = c
                } else if (c == '{') {
                    depth++
                } else if (c == '}') {
                    depth--
                    if (depth == 0) {
                        closeIdx = i
                        break
                    }
                }
                i++
            }
            if (closeIdx < 0) break
            ranges += match.range.first..closeIdx
            searchFrom = closeIdx + 1
        }
        return ranges
    }

    private fun removeNamedBlocks(text: String, keyword: String): String {
        val ranges = findNamedBlockRanges(text, keyword)
        if (ranges.isEmpty()) return text
        val sb = StringBuilder(text.length)
        var cursor = 0
        for (range in ranges) {
            if (range.first > cursor) sb.append(text, cursor, range.first)
            cursor = range.last + 1
        }
        if (cursor < text.length) sb.append(text, cursor, text.length)
        return sb.toString()
    }

    private fun extractNamedBlocks(text: String, keyword: String): List<String> =
        findNamedBlockRanges(text, keyword).map { range ->
            val slice = text.substring(range.first, range.last + 1)
            val open = slice.indexOf('{')
            if (open >= 0 && slice.endsWith("}")) slice.substring(open + 1, slice.length - 1) else slice
        }

    private fun parseExternalMavenUrls(buildGradle: String): List<String> {
        val ignoredHosts = setOf(
            "files.minecraftforge.net",
            "maven.minecraftforge.net",
            "repo.spongepowered.org",
            "s3.amazonaws.com",
            "jcenter.bintray.com",
        )
        val urls = LinkedHashSet<String>()
        val clean = stripGroovyComments(buildGradle)
        val withoutBuildscript = removeNamedBlocks(clean, "buildscript")
        val urlExpr = Regex("""url\s*=?\s*['"]((?:https?://)?[A-Za-z0-9.-]+\.[A-Za-z]{2,}(?:/[^'"]*)?)['"]""")
        for (block in extractNamedBlocks(withoutBuildscript, "maven")) {
            val rawUrl = urlExpr.find(block)?.groupValues?.get(1) ?: continue
            val withScheme = when {
                "://" !in rawUrl -> "https://$rawUrl"
                rawUrl.startsWith("http://") -> "https://" + rawUrl.removePrefix("http://")
                else -> rawUrl
            }
            val host = runCatching { java.net.URI(withScheme).host?.lowercase().orEmpty() }.getOrDefault("")
            if (host.isBlank() || ignoredHosts.any { host == it || host.endsWith(".$it") }) continue
            urls += withScheme.trimEnd('/')
        }
        return urls.toList()
    }

    private fun parseIvyRepositories(buildGradle: String): List<IvyRepositorySpec> {
        val clean = stripGroovyComments(buildGradle)
        val withoutBuildscript = removeNamedBlocks(clean, "buildscript")
        val urlExpr = Regex("""url\s*=?\s*['"](https?://[^'"]+)['"]""")
        val artifactExpr = Regex("""artifact\s*\(?\s*['"]([^'"]+)['"]""")
        val out = LinkedHashSet<IvyRepositorySpec>()
        for (block in extractNamedBlocks(withoutBuildscript, "ivy")) {
            val rawUrl = urlExpr.find(block)?.groupValues?.get(1)?.trimEnd('/') ?: continue
            val pattern = artifactExpr.find(block)?.groupValues?.get(1) ?: continue
            out += IvyRepositorySpec(rawUrl, pattern)
        }
        return out.toList()
    }

    private fun classifyCustomConfigurations(withoutBuildscript: String): Map<String, String> {
        val out = linkedMapOf<String, String>()
        val cfgRef = Regex("""configurations\.([A-Za-z0-9_]+)""")
        for (block in extractNamedBlocks(withoutBuildscript, "jar") + extractNamedBlocks(withoutBuildscript, "shadowJar")) {
            for (m in cfgRef.findAll(block)) {
                out[m.groupValues[1]] = "shade"
            }
        }
        val extendsRegex = Regex("""(compileOnly|provided|api|compile|implementation)\.extendsFrom\s*\(?\s*([A-Za-z0-9_,\s]+)\)?""")
        for (m in extendsRegex.findAll(withoutBuildscript)) {
            val mapped = if (m.groupValues[1] in setOf("compileOnly", "provided")) "compileOnly" else "implementation"
            for (target in m.groupValues[2].split(',')) {
                val cfg = target.trim()
                if (cfg.isNotEmpty() && cfg !in out) out[cfg] = mapped
            }
        }
        for (block in extractNamedBlocks(withoutBuildscript, "compileJava")) {
            for (m in cfgRef.findAll(block)) {
                val cfg = m.groupValues[1]
                if (cfg !in out) out[cfg] = "compileOnly"
            }
        }
        return out
    }

    /** Appends local `apply from: '...gradle'` scripts so their repositories and dependencies are inspected after the primary script. */
    private fun collectAppliedGradleScripts(
        moduleDir: Path,
        buildRoot: Path,
        buildGradle: String,
    ): String {
        if (buildGradle.isBlank()) return buildGradle
        val rootNorm = buildRoot.toAbsolutePath().normalize()
        val modNorm = moduleDir.toAbsolutePath().normalize()
        val clean = stripGroovyComments(buildGradle)
        val applyRegex = Regex(
            """apply\s*(?:\(\s*|\s+)from\s*:\s*(?:(?:rootProject\.)?file\s*\(\s*|new\s+File\s*\([^,)]+,\s*)?(['"])([^'"]+\.gradle)\1"""
        )
        val visited = LinkedHashSet<Path>()
        val parts = mutableListOf(buildGradle)
        for (m in applyRegex.findAll(clean)) {
            val rawPath = m.groupValues[2].trim()
            if (rawPath.isEmpty() || "://" in rawPath || '$' in rawPath) continue
            val resolved = listOf(modNorm.resolve(rawPath), rootNorm.resolve(rawPath))
                .map { it.toAbsolutePath().normalize() }
                .firstOrNull { cand ->
                    (cand.startsWith(modNorm) || cand.startsWith(rootNorm)) && cand.isRegularFile()
                } ?: continue
            if (visited.add(resolved)) {
                parts += resolved.readText()
            }
        }
        return parts.joinToString("\n")
    }

    private fun parseDependencySpecs(
        buildGradle: String,
        props: Map<String, String>,
    ): Pair<List<ExternalDependencySpec>, List<ExternalDependencySpec>> {
        val external = mutableListOf<ExternalDependencySpec>()
        val localProjects = mutableListOf<ExternalDependencySpec>()
        val seen = HashSet<String>()
        val seenGaClassifier = HashSet<String>()
        val clean = stripGroovyComments(buildGradle)
        val withoutBuildscript = removeNamedBlocks(clean, "buildscript")
        val depsBlocks = extractNamedBlocks(withoutBuildscript, "dependencies")
        if (depsBlocks.isEmpty()) return emptyList<ExternalDependencySpec>() to emptyList()

        val customCfgs = classifyCustomConfigurations(withoutBuildscript)
        val standardCfgs = setOf("shadow", "shade", "compileOnly", "provided", "deobfProvided", "deobfCompile", "compile", "api", "implementation")
        val lineCfgRegex = Regex("""^\s*([A-Za-z0-9_]+)\s+(.+)$|^\s*([A-Za-z0-9_]+)\s*\((.+)\)\s*$""")
        val projRegex = Regex("""^(?:fg\.deobf\s*\(\s*)?project\s*\(\s*['"]([^'"]+)['"]\s*\)""")
        val stringDep = Regex("""^(?:fg\.deobf\s*\(\s*)?['"]([^'"]+)['"](?:\s*\+\s*(?:project\.)?([A-Za-z0-9_]+))?""")
        val mapDep = Regex("""group\s*:\s*['"]([^'"]+)['"]\s*,\s*name\s*:\s*['"]([^'"]+)['"]\s*,\s*version\s*:\s*['"]([^'"]+)['"]""")

        for (rawLine in depsBlocks.flatMap { it.lines() }) {
            val line = rawLine.substringBefore("//").trim()
            if (line.isEmpty() || "testCompile" in line || "testImplementation" in line || "testRuntime" in line) continue
            val lm = lineCfgRegex.find(line) ?: continue
            val rawCfg = if (lm.groupValues[1].isNotEmpty()) lm.groupValues[1] else lm.groupValues[3]
            if (rawCfg !in standardCfgs && rawCfg !in customCfgs) continue
            val cfg = customCfgs[rawCfg] ?: when (rawCfg) {
                "shade", "shadow" -> "shade"
                "compileOnly", "provided", "deobfProvided", "deobfCompile" -> "compileOnly"
                else -> "implementation"
            }
            val rest = (if (lm.groupValues[1].isNotEmpty()) lm.groupValues[2] else lm.groupValues[4]).trim()
                .removePrefix("(").trim()

            val pm = projRegex.find(rest)
            if (pm != null) {
                val projPath = pm.groupValues[1]
                val key = "proj|$cfg|$projPath"
                if (seen.add(key)) localProjects += ExternalDependencySpec(cfg, projPath)
                continue
            }

            val rawNotation = mapDep.find(rest)?.let { m ->
                "${m.groupValues[1]}:${m.groupValues[2]}:${m.groupValues[3]}"
            } ?: stringDep.find(rest)?.let { m ->
                val base = m.groupValues[1]
                val extraProp = m.groupValues[2]
                if (extraProp.isNotEmpty() && extraProp in props) "$base${props.getValue(extraProp)}" else base
            } ?: continue
            val notation = Regex("""\$\{(?:(?:project|config)\.)?([A-Za-z0-9_.-]+)\}""").replace(rawNotation) { m ->
                props[m.groupValues[1]] ?: m.value
            }

            if (notation.startsWith("net.minecraftforge:") || notation.startsWith("net.minecraft:") ||
                notation == "org.spongepowered:mixin" || notation.startsWith("org.spongepowered:mixin:") ||
                notation.startsWith("junit:") || notation.startsWith("org.mockito:") ||
                notation.startsWith("com.github.jengelman.gradle.plugins:") || notation.startsWith("gradle.plugin.")
            ) continue

            val parts = notation.split(':')
            val dedupKey = if (parts.size >= 3) {
                "$cfg|${parts[0].lowercase()}:${parts[1].lowercase()}|${parts.getOrNull(3).orEmpty().lowercase()}"
            } else null
            val key = "$cfg|$notation"
            if (seen.add(key) && (dedupKey == null || seenGaClassifier.add(dedupKey))) {
                external += ExternalDependencySpec(cfg, notation)
            }
        }
        return external to localProjects
    }

    private fun parsePackageRelocations(buildGradle: String): List<Pair<String, String>> {
        val clean = stripGroovyComments(buildGradle)
        val withoutBuildscript = removeNamedBlocks(clean, "buildscript")
        val shadowBlocks = extractNamedBlocks(withoutBuildscript, "shadowJar")
        if (shadowBlocks.isEmpty()) return emptyList()
        val relRegex = Regex("""(?m)^\s*relocate(?:\s+|\(\s*)(['"])([^'"]+)\1\s*,\s*(['"])([^'"]+)\3""")
        val out = LinkedHashSet<Pair<String, String>>()
        for (block in shadowBlocks) {
            for (m in relRegex.findAll(block)) {
                val src = m.groupValues[2].trim().trimEnd('.')
                val dst = m.groupValues[4].trim().trimEnd('.')
                if (src.isNotEmpty() && dst.isNotEmpty() && src != dst) {
                    out += src to dst
                }
            }
        }
        return out.toList()
    }

    private fun extractGroovyValue(text: String, key: String, props: Map<String, String>): String? {
        extractGroovyString(text, key)?.let { literal ->
            val expanded = Regex("""\$\{([A-Za-z0-9_.-]+)\}""").replace(literal) { m ->
                props[m.groupValues[1]] ?: m.value
            }
            if ('$' !in expanded) return expanded
        }
        val refRegex = Regex("""(?m)^\s*$key\s*=\s*(?:project\.)?([A-Za-z_][A-Za-z0-9_]*)\s*(?://.*)?$""")
        val ident = refRegex.find(text)?.groupValues?.get(1) ?: return null
        return props[ident]?.takeIf { it.isNotBlank() }
    }

    private fun extractGroovyString(text: String, key: String): String? {
        val regex = Regex("""(?m)^\s*$key\s*=\s*(['"])([^'"]+)\1\s*(?://.*)?$""")
        return regex.find(text)?.groupValues?.get(2)
    }

    private fun detectLicense(buildRoot: Path, moduleDir: Path): String? {
        val licenseFile = listOf(moduleDir, buildRoot)
            .flatMap { dir -> listOf("LICENSE", "LICENSE.txt", "LICENSE.md", "COPYING").map { dir.resolve(it) } }
            .firstOrNull { it.isRegularFile() } ?: return null
        val text = licenseFile.readText()
        return when {
            "MIT License" in text || "Permission is hereby granted, free of charge" in text -> "MIT"
            "GNU LESSER GENERAL PUBLIC LICENSE" in text -> "LGPL-3.0"
            "GNU GENERAL PUBLIC LICENSE" in text -> "GPL-3.0"
            "Apache License" in text -> "Apache-2.0"
            "Creative Commons" in text -> "CC"
            else -> "All Rights Reserved"
        }
    }

    private fun parseVersionRange(rawRange: String): String {
        val validTokenFree = rawRange.isNotEmpty() &&
            '$' !in rawRange &&
            '{' !in rawRange &&
            '@' !in rawRange &&
            '%' !in rawRange &&
            (rawRange.startsWith("[") || rawRange.startsWith("("))
        return if (validTokenFree) rawRange else "[0,)"
    }

    private fun parseExternalLegacyCoreModIds(
        buildGradle: String,
        props: Map<String, String>,
        projectClassFqns: Set<String>,
        importedFqns: Set<String>,
    ): Set<String> {
        if (buildGradle.isBlank()) return emptySet()
        val clean = stripGroovyComments(buildGradle)
        val rawLists = mutableListOf<String>()
        Regex("""property\s+['"]fml\.coreMods\.load['"]\s*,\s*['"]([^'"]+)['"]""").findAll(clean)
            .forEach { rawLists += it.groupValues[1] }
        Regex("""-Dfml\.coreMods\.load=([^\s'"]+)""").findAll(clean)
            .forEach { rawLists += it.groupValues[1] }
        if (rawLists.isEmpty()) return emptySet()

        val projectPackages = projectClassFqns.mapNotNull { fqn ->
            fqn.substringBeforeLast('.', "").takeIf { it.isNotEmpty() }
        }.toSet()
        val genericPkgTokens = setOf(
            "com", "net", "org", "io", "me", "asm", "core", "coremod",
            "mixin", "plugin", "forge", "mc", "minecraft", "mod", "mods", "fml", "util", "internal",
        )
        val out = LinkedHashSet<String>()
        val varExpr = Regex("""\$\{([A-Za-z0-9_.-]+)\}""")
        for (rawList in rawLists) {
            val expanded = varExpr.replace(rawList) { m -> props[m.groupValues[1]] ?: m.value }
            for (entry in expanded.split(',')) {
                val fqn = entry.trim()
                if (fqn.isEmpty() || '$' in fqn || '{' in fqn || '}' in fqn) continue
                val pkg = fqn.substringBeforeLast('.', "")
                if (fqn in projectClassFqns || (pkg.isNotEmpty() && pkg in projectPackages)) continue
                val lowerFqn = fqn.lowercase()
                val pkgLower = lowerFqn.substringBeforeLast('.', "")
                val libPkg = listOf(".asm.", ".core.", ".coremod.", ".plugin.")
                    .mapNotNull { marker ->
                        val idx = lowerFqn.indexOf(marker)
                        if (idx > 0) lowerFqn.substring(0, idx) else null
                    }
                    .minByOrNull { it.length }
                    ?: pkgLower
                if (libPkg.isNotEmpty() && importedFqns.any { it == libPkg || it.startsWith("$libPkg.") }) continue

                var simple = lowerFqn.substringAfterLast('.')
                var stripped = true
                while (stripped) {
                    stripped = false
                    for (suffix in listOf("loadingplugin", "coreplugin", "coremod", "plugin", "tweaker", "asm")) {
                        if (simple.endsWith(suffix) && simple.length - suffix.length >= 2) {
                            simple = simple.removeSuffix(suffix)
                            stripped = true
                        }
                    }
                }
                if (simple.length >= 2) out += simple
                for (seg in pkgLower.split('.')) {
                    if (seg.length >= 2 && seg !in genericPkgTokens) {
                        out += seg
                    }
                }
            }
        }
        return out
    }

    private fun parseDependencies(
        depString: String,
        mcmodRequired: JsonElement?,
        mcmodDeps: JsonElement?,
        mcmodDependants: JsonElement? = null,
    ): List<ModDependencySpec> {
        val ignoredIds = setOf("forge", "minecraft", "mcp", "fml")
        val specs = LinkedHashMap<String, ModDependencySpec>()
        for (part in depString.split(';')) {
            val trimmed = part.trim()
            if (trimmed.isEmpty()) continue
            val prefix = trimmed.substringBefore(':').trim().lowercase()
            val rest = trimmed.substringAfter(':', "")
            if (rest.isBlank()) continue
            val modId = rest.substringBefore('@').trim().lowercase()
            if (modId.isEmpty() || modId in ignoredIds) continue
            val range = parseVersionRange(rest.substringAfter('@', "").trim())
            val (mandatory, ordering) = when (prefix) {
                "required-after" -> true to "AFTER"
                "required-before" -> true to "BEFORE"
                "required" -> true to "NONE"
                "after" -> false to "AFTER"
                "before" -> false to "BEFORE"
                else -> false to "NONE"
            }
            specs[modId] = ModDependencySpec(modId, mandatory, ordering, range)
        }
        fun addMcmodList(arr: JsonElement?, mandatory: Boolean, ordering: String) {
            if (arr !is JsonArray) return
            for (elem in arr) {
                val raw = elem.jsonPrimitive.contentOrNull?.trim() ?: continue
                val id = raw.substringBefore('@').trim().lowercase()
                if (id.isEmpty() || id in ignoredIds || id in specs) continue
                val range = parseVersionRange(raw.substringAfter('@', "").trim())
                specs[id] = ModDependencySpec(id, mandatory = mandatory, ordering = ordering, versionRange = range)
            }
        }
        addMcmodList(mcmodRequired, mandatory = true, ordering = "AFTER")
        addMcmodList(mcmodDeps, mandatory = false, ordering = "AFTER")
        addMcmodList(mcmodDependants, mandatory = false, ordering = "BEFORE")
        return specs.values.toList()
    }

    /**
     * Reads a Java source file using strict UTF-8 decoding first, falling back to
     * Windows-1252 when legacy 1.12.2 sources contain unencoded single-byte characters
     * (`’`, `§`, `£`, etc.). Returns the decoded text and whether transcoding occurred.
     */
    fun readJavaTextNormalized(file: Path): Pair<String, Boolean> {
        val bytes = Files.readAllBytes(file)
        val utf8Decoder = UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        return try {
            utf8Decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString() to false
        } catch (_: CharacterCodingException) {
            String(bytes, java.nio.charset.Charset.forName("windows-1252")) to true
        }
    }
}
