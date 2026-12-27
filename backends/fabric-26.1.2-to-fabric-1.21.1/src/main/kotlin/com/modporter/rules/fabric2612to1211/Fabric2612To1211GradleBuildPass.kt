package com.modporter.rules.fabric2612to1211

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import com.modporter.core.pipeline.ProjectFiles
import com.modporter.core.pipeline.TransactionalPass

/**
 * Backports unobfuscated Fabric 26.1.2 Gradle/Loom/resources to Yarn-mapped Fabric 1.21.1
 * (Gradle 9.7.0, net.fabricmc.fabric-loom-remap 1.18.2, Java 21, Loader >=0.18.4).
 * Explicitly refuses non-unobfuscated / custom-mapped 26.1.2 projects (e.g. modern-yarn)
 * and missing target SDK dependency versions.
 */
internal class Fabric2612To1211GradleBuildPass(
    private val sdk: Fabric2612To1211SdkContext,
) : ProjectScopedPass, TransactionalPass {
    override val name = "Fabric 26.1.2 -> 1.21.1 Gradle & Resources"
    override val order = 10
    override val migratesBuildRoot = true

    // Edits live only for this invocation. A refusal must stop the subsequent Java pass.
    override fun finishProject(projectDir: Path) = Unit

    override val registeredRuleIds = setOf(
        "fabric.b2612.gradle-wrapper",
        "fabric.b2612.loom-plugin",
        "fabric.b2612.java-release",
        "fabric.b2612.mappings-restore",
        "fabric.b2612.mod-configs",
        "fabric.b2612.mixin-legacy-ap",
        "fabric.b2612.gradle-properties",
        "fabric.b2612.dependency-coord",
        "fabric.b2612.fabric-mod-json",
        "fabric.b2612.mixin-compat-level",
        "fabric.b2612.pack-mcmeta",
        "fabric.b2612.access-widener-remap",
        "fabric.b2612.datapack-attribute-ids",
    )

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private val prettyJson = Json { prettyPrint = true; prettyPrintIndent = "  " }

    companion object {
        const val TARGET_GRADLE_VERSION = "9.7.0"
        const val TARGET_GRADLE_SHA256 = "84fbba45c7f4c64abc77460e1c00f541e9f960e3c7ed2538f1ede19eacd873ae"
        const val TARGET_LOOM_PLUGIN = "net.fabricmc.fabric-loom-remap"
        const val TARGET_LOOM_VERSION = "1.18.2"
        const val TARGET_JAVA = 21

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

        private val MOD_GROUP_PREFIXES = listOf(
            "net.fabricmc:fabric-loader:",
            "net.fabricmc.fabric-api:",
            "com.terraformersmc:modmenu:",
            "me.shedaniel.cloth:cloth-config-fabric:",
            "me.shedaniel:RoughlyEnoughItems-fabric:",
            "mezz.jei:jei-26.1.2-fabric:",
            "mezz.jei:jei-1.21.1-fabric:",
        )

        private val DEP_MOD_BY_COORD = listOf(
            "mezz.jei:jei-26.1.2-fabric:" to ("jei" to "mezz.jei:jei-1.21.1-fabric"),
            "me.shedaniel:RoughlyEnoughItems-fabric:" to ("roughlyenoughitems" to "me.shedaniel:RoughlyEnoughItems-fabric"),
            "com.terraformersmc:modmenu:" to ("modmenu" to "com.terraformersmc:modmenu"),
            "me.shedaniel.cloth:cloth-config-fabric:" to ("cloth-config" to "me.shedaniel.cloth:cloth-config-fabric"),
            "net.fabricmc.fabric-api:fabric-api:" to ("fabric-api" to "net.fabricmc.fabric-api:fabric-api"),
            "net.fabricmc:fabric-loader:" to ("fabricloader" to "net.fabricmc:fabric-loader"),
        )

        /**
         * Complete MC 1.21.1 prefixed vanilla attribute registry IDs verified directly from
         * `net.minecraft.entity.attribute.EntityAttributes` in `minecraft-1.21.1-yarn.jar`.
         * MC 1.21.2..26.1.2 dropped the `generic.` / `player.` / `zombie.` prefixes.
         */
        private val VANILLA_ATTRIBUTE_2612_TO_1211 = mapOf(
            "armor" to "generic.armor",
            "armor_toughness" to "generic.armor_toughness",
            "attack_damage" to "generic.attack_damage",
            "attack_knockback" to "generic.attack_knockback",
            "attack_speed" to "generic.attack_speed",
            "block_break_speed" to "player.block_break_speed",
            "block_interaction_range" to "player.block_interaction_range",
            "burning_time" to "generic.burning_time",
            "entity_interaction_range" to "player.entity_interaction_range",
            "explosion_knockback_resistance" to "generic.explosion_knockback_resistance",
            "fall_damage_multiplier" to "generic.fall_damage_multiplier",
            "flying_speed" to "generic.flying_speed",
            "follow_range" to "generic.follow_range",
            "gravity" to "generic.gravity",
            "jump_strength" to "generic.jump_strength",
            "knockback_resistance" to "generic.knockback_resistance",
            "luck" to "generic.luck",
            "max_absorption" to "generic.max_absorption",
            "max_health" to "generic.max_health",
            "mining_efficiency" to "player.mining_efficiency",
            "movement_efficiency" to "generic.movement_efficiency",
            "movement_speed" to "generic.movement_speed",
            "oxygen_bonus" to "generic.oxygen_bonus",
            "safe_fall_distance" to "generic.safe_fall_distance",
            "scale" to "generic.scale",
            "sneaking_speed" to "player.sneaking_speed",
            "spawn_reinforcements" to "zombie.spawn_reinforcements",
            "step_height" to "generic.step_height",
            "submerged_mining_speed" to "player.submerged_mining_speed",
            "sweeping_damage_ratio" to "player.sweeping_damage_ratio",
            "water_movement_efficiency" to "generic.water_movement_efficiency",
        )

        private val UNSUPPORTED_2612_ATTRIBUTES = setOf(
            "camera_distance",
            "tempt_range",
            "waypoint_transmit_range",
            "waypoint_receive_range",
        )

        private val ATTRIBUTE_DATAPACK_DIRS = setOf(
            "enchantment",
            "loot_table",
            "item_modifier",
            "recipe",
            "predicate",
            "advancement",
        )
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric2612To1211ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@26.1.2" &&
            context.target.platform == "fabric@1.21.1" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)
    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric2612To1211ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val pending = linkedMapOf<Path, String>()
        val execution = RuleExecution()
        val targetYarn = sdk.targetYarnVersion
        if (targetYarn == null) {
            execution.match("fabric.b2612.mappings-restore", root.resolve("build.gradle"), 1)
                .refuse("[MISSING_TARGET_SDK] Require one verified target Yarn v2 mapping artifact.")
            return execution.recordIn(PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds))
        }
        try {
            sdk.validateSdk()
        } catch (_: IllegalArgumentException) {
            execution.match("fabric.b2612.dependency-coord", root.resolve("build.gradle"), 1)
                .refuse("[MISSING_TARGET_SDK] Unverified or ambiguous Fabric SDK identities.")
            return execution.recordIn(PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds))
        }

        // Fail closed on non-unobfuscated / custom-mapped 26.1.2 inputs (e.g. fabric-loom-remap + modern-yarn)
        if (info.sourceMappingMode == Fabric2612To1211ProjectLayout.SourceMappingMode.NON_UNOBFUSCATED_CUSTOM_MAPPINGS) {
            val bf = info.buildGradlePath ?: root.resolve("build.gradle")
            execution.match("fabric.b2612.loom-plugin", bf, 1).refuse(
                "[UNSUPPORTED_LOADER_API] Source 26.1.2 project declares custom mappings or fabric-loom-remap instead of unobfuscated net.fabricmc.fabric-loom; refusing to mix mapping namespaces."
            )
            return execution.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        }

        // 1. gradle-wrapper.properties -> Gradle 9.7.0 (pinned SHA-256)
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
                changes.add(Change(wrapperProps, 1, "Switch Gradle wrapper to $TARGET_GRADLE_VERSION (pinned SHA-256) for Loom-remap $TARGET_LOOM_VERSION", "gradle-wrapper.properties (26.1.2)", "gradle-$TARGET_GRADLE_VERSION-bin.zip", Confidence.HIGH, "fabric.b2612.gradle-wrapper"))
                execution.match("fabric.b2612.gradle-wrapper", wrapperProps, 1).accept()
                pending[wrapperProps] = updated
            }
        }

        // 2. gradle.properties -> minecraft_version=1.21.1, yarn_mappings, loom_version, target loader/fabric_api/mod versions
        val buildFile = info.buildGradlePath
        val origBuildText = info.buildGradleText ?: ""
        val dynamicDepModByProp = try {
            com.modporter.core.pipeline.DependencyProperties.bind(root, info.buildGradlePath,
                DEP_MOD_BY_COORD.associate { it.first to it.second.first }, DEP_MOD_BY_PROP, info.properties)
        } catch (_: IllegalArgumentException) {
            execution.match("fabric.b2612.gradle-properties", root.resolve("gradle.properties"), 1)
                .refuse("[AMBIGUOUS_TARGET] Conflicting, missing or opaque dependency property consumers.")
            return execution.recordIn(PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds))
        }
        val propsFile = root.resolve("gradle.properties")
        if (propsFile.isRegularFile()) {
            val orig = propsFile.readText()
            val nl = if (orig.contains("\r\n")) "\r\n" else "\n"
            val outLines = mutableListOf<String>()
            var changed = false
            var sawYarn = false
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
                if (key == "yarn_mappings") {
                    sawYarn = true
                    if (oldVal != targetYarn) {
                        outLines.add("$indent$key$sep$targetYarn")
                        changes.add(Change(propsFile, idx + 1, "Update yarn_mappings to target 1.21.1 lock", "$key=$oldVal", "$key=$targetYarn", Confidence.HIGH, "fabric.b2612.gradle-properties"))
                        execution.match("fabric.b2612.gradle-properties", propsFile, idx + 1).accept()
                        changed = true
                    } else {
                        outLines.add(line)
                    }
                    continue
                }
                val newVal: String? = when (key) {
                    "minecraft_version", "minecraftVersion" -> "1.21.1"
                    "loom_version", "loomVersion" -> TARGET_LOOM_VERSION
                    "java_version", "javaVersion", "target_java_version" -> if (oldVal == "25") TARGET_JAVA.toString() else null
                    else -> {
                        val modId = dynamicDepModByProp[key]
                        if (modId != null) {
                            sdk.targetModsById[modId]?.version ?: run {
                                execution.match("fabric.b2612.gradle-properties", propsFile, idx + 1).refuse(
                                    "[MISSING_TARGET_SDK] Missing target 1.21.1 SDK JAR for property '$key' (mod id '$modId')."
                                )
                                null
                            }
                        } else null
                    }
                }
                if (newVal != null && newVal != oldVal) {
                    outLines.add("$indent$key$sep$newVal")
                    changes.add(Change(propsFile, idx + 1, "Update gradle.properties '$key' from 1.21.1 SDK lock", "$key=$oldVal", "$key=$newVal", Confidence.HIGH, "fabric.b2612.gradle-properties"))
                    execution.match("fabric.b2612.gradle-properties", propsFile, idx + 1).accept()
                    changed = true
                } else {
                    outLines.add(line)
                }
            }
            if (!sawYarn) {
                val mcIdx = outLines.indexOfFirst { it.trimStart().startsWith("minecraft_version") || it.trimStart().startsWith("minecraftVersion") }
                val insertAt = if (mcIdx >= 0) mcIdx + 1 else outLines.size
                outLines.add(insertAt, "yarn_mappings=$targetYarn")
                changes.add(Change(propsFile, insertAt + 1, "Restore yarn_mappings=$targetYarn for Yarn 1.21.1", "(absent)", "yarn_mappings=$targetYarn", Confidence.HIGH, "fabric.b2612.gradle-properties"))
                execution.match("fabric.b2612.gradle-properties", propsFile, insertAt + 1).accept()
                changed = true
            }
            if (changed) pending[propsFile] = outLines.joinToString(nl)
        }

        // 3. build.gradle(.kts) -> net.fabricmc.fabric-loom-remap 1.18.2, Java 21, Yarn mappings, mod*, legacy mixin AP
        if (buildFile != null && buildFile.isRegularFile()) {
            val orig = origBuildText
            var updated = orig
            val nl = if (updated.contains("\r\n")) "\r\n" else "\n"

            val loomGroovyRx = Regex("""id\s+(['"])(?:net\.fabricmc\.fabric-loom(?:-remap)?|fabric-loom)\1\s+version\s+(['"])[^'"]+\2""")
            val loomKtsRx = Regex("""id\s*\(\s*"(?:net\.fabricmc\.fabric-loom(?:-remap)?|fabric-loom)"\s*\)\s+version\s+"[^"]+"""")
            val loomVersionlessGroovyRx = Regex("""(?m)^([ \t]*)id\s+(['"])(?:net\.fabricmc\.fabric-loom|fabric-loom)\2([ \t]*)$""")
            val loomVersionlessKtsRx = Regex("""(?m)^([ \t]*)id\s*\(\s*"(?:net\.fabricmc\.fabric-loom|fabric-loom)"\s*\)([ \t]*)$""")
            if (info.isKotlinDsl && loomKtsRx.containsMatchIn(updated)) {
                val before = loomKtsRx.find(updated)!!.value
                val rep = """id("$TARGET_LOOM_PLUGIN") version "$TARGET_LOOM_VERSION""""
                if (before != rep) {
                    updated = loomKtsRx.replace(updated, rep)
                    changes.add(Change(buildFile, 1, "Switch to $TARGET_LOOM_PLUGIN $TARGET_LOOM_VERSION for remapped 1.21.1", before, rep, Confidence.HIGH, "fabric.b2612.loom-plugin"))
                    execution.match("fabric.b2612.loom-plugin", buildFile, 1).accept()
                }
            } else if (info.isKotlinDsl && loomVersionlessKtsRx.containsMatchIn(updated)) {
                val before = loomVersionlessKtsRx.find(updated)!!.value.trim()
                val rep = """id("$TARGET_LOOM_PLUGIN")"""
                updated = loomVersionlessKtsRx.replace(updated) { m -> "${m.groupValues[1]}$rep${m.groupValues[2]}" }
                changes.add(Change(buildFile, 1, "Switch versionless Loom plugin ID to $TARGET_LOOM_PLUGIN for remapped 1.21.1", before, rep, Confidence.HIGH, "fabric.b2612.loom-plugin"))
                execution.match("fabric.b2612.loom-plugin", buildFile, 1).accept()
            } else if (loomGroovyRx.containsMatchIn(updated)) {
                val before = loomGroovyRx.find(updated)!!.value
                val rep = "id '$TARGET_LOOM_PLUGIN' version '$TARGET_LOOM_VERSION'"
                if (before != rep) {
                    updated = loomGroovyRx.replace(updated, rep)
                    changes.add(Change(buildFile, 1, "Switch to $TARGET_LOOM_PLUGIN $TARGET_LOOM_VERSION for remapped 1.21.1", before, rep, Confidence.HIGH, "fabric.b2612.loom-plugin"))
                    execution.match("fabric.b2612.loom-plugin", buildFile, 1).accept()
                }
            } else if (loomVersionlessGroovyRx.containsMatchIn(updated)) {
                val before = loomVersionlessGroovyRx.find(updated)!!.value.trim()
                val rep = "id '$TARGET_LOOM_PLUGIN'"
                updated = loomVersionlessGroovyRx.replace(updated) { m -> "${m.groupValues[1]}$rep${m.groupValues[3]}" }
                changes.add(Change(buildFile, 1, "Switch versionless Loom plugin ID to $TARGET_LOOM_PLUGIN for remapped 1.21.1", before, rep, Confidence.HIGH, "fabric.b2612.loom-plugin"))
                execution.match("fabric.b2612.loom-plugin", buildFile, 1).accept()
            }

            for ((rx, rep) in listOf(
                Regex("""(?m)^sourceCompatibility\s*=\s*JavaVersion\.VERSION_25""") to "java.sourceCompatibility = JavaVersion.VERSION_$TARGET_JAVA",
                Regex("""(?m)^targetCompatibility\s*=\s*JavaVersion\.VERSION_25""") to "java.targetCompatibility = JavaVersion.VERSION_$TARGET_JAVA",
                Regex("""java\.sourceCompatibility\s*=\s*JavaVersion\.VERSION_25""") to "java.sourceCompatibility = JavaVersion.VERSION_$TARGET_JAVA",
                Regex("""java\.targetCompatibility\s*=\s*JavaVersion\.VERSION_25""") to "java.targetCompatibility = JavaVersion.VERSION_$TARGET_JAVA",
                Regex("""JavaLanguageVersion\.of\(\s*25\s*\)""") to "JavaLanguageVersion.of($TARGET_JAVA)",
                Regex("""options\.release\s*=\s*25\b""") to "options.release = $TARGET_JAVA",
                Regex("""options\.release\.set\(\s*25\s*\)""") to "options.release.set($TARGET_JAVA)",
                Regex("""\btargetJavaVersion\s*=\s*25\b""") to "targetJavaVersion = $TARGET_JAVA",
            )) {
                if (rx.containsMatchIn(updated)) {
                    val before = rx.find(updated)!!.value
                    updated = rx.replace(updated, rep)
                    changes.add(Change(buildFile, 1, "Set Java release to $TARGET_JAVA for Fabric 1.21.1", before.trim(), rep.trim(), Confidence.HIGH, "fabric.b2612.java-release"))
                    execution.match("fabric.b2612.java-release", buildFile, 1).accept()
                }
            }
            for ((rx, key) in listOf(
                Regex("""(?m)^([ \t]+)sourceCompatibility\s*=\s*JavaVersion\.VERSION_25""") to "sourceCompatibility",
                Regex("""(?m)^([ \t]+)targetCompatibility\s*=\s*JavaVersion\.VERSION_25""") to "targetCompatibility",
            )) {
                if (rx.containsMatchIn(updated)) {
                    val before = rx.find(updated)!!.value.trim()
                    updated = rx.replace(updated) { m -> "${m.groupValues[1]}$key = JavaVersion.VERSION_$TARGET_JAVA" }
                    changes.add(Change(buildFile, 1, "Set Java release to $TARGET_JAVA for Fabric 1.21.1", before, "$key = JavaVersion.VERSION_$TARGET_JAVA", Confidence.HIGH, "fabric.b2612.java-release"))
                    execution.match("fabric.b2612.java-release", buildFile, 1).accept()
                }
            }

            // Restore Yarn mappings line right after minecraft dependency when missing
            val hasMappings = Regex("""(?m)^\s*mappings(?:\s+|\s*\()""").containsMatchIn(updated)
            if (!hasMappings) {
                val mcDepRx = Regex("""(?m)^([ \t]*)minecraft\s*(?:\(\s*)?['"]com\.mojang:minecraft:[^'"]+['"]\s*\)?.*$""")
                val m = mcDepRx.find(updated)
                if (m != null) {
                    val indent = m.groupValues[1]
                    val yarnDep = if (info.isKotlinDsl) {
                        "${indent}mappings(\"net.fabricmc:yarn:$targetYarn:v2\")"
                    } else if (propsFile.isRegularFile()) {
                        "${indent}mappings \"net.fabricmc:yarn:\${project.yarn_mappings}:v2\""
                    } else {
                        "${indent}mappings \"net.fabricmc:yarn:$targetYarn:v2\""
                    }
                    updated = updated.replaceRange(m.range, "${m.value}$nl$yarnDep")
                    changes.add(Change(buildFile, 1, "Restore Yarn mappings dependency for Fabric 1.21.1", "(no mappings)", yarnDep.trim(), Confidence.HIGH, "fabric.b2612.mappings-restore"))
                    execution.match("fabric.b2612.mappings-restore", buildFile, 1).accept()
                }
            }

            // Promote ONLY known Fabric/mod coordinates or fabricApi.module(...) calls back to mod* configurations
            val depCoordRx = Regex("""^([ \t]*)(implementation|api|compileOnly|runtimeOnly)(\s*(?:\(\s*)?['"]([^'"]+)['"].*)$""")
            val depFabricApiModRx = Regex("""^([ \t]*)(implementation|api|compileOnly|runtimeOnly)(\s*(?:\(\s*)?(?:include\s*\(\s*)?fabricApi\.module\s*\(.*)$""")
            val buildLines = updated.split(Regex("""\r?\n""")).toMutableList()
            var modCfgChanged = false
            for (i in buildLines.indices) {
                val line = buildLines[i]
                val lm = depCoordRx.matchEntire(line)
                if (lm != null) {
                    val coord = lm.groupValues[4]
                    if (MOD_GROUP_PREFIXES.any { coord.startsWith(it) }) {
                        val modCfg = "mod" + lm.groupValues[2].replaceFirstChar { it.uppercaseChar() }
                        buildLines[i] = "${lm.groupValues[1]}$modCfg${lm.groupValues[3]}"
                        modCfgChanged = true
                        continue
                    }
                }
                val fm = depFabricApiModRx.matchEntire(line)
                if (fm != null) {
                    val modCfg = "mod" + fm.groupValues[2].replaceFirstChar { it.uppercaseChar() }
                    buildLines[i] = "${fm.groupValues[1]}$modCfg${fm.groupValues[3]}"
                    modCfgChanged = true
                }
            }
            if (modCfgChanged) {
                updated = buildLines.joinToString(nl)
                changes.add(Change(buildFile, 1, "Restore Loom mod* configurations for known Fabric mod dependencies", "implementation/api/...", "modImplementation/modApi/...", Confidence.HIGH, "fabric.b2612.mod-configs"))
                execution.match("fabric.b2612.mod-configs", buildFile, 1).accept()
            }

            // Retarget versioned Maven coordinates (e.g., jei-26.1.2-fabric -> jei-1.21.1-fabric)
            for ((oldPrefix, modPair) in DEP_MOD_BY_COORD) {
                val (modId, newGroupArt) = modPair
                val coordRx = Regex("""(['"])${Regex.escape(oldPrefix)}([^'"]+)\1""")
                for (m in coordRx.findAll(updated).toList()) {
                    val oldVer = m.groupValues[2]
                    if (oldVer.startsWith("\${") || oldVer.startsWith("\$")) {
                        if (newGroupArt != oldPrefix.removeSuffix(":")) {
                            val rep = "${m.groupValues[1]}$newGroupArt:$oldVer${m.groupValues[1]}"
                            updated = updated.replace(m.value, rep)
                            changes.add(Change(buildFile, 1, "Retarget Maven coordinate for $modId to 1.21.1", m.value, rep, Confidence.HIGH, "fabric.b2612.dependency-coord"))
                            execution.match("fabric.b2612.dependency-coord", buildFile, 1).accept()
                        }
                        continue
                    }
                    val tgt = sdk.targetModsById[modId]
                    if (tgt == null) {
                        execution.match("fabric.b2612.dependency-coord", buildFile, 1).refuse(
                            "[MISSING_TARGET_SDK] Missing target 1.21.1 SDK JAR for hardcoded dependency '${m.value}' (mod id '$modId')."
                        )
                        continue
                    }
                    val rep = "${m.groupValues[1]}$newGroupArt:${tgt.version}${m.groupValues[1]}"
                    if (rep != m.value) {
                        updated = updated.replace(m.value, rep)
                        changes.add(Change(buildFile, 1, "Update dependency coordinate for $modId from 1.21.1 SDK lock", m.value, rep, Confidence.HIGH, "fabric.b2612.dependency-coord"))
                        execution.match("fabric.b2612.dependency-coord", buildFile, 1).accept()
                    }
                }
            }

            // Refuse opaque 26.1.2 maven.modrinth:* coordinates when SDK lock is active (cannot safely keep 26.1.2 JARs on 1.21.1)
            if (sdk.targetModsById.isNotEmpty()) {
                val modrinthDepRx = Regex("""(?m)^[ \t]*(?:modImplementation|modApi|modCompileOnly|modRuntimeOnly|implementation|api|compileOnly|runtimeOnly)\s*(?:\(\s*)?['"](maven\.modrinth:[^'"]+)['"]""")
                for (m in modrinthDepRx.findAll(updated)) {
                    execution.match("fabric.b2612.dependency-coord", buildFile, 1).refuse(
                        "[MISSING_TARGET_SDK] Opaque Modrinth Maven coordinate '${m.groupValues[1]}' pins a 26.1.2 artifact with no verified 1.21.1 coordinate in the SDK lock."
                    )
                }
            }

            // Enable Loom legacy Mixin AP + default refmap when project declares mixins (required for remapped Yarn 1.21.1!)
            if (info.mixinDeclarations.isNotEmpty() && !updated.contains("useLegacyMixinAp")) {
                val archiveBase = info.properties["archives_base_name"]?.takeIf { it.isNotBlank() }
                    ?: info.modId?.takeIf { it.isNotBlank() }
                if (archiveBase == null || !Regex("""[A-Za-z0-9_.-]+""").matches(archiveBase)) {
                    execution.match("fabric.b2612.mixin-legacy-ap", buildFile, 1).refuse(
                        "[NON_LOSSLESS_FEATURE] Mixins are declared but neither 'archives_base_name' in gradle.properties nor a valid 'id' in fabric.mod.json is present; refusing to guess defaultRefmapName."
                    )
                } else {
                    val refmapBlock = "${nl}loom {${nl}\tmixin {${nl}\t\tuseLegacyMixinAp.set(true)${nl}\t\tdefaultRefmapName.set(\"$archiveBase-refmap.json\")${nl}\t}${nl}}${nl}"
                    updated = updated.trimEnd() + nl + refmapBlock
                    changes.add(
                        Change(
                            buildFile,
                            1,
                            "Enable Loom legacy Mixin AP and default refmap for remapped Yarn 1.21.1 mixins",
                            "(no loom.mixin block)",
                            "loom { mixin { useLegacyMixinAp.set(true); defaultRefmapName.set(\"$archiveBase-refmap.json\") } }",
                            Confidence.HIGH,
                            "fabric.b2612.mixin-legacy-ap",
                        )
                    )
                    execution.match("fabric.b2612.mixin-legacy-ap", buildFile, 1).accept()
                }
            }

            if (updated != orig) pending[buildFile] = updated
        }

        // 3b. settings.gradle(.kts) -> rewrite net.fabricmc.fabric-loom plugin ID to fabric-loom-remap
        // Note: Maven artifact stays net.fabricmc:fabric-loom:<ver> (it hosts both plugin IDs).
        for (settingsName in listOf("settings.gradle", "settings.gradle.kts")) {
            val settingsFile = root.resolve(settingsName)
            if (!settingsFile.isRegularFile()) continue
            val origSettings = settingsFile.readText()
            val updatedSettings = Regex("""(['"])net\.fabricmc\.fabric-loom\1""").replace(origSettings) { m ->
                "${m.groupValues[1]}$TARGET_LOOM_PLUGIN${m.groupValues[1]}"
            }
            if (updatedSettings != origSettings) {
                changes.add(
                    Change(
                        settingsFile,
                        1,
                        "Switch pluginManagement Loom plugin ID in $settingsName to $TARGET_LOOM_PLUGIN",
                        "net.fabricmc.fabric-loom",
                        TARGET_LOOM_PLUGIN,
                        Confidence.HIGH,
                        "fabric.b2612.loom-plugin",
                    )
                )
                execution.match("fabric.b2612.loom-plugin", settingsFile, 1).accept()
                pending[settingsFile] = updatedSettings
            }
        }

        // 4. fabric.mod.json depends: fabricloader, minecraft, java
        val fmj = info.fabricModJson
        if (fmj != null && fmj.isRegularFile()) {
            val orig = fmj.readText()
            val obj = Json.parseToJsonElement(orig).jsonObject.toMutableMap()
            val deps = (obj["depends"] as? JsonObject)?.toMutableMap()
            if (deps != null) {
                var fmjChanged = false
                for ((id, sourceVersion, targetVersion) in listOf(
                    Triple("minecraft", "26.1.2", "1.21.1"),
                    Triple("java", "25", TARGET_JAVA.toString()),
                    Triple("fabricloader", "0.19.5", sdk.targetModsById.getValue("fabricloader").version),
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
                        execution.match("fabric.b2612.fabric-mod-json", fmj, 1)
                            .refuse("[NON_LOSSLESS_FEATURE] Cannot preserve the $id version predicate.")
                    } else if (mapped != raw) {
                        deps[id] = JsonPrimitive(mapped)
                        fmjChanged = true
                    }
                }
                if (fmjChanged) {
                    obj["depends"] = JsonObject(deps)
                    val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n"
                    changes.add(Change(fmj, 1, "Update fabric.mod.json depends (fabricloader, minecraft, java) for 1.21.1", "fabric.mod.json (26.1.2)", "fabric.mod.json (1.21.1)", Confidence.HIGH, "fabric.b2612.fabric-mod-json"))
                    execution.match("fabric.b2612.fabric-mod-json", fmj, 1).accept()
                    pending[fmj] = rendered
                }
            }
        }

        // 5. *.mixins.json compatibilityLevel -> JAVA_21
        for (decl in info.mixinDeclarations) {
            val cfgPath = decl.configPath ?: continue
            if (!cfgPath.isRegularFile()) continue
            val obj = Json.parseToJsonElement(cfgPath.readText()).jsonObject.toMutableMap()
            val oldCompat = obj["compatibilityLevel"]?.jsonPrimitive?.content
            if (oldCompat == "JAVA_25") {
                obj["compatibilityLevel"] = JsonPrimitive("JAVA_21")
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n"
                changes.add(Change(cfgPath, 1, "Update mixin config compatibilityLevel from JAVA_25 to JAVA_21", "JAVA_25", "JAVA_21", Confidence.HIGH, "fabric.b2612.mixin-compat-level"))
                execution.match("fabric.b2612.mixin-compat-level", cfgPath, 1).accept()
                pending[cfgPath] = rendered
            }
        }

        // 6. pack.mcmeta min_format/max_format [84,0]/[101,1] -> pack_format 34/48 + supported_formats
        val hasAssets = info.resourceRoots.any { Files.isDirectory(it.resolve("assets")) }
        val hasData = info.resourceRoots.any { Files.isDirectory(it.resolve("data")) }
        for (resRoot in info.resourceRoots) {
            val metadata = resRoot.resolve("pack.mcmeta")
            if (!metadata.isRegularFile()) continue
            val document = try {
                Json.parseToJsonElement(metadata.readText()).jsonObject
            } catch (_: Exception) {
                execution.match("fabric.b2612.pack-mcmeta", metadata, 1).refuse("[NON_LOSSLESS_FEATURE] Invalid pack.mcmeta JSON: invalid input")
                continue
            }
            if ("overlays" in document) {
                execution.match("fabric.b2612.pack-mcmeta", metadata, 1).refuse("[NON_LOSSLESS_FEATURE] Pack overlays require separately backported format contracts")
                continue
            }
            val pack = document["pack"] as? JsonObject
            if (pack == null) {
                execution.match("fabric.b2612.pack-mcmeta", metadata, 1).refuse("[NON_LOSSLESS_FEATURE] Missing 'pack' object in pack.mcmeta")
                continue
            }
            val basePack = pack.filterKeys { it !in setOf("pack_format", "supported_formats", "min_format", "max_format") }
            val updatedPackFields = when {
                hasAssets && !hasData -> basePack + ("pack_format" to JsonPrimitive(34))
                hasData && !hasAssets -> basePack + ("pack_format" to JsonPrimitive(48))
                else -> basePack + mapOf(
                    "pack_format" to JsonPrimitive(48),
                    "supported_formats" to buildJsonObject {
                        put("min_inclusive", JsonPrimitive(34))
                        put("max_inclusive", JsonPrimitive(48))
                    },
                )
            }
            val migrated = JsonObject(document + ("pack" to JsonObject(updatedPackFields)))
            if (migrated != document) {
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), migrated) + "\n"
                val afterFmt = if (hasAssets && !hasData) "34" else if (hasData && !hasAssets) "48" else "48 [34..48]"
                changes.add(Change(metadata, 1, "Backport pack.mcmeta format for Minecraft 1.21.1 ($afterFmt)", "pack.mcmeta (26.1.2)", "pack_format=$afterFmt", Confidence.HIGH, "fabric.b2612.pack-mcmeta"))
                execution.match("fabric.b2612.pack-mcmeta", metadata, 1).accept()
                pending[metadata] = rendered
            }
        }

        // 7. Remap official-namespace *.classtweaker / *.accesswidener files to Yarn 'named' namespace via SDK MappingTable
        val table = sdk.mappingTable
        for (resRoot in info.resourceRoots) {
            if (!Files.isDirectory(resRoot)) continue
            val awFiles = Files.walk(resRoot).use { s ->
                s.filter {
                    Files.isRegularFile(it) && (
                        it.fileName.toString().endsWith(".classtweaker") ||
                            it.fileName.toString().endsWith(".accesswidener")
                        )
                }.sorted().toList()
            }
            for (awFile in awFiles) {
                remapAccessWidenerOrClassTweaker(awFile, table, pending, changes, execution)
            }
        }

        // 8. Backport MC 26.1.2 unprefixed vanilla entity attribute IDs in datapack JSON to MC 1.21.1 prefixed IDs
        for (resRoot in info.resourceRoots) {
            val dataDir = resRoot.resolve("data")
            if (!Files.isDirectory(dataDir)) continue
            val jsonFiles = Files.walk(dataDir).use { s ->
                s.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".json") }.sorted().toList()
            }
            for (jf in jsonFiles) {
                val relParts = dataDir.relativize(jf).map { it.toString() }
                if (relParts.size < 3 || relParts[1] !in ATTRIBUTE_DATAPACK_DIRS) continue
                backportDatapackAttributeIds(jf, relParts[1], pending, changes, execution)
            }
        }

        val result = execution.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        if (result.errorCount != 0) return result.copy(changes = emptyList(), acceptedMatches = emptyList())
        if (write) ProjectFiles.replace(root, pending.mapValues { it.value.toByteArray() })
        return result
    }

    private fun remapAccessWidenerOrClassTweaker(
        awFile: Path,
        table: Fabric2612To1211MappingTable,
        pending: MutableMap<Path, String>,
        changes: MutableList<Change>,
        execution: RuleExecution,
    ) {
        val orig = awFile.readText()
        val nl = if (orig.contains("\r\n")) "\r\n" else "\n"
        val lines = orig.split(Regex("""\r?\n"""))
        val headerIdx = lines.indexOfFirst { it.isNotBlank() && !it.trimStart().startsWith("#") }
        val headerTokens = lines.getOrNull(headerIdx)?.substringBefore('#')?.trim()?.split(Regex("""\s+""")).orEmpty()
        if (headerTokens.size != 3 || headerTokens[0] !in setOf("accessWidener", "classTweaker") ||
            headerTokens[1] !in (if (headerTokens[0] == "classTweaker") setOf("v1") else setOf("v1", "v2"))) {
            execution.match("fabric.b2612.access-widener-remap", awFile, maxOf(1, headerIdx + 1))
                .refuse("[NON_LOSSLESS_FEATURE] Malformed or unsupported widener header.")
            return
        }
        val formatKind = headerTokens[0]
        val formatVer = headerTokens[1]
        val ns = headerTokens[2]
        if (ns == "named" || ns == "intermediary") return
        if (ns != "official") {
            execution.match("fabric.b2612.access-widener-remap", awFile, headerIdx + 1).refuse(
                "[UNSUPPORTED_LOADER_API] Unsupported access widener / class tweaker namespace '$ns' in ${awFile.fileName}."
            )
            return
        }

        val outLines = lines.toMutableList()
        outLines[headerIdx] = "$formatKind\t$formatVer\tnamed"
        var failed = false
        for (i in (headerIdx + 1) until lines.size) {
            val raw = lines[i]
            val noComment = raw.substringBefore('#').trim()
            if (noComment.isEmpty()) continue
            val tok = noComment.split(Regex("""\s+"""))
            val access = tok[0]
            if (access !in setOf("accessible", "extendable", "mutable", "transitive-accessible", "transitive-extendable", "transitive-mutable")) {
                execution.match("fabric.b2612.access-widener-remap", awFile, i + 1).refuse(
                    "[NON_LOSSLESS_FEATURE] Unsupported $formatKind directive '$access' in ${awFile.fileName}:${i + 1}."
                )
                failed = true
                continue
            }
            if (tok.size < 3) {
                execution.match("fabric.b2612.access-widener-remap", awFile, i + 1).refuse(
                    "[NON_LOSSLESS_FEATURE] Malformed $formatKind entry '$noComment' in ${awFile.fileName}:${i + 1}."
                )
                failed = true
                continue
            }
            val kind = tok[1]
            val ownerInternal = tok[2]
            val ownerDot = ownerInternal.replace('/', '.').replace('$', '.')
            val mappedOwnerDot = when {
                ownerDot in table.mojToYarnClass -> table.mojToYarnClass[ownerDot]!!
                ownerDot.startsWith("net.minecraft.") || ownerDot.startsWith("com.mojang.blaze3d.") -> {
                    if (table.targetClasses.isNotEmpty() && ownerDot in table.targetClasses) ownerDot
                    else {
                        execution.match("fabric.b2612.access-widener-remap", awFile, i + 1).refuse(
                            "[MISSING_TARGET_SDK] Cannot map $formatKind class '$ownerInternal' to Fabric 1.21.1 Yarn."
                        )
                        failed = true
                        continue
                    }
                }
                else -> ownerDot
            }
            val mappedOwnerInternal = table.toJvmInternalName(mappedOwnerDot, ownerInternal)
            if (mappedOwnerDot !in table.targetClasses || tok.size != (if (kind == "class") 3 else 5)) {
                execution.match("fabric.b2612.access-widener-remap", awFile, i + 1)
                    .refuse("[MISSING_TARGET_SDK] Invalid widener entry or missing target owner.")
                failed = true
                continue
            }
            when (kind) {
                "class" -> {
                    outLines[i] = "$access\tclass\t$mappedOwnerInternal"
                }
                "field" -> {
                    if (tok.size < 5) {
                        execution.match("fabric.b2612.access-widener-remap", awFile, i + 1).refuse(
                            "[NON_LOSSLESS_FEATURE] Malformed $formatKind field entry '$noComment' in ${awFile.fileName}:${i + 1}."
                        )
                        failed = true
                        continue
                    }
                    val fieldName = tok[3]
                    val fieldDesc = tok[4]
                    val mappedField = when (val res = table.lookupField(ownerDot, fieldName)) {
                        is Fabric2612To1211MappingTable.MemberLookup.Renamed -> res.yarnName
                        is Fabric2612To1211MappingTable.MemberLookup.Unchanged -> fieldName
                        is Fabric2612To1211MappingTable.MemberLookup.Ambiguous -> {
                            execution.match("fabric.b2612.access-widener-remap", awFile, i + 1).refuse(
                                "[AMBIGUOUS_TARGET] Ambiguous Yarn field mapping for '$ownerDot.$fieldName' in ${awFile.fileName}:${i + 1}."
                            )
                            failed = true
                            continue
                        }
                        is Fabric2612To1211MappingTable.MemberLookup.NotFound -> {
                            if (ownerDot.startsWith("net.minecraft.") || ownerDot.startsWith("com.mojang.blaze3d.")) {
                                execution.match("fabric.b2612.access-widener-remap", awFile, i + 1).refuse(
                                    "[MISSING_TARGET_SDK] No Yarn 1.21.1 field mapping found for '$ownerDot.$fieldName' in ${awFile.fileName}:${i + 1}."
                                )
                                failed = true
                                continue
                            } else fieldName
                        }
                    }
                    val mappedDesc = table.remapDescriptorString(fieldDesc)
                    if (Triple(mappedOwnerInternal, mappedField, mappedDesc) !in table.targetMembers) {
                        execution.match("fabric.b2612.access-widener-remap", awFile, i + 1)
                            .refuse("[MISSING_TARGET_SDK] Missing exact target field descriptor.")
                        failed = true
                        continue
                    }
                    outLines[i] = "$access\tfield\t$mappedOwnerInternal\t$mappedField\t$mappedDesc"
                }
                "method" -> {
                    if (tok.size < 5) {
                        execution.match("fabric.b2612.access-widener-remap", awFile, i + 1).refuse(
                            "[NON_LOSSLESS_FEATURE] Malformed $formatKind method entry '$noComment' in ${awFile.fileName}:${i + 1}."
                        )
                        failed = true
                        continue
                    }
                    val methodName = tok[3]
                    val methodDesc = tok[4]
                    val mappedMethod = if (methodName == "<init>") methodName
                        else table.mojMethodExactDesc[Triple(ownerDot, methodName, methodDesc)]
                    val mappedDesc = table.remapDescriptorString(methodDesc)
                    if (!methodDescriptor.matches(methodDesc) || mappedMethod == null ||
                        Triple(mappedOwnerInternal, mappedMethod, mappedDesc) !in table.targetMembers) {
                        execution.match("fabric.b2612.access-widener-remap", awFile, i + 1)
                            .refuse("[MISSING_TARGET_SDK] Missing exact widener method mapping or target descriptor.")
                        failed = true
                        continue
                    }
                    outLines[i] = "$access\tmethod\t$mappedOwnerInternal\t$mappedMethod\t$mappedDesc"
                }
                else -> {
                    execution.match("fabric.b2612.access-widener-remap", awFile, i + 1).refuse(
                        "[NON_LOSSLESS_FEATURE] Unsupported $formatKind target kind '$kind' in ${awFile.fileName}:${i + 1}."
                    )
                    failed = true
                }
            }
        }
        if (!failed) {
            val rendered = outLines.joinToString(nl)
            changes.add(
                Change(
                    awFile,
                    headerIdx + 1,
                    "Remap $formatKind from official to Fabric 1.21.1 Yarn named namespace",
                    "$formatKind $formatVer official",
                    "$formatKind $formatVer named",
                    Confidence.HIGH,
                    "fabric.b2612.access-widener-remap",
                )
            )
            execution.match("fabric.b2612.access-widener-remap", awFile, headerIdx + 1).accept()
            pending[awFile] = rendered
        }
    }

    private val fieldDescriptor = """\[{0,255}(?:[BCDFIJSZ]|L[^.;\[/\s]+(?:/[^.;\[/\s]+)*;)"""
    private val methodDescriptor = Regex("""\((?:$fieldDescriptor)*\)(?:V|$fieldDescriptor)""")

    private fun backportDatapackAttributeIds(
        jsonFile: Path,
        codec: String,
        pending: MutableMap<Path, String>,
        changes: MutableList<Change>,
        execution: RuleExecution,
    ) {
        val orig = jsonFile.readText()
        val parsed = try {
            Json.parseToJsonElement(orig)
        } catch (_: IllegalArgumentException) {
            execution.match("fabric.b2612.datapack-attribute-ids", jsonFile, 1).refuse(
                "[NON_LOSSLESS_FEATURE] Cannot verify attribute IDs in malformed datapack JSON."
            )
            return
        }
        val rewrites = mutableListOf<Pair<String, String>>()
        val unsupported = mutableListOf<String>()

        // Only the enchantment attribute-effect codec owns this field. Never descend into custom JSON.
        if (codec != "enchantment") return
        val document = parsed as? JsonObject
        val effects = document?.get("effects") as? JsonObject
        val key = effects?.keys?.singleOrNull { it == "minecraft:attributes" || it == "attributes" }
        if (document == null || "attribute" in document || "effects" in document && effects == null ||
            effects != null && key == null && effects.keys.any { it in setOf("attributes", "minecraft:attributes") }) {
            execution.match("fabric.b2612.datapack-attribute-ids", jsonFile, 1)
                .refuse("[NON_LOSSLESS_FEATURE] Ambiguous enchantment attribute codec.")
            return
        }
        if (effects == null || key == null) return
        val entries = effects[key] as? JsonArray
        if (entries == null || entries.any { ((it as? JsonObject)?.get("attribute") as? JsonPrimitive)?.isString != true }) {
            execution.match("fabric.b2612.datapack-attribute-ids", jsonFile, 1)
                .refuse("[NON_LOSSLESS_FEATURE] Invalid enchantment attribute effect.")
            return
        }
        val converted = JsonArray(entries.map { entry ->
            val effect = entry.jsonObject
            val raw = effect.getValue("attribute").jsonPrimitive.content
            val bare = raw.removePrefix("minecraft:")
            val mapped = VANILLA_ATTRIBUTE_2612_TO_1211[bare]
            if (bare in UNSUPPORTED_2612_ATTRIBUTES) unsupported.add(raw)
            if (mapped == null) effect else {
                val target = if (raw.startsWith("minecraft:")) "minecraft:$mapped" else mapped
                rewrites.add(raw to target)
                JsonObject(effect + ("attribute" to JsonPrimitive(target)))
            }
        })
        val updated = JsonObject(document + ("effects" to JsonObject(effects + (key to converted))))
        if (unsupported.isNotEmpty()) {
            for (u in unsupported.distinct()) {
                execution.match("fabric.b2612.datapack-attribute-ids", jsonFile, 1).refuse(
                    "[NON_LOSSLESS_FEATURE] Datapack references 26.1.2-only vanilla entity attribute '$u' which does not exist in Minecraft 1.21.1."
                )
            }
            return
        }
        if (rewrites.isNotEmpty()) {
            val rendered = prettyJson.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), updated) + "\n"
            val summaryBefore = rewrites.joinToString(", ") { it.first }
            val summaryAfter = rewrites.joinToString(", ") { it.second }
            changes.add(
                Change(
                    jsonFile,
                    1,
                    "Backport MC 26.1.2 vanilla attribute ID(s) to MC 1.21.1 prefixed registry ID(s)",
                    summaryBefore,
                    summaryAfter,
                    Confidence.HIGH,
                    "fabric.b2612.datapack-attribute-ids",
                )
            )
            execution.match("fabric.b2612.datapack-attribute-ids", jsonFile, 1).accept()
            pending[jsonFile] = rendered
        }
    }
}
