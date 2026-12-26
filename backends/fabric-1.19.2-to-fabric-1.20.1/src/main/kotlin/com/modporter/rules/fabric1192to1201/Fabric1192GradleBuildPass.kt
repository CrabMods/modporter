package com.modporter.rules.fabric1192to1201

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
 * Migrates a Yarn Fabric 1.19.2 Gradle build (Groovy or Kotlin DSL) to Yarn Fabric 1.20.1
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
        "fabric1192.gradle-8-compat",
    )

    companion object {
        const val TARGET_GRADLE_VERSION = "8.10.2"
        const val TARGET_GRADLE_SHA256 = "31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26"
        const val TARGET_LOOM_PLUGIN = "fabric-loom"
        const val TARGET_LOOM_VERSION = "1.8.13"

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
            "jei_version" to "jei",
            "rei_version" to "roughlyenoughitems",
            "architectury_version" to "architectury",
            "arch_version" to "architectury",
            "reach_entity_attributes_version" to "reach-entity-attributes",
            "trinkets_version" to "trinkets",
        )

        private val DEP_MOD_BY_COORD = listOf(
            "mezz.jei:jei-1.19.2-fabric:" to ("jei" to "mezz.jei:jei-1.20.1-fabric"),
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
            "eu.pb4:sgui:" to ("sgui" to "eu.pb4:sgui"),
            "eu.pb4:player-data-api:" to ("player-data-api" to "eu.pb4:player-data-api"),
            "fr.catcore:server-translations-api:" to ("server_translations_api" to "xyz.nucleoid:server-translations-api"),
            "xyz.nucleoid:server-translations-api:" to ("server_translations_api" to "xyz.nucleoid:server-translations-api"),
            "eu.pb4:placeholder-api:" to ("placeholder-api" to "eu.pb4:placeholder-api"),
            "eu.pb4:hologram-api:" to ("hologram-api" to "eu.pb4:hologram-api"),
            "dev.emi:trinkets:" to ("trinkets" to "dev.emi:trinkets"),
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
        if (sdk.stageAcrossPasses) sdk.beginPipelineRun(root)
        val info = Fabric1192ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val notes = mutableListOf<ReportNote>()
        val accepted = mutableListOf<String>()
        val passWrites = linkedMapOf<Path, String>()

        val buildFile = info.buildGradleFile ?: root.resolve("build.gradle")
        if (info.mappingMode == Fabric1192ProjectLayout.MappingMode.AMBIGUOUS) {
            refusals.add(
                RuleRefusal(
                    "fabric1192.loom-plugin",
                    buildFile,
                    1,
                    "[AMBIGUOUS_TARGET] Ambiguous mapping configuration: both Yarn and officialMojangMappings declared."
                )
            )
            if (sdk.stageAcrossPasses) sdk.recordRefusals(root, refusals.size)
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }
        if (info.mappingMode == Fabric1192ProjectLayout.MappingMode.OFFICIAL) {
            refusals.add(
                RuleRefusal(
                    "fabric1192.loom-plugin",
                    buildFile,
                    1,
                    "[UNSUPPORTED_LOADER_API] This Yarn Fabric 1.19.2 -> 1.20.1 backend does not accept official Mojang-mapped projects."
                )
            )
            if (sdk.stageAcrossPasses) sdk.recordRefusals(root, refusals.size)
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }

        val combinedScriptText = buildString {
            info.buildGradleText?.let { append(it).append('\n') }
            info.settingsGradleText?.let { append(it).append('\n') }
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
                passWrites[wrapperProps.toAbsolutePath().normalize()] = updated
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
                    "minecraft_version", "mc_version" -> "1.20.1"
                    "yarn_mappings", "yarn_version" -> sdk.targetYarnVersion
                    "loom_version" -> if ("loom_version" in combinedScriptText) TARGET_LOOM_VERSION else null
                    else -> {
                        val modId = DEP_MOD_BY_PROP[key]
                        if (modId != null && isPropertyReferenced(key, combinedScriptText)) {
                            sdk.targetModsById[modId]?.version ?: run {
                                if (sdk.sdkPair != null) {
                                    refusals.add(
                                        RuleRefusal(
                                            "fabric1192.gradle-properties",
                                            propsFile,
                                            i + 1,
                                            "[MISSING_TARGET_SDK] Missing target SDK JAR for referenced property '$key' (mod id '$modId')."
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
            if (changed) {
                passWrites[propsFile.toAbsolutePath().normalize()] = updatedLines.joinToString(nl)
            }
        }

        // 3. settings.gradle / settings.gradle.kts
        val settingsFile = info.settingsGradleFile
        if (settingsFile != null && settingsFile.isRegularFile()) {
            val orig = settingsFile.readText()
            var updated = orig
            val isKts = settingsFile.fileName.toString().endsWith(".kts")
            updated = rewriteLoomPluginVersion(updated, isKts, settingsFile, changes, accepted)
            updated = rewriteRemovedJcenter(updated, settingsFile, changes, accepted)
            if (updated != orig) {
                passWrites[settingsFile.toAbsolutePath().normalize()] = updated
            }
        }

        // 4. build.gradle / build.gradle.kts
        if (info.buildGradleFile != null && info.buildGradleFile.isRegularFile()) {
            val bf = info.buildGradleFile
            val isKts = bf.fileName.toString().endsWith(".kts")
            val orig = bf.readText()
            var updated = orig

            updated = rewriteLoomPluginVersion(updated, isKts, bf, changes, accepted)
            updated = rewriteRemovedJcenter(updated, bf, changes, accepted)

            // Upgrade Java 16 release target to Java 17 (MC 1.20.1 requires Java 17)
            val release16Rx = Regex("""(\boptions\.release(?:\.set)?\s*(?:=|\()\s*)16\b""")
            if (release16Rx.containsMatchIn(updated)) {
                val before = release16Rx.find(updated)!!.value
                updated = release16Rx.replace(updated) { m -> "${m.groupValues[1]}17" }
                changes.add(
                    Change(
                        bf,
                        1,
                        "Update JavaCompile options.release from 16 to 17 for Minecraft 1.20.1",
                        before,
                        before.replace("16", "17"),
                        Confidence.HIGH,
                        "fabric1192.gradle-8-compat",
                    )
                )
                accepted.add("fabric1192.gradle-8-compat")
            }

            // Gradle 8 removed Jar.classifier property in favor of archiveClassifier.set(...)
            val classifierRx = Regex("""(?m)^(\s*)classifier\s*=\s*(['"][^'"]+['"])\s*$""")
            if (classifierRx.containsMatchIn(updated)) {
                val before = classifierRx.find(updated)!!.value.trim()
                updated = classifierRx.replace(updated) { m ->
                    "${m.groupValues[1]}archiveClassifier.set(${m.groupValues[2]})"
                }
                changes.add(
                    Change(
                        bf,
                        1,
                        "Migrate removed Gradle Jar.classifier property to archiveClassifier.set(...)",
                        before,
                        before.replace("classifier =", "archiveClassifier.set(...)"),
                        Confidence.HIGH,
                        "fabric1192.gradle-8-compat",
                    )
                )
                accepted.add("fabric1192.gradle-8-compat")
            }

            // Hardcoded Maven coordinates
            for ((oldPrefix, modPair) in DEP_MOD_BY_COORD) {
                val (modId, newGroupArt) = modPair
                val coordRegex = Regex("""(['"])${Regex.escape(oldPrefix)}([^'"]+)\1""")
                for (m in coordRegex.findAll(updated).toList()) {
                    val oldVer = m.groupValues[2]
                    if (oldVer.startsWith("\${") || oldVer.startsWith("$")) {
                        if (newGroupArt != oldPrefix.removeSuffix(":")) {
                            val replacement = "${m.groupValues[1]}$newGroupArt:$oldVer${m.groupValues[1]}"
                            updated = updated.replace(m.value, replacement)
                            changes.add(
                                Change(
                                    bf,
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
                                    bf,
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
                                bf,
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

            // Migrate retired 2022 Maven mirror URLs that now serve HTML error pages instead of POMs
            val retiredRepos = listOf(
                "https://ladysnake.jfrog.io/artifactory/mods" to "https://maven.ladysnake.org/releases",
            )
            for ((oldUrl, newUrl) in retiredRepos) {
                if (oldUrl in updated) {
                    updated = updated.replace(oldUrl, newUrl)
                    changes.add(
                        Change(
                            bf,
                            1,
                            "Update retired Maven repository URL $oldUrl -> $newUrl",
                            oldUrl,
                            newUrl,
                            Confidence.HIGH,
                            "fabric1192.dependency-coord",
                        )
                    )
                    accepted.add("fabric1192.dependency-coord")
                }
            }

            if (updated != orig) {
                passWrites[bf.toAbsolutePath().normalize()] = updated
                notes.add(ReportNote("Build", "Preserved sourceSets, publishing, LICENSE, excludes, and nested include declarations."))
            }
        }

        if (sdk.stageAcrossPasses) {
            if (passWrites.isNotEmpty()) sdk.stageWrites(root, passWrites)
            if (refusals.isNotEmpty()) sdk.recordRefusals(root, refusals.size)
        } else if (write && refusals.isEmpty()) {
            for ((target, content) in passWrites) {
                target.parent?.let { Files.createDirectories(it) }
                target.writeText(content)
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

    private fun isPropertyReferenced(key: String, scriptText: String): Boolean {
        if (scriptText.isBlank()) return true
        return Regex("""\b${Regex.escape(key)}\b""").containsMatchIn(scriptText)
    }

    private fun rewriteLoomPluginVersion(
        input: String,
        isKts: Boolean,
        file: Path,
        changes: MutableList<Change>,
        accepted: MutableList<String>,
    ): String {
        val loomRegex = Regex("""id[ \t]*(?:\([ \t]*)?(['"])fabric-loom\1(?:[ \t]*\))?[ \t]+version[ \t]*(?:\([ \t]*)?(['"])[^'"\r\n]+\2(?:[ \t]*\))?""")
        val m = loomRegex.find(input) ?: return input
        val replacement = if (isKts) {
            """id("$TARGET_LOOM_PLUGIN") version "$TARGET_LOOM_VERSION""""
        } else {
            "id '$TARGET_LOOM_PLUGIN' version '$TARGET_LOOM_VERSION'"
        }
        val replaced = loomRegex.replace(input, replacement)
        if (replaced != input) {
            changes.add(
                Change(
                    file,
                    1,
                    "Update Fabric Loom plugin to $TARGET_LOOM_PLUGIN $TARGET_LOOM_VERSION",
                    m.value,
                    replacement,
                    Confidence.HIGH,
                    "fabric1192.loom-plugin",
                )
            )
            accepted.add("fabric1192.loom-plugin")
        }
        return replaced
    }

    private fun rewriteRemovedJcenter(
        input: String,
        file: Path,
        changes: MutableList<Change>,
        accepted: MutableList<String>,
    ): String {
        val jcenterRx = Regex("""(?m)^(\s*)jcenter\s*\(\s*\)\s*$""")
        if (!jcenterRx.containsMatchIn(input)) return input
        val hasMavenCentral = Regex("""\bmavenCentral\s*\(\s*\)""").containsMatchIn(input)
        val replaced = jcenterRx.replace(input) { m ->
            if (hasMavenCentral) "" else "${m.groupValues[1]}mavenCentral()"
        }
        if (replaced != input) {
            changes.add(
                Change(
                    file,
                    1,
                    "Replace removed Gradle 8 jcenter() repository declaration",
                    "jcenter()",
                    if (hasMavenCentral) "(removed; mavenCentral() present)" else "mavenCentral()",
                    Confidence.HIGH,
                    "fabric1192.gradle-8-compat",
                )
            )
            accepted.add("fabric1192.gradle-8-compat")
        }
        return replaced
    }
}
