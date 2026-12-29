package com.modporter.rules.fabric1201to1192

import com.modporter.core.pipeline.ProjectFileJournal
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslDocument
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatementKind
import com.modporter.core.pipeline.GradleDslTextEdit
import com.modporter.core.pipeline.GradleDslToken
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.core.pipeline.GradleStringQuoteStyle
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.path.isRegularFile

/**
 * Backports Yarn Fabric 1.20.1 Gradle/Loom/resources/datapacks to Yarn Fabric 1.19.2
 * (Gradle 8.10.2, fabric-loom 1.8.13, Java 17, Loader 0.16.10, Yarn 1.19.2+build.28).
 * Explicitly refuses officialMojangMappings, missing 1.19.2 SDK dependencies, opaque Modrinth
 * coordinates, and 1.19.4+/1.20.1-only datapack formats (smithing templates, damage_type, trims).
 */
internal class Fabric1201To1192GradleBuildPass(
    private val sdk: Fabric1201To1192SdkContext,
) : Pass {
    override val name = "Fabric 1.20.1 -> 1.19.2 Gradle & Resources"
    override val order = 10
    override val migratesBuildRoot = true

    override val registeredRuleIds = setOf(
        Fabric1201To1192ProjectLayout.SOURCE_ROOTS,
        "fabric.b1201.gradle-wrapper",
        "fabric.b1201.loom-plugin",
        "fabric.b1201.java-release",
        "fabric.b1201.gradle-properties",
        "fabric.b1201.dependency-coord",
        "fabric.b1201.fabric-mod-json",
        "fabric.b1201.mixin-compat-level",
        "fabric.b1201.loom-refmap",
        "fabric.b1201.pack-mcmeta",
        "fabric.b1201.datapack-loot-alternative",
        "fabric.b1201.datapack-weather-duration",
        "fabric.b1201.refuse-unsupported-1201-datapack",
    )

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private val prettyJson = Json { prettyPrint = true; prettyPrintIndent = "  " }

    companion object {
        const val TARGET_GRADLE_VERSION = "8.10.2"
        const val TARGET_GRADLE_SHA256 = "31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26"
        const val TARGET_LOOM_PLUGIN = "fabric-loom"
        const val TARGET_LOOM_VERSION = "1.8.13"
        const val TARGET_JAVA = 17

        private val DEP_MOD_BY_PROP = mapOf(
            "fabric_version" to "fabric-api",
            "fabric_api_version" to "fabric-api",
            "fabricApiVersion" to "fabric-api",
            "loader_version" to "fabricloader",
            "fabric_loader_version" to "fabricloader",
            "loaderVersion" to "fabricloader",
            "modmenu_version" to "modmenu",
            "mod_menu_version" to "modmenu",
            "modMenuVersion" to "modmenu",
            "cloth_version" to "cloth-config",
            "cloth_config_version" to "cloth-config",
            "clothconfig_version" to "cloth-config",
            "clothConfigVersion" to "cloth-config",
            "jei_version" to "jei",
            "rei_version" to "roughlyenoughitems",
            "architectury_version" to "architectury",
            "arch_version" to "architectury",
            "reach_entity_attributes_version" to "reach-entity-attributes",
        )

        private val DEP_MOD_BY_COORD = listOf(
            "mezz.jei:jei-1.20.1-fabric:" to ("jei" to "mezz.jei:jei-1.19.2-fabric"),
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
        )

        private val WEATHER_DURATION_RX = Regex(
            """(?m)^([ \t]*(?:minecraft:)?weather[ \t]+(?:clear|rain|thunder))[ \t]+([0-9]{1,7})s[ \t]*(?=\r?$)"""
        )

        private val UNSUPPORTED_1201_DATAPACK_DIRS = setOf(
            "damage_type",
            "trim_pattern",
            "trim_material",
        )

        private val LOOM_PLUGIN_IDS = setOf(
            "fabric-loom",
            "net.fabricmc.fabric-loom",
            "net.fabricmc.fabric-loom-remap",
        )

        private val ALL_DEP_CONFIGS = setOf(
            "minecraft",
            "mappings",
            "modImplementation",
            "modApi",
            "modCompileOnly",
            "modRuntimeOnly",
            "modLocalRuntime",
            "implementation",
            "api",
            "compileOnly",
            "runtimeOnly",
            "include",
            "annotationProcessor",
            "compileOnlyApi",
        )

        private val MODRINTH_REFUSAL_CONFIGS = setOf(
            "modImplementation",
            "modApi",
            "modCompileOnly",
            "modRuntimeOnly",
            "modLocalRuntime",
            "implementation",
            "api",
            "compileOnly",
            "runtimeOnly",
            "include",
        )

        private val EXTERNAL_FABRIC_DEP_CONFIGS = setOf(
            "modImplementation",
            "modApi",
            "modCompileOnly",
            "modRuntimeOnly",
            "include",
        )

        private val HARD_MC_COORD_RX = Regex("""^com\.mojang:minecraft:1\.20(?:\.[0-9]+)?$""")
        private val HARD_YARN_COORD_RX = Regex("""^net\.fabricmc:yarn:1\.20[^'"]+:v2$""")
        private val LEGACY_SHADOW_VER_RX = Regex("""^[0-7]\.""")
        private val COORD_LIT_RX = Regex("""^([^'"\s:]+):([^'"\s:]+):([^'"\s]+)$""")
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric1201To1192ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.20.1" &&
            context.target.platform == "fabric@1.19.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, analyze = true)
    override fun apply(projectDir: Path): PassResult = execute(projectDir, analyze = false)

    private fun execute(projectDir: Path, analyze: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = try {
            Fabric1201To1192ProjectLayout.inspect(root, sdk.inputs(root))
        } catch (invalid: Fabric1201To1192ProjectLayout.UnsupportedRoots) {
            return invalid.refuse(this, sdk)
        }
        val changes = mutableListOf<Change>()
        val execution = RuleExecution()
        val pendingWrites = linkedMapOf<Path, String>()

        if (info.mappingMode != Fabric1201To1192ProjectLayout.MappingMode.YARN) {
            val bf = info.buildGradlePath ?: root.resolve("build.gradle")
            execution.match("fabric.b1201.loom-plugin", bf, 1).refuse(
                "[UNSUPPORTED_LOADER_API] This Yarn 1.20.1 -> 1.19.2 backport does not accept officialMojangMappings inputs."
            )
            return sdk.stage(
                execution.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds)).relativeLocations(root),
                emptyMap(),
                analyze,
            )
        }

        val targetYarn = sdk.targetYarnVersion
        if (targetYarn == null) {
            execution.match("fabric.b1201.dependency-coord", info.buildGradlePath ?: root.resolve("build.gradle"), 1).refuse(
                "[MISSING_TARGET_SDK] Expected one verified Yarn 1.19.2 build with intermediary to named Tiny v2 mappings."
            )
            return sdk.stage(
                execution.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds)).relativeLocations(root),
                emptyMap(),
                analyze,
            )
        }

        // 1. gradle-wrapper.properties -> Gradle 8.10.2 (pinned SHA-256)
        val wrapperProps = ProjectFileJournal.child(root, "gradle/wrapper/gradle-wrapper.properties")
        if (wrapperProps.isRegularFile()) {
            val orig = sdk.originalText(wrapperProps)
            var updated = Regex("""(?m)^(distributionUrl\s*=\s*).*$""").replace(orig) { m ->
                "${m.groupValues[1]}https\\://services.gradle.org/distributions/gradle-$TARGET_GRADLE_VERSION-bin.zip"
            }
            val shaRx = Regex("""(?m)^distributionSha256Sum\s*=.*$""")
            updated = if (shaRx.containsMatchIn(updated)) {
                shaRx.replace(updated, "distributionSha256Sum=$TARGET_GRADLE_SHA256")
            } else {
                val nl = if (updated.contains("\r\n")) "\r\n" else "\n"
                updated.trimEnd() + "${nl}distributionSha256Sum=$TARGET_GRADLE_SHA256$nl"
            }
            if (updated != orig) {
                changes.add(Change(wrapperProps, 1, "Pin Gradle wrapper to $TARGET_GRADLE_VERSION for Fabric 1.19.2", "gradle-wrapper.properties (1.20.1)", "gradle-$TARGET_GRADLE_VERSION-bin.zip", Confidence.HIGH, "fabric.b1201.gradle-wrapper"))
                execution.match("fabric.b1201.gradle-wrapper", wrapperProps, 1).accept()
                pendingWrites[wrapperProps.toAbsolutePath().normalize()] = updated
            }
        }

        // 2. gradle.properties -> minecraft_version=1.19.2, yarn_mappings, loom_version, target dep versions
        val origBuildText = info.buildGradleText ?: ""
        val buildDialect = info.buildGradlePath?.let { GradleDslDialect.fromFileName(it.fileName.toString()) } ?: GradleDslDialect.GROOVY
        val buildDoc = if (origBuildText.isNotEmpty()) {
            GradleDslParser.parse(origBuildText, buildDialect)
        } else null
        val buildCodeTokens = buildDoc?.tokens?.filterNot { it.isTrivia }.orEmpty()
        val settingsFile = info.settingsGradlePath
        val origSettingsText = if (settingsFile != null && settingsFile.isRegularFile()) {
            info.settingsGradleText ?: sdk.originalText(settingsFile)
        } else null
        val isSettingsKts = settingsFile?.fileName?.toString()?.endsWith(".kts") == true
        val settingsDialect = settingsFile?.let { GradleDslDialect.fromFileName(it.fileName.toString()) } ?: GradleDslDialect.GROOVY
        val settingsDoc = origSettingsText?.let { GradleDslParser.parse(it, settingsDialect) }
        val parsedScripts = listOfNotNull(buildDoc, settingsDoc)

        if (buildDoc != null && !buildDoc.isBalanced) {
            val bf = info.buildGradlePath ?: root.resolve("build.gradle")
            val firstDiag = buildDoc.diagnostics.first()
            execution.match("fabric.b1201.loom-plugin", bf, lineOf(origBuildText, firstDiag.offset)).refuse(
                "[UNSUPPORTED_LOADER_API] Malformed or unbalanced Gradle build script (${firstDiag.kind})."
            )
            return sdk.stage(
                execution.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds)).relativeLocations(root),
                emptyMap(),
                analyze,
            )
        }
        if (settingsDoc != null && !settingsDoc.isBalanced && settingsFile != null) {
            val firstDiag = settingsDoc.diagnostics.first()
            execution.match("fabric.b1201.loom-plugin", settingsFile, lineOf(settingsDoc.source, firstDiag.offset)).refuse(
                "[UNSUPPORTED_LOADER_API] Malformed or unbalanced Gradle settings script (${firstDiag.kind})."
            )
            return sdk.stage(
                execution.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds)).relativeLocations(root),
                emptyMap(),
                analyze,
            )
        }

        val dynamicDepModByProp = linkedMapOf<String, String>()
        dynamicDepModByProp.putAll(DEP_MOD_BY_PROP)
        if (buildDoc != null) {
            val depStmts = findDependencyStatements(buildDoc, ALL_DEP_CONFIGS)
            for (stmt in depStmts) {
                for (strTok in stmt.stringTokens) {
                    val content = Fabric1201To1192ProjectLayout.rawGradleStringInner(strTok) ?: continue
                    for ((oldPrefix, modPair) in DEP_MOD_BY_COORD) {
                        val propRx = Regex("""^${Regex.escape(oldPrefix)}\$\{?(?:project\.)?([A-Za-z0-9_.-]+)\}?$""")
                        propRx.matchEntire(content)?.let { pm ->
                            dynamicDepModByProp.putIfAbsent(pm.groupValues[1], modPair.first)
                        }
                    }
                }
            }
            for (propName in findFabricApiModulePropertyNames(buildDoc, ALL_DEP_CONFIGS)) {
                dynamicDepModByProp.putIfAbsent(propName, "fabric-api")
            }
        }
        val propsFile = root.resolve("gradle.properties")
        if (propsFile.isRegularFile()) {
            val orig = sdk.originalText(propsFile)
            val nl = if (orig.contains("\r\n")) "\r\n" else "\n"
            val outLines = mutableListOf<String>()
            var changed = false
            for ((idx, line) in orig.split(Regex("""\r?\n""")).withIndex()) {
                val m = Regex("""^(\s*)([A-Za-z0-9_.-]+)(\s*=\s*)(.+?)\s*$""").matchEntire(line)
                if (m == null) {
                    outLines.add(line)
                    continue
                }
                val indent = m.groupValues[1]
                val key = m.groupValues[2]
                val sep = m.groupValues[3]
                val oldVal = m.groupValues[4]
                val newVal: String? = when (key) {
                    "minecraft_version", "minecraftVersion", "mc_version" -> "1.19.2"
                    "yarn_mappings", "yarnMappings", "yarn_version" -> targetYarn
                    "loom_version", "loomVersion" -> TARGET_LOOM_VERSION
                    "java_version", "javaVersion", "target_java_version" -> if (oldVal != TARGET_JAVA.toString()) TARGET_JAVA.toString() else null
                    else -> {
                        val modId = dynamicDepModByProp[key]
                        if (modId != null && isPropertyReferenced(key, parsedScripts)) {
                            sdk.targetModsById[modId]?.version ?: run {
                                if (sdk.enforceSdkDependencies) {
                                    execution.match("fabric.b1201.gradle-properties", propsFile, idx + 1).refuse(
                                        "[MISSING_TARGET_SDK] Missing target 1.19.2 SDK JAR for property '$key' (mod id '$modId')."
                                    )
                                }
                                null
                            }
                        } else null
                    }
                }
                if (newVal != null && newVal != oldVal) {
                    outLines.add("$indent$key$sep$newVal")
                    changes.add(Change(propsFile, idx + 1, "Update gradle.properties '$key' from 1.19.2 SDK lock", "$key=$oldVal", "$key=$newVal", Confidence.HIGH, "fabric.b1201.gradle-properties"))
                    execution.match("fabric.b1201.gradle-properties", propsFile, idx + 1).accept()
                    changed = true
                } else {
                    outLines.add(line)
                }
            }
            if (changed) pendingWrites[propsFile.toAbsolutePath().normalize()] = outLines.joinToString(nl)
        }

        // 2b. settings.gradle(.kts) -> ensure Fabric Maven plugin repo & pin fabric-loom 1.8.13 (comment/string/block-scoped)
        val usesFabricLoomInBuild = buildDoc != null && (
            findPluginDeclarations(buildDoc, allowPluginManagementPlugins = false)
                .any { it.pluginId in LOOM_PLUGIN_IDS } ||
                buildCodeTokens.any { it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "loom" }
            )
        if (settingsFile != null && origSettingsText != null && settingsDoc != null) {
            val settingsEdits = mutableListOf<GradleDslTextEdit>()
            collectLoomPluginEdits(
                doc = settingsDoc,
                allowPluginManagementPlugins = true,
                file = settingsFile,
                edits = settingsEdits,
                changes = changes,
                execution = execution,
            )
            val pmBlock = settingsDoc.blocks("pluginManagement").firstOrNull()
            val hasFabricMavenInPm = if (pmBlock != null) {
                settingsDoc.tokens
                    .asSequence()
                    .filter { !it.isTrivia && it.startOffset >= pmBlock.openBraceOffset && it.endOffset <= pmBlock.closeBraceOffset + 1 }
                    .any {
                        it.kind == GradleDslTokenKind.STRING &&
                            (Fabric1201To1192ProjectLayout.rawGradleStringInner(it) ?: "").contains("maven.fabricmc.net")
                    }
            } else false
            if (usesFabricLoomInBuild && !hasFabricMavenInPm) {
                val repoLine = if (isSettingsKts) {
                    "        maven(url = \"https://maven.fabricmc.net/\") { name = \"Fabric\" }\n"
                } else {
                    "        maven { name = 'Fabric'; url = 'https://maven.fabricmc.net/' }\n"
                }
                if (pmBlock != null) {
                    val repoBlock = settingsDoc.blocks("pluginManagement", "repositories").firstOrNull {
                        it.startOffset >= pmBlock.openBraceOffset && it.endOffset <= pmBlock.closeBraceOffset
                    }
                    if (repoBlock != null) {
                        settingsEdits.add(
                            GradleDslTextEdit(
                                repoBlock.bodyStartOffset,
                                repoBlock.bodyStartOffset,
                                "\n$repoLine",
                            )
                        )
                    } else {
                        val nestedRepo = "\n    repositories {\n$repoLine        mavenCentral()\n        gradlePluginPortal()\n    }\n"
                        settingsEdits.add(
                            GradleDslTextEdit(
                                pmBlock.bodyStartOffset,
                                pmBlock.bodyStartOffset,
                                nestedRepo,
                            )
                        )
                    }
                } else {
                    val pmBlockText = "pluginManagement {\n    repositories {\n$repoLine        mavenCentral()\n        gradlePluginPortal()\n    }\n}\n\n"
                    settingsEdits.add(GradleDslTextEdit(0, 0, pmBlockText))
                }
                changes.add(Change(settingsFile, 1, "Add Fabric Maven repository to pluginManagement for fabric-loom $TARGET_LOOM_VERSION", "(missing maven.fabricmc.net)", "https://maven.fabricmc.net/", Confidence.HIGH, "fabric.b1201.loom-plugin"))
                execution.match("fabric.b1201.loom-plugin", settingsFile, 1).accept()
            }
            val updatedSettings = GradleDslParser.applyEdits(origSettingsText, settingsEdits)
            if (updatedSettings != origSettingsText) pendingWrites[settingsFile.toAbsolutePath().normalize()] = updatedSettings
        } else if (info.buildGradlePath != null && usesFabricLoomInBuild) {
            val generatedSettings = root.resolve(if (info.isKotlinDsl) "settings.gradle.kts" else "settings.gradle")
            sdk.inputs(root).expectAbsent(generatedSettings)
            val content = if (info.isKotlinDsl) {
                "pluginManagement {\n    repositories {\n        maven(url = \"https://maven.fabricmc.net/\") { name = \"Fabric\" }\n        mavenCentral()\n        gradlePluginPortal()\n    }\n}\n"
            } else {
                "pluginManagement {\n    repositories {\n        maven { name = 'Fabric'; url = 'https://maven.fabricmc.net/' }\n        mavenCentral()\n        gradlePluginPortal()\n    }\n}\n"
            }
            changes.add(Change(generatedSettings, 1, "Create ${generatedSettings.fileName} with Fabric Maven pluginManagement repository for fabric-loom $TARGET_LOOM_VERSION", "(missing)", "https://maven.fabricmc.net/", Confidence.HIGH, "fabric.b1201.loom-plugin"))
            execution.match("fabric.b1201.loom-plugin", generatedSettings, 1).accept()
            pendingWrites[generatedSettings.toAbsolutePath().normalize()] = content
        }

        // 3. build.gradle(.kts) -> fabric-loom 1.8.13, Java 17, target Maven coordinates (comment/string/block-scoped)
        val buildFile = info.buildGradlePath
        if (buildFile != null && buildFile.isRegularFile() && buildDoc != null) {
            val buildEdits = mutableListOf<GradleDslTextEdit>()

            // 3a. Top-level plugins { ... } declarations ONLY (never comments, strings, or non-plugins expressions)
            val pluginDecls = collectLoomPluginEdits(
                doc = buildDoc,
                allowPluginManagementPlugins = false,
                file = buildFile,
                edits = buildEdits,
                changes = changes,
                execution = execution,
            )
            for (decl in pluginDecls) {
                if (decl.pluginId == "com.github.johnrengelman.shadow" &&
                    decl.version != null &&
                    LEGACY_SHADOW_VER_RX.containsMatchIn(decl.version)
                ) {
                    execution.match("fabric.b1201.loom-plugin", buildFile, decl.line).refuse(
                        "[UNSUPPORTED_LOADER_API] Legacy Gradle 7 Shadow plugin '${decl.version}' is incompatible with Gradle $TARGET_GRADLE_VERSION / Fabric Loom $TARGET_LOOM_VERSION."
                    )
                }
            }
            buildCodeTokens
                .firstOrNull { it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "prepareRemapJar" }
                ?.let { tok ->
                    execution.match("fabric.b1201.loom-plugin", buildFile, lineOf(origBuildText, tok.startOffset)).refuse(
                        "[UNSUPPORTED_LOADER_API] Legacy Fabric Loom 0.x 'prepareRemapJar' DSL is removed in Fabric Loom $TARGET_LOOM_VERSION."
                    )
                }

            // 3a2. Fabric Loom 1.9+ `fabricApi { configureDataGeneration { client = true|false } }` -> Loom 1.8.13 `configureDataGeneration()`
            for (dg in findFabricApiDataGenClientBlocks(buildDoc)) {
                if (dg.clientOnly) {
                    val before = origBuildText.substring(dg.startOffset, dg.endOffset)
                    buildEdits.add(GradleDslTextEdit(dg.startOffset, dg.endOffset, "configureDataGeneration()"))
                    changes.add(Change(buildFile, dg.line, "Backport Loom 1.9+ configureDataGeneration { client = ... } to Loom $TARGET_LOOM_VERSION configureDataGeneration()", before.replace(Regex("""\s+"""), " "), "configureDataGeneration()", Confidence.HIGH, "fabric.b1201.loom-plugin"))
                    execution.match("fabric.b1201.loom-plugin", buildFile, dg.line).accept()
                } else {
                    execution.match("fabric.b1201.loom-plugin", buildFile, dg.line).refuse(
                        "[UNSUPPORTED_LOADER_API] Fabric Loom 1.9+ 'configureDataGeneration { client = ... }' with additional options is incompatible with Fabric Loom $TARGET_LOOM_VERSION."
                    )
                }
            }

            // 3b. Java 21 -> 17 token sequences strictly outside comments and string literals
            for ((edit, beforeDesc) in findJava21Edits(buildDoc, TARGET_JAVA)) {
                val line = lineOf(origBuildText, edit.startOffset)
                buildEdits.add(edit)
                changes.add(Change(buildFile, line, "Set Java release to $TARGET_JAVA for Fabric 1.19.2", beforeDesc, edit.replacement, Confidence.HIGH, "fabric.b1201.java-release"))
                execution.match("fabric.b1201.java-release", buildFile, line).accept()
            }

            // 3c. Project dependencies { ... } statements ONLY (excludes comments, strings outside dependencies, repositories, ext, buildscript)
            val knownCoordPrefixes = DEP_MOD_BY_COORD.map { it.first } + DEP_MOD_BY_COORD.map { it.second.second + ":" }
            val depStmts = findDependencyStatements(buildDoc, ALL_DEP_CONFIGS)
            for (stmt in depStmts) {
                for (strTok in stmt.stringTokens) {
                    val content = Fabric1201To1192ProjectLayout.rawGradleStringInner(strTok) ?: continue
                    val quote = quoteDelimiter(strTok.quoteStyle, buildDoc.dialect)
                    val tokLine = lineOf(origBuildText, strTok.startOffset)

                    // Hardcoded Minecraft / Yarn coordinates when not property-driven
                    if (stmt.configuration == "minecraft" && HARD_MC_COORD_RX.matches(content)) {
                        val rep = "${quote}com.mojang:minecraft:1.19.2${quote}"
                        buildEdits.add(GradleDslTextEdit(strTok.startOffset, strTok.endOffset, rep))
                        changes.add(Change(buildFile, tokLine, "Update hardcoded Minecraft dependency to 1.19.2", strTok.text, "com.mojang:minecraft:1.19.2", Confidence.HIGH, "fabric.b1201.dependency-coord"))
                        execution.match("fabric.b1201.dependency-coord", buildFile, tokLine).accept()
                        continue
                    }
                    if (stmt.configuration == "mappings" && HARD_YARN_COORD_RX.matches(content)) {
                        val rep = "${quote}net.fabricmc:yarn:$targetYarn:v2${quote}"
                        buildEdits.add(GradleDslTextEdit(strTok.startOffset, strTok.endOffset, rep))
                        changes.add(Change(buildFile, tokLine, "Update hardcoded Yarn dependency to $targetYarn", strTok.text, "net.fabricmc:yarn:$targetYarn:v2", Confidence.HIGH, "fabric.b1201.dependency-coord"))
                        execution.match("fabric.b1201.dependency-coord", buildFile, tokLine).accept()
                        continue
                    }

                    // Known ecosystem coordinates -> exact span rewrite or fail closed if missing from 1.19.2 SDK lock
                    val matchedKnown = DEP_MOD_BY_COORD.firstOrNull { (oldPrefix, _) -> content.startsWith(oldPrefix) }
                    if (matchedKnown != null) {
                        val (oldPrefix, modPair) = matchedKnown
                        val (modId, newGroupArt) = modPair
                        val oldVer = content.removePrefix(oldPrefix)
                        if (oldVer.startsWith("\${") || oldVer.startsWith("\$")) {
                            if (newGroupArt != oldPrefix.removeSuffix(":")) {
                                val rep = "${quote}$newGroupArt:$oldVer${quote}"
                                buildEdits.add(GradleDslTextEdit(strTok.startOffset, strTok.endOffset, rep))
                                changes.add(Change(buildFile, tokLine, "Retarget Maven coordinate for $modId to 1.19.2", strTok.text, rep, Confidence.HIGH, "fabric.b1201.dependency-coord"))
                                execution.match("fabric.b1201.dependency-coord", buildFile, tokLine).accept()
                            }
                            continue
                        }
                        val tgt = sdk.targetModsById[modId]
                        if (tgt == null) {
                            if (sdk.enforceSdkDependencies) {
                                execution.match("fabric.b1201.dependency-coord", buildFile, tokLine).refuse(
                                    "[MISSING_TARGET_SDK] Missing target 1.19.2 SDK JAR for hardcoded dependency '${strTok.text}' (mod id '$modId')."
                                )
                            }
                            continue
                        }
                        val rep = "${quote}$newGroupArt:${tgt.version}${quote}"
                        if (rep != strTok.text) {
                            buildEdits.add(GradleDslTextEdit(strTok.startOffset, strTok.endOffset, rep))
                            changes.add(Change(buildFile, tokLine, "Update dependency coordinate for $modId from 1.19.2 SDK lock", strTok.text, rep, Confidence.HIGH, "fabric.b1201.dependency-coord"))
                            execution.match("fabric.b1201.dependency-coord", buildFile, tokLine).accept()
                        }
                        continue
                    }

                    // Fail closed on opaque 1.20.1 maven.modrinth:* and unmapped external modImplementation/modApi/include coordinates
                    if (sdk.enforceSdkDependencies) {
                        if (stmt.configuration in MODRINTH_REFUSAL_CONFIGS && content.startsWith("maven.modrinth:")) {
                            execution.match("fabric.b1201.dependency-coord", buildFile, tokLine).refuse(
                                "[MISSING_TARGET_SDK] Opaque Modrinth Maven coordinate '$content' pins a 1.20.1 artifact with no verified 1.19.2 coordinate in the SDK lock."
                            )
                            continue
                        }
                        if (stmt.configuration in EXTERNAL_FABRIC_DEP_CONFIGS) {
                            val cm = COORD_LIT_RX.matchEntire(content) ?: continue
                            val grp = cm.groupValues[1]
                            val art = cm.groupValues[2]
                            val coord = "$grp:$art:${cm.groupValues[3]}"
                            if (knownCoordPrefixes.any { coord.startsWith(it) }) continue
                            if (grp == "net.fabricmc" && art == "fabric-loader") continue
                            if (grp == "net.fabricmc.fabric-api") {
                                if ("fabric-api" !in sdk.targetModsById) {
                                    execution.match("fabric.b1201.dependency-coord", buildFile, tokLine).refuse(
                                        "[MISSING_TARGET_SDK] Missing target 1.19.2 Fabric API JAR in SDK lock for dependency '$coord'."
                                    )
                                }
                                continue
                            }
                            val artNorm = art.removeSuffix("-fabric").lowercase()
                            val backedBySdk = sdk.targetModsById.values.any { mod ->
                                val idLow = mod.id.lowercase()
                                val jarLow = mod.jar.fileName.toString().lowercase()
                                idLow == art.lowercase() || idLow == artNorm || jarLow.startsWith("${art.lowercase()}-")
                            }
                            if (!backedBySdk) {
                                execution.match("fabric.b1201.dependency-coord", buildFile, tokLine).refuse(
                                    "[MISSING_TARGET_SDK] External Fabric dependency '$coord' is not backed by any target 1.19.2 SDK JAR in the SDK lock."
                                )
                            }
                        }
                    }
                }
            }

            bindDeclaredRefmap(info, buildDoc, buildCodeTokens, pluginDecls, buildFile, buildEdits, changes, execution)
            val updated = GradleDslParser.applyEdits(origBuildText, buildEdits)
            if (updated != origBuildText) pendingWrites[buildFile.toAbsolutePath().normalize()] = updated
        }

        // 4. fabric.mod.json depends: fabricloader, minecraft, java
        val fmj = info.fabricModJson
        if (fmj != null && fmj.isRegularFile()) {
            val orig = sdk.originalText(fmj)
            val obj = Json.parseToJsonElement(orig).jsonObject.toMutableMap()
            val deps = (obj["depends"] as? JsonObject)?.toMutableMap()
            if (deps != null) {
                var fmjChanged = false
                if (deps.containsKey("fabricloader")) {
                    val targetLoader = sdk.targetModsById["fabricloader"]?.version
                    if (targetLoader.isNullOrBlank()) {
                        execution.match("fabric.b1201.fabric-mod-json", fmj, 1).refuse(
                            "[MISSING_TARGET_SDK] fabricloader requires a version from the target SDK."
                        )
                    } else {
                        val newRange = ">=$targetLoader"
                        if (deps["fabricloader"]?.jsonPrimitive?.content != newRange) {
                            deps["fabricloader"] = JsonPrimitive(newRange)
                            fmjChanged = true
                        }
                    }
                }
                val mcEl = deps["minecraft"]
                if (mcEl is JsonPrimitive && mcEl.isString) {
                    val oldMc = mcEl.content.trim()
                    if (oldMc != "*" && "\${" !in oldMc && !satisfiesFabricMcVersion(oldMc, 1, 19, 2)) {
                        if (satisfiesFabricMcVersion(oldMc, 1, 20, 1)) {
                            val mcMatch = Regex("""^(~|\^|>=|=)?1\.20(?:\.(?:0|1|[xX]))?$""").matchEntire(oldMc)
                            val newMc = if (mcMatch != null) "${mcMatch.groupValues[1]}1.19.2" else "~1.19.2"
                            if (newMc != oldMc) {
                                deps["minecraft"] = JsonPrimitive(newMc)
                                fmjChanged = true
                            }
                        } else {
                            execution.match("fabric.b1201.fabric-mod-json", fmj, 1).refuse(
                                "[UNSUPPORTED_LOADER_API] fabric.mod.json depends.minecraft='$oldMc' does not match source Minecraft 1.20.1 or target Minecraft 1.19.2; refusing to guess a rewritten constraint."
                            )
                        }
                    }
                } else if (mcEl is JsonArray) {
                    val elems = mcEl.mapNotNull { (it as? JsonPrimitive)?.content?.trim() }
                    val already1192 = elems.any { it == "*" || "\${" in it || satisfiesFabricMcVersion(it, 1, 19, 2) }
                    if (elems.isNotEmpty() && !already1192) {
                        if (elems.any { satisfiesFabricMcVersion(it, 1, 20, 1) }) {
                            deps["minecraft"] = JsonPrimitive("~1.19.2")
                            fmjChanged = true
                        } else {
                            execution.match("fabric.b1201.fabric-mod-json", fmj, 1).refuse(
                                "[UNSUPPORTED_LOADER_API] fabric.mod.json depends.minecraft=$elems does not match source Minecraft 1.20.1 or target Minecraft 1.19.2; refusing to guess a rewritten constraint."
                            )
                        }
                    }
                }
                val javaEl = deps["java"]
                if (javaEl is JsonPrimitive && javaEl.isString) {
                    val oldJava = javaEl.content.trim()
                    if (oldJava == ">=21") {
                        deps["java"] = JsonPrimitive(">=$TARGET_JAVA")
                        fmjChanged = true
                    }
                }
                for ((depKey, sdkModIds) in listOf(
                    "fabric-api" to listOf("fabric-api"),
                    "fabric" to listOf("fabric-api"),
                    "modmenu" to listOf("modmenu"),
                    "cloth-config" to listOf("cloth-config", "cloth-config2"),
                    "cloth-config2" to listOf("cloth-config", "cloth-config2"),
                )) {
                    val depEl = deps[depKey] as? JsonPrimitive ?: continue
                    if (!depEl.isString) continue
                    val oldRange = depEl.content.trim()
                    if (oldRange == "*" || "\${" in oldRange) continue
                    val targetMod = sdkModIds.firstNotNullOfOrNull { sdk.targetModsById[it] } ?: continue
                    val targetBase = targetMod.version.substringBefore('+').substringBefore('-')
                    if (isIncompatible1201DepBound(oldRange, targetBase)) {
                        val newRange = ">=$targetBase"
                        if (newRange != oldRange) {
                            deps[depKey] = JsonPrimitive(newRange)
                            fmjChanged = true
                        }
                    }
                }
                if (sdk.enforceSdkDependencies) {
                    val providedIds = sdk.targetProvidedModIds
                    for (depKey in deps.keys) {
                        if (depKey in setOf("fabricloader", "minecraft", "java")) continue
                        if ("\${" in depKey) continue
                        if (depKey !in providedIds) {
                            execution.match("fabric.b1201.fabric-mod-json", fmj, 1).refuse(
                                "[MISSING_TARGET_SDK] fabric.mod.json declares required runtime mod dependency '$depKey' which is not provided by any JAR in the target 1.19.2 SDK lock."
                            )
                        }
                    }
                }
                if (fmjChanged) {
                    obj["depends"] = JsonObject(deps)
                    val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n"
                    changes.add(Change(fmj, 1, "Update fabric.mod.json depends for Fabric 1.19.2", "fabric.mod.json (1.20.1)", "fabric.mod.json (1.19.2)", Confidence.HIGH, "fabric.b1201.fabric-mod-json"))
                    execution.match("fabric.b1201.fabric-mod-json", fmj, 1).accept()
                    pendingWrites[fmj.toAbsolutePath().normalize()] = rendered
                }
            }
        }

        // 5. *.mixins.json compatibilityLevel -> JAVA_17
        for (decl in info.mixinDeclarations) {
            val cfgPath = decl.configPath ?: continue
            if (!cfgPath.isRegularFile()) continue
            val obj = Json.parseToJsonElement(sdk.originalText(cfgPath)).jsonObject.toMutableMap()
            val oldCompat = obj["compatibilityLevel"]?.jsonPrimitive?.content
            if (oldCompat == "JAVA_21" || oldCompat == "JAVA_25") {
                obj["compatibilityLevel"] = JsonPrimitive("JAVA_17")
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n"
                changes.add(Change(cfgPath, 1, "Update mixin config compatibilityLevel to JAVA_17", oldCompat, "JAVA_17", Confidence.HIGH, "fabric.b1201.mixin-compat-level"))
                execution.match("fabric.b1201.mixin-compat-level", cfgPath, 1).accept()
                pendingWrites[cfgPath.toAbsolutePath().normalize()] = rendered
            }
        }

        // 6. pack.mcmeta -> pack_format 9 (assets-only) or 10 (data or both)
        val hasAssets = info.resourceRoots.any { Files.isDirectory(it.resolve("assets")) }
        val hasData = info.resourceRoots.any { Files.isDirectory(it.resolve("data")) }
        val targetPackFormat = if (hasAssets && !hasData) 9 else 10
        for (resRoot in info.resourceRoots) {
            val metadata = ProjectFileJournal.child(resRoot, "pack.mcmeta")
            if (!metadata.isRegularFile()) continue
            val document = try {
                Json.parseToJsonElement(sdk.originalText(metadata)).jsonObject
            } catch (_: Exception) {
                execution.match("fabric.b1201.pack-mcmeta", metadata, 1).refuse("[NON_LOSSLESS_FEATURE] Invalid pack.mcmeta JSON.")
                continue
            }
            if ("overlays" in document) {
                execution.match("fabric.b1201.pack-mcmeta", metadata, 1).refuse("[NON_LOSSLESS_FEATURE] Pack overlays are unsupported on Minecraft 1.19.2.")
                continue
            }
            val pack = document["pack"] as? JsonObject
            if (pack == null) {
                execution.match("fabric.b1201.pack-mcmeta", metadata, 1).refuse("[NON_LOSSLESS_FEATURE] Missing 'pack' object in pack.mcmeta.")
                continue
            }
            val basePack = pack.filterKeys { it !in setOf("pack_format", "supported_formats", "min_format", "max_format") }
            val updatedPack = basePack + ("pack_format" to JsonPrimitive(targetPackFormat))
            val migrated = JsonObject(document + ("pack" to JsonObject(updatedPack)))
            if (migrated != document) {
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), migrated) + "\n"
                changes.add(Change(metadata, 1, "Backport pack.mcmeta to Minecraft 1.19.2 pack_format $targetPackFormat", "pack.mcmeta (1.20.1)", "pack_format=$targetPackFormat", Confidence.HIGH, "fabric.b1201.pack-mcmeta"))
                execution.match("fabric.b1201.pack-mcmeta", metadata, 1).accept()
                pendingWrites[metadata.toAbsolutePath().normalize()] = rendered
            }
        }

        // 7. Datapack JSON backports & fail-closed checks (loot `any_of` -> `alternative`, refuse 1.19.4+/1.20-only formats)
        for (resRoot in info.resourceRoots) {
            val dataDir = ProjectFileJournal.child(resRoot, "data")
            if (!Files.isDirectory(dataDir)) continue
            val jsonFiles = Files.walk(dataDir).use { s ->
                s.filter { Files.isRegularFile(ProjectFileJournal.checked(it)) && it.fileName.toString().endsWith(".json") }.sorted().toList()
            }
            for (jf in jsonFiles) {
                val relParts = dataDir.relativize(jf).map { it.toString() }
                if (relParts.size < 3) continue
                val category = relParts[1]
                if (category in UNSUPPORTED_1201_DATAPACK_DIRS) {
                    execution.match("fabric.b1201.refuse-unsupported-1201-datapack", jf, 1).refuse(
                        "[NON_LOSSLESS_FEATURE] Datapack category '$category' (${dataDir.relativize(jf)}) is 1.19.4+/1.20-only and does not exist in Minecraft 1.19.2."
                    )
                    continue
                }
                if (category == "recipes") {
                    val obj = runCatching { Json.parseToJsonElement(sdk.originalText(jf)).jsonObject }.getOrNull()
                    val recType = (obj?.get("type") as? JsonPrimitive)?.content
                    if (recType == "minecraft:smithing_transform" || recType == "smithing_transform" ||
                        recType == "minecraft:smithing_trim" || recType == "smithing_trim"
                    ) {
                        execution.match("fabric.b1201.refuse-unsupported-1201-datapack", jf, 1).refuse(
                            "[NON_LOSSLESS_FEATURE] 1.20 smithing recipe type '$recType' requires smithing templates unavailable in Minecraft 1.19.2."
                        )
                    }
                    continue
                }
                if (category == "loot_tables" || category == "predicates") {
                    backportLootAnyOf(jf, changes, execution, pendingWrites)
                }
            }
            val mcFunctions = Files.walk(dataDir).use { s ->
                s.filter { Files.isRegularFile(ProjectFileJournal.checked(it)) && it.fileName.toString().endsWith(".mcfunction") }.sorted().toList()
            }
            for (fnFile in mcFunctions) {
                val relParts = dataDir.relativize(fnFile).map { it.toString() }
                if (relParts.size < 3 || relParts[1] != "functions") continue
                val before = sdk.originalText(fnFile)
                val after = WEATHER_DURATION_RX.replace(before) { m ->
                    val secs = m.groupValues[2].toIntOrNull()
                    if (secs != null && secs in 1..1_000_000) "${m.groupValues[1]} $secs" else m.value
                }
                if (after != before) {
                    changes.add(Change(fnFile, 1, "Backport 1.20.1 weather command seconds suffix to 1.19.2 integer duration", "weather duration in seconds", "integer weather duration", Confidence.HIGH, "fabric.b1201.datapack-weather-duration"))
                    execution.match("fabric.b1201.datapack-weather-duration", fnFile, 1).accept()
                    pendingWrites[fnFile.toAbsolutePath().normalize()] = after
                }
            }
        }

        val passResult = execution.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        return sdk.stage(passResult.relativeLocations(root), pendingWrites, analyze)
    }

    private data class PluginDeclaration(
        val pluginId: String,
        val idToken: GradleDslToken,
        val version: String?,
        val versionToken: GradleDslToken?,
        val startOffset: Int,
        val endOffset: Int,
        val line: Int,
    )

    private data class DependencyStatement(
        val configuration: String,
        val tokens: List<GradleDslToken>,
        val stringTokens: List<GradleDslToken>,
    )

    private data class ConfigureDataGenClientBlock(
        val startOffset: Int,
        val endOffset: Int,
        val line: Int,
        val clientOnly: Boolean,
    )

    private fun isTripleString(tok: GradleDslToken): Boolean =
        tok.quoteStyle == GradleStringQuoteStyle.TRIPLE_SINGLE ||
            tok.quoteStyle == GradleStringQuoteStyle.TRIPLE_DOUBLE

    private fun quoteDelimiter(style: GradleStringQuoteStyle?, dialect: GradleDslDialect): String = when (style) {
        GradleStringQuoteStyle.SINGLE -> "'"
        GradleStringQuoteStyle.DOUBLE -> "\""
        GradleStringQuoteStyle.TRIPLE_SINGLE -> "'''"
        GradleStringQuoteStyle.TRIPLE_DOUBLE -> "\"\"\""
        null -> if (dialect == GradleDslDialect.KOTLIN) "\"" else "'"
    }

    private fun lineOf(source: String, offset: Int): Int {
        var line = 1
        val limit = offset.coerceAtMost(source.length)
        for (i in 0 until limit) if (source[i] == '\n') line++
        return line
    }

    private fun findPluginDeclarations(
        doc: GradleDslDocument,
        allowPluginManagementPlugins: Boolean,
    ): List<PluginDeclaration> {
        val stmts = buildList {
            addAll(doc.statementsIn("plugins"))
            if (allowPluginManagementPlugins) addAll(doc.statementsIn("pluginManagement", "plugins"))
        }
        val out = mutableListOf<PluginDeclaration>()
        for (stmt in stmts) {
            if (stmt.statementKind != GradleDslStatementKind.CALL &&
                stmt.statementKind != GradleDslStatementKind.CALL_WITH_BLOCK
            ) continue
            val tokens = stmt.tokens
            if (tokens.size < 2) continue
            val head = tokens[0]
            val isIdHead = head.kind == GradleDslTokenKind.IDENTIFIER &&
                (head.text == "id" || (doc.dialect == GradleDslDialect.KOTLIN && head.text == "`id`"))
            if (!isIdHead) continue

            var j = 1
            val idHasParens = j < tokens.size && tokens[j].kind == GradleDslTokenKind.LPAREN
            if (idHasParens) j++
            if (j >= tokens.size || tokens[j].kind != GradleDslTokenKind.STRING || isTripleString(tokens[j])) continue
            val idTok = tokens[j]
            val pluginId = idTok.unquotedLiteralOrNull(doc.dialect) ?: continue
            j++
            if (idHasParens) {
                if (j >= tokens.size || tokens[j].kind != GradleDslTokenKind.RPAREN) continue
                j++
            }
            var endOffset = tokens[j - 1].endOffset
            var version: String? = null
            var versionTok: GradleDslToken? = null

            var k = j
            if (k < tokens.size && tokens[k].kind == GradleDslTokenKind.DOT) k++
            if (k < tokens.size && tokens[k].kind == GradleDslTokenKind.IDENTIFIER && tokens[k].text == "version") {
                k++
                val verHasParens = k < tokens.size && tokens[k].kind == GradleDslTokenKind.LPAREN
                if (verHasParens) k++
                if (k < tokens.size && tokens[k].kind == GradleDslTokenKind.STRING && !isTripleString(tokens[k])) {
                    val candidateTok = tokens[k]
                    val candidateVer = candidateTok.unquotedLiteralOrNull(doc.dialect)
                    k++
                    if (verHasParens) {
                        if (k < tokens.size && tokens[k].kind == GradleDslTokenKind.RPAREN && candidateVer != null) {
                            versionTok = candidateTok
                            version = candidateVer
                            endOffset = tokens[k].endOffset
                        }
                    } else if (candidateVer != null) {
                        versionTok = candidateTok
                        version = candidateVer
                        endOffset = candidateTok.endOffset
                    }
                }
            }
            out.add(
                PluginDeclaration(
                    pluginId = pluginId,
                    idToken = idTok,
                    version = version,
                    versionToken = versionTok,
                    startOffset = head.startOffset,
                    endOffset = endOffset,
                    line = lineOf(doc.source, head.startOffset),
                )
            )
        }
        return out
    }

    private fun findDependencyStatements(
        doc: GradleDslDocument,
        configurations: Set<String>,
    ): List<DependencyStatement> {
        val stmts = doc.statementsIn("dependencies") +
            doc.statementsIn("allprojects", "dependencies") +
            doc.statementsIn("subprojects", "dependencies")
        val out = mutableListOf<DependencyStatement>()
        for (stmt in stmts) {
            if (stmt.statementKind != GradleDslStatementKind.CALL &&
                stmt.statementKind != GradleDslStatementKind.CALL_WITH_BLOCK
            ) continue
            val config = stmt.callTarget ?: continue
            if (config !in configurations) continue
            val strings = stmt.tokens.filter { it.kind == GradleDslTokenKind.STRING && !isTripleString(it) }
            out.add(DependencyStatement(config, stmt.tokens, strings))
        }
        return out
    }

    private fun findFabricApiModulePropertyNames(
        doc: GradleDslDocument,
        configurations: Set<String>,
    ): Set<String> {
        val out = linkedSetOf<String>()
        for (stmt in findDependencyStatements(doc, configurations)) {
            val code = stmt.tokens
            var i = 0
            while (i + 4 < code.size) {
                if (code[i].kind == GradleDslTokenKind.IDENTIFIER && code[i].text == "fabricApi" &&
                    code[i + 1].kind == GradleDslTokenKind.DOT &&
                    code[i + 2].kind == GradleDslTokenKind.IDENTIFIER && code[i + 2].text == "module" &&
                    code[i + 3].kind == GradleDslTokenKind.LPAREN
                ) {
                    var j = i + 4
                    var depth = 1
                    var commaIdx = -1
                    var closeIdx = -1
                    while (j < code.size && depth > 0) {
                        when (code[j].kind) {
                            GradleDslTokenKind.LPAREN -> depth++
                            GradleDslTokenKind.RPAREN -> {
                                depth--
                                if (depth == 0) closeIdx = j
                            }
                            GradleDslTokenKind.COMMA -> if (depth == 1 && commaIdx < 0) commaIdx = j
                            else -> {}
                        }
                        j++
                    }
                    if (commaIdx > 0 && closeIdx > commaIdx) {
                        val argTokens = code.subList(commaIdx + 1, closeIdx)
                        if (argTokens.size == 1 && argTokens[0].kind == GradleDslTokenKind.IDENTIFIER) {
                            out.add(argTokens[0].text)
                        } else if (
                            argTokens.size == 3 &&
                            argTokens[0].kind == GradleDslTokenKind.IDENTIFIER && argTokens[0].text == "project" &&
                            argTokens[1].kind == GradleDslTokenKind.DOT &&
                            argTokens[2].kind == GradleDslTokenKind.IDENTIFIER
                        ) {
                            out.add(argTokens[2].text)
                        }
                    }
                    i = j
                    continue
                }
                i++
            }
        }
        return out
    }

    private fun isPropertyReferenced(key: String, docs: List<GradleDslDocument>): Boolean {
        if (docs.isEmpty()) return true
        val keyWordRx = Regex("""\b${Regex.escape(key)}\b""")
        for (doc in docs) {
            for (tok in doc.tokens) {
                if (tok.isTrivia) continue
                if (tok.kind == GradleDslTokenKind.IDENTIFIER && tok.text == key) return true
                if (tok.kind == GradleDslTokenKind.STRING) {
                    if (tok.unquotedLiteralOrNull(doc.dialect) == key) return true
                    if (tok.hasInterpolation && tok.interpolations.any { keyWordRx.containsMatchIn(it.slice(doc.source)) }) {
                        return true
                    }
                }
            }
        }
        return false
    }

    private fun findFabricApiDataGenClientBlocks(doc: GradleDslDocument): List<ConfigureDataGenClientBlock> {
        val out = mutableListOf<ConfigureDataGenClientBlock>()
        for (block in doc.blocks("fabricApi", "configureDataGeneration")) {
            val hasClientProp = block.statements.any { stmt ->
                val isAssign = stmt.statementKind == GradleDslStatementKind.ASSIGNMENT &&
                    stmt.assignmentTarget == "client" &&
                    stmt.assignmentValueSpan?.slice(doc.source)?.trim() in setOf("true", "false")
                val isSetCall = stmt.statementKind == GradleDslStatementKind.CALL &&
                    stmt.callTarget == "client.set" &&
                    stmt.callArgumentsSpan?.slice(doc.source)?.trim() in setOf("true", "false")
                isAssign || isSetCall
            }
            if (!hasClientProp) continue
            val clientOnly = block.statements.size == 1 && block.childBlocks.isEmpty()
            out.add(
                ConfigureDataGenClientBlock(
                    startOffset = block.startOffset,
                    endOffset = block.endOffset,
                    line = lineOf(doc.source, block.startOffset),
                    clientOnly = clientOnly,
                )
            )
        }
        return out
    }

    private fun findJava21Edits(doc: GradleDslDocument, targetJava: Int): List<Pair<GradleDslTextEdit, String>> {
        val code = doc.tokens.filterNot { it.isTrivia }
        val out = mutableListOf<Pair<GradleDslTextEdit, String>>()
        val n = code.size
        var i = 0
        while (i < n) {
            // 1. JavaVersion.VERSION_21
            if (i + 2 < n &&
                code[i].kind == GradleDslTokenKind.IDENTIFIER && code[i].text == "JavaVersion" &&
                code[i + 1].kind == GradleDslTokenKind.DOT &&
                code[i + 2].kind == GradleDslTokenKind.IDENTIFIER && code[i + 2].text == "VERSION_21"
            ) {
                val rep = "JavaVersion.VERSION_$targetJava"
                out.add(GradleDslTextEdit(code[i].startOffset, code[i + 2].endOffset, rep) to "JavaVersion.VERSION_21")
                i += 3
                continue
            }
            // 2. JavaLanguageVersion.of(21)
            if (i + 5 < n &&
                code[i].kind == GradleDslTokenKind.IDENTIFIER && code[i].text == "JavaLanguageVersion" &&
                code[i + 1].kind == GradleDslTokenKind.DOT &&
                code[i + 2].kind == GradleDslTokenKind.IDENTIFIER && code[i + 2].text == "of" &&
                code[i + 3].kind == GradleDslTokenKind.LPAREN &&
                code[i + 4].kind == GradleDslTokenKind.NUMBER && code[i + 4].text == "21" &&
                code[i + 5].kind == GradleDslTokenKind.RPAREN
            ) {
                val rep = "JavaLanguageVersion.of($targetJava)"
                out.add(GradleDslTextEdit(code[i].startOffset, code[i + 5].endOffset, rep) to "JavaLanguageVersion.of(21)")
                i += 6
                continue
            }
            // 3. options.release = 21
            if (i + 4 < n &&
                code[i].kind == GradleDslTokenKind.IDENTIFIER && code[i].text == "options" &&
                code[i + 1].kind == GradleDslTokenKind.DOT &&
                code[i + 2].kind == GradleDslTokenKind.IDENTIFIER && code[i + 2].text == "release" &&
                code[i + 3].kind == GradleDslTokenKind.ASSIGN &&
                code[i + 4].kind == GradleDslTokenKind.NUMBER && code[i + 4].text == "21"
            ) {
                out.add(GradleDslTextEdit(code[i + 4].startOffset, code[i + 4].endOffset, targetJava.toString()) to "options.release = 21")
                i += 5
                continue
            }
            // 4. options.release.set(21)
            if (i + 7 < n &&
                code[i].kind == GradleDslTokenKind.IDENTIFIER && code[i].text == "options" &&
                code[i + 1].kind == GradleDslTokenKind.DOT &&
                code[i + 2].kind == GradleDslTokenKind.IDENTIFIER && code[i + 2].text == "release" &&
                code[i + 3].kind == GradleDslTokenKind.DOT &&
                code[i + 4].kind == GradleDslTokenKind.IDENTIFIER && code[i + 4].text == "set" &&
                code[i + 5].kind == GradleDslTokenKind.LPAREN &&
                code[i + 6].kind == GradleDslTokenKind.NUMBER && code[i + 6].text == "21" &&
                code[i + 7].kind == GradleDslTokenKind.RPAREN
            ) {
                out.add(GradleDslTextEdit(code[i + 6].startOffset, code[i + 6].endOffset, targetJava.toString()) to "options.release.set(21)")
                i += 8
                continue
            }
            // 5. targetJavaVersion = 21
            if (i + 2 < n &&
                code[i].kind == GradleDslTokenKind.IDENTIFIER && code[i].text == "targetJavaVersion" &&
                code[i + 1].kind == GradleDslTokenKind.ASSIGN &&
                code[i + 2].kind == GradleDslTokenKind.NUMBER && code[i + 2].text == "21"
            ) {
                out.add(GradleDslTextEdit(code[i + 2].startOffset, code[i + 2].endOffset, targetJava.toString()) to "targetJavaVersion = 21")
                i += 3
                continue
            }
            i++
        }
        return out
    }

    /** Loom's generated archive-name-refmap.json need not match a config's explicit resource. */
    private fun bindDeclaredRefmap(
        info: Fabric1201To1192ProjectLayout.ProjectInfo,
        script: GradleDslDocument,
        codeTokens: List<GradleDslToken>,
        plugins: List<PluginDeclaration>,
        file: Path,
        edits: MutableList<GradleDslTextEdit>,
        changes: MutableList<Change>,
        execution: RuleExecution,
    ) {
        val declared = info.mixinDeclarations.mapNotNull { decl ->
            val cfg = decl.configPath ?: return@mapNotNull null
            Json.parseToJsonElement(sdk.originalText(cfg)).jsonObject["refmap"]
        }
        if (declared.isEmpty()) return
        val rule = "fabric.b1201.loom-refmap"
        val refmap = (declared.singleOrNull() as? JsonPrimitive)?.takeIf { it.isString }?.content
        val config = info.mixinDeclarations.singleOrNull()
        val resources = info.root.resolve("src/main/resources")
        val manual = setOf("mixin", "sourceSets", "splitEnvironmentSourceSets", "compilerArgs",
            "annotationProcessor", "apply", "useLegacyMixinAp", "defaultRefmapName", "remapJar")
        val customBuild = codeTokens.any {
            (it.kind == GradleDslTokenKind.IDENTIFIER && it.text in manual) ||
                Fabric1201To1192ProjectLayout.rawGradleStringInner(it)?.contains("-AoutRefMapFile") == true
        }
        if (refmap == null || !refmap.matches(Regex("""[A-Za-z0-9_][A-Za-z0-9_.-]*refmap\.json""")) ||
            config == null || !config.configName.matches(Regex("""[A-Za-z0-9_.-]+\.mixins\.json""")) ||
            config.configPath != resources.resolve(config.configName) || Files.exists(resources.resolve(refmap)) ||
            info.resourceRoots != listOf(resources) || info.javaRoots != listOf(info.root.resolve("src/main/java")) ||
            script.dialect == GradleDslDialect.KOTLIN || customBuild || plugins.count { it.pluginId in LOOM_PLUGIN_IDS } != 1 ||
            plugins.any { it.pluginId !in LOOM_PLUGIN_IDS && it.pluginId !in setOf("java", "maven-publish") }
        ) {
            execution.match(rule, file, 1).refuse(
                "[AMBIGUOUS_TARGET] Cannot prove a unique Loom-generated refmap for the declared Mixin config."
            )
            return
        }
        val binding = "\nloom {\n    mixin {\n        defaultRefmapName.set('$refmap')\n    }\n}\n"
        edits.add(GradleDslTextEdit(script.source.length, script.source.length, binding))
        changes.add(Change(file, 1, "Bind Loom output to the declared Mixin refmap", "(implicit)", refmap, Confidence.HIGH, rule))
        execution.match(rule, file, 1).accept()
    }

    private fun collectLoomPluginEdits(
        doc: GradleDslDocument,
        allowPluginManagementPlugins: Boolean,
        file: Path,
        edits: MutableList<GradleDslTextEdit>,
        changes: MutableList<Change>,
        execution: RuleExecution,
    ): List<PluginDeclaration> {
        val decls = findPluginDeclarations(doc, allowPluginManagementPlugins)
        for (decl in decls) {
            if (decl.pluginId !in LOOM_PLUGIN_IDS) continue
            val verTok = decl.versionToken ?: continue
            val needsIdRewrite = decl.pluginId != TARGET_LOOM_PLUGIN
            val needsVerRewrite = decl.version != TARGET_LOOM_VERSION
            if (!needsIdRewrite && !needsVerRewrite) continue
            if (needsIdRewrite) {
                val idQ = quoteDelimiter(decl.idToken.quoteStyle, doc.dialect)
                edits.add(GradleDslTextEdit(decl.idToken.startOffset, decl.idToken.endOffset, "$idQ$TARGET_LOOM_PLUGIN$idQ"))
            }
            if (needsVerRewrite) {
                val verQ = quoteDelimiter(verTok.quoteStyle, doc.dialect)
                edits.add(GradleDslTextEdit(verTok.startOffset, verTok.endOffset, "$verQ$TARGET_LOOM_VERSION$verQ"))
            }
            val before = doc.source.substring(decl.startOffset, decl.endOffset)
            val after = if (doc.dialect == GradleDslDialect.KOTLIN) {
                """id("$TARGET_LOOM_PLUGIN") version "$TARGET_LOOM_VERSION""""
            } else {
                "id '$TARGET_LOOM_PLUGIN' version '$TARGET_LOOM_VERSION'"
            }
            changes.add(Change(file, decl.line, "Pin Fabric Loom $TARGET_LOOM_VERSION for Fabric 1.19.2", before, after, Confidence.HIGH, "fabric.b1201.loom-plugin"))
            execution.match("fabric.b1201.loom-plugin", file, decl.line).accept()
        }
        return decls
    }

    private fun isIncompatible1201DepBound(bound: String, targetVersion: String): Boolean {
        if ("+1.20" in bound || "-1.20" in bound) return true
        val m = Regex("""^(?:>=|~|\^|=)?(\d+)(?:\.(\d+))?(?:\.(\d+))?""").find(bound) ?: return false
        val t = Regex("""^(\d+)(?:\.(\d+))?(?:\.(\d+))?""").find(targetVersion) ?: return false
        val bMaj = m.groupValues[1].toIntOrNull() ?: return false
        val bMin = m.groupValues[2].toIntOrNull() ?: 0
        val bPat = m.groupValues[3].toIntOrNull() ?: 0
        val tMaj = t.groupValues[1].toIntOrNull() ?: return false
        val tMin = t.groupValues[2].toIntOrNull() ?: 0
        val tPat = t.groupValues[3].toIntOrNull() ?: 0
        if (bMaj != tMaj) return bMaj > tMaj
        if (bMin != tMin) return bMin > tMin
        return bPat > tPat
    }

    private fun satisfiesFabricMcVersion(range: String, maj: Int, min: Int, pat: Int): Boolean {
        fun cmp(aMaj: Int, aMin: Int, aPat: Int, bMaj: Int, bMin: Int, bPat: Int): Int {
            if (aMaj != bMaj) return aMaj.compareTo(bMaj)
            if (aMin != bMin) return aMin.compareTo(bMin)
            return aPat.compareTo(bPat)
        }
        val orAlts = range.split("||").map { it.trim() }.filter { it.isNotEmpty() }
        if (orAlts.isEmpty()) return false
        for (alt in orAlts) {
            val tokens = alt.split(Regex("""\s+""")).filter { it.isNotEmpty() }
            if (tokens.isEmpty()) continue
            var allOk = true
            for (tok in tokens) {
                if (tok == "*" || tok.equals("x", ignoreCase = true)) continue
                val m = Regex("""^(>=|<=|>|<|~|\^|=)?(\d+)(?:\.(\d+|[xX*]))?(?:\.(\d+|[xX*]))?(?:[-+].*)?$""").matchEntire(tok)
                if (m == null) {
                    allOk = false
                    break
                }
                val op = m.groupValues[1]
                val tMaj = m.groupValues[2].toIntOrNull()
                if (tMaj == null) {
                    allOk = false
                    break
                }
                val rawMin = m.groupValues[3]
                val rawPat = m.groupValues[4]
                val minWild = rawMin.isEmpty() || rawMin.equals("x", ignoreCase = true) || rawMin == "*"
                val patWild = rawPat.isEmpty() || rawPat.equals("x", ignoreCase = true) || rawPat == "*"
                val tMin = if (minWild) 0 else rawMin.toIntOrNull()
                val tPat = if (patWild) 0 else rawPat.toIntOrNull()
                if (tMin == null || tPat == null) {
                    allOk = false
                    break
                }
                val ok = when (op) {
                    "" , "=" -> maj == tMaj && (minWild || min == tMin) && (patWild || pat == tPat)
                    ">=" -> cmp(maj, min, pat, tMaj, tMin, tPat) >= 0
                    "<=" -> cmp(maj, min, pat, tMaj, tMin, tPat) <= 0
                    ">" -> cmp(maj, min, pat, tMaj, tMin, tPat) > 0
                    "<" -> cmp(maj, min, pat, tMaj, tMin, tPat) < 0
                    "^" -> maj == tMaj && cmp(maj, min, pat, tMaj, tMin, tPat) >= 0
                    "~" -> {
                        val upperOk = if (rawPat.isEmpty() || patWild) {
                            maj == tMaj && (minWild || min >= tMin)
                        } else {
                            maj == tMaj && min == tMin
                        }
                        upperOk && cmp(maj, min, pat, tMaj, tMin, tPat) >= 0
                    }
                    else -> false
                }
                if (!ok) {
                    allOk = false
                    break
                }
            }
            if (allOk) return true
        }
        return false
    }

    private fun backportLootAnyOf(
        jsonFile: Path,
        changes: MutableList<Change>,
        execution: RuleExecution,
        pendingWrites: MutableMap<Path, String>,
    ) {
        val parsed = runCatching { Json.parseToJsonElement(sdk.originalText(jsonFile)) }.getOrNull() ?: return
        var hit = false
        fun transform(el: JsonElement): JsonElement = when (el) {
            is JsonArray -> JsonArray(el.map { transform(it) })
            is JsonObject -> {
                val out = linkedMapOf<String, JsonElement>()
                for ((k, v) in el) {
                    if (k == "condition" && v is JsonPrimitive && v.isString && (v.content == "minecraft:any_of" || v.content == "any_of")) {
                        hit = true
                        val rep = if (v.content.startsWith("minecraft:")) "minecraft:alternative" else "alternative"
                        out[k] = JsonPrimitive(rep)
                    } else {
                        out[k] = transform(v)
                    }
                }
                JsonObject(out)
            }
            else -> el
        }
        val updated = transform(parsed)
        if (hit) {
            val rendered = prettyJson.encodeToString(JsonElement.serializer(), updated) + "\n"
            changes.add(Change(jsonFile, 1, "Backport loot condition minecraft:any_of -> minecraft:alternative for 1.19.2", "minecraft:any_of", "minecraft:alternative", Confidence.HIGH, "fabric.b1201.datapack-loot-alternative"))
            execution.match("fabric.b1201.datapack-loot-alternative", jsonFile, 1).accept()
            pendingWrites[jsonFile.toAbsolutePath().normalize()] = rendered
        }
    }
}
