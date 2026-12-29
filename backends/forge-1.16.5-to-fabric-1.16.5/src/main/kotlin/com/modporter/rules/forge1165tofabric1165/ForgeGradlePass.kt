package com.modporter.rules.forge1165tofabric1165

import com.modporter.core.pipeline.GradleDslBlock
import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslDocument
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.routes.MigrationContext

internal enum class MappingMode { MCP_20210309, OFFICIAL_1165 }

internal data class BuildPlan(
    val id: String?,
    val forgeVersions: Set<String>,
    val version: String,
    val mappingMode: MappingMode,
    val jarVersionBound: Boolean,
    val resourceExpansions: Map<String, String>,
    val projectName: String?,
    val files: Map<String, String>
)

/** Strictly bounded whole-file Groovy grammar for Forge 1.16.5 MDK builds. Never discard comments or unknown blocks. */
internal object ForgeGradlePass {
    const val FABRIC = "0.42.0+1.16"
    const val LOADER = "0.16.10"

    private val FORGE_MAVENS = setOf(
        "https://maven.minecraftforge.net/",
        "https://maven.minecraftforge.net",
        "https://files.minecraftforge.net/maven/",
        "https://files.minecraftforge.net/maven"
    )
    private val ALLOWED_PLUGINS = setOf("java", "java-library", "eclipse", "idea", "maven-publish")
    private val FORGE_GRADLE_VER = Regex("""(?:3\.\+|4\.1\.(?:\+|\d+)|5\.1\.(?:\+|\d+)|\[5\.1,5\.2\)|6\.0\.(?:\+|\d+)|\[6\.0,6\.2\))""")
    private val MOD_ID_REGEX = Regex("""[a-z][a-z0-9_]{1,63}""")
    private val VERSION_REGEX = Regex("""\d+\.\d+(?:\.\d+)?(?:-[A-Za-z0-9.]+)?""")
    private val GROUP_REGEX = Regex("""[a-zA-Z_]\w*(?:\.[a-zA-Z_]\w*)+""")
    private val PROJECT_NAME_REGEX = Regex("""[A-Za-z0-9_-][A-Za-z0-9_.-]*""")
    private val FORGE_VER_REGEX = Regex("""36\.\d+\.\d+""")
    private val GRADLE_WRAPPER_URL = Regex("""https\\?://services\.gradle\.org/distributions/gradle-(4\.9|4\.10\.3|6\.8\.[13]|7\.\d+(?:\.\d+)?|8\.\d+(?:\.\d+)?)-(?:bin|all)\.zip""")

    private data class ParsedScript(val doc: GradleDslDocument, val comments: List<String>)
    private data class ParsedProps(
        val values: LinkedHashMap<String, String>,
        val lines: List<String>
    )

    private fun parse(text: String): ParsedScript {
        val script = GradleDslParser.parse(text, GradleDslDialect.GROOVY).requireBalanced()
        require(script.tokens.none {
            it.kind in setOf(GradleDslTokenKind.UNKNOWN, GradleDslTokenKind.SEMICOLON, GradleDslTokenKind.ARROW)
        }) { "Unsupported Gradle syntax" }
        // Reject inline block comments embedded inside a simple statement (e.g., `mappings /* keep */ channel`).
        val simpleStmts = script.topLevelStatements + script.allBlocks.flatMap { it.statements }
        val comments = mutableListOf<String>()
        for (tok in script.tokens) {
            if (!tok.isTrivia) continue
            if (tok.kind == GradleDslTokenKind.BLOCK_COMMENT) {
                val insideStatement = simpleStmts.any { st ->
                    st.trailingBlock == null && st.tokens.isNotEmpty() &&
                        tok.startOffset > st.tokens.first().startOffset && tok.endOffset < st.tokens.last().endOffset
                }
                require(!insideStatement) { "Ambiguous inline block comment inside Gradle statement" }
            }
            comments.add(tok.text)
        }
        // Adjacent closures on one Groovy line can form a command chain.
        fun separated(statements: List<GradleDslStatement>) = statements.zipWithNext().all { (a, b) ->
            '\n' in text.substring(a.endOffset, b.startOffset)
        }
        require(separated(script.topLevelStatements) && script.allBlocks.all { separated(it.statements) }) {
            "Expected separate Gradle statements"
        }
        return ParsedScript(script, comments)
    }

    private fun GradleDslStatement.block(name: String): List<GradleDslStatement> {
        require(tokens.map { it.text } == listOf(name)) { "Expected a direct $name block" }
        return requireNotNull(trailingBlock) { "Missing $name block" }.statements
    }

    private fun GradleDslStatement.line(): List<String> {
        require(trailingBlock == null) { "Unexpected nested Gradle block" }
        return tokens.map { it.text }
    }

