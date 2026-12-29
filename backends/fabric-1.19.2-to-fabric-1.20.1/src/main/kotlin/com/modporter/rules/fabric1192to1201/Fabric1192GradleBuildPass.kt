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
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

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

        private val PROPERTY_ACCESSORS = setOf(
            "property", "findProperty", "hasProperty", "getProperty", "setProperty", "gradleProperty",
            "getProperties", "properties", "getAt", "putAt", "extraProperties",
        )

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

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false).forReport(projectDir)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true).forReport(projectDir)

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
            val wrapper = Fabric1192Properties(orig)
            val checksum = "distributionSha256Sum"
            if (wrapper.index("distributionUrl") == null ||
                checksum in wrapper.effective && wrapper.index(checksum) == null
            ) {
                refusals.add(RuleRefusal("fabric1192.gradle-wrapper", wrapperProps, 1,
                    "[AMBIGUOUS_TARGET] Expected unique Gradle wrapper properties."))
            } else {
                wrapper.update("distributionUrl", "https\\://services.gradle.org/distributions/gradle-$TARGET_GRADLE_VERSION-bin.zip")
                if (checksum in wrapper.effective) wrapper.update(checksum, TARGET_GRADLE_SHA256)
            }
            var updated = wrapper.render()
            if (checksum !in wrapper.effective) {
                val nl = if (updated.contains("\r\n")) "\r\n" else "\n"
                if (!updated.endsWith("\n")) updated += nl
                updated += "$checksum=$TARGET_GRADLE_SHA256$nl"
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
        val props = Fabric1192Properties(if (propsFile.isRegularFile()) propsFile.readText() else "")
        val yarnBuild = splitYarnBuild(parsedBuild, parsedSettings, buildFile, props, refusals)
        if (propsFile.isRegularFile()) {
            var changed = false
            for ((key, oldVal) in props.effective.toSortedMap()) {
                val i = props.index(key) ?: -1
                val newVal: String? = when (key) {
                    "minecraft_version", "mc_version" -> "1.20.1"
                    "yarn_mappings", "yarn_version" -> {
                        if (sdk.sdkPair != null && isPropertyReferenced(key, parsedScripts) &&
                            (sdk.sourceYarnBuild == null || sdk.targetYarnBuild == null)
                        ) {
                            refusals.add(RuleRefusal("fabric1192.gradle-properties", propsFile, maxOf(1, i + 1),
                                "[MISSING_TARGET_SDK] Expected authenticated Yarn mappings in both SDKs."))
                        }
                        sdk.targetYarnVersion
                    }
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
                                            maxOf(1, i + 1),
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
                                                    maxOf(1, i + 1),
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
                    if (i < 0) {
                        refusals.add(RuleRefusal(rule, propsFile, 1, "[AMBIGUOUS_TARGET] Expected one literal assignment for '$key'."))
                        continue
                    }
                    props.update(key, newVal)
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
                passWrites[propsFile.toAbsolutePath().normalize()] = props.render()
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
            notes.addAll(sdk.install.publish(root, passWrites))
        }

        return PassResult(
            passName = name,
            changes = sdk.reportChanges(root, changes, write, refusals.isNotEmpty()),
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
        properties: Fabric1192Properties,
        refusals: MutableList<RuleRefusal>,
    ): String? {
        if (build == null) return null
        val mappings = build.blocks("dependencies").flatMap { it.statements }.filter { it.callTarget == "mappings" }
        val candidate = mappings.firstOrNull { stmt ->
            stmt.tokens.any { it.kind == GradleDslTokenKind.STRING && it.hasInterpolation &&
                "net.fabricmc:yarn:" in it.text && ("yarn_build" in it.text || "+build." in it.text) } ||
                "yarn_build" in properties.effective && stmt.tokens.any { it.text in PROPERTY_ACCESSORS }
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

        if (listOfNotNull(build, settings).any { doc ->
                hasOtherYarnAccess(doc, if (doc === build) coordinate else null)
            }) return reject("[AMBIGUOUS_TARGET] Another or unresolved Gradle property consumer can read or shadow yarn_build.")

        val mc = properties.literal("minecraft_version")
        val number = properties.literal("yarn_build")
        val source = sdk.sourceYarnBuild
        val target = sdk.targetYarnBuild
        if (source == null || target == null) return reject("[MISSING_TARGET_SDK] Expected one Yarn v2 mapping per SDK.")
        if (mc == "1.20.1" && number == target) return null
        if (mc != "1.19.2" || number != source) {
            return reject("[AMBIGUOUS_TARGET] Split Yarn properties do not uniquely match the source SDK.")
        }
        return target
    }

    private fun expression(value: String, dialect: GradleDslDialect): GradleDslDocument =
        GradleDslParser.parse(value.removePrefix("$").removeSurrounding("{", "}"), dialect)

    /** Only a provably distinct literal property key is independent of the split build.
     * This includes readers inside string templates, which are opaque outer tokens. */
    private fun hasOtherYarnAccess(doc: GradleDslDocument, allowed: GradleDslToken?): Boolean {
        if (!doc.isBalanced) return true
        val tokens = doc.tokens.filterNot { it.isTrivia || it.kind == GradleDslTokenKind.NEWLINE }
        for ((i, token) in tokens.withIndex()) {
            if (token === allowed) continue
            if (token.kind == GradleDslTokenKind.STRING) {
                if (token.unquotedLiteralOrNull(doc.dialect) == "yarn_build") return true
                if (token.hasInterpolation && tokens.getOrNull(i - 1)?.kind in
                    setOf(GradleDslTokenKind.DOT, GradleDslTokenKind.SAFE_DOT)) return true
                if (token.interpolations.any { hasOtherYarnAccess(expression(it.slice(doc.source), doc.dialect), null) }) return true
            }
            if (token.kind != GradleDslTokenKind.IDENTIFIER) continue
            val next = tokens.getOrNull(i + 1)
            if (token.text == "yarn_build" || token.text == "minecraft_version" &&
                next?.kind in setOf(GradleDslTokenKind.ASSIGN, GradleDslTokenKind.COMPOUND_ASSIGN)) return true
            val index = token.text in setOf("project", "rootProject", "settings", "ext", "extra") &&
                next?.kind == GradleDslTokenKind.LBRACKET
            if (token.text !in PROPERTY_ACCESSORS && !index) continue
            if (!index && next?.kind != GradleDslTokenKind.LPAREN) return true
            val key = tokens.getOrNull(i + 2)?.unquotedLiteralOrNull(doc.dialect) ?: return true
            val close = if (index) GradleDslTokenKind.RBRACKET else GradleDslTokenKind.RPAREN
            if (tokens.getOrNull(i + 3)?.kind != close || key in setOf("yarn_build", "minecraft_version")) return true
        }
        return false
    }

    private fun isPropertyReferenced(key: String, scripts: List<GradleDslDocument>): Boolean {
        fun references(doc: GradleDslDocument): Boolean = doc.tokens.any { token ->
            token.kind == GradleDslTokenKind.IDENTIFIER && token.text == key ||
                token.unquotedLiteralOrNull(doc.dialect) == key ||
                token.interpolations.any { references(expression(it.slice(doc.source), doc.dialect)) }
        }
        return scripts.isEmpty() || scripts.any(::references)
    }

    private fun propertyName(value: String, dialect: GradleDslDialect): String? {
        if (!value.startsWith('$')) return null
        val doc = expression(value, dialect)
        if (!doc.isBalanced) return null
        val tokens = doc.tokens.filterNot { it.isTrivia }
        val qualified = tokens.firstOrNull()?.text in setOf("project", "rootProject", "settings")
        val body = when {
            qualified && tokens.getOrNull(1)?.kind == GradleDslTokenKind.DOT -> tokens.drop(2)
            qualified && tokens.getOrNull(1)?.kind == GradleDslTokenKind.LBRACKET -> tokens.drop(1)
            else -> tokens
        }
        if (body.size == 1 && body.first().kind == GradleDslTokenKind.IDENTIFIER) return body.first().text
        if (body.size == 3 && body.first().kind == GradleDslTokenKind.LBRACKET &&
            body.last().kind == GradleDslTokenKind.RBRACKET
        ) return body[1].unquotedLiteralOrNull(dialect)
        if (body.size == 4 && body.first().text in setOf("property", "findProperty") &&
            body[1].kind == GradleDslTokenKind.LPAREN && body.last().kind == GradleDslTokenKind.RPAREN
        ) return body[2].unquotedLiteralOrNull(dialect)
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
                    if (strTok.interpolations.singleOrNull()?.slice(doc.source) != oldVer) continue
                    val propName = propertyName(oldVer, doc.dialect) ?: continue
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
        val key = mcVal.trim().removeSurrounding("\${", "}")
        if (key == mcVal.trim() || key.isEmpty() || key.any { !it.isLetterOrDigit() && it != '_' }) return emptySet()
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
        if (!doc.isBalanced) {
            refusals.add(RuleRefusal("fabric1192.gradle-8-compat", file, 1, "[AMBIGUOUS_TARGET] Unbalanced Gradle script."))
            return doc.source
        }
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
        val updated = GradleDslParser.applyEdits(doc.source, edits)
        if (!GradleDslParser.parse(updated, doc.dialect).isBalanced) {
            refusals.add(RuleRefusal("fabric1192.gradle-8-compat", file, 1, "[AMBIGUOUS_TARGET] Unbalanced Gradle edit."))
        }
        return updated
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
                val source = sdk.sourceYarnBuild
                val target = sdk.targetYarnBuild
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
