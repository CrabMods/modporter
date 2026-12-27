package com.modporter.rules.fabric1211to2612

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Migrates Fabric 1.21.1 Gradle/Loom/resources to unobfuscated Fabric 26.1.2
 * (Gradle 9.5.0, Loom 1.17.21, Java 25, Loader >=0.19.0 / 0.19.5).
 */
internal class Fabric2612GradleAndResourcePass(
    private val sdk: Fabric2612SdkContext,
) : Pass {
    override val name = "Fabric 1.21.1 -> 26.1.2 Gradle & Resources"
    override val order = 30
    override val migratesBuildRoot = true

    override val registeredRuleIds = setOf(
        "fabric.h2.gradle-wrapper",
        "fabric.h2.loom-plugin",
        "fabric.h2.java-release",
        "fabric.h2.archives-base-name",
        "fabric.h2.unobf-configs",
        "fabric.h2.gradle-properties",
        "fabric.h2.version-catalog",
        "fabric.h2.dependency-coord",
        "fabric.h2.fabric-mod-json",
        "fabric.h2.mixin-compat-level",
        "fabric.h2.optional-mixin-guard",
        "fabric.h2.access-widener",
        "fabric.h2.pack-mcmeta",
        "fabric.h2.client-item-models",
        "fabric.h2.recipe-json",
        "fabric.h2.tag-json",
        "fabric.h2.emit-generated-java",
    )

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private val prettyJson = Json { prettyPrint = true; prettyPrintIndent = "  " }

    companion object {
        const val TARGET_GRADLE_VERSION = "9.5.0"
        const val TARGET_GRADLE_SHA256 = "553c78f50dafcd54d65b9a444649057857469edf836431389695608536d6b746"
        const val TARGET_LOOM_PLUGIN = "net.fabricmc.fabric-loom"
        const val TARGET_LOOM_VERSION = "1.17.21"
        const val TARGET_JAVA = 25

        private val DEP_MOD_BY_PROP = mapOf(
            "fabric_version" to "fabric-api",
            "fabric_api_version" to "fabric-api",
            "loader_version" to "fabricloader",
            "fabric_loader_version" to "fabricloader",
            "modmenu_version" to "modmenu",
            "mod_menu_version" to "modmenu",
            "cloth_version" to "cloth-config",
            "cloth_config_version" to "cloth-config",
            "jei_version" to "jei",
            "rei_version" to "roughlyenoughitems",
        )

        private val DEP_MOD_BY_COORD = listOf(
            "me.shedaniel:RoughlyEnoughItems-fabric:" to ("roughlyenoughitems" to "me.shedaniel:RoughlyEnoughItems-fabric"),
            "mezz.jei:jei-1.21.1-fabric:" to ("jei" to "mezz.jei:jei-26.1.2-fabric"),
            "mezz.jei:jei-1.21-fabric:" to ("jei" to "mezz.jei:jei-26.1.2-fabric"),
            "mezz.jei:jei-1.21.1-common-api:" to ("jei" to "mezz.jei:jei-26.1.2-common-api"),
            "mezz.jei:jei-1.21-common-api:" to ("jei" to "mezz.jei:jei-26.1.2-common-api"),
            "mezz.jei:jei-1.21.1-fabric-api:" to ("jei" to "mezz.jei:jei-26.1.2-fabric-api"),
            "mezz.jei:jei-1.21-fabric-api:" to ("jei" to "mezz.jei:jei-26.1.2-fabric-api"),
            "com.terraformersmc:modmenu:" to ("modmenu" to "com.terraformersmc:modmenu"),
            "me.shedaniel.cloth:cloth-config-fabric:" to ("cloth-config" to "me.shedaniel.cloth:cloth-config-fabric"),
            "net.fabricmc.fabric-api:fabric-api:" to ("fabric-api" to "net.fabricmc.fabric-api:fabric-api"),
            "net.fabricmc:fabric-loader:" to ("fabricloader" to "net.fabricmc:fabric-loader"),
        )
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric2612ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.21.1" &&
            context.target.platform == "fabric@26.1.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric2612ProjectLayout.inspect(sdk.sourceModule(root), sdk)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val accepted = mutableListOf<String>()
        val localWrites = linkedMapOf<Path, String>()
        val localExecs = linkedSetOf<Path>()
        fun stage(path: Path, text: String) {
            localWrites[path.toAbsolutePath().normalize()] = text
        }
        fun readStaged(path: Path): String {
            val n = path.toAbsolutePath().normalize()
            return localWrites[n] ?: sdk.readText(root, n)
        }
        fun existsStaged(path: Path): Boolean {
            val n = path.toAbsolutePath().normalize()
            return n in localWrites || sdk.fileExists(root, n)
        }

        // 1. Emit generated Java accessors (e.g., FoodData exhaustion accessor) without overwriting differing user files
        val generatedRelLower = linkedSetOf<String>()
        for (gen in sdk.generatedJava(root)) {
            val javaBaseRoot = if (gen.clientOnly) info.clientJavaRoot else info.primaryJavaRoot
            val target = javaBaseRoot.resolve(gen.relPath)
            val collides = (Files.exists(target) || existsStaged(target)) &&
                ((!target.isRegularFile() && !existsStaged(target)) || readStaged(target) != gen.source)
            if (collides) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h2.emit-generated-java",
                        target,
                        1,
                        "Generated file '${gen.relPath}' collides with existing user file; refusing to overwrite."
                    )
                )
                continue
            }
            generatedRelLower.add(gen.relPath.replace('\\', '/').lowercase())
            changes.add(Change(target, 1, gen.description, "(generated)", gen.relPath, Confidence.HIGH, "fabric.h2.emit-generated-java"))
            accepted.add(gen.ruleId)
            stage(target, gen.source)
        }

        // 2. gradle-wrapper.properties -> Gradle 9.5.0 with pinned SHA-256
        val wrapperProps = root.resolve("gradle/wrapper/gradle-wrapper.properties")
        if (existsStaged(wrapperProps)) {
            val orig = readStaged(wrapperProps)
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
                changes.add(Change(wrapperProps, 1, "Upgrade Gradle wrapper to $TARGET_GRADLE_VERSION (pinned SHA-256) for Loom $TARGET_LOOM_VERSION", "gradle-wrapper.properties (1.21.1)", "gradle-$TARGET_GRADLE_VERSION-bin.zip", Confidence.HIGH, "fabric.h2.gradle-wrapper"))
                accepted.add("fabric.h2.gradle-wrapper")
                stage(wrapperProps, updated)
            }
        }
        val gradlewFile = root.resolve("gradlew")
        if (gradlewFile.isRegularFile()) {
            localExecs.add(gradlewFile)
        }

        // 3. gradle.properties (remove yarn_mappings, update versions from target SDK lock + dynamic build.gradle[.kts] property map)
        val buildFile = root.resolve("build.gradle").takeIf { it.isRegularFile() }
            ?: root.resolve("build.gradle.kts")
        val isKtsBuild = buildFile.fileName.toString().endsWith(".kts")
        val origBuildText = if (buildFile.isRegularFile()) readStaged(buildFile) else ""
        // Strip single-line // comments and block /* */ comments when checking whether a gradle.properties key is actually referenced
        val activeBuildText = origBuildText
            .replace(Regex("""/\*.*?\*/""", setOf(RegexOption.DOT_MATCHES_ALL)), "")
            .replace(Regex("""(?m)^\s*//.*$"""), "")
        val dynamicDepModByProp = linkedMapOf<String, String>()
        dynamicDepModByProp.putAll(DEP_MOD_BY_PROP)
        if (activeBuildText.isNotEmpty()) {
            for ((oldPrefix, modPair) in DEP_MOD_BY_COORD) {
                val modId = modPair.first
                val propRx = Regex("""['"]${Regex.escape(oldPrefix)}\$\{(?:project\.)?([A-Za-z0-9_.-]+)\}['"]""")
                for (pm in propRx.findAll(activeBuildText)) {
                    dynamicDepModByProp.putIfAbsent(pm.groupValues[1], modId)
                }
            }
        }
        val propsFile = root.resolve("gradle.properties")
        if (propsFile.isRegularFile()) {
            val orig = readStaged(propsFile)
            val nl = if (orig.contains("\r\n")) "\r\n" else "\n"
            val outLines = mutableListOf<String>()
            var changed = false
            val fabricApiModuleRenames = listOf(
                "fabric-key-binding-api-v1" to "fabric-key-mapping-api-v1",
                "fabric-item-group-api-v1" to "fabric-creativetab-api-v1",
                "fabric-resource-loader-v0" to "fabric-resource-loader-v1",
            )
            for ((idx, rawLine) in orig.split(Regex("""\r?\n""")).withIndex()) {
                var line = rawLine
                if (!line.trimStart().startsWith("#")) {
                    for ((oldMod, newMod) in fabricApiModuleRenames) {
                        if (line.contains(oldMod)) {
                            line = line.replace(oldMod, newMod)
                            changes.add(Change(propsFile, idx + 1, "Rename Fabric API 26.1.2 module '$oldMod' -> '$newMod'", oldMod, newMod, Confidence.HIGH, "fabric.h2.gradle-properties"))
                            accepted.add("fabric.h2.gradle-properties")
                            changed = true
                        }
                    }
                }
                val m = Regex("""^(\s*)([A-Za-z0-9_.-]+)(\s*=\s*)(.+?)\s*$""").matchEntire(line)
                if (m == null) {
                    outLines.add(line)
                    continue
                }
                val indent = m.groupValues[1]
                val key = m.groupValues[2]
                val sep = m.groupValues[3]
                val oldVal = m.groupValues[4]
                if (key == "yarn_mappings") {
                    changes.add(Change(propsFile, idx + 1, "Remove obsolete yarn_mappings property for unobfuscated 26.1.2", line, "(removed)", Confidence.HIGH, "fabric.h2.gradle-properties"))
                    accepted.add("fabric.h2.gradle-properties")
                    changed = true
                    continue
                }
                if (key == "org.gradle.java.home") {
                    val trimmed = oldVal.trim()
                    val isMachineLocalAbs = Regex("""^(?:[A-Za-z]:[/\\]|/)""").containsMatchIn(trimmed)
                    val mentionsJava25 = Regex("""(?i)(?:jdk|java)[-_./\s]?25\b|\b25(?:\.\d+)+""").containsMatchIn(trimmed)
                    if (isMachineLocalAbs && !mentionsJava25) {
                        changes.add(Change(propsFile, idx + 1, "Remove machine-local non-Java-25 org.gradle.java.home property so Java 25 build environment is respected", line, "(removed)", Confidence.HIGH, "fabric.h2.java-release"))
                        accepted.add("fabric.h2.java-release")
                        changed = true
                        continue
                    }
                }
                val newVal: String? = when (key) {
                    "minecraft_version" -> "26.1.2"
                    "loom_version", "fabric_loom_version" -> TARGET_LOOM_VERSION
                    "java_version", "java_toolchain_version" -> if (oldVal in setOf("8", "16", "17", "21")) TARGET_JAVA.toString() else null
                    "game_version_range", "minecraft_version_range", "minecraft_dependency" ->
                        if (Regex("""^(?:~|\^|>=|=)?1\.21(?:\.1|\.x)?(?:\s*<=?\s*1\.21(?:\.\d+)?)?$""").matches(oldVal.trim())) ">=26.1.2" else null
                    "fabric_loader_version" -> sdk.targetModsById["fabricloader"]?.version
                    "fabric_api_version" -> sdk.targetModsById["fabric-api"]?.version
                    else -> {
                        val modId = dynamicDepModByProp[key]
                        if (modId != null) {
                            sdk.targetModsById[modId]?.version ?: run {
                                val isReferenced = Regex("""\$\{(?:project\.)?${Regex.escape(key)}\}""").containsMatchIn(activeBuildText) ||
                                    Regex("""\bproject\.${Regex.escape(key)}\b""").containsMatchIn(activeBuildText) ||
                                    Regex("""property\(\s*"${Regex.escape(key)}"\s*\)""").containsMatchIn(activeBuildText) ||
                                    Regex("""project\[\s*['"]${Regex.escape(key)}['"]\s*\]""").containsMatchIn(activeBuildText)
                                if (sdk.sdkPair != null && isReferenced) {
                                    refusals.add(RuleRefusal("fabric.h2.gradle-properties", propsFile, idx + 1, "Missing target 26.1.2 SDK JAR for property '$key' (mod id '$modId')."))
                                }
                                null
                            }
                        } else null
                    }
                }
                if (newVal != null && newVal != oldVal) {
                    outLines.add("$indent$key$sep$newVal")
                    changes.add(Change(propsFile, idx + 1, "Update gradle.properties '$key' from 26.1.2 SDK lock", "$key=$oldVal", "$key=$newVal", Confidence.HIGH, "fabric.h2.gradle-properties"))
                    accepted.add("fabric.h2.gradle-properties")
                    changed = true
                } else {
                    outLines.add(line)
                }
            }
            if (changed) stage(propsFile, outLines.joinToString(nl))
        }

        // 3b. settings.gradle[.kts] pluginManagement loom plugin ID/version
        val settingsFile = listOf(root.resolve("settings.gradle.kts"), root.resolve("settings.gradle")).firstOrNull { it.isRegularFile() }
        if (settingsFile != null) {
            val origSettings = readStaged(settingsFile)
            var updatedSettings = origSettings
            val settingsLoomWithVer = Regex("""(?m)id\s*\(?\s*(['"])(?:net\.fabricmc\.fabric-loom-remap|fabric-loom)\1\s*\)?(?:\s+version\s+(?:(['"])[^'"]+\2|[A-Za-z_][A-Za-z0-9_]*(?=\s*(?://.*)?$))|\.version\(\s*(['"])[^'"]+\3\s*\))""")
            val settingsLoomIdOnly = Regex("""(id\s*\(?\s*['"])(?:net\.fabricmc\.fabric-loom-remap|fabric-loom)(['"]\s*\)?)""")
            if (settingsLoomWithVer.containsMatchIn(updatedSettings)) {
                val before = settingsLoomWithVer.find(updatedSettings)!!.value
                val rep = if (settingsFile.fileName.toString().endsWith(".kts")) {
                    """id("$TARGET_LOOM_PLUGIN") version "$TARGET_LOOM_VERSION""""
                } else {
                    "id '$TARGET_LOOM_PLUGIN' version '$TARGET_LOOM_VERSION'"
                }
                updatedSettings = settingsLoomWithVer.replace(updatedSettings, rep)
                changes.add(Change(settingsFile, 1, "Switch settings pluginManagement to unobfuscated $TARGET_LOOM_PLUGIN $TARGET_LOOM_VERSION", before, rep, Confidence.HIGH, "fabric.h2.loom-plugin"))
                accepted.add("fabric.h2.loom-plugin")
            } else if (settingsLoomIdOnly.containsMatchIn(updatedSettings)) {
                val before = settingsLoomIdOnly.find(updatedSettings)!!.value
                updatedSettings = settingsLoomIdOnly.replace(updatedSettings) { m -> "${m.groupValues[1]}$TARGET_LOOM_PLUGIN${m.groupValues[2]}" }
                changes.add(Change(settingsFile, 1, "Switch settings pluginManagement Loom plugin ID to $TARGET_LOOM_PLUGIN", before, TARGET_LOOM_PLUGIN, Confidence.HIGH, "fabric.h2.loom-plugin"))
                accepted.add("fabric.h2.loom-plugin")
            }
            val jcenterLineRx = Regex("""(?m)^([ \t]*)jcenter\s*\(\s*\)\s*\r?\n?""")
            val jcenterInlineRx = Regex("""\bjcenter\s*\(\s*\)""")
            if (jcenterInlineRx.containsMatchIn(updatedSettings)) {
                val hasMc = updatedSettings.contains("mavenCentral()")
                updatedSettings = if (jcenterLineRx.containsMatchIn(updatedSettings)) {
                    jcenterLineRx.replace(updatedSettings) { m -> if (hasMc) "" else "${m.groupValues[1]}mavenCentral()\n" }
                } else {
                    jcenterInlineRx.replace(updatedSettings) { if (hasMc) "" else "mavenCentral()" }
                }
                changes.add(Change(settingsFile, 1, "Remove Gradle 9 removed jcenter() repository in ${settingsFile.fileName}", "jcenter()", if (hasMc) "(removed)" else "mavenCentral()", Confidence.HIGH, "fabric.h2.unobf-configs"))
                accepted.add("fabric.h2.unobf-configs")
            }
            if (updatedSettings != origSettings) stage(settingsFile, updatedSettings)
        }

        // 3c. Gradle version catalog TOML migration (libs.versions.toml / gradle/libs.versions.toml)
        for (tomlFile in Fabric2612ProjectLayout.findVersionCatalogFiles(root, sdk)) {
            val origToml = readStaged(tomlFile)
            val nl = if (origToml.contains("\r\n")) "\r\n" else "\n"
            val rawLines = origToml.split(Regex("""\r?\n"""))
            val versionUpdates = linkedMapOf<String, String>()
            val pass1Lines = rawLines.toMutableList()
            var section = ""
            val verRefRx = Regex("""version\.ref\s*=\s*(['"])([^'"]+)\1""")
            val inlineVerRx = Regex("""(\bversion\s*=\s*)(['"])([^'"]+)\2""")
            for (i in pass1Lines.indices) {
                val trimmed = pass1Lines[i].trim()
                if (trimmed.startsWith("#") || trimmed.isEmpty()) continue
                if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                    section = trimmed.removePrefix("[").removeSuffix("]").trim().lowercase()
                    continue
                }
                if (section == "plugins") {
                    val loomPlugRx = Regex("""(\bid\s*=\s*)(['"])(?:fabric-loom|net\.fabricmc\.fabric-loom-remap)\2""")
                    if (loomPlugRx.containsMatchIn(pass1Lines[i])) {
                        var line = loomPlugRx.replace(pass1Lines[i]) { m -> "${m.groupValues[1]}${m.groupValues[2]}$TARGET_LOOM_PLUGIN${m.groupValues[2]}" }
                        val ref = verRefRx.find(line)?.groupValues?.get(2)
                        if (ref != null) {
                            versionUpdates[ref] = TARGET_LOOM_VERSION
                        } else if (inlineVerRx.containsMatchIn(line)) {
                            line = inlineVerRx.replace(line) { m -> "${m.groupValues[1]}${m.groupValues[2]}$TARGET_LOOM_VERSION${m.groupValues[2]}" }
                        }
                        pass1Lines[i] = line
                    }
                } else if (section == "libraries") {
                    val isMc = (Regex("""\bgroup\s*=\s*['"](?:com\.)?mojang['"]""").containsMatchIn(trimmed) &&
                        Regex("""\bname\s*=\s*['"]minecraft['"]""").containsMatchIn(trimmed)) ||
                        Regex("""\bmodule\s*=\s*['"](?:com\.)?mojang:minecraft['"]""").containsMatchIn(trimmed)
                    val isFl = (Regex("""\bgroup\s*=\s*['"]net\.fabricmc['"]""").containsMatchIn(trimmed) &&
                        Regex("""\bname\s*=\s*['"]fabric-loader['"]""").containsMatchIn(trimmed)) ||
                        Regex("""\bmodule\s*=\s*['"]net\.fabricmc:fabric-loader['"]""").containsMatchIn(trimmed)
                    val isFapi = (Regex("""\bgroup\s*=\s*['"]net\.fabricmc\.fabric-api['"]""").containsMatchIn(trimmed) &&
                        Regex("""\bname\s*=\s*['"]fabric-api['"]""").containsMatchIn(trimmed)) ||
                        Regex("""\bmodule\s*=\s*['"]net\.fabricmc\.fabric-api:fabric-api['"]""").containsMatchIn(trimmed)
                    var line = pass1Lines[i]
                    val targetVer = when {
                        isMc -> {
                            line = line.replace(Regex("""(\bgroup\s*=\s*['"])mojang(['"])"""), "$1com.mojang$2")
                            line = line.replace(Regex("""(\bmodule\s*=\s*['"])mojang:minecraft(['"])"""), "$1com.mojang:minecraft$2")
                            "26.1.2"
                        }
                        isFl -> sdk.targetModsById["fabricloader"]?.version ?: "0.19.5"
                        isFapi -> sdk.targetModsById["fabric-api"]?.version
                        else -> null
                    }
                    if (targetVer != null) {
                        val ref = verRefRx.find(line)?.groupValues?.get(2)
                        if (ref != null) {
                            versionUpdates[ref] = targetVer
                        } else if (inlineVerRx.containsMatchIn(line)) {
                            line = inlineVerRx.replace(line) { m -> "${m.groupValues[1]}${m.groupValues[2]}$targetVer${m.groupValues[2]}" }
                        }
                        pass1Lines[i] = line
                    }
                }
            }
            section = ""
            for (i in pass1Lines.indices) {
                val trimmed = pass1Lines[i].trim()
                if (trimmed.startsWith("#") || trimmed.isEmpty()) continue
                if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                    section = trimmed.removePrefix("[").removeSuffix("]").trim().lowercase()
                    continue
                }
                if (section == "versions") {
                    val m = Regex("""^(\s*)([A-Za-z0-9_.-]+)(\s*=\s*)(['"])([^'"]+)\4(.*)$""").matchEntire(pass1Lines[i])
                    if (m != null) {
                        val key = m.groupValues[2]
                        val newVer = versionUpdates[key]
                        if (newVer != null && newVer != m.groupValues[5]) {
                            pass1Lines[i] = "${m.groupValues[1]}$key${m.groupValues[3]}${m.groupValues[4]}$newVer${m.groupValues[4]}${m.groupValues[6]}"
                        }
                    }
                }
            }
            val updatedToml = pass1Lines.joinToString(nl)
            if (updatedToml != origToml) {
                changes.add(Change(tomlFile, 1, "Update version catalog ${tomlFile.fileName} to unobfuscated $TARGET_LOOM_PLUGIN $TARGET_LOOM_VERSION and Fabric 26.1.2 SDK versions", tomlFile.fileName.toString(), TARGET_LOOM_PLUGIN, Confidence.HIGH, "fabric.h2.version-catalog"))
                accepted.add("fabric.h2.version-catalog")
                stage(tomlFile, updatedToml)
            }
        }

        // 4. build.gradle[.kts] -> unobfuscated Loom 1.17.21, Java 25, standard configs, no mappings/legacy refmap
        if (buildFile.isRegularFile()) {
            val orig = origBuildText
            // Resolve the input before touching any consumer (including tasks.remapJar).
            val remap = migrateTopLevelRemapJarBlocks(orig)
            if (remap == null) {
                sdk.commitStagedPass(root, localWrites, localExecs, true, write)
                val refusal = RuleRefusal("fabric.h2.unobf-configs", buildFile, 1,
                    "[NON_LOSSLESS_FEATURE] Cannot prove the remapJar input artifact and task dependencies. Refusing to substitute a plain jar.")
                return PassResult(name, if (sdk.deferFlush) changes else emptyList(),
                    refusals = refusals + refusal, acceptedMatches = if (sdk.deferFlush) accepted else emptyList(),
                    registeredRuleIds = registeredRuleIds)
            }
            val producer = remap.producer
            var updated = remap.text
            if (updated != orig) {
                changes.add(Change(buildFile, 1, "Retarget Loom archive configuration and dependencies to their proven producers",
                    "remapJar / remapSourcesJar", "$producer / sourcesJar", Confidence.HIGH, "fabric.h2.unobf-configs"))
                accepted.add("fabric.h2.unobf-configs")
            }
            val loomRx = if (isKtsBuild) {
                Regex("""id\s*\(\s*"(?:net\.fabricmc\.fabric-loom-remap|fabric-loom)"\s*\)(?:\s+version\s+"[^"]+"|\.version\(\s*"[^"]+"\s*\))""")
            } else {
                Regex("""id\s+(['"])(?:net\.fabricmc\.fabric-loom-remap|fabric-loom)\1\s+version\s+(['"])[^'"]+\2""")
            }
            val loomIdOnlyRx = if (isKtsBuild) {
                Regex("""id\s*\(\s*"(?:net\.fabricmc\.fabric-loom-remap|fabric-loom)"\s*\)""")
            } else {
                Regex("""id\s+(['"])(?:net\.fabricmc\.fabric-loom-remap|fabric-loom)\1""")
            }
            if (loomRx.containsMatchIn(updated)) {
                val before = loomRx.find(updated)!!.value
                val rep = if (isKtsBuild) {
                    """id("$TARGET_LOOM_PLUGIN") version "$TARGET_LOOM_VERSION""""
                } else {
                    "id '$TARGET_LOOM_PLUGIN' version '$TARGET_LOOM_VERSION'"
                }
                updated = loomRx.replace(updated, rep)
                changes.add(Change(buildFile, 1, "Switch to unobfuscated $TARGET_LOOM_PLUGIN $TARGET_LOOM_VERSION", before, rep, Confidence.HIGH, "fabric.h2.loom-plugin"))
                accepted.add("fabric.h2.loom-plugin")
            } else if (loomIdOnlyRx.containsMatchIn(updated)) {
                val before = loomIdOnlyRx.find(updated)!!.value
                val rep = if (isKtsBuild) """id("$TARGET_LOOM_PLUGIN")""" else "id '$TARGET_LOOM_PLUGIN'"
                updated = loomIdOnlyRx.replace(updated, rep)
                changes.add(Change(buildFile, 1, "Switch versionless Loom plugin ID to $TARGET_LOOM_PLUGIN", before, rep, Confidence.HIGH, "fabric.h2.loom-plugin"))
                accepted.add("fabric.h2.loom-plugin")
            }
            for ((rx, rep) in listOf(
                Regex("""(?m)^sourceCompatibility\s*=\s*JavaVersion\.VERSION_(?:17|21)""") to "java.sourceCompatibility = JavaVersion.VERSION_$TARGET_JAVA",
                Regex("""(?m)^targetCompatibility\s*=\s*JavaVersion\.VERSION_(?:17|21)""") to "java.targetCompatibility = JavaVersion.VERSION_$TARGET_JAVA",
                Regex("""java\.sourceCompatibility\s*=\s*JavaVersion\.VERSION_(?:17|21)""") to "java.sourceCompatibility = JavaVersion.VERSION_$TARGET_JAVA",
                Regex("""java\.targetCompatibility\s*=\s*JavaVersion\.VERSION_(?:17|21)""") to "java.targetCompatibility = JavaVersion.VERSION_$TARGET_JAVA",
                Regex("""options\.release\s*=\s*(?:17|21)\b""") to "options.release = $TARGET_JAVA",
                Regex("""options\.release\.set\(\s*(?:17|21)\s*\)""") to "options.release.set($TARGET_JAVA)",
                Regex("""JavaLanguageVersion\.of\(\s*(?:17|21)\s*\)""") to "JavaLanguageVersion.of($TARGET_JAVA)",
                Regex("""JavaVersion\.toVersion\(\s*(?:17|21)\s*\)""") to "JavaVersion.toVersion($TARGET_JAVA)",
                Regex("""\b((?:def|val|int)\s+targetJavaVersion\s*=\s*)(?:17|21)\b""") to "$1$TARGET_JAVA",
            )) {
                if (rx.containsMatchIn(updated)) {
                    val before = rx.find(updated)!!.value
                    updated = rx.replace(updated, rep)
                    changes.add(Change(buildFile, 1, "Upgrade Java release to $TARGET_JAVA for Fabric 26.1.2", before.trim(), rep.trim(), Confidence.HIGH, "fabric.h2.java-release"))
                    accepted.add("fabric.h2.java-release")
                }
            }
            // Gradle 9 compatibility: com.github.johnrengelman.shadow removed Project.convention -> com.gradleup.shadow 9.6.1
            val legacyShadowRx = if (isKtsBuild) {
                Regex("""id\s*\(\s*"com\.github\.johnrengelman\.shadow"\s*\)\s+version\s+"[^"]+"""")
            } else {
                Regex("""id\s+(['"])com\.github\.johnrengelman\.shadow\1\s+version\s+(['"])[^'"]+\2""")
            }
            if (legacyShadowRx.containsMatchIn(updated)) {
                val before = legacyShadowRx.find(updated)!!.value
                val rep = if (isKtsBuild) """id("com.gradleup.shadow") version "9.6.1"""" else "id 'com.gradleup.shadow' version '9.6.1'"
                updated = legacyShadowRx.replace(updated, rep)
                changes.add(Change(buildFile, 1, "Migrate legacy Shadow plugin to Gradle 9-compatible com.gradleup.shadow 9.6.1", before, rep, Confidence.HIGH, "fabric.h2.unobf-configs"))
                accepted.add("fabric.h2.unobf-configs")
            }
            val compatUpgraded = upgradeIndentedJavaCompatibility(updated, isKtsBuild, TARGET_JAVA)
            if (compatUpgraded != updated) {
                updated = compatUpgraded
                changes.add(Change(buildFile, 1, "Upgrade indented sourceCompatibility/targetCompatibility to Java $TARGET_JAVA for Gradle 9", "source/targetCompatibility", "JavaVersion.VERSION_$TARGET_JAVA", Confidence.HIGH, "fabric.h2.java-release"))
                accepted.add("fabric.h2.java-release")
            }
            // Gradle 9 compatibility: archivesBaseName -> base.archivesName
            val abnAssign = Regex("""(?m)^(\s*)archivesBaseName\s*=\s*(.+?)\s*$""")
            if (abnAssign.containsMatchIn(updated)) {
                val before = abnAssign.find(updated)!!.value
                updated = abnAssign.replace(updated) { m ->
                    "${m.groupValues[1]}base { archivesName = ${m.groupValues[2]} }"
                }
                changes.add(Change(buildFile, 1, "Replace deprecated archivesBaseName assignment with base.archivesName (Gradle 9)", before.trim(), "base { archivesName = ... }", Confidence.HIGH, "fabric.h2.archives-base-name"))
                accepted.add("fabric.h2.archives-base-name")
            }
            if (updated.contains("project.archivesBaseName")) {
                updated = updated.replace("project.archivesBaseName", "base.archivesName.get()")
                changes.add(Change(buildFile, 1, "Replace project.archivesBaseName with base.archivesName.get() (Gradle 9)", "project.archivesBaseName", "base.archivesName.get()", Confidence.HIGH, "fabric.h2.archives-base-name"))
                accepted.add("fabric.h2.archives-base-name")
            }
            if (updated.contains("\${archivesBaseName}")) {
                updated = updated.replace("\${archivesBaseName}", "\${base.archivesName.get()}")
                changes.add(Change(buildFile, 1, "Replace \${archivesBaseName} interpolation with \${base.archivesName.get()} (Gradle 9)", "\${archivesBaseName}", "\${base.archivesName.get()}", Confidence.HIGH, "fabric.h2.archives-base-name"))
                accepted.add("fabric.h2.archives-base-name")
            }
            if (Regex("""\bartifactId\s*=\s*archivesBaseName\b""").containsMatchIn(updated)) {
                updated = updated.replace(Regex("""\bartifactId\s*=\s*archivesBaseName\b"""), "artifactId = base.archivesName.get()")
                changes.add(Change(buildFile, 1, "Replace artifactId = archivesBaseName with base.archivesName.get() (Gradle 9)", "artifactId = archivesBaseName", "artifactId = base.archivesName.get()", Confidence.HIGH, "fabric.h2.archives-base-name"))
                accepted.add("fabric.h2.archives-base-name")
            }
            val bareAbnRef = Regex("""(?<![.\w$])archivesBaseName\b(?!\s*=)""")
            if (bareAbnRef.containsMatchIn(updated)) {
                updated = bareAbnRef.replace(updated, "base.archivesName.get()")
                changes.add(Change(buildFile, 1, "Replace bare archivesBaseName reference with base.archivesName.get() (Gradle 9)", "archivesBaseName", "base.archivesName.get()", Confidence.HIGH, "fabric.h2.archives-base-name"))
                accepted.add("fabric.h2.archives-base-name")
            }
            // Gradle 9 removed jcenter() repository handler
            val buildJcenterLineRx = Regex("""(?m)^([ \t]*)jcenter\s*\(\s*\)\s*\r?\n?""")
            val buildJcenterInlineRx = Regex("""\bjcenter\s*\(\s*\)""")
            if (buildJcenterInlineRx.containsMatchIn(updated)) {
                val hasMc = updated.contains("mavenCentral()")
                updated = if (buildJcenterLineRx.containsMatchIn(updated)) {
                    buildJcenterLineRx.replace(updated) { m -> if (hasMc) "" else "${m.groupValues[1]}mavenCentral()\n" }
                } else {
                    buildJcenterInlineRx.replace(updated) { if (hasMc) "" else "mavenCentral()" }
                }
                changes.add(Change(buildFile, 1, "Remove Gradle 9 removed jcenter() repository in ${buildFile.fileName}", "jcenter()", if (hasMc) "(removed)" else "mavenCentral()", Confidence.HIGH, "fabric.h2.unobf-configs"))
                accepted.add("fabric.h2.unobf-configs")
            }
            // Gradle 9 removed Project.exec { ... } -> project.services.get(org.gradle.process.ExecOperations).exec { ... }
            val legacyExecRx = Regex("""(?m)^([ \t]*)(?:project\.)?exec\s*\{""")
            if (legacyExecRx.containsMatchIn(updated)) {
                val before = legacyExecRx.find(updated)!!.value.trim()
                val rep = if (isKtsBuild) {
                    "$1project.services.get(org.gradle.process.ExecOperations::class.java).exec {"
                } else {
                    "$1project.services.get(org.gradle.process.ExecOperations).exec {"
                }
                updated = legacyExecRx.replace(updated, rep)
                changes.add(Change(buildFile, 1, "Replace removed Gradle 9 Project.exec { } with ExecOperations.exec { }", before, "ExecOperations.exec {", Confidence.HIGH, "fabric.h2.unobf-configs"))
                accepted.add("fabric.h2.unobf-configs")
            }
            // Remove mappings line or multi-line brace-balanced mappings { ... } block (unobfuscated 26.1.2 uses no mappings)
            val strippedMappings = stripMappingsDeclarations(updated)
            if (strippedMappings != updated) {
                updated = strippedMappings
                changes.add(Change(buildFile, 1, "Remove mappings declaration for unobfuscated 26.1.2", "mappings ...", "(removed)", Confidence.HIGH, "fabric.h2.unobf-configs"))
                accepted.add("fabric.h2.unobf-configs")
            }
            // Remove legacy mixin AP / defaultRefmapName blocks using quote-aware brace balancing
            // (safe even when lines contain Groovy interpolations like "${project.mod_id}.refmap.json"!)
            val strippedLegacyMixin = stripLegacyMixinBlocks(updated)
            if (strippedLegacyMixin != updated) {
                updated = strippedLegacyMixin
                changes.add(Change(buildFile, 1, "Remove legacy Loom mixin { defaultRefmapName/useLegacyMixinAp } block for unobfuscated 26.1.2", "mixin { ... }", "(removed)", Confidence.HIGH, "fabric.h2.unobf-configs"))
                accepted.add("fabric.h2.unobf-configs")
            }
            // Convert modImplementation / modApi / modCompileOnly / modCompileOnlyApi / modRuntimeOnly / modLocalRuntime -> standard configs
            val configRenames = listOf(
                Regex("""\bmodClientImplementation\b""") to "clientImplementation",
                Regex("""\bmodClientApi\b""") to "clientApi",
                Regex("""\bmodClientCompileOnlyApi\b""") to "clientCompileOnlyApi",
                Regex("""\bmodClientCompileOnly\b""") to "clientCompileOnly",
                Regex("""\bmodClientRuntimeOnly\b""") to "clientRuntimeOnly",
                Regex("""\bmodClientLocalRuntime\b""") to "clientRuntimeOnly",
                Regex("""\bmodImplementation\b""") to "implementation",
                Regex("""\bmodApi\b""") to "api",
                Regex("""\bmodCompileOnlyApi\b""") to "compileOnlyApi",
                Regex("""\bmodCompileOnly\b""") to "compileOnly",
                Regex("""\bmodRuntimeOnly\b""") to "runtimeOnly",
                Regex("""\bmodLocalRuntime\b""") to "runtimeOnly",
                Regex("""\bartifact\(\s*remapJar\s*\)""") to "artifact($producer)",
                Regex("""\bmainArtifact\(\s*remapJar\s*\)""") to "mainArtifact($producer)",
                Regex("""\bmainPublication\s+remapJar\b""") to "mainPublication $producer",
                Regex("""\bmainPublication\(\s*remapJar\s*\)""") to "mainPublication($producer)",
                Regex("""\breleaseAssets\s*=\s*remapJar\b""") to "releaseAssets = $producer",
                Regex("""\bupload\(\s*([^,\r\n]+),\s*remapJar\s*\)""") to "upload($1, $producer)",
                Regex("""\bmainArtifact\(\s*remapShadowJar\s*\)""") to "mainArtifact(shadowJar)",
                Regex("""\baddArtifact\(\s*remapSourcesJar\s*\)""") to "addArtifact(sourcesJar)",
                Regex("""\baddArtifact\(\s*remapJar\s*\)""") to "addArtifact($producer)",
                Regex("""\bbuiltBy\s+remapJar\b""") to "builtBy $producer",
                Regex("""\bbuiltBy\s+remapSourcesJar\b""") to "builtBy sourcesJar",
                Regex("""\bremapJar\.archiveFile\b""") to "$producer.archiveFile",
                Regex("""\bremapSourcesJar\.archiveFile\b""") to "sourcesJar.archiveFile",
                Regex("""\btasks\.remapJar\b""") to "tasks.$producer",
                Regex("""\btasks\.remapSourcesJar\b""") to "tasks.sourcesJar",
                Regex("""\bdependsOn\(\s*(['"])remapJar\1\s*\)""") to """dependsOn("$producer")""",
                Regex("""\bdependsOn\(\s*(['"])remapSourcesJar\1\s*\)""") to """dependsOn("sourcesJar")""",
                Regex("""\b(uploadFile|file)\s*=\s*remapJar\b""") to "$1 = $producer",
                Regex("""\buploadFile\.set\(\s*remapJar\s*\)""") to "uploadFile.set($producer)",
                Regex("""\bdependsOn\s+remapJar\b""") to "dependsOn $producer",
                Regex("""\bdependsOn\(\s*remapJar\s*\)""") to "dependsOn($producer)",
                Regex("""\btasks\.named\(\s*(['"])remapJar\1\s*\)""") to """tasks.named("$producer")""",
                Regex("""\btasks\.named\(\s*(['"])remapSourcesJar\1\s*\)""") to """tasks.named("sourcesJar")""",
            )
            if (!isKtsBuild) {
                val envTokenRx = Regex("""(?m)^([ \t]*token\s*=\s*System\.getenv\(\s*(['"][^'"]+['"])\s*\))([ \t]*)$""")
                if (envTokenRx.containsMatchIn(updated)) {
                    updated = envTokenRx.replace(updated, "$1 ?: \"\"$3")
                    changes.add(Change(buildFile, 1, "Disambiguate Groovy 4 null overload on token = System.getenv(...) with ?: \"\" (Gradle 9)", "token = System.getenv(...)", "token = System.getenv(...) ?: \"\"", Confidence.HIGH, "fabric.h2.unobf-configs"))
                    accepted.add("fabric.h2.unobf-configs")
                }
            }
            // Loom 1.17.21 unobfuscated stopped auto-applying the Gradle 'idea' plugin; add it if top-level idea { } is used in Kotlin DSL
            if (isKtsBuild && Regex("""(?m)^idea\s*\{""").containsMatchIn(updated) &&
                !Regex("""\bid\s*\(\s*"idea"\s*\)|\bidea\b(?=\s*$)""").containsMatchIn(updated.substringBefore("idea {"))
            ) {
                val pluginsOpen = Regex("""(?m)^(plugins\s*\{\s*\r?\n)""")
                val pm = pluginsOpen.find(updated)
                if (pm != null) {
                    updated = updated.replaceRange(pm.range, "${pm.groupValues[1]}    id(\"idea\")\n")
                    changes.add(Change(buildFile, 1, "Add explicit id(\"idea\") plugin for Gradle 9 / unobfuscated Loom 1.17.21", "idea { ... }", "id(\"idea\")", Confidence.HIGH, "fabric.h2.unobf-configs"))
                    accepted.add("fabric.h2.unobf-configs")
                }
            }
            for ((rx, rep) in configRenames) {
                if (rx.containsMatchIn(updated)) {
                    updated = rx.replace(updated, rep)
                    changes.add(Change(buildFile, 1, "Migrate Loom remapping config/task to unobfuscated equivalent: $rep", rx.pattern, rep, Confidence.HIGH, "fabric.h2.unobf-configs"))
                    accepted.add("fabric.h2.unobf-configs")
                }
            }
            // Generalize Loom 1.17 unobfuscated custom source-set mod configs (e.g. modGametestImplementation -> gametestImplementation)
            val customModConfigRx = Regex("""\bmod([A-Z][A-Za-z0-9]*)(Implementation|Api|CompileOnlyApi|CompileOnly|RuntimeOnly)\b""")
            val customModConfigReplaced = customModConfigRx.replace(updated) { m ->
                val ss = m.groupValues[1]
                val suffix = m.groupValues[2]
                if (ss == "CompileOnly") m.value else ss.replaceFirstChar { it.lowercase() } + suffix
            }
            if (customModConfigReplaced != updated) {
                updated = customModConfigReplaced
                changes.add(Change(buildFile, 1, "Migrate Loom custom source-set mod<SourceSet>* configuration to unobfuscated Gradle configuration", "mod<SourceSet>*", "<sourceSet>*", Confidence.HIGH, "fabric.h2.unobf-configs"))
                accepted.add("fabric.h2.unobf-configs")
            }
            val customModLocalRuntimeRx = Regex("""\bmod([A-Z][A-Za-z0-9]*)LocalRuntime\b""")
            val customModLocalRuntimeReplaced = customModLocalRuntimeRx.replace(updated) { m ->
                m.groupValues[1].replaceFirstChar { it.lowercase() } + "RuntimeOnly"
            }
            if (customModLocalRuntimeReplaced != updated) {
                updated = customModLocalRuntimeReplaced
                changes.add(Change(buildFile, 1, "Migrate Loom custom source-set mod<SourceSet>LocalRuntime to <sourceSet>RuntimeOnly", "mod<SourceSet>LocalRuntime", "<sourceSet>RuntimeOnly", Confidence.HIGH, "fabric.h2.unobf-configs"))
                accepted.add("fabric.h2.unobf-configs")
            }
            // Strip Parchment version lookup / repository helper lines in Groovy build scripts (MC 26.1.2 is unobfuscated; Parchment mappings do not exist)
            if (!isKtsBuild && (updated.contains("getLatestParchmentVersions") || updated.contains("parchment(") || Regex("""(?m)^\s*parchment\(\s*\)\s*$""").containsMatchIn(updated))) {
                var pUpdated = updated
                pUpdated = Regex("""(?m)^[ \t]*def\s*\(\s*parchmentMcVersion\s*,\s*parchmentDate\s*\)\s*=\s*getLatestParchmentVersions\([^\r\n]*\)[ \t]*\r?\n?""").replace(pUpdated, "")
                pUpdated = Regex("""(?m)^[ \t]*ext\.parchment(?:McVersion|Date)\s*=[^\r\n]*\r?\n?""").replace(pUpdated, "")
                pUpdated = Regex("""(?m)^[ \t]*parchment\(\s*\)[ \t]*\r?\n?""").replace(pUpdated, "")
                if (pUpdated != updated) {
                    updated = pUpdated
                    changes.add(Change(buildFile, 1, "Remove obsolete Parchment mapping lookups/repositories for unobfuscated MC 26.1.2", "getLatestParchmentVersions / parchment()", "(removed)", Confidence.HIGH, "fabric.h2.unobf-configs"))
                    accepted.add("fabric.h2.unobf-configs")
                }
            }
            // Retarget Maven coordinates (e.g., jei-1.21.1-fabric -> jei-26.1.2-fabric)
            for ((oldPrefix, modPair) in DEP_MOD_BY_COORD) {
                val (modId, newGroupArt) = modPair
                val coordRx = Regex("""(['"])${Regex.escape(oldPrefix)}([^'"]+)\1""")
                for (m in coordRx.findAll(updated).toList()) {
                    val oldVer = m.groupValues[2]
                    if (oldVer.startsWith("\${")) {
                        if (newGroupArt != oldPrefix.removeSuffix(":")) {
                            val rep = "${m.groupValues[1]}$newGroupArt:$oldVer${m.groupValues[1]}"
                            updated = updated.replace(m.value, rep)
                            changes.add(Change(buildFile, 1, "Retarget Maven artifact coordinate for $modId to 26.1.2", m.value, rep, Confidence.HIGH, "fabric.h2.dependency-coord"))
                            accepted.add("fabric.h2.dependency-coord")
                        }
                        continue
                    }
                    val tgt = sdk.targetModsById[modId] ?: continue
                    val rep = "${m.groupValues[1]}$newGroupArt:${tgt.version}${m.groupValues[1]}"
                    if (rep != m.value) {
                        updated = updated.replace(m.value, rep)
                        changes.add(Change(buildFile, 1, "Update dependency coordinate for $modId from 26.1.2 SDK lock", m.value, rep, Confidence.HIGH, "fabric.h2.dependency-coord"))
                        accepted.add("fabric.h2.dependency-coord")
                    }
                }
            }
            // Rename Fabric API 26.1.2 renamed sub-module IDs inside build.gradle[.kts] (e.g. fabricApi.module(...))
            for ((oldMod, newMod) in listOf(
                "fabric-key-binding-api-v1" to "fabric-key-mapping-api-v1",
                "fabric-item-group-api-v1" to "fabric-creativetab-api-v1",
                "fabric-resource-loader-v0" to "fabric-resource-loader-v1",
            )) {
                val modRx = Regex("""(['"])${Regex.escape(oldMod)}\1""")
                if (modRx.containsMatchIn(updated)) {
                    updated = modRx.replace(updated) { m -> "${m.groupValues[1]}$newMod${m.groupValues[1]}" }
                    changes.add(Change(buildFile, 1, "Rename Fabric API 26.1.2 module '$oldMod' -> '$newMod' in ${buildFile.fileName}", oldMod, newMod, Confidence.HIGH, "fabric.h2.dependency-coord"))
                    accepted.add("fabric.h2.dependency-coord")
                }
            }
            if (updated != orig) stage(buildFile, updated)
        }

        // 4b. buildSrc/build.gradle Gradle 9 compatibility (top-level sourceCompatibility/targetCompatibility removed in Gradle 9)
        val buildSrcGradle = root.resolve("buildSrc/build.gradle")
        if (buildSrcGradle.isRegularFile()) {
            val origBs = readStaged(buildSrcGradle)
            var updBs = origBs
            for ((rx, rep) in listOf(
                Regex("""(?m)^sourceCompatibility\s*=\s*(.+)$""") to "java.sourceCompatibility = $1",
                Regex("""(?m)^targetCompatibility\s*=\s*(.+)$""") to "java.targetCompatibility = $1",
            )) {
                if (rx.containsMatchIn(updBs)) {
                    updBs = rx.replace(updBs, rep)
                }
            }
            if (updBs != origBs) {
                changes.add(Change(buildSrcGradle, 1, "Qualify top-level sourceCompatibility/targetCompatibility with java. in buildSrc/build.gradle for Gradle 9", "sourceCompatibility/targetCompatibility", "java.sourceCompatibility/targetCompatibility", Confidence.HIGH, "fabric.h2.java-release"))
                accepted.add("fabric.h2.java-release")
                stage(buildSrcGradle, updBs)
            }
        }
        val gradleScriptsDir = root.resolve("gradle")
        if (Files.isDirectory(gradleScriptsDir)) {
            val legacyExecHelperRx = Regex("""(?m)^([ \t]*)(?:project\.)?exec\s*\{""")
            val helperFiles = Files.list(gradleScriptsDir).use { s ->
                s.filter { it.isRegularFile() && it.fileName.toString().endsWith(".gradle") }.sorted().toList()
            }
            for (hf in helperFiles) {
                val origHf = readStaged(hf)
                var updatedHf = origHf
                if (legacyExecHelperRx.containsMatchIn(updatedHf)) {
                    updatedHf = legacyExecHelperRx.replace(updatedHf, "$1project.services.get(org.gradle.process.ExecOperations).exec {")
                }
                if (updatedHf.contains("\${archivesBaseName}")) {
                    updatedHf = updatedHf.replace("\${archivesBaseName}", "\${base.archivesName.get()}")
                }
                if (updatedHf != origHf) {
                    changes.add(Change(hf, 1, "Update Gradle 9 removed Project.exec / archivesBaseName in ${hf.fileName}", "exec / archivesBaseName", "ExecOperations / base.archivesName", Confidence.HIGH, "fabric.h2.unobf-configs"))
                    accepted.add("fabric.h2.unobf-configs")
                    stage(hf, updatedHf)
                }
            }
        }

        // 4c. Upgrade gradle/gradle-daemon-jvm.properties toolchainVersion (17/21 -> 25) for Gradle 9 + Java 25
        val daemonJvmProps = root.resolve("gradle/gradle-daemon-jvm.properties")
        if (daemonJvmProps.isRegularFile()) {
            val origDj = readStaged(daemonJvmProps)
            val djRx = Regex("""(?m)^(toolchainVersion\s*=\s*)(?:17|21)\s*$""")
            if (djRx.containsMatchIn(origDj)) {
                val updDj = djRx.replace(origDj, "$1$TARGET_JAVA")
                changes.add(Change(daemonJvmProps, 1, "Upgrade Gradle daemon JVM toolchainVersion to $TARGET_JAVA for Fabric 26.1.2", "toolchainVersion=21", "toolchainVersion=$TARGET_JAVA", Confidence.HIGH, "fabric.h2.java-release"))
                accepted.add("fabric.h2.java-release")
                stage(daemonJvmProps, updDj)
            }
        }

        // 5. fabric.mod.json depends: fabricloader, minecraft, java
        val fmj = info.fabricModJson
        if (fmj != null && fmj.isRegularFile()) {
            val orig = readStaged(fmj)
            val obj = Json.parseToJsonElement(orig).jsonObject.toMutableMap()
            val deps = (obj["depends"] as? JsonObject)?.toMutableMap()
            if (deps != null) {
                var fmjChanged = false
                // The key mapping module no longer provides its 1.21.1 ID. A
                // version bound on the old module does not constrain the new one.
                val oldKeys = "fabric-key-binding-api-v1"
                val newKeys = "fabric-key-mapping-api-v1"
                if (oldKeys in deps) {
                    if (deps[oldKeys] != JsonPrimitive("*") || newKeys in deps) {
                        refusals.add(RuleRefusal("fabric.h2.fabric-mod-json", fmj, 1,
                            "Cannot transfer a constrained or conflicting '$oldKeys' dependency to '$newKeys'."))
                    } else {
                        deps[newKeys] = deps.getValue(oldKeys)
                        deps.remove(oldKeys)
                        fmjChanged = true
                    }
                }
                if (deps.containsKey("fabricloader")) {
                    val targetLoader = sdk.targetModsById["fabricloader"]?.version ?: "0.19.5"
                    val newRange = ">=$targetLoader"
                    if (deps["fabricloader"]?.jsonPrimitive?.content != newRange) {
                        deps["fabricloader"] = JsonPrimitive(newRange)
                        fmjChanged = true
                    }
                }
                // Fabric API 26.1.2 dropped the legacy "fabric" provides alias (id is strictly "fabric-api").
                if (deps.containsKey("fabric")) {
                    val legacyVal = deps.remove("fabric")
                    if (!deps.containsKey("fabric-api") && legacyVal != null) {
                        deps["fabric-api"] = legacyVal
                    }
                    fmjChanged = true
                }
                val mcEl = deps["minecraft"]
                if (mcEl is JsonPrimitive && mcEl.isString) {
                    val oldMc = mcEl.content.trim()
                    val mcMatch = Regex("""^(~|\^|>=|=)?1\.21(?:\.1|\.x)?$""").matchEntire(oldMc)
                    val newMc = when {
                        mcMatch != null -> {
                            val prefix = mcMatch.groupValues[1].ifEmpty { if (oldMc.endsWith(".x")) "~" else "" }
                            "${prefix}26.1.2"
                        }
                        // A patch ceiling must include 1.21.1. In particular, <1.21.1
                        // and <=1.21.0 do not authorize a port from this source.
                        Regex("""^>=1\.21(?:\.[01])?\s+<1\.22(?:\.0)?$""").matches(oldMc) -> "26.1.2"
                        Regex("""^>=1\.21(?:\.[01])?\s+<1\.21\.(?:[2-9]|[1-9]\d+)$""").matches(oldMc) -> "26.1.2"
                        Regex("""^>=1\.21(?:\.[01])?\s+<=1\.21\.[1-9]\d*$""").matches(oldMc) -> "26.1.2"
                        oldMc.startsWith("\${") && propsFile.isRegularFile() ->
                            migrateMinecraftRangeTemplate(oldMc, readStaged(propsFile), activeBuildText, fmj, refusals)
                        else -> oldMc
                    }
                    if (newMc != oldMc) {
                        deps["minecraft"] = JsonPrimitive(newMc)
                        fmjChanged = true
                    }
                } else if (mcEl is JsonArray && mcEl.isNotEmpty() &&
                    mcEl.all { it is JsonPrimitive && it.isString && Regex("""^1\.21(?:\.0|\.1)?$""").matches(it.content.trim()) }
                ) {
                    deps["minecraft"] = JsonPrimitive("26.1.2")
                    fmjChanged = true
                }
                val javaEl = deps["java"]
                if (javaEl is JsonPrimitive && javaEl.isString) {
                    val oldJava = javaEl.content.trim()
                    if (oldJava in setOf(">=8", ">=16", ">=17", ">=21")) {
                        deps["java"] = JsonPrimitive(">=$TARGET_JAVA")
                        fmjChanged = true
                    }
                }
                if (fmjChanged) {
                    obj["depends"] = JsonObject(deps)
                    val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n"
                    changes.add(Change(fmj, 1, "Update fabric.mod.json depends (fabricloader, minecraft, java) for 26.1.2", "fabric.mod.json (1.21.1)", "fabric.mod.json (26.1.2)", Confidence.HIGH, "fabric.h2.fabric-mod-json"))
                    accepted.add("fabric.h2.fabric-mod-json")
                    stage(fmj, rendered)
                }
            }
        }

        // 6. *.mixins.json compatibilityLevel -> JAVA_25 + register generated accessors
        val extraCommon = sdk.commonMixins(root)
        val extraClient = sdk.clientMixins(root)
        val generatedMixinPkg = sdk.generatedMixinPackage(root)
        var attachedCommon = extraCommon.isEmpty()
        var attachedClient = extraClient.isEmpty()
        for (decl in info.mixinDeclarations) {
            val cfgPath = decl.configPath ?: continue
            if (!existsStaged(cfgPath)) continue
            val obj = Json.parseToJsonElement(readStaged(cfgPath)).jsonObject.toMutableMap()
            var changed = false
            val oldCompat = obj["compatibilityLevel"]?.jsonPrimitive?.content
            if (oldCompat != "JAVA_25") {
                obj["compatibilityLevel"] = JsonPrimitive("JAVA_25")
                changed = true
            }
            val pkgMatches = generatedMixinPkg == null || decl.packageName == generatedMixinPkg
            if (decl.required && pkgMatches && !attachedCommon && extraCommon.isNotEmpty()) {
                val arr = (obj["mixins"] as? JsonArray)?.map { it.jsonPrimitive.content }?.toMutableList() ?: mutableListOf()
                for (s in extraCommon) if (s !in arr) { arr.add(s); changed = true }
                obj["mixins"] = buildJsonArray { arr.forEach { add(JsonPrimitive(it)) } }
                attachedCommon = true
            }
            if (decl.required && pkgMatches && !attachedClient && extraClient.isNotEmpty()) {
                val arr = (obj["client"] as? JsonArray)?.map { it.jsonPrimitive.content }?.toMutableList() ?: mutableListOf()
                for (s in extraClient) if (s !in arr) { arr.add(s); changed = true }
                obj["client"] = buildJsonArray { arr.forEach { add(JsonPrimitive(it)) } }
                attachedClient = true
            }
            if (changed) {
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n"
                changes.add(Change(cfgPath, 1, "Update mixin config compatibilityLevel to JAVA_25 and register generated accessors", decl.configName, "JAVA_25", Confidence.HIGH, "fabric.h2.mixin-compat-level"))
                accepted.add("fabric.h2.mixin-compat-level")
                stage(cfgPath, rendered)
            }
        }
        if ((!attachedCommon || !attachedClient) && (extraCommon.isNotEmpty() || extraClient.isNotEmpty())) {
            val validModIdForMixin = info.modId?.takeIf { it.matches(Regex("[a-z0-9_.-]+")) }
            if (validModIdForMixin == null || fmj == null || !existsStaged(fmj) || generatedMixinPkg == null) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h2.mixin-compat-level",
                        fmj ?: root,
                        1,
                        "[NON_LOSSLESS_FEATURE] Generated compatibility mixins require a valid fabric.mod.json mod id matching [a-z0-9_.-]+ and mixin package to create a dedicated mixin config.",
                    )
                )
            } else {
                val genCfgName = "$validModIdForMixin.modporter-compat.mixins.json"
                val genCfgPath = info.primaryResourceRoot.resolve(genCfgName)
                val genObj = buildJsonObject {
                    put("required", true)
                    put("minVersion", "0.8")
                    put("package", generatedMixinPkg)
                    put("compatibilityLevel", "JAVA_25")
                    if (!attachedCommon && extraCommon.isNotEmpty()) {
                        putJsonArray("mixins") { extraCommon.forEach { add(JsonPrimitive(it)) } }
                    }
                    if (!attachedClient && extraClient.isNotEmpty()) {
                        putJsonArray("client") { extraClient.forEach { add(JsonPrimitive(it)) } }
                    }
                    put("injectors", buildJsonObject { put("defaultRequire", 1) })
                }
                val genRendered = prettyJson.encodeToString(JsonObject.serializer(), genObj) + "\n"
                changes.add(Change(genCfgPath, 1, "Create dedicated mixin config '$genCfgName' for generated 26.1.2 compatibility accessors", "(generated)", genCfgName, Confidence.HIGH, "fabric.h2.mixin-compat-level"))
                accepted.add("fabric.h2.mixin-compat-level")
                stage(genCfgPath, genRendered)
                val fmjObj = Json.parseToJsonElement(readStaged(fmj)).jsonObject.toMutableMap()
                val existingMixins = (fmjObj["mixins"] as? JsonArray)?.toMutableList() ?: mutableListOf()
                val alreadyListed = existingMixins.any { el ->
                    (el as? JsonPrimitive)?.takeIf { it.isString }?.content == genCfgName ||
                        (el as? JsonObject)?.get("config")?.let { it as? JsonPrimitive }?.content == genCfgName
                }
                if (!alreadyListed) {
                    existingMixins.add(JsonPrimitive(genCfgName))
                    fmjObj["mixins"] = JsonArray(existingMixins)
                    val fmjRendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(fmjObj)) + "\n"
                    changes.add(Change(fmj, 1, "Register generated mixin config '$genCfgName' in fabric.mod.json", "mixins", genCfgName, Confidence.HIGH, "fabric.h2.fabric-mod-json"))
                    accepted.add("fabric.h2.fabric-mod-json")
                    stage(fmj, fmjRendered)
                }
            }
        }

        // 6b. Optional mixin guard plugin (for native 1.21.1 "required": false mixin configs without an existing "plugin")
        if (sdk.sdkPair != null) {
            val optParser = com.github.javaparser.JavaParser(
                com.github.javaparser.ParserConfiguration()
                    .setCharacterEncoding(java.nio.charset.StandardCharsets.UTF_8)
                    .setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21)
            )
            val optParsed = linkedMapOf<Path, com.github.javaparser.ast.CompilationUnit>()
            for (jf in info.allJavaFiles) {
                val res = optParser.parse(readStaged(jf))
                if (res.isSuccessful && res.result.isPresent) optParsed[jf] = res.result.get()
            }
            val optAllTypes = Fabric2612AstResolver.collectProjectTypes(optParsed)
            val optTargetSolver = sdk.createTargetSolver(info)
            data class PlannedPlugin(
                val cfgPath: Path,
                val configName: String,
                val obj: MutableMap<String, kotlinx.serialization.json.JsonElement>,
                val mixinPkg: String,
                val pluginSimple: String,
                val pluginFqn: String,
                val pluginRel: String,
                val pluginPath: Path,
                val classToModId: Map<String, String>,
            )
            val candidates = mutableListOf<PlannedPlugin>()
            for (decl in info.mixinDeclarations) {
                if (decl.required) continue
                val cfgPath = decl.configPath ?: continue
                val mixinPkg = decl.packageName?.takeIf { it.isNotBlank() } ?: continue
                if (!existsStaged(cfgPath)) continue
                val obj = Json.parseToJsonElement(readStaged(cfgPath)).jsonObject.toMutableMap()
                if (obj.containsKey("plugin")) continue
                val mixinNames = (decl.commonMixins + decl.clientMixins + decl.serverMixins).distinct()
                if (mixinNames.isEmpty()) continue
                val classToModId = linkedMapOf<String, String>()
                var allProved = true
                for (mName in mixinNames) {
                    val mFqn = "$mixinPkg.$mName"
                    val td = optAllTypes[mFqn]
                    val cu = td?.findCompilationUnit()?.orElse(null)
                    if (td == null || cu == null) { allProved = false; break }
                    val r = Fabric2612AstResolver(cu, optAllTypes, emptyMap(), emptyMap(), emptyMap(), false, typeSolver = optTargetSolver)
                    val targets = r.resolveExactMixinTargets(td)
                    if (targets == null || targets.isEmpty()) { allProved = false; break }
                    val mixinOwners = linkedSetOf<String>()
                    for (t in targets) {
                        if (t in optAllTypes || t.replace('$', '.') in optAllTypes) {
                            allProved = false
                            break
                        }
                        val ownership = sdk.resolveOptionalModOwnership(t.replace('.', '/'))
                        if (ownership !is Fabric2612SdkContext.OptionalTargetOwnership.Unique) {
                            allProved = false
                            break
                        }
                        mixinOwners.add(ownership.modId)
                    }
                    if (!allProved || mixinOwners.size != 1) { allProved = false; break }
                    classToModId[mFqn] = mixinOwners.single()
                }
                if (!allProved || classToModId.isEmpty()) continue
                val baseName = decl.configName
                    .removeSuffix(".mixins.json")
                    .removeSuffix(".json")
                    .split(Regex("[^A-Za-z0-9]+"))
                    .filter { it.isNotEmpty() }
                    .joinToString("") { part -> part.replaceFirstChar { it.uppercaseChar() } }
                if (baseName.isEmpty() || !Character.isJavaIdentifierStart(baseName[0])) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h2.optional-mixin-guard",
                            cfgPath,
                            1,
                            "Cannot derive valid Java class name for optional mixin config '${decl.configName}'."
                        )
                    )
                    continue
                }
                val pluginSimple = "${baseName}OptionalMixinPlugin"
                val pluginFqn = "$mixinPkg.$pluginSimple"
                val pluginRel = pluginFqn.replace('.', '/') + ".java"
                val pluginPath = info.primaryJavaRoot.resolve(pluginRel)
                candidates.add(PlannedPlugin(cfgPath, decl.configName, obj, mixinPkg, pluginSimple, pluginFqn, pluginRel, pluginPath, classToModId))
            }
            fun hasExistingCollision(cand: PlannedPlugin): Boolean {
                if (optAllTypes.keys.any { it.equals(cand.pluginFqn, ignoreCase = true) }) return true
                if (generatedRelLower.contains(cand.pluginRel.replace('\\', '/').lowercase())) return true
                return info.javaRoots.any { rootDir ->
                    val p = rootDir.resolve(cand.pluginRel)
                    if (Files.exists(p)) return@any true
                    val parent = p.parent
                    if (parent != null && Files.isDirectory(parent)) {
                        Files.list(parent).use { s ->
                            s.anyMatch { it.fileName.toString().equals(p.fileName.toString(), ignoreCase = true) }
                        }
                    } else false
                }
            }
            fun escapeJava(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"")
            val byFqnLower = candidates.groupBy { it.pluginFqn.lowercase() }
            for (cand in candidates) {
                val crossConfigCollision = (byFqnLower[cand.pluginFqn.lowercase()]?.size ?: 0) > 1
                if (crossConfigCollision || hasExistingCollision(cand)) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h2.optional-mixin-guard",
                            cand.cfgPath,
                            1,
                            "Generated optional mixin guard plugin '${cand.pluginFqn}' collides with existing or conflicting class '${cand.pluginRel}'; refusing to overwrite."
                        )
                    )
                    continue
                }
                val mapEntries = cand.classToModId.entries.joinToString(",\n        ") { (k, v) ->
                    "Map.entry(\"${escapeJava(k)}\", \"${escapeJava(v)}\")"
                }
                val pluginSrc = """package ${cand.mixinPkg};

import java.util.List;
import java.util.Map;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Generated guard plugin for optional mixin config `${cand.configName}`.
 * Applies each mixin ONLY when its owning optional mod is loaded (fails loudly if present and broken).
 */
public final class ${cand.pluginSimple} implements IMixinConfigPlugin {
    private static final Map<String, String> REQUIRED_MODS = Map.ofEntries(
        $mapEntries
    );

    @Override
    public void onLoad(String mixinPackage) {}

    @Override
    public String getRefMapperConfig() { return null; }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        String modId = REQUIRED_MODS.get(mixinClassName);
        return modId == null || FabricLoader.getInstance().isModLoaded(modId);
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}

    @Override
    public List<String> getMixins() { return null; }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
"""
                cand.obj["plugin"] = JsonPrimitive(cand.pluginFqn)
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(cand.obj)) + "\n"
                changes.add(Change(cand.cfgPath, 1, "Guard optional mixin config '${cand.configName}' with generated IMixinConfigPlugin", cand.configName, cand.pluginSimple, Confidence.HIGH, "fabric.h2.optional-mixin-guard"))
                changes.add(Change(cand.pluginPath, 1, "Generate optional mixin guard plugin ${cand.pluginSimple}", "(generated)", cand.pluginRel, Confidence.HIGH, "fabric.h2.optional-mixin-guard"))
                accepted.add("fabric.h2.optional-mixin-guard")
                stage(cand.pluginPath, pluginSrc)
                stage(cand.cfgPath, rendered)
            }
        }

        // 6c. Access widener migration (named -> official for unobfuscated Fabric 26.1.2 Loom 1.17.21)
        val awFiles = linkedSetOf<Path>()
        for (resRoot in info.resourceRoots) {
            if (!Files.isDirectory(resRoot)) continue
            Files.list(resRoot).use { s ->
                s.filter { p ->
                    if (!p.isRegularFile()) return@filter false
                    val fn = p.fileName.toString()
                    if (fn.endsWith(".accesswidener")) true
                    else if (fn.endsWith(".aw")) {
                        val firstLine = runCatching { readStaged(p).lineSequence().firstOrNull { it.isNotBlank() && !it.trimStart().startsWith("#") } }.getOrNull()
                        firstLine?.trimStart()?.startsWith("accessWidener") == true
                    } else false
                }.forEach { awFiles.add(it) }
            }
        }
        val mappings = sdk.mappings
        val dynamicInternalMoves = sdk.dynamicOfficialClassMoves.entries.associate { (k, v) -> k.replace('.', '/') to v.replace('.', '/') }
        fun mapAwClass(internal: String): String {
            val step1 = if (info.mappingMode == Fabric2612ProjectLayout.MappingMode.YARN && mappings.isLoaded) {
                mappings.yarnToOfficialClassInternal[internal] ?: internal
            } else {
                internal
            }
            return Fabric2612Mappings.OFFICIAL_1211_TO_2612_INTERNAL[step1] ?: dynamicInternalMoves[step1] ?: step1
        }
        for (awFile in awFiles) {
            val raw = readStaged(awFile)
            val nl = if (raw.contains("\r\n")) "\r\n" else "\n"
            val lines = raw.split(Regex("""\r?\n"""))
            if (lines.isEmpty()) continue
            val headerIdx = lines.indexOfFirst { it.isNotBlank() && !it.trimStart().startsWith("#") }
            if (headerIdx < 0) continue
            val headerTokens = lines[headerIdx].trim().split(Regex("""\s+"""))
            if (headerTokens.size != 3 || headerTokens[0] != "accessWidener" || headerTokens[1] !in setOf("v1", "v2")) {
                refusals.add(RuleRefusal("fabric.h2.access-widener", awFile, headerIdx + 1, "Malformed access widener header: '${lines[headerIdx]}'."))
                continue
            }
            val origNs = headerTokens[2]
            if (origNs !in setOf("named", "official")) {
                refusals.add(RuleRefusal("fabric.h2.access-widener", awFile, headerIdx + 1, "Unsupported access widener namespace '$origNs'; expected 'named' or 'official'."))
                continue
            }
            val outLines = mutableListOf<String>()
            var awChanged = false
            var awFailed = false
            for ((idx, line) in lines.withIndex()) {
                if (idx == headerIdx) {
                    if (origNs != "official") {
                        outLines.add("${headerTokens[0]}\t${headerTokens[1]}\tofficial")
                        awChanged = true
                    } else {
                        outLines.add(line)
                    }
                    continue
                }
                val trimmed = line.trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    outLines.add(line)
                    continue
                }
                val tokens = trimmed.split(Regex("""\s+"""))
                if (tokens.size < 3 || tokens[0] !in setOf("accessible", "extendable", "mutable", "transitive-accessible", "transitive-extendable", "transitive-mutable")) {
                    refusals.add(RuleRefusal("fabric.h2.access-widener", awFile, idx + 1, "Malformed access widener entry: '$trimmed'."))
                    awFailed = true
                    continue
                }
                when (tokens[1]) {
                    "class" -> {
                        if (tokens.size != 3) {
                            refusals.add(RuleRefusal("fabric.h2.access-widener", awFile, idx + 1, "Malformed class entry: '$trimmed'."))
                            awFailed = true
                            continue
                        }
                        val mappedClass = mapAwClass(tokens[2])
                        if (mappedClass != tokens[2]) awChanged = true
                        outLines.add("${tokens[0]}\tclass\t$mappedClass")
                    }
                    "field" -> {
                        if (tokens.size != 5) {
                            refusals.add(RuleRefusal("fabric.h2.access-widener", awFile, idx + 1, "Malformed field entry: '$trimmed'."))
                            awFailed = true
                            continue
                        }
                        val origOwner = tokens[2]
                        val origName = tokens[3]
                        val origDesc = tokens[4]
                        val mappedOwner = mapAwClass(origOwner)
                        val mappedName = if (info.mappingMode == Fabric2612ProjectLayout.MappingMode.YARN && mappings.isLoaded) {
                            mappings.lookupFieldExact(origOwner, origName, origDesc)
                                ?: if (origOwner.startsWith("net/minecraft/") && origName.startsWith("field_")) {
                                    refusals.add(RuleRefusal("fabric.h2.access-widener", awFile, idx + 1, "Cannot resolve Yarn access widener field '$origOwner.$origName:$origDesc'."))
                                    awFailed = true
                                    origName
                                } else origName
                        } else origName
                        val rawMappedDesc = mappings.remapInternalDescriptor(origDesc, ::mapAwClass)
                        val mappedDesc = if (mappedOwner == "net/minecraft/client/gui/GuiGraphicsExtractor" &&
                            mappedName == "pose" &&
                            rawMappedDesc == "Lcom/mojang/blaze3d/vertex/PoseStack;"
                        ) {
                            "Lorg/joml/Matrix3x2fStack;"
                        } else {
                            rawMappedDesc
                        }
                        if (mappedOwner != origOwner || mappedName != origName || mappedDesc != origDesc) awChanged = true
                        outLines.add("${tokens[0]}\tfield\t$mappedOwner\t$mappedName\t$mappedDesc")
                    }
                    "method" -> {
                        if (tokens.size != 5) {
                            refusals.add(RuleRefusal("fabric.h2.access-widener", awFile, idx + 1, "Malformed method entry: '$trimmed'."))
                            awFailed = true
                            continue
                        }
                        val origOwner = tokens[2]
                        val origName = tokens[3]
                        val origDesc = tokens[4]
                        val mappedOwner = mapAwClass(origOwner)
                        val mappedName = if (origName == "<init>" || origName == "<clinit>") {
                            origName
                        } else if (info.mappingMode == Fabric2612ProjectLayout.MappingMode.YARN && mappings.isLoaded) {
                            mappings.lookupMethodExact(origOwner, origName, origDesc)
                                ?: if (origOwner.startsWith("net/minecraft/") && origName.startsWith("method_")) {
                                    refusals.add(RuleRefusal("fabric.h2.access-widener", awFile, idx + 1, "Cannot resolve Yarn access widener method '$origOwner.$origName$origDesc'."))
                                    awFailed = true
                                    origName
                                } else origName
                        } else origName
                        val rawMappedDesc = mappings.remapInternalDescriptor(origDesc, ::mapAwClass)
                        val mappedDesc = if (mappedOwner == "net/minecraft/client/gui/GuiGraphicsExtractor" &&
                            mappedName == "pose" &&
                            rawMappedDesc == "()Lcom/mojang/blaze3d/vertex/PoseStack;"
                        ) {
                            "()Lorg/joml/Matrix3x2fStack;"
                        } else {
                            rawMappedDesc
                        }
                        if (mappedOwner != origOwner || mappedName != origName || mappedDesc != origDesc) awChanged = true
                        outLines.add("${tokens[0]}\tmethod\t$mappedOwner\t$mappedName\t$mappedDesc")
                    }
                    else -> {
                        refusals.add(RuleRefusal("fabric.h2.access-widener", awFile, idx + 1, "Unknown access widener target kind '${tokens[1]}'."))
                        awFailed = true
                    }
                }
            }
            if (!awFailed && awChanged) {
                changes.add(Change(awFile, 1, "Migrate access widener namespace '$origNs' -> 'official' and remap symbols for 26.1.2", awFile.fileName.toString(), "official", Confidence.HIGH, "fabric.h2.access-widener"))
                accepted.add("fabric.h2.access-widener")
                stage(awFile, outLines.joinToString(nl))
            }
        }

        // 7. Update pack.mcmeta to Minecraft 26.1.2 min_format/max_format arrays (resource=[84,0], data=[101,1])
        val hasAssets = info.resourceRoots.any { Files.isDirectory(it.resolve("assets")) }
        val hasData = info.resourceRoots.any { Files.isDirectory(it.resolve("data")) }
        val resourceFormat = buildJsonArray { add(JsonPrimitive(84)); add(JsonPrimitive(0)) }
        val dataFormat = buildJsonArray { add(JsonPrimitive(101)); add(JsonPrimitive(1)) }
        // Built-in client resource packs have their own format, even in a mod with server data.
        val packRoots = info.resourceRoots.flatMap { resourceRoot ->
            val packs = resourceRoot.resolve("resourcepacks")
            val clients = if (Files.isDirectory(packs)) {
                Files.list(packs).use { entries ->
                    entries.filter { Files.isDirectory(it.resolve("assets")) }.sorted().toList()
                }
            } else emptyList()
            listOf(resourceRoot to false) + clients.map { it to true }
        }
        for ((resRoot, clientPack) in packRoots) {
            val metadata = resRoot.resolve("pack.mcmeta")
            if (!metadata.isRegularFile()) continue
            val document = try {
                Json.parseToJsonElement(metadata.readText()).jsonObject
            } catch (ex: Exception) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h2.pack-mcmeta",
                        metadata,
                        1,
                        "Invalid pack.mcmeta JSON: ${ex.message}"
                    )
                )
                continue
            }
            if ("overlays" in document) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h2.pack-mcmeta",
                        metadata,
                        1,
                        "Pack overlays require separately migrated format contracts: $metadata"
                    )
                )
                continue
            }
            val pack = document["pack"] as? JsonObject
            if (pack == null) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h2.pack-mcmeta",
                        metadata,
                        1,
                        "Missing 'pack' object in pack.mcmeta: $metadata"
                    )
                )
                continue
            }
            val minFormat = if (clientPack || hasAssets || !hasData) resourceFormat else dataFormat
            val maxFormat = if (!clientPack && hasData) dataFormat else resourceFormat
            val migratedPack = JsonObject(
                pack.filterKeys { it !in setOf("pack_format", "supported_formats", "min_format", "max_format") } +
                    mapOf("min_format" to minFormat, "max_format" to maxFormat)
            )
            val migrated = JsonObject(document + ("pack" to migratedPack))
            if (migrated != document) {
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), migrated) + "\n"
                changes.add(
                    Change(
                        metadata,
                        1,
                        "Migrate pack.mcmeta format for Minecraft 26.1.2 (min_format=$minFormat, max_format=$maxFormat)",
                        "pack.mcmeta (1.21.1)",
                        "min_format=$minFormat max_format=$maxFormat",
                        Confidence.HIGH,
                        "fabric.h2.pack-mcmeta",
                    )
                )
                accepted.add("fabric.h2.pack-mcmeta")
                stage(metadata, rendered)
            }
        }

        // 8. Generate 26.1.2 client item definitions (`assets/<ns>/items/<name>.json`) from 1.21.1 `models/item/*.json`
        val modIdForVisuals = info.modId?.takeIf { it.matches(Regex("[a-z0-9_.-]+")) }
        for (resRoot in info.resourceRoots) {
            val assetsDir = resRoot.resolve("assets")
            if (!Files.isDirectory(assetsDir)) continue
            val namespaces = Files.list(assetsDir).use { s -> s.filter { Files.isDirectory(it) }.toList() }
            for (nsDir in namespaces) {
                val ns = nsDir.fileName.toString()
                val modelsItemDir = nsDir.resolve("models/item")
                if (!Files.isDirectory(modelsItemDir)) continue
                val itemsDir = nsDir.resolve("items")
                val modelFiles = Files.list(modelsItemDir).use { s ->
                    s.filter { it.isRegularFile() && it.fileName.toString().endsWith(".json") }.sorted().toList()
                }
                // Collect models referenced solely as override sub-models so we don't emit spurious item definitions for them
                val overrideTargets = mutableSetOf<String>()
                val parsedModels = linkedMapOf<Path, JsonObject>()
                for (mf in modelFiles) {
                    val obj = runCatching { Json.parseToJsonElement(mf.readText()).jsonObject }.getOrNull() ?: continue
                    parsedModels[mf] = obj
                    val overrides = obj["overrides"] as? JsonArray ?: continue
                    for (ov in overrides) {
                        val m = (ov as? JsonObject)?.get("model")?.jsonPrimitive?.content ?: continue
                        overrideTargets.add(m)
                    }
                }
                for ((mf, obj) in parsedModels) {
                    val itemName = mf.fileName.toString().removeSuffix(".json")
                    val targetDef = itemsDir.resolve("$itemName.json")
                    if (Files.exists(targetDef)) continue
                    val fullModelId = "$ns:item/$itemName"
                    val overrides = obj["overrides"] as? JsonArray
                    if (overrides != null && overrides.isNotEmpty()) {
                        val predKeys = linkedSetOf<String>()
                        val entries = mutableListOf<Pair<Double, String>>()
                        var valid = true
                        for (ovEl in overrides) {
                            val ov = ovEl as? JsonObject
                            val pred = ov?.get("predicate") as? JsonObject
                            val targetModel = ov?.get("model")?.jsonPrimitive?.content
                            if (ov == null || pred == null || targetModel == null || pred.size != 1) {
                                valid = false
                                break
                            }
                            val (k, vEl) = pred.entries.single()
                            val threshold = (vEl as? JsonPrimitive)?.doubleOrNull
                            if (threshold == null) {
                                valid = false
                                break
                            }
                            predKeys.add(k)
                            entries.add(threshold to targetModel)
                        }
                        if (valid && predKeys.size == 1 && entries.isNotEmpty()) {
                            if (modIdForVisuals == null) {
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.h2.client-item-models",
                                        mf,
                                        1,
                                        "[NON_LOSSLESS_FEATURE] Range-dispatch item model overrides require a valid fabric.mod.json mod id matching [a-z0-9_.-]+ (got '${info.modId ?: "<missing>"}'); refusing to invent a fallback namespace.",
                                    )
                                )
                                continue
                            }
                            val predId = predKeys.single().let { if (it.contains(':')) it else "minecraft:$it" }
                            val defObj = buildJsonObject {
                                put("model", buildJsonObject {
                                    put("type", "minecraft:range_dispatch")
                                    put("property", "$modIdForVisuals:modporter_legacy_property")
                                    put("id", predId)
                                    put("fallback", buildJsonObject {
                                        put("type", "minecraft:model")
                                        put("model", fullModelId)
                                    })
                                    putJsonArray("entries") {
                                        for ((th, targetModel) in entries.sortedBy { it.first }) {
                                            add(buildJsonObject {
                                                put("threshold", th)
                                                put("model", buildJsonObject {
                                                    put("type", "minecraft:model")
                                                    put("model", targetModel)
                                                })
                                            })
                                        }
                                    }
                                })
                            }
                            val strippedModel = JsonObject(obj.filterKeys { it != "overrides" })
                            changes.add(Change(targetDef, 1, "Generate 26.1.2 client item range_dispatch definition from 1.21.1 model overrides", mf.fileName.toString(), "items/$itemName.json", Confidence.HIGH, "fabric.h2.client-item-models"))
                            changes.add(Change(mf, 1, "Remove obsolete 1.21.1 item model overrides migrated to items/$itemName.json", "overrides", "(migrated)", Confidence.HIGH, "fabric.h2.client-item-models"))
                            accepted.add("fabric.h2.client-item-models")
                            stage(targetDef, prettyJson.encodeToString(JsonObject.serializer(), defObj) + "\n")
                            stage(mf, prettyJson.encodeToString(JsonObject.serializer(), strippedModel) + "\n")
                        }
                    } else if (fullModelId !in overrideTargets) {
                        val defObj = buildJsonObject {
                            put("model", buildJsonObject {
                                put("type", "minecraft:model")
                                put("model", fullModelId)
                            })
                        }
                        changes.add(Change(targetDef, 1, "Generate 26.1.2 client item definition for $fullModelId", mf.fileName.toString(), "items/$itemName.json", Confidence.HIGH, "fabric.h2.client-item-models"))
                        accepted.add("fabric.h2.client-item-models")
                        stage(targetDef, prettyJson.encodeToString(JsonObject.serializer(), defObj) + "\n")
                    }
                }
            }
        }

        // 10. MC 1.21.1 -> 26.1.2 Vanilla recipe JSON ingredient format migration
        //     26.1.2 Ingredient.CODEC uses HolderSet strings ("minecraft:item", "#minecraft:tag", or ["id1", "id2"])
        //     instead of 1.21.1 {"item": "..."} / {"tag": "..."} objects.
        for (resRoot in info.resourceRoots) {
            val dataDir = resRoot.resolve("data")
            if (!Files.isDirectory(dataDir)) continue
            val nsDirs = Files.list(dataDir).use { s -> s.filter { Files.isDirectory(it) }.toList() }
            for (nsDir in nsDirs) {
                val recipeDir = nsDir.resolve("recipe")
                if (!Files.isDirectory(recipeDir)) continue
                val recipeFiles = Files.walk(recipeDir).use { s ->
                    s.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".json") }.toList()
                }
                for (rf in recipeFiles) {
                    val orig = runCatching { readStaged(rf) }.getOrNull() ?: continue
                    val parsedEl = runCatching { Json.parseToJsonElement(orig) }.getOrNull() as? JsonObject ?: continue
                    val migrated = migrateVanillaRecipeJson(parsedEl, rf, refusals) ?: continue
                    if (migrated != parsedEl) {
                        changes.add(Change(rf, 1, "Migrate 1.21.1 recipe JSON ingredients to 26.1.2 HolderSet format", rf.fileName.toString(), "26.1.2 recipe JSON", Confidence.HIGH, "fabric.h2.recipe-json"))
                        accepted.add("fabric.h2.recipe-json")
                        stage(rf, prettyJson.encodeToString(JsonObject.serializer(), migrated) + "\n")
                    }
                }
            }
        }

        // 10b. MC 1.21.1 -> 26.1.2 Vanilla item/block tag JSON renamed IDs (DataFixers v4541: minecraft:chain -> minecraft:iron_chain)
        for (resRoot in info.resourceRoots) {
            val dataDir = resRoot.resolve("data")
            if (!Files.isDirectory(dataDir)) continue
            val nsDirs = Files.list(dataDir).use { s -> s.filter { Files.isDirectory(it) }.toList() }
            for (nsDir in nsDirs) {
                for (sub in listOf("tags/item", "tags/block")) {
                    val tagDir = nsDir.resolve(sub)
                    if (!Files.isDirectory(tagDir)) continue
                    val tagFiles = Files.walk(tagDir).use { s ->
                        s.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".json") }.toList()
                    }
                    for (tf in tagFiles) {
                        val orig = runCatching { readStaged(tf) }.getOrNull() ?: continue
                        val parsedEl = runCatching { Json.parseToJsonElement(orig) }.getOrNull() as? JsonObject ?: continue
                        val values = parsedEl["values"] as? JsonArray ?: continue
                        var tagChanged = false
                        val newValues = buildJsonArray {
                            for (el in values) {
                                when {
                                    el is JsonPrimitive && el.isString && (el.content == "minecraft:chain" || el.content == "chain") -> {
                                        add(JsonPrimitive("minecraft:iron_chain"))
                                        tagChanged = true
                                    }
                                    el is JsonObject -> {
                                        val idEl = el["id"] as? JsonPrimitive
                                        if (idEl != null && idEl.isString && (idEl.content == "minecraft:chain" || idEl.content == "chain")) {
                                            add(JsonObject(el + ("id" to JsonPrimitive("minecraft:iron_chain"))))
                                            tagChanged = true
                                        } else {
                                            add(el)
                                        }
                                    }
                                    else -> add(el)
                                }
                            }
                        }
                        if (tagChanged) {
                            val migrated = JsonObject(parsedEl + ("values" to newValues))
                            changes.add(Change(tf, 1, "Update renamed 26.1.2 tag entry minecraft:chain -> minecraft:iron_chain", "minecraft:chain", "minecraft:iron_chain", Confidence.HIGH, "fabric.h2.tag-json"))
                            accepted.add("fabric.h2.tag-json")
                            stage(tf, prettyJson.encodeToString(JsonObject.serializer(), migrated) + "\n")
                        }
                    }
                }
            }
        }

        sdk.commitStagedPass(root, localWrites, localExecs, refusals.isNotEmpty(), write)
        return PassResult(name, changes, refusals = refusals, acceptedMatches = accepted, registeredRuleIds = registeredRuleIds)
    }

    // Rewrite only depends.minecraft. A range property may also be expanded into unrelated
    // resources or used by publishing tasks, which must keep their own values.
    private fun migrateMinecraftRangeTemplate(
        template: String,
        properties: String,
        build: String,
        manifest: Path,
        refusals: MutableList<RuleRefusal>,
    ): String {
        val key = Regex("""^\$\{([A-Za-z_]\w*)\}$""").matchEntire(template)?.groupValues?.get(1) ?: return template
        val definitions = Regex("""(?m)^[ \t]*$key(?:[ \t]*[=:][ \t]*|[ \t]+|$)([^\r\n]*)""")
            .findAll(properties).map { it.groupValues[1].trim() }.toList()
        val sourceRange = Regex("""(?:>=1\.21(?:\.[01])?\s+(?:<=1\.21\.1|<1\.21\.2)|1\.21\.[*x])""")
        if (definitions.none(sourceRange::matches)) return template
        // Accept the direct Groovy expand map only. Neither a same-named variable nor
        // a different resource's expand block proves the origin of this dependency.
        val matchingFiles = Regex("""\bfilesMatching\(\s*(['"])fabric\.mod\.json\1\s*\)""")
        val fileBlock = Regex(
            """(?m)^[ \t]*processResources\s*\{[^{}]*?^[ \t]*filesMatching\(\s*(['"])fabric\.mod\.json\1\s*\)\s*\{\s*expand\s+([^{}]+)}"""
        ).findAll(build).singleOrNull()
        val entry = Regex("""(['"])([A-Za-z_]\w*)\1\s*:\s*project\.([A-Za-z_]\w*)""")
        val bindings = fileBlock?.groupValues?.get(2)?.split(',')?.map { entry.matchEntire(it.trim()) }.orEmpty()
        val binding = bindings.filterNotNull().singleOrNull { it.groupValues[2] == key }
        if (definitions.size != 1 || matchingFiles.findAll(build).count() != 1 ||
            Regex("""\bexpand\b""").findAll(build).count() != 1 ||
            Regex("""(?m)^[ \t]*(?:(?:project\.)?ext\.|project\.)?$key\s*=""").containsMatchIn(build) ||
            bindings.any { it == null } || binding?.groupValues?.get(3) != key
        ) {
            refusals.add(RuleRefusal("fabric.h2.fabric-mod-json", manifest, 1,
                "Cannot prove a unique Minecraft range expansion for '$template' in fabric.mod.json."))
            return template
        }
        return "26.1.2"
    }

    private fun migrateVanillaRecipeJson(
        recipe: JsonObject,
        file: Path,
        refusals: MutableList<RuleRefusal>,
    ): JsonObject? {
        val rawType = (recipe["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val type = if (':' in rawType) rawType else "minecraft:$rawType"
        val mapKeys: List<String>
        val listKeys: List<String>
        val singleKeys: List<String>
        val optionalKeys: List<String>
        when (type) {
            "minecraft:crafting_shaped" -> {
                mapKeys = listOf("key"); listKeys = emptyList(); singleKeys = emptyList(); optionalKeys = emptyList()
            }
            "minecraft:crafting_shapeless" -> {
                mapKeys = emptyList(); listKeys = listOf("ingredients"); singleKeys = emptyList(); optionalKeys = emptyList()
            }
            "minecraft:smelting", "minecraft:blasting", "minecraft:smoking",
            "minecraft:campfire_cooking", "minecraft:stonecutting" -> {
                mapKeys = emptyList(); listKeys = emptyList(); singleKeys = listOf("ingredient"); optionalKeys = emptyList()
            }
            "minecraft:smithing_transform" -> {
                mapKeys = emptyList(); listKeys = emptyList(); singleKeys = listOf("base"); optionalKeys = listOf("template", "addition")
            }
            "minecraft:smithing_trim" -> {
                mapKeys = emptyList(); listKeys = emptyList(); singleKeys = listOf("template", "base", "addition"); optionalKeys = emptyList()
            }
            else -> return null
        }

        fun normalizeItemId(raw: String): String {
            val full = if (':' in raw) raw else "minecraft:$raw"
            return if (full == "minecraft:chain") "minecraft:iron_chain" else raw
        }

        fun normalizeTagId(raw: String): String {
            val clean = raw.removePrefix("#")
            return if (':' in clean) "#$clean" else "#minecraft:$clean"
        }

        fun migrateIngredient(el: kotlinx.serialization.json.JsonElement, fieldLabel: String): kotlinx.serialization.json.JsonElement? {
            return when (el) {
                is JsonPrimitive -> {
                    if (el.isString) {
                        val s = el.content
                        if (s.startsWith("#")) el else JsonPrimitive(normalizeItemId(s))
                    } else null
                }
                is JsonObject -> {
                    if (el.containsKey("fabric:type")) return el
                    val itemEl = el["item"] as? JsonPrimitive
                    val tagEl = el["tag"] as? JsonPrimitive
                    when {
                        el.keys == setOf("item") && itemEl != null && itemEl.isString ->
                            JsonPrimitive(normalizeItemId(itemEl.content))
                        el.keys == setOf("tag") && tagEl != null && tagEl.isString ->
                            JsonPrimitive(normalizeTagId(tagEl.content))
                        else -> {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h2.recipe-json",
                                    file,
                                    1,
                                    "[NON_LOSSLESS_FEATURE] Unsupported 1.21.1 recipe ingredient object in '$fieldLabel': $el",
                                )
                            )
                            null
                        }
                    }
                }
                is JsonArray -> {
                    if (el.isEmpty()) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h2.recipe-json",
                                file,
                                1,
                                "[NON_LOSSLESS_FEATURE] Empty ingredient array '[]' in '$fieldLabel' has no 26.1.2 HolderSet representation.",
                            )
                        )
                        return null
                    }
                    val migratedItems = mutableListOf<JsonPrimitive>()
                    for ((i, child) in el.withIndex()) {
                        val m = migrateIngredient(child, "$fieldLabel[$i]") as? JsonPrimitive ?: return null
                        migratedItems.add(m)
                    }
                    if (migratedItems.size == 1) return migratedItems.single()
                    if (migratedItems.any { it.content.startsWith("#") }) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h2.recipe-json",
                                file,
                                1,
                                "[NON_LOSSLESS_FEATURE] Multi-entry ingredient array containing tag reference in '$fieldLabel' cannot be represented as a vanilla 26.1.2 HolderSet list: $el",
                            )
                        )
                        return null
                    }
                    JsonArray(migratedItems)
                }
                else -> null
            }
        }

        val out = recipe.toMutableMap()
        var failed = false
        for (k in singleKeys) {
            val v = recipe[k] ?: continue
            val mv = migrateIngredient(v, k)
            if (mv == null) failed = true else out[k] = mv
        }
        for (k in optionalKeys) {
            val v = recipe[k] ?: continue
            if (v is JsonArray && v.isEmpty()) {
                out.remove(k)
            } else {
                val mv = migrateIngredient(v, k)
                if (mv == null) failed = true else out[k] = mv
            }
        }
        for (k in listKeys) {
            val arr = recipe[k] as? JsonArray ?: continue
            val newArr = mutableListOf<kotlinx.serialization.json.JsonElement>()
            for ((i, elem) in arr.withIndex()) {
                val mv = migrateIngredient(elem, "$k[$i]")
                if (mv == null) failed = true else newArr.add(mv)
            }
            if (!failed) out[k] = JsonArray(newArr)
        }
        for (k in mapKeys) {
            val mapObj = recipe[k] as? JsonObject ?: continue
            val newMap = linkedMapOf<String, kotlinx.serialization.json.JsonElement>()
            for ((sym, elem) in mapObj) {
                val mv = migrateIngredient(elem, "$k.$sym")
                if (mv == null) failed = true else newMap[sym] = mv
            }
            if (!failed) out[k] = JsonObject(newMap)
        }
        val resObj = recipe["result"] as? JsonObject
        val resId = (resObj?.get("id") as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (resObj != null && resId != null) {
            val normRes = normalizeItemId(resId)
            if (normRes != resId) {
                out["result"] = JsonObject(resObj + ("id" to JsonPrimitive(normRes)))
            }
        }
        return if (failed) null else JsonObject(out)
    }

    private fun braceDelta(line: String): Int {
        var delta = 0
        var inSingle = false
        var inDouble = false
        var escaped = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            if (escaped) {
                escaped = false
                i++
                continue
            }
            if (!inSingle && !inDouble && c == '/' && i + 1 < line.length && line[i + 1] == '/') break
            if (c == '\\' && (inSingle || inDouble)) {
                escaped = true
                i++
                continue
            }
            if (c == '\'' && !inDouble) inSingle = !inSingle
            else if (c == '"' && !inSingle) inDouble = !inDouble
            else if (!inSingle && !inDouble) {
                if (c == '{') delta++
                else if (c == '}') delta--
            }
            i++
        }
        return delta
    }

    private fun stripLegacyMixinBlocks(text: String): String {
        val nl = if (text.contains("\r\n")) "\r\n" else "\n"
        val trailingNl = text.endsWith("\n")
        val lines = text.split(Regex("""\r?\n""")).let { if (trailingNl && it.isNotEmpty() && it.last().isEmpty()) it.dropLast(1) else it }
        val out = mutableListOf<String>()
        val mixinHeaderRx = Regex("""^\s*mixin\s*\{.*""")
        var i = 0
        while (i < lines.size) {
            if (mixinHeaderRx.matches(lines[i])) {
                var depth = braceDelta(lines[i])
                var j = i + 1
                while (j < lines.size && depth > 0) {
                    depth += braceDelta(lines[j])
                    j++
                }
                val blockBody = lines.subList(i, j).joinToString("\n")
                if (blockBody.contains("useLegacyMixinAp") || blockBody.contains("defaultRefmapName")) {
                    i = j
                    continue
                }
            }
            out.add(lines[i])
            i++
        }
        // Clean up empty `loom { }` wrapper if removing `mixin { ... }` left it empty
        val collapsed = out.joinToString(nl).replace(Regex("""(?ms)\r?\n?^[ \t]*loom\s*\{\s*\}\s*$"""), "")
        return if (trailingNl && !collapsed.endsWith(nl)) "$collapsed$nl" else collapsed
    }

    private fun stripMappingsDeclarations(text: String): String {
        val nl = if (text.contains("\r\n")) "\r\n" else "\n"
        val trailingNl = text.endsWith("\n")
        val lines = text.split(Regex("""\r?\n""")).let { if (trailingNl && it.isNotEmpty() && it.last().isEmpty()) it.dropLast(1) else it }
        val out = mutableListOf<String>()
        var skipDepth = 0
        val startRx = Regex("""^\s*mappings(?:\s*\(|\s+).*""")
        for (line in lines) {
            if (skipDepth > 0) {
                skipDepth += braceDelta(line)
                continue
            }
            if (startRx.matches(line)) {
                val d = braceDelta(line)
                if (d > 0) skipDepth = d
                continue
            }
            out.add(line)
        }
        val rendered = out.joinToString(nl)
        return if (trailingNl) "$rendered$nl" else rendered
    }

    private fun upgradeIndentedJavaCompatibility(text: String, isKts: Boolean, targetJava: Int): String {
        val nl = if (text.contains("\r\n")) "\r\n" else "\n"
        val trailingNl = text.endsWith("\n")
        val lines = text.split(Regex("""\r?\n""")).let { if (trailingNl && it.isNotEmpty() && it.last().isEmpty()) it.dropLast(1) else it }
        val out = mutableListOf<String>()
        var depth = 0
        var javaBlockStartDepth: Int? = null
        val javaStartRx = Regex("""^\s*java\s*\{""")
        val compatRx = Regex("""^([ \t]+)(sourceCompatibility|targetCompatibility)\s*=\s*JavaVersion\.VERSION_(?:17|21)\s*$""")
        for (line in lines) {
            val prevDepth = depth
            if (javaBlockStartDepth == null && prevDepth == 0 && javaStartRx.containsMatchIn(line)) {
                javaBlockStartDepth = prevDepth
            }
            val inJavaBlock = javaBlockStartDepth != null
            val m = compatRx.matchEntire(line)
            if (m != null) {
                val indent = m.groupValues[1]
                val key = m.groupValues[2]
                val prefix = if (!isKts && !inJavaBlock) "project.java." else ""
                out.add("$indent$prefix$key = JavaVersion.VERSION_$targetJava")
            } else {
                out.add(line)
            }
            depth += braceDelta(line)
            if (javaBlockStartDepth != null && depth <= javaBlockStartDepth) {
                javaBlockStartDepth = null
            }
        }
        val rendered = out.joinToString(nl)
        return if (trailingNl) "$rendered$nl" else rendered
    }

    private data class RemapPlan(val text: String, val producer: String)

    private fun migrateTopLevelRemapJarBlocks(text: String): RemapPlan? {
        if (!Regex("""\bremap(?:Sources)?Jar\b""").containsMatchIn(text)) return RemapPlan(text, "jar")
        val nl = if (text.contains("\r\n")) "\r\n" else "\n"
        val trailingNl = text.endsWith("\n")
        val lines = text.split(Regex("""\r?\n""")).let { if (trailingNl && it.isNotEmpty() && it.last().isEmpty()) it.dropLast(1) else it }
        val startRx = Regex("""^([ \t]*)(remapJar|remapSourcesJar)\s*\{\s*$""")
        val inputRx = Regex("""\b(?:inputFile|input)\b\s*(?:[.=({]|\w)""")
        val archivePath = Regex("""(?:inputFile|input)\s*=\s*file\(\s*(shadowJar|jar)\.archivePath\s*\)""")
        val archiveFile = Regex("""(?:inputFile|input)(?:\s*=\s*(shadowJar|jar)\.archiveFile|\.set\(\s*(shadowJar|jar)\.archiveFile\s*\))""")
        val dependency = Regex("""(?:dependsOn|mustRunAfter)(?:\s*\(\s*(\w+)\s*\)|\s+(\w+))""")
        var producer = "jar"
        var mainBlocks = 0
        var outerDepth = 0
        val out = mutableListOf<String>()
        var i = 0
        while (i < lines.size) {
            val m = startRx.matchEntire(lines[i])
            if (m == null) {
                outerDepth += braceDelta(lines[i])
                out.add(lines[i])
                i++
                continue
            }
            val indent = m.groupValues[1]
            val taskName = m.groupValues[2]
            if (taskName == "remapJar") mainBlocks++
            var depth = braceDelta(lines[i])
            var j = i + 1
            val body = mutableListOf<String>()
            while (j < lines.size && depth > 0) {
                depth += braceDelta(lines[j])
                if (depth > 0) body.add(lines[j])
                j++
            }
            val meaningful = body.map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("//") }
            val inputs = meaningful.filter { inputRx.containsMatchIn(it) }
            val isArchiveOnly = meaningful.isNotEmpty() && meaningful.all { stmt ->
                Regex("""^(?:archiveFileName|archiveBaseName|archiveAppendix|archiveClassifier|archiveVersion|duplicatesStrategy|destinationDirectory|from)\b""").containsMatchIn(stmt)
            }
            when {
                inputs.isNotEmpty() -> {
                    // A nested, repeated or computed selection cannot establish one producer for all consumers.
                    if (taskName != "remapJar" || outerDepth != 0 || depth != 0 || lines[j - 1].trim() != "}" ||
                        mainBlocks != 1 || inputs.size != 1 || "/*" in text || "'''" in text || "\"\"\"" in text
                    ) return null
                    val input = inputs.single()
                    val match = archivePath.matchEntire(input) ?: archiveFile.matchEntire(input) ?: return null
                    producer = match.groupValues.drop(1).single { it.isNotEmpty() }
                    val retained = mutableListOf<String>()
                    for (line in body) {
                        val stmt = line.trim()
                        if (stmt == input) continue
                        if (stmt.isNotEmpty() && !stmt.startsWith("//")) {
                            val dep = dependency.matchEntire(stmt) ?: return null
                            val task = dep.groupValues.drop(1).single { it.isNotEmpty() }
                            if (task == producer) continue // The producer itself cannot depend on or run after itself.
                            if (task == taskName) return null
                        }
                        retained.add(line)
                    }
                    if (retained.isNotEmpty()) {
                        out.add("$indent$producer {")
                        out.addAll(retained)
                        out.add("$indent}")
                    }
                    out.add("$indent" + "assemble.dependsOn($producer)")
                }
                isArchiveOnly -> {
                    val targetTask = if (taskName == "remapJar") "jar" else "sourcesJar"
                    out.add("$indent$targetTask {")
                    out.addAll(body)
                    out.add("$indent}")
                }
                meaningful.any { dependency.matches(it) } -> return null
                else -> {
                    for (k in i until j) out.add(lines[k])
                }
            }
            i = j
        }
        val rendered = out.joinToString(nl)
        // Never rewrite consumers to jar when another DSL form still configures an input.
        if (rendered.lineSequence().any { inputRx.containsMatchIn(it.substringBefore("//")) } ||
            (producer != "jar" && mainBlocks != 1)
        ) return null
        return RemapPlan(if (trailingNl) "$rendered$nl" else rendered, producer)
    }
}
