package com.modporter.rules.fabric1192to1201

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
 * Migrates a Yarn Fabric 1.19.2 Gradle build to Yarn Fabric 1.20.1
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
        "fabric1192.dependency-coord",
    )

    companion object {
        const val TARGET_GRADLE_VERSION = "8.10.2"
        const val TARGET_GRADLE_SHA256 = "31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26"
        const val TARGET_LOOM_PLUGIN = "fabric-loom"
        const val TARGET_LOOM_VERSION = "1.8.13"

        private val DEP_MOD_BY_PROP = mapOf(
            "fabric_version" to "fabric-api",
            "loader_version" to "fabricloader",
            "modmenu_version" to "modmenu",
            "cloth_version" to "cloth-config",
            "jei_version" to "jei",
            "rei_version" to "roughlyenoughitems",
        )

        private val DEP_MOD_BY_COORD = listOf(
            "mezz.jei:jei-1.19.2-fabric:" to ("jei" to "mezz.jei:jei-1.20.1-fabric"),
            "me.shedaniel:RoughlyEnoughItems-fabric:" to ("roughlyenoughitems" to "me.shedaniel:RoughlyEnoughItems-fabric"),
            "com.terraformersmc:modmenu:" to ("modmenu" to "com.terraformersmc:modmenu"),
            "me.shedaniel.cloth:cloth-config-fabric:" to ("cloth-config" to "me.shedaniel.cloth:cloth-config-fabric"),
            "net.fabricmc.fabric-api:fabric-api:" to ("fabric-api" to "net.fabricmc.fabric-api:fabric-api"),
            "net.fabricmc:fabric-loader:" to ("fabricloader" to "net.fabricmc:fabric-loader"),
        )
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric1192ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.19.2" &&
            context.target.platform == "fabric@1.20.1" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric1192ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val notes = mutableListOf<ReportNote>()
        val accepted = mutableListOf<String>()

        if (info.mappingMode == Fabric1192ProjectLayout.MappingMode.AMBIGUOUS) {
            refusals.add(
                RuleRefusal(
                    "fabric1192.loom-plugin",
                    root.resolve("build.gradle"),
                    1,
                    "Ambiguous mapping configuration: both Yarn and officialMojangMappings declared."
                )
            )
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }
        if (info.mappingMode == Fabric1192ProjectLayout.MappingMode.OFFICIAL) {
            refusals.add(
                RuleRefusal(
                    "fabric1192.loom-plugin",
                    root.resolve("build.gradle"),
                    1,
                    "This Yarn Fabric 1.19.2 -> 1.20.1 backend does not accept official Mojang-mapped projects."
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
                        "Pin Gradle wrapper to $TARGET_GRADLE_VERSION with verified SHA-256",
                        "gradle-wrapper.properties (1.19.2)",
                        "gradle-$TARGET_GRADLE_VERSION-bin.zip ($TARGET_GRADLE_SHA256)",
                        Confidence.HIGH,
                        "fabric1192.gradle-wrapper",
                    )
                )
                accepted.add("fabric1192.gradle-wrapper")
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
                    "minecraft_version" -> "1.20.1"
                    "yarn_mappings" -> sdk.targetYarnVersion
                    else -> {
                        val modId = DEP_MOD_BY_PROP[key]
                        if (modId != null) {
                            sdk.targetModsById[modId]?.version ?: run {
                                if (sdk.sdkPair != null) {
                                    refusals.add(
                                        RuleRefusal(
                                            "fabric1192.gradle-properties",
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
                            "fabric1192.gradle-properties",
                        )
                    )
                    accepted.add("fabric1192.gradle-properties")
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
            var updated = orig

            val loomRegex = Regex("""id\s+(['"])fabric-loom\1\s+version\s+(['"])[^'"]+\2""")
            if (loomRegex.containsMatchIn(updated)) {
                val before = loomRegex.find(updated)!!.value
                val replaced = loomRegex.replace(updated, "id '$TARGET_LOOM_PLUGIN' version '$TARGET_LOOM_VERSION'")
                if (replaced != updated) {
                    changes.add(
                        Change(
                            buildFile,
                            1,
                            "Update Fabric Loom plugin to $TARGET_LOOM_PLUGIN $TARGET_LOOM_VERSION",
                            before,
                            "id '$TARGET_LOOM_PLUGIN' version '$TARGET_LOOM_VERSION'",
                            Confidence.HIGH,
                            "fabric1192.loom-plugin",
                        )
                    )
                    accepted.add("fabric1192.loom-plugin")
                    updated = replaced
                }
            }

            // Hardcoded Maven coordinates
            for ((oldPrefix, modPair) in DEP_MOD_BY_COORD) {
                val (modId, newGroupArt) = modPair
                val coordRegex = Regex("""(['"])${Regex.escape(oldPrefix)}([^'"]+)\1""")
                for (m in coordRegex.findAll(updated).toList()) {
                    val oldVer = m.groupValues[2]
                    if (oldVer.startsWith("\${")) {
                        if (newGroupArt != oldPrefix.removeSuffix(":")) {
                            val replacement = "${m.groupValues[1]}$newGroupArt:$oldVer${m.groupValues[1]}"
                            updated = updated.replace(m.value, replacement)
                            changes.add(
                                Change(
                                    buildFile,
                                    1,
                                    "Retarget Maven artifact coordinate for $modId to 1.20.1",
                                    m.value,
                                    replacement,
                                    Confidence.HIGH,
                                    "fabric1192.dependency-coord",
                                )
                            )
                            accepted.add("fabric1192.dependency-coord")
                        }
                        continue
                    }
                    val targetMod = sdk.targetModsById[modId]
                    if (targetMod == null) {
                        if (sdk.sdkPair != null) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric1192.dependency-coord",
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
                                "fabric1192.dependency-coord",
                            )
                        )
                        accepted.add("fabric1192.dependency-coord")
                    }
                }
            }

            // Literal legacy fabric.api / minecraft version checks if any
            if (updated != orig && write) {
                buildFile.writeText(updated)
                notes.add(ReportNote("Build", "Preserved sourceSets, publishing, LICENSE, excludes, and nested include declarations."))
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
