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
            val result = exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds)).safeDecisions(root)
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
        if (!modId.matches(Regex("[a-z][a-z0-9_-]{1,63}"))) {
            exec.match(NeoToFabric2612RuleIds.METADATA_FABRIC_MOD_JSON, modsToml, 1).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE, "Invalid Fabric modId for generated resources.",
            )
            return finish()
        }
        val breaks = linkedMapOf<String, JsonElement>()
        for (dep in meta.dependencies) {
            if (dep.owner != modId || dep.type !in setOf("required", "optional", "incompatible") ||
                dep.side !in setOf("BOTH", "CLIENT", "SERVER")
            ) {
                exec.match(NeoToFabric2612RuleIds.METADATA_FABRIC_MOD_JSON, modsToml, 1).refuse(
                    RefusalCategory.NON_LOSSLESS_FEATURE, "Unsupported dependency type, owner or side for '${dep.modId}' (${dep.type}).",
                )
                metadataRefused = true
                continue
            }
            if (dep.type == "incompatible") {
                val constraint = fabricBreak(dep.versionRange)
                if (dep.side != "BOTH" || constraint == null || dep.modId in breaks ||
                    dep.modId in ALLOWED_NEOFORGE_DEPENDS || !dep.modId.matches(Regex("[a-z][a-z0-9_-]{1,63}"))
                ) {
                    exec.match(NeoToFabric2612RuleIds.METADATA_FABRIC_MOD_JSON, modsToml, 1).refuse(
                        RefusalCategory.NON_LOSSLESS_FEATURE, "Cannot preserve incompatible dependency '${dep.modId}' range or side.",
                    )
                    metadataRefused = true
                } else {
                    breaks[dep.modId] = JsonPrimitive(constraint)
                }
                continue
            }
            if (dep.type == "optional" || dep.modId.lowercase() in ALLOWED_NEOFORGE_DEPENDS) continue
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
        if (atFile != null || state.autoWidenedAwEntries.isNotEmpty()) {
            val awName = "$modId.accesswidener"
            val awPath = info.primaryResourceRoot.resolve(awName)
            val awLines = if (atFile != null) {
                migrateAccessTransformer(state.project.checkFile(atFile), exec)?.toMutableSet() ?: return finish()
            } else linkedSetOf("accessWidener v2 official")
            val prior = awLines.size
            awLines.addAll(state.autoWidenedAwEntries)
            val addedCount = awLines.size - prior
            val content = awLines.joinToString("\n") + "\n"
            if (!stageResource(info, state, awName, content)) {
                exec.match(NeoToFabric2612RuleIds.ACCESS_TRANSFORMER, awPath, 1).refuse(
                    RefusalCategory.AMBIGUOUS_TARGET, "Generated access widener collides with an existing resource.",
                )
                return finish()
            }
            convertedAwName = awName
            state.convertedAccessWidenerFileName = awName
            if (atFile != null) {
                exec.match(NeoToFabric2612RuleIds.ACCESS_TRANSFORMER, awPath, 1).accept()
                changes.add(Change(awPath, 1, "Convert NeoForge access transformer to Fabric $awName",
                    atFile.fileName.toString(), awName, Confidence.HIGH, NeoToFabric2612RuleIds.ACCESS_TRANSFORMER))
                state.stageDelete(atFile)
            }
            if (addedCount > 0) {
                exec.match(NeoToFabric2612RuleIds.ACCESS_TRANSFORMER, awPath, 1).accept()
                changes.add(
                    Change(
                        awPath,
                        1,
                        "Emit $addedCount SDK-verified Fabric AccessWidener entry(ies) for NeoForge-widened vanilla member(s)",
                        "(NeoForge-widened vanilla access)",
                        awName,
                        Confidence.HIGH,
                        NeoToFabric2612RuleIds.ACCESS_TRANSFORMER,
                    )
                )
            }
        }

        // 2. gradle-wrapper.properties -> Gradle 9.5.0 + pinned SHA-256 (update if present, create if omitted by upstream repo)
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
        } else {
            val freshWrapper = listOf(
                "distributionBase=GRADLE_USER_HOME",
                "distributionPath=wrapper/dists",
                "distributionUrl=https\\://services.gradle.org/distributions/gradle-$TARGET_GRADLE_VERSION-bin.zip",
                "distributionSha256Sum=$TARGET_GRADLE_SHA256",
                "zipStoreBase=GRADLE_USER_HOME",
                "zipStorePath=wrapper/dists",
            ).joinToString("\n") + "\n"
            exec.match(NeoToFabric2612RuleIds.BUILD_GRADLE_WRAPPER, wrapperProps, 1).accept()
            changes.add(
                Change(
                    wrapperProps,
                    1,
                    "Create Gradle $TARGET_GRADLE_VERSION wrapper properties (pinned SHA-256) for Fabric Loom $TARGET_LOOM_VERSION",
                    "(missing gradle-wrapper.properties)",
                    "gradle-$TARGET_GRADLE_VERSION-bin.zip",
                    Confidence.HIGH,
                    NeoToFabric2612RuleIds.BUILD_GRADLE_WRAPPER,
                )
            )
            state.stageWrite(wrapperProps, freshWrapper)
        }

        // 3. settings.gradle / settings.gradle.kts -> Fabric Maven in pluginManagement / dependencyResolutionManagement (preserving author policy)
        val settingsFile = info.settingsFile
        if (settingsFile != null && settingsFile.isRegularFile()) {
            val orig = settingsFile.readText()
            val isKts = settingsFile.fileName.toString().endsWith(".kts")
            val updated = migrateSettingsGradle(settingsFile, orig, isKts, changes, exec)
            if (updated != orig) {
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

        // 5. META-INF/neoforge.mods.toml -> fabric.mod.json (emit first so build.gradle knows whether Groovy expand is safe/needed)
        val renderedFabricModJson = migrateModsTomlToFabricModJson(modsToml, meta, info, state, convertedAwName, breaks, changes, exec)
            ?: return finish()
        // Groovy Copy.expand uses SimpleTemplateEngine which unescapes JSON backslash escapes (\n, \", \\) into raw control chars;
        // when fabric.mod.json has JSON escapes and zero ${...} placeholders, do NOT route it through filesMatching expand!
        val rewriteFilesMatchingToFabricModJson = !('\\' in renderedFabricModJson && "\${" !in renderedFabricModJson)

        // 6. build.gradle / build.gradle.kts (and applied *.gradle helpers) -> Fabric Loom 1.17.21 + Fabric 26.1.2
        // Do not infer a dependency's mod id from its Maven group or artifact.
        val allowOptionalRemoval = meta.dependencies.all {
            it.type == "required" && it.modId.lowercase() in ALLOWED_NEOFORGE_DEPENDS
        } && !hasJeiReferences(info, state)

        val buildFile = info.buildFile
        if (buildFile != null && buildFile.isRegularFile()) {
            val orig = buildFile.readText()
            val updated = migrateBuildGradle(
                file = buildFile,
                orig = orig,
                isKts = info.isKotlinDsl,
                convertedAwName = convertedAwName,
                allowStripUnusedOptionalJei = allowOptionalRemoval,
                isPrimaryBuildScript = true,
                rewriteFilesMatchingToFabricModJson = rewriteFilesMatchingToFabricModJson,
                needsNightConfigCore = state.needsNightConfigCore,
                needsNightConfigToml = state.needsNightConfigToml,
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
                allowStripUnusedOptionalJei = allowOptionalRemoval,
                isPrimaryBuildScript = false,
                rewriteFilesMatchingToFabricModJson = rewriteFilesMatchingToFabricModJson,
                needsNightConfigCore = false,
                needsNightConfigToml = false,
                changes = changes,
                exec = exec,
            )
            if (updated != orig) state.stageWrite(appliedFile, updated)
        }

        // 7. *.mixins.json -> compatibilityLevel JAVA_25
        for (decl in info.mixinDeclarations) {
            val cfgPath = state.project.checkFile(decl.configPath)
            val obj = decl.document.toMutableMap()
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
            val txt = state.readEffectiveText(norm) ?: return true
            if (containsJei(txt)) return true
        }
        for (resRoot in info.resourceRoots) {
            if (!Files.isDirectory(resRoot)) continue
            val found = Files.walk(resRoot).use { stream ->
                stream.filter { it.isRegularFile() }
                    .anyMatch { rf ->
                        val norm = rf.toAbsolutePath().normalize()
                        if (norm in state.stagedDeletes) return@anyMatch false
                        if (containsJei(rf.fileName.toString())) return@anyMatch true
                        val size = runCatching { Files.size(norm) }.getOrNull() ?: return@anyMatch true
                        if (size > 2L * 1024L * 1024L) return@anyMatch true
                        val txt = state.stagedWrites[norm]
                            ?: runCatching { Files.readAllBytes(state.project.checkFile(norm)).toString(ISO_8859_1) }.getOrNull()
                            ?: return@anyMatch true
                        containsJei(txt)
                    }
            }
            if (found) return true
        }
        return false
    }

    private fun stageResource(
        info: NeoToFabric2612ProjectLayout.ProjectInfo,
        state: NeoToFabric2612SdkContext.ProjectState,
        name: String,
        content: String,
    ): Boolean {
        val path = state.project.resolve(info.primaryResourceRoot, name)
        if (info.resourceRoots.any {
                val other = state.project.resolve(it, name)
                other != path && !Files.notExists(other)
            }) return false
        return state.stageGenerated(path, content)
    }

    private fun fabricBreak(range: String): String? {
        // Only numeric, bounded Maven intervals and exact pins have a reviewed mapping here.
        val version = """(?:0|[1-9]\d*)(?:\.(?:0|[1-9]\d*)){0,2}"""
        fun components(value: String) = value.split('.').map { it.toIntOrNull() }.let { parts ->
            if (parts.any { it == null }) null else List(3) { parts.getOrNull(it) ?: 0 }
        }
        Regex("""\[($version)]""").matchEntire(range)?.let {
            val exact = it.groupValues[1]
            return if (components(exact) != null) "=$exact" else null
        }
        val bounds = Regex("""([(\[])($version),($version)([)\]])""").matchEntire(range) ?: return null
        val (left, low, high, right) = bounds.destructured
        val lo = components(low) ?: return null
        val hi = components(high) ?: return null
        val difference = lo.indices.firstOrNull { lo[it] != hi[it] } ?: return null
        if (lo[difference] > hi[difference]) return null
        val lower = if (left == "[") ">=" else ">"
        val upper = if (right == "]") "<=" else "<"
        return "$lower$low $upper$high"
    }

    private fun migrateAccessTransformer(
        atFile: Path,
        exec: RuleExecution,
    ): List<String>? {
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

        return if (hadRefusal) null else awLines
    }

    private fun migrateSettingsGradle(
        file: Path,
        orig: String,
        isKts: Boolean,
        changes: MutableList<Change>,
        exec: RuleExecution,
    ): String {
        val maskedOrig = stripGradleCommentsAndStrings(orig)
        val policyRx = Regex("""\b(?:RepositoriesMode\.)?FAIL_ON_PROJECT_REPOS\b|\b(?:RulesMode\.)?FAIL_ON_PROJECT_RULES\b""")
        val policyMatches = policyRx.findAll(maskedOrig).toList()
        if (policyMatches.isNotEmpty()) {
            val first = policyMatches.first()
            val lineNum = orig.substring(0, first.range.first).count { it == '\n' } + 1
            val foundModes = policyMatches.map { it.value }.distinct().joinToString(", ")
            exec.match(NeoToFabric2612RuleIds.BUILD_SETTINGS_GRADLE, file, lineNum).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE,
                "${file.fileName} enforces $foundModes, which is incompatible with Fabric Loom $TARGET_LOOM_VERSION plugin-managed project repositories/rules; ModPorter refuses to silently weaken the author's repository/rules policy.",
            )
            return orig
        }

        var current = orig
        val nl = if (orig.contains("\r\n")) "\r\n" else "\n"

        // 1. Remove ModDevGradle settings repositories plugin strictly inside top-level plugins { ... } block (never touching comments/strings)
        val pluginsBlock = findGradleBlock(current, "plugins")
        if (pluginsBlock != null) {
            val bodyStart = pluginsBlock.first + 1
            val bodyEnd = pluginsBlock.last
            val body = current.substring(bodyStart, bodyEnd)
            val bodyMasked = stripGradleCommentsAndStrings(body)
            val moddevSettingsRx = Regex(
                """(?m)^[ \t]*id[ \t]*\(?[ \t]*['"]net\.neoforged\.moddev\.repositories['"][ \t]*\)?(?:[ \t]*version[ \t]*\(?[ \t]*['"][^'"\r\n]+['"][ \t]*\)?)?[ \t]*\r?\n?"""
            )
            val toRemove = moddevSettingsRx.findAll(body).filter { m ->
                val leadingCode = bodyMasked.substring(m.range.first, m.range.last + 1)
                leadingCode.contains("id")
            }.toList()
            if (toRemove.isNotEmpty()) {
                var newBody = body
                for (m in toRemove.asReversed()) {
                    newBody = newBody.removeRange(m.range)
                }
                current = current.replaceRange(bodyStart, bodyEnd, newBody)
                exec.match(NeoToFabric2612RuleIds.BUILD_SETTINGS_GRADLE, file, 1).accept()
                changes.add(
                    Change(
                        file,
                        1,
                        "Remove ModDevGradle settings plugin 'net.neoforged.moddev.repositories' from plugins block",
                        "id 'net.neoforged.moddev.repositories'",
                        "(removed)",
                        Confidence.HIGH,
                        NeoToFabric2612RuleIds.BUILD_SETTINGS_GRADLE,
                    )
                )
            }
        }

        val fabricRepoSnippet = if (isKts) {
            """        maven {
            name = "Fabric"
            url = uri("https://maven.fabricmc.net/")
        }"""
        } else {
            """        maven {
            name = 'Fabric'
            url = 'https://maven.fabricmc.net/'
        }"""
        }.replace("\n", nl)

        val mojangRepoSnippet = if (isKts) {
            """        maven {
            name = "Mojang"
            url = uri("https://libraries.minecraft.net/")
        }"""
        } else {
            """        maven {
            name = 'Mojang'
            url = 'https://libraries.minecraft.net/'
        }"""
        }.replace("\n", nl)

        // 2. Add Fabric Maven strictly inside pluginManagement { repositories { ... } } (comment/string-aware)
        val pmBlock = findGradleBlock(current, "pluginManagement")
        if (pmBlock != null) {
            val pmBodyRange = (pmBlock.first + 1) until pmBlock.last
            val pmRepos = findGradleBlock(current, "repositories", pmBodyRange)
            if (pmRepos != null) {
                val repoBody = current.substring(pmRepos.first + 1, pmRepos.last)
                if (!codeContainsUrl(repoBody, "maven.fabricmc.net")) {
                    current = current.replaceRange(pmRepos.first + 1, pmRepos.first + 1, "$nl$fabricRepoSnippet$nl")
                    exec.match(NeoToFabric2612RuleIds.BUILD_SETTINGS_GRADLE, file, 1).accept()
                    changes.add(
                        Change(
                            file,
                            1,
                            "Add Fabric Maven repository to pluginManagement.repositories",
                            file.fileName.toString(),
                            "maven.fabricmc.net",
                            Confidence.HIGH,
                            NeoToFabric2612RuleIds.BUILD_SETTINGS_GRADLE,
                        )
                    )
                }
            } else {
                val insertRepos = """${nl}    repositories {
$fabricRepoSnippet
        gradlePluginPortal()
        mavenCentral()
    }""".replace("\n", nl)
                current = current.replaceRange(pmBlock.first + 1, pmBlock.first + 1, insertRepos)
                exec.match(NeoToFabric2612RuleIds.BUILD_SETTINGS_GRADLE, file, 1).accept()
                changes.add(
                    Change(
                        file,
                        1,
                        "Add repositories block with Fabric Maven to pluginManagement",
                        file.fileName.toString(),
                        "maven.fabricmc.net",
                        Confidence.HIGH,
                        NeoToFabric2612RuleIds.BUILD_SETTINGS_GRADLE,
                    )
                )
            }
        } else {
            val header = """pluginManagement {
    repositories {
$fabricRepoSnippet
        gradlePluginPortal()
        mavenCentral()
    }
}

""".replace("\n", nl)
            current = header + current
            exec.match(NeoToFabric2612RuleIds.BUILD_SETTINGS_GRADLE, file, 1).accept()
            changes.add(
                Change(
                    file,
                    1,
                    "Add pluginManagement block with Fabric Maven repository",
                    file.fileName.toString(),
                    "maven.fabricmc.net",
                    Confidence.HIGH,
                    NeoToFabric2612RuleIds.BUILD_SETTINGS_GRADLE,
                )
            )
        }

        // 3. If dependencyResolutionManagement { repositories { ... } } exists (with compatible mode), also add Fabric & Mojang Maven there
        val drmBlock = findGradleBlock(current, "dependencyResolutionManagement")
        if (drmBlock != null) {
            val drmBodyRange = (drmBlock.first + 1) until drmBlock.last
            val drmRepos = findGradleBlock(current, "repositories", drmBodyRange)
            if (drmRepos != null) {
                val repoBody = current.substring(drmRepos.first + 1, drmRepos.last)
                val toInsert = buildList {
                    if (!codeContainsUrl(repoBody, "maven.fabricmc.net")) add(fabricRepoSnippet)
                    if (!codeContainsUrl(repoBody, "libraries.minecraft.net")) add(mojangRepoSnippet)
                }
                if (toInsert.isNotEmpty()) {
                    current = current.replaceRange(
                        drmRepos.first + 1,
                        drmRepos.first + 1,
                        nl + toInsert.joinToString(nl) + nl,
                    )
                    exec.match(NeoToFabric2612RuleIds.BUILD_SETTINGS_GRADLE, file, 1).accept()
                    changes.add(
                        Change(
                            file,
                            1,
                            "Add Fabric/Mojang Maven repository(ies) to dependencyResolutionManagement.repositories",
                            file.fileName.toString(),
                            "maven.fabricmc.net",
                            Confidence.HIGH,
                            NeoToFabric2612RuleIds.BUILD_SETTINGS_GRADLE,
                        )
                    )
                }
            }
        }

        return current
    }

    private fun migrateBuildGradle(
        file: Path,
        orig: String,
        isKts: Boolean,
        convertedAwName: String?,
        allowStripUnusedOptionalJei: Boolean,
        isPrimaryBuildScript: Boolean,
        rewriteFilesMatchingToFabricModJson: Boolean,
        needsNightConfigCore: Boolean,
        needsNightConfigToml: Boolean,
        changes: MutableList<Change>,
        exec: RuleExecution,
    ): String {
        var updated = orig

        // 1. Replace ModDevGradle plugin with Fabric Loom 1.17.21 strictly inside top-level plugins { ... } block (comment/string-aware)
        val moddevPluginRx = Regex(
            """\bid[ \t]*\(?[ \t]*(['"])net\.neoforged\.moddev\1[ \t]*\)?(?:[ \t]*version[ \t]*\(?[ \t]*(['"])[^'"\r\n]+\2[ \t]*\)?)?"""
        )
        val pluginsRange = findGradleBlock(updated, "plugins")
        if (pluginsRange != null) {
            val bodyStart = pluginsRange.first + 1
            val bodyEnd = pluginsRange.last
            val body = updated.substring(bodyStart, bodyEnd)
            val bodyMasked = stripGradleCommentsAndStrings(body)
            val matches = moddevPluginRx.findAll(body).filter { m ->
                bodyMasked.substring(m.range.first, m.range.last + 1).contains("id")
            }.toList()
            if (matches.isNotEmpty()) {
                val before = matches.first().value
                val rep = if (isKts) {
                    """id("$TARGET_LOOM_PLUGIN") version "$TARGET_LOOM_VERSION""""
                } else {
                    """id '$TARGET_LOOM_PLUGIN' version '$TARGET_LOOM_VERSION'"""
                }
                var newBody = body
                for (m in matches.asReversed()) {
                    newBody = newBody.replaceRange(m.range, rep)
                }
                updated = updated.replaceRange(bodyStart, bodyEnd, newBody)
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

        // Remove only a complete optional declaration from an unambiguous dependency block.
        val beforeOptionalRemoval = updated
        if (allowStripUnusedOptionalJei) updated = stripOptionalJeiDeclarations(updated)
        if (updated != beforeOptionalRemoval) {
            exec.match(NeoToFabric2612RuleIds.BUILD_GRADLE_SCRIPT, file, 1).accept()
            changes.add(Change(file, 1, "Remove unreferenced optional NeoForge JEI declarations",
                JEI_GROUP, "(removed)", Confidence.HIGH, NeoToFabric2612RuleIds.BUILD_GRADLE_SCRIPT))
        }
        // 3. Scan dependency lines, clean retired NeoForge processResources property refs, and rewrite filesMatching (comment-aware)
        val outLines = mutableListOf<String>()
        var cleanedProps = false
        val rawLines = updated.split(Regex("""\r?\n"""))
        val commentMaskedLines = maskGradleCommentsPreservingOffsets(updated).split(Regex("""\r?\n"""))
        for ((idx, line) in rawLines.withIndex()) {
            val codeOnlyLine = commentMaskedLines.getOrElse(idx) { line }
            val codeTrimmed = codeOnlyLine.trim()
            if (codeTrimmed.isNotEmpty() && ';' !in codeOnlyLine.trimEnd().removeSuffix(";") && (
                    NEO_INPUT_PROP_LINE_RX.matches(codeOnlyLine) ||
                        NEO_IDE_SYNC_LINE_RX.matches(codeOnlyLine) ||
                        GEN_MOD_METADATA_SRCDIR_RX.matches(codeOnlyLine)
                    )
            ) {
                cleanedProps = true
                continue
            }
            if (codeTrimmed.isNotEmpty() && isUnportedNeoForgeModDepLine(codeTrimmed)) {
                exec.match(NeoToFabric2612RuleIds.BUILD_GRADLE_SCRIPT, file, idx + 1).refuse(
                    RefusalCategory.MISSING_TARGET_SDK,
                    "Required NeoForge-only third-party dependency has no pinned Fabric 26.1.2 target: ${line.trim()}",
                )
            }
            var rewritten = line
            if (rewriteFilesMatchingToFabricModJson && codeTrimmed.isNotEmpty() &&
                (codeOnlyLine.contains("\"META-INF/neoforge.mods.toml\"") || codeOnlyLine.contains("'META-INF/neoforge.mods.toml'"))
            ) {
                val commentIdx = findLineCommentStart(rewritten)
                val codePart = if (commentIdx >= 0) rewritten.substring(0, commentIdx) else rewritten
                val commentPart = if (commentIdx >= 0) rewritten.substring(commentIdx) else ""
                val newCode = codePart
                    .replace("\"META-INF/neoforge.mods.toml\"", "\"fabric.mod.json\"")
                    .replace("'META-INF/neoforge.mods.toml'", "'fabric.mod.json'")
                rewritten = newCode + commentPart
            }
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

            val nightConfigDeps = buildString {
                if (needsNightConfigCore) {
                    if (isKts) {
                        appendLine("""    implementation("com.electronwill.night-config:core:$TARGET_NIGHT_CONFIG_VERSION")""")
                        appendLine("""    include("com.electronwill.night-config:core:$TARGET_NIGHT_CONFIG_VERSION")""")
                    } else {
                        appendLine("""    implementation "com.electronwill.night-config:core:$TARGET_NIGHT_CONFIG_VERSION"""")
                        appendLine("""    include "com.electronwill.night-config:core:$TARGET_NIGHT_CONFIG_VERSION"""")
                    }
                }
                if (needsNightConfigToml) {
                    if (isKts) {
                        appendLine("""    implementation("com.electronwill.night-config:toml:$TARGET_NIGHT_CONFIG_VERSION")""")
                        appendLine("""    include("com.electronwill.night-config:toml:$TARGET_NIGHT_CONFIG_VERSION")""")
                    } else {
                        appendLine("""    implementation "com.electronwill.night-config:toml:$TARGET_NIGHT_CONFIG_VERSION"""")
                        appendLine("""    include "com.electronwill.night-config:toml:$TARGET_NIGHT_CONFIG_VERSION"""")
                    }
                }
            }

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
$nightConfigDeps}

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
$nightConfigDeps}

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
        breaks: Map<String, JsonElement>,
        changes: MutableList<Change>,
        exec: RuleExecution,
    ): String? {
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
        if (breaks.isNotEmpty()) rootObj["breaks"] = JsonObject(breaks)

        val fmjPath = info.primaryResourceRoot.resolve("fabric.mod.json")
        val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(rootObj)) + "\n"
        if (!stageResource(info, state, "fabric.mod.json", rendered)) {
            exec.match(NeoToFabric2612RuleIds.METADATA_FABRIC_MOD_JSON, fmjPath, 1).refuse(
                RefusalCategory.AMBIGUOUS_TARGET, "Generated fabric.mod.json collides with an existing resource.",
            )
            return null
        }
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
        state.stageDelete(modsToml)
        return rendered
    }

    private fun stripOptionalJeiDeclarations(text: String): String {
        if (JEI_GROUP !in text) return text
        val masked = stripGradleCommentsAndStrings(text)
        val uncommented = maskGradleCommentsPreservingOffsets(text)
        val spans = mutableListOf<IntRange>()
        var start = 0
        while (start < text.length) {
            val block = findGradleBlock(text, "dependencies", start until text.length) ?: break
            var statement = block.first + 1
            var depth = 0
            for (i in statement..block.last) {
                val ch = masked[i]
                if (depth == 0 && (ch == ';' || ch == '\n' || i == block.last)) {
                    val code = uncommented.substring(statement, i)
                    val match = OPTIONAL_JEI.matchEntire(code)
                    if (match != null) {
                        val call = match.groups[1]!!.range
                        val span = (statement + call.first)..(statement + call.last)
                        if (masked[span.first].isLetter() && text.substring(span) == match.groupValues[1]) {
                            spans.add(span)
                            if (ch == ';') spans.add(i..i)
                        }
                    }
                    statement = i + 1
                } else if (ch in "{([") depth++ else if (ch in "})]") depth--
            }
            start = block.last + 1
        }
        return spans.asReversed().fold(text) { script, span -> script.removeRange(span) }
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
        const val TARGET_NIGHT_CONFIG_VERSION = "3.8.3"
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
            fun removeCommentSafe(src: String, rx: Regex): String {
                val noComments = maskGradleCommentsPreservingOffsets(src)
                val matches = rx.findAll(noComments).toList()
                if (matches.isEmpty()) return src
                var cur = src
                for (m in matches.asReversed()) {
                    cur = cur.removeRange(m.range)
                }
                return cur
            }
            var current = removeCommentSafe(text, NEO_EXPAND_SOLO_RX)
            current = removeCommentSafe(current, NEO_EXPAND_LEADING_ENTRY_RX)
            current = removeCommentSafe(current, NEO_EXPAND_TRAILING_ENTRY_RX)
            return current
        }

        private fun removeGenerateModMetadataBlock(text: String): String {
            val rx = Regex("""(?m)^[ \t]*(?:var|val|def)[ \t]+generateModMetadata[ \t]*=[ \t]*tasks\.register[^{]*\{""")
            var current = text
            while (true) {
                val masked = stripGradleCommentsAndStrings(current)
                val match = rx.find(masked) ?: break
                val start = match.range.first
                var idx = match.range.last
                var depth = 0
                while (idx < masked.length) {
                    when (masked[idx]) {
                        '{' -> depth++
                        '}' -> {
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

        private const val JEI_GROUP = "mezz.jei"
        private val OPTIONAL_JEI = Regex(
            """\s*((?:compileOnly|localRuntime|runtimeOnly)\s*(?:\(\s*(['"])mezz\.jei:jei-[\w.+-]+-neoforge(?:-api)?:[\w.+-]+\2\s*\)|\s+(['"])mezz\.jei:jei-[\w.+-]+-neoforge(?:-api)?:[\w.+-]+\3))\s*"""
        )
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
            var current = text
            while (true) {
                val blockRange = findGradleBlock(current, blockName) ?: break
                var headerStart = blockRange.first
                while (headerStart > 0 && current[headerStart - 1] != '\n') headerStart--
                var end = blockRange.last + 1
                while (end < current.length && (current[end] == '\r' || current[end] == '\n')) end++
                current = current.removeRange(headerStart, end)
            }
            return current
        }

        /**
         * Replaces characters inside Gradle/Groovy/Kotlin comments (`//`, `/* */`) and string literals
         * (`'...'`, `"..."`, `'''...'''`, `"""..."""`) with spaces, preserving 1-to-1 character offsets
         * and newlines so regex/brace scans never touch comments or strings.
         */
        fun stripGradleCommentsAndStrings(text: String): String {
            val out = CharArray(text.length) { ' ' }
            var i = 0
            while (i < text.length) {
                val c = text[i]
                val next = text.getOrNull(i + 1)
                val next2 = text.getOrNull(i + 2)
                when {
                    c == '/' && next == '/' -> {
                        while (i < text.length && text[i] != '\n') i++
                        if (i < text.length) {
                            out[i] = '\n'
                            i++
                        }
                    }
                    c == '/' && next == '*' -> {
                        i += 2
                        while (i < text.length) {
                            if (text[i] == '\n') out[i] = '\n'
                            if (text[i] == '*' && text.getOrNull(i + 1) == '/') {
                                i += 2
                                break
                            }
                            i++
                        }
                    }
                    c == '"' && next == '"' && next2 == '"' -> {
                        i += 3
                        while (i < text.length) {
                            if (text[i] == '\n') out[i] = '\n'
                            if (text[i] == '"' && text.getOrNull(i + 1) == '"' && text.getOrNull(i + 2) == '"') {
                                i += 3
                                break
                            }
                            i++
                        }
                    }
                    c == '\'' && next == '\'' && next2 == '\'' -> {
                        i += 3
                        while (i < text.length) {
                            if (text[i] == '\n') out[i] = '\n'
                            if (text[i] == '\'' && text.getOrNull(i + 1) == '\'' && text.getOrNull(i + 2) == '\'') {
                                i += 3
                                break
                            }
                            i++
                        }
                    }
                    c == '"' -> {
                        i++
                        while (i < text.length) {
                            if (text[i] == '\\') {
                                i += 2
                                continue
                            }
                            if (text[i] == '\n') {
                                out[i] = '\n'
                                i++
                                break
                            }
                            if (text[i] == '"') {
                                i++
                                break
                            }
                            i++
                        }
                    }
                    c == '\'' -> {
                        i++
                        while (i < text.length) {
                            if (text[i] == '\\') {
                                i += 2
                                continue
                            }
                            if (text[i] == '\n') {
                                out[i] = '\n'
                                i++
                                break
                            }
                            if (text[i] == '\'') {
                                i++
                                break
                            }
                            i++
                        }
                    }
                    else -> {
                        out[i] = c
                        i++
                    }
                }
            }
            return String(out)
        }

        /**
         * Finds the first `<blockName> { ... }` block at brace-depth 0 within [searchRange],
         * ignoring comments and string literals, returning the inclusive `{`..`}` index range.
         */
        fun findGradleBlock(text: String, blockName: String, searchRange: IntRange = text.indices): IntRange? {
            if (searchRange.isEmpty()) return null
            val masked = stripGradleCommentsAndStrings(text)
            val rx = Regex("""${Regex.escape(blockName)}[ \t]*\{""")
            var depth = 0
            var pos = searchRange.first
            while (pos <= searchRange.last) {
                val c = masked[pos]
                if (depth == 0 && (pos == searchRange.first || masked[pos - 1].isWhitespace() || masked[pos - 1] == ';')) {
                    val m = rx.matchAt(masked, pos)
                    if (m != null && m.range.last <= searchRange.last) {
                        val openBrace = m.range.last
                        var d = 0
                        var j = openBrace
                        while (j <= searchRange.last) {
                            when (masked[j]) {
                                '{' -> d++
                                '}' -> {
                                    d--
                                    if (d == 0) return openBrace..j
                                }
                            }
                            j++
                        }
                        return null
                    }
                }
                if (c == '{') depth++ else if (c == '}' && depth > 0) depth--
                pos++
            }
            return null
        }

        private fun codeContainsUrl(blockBody: String, host: String): Boolean {
            // Check non-comment text for host URL inside string literals
            val noComments = maskGradleCommentsPreservingOffsets(blockBody)
            return noComments.contains(host)
        }

        /**
         * Replaces `//` and `/* */` comments with spaces while preserving 1-to-1 character offsets,
         * newlines, and string literals (including triple-quoted Groovy/Kotlin strings).
         */
        private fun maskGradleCommentsPreservingOffsets(text: String): String {
            val out = text.toCharArray()
            var i = 0
            while (i < text.length) {
                val c = text[i]
                val next = text.getOrNull(i + 1)
                val next2 = text.getOrNull(i + 2)
                when {
                    c == '/' && next == '/' -> {
                        while (i < text.length && text[i] != '\n') {
                            out[i] = ' '
                            i++
                        }
                    }
                    c == '/' && next == '*' -> {
                        out[i] = ' '
                        out[i + 1] = ' '
                        i += 2
                        while (i < text.length) {
                            if (text[i] == '*' && text.getOrNull(i + 1) == '/') {
                                out[i] = ' '
                                out[i + 1] = ' '
                                i += 2
                                break
                            }
                            if (text[i] != '\n') out[i] = ' '
                            i++
                        }
                    }
                    c == '"' && next == '"' && next2 == '"' -> {
                        i += 3
                        while (i < text.length) {
                            if (text[i] == '"' && text.getOrNull(i + 1) == '"' && text.getOrNull(i + 2) == '"') {
                                i += 3
                                break
                            }
                            i++
                        }
                    }
                    c == '\'' && next == '\'' && next2 == '\'' -> {
                        i += 3
                        while (i < text.length) {
                            if (text[i] == '\'' && text.getOrNull(i + 1) == '\'' && text.getOrNull(i + 2) == '\'') {
                                i += 3
                                break
                            }
                            i++
                        }
                    }
                    c == '"' || c == '\'' -> {
                        val q = c
                        i++
                        while (i < text.length) {
                            if (text[i] == '\\' && i + 1 < text.length) {
                                i += 2
                                continue
                            }
                            if (text[i] == '\n') {
                                i++
                                break
                            }
                            if (text[i] == q) {
                                i++
                                break
                            }
                            i++
                        }
                    }
                    else -> i++
                }
            }
            return String(out)
        }

        private fun findLineCommentStart(line: String): Int {
            var inSingle = false
            var inDouble = false
            var i = 0
            while (i < line.length) {
                val c = line[i]
                when {
                    inSingle -> if (c == '\\') i++ else if (c == '\'') inSingle = false
                    inDouble -> if (c == '\\') i++ else if (c == '"') inDouble = false
                    c == '\'' -> inSingle = true
                    c == '"' -> inDouble = true
                    c == '/' && line.getOrNull(i + 1) == '/' -> return i
                }
                i++
            }
            return -1
        }
    }
}
