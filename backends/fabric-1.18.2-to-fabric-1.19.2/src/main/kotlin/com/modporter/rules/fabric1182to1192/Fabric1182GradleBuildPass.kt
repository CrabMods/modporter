package com.modporter.rules.fabric1182to1192

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Migrates a Yarn Fabric 1.18.2 Gradle build (Java 17) to Yarn Fabric 1.19.2
 * (Gradle 8.10.2, Fabric Loom 1.8.13, Java 17), preserving sourceSets,
 * publishing, excludes, LICENSE packaging, and optional integrations.
 */
internal class Fabric1182GradleBuildPass(
    private val sdk: Fabric1182SdkContext,
) : Pass {
    override val name = "Fabric 1.18.2 -> 1.19.2 Gradle Build"
    override val order = 10
    override val migratesBuildRoot = true

    override val registeredRuleIds = setOf(
        "fabric.1182.gradle-wrapper",
        "fabric.1182.loom-plugin",
        "fabric.1182.java-release",
        "fabric.1182.gradle-properties",
        "fabric.1182.dependency-coord",
    )

    companion object {
        const val TARGET_GRADLE_VERSION = "8.10.2"
        const val TARGET_GRADLE_SHA256 = "31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26"
        const val TARGET_LOOM_PLUGIN = "fabric-loom"
        const val TARGET_LOOM_VERSION = "1.8.13"
        const val TARGET_JAVA = 17

        /** Maps Gradle property keys used by Fabric projects to fabric.mod.json mod IDs. */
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

        /** Maps Maven group:artifact prefixes to (fabric.mod.json id, target group:artifact). */
        private val DEP_MOD_BY_COORD = listOf(
            "net.fabricmc.fabric-api:fabric-api:" to ("fabric-api" to "net.fabricmc.fabric-api:fabric-api"),
            "net.fabricmc:fabric-loader:" to ("fabricloader" to "net.fabricmc:fabric-loader"),
            "mezz.jei:jei-1.18.2-fabric:" to ("jei" to "mezz.jei:jei-1.19.2-fabric"),
            "com.terraformersmc:modmenu:" to ("modmenu" to "com.terraformersmc:modmenu"),
            "me.shedaniel.cloth:cloth-config-fabric:" to ("cloth-config" to "me.shedaniel.cloth:cloth-config-fabric"),
            "me.shedaniel:RoughlyEnoughItems-fabric:" to ("roughlyenoughitems" to "me.shedaniel:RoughlyEnoughItems-fabric"),
        )
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric1182ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.18.2" &&
            context.target.platform == "fabric@1.19.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric1182ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val notes = mutableListOf<ReportNote>()
        val accepted = mutableListOf<String>()

        if (info.mappingMode == Fabric1182ProjectLayout.MappingMode.AMBIGUOUS) {
            refusals.add(
                RuleRefusal(
                    "fabric.1182.loom-plugin",
                    root.resolve(if (info.isKotlinDsl) "build.gradle.kts" else "build.gradle"),
                    1,
                    "[AMBIGUOUS_TARGET] Ambiguous mapping configuration: both Yarn and officialMojangMappings declared."
                )
            )
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }
        if (info.mappingMode == Fabric1182ProjectLayout.MappingMode.OFFICIAL) {
            refusals.add(
                RuleRefusal(
                    "fabric.1182.loom-plugin",
                    root.resolve(if (info.isKotlinDsl) "build.gradle.kts" else "build.gradle"),
                    1,
                    "[UNSUPPORTED_LOADER_API] This Yarn Fabric backend does not accept official Mojang-mapped Fabric 1.18.2 projects."
                )
            )
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }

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
                        "Upgrade Gradle wrapper to $TARGET_GRADLE_VERSION with pinned SHA-256",
                        "gradle-wrapper.properties (1.18.2)",
                        "gradle-$TARGET_GRADLE_VERSION-bin.zip ($TARGET_GRADLE_SHA256)",
                        Confidence.HIGH,
                        "fabric.1182.gradle-wrapper",
                    )
                )
                accepted.add("fabric.1182.gradle-wrapper")
                if (write) wrapperProps.writeText(updated)
            }
        }

        // 2. gradle.properties
        val propsFile = root.resolve("gradle.properties")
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
                    "minecraft_version", "mc_version" -> "1.19.2"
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
                                                "fabric.1182.gradle-properties",
                                                propsFile,
                                                i + 1,
                                                "[MISSING_TARGET_SDK] Missing target SDK JAR for property '$key' (mod id '$modId')."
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
                            "Update gradle.properties '$key' from target SDK lock",
                            "$key=$oldVal",
                            "$key=$newVal",
                            Confidence.HIGH,
                            "fabric.1182.gradle-properties",
                        )
                    )
                    accepted.add("fabric.1182.gradle-properties")
                    changed = true
                }
            }
            if (changed && write) {
                propsFile.writeText(updatedLines.joinToString(nl))
            }
        }

        // 3. build.gradle / build.gradle.kts
        val buildFile = root.resolve(if (info.isKotlinDsl) "build.gradle.kts" else "build.gradle")
        if (buildFile.isRegularFile()) {
            val orig = buildFile.readText()
            var updated = orig

            // Loom plugin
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
                    changes.add(
                        Change(
                            buildFile,
                            1,
                            "Pin Fabric Loom plugin to $TARGET_LOOM_PLUGIN $TARGET_LOOM_VERSION",
                            before,
                            targetLoomDecl,
                            Confidence.HIGH,
                            "fabric.1182.loom-plugin",
                        )
                    )
                    accepted.add("fabric.1182.loom-plugin")
                    updated = replaced
                }
            }

            // Remove legacy dev-only loom-quiltflower plugin (superseded natively by Loom 1.8.13)
            val quiltflowerRegex = Regex("""(?m)^[ \t]*id\s*\(?\s*['"]io\.github\.juuxel\.loom-quiltflower['"]\s*\)?\s+version\s*\(?\s*['"][^'"]+['"]\s*\)?[ \t]*\r?\n?""")
            if (quiltflowerRegex.containsMatchIn(updated)) {
                val before = quiltflowerRegex.find(updated)!!.value.trim()
                updated = quiltflowerRegex.replace(updated, "")
                changes.add(
                    Change(
                        buildFile,
                        1,
                        "Remove obsolete dev-only io.github.juuxel.loom-quiltflower plugin incompatible with Loom $TARGET_LOOM_VERSION",
                        before,
                        "(removed)",
                        Confidence.HIGH,
                        "fabric.1182.loom-plugin",
                    )
                )
                accepted.add("fabric.1182.loom-plugin")
            }

            // Loom 0.11/0.12 implicitly applied Gradle's 'idea' plugin; Loom 1.8.13 does not.
            // If build.gradle configures an `idea { ... }` block without applying the 'idea' plugin, add it.
            val hasIdeaBlock = Regex("""(?m)^[ \t]*idea\s*\{""").containsMatchIn(updated)
            val hasIdeaPlugin = Regex("""id\s*\(?\s*['"]idea['"]\s*\)?|apply\s+plugin\s*:\s*['"]idea['"]""").containsMatchIn(updated)
            if (hasIdeaBlock && !hasIdeaPlugin) {
                val pluginsOpen = Regex("""(?m)^([ \t]*plugins\s*\{[ \t]*\r?\n)""").find(updated)
                val ideaDecl = if (info.isKotlinDsl) "    idea\n" else "    id 'idea'\n"
                val replaced = if (pluginsOpen != null) {
                    updated.replaceRange(pluginsOpen.range.last + 1, pluginsOpen.range.last + 1, ideaDecl)
                } else if (!info.isKotlinDsl) {
                    "apply plugin: 'idea'\n$updated"
                } else {
                    updated
                }
                if (replaced != updated) {
                    updated = replaced
                    changes.add(
                        Change(
                            buildFile,
                            1,
                            "Apply Gradle 'idea' plugin explicitly (no longer auto-applied by Loom $TARGET_LOOM_VERSION)",
                            "idea { ... } (without idea plugin)",
                            ideaDecl.trim(),
                            Confidence.HIGH,
                            "fabric.1182.loom-plugin",
                        )
                    )
                    accepted.add("fabric.1182.loom-plugin")
                }
            }

            // Ensure Java 17 target if older source/target compatibility is present
            val javaUpdates = listOf(
                Regex("""JavaVersion\.VERSION_(?:8|1_8|11|16)\b""") to "JavaVersion.VERSION_$TARGET_JAVA",
                Regex("""options\.release\s*=\s*(?:8|11|16)\b""") to "options.release = $TARGET_JAVA",
            )
            for ((rx, rep) in javaUpdates) {
                if (rx.containsMatchIn(updated)) {
                    val before = rx.find(updated)!!.value
                    updated = rx.replace(updated, rep)
                    changes.add(
                        Change(
                            buildFile,
                            1,
                            "Upgrade Java release to $TARGET_JAVA for Fabric 1.19.2",
                            before,
                            rep,
                            Confidence.HIGH,
                            "fabric.1182.java-release",
                        )
                    )
                    accepted.add("fabric.1182.java-release")
                }
            }

            // Hardcoded Maven dependency coordinates
            for ((oldPrefix, modPair) in DEP_MOD_BY_COORD) {
                val (modId, newGroupArt) = modPair
                val coordRegex = Regex("""(['"])${Regex.escape(oldPrefix)}([^'"]+)\1""")
                val matches = coordRegex.findAll(updated).toList()
                for (m in matches) {
                    val oldVer = m.groupValues[2]
                    if (oldVer.startsWith("\${")) {
                        if (newGroupArt != oldPrefix.removeSuffix(":")) {
                            val replacement = "${m.groupValues[1]}$newGroupArt:$oldVer${m.groupValues[1]}"
                            updated = updated.replace(m.value, replacement)
                            changes.add(
                                Change(
                                    buildFile,
                                    1,
                                    "Retarget Maven artifact coordinate for $modId to 1.19.2",
                                    m.value,
                                    replacement,
                                    Confidence.HIGH,
                                    "fabric.1182.dependency-coord",
                                )
                            )
                            accepted.add("fabric.1182.dependency-coord")
                        }
                        continue
                    }
                    val targetMod = sdk.targetModsById[modId]
                    if (targetMod == null) {
                        if (sdk.sdkPair != null) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.1182.dependency-coord",
                                    buildFile,
                                    1,
                                    "[MISSING_TARGET_SDK] Missing target SDK JAR for dependency coordinate '$oldPrefix$oldVer' (mod id '$modId')."
                                )
                            )
                        }
                        continue
                    }
                    val replacement = "${m.groupValues[1]}$newGroupArt:${targetMod.version}${m.groupValues[1]}"
                    if (replacement != m.value) {
                        updated = updated.replace(m.value, replacement)
                        changes.add(
                            Change(
                                buildFile,
                                1,
                                "Update hardcoded dependency coordinate for $modId from target SDK lock",
                                m.value,
                                replacement,
                                Confidence.HIGH,
                                "fabric.1182.dependency-coord",
                            )
                        )
                        accepted.add("fabric.1182.dependency-coord")
                    }
                }
            }

            // Hardcoded minecraft / yarn coordinates
            val mcCoord = Regex("""(['"])com\.mojang:minecraft:1\.18\.2\1""")
            if (mcCoord.containsMatchIn(updated)) {
                val before = mcCoord.find(updated)!!.value
                val q = mcCoord.find(updated)!!.groupValues[1]
                val rep = "${q}com.mojang:minecraft:1.19.2$q"
                updated = mcCoord.replace(updated, rep)
                changes.add(Change(buildFile, 1, "Update hardcoded Minecraft dependency to 1.19.2", before, rep, Confidence.HIGH, "fabric.1182.dependency-coord"))
                accepted.add("fabric.1182.dependency-coord")
            }
            val yarnVer = sdk.targetYarnVersion
            if (yarnVer != null) {
                val yarnCoord = Regex("""(['"])net\.fabricmc:yarn:1\.18\.2\+build\.\d+(:v2)?\1""")
                if (yarnCoord.containsMatchIn(updated)) {
                    val m = yarnCoord.find(updated)!!
                    val q = m.groupValues[1]
                    val suffix = m.groupValues[2]
                    val rep = "${q}net.fabricmc:yarn:$yarnVer$suffix$q"
                    updated = yarnCoord.replace(updated, rep)
                    changes.add(Change(buildFile, 1, "Update hardcoded Yarn dependency to $yarnVer", m.value, rep, Confidence.HIGH, "fabric.1182.dependency-coord"))
                    accepted.add("fabric.1182.dependency-coord")
                }
            }

            if (updated != orig) {
                notes.add(ReportNote("Build", "Preserved sourceSets, publishing, LICENSE, excludes, and optional integrations."))
                if (write) buildFile.writeText(updated)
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
}
