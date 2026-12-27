package com.modporter.rules.fabric1192to1201

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.GradleDslBlock
import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslDocument
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslStatementKind
import com.modporter.core.pipeline.GradleDslTextEdit
import com.modporter.core.pipeline.GradleDslToken
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.core.pipeline.GradleStringQuoteStyle
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Migrates a Yarn Fabric 1.19.2 Gradle build (Groovy or Kotlin DSL) to Yarn Fabric 1.20.1
 * (Gradle 8.10.2, fabric-loom 1.8.13, Java 17), preserving layout, sourceSets,
 * publishing, nested includes, excludes, and optional compileOnly integrations.
 */
internal class Fabric1192GradleBuildPass(
    private val sdk: Fabric1192SdkContext,
) : Pass {
    override val name = "Fabric 1.19.2 -> 1.20.1 Gradle Build"
    override val order = 10
    override val migratesBuildRoot = true

    override val registeredRuleIds = setOf(
        "fabric1192.gradle-wrapper",
        "fabric1192.loom-plugin",
        "fabric1192.gradle-properties",
        "fabric1192.yarn-build",
        "fabric1192.literal-sdk-coordinate",
        "fabric1192.dependency-coord",
        "fabric1192.gradle-8-compat",
    )

    companion object {
        const val TARGET_GRADLE_VERSION = "8.10.2"
        const val TARGET_GRADLE_SHA256 = "31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26"
        const val TARGET_LOOM_PLUGIN = "fabric-loom"
        const val TARGET_LOOM_VERSION = "1.8.13"

        private val DEP_MOD_BY_PROP = mapOf(
            "fabric_version" to "fabric-api",
            "fabric_api_version" to "fabric-api",
            "loader_version" to "fabricloader",
            "fabric_loader_version" to "fabricloader",
            "modmenu_version" to "modmenu",
            "mod_menu_version" to "modmenu",
            "cloth_version" to "cloth-config",
            "cloth_config_version" to "cloth-config",
            "clothconfig_version" to "cloth-config",
            "jei_version" to "jei",
            "rei_version" to "roughlyenoughitems",
            "architectury_version" to "architectury",
            "arch_version" to "architectury",
            "reach_entity_attributes_version" to "reach-entity-attributes",
            "trinkets_version" to "trinkets",
        )

        private val ARCHIVE_TASK_NAMES = setOf(
            "jar",
            "sourcesJar",
            "javadocJar",
            "shadowJar",
            "remapJar",
            "remapSourcesJar",
            "zip",
            "tar",
        )

        private val ARCHIVE_CLASS_NAMES = setOf(
            "Jar",
            "Zip",
            "Tar",
            "ShadowJar",
            "RemapJarTask",
            "RemapSourcesJarTask",
            "AbstractArchiveTask",
        )

        private val NON_ARCHIVE_ANCESTORS = setOf(
            "ext",
            "extra",
            "publishing",
            "dependencies",
            "repositories",
            "plugins",
            "pluginManagement",
            "buildscript",
            "loom",
        )

        private val DEP_MOD_BY_COORD = listOf(
            "mezz.jei:jei-1.19.2-fabric:" to ("jei" to "mezz.jei:jei-1.20.1-fabric"),
            "me.shedaniel:RoughlyEnoughItems-fabric:" to ("roughlyenoughitems" to "me.shedaniel:RoughlyEnoughItems-fabric"),
            "me.shedaniel:RoughlyEnoughItems-api-fabric:" to ("roughlyenoughitems" to "me.shedaniel:RoughlyEnoughItems-api-fabric"),
            "me.shedaniel:RoughlyEnoughItems-default-plugin-fabric:" to ("roughlyenoughitems" to "me.shedaniel:RoughlyEnoughItems-default-plugin-fabric"),
            "dev.architectury:architectury-fabric:" to ("architectury" to "dev.architectury:architectury-fabric"),
            "com.terraformersmc:modmenu:" to ("modmenu" to "com.terraformersmc:modmenu"),
            "me.shedaniel.cloth:cloth-config-fabric:" to ("cloth-config" to "me.shedaniel.cloth:cloth-config-fabric"),
            "net.fabricmc.fabric-api:fabric-api:" to ("fabric-api" to "net.fabricmc.fabric-api:fabric-api"),
            "net.fabricmc:fabric-loader:" to ("fabricloader" to "net.fabricmc:fabric-loader"),
            "me.lucko:fabric-permissions-api:" to ("fabric-permissions-api-v0" to "me.lucko:fabric-permissions-api"),
            "com.jamieswhiteshirt:reach-entity-attributes:" to ("reach-entity-attributes" to "com.jamieswhiteshirt:reach-entity-attributes"),
            "eu.pb4:sgui:" to ("sgui" to "eu.pb4:sgui"),
            "eu.pb4:player-data-api:" to ("player-data-api" to "eu.pb4:player-data-api"),
            "fr.catcore:server-translations-api:" to ("server_translations_api" to "xyz.nucleoid:server-translations-api"),
            "xyz.nucleoid:server-translations-api:" to ("server_translations_api" to "xyz.nucleoid:server-translations-api"),
            "eu.pb4:placeholder-api:" to ("placeholder-api" to "eu.pb4:placeholder-api"),
            "eu.pb4:hologram-api:" to ("hologram-api" to "eu.pb4:hologram-api"),
            "dev.emi:trinkets:" to ("trinkets" to "dev.emi:trinkets"),
        )
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric1192ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.19.2" &&
            context.target.platform == "fabric@1.20.1" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        if (sdk.stageAcrossPasses) sdk.beginPipelineRun(root)
        val info = Fabric1192ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val notes = mutableListOf<ReportNote>()
        val accepted = mutableListOf<String>()
        val passWrites = linkedMapOf<Path, String>()

        val buildFile = info.buildGradleFile ?: root.resolve("build.gradle")
        if (info.mappingMode == Fabric1192ProjectLayout.MappingMode.AMBIGUOUS) {
            refusals.add(
                RuleRefusal(
                    "fabric1192.loom-plugin",
                    buildFile,
                    1,
                    "[AMBIGUOUS_TARGET] Ambiguous mapping configuration: both Yarn and officialMojangMappings declared."
                )
            )
            if (sdk.stageAcrossPasses) sdk.recordRefusals(root, refusals.size)
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }
        if (info.mappingMode == Fabric1192ProjectLayout.MappingMode.OFFICIAL) {
            refusals.add(
                RuleRefusal(
                    "fabric1192.loom-plugin",
                    buildFile,
                    1,
                    "[UNSUPPORTED_LOADER_API] This Yarn Fabric 1.19.2 -> 1.20.1 backend does not accept official Mojang-mapped projects."
                )
            )
            if (sdk.stageAcrossPasses) sdk.recordRefusals(root, refusals.size)
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }

        val parsedSettings = info.settingsGradleFile
            ?.takeIf { it.isRegularFile() }
            ?.let { GradleDslParser.parse(it.readText(), GradleDslDialect.fromFileName(it.fileName.toString())) }
        val parsedBuild = info.buildGradleFile
            ?.takeIf { it.isRegularFile() }
            ?.let { GradleDslParser.parse(it.readText(), GradleDslDialect.fromFileName(it.fileName.toString())) }
        val parsedScripts = listOfNotNull(parsedBuild, parsedSettings)

        // Discover dependency property mappings directly from `dependencies { ... }` coordinates
        // (e.g. `"eu.pb4:sgui:${project.sgui_version}"` -> `sgui_version` -> `sgui`).
        val discoveredPropMods = discoverCoordPropertyMods(parsedScripts)
        val minecraftVersionProps = discoverMinecraftVersionProps(info.fabricModJson, parsedScripts)

        // 1. gradle-wrapper.properties
        val wrapperProps = root.resolve("gradle/wrapper/gradle-wrapper.properties")
        if (wrapperProps.isRegularFile()) {
            val orig = wrapperProps.readText()
            var updated = orig
            val distRegex = Regex("""(?m)^(distributionUrl\s*=\s*).*$""")
            if (distRegex.containsMatchIn(updated)) {
                updated = distRegex.replace(updated) { m ->
                    "${m.groupValues[1]}https\\://services.gradle.org/distributions/gradle-$TARGET_GRADLE_VERSION-bin.zip"
                }
            }
            val shaRegex = Regex("""(?m)^(distributionSha256Sum\s*=\s*).*$""")
            if (shaRegex.containsMatchIn(updated)) {
                updated = shaRegex.replace(updated) { m -> "${m.groupValues[1]}$TARGET_GRADLE_SHA256" }
            } else {
                val nl = if (updated.contains("\r\n")) "\r\n" else "\n"
                if (!updated.endsWith("\n")) updated += nl
                updated += "distributionSha256Sum=$TARGET_GRADLE_SHA256$nl"
            }
            if (updated != orig) {
                changes.add(
                    Change(
                        wrapperProps,
                        1,
                        "Pin Gradle wrapper to $TARGET_GRADLE_VERSION with verified SHA-256",
                        "gradle-wrapper.properties (1.19.2)",
                        "gradle-$TARGET_GRADLE_VERSION-bin.zip ($TARGET_GRADLE_SHA256)",
                        Confidence.HIGH,
                        "fabric1192.gradle-wrapper",
                    )
                )
                accepted.add("fabric1192.gradle-wrapper")
                passWrites[wrapperProps.toAbsolutePath().normalize()] = updated
            }
        }

        // 2. gradle.properties
        val propsFile = root.resolve("gradle.properties")
        val yarnBuild = splitYarnBuild(parsedBuild, parsedSettings, buildFile, propsFile, refusals)
        if (propsFile.isRegularFile()) {
            val orig = propsFile.readText()
            val nl = if (orig.contains("\r\n")) "\r\n" else "\n"
            val updatedLines = orig.split(Regex("""\r?\n""")).toMutableList()
            var changed = false

            for (i in updatedLines.indices) {
                val line = updatedLines[i]
                val m = Regex("""^(\s*)([A-Za-z0-9_.-]+)(\s*=\s*)(.+?)\s*$""").matchEntire(line) ?: continue
                val indent = m.groupValues[1]
                val key = m.groupValues[2]
                val sep = m.groupValues[3]
                val oldVal = m.groupValues[4]

                val newVal: String? = when (key) {
                    "minecraft_version", "mc_version" -> "1.20.1"
                    "yarn_mappings", "yarn_version" -> sdk.targetYarnVersion
                    "yarn_build" -> yarnBuild
                    "loom_version" -> if (isPropertyReferenced("loom_version", parsedScripts)) TARGET_LOOM_VERSION else null
                    else -> {
                        if (key in minecraftVersionProps && "1.19" in oldVal && "1.20" !in oldVal) {
                            if (oldVal.trim() == "1.19.2") "1.20.1" else ">=1.20.1 <1.21"
                        } else {
                            val candidateMods = linkedSetOf<String>()
                            DEP_MOD_BY_PROP[key]?.let { modId ->
                                if (isPropertyReferenced(key, parsedScripts)) candidateMods.add(modId)
                            }
                            discoveredPropMods[key]?.let { candidateMods.addAll(it) }
                            when {
                                candidateMods.size > 1 -> {
                                    refusals.add(
                                        RuleRefusal(
                                            "fabric1192.gradle-properties",
                                            propsFile,
                                            i + 1,
                                            "[AMBIGUOUS_TARGET] Gradle property '$key' is shared across multiple distinct dependency mods: ${candidateMods.joinToString()}."
                                        )
                                    )
                                    null
                                }
                                candidateMods.size == 1 -> {
                                    val modId = candidateMods.single()
                                    sdk.targetModsById[modId]?.version ?: run {
                                        if (sdk.sdkPair != null) {
                                            refusals.add(
                                                RuleRefusal(
                                                    "fabric1192.gradle-properties",
                                                    propsFile,
                                                    i + 1,
                                                    "[MISSING_TARGET_SDK] Missing target SDK JAR for referenced property '$key' (mod id '$modId')."
                                                )
                                            )
                                        }
                                        null
                                    }
                                }
                                else -> null
                            }
                        }
                    }
                }
                if (newVal != null && newVal != oldVal) {
                    val rule = if (key == "yarn_build") "fabric1192.yarn-build" else "fabric1192.gradle-properties"
                    updatedLines[i] = "$indent$key$sep$newVal"
                    changes.add(
                        Change(
                            propsFile,
                            i + 1,
                            "Update gradle.properties '$key' from target SDK lock",
                            "$key=$oldVal",
                            "$key=$newVal",
                            Confidence.HIGH,
                            rule,
                        )
                    )
                    accepted.add(rule)
                    changed = true
                }
            }
            if (changed) {
                passWrites[propsFile.toAbsolutePath().normalize()] = updatedLines.joinToString(nl)
            }
        }

        // 3. settings.gradle / settings.gradle.kts
        val settingsFile = info.settingsGradleFile
        if (settingsFile != null && parsedSettings != null) {
            val updated = rewriteGradleScript(parsedSettings, settingsFile, includeBuildRules = false, changes, refusals, accepted)
            if (updated != parsedSettings.source) {
                passWrites[settingsFile.toAbsolutePath().normalize()] = updated
            }
        }

        // 4. build.gradle / build.gradle.kts
        val buildGradleFile = info.buildGradleFile
        if (buildGradleFile != null && parsedBuild != null) {
            val updated = rewriteGradleScript(parsedBuild, buildGradleFile, includeBuildRules = true, changes, refusals, accepted)
            if (updated != parsedBuild.source) {
                passWrites[buildGradleFile.toAbsolutePath().normalize()] = updated
                notes.add(ReportNote("Build", "Preserved sourceSets, publishing, LICENSE, excludes, and nested include declarations."))
            }
        }

        if (sdk.stageAcrossPasses) {
            if (passWrites.isNotEmpty()) sdk.stageWrites(root, passWrites)
            if (refusals.isNotEmpty()) sdk.recordRefusals(root, refusals.size)
        } else if (write && refusals.isEmpty()) {
            for ((target, content) in passWrites) {
                target.parent?.let { Files.createDirectories(it) }
                target.writeText(content)
            }
        }

        return PassResult(
            passName = name,
            changes = changes,
            notes = notes,
            refusals = refusals,
            acceptedMatches = accepted,
            registeredRuleIds = registeredRuleIds,
        )
    }

    private fun lineOf(text: String, offset: Int): Int {
        var line = 1
        val limit = offset.coerceIn(0, text.length)
        for (i in 0 until limit) {
            if (text[i] == '\n') line++
        }
        return line
    }

    private fun blockSegmentName(blockName: String): String = blockName.substringAfterLast('.')

    private fun stripStringDelimiters(tok: GradleDslToken): String? {
        if (tok.kind != GradleDslTokenKind.STRING) return null
        val delimLen = when (tok.quoteStyle) {
            GradleStringQuoteStyle.SINGLE, GradleStringQuoteStyle.DOUBLE -> 1
            GradleStringQuoteStyle.TRIPLE_SINGLE, GradleStringQuoteStyle.TRIPLE_DOUBLE -> 3
            null -> return null
        }
        return if (tok.text.length >= delimLen * 2) {
            tok.text.substring(delimLen, tok.text.length - delimLen)
        } else null
    }

    private fun isZeroArgCall(stmt: GradleDslStatement, methodName: String): Boolean =
        stmt.trailingBlock == null &&
            stmt.tokens.size == 3 &&
            stmt.tokens[0].kind == GradleDslTokenKind.IDENTIFIER && stmt.tokens[0].text == methodName &&
            stmt.tokens[1].kind == GradleDslTokenKind.LPAREN &&
            stmt.tokens[2].kind == GradleDslTokenKind.RPAREN

    private fun removalRangeForStatement(text: String, start: Int, end: Int): Pair<Int, Int> {
        var lineStart = start
        while (lineStart > 0 && text[lineStart - 1] != '\n' && text[lineStart - 1] != '\r') {
            lineStart--
        }
        var lineEnd = end
        while (lineEnd < text.length && text[lineEnd] != '\n' && text[lineEnd] != '\r') {
            lineEnd++
        }
        val beforeOnLine = text.substring(lineStart, start)
        val afterOnLine = text.substring(end, lineEnd)
        if (beforeOnLine.isBlank() && afterOnLine.trim().let { it.isEmpty() || it == ";" }) {
            var removeEnd = lineEnd
            if (removeEnd < text.length && text[removeEnd] == '\r') removeEnd++
            if (removeEnd < text.length && text[removeEnd] == '\n') removeEnd++
            return lineStart to removeEnd
        }
        var removeEnd = end
        while (removeEnd < lineEnd && (text[removeEnd] == ' ' || text[removeEnd] == '\t')) removeEnd++
        if (removeEnd < lineEnd && text[removeEnd] == ';') removeEnd++
        return start to removeEnd
    }

    private fun isArchiveTaskBlock(block: GradleDslBlock, headerTokens: List<GradleDslToken>, dialect: GradleDslDialect): Boolean {
        if (headerTokens.isEmpty()) return false
        if (block.ownerChain.any { blockSegmentName(it) in NON_ARCHIVE_ANCESTORS }) return false

        // 1. Simple or dotted archive task name: jar, tasks.jar, project.tasks.jar, sourcesJar, shadowJar, remapJar
        if (headerTokens.all { it.kind == GradleDslTokenKind.IDENTIFIER || it.kind == GradleDslTokenKind.DOT }) {
            val lastIdent = headerTokens.lastOrNull { it.kind == GradleDslTokenKind.IDENTIFIER }?.text
            if (lastIdent in ARCHIVE_TASK_NAMES) return true
        }

        // 2. task foo(type: Jar) / task(foo, type: Jar)
        if (headerTokens.first().kind == GradleDslTokenKind.IDENTIFIER && headerTokens.first().text == "task") {
            for (i in 0 until headerTokens.size - 2) {
                if (headerTokens[i].kind == GradleDslTokenKind.IDENTIFIER && headerTokens[i].text == "type" &&
                    headerTokens[i + 1].kind == GradleDslTokenKind.COLON &&
                    headerTokens[i + 2].kind == GradleDslTokenKind.IDENTIFIER && headerTokens[i + 2].text in ARCHIVE_CLASS_NAMES
                ) {
                    return true
                }
            }
        }

        // 3. tasks.withType(Jar) / tasks.withType<Jar>() / .configureEach / .all
        val withTypeIdx = headerTokens.indexOfFirst { it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "withType" }
        if (withTypeIdx >= 0) {
            val tail = headerTokens.subList(withTypeIdx + 1, headerTokens.size)
            if (tail.any { it.kind == GradleDslTokenKind.IDENTIFIER && it.text in ARCHIVE_CLASS_NAMES }) return true
        }

        // 4. tasks.named/getByName/findByName/register/create
        val taskCallIdx = headerTokens.indexOfFirst {
            it.kind == GradleDslTokenKind.IDENTIFIER && it.text in setOf("named", "getByName", "findByName", "register", "create")
        }
        if (taskCallIdx >= 0) {
            val callName = headerTokens[taskCallIdx].text
            val tail = headerTokens.subList(taskCallIdx + 1, headerTokens.size)
            if (tail.any { it.kind == GradleDslTokenKind.IDENTIFIER && it.text in ARCHIVE_CLASS_NAMES }) return true
            if (callName in setOf("named", "getByName", "findByName")) {
                val firstStr = tail.firstOrNull { it.kind == GradleDslTokenKind.STRING }?.unquotedLiteralOrNull(dialect)
                if (firstStr in ARCHIVE_TASK_NAMES) return true
            }
        }

        return false
    }

    /** A split Yarn coordinate is safe only when the numeric property has a single, proven consumer. */
    private fun splitYarnBuild(
        build: GradleDslDocument?,
        settings: GradleDslDocument?,
        file: Path,
        properties: Path,
        refusals: MutableList<RuleRefusal>,
    ): String? {
        if (build == null) return null
        val mappings = build.blocks("dependencies").flatMap { it.statements }.filter { it.callTarget == "mappings" }
        val candidate = mappings.firstOrNull { stmt ->
            stmt.tokens.any { it.kind == GradleDslTokenKind.STRING && it.hasInterpolation &&
                "net.fabricmc:yarn:" in it.text && "yarn_build" in it.text }
        } ?: return null

        fun reject(reason: String): String? {
            refusals.add(RuleRefusal("fabric1192.yarn-build", file, lineOf(build.source, candidate.startOffset), reason))
            return null
        }

        val tokens = candidate.tokens
        val coordinate = when {
            tokens.size == 2 -> tokens[1]
            tokens.size == 4 && tokens[1].kind == GradleDslTokenKind.LPAREN &&
                tokens[3].kind == GradleDslTokenKind.RPAREN -> tokens[2]
            else -> null
        }
        val expected = "net.fabricmc:yarn:\${project.minecraft_version}+build.\${project.yarn_build}:v2"
        if (mappings.size != 1 || candidate.trailingBlock != null || coordinate == null ||
            coordinate.quoteStyle != GradleStringQuoteStyle.DOUBLE || stripStringDelimiters(coordinate) != expected ||
            build.dialect != GradleDslDialect.GROOVY
        ) return reject("[AMBIGUOUS_TARGET] Expected one direct Groovy Yarn v2 mappings coordinate.")

        val key = Regex("""\byarn_build\b""")
        if (listOfNotNull(build, settings).any { doc ->
                doc.tokens.any { token ->
                    !(doc === build && token.span == coordinate.span) &&
                        (token.kind == GradleDslTokenKind.IDENTIFIER && token.text == "yarn_build" ||
                        token.kind == GradleDslTokenKind.STRING && key.containsMatchIn(token.text) &&
                            (token.hasInterpolation || token.unquotedLiteralOrNull(doc.dialect) == "yarn_build"))
                }
            }) return reject("[AMBIGUOUS_TARGET] yarn_build has another consumer or writer.")

        val lines = if (properties.isRegularFile()) properties.readText().lines() else emptyList()
        fun literal(name: String): String? {
            val definitions = lines.filter { Regex("""^\s*$name(?:[\s=:]|$)""").containsMatchIn(it) }
            val line = definitions.singleOrNull() ?: return null
            return Regex("""^\s*$name\s*=\s*(\S+)\s*$""").matchEntire(line)?.groupValues?.get(1)
        }
        val mc = literal("minecraft_version")
        val number = literal("yarn_build")
        val pair = sdk.sdkPair ?: return reject("[MISSING_TARGET_SDK] Split Yarn coordinates need a paired SDK lock.")
        val source = lockedBuild(pair.sourceClasspath, "1.19.2")
        val target = lockedBuild(pair.targetClasspath, "1.20.1")
        if (source == null || target == null) return reject("[MISSING_TARGET_SDK] Expected one Yarn v2 mapping per SDK.")
        if (mc == "1.20.1" && number == target) return null
        if (mc != "1.19.2" || number != source) {
            return reject("[AMBIGUOUS_TARGET] Split Yarn properties do not uniquely match the source SDK.")
        }
        return target
    }

    private fun lockedBuild(jars: List<Path>, version: String): String? {
        val pattern = Regex("""yarn-${Regex.escape(version)}\+build\.(\d+)-v2\.jar""")
        return jars.mapNotNull { pattern.matchEntire(it.fileName.toString())?.groupValues?.get(1) }.singleOrNull()
    }

    private fun isPropertyReferenced(key: String, scripts: List<GradleDslDocument>): Boolean {
        if (scripts.isEmpty()) return true
        val rx = Regex("""\b${Regex.escape(key)}\b""")
        return scripts.any { doc ->
            doc.tokens.any { tok ->
                when (tok.kind) {
                    GradleDslTokenKind.IDENTIFIER -> tok.text == key
                    GradleDslTokenKind.STRING -> rx.containsMatchIn(tok.text)
                    else -> false
                }
            }
        }
    }

    private fun extractPropertyNameFromVersionPlaceholder(oldVer: String): String? {
        val patterns = listOf(
            Regex("""^\$\{\s*(?:project\.|rootProject\.|settings\.)?([A-Za-z_][A-Za-z0-9_]*)\s*\}$"""),
            Regex("""^\$\{\s*(?:project\.|rootProject\.|settings\.)?(?:property|findProperty)\(\s*["']([A-Za-z_][A-Za-z0-9_]*)["']\s*\)\s*\}$"""),
            Regex("""^\$\{\s*(?:project|rootProject|settings)\[\s*["']([A-Za-z_][A-Za-z0-9_]*)["']\s*\]\s*\}$"""),
            Regex("""^\$(?:project\.)?([A-Za-z_][A-Za-z0-9_]*)$"""),
        )
        for (p in patterns) {
            val m = p.matchEntire(oldVer.trim())
            if (m != null) return m.groupValues[1]
        }
        return null
    }

    private fun discoverCoordPropertyMods(
        scripts: List<GradleDslDocument>,
    ): Map<String, Set<String>> {
        val out = linkedMapOf<String, MutableSet<String>>()
        for (doc in scripts) {
            for (strTok in dependencyStringTokens(doc)) {
                val raw = stripStringDelimiters(strTok) ?: continue
                for ((oldPrefix, modPair) in DEP_MOD_BY_COORD) {
                    if (!raw.startsWith(oldPrefix)) continue
                    val oldVer = raw.removePrefix(oldPrefix)
                    val propName = extractPropertyNameFromVersionPlaceholder(oldVer) ?: continue
                    out.getOrPut(propName) { linkedSetOf() }.add(modPair.first)
                }
            }
        }
        return out
    }

    private fun discoverMinecraftVersionProps(
        fmj: Path?,
        scripts: List<GradleDslDocument>,
    ): Set<String> {
        if (fmj == null || !fmj.isRegularFile()) return emptySet()
        val obj = runCatching { Json.parseToJsonElement(fmj.readText()).jsonObject }.getOrNull() ?: return emptySet()
        val depends = obj["depends"] as? JsonObject ?: return emptySet()
        val mcVal = (depends["minecraft"] as? JsonPrimitive)?.content ?: return emptySet()
        val m = Regex("""^\$\{([A-Za-z_][A-Za-z0-9_]*)\}$""").matchEntire(mcVal.trim()) ?: return emptySet()
        val key = m.groupValues[1]
        return if (isPropertyReferenced(key, scripts)) setOf(key) else emptySet()
    }

    private fun dependencyStringTokens(
        doc: GradleDslDocument,
    ): List<GradleDslToken> {
        val out = mutableListOf<GradleDslToken>()
        for (block in doc.allBlocks) {
            if (blockSegmentName(block.name) != "dependencies") continue
            for (stmt in block.statements) {
                for (tok in stmt.tokens) {
                    if (tok.kind == GradleDslTokenKind.STRING) out.add(tok)
                }
            }
        }
        return out
    }

    private fun rewriteGradleScript(
        doc: GradleDslDocument,
        file: Path,
        includeBuildRules: Boolean,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
        accepted: MutableList<String>,
    ): String {
        val edits = mutableListOf<GradleDslTextEdit>()
        collectLoomPluginEdits(doc, file, edits, changes, accepted)
        collectPerScopeJcenterEdits(doc, file, edits, changes, refusals, accepted)
        if (includeBuildRules) {
            collectRelease16Edits(doc, file, edits, changes, accepted)
            collectArchiveClassifierEdits(doc, file, edits, changes, accepted)
            collectLiteralSdkEdits(doc, file, edits, changes, refusals, accepted)
            collectDependencyCoordEdits(doc, file, edits, changes, refusals, accepted)
            collectRetiredRepoEdits(doc, file, edits, changes, accepted)
        }
        return GradleDslParser.applyEdits(doc.source, edits)
    }

    /**
     * Rewrites `id 'fabric-loom' version '...'` / `id("fabric-loom") version "..."` ONLY when
     * declared as a real statement directly inside top-level `plugins { ... }` or
     * `pluginManagement { plugins { ... } }` (never inside comments, strings, or assignments).
     */
    private fun collectLoomPluginEdits(
        doc: GradleDslDocument,
        file: Path,
        edits: MutableList<GradleDslTextEdit>,
        changes: MutableList<Change>,
        accepted: MutableList<String>,
    ) {
        val replacement = if (doc.dialect == GradleDslDialect.KOTLIN) {
            """id("$TARGET_LOOM_PLUGIN") version "$TARGET_LOOM_VERSION""""
        } else {
            "id '$TARGET_LOOM_PLUGIN' version '$TARGET_LOOM_VERSION'"
        }
        val pluginBlocks = doc.blocks("plugins") + doc.blocks("pluginManagement", "plugins")
        for (block in pluginBlocks) {
            for (stmt in block.statements) {
                if (stmt.statementKind != GradleDslStatementKind.CALL) continue
                val span = matchLoomPluginDeclaration(stmt.tokens, doc.dialect) ?: continue
                val before = doc.source.substring(span.first, span.second)
                if (before == replacement) continue
                edits.add(GradleDslTextEdit(span.first, span.second, replacement))
                changes.add(
                    Change(
                        file,
                        lineOf(doc.source, span.first),
                        "Update Fabric Loom plugin to $TARGET_LOOM_PLUGIN $TARGET_LOOM_VERSION",
                        before,
                        replacement,
                        Confidence.HIGH,
                        "fabric1192.loom-plugin",
                    )
                )
                accepted.add("fabric1192.loom-plugin")
            }
        }
    }

    private fun matchLoomPluginDeclaration(stmt: List<GradleDslToken>, dialect: GradleDslDialect): Pair<Int, Int>? {
        if (stmt.size < 4) return null
        var idx = 0
        if (stmt[idx].kind != GradleDslTokenKind.IDENTIFIER || stmt[idx].text != "id") return null
        val startOffset = stmt[idx].startOffset
        idx++

        val idHasParen = idx < stmt.size && stmt[idx].kind == GradleDslTokenKind.LPAREN
        if (idHasParen) idx++
        if (idx >= stmt.size || stmt[idx].unquotedLiteralOrNull(dialect) != TARGET_LOOM_PLUGIN) return null
        idx++
        if (idHasParen) {
            if (idx >= stmt.size || stmt[idx].kind != GradleDslTokenKind.RPAREN) return null
            idx++
        }

        if (idx < stmt.size && stmt[idx].kind == GradleDslTokenKind.DOT) idx++
        if (idx >= stmt.size || stmt[idx].kind != GradleDslTokenKind.IDENTIFIER || stmt[idx].text != "version") return null
        idx++

        val verHasParen = idx < stmt.size && stmt[idx].kind == GradleDslTokenKind.LPAREN
        if (verHasParen) idx++
        // Only rewrite explicit non-interpolated string-literal Loom versions (property references stay via gradle.properties)
        if (idx >= stmt.size || stmt[idx].unquotedLiteralOrNull(dialect) == null) return null
        var endOffset = stmt[idx].endOffset
        idx++
        if (verHasParen) {
            if (idx >= stmt.size || stmt[idx].kind != GradleDslTokenKind.RPAREN) return null
            endOffset = stmt[idx].endOffset
            idx++
        }

        // Allow optional trailing `apply false` / `apply(false)` / `.apply(false)` without touching it
        if (idx < stmt.size) {
            var rem = idx
            if (stmt[rem].kind == GradleDslTokenKind.DOT) rem++
            if (rem >= stmt.size || stmt[rem].kind != GradleDslTokenKind.IDENTIFIER || stmt[rem].text != "apply") {
                return null
            }
        }
        return startOffset to endOffset
    }

    /**
     * Migrates removed Gradle 8 `jcenter()` independently per `repositories { ... }` block scope
     * (never conflating `buildscript.repositories`, `pluginManagement.repositories`,
     * `dependencyResolutionManagement.repositories`, or project `repositories`).
     */
    private fun collectPerScopeJcenterEdits(
        doc: GradleDslDocument,
        file: Path,
        edits: MutableList<GradleDslTextEdit>,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
        accepted: MutableList<String>,
    ) {
        for (block in doc.allBlocks) {
            if (blockSegmentName(block.name) != "repositories") continue
            val parentName = block.ownerChain.dropLast(1).lastOrNull()?.let(::blockSegmentName)
            if (parentName == "publishing") continue

            // Fail closed on custom `jcenter { ... }` configuration closures inside a repositories block
            for (child in block.childBlocks) {
                if (blockSegmentName(child.name) == "jcenter") {
                    refusals.add(
                        RuleRefusal(
                            "fabric1192.gradle-8-compat",
                            file,
                            lineOf(doc.source, child.headerStartOffset),
                            "[NON_LOSSLESS_FEATURE] Custom jcenter { ... } configuration closure cannot be losslessly replaced with mavenCentral()."
                        )
                    )
                }
            }

            var hasMavenCentralInThisScope =
                block.statements.any { isZeroArgCall(it, "mavenCentral") } ||
                    block.childBlocks.any { blockSegmentName(it.name) == "mavenCentral" }

            for (stmt in block.statements) {
                if (!isZeroArgCall(stmt, "jcenter")) continue
                val line = lineOf(doc.source, stmt.startOffset)
                if (hasMavenCentralInThisScope) {
                    val (rmStart, rmEnd) = removalRangeForStatement(doc.source, stmt.startOffset, stmt.endOffset)
                    edits.add(GradleDslTextEdit(rmStart, rmEnd, ""))
                    changes.add(
                        Change(
                            file,
                            line,
                            "Remove redundant Gradle 8 jcenter() repository declaration (mavenCentral() already present in same repositories scope)",
                            "jcenter()",
                            "(removed; mavenCentral() present in same scope)",
                            Confidence.HIGH,
                            "fabric1192.gradle-8-compat",
                        )
                    )
                } else {
                    edits.add(GradleDslTextEdit(stmt.startOffset, stmt.endOffset, "mavenCentral()"))
                    hasMavenCentralInThisScope = true
                    changes.add(
                        Change(
                            file,
                            line,
                            "Replace removed Gradle 8 jcenter() repository declaration with mavenCentral()",
                            "jcenter()",
                            "mavenCentral()",
                            Confidence.HIGH,
                            "fabric1192.gradle-8-compat",
                        )
                    )
                }
                accepted.add("fabric1192.gradle-8-compat")
            }
        }
    }

    /**
     * Rewrites `options.release = 16` / `options.release.set(16)` -> `17` strictly on code tokens
     * (never inside comments or string literals).
     */
    private fun collectRelease16Edits(
        doc: GradleDslDocument,
        file: Path,
        edits: MutableList<GradleDslTextEdit>,
        changes: MutableList<Change>,
        accepted: MutableList<String>,
    ) {
        val codeTokens = doc.tokens.filterNot { it.isTrivia || it.kind == GradleDslTokenKind.NEWLINE }
        var i = 0
        while (i + 4 < codeTokens.size) {
            if (codeTokens[i].kind == GradleDslTokenKind.IDENTIFIER && codeTokens[i].text == "options" &&
                codeTokens[i + 1].kind == GradleDslTokenKind.DOT &&
                codeTokens[i + 2].kind == GradleDslTokenKind.IDENTIFIER && codeTokens[i + 2].text == "release"
            ) {
                if (codeTokens[i + 3].kind == GradleDslTokenKind.ASSIGN &&
                    codeTokens[i + 4].kind == GradleDslTokenKind.NUMBER && codeTokens[i + 4].text == "16"
                ) {
                    val numTok = codeTokens[i + 4]
                    val before = doc.source.substring(codeTokens[i].startOffset, numTok.endOffset)
                    edits.add(GradleDslTextEdit(numTok.startOffset, numTok.endOffset, "17"))
                    changes.add(
                        Change(
                            file,
                            lineOf(doc.source, numTok.startOffset),
                            "Update JavaCompile options.release from 16 to 17 for Minecraft 1.20.1",
                            before,
                            before.dropLast(2) + "17",
                            Confidence.HIGH,
                            "fabric1192.gradle-8-compat",
                        )
                    )
                    accepted.add("fabric1192.gradle-8-compat")
                    i += 5
                    continue
                }
                if (i + 7 < codeTokens.size &&
                    codeTokens[i + 3].kind == GradleDslTokenKind.DOT &&
                    codeTokens[i + 4].kind == GradleDslTokenKind.IDENTIFIER && codeTokens[i + 4].text == "set" &&
                    codeTokens[i + 5].kind == GradleDslTokenKind.LPAREN &&
                    codeTokens[i + 6].kind == GradleDslTokenKind.NUMBER && codeTokens[i + 6].text == "16" &&
                    codeTokens[i + 7].kind == GradleDslTokenKind.RPAREN
                ) {
                    val numTok = codeTokens[i + 6]
                    val before = doc.source.substring(codeTokens[i].startOffset, codeTokens[i + 7].endOffset)
                    edits.add(GradleDslTextEdit(numTok.startOffset, numTok.endOffset, "17"))
                    changes.add(
                        Change(
                            file,
                            lineOf(doc.source, numTok.startOffset),
                            "Update JavaCompile options.release from 16 to 17 for Minecraft 1.20.1",
                            before,
                            before.replace("16", "17"),
                            Confidence.HIGH,
                            "fabric1192.gradle-8-compat",
                        )
                    )
                    accepted.add("fabric1192.gradle-8-compat")
                    i += 8
                    continue
                }
            }
            i++
        }
    }

    /**
     * Rewrites removed Gradle 8 `classifier = ...` -> `archiveClassifier.set(...)` ONLY directly
     * inside proven archive task blocks (`jar`, `sourcesJar`, `shadowJar`, `remapJar`,
     * `tasks.withType(Jar)`, `task foo(type: Jar)`, etc.) — never inside `ext { ... }`,
     * `publishing { ... }`, comments, or strings.
     */
    private fun collectArchiveClassifierEdits(
        doc: GradleDslDocument,
        file: Path,
        edits: MutableList<GradleDslTextEdit>,
        changes: MutableList<Change>,
        accepted: MutableList<String>,
    ) {
        for (ownerStmt in doc.allStatements) {
            val block = ownerStmt.trailingBlock ?: continue
            if (!isArchiveTaskBlock(block, ownerStmt.tokens, doc.dialect)) continue
            for (stmt in block.statements) {
                if (stmt.statementKind != GradleDslStatementKind.ASSIGNMENT) continue
                if (stmt.assignmentTarget != "classifier" || stmt.trailingBlock != null) continue
                val valueSpan = stmt.assignmentValueSpan ?: continue
                val rhsText = valueSpan.slice(doc.source)
                val before = stmt.span.slice(doc.source)
                val replacement = "archiveClassifier.set($rhsText)"
                edits.add(GradleDslTextEdit(stmt.startOffset, stmt.endOffset, replacement))
                changes.add(
                    Change(
                        file,
                        lineOf(doc.source, stmt.startOffset),
                        "Migrate removed Gradle archive task classifier property to archiveClassifier.set(...)",
                        before,
                        replacement,
                        Confidence.HIGH,
                        "fabric1192.gradle-8-compat",
                    )
                )
                accepted.add("fabric1192.gradle-8-compat")
            }
        }
    }

    /** Gradle properties cannot retarget a dependency whose version is written directly in the DSL. */
    private fun collectLiteralSdkEdits(
        doc: GradleDslDocument,
        file: Path,
        edits: MutableList<GradleDslTextEdit>,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
        accepted: MutableList<String>,
    ) {
        val rule = "fabric1192.literal-sdk-coordinate"
        val dependencies = doc.blocks("dependencies").flatMap { it.statements }
        for ((configuration, prefix) in mapOf("minecraft" to "com.mojang:minecraft:", "mappings" to "net.fabricmc:yarn:")) {
            val calls = dependencies.filter { it.callTarget == configuration }
            for (call in calls) {
                val tokens = call.tokens
                val token = tokens.firstOrNull {
                    stripStringDelimiters(it)?.startsWith("${prefix}1.19") == true
                } ?: continue
                val line = lineOf(doc.source, token.startOffset)
                fun reject(reason: String) {
                    refusals.add(RuleRefusal(rule, file, line, reason))
                }
                val direct = tokens.size == 2 && tokens[1] === token && doc.dialect == GradleDslDialect.GROOVY ||
                    tokens.size == 4 && tokens[1].kind == GradleDslTokenKind.LPAREN &&
                    tokens[2] === token && tokens[3].kind == GradleDslTokenKind.RPAREN
                if (!direct || call.trailingBlock != null || calls.size != 1 || token.hasInterpolation) {
                    reject("[AMBIGUOUS_TARGET] Expected one direct literal $configuration dependency.")
                    continue
                }
                val pair = sdk.sdkPair
                val source = pair?.let { lockedBuild(it.sourceClasspath, "1.19.2") }
                val target = pair?.let { lockedBuild(it.targetClasspath, "1.20.1") }
                if (source == null || target == null) {
                    reject("[MISSING_TARGET_SDK] Literal $configuration needs a unique Yarn v2 lock on both SDKs.")
                    continue
                }
                val yarn = configuration == "mappings"
                val before = prefix + if (yarn) "1.19.2+build.$source:v2" else "1.19.2"
                val after = prefix + if (yarn) "1.20.1+build.$target:v2" else "1.20.1"
                if (stripStringDelimiters(token) != before) {
                    reject("[AMBIGUOUS_TARGET] Literal $configuration does not match the source SDK.")
                    continue
                }
                edits.add(GradleDslTextEdit(token.startOffset, token.endOffset, token.text.replace(before, after)))
                changes.add(Change(file, line, "Retarget locked $configuration dependency", before, after, Confidence.HIGH, rule))
                accepted.add(rule)
            }
        }
    }

    private fun collectDependencyCoordEdits(
        doc: GradleDslDocument,
        file: Path,
        edits: MutableList<GradleDslTextEdit>,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
        accepted: MutableList<String>,
    ) {
        for (strTok in dependencyStringTokens(doc)) {
            val raw = stripStringDelimiters(strTok) ?: continue
            val quote = when (strTok.quoteStyle) {
                GradleStringQuoteStyle.TRIPLE_DOUBLE -> "\"\"\""
                GradleStringQuoteStyle.TRIPLE_SINGLE -> "'''"
                GradleStringQuoteStyle.DOUBLE -> "\""
                GradleStringQuoteStyle.SINGLE -> "'"
                null -> continue
            }
            for ((oldPrefix, modPair) in DEP_MOD_BY_COORD) {
                if (!raw.startsWith(oldPrefix)) continue
                val (modId, newGroupArt) = modPair
                val oldVer = raw.removePrefix(oldPrefix)
                val line = lineOf(doc.source, strTok.startOffset)
                if (oldVer.startsWith("\${") || oldVer.startsWith("$")) {
                    if (newGroupArt != oldPrefix.removeSuffix(":")) {
                        val replacement = "$quote$newGroupArt:$oldVer$quote"
                        edits.add(GradleDslTextEdit(strTok.startOffset, strTok.endOffset, replacement))
                        changes.add(
                            Change(
                                file,
                                line,
                                "Retarget Maven artifact coordinate for $modId to 1.20.1",
                                strTok.text,
                                replacement,
                                Confidence.HIGH,
                                "fabric1192.dependency-coord",
                            )
                        )
                        accepted.add("fabric1192.dependency-coord")
                    }
                    break
                }
                val targetMod = sdk.targetModsById[modId]
                if (targetMod == null) {
                    if (sdk.sdkPair != null) {
                        refusals.add(
                            RuleRefusal(
                                "fabric1192.dependency-coord",
                                file,
                                line,
                                "[MISSING_TARGET_SDK] Missing target SDK JAR for dependency coordinate '$oldPrefix$oldVer' (mod id '$modId')."
                            )
                        )
                    }
                    break
                }
                val replacement = "$quote$newGroupArt:${targetMod.version}$quote"
                if (replacement != strTok.text) {
                    edits.add(GradleDslTextEdit(strTok.startOffset, strTok.endOffset, replacement))
                    changes.add(
                        Change(
                            file,
                            line,
                            "Update hardcoded dependency coordinate for $modId from target SDK lock",
                            strTok.text,
                            replacement,
                            Confidence.HIGH,
                            "fabric1192.dependency-coord",
                        )
                    )
                    accepted.add("fabric1192.dependency-coord")
                }
                break
            }
        }
    }

    private fun collectRetiredRepoEdits(
        doc: GradleDslDocument,
        file: Path,
        edits: MutableList<GradleDslTextEdit>,
        changes: MutableList<Change>,
        accepted: MutableList<String>,
    ) {
        val retiredRepos = listOf(
            "https://ladysnake.jfrog.io/artifactory/mods" to "https://maven.ladysnake.org/releases",
        )
        val seen = hashSetOf<Int>()
        for (block in doc.allBlocks) {
            if (block.ownerChain.none { blockSegmentName(it) == "repositories" }) continue
            for (tok in doc.tokens) {
                if (tok.kind != GradleDslTokenKind.STRING) continue
                if (tok.startOffset < block.bodyStartOffset || tok.endOffset > block.bodyEndOffset) continue
                if (!seen.add(tok.startOffset)) continue
                for ((oldUrl, newUrl) in retiredRepos) {
                    if (oldUrl in tok.text) {
                        val replacement = tok.text.replace(oldUrl, newUrl)
                        edits.add(GradleDslTextEdit(tok.startOffset, tok.endOffset, replacement))
                        changes.add(
                            Change(
                                file,
                                lineOf(doc.source, tok.startOffset),
                                "Update retired Maven repository URL $oldUrl -> $newUrl",
                                oldUrl,
                                newUrl,
                                Confidence.HIGH,
                                "fabric1192.dependency-coord",
                            )
                        )
                        accepted.add("fabric1192.dependency-coord")
                        break
                    }
                }
            }
        }
    }
}
