package com.modporter.rules.fabric262toneoforge262

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.GradleDslBlock
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslToken
import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslTextEdit
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Migrates Fabric 26.2 build scripts, wrapper, properties, `fabric.mod.json`, `.accesswidener`,
 * and mixin configs to NeoForge 26.2.0.95 (ModDevGradle 2.0.151, Gradle 9.2.1, Java 25).
 */
internal class FabricToNeo262BuildAndMetadataPass(
    private val sdk: FabricToNeo262SdkContext,
    private val accessOwner: (String) -> FabricToNeo262SdkContext.ClassMembers? = sdk::accessOwner,
) : Pass {
    override val name = "Fabric 26.2 -> NeoForge 26.2 Build, Metadata & AccessWidener"
    override val order = 30
    override val migratesBuildRoot = true

    override val registeredRuleIds = setOf(
        FabricToNeo262RuleIds.BUILD_GRADLE_WRAPPER,
        FabricToNeo262RuleIds.BUILD_SETTINGS_GRADLE,
        FabricToNeo262RuleIds.BUILD_GRADLE_SCRIPT,
        FabricToNeo262RuleIds.BUILD_GRADLE_PROPERTIES,
        FabricToNeo262RuleIds.METADATA_MODS_TOML,
        FabricToNeo262RuleIds.METADATA_MIXIN_CONFIG,
        FabricToNeo262RuleIds.ACCESS_WIDENER,
    )

    private val prettyJson = Json { prettyPrint = true }

    private class BuildEdits {
        private val writes = linkedMapOf<Path, String>()
        private val retired = linkedSetOf<Path>()

        fun put(path: Path, text: String, retire: Path? = null) {
            require(path !in retired && writes.putIfAbsent(path, text) == null) { "Conflicting build output" }
            if (retire != null) require(retire !in writes && retired.add(retire)) { "Conflicting build input" }
        }

        fun applyToPrivateTree() {
            for ((path, text) in writes) {
                Files.createDirectories(path.parent)
                path.writeText(text)
            }
            retired.forEach { Files.delete(it) }
        }
    }

    override fun isApplicable(projectDir: Path): Boolean = FabricToNeo262ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@26.2" &&
            context.target.platform == "neoforge@26.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)
    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = FabricToNeo262ProjectLayout.inspect(root)
        val state = sdk.state(root)
        val changes = mutableListOf<Change>()
        val exec = RuleExecution()
        val edits = BuildEdits()

        val fmj = info.fabricModJson
        val meta = info.metadata
        if (fmj == null || meta == null) {
            exec.match(
                FabricToNeo262RuleIds.METADATA_MODS_TOML,
                fmj ?: root.resolve("src/main/resources/fabric.mod.json"),
                1,
            ).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE,
                info.fabricModJsonParseError
                    ?: "Missing or malformed fabric.mod.json; refusing build/metadata migration without mutating build files.",
            )
            return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        }

        val modId = meta.id.trim()
        var metadataRefused = false
        if (modId.isBlank()) {
            exec.match(FabricToNeo262RuleIds.METADATA_MODS_TOML, fmj, 1).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE,
                "fabric.mod.json omits required non-blank 'id'; refusing without guessing a modId.",
            )
            metadataRefused = true
        }
        if (meta.version.isBlank()) {
            exec.match(FabricToNeo262RuleIds.METADATA_MODS_TOML, fmj, 1).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE,
                "fabric.mod.json omits required non-blank 'version'; refusing without guessing a version default.",
            )
            metadataRefused = true
        }
        if (meta.license.isBlank()) {
            exec.match(FabricToNeo262RuleIds.METADATA_MODS_TOML, fmj, 1).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE,
                "fabric.mod.json omits required non-blank 'license'; refusing without guessing a license default.",
            )
            metadataRefused = true
        }
        if (metadataRefused) {
            return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        }

        val build = info.buildFile
        val collision = info.resourceRoots.any { Files.exists(it.resolve("META-INF/neoforge.mods.toml")) }
        if (build == null || collision || info.properties["minecraft_version"]?.let { it != TARGET_MC_VERSION } == true ||
            listOf("build", "settings").any { Files.exists(root.resolve("$it.gradle")) && Files.exists(root.resolve("$it.gradle.kts")) } ||
            info.resourceRoots.count { it.resolve("fabric.mod.json").isRegularFile() } != 1
        ) {
            exec.match(FabricToNeo262RuleIds.BUILD_GRADLE_SCRIPT, build ?: fmj, 1).refuse(
                RefusalCategory.AMBIGUOUS_TARGET, "Expected a single Fabric 26.2 build and metadata root without existing NeoForge metadata.",
            )
            return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        }
        for (script in listOfNotNull(build, info.settingsFile)) {
            val doc = GradleDslParser.parse(script.readText(), GradleDslDialect.fromFileName(script.fileName.toString()))
            if (!doc.isBalanced) {
                val id = if (script == build) FabricToNeo262RuleIds.BUILD_GRADLE_SCRIPT else FabricToNeo262RuleIds.BUILD_SETTINGS_GRADLE
                exec.match(id, script, 1).refuse(RefusalCategory.AMBIGUOUS_TARGET, "Unbalanced Gradle script.")
                return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
            }
        }

        // 1. AccessWidener -> META-INF/accesstransformer.cfg (before build.gradle and neoforge.mods.toml)
        var convertedAtRelPath: String? = null
        val awFile = try {
            resolveAccessWidener(info, meta)
        } catch (_: IllegalArgumentException) {
            exec.match(FabricToNeo262RuleIds.ACCESS_WIDENER, info.buildFile ?: fmj, 1).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE,
                "Cannot prove access widener binding.",
            )
            return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        }
        if (awFile != null) {
            convertedAtRelPath = migrateAccessWidener(awFile, info.primaryResourceRoot, edits, changes, exec)
                ?: return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
            state.convertedAccessTransformerRelPath = convertedAtRelPath
        }

        // 2. gradle-wrapper.properties -> Gradle 9.2.1 + pinned SHA-256
        val wrapperProps = root.resolve("gradle/wrapper/gradle-wrapper.properties")
        if (wrapperProps.isRegularFile()) {
            val orig = wrapperProps.readText()
            val nl = if (orig.contains("\r\n")) "\r\n" else "\n"
            var updated = FabricToNeo262Values.distributionUrl.replace(orig) { m ->
                "${m.groupValues[1]}https\\://services.gradle.org/distributions/gradle-$TARGET_GRADLE_VERSION-bin.zip"
            }
            val shaRx = FabricToNeo262Values.distributionHash
            updated = if (shaRx.containsMatchIn(updated)) {
                shaRx.replace(updated, "distributionSha256Sum=$TARGET_GRADLE_SHA256")
            } else {
                updated.trimEnd() + "${nl}distributionSha256Sum=$TARGET_GRADLE_SHA256$nl"
            }
            if (updated != orig) {
                exec.match(FabricToNeo262RuleIds.BUILD_GRADLE_WRAPPER, wrapperProps, 1).accept()
                changes.add(
                    Change(
                        wrapperProps,
                        1,
                        "Switch Gradle wrapper to $TARGET_GRADLE_VERSION (pinned SHA-256) for ModDevGradle $TARGET_MODDEV_VERSION",
                        "gradle-wrapper.properties (Fabric 26.2)",
                        "gradle-$TARGET_GRADLE_VERSION-bin.zip",
                        Confidence.HIGH,
                        FabricToNeo262RuleIds.BUILD_GRADLE_WRAPPER,
                    )
                )
                edits.put(wrapperProps, updated)
            }
        }

        // 3. settings.gradle / settings.gradle.kts -> NeoForge Maven in pluginManagement
        val settingsFile = info.settingsFile ?: root.resolve(if (info.isKotlinDsl) "settings.gradle.kts" else "settings.gradle")
        run {
            val orig = if (settingsFile.isRegularFile()) settingsFile.readText() else ""
            val isKts = settingsFile.fileName.toString().endsWith(".kts")
            val updated = migrateSettingsGradle(orig, isKts, settingsFile, exec)
            if (!Script(updated, isKts).document.isBalanced) {
                exec.match(FabricToNeo262RuleIds.BUILD_SETTINGS_GRADLE, settingsFile, 1)
                    .refuse(RefusalCategory.AMBIGUOUS_TARGET, "Invalid rewritten settings script.")
                return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
            }
            if (updated != orig) {
                exec.match(FabricToNeo262RuleIds.BUILD_SETTINGS_GRADLE, settingsFile, 1).accept()
                changes.add(
                    Change(
                        settingsFile,
                        1,
                        "Add NeoForge releases Maven repository to pluginManagement",
                        settingsFile.fileName.toString(),
                        "maven.neoforged.net/releases",
                        Confidence.HIGH,
                        FabricToNeo262RuleIds.BUILD_SETTINGS_GRADLE,
                    )
                )
                edits.put(settingsFile, updated)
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
            for ((idx, line) in orig.lines().withIndex()) {
                val m = FabricToNeo262Values.propertyLine.matchEntire(line)
                if (m == null) {
                    outLines.add(line)
                    continue
                }
                val indent = m.groupValues[1]
                val key = m.groupValues[2]
                val sep = m.groupValues[3]
                val oldVal = m.groupValues[4]
                if (key in REMOVED_FABRIC_PROPS) {
                    val desc = "Remove Fabric-only property '$key'"
                    exec.match(FabricToNeo262RuleIds.BUILD_GRADLE_PROPERTIES, propsFile, idx + 1).accept()
                    changes.add(
                        Change(
                            propsFile,
                            idx + 1,
                            desc,
                            line,
                            "(removed)",
                            Confidence.HIGH,
                            FabricToNeo262RuleIds.BUILD_GRADLE_PROPERTIES,
                        )
                    )
                    changed = true
                    continue
                }
                if (key == "neo_version") {
                    hasNeoVersion = true
                    if (oldVal != TARGET_NEOFORGE_VERSION) {
                        outLines.add("$indent$key$sep$TARGET_NEOFORGE_VERSION")
                        exec.match(FabricToNeo262RuleIds.BUILD_GRADLE_PROPERTIES, propsFile, idx + 1).accept()
                        changes.add(
                            Change(
                                propsFile,
                                idx + 1,
                                "Pin NeoForge version to $TARGET_NEOFORGE_VERSION",
                                "$key=$oldVal",
                                "$key=$TARGET_NEOFORGE_VERSION",
                                Confidence.HIGH,
                                FabricToNeo262RuleIds.BUILD_GRADLE_PROPERTIES,
                            )
                        )
                        changed = true
                        continue
                    }
                }
                outLines.add(line)
            }
            if (!hasNeoVersion) {
                outLines.add("neo_version=$TARGET_NEOFORGE_VERSION")
                exec.match(FabricToNeo262RuleIds.BUILD_GRADLE_PROPERTIES, propsFile, outLines.size).accept()
                changes.add(
                    Change(
                        propsFile,
                        outLines.size,
                        "Add neo_version=$TARGET_NEOFORGE_VERSION to gradle.properties",
                        "(absent)",
                        "neo_version=$TARGET_NEOFORGE_VERSION",
                        Confidence.HIGH,
                        FabricToNeo262RuleIds.BUILD_GRADLE_PROPERTIES,
                    )
                )
                changed = true
            }
            if (changed) edits.put(propsFile, outLines.joinToString(nl).trimEnd() + nl)
        }

        // 5. build.gradle / build.gradle.kts -> ModDevGradle 2.0.151 + NeoForge 26.2.0.95
        val buildFile = info.buildFile
        if (buildFile != null && buildFile.isRegularFile()) {
            val orig = buildFile.readText()
            val updated = migrateBuildGradle(
                file = buildFile,
                orig = orig,
                isKts = info.isKotlinDsl,
                properties = info.properties,
                modId = modId,
                hasSplitClient = info.hasSplitClientSourceSet,
                hasGeneratedResources = info.hasGeneratedResources,
                convertedAtRelPath = convertedAtRelPath,
                changes = changes,
                exec = exec,
            )
            if (updated != orig) edits.put(buildFile, updated)
        }

        // 6. fabric.mod.json -> META-INF/neoforge.mods.toml
        migrateFabricModJson(fmj, meta, info, convertedAtRelPath, edits, changes, exec)

        // 7. *.mixins.json -> compatibilityLevel JAVA_25 & strip legacy refmap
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
                exec.match(FabricToNeo262RuleIds.METADATA_MIXIN_CONFIG, cfgPath, 1).accept()
                changes.add(
                    Change(
                        cfgPath,
                        1,
                        "Normalize mixin config '${decl.configName}' for NeoForge 26.2 (JAVA_25, no refmap)",
                        decl.configName,
                        "compatibilityLevel=JAVA_25",
                        Confidence.HIGH,
                        FabricToNeo262RuleIds.METADATA_MIXIN_CONFIG,
                    )
                )
                edits.put(cfgPath, rendered)
            }
        }

        val result = exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        if (result.errorCount != 0) return result.copy(changes = emptyList(), acceptedMatches = emptyList())
        if (write) edits.applyToPrivateTree()
        return result
    }

    /** Resolve declarations before removing Loom. A resource on disk alone is not a declaration. */
    private fun resolveAccessWidener(
        info: FabricToNeo262ProjectLayout.ProjectInfo,
        meta: FabricToNeo262ProjectLayout.FabricModMetadata,
    ): Path? {
        val build = info.buildGradleText.orEmpty()
        val script = Script(build, info.isKotlinDsl)
        val references = script.tokens.filter { it.text == "accessWidenerPath" }
        if ("accessWidener" !in meta.rawObject && references.isEmpty()) return null
        require(info.primaryResourceRoot == info.root.resolve("src/main/resources") &&
            info.resourceRoots.none { Files.exists(it.resolve("META-INF/accesstransformer.cfg")) } &&
            script.tokens.none { it.text in setOf("neoForge", "accessTransformers") }
        ) { "ambiguous target resources or existing access transformer configuration" }

        fun validateRelative(relative: String) {
            require(relative.split('/').all { it != "." && it != ".." && it.matches(FabricToNeo262Values.pathSegment) }) {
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
        if (references.isEmpty()) return metadataPath
        require(references.size == 1) { "multiple accessWidenerPath references" }
        val loom = requireNotNull(script.document.topLevelBlocks.singleOrNull { it.qualifiedHeader == "loom" })
        val binding = requireNotNull(loom.statements.singleOrNull { it.startOffset == references.single().startOffset })
        require(loom.closureParameters.isEmpty() && binding.trailingBlock == null &&
            !script.hasComment(binding.startOffset, binding.endOffset))
        when (binding.tokens.shape()) {
            "accessWidenerPath=file(#)", "accessWidenerPath.set(file(#))" -> Unit
            "accessWidenerPath.set(rootDir.toPath().resolve(#).toFile())" ->
                require(loom.statements.size == 1 && script.uses("rootDir") == 1)
            else -> throw IllegalArgumentException("Unsupported access widener expression")
        }
        val relative = requireNotNull(binding.tokens.singleOrNull { it.kind == GradleDslTokenKind.STRING }?.let(script::literal))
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
        edits: BuildEdits,
        changes: MutableList<Change>,
        exec: RuleExecution,
    ): String? {
        val lines = awFile.readText().lineSequence().toList()
        val nonEmpty = lines.withIndex().filter { (_, l) ->
            val trimmed = l.substringBefore('#').trim()
            trimmed.isNotEmpty()
        }
        if (nonEmpty.isEmpty()) {
            exec.match(FabricToNeo262RuleIds.ACCESS_WIDENER, awFile, 1).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE,
                "Empty access widener file '${awFile.fileName}'.",
            )
            return null
        }
        val (headerIdx, headerRaw) = nonEmpty.first()
        val headerParts = headerRaw.substringBefore('#').trim().split(FabricToNeo262Values.whitespace)
        if (headerParts.size != 3 || headerParts[0] != "accessWidener" ||
            headerParts[1] !in setOf("v1", "v2") || headerParts[2] !in setOf("official", "named")
        ) {
            exec.match(FabricToNeo262RuleIds.ACCESS_WIDENER, awFile, headerIdx + 1).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE,
                "Unsupported access widener header '${headerRaw.trim()}'; expected 'accessWidener v2 official|named'.",
            )
            return null
        }

        val atLines = mutableListOf("# Converted by ModPorter from ${awFile.fileName} (fabric@26.2 -> neoforge@26.2)")
        if (nonEmpty.size == 1) {
            exec.match(FabricToNeo262RuleIds.ACCESS_WIDENER, awFile, headerIdx + 1).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE, "No access widener directives.",
            )
            return null
        }
        val seenTargets = mutableSetOf<List<String>>()
        var hadRefusal = false

        for ((idx, rawLine) in nonEmpty.drop(1)) {
            val lineNo = idx + 1
            val clean = rawLine.substringBefore('#').trim()
            val parts = clean.split(FabricToNeo262Values.whitespace)
            val access = parts.getOrNull(0).orEmpty()
            val kind = parts.getOrNull(1).orEmpty()

            if (access.startsWith("transitive-")) {
                exec.match(FabricToNeo262RuleIds.ACCESS_WIDENER, awFile, lineNo).refuse(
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
                    exec.match(FabricToNeo262RuleIds.ACCESS_WIDENER, awFile, lineNo).refuse(
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "Unsupported access widener entry '$clean'.",
                    )
                    hadRefusal = true
                    continue
                }
            }

            val ownerInternal = parts.getOrNull(2).orEmpty()
            val ownerDot = ownerInternal.replace('/', '.')
            // AT field syntax has no descriptor. Never collapse distinct source rows.
            val binding = if (kind == "field") parts.drop(1).take(3) else parts.drop(1)
            if (!seenTargets.add(binding) || !INTERNAL_NAME.matches(ownerInternal) ||
                kind != "class" && !MEMBER_NAME.matches(parts.getOrNull(3).orEmpty())) {
                exec.match(FabricToNeo262RuleIds.ACCESS_WIDENER, awFile, lineNo).refuse(
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "Malformed access widener target '$clean'.",
                )
                hadRefusal = true
                continue
            }

            when (kind) {
                "class" -> {
                    if (parts.size != 3) {
                        exec.match(FabricToNeo262RuleIds.ACCESS_WIDENER, awFile, lineNo).refuse(
                            RefusalCategory.NON_LOSSLESS_FEATURE,
                            "Malformed class access widener entry '$clean'.",
                        )
                        hadRefusal = true
                        continue
                    }
                    if (accessOwner(ownerInternal) == null) {
                        exec.match(FabricToNeo262RuleIds.ACCESS_WIDENER, awFile, lineNo).refuse(
                            RefusalCategory.MISSING_TARGET_SDK,
                            "Access widener target class '$ownerDot' is absent or ambiguous across the paired 26.2 SDKs.",
                        )
                        hadRefusal = true
                        continue
                    }
                    atLines.add("$atMod $ownerDot")
                }
                "field" -> {
                    if (parts.size != 5) {
                        exec.match(FabricToNeo262RuleIds.ACCESS_WIDENER, awFile, lineNo).refuse(
                            RefusalCategory.NON_LOSSLESS_FEATURE,
                            "Malformed field access widener entry '$clean'.",
                        )
                        hadRefusal = true
                        continue
                    }
                    val fieldName = parts[3]
                    val fieldDesc = parts[4]
                    val members = accessOwner(ownerInternal)
                    if (members == null || members.fields.singleOrNull { it.first == fieldName } != (fieldName to fieldDesc)) {
                        exec.match(FabricToNeo262RuleIds.ACCESS_WIDENER, awFile, lineNo).refuse(
                            RefusalCategory.MISSING_TARGET_SDK,
                            "Access widener field '$ownerDot.$fieldName $fieldDesc' not uniquely resolved in both pinned 26.2 SDKs.",
                        )
                        hadRefusal = true
                        continue
                    }
                    atLines.add("$atMod $ownerDot $fieldName")
                }
                "method" -> {
                    if (parts.size != 5) {
                        exec.match(FabricToNeo262RuleIds.ACCESS_WIDENER, awFile, lineNo).refuse(
                            RefusalCategory.NON_LOSSLESS_FEATURE,
                            "Malformed method access widener entry '$clean'.",
                        )
                        hadRefusal = true
                        continue
                    }
                    val methodName = parts[3]
                    val methodDesc = parts[4]
                    val members = accessOwner(ownerInternal)
                    if (members == null || (methodName to methodDesc) !in members.methods) {
                        exec.match(FabricToNeo262RuleIds.ACCESS_WIDENER, awFile, lineNo).refuse(
                            RefusalCategory.MISSING_TARGET_SDK,
                            "Access widener method '$ownerDot.$methodName$methodDesc' not uniquely resolved in both pinned 26.2 SDKs.",
                        )
                        hadRefusal = true
                        continue
                    }
                    atLines.add("$atMod $ownerDot $methodName$methodDesc")
                }
            }
        }

        if (hadRefusal) return null

        val atRel = "META-INF/accesstransformer.cfg"
        val atPath = primaryResRoot.resolve(atRel)
        val content = atLines.joinToString("\n") + "\n"
        exec.match(FabricToNeo262RuleIds.ACCESS_WIDENER, atPath, 1).accept()
        changes.add(
            Change(
                atPath,
                1,
                "Convert Fabric access widener '${awFile.fileName}' to NeoForge $atRel",
                awFile.fileName.toString(),
                atRel,
                Confidence.HIGH,
                FabricToNeo262RuleIds.ACCESS_WIDENER,
            )
        )
        edits.put(atPath, content, retire = awFile)
        return atRel
    }

    private class Script(val text: String, isKts: Boolean) {
        val dialect = if (isKts) GradleDslDialect.KOTLIN else GradleDslDialect.GROOVY
        val document = GradleDslParser.parse(text, dialect)
        val tokens = document.tokens.filterNot { it.isTrivia || it.kind == GradleDslTokenKind.NEWLINE }
        fun hasComment(from: Int, to: Int) = document.tokens.any { it.isTrivia && it.startOffset in from until to }
        fun literal(token: GradleDslToken): String? {
            if (dialect == GradleDslDialect.KOTLIN && token.text.startsWith("'")) return null
            return token.unquotedLiteralOrNull(dialect)
        }

        fun uses(name: String): Int = tokens.sumOf { token ->
            (if (token.text == name) 1 else 0) + token.interpolations.count { span ->
                interpolation(span.slice(text)).any { it.text == name }
            }
        }

        private fun interpolation(value: String): List<GradleDslToken> {
            val expression = value.drop(1).removeSurrounding("{", "}")
            return GradleDslParser.parse(expression, dialect).requireBalanced().tokens.filterNot { it.isTrivia }
        }

        fun liveProperty(): String? {
            fun check(code: List<GradleDslToken>): String? {
                val groovy = dialect == GradleDslDialect.GROOVY
                for ((i, token) in code.withIndex()) {
                    val selected = code.getOrNull(i - 1)?.kind in setOf(GradleDslTokenKind.DOT, GradleDslTokenKind.SAFE_DOT)
                    // Groovy allows a string (including a computed GString) after the dot.
                    val name = if (groovy && selected && token.kind == GradleDslTokenKind.STRING) {
                        literal(token) ?: return "unresolved property selector"
                    } else token.text
                    if (name in REMOVED_FABRIC_PROPS) return name
                    val lookup = name in PROPERTY_LOOKUPS &&
                        !(name == "property" && selected && code.getOrNull(i - 2)?.text == "inputs")
                    val next = code.getOrNull(i + 1)
                    if (lookup && next?.text == "(" && !(name == "get" && code.getOrNull(i + 2)?.text == ")")) {
                        val key = code.getOrNull(i + 2)?.let(::literal)
                        if (key == null || code.getOrNull(i + 3)?.text != ")") return "unresolved property lookup"
                        if (key in REMOVED_FABRIC_PROPS) return key
                    }
                    if (groovy && lookup && next != null && next.kind in setOf(
                            GradleDslTokenKind.STRING, GradleDslTokenKind.IDENTIFIER, GradleDslTokenKind.LBRACKET)) {
                        // A command argument can itself be an expression, e.g. 'loader_' + 'version'.
                        val key = literal(next) ?: return "unresolved property lookup"
                        if (key in REMOVED_FABRIC_PROPS) return key
                        if (code.getOrNull(i + 2)?.kind in setOf(GradleDslTokenKind.OPERATOR,
                                GradleDslTokenKind.DOT, GradleDslTokenKind.SAFE_DOT, GradleDslTokenKind.LBRACKET)) {
                            return "unresolved property lookup"
                        }
                    }
                    if (token.text == "[" && code.getOrNull(i - 1)?.text in setOf("project", "properties", "ext")) {
                        val key = code.getOrNull(i + 1)?.let(::literal)
                        if (key == null || code.getOrNull(i + 2)?.text != "]") return "unresolved property lookup"
                        if (key in REMOVED_FABRIC_PROPS) return key
                    }
                }
                return null
            }
            check(tokens)?.let { return it }
            for (token in tokens) for (span in token.interpolations) {
                val nested = interpolation(span.slice(text))
                if (nested.any { it.hasInterpolation }) return "nested property interpolation"
                check(nested)?.let { return it }
            }
            return null
        }

        fun loomDeclaration(statement: GradleDslStatement): Boolean {
            if (statement.trailingBlock != null || hasComment(statement.startOffset, statement.endOffset)) return false
            val parts = statement.tokens
            if (parts.firstOrNull()?.text != "id") return false
            val parens = parts.getOrNull(1)?.text == "("
            if (!parens && dialect == GradleDslDialect.KOTLIN) return false
            val plugin = if (parens) 2 else 1
            if (parts.getOrNull(plugin)?.let(::literal) !in LOOM_PLUGINS ||
                (parens && parts.getOrNull(3)?.text != ")")) return false
            val rest = parts.drop(if (parens) 4 else 2)
            if (rest.isEmpty()) return true
            if (rest.first().text != "version") return false
            val version = when {
                rest.size == 2 -> rest[1]
                rest.size == 4 && rest[1].text == "(" && rest.last().text == ")" -> rest[2]
                else -> return false
            }
            return literal(version)?.matches(FabricToNeo262Values.pluginVersion) == true ||
                version.text in setOf("\"\$loom_version\"", "\"\${loom_version}\"")
        }

        fun loomMapping(block: GradleDslBlock): Boolean {
            val guard = block.statements.singleOrNull() ?: return false
            val inner = guard.trailingBlock ?: return false
            val use = inner.statements.singleOrNull() ?: return false
            if (block.closureParameters.isNotEmpty() || inner.closureParameters.isNotEmpty() ||
                hasComment(block.startOffset, block.endOffset) || use.trailingBlock != null ||
                guard.tokens.filter { it.kind == GradleDslTokenKind.STRING }.singleOrNull()?.let(::literal) !in LOOM_PLUGINS ||
                guard.tokens.shape() != "if(requested.id.id==#)" || use.tokens.shape() != "useModule(#)") return false
            val value = use.tokens[2]
            val coordinate = literal(value)
            if (coordinate != null) return coordinate.startsWith("net.fabricmc:fabric-loom:") &&
                coordinate.substringAfterLast(':').matches(FabricToNeo262Values.pluginVersion) &&
                coordinate.count { it == ':' } == 2
            return value.text in setOf("\"net.fabricmc:fabric-loom:\$loom_version\"",
                "\"net.fabricmc:fabric-loom:\${loom_version}\"")
        }
    }

    private fun migrateSettingsGradle(orig: String, isKts: Boolean, file: Path, exec: RuleExecution): String {
        val script = Script(orig, isKts)
        fun reject(reason: String): String {
            exec.match(FabricToNeo262RuleIds.BUILD_SETTINGS_GRADLE, file, 1)
                .refuse(RefusalCategory.AMBIGUOUS_TARGET, reason)
            return orig
        }
        val management = script.document.topLevelBlocks.filter { it.qualifiedHeader == "pluginManagement" }
        if (management.size > 1 || management.any { it.closureParameters.isNotEmpty() }) {
            return reject("Ambiguous pluginManagement block.")
        }
        val removals = mutableListOf<GradleDslTextEdit>()
        for (strategy in management.singleOrNull()?.childBlocks.orEmpty().filter { it.qualifiedHeader == "resolutionStrategy" }) {
            for (plugin in strategy.childBlocks.filter { it.qualifiedHeader == "eachPlugin" }) {
                if (script.loomMapping(plugin) && strategy.closureParameters.isEmpty()) {
                    removals.add(GradleDslTextEdit(plugin.startOffset, plugin.endOffset, ""))
                } else if (script.tokens.any { it.startOffset in plugin.startOffset until plugin.endOffset &&
                        (script.literal(it) in LOOM_PLUGINS || "net.fabricmc:fabric-loom:" in it.text) }) {
                    return reject("Cannot isolate Loom in a mixed plugin resolution clause.")
                }
            }
        }
        val result = GradleDslParser.applyEdits(orig, removals)
        val remaining = Script(result, isKts)
        remaining.liveProperty()?.let { return reject("Settings still use retired Gradle property '$it'.") }
        val pm = remaining.document.topLevelBlocks.singleOrNull { it.qualifiedHeader == "pluginManagement" }
        val repos = pm?.childBlocks.orEmpty().filter { it.qualifiedHeader == "repositories" }
        if (repos.size > 1 || repos.any { it.closureParameters.isNotEmpty() }) return reject("Ambiguous plugin repositories.")
        if (repos.singleOrNull()?.childBlocks.orEmpty().any { block ->
                block.qualifiedHeader == "maven" && block.statements.any { statement ->
                    statement.tokens.shape() in setOf("url=#", "url=uri(#)") && statement.tokens.any {
                        remaining.literal(it) == "https://maven.neoforged.net/releases"
                    }
                }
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
        if (pm != null) {
            val repositories = repos.singleOrNull()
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
        properties: Map<String, String>,
        modId: String,
        hasSplitClient: Boolean,
        hasGeneratedResources: Boolean,
        convertedAtRelPath: String?,
        changes: MutableList<Change>,
        exec: RuleExecution,
    ): String {
        var updated = migrateResourceTemplates(file, orig, isKts, properties["loader_version"], exec, changes)

        val script = Script(updated, isKts)
        val doc = script.document
        val rule = FabricToNeo262RuleIds.BUILD_GRADLE_SCRIPT
        fun reject(detail: String): String {
            exec.match(rule, file, 1).refuse(RefusalCategory.AMBIGUOUS_TARGET, detail)
            return orig
        }
        val edits = mutableListOf<GradleDslTextEdit>()
        val controls = setOf("if", "else", "for", "while", "when", "switch")
        if (doc.topLevelStatements.any { it.trailingBlock == null && it.tokens.firstOrNull()?.text in controls }) {
            return reject("Cannot prove unconditional loader configuration.")
        }
        val plugins = doc.topLevelBlocks.singleOrNull { it.qualifiedHeader == "plugins" }
            ?: return reject("Expected one top-level plugins block.")
        val loom = plugins.statements.singleOrNull(script::loomDeclaration)
            ?: return reject("Expected one directly applied Fabric Loom plugin with a proven version expression.")
        if (plugins.closureParameters.isNotEmpty() || plugins.statements.any { statement ->
                statement != loom && statement.tokens.any { script.literal(it) in LOOM_PLUGINS + TARGET_MODDEV_PLUGIN }
            } || script.tokens.any { it.text == "neoForge" }) {
            return reject("Conflicting loader plugin or existing NeoForge configuration.")
        }
        val replacement = if (isKts) """id("$TARGET_MODDEV_PLUGIN") version "$TARGET_MODDEV_VERSION"""" else
            """id '$TARGET_MODDEV_PLUGIN' version '$TARGET_MODDEV_VERSION'"""
        edits.add(GradleDslTextEdit(loom.startOffset, loom.endOffset, replacement))
        exec.match(rule, file, 1).accept()
        changes.add(Change(file, 1, "Apply ModDevGradle $TARGET_MODDEV_VERSION", loom.rawText, replacement, Confidence.HIGH, rule))

        val newline = if ("\r\n" in updated) "\r\n" else "\n"
        var removedDep = false
        for (block in doc.topLevelBlocks) {
            when (block.qualifiedHeader) {
                "loom", "fabricApi" -> {
                    val supported = if (block.qualifiedHeader == "loom") {
                        block.statements.all { statement ->
                            val trailing = statement.trailingBlock
                            when {
                                trailing == null -> statement.tokens.shape() == "splitEnvironmentSourceSets()" ||
                                    (convertedAtRelPath != null && statement.headName in setOf("accessWidenerPath", "accessWidenerPath.set"))
                                trailing.qualifiedHeader == "mods" && trailing.closureParameters.isEmpty() &&
                                    trailing.statements.isNotEmpty() -> trailing.statements.all { modStmt ->
                                    val modBlock = modStmt.trailingBlock
                                    val nameToken = modStmt.tokens.singleOrNull()
                                    modBlock != null && modBlock.closureParameters.isEmpty() &&
                                        nameToken != null && script.literal(nameToken) != null &&
                                        modBlock.statements.isNotEmpty() &&
                                        modBlock.statements.all { ss ->
                                            ss.trailingBlock == null && ss.tokens.shape() in setOf(
                                                "sourceSetsourceSets.main",
                                                "sourceSetsourceSets.client",
                                                "sourceSet(sourceSets.main)",
                                                "sourceSet(sourceSets.client)",
                                                "sourceSet(sourceSets.main.get())",
                                                "sourceSet(sourceSets.client.get())",
                                            )
                                        }
                                }
                                else -> false
                            }
                        }
                    } else {
                        val config = block.statements.singleOrNull()?.trailingBlock
                        config != null && config.qualifiedHeader == "configureDataGeneration" && config.closureParameters.isEmpty() &&
                            config.statements.singleOrNull()?.let { it.trailingBlock == null &&
                                it.tokens.shape() in setOf("client=true", "client=false") } == true
                    }
                    if (!supported || block.closureParameters.isNotEmpty() ||
                        doc.tokens.any { it.isTrivia && it.startOffset in block.startOffset until block.endOffset }) {
                        return reject("Cannot retire unsupported or annotated " + block.qualifiedHeader + " configuration.")
                    }
                    edits.add(GradleDslTextEdit(block.startOffset, block.endOffset, ""))
                    exec.match(rule, file, 1).accept()
                    changes.add(Change(file, 1, "Retire verified " + block.qualifiedHeader + " configuration",
                        block.rawText, "(removed)", Confidence.HIGH, rule))
                }
                "dependencies" -> for (statement in block.statements) {
                    if (statement.tokens.firstOrNull()?.text in controls && statement.trailingBlock == null) {
                        return reject("Cannot prove unconditional loader dependencies.")
                    }
                    val configuration = statement.headName.orEmpty()
                    val shape = statement.tokens.shape()
                    val direct = statement.trailingBlock == null && (shape == "$configuration(#)" ||
                        (!isKts && shape == "$configuration#"))
                    val token = statement.tokens.singleOrNull { it.kind == GradleDslTokenKind.STRING }
                    val literal = when {
                        !direct || token == null -> null
                        token.hasInterpolation && token.text.startsWith('"') && !token.text.startsWith("\"\"\"") ->
                            token.text.drop(1).dropLast(1)
                        else -> script.literal(token)
                    }
                    val coordinate = literal?.substringBeforeLast(':')
                    if (literal != null && coordinate != null && coordinate in CORE) {
                        if (block.closureParameters.isNotEmpty() || script.hasComment(statement.startOffset, statement.endOffset) ||
                            configuration !in setOf("minecraft", "implementation", "api", "modImplementation", "modApi") ||
                            (configuration == "minecraft") != (coordinate == "com.mojang:minecraft") ||
                            ('$' in literal && token?.hasInterpolation != true) ||
                            !provenVersion(coordinate, literal.substringAfterLast(':'), properties)) {
                            return reject("Unsupported loader dependency binding.")
                        }
                        edits.add(GradleDslTextEdit(statement.startOffset, statement.endOffset, ""))
                        removedDep = true
                    } else if (literal != null && configuration in DEPENDENCY_CONFIGS &&
                        FabricToNeo262Values.fabricVariant.containsMatchIn(literal.substringAfter(':').substringBefore(':'))) {
                        exec.match(rule, file, 1).refuse(RefusalCategory.MISSING_TARGET_SDK,
                            "Required Fabric-only artifact has no pinned NeoForge 26.2 target.")
                    } else if (configuration in setOf("minecraft", "mappings", "modImplementation", "modApi",
                            "modCompileOnly", "modRuntimeOnly") || statement.tokens.any { t ->
                            t.text == "fabricApi" || CORE.any { "$it:" in t.text } ||
                                (configuration in DEPENDENCY_CONFIGS && t.kind == GradleDslTokenKind.STRING &&
                                    FabricToNeo262Values.fabricVariant.containsMatchIn(t.text.substringAfter(':').substringBefore(':')))
                        }) {
                        return reject("Unproven Loom dependency statement.")
                    }
                }
            }
        }
        updated = GradleDslParser.applyEdits(updated, edits)
        Script(updated, isKts).liveProperty()?.let { key ->
            exec.match(FabricToNeo262RuleIds.BUILD_GRADLE_SCRIPT, file, 1).refuse(
                RefusalCategory.AMBIGUOUS_TARGET,
                "Gradle property '$key' is still used outside a proven Fabric metadata expansion.",
            )
            return orig
        }
        if (removedDep) {
            exec.match(FabricToNeo262RuleIds.BUILD_GRADLE_SCRIPT, file, 1).accept()
            changes.add(Change(file, 1, "Remove Fabric Loom minecraft/fabric-loader/fabric-api dependency declarations", "fabric dependencies", "(supplied by neoForge block)", Confidence.HIGH, FabricToNeo262RuleIds.BUILD_GRADLE_SCRIPT))
        }

        // Preserve existing repositories. Add the target project configuration.
        run {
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
tasks.withType<JavaCompile>().configureEach {
    options.release.set($TARGET_JAVA)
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
        create('$modId') {
            sourceSet(sourceSets.main)
        }
    }
}

java.toolchain.languageVersion = JavaLanguageVersion.of($TARGET_JAVA)
tasks.withType(JavaCompile).configureEach {
    it.options.release = $TARGET_JAVA
}
"""
            }
            updated = updated + newline + neoBlock.trimStart().replace("\n", newline)
            exec.match(FabricToNeo262RuleIds.BUILD_GRADLE_SCRIPT, file, 1).accept()
            changes.add(Change(file, 1, "Add ModDevGradle neoForge { version = '$TARGET_NEOFORGE_VERSION' } block", "(absent)", "neoForge { version = '$TARGET_NEOFORGE_VERSION' }", Confidence.HIGH, FabricToNeo262RuleIds.BUILD_GRADLE_SCRIPT))
        }

        val rewritten = Script(updated, isKts).document
        if (!rewritten.isBalanced || rewritten.topLevelBlocks.count { it.qualifiedHeader == "neoForge" } != 1) {
            return reject("Invalid rewritten ModDevGradle script.")
        }
        return updated
    }

    /** Only retire exact bindings in a single, directly owned resource expansion. */
    private fun migrateResourceTemplates(
        file: Path,
        text: String,
        isKts: Boolean,
        loaderVersion: String?,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): String {
        val script = Script(text, isKts)
        val edits = mutableListOf<GradleDslTextEdit>()
        val rule = FabricToNeo262RuleIds.BUILD_GRADLE_SCRIPT
        fun reject(detail: String): String {
            exec.match(rule, file, 1).refuse(RefusalCategory.AMBIGUOUS_TARGET, detail)
            return text
        }
        val declarations = script.document.topLevelStatements.filter { statement ->
            !isKts && statement.trailingBlock == null && statement.tokens.map { it.text }.let { parts ->
                parts.size == 10 && parts[0] == "def" && parts.drop(2) ==
                    listOf("=", "project", ".", "loader_version", ".", "toString", "(", ")")
            }
        }
        val declaration = declarations.singleOrNull()
        val alias = declaration?.tokens?.get(1)?.text
        fun property(tokens: List<GradleDslToken>, key: String): Boolean =
            tokens.map { it.text } == listOf("project", ".", key) ||
                (tokens.shape() in setOf("project.property(#)", "project.findProperty(#)") &&
                    script.literal(tokens[4]) == key)

        fun templatePath(statement: GradleDslStatement, call: String): GradleDslToken? {
            if (statement.tokens.shape() != "$call(#)") return null
            return statement.tokens[2].takeIf { script.literal(it) == "fabric.mod.json" }
        }
        fun replacePath(token: GradleDslToken) {
            val quote = token.text.first()
            edits.add(GradleDslTextEdit(token.startOffset, token.endOffset, "${quote}META-INF/neoforge.mods.toml$quote"))
        }
        for (resource in script.document.topLevelBlocks.filter {
            it.qualifiedHeader in setOf("tasks.processResources", "processResources")
        }) {
            if (resource.closureParameters.isNotEmpty()) return reject("Ambiguous resource task owner.")
            for (statement in resource.statements.filter { it.trailingBlock == null }) {
                templatePath(statement, "include")?.let(::replacePath)
            }
            val templates = resource.statements.filter { templatePath(it, "filesMatching") != null }
            if (templates.size > 1) return reject("Multiple Fabric templates in one resource task.")
            val template = templates.singleOrNull() ?: continue
            val block = template.trailingBlock ?: return reject("Missing Fabric resource closure.")
            replacePath(template.tokens[2])
            val expand = block.statements.singleOrNull()
            if (expand == null || expand.trailingBlock != null || block.closureParameters.isNotEmpty() ||
                script.hasComment(block.bodyStartOffset, block.bodyEndOffset)) return reject("Unproven Fabric expansion.")
            val tokens = expand.tokens
            val entries = if (isKts) {
                if (tokens.take(4).map { it.text } != listOf("expand", "(", "mapOf", "(") ||
                    tokens.takeLast(2).map { it.text } != listOf(")", ")")) return reject("Unsupported Kotlin expansion.")
                tokens.drop(4).dropLast(2)
            } else {
                if (tokens.firstOrNull()?.text != "expand") return reject("Unsupported Groovy expansion.")
                tokens.drop(1)
            }
            val chunks = mutableListOf<List<GradleDslToken>>()
            var start = 0
            for (i in entries.indices) if (entries[i].kind == GradleDslTokenKind.COMMA) {
                chunks.add(entries.subList(start, i))
                start = i + 1
            }
            chunks.add(entries.drop(start))
            val keys = linkedSetOf<String>()
            val removed = mutableSetOf<String>()
            val keep = mutableListOf<String>()
            for (chunk in chunks) {
                val key = chunk.firstOrNull()?.let(script::literal)
                if (key == null || chunk.size < 3 || chunk[1].text != (if (isKts) "to" else ":") ||
                    !keys.add(key)) return reject("Unresolved or repeated resource key.")
                val value = chunk.drop(2)
                if (key in REMOVED_FABRIC_PROPS && property(value, key)) {
                    removed.add(key)
                } else if (key == "loader_version" && alias != null && declaration != null &&
                    value.singleOrNull()?.text == alias && !loaderVersion.isNullOrBlank() &&
                    declaration.endOffset < resource.startOffset && script.uses(alias) == 2 &&
                    !script.hasComment(declaration.startOffset, declaration.endOffset) &&
                    keys.toList() in listOf(listOf("version", key), listOf("version", "minecraft_version", key)) &&
                    chunk === chunks.last() && chunks.dropLast(1).all { it.size == 3 && it.last().kind == GradleDslTokenKind.IDENTIFIER }
                ) {
                    edits.add(GradleDslTextEdit(declaration.startOffset, declaration.endOffset, ""))
                    removed.add(key)
                } else {
                    keep.add(text.substring(chunk.first().startOffset, chunk.last().endOffset))
                }
            }
            if (removed.isEmpty()) continue
            val prefix = text.substring(expand.startOffset, entries.first().startOffset)
            val suffix = text.substring(entries.last().endOffset, expand.endOffset)
            edits.add(GradleDslTextEdit(expand.startOffset, expand.endOffset,
                if (keep.isEmpty()) "" else prefix + keep.joinToString(", ") + suffix))
            val inputs = mutableSetOf<String>()
            for (input in resource.statements.filter { it.headName == "inputs.property" && it.trailingBlock == null }) {
                val args = input.tokens.drop(3)
                val values = if (args.firstOrNull()?.text == "(" && args.lastOrNull()?.text == ")")
                    args.drop(1).dropLast(1) else args
                val key = values.firstOrNull()?.let(script::literal) ?: continue
                if (key !in removed) continue
                if (!inputs.add(key)) return reject("Duplicate resource input binding.")
                if (values.getOrNull(1)?.text == "," && property(values.drop(2), key) &&
                    !script.hasComment(input.startOffset, input.endOffset)) {
                    edits.add(GradleDslTextEdit(input.startOffset, input.endOffset, ""))
                }
            }
        }
        if (declarations.any { statement -> edits.none { it.startOffset == statement.startOffset } }) {
            return reject("Cannot prove exclusive loader_version expansion for '${declarations.first().tokens[1].text}'.")
        }
        if (edits.isEmpty()) return text
        val updated = GradleDslParser.applyEdits(text, edits)
        if (!Script(updated, isKts).document.isBalanced) return reject("Malformed rewritten resource template.")
        exec.match(rule, file, 1).accept()
        changes.add(Change(file, 1, "Migrate the Fabric resource template and retire its proven inputs",
            "fabric.mod.json", "META-INF/neoforge.mods.toml", Confidence.HIGH, rule))
        return updated
    }

    private fun migrateFabricModJson(
        fmj: Path,
        meta: FabricToNeo262ProjectLayout.FabricModMetadata,
        info: FabricToNeo262ProjectLayout.ProjectInfo,
        convertedAtRelPath: String?,
        edits: BuildEdits,
        changes: MutableList<Change>,
        exec: RuleExecution,
    ) {
        // Validate required depends (fail closed on unknown Fabric-only third-party mod dependencies)
        for ((depId, depRange) in meta.depends) {
            val constraint = FabricToNeo262ProjectLayout.resolvePropertyTemplate(depRange, info.properties).trim()
            val proven = when (depId) {
                "minecraft" -> constraint in setOf(
                    TARGET_MC_VERSION, "=$TARGET_MC_VERSION", "~$TARGET_MC_VERSION",
                    ">=$TARGET_MC_VERSION", "$TARGET_MC_VERSION.x", "*",
                )
                "java" -> constraint in setOf("25", ">=25", ">=21", ">=17", "*")
                "fabricloader" -> isSatisfiedFabricLoaderConstraint(constraint)
                "fabric-api" -> isSatisfiedFabricApiConstraint(constraint)
                else -> false
            }
            if (proven) continue
            exec.match(FabricToNeo262RuleIds.METADATA_MODS_TOML, fmj, 1).refuse(
                RefusalCategory.MISSING_TARGET_SDK,
                "Required dependency constraint has no proven NeoForge 26.2 target.",
            )
        }

        val resolvedVersion = FabricToNeo262ProjectLayout.resolvePropertyTemplate(meta.version, info.properties)
        val invalidMixins = info.mixinDeclarations.any { mixin ->
            val path = mixin.configPath
            path == null || mixin.environment != "*" ||
                info.resourceRoots.count { it.resolve(mixin.configName).isRegularFile() } != 1 ||
                runCatching { Json.parseToJsonElement(path.readText()).jsonObject }.isFailure
        }
        if (resolvedVersion.isBlank() || listOf(resolvedVersion, meta.license, meta.name, meta.description).any { "\${" in it } ||
            meta.environment != "*" || invalidMixins) {
            exec.match(FabricToNeo262RuleIds.METADATA_MODS_TOML, fmj, 1).refuse(
                RefusalCategory.NON_LOSSLESS_FEATURE, "Unresolved metadata, side-specific mod or unsupported mixin binding.",
            )
            return
        }

        fun escToml(s: String): String = JsonPrimitive(s).toString().drop(1).dropLast(1)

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
        if (meta.contributors.isNotEmpty()) {
            sb.appendLine("credits = \"${escToml(meta.contributors.joinToString(", "))}\"")
        }
        val normDesc = meta.description.replace("\r\n", "\n").replace("\r", "\n")
        if ('\n' in normDesc) {
            if ("'''" !in normDesc && '\\' !in normDesc && !normDesc.endsWith("'")) {
                sb.appendLine("description = '''")
                sb.append(normDesc)
                if (!normDesc.endsWith("\n")) sb.appendLine()
                sb.appendLine("'''")
            } else {
                val safeMulti = normDesc.replace("\\", "\\\\").replace("\"\"\"", "\\\"\\\"\\\"")
                sb.appendLine("description = \"\"\"")
                sb.append(safeMulti)
                if (!safeMulti.endsWith("\n")) sb.appendLine()
                sb.appendLine("\"\"\"")
            }
        } else {
            sb.appendLine("description = \"${escToml(normDesc)}\"")
        }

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
        exec.match(FabricToNeo262RuleIds.METADATA_MODS_TOML, tomlPath, 1).accept()
        changes.add(
            Change(
                tomlPath,
                1,
                "Generate META-INF/neoforge.mods.toml from fabric.mod.json and retire fabric.mod.json",
                "fabric.mod.json",
                "META-INF/neoforge.mods.toml",
                Confidence.HIGH,
                FabricToNeo262RuleIds.METADATA_MODS_TOML,
            )
        )
        edits.put(tomlPath, sb.toString(), retire = fmj)
    }

    private fun isSatisfiedFabricLoaderConstraint(constraint: String): Boolean {
        if (constraint == "*") return true
        val m = FABRIC_LOADER_CONSTRAINT.matchEntire(constraint) ?: return false
        val major = m.groupValues[1].toIntOrNull() ?: return false
        val minor = m.groupValues[2].toIntOrNull() ?: return false
        val patch = m.groupValues[3].toIntOrNull() ?: return false
        if (major != 0) return false
        return minor < 20 || (minor == 20 && patch <= 1)
    }

    private fun isSatisfiedFabricApiConstraint(constraint: String): Boolean {
        if (constraint == "*") return true
        val raw = constraint.removePrefix(">=").removePrefix("=")
        return raw.matches(FabricToNeo262Values.apiVersion)
    }

    private fun provenVersion(coordinate: String, version: String, properties: Map<String, String>): Boolean {
        val allowed = when (coordinate) {
            "com.mojang:minecraft" -> setOf("minecraft_version")
            "net.fabricmc:fabric-loader" -> setOf("loader_version")
            "net.fabricmc.fabric-api:fabric-api" -> setOf("fabric_version", "fabric_api_version")
            else -> return false
        }
        val key = allowed.singleOrNull { version in setOf("\$$it", "\${$it}", "\${project.$it}") }
        val resolved = if (key == null) version else properties[key] ?: return false
        return when (coordinate) {
            "com.mojang:minecraft" -> resolved == TARGET_MC_VERSION
            "net.fabricmc:fabric-loader" -> resolved.matches(FabricToNeo262Values.loaderVersion)
            else -> resolved.matches(FabricToNeo262Values.apiVersion)
        }
    }

    companion object {
        const val TARGET_MC_VERSION = "26.2"
        const val TARGET_NEOFORGE_VERSION = "26.2.0.95"
        const val TARGET_GRADLE_VERSION = "9.2.1"
        const val TARGET_GRADLE_SHA256 = "72f44c9f8ebcb1af43838f45ee5c4aa9c5444898b3468ab3f4af7b6076c5bc3f"
        const val TARGET_MODDEV_PLUGIN = "net.neoforged.moddev"
        const val TARGET_MODDEV_VERSION = "2.0.151"
        const val TARGET_JAVA = 25

        private val INTERNAL_NAME = FabricToNeo262Values.internalName
        private val MEMBER_NAME = FabricToNeo262Values.memberName
        private val FABRIC_LOADER_CONSTRAINT = Regex("""^(?:>=|=)?(\d+)\.(\d+)\.(\d+)$""")
        private val PROPERTY_LOOKUPS = setOf(
            "property", "findProperty", "getProperty", "hasProperty", "gradleProperty", "getByName", "get", "getAt",
        )
        private val REMOVED_FABRIC_PROPS = setOf(
            "yarn_mappings",
            "loom_version",
            "loader_version",
            "fabric_version",
            "fabric_api_version",
        )

        private val LOOM_PLUGINS = setOf("net.fabricmc.fabric-loom", "net.fabricmc.fabric-loom-remap", "fabric-loom")
        private val CORE = setOf("com.mojang:minecraft", "net.fabricmc:fabric-loader", "net.fabricmc.fabric-api:fabric-api")
        private val DEPENDENCY_CONFIGS = setOf("implementation", "api", "modImplementation", "modApi", "include",
            "runtimeOnly", "modRuntimeOnly")
    }
}

private fun List<GradleDslToken>.shape(): String = joinToString("") {
    if (it.kind == GradleDslTokenKind.STRING) "#" else it.text
}
