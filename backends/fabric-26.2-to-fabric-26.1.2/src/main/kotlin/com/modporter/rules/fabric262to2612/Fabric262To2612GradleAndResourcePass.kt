package com.modporter.rules.fabric262to2612

import com.modporter.core.pipeline.ProjectFileJournal
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslSpan
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslStatementKind
import com.modporter.core.pipeline.GradleDslTextEdit
import com.modporter.core.pipeline.GradleDslToken
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.path.isRegularFile

/**
 * Backports unobfuscated Fabric 26.2 Gradle/Loom/metadata/pack resources to
 * unobfuscated Fabric 26.1.2 (Gradle 9.5.0, Loom 1.17.21, Loader 0.19.5,
 * Fabric API 0.155.5+26.1.2, resource pack [84, 0], data pack [101, 1]).
 *
 * Refuses remapped Loom / Yarn builds (`net.fabricmc.fabric-loom-remap`), pack overlays,
 * and unresolved target 26.1.2 SDK properties fail-closed with standardized refusal categories.
 */
internal class Fabric262To2612GradleAndResourcePass(
    private val sdk: Fabric262To2612SdkContext,
) : Pass {
    override val name = "Fabric 26.2 -> 26.1.2 Gradle & Resources"
    override val order = 30
    override val migratesBuildRoot = true

    override val registeredRuleIds = setOf(
        Fabric262To2612ProjectLayout.SOURCE_ROOTS,
        RULE_GRADLE_WRAPPER,
        RULE_LOOM_PLUGIN,
        RULE_JAVA_VERSION,
        RULE_REMAP_REFUSAL,
        RULE_GRADLE_PROPERTIES,
        RULE_DEPENDENCY_COORD,
        RULE_TRANSITIVE_262_DEPENDENCY,
        RULE_FABRIC_MOD_JSON,
        RULE_MIXIN_COMPAT_LEVEL,
        RULE_PACK_MCMETA,
    )

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private val prettyJson = Json { prettyPrint = true; prettyPrintIndent = "  " }

    companion object {
        const val RULE_GRADLE_WRAPPER = "fabric-26.2-to-fabric-26.1.2.build.gradle-wrapper"
        const val RULE_LOOM_PLUGIN = "fabric-26.2-to-fabric-26.1.2.build.loom-plugin"
        const val RULE_JAVA_VERSION = "fabric-26.2-to-fabric-26.1.2.build.java-version"
        const val RULE_REMAP_REFUSAL = "fabric-26.2-to-fabric-26.1.2.build.remap-refusal"
        const val RULE_GRADLE_PROPERTIES = "fabric-26.2-to-fabric-26.1.2.build.gradle-properties"
        const val RULE_DEPENDENCY_COORD = "fabric-26.2-to-fabric-26.1.2.build.dependency-coord"
        const val RULE_TRANSITIVE_262_DEPENDENCY = "fabric-26.2-to-fabric-26.1.2.build.transitive-262-dependency"
        const val RULE_FABRIC_MOD_JSON = "fabric-26.2-to-fabric-26.1.2.metadata.fabric-mod-json"
        const val RULE_MIXIN_COMPAT_LEVEL = "fabric-26.2-to-fabric-26.1.2.metadata.mixin-compat-level"
        const val RULE_PACK_MCMETA = "fabric-26.2-to-fabric-26.1.2.resources.pack-mcmeta"

        const val SOURCE_MC_VERSION = "26.2"
        const val TARGET_MC_VERSION = "26.1.2"
        const val TARGET_GRADLE_VERSION = "9.5.0"
        const val TARGET_GRADLE_SHA256 = "553c78f50dafcd54d65b9a444649057857469edf836431389695608536d6b746"
        const val TARGET_LOOM_PLUGIN = "net.fabricmc.fabric-loom"
        const val TARGET_LOOM_VERSION = "1.17.21"
        const val TARGET_JAVA = 25
        const val TARGET_RESOURCE_MAJOR = 84
        const val TARGET_RESOURCE_MINOR = 0
        const val TARGET_DATA_MAJOR = 101
        const val TARGET_DATA_MINOR = 1

        private val SOURCE_MC_COORD = Regex("""(['"])com\.mojang:minecraft:26\.2(?:\.[0-9]+)?\1""")
        private val REMAP_LOOM_RX = Regex("""net\.fabricmc\.fabric-loom-remap""")

        private val DEP_MOD_BY_PROP = mapOf(
            "fabric_version" to "fabric-api",
            "fabric_api_version" to "fabric-api",
            "loader_version" to "fabricloader",
            "fabric_loader_version" to "fabricloader",
            "modmenu_version" to "modmenu",
            "cloth_version" to "cloth-config",
            "cloth_config_version" to "cloth-config",
            "jei_version" to "jei",
            "rei_version" to "roughlyenoughitems",
            "placeholder_api_version" to "placeholder-api",
            "player_data_api_version" to "player-data-api",
            "predicate_api_version" to "predicate-api",
        )

        private val DEP_MOD_BY_COORD = listOf(
            "net.fabricmc.fabric-api:fabric-api:" to ("fabric-api" to "net.fabricmc.fabric-api:fabric-api"),
            "net.fabricmc:fabric-loader:" to ("fabricloader" to "net.fabricmc:fabric-loader"),
            "mezz.jei:jei-26.2-fabric:" to ("jei" to "mezz.jei:jei-26.1.2-fabric"),
            "com.terraformersmc:modmenu:" to ("modmenu" to "com.terraformersmc:modmenu"),
            "maven.modrinth:modmenu:" to ("modmenu" to "maven.modrinth:modmenu"),
            "me.shedaniel.cloth:cloth-config-fabric:" to ("cloth-config" to "me.shedaniel.cloth:cloth-config-fabric"),
            "me.shedaniel:RoughlyEnoughItems-fabric:" to ("roughlyenoughitems" to "me.shedaniel:RoughlyEnoughItems-fabric"),
            "eu.pb4:placeholder-api:" to ("placeholder-api" to "eu.pb4:placeholder-api"),
            "eu.pb4:player-data-api:" to ("player-data-api" to "eu.pb4:player-data-api"),
            "eu.pb4:predicate-api:" to ("predicate-api" to "eu.pb4:predicate-api"),
        )
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric262To2612ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@26.2" &&
            context.target.platform == "fabric@26.1.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val inputs = sdk.inputs(root)
        val info = try {
            Fabric262To2612ProjectLayout.inspect(root, inputs)
        } catch (invalid: Fabric262To2612ProjectLayout.UnsupportedRoots) {
            return invalid.refuse(this, sdk)
        }
        val changes = mutableListOf<Change>()
        val exec = RuleExecution()
        val stagedWrites = linkedMapOf<Path, String>()

        val buildFile = info.buildGradleFile
        val origBuildText = info.buildGradleText.orEmpty()
        val buildDialect = buildFile?.let { GradleDslDialect.fromFileName(it.fileName.toString()) } ?: GradleDslDialect.GROOVY
        val maskedOrigBuild = if (origBuildText.isNotEmpty()) {
            GradleDslParser.maskCode(origBuildText, buildDialect, maskStrings = false)
        } else {
            ""
        }

        // 0. Fail closed on remapped Loom / Yarn builds (comment-safe via canonical GradleDslParser)
        val remapHit = if (buildFile != null && maskedOrigBuild.isNotEmpty()) REMAP_LOOM_RX.find(maskedOrigBuild) else null
        if (buildFile != null && remapHit != null) {
            val line = lineNumberAt(origBuildText, remapHit.range.first)
            exec.match(RULE_REMAP_REFUSAL, buildFile, line).refuse(
                "[UNSUPPORTED_LOADER_API] Project uses 'net.fabricmc.fabric-loom-remap' (remapped/Yarn mode); " +
                    "route fabric-26.2-to-fabric-26.1.2 only supports unobfuscated 'net.fabricmc.fabric-loom' projects."
            )
            sdk.hasPriorRefusal = true
            sdk.stagedWrites.clear()
            return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        }

        // 1. gradle-wrapper.properties -> Gradle 9.5.0 with pinned SHA-256
        val wrapperProps = ProjectFileJournal.child(root, "gradle/wrapper/gradle-wrapper.properties")
        if (wrapperProps.isRegularFile()) {
            val orig = inputs.readText(wrapperProps)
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
                val match = exec.match(RULE_GRADLE_WRAPPER, wrapperProps, 1)
                changes.add(
                    Change(
                        wrapperProps,
                        1,
                        "Set Gradle wrapper to $TARGET_GRADLE_VERSION (pinned SHA-256) for Loom $TARGET_LOOM_VERSION",
                        "gradle-wrapper.properties ($SOURCE_MC_VERSION)",
                        "gradle-$TARGET_GRADLE_VERSION-bin.zip",
                        Confidence.HIGH,
                        RULE_GRADLE_WRAPPER,
                    )
                )
                stagedWrites[wrapperProps] = updated
                match.accept()
            }
        }

        // 2. gradle.properties -> minecraft_version=26.1.2, loom_version=1.17.21, & 26.1.2 SDK lock versions
        val dynamicDepModByProp = linkedMapOf<String, String>()
        dynamicDepModByProp.putAll(DEP_MOD_BY_PROP)
        if (maskedOrigBuild.isNotEmpty()) {
            val dependencies = dependencyDeclarations(origBuildText, buildDialect).coordinates
            for ((oldPrefix, modPair) in DEP_MOD_BY_COORD) {
                val modId = modPair.first
                val propRx = Regex("""['"]${Regex.escape(oldPrefix)}\$\{(?:project\.)?([A-Za-z0-9_.-]+)\}['"]""")
                for (arg in dependencies) {
                    val pm = propRx.matchEntire(arg.text) ?: continue
                    dynamicDepModByProp.putIfAbsent(pm.groupValues[1], modId)
                }
            }
        }
        val dynamicMcRangeProps = linkedSetOf(
            "minecraft_dependency",
            "minecraft_range",
            "minecraft_version_range",
            "mc_version_range",
        )
        val dynamicLoaderRangeProps = linkedSetOf(
            "fabric_loader_dependency",
            "fabric_loader_version_range",
            "loader_version_range",
        )
        val dynamicFapiRangeProps = linkedSetOf(
            "fabric_api_dependency",
            "fabric_api_version_range",
            "fabric_api_range",
        )
        val dynamicJavaVersionProps = linkedSetOf(
            "java_version",
            "java_release",
            "java_version_min",
            "target_java",
            "target_java_version",
            "min_java_version",
        )
        if (maskedOrigBuild.isNotEmpty()) {
            val buildJavaPropRx = Regex(
                """(?:options\.release|JavaVersion\.toVersion|JavaLanguageVersion\.of)\s*[=(][^;\r\n]*?(?:project\.|\$\{(?:project\.)?|property\(['"])([A-Za-z0-9_.-]+)"""
            )
            for (pm in buildJavaPropRx.findAll(maskedOrigBuild)) {
                dynamicJavaVersionProps.add(pm.groupValues[1])
            }
        }
        val placeholderPropRx = Regex("""^\$\{(?:project\.)?([A-Za-z0-9_.-]+)\}$""")
        val embeddedPlaceholderPropRx = Regex("""\$\{(?:project\.)?([A-Za-z0-9_.-]+)\}""")
        info.fabricModJson?.takeIf { it.isRegularFile() }?.let { fmjFile ->
            runCatching { Json.parseToJsonElement(inputs.readText(fmjFile)).jsonObject }.getOrNull()?.let { rootObj ->
                val fmjDeps = rootObj["depends"] as? JsonObject
                fun collectPlaceholders(el: kotlinx.serialization.json.JsonElement?, out: MutableSet<String>) {
                    when (el) {
                        is JsonPrimitive -> if (el.isString) {
                            placeholderPropRx.matchEntire(el.content.trim())?.let { out.add(it.groupValues[1]) }
                        }
                        is JsonArray -> el.forEach { item -> collectPlaceholders(item, out) }
                        else -> Unit
                    }
                }
                collectPlaceholders(fmjDeps?.get("minecraft"), dynamicMcRangeProps)
                collectPlaceholders(fmjDeps?.get("fabricloader"), dynamicLoaderRangeProps)
                val fapiPlaceholders = linkedSetOf<String>()
                collectPlaceholders(fmjDeps?.get("fabric-api"), fapiPlaceholders)
                for (p in fapiPlaceholders) {
                    if (p !in dynamicDepModByProp) dynamicFapiRangeProps.add(p)
                }
                (fmjDeps?.get("java") as? JsonPrimitive)?.takeIf { it.isString }?.let { javaPrim ->
                    for (m in embeddedPlaceholderPropRx.findAll(javaPrim.content)) {
                        dynamicJavaVersionProps.add(m.groupValues[1])
                    }
                }
            }
        }
        val propsFile = root.resolve("gradle.properties")
        val effectiveProps = linkedMapOf<String, String>()
        if (propsFile.isRegularFile()) {
            val orig = inputs.readText(propsFile)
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
                val lineNo = idx + 1
                val newVal: String? = when (key) {
                    "minecraft_version" -> if (oldVal == SOURCE_MC_VERSION || oldVal.startsWith("26.2.")) {
                        TARGET_MC_VERSION
                    } else null
                    "minecraft_version_name" -> if (oldVal == SOURCE_MC_VERSION &&
                        info.properties["minecraft_version"] == oldVal && usesVersionName(origBuildText, buildDialect)) {
                        TARGET_MC_VERSION
                    } else null
                    "loom_version", "fabric_loom_version" -> if (oldVal != TARGET_LOOM_VERSION) TARGET_LOOM_VERSION else null
                    in dynamicMcRangeProps -> migrateMinecraftRange(oldVal)
                    in dynamicLoaderRangeProps -> migrateFabricLoaderRange(oldVal, propsFile, lineNo, RULE_GRADLE_PROPERTIES, exec)
                    in dynamicFapiRangeProps -> migrateFabricApiRange(oldVal, propsFile, lineNo, RULE_GRADLE_PROPERTIES, exec)
                    in dynamicJavaVersionProps -> migrateJavaVersionProperty(key, oldVal, propsFile, lineNo, exec)
                    "supported_minecraft_versions" -> null
                    else -> {
                        val modId = dynamicDepModByProp[key]
                        if (modId != null) {
                            sdk.targetModsById[modId]?.version ?: run {
                                if (sdk.sdkPair != null) {
                                    exec.match(RULE_GRADLE_PROPERTIES, propsFile, lineNo).refuse(
                                        "[MISSING_TARGET_SDK] Missing target $TARGET_MC_VERSION SDK JAR for gradle.properties key '$key' (mod id '$modId')."
                                    )
                                }
                                null
                            }
                        } else null
                    }
                }
                effectiveProps[key] = newVal ?: oldVal
                if (newVal != null && newVal != oldVal) {
                    val match = exec.match(RULE_GRADLE_PROPERTIES, propsFile, lineNo)
                    outLines.add("$indent$key$sep$newVal")
                    changes.add(
                        Change(
                            propsFile,
                            lineNo,
                            "Update gradle.properties '$key' for Fabric $TARGET_MC_VERSION",
                            "$key=$oldVal",
                            "$key=$newVal",
                            Confidence.HIGH,
                            RULE_GRADLE_PROPERTIES,
                        )
                    )
                    match.accept()
                    changed = true
                } else {
                    outLines.add(line)
                }
            }
            if (changed) stagedWrites[propsFile] = outLines.joinToString(nl)
        }

        // 3. build.gradle or build.gradle.kts -> Loom 1.17.21 + retargeted Maven coordinates (via shared GradleDslParser)
        if (buildFile != null && buildFile.isRegularFile()) {
            var updated = origBuildText
            val requests = loomRequests(updated, buildDialect, listOf("plugins"))
            val request = requests.ids.singleOrNull()
            if (requests.ids.size > 1) {
                exec.match(RULE_LOOM_PLUGIN, buildFile, 1).refuse(
                    "[NON_LOSSLESS_FEATURE] Conflicting root Loom plugin requests."
                )
            } else if (request != null && request.isUnversioned) {
                // A project-level explicit version overrides a pluginManagement default.
                // Keep the settings script, helper expressions and other subprojects intact.
                val lineNo = lineNumberAt(updated, request.idSpan.startOffset)
                val match = exec.match(RULE_LOOM_PLUGIN, buildFile, lineNo)
                if (!hasManagedLoomDefault(root, inputs)) {
                    match.refuse("[NON_LOSSLESS_FEATURE] Unversioned Loom requires one unambiguous pluginManagement default.")
                } else {
                    val before = request.idSpan.slice(updated)
                    val rep = if (info.isKotlinDsl) "id(\"$TARGET_LOOM_PLUGIN\") version \"$TARGET_LOOM_VERSION\"" else
                        "id '$TARGET_LOOM_PLUGIN' version '$TARGET_LOOM_VERSION'"
                    updated = GradleDslParser.applyEdits(
                        updated,
                        listOf(GradleDslTextEdit(request.idSpan.startOffset, request.idSpan.endOffset, rep))
                    )
                    changes.add(Change(buildFile, lineNo, "Pin settings-managed Loom to $TARGET_LOOM_VERSION",
                        before, rep, Confidence.HIGH, RULE_LOOM_PLUGIN))
                    match.accept()
                }
            } else if (request != null && request.versionSpan != null && request.versionLiteral != null) {
                if (request.versionLiteral != TARGET_LOOM_VERSION) {
                    val lineNo = lineNumberAt(updated, request.idSpan.startOffset)
                    val match = exec.match(RULE_LOOM_PLUGIN, buildFile, lineNo)
                    val fullSpan = GradleDslSpan(request.idSpan.startOffset, request.statementEndOffset)
                    val before = fullSpan.slice(updated)
                    val quote = if (request.versionSpan.slice(updated).startsWith("'")) "'" else "\""
                    val repVersion = "$quote$TARGET_LOOM_VERSION$quote"
                    updated = GradleDslParser.applyEdits(
                        updated,
                        listOf(GradleDslTextEdit(request.versionSpan.startOffset, request.versionSpan.endOffset, repVersion))
                    )
                    val after = before.replaceRange(
                        request.versionSpan.startOffset - fullSpan.startOffset,
                        request.versionSpan.endOffset - fullSpan.startOffset,
                        repVersion
                    )
                    changes.add(
                        Change(
                            buildFile,
                            lineNo,
                            "Set $TARGET_LOOM_PLUGIN to $TARGET_LOOM_VERSION for Minecraft $TARGET_MC_VERSION",
                            before,
                            after,
                            Confidence.HIGH,
                            RULE_LOOM_PLUGIN,
                        )
                    )
                    match.accept()
                }
            }
            // Literal Minecraft coordinate & known Fabric dependency Maven coordinates (comment-safe span edits via GradleDslParser)
            val trackedVersions = setOf("minecraft_version", "minecraft_version_name", "loom_version", "fabric_loom_version") +
                dynamicDepModByProp.keys + dynamicMcRangeProps + dynamicLoaderRangeProps + dynamicFapiRangeProps +
                dynamicJavaVersionProps
            val declarations = dependencyDeclarations(updated, buildDialect, trackedVersions)
            for (offset in declarations.unsupported) {
                exec.match(RULE_TRANSITIVE_262_DEPENDENCY, buildFile, lineNumberAt(updated, offset)).refuse(
                    "[AMBIGUOUS_OWNERSHIP] Cannot prove the configuration and coordinate of this Gradle dependency."
                )
            }
            val coordinates = declarations.coordinates
            // Verify property-backed coordinates before any edit changes their source offsets.
            checkDependencyVersions(buildFile, updated, buildDialect, declarations, effectiveProps, exec)
            val coordEdits = mutableListOf<GradleDslTextEdit>()
            for (arg in coordinates) {
                val m = SOURCE_MC_COORD.matchEntire(arg.text) ?: continue
                val lineNo = lineNumberAt(updated, arg.startOffset)
                val match = exec.match(RULE_DEPENDENCY_COORD, buildFile, lineNo)
                val rep = "${m.groupValues[1]}com.mojang:minecraft:$TARGET_MC_VERSION${m.groupValues[1]}"
                coordEdits.add(GradleDslTextEdit(arg.startOffset, arg.endOffset, rep))
                changes.add(
                    Change(
                        buildFile,
                        lineNo,
                        "Update literal Minecraft dependency coordinate to $TARGET_MC_VERSION",
                        m.value,
                        rep,
                        Confidence.HIGH,
                        RULE_DEPENDENCY_COORD,
                    )
                )
                match.accept()
            }
            // Retarget known Fabric dependency Maven coordinates
            for ((oldPrefix, modPair) in DEP_MOD_BY_COORD) {
                val (modId, newGroupArt) = modPair
                val coordRx = Regex("""(['"])${Regex.escape(oldPrefix)}([^'"]+)\1""")
                for (arg in coordinates) {
                    val m = coordRx.matchEntire(arg.text) ?: continue
                    val oldVer = m.groupValues[2]
                    val lineNo = lineNumberAt(updated, arg.startOffset)
                    if (oldVer.startsWith("\${") || oldVer.startsWith("\$")) {
                        if (newGroupArt != oldPrefix.removeSuffix(":")) {
                            val match = exec.match(RULE_DEPENDENCY_COORD, buildFile, lineNo)
                            val rep = "${m.groupValues[1]}$newGroupArt:$oldVer${m.groupValues[1]}"
                            coordEdits.add(GradleDslTextEdit(arg.startOffset, arg.endOffset, rep))
                            changes.add(
                                Change(
                                    buildFile,
                                    lineNo,
                                    "Retarget Maven artifact coordinate for $modId to $TARGET_MC_VERSION",
                                    m.value,
                                    rep,
                                    Confidence.HIGH,
                                    RULE_DEPENDENCY_COORD,
                                )
                            )
                            match.accept()
                        }
                        continue
                    }
                    val tgt = sdk.targetModsById[modId]
                    if (tgt == null) {
                        if (sdk.sdkPair != null || sdk.targetModsById.isNotEmpty()) {
                            exec.match(RULE_DEPENDENCY_COORD, buildFile, lineNo).refuse(
                                "[MISSING_TARGET_SDK] Missing target $TARGET_MC_VERSION SDK JAR for coordinate '${m.value}' (mod id '$modId')."
                            )
                        }
                        continue
                    }
                    val rep = "${m.groupValues[1]}$newGroupArt:${tgt.version}${m.groupValues[1]}"
                    if (rep != m.value) {
                        val match = exec.match(RULE_DEPENDENCY_COORD, buildFile, lineNo)
                        coordEdits.add(GradleDslTextEdit(arg.startOffset, arg.endOffset, rep))
                        changes.add(
                            Change(
                                buildFile,
                                lineNo,
                                "Update dependency coordinate for $modId from $TARGET_MC_VERSION SDK lock",
                                m.value,
                                rep,
                                Confidence.HIGH,
                                RULE_DEPENDENCY_COORD,
                            )
                        )
                        match.accept()
                    }
                }
            }
            if (coordEdits.isNotEmpty()) {
                updated = GradleDslParser.applyEdits(updated, coordEdits)
            }
            // 3a. Lower explicit Java 26 build settings to target Java 25; fail closed on --enable-preview or Java 27+
            updated = migrateBuildJavaVersionSettings(buildFile, updated, buildDialect, exec, changes)
            if (updated != origBuildText) stagedWrites[buildFile] = updated
        }

        // 4. fabric.mod.json -> update depends.minecraft (26.2 ranges -> 26.1.2) & depends.fabricloader
        val fmj = info.fabricModJson
        if (fmj != null && fmj.isRegularFile()) {
            val orig = inputs.readText(fmj)
            val obj = try {
                Json.parseToJsonElement(orig).jsonObject.toMutableMap()
            } catch (ex: Exception) {
                exec.match(RULE_FABRIC_MOD_JSON, fmj, 1).refuse("[NON_LOSSLESS_FEATURE] Invalid fabric.mod.json: ${ex.message}")
                null
            }
            if (obj != null) {
                val deps = (obj["depends"] as? JsonObject)?.toMutableMap()
                if (deps != null) {
                    var fmjChanged = false
                    val mcEl = deps["minecraft"]
                    if (mcEl is JsonPrimitive && mcEl.isString) {
                        val oldMc = mcEl.content.trim()
                        val newMc = migrateMinecraftRange(oldMc)
                        if (newMc != null && newMc != oldMc) {
                            deps["minecraft"] = JsonPrimitive(newMc)
                            fmjChanged = true
                        }
                    } else if (mcEl is JsonArray && mcEl.all { it is JsonPrimitive && it.isString }) {
                        val rawItems = mcEl.map { it.jsonPrimitive.content.trim() }
                        val joined = rawItems.joinToString(" ")
                        val migratedJoined = if (rawItems.size == 2) migrateMinecraftRange(joined) else null
                        if (migratedJoined != null && migratedJoined == ">=26.1.2 <26.2") {
                            deps["minecraft"] = buildJsonArray {
                                add(JsonPrimitive(">=26.1.2"))
                                add(JsonPrimitive("<26.2"))
                            }
                            fmjChanged = true
                        } else {
                            val mapped = rawItems.map { item -> migrateMinecraftRange(item) ?: item }
                            if (mapped != rawItems) {
                                deps["minecraft"] = buildJsonArray {
                                    for (m in mapped) add(JsonPrimitive(m))
                                }
                                fmjChanged = true
                            }
                        }
                    }
                    val javaEl = deps["java"]
                    if (javaEl is JsonPrimitive && javaEl.isString) {
                        val oldJava = javaEl.content.trim()
                        val newJava = when {
                            oldJava in setOf(">=8", ">=16", ">=17", ">=21") -> ">=$TARGET_JAVA"
                            oldJava.matches(Regex("""^(>=|>|=)?26$""")) -> ">=$TARGET_JAVA"
                            oldJava.matches(Regex("""^(>=|>|=)?(?:2[7-9]|[3-9][0-9])$""")) -> {
                                exec.match(RULE_JAVA_VERSION, fmj, 1).refuse(
                                    "[NON_LOSSLESS_FEATURE] fabric.mod.json requires Java '$oldJava' which cannot be losslessly lowered to target Java $TARGET_JAVA."
                                )
                                null
                            }
                            else -> null
                        }
                        if (newJava != null && newJava != oldJava) {
                            deps["java"] = JsonPrimitive(newJava)
                            fmjChanged = true
                        }
                    }
                    val loaderEl = deps["fabricloader"]
                    if (loaderEl is JsonPrimitive && loaderEl.isString) {
                        val oldLoader = loaderEl.content.trim()
                        val newLoader = migrateFabricLoaderRange(oldLoader, fmj, 1, RULE_FABRIC_MOD_JSON, exec)
                        if (newLoader != null && newLoader != oldLoader) {
                            deps["fabricloader"] = JsonPrimitive(newLoader)
                            fmjChanged = true
                        }
                    }
                    val fapiEl = deps["fabric-api"]
                    if (fapiEl != null) {
                        if ("fabric-api" !in sdk.targetModsById) {
                            exec.match(RULE_FABRIC_MOD_JSON, fmj, 1).refuse(
                                "[MISSING_TARGET_SDK] Required fabric.mod.json dependency 'fabric-api' has no verified target $TARGET_MC_VERSION SDK/mod artifact."
                            )
                        } else if (fapiEl is JsonPrimitive && fapiEl.isString) {
                            val oldFapi = fapiEl.content.trim()
                            val newFapi = migrateFabricApiRange(oldFapi, fmj, 1, RULE_FABRIC_MOD_JSON, exec)
                            if (newFapi != null && newFapi != oldFapi) {
                                deps["fabric-api"] = JsonPrimitive(newFapi)
                                fmjChanged = true
                            }
                        } else if (fapiEl is JsonArray && fapiEl.all { it is JsonPrimitive && it.isString }) {
                            val rawItems = fapiEl.map { it.jsonPrimitive.content.trim() }
                            val mapped = rawItems.map { item -> migrateFabricApiRange(item, fmj, 1, RULE_FABRIC_MOD_JSON, exec) ?: item }
                            if (mapped != rawItems) {
                                deps["fabric-api"] = buildJsonArray {
                                    for (m in mapped) add(JsonPrimitive(m))
                                }
                                fmjChanged = true
                            }
                        }
                    }
                    // Fail closed on required third-party or deprecated fabric.mod.json depends absent from target 26.1.2 SDK
                    val selfIds = buildSet {
                        (obj["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
                        (obj["provides"] as? JsonArray)?.forEach { el ->
                            (el as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
                        }
                    }
                    val builtinDepIds = setOf("minecraft", "fabricloader", "java", "fabric-api")
                    for (depId in deps.keys) {
                        if (depId in builtinDepIds || depId in selfIds) continue
                        if (depId !in sdk.targetModsById) {
                            exec.match(RULE_FABRIC_MOD_JSON, fmj, 1).refuse(
                                "[MISSING_TARGET_SDK] Required fabric.mod.json dependency '$depId' has no verified target $TARGET_MC_VERSION SDK/mod artifact."
                            )
                        }
                    }
                    if (fmjChanged) {
                        val match = exec.match(RULE_FABRIC_MOD_JSON, fmj, 1)
                        obj["depends"] = JsonObject(deps)
                        val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n"
                        changes.add(
                            Change(
                                fmj,
                                1,
                                "Update fabric.mod.json depends for Minecraft $TARGET_MC_VERSION",
                                "fabric.mod.json ($SOURCE_MC_VERSION)",
                                "fabric.mod.json ($TARGET_MC_VERSION)",
                                Confidence.HIGH,
                                RULE_FABRIC_MOD_JSON,
                            )
                        )
                        stagedWrites[fmj] = rendered
                        match.accept()
                    }
                }
            }
        }

        // 5. *.mixins.json -> ensure compatibilityLevel is JAVA_25
        for (decl in info.mixinDeclarations) {
            val cfgPath = decl.configPath ?: continue
            if (!cfgPath.isRegularFile()) continue
            val obj = try {
                Json.parseToJsonElement(inputs.readText(cfgPath)).jsonObject.toMutableMap()
            } catch (ex: Exception) {
                exec.match(RULE_MIXIN_COMPAT_LEVEL, cfgPath, 1).refuse("[NON_LOSSLESS_FEATURE] Invalid mixin JSON: ${ex.message}")
                continue
            }
            val oldCompat = obj["compatibilityLevel"]?.jsonPrimitive?.content
            if (oldCompat != "JAVA_25") {
                val match = exec.match(RULE_MIXIN_COMPAT_LEVEL, cfgPath, 1)
                obj["compatibilityLevel"] = JsonPrimitive("JAVA_25")
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n"
                changes.add(
                    Change(
                        cfgPath,
                        1,
                        "Ensure mixin config compatibilityLevel is JAVA_25",
                        oldCompat ?: "(missing)",
                        "JAVA_25",
                        Confidence.HIGH,
                        RULE_MIXIN_COMPAT_LEVEL,
                    )
                )
                stagedWrites[cfgPath] = rendered
                match.accept()
            }
        }

        // 6. pack.mcmeta -> Minecraft 26.1.2 min_format/max_format arrays (resource=[84,0], data=[101,1])
        val hasAssets = info.resourceRoots.any { Files.isDirectory(it.resolve("assets")) }
        val hasData = info.resourceRoots.any { Files.isDirectory(it.resolve("data")) }
        val resourceFormat = buildJsonArray { add(JsonPrimitive(TARGET_RESOURCE_MAJOR)); add(JsonPrimitive(TARGET_RESOURCE_MINOR)) }
        val dataFormat = buildJsonArray { add(JsonPrimitive(TARGET_DATA_MAJOR)); add(JsonPrimitive(TARGET_DATA_MINOR)) }
        for (resRoot in info.resourceRoots) {
            val metadata = ProjectFileJournal.child(resRoot, "pack.mcmeta")
            if (!metadata.isRegularFile()) continue
            val document = try {
                Json.parseToJsonElement(inputs.readText(metadata)).jsonObject
            } catch (ex: Exception) {
                exec.match(RULE_PACK_MCMETA, metadata, 1).refuse("[NON_LOSSLESS_FEATURE] Invalid pack.mcmeta JSON: ${ex.message}")
                continue
            }
            if ("overlays" in document) {
                exec.match(RULE_PACK_MCMETA, metadata, 1).refuse(
                    "[NON_LOSSLESS_FEATURE] Pack overlays require separately migrated format contracts: $metadata"
                )
                continue
            }
            val pack = document["pack"] as? JsonObject
            if (pack == null) {
                exec.match(RULE_PACK_MCMETA, metadata, 1).refuse(
                    "[NON_LOSSLESS_FEATURE] Missing 'pack' object in pack.mcmeta: $metadata"
                )
                continue
            }
            val minFormat = if (hasAssets || !hasData) resourceFormat else dataFormat
            val maxFormat = if (hasData) dataFormat else resourceFormat
            val migratedPack = JsonObject(
                pack.filterKeys { it !in setOf("pack_format", "supported_formats", "min_format", "max_format") } +
                    mapOf("min_format" to minFormat, "max_format" to maxFormat)
            )
            val migrated = JsonObject(document + ("pack" to migratedPack))
            if (migrated != document) {
                val match = exec.match(RULE_PACK_MCMETA, metadata, 1)
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), migrated) + "\n"
                changes.add(
                    Change(
                        metadata,
                        1,
                        "Migrate pack.mcmeta format for Minecraft $TARGET_MC_VERSION (min_format=$minFormat, max_format=$maxFormat)",
                        "pack.mcmeta ($SOURCE_MC_VERSION)",
                        "min_format=$minFormat max_format=$maxFormat",
                        Confidence.HIGH,
                        RULE_PACK_MCMETA,
                    )
                )
                stagedWrites[metadata] = rendered
                match.accept()
            }
        }

        val result = exec.recordIn(
            PassResult(
                name,
                changes,
                registeredRuleIds = registeredRuleIds,
            )
        )
        if (result.refusals.isNotEmpty() || result.errors.isNotEmpty()) {
            sdk.hasPriorRefusal = true
            sdk.stagedWrites.clear()
        } else if (write && !sdk.hasPriorRefusal) {
            if (sdk.deferFlush) {
                for ((path, content) in stagedWrites) {
                    sdk.stagedWrites[path.toAbsolutePath().normalize()] = content
                }
            } else {
                inputs.commit(stagedWrites.mapValues { it.value.toByteArray() })
            }
        }
        return result
    }

    // A display override can be a custom release label. Only follow a literal key
    // actually read as a project property when it mirrors the source game version.
    private fun usesVersionName(script: String, dialect: GradleDslDialect): Boolean {
        val tokens = GradleDslParser.lex(script, dialect).first
            .filterNot { it.isTrivia || it.kind == GradleDslTokenKind.NEWLINE }
        val aliasVars = mutableSetOf<String>()
        for (i in tokens.indices) {
            val tok = tokens[i]
            if (tok.kind == GradleDslTokenKind.IDENTIFIER && tok.text == "minecraft_version_name" &&
                tokens.getOrNull(i - 1)?.kind == GradleDslTokenKind.DOT &&
                tokens.getOrNull(i - 2)?.text == "project") {
                return true
            }
            val isKeyLiteral = tok.kind == GradleDslTokenKind.STRING &&
                tok.unquotedLiteralOrNull(dialect) == "minecraft_version_name"
            val isKeyAlias = tok.kind == GradleDslTokenKind.IDENTIFIER && tok.text in aliasVars
            if (!isKeyLiteral && !isKeyAlias) continue
            if (tokens.getOrNull(i - 1)?.kind == GradleDslTokenKind.LPAREN &&
                tokens.getOrNull(i - 2)?.text in setOf("property", "findProperty", "hasProperty") &&
                tokens.getOrNull(i - 3)?.kind == GradleDslTokenKind.DOT &&
                tokens.getOrNull(i - 4)?.text == "project") {
                return true
            }
            if (isKeyLiteral &&
                tokens.getOrNull(i - 1)?.kind == GradleDslTokenKind.ASSIGN &&
                tokens.getOrNull(i - 2)?.kind == GradleDslTokenKind.IDENTIFIER &&
                tokens.getOrNull(i - 3)?.text in setOf("String", "def", "val", "var")) {
                aliasVars.add(tokens[i - 2].text)
            }
        }
        return false
    }

    private data class LoomPluginRequest(
        val idSpan: GradleDslSpan,
        val statementEndOffset: Int,
        val isUnversioned: Boolean,
        val versionSpan: GradleDslSpan?,
        val versionLiteral: String?,
        val isValidManagedDefault: Boolean,
    )

    private data class LoomRequests(val ids: List<LoomPluginRequest>, val overrides: Boolean)

    private fun isValidManagedVersionExpr(expr: List<GradleDslToken>): Boolean {
        if (expr.isEmpty()) return false
        if (expr.size == 1 && expr[0].kind == GradleDslTokenKind.STRING) return true
        // Qualified identifier chain: chosenVersion or libs.versions.loom (never a call like chosenVersion())
        if (expr.size % 2 == 1 && expr.withIndex().all { (idx, t) ->
                if (idx % 2 == 0) t.kind == GradleDslTokenKind.IDENTIFIER else t.kind == GradleDslTokenKind.DOT
            }) {
            return true
        }
        // providers.gradleProperty("...") or providers.gradleProperty("...").get()
        if ((expr.size == 6 || expr.size == 10) &&
            expr[0].kind == GradleDslTokenKind.IDENTIFIER && expr[0].text == "providers" &&
            expr[1].kind == GradleDslTokenKind.DOT &&
            expr[2].kind == GradleDslTokenKind.IDENTIFIER && expr[2].text == "gradleProperty" &&
            expr[3].kind == GradleDslTokenKind.LPAREN &&
            expr[4].kind == GradleDslTokenKind.STRING &&
            expr[5].kind == GradleDslTokenKind.RPAREN) {
            if (expr.size == 6) return true
            return expr[6].kind == GradleDslTokenKind.DOT &&
                expr[7].kind == GradleDslTokenKind.IDENTIFIER && expr[7].text == "get" &&
                expr[8].kind == GradleDslTokenKind.LPAREN &&
                expr[9].kind == GradleDslTokenKind.RPAREN
        }
        return false
    }

    private fun loomRequests(script: String, dialect: GradleDslDialect, owner: List<String>): LoomRequests {
        val doc = GradleDslParser.parse(script, dialect)
        val overrides = doc.allBlocks.any { block ->
            "pluginManagement" in block.ownerChain &&
                (block.name == "resolutionStrategy" || block.name == "includeBuild")
        } || doc.allStatements.any { stmt ->
            "pluginManagement" in stmt.ownerChain &&
                stmt.tokens.any { it.kind == GradleDslTokenKind.IDENTIFIER && (it.text == "resolutionStrategy" || it.text == "includeBuild") }
        }
        val ids = mutableListOf<LoomPluginRequest>()
        for (stmt in doc.calls(ownerChain = owner)) {
            if (stmt.callTarget != "id" && stmt.callTarget != "`id`") continue
            val toks = stmt.tokens.filterNot { it.isTrivia || it.kind == GradleDslTokenKind.NEWLINE }
            if (toks.isEmpty()) continue
            val idSpan: GradleDslSpan
            val afterIdIdx: Int
            if (toks.size >= 4 &&
                toks[1].kind == GradleDslTokenKind.LPAREN &&
                toks[2].kind == GradleDslTokenKind.STRING &&
                toks[3].kind == GradleDslTokenKind.RPAREN &&
                toks[2].unquotedLiteralOrNull(dialect) == TARGET_LOOM_PLUGIN) {
                idSpan = GradleDslSpan(toks[0].startOffset, toks[3].endOffset)
                afterIdIdx = 4
            } else if (toks.size >= 2 &&
                toks[1].kind == GradleDslTokenKind.STRING &&
                toks[1].unquotedLiteralOrNull(dialect) == TARGET_LOOM_PLUGIN) {
                idSpan = GradleDslSpan(toks[0].startOffset, toks[1].endOffset)
                afterIdIdx = 2
            } else {
                continue
            }
            val tail = toks.drop(afterIdIdx)
            val isUnversioned = tail.isEmpty()
            var versionTok: GradleDslToken? = null
            if (tail.size >= 2 && tail[0].kind == GradleDslTokenKind.IDENTIFIER && tail[0].text == "version" &&
                tail[1].kind == GradleDslTokenKind.STRING) {
                versionTok = tail[1]
            } else if (tail.size >= 5 && tail[0].kind == GradleDslTokenKind.DOT &&
                tail[1].kind == GradleDslTokenKind.IDENTIFIER && tail[1].text == "version" &&
                tail[2].kind == GradleDslTokenKind.LPAREN && tail[3].kind == GradleDslTokenKind.STRING &&
                tail[4].kind == GradleDslTokenKind.RPAREN) {
                versionTok = tail[3]
            } else if (tail.size >= 4 && tail[0].kind == GradleDslTokenKind.IDENTIFIER && tail[0].text == "version" &&
                tail[1].kind == GradleDslTokenKind.LPAREN && tail[2].kind == GradleDslTokenKind.STRING &&
                tail[3].kind == GradleDslTokenKind.RPAREN) {
                versionTok = tail[2]
            }
            val managedExpr = if (tail.size >= 2 && tail[0].kind == GradleDslTokenKind.IDENTIFIER && tail[0].text == "version") {
                tail.drop(1)
            } else {
                emptyList()
            }
            ids.add(
                LoomPluginRequest(
                    idSpan = idSpan,
                    statementEndOffset = toks.last().endOffset,
                    isUnversioned = isUnversioned,
                    versionSpan = versionTok?.span,
                    versionLiteral = versionTok?.unquotedLiteralOrNull(dialect),
                    isValidManagedDefault = isValidManagedVersionExpr(managedExpr),
                )
            )
        }
        return LoomRequests(ids, overrides)
    }

    private fun hasManagedLoomDefault(root: Path, inputs: ProjectFileJournal): Boolean {
        val settings = listOf("settings.gradle", "settings.gradle.kts").map { ProjectFileJournal.child(root, it) }
            .singleOrNull { Files.isRegularFile(it, java.nio.file.LinkOption.NOFOLLOW_LINKS) } ?: return false
        val script = inputs.readText(settings)
        val dialect = GradleDslDialect.fromFileName(settings.fileName.toString())
        val defaults = loomRequests(script, dialect, listOf("pluginManagement", "plugins"))
        if (defaults.overrides) return false
        val request = defaults.ids.singleOrNull() ?: return false
        return request.isValidManagedDefault
    }

    /** The edit set is narrower than the set of declarations that must be accounted for. */
    private data class DependencyDeclarations(
        val coordinates: List<GradleDslToken>,
        val unsupported: List<Int>,
        val possibleOverrides: Set<String>,
    )

    private fun dependencyDeclarations(
        script: String, dialect: GradleDslDialect, trackedVersions: Set<String> = emptySet(),
    ): DependencyDeclarations {
        val doc = GradleDslParser.parse(script, dialect).requireBalanced()
        val configurations = setOf(
            "minecraft", "implementation", "api", "compileOnly", "compileOnlyApi", "runtimeOnly",
            "modImplementation", "modApi", "modCompileOnly", "modRuntimeOnly", "include", "shadow",
        )
        val registrationMethods = configurations + "add"
        val coordinate = Regex("""[A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+:[^\s:]+""")
        val result = mutableListOf<GradleDslToken>()
        val unsupported = linkedSetOf<Int>()
        val possibleOverrides = mutableSetOf<String>()
        val approvedHandlers = mutableSetOf<Int>()
        val handlers = setOf("dependencies", "getDependencies", "DependencyHandler")

        fun recordCall(call: GradleDslStatement, tokens: List<GradleDslToken>, callee: String?) {
            // A diagnostic or a literal local binding does not declare a module.
            if (callee != null && callee in setOf("println", "print", "logger.info", "logger.debug", "logger.lifecycle") &&
                call.trailingBlock == null &&
                tokens.count { it.kind == GradleDslTokenKind.IDENTIFIER } == callee.count { it == '.' } + 1) return
            if (call.statementKind == GradleDslStatementKind.VARIABLE_DECLARATION &&
                tokens.size == 4 && tokens[2].text == "=" && tokens[3].kind == GradleDslTokenKind.STRING &&
                call.trailingBlock == null) return

            // A trailing action may override the version or register another dependency.
            // Only isolated metadata clauses are known not to do so.
            val action = call.trailingBlock
            if (action != null && (action.closureParameters.isNotEmpty() || action.statements.any {
                    it.callTarget !in setOf("because", "exclude") || it.trailingBlock != null ||
                        it.tokens.drop(1).any { token -> token.text in registrationMethods }
                })) {
                unsupported.add(call.startOffset)
                return
            }
            val args = when {
                tokens.getOrNull(1)?.text == "(" && tokens.last().text == ")" -> tokens.drop(2).dropLast(1)
                dialect == GradleDslDialect.GROOVY -> tokens.drop(1)
                else -> emptyList()
            }
            val arg = when {
                callee in configurations -> args.singleOrNull()
                callee == "add" && args.size == 3 && args[1].text == "," &&
                    args[0].unquotedLiteralOrNull(dialect) in configurations -> args[2]
                else -> null
            }
            if (arg == null || arg.kind != GradleDslTokenKind.STRING ||
                arg.text.startsWith("\"\"\"") || arg.text.startsWith("'".repeat(3)) || '\\' in arg.text ||
                !coordinate.matches(arg.text.drop(1).dropLast(1))) {
                // Includes custom configurations, map notation, nested calls and computed arguments.
                unsupported.add(call.startOffset)
                return
            }
            result.add(arg)
        }

        // Approve exact receiver offsets, never whole statements or entire task scopes.
        for (statement in doc.topLevelStatements) {
            val tokens = statement.tokens
            val start = if (tokens.take(2).map { it.text } == listOf("project", ".")) 2 else 0
            val owner = tokens.getOrNull(start) ?: continue
            if (owner.text != "dependencies") continue
            val block = statement.trailingBlock
            if (tokens.size == start + 1 && block != null && block.closureParameters.isEmpty()) {
                approvedHandlers.add(owner.startOffset)
                for (call in block.statements) recordCall(call, call.tokens, call.callTarget)
            } else if (block == null && tokens.drop(start + 1).take(3).map { it.text } == listOf(".", "add", "(") &&
                tokens.last().text == ")") {
                approvedHandlers.add(owner.startOffset)
                recordCall(statement, tokens.drop(start + 2), "add")
            }
        }

        fun bind(token: GradleDslToken, base: Int) {
            val key = token.unquotedLiteralOrNull(dialect) ?: token.text.trim('`')
            if (possibleOverrides.add(key) && key in trackedVersions) unsupported.add(base + token.startOffset)
        }

        // A declaration can have several uninitialized names. Do not interpret commas
        // in a call or list initializer as new declarations.
        for (statement in doc.allStatements) {
            val tokens = statement.tokens
            val first = tokens.firstOrNull()?.text ?: continue
            if (first !in setOf("def", "final", "var", "val", "int", "long", "boolean", "float", "double", "char", "byte", "short") &&
                first.firstOrNull()?.isUpperCase() != true) continue
            var depth = 0
            for ((i, token) in tokens.withIndex()) {
                when (token.text) {
                    "(", "[", "{" -> depth++
                    ")", "]", "}" -> depth--
                    "," -> if (depth == 0) tokens.getOrNull(i + 1)?.let { bind(it, 0) }
                }
            }
        }

        fun scanExpressions(tokens: List<GradleDslToken>, source: String, base: Int) {
            val code = tokens.filterNot { it.isTrivia || it.kind == GradleDslTokenKind.NEWLINE }
            val parens = ArrayDeque<Int>()
            val braces = ArrayDeque<Int>()
            fun bindParameters(start: Int, end: Int) {
                var depth = 0
                var inDefault = false
                for (index in start until end) {
                    val parameter = code[index]
                    when (parameter.text) {
                        "(", "[", "{" -> depth++
                        ")", "]", "}" -> depth--
                        "=" -> if (depth == 0) inDefault = true
                        "," -> if (depth == 0) inDefault = false
                        else -> if (!inDefault && parameter.kind == GradleDslTokenKind.IDENTIFIER &&
                            (index + 1 == end || code[index + 1].text in setOf(",", "=", ":", ")"))) {
                            bind(parameter, base)
                        }
                    }
                }
            }
            for ((i, token) in code.withIndex()) {
                val previous = code.getOrNull(i - 1)?.text
                val next = code.getOrNull(i + 1)
                if (base + token.startOffset !in approvedHandlers &&
                    Fabric262To2612ProjectLayout.referencesGradleObject(code, i, dialect, handlers)) {
                    unsupported.add(base + token.startOffset)
                }
                // Closure headers can span lines and contain typed/defaulted parameters.
                // Keep the opening delimiters so earlier names cannot hide behind a comma.
                when (token.text) {
                    "{" -> braces.addLast(i)
                    "}" -> braces.removeLastOrNull()
                    "(" -> parens.addLast(i)
                    ")" -> {
                        val open = parens.removeLastOrNull()
                        if (open != null) {
                            val before = code.getOrNull(open - 1)?.text
                            // Groovy permits a single binding in a destructuring declaration.
                            if (next?.text == "=" && (dialect == GradleDslDialect.GROOVY ||
                                    code.subList(open + 1, i).any { it.text == "," })) {
                                bindParameters(open + 1, i)
                                if (dialect == GradleDslDialect.GROOVY) unsupported.add(base + code[open].startOffset)
                            } else if (next?.text == "->" || before == "catch" ||
                                (next?.text == "{" && code.getOrNull(open - 2)?.kind == GradleDslTokenKind.IDENTIFIER &&
                                    before !in setOf("if", "while", "for", "when"))) {
                                bindParameters(open + 1, i)
                            }
                        }
                    }
                    "->" -> {
                        val open = braces.lastOrNull()
                        if (open != null) bindParameters(open + 1, i)
                        else if (previous != ")") code.getOrNull(i - 1)?.let { bind(it, base) }
                    }
                }
                val typed = token.kind == GradleDslTokenKind.IDENTIFIER &&
                    (previous?.firstOrNull()?.isUpperCase() == true ||
                        previous in setOf("boolean", "byte", "char", "short", "int", "long", "float", "double", ">", "]"))
                if (next?.kind in setOf(GradleDslTokenKind.ASSIGN, GradleDslTokenKind.COMPOUND_ASSIGN) ||
                    previous in setOf("def", "val", "var", "final", "++", "--") || typed ||
                    next?.text in setOf("in", "++", "--") ||
                    (previous == "[" && next?.text == "]" && code.getOrNull(i + 2)?.text == "=") ||
                    (previous == "(" && code.getOrNull(i - 2)?.text in setOf("set", "setProperty", "put"))) {
                    bind(token, base)
                }
                for (span in token.interpolations) {
                    val expression = span.slice(source).drop(1)
                    scanExpressions(GradleDslParser.lex(expression, dialect).first, expression, base + span.startOffset + 1)
                }
            }
        }
        scanExpressions(doc.tokens, script, 0)
        return DependencyDeclarations(result, unsupported.toList(), possibleOverrides)
    }

    private fun checkDependencyVersions(
        buildFile: Path,
        buildText: String,
        dialect: GradleDslDialect,
        declarations: DependencyDeclarations,
        effectiveProps: Map<String, String>,
        exec: RuleExecution,
    ) {
        val coordRx = Regex("""(['"])([A-Za-z0-9_.-]+):([A-Za-z0-9_.-]+):([^'"\s]+)\1""")
        val propRefRx = Regex("""\$\{(?:project\.)?(?:property\(['"]([A-Za-z0-9_.-]+)['"]\)|([A-Za-z0-9_.-]+))\}|\$([A-Za-z0-9_.-]+)""")
        val knownSdkPrefixes = DEP_MOD_BY_COORD.map { it.first }.toSet() + DEP_MOD_BY_COORD.map { "${it.second.second}:" }.toSet()

        fun resolvePropPlaceholders(raw: String): String = propRefRx.replace(raw) { m ->
            val key = m.groupValues[1].ifEmpty { m.groupValues[2] }.ifEmpty { m.groupValues[3] }
            effectiveProps[key] ?: m.value
        }

        // Only a single project property can prove the complete interpolated game version.
        // Groovy also exposes project properties directly. A local binding can shadow them.
        val groovyProperty = Regex("""(?:project\.)?([A-Za-z_][A-Za-z0-9_]*)""")
        val propertyCall = Regex("""(?:project\.)?property\((['"])([A-Za-z0-9_.-]+)\1\)""")
        fun verifiedMinecraftVersion(arg: GradleDslToken, version: String): Boolean {
            val reference = arg.interpolations.singleOrNull()?.slice(buildText) ?: return false
            if (reference != version) return false
            val expression = reference.drop(1).removeSurrounding("{", "}")
            val call = propertyCall.matchEntire(expression)
            if (dialect == GradleDslDialect.KOTLIN && call?.groupValues?.get(1) == "'") return false
            val key = when {
                call != null -> call.groupValues[2]
                dialect == GradleDslDialect.GROOVY -> groovyProperty.matchEntire(expression)?.groupValues?.get(1)
                else -> null
            } ?: return false
            return effectiveProps[key] == TARGET_MC_VERSION && key !in declarations.possibleOverrides &&
                expression.substringBefore('.').substringBefore('(') !in declarations.possibleOverrides
        }

        val reported = mutableSetOf<String>()
        for (arg in declarations.coordinates) {
            val lineNo = lineNumberAt(buildText, arg.startOffset)
            val raw = arg.text.drop(1).dropLast(1)
            if (raw.startsWith("com.mojang:minecraft:")) {
                val version = raw.substringAfter("com.mojang:minecraft:")
                if (version != TARGET_MC_VERSION && !SOURCE_MC_COORD.matches(arg.text) &&
                    !verifiedMinecraftVersion(arg, version)) {
                    exec.match(RULE_TRANSITIVE_262_DEPENDENCY, buildFile, lineNo).refuse(
                        "[AMBIGUOUS_OWNERSHIP] Cannot verify the Minecraft version as $TARGET_MC_VERSION."
                    )
                }
                continue
            }
            // SDK-managed versions and arbitrary third-party property names must have
            // the same binding proof as Minecraft, before any SDK exemption applies.
            if (arg.interpolations.any { span ->
                    val ref = span.slice(buildText)
                    val match = propRefRx.matchEntire(ref) ?: return@any false
                    val key = match.groupValues.drop(1).first { it.isNotEmpty() }.removePrefix("project.")
                    val receiver = ref.drop(1).removePrefix("{").substringBefore('.').substringBefore('(')
                    key in declarations.possibleOverrides || receiver in declarations.possibleOverrides
                }) {
                exec.match(RULE_TRANSITIVE_262_DEPENDENCY, buildFile, lineNo).refuse(
                    "[AMBIGUOUS_OWNERSHIP] A local binding may override the Gradle dependency version."
                )
                continue
            }
            if (knownSdkPrefixes.any { raw.startsWith(it) }) continue
            val m = coordRx.matchEntire(arg.text)
            if (m == null) {
                exec.match(RULE_TRANSITIVE_262_DEPENDENCY, buildFile, lineNo).refuse(
                    "[AMBIGUOUS_OWNERSHIP] Cannot resolve the Gradle dependency coordinate."
                )
                continue
            }
            val group = m.groupValues[2]
            val artifact = m.groupValues[3]
            val rawVer = m.groupValues[4]
            val resolvedVer = resolvePropPlaceholders(rawVer)
            if ('$' in resolvedVer) {
                exec.match(RULE_TRANSITIVE_262_DEPENDENCY, buildFile, lineNo).refuse(
                    "[AMBIGUOUS_OWNERSHIP] Cannot resolve the version of Gradle dependency '$group:$artifact'."
                )
                continue
            }
            val coordKey = "$group:$artifact:$resolvedVer"
            if (coordKey in reported) continue

            if (resolvedVer == SOURCE_MC_VERSION || Fabric262To2612SdkContext.is262TargetVersion(resolvedVer)) {
                reported.add(coordKey)
                exec.match(RULE_TRANSITIVE_262_DEPENDENCY, buildFile, lineNo).refuse(
                    "[MISSING_TARGET_SDK] Third-party dependency '$coordKey' explicitly targets Minecraft 26.2 and has no verified 26.1.2 target SDK mapping."
                )
                continue
            }
            val inspection = sdk.inspectCachedTransitive262Deps(group, artifact, resolvedVer)
            if (inspection.incompatible262.isNotEmpty()) {
                reported.add(coordKey)
                exec.match(RULE_TRANSITIVE_262_DEPENDENCY, buildFile, lineNo).refuse(
                    "[MISSING_TARGET_SDK] Third-party dependency '$coordKey' requires incompatible 26.2 dependency(ies) ${inspection.incompatible262.joinToString(", ")} in cached POM/Gradle/JAR metadata, which conflicts with target Fabric $TARGET_MC_VERSION SDK."
                )
            } else if (inspection.inspectionErrors.isNotEmpty()) {
                reported.add(coordKey)
                exec.match(RULE_TRANSITIVE_262_DEPENDENCY, buildFile, lineNo).refuse(
                    "[AMBIGUOUS_OWNERSHIP] Cannot prove 26.1.2 compatibility for cached dependency '$coordKey' due to unreadable/malformed metadata or unsupported version predicate(s): ${inspection.inspectionErrors.joinToString(", ")}."
                )
            }
        }
    }

    private data class SemVerCore(
        val major: Int,
        val minor: Int,
        val patch: Int,
        val isPrerelease: Boolean = false,
        val buildMeta: String? = null,
    ) : Comparable<SemVerCore> {
        override fun compareTo(other: SemVerCore): Int {
            val c = compareValuesBy(this, other, SemVerCore::major, SemVerCore::minor, SemVerCore::patch)
            if (c != 0) return c
            return when {
                isPrerelease == other.isPrerelease -> 0
                isPrerelease -> -1
                else -> 1
            }
        }
    }

    private fun parseSemVerCore(raw: String): SemVerCore? {
        val m = Regex("""^(\d+)\.(\d+)(?:\.(\d+))?(?:-([A-Za-z0-9.-]+))?(?:\+([A-Za-z0-9.-]+))?$""").matchEntire(raw.trim())
            ?: return null
        return SemVerCore(
            major = m.groupValues[1].toIntOrNull() ?: return null,
            minor = m.groupValues[2].toIntOrNull() ?: return null,
            patch = m.groupValues[3].ifEmpty { "0" }.toIntOrNull() ?: return null,
            isPrerelease = m.groupValues[4].isNotEmpty(),
            buildMeta = m.groupValues[5].ifEmpty { null },
        )
    }

    private fun migrateJavaVersionProperty(
        key: String,
        oldVal: String,
        file: Path,
        lineNo: Int,
        exec: RuleExecution,
    ): String? {
        val trimmed = oldVal.trim()
        val m26 = Regex("""^(>=|>|=)?26$""").matchEntire(trimmed)
        if (m26 != null) {
            return "${m26.groupValues[1]}$TARGET_JAVA"
        }
        if (Regex("""^(>=|>|=)?(?:2[7-9]|[3-9][0-9])$""").matches(trimmed)) {
            exec.match(RULE_JAVA_VERSION, file, lineNo).refuse(
                "[NON_LOSSLESS_FEATURE] gradle.properties '$key=$trimmed' requires Java > 26 which cannot be losslessly lowered to target Java $TARGET_JAVA."
            )
        }
        return null
    }

    private fun migrateBuildJavaVersionSettings(
        buildFile: Path,
        buildText: String,
        dialect: GradleDslDialect,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): String {
        val masked = GradleDslParser.maskCode(buildText, dialect, maskStrings = false)
        val previewRx = Regex("""--enable-preview""")
        val unsupportedHighJavaRx = Regex(
            """\b(?:VERSION_(?:2[7-9]|[3-9][0-9])|JavaLanguageVersion\.of\s*\(\s*(?:2[7-9]|[3-9][0-9])\s*\)|options\.release(?:\.set\s*\(\s*|\s*=\s*)(?:2[7-9]|[3-9][0-9])\b|JavaVersion\.toVersion\s*\(\s*(?:2[7-9]|[3-9][0-9])\s*\))"""
        )
        for ((idx, maskedLine) in masked.split(Regex("""\r?\n""")).withIndex()) {
            val lineNo = idx + 1
            if (previewRx.containsMatchIn(maskedLine)) {
                exec.match(RULE_JAVA_VERSION, buildFile, lineNo).refuse(
                    "[NON_LOSSLESS_FEATURE] Build enables '--enable-preview'; Java preview features cannot be losslessly lowered to target Java $TARGET_JAVA."
                )
            }
            val hi = unsupportedHighJavaRx.find(maskedLine)
            if (hi != null) {
                exec.match(RULE_JAVA_VERSION, buildFile, lineNo).refuse(
                    "[NON_LOSSLESS_FEATURE] Build specifies '${hi.value}' (> Java 26) which cannot be losslessly lowered to target Java $TARGET_JAVA."
                )
            }
        }

        val patterns: List<Pair<Regex, (MatchResult) -> String>> = listOf(
            Regex("""(\boptions\.release\s*=\s*)26\b""") to { m -> "${m.groupValues[1]}$TARGET_JAVA" },
            Regex("""(\boptions\.release\.set\s*\(\s*)26(\s*\))""") to { m -> "${m.groupValues[1]}$TARGET_JAVA${m.groupValues[2]}" },
            Regex("""(\bJavaLanguageVersion\.of\s*\(\s*)26(\s*\))""") to { m -> "${m.groupValues[1]}$TARGET_JAVA${m.groupValues[2]}" },
            Regex("""(\bJavaVersion\.toVersion\s*\(\s*)26(\s*\))""") to { m -> "${m.groupValues[1]}$TARGET_JAVA${m.groupValues[2]}" },
            Regex("""\bVERSION_26\b""") to { _ -> "VERSION_$TARGET_JAVA" },
            Regex("""(\b(?:sourceCompatibility|targetCompatibility)\s*=\s*)(['"]?)26\2\b""") to { m ->
                "${m.groupValues[1]}${m.groupValues[2]}$TARGET_JAVA${m.groupValues[2]}"
            },
            Regex("""(\b(?:int|var|val|def)\s+[A-Za-z0-9_]*[Jj]ava[A-Za-z0-9_]*\s*=\s*)26\b""") to { m ->
                "${m.groupValues[1]}$TARGET_JAVA"
            },
        )
        val edits = mutableListOf<GradleDslTextEdit>()
        for ((rx, repl) in patterns) {
            for (m in rx.findAll(masked)) {
                val start = m.range.first
                val end = m.range.last + 1
                if (edits.any { it.startOffset < end && start < it.endOffset }) continue
                val replacement = repl(m)
                if (replacement != m.value) {
                    edits.add(GradleDslTextEdit(start, end, replacement))
                }
            }
        }
        if (edits.isEmpty()) return buildText
        val origLines = buildText.split(Regex("""\r?\n"""))
        val updated = GradleDslParser.applyEdits(buildText, edits)
        val newLines = updated.split(Regex("""\r?\n"""))
        val changedLineNos = edits.map { lineNumberAt(buildText, it.startOffset) }.distinct().sorted()
        for (lineNo in changedLineNos) {
            val match = exec.match(RULE_JAVA_VERSION, buildFile, lineNo)
            changes.add(
                Change(
                    buildFile,
                    lineNo,
                    "Lower explicit Java 26 build configuration to target Java $TARGET_JAVA for Fabric $TARGET_MC_VERSION",
                    origLines.getOrElse(lineNo - 1) { "" }.trim(),
                    newLines.getOrElse(lineNo - 1) { "" }.trim(),
                    Confidence.HIGH,
                    RULE_JAVA_VERSION,
                )
            )
            match.accept()
        }
        return updated
    }

    private fun satisfiesSemVer(tgt: SemVerCore, op: String, bound: SemVerCore): Boolean = when (op) {
        "", "=" -> tgt == bound
        ">=" -> tgt >= bound
        ">" -> tgt > bound
        "<=" -> tgt <= bound
        "<" -> tgt < bound
        "~" -> tgt >= bound && tgt.major == bound.major && tgt.minor == bound.minor
        "^" -> when {
            bound.major > 0 -> tgt >= bound && tgt.major == bound.major
            bound.minor > 0 -> tgt >= bound && tgt.major == 0 && tgt.minor == bound.minor
            else -> tgt >= bound && tgt.major == 0 && tgt.minor == 0 && tgt.patch == bound.patch
        }
        else -> false
    }

    private fun is262BuildMeta(buildMeta: String?): Boolean =
        buildMeta != null && (buildMeta == SOURCE_MC_VERSION || buildMeta.startsWith("$SOURCE_MC_VERSION."))

    private fun migrateFabricApiRange(
        oldRange: String,
        file: Path,
        line: Int,
        ruleId: String,
        exec: RuleExecution,
    ): String? {
        val trimmed = oldRange.trim()
        if (trimmed.isEmpty() || trimmed.contains("\${") || trimmed.startsWith("$")) return null

        val tgtRaw = sdk.targetModsById["fabric-api"]?.version
        if (tgtRaw == null) {
            exec.match(ruleId, file, line).refuse(
                "[MISSING_TARGET_SDK] Missing target $TARGET_MC_VERSION SDK JAR for fabric-api range '$trimmed' (mod id 'fabric-api')."
            )
            return null
        }
        if (trimmed == "*") return null

        val compRx = Regex("""^(>=|>|<=|<|~|\^|=)?(\d+\.\d+(?:\.\d+)?(?:-[A-Za-z0-9.-]+)?(?:\+[A-Za-z0-9.-]+)?)$""")
        val wildcardRx = Regex("""^(\d+)\.(\d+)\.[xX*]$""")
        val tokens = trimmed.split(Regex("""\s+"""))
        val parsed = mutableListOf<Triple<String, SemVerCore, String>>()
        for (tok in tokens) {
            val wm = wildcardRx.matchEntire(tok)
            if (wm != null) {
                val maj = wm.groupValues[1].toIntOrNull()
                val min = wm.groupValues[2].toIntOrNull()
                if (maj != null && min != null) {
                    parsed.add(Triple("~", SemVerCore(maj, min, 0), tok))
                    continue
                }
            }
            val m = compRx.matchEntire(tok)
            if (m == null) {
                if (tok.contains(SOURCE_MC_VERSION)) {
                    exec.match(ruleId, file, line).refuse(
                        "[NON_LOSSLESS_FEATURE] Unrecognized fabric-api $SOURCE_MC_VERSION version constraint '$trimmed' cannot be losslessly backported."
                    )
                }
                return null
            }
            val op = m.groupValues[1]
            val ver = parseSemVerCore(m.groupValues[2]) ?: run {
                exec.match(ruleId, file, line).refuse(
                    "[NON_LOSSLESS_FEATURE] Unparseable fabric-api version constraint '$trimmed'."
                )
                return null
            }
            parsed.add(Triple(op, ver, tok))
        }

        val tgt = parseSemVerCore(tgtRaw)
        if (tgt == null) {
            exec.match(ruleId, file, line).refuse(
                "[MISSING_TARGET_SDK] Unparseable target $TARGET_MC_VERSION fabric-api version '$tgtRaw' in SDK lock."
            )
            return null
        }

        val has262Meta = parsed.any { (_, v, _) -> is262BuildMeta(v.buildMeta) }
        val allSatisfied = parsed.all { (op, v, _) -> satisfiesSemVer(tgt, op, v) }
        if (allSatisfied && !has262Meta) return null

        for ((op, v, _) in parsed) {
            if (op in setOf("<", "<=") && !satisfiesSemVer(tgt, op, v)) {
                exec.match(ruleId, file, line).refuse(
                    "[NON_LOSSLESS_FEATURE] fabric-api upper-bound constraint '$trimmed' excludes target $TARGET_MC_VERSION fabric-api '$tgtRaw'."
                )
                return null
            }
            if (op in setOf("^", "~") && !satisfiesSemVer(tgt, op, v) && tgt > v) {
                exec.match(ruleId, file, line).refuse(
                    "[NON_LOSSLESS_FEATURE] fabric-api upper-bound caret/tilde constraint '$trimmed' excludes newer target $TARGET_MC_VERSION fabric-api '$tgtRaw'."
                )
                return null
            }
        }
        for ((op, v, _) in parsed) {
            if (op !in setOf("<", "<=") && v.major != tgt.major) {
                exec.match(ruleId, file, line).refuse(
                    "[NON_LOSSLESS_FEATURE] fabric-api major version constraint '$trimmed' is incompatible with target $TARGET_MC_VERSION fabric-api '$tgtRaw'."
                )
                return null
            }
        }

        if (parsed.size == 1) {
            val (op, _, _) = parsed[0]
            if (op in setOf("", "=", ">=", ">", "~", "^")) {
                return ">=$tgtRaw"
            }
            exec.match(ruleId, file, line).refuse(
                "[NON_LOSSLESS_FEATURE] Upper-only fabric-api $SOURCE_MC_VERSION constraint '$trimmed' cannot be unambiguously backported."
            )
            return null
        }
        if (parsed.size == 2) {
            val lower = parsed.firstOrNull { it.first in setOf(">=", ">") }
            val upper = parsed.firstOrNull { it.first in setOf("<", "<=") }
            if (lower != null && upper != null) {
                return if (is262BuildMeta(upper.second.buildMeta)) {
                    ">=$tgtRaw"
                } else {
                    ">=$tgtRaw ${upper.third}"
                }
            }
        }
        exec.match(ruleId, file, line).refuse(
            "[NON_LOSSLESS_FEATURE] Complex fabric-api version constraint '$trimmed' cannot be unambiguously backported to '$tgtRaw'."
        )
        return null
    }

    private fun migrateFabricLoaderRange(
        oldLoader: String,
        file: Path,
        line: Int,
        ruleId: String,
        exec: RuleExecution,
    ): String? {
        val trimmed = oldLoader.trim()
        if (!trimmed.matches(Regex("""^(>=|>|~|\^|=)0\.2[0-9]\.[0-9]+$"""))) return null
        val tgtLoader = sdk.targetModsById["fabricloader"]?.version
        if (tgtLoader == null) {
            exec.match(ruleId, file, line).refuse(
                "[MISSING_TARGET_SDK] Missing target $TARGET_MC_VERSION SDK JAR for fabricloader range '$trimmed' (mod id 'fabricloader')."
            )
            return null
        }
        return ">=$tgtLoader"
    }

    private fun migrateMinecraftRange(oldMc: String): String? {
        val trimmed = oldMc.trim()
        if (trimmed == "26.2.x") return "26.1.x"
        val exactOrTilde = Regex("""^(~|\^|=)?26\.2(?:\.[0-9]+)?-?$""").matchEntire(trimmed)
        if (exactOrTilde != null) {
            return "${exactOrTilde.groupValues[1]}$TARGET_MC_VERSION"
        }
        val boundedRange = Regex(
            """^(>=|>)?26\.2(?:\.[0-9]+)?-?\s+(<26\.[3-9][0-9]*-?|<=26\.[2-9][0-9]*(?:\.[0-9]+|\.x)?)$"""
        ).matchEntire(trimmed)
        if (boundedRange != null) {
            return ">=26.1.2 <26.2"
        }
        val lowerBound262 = Regex("""^(>=|>)26\.2(?:\.[0-9]+)?-?$""").matchEntire(trimmed)
        if (lowerBound262 != null) {
            return ">=$TARGET_MC_VERSION"
        }
        // Ranges like >=26.1, >=26.1.2, * already allow 26.1.2 verbatim
        return null
    }

    private fun lineNumberAt(text: String, offset: Int): Int =
        text.substring(0, offset.coerceIn(0, text.length)).count { it == '\n' } + 1
}
