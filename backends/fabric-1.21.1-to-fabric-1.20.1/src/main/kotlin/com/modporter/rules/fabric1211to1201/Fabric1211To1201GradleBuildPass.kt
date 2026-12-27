package com.modporter.rules.fabric1211to1201

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.path.isRegularFile

/**
 * Backports Yarn Fabric 1.21.1 Gradle/Loom/resources (Gradle 9.7.0, Loom-remap 1.18.2, Java 21)
 * to Yarn Fabric 1.20.1 (Gradle 8.10.2, fabric-loom 1.8.13, Java 17, Loader >=0.16.10).
 */
internal class Fabric1211To1201GradleBuildPass(
    private val sdk: Fabric1211To1201SdkContext,
) : ProjectScopedPass {
    override val name = "Fabric 1.21.1 -> 1.20.1 Gradle & Resources"
    override val order = 10
    override val migratesBuildRoot = true

    override fun finishProject(projectDir: Path) = sdk.discard()

    override val registeredRuleIds = setOf(
        "fabric.b1211.gradle-wrapper",
        "fabric.b1211.loom-plugin",
        DATAGEN_RULE,
        YARN_RULE,
        "fabric.b1211.java-release",
        "fabric.b1211.gradle-properties",
        "fabric.b1211.dependency-coord",
        "fabric.b1211.fabric-mod-json",
        "fabric.b1211.mixin-compat-level",
        "fabric.b1211.pack-mcmeta",
    )

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private val prettyJson = Json { prettyPrint = true; prettyPrintIndent = "  " }

    companion object {
        private const val YARN_RULE = "fabric.b1211.literal-yarn"
        private const val DATAGEN_RULE = "fabric.b1211.loom-datagen"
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
            "loaderVersion" to "fabricloader",
            "modmenu_version" to "modmenu",
            "mod_menu_version" to "modmenu",
            "modMenuVersion" to "modmenu",
            "cloth_version" to "cloth-config",
            "cloth_config_version" to "cloth-config",
            "clothConfigVersion" to "cloth-config",
            "jei_version" to "jei",
            "rei_version" to "roughlyenoughitems",
        )

        private val DEP_MOD_BY_COORD = listOf(
            "mezz.jei:jei-1.21.1-fabric:" to ("jei" to "mezz.jei:jei-1.20.1-fabric"),
            "me.shedaniel:RoughlyEnoughItems-fabric:" to ("roughlyenoughitems" to "me.shedaniel:RoughlyEnoughItems-fabric"),
            "com.terraformersmc:modmenu:" to ("modmenu" to "com.terraformersmc:modmenu"),
            "me.shedaniel.cloth:cloth-config-fabric:" to ("cloth-config" to "me.shedaniel.cloth:cloth-config-fabric"),
            "net.fabricmc.fabric-api:fabric-api:" to ("fabric-api" to "net.fabricmc.fabric-api:fabric-api"),
            "net.fabricmc:fabric-loader:" to ("fabricloader" to "net.fabricmc:fabric-loader"),
        )
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric1211To1201ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.21.1" &&
            context.target.platform == "fabric@1.20.1" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)
    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult =
        sdk.runStage(this, projectDir, write, last = false) { root ->
            val info = Fabric1211To1201ProjectLayout.inspect(root, sdk::readText)
            val changes = mutableListOf<Change>()
            val pending = linkedMapOf<Path, String>()
            val execution = RuleExecution()
            val targetYarn = sdk.targetYarnVersion
            if (targetYarn == null) {
                execution.match("fabric.b1211.literal-yarn", root.resolve("build.gradle"), 1)
                    .refuse("[MISSING_TARGET_SDK] Require one verified target Yarn v2 mapping artifact.")
                return@runStage execution.recordIn(PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds))
            }
            try {
                sdk.validateSdk()
            } catch (_: IllegalArgumentException) {
                execution.match("fabric.b1211.dependency-coord", root.resolve("build.gradle"), 1)
                    .refuse("[MISSING_TARGET_SDK] Unverified or ambiguous Fabric SDK identities.")
                return@runStage execution.recordIn(PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds))
            }

            val bf = info.buildGradlePath ?: root.resolve("build.gradle")
            if (info.mappingMode == Fabric1211To1201ProjectLayout.MappingMode.AMBIGUOUS) {
                execution.match("fabric.b1211.loom-plugin", bf, 1).refuse(
                    "[UNSUPPORTED_LOADER_API] Ambiguous mapping configuration: both Yarn and officialMojangMappings declared."
                )
                return@runStage execution.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
            }
            if (info.mappingMode == Fabric1211To1201ProjectLayout.MappingMode.OFFICIAL) {
                execution.match("fabric.b1211.loom-plugin", bf, 1).refuse(
                    "[UNSUPPORTED_LOADER_API] This Yarn 1.21.1 -> 1.20.1 backport does not accept officialMojangMappings inputs."
                )
                return@runStage execution.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
            }

            if (sdk.sdkPair != null && listOfNotNull(info.properties["yarn_mappings"], info.properties["yarnMappings"])
                    .any { it != sdk.sourceYarnVersion }
            ) {
                execution.match(YARN_RULE, bf, 1).refuse("[AMBIGUOUS_TARGET] Yarn property disagrees with source SDK.")
                return@runStage execution.recordIn(PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds))
            }
            val origBuildText = info.buildGradleText ?: ""
            val datagenBuild = Fabric1211To1201GradleDsl.backportDatagen(origBuildText, bf, changes, execution)
                ?: return@runStage execution.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))

            // 1. gradle-wrapper.properties -> Gradle 8.10.2 (pinned SHA-256)
            val wrapperProps = root.resolve("gradle/wrapper/gradle-wrapper.properties")
            if (wrapperProps.isRegularFile()) {
                val orig = sdk.readText(wrapperProps)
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
                    changes.add(Change(wrapperProps, 1, "Switch Gradle wrapper to $TARGET_GRADLE_VERSION (pinned SHA-256) for fabric-loom $TARGET_LOOM_VERSION", "gradle-wrapper.properties (1.21.1)", "gradle-$TARGET_GRADLE_VERSION-bin.zip", Confidence.HIGH, "fabric.b1211.gradle-wrapper"))
                    execution.match("fabric.b1211.gradle-wrapper", wrapperProps, 1).accept()
                    pending[wrapperProps] = updated
                }
            }

            // 2. gradle.properties -> minecraft_version=1.20.1, yarn_mappings=1.20.1+build.10, target loader/fabric_api/mod versions
            val dynamicDepModByProp = try {
                Fabric1211To1201GradleDsl.bindDependencyProperties(
                    root, info.buildGradlePath,
                    DEP_MOD_BY_COORD.associate { it.first to it.second.first },
                    DEP_MOD_BY_PROP, info.properties, sdk::readText,
                )
            } catch (_: IllegalArgumentException) {
                execution.match("fabric.b1211.gradle-properties", root.resolve("gradle.properties"), 1)
                    .refuse("[AMBIGUOUS_TARGET] Conflicting, missing or opaque dependency property consumers.")
                return@runStage execution.recordIn(PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds))
            }
            val propsFile = root.resolve("gradle.properties")
            if (propsFile.isRegularFile()) {
                val orig = sdk.readText(propsFile)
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
                        "minecraft_version", "minecraftVersion" -> "1.20.1"
                        "yarn_mappings", "yarnMappings" -> targetYarn
                        "loom_version", "loomVersion" -> TARGET_LOOM_VERSION
                        "java_version", "javaVersion", "target_java_version" -> if (oldVal == "21") TARGET_JAVA.toString() else null
                        else -> {
                            val modId = dynamicDepModByProp[key]
                            if (modId != null) {
                                sdk.targetModsById[modId]?.version ?: run {
                                    execution.match("fabric.b1211.gradle-properties", propsFile, idx + 1).refuse(
                                        "[MISSING_TARGET_SDK] Missing target 1.20.1 SDK JAR for property '$key' (mod id '$modId')."
                                    )
                                    null
                                }
                            } else null
                        }
                    }
                    if (newVal != null && newVal != oldVal) {
                        outLines.add("$indent$key$sep$newVal")
                        changes.add(Change(propsFile, idx + 1, "Update gradle.properties '$key' from 1.20.1 SDK lock", "$key=$oldVal", "$key=$newVal", Confidence.HIGH, "fabric.b1211.gradle-properties"))
                        execution.match("fabric.b1211.gradle-properties", propsFile, idx + 1).accept()
                        changed = true
                    } else {
                        outLines.add(line)
                    }
                }
                if (changed) pending[propsFile] = outLines.joinToString(nl)
            }

            // 3. build.gradle(.kts) -> shared GradleDslParser-backed literal yarn + Loom + Java 17 + Maven coords
            val buildFile = info.buildGradlePath
            if (buildFile != null && buildFile.isRegularFile()) {
                val withYarn = Fabric1211To1201GradleDsl.backportLiteralYarn(datagenBuild, buildFile, sdk, changes, execution)
                val updated = Fabric1211To1201GradleDsl.rewriteBuildGradle(
                    buildFile = buildFile,
                    origText = withYarn,
                    info = info,
                    sdk = sdk,
                    depModByCoord = DEP_MOD_BY_COORD,
                    changes = changes,
                    execution = execution,
                )
                if (updated != origBuildText) pending[buildFile] = updated
            }

            // 4. fabric.mod.json depends: fabricloader, minecraft, java
            val fmj = info.fabricModJson
            if (fmj != null && fmj.isRegularFile()) {
                val orig = sdk.readText(fmj)
                val obj = Json.parseToJsonElement(orig).jsonObject.toMutableMap()
                val deps = (obj["depends"] as? JsonObject)?.toMutableMap()
                if (deps != null) {
                    var fmjChanged = false
                    for ((id, sourceVersion, targetVersion) in listOf(
                        Triple("minecraft", "1.21.1", "1.20.1"),
                        Triple("java", "21", TARGET_JAVA.toString()),
                        Triple("fabricloader", "0.18.4", sdk.targetModsById.getValue("fabricloader").version),
                    )) {
                        val predicate = deps[id] ?: continue
                        val raw = (predicate as? JsonPrimitive)?.takeIf { it.isString }?.content
                        val match = raw?.let { Regex("""(>=|=|~)?(\d+(?:\.\d+)*)""").matchEntire(it) }
                        val operator = match?.groupValues?.get(1)
                        val version = match?.groupValues?.get(2)
                        val mapped = when {
                            raw == "*" -> raw
                            version == targetVersion -> raw
                            version == sourceVersion -> "$operator$targetVersion"
                            id == "fabricloader" && operator == ">=" && version != null &&
                                version.matches(Regex("""\d+\.\d+\.\d+""")) -> {
                                val requested = version.split('.').map { it.toIntOrNull() ?: Int.MAX_VALUE }
                                fun meets(pin: String): Boolean {
                                    val actual = pin.split('.').map { it.toInt() }
                                    val diff = actual.indices.firstOrNull { actual[it] != requested[it] }
                                    return diff == null || actual[diff] > requested[diff]
                                }
                                when {
                                    meets(targetVersion) -> raw
                                    meets(sourceVersion) && version in listOfNotNull(info.properties["loader_version"],
                                        info.properties["loaderVersion"]) -> ">=$targetVersion"
                                    else -> null
                                }
                            }
                            else -> null
                        }
                        if (mapped == null) {
                            execution.match("fabric.b1211.fabric-mod-json", fmj, 1)
                                .refuse("[NON_LOSSLESS_FEATURE] Cannot preserve the $id version predicate.")
                        } else if (mapped != raw) {
                            deps[id] = JsonPrimitive(mapped)
                            fmjChanged = true
                        }
                    }
                    if (fmjChanged) {
                        obj["depends"] = JsonObject(deps)
                        val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n"
                        changes.add(Change(fmj, 1, "Update fabric.mod.json depends (fabricloader, minecraft, java) for 1.20.1", "fabric.mod.json (1.21.1)", "fabric.mod.json (1.20.1)", Confidence.HIGH, "fabric.b1211.fabric-mod-json"))
                        execution.match("fabric.b1211.fabric-mod-json", fmj, 1).accept()
                        pending[fmj] = rendered
                    }
                }
            }

            // 5. *.mixins.json compatibilityLevel -> JAVA_17
            for (decl in info.mixinDeclarations) {
                val cfgPath = decl.configPath ?: continue
                if (!cfgPath.isRegularFile()) continue
                val obj = Json.parseToJsonElement(sdk.readText(cfgPath)).jsonObject.toMutableMap()
                val oldCompat = obj["compatibilityLevel"]?.jsonPrimitive?.content
                if (oldCompat == "JAVA_21") {
                    obj["compatibilityLevel"] = JsonPrimitive("JAVA_17")
                    val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n"
                    changes.add(Change(cfgPath, 1, "Update mixin config compatibilityLevel from JAVA_21 to JAVA_17", "JAVA_21", "JAVA_17", Confidence.HIGH, "fabric.b1211.mixin-compat-level"))
                    execution.match("fabric.b1211.mixin-compat-level", cfgPath, 1).accept()
                    pending[cfgPath] = rendered
                }
            }

            // 6. pack.mcmeta -> pack_format=15 (removes supported_formats/min_format/max_format; refuses overlays)
            for (resRoot in info.resourceRoots) {
                val metadata = resRoot.resolve("pack.mcmeta")
                if (!metadata.isRegularFile()) continue
                val document = try {
                    Json.parseToJsonElement(sdk.readText(metadata)).jsonObject
                } catch (_: Exception) {
                    execution.match("fabric.b1211.pack-mcmeta", metadata, 1).refuse("[NON_LOSSLESS_FEATURE] Invalid pack.mcmeta JSON: invalid input")
                    continue
                }
                if ("overlays" in document) {
                    execution.match("fabric.b1211.pack-mcmeta", metadata, 1).refuse("[NON_LOSSLESS_FEATURE] Pack overlays have no 1.20.1 equivalent")
                    continue
                }
                val pack = document["pack"] as? JsonObject
                if (pack == null) {
                    execution.match("fabric.b1211.pack-mcmeta", metadata, 1).refuse("[NON_LOSSLESS_FEATURE] Missing 'pack' object in pack.mcmeta")
                    continue
                }
                val basePack = pack.filterKeys { it !in setOf("pack_format", "supported_formats", "min_format", "max_format") }
                val migrated = JsonObject(document + ("pack" to JsonObject(basePack + ("pack_format" to JsonPrimitive(15)))))
                if (migrated != document) {
                    val rendered = prettyJson.encodeToString(JsonObject.serializer(), migrated) + "\n"
                    changes.add(Change(metadata, 1, "Backport pack.mcmeta pack_format to 15 for Minecraft 1.20.1", "pack.mcmeta (1.21.1)", "pack_format=15", Confidence.HIGH, "fabric.b1211.pack-mcmeta"))
                    execution.match("fabric.b1211.pack-mcmeta", metadata, 1).accept()
                    pending[metadata] = rendered
                }
            }

            val result = execution.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
            if (result.errorCount != 0) return@runStage result.copy(changes = emptyList(), acceptedMatches = emptyList())
            for ((path, text) in pending) sdk.stageWrite(path, text)
            result
        }
}
