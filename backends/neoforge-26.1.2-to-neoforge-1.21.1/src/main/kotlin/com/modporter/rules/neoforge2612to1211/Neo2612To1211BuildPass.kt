package com.modporter.rules.neoforge2612to1211

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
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
    override val order = 1
    override val migratesBuildRoot = true

    private val plugin = Regex("""(?m)^[ \t]*id[ \t]*\(?(?:[ \t]*)(['"])net\.neoforged\.moddev(?:\.repositories)?\1[ \t]*\)?[ \t]+version[ \t]+(['"])(2\.0\.1(?:[23]\d|4\d|5\d))\2""")
    private val pluginKotlin = Regex("""(?m)^[ \t]*id[ \t]*\([ \t]*"net\.neoforged\.moddev(?:\.repositories)?"[ \t]*\)[ \t]+version[ \t]+\(?[ \t]*"(2\.0\.1(?:[23]\d|4\d|5\d))"[ \t]*\)?""")
    private val unversionedModdev = Regex("""(?m)^[ \t]*id[ \t]*\(?(?:[ \t]*)(['"])net\.neoforged\.moddev\1[ \t]*\)?[ \t]*(?://.*)?$""")
    private val java25 = Regex("""(?m)^[ \t]*(?:(?:java\.)?toolchain\.)?languageVersion(?:[ \t]*=[ \t]*|\.set\([ \t]*)JavaLanguageVersion\.of\([ \t]*25[ \t]*\)\)?""")
    private val javaCompat25 = Regex("""(?m)^[ \t]*(?:sourceCompatibility|targetCompatibility)[ \t]*=[ \t]*JavaVersion\.VERSION_25""")
    private val javaRelease25 = Regex("""(?m)^[ \t]*(?:options\.release(?:\.set)?|release\.set)\(?[ \t]*25[ \t]*\)?""")
    private val datagen = Regex("""(?m)^[ \t]*data[ \t]*\{[ \t]*\r?\n[ \t]*clientData\([ \t]*\)""")
    private val buildNames = setOf("build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts")
    private val curseId = "net.darkhax.curseforgegradle"
    private val cursePin = Regex("""(?m)^[ \t]*id[ \t]+(['"])net\.darkhax\.curseforgegradle\1[ \t]+version[ \t]+(['"])(1\.2\.30|1\.3\.33)\2[ \t]*\r?$""")
    private val javaTag = Regex("""(?m)^[ \t]*\w+\.addJavaVersion\((['"])Java 25\1\)[ \t]*\r?$""")
    private val excludes = setOf(".git", ".gradle", "build", "run", "out", "runs")
    private val wrapper921Sha = "72f44c9f8ebcb1af43838f45ee5c4aa9c5444898b3468ab3f4af7b6076c5bc3f"
    private val wrapper8144Sha = "f1771298a70f6db5a29daf62378c4e18a17fc33c9ba6b14362e0cdf40610380d"

    override fun analyze(projectDir: Path): PassResult = run(projectDir, apply = false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, apply = true)

    private fun run(project: Path, apply: Boolean): PassResult {
        val propsFile = project.resolve("gradle.properties")
        val hasBuild = Files.isRegularFile(project.resolve("build.gradle")) || Files.isRegularFile(project.resolve("build.gradle.kts"))
        if (!hasBuild && !propsFile.isRegularFile()) {
            // Minimal source-only fixture without build files.
            return PassResult(name, emptyList())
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

        var propertyPlugin = false
        var sqlJetVersion: String? = null
        try {
            if (propsFile.isRegularFile()) {
                edit(propsFile) { before ->
                    val withMc = replaceExactPin(
                        before,
                        listOf("minecraft_version", "minecraftVersion", "mc_version"),
                        context.source.coordinate.minecraft,
                        context.target.coordinate.minecraft
                    )
                    val neoRegex = Regex("""(?m)^([ \t]*(?:neo_forge_version|neoforge_version|neo_version|neoForgeVersion)[ \t]*=[ \t]*)([^\r\n]*)(?=\r?$)""")
                    val neoMatches = neoRegex.findAll(withMc).toList()
                    require(neoMatches.size == 1 && neoMatches.single().groupValues[2].trimEnd().startsWith("26.1.2.")) {
                        "Expected one unambiguous NeoForge 26.1.2.* version property"
                    }
                    val withNeo = neoRegex.replace(withMc) { m ->
                        m.groupValues[1] + (context.target.loaderVersion ?: "21.1.230") + m.groupValues[2].takeLastWhile { it == ' ' || it == '\t' }
                    }
                    // Update optional range pins only when exact canonical literals match.
                    var next = withNeo
                    // A bounded source loader interval cannot become an open-ended
                    // minimum. Bind only the release tested by this target profile.
                    val loaderKeys = listOf("neo_version_range", "neoforge_version_range")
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
                    if (project.resolve("build.gradle").isRegularFile() &&
                        "org.tmatesoft.sqljet" in SourceMask.mask(project.resolve("build.gradle").readText(), literals = false)) {
                        sqlJetVersion = uniqueProperty(next, listOf("sqljet_version"))
                    }
                    val bounded = uniqueProperty(next, loaderKeys)
                    if (bounded != null && bounded.startsWith("[26") && ',' in bounded && !bounded.endsWith(",)")) {
                        require(bounded == "[26.1,26.2)") { "Unverified bounded NeoForge range" }
                        val tested = "[${requireNotNull(context.target.loaderVersion)}]"
                        next = replaceExactPin(next, loaderKeys, bounded, tested)
                        require(uniqueProperty(next, loaderKeys) == tested) { "Ambiguous NeoForge range" }
                    }
                    // Do not transfer a calendar-year upper bound to a different version scheme.
                    val gameKeys = listOf("minecraft_version_range")
                    val gameRange = uniqueProperty(next, gameKeys)
                    if (gameRange != null && gameRange.startsWith("[26.1.2,27")) {
                        require(gameRange == "[26.1.2,27)") { "Unverified Minecraft year range" }
                        val tested = "[${context.target.coordinate.minecraft}]"
                        next = replaceExactPin(next, gameKeys, gameRange, tested)
                        require(uniqueProperty(next, gameKeys) == tested) { "Ambiguous Minecraft year range" }
                    }
                    // A closed patch interval covering the source permits only the tested target patch.
                    val closedPatch = Regex("""(?m)^[ \t]*minecraft_version_range[ \t]*=[ \t]*\[26\.1,26\.1\.""")
                    if (closedPatch.containsMatchIn(next)) {
                        val rangeKey = "minecraft_version_range"
                        val sourceRange = "[26.1,26.1.2]"
                        val targetRange = "[${context.target.coordinate.minecraft}]"
                        fun effective(text: String): String? {
                            val props = object : java.util.Properties() {
                                override fun put(key: Any, value: Any): Any? {
                                    require(key != rangeKey || !containsKey(key)) { "Duplicate Minecraft patch range" }
                                    return super.put(key, value)
                                }
                            }
                            props.load(text.reader())
                            return props.getProperty(rangeKey)?.trimEnd(' ', '\t')
                        }
                        require(effective(next) == sourceRange) { "Unverified closed Minecraft patch range" }
                        next = replaceExactPin(next, listOf(rangeKey), sourceRange, targetRange)
                        require(effective(next) == targetRange) { "Ambiguous Minecraft patch range" }
                    }
                    val mcRange = Regex("""(?m)^([ \t]*minecraft_version_range[ \t]*=[ \t]*)\[26\.1(?:\.[12])?(?:,26\.2[\)\]]|,?\)|\]|\))(?:[ \t]*)(?=\r?$)""")
                    if (mcRange.containsMatchIn(next)) {
                        next = mcRange.replace(next) { "${it.groupValues[1]}[1.21.1,1.22)" }
                    } else {
                        val mcBareRange = Regex("""(?m)^([ \t]*minecraft_version_range[ \t]*=[ \t]*)26\.1\.2([ \t]*)(?=\r?$)""")
                        if (mcBareRange.containsMatchIn(next)) {
                            next = mcBareRange.replace(next) { "${it.groupValues[1]}1.21.1${it.groupValues[2]}" }
                        }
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
                    next
                }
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
                                datagen.syntaxMatches().forEach { add(it.range to ("clientData" to "data")) }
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
            edits.map { (file, pair) ->
                Change(file, 1, name, pair.first, pair.second, Confidence.HIGH, "backport-neoforge-build-pins")
            },
            errors = errors
        )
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
        if (jar.findAll(code).none { syntax[it.range.first + it.value.indexOf("jarJar")] == 'j' }) return build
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
        fun statement(text: String): Int {
            val match = Regex("""(?m)^[ \t]*(${Regex.escape(text)})[ \t]*\r?$""").findAll(code).singleOrNull()
            val offset = requireNotNull(match?.groups?.get(1)) { "Unproved embedded library declaration" }.range.first
            require(syntax.startsWith(text.substringBefore('('), offset) && owner(offset) == brace) {
                "Unproved embedded library owner"
            }
            return offset
        }
        val implementation = statement(library)
        val first = statement(sql)
        val second = statement(antlr)
        require(version == "1.1.15" && implementation < first && first < second &&
            Regex("""\bjarJar\b""").findAll(syntax).count() == 2 &&
            Regex("""\bsqljet_version\b""").findAll(code).count() == 3 &&
            Regex("""\borg\.tmatesoft\.sqljet\b""").findAll(code).count() == 2 &&
            Regex("""\bantlr-runtime\b""").findAll(code).count() == 1 &&
            "additionalRuntimeClasspath" !in code && "resolutionStrategy" !in syntax &&
            code.substring(first + sql.length).trimStart().startsWith("""version { strictly "$pin" }""") &&
            code.substring(second + antlr.length).trimStart().startsWith("""version { strictly "3.4" }""")) {
            "Conflicting embedded library versions or runtime bindings"
        }
        val nl = if ("\r\n" in build) "\r\n" else "\n"
        val extra = listOf("org.tmatesoft.sqljet:sqljet:$version", "org.antlr:antlr-runtime:3.4")
            .joinToString("") { "${nl}    add('additionalRuntimeClasspath', '$it') { transitive = false }" }
        return StringBuilder(build).insert(brace + 1, extra).toString()
    }
}
