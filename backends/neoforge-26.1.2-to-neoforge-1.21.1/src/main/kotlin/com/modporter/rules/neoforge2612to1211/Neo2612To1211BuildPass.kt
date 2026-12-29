package com.modporter.rules.neoforge2612to1211

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.GradleDslBlock
import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslDocument
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslToken
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.SourceMask
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.isSymbolicLink
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Downgrades NeoForge 26.1.2 Gradle/ModDevGradle/Java 25 bootstrap pins to NeoForge 1.21.1 (Java 21, Gradle 8.14.4). */
internal class Neo2612To1211BuildPass(
    private val context: MigrationContext,
    private val portCatalog: PortCandidateCatalog,
    private val staging: NeoBackportStagingBuffer? = null
) : Pass {
    override val name = "Backport NeoForge build bootstrap to 1.21.1"
    override val registeredRuleIds = setOf(
        "backport-neoforge-build-pins"
    )
    override val order = 1
    override val migratesBuildRoot = true

    private val plugin = Regex("""(?m)^[ \t]*id[ \t]*\(?(?:[ \t]*)(['"])net\.neoforged\.moddev(?:\.repositories)?\1[ \t]*\)?[ \t]+version[ \t]+(['"])(2\.0\.1(?:[23]\d|4\d|5\d))\2""")
    private val pluginKotlin = Regex("""(?m)^[ \t]*id[ \t]*\([ \t]*"net\.neoforged\.moddev(?:\.repositories)?"[ \t]*\)[ \t]+version[ \t]+\(?[ \t]*"(2\.0\.1(?:[23]\d|4\d|5\d))"[ \t]*\)?""")
    private val unversionedModdev = Regex("""(?m)^[ \t]*id[ \t]*\(?(?:[ \t]*)(['"])net\.neoforged\.moddev\1[ \t]*\)?[ \t]*(?://.*)?$""")
    private val java25 = Regex("""(?m)^[ \t]*(?:(?:java\.)?toolchain\.)?languageVersion(?:[ \t]*=[ \t]*|\.set\([ \t]*)JavaLanguageVersion\.of\([ \t]*25[ \t]*\)\)?""")
    private val javaCompat25 = Regex("""(?m)^[ \t]*(?:sourceCompatibility|targetCompatibility)[ \t]*=[ \t]*JavaVersion\.VERSION_25""")
    private val javaRelease25 = Regex("""(?m)^[ \t]*(?:options\.release(?:\.set)?|release\.set)\(?[ \t]*25[ \t]*\)?""")
    private val buildNames = setOf("build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts")
    private val curseId = "net.darkhax.curseforgegradle"
    private val cursePin = Regex("""(?m)^[ \t]*id[ \t]+(['"])net\.darkhax\.curseforgegradle\1[ \t]+version[ \t]+(['"])(1\.2\.30|1\.3\.33)\2[ \t]*\r?$""")
    private val javaTag = Regex("""(?m)^[ \t]*\w+\.addJavaVersion\((['"])Java 25\1\)[ \t]*\r?$""")
    private val excludes = setOf(".git", ".gradle", "build", "run", "out", "runs")
    private val wrapper921Sha = "72f44c9f8ebcb1af43838f45ee5c4aa9c5444898b3468ab3f4af7b6076c5bc3f"
    private val wrapper8144Sha = "f1771298a70f6db5a29daf62378c4e18a17fc33c9ba6b14362e0cdf40610380d"

    override fun analyze(projectDir: Path): PassResult = run(projectDir, apply = false).report(projectDir)
    override fun apply(projectDir: Path): PassResult = run(projectDir, apply = true).report(projectDir, staging)

    private fun run(project: Path, apply: Boolean): PassResult {
        val propsFile = project.resolve("gradle.properties")
        val hasBuild = Files.isRegularFile(project.resolve("build.gradle")) || Files.isRegularFile(project.resolve("build.gradle.kts"))
        if (!hasBuild) {
            // Only source-only fixtures may omit version bindings, including in multi-project builds.
            val hasScripts = Files.walk(project).use { paths ->
                paths.anyMatch { it.fileName.toString() in buildNames &&
                    project.relativize(it.parent).none { part -> part.toString() in excludes } }
            }
            if (hasScripts) return PassResult(name, emptyList(), errors = listOf("Cannot prove a root ModDevGradle loader binding"))
            if (Files.notExists(propsFile, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        }
        val edits = mutableMapOf<Path, Pair<String, String>>()
        val errors = mutableListOf<String>()

        fun edit(file: Path, transform: (String) -> String) {
            require(file.isRegularFile() && !file.isSymbolicLink()) { "Missing or linked required file: ${project.relativize(file)}" }
            val before = file.readText()
            val after = transform(before)
            if (before != after) edits[file] = before to after
        }

        fun replaceExactPin(text: String, keys: List<String>, old: String, new: String): String {
            val regex = Regex("""(?m)^([ \t]*(?:${keys.joinToString("|")})[ \t]*=[ \t]*)([^\r\n]*)(?=\r?$)""")
            val matches = regex.findAll(text).toList()
            require(matches.size == 1 && matches.single().groupValues[2].trimEnd() == old) {
                "Expected one unambiguous literal ${keys.joinToString("/")}=$old"
            }
            return regex.replace(text) { m ->
                m.groupValues[1] + new + m.groupValues[2].takeLastWhile { it == ' ' || it == '\t' }
            }
        }

        lateinit var gameKey: String
        lateinit var loaderKey: String
        lateinit var sourceLoader: String
        lateinit var isProjectProperty: (String) -> Boolean
        var propertyPlugin = false
        var sqlJetVersion: String? = null
        try {
            val loaderVersion = requireNotNull(context.target.loaderVersion?.takeIf { it.isNotBlank() }) {
                "Target NeoForge profile requires an explicit loaderVersion"
            }
            require(propsFile.isRegularFile() && !propsFile.isSymbolicLink()) {
                "A build requires gradle.properties with Minecraft and NeoForge version bindings"
            }
            edit(propsFile) { before ->
                fun uniqueProperty(text: String, aliases: List<String>): String? {
                    val props = object : java.util.Properties() {
                        override fun put(key: Any, value: Any): Any? {
                            require(key !in aliases || aliases.none { containsKey(it) }) {
                                "Duplicate property: $key"
                            }
                            return super.put(key, value)
                        }
                    }
                    props.load(text.reader())
                    return aliases.firstNotNullOfOrNull { props.getProperty(it) }?.trimEnd(' ', '\t')
                }
                isProjectProperty = { key -> !uniqueProperty(before, listOf(key)).isNullOrBlank() }
                val mcKeys = listOf("minecraft_version", "minecraftVersion", "mc_version")
                val neoKeys = listOf("neo_forge_version", "neoforge_version", "neo_version", "neoForgeVersion")
                val sourceGame = context.source.coordinate.minecraft
                require(uniqueProperty(before, mcKeys) == sourceGame) { "Ambiguous Minecraft source binding" }
                sourceLoader = requireNotNull(uniqueProperty(before, neoKeys)) { "Missing NeoForge binding" }
                require(Regex("""${Regex.escape(sourceGame)}\.\d+(?:-[A-Za-z0-9._-]+)?""").matches(sourceLoader)) {
                    "Expected one unambiguous NeoForge $sourceGame version property"
                }
                val withMc = replaceExactPin(before, mcKeys, sourceGame, context.target.coordinate.minecraft)
                val withNeo = replaceExactPin(withMc, neoKeys, sourceLoader, loaderVersion)
                gameKey = mcKeys.single { uniqueProperty(before, listOf(it)) != null }
                loaderKey = neoKeys.single { uniqueProperty(before, listOf(it)) != null }
                // Update optional range pins only when exact canonical literals match.
                var next = withNeo
                // A bounded source loader interval cannot become an open-ended
                // minimum. Bind only the release tested by this target profile.
                val loaderKeys = listOf("neo_version_range", "neoforge_version_range")
                if (project.resolve("build.gradle").isRegularFile() &&
                    "org.tmatesoft.sqljet" in SourceMask.mask(project.resolve("build.gradle").readText(), literals = false)) {
                    sqlJetVersion = uniqueProperty(next, listOf("sqljet_version"))
                }
                val bounded = uniqueProperty(next, loaderKeys)
                if (bounded != null && bounded.startsWith("[26") && ',' in bounded && !bounded.endsWith(",)")) {
                    require(bounded == "[26.1,26.2)") { "Unverified bounded NeoForge range" }
                    val tested = "[$loaderVersion]"
                    next = replaceExactPin(next, loaderKeys, bounded, tested)
                    require(uniqueProperty(next, loaderKeys) == tested) { "Ambiguous NeoForge range" }
                }
                // Dispatch on the decoded key/value, including escaped keys and
                // whitespace separators. Only edit a single physical literal.
                val gameKeys = listOf("minecraft_version_range")
                val gameRange = uniqueProperty(next, gameKeys)
                if (gameRange != null) {
                    val target = when {
                        gameRange == "[26.1.2,27)" || gameRange == "[26.1,26.1.2]" ->
                            "[${context.target.coordinate.minecraft}]"
                        gameRange == context.source.coordinate.minecraft -> context.target.coordinate.minecraft
                        Regex("""\[26\.1(?:\.[12])?(?:,26\.2[)\]]|,?\)|\])""").matches(gameRange) ->
                            "[1.21.1,1.22)"
                        else -> throw IllegalArgumentException("Unverified Minecraft version range: $gameRange")
                    }
                    val literal = Regex("""(?m)^[^\r\n]*[:= \t\f](${Regex.escape(gameRange)})[ \t]*(?=\r?$)""")
                    val match = literal.findAll(next).singleOrNull { uniqueProperty(it.value, gameKeys) == gameRange }
                    require(match != null) { "Expected one literal Minecraft version range" }
                    next = next.replaceRange(match.groups[1]!!.range, target)
                    require(uniqueProperty(next, gameKeys) == target) { "Ambiguous Minecraft version range" }
                }
                val neoRange = Regex("""(?m)^([ \t]*(?:neo_version_range|neoforge_version_range)[ \t]*=[ \t]*)\[26(?:\.1(?:\.\d+(?:\.\d+)?)?)?(?:-[A-Za-z0-9._-]+)?,\)([ \t]*)(?=\r?$)""")
                if (neoRange.containsMatchIn(next)) {
                    next = neoRange.replace(next) { "${it.groupValues[1]}[21.1,)${it.groupValues[2]}" }
                }
                val loaderRange = Regex("""(?m)^([ \t]*loader_version_range[ \t]*=[ \t]*)\[(?:2|4|10|11)(?:\.\d+)*,\)([ \t]*)(?=\r?$)""")
                if (loaderRange.containsMatchIn(next)) {
                    next = loaderRange.replace(next) { "${it.groupValues[1]}[1,)${it.groupValues[2]}" }
                }
                val javaProp = Regex("""(?m)^([ \t]*(?:java_version|javaVersion)[ \t]*=[ \t]*)25([ \t]*)(?=\r?$)""")
                if (javaProp.containsMatchIn(next)) {
                    next = javaProp.replace(next) { "${it.groupValues[1]}21${it.groupValues[2]}" }
                }
                val groovy = project.resolve("build.gradle")
                if (groovy.isRegularFile() && !groovy.isSymbolicLink()) {
                    val build = groovy.readText()
                    val syntax = SourceMask.mask(build)
                    val pluginKey = "moddev_version"
                    val declaration = Regex("""(?m)^[ \t]*id[ \t]+(['"])net\.neoforged\.moddev\1[ \t]+version[ \t]+"[$][{]moddev_version[}]"[ \t]*\r?$""")
                    val pins = declaration.findAll(SourceMask.appliedBuildCode(build)).toList()
                    if (pins.isNotEmpty()) {
                        val block = Regex("""^\s*plugins\s*\{[^{}]*}""").find(syntax)
                        val pin = pins.singleOrNull()
                        require(pin != null && block != null && pin.range.first in block.range &&
                            Regex("""id\s+version""").matches(syntax.substring(pin.range).trim()) &&
                            !Files.exists(project.resolve("build.gradle.kts"))) { "Unproved ModDevGradle plugin block" }
                        val keys = listOf(pluginKey)
                        val version = uniqueProperty(before, keys)
                        require(version != null && Regex("""2\.0\.1[2-5]\d""").matches(version)) {
                            "Unverified ModDevGradle property version"
                        }
                        val target = if (version.substringAfterLast('.').toInt() > 140) "2.0.140" else version
                        next = replaceExactPin(next, keys, version, target)
                        require(uniqueProperty(next, keys) == target) { "Unbound ModDevGradle version" }
                        propertyPlugin = true
                    }
                    val property = "mod_java_version"
                    val toolchain = Regex("""(?m)^[ \t]*java\.toolchain\.languageVersion[ \t]*=[ \t]*JavaLanguageVersion\.of\([ \t]*mod_java_version[ \t]+as[ \t]+int[ \t]*\)[ \t]*\r?$""")
                    if (toolchain.containsMatchIn(syntax)) {
                        val keys = listOf(property, "java_version", "javaVersion")
                        require(Regex("""\bmod_java_version\b""").findAll(syntax).count() == 1 &&
                            Regex("""\blanguageVersion\b""").findAll(syntax).count() == 1 &&
                            !Files.exists(project.resolve("build.gradle.kts")) &&
                            uniqueProperty(before, keys) == "25") { "Ambiguous Java toolchain property" }
                        next = replaceExactPin(next, listOf(property), "25", "21")
                        require(uniqueProperty(next, keys) == "21") { "Unbound Java toolchain property" }
                    }
                }
                require(uniqueProperty(next, mcKeys) == context.target.coordinate.minecraft &&
                    uniqueProperty(next, neoKeys) == loaderVersion) { "Unbound effective target versions" }
                next
            }

            val wrapperProps = project.resolve("gradle/wrapper/gradle-wrapper.properties")
            if (wrapperProps.isRegularFile()) {
                edit(wrapperProps) { before ->
                    val url = Regex("""(?m)^(distributionUrl[ \t]*=[ \t]*https\\?:/{2}services\.gradle\.org/distributions/gradle-)9\.\d+(?:\.\d+)?(-bin\.zip[ \t]*)(?=\r?$)""")
                    val urlMatch = url.findAll(before).singleOrNull()
                        ?: throw IllegalArgumentException("Gradle 9.x official binary wrapper pin missing or ambiguous")
                    if ("9.2.1" in urlMatch.value && Regex("(?m)^[ \\t]*distributionSha256Sum[ \\t]*=").containsMatchIn(before)) {
                        NeoBackportGradleWrapper.rewrite(
                            before,
                            NeoBackportGradleWrapper.Pin("9.2.1", wrapper921Sha),
                            NeoBackportGradleWrapper.Pin("8.14.4", wrapper8144Sha)
                        )
                    } else {
                        val migrated = url.replace(before) { "${it.groupValues[1]}8.14.4${it.groupValues[2]}" }
                        val k = "distributionSha256Sum"
                        val nl = if ("\r\n" in migrated) "\r\n" else "\n"
                        if (Regex("(?m)^[ \\t]*$k[ \\t]*=").containsMatchIn(before)) {
                            val sumRegex = Regex("""(?m)^([ \t]*$k[ \t]*=[ \t]*)([0-9a-f]{64})([ \t]*)(?=\r?$)""")
                            require(sumRegex.findAll(migrated).count() == 1) { "Ambiguous distributionSha256Sum" }
                            sumRegex.replace(migrated) { "${it.groupValues[1]}$wrapper8144Sha${it.groupValues[3]}" }
                        } else {
                            migrated.trimEnd('\r', '\n') + nl + "$k=$wrapper8144Sha" + nl
                        }
                    }
                }
            }

            var pluginPins = if (propertyPlugin) 1 else 0
            var settingsRepoPluginPins = 0
            var unversionedBuildModdev = false
            val jspecifyPlan = NeoBackportJSpecify.detect(project)
            if (hasBuild) {
                val rootBuild = project.resolve("build.gradle")
                require(!(rootBuild.isRegularFile() && project.resolve("build.gradle.kts").isRegularFile())) {
                    "Ambiguous root build scripts"
                }
                val curseCandidate = rootBuild.isRegularFile() && SourceMask.mask(rootBuild.readText(), literals = false)
                    .let { Regex("""(?m)^\s*id\s*\(?\s*['"]${Regex.escape(curseId)}['"][^\r\n]*['"](?:1\.2\.30|1\.3\.33)['"]""").containsMatchIn(it) }
                Files.walk(project).use { paths ->
                    paths.filter {
                        it.fileName.toString() in buildNames &&
                            it.isRegularFile() &&
                            project.relativize(it.parent).none { rel -> rel.toString() in excludes }
                    }.sorted().forEach { script ->
                        edit(script) { original ->
                            val code = SourceMask.mask(original, literals = false)
                            val syntax = SourceMask.mask(original)
                            fun Regex.syntaxMatches() = findAll(code).filter { r ->
                                val offset = r.range.first + r.value.indexOfFirst { !it.isWhitespace() }
                                offset >= 0 && offset < syntax.length && !syntax[offset].isWhitespace()
                            }.toList()

                            val isSettings = script.fileName.toString().startsWith("settings.gradle")
                            val doc = bindingDocument(original, GradleDslDialect.fromFileName(script.fileName.toString()))
                            val rootScript = !isSettings && script.parent == project
                            val projectVersions = doc.topLevelStatements.filter {
                                it.isProjectVersion(doc.dialect, isProjectProperty)
                            }.mapTo(mutableSetOf()) { it.startOffset }
                            require(!hasVersionWrite(doc, setOf(loaderKey, gameKey), rootScript, projectVersions)) {
                                "Shadowed NeoForge version binding"
                            }
                            val loaderEdits = if (rootScript) {
                                verifyLoaderBinding(original, doc, loaderKey, sourceLoader, loaderVersion)
                            } else {
                                require(doc.bindingNames().none { it.second == "neoForge" }) {
                                    "Additional NeoForge configuration in ${project.relativize(script)}"
                                }
                                emptyList()
                            }
                            if (propertyPlugin) {
                                val expected = if (script == project.resolve("build.gradle")) 1 else 0
                                require(Regex("""\bmoddev_version\b""").findAll(code).count() == expected &&
                                    Regex("""net\.neoforged\.moddev\b""").findAll(code).count() == expected) {
                                    "Conflicting ModDevGradle property or plugin declaration"
                                }
                            }
                            if (!isSettings && unversionedModdev.syntaxMatches().isNotEmpty()) {
                                unversionedBuildModdev = true
                            }
                            val pluginMatches = (plugin.syntaxMatches() + pluginKotlin.syntaxMatches()).distinctBy { it.range }
                            if (isSettings) {
                                settingsRepoPluginPins += pluginMatches.count { "net.neoforged.moddev.repositories" in it.value }
                                pluginPins += pluginMatches.count { "net.neoforged.moddev.repositories" !in it.value }
                            } else {
                                pluginPins += pluginMatches.size
                            }
                            val replacements = buildList<Pair<IntRange, Pair<String, String>>> {
                                if (curseCandidate) {
                                    val root = script == rootBuild
                                    val pins = cursePin.syntaxMatches()
                                    val ids = Regex("""\bnet\.darkhax\.curseforgegradle\b(?!\.)""").findAll(code).count()
                                    require(ids == (if (root) 1 else 0) && pins.size == ids) {
                                        "Ambiguous CurseForgeGradle plugin pin"
                                    }
                                    if (root) {
                                        require(!Files.exists(project.resolve("build.gradle.kts")) &&
                                            java25.syntaxMatches().size == 1) { "Unproved CurseForgeGradle toolchain" }
                                        addAll(curseForgeEdits(syntax, pins.single(), javaTag.syntaxMatches()))
                                    }
                                }
                                pluginMatches.forEach { m ->
                                    val foundVer = m.groups.lastOrNull { it != null }?.value
                                        ?: Regex("""2\.0\.1(?:[23]\d|4\d|5\d)""").find(m.value)!!.value
                                    val patch = foundVer.substringAfterLast('.').toIntOrNull() ?: 0
                                    if (patch > 140) {
                                        add(m.range to (foundVer to "2.0.140"))
                                    }
                                }
                                java25.syntaxMatches().forEach { add(it.range to ("25" to "21")) }
                                javaCompat25.syntaxMatches().forEach { add(it.range to ("VERSION_25" to "VERSION_21")) }
                                javaRelease25.syntaxMatches().forEach { add(it.range to ("25" to "21")) }
                                addAll(loaderEdits)
                            }
                            var updated = StringBuilder(original).also { out ->
                                for ((range, pair) in replacements.sortedByDescending { it.first.first }) {
                                    val span = original.substring(range.first, range.last + 1)
                                    val inside = code.substring(range.first, range.last + 1).lastIndexOf(pair.first)
                                    require(inside >= 0 && span.startsWith(pair.first, inside)) {
                                        "Gradle token source positions drifted in ${project.relativize(script)}"
                                    }
                                    val start = range.first + inside
                                    out.replace(start, start + pair.first.length, pair.second)
                                }
                            }.toString()
                            if (jspecifyPlan.used && script == project.resolve("build.gradle")) {
                                updated = NeoBackportJSpecify.addDependency(updated)
                            }
                            if (script == rootBuild) updated = bindEmbeddedLibraries(updated, sqlJetVersion)
                            updated
                        }
                    }
                }
                val effectivePins = pluginPins + if (settingsRepoPluginPins == 1 && unversionedBuildModdev) 1 else 0
                if (effectivePins == 0) {
                    errors += "Expected one exact ModDevGradle 2.0.120-2.0.159 plugin declaration; found 0"
                } else if (effectivePins > 1) {
                    errors += "Expected one exact ModDevGradle 2.0.120-2.0.159 plugin declaration; found $effectivePins"
                }
            }
            if (jspecifyPlan.pendingReason != null) {
                errors += "JSpecify: ${jspecifyPlan.pendingReason}"
            }
            if (apply && errors.isEmpty() && jspecifyPlan.used) {
                NeoBackportJSpecify.stage(project, staging)
            }
        } catch (err: IllegalArgumentException) {
            errors += err.message ?: "Cannot prove NeoForge source build pins"
        }

        if (apply && errors.isEmpty()) {
            if (staging != null) {
                edits.forEach { (file, pair) -> staging.stageTextWrite(file, pair.first, pair.second) }
            } else {
                edits.forEach { (file, pair) -> file.writeText(pair.second) }
            }
        }
        return PassResult(
            name,
            edits.keys.map { file ->
                Change(file, 1, name, "26.1.2 build configuration", "1.21.1 build configuration", Confidence.HIGH, "backport-neoforge-build-pins")
            },
            errors = errors
        )
    }

    // GroovyLexer.REGEX_CHECK_ARRAY permits division after identifiers, this, literals
    // and closing/postfix tokens. The shared lexer also calls keywords identifiers.
    private val groovyNonValueKeywords = setOf(
        "as", "def", "in", "trait", "threadsafe", "var", "abstract", "assert", "boolean", "break",
        "yield", "byte", "case", "catch", "char", "class", "const", "continue", "default", "do",
        "double", "else", "enum", "extends", "final", "finally", "float", "for", "if", "goto",
        "implements", "import", "instanceof", "int", "interface", "long", "native", "package",
        "permits", "private", "protected", "public", "record", "return", "sealed", "short", "static",
        "strictfp", "super", "switch", "synchronized", "throw", "throws", "transient", "try", "void",
        "volatile", "while"
    )

    private fun GradleDslToken.endsGroovyValue() = when (kind) {
        GradleDslTokenKind.IDENTIFIER -> text !in groovyNonValueKeywords
        GradleDslTokenKind.NUMBER, GradleDslTokenKind.STRING, GradleDslTokenKind.RPAREN,
        GradleDslTokenKind.RBRACKET, GradleDslTokenKind.RBRACE -> true
        else -> text == "++" || text == "--"
    }

    // Anchor the shared brace/quote scanner at the opening dollar itself. In a full
    // string its shorthand identifier scanner can absorb the next dollar instead.
    private fun interpolationEnd(text: String, start: Int, dialect: GradleDslDialect): Int {
        val probe = "\"" + text.substring(start)
        val span = GradleDslParser.lex(probe, dialect).first.first().interpolations.first()
        val end = start + span.length
        require(text[end - 1] == '}') { "Shadowed NeoForge version binding: incomplete interpolation" }
        return end
    }

    private fun GradleDslToken.interpolationBodies(dialect: GradleDslDialect): List<String> {
        // Slashy text has already been folded to double quotes, leaving expressions intact.
        if (kind != GradleDslTokenKind.STRING || !text.startsWith('"') || '$' !in text) return emptyList()
        val escapes = dialect != GradleDslDialect.KOTLIN || !text.startsWith("\"\"\"")
        fun startsName(i: Int) = text.getOrNull(i)?.let { it == '_' || it.isLetter() } == true
        fun nameEnd(start: Int): Int {
            var i = start + 1
            while (i < text.length && (text[i] == '_' || text[i].isLetterOrDigit())) i++
            return i
        }
        val bodies = mutableListOf<String>()
        var i = 1
        while (i < text.length) {
            when {
                escapes && text[i] == '\\' -> i += 2
                text.startsWith("\${", i) -> {
                    val end = interpolationEnd(text, i, dialect)
                    bodies += text.substring(i + 2, end - 1)
                    i = end
                }
                text[i] == '$' && startsName(i + 1) -> {
                    val start = i + 1
                    i = nameEnd(start)
                    while (dialect == GradleDslDialect.GROOVY && text.getOrNull(i) == '.' && startsName(i + 1)) {
                        i = nameEnd(i + 1)
                    }
                    bodies += text.substring(start, i)
                }
                else -> i++
            }
        }
        return bodies
    }

    // The shared lexer recognizes all four quote styles but treats slashy delimiters as
    // operators. Fold them only at expression starts, never inside trivia or division.
    // Keep offsets intact so binding proof still reads the original, unmodified RHS.
    private fun bindingDocument(source: String, dialect: GradleDslDialect): GradleDslDocument {
        if (dialect != GradleDslDialect.GROOVY || ('/' !in source && '\\' !in source)) {
            return GradleDslParser.parse(source, dialect).requireBalanced()
        }
        val code = source.toCharArray()
        var afterValue = false
        var afterDot = false
        var afterTry = false
        var parenBracketDepth = 0
        val enclosingDepths = ArrayDeque<Int>()
        var base = 0
        var stream = GradleDslParser.lex(source, dialect).first.iterator()
        while (stream.hasNext()) {
            val token = stream.next()
            if (token.isTrivia) continue
            val start = base + token.startOffset
            // Consume both tokens before deciding whether a slash starts a literal.
            // Only a standalone backslash can reach here, outside strings and comments.
            // The lexer emits one NEWLINE for LF, CRLF or bare CR.
            if (token.text == "\\" && (source.startsWith("\\\n", start) || source.startsWith("\\\r", start))) {
                val newline = stream.next()
                code.fill(' ', start, base + newline.endOffset)
                continue
            }
            val dollar = source.startsWith("$/", start)
            if (!dollar && (afterValue || source[start] != '/')) {
                // Groovy hides newlines inside (...) and [...], including across a
                // restart of the token stream after folding a slashy literal.
                when (token.kind) {
                    GradleDslTokenKind.LPAREN, GradleDslTokenKind.LBRACKET, GradleDslTokenKind.LBRACE -> {
                        enclosingDepths.addLast(parenBracketDepth)
                        // Closures and try resources have visible statement boundaries.
                        parenBracketDepth = if (token.text == "{" || (afterTry && token.text == "(")) 0
                            else parenBracketDepth + 1
                    }
                    GradleDslTokenKind.RPAREN, GradleDslTokenKind.RBRACKET, GradleDslTokenKind.RBRACE ->
                        parenBracketDepth = requireNotNull(enclosingDepths.removeLastOrNull()) { "Unmatched Gradle delimiter" }
                    GradleDslTokenKind.NEWLINE -> if (parenBracketDepth > 0) continue
                    else -> Unit
                }
                afterValue = token.endsGroovyValue()
                afterTry = token.text == "try"
                if (token.kind != GradleDslTokenKind.NEWLINE) afterDot = token.text == "." || token.text == "?."
                continue
            }
            val open = if (dollar) start + 1 else start
            val delimiter = if (dollar) "/$" else "/"
            var close = open + 1
            while (close < source.length && !source.startsWith(delimiter, close)) {
                when {
                    source.startsWith("\${", close) -> {
                        close = interpolationEnd(source, close, dialect)
                        continue
                    }
                    source.startsWith(if (dollar) "$/" else "\\/", close) ||
                        (dollar && source.startsWith("\$\$", close)) -> {
                        code[close++] = '_'
                        code[close++] = '_'
                        continue
                    }
                    source[close] == '\\' -> {
                        require(!afterDot) { "Shadowed NeoForge version binding" }
                        code[close] = ' '
                    }
                    source[close] in "\"\r\n" -> code[close] = ' '
                }
                close++
            }
            require(close < source.length) { "Unclosed Gradle slashy string" }
            // Right-align the folded string to preserve adjacency to subscripts. Restart
            // after the delimiter: an unmatched quote in the payload may have consumed
            // subsequent code in the original non-slashy token stream.
            base = close + delimiter.length
            if (dollar) {
                code.copyInto(code, open + 2, open + 1, close)
                code[start] = ' '
                code[open] = ' '
            }
            code[if (dollar) open + 1 else open] = '"'
            code[base - 1] = '"'
            afterValue = true
            afterDot = false
            afterTry = false
            stream = GradleDslParser.lex(source.substring(base), dialect).first.iterator()
        }
        return GradleDslParser.parse(code.concatToString(), dialect).requireBalanced()
    }

    private fun GradleDslDocument.bindingNames(): List<Pair<Int, String>> = buildList {
        var member = false
        for (token in tokens) {
            if (token.isTrivia || token.kind == GradleDslTokenKind.NEWLINE) continue
            if (member || token.kind == GradleDslTokenKind.IDENTIFIER) {
                token.staticName(dialect)?.let { add(token.startOffset to it) }
            }
            member = token.text == "." || token.text == "?."
        }
    }

    // The MDK registers a ProcessResources task outside neoForge. Its
    // TaskInputs.properties(map) is not the project's properties bag.
    private fun GradleDslDocument.metadataTask(): GradleDslBlock? =
        topLevelStatements.singleOrNull { line ->
            val parts = line.tokens.map { it.text }
            parts.firstOrNull() in setOf("var", "def", "val") &&
                parts.drop(1) == listOf("generateModMetadata", "=", "tasks", ".", "register", "(",
                    "\"generateModMetadata\"", ",", "ProcessResources", ")") &&
                line.trailingBlock?.closureParameters?.isEmpty() == true
        }?.trailingBlock

    private fun verifyLoaderBinding(
        source: String, doc: GradleDslDocument, key: String, sourceLoader: String, targetLoader: String
    ): List<Pair<IntRange, Pair<String, String>>> = buildList {
        val applied = SourceMask.appliedBuildCode(source)
        val moddev = Regex("""(?m)^[ \t]*id[ \t]*\(?[ \t]*(['"])net\.neoforged\.moddev\1""")
        require(moddev.findAll(applied).count() == 1) { "Unproved root ModDevGradle application" }
        val block = doc.topLevelBlocks.singleOrNull { it.qualifiedHeader == "neoForge" }
        val sync = doc.topLevelStatements.singleOrNull { line ->
            line.trailingBlock == null && line.tokens.map { it.text } == listOf(
                "neoForge", ".", "ideSyncTask", "generateModMetadata")
        }?.takeIf { doc.dialect == GradleDslDialect.GROOVY && doc.metadataTask() != null }
        require(block != null && doc.bindingNames().filter { it.second == "neoForge" }
            .all { it.first == block.headerStartOffset || it.first == sync?.startOffset }) {
            "Expected one unambiguous top-level neoForge block"
        }
        // Folded slashies never qualify as ordinary strings here. Arrows can be
        // consumed as closure parameters before the parser exposes the statements.
        require(block.bodySpan.slice(source) == block.bodyText && doc.tokens.none {
            it.startOffset in block.bodyStartOffset until block.bodyEndOffset &&
                (it.kind == GradleDslTokenKind.ARROW || it.text == "/" || it.text == "$/")
        }) { "Unproved NeoForge closure or slashy string" }
        val version = requireNotNull(block.statements.singleOrNull { it.tokens.firstOrNull()?.text == "version" }) {
            "Expected one direct neoForge version binding"
        }
        val tokens = version.tokens
        require(version.trailingBlock == null) { "Unexpected version closure" }
        val value = when {
            tokens.getOrNull(1)?.text == "=" -> tokens.drop(2)
            tokens.getOrNull(1)?.text == "(" && tokens.last().text == ")" -> tokens.drop(2).dropLast(1)
            else -> emptyList()
        }
        val literal = value.singleOrNull()
        if (literal != null && literal.text in setOf("\"$sourceLoader\"", "'$sourceLoader'") &&
            (doc.dialect == GradleDslDialect.GROOVY || literal.text.startsWith('"'))) {
            add((literal.startOffset + 1 until literal.endOffset - 1) to (sourceLoader to targetLoader))
        } else {
            val rhs = value.map { it.text }
            val bound = when (doc.dialect) {
                GradleDslDialect.GROOVY -> rhs == listOf(key) || rhs == listOf("project", ".", key)
                GradleDslDialect.KOTLIN -> rhs == listOf("project", ".", "property", "(", "\"$key\"", ")", "as", "String")
            }
            require(bound) { "Unproved neoForge version binding to $key" }
        }
        val grammar = ModDevDeclarations(doc.dialect)
        for (statement in block.statements) {
            if (statement === version) continue
            require(grammar.accepts(statement)) { "Unproved NeoForge declaration at ${statement.startOffset}" }
        }
        for (call in grammar.datagen) add((call.startOffset until call.endOffset) to ("clientData" to "data"))
    }

    // Match complete statement headers, with a separate grammar for each owner.
    // A space always separates tokens, so identifiers cannot fuse across trivia.
    // Only checked strings produce '#'. No expression or block is a wildcard.
    private class ModDevDeclarations(private val dialect: GradleDslDialect) {
        val datagen = mutableListOf<GradleDslToken>()
        private val id = "[A-Za-z_][A-Za-z_0-9]*"
        private val identifier = Regex(id)
        private val property = "(?:project \\. )?$id"
        private val template = Regex("""[$](?:\{$id(?:\.$id)*}|$id(?:\.$id)*)""")
        private val modName = Regex("""(?:[a-z][a-z0-9_]*|${template.pattern})""")
        private val sourceSet = """sourceSets \. $id"""
        private val file = """(?:project \. )?file \( # \)"""
        private val argument = """(?:#|$property|$file(?: \. getAbsolutePath \( \)| \. absolutePath)?)"""
        private val mod = """mods (?:\. $id|\[ (?:#|$property) ]|\. getByName \( (?:#|$property) \))"""
        companion object {
            private val runs = setOf("client", "server", "clientData", "serverData", "data", "gameTestServer", "configureEach")
            val files = setOf("accessTransformers", "interfaceInjectionData")
            val names = runs + files + setOf("neoForge", "version", "runs", "mods", "parchment",
                "unitTest", "addModdingDependenciesTo", "ideSyncTask")
        }

        private fun header(statement: GradleDslStatement): String {
            val parts = statement.tokens.map { token ->
                when (token.kind) {
                    GradleDslTokenKind.STRING -> {
                        require(token.text.first() == '"' || dialect == GradleDslDialect.GROOVY) {
                            "Expected a ModDevGradle string"
                        }
                        require('\\' !in token.text && '$' !in template.replace(token.text, "")) {
                            "Unproved NeoForge string interpolation"
                        }
                        "#"
                    }
                    GradleDslTokenKind.IDENTIFIER -> token.text.also {
                        require(identifier.matches(it)) { "Unproved NeoForge identifier at ${token.startOffset}" }
                    }
                    else -> token.text.also {
                        require(it in setOf(".", "(", ")", "[", "]", ",", "=")) {
                            "Unproved NeoForge expression at ${token.startOffset}"
                        }
                    }
                }
            }
            return parts.joinToString(" ")
        }

        private fun String.call(name: String, args: String): Boolean {
            val prefix = Regex.escape(name)
            return matches(Regex("""$prefix \( $args \)""")) ||
                (dialect == GradleDslDialect.GROOVY && matches(Regex("$prefix $args")))
        }

        private fun GradleDslBlock.leaves(check: (String) -> Boolean) =
            statements.all { it.trailingBlock == null && check(header(it)) }

        fun accepts(statement: GradleDslStatement): Boolean {
            val head = header(statement)
            val body = statement.trailingBlock
            if (body == null) {
                return head.call("addModdingDependenciesTo", sourceSet) ||
                    head.call("ideSyncTask", """(?:#|$id|tasks \. (?:$id|named \( # \)))""") ||
                    files.any { name ->
                        head.call("$name . from", "(?:#|$file)") ||
                            head.matches(Regex("""$name = (?:(?:project \. )?files \( #(?: , #)* \)|\[ #(?: , #)* ])"""))
                    }
            }
            return when (head) {
                "runs" -> body.statements.all(::runDefinition)
                "mods" -> body.statements.all(::modEntry)
                "parchment" -> body.leaves {
                    it.matches(Regex("""(?:mappingsVersion|minecraftVersion) = (?:#|$property)"""))
                }
                "unitTest" -> body.leaves {
                    it == "enable ( )" || it.matches(Regex("""testedMod = $mod""")) ||
                        it.matches(Regex("""loadedMods = \[ $mod(?: , $mod)* ]"""))
                }
                in files -> body.leaves { it.call("from", "(?:#|$file)") || it.call("publish", file) }
                else -> false
            }
        }

        private fun modEntry(statement: GradleDslStatement): Boolean {
            val body = statement.trailingBlock ?: return false
            val head = header(statement)
            if (head != "#" && !head.matches(Regex("""create \( (?:#|$property) \)"""))) return false
            for (token in statement.tokens.filter { it.kind == GradleDslTokenKind.STRING }) {
                if (!modName.matches(token.text.drop(1).dropLast(1))) return false
            }
            return body.statements.isNotEmpty() && body.leaves { it.call("sourceSet", sourceSet) }
        }

        private fun runDefinition(statement: GradleDslStatement): Boolean {
            val body = statement.trailingBlock ?: return false
            val name = header(statement)
            if (name !in runs) return false
            return body.statements.all { line ->
                if (line.trailingBlock != null) return@all false
                val head = header(line)
                when {
                    head == "clientData ( )" && name in setOf("clientData", "data") -> {
                        datagen += line.tokens.first()
                        true
                    }
                    head == "client ( )" -> name == "client"
                    head == "server ( )" -> name == "server"
                    head == "serverData ( )" -> name in setOf("serverData", "data")
                    head == "type = #" -> name == "gameTestServer" &&
                        line.tokens.last().unquotedLiteralOrNull(dialect) == "gameTestServer"
                    head.matches(Regex("""ideName = (?:#|$property)""")) -> true
                    head.matches(Regex("""gameDirectory = $file""")) -> true
                    head.matches(Regex("""logLevel = (?:org \. slf4j \. event \. )?Level \. (?:TRACE|DEBUG|INFO|WARN|ERROR)""")) -> true
                    head.call("systemProperty", "# , $argument") -> true
                    head.call("programArgument", "#") -> true
                    else -> head.call("programArguments . addAll", "$argument(?: , $argument)*")
                }
            }
        }
    }

    // One name projection for every receiver, property and method segment. A variable
    // is a static name after a dot, but never proof of a literal subscript or argument.
    private fun GradleDslToken.staticName(dialect: GradleDslDialect): String? = when {
        kind == GradleDslTokenKind.IDENTIFIER -> text.removeSurrounding("`")
        '\\' in text -> null
        else -> unquotedLiteralOrNull(dialect)
    }

    private enum class BindingOwner { PROJECT, BAG, LOADER }

    private fun GradleDslStatement.isProjectVersion(
        dialect: GradleDslDialect, isProjectProperty: (String) -> Boolean
    ): Boolean {
        if (trailingBlock != null || tokens.firstOrNull()?.text != "version" || tokens.getOrNull(1)?.text != "=") {
            return false
        }
        val rhs = tokens.drop(2)
        val value = rhs.singleOrNull()
        if (value?.kind == GradleDslTokenKind.STRING) {
            return (dialect == GradleDslDialect.GROOVY || value.text.startsWith('"')) &&
                !value.unquotedLiteralOrNull(dialect).isNullOrBlank()
        }
        if (dialect == GradleDslDialect.KOTLIN && rhs.size == 8 &&
            rhs.take(4).map { it.text } == listOf("project", ".", "property", "(") &&
            rhs.takeLast(3).map { it.text } == listOf(")", "as", "String")) {
            val key = rhs[4].unquotedLiteralOrNull(dialect) ?: return false
            return rhs[4].text == "\"$key\"" && isProjectProperty(key)
        }
        val property = when {
            value != null -> value
            rhs.size == 3 && rhs[0].text == "project" && rhs[1].text == "." -> rhs[2]
            else -> return false
        }
        return property.kind == GradleDslTokenKind.IDENTIFIER && isProjectProperty(property.text)
    }

    private val compoundAssignments = listOf(
        "+=", "-=", "*=", "/=", "%=", "**=", "<<=", ">>=", ">>>=", "&=", "|=", "^=", "?="
    )

    private fun hasVersionWrite(
        doc: GradleDslDocument, pins: Set<String>, rootScript: Boolean,
        projectVersions: Set<Int> = emptySet(),
        aliases: Map<String, BindingOwner> = emptyMap(), ownerScope: BindingOwner? = null,
        captured: Boolean = false, capturedNames: MutableSet<String> = mutableSetOf()
    ): Boolean {
        val dialect = doc.dialect
        val tokens = doc.tokens.filterNot { it.isTrivia || it.kind == GradleDslTokenKind.NEWLINE }
        fun text(i: Int) = tokens.getOrNull(i)?.text
        fun dot(i: Int) = text(i) == "." || text(i) == "?."
        fun name(i: Int) = tokens.getOrNull(i)?.staticName(dialect)
        fun literal(i: Int) = name(i)?.takeIf { tokens[i].kind == GradleDslTokenKind.STRING }
        fun invocation(i: Int): Boolean {
            val next = tokens.getOrNull(i + 1) ?: return false
            if (next.text == "(" || next.text == "{") return true
            if (dialect != GradleDslDialect.GROOVY) return false
            val end = tokens[i].endOffset
            // A list argument needs separation. An adjacent '[' indexes the value.
            if (next.text == "[" && end == next.startOffset) return false
            return (next.text == "/" || next.kind in setOf(GradleDslTokenKind.STRING, GradleDslTokenKind.IDENTIFIER,
                GradleDslTokenKind.NUMBER, GradleDslTokenKind.LBRACKET)) &&
                '\n' !in doc.source.substring(end, next.startOffset)
        }
        fun assignment(i: Int): Boolean {
            val token = tokens.getOrNull(i) ?: return false
            // Only a standalone '=' assigns. '=~', '==~' and equality are reads.
            if (token.kind == GradleDslTokenKind.ASSIGN) return true
            // Match the contiguous operator at its first token, independent of how
            // the lexer splits '**=' or joins the '=' in '?=~' to the unary RHS.
            return compoundAssignments.any { doc.source.startsWith(it, token.startOffset) }
        }
        fun writes(i: Int) = assignment(i) || text(i) in setOf("++", "--", "by")

        val bags = setOf("ext", "extra", "properties", "extraProperties")
        val owners = bags.associateWith { BindingOwner.BAG }.toMutableMap()
        owners["project"] = BindingOwner.PROJECT
        owners["rootProject"] = BindingOwner.PROJECT
        owners.putAll(aliases)
        val loader = doc.topLevelBlocks.singleOrNull { it.qualifiedHeader == "neoForge" }
        val loaderKeys = pins + setOf("version", "neoFormVersion")
        val setters = setOf("set", "setProperty", "putAt", "put", "putIfAbsent", "remove",
            "replace", "compute", "computeIfAbsent", "computeIfPresent", "merge")
        val bulk = setOf("putAll", "setProperties", "replaceAll", "clear", "leftShift", "invokeMethod")
        val getters = setOf("getExt", "getExtra", "getExtraProperties", "getProperties", "getProject")
        val ownerEnds = mutableMapOf<Int, BindingOwner>()
        val ownerStarts = mutableMapOf<Int, Int>()
        val statementStarts = doc.allStatements.mapTo(mutableSetOf()) { it.startOffset }
        // A syntactically valid DSL call is not proof of its receiver if a script
        // declaration can bind that name. Inspect tokens even outside the loader,
        // including parameters that the shared parser strips from block statements.
        val dslNames = ModDevDeclarations.names
        // Only direct DSL statements get their own RHS proof in verifyLoaderBinding.
        // A declaration, nested assignment or comma suffix cannot borrow that proof.
        val assignmentStarts = projectVersions.toMutableSet()
        if (rootScript && loader != null) {
            for (line in loader.statements) {
                val first = line.tokens.firstOrNull()?.text
                if (first == "version" || first in ModDevDeclarations.files) assignmentStarts += line.startOffset
            }
        }
        val declarations = setOf("def", "var", "val", "final", "fun")
        val brackets = ArrayDeque<Int>()
        val parens = ArrayDeque<Int>()
        if (doc.allBlocks.any { block -> block.closureParameters.any { it.removeSurrounding("`") in dslNames } }) return true
        fun shadowsDslName(i: Int, inLoader: Boolean): Boolean {
            val previous = tokens.getOrNull(i - 1)
            val next = tokens.getOrNull(i + 1)
            if (previous?.text in declarations) return true
            if (dot(i - 1)) {
                // Kotlin extension functions/properties can also shadow the DSL.
                if (dialect != GradleDslDialect.KOTLIN) return false
                var j = i - 2
                while (j >= 0 && tokens[j].startOffset !in statementStarts &&
                    text(j) !in setOf("=", "{", "}", ";", "(")) {
                    if (text(j) in declarations) return true
                    j--
                }
                return text(j) in declarations
            }
            // A closure initializer can split a declaration just before the comma.
            // Named argument labels and verified loader member paths are not bare names.
            if (previous?.text == "," && tokens[i].kind == GradleDslTokenKind.IDENTIFIER) {
                if (dialect == GradleDslDialect.GROOVY && next?.text == ":") return false
                val modIndex = text(i) == "mods" && next?.text == "["
                return !(rootScript && inLoader && (dot(i + 1) || modIndex))
            }
            if (assignment(i + 1)) {
                return next?.kind != GradleDslTokenKind.ASSIGN || tokens[i].startOffset !in assignmentStarts
            }
            if (next?.text == "->" || next?.text == "in" && previous?.text == "(") return true
            if (dialect == GradleDslDialect.KOTLIN && next?.text == ":" && previous?.text in setOf("(", ",")) return true
            // Keep statement boundaries: an identifier on the previous line is
            // not a type prefix for Project.version or a new DSL block.
            if (tokens[i].startOffset in statementStarts) return false
            if (next != null && next.startOffset !in statementStarts &&
                next.text !in setOf("=", "(", ",", ")", ";", "}", "in", ":")) return false
            return previous?.kind == GradleDslTokenKind.IDENTIFIER || previous?.text in setOf(">", ">>", "]")
        }
        val taskInputs = doc.metadataTask()?.statements?.filter { line ->
            line.trailingBlock == null && line.tokens.map { it.text } ==
                listOf("inputs", ".", "properties", "replaceProperties")
        }?.map { it.tokens[2].startOffset }.orEmpty()
        // Only direct top-level configuration may consume a bag as a closure
        // receiver. Its body cannot capture/return another bag or invoke a mutator.
        val bagBlocks = doc.topLevelBlocks.filter {
            !captured && it.qualifiedHeader in setOf("ext", "extra.apply")
        }
        val bagReceivers = mutableSetOf<Int>()
        for (block in bagBlocks) {
            val after = doc.tokens.firstOrNull { it.startOffset >= block.endOffset && !it.isTrivia }
            if (after != null && after.kind !in setOf(GradleDslTokenKind.NEWLINE, GradleDslTokenKind.SEMICOLON)) return true
            if (doc.tokens.any { it.startOffset in block.bodyStartOffset until block.bodyEndOffset &&
                    it.kind == GradleDslTokenKind.ARROW }) return true
            for (line in block.statements) {
                val parts = line.tokens
                if (line.trailingBlock != null || parts.size < 3 || parts[parts.lastIndex - 1].text != "=") return true
                val lhs = parts.dropLast(2)
                val key = when {
                    lhs.size == 1 && lhs.first().kind == GradleDslTokenKind.IDENTIFIER -> lhs.first().text.removeSurrounding("`")
                    lhs.size == 4 && lhs[0].text == "this" && lhs[1].text == "[" && lhs[3].text == "]" -> {
                        bagReceivers += lhs[0].startOffset
                        lhs[2].staticName(dialect)?.takeIf { lhs[2].kind == GradleDslTokenKind.STRING }
                    }
                    else -> null
                }
                if (key == null || key in pins || key in bags || parts.last().kind !in setOf(
                        GradleDslTokenKind.STRING, GradleDslTokenKind.NUMBER, GradleDslTokenKind.IDENTIFIER)) return true
            }
        }
        val bagHeaders = bagBlocks.mapTo(mutableSetOf()) { it.headerStartOffset }
        // Expression-bodied functions and unbraced lambdas have no brace scope.
        val functions = doc.topLevelStatements.filter { line ->
            line.tokens.any { it.text == "fun" || it.kind == GradleDslTokenKind.ARROW }
        }.map { it.startOffset until it.endOffset }
        // Resolve aliases only at the end of the complete RHS. The delimiter stacks
        // propagate ownership through ((project.ext)) and stop at (project.ext).label.
        val aliasAtEnd = doc.allStatements.mapNotNull { statement ->
            val equals = statement.tokens.indexOfFirst { it.kind == GradleDslTokenKind.ASSIGN }
            val target = statement.tokens.getOrNull(equals - 1) ?: return@mapNotNull null
            if (target.kind != GradleDslTokenKind.IDENTIFIER) return@mapNotNull null
            statement.endOffset to (target.text.removeSurrounding("`") to statement)
        }.toMap()
        val scopes = ArrayDeque<BindingOwner?>()
        fun inClosure(offset: Int) = captured || scopes.isNotEmpty() || functions.any { offset in it }
        fun track(end: Int, owner: BindingOwner, start: Int = end) {
            // Check at discovery, before grouping, subscripting or aliasing can
            // turn a closure's implicit return into an apparently safe local.
            if (owner == BindingOwner.BAG && inClosure(tokens[end].startOffset)) {
                require(tokens[end].startOffset in bagReceivers) { "Shadowed NeoForge version binding" }
            }
            ownerEnds[end] = owner
            ownerStarts[end] = start
            aliasAtEnd[tokens[end].endOffset]?.let { (alias, _) ->
                // A function can refer to a script property declared later.
                require(owner != BindingOwner.BAG || alias !in capturedNames) { "Shadowed NeoForge version binding" }
                owners[alias] = owner
            }
        }
        val grouped = mutableSetOf<Int>()
        for (i in tokens.indices) {
            val token = tokens[i]
            val member = dot(i - 1)
            val receiver = if (member) ownerEnds[i - 2] else null
            val segment = name(i)
            val identifier = token.kind == GradleDslTokenKind.IDENTIFIER
            // The shared lexer splits '.&' and tokenizes nullable T?::f as '?:' then ':'.
            if (token.text == "::" || token.text == ".&" || (dot(i) && text(i + 1) == "&") ||
                (token.text == "?:" && doc.source.getOrNull(token.endOffset) == ':')) return true
            // A slash left after folding is division. Refuse a missing operand
            // (e.g. a quoted command-like /'...'/ immediately before a brace).
            if (token.text == "/" && text(i + 1) in setOf(null, "}", "]", ")", ",", ";")) return true
            val inLoader = loader != null && token.startOffset in loader.bodyStartOffset until loader.bodyEndOffset
            if (segment in dslNames && (identifier || text(i + 1) == "(") && shadowsDslName(i, inLoader)) return true
            val scope = scopes.lastOrNull() ?: ownerScope
            val keys = if (inLoader) loaderKeys else pins
            if (identifier && !member && inClosure(token.startOffset)) capturedNames += token.text.removeSurrounding("`")
            for (body in token.interpolationBodies(dialect)) {
                val expression = bindingDocument(body, dialect)
                if (expression.bindingNames().any { (_, name) ->
                        name in bags || name == "getExtraProperties" || name == "setVersion"
                    }) return true
                if (hasVersionWrite(expression, pins, false, aliases = owners, ownerScope = scope,
                        captured = inClosure(token.startOffset), capturedNames = capturedNames)) return true
            }
            val start = if (member) ownerStarts[i - 2] ?: i else i
            if (segment != null && (identifier || member) && token.startOffset !in taskInputs) {
                owners[segment]?.let { track(i, it, start) }
            }
            if (scope != null && identifier && segment in setOf("delegate", "it", "this")) track(i, scope)
            // Static setter counting cannot see computed names, including implicit calls.
            if (!member && scope == BindingOwner.BAG &&
                segment == null && token.kind == GradleDslTokenKind.STRING && invocation(i)) return true
            if (rootScript && identifier && text(i - 1) in setOf("def", "val", "var") &&
                (segment in pins || segment == "project")) return true
            when (token.text) {
                "<<" -> if (i - 1 in ownerEnds) return true
                "{" -> scopes.addLast(when {
                    token.startOffset == loader?.openBraceOffset -> BindingOwner.LOADER
                    dot(i - 2) -> ownerEnds[i - 3] ?: scope
                    else -> ownerEnds[i - 1] ?: scope
                })
                "}" -> {
                    require(scopes.isNotEmpty()) { "Unmatched Gradle closure" }
                    scopes.removeLast()
                }
                "[" -> brackets.addLast(i)
                "]" -> {
                    val open = requireNotNull(brackets.removeLastOrNull()) { "Unmatched Gradle subscript" }
                    val owner = if (text(open - 1) == "?") open - 2 else open - 1
                    val key = if (i == open + 2) literal(open + 1) else null
                    if (writes(i + 1) && (key in pins || (owner in ownerEnds && (key == null || key in keys)))) return true
                    if (owner in ownerEnds) {
                        val base = ownerStarts.getValue(owner)
                        if (ownerEnds[owner] == BindingOwner.BAG && (key == "metaClass" || invocation(i))) return true
                        if (key != null) owners[key]?.let { track(i, it, base) }
                        else if (i != open + 2 || tokens[open + 1].kind != GradleDslTokenKind.NUMBER) {
                            track(i, BindingOwner.BAG, base)
                        }
                    }
                }
                "(" -> parens.addLast(i)
                ")" -> {
                    val open = requireNotNull(parens.removeLastOrNull()) { "Unmatched Gradle parenthesis" }
                    if ((text(open - 1) in declarations || text(i + 1) in setOf("=", "->")) &&
                        (open + 1 until i).any { tokens[it].kind == GradleDslTokenKind.IDENTIFIER && name(it) in dslNames }
                    ) return true
                    if (dot(open - 1) && (inLoader || open - 2 in ownerEnds)) {
                        if (writes(i + 1) || invocation(i)) return true
                        track(i, BindingOwner.BAG, ownerStarts[open - 2] ?: open)
                    } else if (name(open - 1) in getters) {
                        val base = if (dot(open - 2)) ownerStarts[open - 3] ?: open - 1 else open - 1
                        track(i, if (name(open - 1) == "getProject") BindingOwner.PROJECT else BindingOwner.BAG, base)
                    } else if (ownerStarts[i - 1] == open + 1 &&
                        (tokens[open].startOffset in statementStarts || text(open - 1) in setOf("=", "(", "[", ",", ":", "->"))) {
                        grouped += i - 1
                        track(i, ownerEnds.getValue(i - 1), open)
                    }
                }
                else -> {
                    if (receiver != null && (token.text == "\\" || text(i + 1) == "\\")) return true
                    if (!identifier && !member) continue
                    if (writes(i + 1) && ((!inLoader && segment in pins) || segment == "project" ||
                            segment in bags || (receiver != null && (segment == null || segment in keys)))) return true
                    if (i in ownerEnds && text(i - 1) in setOf("++", "--")) return true
                    if (receiver != null && segment == null) {
                        // A computed member can itself be a property container or a mutator.
                        if (invocation(i)) return true
                        track(i, BindingOwner.BAG, start)
                        continue
                    }
                    val implicit = !member && (scope != null || segment == "setProperty")
                    if (segment !in setters && segment !in bulk) continue
                    if (!invocation(i)) continue
                    if ((receiver != null || implicit) && segment in bulk) return true
                    if (segment !in setters) continue
                    val call = text(i + 1) == "("
                    val arg = if (call) i + 2 else i + 1
                    val key = literal(arg)
                    if (key in pins && segment in setOf("set", "setProperty", "putAt")) return true
                    if (receiver != null || implicit) {
                        val complete = text(arg + 1) == "," || (segment == "remove" && call && text(arg + 1) == ")")
                        if (key == null || key in keys || !complete) return true
                    }
                }
            }
        }
        // A bag may only be grouped, bound intact to a tracked local, or used for
        // property/subscript access. Never infer what a method returns or captures.
        for ((end, owner) in ownerEnds) {
            if (owner != BindingOwner.BAG || end in grouped) continue
            if (tokens[end].startOffset in bagHeaders) continue
            val next = end + 1
            if (invocation(end)) return true
            if (dot(next)) {
                val property = next + 1
                if (tokens.getOrNull(property)?.kind !in setOf(GradleDslTokenKind.IDENTIFIER, GradleDslTokenKind.STRING) ||
                    name(property) == "metaClass" || invocation(property)) return true
                // Reject unclassified command arguments (including spread and unary
                // expressions) instead of guessing that a property read ends here.
                val after = tokens.getOrNull(property + 1) ?: continue
                if (after.startOffset !in statementStarts && !writes(property + 1) && !dot(property + 1) &&
                    after.text !in setOf("[", "]", ")", "}", ";", ",")) return true
                continue
            }
            if (text(next) == "[") continue
            if (text(next) == "?" && text(next + 1) == "[") continue
            val declaration = aliasAtEnd[tokens[end].endOffset]?.second?.tokens ?: return true
            if (declaration.first().text !in setOf("def", "val", "var") || declaration.getOrNull(2)?.text != "=" ||
                declaration.getOrNull(3)?.startOffset != tokens[ownerStarts.getValue(end)].startOffset) return true
        }
        return false
    }

    // Both reviewed source plugins require a Java 25 Gradle daemon. The 1.1.28
    // JVM 8 variant supports the same TaskPublishCurseForge upload declarations.
    private fun curseForgeEdits(
        syntax: String, pin: MatchResult, tags: List<MatchResult>
    ): List<Pair<IntRange, Pair<String, String>>> = buildList {
        val block = Regex("""^\s*plugins\s*\{[^{}]*}""").find(syntax)
        require(block != null && pin.range.last < block.range.last) { "Unproved CurseForgeGradle plugin block" }
        add(pin.range to (pin.groupValues[3] to "1.1.28"))
        require(tags.size == Regex("""\baddJavaVersion\b""").findAll(syntax).count() &&
            tags.size <= 1) { "Unproved CurseForge Java version metadata" }
        tags.singleOrNull()?.let { tag ->
            val receiver = tag.value.trim().substringBefore('.')
            val task = Regex("""(?m)^\s*task\s+\w+\s*\(type:\s*net\.darkhax\.curseforgegradle\.TaskPublishCurseForge\)\s*\{[^{}]*}""")
                .findAll(syntax).singleOrNull()
            val binding = Regex("""(?m)^\s*def\s+${Regex.escape(receiver)}\s*=\s*upload\(""")
                .findAll(syntax).singleOrNull()
            require(task != null && binding != null && binding.range.first in task.range &&
                tag.range.first in task.range && binding.range.last < tag.range.first &&
                !Regex("""\b${Regex.escape(receiver)}\s*=""")
                    .containsMatchIn(syntax.substring(binding.range.last + 1, tag.range.first))) {
                "Unproved CurseForge upload owner"
            }
            add(tag.range to ("Java 25" to "Java 21"))
        }
    }

    // JarJar packages these two plain libraries, but ModDev's exploded 1.21.1
    // source-set runs do not load the nested jars. Mirror only the reviewed
    // pair in the development classpath, without transitives or packaging changes.
    private fun bindEmbeddedLibraries(build: String, version: String?): String {
        val code = SourceMask.mask(build, literals = false)
        val syntax = SourceMask.mask(build)
        val jar = Regex("""(?m)^[ \t]*jarJar\(group: 'org\.tmatesoft\.sqljet',""")
        if (!jar.containsMatchIn(code) && !("org.tmatesoft.sqljet" in code && "jarJar" in syntax)) return build
        val pin = "${'$'}{sqljet_version}"
        val library = """implementation("org.tmatesoft.sqljet:sqljet:$pin") {"""
        val sql = """jarJar(group: 'org.tmatesoft.sqljet', name: 'sqljet', version: "$pin") {"""
        val antlr = """jarJar(group: 'org.antlr', name: 'antlr-runtime', version: "3.4") {"""
        // A publishing extension can also have a dependencies block. Bind
        // every declaration to the same top-level DependencyHandler closure.
        fun owner(offset: Int): Int? {
            val stack = ArrayDeque<Int>()
            for (i in 0 until offset) when (syntax[i]) {
                '{' -> stack.addLast(i)
                '}' -> requireNotNull(stack.removeLastOrNull()) { "Unbalanced Gradle closure" }
            }
            return stack.lastOrNull()
        }
        val blocks = Regex("""\bdependencies\s*\{""").findAll(syntax).filter { owner(it.range.first) == null }
        val block = requireNotNull(blocks.singleOrNull()) { "Ambiguous project dependencies block" }
        require(Regex("""[ \t]*""").matches(syntax.substring(0, block.range.first).substringAfterLast('\n'))) {
            "Unproved project dependencies receiver"
        }
        val brace = block.range.last
        // Accept the entire reviewed statement sequence. A brace owner alone also
        // admits single-statement if/else, loops, labels and chained invocations.
        var depth = 1
        var end = brace + 1
        while (end < syntax.length && depth > 0) {
            when (syntax[end++]) {
                '{' -> depth++
                '}' -> depth--
            }
        }
        val prefix = code.substring(0, block.range.first).trimEnd()
        require(depth == 0 && (prefix.isEmpty() || prefix.endsWith('}')) &&
            code.substring(end).substringBefore('\n').isBlank()) { "Unproved direct dependencies block" }
        val body = code.substring(brace + 1, end - 1).lines().map { it.trim() }.filter { it.isNotEmpty() }
        val excludes = listOf(
            "exclude group: 'org.antlr', module: 'ST4'",
            "exclude group: 'org.antlr', module: 'stringtemplate'",
            "exclude group: 'antlr', module: 'antlr'"
        )
        fun reviewed(exclusions: List<String>) =
            listOf(library) + exclusions + listOf("}", sql, """version { strictly "$pin" }""",
                "}", antlr, """version { strictly "3.4" }""") + exclusions + listOf("transitive(false)", "}")
        require(version == "1.1.15" && (body == reviewed(emptyList()) || body == reviewed(excludes)) &&
            Regex("""\bjarJar\b""").findAll(syntax).count() == 2 &&
            Regex("""\bsqljet_version\b""").findAll(code).count() == 3 &&
            Regex("""\borg\.tmatesoft\.sqljet\b""").findAll(code).count() == 2 &&
            Regex("""\bantlr-runtime\b""").findAll(code).count() == 1 &&
            "additionalRuntimeClasspath" !in code && "resolutionStrategy" !in syntax) {
            "Conflicting or conditional embedded library versions or runtime bindings"
        }
        val nl = if ("\r\n" in build) "\r\n" else "\n"
        val extra = listOf("org.tmatesoft.sqljet:sqljet:$version", "org.antlr:antlr-runtime:3.4")
            .joinToString("") { "${nl}    add('additionalRuntimeClasspath', '$it') { transitive = false }" }
        return StringBuilder(build).insert(brace + 1, extra).toString()
    }
}
