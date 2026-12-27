package com.modporter.rules.fabric2612toneoforge2612

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleExecution
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslTextEdit
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.rules.fabric2612toneoforge2612.FabricToNeo2612Gradle as Scripts
import com.modporter.routes.MigrationContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Migrates Fabric 26.1.2 build scripts, wrapper, properties, `fabric.mod.json`, `.accesswidener`,
 * and mixin configs to NeoForge 26.1.2.126 (ModDevGradle 2.0.148, Gradle 9.2.1, Java 25).
 */
internal class FabricToNeo2612BuildAndMetadataPass(
    private val sdk: FabricToNeo2612SdkContext,
) : Pass {
    override val name = "Fabric 26.1.2 -> NeoForge 26.1.2 Build, Metadata & AccessWidener"
    override val order = 30
    override val migratesBuildRoot = true

    override val registeredRuleIds = setOf(
        FabricToNeo2612RuleIds.BUILD_GRADLE_WRAPPER,
        FabricToNeo2612RuleIds.BUILD_SETTINGS_GRADLE,
        FabricToNeo2612RuleIds.BUILD_GRADLE_SCRIPT,
        FabricToNeo2612RuleIds.BUILD_GRADLE_PROPERTIES,
        FabricToNeo2612RuleIds.METADATA_MODS_TOML,
        FabricToNeo2612RuleIds.METADATA_MIXIN_CONFIG,
        FabricToNeo2612RuleIds.ACCESS_WIDENER,
    )

    private val prettyJson = Json { prettyPrint = true }

    override fun isApplicable(projectDir: Path): Boolean = FabricToNeo2612ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@26.1.2" &&
            context.target.platform == "neoforge@26.1.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)
    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = FabricToNeo2612ProjectLayout.inspect(root)
        val state = sdk.state(root)
        val changes = mutableListOf<Change>()
        val plan = MetadataPlan()
        val exec = RuleExecution()

        val fmj = info.fabricModJson
        val meta = info.metadata
        if (fmj == null || meta == null) {
            exec.match(
                FabricToNeo2612RuleIds.METADATA_MODS_TOML,
                fmj ?: root.resolve("src/main/resources/fabric.mod.json"),
                1,
            ).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE,
                info.fabricModJsonParseError
                    ?: "Missing or malformed fabric.mod.json; refusing build/metadata migration without mutating build files.",
            )
            return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        }

        if (info.invalidMixin != null) {
            exec.match(FabricToNeo2612RuleIds.METADATA_MIXIN_CONFIG, info.invalidMixin, 1).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE, "Missing, ambiguous or malformed declared mixin configuration.",
            )
            return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        }

        val modId = meta.id.trim()
        var metadataRefused = false
        if (modId.isBlank()) {
            exec.match(FabricToNeo2612RuleIds.METADATA_MODS_TOML, fmj, 1).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE,
                "fabric.mod.json omits required non-blank 'id'; refusing without guessing a modId.",
            )
            metadataRefused = true
        }
        if (meta.version.isBlank()) {
            exec.match(FabricToNeo2612RuleIds.METADATA_MODS_TOML, fmj, 1).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE,
                "fabric.mod.json omits required non-blank 'version'; refusing without guessing a version default.",
            )
            metadataRefused = true
        }
        if (meta.license.isBlank()) {
            exec.match(FabricToNeo2612RuleIds.METADATA_MODS_TOML, fmj, 1).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE,
                "fabric.mod.json omits required non-blank 'license'; refusing without guessing a license default.",
            )
            metadataRefused = true
        }
        if (metadataRefused) {
            return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        }

        for (script in listOfNotNull(info.buildFile, info.settingsFile)) {
            try {
                Scripts.document(script, script.readText())
            } catch (failure: IllegalArgumentException) {
                val rule = if (script == info.buildFile) FabricToNeo2612RuleIds.BUILD_GRADLE_SCRIPT
                    else FabricToNeo2612RuleIds.BUILD_SETTINGS_GRADLE
                exec.match(rule, script, 1).refuse(RefusalCategory.NON_LOSSLESS_FEATURE, "Malformed Gradle input.")
                return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
            }
        }

        // 1. AccessWidener -> META-INF/accesstransformer.cfg (before build.gradle and neoforge.mods.toml)
        var convertedAtRelPath: String? = null
        val awFile = try {
            resolveAccessWidener(info, meta)
        } catch (e: IllegalArgumentException) {
            exec.match(FabricToNeo2612RuleIds.ACCESS_WIDENER, info.buildFile ?: fmj, 1).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE,
                "Cannot prove access widener binding: " + e.message,
            )
            return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        }
        if (awFile != null) {
            convertedAtRelPath = migrateAccessWidener(awFile, info.primaryResourceRoot, plan, changes, exec)
                ?: return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
            state.convertedAccessTransformerRelPath = convertedAtRelPath
        }

        // 2. gradle-wrapper.properties -> Gradle 9.2.1 + pinned SHA-256
        val wrapperProps = root.resolve("gradle/wrapper/gradle-wrapper.properties")
        if (wrapperProps.isRegularFile()) {
            val orig = wrapperProps.readText()
            val nl = if (orig.contains("\r\n")) "\r\n" else "\n"
            var updated = FabricToNeo2612Properties.distributionUrl.replace(orig) { m ->
                "${m.groupValues[1]}https\\://services.gradle.org/distributions/gradle-$TARGET_GRADLE_VERSION-bin.zip"
            }
            val shaRx = FabricToNeo2612Properties.distributionSha
            updated = if (shaRx.containsMatchIn(updated)) {
                shaRx.replace(updated, "distributionSha256Sum=$TARGET_GRADLE_SHA256")
            } else {
                updated.trimEnd() + "${nl}distributionSha256Sum=$TARGET_GRADLE_SHA256$nl"
            }
            if (updated != orig) {
                exec.match(FabricToNeo2612RuleIds.BUILD_GRADLE_WRAPPER, wrapperProps, 1).accept()
                changes.add(
                    Change(
                        wrapperProps,
                        1,
                        "Switch Gradle wrapper to $TARGET_GRADLE_VERSION (pinned SHA-256) for ModDevGradle $TARGET_MODDEV_VERSION",
                        "gradle-wrapper.properties (Fabric 26.1.2)",
                        "gradle-$TARGET_GRADLE_VERSION-bin.zip",
                        Confidence.HIGH,
                        FabricToNeo2612RuleIds.BUILD_GRADLE_WRAPPER,
                    )
                )
                plan.update(wrapperProps, updated)
            }
        }

        // 3. settings.gradle / settings.gradle.kts -> NeoForge Maven in pluginManagement
        val settingsFile = info.settingsFile
        if (settingsFile != null && settingsFile.isRegularFile()) {
            val orig = settingsFile.readText()
            val isKts = settingsFile.fileName.toString().endsWith(".kts")
            val updated = try {
                migrateSettingsGradle(orig, isKts, settingsFile, exec).also { Scripts.document(settingsFile, it) }
            } catch (failure: IllegalArgumentException) {
                exec.match(FabricToNeo2612RuleIds.BUILD_SETTINGS_GRADLE, settingsFile, 1).refuse(
                    RefusalCategory.AMBIGUOUS_TARGET, "Cannot safely rewrite Gradle settings.",
                )
                return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
            }
            if (updated != orig) {
                exec.match(FabricToNeo2612RuleIds.BUILD_SETTINGS_GRADLE, settingsFile, 1).accept()
                changes.add(
                    Change(
                        settingsFile,
                        1,
                        "Add NeoForge releases Maven repository to pluginManagement",
                        settingsFile.fileName.toString(),
                        "maven.neoforged.net/releases",
                        Confidence.HIGH,
                        FabricToNeo2612RuleIds.BUILD_SETTINGS_GRADLE,
                    )
                )
                plan.update(settingsFile, updated)
            }
        }

        // 4. gradle.properties
        val propsFile = root.resolve("gradle.properties")
        if (propsFile.isRegularFile()) {
            val orig = propsFile.readText()
            val nl = if (orig.contains("\r\n")) "\r\n" else "\n"
            val outLines = mutableListOf<String>()
            var changed = false
            var hasNeoVersion = false
            for ((idx, line) in orig.split(FabricToNeo2612Properties.lineBreak).withIndex()) {
                val m = FabricToNeo2612Properties.property.matchEntire(line)
                if (m == null) {
                    outLines.add(line)
                    continue
                }
                val indent = m.groupValues[1]
                val key = m.groupValues[2]
                val sep = m.groupValues[3]
                val oldVal = m.groupValues[4]
                if (key in Scripts.retired || key == "org.gradle.java.home") {
                    val desc = if (key == "org.gradle.java.home") {
                        "Remove machine-local org.gradle.java.home (Java 25 toolchain is configured portably in build.gradle)"
                    } else {
                        "Remove Fabric-only property '$key'"
                    }
                    exec.match(FabricToNeo2612RuleIds.BUILD_GRADLE_PROPERTIES, propsFile, idx + 1).accept()
                    changes.add(
                        Change(
                            propsFile,
                            idx + 1,
                            desc,
                            if (key == "org.gradle.java.home") "$key=[host path]" else line,
                            "(removed)",
                            Confidence.HIGH,
                            FabricToNeo2612RuleIds.BUILD_GRADLE_PROPERTIES,
                        )
                    )
                    changed = true
                    continue
                }
                if (key in setOf("neo_version", "neo_forge_version", "neoforge_version")) {
                    hasNeoVersion = true
                    if (oldVal != TARGET_NEOFORGE_VERSION) {
                        outLines.add("$indent$key$sep$TARGET_NEOFORGE_VERSION")
                        exec.match(FabricToNeo2612RuleIds.BUILD_GRADLE_PROPERTIES, propsFile, idx + 1).accept()
                        changes.add(
                            Change(
                                propsFile,
                                idx + 1,
                                "Pin NeoForge version to $TARGET_NEOFORGE_VERSION",
                                "$key=$oldVal",
                                "$key=$TARGET_NEOFORGE_VERSION",
                                Confidence.HIGH,
                                FabricToNeo2612RuleIds.BUILD_GRADLE_PROPERTIES,
                            )
                        )
                        changed = true
                        continue
                    }
                }
                if (key == "minecraft_version" && oldVal != TARGET_MC_VERSION) {
                    outLines.add("$indent$key$sep$TARGET_MC_VERSION")
                    exec.match(FabricToNeo2612RuleIds.BUILD_GRADLE_PROPERTIES, propsFile, idx + 1).accept()
                    changes.add(
                        Change(
                            propsFile,
                            idx + 1,
                            "Pin minecraft_version to $TARGET_MC_VERSION",
                            "$key=$oldVal",
                            "$key=$TARGET_MC_VERSION",
                            Confidence.HIGH,
                            FabricToNeo2612RuleIds.BUILD_GRADLE_PROPERTIES,
                        )
                    )
                    changed = true
                    continue
                }
                outLines.add(line)
            }
            if (!hasNeoVersion) {
                outLines.add("neo_version=$TARGET_NEOFORGE_VERSION")
                exec.match(FabricToNeo2612RuleIds.BUILD_GRADLE_PROPERTIES, propsFile, outLines.size).accept()
                changes.add(
                    Change(
                        propsFile,
                        outLines.size,
                        "Add neo_version=$TARGET_NEOFORGE_VERSION to gradle.properties",
                        "(absent)",
                        "neo_version=$TARGET_NEOFORGE_VERSION",
                        Confidence.HIGH,
                        FabricToNeo2612RuleIds.BUILD_GRADLE_PROPERTIES,
                    )
                )
                changed = true
            }
            if (changed) plan.update(propsFile, outLines.joinToString(nl).trimEnd() + nl)
        }

        // 5. build.gradle / build.gradle.kts -> ModDevGradle 2.0.148 + NeoForge 26.1.2.126
        val buildFile = info.buildFile
        if (buildFile != null && buildFile.isRegularFile()) {
            val orig = buildFile.readText()
            val updated = try {
                migrateBuildGradle(buildFile, orig, info.isKotlinDsl, info.properties["loader_version"], modId,
                    info.hasSplitClientSourceSet, info.hasGeneratedResources, convertedAtRelPath, changes, exec)
                    .also { Scripts.document(buildFile, it) }
            } catch (failure: IllegalArgumentException) {
                exec.match(FabricToNeo2612RuleIds.BUILD_GRADLE_SCRIPT, buildFile, 1).refuse(
                    RefusalCategory.AMBIGUOUS_TARGET, failure.message ?: "Cannot safely rewrite Gradle build.",
                )
                return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
            }
            if (updated != orig) plan.update(buildFile, updated)
        }

        // 6. fabric.mod.json -> META-INF/neoforge.mods.toml
        migrateFabricModJson(fmj, meta, info, convertedAtRelPath, plan, changes, exec)

        // 7. *.mixins.json -> compatibilityLevel JAVA_25 & strip legacy refmap
        for (decl in info.mixinDeclarations) {
            val cfgPath = decl.configPath
            // FML discovers configurations independently of the @Mod constructor.
            val sides = setOf(meta.environment, decl.environment) - "*"
            if (sides.isNotEmpty() && (
                    sides.size != 1 || decl.commonMixins.isNotEmpty() ||
                        ("client" in sides && decl.serverMixins.isNotEmpty()) ||
                        ("server" in sides && decl.clientMixins.isNotEmpty()) ||
                        "plugin" in decl.config || "parent" in decl.config || "target" in decl.config
                    )
            ) {
                exec.match(FabricToNeo2612RuleIds.METADATA_MIXIN_CONFIG, cfgPath, 1).refuse(
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "Cannot preserve the Fabric environment restriction for this mixin configuration.",
                )
                continue
            }
            val obj = decl.config.toMutableMap()
            var changed = false
            if (obj["compatibilityLevel"]?.jsonPrimitive?.content != "JAVA_25") {
                obj["compatibilityLevel"] = JsonPrimitive("JAVA_25")
                changed = true
            }
            if (obj.remove("refmap") != null) {
                changed = true
            }
            if (write) state.expectedMixins[cfgPath] = JsonObject(obj)
            if (changed) {
                val rendered = prettyJson.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n"
                exec.match(FabricToNeo2612RuleIds.METADATA_MIXIN_CONFIG, cfgPath, 1).accept()
                changes.add(
                    Change(
                        cfgPath,
                        1,
                        "Normalize mixin config '${decl.configName}' for NeoForge 26.1.2 (JAVA_25, no refmap)",
                        decl.configName,
                        "compatibilityLevel=JAVA_25",
                        Confidence.HIGH,
                        FabricToNeo2612RuleIds.METADATA_MIXIN_CONFIG,
                    )
                )
                plan.update(cfgPath, rendered)
            }
        }

        val result = exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        if (write && result.errorCount == 0) plan.applyToPrivateCopy()
        return result
    }

    private class MetadataPlan {
        private val updates = linkedMapOf<Path, String>()
        private val retired = linkedSetOf<Path>()

        fun update(path: Path, content: String) {
            require(path !in retired && updates.putIfAbsent(path, content) == null)
        }

        fun retire(path: Path) {
            require(path !in updates && retired.add(path))
        }

        fun applyToPrivateCopy() {
            for ((path, content) in updates) {
                Files.createDirectories(path.parent)
                path.writeText(content)
            }
            retired.forEach(Files::delete)
        }
    }

    /** Resolve declarations before removing Loom. A resource on disk alone is not a declaration. */
    private fun resolveAccessWidener(
        info: FabricToNeo2612ProjectLayout.ProjectInfo,
        meta: FabricToNeo2612ProjectLayout.FabricModMetadata,
    ): Path? {
        val script = info.buildFile?.let { Scripts.document(it, info.buildGradleText.orEmpty()) }
        val relative = script?.let { Scripts.widener(it) }
        if ("accessWidener" !in meta.rawObject && relative == null) return null
        require(info.primaryResourceRoot == info.root.resolve("src/main/resources") &&
            info.resourceRoots.none { Files.exists(it.resolve("META-INF/accesstransformer.cfg")) } &&
            script?.allBlocks.orEmpty().none { it.name == "neoForge" } &&
            script?.tokens.orEmpty().none { it.text == "accessTransformers" }
        ) { "ambiguous target resources or existing access transformer configuration" }

        fun validateRelative(relative: String) {
            require(relative.split('/').all { it != "." && it != ".." && it.matches(FabricToNeo2612Properties.resourcePart) }) {
                "expected a literal project-relative path without traversal"
            }
        }
        fun checkedPath(base: Path, relative: String): Path {
            val path = base.resolve(relative)
            require(path.startsWith(info.root) && path.isRegularFile() && path.toRealPath() == path) {
                "missing or indirect access widener '$relative'"
            }
            return path
        }

        val metadataPath = if ("accessWidener" in meta.rawObject) {
            val name = meta.accessWidener
            require(name != null && (meta.rawObject["accessWidener"] as? JsonPrimitive)?.isString == true) {
                "expected a string in fabric.mod.json"
            }
            validateRelative(name)
            val root = info.resourceRoots.singleOrNull { it.resolve(name).isRegularFile() }
            require(root != null) { "missing or ambiguous metadata resource '$name'" }
            checkedPath(root, name)
        } else null
        if (relative == null) return metadataPath
        validateRelative(relative)
        val buildPath = checkedPath(info.root, relative)
        require(buildPath.startsWith(info.primaryResourceRoot) && (metadataPath == null || metadataPath == buildPath)) {
            "Loom must select the same main resource as fabric.mod.json"
        }
        return buildPath
    }

    private fun migrateAccessWidener(
        awFile: Path,
        primaryResRoot: Path,
        plan: MetadataPlan,
        changes: MutableList<Change>,
        exec: RuleExecution,
    ): String? {
        val lines = awFile.readText().lineSequence().toList()
        val nonEmpty = lines.withIndex().filter { (_, l) ->
            val trimmed = l.substringBefore('#').trim()
            trimmed.isNotEmpty()
        }
        if (nonEmpty.isEmpty()) {
            exec.match(FabricToNeo2612RuleIds.ACCESS_WIDENER, awFile, 1).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE,
                "Empty access widener file '${awFile.fileName}'.",
            )
            return null
        }
        val (headerIdx, headerRaw) = nonEmpty.first()
        val headerParts = headerRaw.substringBefore('#').trim().split(FabricToNeo2612Properties.whitespace)
        if (headerParts.size != 3 || headerParts[0] != "accessWidener" ||
            headerParts[1] !in setOf("v1", "v2") || headerParts[2] !in setOf("official", "named")
        ) {
            exec.match(FabricToNeo2612RuleIds.ACCESS_WIDENER, awFile, headerIdx + 1).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE,
                "Unsupported access widener header '${headerRaw.trim()}'; expected 'accessWidener v2 official|named'.",
            )
            return null
        }

        val atLines = mutableListOf("# Converted by ModPorter from ${awFile.fileName} (fabric@26.1.2 -> neoforge@26.1.2)")
        var hadRefusal = false

        for ((idx, rawLine) in nonEmpty.drop(1)) {
            val lineNo = idx + 1
            val clean = rawLine.substringBefore('#').trim()
            val parts = clean.split(FabricToNeo2612Properties.whitespace)
            val access = parts.getOrNull(0).orEmpty()
            val kind = parts.getOrNull(1).orEmpty()

            if (access.startsWith("transitive-")) {
                exec.match(FabricToNeo2612RuleIds.ACCESS_WIDENER, awFile, lineNo).refuse(
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "Transitive access widener directive '$clean' has no lossless NeoForge AT equivalent.",
                )
                hadRefusal = true
                continue
            }

            val atMod = when (access to kind) {
                "accessible" to "class" -> "public"
                "extendable" to "class" -> "public-f"
                "accessible" to "field" -> "public"
                "mutable" to "field" -> "public-f"
                "accessible" to "method" -> "public"
                "extendable" to "method" -> "public-f"
                else -> {
                    exec.match(FabricToNeo2612RuleIds.ACCESS_WIDENER, awFile, lineNo).refuse(
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "Unsupported access widener entry '$clean'.",
                    )
                    hadRefusal = true
                    continue
                }
            }

            val ownerInternal = parts.getOrNull(2).orEmpty()
            val ownerDot = ownerInternal.replace('/', '.')
            if (ownerInternal.isEmpty()) {
                exec.match(FabricToNeo2612RuleIds.ACCESS_WIDENER, awFile, lineNo).refuse(
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "Malformed access widener target '$clean'.",
                )
                hadRefusal = true
                continue
            }

            when (kind) {
                "class" -> {
                    if (parts.size != 3) {
                        exec.match(FabricToNeo2612RuleIds.ACCESS_WIDENER, awFile, lineNo).refuse(
                            RefusalCategory.NON_LOSSLESS_FEATURE,
                            "Malformed class access widener entry '$clean'.",
                        )
                        hadRefusal = true
                        continue
                    }
                    if (sdk.hasTargetSdk() && !sdk.targetHasClass(ownerInternal)) {
                        exec.match(FabricToNeo2612RuleIds.ACCESS_WIDENER, awFile, lineNo).refuse(
                            RefusalCategory.MISSING_TARGET_SDK,
                            "Access widener target class '$ownerDot' does not exist in pinned NeoForge 26.1.2 SDK.",
                        )
                        hadRefusal = true
                        continue
                    }
                    atLines.add("$atMod $ownerDot")
                }
                "field" -> {
                    if (parts.size != 5) {
                        exec.match(FabricToNeo2612RuleIds.ACCESS_WIDENER, awFile, lineNo).refuse(
                            RefusalCategory.NON_LOSSLESS_FEATURE,
                            "Malformed field access widener entry '$clean'.",
                        )
                        hadRefusal = true
                        continue
                    }
                    val fieldName = parts[3]
                    val fieldDesc = parts[4]
                    if (sdk.hasTargetSdk()) {
                        val members = sdk.targetClassMembers(ownerInternal)
                        if (members == null || (fieldName to fieldDesc) !in members.fields) {
                            exec.match(FabricToNeo2612RuleIds.ACCESS_WIDENER, awFile, lineNo).refuse(
                                RefusalCategory.MISSING_TARGET_SDK,
                                "Access widener field '$ownerDot.$fieldName $fieldDesc' not found in pinned NeoForge 26.1.2 SDK.",
                            )
                            hadRefusal = true
                            continue
                        }
                    }
                    atLines.add("$atMod $ownerDot $fieldName")
                }
                "method" -> {
                    if (parts.size != 5) {
                        exec.match(FabricToNeo2612RuleIds.ACCESS_WIDENER, awFile, lineNo).refuse(
                            RefusalCategory.NON_LOSSLESS_FEATURE,
                            "Malformed method access widener entry '$clean'.",
                        )
                        hadRefusal = true
                        continue
                    }
                    val methodName = parts[3]
                    val methodDesc = parts[4]
                    if (sdk.hasTargetSdk()) {
                        val members = sdk.targetClassMembers(ownerInternal)
                        if (members == null || (methodName to methodDesc) !in members.methods) {
                            exec.match(FabricToNeo2612RuleIds.ACCESS_WIDENER, awFile, lineNo).refuse(
                                RefusalCategory.MISSING_TARGET_SDK,
                                "Access widener method '$ownerDot.$methodName$methodDesc' not found in pinned NeoForge 26.1.2 SDK.",
                            )
                            hadRefusal = true
                            continue
                        }
                    }
                    atLines.add("$atMod $ownerDot $methodName$methodDesc")
                }
            }
        }

        if (hadRefusal) return null

        val atRel = "META-INF/accesstransformer.cfg"
        val atPath = primaryResRoot.resolve(atRel)
        val content = atLines.joinToString("\n") + "\n"
        exec.match(FabricToNeo2612RuleIds.ACCESS_WIDENER, atPath, 1).accept()
        changes.add(
            Change(
                atPath,
                1,
                "Convert Fabric access widener '${awFile.fileName}' to NeoForge $atRel",
                awFile.fileName.toString(),
                atRel,
                Confidence.HIGH,
                FabricToNeo2612RuleIds.ACCESS_WIDENER,
            )
        )
        plan.update(atPath, content)
        plan.retire(awFile)
        return atRel
    }

    private fun migrateSettingsGradle(orig: String, isKts: Boolean, file: Path, exec: RuleExecution): String {
        val doc = Scripts.document(file, orig)
        val removals = mutableListOf<GradleDslTextEdit>()
        for (management in doc.topLevelBlocks.filter { it.qualifiedHeader == "pluginManagement" }) {
            for (strategy in management.direct("resolutionStrategy")) {
                for (plugin in strategy.direct("eachPlugin")) {
                    if (Scripts.pluginMapping(plugin)) {
                        removals += GradleDslTextEdit(plugin.startOffset, plugin.endOffset, "")
                    } else if (doc.tokens.any { it.startOffset in plugin.bodyStartOffset until plugin.bodyEndOffset &&
                            it.unquotedLiteralOrNull() in Scripts.plugins }) {
                        exec.match(FabricToNeo2612RuleIds.BUILD_SETTINGS_GRADLE, file, 1).refuse(
                            RefusalCategory.AMBIGUOUS_TARGET, "Cannot isolate Loom in a mixed plugin resolution clause.",
                        )
                        return orig
                    }
                }
            }
        }
        val result = GradleDslParser.applyEdits(orig, removals)
        val remaining = Scripts.document(file, result)
        Scripts.liveProperty(remaining)?.let { key ->
            exec.match(FabricToNeo2612RuleIds.BUILD_SETTINGS_GRADLE, file, 1).refuse(
                RefusalCategory.AMBIGUOUS_TARGET, "Settings still use retired Gradle property '$key'.",
            )
            return orig
        }
        if (remaining.blocks("pluginManagement", "repositories", "maven").any { block ->
                block.statements.any { it.headName == "url" && it.tokens.any { token ->
                    token.unquotedLiteralOrNull()?.trimEnd('/') == "https://maven.neoforged.net/releases"
                } }
            }) return result
        val repoSnippet = if (isKts) {
            """        maven {
            name = "NeoForged"
            url = uri("https://maven.neoforged.net/releases")
        }"""
        } else {
            """        maven {
            name = 'NeoForged'
            url = 'https://maven.neoforged.net/releases'
        }"""
        }
        val pm = remaining.blocks("pluginManagement").singleOrNull()
        if (pm != null) {
            val repositories = pm.direct("repositories").singleOrNull()
            val offset = (repositories ?: pm).bodyStartOffset
            val insertion = if (repositories != null) "\n$repoSnippet" else
                "\n    repositories {\n$repoSnippet\n        gradlePluginPortal()\n        mavenCentral()\n    }"
            return result.replaceRange(offset, offset, insertion)
        }
        return """pluginManagement {
    repositories {
$repoSnippet
        gradlePluginPortal()
        mavenCentral()
    }
}

$result"""
    }

    private fun migrateBuildGradle(
        file: Path,
        orig: String,
        isKts: Boolean,
        loaderVersion: String?,
        modId: String,
        hasSplitClient: Boolean,
        hasGeneratedResources: Boolean,
        convertedAtRelPath: String?,
        changes: MutableList<Change>,
        exec: RuleExecution,
    ): String {
        val doc = Scripts.document(file, orig)
        val rule = FabricToNeo2612RuleIds.BUILD_GRADLE_SCRIPT
        val edits = Scripts.resourceEdits(doc, loaderVersion).toMutableList()
        fun record(description: String, before: String, after: String) {
            exec.match(rule, file, 1).accept()
            changes.add(Change(file, 1, description, before, after, Confidence.HIGH, rule))
        }
        if (edits.isNotEmpty()) record("Migrate the Fabric resource template and retire its proven inputs",
            "fabric.mod.json", "META-INF/neoforge.mods.toml")
        val loom = doc.topLevelBlocks.filter { it.qualifiedHeader == "plugins" }
            .flatMap { it.statements }.filter { Scripts.pluginId(it) != null }
        require(loom.size == 1) { "Expected exactly one direct Fabric Loom plugin declaration." }
        val plugin = loom.single()
        val replacement = if (isKts) """id("$TARGET_MODDEV_PLUGIN") version "$TARGET_MODDEV_VERSION"""" else
            "id '$TARGET_MODDEV_PLUGIN' version '$TARGET_MODDEV_VERSION'"
        edits += plugin.replaceWith(replacement)
        record("Switch plugin from Fabric Loom to ModDevGradle $TARGET_MODDEV_VERSION", plugin.rawText, replacement)

        for (block in doc.topLevelBlocks.filter { it.qualifiedHeader in setOf("loom", "fabricApi") }) {
            edits += GradleDslTextEdit(block.startOffset, block.endOffset, "")
            record("Remove Fabric ${block.name} block", "${block.name} { ... }", "(removed)")
        }
        for (dependencies in doc.topLevelBlocks.filter { it.qualifiedHeader == "dependencies" }) {
            for (stmt in dependencies.statements) {
                val config = stmt.headName ?: continue
                val value = stmt.tokens.firstOrNull { it.kind == GradleDslTokenKind.STRING }
                val coordinate = value?.text?.drop(1)?.dropLast(1).orEmpty()
                val plain = value != null && (stmt.words == listOf(config, value.text) ||
                    stmt.words == listOf(config, "(", value.text, ")"))
                val core = listOf("com.mojang:minecraft:", "net.fabricmc:fabric-loader:",
                    "net.fabricmc.fabric-api:fabric-api:").any { coordinate.startsWith(it) }
                val module = stmt.words.windowed(4).any { it == listOf("fabricApi", ".", "module", "(") }
                val known = config in setOf("minecraft", "modImplementation", "implementation", "modApi", "api",
                    "modRuntimeOnly", "runtimeOnly", "modCompileOnly", "compileOnly", "include", "mappings")
                if (known && (core || module || config == "mappings")) {
                    require(stmt.trailingBlock == null && (plain || module && stmt.words.take(5) ==
                        listOf(config, "fabricApi", ".", "module", "(") && stmt.words.last() == ")")) {
                        "Unsupported Fabric dependency expression."
                    }
                    edits += stmt.replaceWith("")
                    record("Remove Fabric dependency supplied by NeoForge", config, "(removed)")
                    continue
                }
                if (known && config !in setOf("compileOnly", "modCompileOnly") && isUnportedFabricDependency(coordinate)) {
                    exec.match(rule, file, orig.take(stmt.startOffset).count { it == '\n' } + 1).refuse(
                        RefusalCategory.MISSING_TARGET_SDK,
                        "Required Fabric-only third-party dependency has no pinned NeoForge 26.1.2 target: $coordinate",
                    )
                }
                if (config in setOf("modImplementation", "modApi", "modCompileOnly", "modRuntimeOnly")) {
                    val token = stmt.tokens.first()
                    val target = config.removePrefix("mod").replaceFirstChar { it.lowercase() }
                    edits += GradleDslTextEdit(token.startOffset, token.endOffset, target)
                    record("Migrate dependency configuration", config, target)
                }
            }
        }
        var updated = GradleDslParser.applyEdits(orig, edits)
        val remaining = Scripts.document(file, updated)
        Scripts.liveProperty(remaining)?.let { key ->
            exec.match(rule, file, 1).refuse(RefusalCategory.AMBIGUOUS_TARGET,
                "Gradle property '$key' is still used outside a proven Fabric metadata expansion.")
            return orig
        }

        val newline = if ("\r\n" in orig) "\r\n" else "\n"
        if (remaining.blocks("neoForge").isEmpty()) {
            val atLine = if (convertedAtRelPath != null) {
                if (isKts) {
                    "\n    accessTransformers.from(file(\"src/main/resources/$convertedAtRelPath\"))"
                } else {
                    "\n    accessTransformers.from(file('src/main/resources/$convertedAtRelPath'))"
                }
            } else ""

            val extraSourceDirs = buildString {
                if (hasSplitClient || hasGeneratedResources) {
                    if (isKts) {
                        appendLine("sourceSets.named(\"main\") {")
                        if (hasSplitClient) {
                            appendLine("    java.srcDir(\"src/client/java\")")
                            appendLine("    resources.srcDir(\"src/client/resources\")")
                        }
                        if (hasGeneratedResources) {
                            appendLine("    resources.srcDir(\"src/main/generated\")")
                            appendLine("    resources.exclude(\".cache\", \".cache/**\")")
                        }
                        appendLine("}")
                    } else {
                        appendLine("sourceSets.main {")
                        if (hasSplitClient) {
                            appendLine("    java.srcDir 'src/client/java'")
                            appendLine("    resources.srcDir 'src/client/resources'")
                        }
                        if (hasGeneratedResources) {
                            appendLine("    resources.srcDir 'src/main/generated'")
                            appendLine("    resources.exclude '.cache', '.cache/**'")
                        }
                        appendLine("}")
                    }
                }
            }
            val splitBlock = extraSourceDirs

            val neoBlock = if (isKts) {
                """
$splitBlock
neoForge {
    version = "$TARGET_NEOFORGE_VERSION"$atLine
    runs {
        create("server") {
            server()
            programArgument("--nogui")
        }
        create("client") {
            client()
        }
    }
    mods {
        create("$modId") {
            sourceSet(sourceSets.getByName("main"))
        }
    }
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of($TARGET_JAVA))
}
"""
            } else {
                """
$splitBlock
neoForge {
    version = '$TARGET_NEOFORGE_VERSION'$atLine
    runs {
        server {
            server()
            programArgument '--nogui'
        }
        client {
            client()
        }
    }
    mods {
        $modId {
            sourceSet(sourceSets.main)
        }
    }
}

java.toolchain.languageVersion = JavaLanguageVersion.of($TARGET_JAVA)
"""
            }
            updated = updated + newline + neoBlock.trimStart().replace("\n", newline)
            exec.match(FabricToNeo2612RuleIds.BUILD_GRADLE_SCRIPT, file, 1).accept()
            changes.add(Change(file, 1, "Add ModDevGradle neoForge { version = '$TARGET_NEOFORGE_VERSION' } block", "(absent)", "neoForge { version = '$TARGET_NEOFORGE_VERSION' }", Confidence.HIGH, FabricToNeo2612RuleIds.BUILD_GRADLE_SCRIPT))
        }

        return updated
    }

    private fun migrateFabricModJson(
        fmj: Path,
        meta: FabricToNeo2612ProjectLayout.FabricModMetadata,
        info: FabricToNeo2612ProjectLayout.ProjectInfo,
        convertedAtRelPath: String?,
        plan: MetadataPlan,
        changes: MutableList<Change>,
        exec: RuleExecution,
    ) {
        // Validate required depends (fail closed on unknown Fabric-only third-party mod dependencies)
        for ((depId, depRange) in meta.depends) {
            if (isAllowedFabricDepend(depId)) continue
            exec.match(FabricToNeo2612RuleIds.METADATA_MODS_TOML, fmj, 1).refuse(
                RefusalCategory.MISSING_TARGET_SDK,
                "fabric.mod.json declares required dependency '$depId' ($depRange) with no pinned NeoForge 26.1.2 target.",
            )
        }

        val resolvedVersion = FabricToNeo2612ProjectLayout.resolvePropertyTemplate(meta.version, info.properties)
            .let { v ->
                if ("\${" in v || v.isBlank()) {
                    if (info.buildFile?.let { Scripts.document(it, info.buildGradleText.orEmpty()).calls(target = "expand").isNotEmpty() } == true) "\${version}" else "\${file.jarVersion}"
                } else v
            }

        fun escToml(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\r", "").replace("\n", " ")

        val sb = StringBuilder()
        sb.appendLine("license = \"${escToml(meta.license)}\"")
        if (!meta.issues.isNullOrBlank() && (meta.issues.startsWith("http://") || meta.issues.startsWith("https://"))) {
            sb.appendLine("issueTrackerURL = \"${escToml(meta.issues)}\"")
        }
        sb.appendLine()
        sb.appendLine("[[mods]]")
        sb.appendLine("modId = \"${escToml(meta.id)}\"")
        sb.appendLine("version = \"${escToml(resolvedVersion)}\"")
        sb.appendLine("displayName = \"${escToml(meta.name.ifBlank { meta.id })}\"")
        if (!meta.homepage.isNullOrBlank() && (meta.homepage.startsWith("http://") || meta.homepage.startsWith("https://"))) {
            sb.appendLine("displayURL = \"${escToml(meta.homepage)}\"")
        }
        if (!meta.icon.isNullOrBlank()) {
            sb.appendLine("logoFile = \"${escToml(meta.icon)}\"")
        }
        if (meta.authors.isNotEmpty()) {
            sb.appendLine("authors = \"${escToml(meta.authors.joinToString(", "))}\"")
        }
        sb.appendLine("description = '''")
        sb.appendLine(meta.description.replace("'''", "' ' '").ifBlank { meta.name.ifBlank { meta.id } })
        sb.appendLine("'''")

        for (mixin in info.mixinDeclarations) {
            sb.appendLine()
            sb.appendLine("[[mixins]]")
            sb.appendLine("config = \"${escToml(mixin.configName)}\"")
        }

        if (convertedAtRelPath != null) {
            sb.appendLine()
            sb.appendLine("[[accessTransformers]]")
            sb.appendLine("file = \"${escToml(convertedAtRelPath)}\"")
        }

        sb.appendLine()
        sb.appendLine("[[dependencies.${meta.id}]]")
        sb.appendLine("modId = \"neoforge\"")
        sb.appendLine("type = \"required\"")
        sb.appendLine("versionRange = \"[$TARGET_NEOFORGE_VERSION,)\"")
        sb.appendLine("ordering = \"NONE\"")
        sb.appendLine("side = \"BOTH\"")
        sb.appendLine()
        sb.appendLine("[[dependencies.${meta.id}]]")
        sb.appendLine("modId = \"minecraft\"")
        sb.appendLine("type = \"required\"")
        sb.appendLine("versionRange = \"[$TARGET_MC_VERSION]\"")
        sb.appendLine("ordering = \"NONE\"")
        sb.appendLine("side = \"BOTH\"")

        val tomlPath = info.primaryResourceRoot.resolve("META-INF/neoforge.mods.toml")
        exec.match(FabricToNeo2612RuleIds.METADATA_MODS_TOML, tomlPath, 1).accept()
        changes.add(
            Change(
                tomlPath,
                1,
                "Generate META-INF/neoforge.mods.toml from fabric.mod.json and retire fabric.mod.json",
                "fabric.mod.json",
                "META-INF/neoforge.mods.toml",
                Confidence.HIGH,
                FabricToNeo2612RuleIds.METADATA_MODS_TOML,
            )
        )
        plan.update(tomlPath, sb.toString())
        plan.retire(fmj)
    }

    private fun isAllowedFabricDepend(depId: String): Boolean =
        depId in setOf("fabricloader", "fabric-api", "fabric", "minecraft", "java") ||
            depId.startsWith("fabric-")

    private fun isUnportedFabricDependency(coordinate: String): Boolean {
        if (FABRIC_ONLY_MOD_COORDS.any { coordinate.contains(it) }) return true
        val artifact = coordinate.split(':').getOrNull(1) ?: return false
        return FabricToNeo2612Properties.fabricVariant.containsMatchIn(artifact)
    }

    companion object {
        const val TARGET_MC_VERSION = "26.1.2"
        const val TARGET_NEOFORGE_VERSION = "26.1.2.126"
        const val TARGET_GRADLE_VERSION = "9.2.1"
        const val TARGET_GRADLE_SHA256 = "72f44c9f8ebcb1af43838f45ee5c4aa9c5444898b3468ab3f4af7b6076c5bc3f"
        const val TARGET_MODDEV_PLUGIN = "net.neoforged.moddev"
        const val TARGET_MODDEV_VERSION = "2.0.148"
        const val TARGET_JAVA = 25

        private val FABRIC_ONLY_MOD_COORDS = listOf(
            "com.terraformersmc:modmenu:",
            "me.shedaniel.cloth:cloth-config-fabric:",
            "io.wispforest:owo-lib:",
            "org.ladysnake.cardinal-components-api:",
            "dev.emi:trinkets:",
            "net.fabricmc:fabric-language-kotlin:",
        )
    }
}