    private fun unquote(token: String): String? = when {
        token.length >= 2 && token.startsWith('\'') && token.endsWith('\'') && !token.substring(1, token.length - 1).contains('\'') ->
            token.substring(1, token.length - 1)
        token.length >= 2 && token.startsWith('"') && token.endsWith('"') && !token.substring(1, token.length - 1).contains('"') ->
            token.substring(1, token.length - 1)
        else -> null
    }

    private fun resolveStringExpr(tokens: List<String>, props: Map<String, String>): String {
        if (tokens.size == 1) {
            val raw = tokens.single()
            unquote(raw)?.let { lit ->
                if (!raw.startsWith('"') || '$' !in lit) return lit
                return expandDoubleQuoted(raw, props)
            }
            return requireNotNull(props[raw]) { "Unresolved Gradle property $raw" }
        }
        if (tokens.size == 3 && tokens[0] == "project" && tokens[1] == ".") {
            return requireNotNull(props[tokens[2]]) { "Unresolved project property ${tokens[2]}" }
        }
        error("Unsupported Gradle string expression")
    }

    internal fun expandDoubleQuoted(raw: String, props: Map<String, String>): String {
        val token = GradleDslParser.parse(raw, GradleDslDialect.GROOVY).requireBalanced().tokens.single()
        require(token.kind == GradleDslTokenKind.STRING && token.text == raw &&
            token.quoteStyle == com.modporter.core.pipeline.GradleStringQuoteStyle.DOUBLE)
        val result = StringBuilder()
        var cursor = 1
        fun literal(end: Int) {
            val part = raw.substring(cursor, end)
            // Only escaped dollars are supported in literal fragments. Leave
            // escape decoding and all interpolation boundaries to the shared DSL.
            require(part.replace("\\$", "").none { it == '$' || it == '\\' }) {
                "Unsupported Groovy string escape or unbound dollar"
            }
            val fragment = token.copy(text = "\"" + part + "\"", interpolations = emptyList())
            result.append(requireNotNull(fragment.unquotedLiteralOrNull(GradleDslDialect.GROOVY)))
        }
        for (span in token.interpolations) {
            literal(span.startOffset)
            val expression = span.slice(raw)
            require(expression.startsWith("\${") && expression.endsWith('}')) { "Expected braced Groovy property" }
            val key = expression.substring(2, expression.lastIndex).removePrefix("project.")
            require(key.matches(Regex("""[a-zA-Z_][a-zA-Z0-9_]*"""))) { "Computed Groovy interpolation" }
            result.append(requireNotNull(props[key]) { "Unresolved interpolation property $key" })
            cursor = span.endOffset
        }
        literal(raw.lastIndex)
        return result.toString()
    }

    private fun parseSettings(text: String): Pair<String?, List<String>> {
        val parsed = parse(text)
        var projectName: String? = null
        for (st in parsed.doc.topLevelStatements) {
            val head = st.tokens.map { it.text }
            when {
                head == listOf("pluginManagement") && st.trailingBlock != null -> {
                    for (inner in st.trailingBlock!!.statements) {
                        val repos = inner.block("repositories")
                        for (repo in repos) checkRepo(repo, allowPortal = true)
                    }
                }
                head == listOf("plugins") && st.trailingBlock != null -> {
                    for (inner in st.trailingBlock!!.statements) {
                        val line = inner.line()
                        require(line.size == 4 && line[0] == "id" && line[2] == "version" &&
                            unquote(line[1]) == "org.gradle.toolchains.foojay-resolver-convention" &&
                            unquote(line[3]) != null) { "Unsupported settings plugin" }
                    }
                }
                st.trailingBlock == null && head.size == 5 && head.take(4) == listOf("rootProject", ".", "name", "=") -> {
                    val lit = requireNotNull(unquote(head.last())) { "Expected literal rootProject.name" }
                    require(lit.matches(PROJECT_NAME_REGEX) && projectName == null) { "Invalid or duplicate rootProject.name" }
                    projectName = lit
                }
                else -> error("Unsupported settings.gradle statement")
            }
        }
        return projectName to parsed.comments
    }

    private fun checkRepo(stmt: GradleDslStatement, allowPortal: Boolean) {
        if (stmt.trailingBlock == null) {
            val line = stmt.line()
            require(line == listOf("mavenCentral", "(", ")") || line == listOf("jcenter", "(", ")") ||
                (allowPortal && line == listOf("gradlePluginPortal", "(", ")"))) { "Unsupported repository" }
            return
        }
        val inner = stmt.block("maven")
        var sawUrl = false
        for (s in inner) {
            val line = s.line()
            when {
                line.size == 3 && line.take(2) == listOf("url", "=") -> {
                    require(!sawUrl && unquote(line[2]) in FORGE_MAVENS) { "Unsupported maven repository URL" }
                    sawUrl = true
                }
                line.size == 3 && line.take(2) == listOf("name", "=") && unquote(line[2]) != null -> Unit
                else -> error("Unsupported maven repository attribute")
            }
        }
        require(sawUrl) { "Missing maven repository URL" }
    }

