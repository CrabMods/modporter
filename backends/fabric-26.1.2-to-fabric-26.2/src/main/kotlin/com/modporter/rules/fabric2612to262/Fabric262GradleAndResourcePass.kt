package com.modporter.rules.fabric2612to262

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Migrates unobfuscated Fabric 26.1.2 Gradle/Loom/metadata/pack resources to
 * unobfuscated Fabric 26.2 (Gradle 9.9.4, Loom 1.20.2, Loader 0.20.1,
 * Fabric API 0.161.2+26.2, resource pack [88, 0], data pack [107, 1]).
 */
internal class Fabric262GradleAndResourcePass(
    private val sdk: Fabric262SdkContext,
) : Pass {
    override val name = "Fabric 26.1.2 -> 26.2 Gradle & Resources"
    override val order = 30
    override val migratesBuildRoot = true

    override val registeredRuleIds = setOf(
        "fabric.262.gradle-wrapper",
        "fabric.262.loom-plugin",
        "fabric.262.gradle-properties",
        "fabric.262.dependency-coord",
        "fabric.262.fabric-mod-json",
        "fabric.262.mixin-compat-level",
        "fabric.262.pack-mcmeta",
    )

    private val prettyJson = Json { prettyPrint = true; prettyPrintIndent = "  " }

    companion object {
        const val SOURCE_MC_VERSION = "26.1.2"
        const val TARGET_MC_VERSION = "26.2"
        const val TARGET_GRADLE_VERSION = "9.9.4"
        const val TARGET_GRADLE_SHA256 = "b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b"
        const val TARGET_LOOM_PLUGIN = "net.fabricmc.fabric-loom"
        const val TARGET_LOOM_VERSION = "1.20.2"
        const val TARGET_JAVA = 25
        const val TARGET_RESOURCE_MAJOR = 88
        const val TARGET_RESOURCE_MINOR = 0
        const val TARGET_DATA_MAJOR = 107
        const val TARGET_DATA_MINOR = 1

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
        )

        private val DEP_MOD_BY_COORD = listOf(
            "net.fabricmc.fabric-api:fabric-api:" to ("fabric-api" to "net.fabricmc.fabric-api:fabric-api"),
            "net.fabricmc:fabric-loader:" to ("fabricloader" to "net.fabricmc:fabric-loader"),
            "mezz.jei:jei-26.1.2-fabric:" to ("jei" to "mezz.jei:jei-26.2-fabric"),
            "com.terraformersmc:modmenu:" to ("modmenu" to "com.terraformersmc:modmenu"),
            "me.shedaniel.cloth:cloth-config-fabric:" to ("cloth-config" to "me.shedaniel.cloth:cloth-config-fabric"),
            "me.shedaniel:RoughlyEnoughItems-fabric:" to ("roughlyenoughitems" to "me.shedaniel:RoughlyEnoughItems-fabric"),
        )
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric262ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@26.1.2" &&
            context.target.platform == "fabric@26.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric262ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val accepted = mutableListOf<String>()

        // 1. gradle-wrapper.properties -> Gradle 9.9.4 with pinned SHA-256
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
                changes.add(
                    Change(
                        wrapperProps,
                        1,
                        "Upgrade Gradle wrapper to $TARGET_GRADLE_VERSION (pinned SHA-256) for Loom $TARGET_LOOM_VERSION",
                        "gradle-wrapper.properties ($SOURCE_MC_VERSION)",
                        "gradle-$TARGET_GRADLE_VERSION-bin.zip",
                        Confidence.HIGH,
                        "fabric.262.gradle-wrapper",
                    )
                )
                accepted.add("fabric.262.gradle-wrapper")
                if (write) wrapperProps.writeText(updated)
            }
        }

        // 2. gradle.properties -> update minecraft_version & dependency versions from 26.2 SDK lock
        val buildFile = info.buildGradleFile
        val origBuildText = info.buildGradleText.orEmpty()
        val dynamicDepModByProp = linkedMapOf<String, String>()
        dynamicDepModByProp.putAll(DEP_MOD_BY_PROP)
        if (origBuildText.isNotEmpty()) {
            for ((oldPrefix, modPair) in DEP_MOD_BY_COORD) {
                val modId = modPair.first
                val propRx = Regex("""['"]${Regex.escape(oldPrefix)}\$\{(?:project\.)?([A-Za-z0-9_.-]+)\}['"]""")
                for (pm in propRx.findAll(origBuildText)) {
                    dynamicDepModByProp.putIfAbsent(pm.groupValues[1], modId)
                }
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
                    "minecraft_version" -> if (oldVal == SOURCE_MC_VERSION || oldVal == "26.1" || oldVal == "26.1.1") {
                        TARGET_MC_VERSION
                    } else null
                    "supported_minecraft_versions", "minecraft_range" -> null
                    else -> {
                        val modId = dynamicDepModByProp[key]
                        if (modId != null) {
                            sdk.targetModsById[modId]?.version ?: run {
                                if (sdk.sdkPair != null) {
                                    refusals.add(
                                        RuleRefusal(
                                            "fabric.262.gradle-properties",
                                            propsFile,
                                            idx + 1,
                                            "Missing target $TARGET_MC_VERSION SDK JAR for property '$key' (mod id '$modId')."
                                        )
                                    )
                                }
                                null
                            }
                        } else null
                    }
                }
                if (newVal != null && newVal != oldVal) {
                    outLines.add("$indent$key$sep$newVal")
                    changes.add(
                        Change(
                            propsFile,
                            idx + 1,
                            "Update gradle.properties '$key' for Fabric $TARGET_MC_VERSION",
                            "$key=$oldVal",
                            "$key=$newVal",
                            Confidence.HIGH,
                            "fabric.262.gradle-properties",
                        )
                    )
                    accepted.add("fabric.262.gradle-properties")
                    changed = true
                } else {
                    outLines.add(line)
                }
            }
            if (changed && write) propsFile.writeText(outLines.joinToString(nl))
        }

        // 3. build.gradle or build.gradle.kts -> Loom 1.20.2 + retargeted Maven coordinates
        if (buildFile != null && buildFile.isRegularFile()) {
            var updated = origBuildText
            // Groovy: id 'net.fabricmc.fabric-loom' version '1.x.y' | Kotlin DSL: id("net.fabricmc.fabric-loom") version "1.x.y"
            val loomRx = if (info.isKotlinDsl) {
                Regex("""id\s*\(\s*"net\.fabricmc\.fabric-loom"\s*\)\s*version\s*"[^"]+"""")
            } else {
                Regex("""id\s*\(?\s*(['"])net\.fabricmc\.fabric-loom\1\s*\)?\s+version\s+(['"])[^'"]+\2""")
            }
            if (loomRx.containsMatchIn(updated)) {
                val before = loomRx.find(updated)!!.value
                val rep = if (info.isKotlinDsl) {
                    """id("$TARGET_LOOM_PLUGIN") version "$TARGET_LOOM_VERSION""""
                } else {
                    "id '$TARGET_LOOM_PLUGIN' version '$TARGET_LOOM_VERSION'"
                }
                if (before != rep) {
                    updated = loomRx.replace(updated, rep)
                    changes.add(
                        Change(
                            buildFile,
                            1,
                            "Upgrade $TARGET_LOOM_PLUGIN to $TARGET_LOOM_VERSION for Minecraft $TARGET_MC_VERSION",
                            before,
                            rep,
                            Confidence.HIGH,
                            "fabric.262.loom-plugin",
                        )
                    )
                    accepted.add("fabric.262.loom-plugin")
                }
            }
            // Literal Minecraft coordinate in build file
            val mcLitRx = Regex("""(['"])com\.mojang:minecraft:26\.1(?:\.[0-9]+)?\1""")
            for (m in mcLitRx.findAll(updated).toList()) {
                val rep = "${m.groupValues[1]}com.mojang:minecraft:$TARGET_MC_VERSION${m.groupValues[1]}"
                updated = updated.replace(m.value, rep)
                changes.add(
                    Change(
                        buildFile,
                        1,
                        "Update literal Minecraft dependency coordinate to $TARGET_MC_VERSION",
                        m.value,
                        rep,
                        Confidence.HIGH,
                        "fabric.262.dependency-coord",
                    )
                )
                accepted.add("fabric.262.dependency-coord")
            }
            // Retarget known Fabric dependency Maven coordinates
            for ((oldPrefix, modPair) in DEP_MOD_BY_COORD) {
                val (modId, newGroupArt) = modPair
                val coordRx = Regex("""(['"])${Regex.escape(oldPrefix)}([^'"]+)\1""")
                for (m in coordRx.findAll(updated).toList()) {
                    val oldVer = m.groupValues[2]
                    if (oldVer.startsWith("\${") || oldVer.startsWith("\$")) {
                        if (newGroupArt != oldPrefix.removeSuffix(":")) {
                            val rep = "${m.groupValues[1]}$newGroupArt:$oldVer${m.groupValues[1]}"
                            updated = updated.replace(m.value, rep)
                            changes.add(
                                Change(
                                    buildFile,
                                    1,
                                    "Retarget Maven artifact coordinate for $modId to $TARGET_MC_VERSION",
                                    m.value,
                                    rep,
                                    Confidence.HIGH,
                                    "fabric.262.dependency-coord",
                                )
                            )
                            accepted.add("fabric.262.dependency-coord")
                        }
                        continue
                    }
                    val tgt = sdk.targetModsById[modId] ?: continue
                    val rep = "${m.groupValues[1]}$newGroupArt:${tgt.version}${m.groupValues[1]}"
                    if (rep != m.value) {
                        updated = updated.replace(m.value, rep)
                        changes.add(
                            Change(
                                buildFile,
                                1,
                                "Update dependency coordinate for $modId from $TARGET_MC_VERSION SDK lock",
                                m.value,
                                rep,
                                Confidence.HIGH,
                                "fabric.262.dependency-coord",
                            )
                        )
                        accepted.add("fabric.262.dependency-coord")
                    }
                }
            }
            if (updated != origBuildText && write) buildFile.writeText(updated)
        }

        // 4. fabric.mod.json -> update depends.minecraft (26.1.2 -> 26.2) & depends.fabricloader
        val fmj = info.fabricModJson
        if (fmj != null && fmj.isRegularFile()) {
            val orig = fmj.readText()
            val obj = try {
                Json.parseToJsonElement(orig).jsonObject.toMutableMap()
            } catch (ex: Exception) {
                refusals.add(RuleRefusal("fabric.262.fabric-mod-json", fmj, 1, "Invalid fabric.mod.json: ${ex.message}"))
                null
            }
            if (obj != null) {
                val deps = (obj["depends"] as? JsonObject)?.toMutableMap()
                if (deps != null) {
                    var fmjChanged = false
                    val mcEl = deps["minecraft"]
                    if (mcEl is JsonPrimitive && mcEl.isString) {
                        val oldMc = mcEl.content.trim()
                        val mcMatch = Regex("""^(~|\^|>=|=)?26\.1(?:\.[0-9]+)?$""").matchEntire(oldMc)
                        if (mcMatch != null) {
                            val prefix = mcMatch.groupValues[1]
                            val newMc = "${prefix}$TARGET_MC_VERSION"
                            if (newMc != oldMc) {
                                deps["minecraft"] = JsonPrimitive(newMc)
                                fmjChanged = true
                            }
                        }
                    }
                    val javaEl = deps["java"]
                    if (javaEl is JsonPrimitive && javaEl.isString) {
                        val oldJava = javaEl.content.trim()
                        if (oldJava in setOf(">=8", ">=16", ">=17", ">=21")) {
                            deps["java"] = JsonPrimitive(">=$TARGET_JAVA")
                            fmjChanged = true
                        }
                    }
                    val loaderEl = deps["fabricloader"]
                    if (loaderEl is JsonPrimitive && loaderEl.isString) {
                        val tgtLoader = sdk.targetModsById["fabricloader"]?.version
                        if (tgtLoader != null && loaderEl.content.trim().matches(Regex(""">=0\.(?:1[0-8]|19)\.[0-9]+"""))) {
                            deps["fabricloader"] = JsonPrimitive(">=$tgtLoader")
                            fmjChanged = true
                        }
                    }
                    if (fmjChanged) {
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
                                "fabric.262.fabric-mod-json",
                            )
                        )
                        accepted.add("fabric.262.fabric-mod-json")
                        if (write) fmj.writeText(rendered)
                    }
                }
            }
        }

        // 5. *.mixins.json -> ensure compatibilityLevel is JAVA_25
        for (decl in info.mixinDeclarations) {
            val cfgPath = decl.configPath ?: continue
            if (!cfgPath.isRegularFile()) continue
            val obj = try {
                Json.parseToJsonElement(cfgPath.readText()).jsonObject.toMutableMap()
            } catch (ex: Exception) {
                refusals.add(RuleRefusal("fabric.262.mixin-compat-level", cfgPath, 1, "Invalid mixin JSON: ${ex.message}"))
                continue
            }
            val oldCompat = obj["compatibilityLevel"]?.jsonPrimitive?.content
            if (oldCompat != "JAVA_25") {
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
                        "fabric.262.mixin-compat-level",
                    )
                )
                accepted.add("fabric.262.mixin-compat-level")
                if (write) cfgPath.writeText(rendered)
            }
        }

        // 6. pack.mcmeta -> Minecraft 26.2 min_format/max_format arrays (resource=[88,0], data=[107,1])
        val hasAssets = info.resourceRoots.any { Files.isDirectory(it.resolve("assets")) }
        val hasData = info.resourceRoots.any { Files.isDirectory(it.resolve("data")) }
        val resourceFormat = buildJsonArray { add(JsonPrimitive(TARGET_RESOURCE_MAJOR)); add(JsonPrimitive(TARGET_RESOURCE_MINOR)) }
        val dataFormat = buildJsonArray { add(JsonPrimitive(TARGET_DATA_MAJOR)); add(JsonPrimitive(TARGET_DATA_MINOR)) }
        for (resRoot in info.resourceRoots) {
            val metadata = resRoot.resolve("pack.mcmeta")
            if (!metadata.isRegularFile()) continue
            val document = try {
                Json.parseToJsonElement(metadata.readText()).jsonObject
            } catch (ex: Exception) {
                refusals.add(
                    RuleRefusal(
                        "fabric.262.pack-mcmeta",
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
                        "fabric.262.pack-mcmeta",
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
                        "fabric.262.pack-mcmeta",
                        metadata,
                        1,
                        "Missing 'pack' object in pack.mcmeta: $metadata"
                    )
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
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), migrated) + "\n"
                changes.add(
                    Change(
                        metadata,
                        1,
                        "Migrate pack.mcmeta format for Minecraft $TARGET_MC_VERSION (min_format=$minFormat, max_format=$maxFormat)",
                        "pack.mcmeta ($SOURCE_MC_VERSION)",
                        "min_format=$minFormat max_format=$maxFormat",
                        Confidence.HIGH,
                        "fabric.262.pack-mcmeta",
                    )
                )
                accepted.add("fabric.262.pack-mcmeta")
                if (write) metadata.writeText(rendered)
            }
        }

        return PassResult(
            name,
            changes,
            refusals = refusals,
            acceptedMatches = accepted,
            registeredRuleIds = registeredRuleIds,
        )
    }
}
