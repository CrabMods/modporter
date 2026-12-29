package com.modporter.rules.fabric2612to262

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslTextEdit
import com.modporter.core.pipeline.StagedPass
import com.modporter.core.pipeline.StagedProject
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Migrates unobfuscated Fabric 26.1.2 Gradle/Loom/metadata/pack resources to
 * unobfuscated Fabric 26.2 (Gradle 9.9.4, Loom 1.20.2, Loader 0.20.1,
 * Fabric API 0.161.2+26.2, resource pack [88, 0], data pack [107, 1]).
 *
 * Refuses remapped Loom / Yarn builds (`net.fabricmc.fabric-loom-remap`) and
 * unresolved target SDK properties fail-closed with standardized refusal categories.
 */
internal class Fabric262GradleAndResourcePass(
    private val sdk: Fabric262SdkContext,
) : StagedPass {
    override val name = "Fabric 26.1.2 -> 26.2 Gradle & Resources"
    override val order = 30
    override val migratesBuildRoot = true

    override val registeredRuleIds = setOf(
        RULE_GRADLE_WRAPPER,
        RULE_LOOM_PLUGIN,
        RULE_REMAP_REFUSAL,
        RULE_GRADLE_PROPERTIES,
        RULE_DEPENDENCY_COORD,
        RULE_FABRIC_MOD_JSON,
        RULE_MIXIN_COMPAT_LEVEL,
        RULE_PACK_MCMETA,
    )

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private val prettyJson = Json { prettyPrint = true; prettyPrintIndent = "  " }

    companion object {
        const val RULE_GRADLE_WRAPPER = "fabric-26.1.2-to-fabric-26.2.build.gradle-wrapper"
        const val RULE_LOOM_PLUGIN = "fabric-26.1.2-to-fabric-26.2.build.loom-plugin"
        const val RULE_REMAP_REFUSAL = "fabric-26.1.2-to-fabric-26.2.build.remap-refusal"
        const val RULE_GRADLE_PROPERTIES = "fabric-26.1.2-to-fabric-26.2.build.gradle-properties"
        const val RULE_DEPENDENCY_COORD = "fabric-26.1.2-to-fabric-26.2.build.dependency-coord"
        const val RULE_FABRIC_MOD_JSON = "fabric-26.1.2-to-fabric-26.2.metadata.fabric-mod-json"
        const val RULE_MIXIN_COMPAT_LEVEL = "fabric-26.1.2-to-fabric-26.2.metadata.mixin-compat-level"
        const val RULE_PACK_MCMETA = "fabric-26.1.2-to-fabric-26.2.resources.pack-mcmeta"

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

        private val REMAP_LOOM_RX = Regex("""net\.fabricmc\.fabric-loom-remap""")

        private val DEP_MOD_BY_PROP = mapOf(
            "minecraft_version" to "minecraft",
            "loom_version" to "loom",
            "fabric_loom_version" to "loom",
            "fabric_version" to "fabric-api",
            "fabric_api_version" to "fabric-api",
            "loader_version" to "fabricloader",
            "fabric_loader_version" to "fabricloader",
            "modmenu_version" to "modmenu",
            "cloth_version" to "cloth-config",
            "cloth_config_version" to "cloth-config",
            "jei_version" to "jei",
            "rei_version" to "roughlyenoughitems",
            "placeholder_api_version" to "placeholder-api",
            "player_data_api_version" to "player-data-api",
            "predicate_api_version" to "predicate-api",
        )

        private val DEP_MOD_BY_COORD = mapOf(
            "com.mojang:minecraft:" to ("minecraft" to "com.mojang:minecraft"),
            "net.fabricmc.fabric-api:fabric-api:" to ("fabric-api" to "net.fabricmc.fabric-api:fabric-api"),
            "net.fabricmc:fabric-loader:" to ("fabricloader" to "net.fabricmc:fabric-loader"),
            "mezz.jei:jei-26.1.2-fabric:" to ("jei" to "mezz.jei:jei-26.2-fabric"),
            "mezz.jei:jei-26.1-fabric:" to ("jei" to "mezz.jei:jei-26.2-fabric"),
            "com.terraformersmc:modmenu:" to ("modmenu" to "com.terraformersmc:modmenu"),
            "me.shedaniel.cloth:cloth-config-fabric:" to ("cloth-config" to "me.shedaniel.cloth:cloth-config-fabric"),
            "me.shedaniel:RoughlyEnoughItems-fabric:" to ("roughlyenoughitems" to "me.shedaniel:RoughlyEnoughItems-fabric"),
            "eu.pb4:placeholder-api:" to ("placeholder-api" to "eu.pb4:placeholder-api"),
            "eu.pb4:player-data-api:" to ("player-data-api" to "eu.pb4:player-data-api"),
            "eu.pb4:predicate-api:" to ("predicate-api" to "eu.pb4:predicate-api"),
        )
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric262ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@26.1.2" &&
            context.target.platform == "fabric@26.2" &&
            isApplicable(projectDir)

    override fun stage(project: StagedProject): PassResult {
        val root = project.root
        val info = Fabric262ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val exec = RuleExecution()

        val buildFile = info.buildGradleFile
        val origBuildText = info.buildGradleText.orEmpty()
        val buildDialect = GradleDslDialect.fromFileName(buildFile?.fileName?.toString() ?: "build.gradle")

        // 0. Fail closed on remapped Loom / Yarn builds (route requires unobfuscated official Mojang names)
        if (buildFile != null && REMAP_LOOM_RX.containsMatchIn(GradleDslParser.maskCode(origBuildText, buildDialect, maskStrings = false))) {
            val line = origBuildText.lineSequence().indexOfFirst { REMAP_LOOM_RX.containsMatchIn(it) }.let { if (it >= 0) it + 1 else 1 }
            exec.match(RULE_REMAP_REFUSAL, buildFile, line).refuse(
                "[UNSUPPORTED_LOADER_API] Project uses 'net.fabricmc.fabric-loom-remap' (remapped/Yarn mode); " +
                    "route fabric-26.1.2-to-fabric-26.2 only supports unobfuscated 'net.fabricmc.fabric-loom' projects."
            )
            return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        }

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
                val match = exec.match(RULE_GRADLE_WRAPPER, wrapperProps, 1)
                changes.add(
                    Change(
                        wrapperProps,
                        1,
                        "Upgrade Gradle wrapper to $TARGET_GRADLE_VERSION (pinned SHA-256) for Loom $TARGET_LOOM_VERSION",
                        "gradle-wrapper.properties ($SOURCE_MC_VERSION)",
                        "gradle-$TARGET_GRADLE_VERSION-bin.zip",
                        Confidence.HIGH,
                        RULE_GRADLE_WRAPPER,
                    )
                )
                project.replace(wrapperProps, updated)
                match.accept()
            }
        }

        // 2. gradle.properties -> update minecraft_version, loom_version, & dependency versions from 26.2 SDK lock
        val propsFile = root.resolve("gradle.properties")
        try {
            info.properties
        } catch (failure: IllegalArgumentException) {
            exec.match(RULE_GRADLE_PROPERTIES, propsFile, 1).refuse("[AMBIGUOUS_TARGET] ${failure.message}")
            return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        }
        val script = try {
            Fabric262BuildScript(info, DEP_MOD_BY_COORD).also { plan ->
                for ((key, owner) in plan.owners) {
                    require((DEP_MOD_BY_PROP[key] ?: owner) == owner &&
                        key !in setOf("minecraft_range", "minecraft_dependency")) { "Conflicting property '$key'" }
                }
            }
        } catch (failure: IllegalArgumentException) {
            exec.match(RULE_GRADLE_PROPERTIES, buildFile ?: root, 1).refuse(
                "[AMBIGUOUS_TARGET] ${failure.message}"
            )
            return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        }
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
                val lineNo = idx + 1
                val owner = script.owners[key]
                val newVal: String? = when (owner ?: key.takeIf { it == "minecraft_range" || it == "minecraft_dependency" }) {
                    "minecraft" -> {
                        require(oldVal == SOURCE_MC_VERSION || oldVal == TARGET_MC_VERSION) {
                            "Unsupported Minecraft version property"
                        }
                        TARGET_MC_VERSION
                    }
                    "loom" -> if (oldVal != TARGET_LOOM_VERSION) TARGET_LOOM_VERSION else null
                    "minecraft_dependency", "minecraft_range" -> Fabric262Ranges.migrate(listOf(oldVal)).single()
                    else -> {
                        val modId = owner
                        if (modId != null) {
                            sdk.targetModsById[modId]?.version ?: run {
                                if (sdk.sdkPair != null) {
                                    exec.match(RULE_GRADLE_PROPERTIES, propsFile, lineNo).refuse(
                                        "[MISSING_TARGET_SDK] Missing target $TARGET_MC_VERSION SDK JAR for gradle.properties key '$key' (mod id '$modId')."
                                    )
                                }
                                null
                            }
                        } else null
                    }
                }
                if (newVal != null && newVal != oldVal) {
                    val match = exec.match(RULE_GRADLE_PROPERTIES, propsFile, lineNo)
                    outLines.add("$indent$key$sep$newVal")
                    changes.add(
                        Change(
                            propsFile,
                            lineNo,
                            "Update gradle.properties '$key' for Fabric $TARGET_MC_VERSION",
                            "$key=$oldVal",
                            "$key=$newVal",
                            Confidence.HIGH,
                            RULE_GRADLE_PROPERTIES,
                        )
                    )
                    match.accept()
                    changed = true
                } else {
                    outLines.add(line)
                }
            }
            if (changed) project.replace(propsFile, outLines.joinToString(nl))
        }

        // 3. build.gradle or build.gradle.kts -> Loom 1.20.2 + retargeted Maven coordinates
        if (buildFile != null && buildFile.isRegularFile()) {
            val buildEdits = mutableListOf<GradleDslTextEdit>()
            // Offset ranges refer to the original build. Never replace equal text in a task or example.
            for (binding in script.bindings) {
                val lineNo = lineNumberAt(origBuildText, binding.range.first)
                val rule = if (binding.artifact == null) RULE_LOOM_PLUGIN else RULE_DEPENDENCY_COORD
                val version = when {
                    binding.key != null -> binding.version
                    binding.owner == "loom" -> TARGET_LOOM_VERSION
                    binding.owner == "minecraft" -> {
                        require(binding.version == SOURCE_MC_VERSION || binding.version == TARGET_MC_VERSION) {
                            "Unsupported literal Minecraft version"
                        }
                        TARGET_MC_VERSION
                    }
                    else -> sdk.targetModsById[binding.owner]?.version ?: run {
                        exec.match(rule, buildFile, lineNo).refuse(
                            "[MISSING_TARGET_SDK] Missing target SDK coordinate for ${binding.owner}."
                        )
                        null
                    }
                } ?: continue
                val before = origBuildText.substring(binding.range)
                val after = if (binding.artifact == null) version else "${binding.artifact}:$version"
                if (before == after) continue
                buildEdits.add(GradleDslTextEdit(binding.range.first, binding.range.last + 1, after))
                changes.add(Change(buildFile, lineNo, "Update ${binding.owner} for Fabric $TARGET_MC_VERSION",
                    before, after, Confidence.HIGH, rule))
                exec.match(rule, buildFile, lineNo).accept()
            }
            if (buildEdits.isNotEmpty()) {
                val updated = GradleDslParser.applyEdits(origBuildText, buildEdits)
                require(GradleDslParser.parse(updated, buildDialect).isBalanced) {
                    "Gradle DSL edits produced unbalanced build script"
                }
                project.replace(buildFile, updated)
            }
        }

        // Re-parse the actual overlay. Both route-critical bindings must reach their target versions.
        val stagedBuild = requireNotNull(buildFile)
        val staged = Fabric262BuildScript(info.copy(buildGradleText = project.text(stagedBuild)), DEP_MOD_BY_COORD)
        require(staged.bindings.map { it.owner to it.key } == script.bindings.map { it.owner to it.key }) {
            "Gradle dependency ownership changed during staging"
        }
        val properties = if (propsFile.isRegularFile()) Fabric262ProjectLayout.parseProperties(project.text(propsFile))
            else emptyMap()
        for (binding in staged.bindings) {
            val expected = when (binding.owner) {
                "minecraft" -> TARGET_MC_VERSION
                "loom" -> TARGET_LOOM_VERSION
                else -> continue
            }
            val actual = if (binding.key == null) binding.version else properties[binding.key]
            require(actual == expected) { "Unverified staged ${binding.owner} version" }
        }

        // 4. fabric.mod.json -> update depends.minecraft (26.1.x / ~26.1.2 -> 26.2) & depends.java
        val fmj = info.fabricModJson
        if (fmj != null && fmj.isRegularFile()) {
            val orig = fmj.readText()
            val obj = try {
                Json.parseToJsonElement(orig).jsonObject.toMutableMap()
            } catch (ex: Exception) {
                exec.match(RULE_FABRIC_MOD_JSON, fmj, 1).refuse("[NON_LOSSLESS_FEATURE] Invalid fabric.mod.json.")
                null
            }
            if (obj != null) {
                val deps = (obj["depends"] as? JsonObject)?.toMutableMap()
                if (deps != null) {
                    var fmjChanged = false
                    val mcEl = deps["minecraft"]
                    if (mcEl != null) {
                        // A JSON array is a disjunction. A whitespace-separated string is a conjunction.
                        val alternatives = when (mcEl) {
                            is JsonArray -> mcEl.toList()
                            else -> listOf(mcEl)
                        }
                        val original = alternatives.map {
                            require(it is JsonPrimitive && it.isString) { "Invalid Minecraft range" }
                            it.content
                        }
                        val migrated = try {
                            Fabric262Ranges.migrate(original)
                        } catch (failure: IllegalArgumentException) {
                            exec.match(RULE_FABRIC_MOD_JSON, fmj, 1).refuse("[NON_LOSSLESS_FEATURE] ${failure.message}")
                            original
                        }
                        if (migrated != original) {
                            deps["minecraft"] = if (mcEl is JsonArray) JsonArray(migrated.map { JsonPrimitive(it) })
                                else JsonPrimitive(migrated.single())
                            fmjChanged = true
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
                        val match = exec.match(RULE_FABRIC_MOD_JSON, fmj, 1)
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
                                RULE_FABRIC_MOD_JSON,
                            )
                        )
                        project.replace(fmj, rendered)
                        match.accept()
                    }
                }
            }
        }

        // 5. *.mixins.json -> ensure compatibilityLevel is JAVA_25
        for (decl in info.mixinDeclarations) {
            val cfgPath = StagedProject.owned(root, decl.configPath)
            require(cfgPath.isRegularFile()) { "Mixin config disappeared during staging" }
            val obj = try {
                Json.parseToJsonElement(cfgPath.readText()).jsonObject.toMutableMap()
            } catch (ex: Exception) {
                exec.match(RULE_MIXIN_COMPAT_LEVEL, cfgPath, 1).refuse("[NON_LOSSLESS_FEATURE] Invalid mixin JSON.")
                continue
            }
            val oldCompat = obj["compatibilityLevel"]?.jsonPrimitive?.content
            if (oldCompat != "JAVA_25") {
                val match = exec.match(RULE_MIXIN_COMPAT_LEVEL, cfgPath, 1)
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
                        RULE_MIXIN_COMPAT_LEVEL,
                    )
                )
                project.replace(cfgPath, rendered)
                match.accept()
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
                exec.match(RULE_PACK_MCMETA, metadata, 1).refuse("[NON_LOSSLESS_FEATURE] Invalid pack.mcmeta JSON.")
                continue
            }
            if ("overlays" in document) {
                exec.match(RULE_PACK_MCMETA, metadata, 1).refuse(
                    "[NON_LOSSLESS_FEATURE] Pack overlays require separately migrated format contracts."
                )
                continue
            }
            val pack = document["pack"] as? JsonObject
            if (pack == null) {
                exec.match(RULE_PACK_MCMETA, metadata, 1).refuse(
                    "[NON_LOSSLESS_FEATURE] Missing 'pack' object in pack.mcmeta."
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
                val match = exec.match(RULE_PACK_MCMETA, metadata, 1)
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), migrated) + "\n"
                changes.add(
                    Change(
                        metadata,
                        1,
                        "Migrate pack.mcmeta format for Minecraft $TARGET_MC_VERSION (min_format=$minFormat, max_format=$maxFormat)",
                        "pack.mcmeta ($SOURCE_MC_VERSION)",
                        "min_format=$minFormat max_format=$maxFormat",
                        Confidence.HIGH,
                        RULE_PACK_MCMETA,
                    )
                )
                project.replace(metadata, rendered)
                match.accept()
            }
        }

        return exec.recordIn(
            PassResult(
                name,
                changes,
                registeredRuleIds = registeredRuleIds,
            )
        )
    }

    private fun lineNumberAt(text: String, offset: Int): Int =
        text.substring(0, offset.coerceIn(0, text.length)).count { it == '\n' } + 1
}