    private fun checkForgeGradleClasspath(line: List<String>) {
        // String notation: classpath 'net.minecraftforge.gradle:ForgeGradle:4.1.+'
        if (line.size == 2 && line[0] == "classpath") {
            val coord = requireNotNull(unquote(line[1])) { "Expected literal classpath" }
            val parts = coord.split(':')
            require(parts.size == 3 && parts[0] == "net.minecraftforge.gradle" &&
                parts[1] == "ForgeGradle" && parts[2].matches(FORGE_GRADLE_VER)) { "Unsupported ForgeGradle classpath" }
            return
        }
        // Map notation: classpath group: 'net.minecraftforge.gradle', name: 'ForgeGradle', version: '5.1.+' [, changing: true]
        require(line.size >= 10 && line[0] == "classpath") { "Unsupported buildscript classpath" }
        val map = parseGroovyMapArgs(line.drop(1))
        require(map["group"] == "net.minecraftforge.gradle" && map["name"] == "ForgeGradle" &&
            map["version"]?.matches(FORGE_GRADLE_VER) == true &&
            map.keys.all { it in setOf("group", "name", "version", "changing") } &&
            (map["changing"] == null || map["changing"] in setOf("true", "false"))) {
            "Unsupported ForgeGradle map classpath"
        }
    }

    private fun parseGroovyMapArgs(tokens: List<String>): Map<String, String> {
        val result = linkedMapOf<String, String>()
        var i = 0
        while (i < tokens.size) {
            require(i + 2 < tokens.size && tokens[i + 1] == ":") { "Expected key: value map entry" }
            val key = tokens[i]
            val rawVal = tokens[i + 2]
            val value = unquote(rawVal) ?: rawVal
            require(result.put(key, value) == null) { "Duplicate map key $key" }
            i += 3
            if (i < tokens.size) {
                require(tokens[i] == ",") { "Expected comma between map entries" }
                i++
            }
        }
        return result
    }

    private fun checkRunsBlock(runs: GradleDslBlock) {
        val allowedConfigs = setOf("client", "server", "data", "configureEach")
        for (cfg in runs.statements) {
            val name = cfg.tokens.map { it.text }.singleOrNull()
            require(name in allowedConfigs && cfg.trailingBlock != null) { "Unsupported runs configuration $name" }
            for (st in cfg.trailingBlock!!.statements) {
                val head = st.tokens.map { it.text }
                when {
                    head.firstOrNull() == "workingDirectory" && st.trailingBlock == null -> Unit
                    head.firstOrNull() == "property" && st.trailingBlock == null -> {
                        val key = head.getOrNull(1)?.let(::unquote)
                        require(key != null && "mixin" !in key.lowercase()) { "Unsupported run property" }
                    }
                    head.firstOrNull() == "args" && st.trailingBlock == null -> Unit
                    head == listOf("mods") && st.trailingBlock != null -> {
                        for (modEntry in st.trailingBlock!!.statements) {
                            require(modEntry.tokens.size == 1 && modEntry.trailingBlock != null) { "Unsupported mods run entry" }
                            val body = modEntry.trailingBlock!!.statements.single().line()
                            require(body == listOf("source", "sourceSets", ".", "main")) { "Unsupported run mod source" }
                        }
                    }
                    else -> error("Unsupported statement in runs.$name")
                }
            }
        }
    }

    private fun checkJarBlock(stmts: List<GradleDslStatement>, props: Map<String, String>): Boolean {
        var versionBound = false
        for (st in stmts) {
            val head = st.tokens.map { it.text }
            when {
                head == listOf("manifest") && st.trailingBlock != null -> {
                    val attrStmt = st.trailingBlock!!.statements.single()
                    val attrTokens = attrStmt.line()
                    require(attrTokens.size >= 4 && attrTokens[0] == "attributes" &&
                        attrTokens[1] == "(" && attrTokens[2] == "[" &&
                        attrTokens[attrTokens.size - 2] == "]" && attrTokens.last() == ")") {
                        "Expected attributes([...]) in jar manifest"
                    }
                    val inner = attrTokens.subList(3, attrTokens.size - 2)
                    // Check if Implementation-Version is bound to project.version / ${version} / project.jar.archiveVersion
                    for (idx in inner.indices) {
                        if (unquote(inner[idx]) == "Implementation-Version" && idx + 2 < inner.size && inner[idx + 1] == ":") {
                            val rhs = mutableListOf<String>()
                            var j = idx + 2
                            while (j < inner.size && inner[j] != ",") {
                                rhs.add(inner[j])
                                j++
                            }
                            if (rhs == listOf("project", ".", "jar", ".", "archiveVersion") ||
                                rhs == listOf("project", ".", "version") ||
                                rhs == listOf("version") ||
                                rhs == listOf("\"\${version}\"") ||
                                rhs == listOf("\"\${project.version}\"") ||
                                (rhs.size == 1 && unquote(rhs[0]) == props["version"])) {
                                versionBound = true
                            }
                        }
                    }
                }
                st.trailingBlock == null && head.size == 2 && head[0] == "finalizedBy" &&
                    unquote(head[1]) == "reobfJar" -> Unit
                else -> error("Unsupported statement in jar block")
            }
        }
        return versionBound
    }

