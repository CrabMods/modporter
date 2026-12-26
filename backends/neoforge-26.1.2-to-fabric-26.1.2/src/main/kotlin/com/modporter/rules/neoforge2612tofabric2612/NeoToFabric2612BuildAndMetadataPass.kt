package com.modporter.rules.neoforge2612tofabric2612

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.charset.StandardCharsets.ISO_8859_1
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Migrates NeoForge 26.1.2 build scripts, wrapper, properties, `META-INF/neoforge.mods.toml`,
 * `META-INF/accesstransformer.cfg`, and mixin configs to Fabric 26.1.2
 * (Fabric Loom 1.17.21, Gradle 9.5.0, Fabric Loader 0.19.5, Fabric API 0.155.5+26.1.2, Java 25).
 *
 * Strictly fail-closed: validates required metadata (`modId`, `version`, `license`, single `[[mods]]`
 * block) BEFORE mutating any project build or metadata file.
 */
internal class NeoToFabric2612BuildAndMetadataPass(
    private val sdk: NeoToFabric2612SdkContext,
) : Pass {
    override val name = "NeoForge 26.1.2 -> Fabric 26.1.2 Build, Metadata & AccessTransformer"
    override val order = 30
    override val migratesBuildRoot = true

    override val registeredRuleIds = setOf(
        NeoToFabric2612RuleIds.BUILD_GRADLE_WRAPPER,
        NeoToFabric2612RuleIds.BUILD_SETTINGS_GRADLE,
        NeoToFabric2612RuleIds.BUILD_GRADLE_SCRIPT,
        NeoToFabric2612RuleIds.BUILD_GRADLE_PROPERTIES,
        NeoToFabric2612RuleIds.METADATA_FABRIC_MOD_JSON,
        NeoToFabric2612RuleIds.METADATA_MIXIN_CONFIG,
        NeoToFabric2612RuleIds.ACCESS_TRANSFORMER,
    )

    private val prettyJson = Json { prettyPrint = true }

    override fun isApplicable(projectDir: Path): Boolean = NeoToFabric2612ProjectLayout.isNeoForgeProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "neoforge@26.1.2" &&
            context.target.platform == "fabric@26.1.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir)
    override fun apply(projectDir: Path): PassResult = execute(projectDir)

    private fun execute(projectDir: Path): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = NeoToFabric2612ProjectLayout.inspect(root)
        val state = sdk.state(root)
        val changes = mutableListOf<Change>()
        val exec = RuleExecution()

        fun finish(): PassResult {
            val result = exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
            state.recordBlocking(result)
            return result
        }

        // Fail-closed metadata gate BEFORE mutating build.gradle or any file
        val modsToml = info.modsTomlFile
        val meta = info.metadata
        if (modsToml == null || meta == null) {
            exec.match(
                NeoToFabric2612RuleIds.METADATA_FABRIC_MOD_JSON,
                modsToml ?: root.resolve("src/main/resources/META-INF/neoforge.mods.toml"),
                1,
            ).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE,
                info.modsTomlParseError
                    ?: "Missing or malformed META-INF/neoforge.mods.toml; refusing build/metadata migration without mutating build files.",
            )
            return finish()
        }

        if (meta.modsBlockCount > 1) {
            exec.match(NeoToFabric2612RuleIds.METADATA_FABRIC_MOD_JSON, modsToml, 1).refuse(
                RefusalCategory.AMBIGUOUS_TARGET,
                "META-INF/neoforge.mods.toml declares ${meta.modsBlockCount} [[mods]] entries; Fabric supports one mod per fabric.mod.json.",
            )
            return finish()
        }

        val modId = meta.modId.trim()
        var metadataRefused = false
        if (modId.isBlank()) {
            exec.match(NeoToFabric2612RuleIds.METADATA_FABRIC_MOD_JSON, modsToml, 1).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE,
                "META-INF/neoforge.mods.toml omits required non-blank 'modId'; refusing without guessing a modId.",
            )
            metadataRefused = true
        }
        if (meta.version.isBlank()) {
            exec.match(NeoToFabric2612RuleIds.METADATA_FABRIC_MOD_JSON, modsToml, 1).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE,
                "META-INF/neoforge.mods.toml omits required non-blank 'version'; refusing without guessing a version default.",
            )
            metadataRefused = true
        }
        if (meta.license.isBlank()) {
            exec.match(NeoToFabric2612RuleIds.METADATA_FABRIC_MOD_JSON, modsToml, 1).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE,
                "META-INF/neoforge.mods.toml omits required non-blank 'license'; refusing without guessing a license default.",
            )
            metadataRefused = true
        }
        if (meta.modLoader.isNotBlank() && meta.modLoader != "javafml") {
            exec.match(NeoToFabric2612RuleIds.METADATA_FABRIC_MOD_JSON, modsToml, 1).refuse(
                RefusalCategory.UNSUPPORTED_LOADER_API,
                "META-INF/neoforge.mods.toml declares non-Java modLoader '${meta.modLoader}'; only 'javafml' is supported.",
            )
            metadataRefused = true
        }
        for (dep in meta.dependencies) {
            if (!dep.required) continue
            if (dep.modId.lowercase() in ALLOWED_NEOFORGE_DEPENDS) continue
            exec.match(NeoToFabric2612RuleIds.METADATA_FABRIC_MOD_JSON, modsToml, 1).refuse(
                RefusalCategory.MISSING_TARGET_SDK,
                "META-INF/neoforge.mods.toml declares required dependency '${dep.modId}' (${dep.versionRange}) with no pinned Fabric 26.1.2 target.",
            )
            metadataRefused = true
        }
        if (metadataRefused) {
            return finish()
        }

        // 1. AccessTransformer(s) -> <modId>.accesswidener (before build.gradle and fabric.mod.json)
        var convertedAwName: String? = null
        if (info.accessTransformerFiles.size > 1) {
            exec.match(NeoToFabric2612RuleIds.ACCESS_TRANSFORMER, info.accessTransformerFiles.first(), 1).refuse(
                RefusalCategory.AMBIGUOUS_TARGET,
                "Multiple NeoForge access transformer files found (${info.accessTransformerFiles.map { it.fileName }}); refusing ambiguous merge.",
            )
            return finish()
        }
        val atFile = info.accessTransformerFiles.singleOrNull()
        if (atFile != null && atFile.isRegularFile()) {
            convertedAwName = migrateAccessTransformer(atFile, info.primaryResourceRoot, modId, state, changes, exec)
            state.convertedAccessWidenerFileName = convertedAwName
        }

        // 2. gradle-wrapper.properties -> Gradle 9.5.0 + pinned SHA-256
        val wrapperProps = root.resolve("gradle/wrapper/gradle-wrapper.properties")
        if (wrapperProps.isRegularFile()) {
            val orig = wrapperProps.readText()
            val nl = if (orig.contains("\r\n")) "\r\n" else "\n"
            var updated = Regex("""(?m)^(distributionUrl\s*=\s*).*$""").replace(orig) { m ->
                "${m.groupValues[1]}https\\://services.gradle.org/distributions/gradle-$TARGET_GRADLE_VERSION-bin.zip"
            }
            val shaRx = Regex("""(?m)^distributionSha256Sum\s*=.*$""")
            updated = if (shaRx.containsMatchIn(updated)) {
                shaRx.replace(updated, "distributionSha256Sum=$TARGET_GRADLE_SHA256")
            } else {
                updated.trimEnd() + "${nl}distributionSha256Sum=$TARGET_GRADLE_SHA256$nl"
            }
            if (updated != orig) {
                exec.match(NeoToFabric2612RuleIds.BUILD_GRADLE_WRAPPER, wrapperProps, 1).accept()
                changes.add(
                    Change(
                        wrapperProps,
                        1,
                        "Switch Gradle wrapper to $TARGET_GRADLE_VERSION (pinned SHA-256) for Fabric Loom $TARGET_LOOM_VERSION",
                        "gradle-wrapper.properties (NeoForge 26.1.2)",
                        "gradle-$TARGET_GRADLE_VERSION-bin.zip",
                        Confidence.HIGH,
                        NeoToFabric2612RuleIds.BUILD_GRADLE_WRAPPER,
                    )
                )
                state.stageWrite(wrapperProps, updated)
            }
        }

        // 3. settings.gradle / settings.gradle.kts -> Fabric Maven in pluginManagement
        val settingsFile = info.settingsFile
        if (settingsFile != null && settingsFile.isRegularFile()) {
            val orig = settingsFile.readText()
            val isKts = settingsFile.fileName.toString().endsWith(".kts")
            val updated = migrateSettingsGradle(orig, isKts)
            if (updated != orig) {
                exec.match(NeoToFabric2612RuleIds.BUILD_SETTINGS_GRADLE, settingsFile, 1).accept()
                changes.add(
                    Change(
                        settingsFile,
                        1,
                        "Add Fabric Maven repository to pluginManagement",
                        settingsFile.fileName.toString(),
                        "maven.fabricmc.net",
                        Confidence.HIGH,
                        NeoToFabric2612RuleIds.BUILD_SETTINGS_GRADLE,
                    )
                )
                state.stageWrite(settingsFile, updated)
            }
        }

        // 4. gradle.properties
        val propsFile = root.resolve("gradle.properties")
        if (propsFile.isRegularFile()) {
            val orig = propsFile.readText()
            val nl = if (orig.contains("\r\n")) "\r\n" else "\n"
            val outLines = mutableListOf<String>()
            var changed = false
            val seenKeys = mutableSetOf<String>()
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
                if (key in REMOVED_NEOFORGE_PROPS || key == "org.gradle.java.home" || key == "org.gradle.configuration-cache") {
                    exec.match(NeoToFabric2612RuleIds.BUILD_GRADLE_PROPERTIES, propsFile, idx + 1).accept()
                    changes.add(
                        Change(
                            propsFile,
                            idx + 1,
                            "Remove NeoForge/Loom-incompatible/machine-local property '$key'",
                            line,
                            "(removed)",
                            Confidence.HIGH,
                            NeoToFabric2612RuleIds.BUILD_GRADLE_PROPERTIES,
                        )
                    )
                    changed = true
                    continue
                }
                seenKeys.add(key)
                if (key == "minecraft_version" && oldVal != TARGET_MC_VERSION) {
                    outLines.add("$indent$key$sep$TARGET_MC_VERSION")
                    exec.match(NeoToFabric2612RuleIds.BUILD_GRADLE_PROPERTIES, propsFile, idx + 1).accept()
                    changes.add(
                        Change(
                            propsFile,
                            idx + 1,
                            "Pin minecraft_version to $TARGET_MC_VERSION",
                            "$key=$oldVal",
                            "$key=$TARGET_MC_VERSION",
                            Confidence.HIGH,
                            NeoToFabric2612RuleIds.BUILD_GRADLE_PROPERTIES,
                        )
                    )
                    changed = true
                    continue
                }
                if (key == "loader_version" && oldVal != TARGET_FABRIC_LOADER_VERSION) {
                    outLines.add("$indent$key$sep$TARGET_FABRIC_LOADER_VERSION")
                    changed = true
                    continue
                }
                if (key == "fabric_api_version" && oldVal != TARGET_FABRIC_API_VERSION) {
                    outLines.add("$indent$key$sep$TARGET_FABRIC_API_VERSION")
                    changed = true
                    continue
                }
                if (key == "loom_version" && oldVal != TARGET_LOOM_VERSION) {
                    outLines.add("$indent$key$sep$TARGET_LOOM_VERSION")
                    changed = true
                    continue
                }
                outLines.add(line)
            }
            for ((k, v) in listOf(
                "minecraft_version" to TARGET_MC_VERSION,
                "loader_version" to TARGET_FABRIC_LOADER_VERSION,
                "fabric_api_version" to TARGET_FABRIC_API_VERSION,
                "loom_version" to TARGET_LOOM_VERSION,
            )) {
                if (k !in seenKeys) {
                    outLines.add("$k=$v")
                    exec.match(NeoToFabric2612RuleIds.BUILD_GRADLE_PROPERTIES, propsFile, outLines.size).accept()
                    changes.add(
                        Change(
                            propsFile,
                            outLines.size,
                            "Add $k=$v to gradle.properties",
                            "(absent)",
                            "$k=$v",
                            Confidence.HIGH,
                            NeoToFabric2612RuleIds.BUILD_GRADLE_PROPERTIES,
                        )
                    )
                    changed = true
                }
            }
            if (changed) state.stageWrite(propsFile, outLines.joinToString(nl).trimEnd() + nl)
        }

        // 5. build.gradle / build.gradle.kts (and applied *.gradle helpers) -> Fabric Loom 1.17.21 + Fabric 26.1.2
        val anySourceOrResourceUsesJei = hasJeiReferences(info, state)
        val tomlDeclaresJei = meta.dependencies.any { it.modId.equals("jei", ignoreCase = true) }

        val buildFile = info.buildFile
        if (buildFile != null && buildFile.isRegularFile()) {
            val orig = buildFile.readText()
            val updated = migrateBuildGradle(
                file = buildFile,
                orig = orig,
                isKts = info.isKotlinDsl,
                convertedAwName = convertedAwName,
                allowStripUnusedOptionalJei = !anySourceOrResourceUsesJei && !tomlDeclaresJei,
                isPrimaryBuildScript = true,
                changes = changes,
                exec = exec,
            )
            if (updated != orig) state.stageWrite(buildFile, updated)
        }
        for (appliedFile in info.appliedGradleFiles) {
            if (!appliedFile.isRegularFile()) continue
            val orig = appliedFile.readText()
            val updated = migrateBuildGradle(
                file = appliedFile,
                orig = orig,
                isKts = appliedFile.fileName.toString().endsWith(".kts"),
                convertedAwName = null,
                allowStripUnusedOptionalJei = !anySourceOrResourceUsesJei && !tomlDeclaresJei,
                isPrimaryBuildScript = false,
                changes = changes,
                exec = exec,
            )
            if (updated != orig) state.stageWrite(appliedFile, updated)
        }

        // 6. META-INF/neoforge.mods.toml -> fabric.mod.json
        migrateModsTomlToFabricModJson(modsToml, meta, info, state, convertedAwName, changes, exec)

        // 7. *.mixins.json -> compatibilityLevel JAVA_25
        for (decl in info.mixinDeclarations) {
            val cfgPath = decl.configPath ?: continue
            if (!cfgPath.isRegularFile()) continue
            val orig = cfgPath.readText()
            val obj = runCatching { Json.parseToJsonElement(orig).jsonObject.toMutableMap() }.getOrNull() ?: continue
            var changed = false
            if (obj["compatibilityLevel"]?.jsonPrimitive?.content != "JAVA_25") {
                obj["compatibilityLevel"] = JsonPrimitive("JAVA_25")
                changed = true
            }
            if (obj.remove("refmap") != null) {
                changed = true
            }
            if (changed) {
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n"
                exec.match(NeoToFabric2612RuleIds.METADATA_MIXIN_CONFIG, cfgPath, 1).accept()
                changes.add(
                    Change(
                        cfgPath,
                        1,
                        "Normalize mixin config '${decl.configName}' for Fabric 26.1.2 (JAVA_25, no refmap)",
                        decl.configName,
                        "compatibilityLevel=JAVA_25",
                        Confidence.HIGH,
                        NeoToFabric2612RuleIds.METADATA_MIXIN_CONFIG,
                    )
                )
                state.stageWrite(cfgPath, rendered)
            }
        }

        return finish()
    }

    private fun hasJeiReferences(
        info: NeoToFabric2612ProjectLayout.ProjectInfo,
        state: NeoToFabric2612SdkContext.ProjectState,
    ): Boolean {
        fun containsJei(text: String): Boolean =
            text.contains("mezz.jei.") || text.contains("mezz/jei/")

        val removedNorms = state.removedDatagenFiles.map { it.toAbsolutePath().normalize() }.toSet()
        for (jf in info.allJavaFiles) {
            val norm = jf.toAbsolutePath().normalize()
            if (norm in removedNorms || norm in state.stagedDeletes) continue
            val txt = state.readEffectiveText(norm) ?: continue
            if (containsJei(txt)) return true
        }
        for (resRoot in info.resourceRoots) {
            if (!Files.isDirectory(resRoot)) continue
            val found = Files.walk(resRoot).use { stream ->
                stream.filter { it.isRegularFile() }
                    .anyMatch { rf ->
                        val norm = rf.toAbsolutePath().normalize()
                        if (norm in state.stagedDeletes) return@anyMatch false
                        val size = runCatching { Files.size(norm) }.getOrDefault(Long.MAX_VALUE)
                        if (size > 2L * 1024L * 1024L) return@anyMatch false
                        val txt = state.stagedWrites[norm]
                            ?: runCatching { Files.readAllBytes(norm).toString(ISO_8859_1) }.getOrNull()
                            ?: return@anyMatch false
                        containsJei(txt)
                    }
            }
            if (found) return true
        }
        return false
    }

    private fun migrateAccessTransformer(
        atFile: Path,
        primaryResRoot: Path,
        modId: String,
        state: NeoToFabric2612SdkContext.ProjectState,
        changes: MutableList<Change>,
        exec: RuleExecution,
    ): String? {
        val awLines = mutableListOf("accessWidener v2 official")
        var hadRefusal = false

        for ((idx, rawLine) in atFile.readText().lineSequence().withIndex()) {
            val lineNum = idx + 1
            val stripped = rawLine.substringBefore('#').trim()
            if (stripped.isEmpty()) continue
            if ('*' in stripped) {
                exec.match(NeoToFabric2612RuleIds.ACCESS_TRANSFORMER, atFile, lineNum).refuse(
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "Wildcard NeoForge access transformer entry has no lossless Fabric AccessWidener equivalent: $stripped",
                )
                hadRefusal = true
                continue
            }
            val parts = stripped.split(Regex("\\s+"))
            if (parts.size !in 2..3) {
                exec.match(NeoToFabric2612RuleIds.ACCESS_TRANSFORMER, atFile, lineNum).refuse(
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "Unsupported NeoForge access transformer entry: $stripped",
                )
                hadRefusal = true
                continue
            }
            val modToken = parts[0]
            val removesFinal = modToken.endsWith("-f")
            val baseMod = modToken.removeSuffix("-f")
            if (baseMod !in setOf("public", "protected") || modToken.endsWith("+f")) {
                exec.match(NeoToFabric2612RuleIds.ACCESS_TRANSFORMER, atFile, lineNum).refuse(
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "Unsupported NeoForge access transformer modifier '$modToken' in '$stripped'.",
                )
                hadRefusal = true
                continue
            }
            val ownerDot = parts[1].replace('/', '.')
            val ownerSlash = ownerDot.replace('.', '/')

            if (sdk.hasTargetSdk() && !sdk.targetHasClass(ownerDot)) {
                exec.match(NeoToFabric2612RuleIds.ACCESS_TRANSFORMER, atFile, lineNum).refuse(
                    RefusalCategory.MISSING_TARGET_SDK,
                    "Access transformer target class '$ownerDot' does not exist in pinned Fabric 26.1.2 SDK.",
                )
                hadRefusal = true
                continue
            }

            if (parts.size == 2) {
                awLines.add("accessible class $ownerSlash")
                if (removesFinal) awLines.add("extendable class $ownerSlash")
                continue
            }

            val member = parts[2]
            val parenIdx = member.indexOf('(')
            if (parenIdx > 0) {
                val methodName = member.substring(0, parenIdx)
                val methodDesc = member.substring(parenIdx)
                if (sdk.hasTargetSdk()) {
                    val members = sdk.targetClassMembers(ownerDot)
                    if (members == null || (methodName to methodDesc) !in members.methods) {
                        exec.match(NeoToFabric2612RuleIds.ACCESS_TRANSFORMER, atFile, lineNum).refuse(
                            RefusalCategory.MISSING_TARGET_SDK,
                            "Access transformer target method '$ownerDot#$methodName$methodDesc' not found in pinned Fabric 26.1.2 SDK.",
                        )
                        hadRefusal = true
                        continue
                    }
                }
                awLines.add("accessible method $ownerSlash $methodName $methodDesc")
                if (removesFinal) awLines.add("extendable method $ownerSlash $methodName $methodDesc")
            } else {
                // Field entries in NeoForge AT omit JVM descriptors; Fabric AccessWidener v2 requires the exact descriptor!
                if (!sdk.hasTargetSdk()) {
                    exec.match(NeoToFabric2612RuleIds.ACCESS_TRANSFORMER, atFile, lineNum).refuse(
                        RefusalCategory.MISSING_TARGET_SDK,
                        "NeoForge access transformer field entry '$ownerDot.$member' requires --sdk-lock to resolve its exact JVM field descriptor for Fabric AccessWidener.",
                    )
                    hadRefusal = true
                    continue
                }
                val members = sdk.targetClassMembers(ownerDot)
                val matching = members?.fields?.filter { it.first == member }.orEmpty()
                if (matching.isEmpty()) {
                    exec.match(NeoToFabric2612RuleIds.ACCESS_TRANSFORMER, atFile, lineNum).refuse(
                        RefusalCategory.MISSING_TARGET_SDK,
                        "Access transformer target field '$ownerDot.$member' not found in pinned Fabric 26.1.2 SDK.",
                    )
                    hadRefusal = true
                    continue
                }
                if (matching.size > 1) {
                    exec.match(NeoToFabric2612RuleIds.ACCESS_TRANSFORMER, atFile, lineNum).refuse(
                        RefusalCategory.AMBIGUOUS_TARGET,
                        "Access transformer target field '$ownerDot.$member' matched multiple descriptors in Fabric 26.1.2 SDK.",
                    )
                    hadRefusal = true
                    continue
                }
                val fieldDesc = matching.single().second
                awLines.add("accessible field $ownerSlash $member $fieldDesc")
                if (removesFinal) awLines.add("mutable field $ownerSlash $member $fieldDesc")
            }
        }

        if (hadRefusal) return null

        val awName = "$modId.accesswidener"
        val awPath = primaryResRoot.resolve(awName)
        val content = awLines.joinToString("\n") + "\n"
        exec.match(NeoToFabric2612RuleIds.ACCESS_TRANSFORMER, awPath, 1).accept()
        changes.add(
            Change(
                awPath,
                1,
                "Convert NeoForge access transformer '${atFile.fileName}' to Fabric $awName",
                atFile.fileName.toString(),
                awName,
                Confidence.HIGH,
                NeoToFabric2612RuleIds.ACCESS_TRANSFORMER,
            )
        )
        state.stageWrite(awPath, content)
        state.stageDelete(atFile)
        return awName
    }

    private fun migrateSettingsGradle(orig: String, isKts: Boolean): String {
        var current = orig
        // Remove ModDevGradle settings repositories plugin (incompatible with Fabric Loom / Gradle 9.5)
        current = Regex("""(?m)^[ \t]*id[ \t]*\(?[ \t]*['"]net\.neoforged\.moddev\.repositories['"][ \t]*\)?(?:[ \t]*version[ \t]*\(?[ \t]*['"][^'"\r\n]+['"][ \t]*\)?)?[ \t]*\r?\n?""")
            .replace(current, "")
        // Relax FAIL_ON_PROJECT_REPOS / FAIL_ON_PROJECT_RULES so Fabric Loom & project repositories work cleanly
        current = current.replace("RepositoriesMode.FAIL_ON_PROJECT_REPOS", "RepositoriesMode.PREFER_PROJECT")
        current = current.replace("RulesMode.FAIL_ON_PROJECT_RULES", "RulesMode.PREFER_PROJECT")

        if (current.contains("maven.fabricmc.net")) return current
        val repoSnippet = if (isKts) {
            """        maven {
            name = "Fabric"
            url = uri("https://maven.fabricmc.net/")
        }"""
        } else {
            """        maven {
            name = 'Fabric'
            url = 'https://maven.fabricmc.net/'
        }"""
        }
        val pmRepoRx = Regex("""(pluginManagement\s*\{[\s\S]*?repositories\s*\{)""")
        val pmMatch = pmRepoRx.find(current)
        if (pmMatch != null) {
            return current.replaceRange(pmMatch.range, "${pmMatch.groupValues[1]}\n$repoSnippet")
        }
        return """pluginManagement {
    repositories {
$repoSnippet
        gradlePluginPortal()
        mavenCentral()
    }
}

$current"""
    }

    private fun migrateBuildGradle(
        file: Path,
        orig: String,
        isKts: Boolean,
        convertedAwName: String?,
        allowStripUnusedOptionalJei: Boolean,
        isPrimaryBuildScript: Boolean,
        changes: MutableList<Change>,
        exec: RuleExecution,
    ): String {
        var updated = orig

        // 1. Replace ModDevGradle plugin with Fabric Loom 1.17.21 (horizontal whitespace only so trailing newline is preserved)
        val moddevPluginRx = Regex(
            """\bid[ \t]*\(?[ \t]*(['"])net\.neoforged\.moddev\1[ \t]*\)?(?:[ \t]*version[ \t]*\(?[ \t]*(['"])[^'"\r\n]+\2[ \t]*\)?)?"""
        )
        if (moddevPluginRx.containsMatchIn(updated)) {
            val before = moddevPluginRx.find(updated)!!.value
            val rep = if (isKts) {
                """id("$TARGET_LOOM_PLUGIN") version "$TARGET_LOOM_VERSION""""
            } else {
                """id '$TARGET_LOOM_PLUGIN' version '$TARGET_LOOM_VERSION'"""
            }
            updated = moddevPluginRx.replace(updated, rep)
            exec.match(NeoToFabric2612RuleIds.BUILD_GRADLE_SCRIPT, file, 1).accept()
            changes.add(
                Change(
                    file,
                    1,
                    "Switch plugin from ModDevGradle to Fabric Loom $TARGET_LOOM_VERSION",
                    before,
                    rep,
                    Confidence.HIGH,
                    NeoToFabric2612RuleIds.BUILD_GRADLE_SCRIPT,
                )
            )
        }

        // 2. Remove neoForge { ... } block cleanly by balanced braces
        val afterNeo = removeBalancedBlock(updated, "neoForge")
        if (afterNeo != updated) {
            updated = afterNeo
            exec.match(NeoToFabric2612RuleIds.BUILD_GRADLE_SCRIPT, file, 1).accept()
            changes.add(
                Change(
                    file,
                    1,
                    "Remove ModDevGradle neoForge { ... } block",
                    "neoForge { ... }",
                    "(removed)",
                    Confidence.HIGH,
                    NeoToFabric2612RuleIds.BUILD_GRADLE_SCRIPT,
                )
            )
        }

        // 2b. Remove NeoForge MDK generateModMetadata ProcessResources task block & ideSyncTask wiring
        val afterGenMeta = removeGenerateModMetadataBlock(updated)
        if (afterGenMeta != updated) {
            updated = afterGenMeta
            exec.match(NeoToFabric2612RuleIds.BUILD_GRADLE_SCRIPT, file, 1).accept()
            changes.add(
                Change(
                    file,
                    1,
                    "Remove NeoForge MDK generateModMetadata template task (fabric.mod.json is emitted directly)",
                    "generateModMetadata",
                    "(removed)",
                    Confidence.HIGH,
                    NeoToFabric2612RuleIds.BUILD_GRADLE_SCRIPT,
                )
            )
        }

        // 2c. Declare ModDevGradle-created configurations (localRuntime / localImplementation) if referenced
        if (!isKts) {
            for (cfgName in listOf("localRuntime", "localImplementation")) {
                val extRx = Regex("""(?m)^([ \t]*)((?:runtime|compile)Classpath\.extendsFrom[ \t]+$cfgName\b)""")
                val declRx = Regex("""(?m)^[ \t]*$cfgName[ \t]*(?:\{|$)""")
                val firstExt = extRx.find(updated)
                if (firstExt != null && !declRx.containsMatchIn(updated)) {
                    updated = updated.replaceRange(
                        firstExt.range,
                        "${firstExt.groupValues[1]}$cfgName\n${firstExt.groupValues[1]}${firstExt.groupValues[2]}",
                    )
                    exec.match(NeoToFabric2612RuleIds.BUILD_GRADLE_SCRIPT, file, 1).accept()
                    changes.add(
                        Change(
                            file,
                            1,
                            "Declare Gradle configuration '$cfgName' previously auto-created by ModDevGradle",
                            "extendsFrom $cfgName",
                            "$cfgName; extendsFrom $cfgName",
                            Confidence.HIGH,
                            NeoToFabric2612RuleIds.BUILD_GRADLE_SCRIPT,
                        )
                    )
                }
            }
        }

        // 3. Scan dependency lines, clean retired NeoForge processResources property refs, and rewrite filesMatching
        val outLines = mutableListOf<String>()
        var cleanedProps = false
        for ((idx, line) in updated.split(Regex("""\r?\n""")).withIndex()) {
            val trimmed = line.trim()
            if (NEO_INPUT_PROP_LINE_RX.matches(line) ||
                NEO_IDE_SYNC_LINE_RX.matches(line) ||
                GEN_MOD_METADATA_SRCDIR_RX.matches(line)
            ) {
                cleanedProps = true
                continue
            }
            if (isUnportedNeoForgeModDepLine(trimmed)) {
                val isOptionalUnusedJei = allowStripUnusedOptionalJei &&
                    trimmed.contains("mezz.jei:jei-") &&
                    (trimmed.startsWith("compileOnly") || trimmed.startsWith("localRuntime") || trimmed.startsWith("runtimeOnly"))
                if (isOptionalUnusedJei) {
                    cleanedProps = true
                    continue
                }
                exec.match(NeoToFabric2612RuleIds.BUILD_GRADLE_SCRIPT, file, idx + 1).refuse(
                    RefusalCategory.MISSING_TARGET_SDK,
                    "Required NeoForge-only third-party dependency has no pinned Fabric 26.1.2 target: $trimmed",
                )
            }
            var rewritten = line
            rewritten = rewritten.replace("\"META-INF/neoforge.mods.toml\"", "\"fabric.mod.json\"")
            rewritten = rewritten.replace("'META-INF/neoforge.mods.toml'", "'fabric.mod.json'")
            outLines.add(rewritten)
        }
        updated = outLines.joinToString("\n")
        val afterExpand = stripRemovedNeoExpandEntries(updated)
        if (afterExpand != updated) {
            updated = afterExpand
            cleanedProps = true
        }
        if (cleanedProps) {
            exec.match(NeoToFabric2612RuleIds.BUILD_GRADLE_SCRIPT, file, 1).accept()
            changes.add(
                Change(
                    file,
                    1,
                    "Remove references to retired NeoForge Gradle properties/tasks from build script",
                    "neo_version / neoforge_version / loader_version_range",
                    "(removed)",
                    Confidence.HIGH,
                    NeoToFabric2612RuleIds.BUILD_GRADLE_SCRIPT,
                )
            )
        }

        // 4. Add Fabric Loom repositories, dependencies, optional accessWidenerPath, and Java 25 config (primary build script only)
        val hasFabricDeps = updated.contains("com.mojang:minecraft:") && updated.contains("net.fabricmc:fabric-loader:")
        if (isPrimaryBuildScript && !hasFabricDeps) {
            val awBlock = if (convertedAwName != null) {
                if (isKts) {
                    """
loom {
    accessWidenerPath.set(file("src/main/resources/$convertedAwName"))
}
"""
                } else {
                    """
loom {
    accessWidenerPath = file('src/main/resources/$convertedAwName')
}
"""
                }
            } else ""

            val fabricBlock = if (isKts) {
                """
repositories {
    mavenCentral()
    maven {
        name = "Fabric"
        url = uri("https://maven.fabricmc.net/")
    }
    maven {
        name = "Mojang"
        url = uri("https://libraries.minecraft.net/")
    }
}
$awBlock
dependencies {
    minecraft("com.mojang:minecraft:$TARGET_MC_VERSION")
    implementation("net.fabricmc:fabric-loader:$TARGET_FABRIC_LOADER_VERSION")
    implementation("net.fabricmc.fabric-api:fabric-api:$TARGET_FABRIC_API_VERSION")
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of($TARGET_JAVA))
}
"""
            } else {
                """
repositories {
    mavenCentral()
    maven {
        name = 'Fabric'
        url = 'https://maven.fabricmc.net/'
    }
    maven {
        name = 'Mojang'
        url = 'https://libraries.minecraft.net/'
    }
}
$awBlock
dependencies {
    minecraft "com.mojang:minecraft:$TARGET_MC_VERSION"
    implementation "net.fabricmc:fabric-loader:$TARGET_FABRIC_LOADER_VERSION"
    implementation "net.fabricmc.fabric-api:fabric-api:$TARGET_FABRIC_API_VERSION"
}

java.toolchain.languageVersion = JavaLanguageVersion.of($TARGET_JAVA)
"""
            }
            updated = updated.trimEnd() + "\n" + fabricBlock.trimStart()
            exec.match(NeoToFabric2612RuleIds.BUILD_GRADLE_SCRIPT, file, 1).accept()
            changes.add(
                Change(
                    file,
                    1,
                    "Configure Fabric Loom 1.17.21 dependencies (Minecraft $TARGET_MC_VERSION, Fabric Loader $TARGET_FABRIC_LOADER_VERSION, Fabric API $TARGET_FABRIC_API_VERSION)",
                    "(absent)",
                    "Fabric Loom $TARGET_LOOM_VERSION dependencies",
                    Confidence.HIGH,
                    NeoToFabric2612RuleIds.BUILD_GRADLE_SCRIPT,
                )
            )
        }

        return updated
    }

    private fun migrateModsTomlToFabricModJson(
        modsToml: Path,
        meta: NeoToFabric2612ProjectLayout.NeoForgeModMetadata,
        info: NeoToFabric2612ProjectLayout.ProjectInfo,
        state: NeoToFabric2612SdkContext.ProjectState,
        convertedAwName: String?,
        changes: MutableList<Change>,
        exec: RuleExecution,
    ) {
        val allBuildTexts = buildString {
            info.buildGradleText?.let { appendLine(it) }
            for (af in info.appliedGradleFiles) {
                if (af.isRegularFile()) appendLine(af.readText())
            }
        }
        val versionValue = if ("\${" in meta.version) {
            if (meta.version == "\${mod_version}" && allBuildTexts.contains("mod_version")) {
                "\${mod_version}"
            } else if (allBuildTexts.contains("expand")) {
                "\${version}"
            } else {
                meta.version
            }
        } else {
            meta.version
        }

        val rootObj = linkedMapOf<String, JsonElement>()
        rootObj["schemaVersion"] = JsonPrimitive(1)
        rootObj["id"] = JsonPrimitive(meta.modId)
        rootObj["version"] = JsonPrimitive(versionValue)
        rootObj["name"] = JsonPrimitive(meta.displayName.ifBlank { meta.modId })
        rootObj["description"] = JsonPrimitive(meta.description.ifBlank { meta.displayName.ifBlank { meta.modId } })
        if (meta.authors.isNotEmpty()) {
            rootObj["authors"] = JsonArray(meta.authors.map { JsonPrimitive(it) })
        }
        val contact = linkedMapOf<String, JsonElement>()
        if (!meta.displayURL.isNullOrBlank()) contact["homepage"] = JsonPrimitive(meta.displayURL)
        if (!meta.issueTrackerURL.isNullOrBlank()) contact["issues"] = JsonPrimitive(meta.issueTrackerURL)
        if (contact.isNotEmpty()) rootObj["contact"] = JsonObject(contact)
        rootObj["license"] = JsonPrimitive(meta.license)
        if (!meta.logoFile.isNullOrBlank()) rootObj["icon"] = JsonPrimitive(meta.logoFile)
        rootObj["environment"] = JsonPrimitive("*")

        val entrypoints = linkedMapOf<String, JsonElement>()
        if (state.generatedMainEntrypointFqn.isNotEmpty()) {
            entrypoints["main"] = JsonArray(state.generatedMainEntrypointFqn.distinct().map { JsonPrimitive(it) })
        }
        if (state.generatedClientEntrypointFqn.isNotEmpty()) {
            entrypoints["client"] = JsonArray(state.generatedClientEntrypointFqn.distinct().map { JsonPrimitive(it) })
        }
        if (state.generatedServerEntrypointFqn.isNotEmpty()) {
            entrypoints["server"] = JsonArray(state.generatedServerEntrypointFqn.distinct().map { JsonPrimitive(it) })
        }
        if (entrypoints.isNotEmpty()) {
            rootObj["entrypoints"] = JsonObject(entrypoints)
        }

        if (info.mixinDeclarations.isNotEmpty()) {
            rootObj["mixins"] = JsonArray(info.mixinDeclarations.map { JsonPrimitive(it.configName) })
        }
        if (convertedAwName != null) {
            rootObj["accessWidener"] = JsonPrimitive(convertedAwName)
        }

        val depends = linkedMapOf<String, JsonElement>(
            "fabricloader" to JsonPrimitive(">=0.19.0"),
            "fabric-api" to JsonPrimitive("*"),
            "minecraft" to JsonPrimitive(TARGET_MC_VERSION),
            "java" to JsonPrimitive(">=$TARGET_JAVA"),
        )
        rootObj["depends"] = JsonObject(depends)

        val fmjPath = info.primaryResourceRoot.resolve("fabric.mod.json")
        val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(rootObj)) + "\n"
        exec.match(NeoToFabric2612RuleIds.METADATA_FABRIC_MOD_JSON, fmjPath, 1).accept()
        changes.add(
            Change(
                fmjPath,
                1,
                "Generate fabric.mod.json from META-INF/neoforge.mods.toml and retire neoforge.mods.toml",
                "META-INF/neoforge.mods.toml",
                "fabric.mod.json",
                Confidence.HIGH,
                NeoToFabric2612RuleIds.METADATA_FABRIC_MOD_JSON,
            )
        )
        state.stageWrite(fmjPath, rendered)
        state.stageDelete(modsToml)
    }

    private fun isUnportedNeoForgeModDepLine(trimmed: String): Boolean {
        if (trimmed.startsWith("//") || trimmed.startsWith("/*") || trimmed.startsWith("*")) return false
        return NEOFORGE_ONLY_MOD_COORDS.any { trimmed.contains(it) }
    }

    companion object {
        const val TARGET_MC_VERSION = "26.1.2"
        const val TARGET_FABRIC_LOADER_VERSION = "0.19.5"
        const val TARGET_FABRIC_API_VERSION = "0.155.5+26.1.2"
        const val TARGET_GRADLE_VERSION = "9.5.0"
        const val TARGET_GRADLE_SHA256 = "553c78f50dafcd54d65b9a444649057857469edf836431389695608536d6b746"
        const val TARGET_LOOM_PLUGIN = "net.fabricmc.fabric-loom"
        const val TARGET_LOOM_VERSION = "1.17.21"
        const val TARGET_JAVA = 25

        private val ALLOWED_NEOFORGE_DEPENDS = setOf("neoforge", "minecraft", "java")

        private val REMOVED_NEOFORGE_PROPS = setOf(
            "neo_version",
            "neo_forge_version",
            "neoforge_version",
            "neo_version_range",
            "neoforge_version_range",
            "loader_version_range",
            "parchment_minecraft_version",
            "parchment_mappings_version",
        )

        private val REMOVED_PROP_ALT = REMOVED_NEOFORGE_PROPS.joinToString("|") { Regex.escape(it) }
        private val NEO_INPUT_PROP_LINE_RX = Regex(
            """^\s*inputs\.property\s*\(?.*\b(?:$REMOVED_PROP_ALT)\b.*$"""
        )
        private val NEO_IDE_SYNC_LINE_RX = Regex(
            """^\s*neoForge\.ideSyncTask\b.*$"""
        )
        private val GEN_MOD_METADATA_SRCDIR_RX = Regex(
            """^\s*sourceSets\.main\.resources\.srcDir\s*\(?\s*generateModMetadata\s*\)?\s*$"""
        )
        private val NEO_PROP_REF_PAT =
            """(?:project\.(?:property|findProperty)\s*\(\s*['"](?:$REMOVED_PROP_ALT)['"]\s*\)|(?:project\.)?(?:$REMOVED_PROP_ALT)\b)"""
        private val NEO_EXPAND_SOLO_RX = Regex(
            """(?m)^[ \t]*expand[ \t]*\(?(?:mapOf\s*\()?[ \t]*['"][A-Za-z0-9_.-]+['"][ \t]*(?::|to)[ \t]*$NEO_PROP_REF_PAT[ \t]*\)?\)?[ \t]*\r?\n?"""
        )
        private val NEO_EXPAND_LEADING_ENTRY_RX = Regex(
            """['"]?[A-Za-z0-9_.-]+['"]?[ \t]*(?::|to)[ \t]*$NEO_PROP_REF_PAT[ \t]*,[ \t]*(?:\r?\n[ \t]*)?"""
        )
        private val NEO_EXPAND_TRAILING_ENTRY_RX = Regex(
            """,[ \t]*(?:\r?\n[ \t]*)?['"]?[A-Za-z0-9_.-]+['"]?[ \t]*(?::|to)[ \t]*$NEO_PROP_REF_PAT"""
        )

        private fun stripRemovedNeoExpandEntries(text: String): String {
            var current = NEO_EXPAND_SOLO_RX.replace(text, "")
            current = NEO_EXPAND_LEADING_ENTRY_RX.replace(current, "")
            current = NEO_EXPAND_TRAILING_ENTRY_RX.replace(current, "")
            return current
        }

        private fun removeGenerateModMetadataBlock(text: String): String {
            val rx = Regex("""(?m)^[ \t]*(?:var|val|def)[ \t]+generateModMetadata[ \t]*=[ \t]*tasks\.register[^{]*\{""")
            var current = text
            while (true) {
                val match = rx.find(current) ?: break
                val start = match.range.first
                var idx = match.range.last
                var depth = 0
                var inSingle = false
                var inDouble = false
                var inLineComment = false
                var inBlockComment = false
                while (idx < current.length) {
                    val c = current[idx]
                    val next = current.getOrNull(idx + 1)
                    when {
                        inLineComment -> if (c == '\n') inLineComment = false
                        inBlockComment -> if (c == '*' && next == '/') { inBlockComment = false; idx++ }
                        inSingle -> if (c == '\\') idx++ else if (c == '\'') inSingle = false
                        inDouble -> if (c == '\\') idx++ else if (c == '"') inDouble = false
                        c == '/' && next == '/' -> { inLineComment = true; idx++ }
                        c == '/' && next == '*' -> { inBlockComment = true; idx++ }
                        c == '\'' -> inSingle = true
                        c == '"' -> inDouble = true
                        c == '{' -> depth++
                        c == '}' -> {
                            depth--
                            if (depth == 0) {
                                var end = idx + 1
                                while (end < current.length && (current[end] == '\r' || current[end] == '\n')) end++
                                current = current.removeRange(start, end)
                                break
                            }
                        }
                    }
                    idx++
                }
                if (depth != 0) break
            }
            return current
        }

        private val NEOFORGE_ONLY_MOD_COORDS = listOf(
            "top.theillusivec4.curios:curios-neoforge:",
            "software.bernie.geckolib:geckolib-neoforge-",
            "mezz.jei:jei-",
            "com.simibubi.create:create-",
            "dev.engine-room.flywheel:flywheel-neoforge-",
            "dev.architectury:architectury-neoforge:",
            "me.shedaniel.cloth:cloth-config-neoforge:",
            "thedarkcolour:kotlinforforge-neoforge:",
        )

        fun removeBalancedBlock(text: String, blockName: String): String {
            val rx = Regex("""(?m)^[ \t]*${Regex.escape(blockName)}[ \t]*\{""")
            var current = text
            while (true) {
                val match = rx.find(current) ?: break
                val start = match.range.first
                var idx = match.range.last
                var depth = 0
                var inSingle = false
                var inDouble = false
                var inLineComment = false
                var inBlockComment = false
                while (idx < current.length) {
                    val c = current[idx]
                    val next = current.getOrNull(idx + 1)
                    when {
                        inLineComment -> if (c == '\n') inLineComment = false
                        inBlockComment -> if (c == '*' && next == '/') { inBlockComment = false; idx++ }
                        inSingle -> if (c == '\\') idx++ else if (c == '\'') inSingle = false
                        inDouble -> if (c == '\\') idx++ else if (c == '"') inDouble = false
                        c == '/' && next == '/' -> { inLineComment = true; idx++ }
                        c == '/' && next == '*' -> { inBlockComment = true; idx++ }
                        c == '\'' -> inSingle = true
                        c == '"' -> inDouble = true
                        c == '{' -> depth++
                        c == '}' -> {
                            depth--
                            if (depth == 0) {
                                var end = idx + 1
                                while (end < current.length && (current[end] == '\r' || current[end] == '\n')) end++
                                current = current.removeRange(start, end)
                                break
                            }
                        }
                    }
                    idx++
                }
                if (depth != 0) break
            }
            return current
        }
    }
}
