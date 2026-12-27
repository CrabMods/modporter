package com.modporter.rules.neoforge262to2612

import com.modporter.core.pipeline.*
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/**
 * Backports NeoForge 26.2 Gradle build files, properties, version catalogs, and literal
 * mod metadata dependency ranges to NeoForge 26.1.2 (26.1.2.126, ModDevGradle 2.0.148, Java 25, Gradle 9.2.1).
 */
class Neo262To2612BuildPass internal constructor(
    private val context: MigrationContext,
    private val staging: Neo262To2612StagingCoordinator? = null,
) : ProjectScopedPass {
    constructor(context: MigrationContext) : this(context, null)
    override val name = "NeoForge 26.2 -> 26.1.2 build"
    override val order = 0
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(
        RULE_PROPERTIES,
        RULE_BUILD_SCRIPT,
        RULE_MODS_TOML,
        RULE_WRAPPER_REFUSED,
        RULE_JEI_REFUSED,
    )

    init {
        require(context.source.platform == Neo262To2612Rules.SOURCE_PLATFORM && context.target.platform == Neo262To2612Rules.TARGET_PLATFORM)
    }

    override fun finishProject(projectDir: Path) {
        staging?.flushIfReady()
    }
    override fun analyze(projectDir: Path) = process(projectDir, write = false)
    override fun apply(projectDir: Path) = process(projectDir, write = true)

    private fun process(root: Path, write: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val edits = linkedMapOf<Path, String>()
        val errors = mutableListOf<String>()

        fun record(file: Path, before: String, after: String, desc: String, ruleId: String) {
            if (before == after) return
            edits[file] = after
            changes += Change(file, 1, desc, before, after, Confidence.HIGH, ruleId)
        }

        val modules = listOf(root, GradleModLayout.modModule(root)).distinct()
        if (modules.none { dir -> listOf("build.gradle", "build.gradle.kts").any { dir.resolve(it).isRegularFile() } }) {
            staging?.recordPass(name, write, emptyMap(), hasBlockingFindings = true)
            return PassResult(
                name,
                emptyList(),
                errors = listOf("No supported Gradle build script found under $root"),
                registeredRuleIds = registeredRuleIds,
            )
        }

        for (dir in modules) {
            val props = dir.resolve("gradle.properties")
            val sourceProperties = props.takeIf { it.isRegularFile() }?.readText()
            if (sourceProperties != null) {
                val after = migrateProperties(sourceProperties)
                record(props, sourceProperties, after, "Backport gradle.properties coordinates to NeoForge 26.1.2", RULE_PROPERTIES)
            }

            val gradleScripts = Files.list(dir).use { entries ->
                entries
                    .filter { it.isRegularFile() && (it.name.endsWith(".gradle") || it.name.endsWith(".gradle.kts")) }
                    .sorted()
                    .toList()
            }
            for (script in gradleScripts) {
                val before = script.readText()
                val after = migrateBuildScript(before, script, sourceProperties.orEmpty(), refusals)
                record(script, before, after, "Backport Gradle plugin, version and dependency declarations to NeoForge 26.1.2", RULE_BUILD_SCRIPT)
            }

            val versionCatalog = dir.resolve("gradle/libs.versions.toml")
            if (versionCatalog.isRegularFile()) {
                val before = versionCatalog.readText()
                val after = migrateVersionCatalog(before)
                record(versionCatalog, before, after, "Backport gradle/libs.versions.toml coordinates to NeoForge 26.1.2", RULE_BUILD_SCRIPT)
            }

            val wrapperProps = dir.resolve("gradle/wrapper/gradle-wrapper.properties")
            if (wrapperProps.isRegularFile()) {
                val before = wrapperProps.readText()
                val match = GRADLE_VERSION_IN_URL.find(before)
                if (match != null) {
                    val major = match.groupValues[1].toIntOrNull() ?: 0
                    if (major in 1..8) {
                        refusals += RuleRefusal(
                            RULE_WRAPPER_REFUSED,
                            wrapperProps,
                            1,
                            "[UNSUPPORTED_LOADER_API] Gradle ${match.groupValues[1]}.${match.groupValues[2]} is incompatible with NeoForge 26.1.2 (requires Gradle 9.x).",
                        )
                    }
                }
            }

            for (tomlRel in listOf(
                "src/main/resources/META-INF/neoforge.mods.toml",
                "src/main/templates/META-INF/neoforge.mods.toml",
                "resources/META-INF/neoforge.mods.toml",
            )) {
                val toml = dir.resolve(tomlRel)
                if (!toml.isRegularFile()) continue
                val before = toml.readText()
                val after = migrateModsToml(before)
                record(toml, before, after, "Backport literal dependency ranges in neoforge.mods.toml to 26.1.2", RULE_MODS_TOML)
            }
        }

        val hasBlocking = errors.isNotEmpty() || refusals.isNotEmpty()
        if (staging != null) {
            staging.recordPass(name, write, if (hasBlocking) emptyMap() else edits, hasBlocking)
        } else if (write && !hasBlocking) {
            for ((file, content) in edits) {
                file.parent?.let { Files.createDirectories(it) }
                file.writeText(content)
            }
        }
        return PassResult(name, changes, errors = errors, refusals = refusals, registeredRuleIds = registeredRuleIds)
    }

    internal fun migrateProperties(text: String): String {
        val targetMc = context.target.coordinate.minecraft
        val targetNeo = context.target.loaderVersion ?: Neo262To2612Rules.TARGET_NEO_VERSION
        val targetMcRange = context.target.minecraftRange ?: Neo262To2612Rules.TARGET_MC_RANGE
        val targetNeoRange = context.target.loaderRange ?: Neo262To2612Rules.TARGET_NEO_RANGE
        val eol = if (text.contains("\r\n")) "\r\n" else "\n"
        val trailing = text.endsWith("\n")
        val lines = text.split(Regex("\r?\n")).let { if (trailing && it.lastOrNull() == "") it.dropLast(1) else it }
        val updated = lines.mapNotNull { line ->
            val match = PROP_LINE.matchEntire(line) ?: return@mapNotNull line
            val prefix = match.groupValues[1]
            val key = match.groupValues[2]
            val sep = match.groupValues[3]
            val value = match.groupValues[4]
            when (key) {
                "org.gradle.java.home" -> null
                "minecraft_version", "minecraftVersion", "mc_version", "mcVersion" ->
                    if (isExact262Version(value)) "$prefix$key$sep$targetMc" else line
                "minecraft_version_range", "minecraftVersionRange", "mc_version_range", "mcVersionRange",
                "minecraft_dependency", "minecraftDependency" ->
                    if (is262VersionRange(value)) "$prefix$key$sep$targetMcRange" else line
                "neo_version", "neoVersion", "neoforge_version", "neoforgeVersion" ->
                    if (isExact262Version(value) || is262BracketRange(value)) {
                        "$prefix$key$sep$targetNeo"
                    } else line
                "neo_version_range", "neoVersionRange", "neoforge_version_range", "neoforgeVersionRange",
                "neoforge_dependency", "neoforgeDependency", "neo_dependency", "neoDependency" ->
                    if (is262VersionRange(value)) "$prefix$key$sep$targetNeoRange" else line
                else -> line
            }
        }
        return updated.joinToString(eol) + if (trailing) eol else ""
    }

    // Only this paired CoreLib API has been checked for the font-color signature
    // change. Both coordinates must follow the same Minecraft property rewrite.
    internal fun hasPairedCoreLibApi(project: Path): Boolean {
        val script = project.resolve("build.gradle")
        val props = project.resolve("gradle.properties")
        if (!script.isRegularFile() || !props.isRegularFile() || project.resolve("build.gradle.kts").exists() ||
            GradleModLayout.modModule(project) != project
        ) return false
        val properties = props.readLines()
        fun exact(key: String, value: String): Boolean {
            val candidates = properties.filter { it.trimStart().startsWith(key) &&
                it.trimStart().drop(key.length).firstOrNull() in listOf(' ', '\t', '=', ':') }
            return candidates.singleOrNull()?.let { PROP_LINE.matchEntire(it)?.groupValues?.get(4) } == value
        }
        if (!exact("minecraft_version", "26.2") || !exact("corelib_version", "2.1.12")) return false
        val tokens = tokenizeGradleDsl(script.readText(), kotlinDsl = false)
        val stack = ArrayDeque<String?>()
        val coordinate = "de.maxhenkel.corelib:corelib:\${corelib_version}+\${minecraft_version}"
        var api = 0
        for ((i, token) in tokens.withIndex()) {
            when (token.kind) {
                DslTokenKind.LBRACE -> stack.addLast(detectBlockOwner(tokens, i))
                DslTokenKind.RBRACE -> if (stack.isEmpty()) return false else stack.removeLast()
                DslTokenKind.IDENT -> if (token.text in setOf("minecraft_version", "corelib_version") &&
                    tokens.getOrNull(i + 1)?.kind == DslTokenKind.EQ
                ) return false
                DslTokenKind.STRING -> if ("de.maxhenkel.corelib:corelib:" in token.text) {
                    if (stack.size != 1 || stack.first() != "dependencies" || i == 0 ||
                        !isStatementStart(tokens, i - 1) || !isStatementEnd(tokens, i + 1)
                    ) return false
                    val config = tokens[i - 1].text
                    when (token.text) {
                        "\"$coordinate:api\"" -> if (config in setOf("shadow", "compileOnly", "implementation", "api")) api++ else return false
                        "\"$coordinate\"" -> if (config != "runtimeOnly") return false
                        "\"$coordinate:javadoc\"" -> if (config != "compileOnly") return false
                        else -> return false
                    }
                }
                else -> Unit
            }
        }
        return stack.isEmpty() && api == 1
    }

    private fun migrateBuildScript(text: String, script: Path, properties: String, refusals: MutableList<RuleRefusal>): String {
        val kotlinDsl = script.name.endsWith(".kts")
        val targetPlugin = context.target.buildPluginVersion ?: Neo262To2612Rules.TARGET_MODDEV_VERSION
        val targetNeo = context.target.loaderVersion ?: Neo262To2612Rules.TARGET_NEO_VERSION
        val tokens = tokenizeGradleDsl(text, kotlinDsl)
        val replacements = mutableListOf<Triple<Int, Int, String>>()
        val blockStack = ArrayDeque<String?>()
        var parenDepth = 0

        for (i in tokens.indices) {
            val tok = tokens[i]
            when (tok.kind) {
                DslTokenKind.LPAREN -> {
                    parenDepth++
                    continue
                }
                DslTokenKind.RPAREN -> {
                    if (parenDepth > 0) parenDepth--
                    continue
                }
                DslTokenKind.LBRACE -> {
                    val owner = if (parenDepth == 0) detectBlockOwner(tokens, i) else null
                    blockStack.addLast(owner)
                    continue
                }
                DslTokenKind.RBRACE -> {
                    if (blockStack.isNotEmpty()) blockStack.removeLast()
                    continue
                }
                else -> Unit
            }

            if (parenDepth != 0 || !isStatementStart(tokens, i) || tok.kind != DslTokenKind.IDENT) continue

            if (blockStack.size == 1 && blockStack.first() == "dependencies" && tok.text in JEI_CONFIGURATIONS) {
                migrateJeiDependency(tokens, i, kotlinDsl, properties, replacements) { reason ->
                    refusals += RuleRefusal(
                        RULE_JEI_REFUSED, script, text.take(tok.start).count { it == '\n' } + 1,
                        "[AMBIGUOUS_TARGET] Cannot bind 26.2 JEI dependency: $reason",
                    )
                }
                continue
            }

            // 1. ModDevGradle plugin version strictly inside top-level plugins { ... } or pluginManagement { plugins { ... } }
            if (tok.text == "id" && isPluginsBlock(blockStack)) {
                matchModDevPluginVersion(tokens, i, kotlinDsl)?.let { verTok ->
                    val existing = verTok.stringValue
                    if (existing != null && SEMVER_TRIPLE.matches(existing) && isNewerModDev(existing, targetPlugin)) {
                        replacements += Triple(verTok.contentStart, verTok.contentEnd, targetPlugin)
                    }
                }
                continue
            }

            // 2. Direct depth-1 neoForge { version = '26.2.*' } / version.set("26.2.*")
            if (tok.text == "version" && isDirectNeoForgeBlock(blockStack)) {
                matchNeoForgeVersionValue(tokens, i, kotlinDsl)?.let { verTok ->
                    val existing = verTok.stringValue
                    if (existing != null && EXACT_262_NEO_VERSION.matches(existing)) {
                        replacements += Triple(verTok.contentStart, verTok.contentEnd, targetNeo)
                    }
                }
                continue
            }

            // 3. Direct top-level qualified neoForge.version = '26.2.*' / neoForge.version.set("26.2.*")
            if (tok.text == "neoForge" && isTopLevelOrSubprojectsScope(blockStack)) {
                matchQualifiedNeoForgeVersionValue(tokens, i)?.let { verTok ->
                    val existing = verTok.stringValue
                    if (existing != null && EXACT_262_NEO_VERSION.matches(existing)) {
                        replacements += Triple(verTok.contentStart, verTok.contentEnd, targetNeo)
                    }
                }
            }
        }

        if (replacements.isEmpty()) return text
        val sb = StringBuilder(text)
        for ((start, end, value) in replacements.sortedByDescending { it.first }) {
            sb.replace(start, end, value)
        }
        return sb.toString()
    }

    // Bind each declaration separately. A project may also use jei_version in unrelated coordinates.
    private fun migrateJeiDependency(
        tokens: List<DslToken>,
        i: Int,
        kotlinDsl: Boolean,
        properties: String,
        replacements: MutableList<Triple<Int, Int, String>>,
        refuse: (String) -> Unit,
    ) {
        val parens = tokens.getOrNull(i + 1)?.kind == DslTokenKind.LPAREN
        if (kotlinDsl && !parens) return
        val arg = i + if (parens) 2 else 1
        val token = tokens.getOrNull(arg)?.takeIf { it.kind == DslTokenKind.STRING } ?: return
        val raw = token.text
        if (raw.first() != raw.last() || raw.first() !in "\"'") return
        val match = JEI_COORDINATE.matchEntire(raw.drop(1).dropLast(1)) ?: return
        val (mc, module, version) = match.destructured
        if (raw.first() == '\'' && '$' in raw) return // Groovy single quotes do not interpolate.
        fun resolve(value: String): String? {
            if (!value.startsWith("$")) return value
            if (!JEI_PROPERTY.matches(value)) return null
            val key = value.substring(2, value.length - 1)
            if (tokens.indices.any { idx ->
                    tokens[idx].kind == DslTokenKind.IDENT && tokens[idx].text == key &&
                        (tokens.getOrNull(idx + 1)?.kind == DslTokenKind.EQ ||
                            tokens.getOrNull(idx - 1)?.text in setOf("val", "var", "def", "String"))
                }) return null
            return properties.lineSequence().mapNotNull { PROP_LINE.matchEntire(it) }
                .filter { it.groupValues[2] == key }.singleOrNull()?.groupValues?.get(4)
        }
        val sourceMc = resolve(mc) ?: return refuse("missing, duplicate or shadowed $mc")
        if (sourceMc != "26.2") return
        val sourceJei = resolve(version)
        if (sourceJei == null || !JEI_30.matches(sourceJei)) return refuse("unverified JEI 30 version $version")
        val last = if (parens) arg + 1 else arg
        if ((parens && tokens.getOrNull(last)?.kind != DslTokenKind.RPAREN) || !isStatementEnd(tokens, last + 1)) {
            return refuse("additional arguments or dependency configuration")
        }
        val target = "\"mezz.jei:jei-26.1.2-$module:29.53.0.115\""
        if (module == "neoforge" && tokens[i].text in setOf("runtimeOnly", "localRuntime")) {
            // JEI 29.53.0.115 embeds the exact MezzConfig 0.6.10 JAR. Exclude only its duplicate Maven edge.
            val exclude = if (kotlinDsl) {
                """exclude(group = "net.mezzdev.config", module = "mezz_config-26.1.2-neoforge")"""
            } else {
                """exclude(group: "net.mezzdev.config", module: "mezz_config-26.1.2-neoforge")"""
            }
            replacements += Triple(token.start, token.end, if (parens) target else "($target)")
            replacements += Triple(tokens[last].end, tokens[last].end, " { $exclude }")
        } else {
            replacements += Triple(token.start, token.end, target)
        }
    }

    internal fun migrateVersionCatalog(text: String): String {
        val targetMc = context.target.coordinate.minecraft
        val targetNeo = context.target.loaderVersion ?: Neo262To2612Rules.TARGET_NEO_VERSION
        val targetPlugin = context.target.buildPluginVersion ?: Neo262To2612Rules.TARGET_MODDEV_VERSION
        val eol = if (text.contains("\r\n")) "\r\n" else "\n"
        val trailing = text.endsWith("\n")
        val lines = text.split(Regex("\r?\n")).let { if (trailing && it.lastOrNull() == "") it.dropLast(1) else it }
        var currentSection: String? = null
        val updated = lines.map { line ->
            val header = line.substringBefore('#').trim()
            if (header.startsWith("[") && header.endsWith("]") && !header.startsWith("[[")) {
                currentSection = header.substring(1, header.length - 1).trim()
                return@map line
            }
            if (currentSection != null && currentSection != "versions") return@map line
            val m = TOML_VERSION_ENTRY.matchEntire(line) ?: return@map line
            val prefix = m.groupValues[1]
            val key = m.groupValues[2]
            val sep = m.groupValues[3]
            val value = m.groupValues[4]
            val suffix = m.groupValues[5]
            when {
                key in setOf("minecraft", "minecraft_version", "minecraftVersion", "mc") && isExact262Version(value) ->
                    "$prefix$key$sep$targetMc$suffix"
                key in setOf("neoforge", "neo", "neo_version", "neoVersion", "neoforge_version") && isExact262Version(value) ->
                    "$prefix$key$sep$targetNeo$suffix"
                key in setOf("moddev", "moddevgradle", "moddev_version") && SEMVER_TRIPLE.matches(value) && isNewerModDev(value, targetPlugin) ->
                    "$prefix$key$sep$targetPlugin$suffix"
                else -> line
            }
        }
        return updated.joinToString(eol) + if (trailing) eol else ""
    }

    internal fun migrateModsToml(text: String): String {
        val targetMcRange = context.target.minecraftRange ?: Neo262To2612Rules.TARGET_MC_RANGE
        val targetNeoRange = context.target.loaderRange ?: Neo262To2612Rules.TARGET_NEO_RANGE
        val eol = if (text.contains("\r\n")) "\r\n" else "\n"
        val trailing = text.endsWith("\n")
        val lines = text.split(Regex("\r?\n")).let { if (trailing && it.lastOrNull() == "") it.dropLast(1) else it }
        var currentDepModId: String? = null
        val updated = lines.map { line ->
            val trimmed = line.trim()
            val headerCandidate = trimmed.substringBefore('#').trim()
            if (headerCandidate.startsWith("[[") && headerCandidate.endsWith("]]")) {
                currentDepModId = null
            }
            val modIdMatch = TOML_MODID.matchEntire(trimmed)
            if (modIdMatch != null) {
                currentDepModId = modIdMatch.groupValues[1]
            }
            val rangeMatch = TOML_VERSION_RANGE.matchEntire(line)
            if (rangeMatch != null && !rangeMatch.groupValues[2].contains("${'$'}{")) {
                val value = rangeMatch.groupValues[2]
                when (currentDepModId) {
                    "minecraft" -> if (is262VersionRange(value)) {
                        "${rangeMatch.groupValues[1]}$targetMcRange${rangeMatch.groupValues[3]}"
                    } else line
                    "neoforge" -> if (is262VersionRange(value)) {
                        "${rangeMatch.groupValues[1]}$targetNeoRange${rangeMatch.groupValues[3]}"
                    } else line
                    else -> line
                }
            } else line
        }
        return updated.joinToString(eol) + if (trailing) eol else ""
    }

    private fun isExact262Version(value: String): Boolean = EXACT_262_VERSION.matches(value.trim())

    private fun is262BracketRange(value: String): Boolean = RANGE_LOWER_BOUND_262.containsMatchIn(value.trim())

    private fun is262VersionRange(value: String): Boolean {
        val trimmed = value.trim()
        return EXACT_262_VERSION.matches(trimmed) || RANGE_LOWER_BOUND_262.containsMatchIn(trimmed)
    }

    private fun isPluginsBlock(stack: ArrayDeque<String?>): Boolean {
        if (stack.size == 1 && stack[0] == "plugins") return true
        if (stack.size == 2 && stack[0] == "pluginManagement" && stack[1] == "plugins") return true
        return false
    }

    private fun isDirectNeoForgeBlock(stack: ArrayDeque<String?>): Boolean {
        if (stack.size == 1 && stack[0] == "neoForge") return true
        if (stack.size == 2 && stack[0] in SUBPROJECT_BLOCK_OWNERS && stack[1] == "neoForge") return true
        return false
    }

    private fun isTopLevelOrSubprojectsScope(stack: ArrayDeque<String?>): Boolean {
        if (stack.isEmpty()) return true
        if (stack.size == 1 && stack[0] in SUBPROJECT_BLOCK_OWNERS) return true
        return false
    }

    private fun detectBlockOwner(tokens: List<DslToken>, lbraceIdx: Int): String? {
        var j = lbraceIdx - 1
        while (j >= 0 && tokens[j].kind == DslTokenKind.NEWLINE) j--
        if (j < 0 || tokens[j].kind != DslTokenKind.IDENT) return null
        return if (isStatementStart(tokens, j)) tokens[j].text else null
    }

    private fun isStatementStart(tokens: List<DslToken>, idx: Int): Boolean {
        val prev = tokens.getOrNull(idx - 1) ?: return true
        return prev.kind == DslTokenKind.NEWLINE || prev.kind == DslTokenKind.LBRACE || prev.kind == DslTokenKind.SEMI
    }

    private fun isStatementEnd(tokens: List<DslToken>, idx: Int): Boolean {
        val next = tokens.getOrNull(idx) ?: return true
        return next.kind == DslTokenKind.NEWLINE || next.kind == DslTokenKind.SEMI || next.kind == DslTokenKind.RBRACE
    }

    private fun isPluginStatementSuffix(tokens: List<DslToken>, idx: Int): Boolean {
        if (isStatementEnd(tokens, idx)) return true
        val next = tokens.getOrNull(idx) ?: return true
        return (next.kind == DslTokenKind.IDENT && next.text == "apply") || next.kind == DslTokenKind.DOT
    }

    private fun matchModDevPluginVersion(tokens: List<DslToken>, idIdx: Int, kotlinDsl: Boolean): DslToken? {
        var cur = idIdx + 1
        val pluginIdTok: DslToken
        if (tokens.getOrNull(cur)?.kind == DslTokenKind.LPAREN &&
            tokens.getOrNull(cur + 1)?.kind == DslTokenKind.STRING &&
            tokens.getOrNull(cur + 2)?.kind == DslTokenKind.RPAREN
        ) {
            pluginIdTok = tokens[cur + 1]
            cur += 3
        } else if (!kotlinDsl && tokens.getOrNull(cur)?.kind == DslTokenKind.STRING) {
            pluginIdTok = tokens[cur]
            cur += 1
        } else {
            return null
        }

        if (pluginIdTok.stringValue !in MODDEV_PLUGIN_IDS) return null

        // `.version("x.y.z")`
        if (tokens.getOrNull(cur)?.kind == DslTokenKind.DOT &&
            tokens.getOrNull(cur + 1)?.kind == DslTokenKind.IDENT &&
            tokens[cur + 1].text == "version" &&
            tokens.getOrNull(cur + 2)?.kind == DslTokenKind.LPAREN &&
            tokens.getOrNull(cur + 3)?.kind == DslTokenKind.STRING &&
            tokens.getOrNull(cur + 4)?.kind == DslTokenKind.RPAREN &&
            isPluginStatementSuffix(tokens, cur + 5)
        ) {
            return tokens[cur + 3]
        }

        // `version "x.y.z"` or `version("x.y.z")`
        if (tokens.getOrNull(cur)?.kind == DslTokenKind.IDENT && tokens[cur].text == "version") {
            if (tokens.getOrNull(cur + 1)?.kind == DslTokenKind.STRING &&
                isPluginStatementSuffix(tokens, cur + 2)
            ) {
                return tokens[cur + 1]
            }
            if (tokens.getOrNull(cur + 1)?.kind == DslTokenKind.LPAREN &&
                tokens.getOrNull(cur + 2)?.kind == DslTokenKind.STRING &&
                tokens.getOrNull(cur + 3)?.kind == DslTokenKind.RPAREN &&
                isPluginStatementSuffix(tokens, cur + 4)
            ) {
                return tokens[cur + 2]
            }
        }
        return null
    }

    private fun matchNeoForgeVersionValue(tokens: List<DslToken>, verIdx: Int, kotlinDsl: Boolean): DslToken? {
        // `version = '26.2.0.95'` or `version = "26.2.0.95"`
        if (tokens.getOrNull(verIdx + 1)?.kind == DslTokenKind.EQ &&
            tokens.getOrNull(verIdx + 2)?.kind == DslTokenKind.STRING &&
            isStatementEnd(tokens, verIdx + 3)
        ) {
            return tokens[verIdx + 2]
        }
        // `version.set("26.2.0.95")`
        if (tokens.getOrNull(verIdx + 1)?.kind == DslTokenKind.DOT &&
            tokens.getOrNull(verIdx + 2)?.kind == DslTokenKind.IDENT &&
            tokens[verIdx + 2].text == "set" &&
            tokens.getOrNull(verIdx + 3)?.kind == DslTokenKind.LPAREN &&
            tokens.getOrNull(verIdx + 4)?.kind == DslTokenKind.STRING &&
            tokens.getOrNull(verIdx + 5)?.kind == DslTokenKind.RPAREN &&
            isStatementEnd(tokens, verIdx + 6)
        ) {
            return tokens[verIdx + 4]
        }
        // Groovy method call style `version '26.2.0.95'` or `version('26.2.0.95')`
        if (!kotlinDsl) {
            if (tokens.getOrNull(verIdx + 1)?.kind == DslTokenKind.STRING &&
                isStatementEnd(tokens, verIdx + 2)
            ) {
                return tokens[verIdx + 1]
            }
            if (tokens.getOrNull(verIdx + 1)?.kind == DslTokenKind.LPAREN &&
                tokens.getOrNull(verIdx + 2)?.kind == DslTokenKind.STRING &&
                tokens.getOrNull(verIdx + 3)?.kind == DslTokenKind.RPAREN &&
                isStatementEnd(tokens, verIdx + 4)
            ) {
                return tokens[verIdx + 2]
            }
        }
        return null
    }

    private fun matchQualifiedNeoForgeVersionValue(tokens: List<DslToken>, nfIdx: Int): DslToken? {
        if (tokens.getOrNull(nfIdx + 1)?.kind != DslTokenKind.DOT ||
            tokens.getOrNull(nfIdx + 2)?.kind != DslTokenKind.IDENT ||
            tokens[nfIdx + 2].text != "version"
        ) {
            return null
        }
        if (tokens.getOrNull(nfIdx + 3)?.kind == DslTokenKind.EQ &&
            tokens.getOrNull(nfIdx + 4)?.kind == DslTokenKind.STRING &&
            isStatementEnd(tokens, nfIdx + 5)
        ) {
            return tokens[nfIdx + 4]
        }
        if (tokens.getOrNull(nfIdx + 3)?.kind == DslTokenKind.DOT &&
            tokens.getOrNull(nfIdx + 4)?.kind == DslTokenKind.IDENT &&
            tokens[nfIdx + 4].text == "set" &&
            tokens.getOrNull(nfIdx + 5)?.kind == DslTokenKind.LPAREN &&
            tokens.getOrNull(nfIdx + 6)?.kind == DslTokenKind.STRING &&
            tokens.getOrNull(nfIdx + 7)?.kind == DslTokenKind.RPAREN &&
            isStatementEnd(tokens, nfIdx + 8)
        ) {
            return tokens[nfIdx + 6]
        }
        return null
    }

    private fun tokenizeGradleDsl(text: String, kotlinDsl: Boolean): List<DslToken> {
        val out = mutableListOf<DslToken>()
        val n = text.length
        var i = 0
        while (i < n) {
            val c = text[i]
            when {
                c == ' ' || c == '\t' || c == '\r' || c == '\u000C' -> i++
                c == '\n' -> {
                    out += DslToken(DslTokenKind.NEWLINE, i, i + 1, "\n")
                    i++
                }
                c == '/' && i + 1 < n && text[i + 1] == '/' -> {
                    i += 2
                    while (i < n && text[i] != '\n') i++
                }
                c == '/' && i + 1 < n && text[i + 1] == '*' -> {
                    i += 2
                    var depth = 1
                    while (i < n && depth > 0) {
                        if (kotlinDsl && text[i] == '/' && i + 1 < n && text[i + 1] == '*') {
                            depth++
                            i += 2
                        } else if (text[i] == '*' && i + 1 < n && text[i + 1] == '/') {
                            depth--
                            i += 2
                        } else {
                            i++
                        }
                    }
                }
                c == '"' && i + 2 < n && text[i + 1] == '"' && text[i + 2] == '"' -> {
                    val start = i
                    i += 3
                    val contentStart = i
                    var hasEscapeOrInterp = false
                    var closed = false
                    while (i < n) {
                        if (!kotlinDsl && text[i] == '\\' && i + 1 < n) {
                            hasEscapeOrInterp = true
                            i += 2
                            continue
                        }
                        if (text[i] == '$') {
                            hasEscapeOrInterp = true
                            if (i + 1 < n && text[i + 1] == '{') {
                                i = skipInterpolationBlock(text, i + 2, kotlinDsl)
                                continue
                            }
                        }
                        if (text[i] == '"' && i + 2 < n && text[i + 1] == '"' && text[i + 2] == '"') {
                            val contentEnd = i
                            i += 3
                            closed = true
                            val raw = if (!hasEscapeOrInterp) text.substring(contentStart, contentEnd) else null
                            out += DslToken(DslTokenKind.STRING, start, i, text.substring(start, i), raw, contentStart, contentEnd)
                            break
                        }
                        i++
                    }
                    if (!closed) {
                        out += DslToken(DslTokenKind.STRING, start, i, text.substring(start, i), null, contentStart, i)
                    }
                }
                !kotlinDsl && c == '\'' && i + 2 < n && text[i + 1] == '\'' && text[i + 2] == '\'' -> {
                    val start = i
                    i += 3
                    val contentStart = i
                    var hasEscape = false
                    var closed = false
                    while (i < n) {
                        if (text[i] == '\\' && i + 1 < n) {
                            hasEscape = true
                            i += 2
                            continue
                        }
                        if (text[i] == '\'' && i + 2 < n && text[i + 1] == '\'' && text[i + 2] == '\'') {
                            val contentEnd = i
                            i += 3
                            closed = true
                            val raw = if (!hasEscape) text.substring(contentStart, contentEnd) else null
                            out += DslToken(DslTokenKind.STRING, start, i, text.substring(start, i), raw, contentStart, contentEnd)
                            break
                        }
                        i++
                    }
                    if (!closed) {
                        out += DslToken(DslTokenKind.STRING, start, i, text.substring(start, i), null, contentStart, i)
                    }
                }
                c == '"' -> {
                    val start = i
                    i++
                    val contentStart = i
                    var hasEscapeOrInterp = false
                    var closed = false
                    while (i < n && text[i] != '\n') {
                        if (text[i] == '\\' && i + 1 < n) {
                            hasEscapeOrInterp = true
                            i += 2
                            continue
                        }
                        if (text[i] == '$') {
                            hasEscapeOrInterp = true
                            if (i + 1 < n && text[i + 1] == '{') {
                                i = skipInterpolationBlock(text, i + 2, kotlinDsl)
                                continue
                            }
                        }
                        if (text[i] == '"') {
                            val contentEnd = i
                            i++
                            closed = true
                            val raw = if (!hasEscapeOrInterp) text.substring(contentStart, contentEnd) else null
                            out += DslToken(DslTokenKind.STRING, start, i, text.substring(start, i), raw, contentStart, contentEnd)
                            break
                        }
                        i++
                    }
                    if (!closed) {
                        out += DslToken(DslTokenKind.STRING, start, i, text.substring(start, i), null, contentStart, i)
                    }
                }
                c == '\'' -> {
                    val start = i
                    i++
                    val contentStart = i
                    var hasEscape = false
                    var closed = false
                    while (i < n && text[i] != '\n') {
                        if (text[i] == '\\' && i + 1 < n) {
                            hasEscape = true
                            i += 2
                            continue
                        }
                        if (text[i] == '\'') {
                            val contentEnd = i
                            i++
                            closed = true
                            val raw = if (!kotlinDsl && !hasEscape) text.substring(contentStart, contentEnd) else null
                            out += DslToken(DslTokenKind.STRING, start, i, text.substring(start, i), raw, contentStart, contentEnd)
                            break
                        }
                        i++
                    }
                    if (!closed) {
                        out += DslToken(DslTokenKind.STRING, start, i, text.substring(start, i), null, contentStart, i)
                    }
                }
                c == '=' && i + 1 < n && text[i + 1] == '=' -> {
                    out += DslToken(DslTokenKind.EQEQ, i, i + 2, "==")
                    i += 2
                }
                (c == '!' || c == '<' || c == '>' || c == '+' || c == '-' || c == '*' || c == '/' || c == '%') &&
                    i + 1 < n && text[i + 1] == '=' -> {
                    out += DslToken(DslTokenKind.OTHER, i, i + 2, text.substring(i, i + 2))
                    i += 2
                }
                c == '{' -> {
                    out += DslToken(DslTokenKind.LBRACE, i, i + 1, "{")
                    i++
                }
                c == '}' -> {
                    out += DslToken(DslTokenKind.RBRACE, i, i + 1, "}")
                    i++
                }
                c == '(' -> {
                    out += DslToken(DslTokenKind.LPAREN, i, i + 1, "(")
                    i++
                }
                c == ')' -> {
                    out += DslToken(DslTokenKind.RPAREN, i, i + 1, ")")
                    i++
                }
                c == '.' -> {
                    out += DslToken(DslTokenKind.DOT, i, i + 1, ".")
                    i++
                }
                c == '=' -> {
                    out += DslToken(DslTokenKind.EQ, i, i + 1, "=")
                    i++
                }
                c == ';' -> {
                    out += DslToken(DslTokenKind.SEMI, i, i + 1, ";")
                    i++
                }
                c == ',' -> {
                    out += DslToken(DslTokenKind.COMMA, i, i + 1, ",")
                    i++
                }
                c.isLetter() || c == '_' -> {
                    val start = i
                    i++
                    while (i < n && (text[i].isLetterOrDigit() || text[i] == '_')) i++
                    out += DslToken(DslTokenKind.IDENT, start, i, text.substring(start, i))
                }
                else -> {
                    out += DslToken(DslTokenKind.OTHER, i, i + 1, c.toString())
                    i++
                }
            }
        }
        return out
    }

    private fun skipInterpolationBlock(text: String, startIdx: Int, kotlinDsl: Boolean): Int {
        val n = text.length
        var i = startIdx
        var depth = 1
        while (i < n && depth > 0) {
            val c = text[i]
            when {
                c == '/' && i + 1 < n && text[i + 1] == '/' -> {
                    i += 2
                    while (i < n && text[i] != '\n') i++
                }
                c == '/' && i + 1 < n && text[i + 1] == '*' -> {
                    i += 2
                    while (i < n && !(text[i] == '*' && i + 1 < n && text[i + 1] == '/')) i++
                    if (i + 1 < n) i += 2
                }
                c == '"' -> {
                    i++
                    while (i < n && text[i] != '\n') {
                        if (text[i] == '\\' && i + 1 < n) {
                            i += 2
                            continue
                        }
                        if (text[i] == '"') {
                            i++
                            break
                        }
                        i++
                    }
                }
                !kotlinDsl && c == '\'' -> {
                    i++
                    while (i < n && text[i] != '\n') {
                        if (text[i] == '\\' && i + 1 < n) {
                            i += 2
                            continue
                        }
                        if (text[i] == '\'') {
                            i++
                            break
                        }
                        i++
                    }
                }
                c == '{' -> {
                    depth++
                    i++
                }
                c == '}' -> {
                    depth--
                    i++
                }
                else -> i++
            }
        }
        return i
    }

    private enum class DslTokenKind {
        IDENT,
        STRING,
        LBRACE,
        RBRACE,
        LPAREN,
        RPAREN,
        DOT,
        EQ,
        EQEQ,
        SEMI,
        COMMA,
        NEWLINE,
        OTHER,
    }

    private data class DslToken(
        val kind: DslTokenKind,
        val start: Int,
        val end: Int,
        val text: String,
        val stringValue: String? = null,
        val contentStart: Int = -1,
        val contentEnd: Int = -1,
    )

    private fun isNewerModDev(current: String, target: String): Boolean {
        val c = current.split('.').map { it.toIntOrNull() ?: return false }
        val t = target.split('.').map { it.toIntOrNull() ?: return false }
        for (i in 0 until maxOf(c.size, t.size)) {
            val cv = c.getOrElse(i) { 0 }
            val tv = t.getOrElse(i) { 0 }
            if (cv != tv) return cv > tv
        }
        return false
    }

    companion object {
        const val RULE_PROPERTIES = "neoforge-26.2-to-neoforge-26.1.2.build.gradle-properties"
        const val RULE_BUILD_SCRIPT = "neoforge-26.2-to-neoforge-26.1.2.build.build-script"
        const val RULE_MODS_TOML = "neoforge-26.2-to-neoforge-26.1.2.build.mods-toml"
        const val RULE_WRAPPER_REFUSED = "neoforge-26.2-to-neoforge-26.1.2.refuse.gradle-wrapper-unsupported"
        const val RULE_JEI_REFUSED = "neoforge-26.2-to-neoforge-26.1.2.refuse.jei-dependency"

        private val JEI_CONFIGURATIONS = setOf("compileOnly", "localRuntime", "runtimeOnly", "implementation", "api")
        private val JEI_COORDINATE = Regex(
            """mezz\.jei:jei-(26\.2|\$\{(?:mc_version|minecraft_version|jei_minecraft)\})-(common-api|neoforge-api|neoforge):(.+)""",
        )
        private val JEI_30 = Regex("""30\.\d+\.\d+\.\d+""")
        private val JEI_PROPERTY = Regex("""\$\{[A-Za-z_][A-Za-z_0-9]*\}""")

        private val MODDEV_PLUGIN_IDS = setOf(
            "net.neoforged.moddev",
            "net.neoforged.moddev.repositories",
        )
        private val SUBPROJECT_BLOCK_OWNERS = setOf("allprojects", "subprojects")

        private val PROP_LINE = Regex("""^(\s*)([A-Za-z0-9_.]+)(\s*=\s*)(.*?)\s*$""")
        private val EXACT_262_VERSION = Regex("""^26\.2(?:\.[0-9]+)*(?:-[A-Za-z0-9._-]+)?$""")
        private val EXACT_262_NEO_VERSION = Regex("""^26\.2\.[0-9]+(?:\.[0-9]+)?(?:-[A-Za-z0-9._-]+)?$""")
        private val RANGE_LOWER_BOUND_262 = Regex("""^[\[(]\s*26\.2(?![0-9])""")
        private val SEMVER_TRIPLE = Regex("""^[0-9]+\.[0-9]+\.[0-9]+$""")
        private val GRADLE_VERSION_IN_URL = Regex("""gradle-([0-9]+)\.([0-9]+)(?:\.[0-9]+)?-(?:bin|all)\.zip""")
        private val TOML_MODID = Regex("""^modId\s*=\s*["']([a-zA-Z0-9_.-]+)["'](?:\s*#.*)?$""")
        private val TOML_VERSION_RANGE = Regex("""^(\s*versionRange\s*=\s*["'])([^"']*)(["'].*)$""")
        private val TOML_VERSION_ENTRY = Regex("""^(\s*)([A-Za-z0-9_.-]+)(\s*=\s*["'])([^"']+)(["'].*)$""")
    }
}