    private fun parseProcessResources(
        stmts: List<GradleDslStatement>,
        props: Map<String, String>
    ): Pair<Boolean, Map<String, String>> {
        // Pattern A: Darkhax/FG5 MDK
        // def buildProps = project.properties.clone()
        // buildProps.put('file', [jarVersion: project.version])
        // filesMatching(['META-INF/mods.toml', 'pack.mcmeta']) { expand buildProps }
        if (stmts.size == 3 &&
            stmts[0].trailingBlock == null &&
            stmts[0].line() == listOf("def", "buildProps", "=", "project", ".", "properties", ".", "clone", "(", ")") &&
            stmts[1].trailingBlock == null &&
            stmts[1].line().let { l ->
                l.size == 14 && l.take(4) == listOf("buildProps", ".", "put", "(") &&
                    unquote(l[4]) == "file" &&
                    l.subList(5, 14) == listOf(",", "[", "jarVersion", ":", "project", ".", "version", "]", ")")
            } &&
            stmts[2].trailingBlock != null &&
            isStandardFilesMatching(stmts[2], listOf("expand", "buildProps"))
        ) {
            return true to props
        }

        // Pattern B: ForgeGradle 6 MDK
        // var replaceProperties = [ k: v, ... ]
        // inputs.properties replaceProperties
        // filesMatching(['META-INF/mods.toml', 'pack.mcmeta']) { expand replaceProperties [+ [project: project]] }
        if (stmts.size == 3 &&
            stmts[0].trailingBlock == null &&
            stmts[1].trailingBlock == null &&
            stmts[2].trailingBlock != null
        ) {
            val decl = stmts[0].line()
            require(decl.size >= 5 && decl[0] in setOf("var", "def") && decl[2] == "=" &&
                decl[3] == "[" && decl.last() == "]") { "Unsupported processResources map declaration" }
            val varName = decl[1]
            require(stmts[1].line() == listOf("inputs", ".", "properties", varName)) {
                "Unsupported processResources inputs declaration"
            }
            val innerBody = stmts[2].trailingBlock!!.statements.single().line()
            val okExpand = innerBody == listOf("expand", varName) ||
                innerBody == listOf("expand", varName, "+", "[", "project", ":", "project", "]")
            require(okExpand && isStandardFilesMatchingHeader(stmts[2].tokens.map { it.text })) {
                "Unsupported processResources filesMatching block"
            }
            val mapTokens = decl.subList(4, decl.size - 1)
            val expanded = linkedMapOf<String, String>()
            var i = 0
            while (i < mapTokens.size) {
                if (mapTokens[i] == ",") { i++; continue }
                require(i + 2 < mapTokens.size && mapTokens[i + 1] == ":") { "Invalid replaceProperties entry" }
                val k = unquote(mapTokens[i]) ?: mapTokens[i]
                val vTok = mapTokens[i + 2]
                val v = unquote(vTok) ?: requireNotNull(props[vTok]) { "Unresolved replaceProperties value $vTok" }
                require(expanded.put(k, v) == null) { "Duplicate replaceProperties key $k" }
                i += 3
                if (i < mapTokens.size && mapTokens[i] == ",") i++
            }
            return false to expanded
        }

        error("Unsupported processResources block")
    }

    private fun isStandardFilesMatchingHeader(head: List<String>): Boolean {
        if (head.size < 4 || head[0] != "filesMatching" || head[1] != "(" || head.last() != ")") return false
        val inner = head.subList(2, head.size - 1)
        val targets = if (inner.first() == "[" && inner.last() == "]") {
            inner.subList(1, inner.size - 1).filter { it != "," }.map { unquote(it) }
        } else listOf(unquote(inner.singleOrNull() ?: return false))
        return targets.isNotEmpty() && targets.all { it in setOf("META-INF/mods.toml", "pack.mcmeta") }
    }

    private fun isStandardFilesMatching(stmt: GradleDslStatement, expectedBody: List<String>): Boolean =
        isStandardFilesMatchingHeader(stmt.tokens.map { it.text }) &&
            stmt.trailingBlock?.statements?.singleOrNull()?.line() == expectedBody

