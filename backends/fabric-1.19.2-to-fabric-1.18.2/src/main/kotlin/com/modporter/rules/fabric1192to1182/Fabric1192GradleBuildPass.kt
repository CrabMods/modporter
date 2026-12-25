package com.modporter.rules.fabric1192to1182

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.file.Path
import kotlin.io.path.isRegularFile

/**
 * Backports a Yarn Fabric 1.19.2 Gradle build (Java 17) to Yarn Fabric 1.18.2
 * (Gradle 8.10.2, Fabric Loom 1.8.13, Java 17), preserving user sourceSets,
 * publishing, excludes, and fail-closing on missing target SDKs or Mojang mappings.
 */
internal class Fabric1192GradleBuildPass(
    private val sdk: Fabric1192SdkContext,
) : Pass {
    override val name = "Fabric 1.19.2 -> 1.18.2 Gradle Build"
    override val order = 10
    override val migratesBuildRoot = true

    override val registeredRuleIds = setOf(
        "fabric.1192.gradle-wrapper",
        "fabric.1192.loom-plugin",
        "fabric.1192.java-release",
        "fabric.1192.gradle-properties",
        "fabric.1192.dependency-coord",
    )

    companion object {
        const val TARGET_GRADLE_VERSION = "8.10.2"
        const val TARGET_GRADLE_SHA256 = "31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26"
        const val TARGET_LOOM_PLUGIN = "fabric-loom"
        const val TARGET_LOOM_VERSION = "1.8.13"
        const val TARGET_JAVA = 17

        private val DEP_MOD_BY_PROP = mapOf(
            "fabric_version" to "fabric-api",
            "fabric_api_version" to "fabric-api",
            "loader_version" to "fabricloader",
            "fabric_loader_version" to "fabricloader",
            "modmenu_version" to "modmenu",
            "cloth_version" to "cloth-config",
            "jei_version" to "jei",
            "rei_version" to "roughlyenoughitems",
        )

        private val DEP_MOD_BY_COORD = listOf(
            "net.fabricmc.fabric-api:fabric-api:" to ("fabric-api" to "net.fabricmc.fabric-api:fabric-api"),
            "net.fabricmc:fabric-loader:" to ("fabricloader" to "net.fabricmc:fabric-loader"),
            "mezz.jei:jei-1.19.2-fabric:" to ("jei" to "mezz.jei:jei-1.18.2-fabric"),
            "com.terraformersmc:modmenu:" to ("modmenu" to "com.terraformersmc:modmenu"),
            "me.shedaniel.cloth:cloth-config-fabric:" to ("cloth-config" to "me.shedaniel.cloth:cloth-config-fabric"),
            "me.shedaniel:RoughlyEnoughItems-fabric:" to ("roughlyenoughitems" to "me.shedaniel:RoughlyEnoughItems-fabric"),
        )
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric1192ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.19.2" &&
            context.target.platform == "fabric@1.18.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric1192ProjectLayout.inspect(root, sdk::readEffectiveText)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val accepted = mutableListOf<String>()
        val pendingWrites = linkedMapOf<Path, String>()

        if (info.mappingMode == Fabric1192ProjectLayout.MappingMode.AMBIGUOUS) {
            refusals.add(
                RuleRefusal(
                    "fabric.1192.loom-plugin",
                    root.resolve(if (info.isKotlinDsl) "build.gradle.kts" else "build.gradle"),
                    1,
                    "[AMBIGUOUS_TARGET] Ambiguous mapping configuration: both Yarn and officialMojangMappings declared."
                )
            )
            sdk.recordRefusal()
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }
        if (info.mappingMode == Fabric1192ProjectLayout.MappingMode.OFFICIAL) {
            refusals.add(
                RuleRefusal(
                    "fabric.1192.loom-plugin",
                    root.resolve(if (info.isKotlinDsl) "build.gradle.kts" else "build.gradle"),
                    1,
                    "[UNSUPPORTED_LOADER_API] This Yarn Fabric backend does not accept official Mojang-mapped Fabric 1.19.2 projects."
                )
            )
            sdk.recordRefusal()
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }

        // 1. gradle-wrapper.properties
        val wrapperProps = root.resolve("gradle/wrapper/gradle-wrapper.properties")
        if (wrapperProps.isRegularFile()) {
            val orig = sdk.readEffectiveText(wrapperProps)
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
                        "fabric.1192.gradle-wrapper",
                    )
                )
                accepted.add("fabric.1192.gradle-wrapper")
                pendingWrites[wrapperProps.toAbsolutePath().normalize()] = updated
            }
        }

        // 2. gradle.properties
        val propsFile = root.resolve("gradle.properties")
        if (propsFile.isRegularFile()) {
            val orig = sdk.readEffectiveText(propsFile)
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
                    "minecraft_version", "mc_version" -> "1.18.2"
                    "yarn_mappings", "yarn_version" -> sdk.targetYarnVersion
                    "loom_version" -> TARGET_LOOM_VERSION
                    else -> {
                        val modId = DEP_MOD_BY_PROP[key]
                        if (modId != null) {
                            sdk.targetModsById[modId]?.version
                                ?: run {
                                    if (sdk.sdkPair != null) {
                                        refusals.add(
                                            RuleRefusal(
                                                "fabric.1192.gradle-properties",
                                                propsFile,
                                                i + 1,
                                                "[MISSING_TARGET_SDK] Missing target 1.18.2 SDK JAR for property '$key' (mod id '$modId')."
                                            )
                                        )
                                    }
                                    null
                                }
                        } else null
                    }
                }
                if (newVal != null && newVal != oldVal) {
                    updatedLines[i] = "$indent$key$sep$newVal"
                    changes.add(
                        Change(
                            propsFile,
                            i + 1,
                            "Update gradle.properties '$key' from target 1.18.2 SDK lock",
                            "$key=$oldVal",
                            "$key=$newVal",
                            Confidence.HIGH,
                            "fabric.1192.gradle-properties",
                        )
                    )
                    accepted.add("fabric.1192.gradle-properties")
                    changed = true
                }
            }
            if (changed) pendingWrites[propsFile.toAbsolutePath().normalize()] = updatedLines.joinToString(nl)
        }

        // 3. build.gradle / build.gradle.kts
        val buildFile = root.resolve(if (info.isKotlinDsl) "build.gradle.kts" else "build.gradle")
        if (buildFile.isRegularFile()) {
            val orig = sdk.readEffectiveText(buildFile)
            var updated = orig

            val loomRegex = if (info.isKotlinDsl) {
                Regex("""id\s*\(\s*(['"])fabric-loom\1\s*\)\s+version\s+(['"])[^'"]+\2""")
            } else {
                Regex("""id\s+(['"])fabric-loom\1\s+version\s+(['"])[^'"]+\2""")
            }
            val targetLoomDecl = if (info.isKotlinDsl) {
                """id("$TARGET_LOOM_PLUGIN") version "$TARGET_LOOM_VERSION""""
            } else {
                "id '$TARGET_LOOM_PLUGIN' version '$TARGET_LOOM_VERSION'"
            }
            if (loomRegex.containsMatchIn(updated)) {
                val before = loomRegex.find(updated)!!.value
                val replaced = loomRegex.replace(updated, targetLoomDecl)
                if (replaced != updated) {
                    changes.add(Change(buildFile, 1, "Pin Fabric Loom plugin to $TARGET_LOOM_PLUGIN $TARGET_LOOM_VERSION", before, targetLoomDecl, Confidence.HIGH, "fabric.1192.loom-plugin"))
                    accepted.add("fabric.1192.loom-plugin")
                    updated = replaced
                }
            }

            val quiltflowerRegex = Regex("""(?m)^[ \t]*id\s*\(?\s*['"]io\.github\.juuxel\.loom-quiltflower['"]\s*\)?\s+version\s*\(?\s*['"][^'"]+['"]\s*\)?[ \t]*\r?\n?""")
            if (quiltflowerRegex.containsMatchIn(updated)) {
                val before = quiltflowerRegex.find(updated)!!.value.trim()
                updated = quiltflowerRegex.replace(updated, "")
                changes.add(Change(buildFile, 1, "Remove obsolete dev-only loom-quiltflower plugin", before, "(removed)", Confidence.HIGH, "fabric.1192.loom-plugin"))
                accepted.add("fabric.1192.loom-plugin")
            }

            val hasIdeaBlock = Regex("""(?m)^[ \t]*idea\s*\{""").containsMatchIn(updated)
            val hasIdeaPlugin = Regex("""id\s*\(?\s*['"]idea['"]\s*\)?|apply\s+plugin\s*:\s*['"]idea['"]""").containsMatchIn(updated)
            if (hasIdeaBlock && !hasIdeaPlugin) {
                val pluginsOpen = Regex("""(?m)^([ \t]*plugins\s*\{[ \t]*\r?\n)""").find(updated)
                val ideaDecl = if (info.isKotlinDsl) "    idea\n" else "    id 'idea'\n"
                val replaced = if (pluginsOpen != null) {
                    updated.replaceRange(pluginsOpen.range.last + 1, pluginsOpen.range.last + 1, ideaDecl)
                } else if (!info.isKotlinDsl) {
                    "apply plugin: 'idea'\n$updated"
                } else updated
                if (replaced != updated) {
                    updated = replaced
                    changes.add(Change(buildFile, 1, "Apply Gradle 'idea' plugin explicitly for Loom $TARGET_LOOM_VERSION", "idea { ... }", ideaDecl.trim(), Confidence.HIGH, "fabric.1192.loom-plugin"))
                    accepted.add("fabric.1192.loom-plugin")
                }
            }

            val javaUpdates = listOf(
                Regex("""JavaVersion\.VERSION_(?:8|1_8|11|16)\b""") to "JavaVersion.VERSION_$TARGET_JAVA",
                Regex("""options\.release\s*=\s*(?:8|11|16)\b""") to "options.release = $TARGET_JAVA",
            )
            for ((rx, rep) in javaUpdates) {
                if (rx.containsMatchIn(updated)) {
                    val before = rx.find(updated)!!.value
                    updated = rx.replace(updated, rep)
                    changes.add(Change(buildFile, 1, "Ensure Java release $TARGET_JAVA for Fabric 1.18.2", before, rep, Confidence.HIGH, "fabric.1192.java-release"))
                    accepted.add("fabric.1192.java-release")
                }
            }

            for ((oldPrefix, modPair) in DEP_MOD_BY_COORD) {
                val (modId, newGroupArt) = modPair
                val coordRegex = Regex("""(['"])${Regex.escape(oldPrefix)}([^'"]+)\1""")
                for (m in coordRegex.findAll(updated).toList()) {
                    val oldVer = m.groupValues[2]
                    if (oldVer.startsWith("\${")) {
                        if (newGroupArt != oldPrefix.removeSuffix(":")) {
                            val replacement = "${m.groupValues[1]}$newGroupArt:$oldVer${m.groupValues[1]}"
                            updated = updated.replace(m.value, replacement)
                            changes.add(Change(buildFile, 1, "Retarget Maven artifact coordinate for $modId to 1.18.2", m.value, replacement, Confidence.HIGH, "fabric.1192.dependency-coord"))
                            accepted.add("fabric.1192.dependency-coord")
                        }
                        continue
                    }
                    val targetMod = sdk.targetModsById[modId]
                    if (targetMod == null) {
                        if (sdk.sdkPair != null) {
                            refusals.add(RuleRefusal("fabric.1192.dependency-coord", buildFile, 1, "[MISSING_TARGET_SDK] Missing target 1.18.2 SDK JAR for dependency coordinate '$oldPrefix$oldVer' (mod id '$modId')."))
                        }
                        continue
                    }
                    val replacement = "${m.groupValues[1]}$newGroupArt:${targetMod.version}${m.groupValues[1]}"
                    if (replacement != m.value) {
                        updated = updated.replace(m.value, replacement)
                        changes.add(Change(buildFile, 1, "Update hardcoded dependency coordinate for $modId from target 1.18.2 SDK lock", m.value, replacement, Confidence.HIGH, "fabric.1192.dependency-coord"))
                        accepted.add("fabric.1192.dependency-coord")
                    }
                }
            }

            val cmdV2ModuleRx = Regex("""fabricApi\.module\s*\(\s*(['"])fabric-command-api-v2\1""")
            if (cmdV2ModuleRx.containsMatchIn(updated)) {
                val m = cmdV2ModuleRx.find(updated)!!
                val q = m.groupValues[1]
                val rep = "fabricApi.module(${q}fabric-command-api-v1$q"
                updated = cmdV2ModuleRx.replace(updated, rep)
                changes.add(Change(buildFile, 1, "Backport split Fabric API module fabric-command-api-v2 to fabric-command-api-v1", m.value, rep, Confidence.HIGH, "fabric.1192.dependency-coord"))
                accepted.add("fabric.1192.dependency-coord")
            }

            val lootV2ModuleRx = Regex("""fabricApi\.module\s*\(\s*(['"])fabric-loot-api-v2\1""")
            if (lootV2ModuleRx.containsMatchIn(updated)) {
                refusals.add(
                    RuleRefusal(
                        "fabric.1192.dependency-coord",
                        buildFile,
                        1,
                        "[NON_LOSSLESS_FEATURE] Split Fabric API module 'fabric-loot-api-v2' does not exist in Fabric API 1.18.2."
                    )
                )
            }

            val deprecatedClassifierRx = Regex("""(?m)^([ \t]*)classifier\s*=\s*(.+)$""")
            if (deprecatedClassifierRx.containsMatchIn(updated)) {
                val m = deprecatedClassifierRx.find(updated)!!
                val replaced = deprecatedClassifierRx.replace(updated) { mr -> "${mr.groupValues[1]}archiveClassifier = ${mr.groupValues[2]}" }
                if (replaced != updated) {
                    updated = replaced
                    changes.add(Change(buildFile, 1, "Update Gradle 7 removed Jar.classifier property to archiveClassifier for Gradle $TARGET_GRADLE_VERSION", m.value.trim(), "archiveClassifier = ${m.groupValues[2].trim()}", Confidence.HIGH, "fabric.1192.gradle-wrapper"))
                    accepted.add("fabric.1192.gradle-wrapper")
                }
            }

            val mcCoord = Regex("""(['"])com\.mojang:minecraft:1\.19\.2\1""")
            if (mcCoord.containsMatchIn(updated)) {
                val m = mcCoord.find(updated)!!
                val q = m.groupValues[1]
                val rep = "${q}com.mojang:minecraft:1.18.2$q"
                updated = mcCoord.replace(updated, rep)
                changes.add(Change(buildFile, 1, "Update hardcoded Minecraft dependency to 1.18.2", m.value, rep, Confidence.HIGH, "fabric.1192.dependency-coord"))
                accepted.add("fabric.1192.dependency-coord")
            }
            val yarnVer = sdk.targetYarnVersion
            if (yarnVer != null) {
                val yarnCoord = Regex("""(['"])net\.fabricmc:yarn:1\.19\.2\+build\.\d+(:v2)?\1""")
                if (yarnCoord.containsMatchIn(updated)) {
                    val m = yarnCoord.find(updated)!!
                    val q = m.groupValues[1]
                    val v2 = m.groupValues[2]
                    val rep = "${q}net.fabricmc:yarn:$yarnVer$v2$q"
                    updated = yarnCoord.replace(updated, rep)
                    changes.add(Change(buildFile, 1, "Update hardcoded Yarn mappings coordinate to $yarnVer", m.value, rep, Confidence.HIGH, "fabric.1192.dependency-coord"))
                    accepted.add("fabric.1192.dependency-coord")
                }
            }

            if (updated != orig) pendingWrites[buildFile.toAbsolutePath().normalize()] = updated
        }

        if (refusals.isNotEmpty()) {
            sdk.recordRefusal()
        } else if (!sdk.hasPriorRefusal) {
            for ((p, content) in pendingWrites) sdk.stageWrite(p, content)
            if (write && !sdk.deferFlush) sdk.flushStagedWrites()
        }

        return PassResult(name, changes, refusals = refusals, acceptedMatches = accepted, registeredRuleIds = registeredRuleIds)
    }
}
