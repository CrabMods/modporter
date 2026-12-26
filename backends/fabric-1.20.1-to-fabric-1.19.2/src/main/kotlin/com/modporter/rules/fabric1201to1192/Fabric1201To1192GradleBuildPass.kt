package com.modporter.rules.fabric1201to1192

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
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
import kotlin.io.path.readText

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
        "fabric.b1201.gradle-wrapper",
        "fabric.b1201.loom-plugin",
        "fabric.b1201.java-release",
        "fabric.b1201.gradle-properties",
        "fabric.b1201.dependency-coord",
        "fabric.b1201.fabric-mod-json",
        "fabric.b1201.mixin-compat-level",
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
        const val DEFAULT_YARN_VERSION = "1.19.2+build.28"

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
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric1201To1192ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.20.1" &&
            context.target.platform == "fabric@1.19.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir)
    override fun apply(projectDir: Path): PassResult = execute(projectDir)

    private fun execute(projectDir: Path): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric1201To1192ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val execution = RuleExecution()
        val pendingWrites = linkedMapOf<Path, String>()
        val targetYarn = sdk.targetYarnVersion ?: DEFAULT_YARN_VERSION

        if (info.mappingMode != Fabric1201To1192ProjectLayout.MappingMode.YARN) {
            val bf = info.buildGradlePath ?: root.resolve("build.gradle")
            execution.match("fabric.b1201.loom-plugin", bf, 1).refuse(
                "[UNSUPPORTED_LOADER_API] This Yarn 1.20.1 -> 1.19.2 backport does not accept officialMojangMappings inputs."
            )
            sdk.hasPriorRefusal = true
            sdk.clearStagedWrites()
            return execution.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        }

        // 1. gradle-wrapper.properties -> Gradle 8.10.2 (pinned SHA-256)
        val wrapperProps = root.resolve("gradle/wrapper/gradle-wrapper.properties")
        if (wrapperProps.isRegularFile()) {
            val orig = wrapperProps.readText()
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
        val combinedScriptText = buildString {
            if (origBuildText.isNotEmpty()) append(origBuildText).append('\n')
            info.settingsGradleText?.let { append(it).append('\n') }
        }
        val dynamicDepModByProp = linkedMapOf<String, String>()
        dynamicDepModByProp.putAll(DEP_MOD_BY_PROP)
        if (origBuildText.isNotEmpty()) {
            for ((oldPrefix, modPair) in DEP_MOD_BY_COORD) {
                val propRx = Regex("""['"]${Regex.escape(oldPrefix)}\$\{?(?:project\.)?([A-Za-z0-9_.-]+)\}?['"]""")
                for (pm in propRx.findAll(origBuildText)) {
                    dynamicDepModByProp.putIfAbsent(pm.groupValues[1], modPair.first)
                }
            }
            val fapiModRx = Regex("""fabricApi\.module\s*\([^,]+,\s*(?:project\.)?([A-Za-z0-9_.-]+)\s*\)""")
            for (fm in fapiModRx.findAll(origBuildText)) {
                dynamicDepModByProp.putIfAbsent(fm.groupValues[1], "fabric-api")
            }
        }
        val propsFile = root.resolve("gradle.properties")
        if (propsFile.isRegularFile()) {
            val orig = propsFile.readText()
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
                        if (modId != null && isPropertyReferenced(key, combinedScriptText)) {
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

        // 2b. settings.gradle(.kts) -> ensure Fabric Maven plugin repo & pin fabric-loom 1.8.13
        val settingsFile = info.settingsGradlePath
        if (settingsFile != null && settingsFile.isRegularFile()) {
            val origSettings = info.settingsGradleText ?: settingsFile.readText()
            val isSettingsKts = settingsFile.fileName.toString().endsWith(".kts")
            var updatedSettings = rewriteLoomPluginInScript(origSettings, isSettingsKts, settingsFile, changes, execution)
            if ("maven.fabricmc.net" !in updatedSettings && "fabric-loom" in origBuildText) {
                val repoLine = if (isSettingsKts) {
                    "        maven(url = \"https://maven.fabricmc.net/\") { name = \"Fabric\" }\n"
                } else {
                    "        maven { name = 'Fabric'; url = 'https://maven.fabricmc.net/' }\n"
                }
                val pmRepoRx = Regex("""(pluginManagement\s*\{[\s\S]*?repositories\s*\{)""")
                val pmMatch = pmRepoRx.find(updatedSettings)
                updatedSettings = if (pmMatch != null) {
                    updatedSettings.replaceRange(pmMatch.range, "${pmMatch.groupValues[1]}\n$repoLine")
                } else {
                    val pmBlock = if (isSettingsKts) {
                        "pluginManagement {\n    repositories {\n$repoLine        mavenCentral()\n        gradlePluginPortal()\n    }\n}\n\n"
                    } else {
                        "pluginManagement {\n    repositories {\n$repoLine        mavenCentral()\n        gradlePluginPortal()\n    }\n}\n\n"
                    }
                    pmBlock + updatedSettings
                }
                changes.add(Change(settingsFile, 1, "Add Fabric Maven repository to pluginManagement for fabric-loom $TARGET_LOOM_VERSION", "(missing maven.fabricmc.net)", "https://maven.fabricmc.net/", Confidence.HIGH, "fabric.b1201.loom-plugin"))
                execution.match("fabric.b1201.loom-plugin", settingsFile, 1).accept()
            }
            if (updatedSettings != origSettings) pendingWrites[settingsFile.toAbsolutePath().normalize()] = updatedSettings
        } else if (info.buildGradlePath != null && "fabric-loom" in origBuildText) {
            val generatedSettings = root.resolve(if (info.isKotlinDsl) "settings.gradle.kts" else "settings.gradle")
            val content = if (info.isKotlinDsl) {
                "pluginManagement {\n    repositories {\n        maven(url = \"https://maven.fabricmc.net/\") { name = \"Fabric\" }\n        mavenCentral()\n        gradlePluginPortal()\n    }\n}\n"
            } else {
                "pluginManagement {\n    repositories {\n        maven { name = 'Fabric'; url = 'https://maven.fabricmc.net/' }\n        mavenCentral()\n        gradlePluginPortal()\n    }\n}\n"
            }
            changes.add(Change(generatedSettings, 1, "Create ${generatedSettings.fileName} with Fabric Maven pluginManagement repository for fabric-loom $TARGET_LOOM_VERSION", "(missing)", "https://maven.fabricmc.net/", Confidence.HIGH, "fabric.b1201.loom-plugin"))
            execution.match("fabric.b1201.loom-plugin", generatedSettings, 1).accept()
            pendingWrites[generatedSettings.toAbsolutePath().normalize()] = content
        }

        // 3. build.gradle(.kts) -> fabric-loom 1.8.13, Java 17, target Maven coordinates
        val buildFile = info.buildGradlePath
        if (buildFile != null && buildFile.isRegularFile()) {
            val orig = origBuildText
            var updated = orig

            val loomGroovyRx = Regex("""id\s+(['"])(?:net\.fabricmc\.fabric-loom(?:-remap)?|fabric-loom)\1\s+version\s+(['"])[^'"]+\2""")
            val loomKtsRx = Regex("""id\s*\(\s*"(?:net\.fabricmc\.fabric-loom(?:-remap)?|fabric-loom)"\s*\)\s+version\s+"[^"]+"""")
            if (info.isKotlinDsl && loomKtsRx.containsMatchIn(updated)) {
                val before = loomKtsRx.find(updated)!!.value
                val rep = """id("$TARGET_LOOM_PLUGIN") version "$TARGET_LOOM_VERSION""""
                if (before != rep) {
                    updated = loomKtsRx.replace(updated, rep)
                    changes.add(Change(buildFile, 1, "Pin Fabric Loom $TARGET_LOOM_VERSION for Fabric 1.19.2", before, rep, Confidence.HIGH, "fabric.b1201.loom-plugin"))
                    execution.match("fabric.b1201.loom-plugin", buildFile, 1).accept()
                }
            } else if (loomGroovyRx.containsMatchIn(updated)) {
                val before = loomGroovyRx.find(updated)!!.value
                val rep = "id '$TARGET_LOOM_PLUGIN' version '$TARGET_LOOM_VERSION'"
                if (before != rep) {
                    updated = loomGroovyRx.replace(updated, rep)
                    changes.add(Change(buildFile, 1, "Pin Fabric Loom $TARGET_LOOM_VERSION for Fabric 1.19.2", before, rep, Confidence.HIGH, "fabric.b1201.loom-plugin"))
                    execution.match("fabric.b1201.loom-plugin", buildFile, 1).accept()
                }
            }

            // Hardcoded Minecraft / Yarn coordinates when not property-driven
            val hardMcRx = Regex("""(['"])com\.mojang:minecraft:1\.20(?:\.[0-9]+)?\1""")
            if (hardMcRx.containsMatchIn(updated)) {
                val before = hardMcRx.find(updated)!!.value
                updated = hardMcRx.replace(updated) { m -> "${m.groupValues[1]}com.mojang:minecraft:1.19.2${m.groupValues[1]}" }
                changes.add(Change(buildFile, 1, "Update hardcoded Minecraft dependency to 1.19.2", before, "com.mojang:minecraft:1.19.2", Confidence.HIGH, "fabric.b1201.dependency-coord"))
                execution.match("fabric.b1201.dependency-coord", buildFile, 1).accept()
            }
            val hardYarnRx = Regex("""(['"])net\.fabricmc:yarn:1\.20[^'"]+:v2\1""")
            if (hardYarnRx.containsMatchIn(updated)) {
                val before = hardYarnRx.find(updated)!!.value
                updated = hardYarnRx.replace(updated) { m -> "${m.groupValues[1]}net.fabricmc:yarn:$targetYarn:v2${m.groupValues[1]}" }
                changes.add(Change(buildFile, 1, "Update hardcoded Yarn dependency to $targetYarn", before, "net.fabricmc:yarn:$targetYarn:v2", Confidence.HIGH, "fabric.b1201.dependency-coord"))
                execution.match("fabric.b1201.dependency-coord", buildFile, 1).accept()
            }

            for ((rx, rep) in listOf(
                Regex("""JavaVersion\.VERSION_21""") to "JavaVersion.VERSION_$TARGET_JAVA",
                Regex("""JavaLanguageVersion\.of\(\s*21\s*\)""") to "JavaLanguageVersion.of($TARGET_JAVA)",
                Regex("""options\.release\s*=\s*21\b""") to "options.release = $TARGET_JAVA",
                Regex("""options\.release\.set\(\s*21\s*\)""") to "options.release.set($TARGET_JAVA)",
                Regex("""\btargetJavaVersion\s*=\s*21\b""") to "targetJavaVersion = $TARGET_JAVA",
            )) {
                if (rx.containsMatchIn(updated)) {
                    val before = rx.find(updated)!!.value
                    updated = rx.replace(updated, rep)
                    changes.add(Change(buildFile, 1, "Set Java release to $TARGET_JAVA for Fabric 1.19.2", before.trim(), rep.trim(), Confidence.HIGH, "fabric.b1201.java-release"))
                    execution.match("fabric.b1201.java-release", buildFile, 1).accept()
                }
            }

            // Hardcoded Maven coordinates -> strictly fail closed if missing from 1.19.2 SDK lock
            for ((oldPrefix, modPair) in DEP_MOD_BY_COORD) {
                val (modId, newGroupArt) = modPair
                val coordRx = Regex("""(['"])${Regex.escape(oldPrefix)}([^'"]+)\1""")
                for (m in coordRx.findAll(updated).toList()) {
                    val oldVer = m.groupValues[2]
                    if (oldVer.startsWith("\${") || oldVer.startsWith("\$")) {
                        if (newGroupArt != oldPrefix.removeSuffix(":")) {
                            val rep = "${m.groupValues[1]}$newGroupArt:$oldVer${m.groupValues[1]}"
                            updated = updated.replace(m.value, rep)
                            changes.add(Change(buildFile, 1, "Retarget Maven coordinate for $modId to 1.19.2", m.value, rep, Confidence.HIGH, "fabric.b1201.dependency-coord"))
                            execution.match("fabric.b1201.dependency-coord", buildFile, 1).accept()
                        }
                        continue
                    }
                    val tgt = sdk.targetModsById[modId]
                    if (tgt == null) {
                        if (sdk.enforceSdkDependencies) {
                            execution.match("fabric.b1201.dependency-coord", buildFile, 1).refuse(
                                "[MISSING_TARGET_SDK] Missing target 1.19.2 SDK JAR for hardcoded dependency '${m.value}' (mod id '$modId')."
                            )
                        }
                        continue
                    }
                    val rep = "${m.groupValues[1]}$newGroupArt:${tgt.version}${m.groupValues[1]}"
                    if (rep != m.value) {
                        updated = updated.replace(m.value, rep)
                        changes.add(Change(buildFile, 1, "Update dependency coordinate for $modId from 1.19.2 SDK lock", m.value, rep, Confidence.HIGH, "fabric.b1201.dependency-coord"))
                        execution.match("fabric.b1201.dependency-coord", buildFile, 1).accept()
                    }
                }
            }

            // Fail closed on opaque 1.20.1 maven.modrinth:* and unmapped external modImplementation/modApi/include coordinates
            if (sdk.enforceSdkDependencies) {
                val modrinthDepRx = Regex("""(?m)^[ \t]*(?:modImplementation|modApi|modCompileOnly|modRuntimeOnly|implementation|api|compileOnly|runtimeOnly|include)\b[^\r\n]*?['"](maven\.modrinth:[^'"]+)['"]""")
                for (m in modrinthDepRx.findAll(updated)) {
                    execution.match("fabric.b1201.dependency-coord", buildFile, 1).refuse(
                        "[MISSING_TARGET_SDK] Opaque Modrinth Maven coordinate '${m.groupValues[1]}' pins a 1.20.1 artifact with no verified 1.19.2 coordinate in the SDK lock."
                    )
                }
                val extDepLineRx = Regex("""(?m)^[ \t]*(?!//)(?!\*)(?:modImplementation|modApi|modCompileOnly|modRuntimeOnly|include)\b[^\r\n]*$""")
                val coordLitRx = Regex("""['"]([^'"\s:]+):([^'"\s:]+):([^'"\s]+)['"]""")
                val knownCoordPrefixes = DEP_MOD_BY_COORD.map { it.first } + DEP_MOD_BY_COORD.map { it.second.second + ":" }
                for (lineMatch in extDepLineRx.findAll(updated)) {
                    val lineText = lineMatch.value
                    val lineNum = updated.substring(0, lineMatch.range.first).count { it == '\n' } + 1
                    for (cm in coordLitRx.findAll(lineText)) {
                        val grp = cm.groupValues[1]
                        val art = cm.groupValues[2]
                        val coord = "$grp:$art:${cm.groupValues[3]}"
                        if (grp == "maven.modrinth") continue // already refused above
                        if (knownCoordPrefixes.any { coord.startsWith(it) }) continue // already handled/refused above
                        if (grp == "net.fabricmc" && art == "fabric-loader") continue
                        if (grp == "net.fabricmc.fabric-api") {
                            if ("fabric-api" !in sdk.targetModsById) {
                                execution.match("fabric.b1201.dependency-coord", buildFile, lineNum).refuse(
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
                            execution.match("fabric.b1201.dependency-coord", buildFile, lineNum).refuse(
                                "[MISSING_TARGET_SDK] External Fabric dependency '$coord' is not backed by any target 1.19.2 SDK JAR in the SDK lock."
                            )
                        }
                    }
                }
            }

            if (updated != orig) pendingWrites[buildFile.toAbsolutePath().normalize()] = updated
        }

        // 4. fabric.mod.json depends: fabricloader, minecraft, java
        val fmj = info.fabricModJson
        if (fmj != null && fmj.isRegularFile()) {
            val orig = fmj.readText()
            val obj = Json.parseToJsonElement(orig).jsonObject.toMutableMap()
            val deps = (obj["depends"] as? JsonObject)?.toMutableMap()
            if (deps != null) {
                var fmjChanged = false
                if (deps.containsKey("fabricloader")) {
                    val targetLoader = sdk.targetModsById["fabricloader"]?.version ?: "0.16.10"
                    val newRange = ">=$targetLoader"
                    if (deps["fabricloader"]?.jsonPrimitive?.content != newRange) {
                        deps["fabricloader"] = JsonPrimitive(newRange)
                        fmjChanged = true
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
            val obj = Json.parseToJsonElement(cfgPath.readText()).jsonObject.toMutableMap()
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
            val metadata = resRoot.resolve("pack.mcmeta")
            if (!metadata.isRegularFile()) continue
            val document = try {
                Json.parseToJsonElement(metadata.readText()).jsonObject
            } catch (ex: Exception) {
                execution.match("fabric.b1201.pack-mcmeta", metadata, 1).refuse("[NON_LOSSLESS_FEATURE] Invalid pack.mcmeta JSON: ${ex.message}")
                continue
            }
            if ("overlays" in document) {
                execution.match("fabric.b1201.pack-mcmeta", metadata, 1).refuse("[NON_LOSSLESS_FEATURE] Pack overlays are unsupported on Minecraft 1.19.2: $metadata")
                continue
            }
            val pack = document["pack"] as? JsonObject
            if (pack == null) {
                execution.match("fabric.b1201.pack-mcmeta", metadata, 1).refuse("[NON_LOSSLESS_FEATURE] Missing 'pack' object in pack.mcmeta: $metadata")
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
            val dataDir = resRoot.resolve("data")
            if (!Files.isDirectory(dataDir)) continue
            val jsonFiles = Files.walk(dataDir).use { s ->
                s.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".json") }.sorted().toList()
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
                    val obj = runCatching { Json.parseToJsonElement(jf.readText()).jsonObject }.getOrNull()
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
                s.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".mcfunction") }.sorted().toList()
            }
            for (fnFile in mcFunctions) {
                val relParts = dataDir.relativize(fnFile).map { it.toString() }
                if (relParts.size < 3 || relParts[1] != "functions") continue
                val before = fnFile.readText()
                val after = WEATHER_DURATION_RX.replace(before) { m ->
                    val secs = m.groupValues[2].toIntOrNull()
                    if (secs != null && secs in 1..1_000_000) "${m.groupValues[1]} $secs" else m.value
                }
                if (after != before) {
                    changes.add(Change(fnFile, 1, "Backport 1.20.1 weather command seconds suffix to 1.19.2 integer duration", before.trim(), after.trim(), Confidence.HIGH, "fabric.b1201.datapack-weather-duration"))
                    execution.match("fabric.b1201.datapack-weather-duration", fnFile, 1).accept()
                    pendingWrites[fnFile.toAbsolutePath().normalize()] = after
                }
            }
        }

        val passResult = execution.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        if (passResult.refusals.isNotEmpty() || passResult.errorCount > 0) {
            sdk.hasPriorRefusal = true
            sdk.clearStagedWrites()
        } else if (!sdk.hasPriorRefusal) {
            for ((path, content) in pendingWrites) sdk.stageWrite(path, content)
        }
        return passResult
    }

    private fun isPropertyReferenced(key: String, scriptText: String): Boolean {
        if (scriptText.isBlank()) return true
        return Regex("""\b${Regex.escape(key)}\b""").containsMatchIn(scriptText)
    }

    private fun rewriteLoomPluginInScript(
        input: String,
        isKts: Boolean,
        file: Path,
        changes: MutableList<Change>,
        execution: RuleExecution,
    ): String {
        val loomRx = Regex("""id[ \t]*(?:\([ \t]*)?(['"])(?:net\.fabricmc\.fabric-loom(?:-remap)?|fabric-loom)\1(?:[ \t]*\))?[ \t]+version[ \t]*(?:\([ \t]*)?(['"])[^'"\r\n]+\2(?:[ \t]*\))?""")
        val m = loomRx.find(input) ?: return input
        val rep = if (isKts) {
            """id("$TARGET_LOOM_PLUGIN") version "$TARGET_LOOM_VERSION""""
        } else {
            "id '$TARGET_LOOM_PLUGIN' version '$TARGET_LOOM_VERSION'"
        }
        val replaced = loomRx.replace(input, rep)
        if (replaced != input) {
            changes.add(Change(file, 1, "Pin Fabric Loom $TARGET_LOOM_VERSION for Fabric 1.19.2", m.value, rep, Confidence.HIGH, "fabric.b1201.loom-plugin"))
            execution.match("fabric.b1201.loom-plugin", file, 1).accept()
        }
        return replaced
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
        val parsed = runCatching { Json.parseToJsonElement(jsonFile.readText()) }.getOrNull() ?: return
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