    private data class ParsedBuild(
        val javaPlugin: String?,
        val forgeVersion: String,
        val version: String,
        val group: String,
        val mappingMode: MappingMode,
        val jarVersionBound: Boolean,
        val resourceExpansions: Map<String, String>,
        val archivesBaseName: String?,
        val comments: List<String>,
        val usesModVersionProp: Boolean,
        val usesModGroupProp: Boolean
    )

    private fun parseBuild(text: String, props: Map<String, String>): ParsedBuild {
        val parsed = parse(text)
        var hasBuildscriptFg = false
        var hasForgePlugin = false
        var javaPlugin: String? = null
        var version: String? = props["version"]
        var group: String? = props["group"]
        var usesModVersionProp = false
        var usesModGroupProp = false
        var archivesBaseName: String? = null
        var hasJava8 = false
        var mappingMode: MappingMode? = null
        var forgeVersion: String? = null
        var jarVersionBound = false
        var resourceExpansions: Map<String, String> = emptyMap()

        for (st in parsed.doc.topLevelStatements) {
            val head = st.tokens.map { it.text }
            when {
                head == listOf("buildscript") && st.trailingBlock != null -> {
                    val inner = st.trailingBlock!!.statements
                    require(inner.size == 2) { "Expected repositories and dependencies in buildscript" }
                    val repos = inner[0].block("repositories")
                    require(repos.isNotEmpty())
                    for (r in repos) checkRepo(r, allowPortal = true)
                    val deps = inner[1].block("dependencies")
                    require(deps.size == 1) { "Expected single ForgeGradle buildscript classpath" }
                    checkForgeGradleClasspath(deps.single().line())
                    hasBuildscriptFg = true
                }
                head == listOf("plugins") && st.trailingBlock != null -> {
                    for (p in st.trailingBlock!!.statements) {
                        val line = p.line()
                        require(line.size in setOf(2, 4) && line[0] == "id") { "Unsupported plugins entry" }
                        val id = requireNotNull(unquote(line[1])) { "Expected literal plugin id" }
                        when (id) {
                            "net.minecraftforge.gradle" -> {
                                require(line.size == 4 && line[2] == "version" &&
                                    unquote(line[3])?.matches(FORGE_GRADLE_VER) == true) {
                                    "Unsupported ForgeGradle plugin version"
                                }
                                hasForgePlugin = true
                            }
                            in ALLOWED_PLUGINS -> {
                                require(line.size == 2) { "Unexpected version on built-in plugin $id" }
                                if (id in setOf("java", "java-library")) javaPlugin = id
                            }
                            else -> error("Unsupported plugin $id")
                        }
                    }
                }
                st.trailingBlock == null && head.size == 4 && head.take(3) == listOf("apply", "plugin", ":") -> {
                    val id = requireNotNull(unquote(head[3])) { "Expected literal plugin name" }
                    when (id) {
                        "net.minecraftforge.gradle" -> {
                            require(hasBuildscriptFg) { "ForgeGradle applied without buildscript classpath" }
                            hasForgePlugin = true
                        }
                        in ALLOWED_PLUGINS -> if (id in setOf("java", "java-library")) javaPlugin = id
                        else -> error("Unsupported apply plugin $id")
                    }
                }
                st.trailingBlock == null && head.size >= 3 && head[0] == "version" && head[1] == "=" -> {
                    val rhs = head.drop(2)
                    if (rhs == listOf("mod_version") || rhs == listOf("project", ".", "mod_version")) usesModVersionProp = true
                    version = resolveStringExpr(rhs, props)
                }
                st.trailingBlock == null && head.size >= 3 && head[0] == "group" && head[1] == "=" -> {
                    val rhs = head.drop(2)
                    if (rhs == listOf("mod_group_id") || rhs == listOf("project", ".", "mod_group_id")) usesModGroupProp = true
                    group = resolveStringExpr(rhs, props)
                }
                st.trailingBlock == null && head.size >= 3 && head[0] == "archivesBaseName" && head[1] == "=" -> {
                    require(archivesBaseName == null) { "Duplicate archive name" }
                    archivesBaseName = resolveStringExpr(head.drop(2), props)
                }
                head == listOf("base") && st.trailingBlock != null -> {
                    val inner = st.trailingBlock!!.statements.single().line()
                    require(inner.size >= 3 && inner[0] == "archivesName" && inner[1] == "=") { "Unsupported base block" }
                    require(archivesBaseName == null) { "Duplicate archive name" }
                    archivesBaseName = resolveStringExpr(inner.drop(2), props)
                }
                st.trailingBlock == null && (
                    head == listOf("sourceCompatibility", "=", "targetCompatibility", "=", "'1.8'") ||
                    head == listOf("sourceCompatibility", "=", "targetCompatibility", "=", "JavaVersion", ".", "VERSION_1_8") ||
                    head == listOf("sourceCompatibility", "=", "targetCompatibility", "=", "compileJava", ".", "sourceCompatibility", "=", "compileJava", ".", "targetCompatibility", "=", "'1.8'") ||
                    head == listOf("java", ".", "toolchain", ".", "languageVersion", "=", "JavaLanguageVersion", ".", "of", "(", "8", ")")
                ) -> hasJava8 = true
                head == listOf("java") && st.trailingBlock != null -> {
                    val inner = st.trailingBlock!!.statements.single().line()
                    require(inner == listOf("toolchain", ".", "languageVersion", "=", "JavaLanguageVersion", ".", "of", "(", "8", ")")) {
                        "Unsupported java block"
                    }
                    hasJava8 = true
                }
                head == listOf("minecraft") && st.trailingBlock != null -> {
                    for (ms in st.trailingBlock!!.statements) {
                        val mHead = ms.tokens.map { it.text }
                        when {
                            ms.trailingBlock == null && mHead.firstOrNull() == "mappings" -> {
                                val args = parseGroovyMapArgs(mHead.drop(1))
                                require(args.keys == setOf("channel", "version")) { "Unsupported mappings arguments" }
                                val chRaw = args.getValue("channel")
                                val verRaw = args.getValue("version")
                                val ch = if (chRaw in props) props.getValue(chRaw) else chRaw
                                val ver = if (verRaw in props) props.getValue(verRaw) else verRaw
                                mappingMode = when {
                                    ch == "snapshot" && ver == "20210309-1.16.5" -> MappingMode.MCP_20210309
                                    ch == "official" && ver == "1.16.5" -> MappingMode.OFFICIAL_1165
                                    else -> error("Unsupported mappings $ch:$ver")
                                }
                            }
                            ms.trailingBlock == null && mHead.size == 3 && mHead[0] == "copyIdeResources" &&
                                mHead[1] == "=" && mHead[2] in setOf("true", "false") -> Unit
                            mHead == listOf("runs") && ms.trailingBlock != null -> checkRunsBlock(ms.trailingBlock!!)
                            else -> error("Unsupported minecraft block statement")
                        }
                    }
                }
                head == listOf("sourceSets", ".", "main", ".", "resources") && st.trailingBlock != null -> {
                    val line = st.trailingBlock!!.statements.single().line()
                    require(line.size == 2 && line[0] == "srcDir" && unquote(line[1]) == "src/generated/resources") {
                        "Unsupported sourceSets configuration"
                    }
                }
                head == listOf("repositories") && st.trailingBlock != null -> {
                    for (r in st.trailingBlock!!.statements) {
                        val line = r.line()
                        require(line == listOf("mavenCentral", "(", ")")) { "Unsupported extra repository" }
                    }
                }
                head == listOf("dependencies") && st.trailingBlock != null -> {
                    val dep = st.trailingBlock!!.statements.single().line()
                    require(dep.size == 2 && dep[0] == "minecraft") { "Unsupported extra dependency" }
                    val coord = resolveStringExpr(listOf(dep[1]), props)
                    require(coord.startsWith("net.minecraftforge:forge:1.16.5-")) { "Non-1.16.5 Forge dependency $coord" }
                    val fv = coord.removePrefix("net.minecraftforge:forge:1.16.5-")
                    require(fv.matches(FORGE_VER_REGEX)) { "Unsupported Forge version $fv" }
                    require(forgeVersion == null) { "Duplicate Forge dependency" }
                    forgeVersion = fv
                }
                (head == listOf("jar") || isTasksNamed(head, "jar", "Jar")) && st.trailingBlock != null -> {
                    val effectiveProps = props + listOfNotNull(version?.let { "version" to it }, group?.let { "group" to it })
                    if (checkJarBlock(st.trailingBlock!!.statements, effectiveProps)) jarVersionBound = true
                }
                st.trailingBlock == null && head.size == 6 && head.take(4) == listOf("jar", ".", "finalizedBy", "(") &&
                    unquote(head[4]) == "reobfJar" && head[5] == ")" -> Unit
                (head == listOf("processResources") || isTasksNamed(head, "processResources", "ProcessResources")) &&
                    st.trailingBlock != null -> {
                    val effectiveProps = props + listOfNotNull(version?.let { "version" to it }, group?.let { "group" to it })
                    val (jb, exp) = parseProcessResources(st.trailingBlock!!.statements, effectiveProps)
                    if (jb) jarVersionBound = true
                    resourceExpansions = exp
                }
                head == listOf("tasks", ".", "withType", "(", "JavaCompile", ")", ".", "configureEach") &&
                    st.trailingBlock != null -> {
                    val line = st.trailingBlock!!.statements.single().line()
                    require(line.size == 5 && line.take(4) == listOf("options", ".", "encoding", "=") &&
                        unquote(line[4]) == "UTF-8") { "Unsupported JavaCompile configuration" }
                }
                else -> error("Unsupported build.gradle statement")
            }
        }
        val resolvedMappings = requireNotNull(mappingMode) { "Missing mappings declaration in build.gradle" }
        require(hasForgePlugin && hasJava8) {
            "Incomplete Forge 1.16.5 build.gradle"
        }
        val finalVersion = requireNotNull(version) { "Missing literal project version" }
        val finalGroup = requireNotNull(group) { "Missing literal project group" }
        require(finalVersion.matches(VERSION_REGEX) && finalGroup.matches(GROUP_REGEX)) {
            "Invalid project version or group"
        }
        return ParsedBuild(
            javaPlugin = javaPlugin,
            forgeVersion = requireNotNull(forgeVersion) { "Missing Forge dependency" },
            version = finalVersion,
            group = finalGroup,
            mappingMode = resolvedMappings,
            jarVersionBound = jarVersionBound,
            resourceExpansions = resourceExpansions,
            archivesBaseName = archivesBaseName,
            comments = parsed.comments,
            usesModVersionProp = usesModVersionProp,
            usesModGroupProp = usesModGroupProp
        )
    }

