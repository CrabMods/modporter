package com.modporter.rules.fabric1201to1211

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Migrates a Yarn Fabric 1.20.1 Gradle build (Loom 1.8.x, Gradle 8.x, Java 17)
 * to Yarn Fabric 1.21.1 (Loom 1.14.4 remap plugin, Gradle 9.2.1, Java 21),
 * strictly preserving project layout, sourceSets, publishing, nested includes,
 * excludes, LICENSE packaging, and optional compileOnly integrations.
 */
internal class Fabric1201GradleBuildPass(
    private val sdk: Fabric1201SdkContext,
) : Pass {
    override val name = "Fabric 1.20.1 -> 1.21.1 Gradle Build"
    override val order = 10
    override val migratesBuildRoot = true

    override val registeredRuleIds = setOf(
        "fabric.h1.gradle-wrapper",
        "fabric.h1.loom-plugin",
        "fabric.h1.java-release",
        "fabric.h1.archives-base-name",
        "fabric.h1.mixin-legacy-ap",
        "fabric.h1.gradle-properties",
        "fabric.h1.dependency-coord",
    )

    companion object {
        const val TARGET_GRADLE_VERSION = "9.7.0"
        const val TARGET_GRADLE_SHA256 = "84fbba45c7f4c64abc77460e1c00f541e9f960e3c7ed2538f1ede19eacd873ae"
        const val TARGET_LOOM_PLUGIN = "net.fabricmc.fabric-loom-remap"
        const val TARGET_LOOM_VERSION = "1.18.2"
        const val TARGET_JAVA = 21

        /** Maps Gradle property keys used by Fabric projects to fabric.mod.json mod IDs (never project names). */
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
            "architectury_version" to "architectury",
            "jei_version" to "jei",
            "rei_version" to "roughlyenoughitems",
        )

        /** Maps Maven group:artifact prefixes to fabric.mod.json mod IDs for target version lookup. */
        private val DEP_MOD_BY_COORD = listOf(
            "me.shedaniel:RoughlyEnoughItems-fabric:" to ("roughlyenoughitems" to "me.shedaniel:RoughlyEnoughItems-fabric"),
            "me.shedaniel:RoughlyEnoughItems-api-fabric:" to ("roughlyenoughitems" to "me.shedaniel:RoughlyEnoughItems-api-fabric"),
            "me.shedaniel:RoughlyEnoughItems-default-plugin-fabric:" to ("roughlyenoughitems" to "me.shedaniel:RoughlyEnoughItems-default-plugin-fabric"),
            "dev.architectury:architectury-fabric:" to ("architectury" to "dev.architectury:architectury-fabric"),
            "mezz.jei:jei-1.20.1-fabric:" to ("jei" to "mezz.jei:jei-1.21.1-fabric"),
            "mezz.jei:jei-1.20.1-fabric-api:" to ("jei" to "mezz.jei:jei-1.21.1-fabric-api"),
            "mezz.jei:jei-1.20.1-common-api:" to ("jei" to "mezz.jei:jei-1.21.1-common-api"),
            "com.terraformersmc:modmenu:" to ("modmenu" to "com.terraformersmc:modmenu"),
            "me.shedaniel.cloth:cloth-config-fabric:" to ("cloth-config" to "me.shedaniel.cloth:cloth-config-fabric"),
            "net.fabricmc.fabric-api:fabric-api:" to ("fabric-api" to "net.fabricmc.fabric-api:fabric-api"),
            "net.fabricmc:fabric-loader:" to ("fabricloader" to "net.fabricmc:fabric-loader"),
        )
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric1201ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.20.1" &&
            context.target.platform == "fabric@1.21.1" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric1201ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val notes = mutableListOf<ReportNote>()
        val accepted = mutableListOf<String>()

        if (info.mappingMode == Fabric1201ProjectLayout.MappingMode.AMBIGUOUS) {
            refusals.add(
                RuleRefusal(
                    "fabric.h1.loom-plugin",
                    root.resolve("build.gradle"),
                    1,
                    "Ambiguous mapping configuration: both Yarn and officialMojangMappings declared."
                )
            )
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }
        if (info.mappingMode == Fabric1201ProjectLayout.MappingMode.OFFICIAL) {
            refusals.add(
                RuleRefusal(
                    "fabric.h1.loom-plugin",
                    root.resolve("build.gradle"),
                    1,
                    "This Yarn H1 backend does not accept official Mojang-mapped Fabric 1.20.1 projects."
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
                        "gradle-wrapper.properties (1.20.1)",
                        "gradle-$TARGET_GRADLE_VERSION-bin.zip ($TARGET_GRADLE_SHA256)",
                        Confidence.HIGH,
                        "fabric.h1.gradle-wrapper",
                    )
                )
                accepted.add("fabric.h1.gradle-wrapper")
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
                    "minecraft_version" -> "1.21.1"
                    "yarn_mappings" -> sdk.targetYarnVersion
                    else -> {
                        val modId = DEP_MOD_BY_PROP[key]
                        if (modId != null) {
                            sdk.targetModsById[modId]?.version
                                ?: run {
                                    // Preserve original if target SDK does not supply an override? No, fail loudly if required mod is missing!
                                    if (sdk.sdkPair != null) {
                                        refusals.add(
                                            RuleRefusal(
                                                "fabric.h1.gradle-properties",
                                                propsFile,
                                                i + 1,
                                                "Missing target SDK JAR for property '$key' (mod id '$modId')."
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
                            "fabric.h1.gradle-properties",
                        )
                    )
                    accepted.add("fabric.h1.gradle-properties")
                    changed = true
                }
            }
            if (changed && write) {
                propsFile.writeText(updatedLines.joinToString(nl))
            }
        }

        // 3. build.gradle
        val buildFile = root.resolve("build.gradle")
        if (buildFile.isRegularFile()) {
            val orig = buildFile.readText()
            val nl = if (orig.contains("\r\n")) "\r\n" else "\n"
            var updated = orig

            // Loom plugin
            val loomRegex = Regex("""id\s+(['"])fabric-loom\1\s+version\s+(['"])[^'"]+\2""")
            if (loomRegex.containsMatchIn(updated)) {
                val replaced = loomRegex.replace(updated, "id '$TARGET_LOOM_PLUGIN' version '$TARGET_LOOM_VERSION'")
                if (replaced != updated) {
                    changes.add(
                        Change(
                            buildFile,
                            1,
                            "Switch Fabric Loom plugin to $TARGET_LOOM_PLUGIN $TARGET_LOOM_VERSION",
                            loomRegex.find(updated)!!.value,
                            "id '$TARGET_LOOM_PLUGIN' version '$TARGET_LOOM_VERSION'",
                            Confidence.HIGH,
                            "fabric.h1.loom-plugin",
                        )
                    )
                    accepted.add("fabric.h1.loom-plugin")
                    updated = replaced
                }
            }

            // Java 17 -> 21 (Gradle 9 requires java.sourceCompatibility / java.targetCompatibility at top level,
            // while indented assignments inside java { ... } keep their indentation without a double java. prefix)
            val javaUpdates = listOf(
                Regex("""(?m)^sourceCompatibility\s*=\s*JavaVersion\.VERSION_17""") to { _: MatchResult -> "java.sourceCompatibility = JavaVersion.VERSION_$TARGET_JAVA" },
                Regex("""(?m)^targetCompatibility\s*=\s*JavaVersion\.VERSION_17""") to { _: MatchResult -> "java.targetCompatibility = JavaVersion.VERSION_$TARGET_JAVA" },
                Regex("""(?m)^([ \t]+)sourceCompatibility\s*=\s*JavaVersion\.VERSION_17""") to { m: MatchResult -> "${m.groupValues[1]}sourceCompatibility = JavaVersion.VERSION_$TARGET_JAVA" },
                Regex("""(?m)^([ \t]+)targetCompatibility\s*=\s*JavaVersion\.VERSION_17""") to { m: MatchResult -> "${m.groupValues[1]}targetCompatibility = JavaVersion.VERSION_$TARGET_JAVA" },
                Regex("""java\.sourceCompatibility\s*=\s*JavaVersion\.VERSION_17""") to { _: MatchResult -> "java.sourceCompatibility = JavaVersion.VERSION_$TARGET_JAVA" },
                Regex("""java\.targetCompatibility\s*=\s*JavaVersion\.VERSION_17""") to { _: MatchResult -> "java.targetCompatibility = JavaVersion.VERSION_$TARGET_JAVA" },
                Regex("""options\.release\s*=\s*17\b""") to { _: MatchResult -> "options.release = $TARGET_JAVA" },
                Regex("""options\.release\.set\s*\(\s*17\s*\)""") to { _: MatchResult -> "options.release.set($TARGET_JAVA)" },
                Regex("""JavaLanguageVersion\.of\s*\(\s*17\s*\)""") to { _: MatchResult -> "JavaLanguageVersion.of($TARGET_JAVA)" },
            )
            for ((rx, repFn) in javaUpdates) {
                if (rx.containsMatchIn(updated)) {
                    val firstMatch = rx.find(updated)!!
                    val before = firstMatch.value
                    val after = repFn(firstMatch)
                    updated = rx.replace(updated, repFn)
                    changes.add(
                        Change(
                            buildFile,
                            1,
                            "Upgrade Java release to $TARGET_JAVA for Fabric 1.21.1",
                            before.trim(),
                            after.trim(),
                            Confidence.HIGH,
                            "fabric.h1.java-release",
                        )
                    )
                    accepted.add("fabric.h1.java-release")
                }
            }

            // Gradle 9 compatibility: archivesBaseName -> base.archivesName
            val abnAssign = Regex("""(?m)^(\s*)archivesBaseName\s*=\s*(.+?)\s*$""")
            if (abnAssign.containsMatchIn(updated)) {
                val before = abnAssign.find(updated)!!.value
                updated = abnAssign.replace(updated) { m ->
                    "${m.groupValues[1]}base { archivesName = ${m.groupValues[2]} }"
                }
                changes.add(
                    Change(
                        buildFile,
                        1,
                        "Replace deprecated archivesBaseName assignment with base.archivesName (Gradle 9)",
                        before.trim(),
                        "base { archivesName = ... }",
                        Confidence.HIGH,
                        "fabric.h1.archives-base-name",
                    )
                )
                accepted.add("fabric.h1.archives-base-name")
            }
            if (updated.contains("project.archivesBaseName")) {
                updated = updated.replace("project.archivesBaseName", "project.base.archivesName.get()")
                changes.add(
                    Change(
                        buildFile,
                        1,
                        "Replace deprecated project.archivesBaseName read with project.base.archivesName.get() (Gradle 9)",
                        "project.archivesBaseName",
                        "project.base.archivesName.get()",
                        Confidence.HIGH,
                        "fabric.h1.archives-base-name",
                    )
                )
                accepted.add("fabric.h1.archives-base-name")
            }
            val abnValueRef = Regex("""([:=]\s*)archivesBaseName\b""")
            if (abnValueRef.containsMatchIn(updated)) {
                val before = abnValueRef.find(updated)!!.value
                updated = abnValueRef.replace(updated) { m -> "${m.groupValues[1]}project.base.archivesName.get()" }
                changes.add(
                    Change(
                        buildFile,
                        1,
                        "Replace deprecated archivesBaseName property reference with project.base.archivesName.get() (Gradle 9)",
                        before.trim(),
                        "project.base.archivesName.get()",
                        Confidence.HIGH,
                        "fabric.h1.archives-base-name",
                    )
                )
                accepted.add("fabric.h1.archives-base-name")
            }

            // Hardcoded Maven dependency coordinates (e.g., modCompileOnly "me.shedaniel:RoughlyEnoughItems-fabric:12.0.613")
            for ((oldPrefix, modPair) in DEP_MOD_BY_COORD) {
                val (modId, newGroupArt) = modPair
                val coordRegex = Regex("""(['"])${Regex.escape(oldPrefix)}([^'"]+)\1""")
                val matches = coordRegex.findAll(updated).toList()
                for (m in matches) {
                    val oldVer = m.groupValues[2]
                    if (oldVer.startsWith("$")) {
                        // Coordinate prefix itself changed (e.g., jei-1.20.1-fabric -> jei-1.21.1-fabric)
                        if (!newGroupArt.equals(oldPrefix.removeSuffix(":"))) {
                            val replacement = "${m.groupValues[1]}$newGroupArt:$oldVer${m.groupValues[1]}"
                            updated = updated.replace(m.value, replacement)
                            changes.add(
                                Change(
                                    buildFile,
                                    1,
                                    "Retarget Maven artifact coordinate for $modId to 1.21.1",
                                    m.value,
                                    replacement,
                                    Confidence.HIGH,
                                    "fabric.h1.dependency-coord",
                                )
                            )
                            accepted.add("fabric.h1.dependency-coord")
                        }
                        continue
                    }
                    val targetMod = sdk.targetModsById[modId]
                    if (targetMod == null) {
                        if (sdk.sdkPair != null) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h1.dependency-coord",
                                    buildFile,
                                    1,
                                    "Missing target SDK JAR for dependency coordinate '$oldPrefix$oldVer' (mod id '$modId')."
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
                                "fabric.h1.dependency-coord",
                            )
                        )
                        accepted.add("fabric.h1.dependency-coord")
                    }
                }
            }

            // Ensure legacy Mixin AP when project ships mixins (required for refmap + custom InjectionPoint)
            if (info.mixinDeclarations.isNotEmpty() && !updated.contains("useLegacyMixinAp")) {
                val archiveBase = info.properties["archives_base_name"] ?: info.modId ?: "mod"
                val refmapBlock = "${nl}loom {${nl}\tmixin {${nl}\t\tuseLegacyMixinAp.set(true)${nl}\t\tdefaultRefmapName.set(\"$archiveBase-refmap.json\")${nl}\t}${nl}}${nl}"
                updated = updated.trimEnd() + nl + refmapBlock
                changes.add(
                    Change(
                        buildFile,
                        1,
                        "Enable Loom legacy Mixin AP and default refmap for Yarn 1.21.1 mixins",
                        "(no loom.mixin block)",
                        "loom { mixin { useLegacyMixinAp = true; defaultRefmapName = \"$archiveBase-refmap.json\" } }",
                        Confidence.HIGH,
                        "fabric.h1.mixin-legacy-ap",
                    )
                )
                accepted.add("fabric.h1.mixin-legacy-ap")
                notes.add(ReportNote("Build", "Preserved sourceSets, publishing, apiJar, LICENSE, excludes, and nested include declarations."))
            }

            if (updated != orig && write) {
                buildFile.writeText(updated)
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