    private fun isTasksNamed(head: List<String>, task: String, type: String): Boolean =
        head.size == 10 && head.take(4) == listOf("tasks", ".", "named", "(") &&
            unquote(head[4]) == task && head.subList(5, 10) == listOf(",", type, ")", ".", "configure")

    private fun parseProperties(text: String, allowComments: Boolean): ParsedProps {
        val result = linkedMapOf<String, String>()
        val lines = mutableListOf<String>()
        text.lineSequence().forEach { raw ->
            val trimmed = raw.trim()
            when {
                trimmed.isEmpty() -> lines.add(raw)
                trimmed.startsWith('#') -> {
                    require(allowComments) { "Unsupported comment in properties file" }
                    lines.add(raw)
                }
                else -> {
                    val pair = requireNotNull(Regex("""([a-zA-Z0-9_.]+)\s*=\s*([^\r\n]+)""").matchEntire(trimmed)) {
                        "Expected simple key=value properties"
                    }
                    val (key, value) = pair.destructured
                    require(result.put(key, value) == null && !value.endsWith('\\') && value == value.trim()) {
                        "Ambiguous property $key"
                    }
                    lines.add(raw)
                }
            }
        }
        return ParsedProps(result, lines)
    }

    fun plan(input: Map<String, String>, context: MigrationContext): BuildPlan {
        val target = context.target
        require(context.source.javaRelease == 8 && context.source.mappingMode == "mcp-srg" &&
            context.source.loaderVersion == "36.2.42" && context.source.gradleVersion == "6.8.3" &&
            context.source.buildPlugin == "net.minecraftforge.gradle" && context.source.buildPluginVersion == "4.1.+")
        require(target.mappingMode == "yarn" && target.buildPlugin == "fabric-loom" &&
            target.buildPluginVersion == "1.8.13" && target.loaderVersion == LOADER &&
            target.gradleVersion == "8.10.2" && target.javaRelease == 8)

        val parsedProps = input["gradle.properties"]?.let { parseProperties(it, allowComments = true) }
            ?: ParsedProps(linkedMapOf(), emptyList())
        val props = parsedProps.values
        require(props.keys.none { it in setOf("yarn_mappings", "loader_version", "fabric_version") }) {
            "Conflicting Fabric properties already present"
        }
        props["minecraft_version"]?.let { require(it == "1.16.5") { "Non-1.16.5 minecraft_version" } }
        props["forge_version"]?.let { require(it.matches(FORGE_VER_REGEX)) { "Unsupported forge_version $it" } }
        props["org.gradle.jvmargs"]?.let { require(it.matches(Regex("-Xmx[1-9][0-9]*[GgMm]"))) { "Unsupported jvmargs" } }
        props["org.gradle.daemon"]?.let { require(it in setOf("true", "false")) { "Unsupported daemon flag" } }
        val propModId = props["mod_id"]
        if (propModId != null) {
            require(propModId.matches(MOD_ID_REGEX) &&
                propModId !in setOf("minecraft", "forge", "fabric", "fabricloader", "java")) {
                "Invalid mod_id"
            }
        }

        val parsedBuild = parseBuild(input.getValue("build.gradle"), props)
        val settingsParsed = input["settings.gradle"]?.let { parseSettings(it) }
        val archive = parsedBuild.archivesBaseName
        require(archive == null || archive.matches(PROJECT_NAME_REGEX)) { "Invalid archive name" }
        val projectName = settingsParsed?.first ?: archive ?: propModId

        val wrapperParsed = parseProperties(input.getValue(WRAPPER), allowComments = false)
        val wrapper = wrapperParsed.values
        val rawUrl = wrapper.getValue("distributionUrl")
        require(rawUrl.matches(GRADLE_WRAPPER_URL)) { "Unproven source wrapper URL" }
        val fixed = mapOf(
            "distributionBase" to "GRADLE_USER_HOME",
            "distributionPath" to "wrapper/dists",
            "zipStoreBase" to "GRADLE_USER_HOME",
            "zipStorePath" to "wrapper/dists",
            "validateDistributionUrl" to "true"
        )
        val expected683Sha = "7faa7198769f872826c8ef4f1450f839ec27f0b4d5d1e51bade63667cbccd205"
        require(wrapper.all { (key, value) ->
            when (key) {
                "distributionUrl" -> true
                "networkTimeout" -> value.toIntOrNull()?.let { it > 0 } == true
                "distributionSha256Sum" -> rawUrl.contains("gradle-6.8.3-bin.zip") && value == expected683Sha
                else -> fixed[key] == value
            }
        }) { "Unproven source wrapper" }
        wrapper["distributionUrl"] = "https\\://services.gradle.org/distributions/gradle-${target.gradleVersion}-bin.zip"
        wrapper["distributionSha256Sum"] = requireNotNull(target.gradleDistributionSha256)

        val propOutLines = mutableListOf<String>()
        for (line in parsedProps.lines) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith('#')) {
                propOutLines.add(line)
            } else {
                val key = trimmed.substringBefore('=').trim()
                if (key != "forge_version") propOutLines.add(line)
            }
        }
        if ("minecraft_version" !in props) propOutLines.add("minecraft_version=1.16.5")
        propOutLines.add("yarn_mappings=1.16.5+build.10")
        propOutLines.add("loader_version=$LOADER")
        propOutLines.add("fabric_version=$FABRIC")
        val propsText = propOutLines.joinToString("\n", postfix = "\n")

        val buildHeader = if (parsedBuild.comments.isEmpty()) "" else parsedBuild.comments.joinToString("\n", postfix = "\n")
        val javaPluginLine = parsedBuild.javaPlugin?.let { "    id '$it'\n" }.orEmpty()
        val versionLine = if (parsedBuild.usesModVersionProp) "version = project.mod_version" else "version = '${parsedBuild.version}'"
        val groupLine = if (parsedBuild.usesModGroupProp) "group = project.mod_group_id" else "group = '${parsedBuild.group}'"
        val archiveLine = archive?.let { "base { archivesName = '$it' }" }.orEmpty()
        val buildText = buildHeader + """
            plugins {
                id 'fabric-loom' version '${target.buildPluginVersion}'
            }
            $versionLine
            $groupLine
            $archiveLine
            java {
                sourceCompatibility = JavaVersion.VERSION_1_8
                targetCompatibility = JavaVersion.VERSION_1_8
            }
            tasks.withType(JavaCompile).configureEach { options.release = 8 }

            repositories { mavenCentral() }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
                modImplementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                modImplementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
            }
        """.trimIndent().replace("plugins {\n", "plugins {\n$javaPluginLine")

        val renderedBuild = parse(buildText)
        require(renderedBuild.doc.statementsIn("plugins").size == if (parsedBuild.javaPlugin == null) 1 else 2)
        require(renderedBuild.doc.statementsIn("dependencies").map { it.line().first() } ==
            listOf("minecraft", "mappings", "modImplementation", "modImplementation"))
        require(parsedBuild.comments.all { it in buildText })

        val files = linkedMapOf<String, String>()
        files["build.gradle"] = "$buildText\n"
        if (projectName != null) {
            val settingsText = renderSettings(projectName, settingsParsed?.second.orEmpty())
            files["settings.gradle"] = settingsText
        }
        files["gradle.properties"] = propsText
        files[WRAPPER] = wrapper.entries.joinToString("\n", postfix = "\n") { "${it.key}=${it.value}" }

        return BuildPlan(
            id = propModId,
            forgeVersions = setOf(parsedBuild.forgeVersion, requireNotNull(context.source.loaderVersion)),
            version = parsedBuild.version,
            mappingMode = parsedBuild.mappingMode,
            jarVersionBound = parsedBuild.jarVersionBound,
            resourceExpansions = parsedBuild.resourceExpansions,
            projectName = projectName,
            files = files
        )
    }

    internal fun renderSettings(projectName: String, comments: List<String> = emptyList()): String {
        require(projectName.matches(PROJECT_NAME_REGEX)) { "Invalid project name $projectName" }
        val header = if (comments.isEmpty()) "" else comments.joinToString("\n", postfix = "\n")
        val settingsText = header + """
            pluginManagement {
                repositories {
                    maven { url = 'https://maven.fabricmc.net/' }
                    gradlePluginPortal()
                    mavenCentral()
                }
            }
            rootProject.name = '$projectName'
        """.trimIndent()
        require(parse(settingsText).doc.statementsIn("pluginManagement", "repositories").size == 3)
        return "$settingsText\n"
    }
}
