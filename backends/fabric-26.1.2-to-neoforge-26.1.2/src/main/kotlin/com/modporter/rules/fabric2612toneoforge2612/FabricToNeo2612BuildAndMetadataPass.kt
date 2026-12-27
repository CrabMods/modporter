package com.modporter.rules.fabric2612toneoforge2612

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleExecution
import com.modporter.platforms.SourceMask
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
            convertedAtRelPath = migrateAccessWidener(awFile, info.primaryResourceRoot, write, changes, exec)
                ?: return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
            state.convertedAccessTransformerRelPath = convertedAtRelPath
        }

        // 2. gradle-wrapper.properties -> Gradle 9.2.1 + pinned SHA-256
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
                if (write) wrapperProps.writeText(updated)
            }
        }

        // 3. settings.gradle / settings.gradle.kts -> NeoForge Maven in pluginManagement
        val settingsFile = info.settingsFile
        if (settingsFile != null && settingsFile.isRegularFile()) {
            val orig = settingsFile.readText()
            val isKts = settingsFile.fileName.toString().endsWith(".kts")
            val updated = migrateSettingsGradle(orig, isKts, settingsFile, exec)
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
                if (write) settingsFile.writeText(updated)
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
                if (key in REMOVED_FABRIC_PROPS || key == "org.gradle.java.home") {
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
                            line,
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
            if (changed && write) propsFile.writeText(outLines.joinToString(nl).trimEnd() + nl)
        }

        // 5. build.gradle / build.gradle.kts -> ModDevGradle 2.0.148 + NeoForge 26.1.2.126
        val buildFile = info.buildFile
        if (buildFile != null && buildFile.isRegularFile()) {
            val orig = buildFile.readText()
            val updated = migrateBuildGradle(
                file = buildFile,
                orig = orig,
                isKts = info.isKotlinDsl,
                loaderVersion = info.properties["loader_version"],
                modId = modId,
                hasSplitClient = info.hasSplitClientSourceSet,
                hasGeneratedResources = info.hasGeneratedResources,
                convertedAtRelPath = convertedAtRelPath,
                changes = changes,
                exec = exec,
            )
            if (updated != orig && write) buildFile.writeText(updated)
        }

        // 6. fabric.mod.json -> META-INF/neoforge.mods.toml
        migrateFabricModJson(fmj, meta, info, convertedAtRelPath, write, changes, exec)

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
                if (write) cfgPath.writeText(rendered)
            }
        }

        return exec.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
    }

    /** Resolve declarations before removing Loom. A resource on disk alone is not a declaration. */
    private fun resolveAccessWidener(
        info: FabricToNeo2612ProjectLayout.ProjectInfo,
        meta: FabricToNeo2612ProjectLayout.FabricModMetadata,
    ): Path? {
        val build = info.buildGradleText.orEmpty()
        val code = SourceMask.mask(build)
        val references = Regex("""\baccessWidenerPath\b""").findAll(code).toList()
        if ("accessWidener" !in meta.rawObject && references.isEmpty()) return null
        require(info.primaryResourceRoot == info.root.resolve("src/main/resources") &&
            info.resourceRoots.none { Files.exists(it.resolve("META-INF/accesstransformer.cfg")) } &&
            !Regex("""\b(?:neoForge\s*\{|accessTransformers\b)""").containsMatchIn(code)
        ) { "ambiguous target resources or existing access transformer configuration" }

        fun validateRelative(relative: String) {
            require(relative.split('/').all { it != "." && it != ".." && it.matches(Regex("""[A-Za-z0-9_.-]+""")) }) {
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
        val offset = references.single().range.first
        val prefix = code.substring(0, offset)
        val blocks = ArrayDeque<Int>()
        for ((index, ch) in prefix.withIndex()) {
            if (ch == '{') blocks.addLast(index)
            if (ch == '}') require(blocks.removeLastOrNull() != null) { "unbalanced build script" }
        }
        val opening = blocks.singleOrNull()
        require(opening != null && prefix.substring(0, opening).substringAfterLast('\n').trim() == "loom" &&
            prefix.substringAfterLast('\n').isBlank()
        ) { "expected a direct declaration in a top-level loom block" }
        val line = SourceMask.mask(build, literals = false).substring(offset).substringBefore('\n').trimEnd()
        val literal = """(['"])([A-Za-z0-9_./-]+)\1"""
        val file = """file\s*\(\s*$literal\s*\)"""
        val rootFile = """rootDir\.toPath\(\)\.resolve\(\s*$literal\s*\)\.toFile\(\)"""
        val direct = Regex("""accessWidenerPath\s*=\s*$file""").matchEntire(line)
            ?: Regex("""accessWidenerPath\.set\(\s*$file\s*\)""").matchEntire(line)
        val resolved = Regex("""accessWidenerPath\.set\(\s*$rootFile\s*\)""").matchEntire(line)
        val binding = direct ?: resolved
        require(binding != null) { "unsupported accessWidenerPath expression" }
        if (resolved != null) {
            require(prefix.substring(opening + 1).isBlank() &&
                Regex("""\brootDir\b""").findAll(code).count() == 1 &&
                code.substring(offset + line.length).trimStart().startsWith("}")
            ) { "ambiguous rootDir or continued path expression" }
        }
        val relative = binding.groupValues[2]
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
        write: Boolean,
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
        val headerParts = headerRaw.substringBefore('#').trim().split(Regex("\\s+"))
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
            val parts = clean.split(Regex("\\s+"))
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
        if (write) {
            Files.createDirectories(atPath.parent)
            atPath.writeText(content)
            Files.deleteIfExists(awFile)
        }
        return atRel
    }

    /** Only match direct statements. Offsets in both masks are offsets in the original script. */
    private class Script(val text: String) {
        val code = SourceMask.mask(text)
        val uncommented = SourceMask.mask(text, literals = false)
        private val parent = IntArray(text.length)
        private val closing = mutableMapOf<Int, Int>()

        init {
            val stack = ArrayDeque<Int>()
            for ((i, ch) in code.withIndex()) {
                parent[i] = stack.lastOrNull() ?: -1
                if (ch == '{') stack.addLast(i)
                if (ch == '}') stack.removeLastOrNull()?.let { closing[it] = i }
            }
        }

        fun statements(pattern: Regex, inside: Int = -1) = pattern.findAll(text).filter {
            val start = it.range.first
            parent[start] == inside && code[start] == text[start] &&
                code.substring(0, start).takeLastWhile { c -> c != '\n' && c != '{' && c != ';' }.isBlank()
        }

        fun blocks(header: Regex, inside: Int = -1) = statements(header, inside).mapNotNull { match ->
            closing[match.range.last]?.let { end -> match.range to end }
        }

        fun liveProperty(): String? {
            val direct = Regex("""\b(?:$REMOVED_PROP_ALT)\b""")
            direct.find(code)?.let { return it.value }
            // Quoted keys and constant values are not reads. Interpolation and
            // lookups by name still depend on the property after migration.
            val lookup = Regex("""\b(?:property|findProperty|hasProperty|gradleProperty|getByName|get)\s*\(\s*['"]($REMOVED_PROP_ALT)['"]\s*\)|\[\s*['"]($REMOVED_PROP_ALT)['"]\s*]""")
            lookup.findAll(uncommented).firstOrNull { code[it.range.first] != ' ' }?.let {
                return it.groupValues[1].ifEmpty { it.groupValues[2] }
            }
            val interpolation = Regex("""\$(?:\{[^}]*?\b|(?:project\.)?)($REMOVED_PROP_ALT)\b""")
            return interpolation.find(uncommented)?.groupValues?.get(1)
        }
    }

    private fun migrateSettingsGradle(orig: String, isKts: Boolean, file: Path, exec: RuleExecution): String {
        val script = Script(orig)
        val removals = mutableListOf<IntRange>()
        for ((management, _) in script.blocks(PLUGIN_MANAGEMENT)) {
            for ((strategy, _) in script.blocks(RESOLUTION_STRATEGY, management.last)) {
                for ((plugin, end) in script.blocks(EACH_PLUGIN, strategy.last)) {
                    val body = orig.substring(plugin.last + 1, end)
                    if (LOOM_MAPPING.matches(body)) {
                        removals.add(plugin.first..end)
                    } else if (LOOM_ID.containsMatchIn(SourceMask.mask(body, literals = false))) {
                        exec.match(FabricToNeo2612RuleIds.BUILD_SETTINGS_GRADLE, file, 1).refuse(
                            RefusalCategory.AMBIGUOUS_TARGET, "Cannot isolate Loom in a mixed plugin resolution clause.",
                        )
                        return orig
                    }
                }
            }
        }
        var result = orig
        for (range in removals.asReversed()) result = result.removeRange(range)
        val remaining = Script(result)
        remaining.liveProperty()?.let { key ->
            exec.match(FabricToNeo2612RuleIds.BUILD_SETTINGS_GRADLE, file, 1).refuse(
                RefusalCategory.AMBIGUOUS_TARGET, "Settings still use retired Gradle property '$key'.",
            )
            return orig
        }
        if (result.contains("maven.neoforged.net")) return result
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
        val pm = remaining.blocks(PLUGIN_MANAGEMENT).firstOrNull()?.first
        if (pm != null) {
            val repositories = remaining.blocks(REPOSITORIES, pm.last).firstOrNull()?.first
            val offset = (repositories ?: pm).last + 1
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
        var updated = migrateResourceTemplates(file, orig, isKts, loaderVersion, exec, changes)

        // 1. Replace Fabric Loom plugin (with or without explicit version, e.g. when supplied by settings.gradle resolutionStrategy)
        //    with ModDevGradle 2.0.148 (horizontal whitespace only so trailing newline is preserved!)
        val loomPluginRx = Regex("""\bid[ \t]*\(?[ \t]*(['"])(?:net\.fabricmc\.fabric-loom(?:-remap)?|fabric-loom)\1[ \t]*\)?(?:[ \t]*version[ \t]*\(?[ \t]*(['"])[^'"\r\n]+\2[ \t]*\)?)?""")
        val pluginCode = SourceMask.mask(updated)
        val loomPlugins = loomPluginRx.findAll(updated).filter { pluginCode.startsWith("id", it.range.first) }.toList()
        if (loomPlugins.isNotEmpty()) {
            val before = loomPlugins.first().value
            val rep = if (isKts) {
                """id("$TARGET_MODDEV_PLUGIN") version "$TARGET_MODDEV_VERSION""""
            } else {
                """id '$TARGET_MODDEV_PLUGIN' version '$TARGET_MODDEV_VERSION'"""
            }
            for (plugin in loomPlugins.asReversed()) updated = updated.replaceRange(plugin.range, rep)
            exec.match(FabricToNeo2612RuleIds.BUILD_GRADLE_SCRIPT, file, 1).accept()
            changes.add(Change(file, 1, "Switch plugin from Fabric Loom to ModDevGradle $TARGET_MODDEV_VERSION", before, rep, Confidence.HIGH, FabricToNeo2612RuleIds.BUILD_GRADLE_SCRIPT))
        }

        // 2. Remove loom { ... } and fabricApi { ... } blocks cleanly by balanced braces
        val afterLoom = removeBalancedBlock(updated, "loom")
        if (afterLoom != updated) {
            updated = afterLoom
            exec.match(FabricToNeo2612RuleIds.BUILD_GRADLE_SCRIPT, file, 1).accept()
            changes.add(Change(file, 1, "Remove Fabric loom { ... } block", "loom { ... }", "(removed)", Confidence.HIGH, FabricToNeo2612RuleIds.BUILD_GRADLE_SCRIPT))
        }
        val afterFabricApi = removeBalancedBlock(updated, "fabricApi")
        if (afterFabricApi != updated) {
            updated = afterFabricApi
            exec.match(FabricToNeo2612RuleIds.BUILD_GRADLE_SCRIPT, file, 1).accept()
            changes.add(Change(file, 1, "Remove Fabric fabricApi { ... } block", "fabricApi { ... }", "(removed)", Confidence.HIGH, FabricToNeo2612RuleIds.BUILD_GRADLE_SCRIPT))
        }

        // 3. Inspect dependency declarations without rewriting commented examples or quoted text.
        val outLines = mutableListOf<String>()
        var removedDep = false
        val newline = if ("\r\n" in updated) "\r\n" else "\n"
        val masked = SourceMask.mask(updated).lines()
        val uncommented = SourceMask.mask(updated, literals = false).lines()
        for ((idx, line) in updated.lines().withIndex()) {
            if (masked[idx].isBlank()) {
                outLines.add(line)
                continue
            }
            val trimmed = uncommented[idx].trim()
            if (isFabricCoreDepLine(trimmed)) {
                removedDep = true
                continue
            }
            if (isUnportedFabricModDepLine(trimmed)) {
                exec.match(FabricToNeo2612RuleIds.BUILD_GRADLE_SCRIPT, file, idx + 1).refuse(
                    RefusalCategory.MISSING_TARGET_SDK,
                    "Required Fabric-only third-party dependency has no pinned NeoForge 26.1.2 target: $trimmed",
                )
            }
            val config = LEGACY_CONFIGURATION.find(masked[idx])
            outLines.add(if (config == null) line else
                line.replaceRange(config.range, config.value.removePrefix("mod").replaceFirstChar { it.lowercase() }))
        }
        updated = outLines.joinToString(newline)
        Script(updated).liveProperty()?.let { key ->
            exec.match(FabricToNeo2612RuleIds.BUILD_GRADLE_SCRIPT, file, 1).refuse(
                RefusalCategory.AMBIGUOUS_TARGET,
                "Gradle property '$key' is still used outside a proven Fabric metadata expansion.",
            )
            return orig
        }
        if (removedDep) {
            exec.match(FabricToNeo2612RuleIds.BUILD_GRADLE_SCRIPT, file, 1).accept()
            changes.add(Change(file, 1, "Remove Fabric Loom minecraft/fabric-loader/fabric-api dependency declarations", "fabric dependencies", "(supplied by neoForge block)", Confidence.HIGH, FabricToNeo2612RuleIds.BUILD_GRADLE_SCRIPT))
        }

        // 4. Remove Fabric-specific repositories block filter if needed & ensure Java 25 + neoForge block
        if (!Regex("""\bneoForge\s*\{""").containsMatchIn(updated)) {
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

    /** Retire inputs only when the same key and property feed this exact Fabric template. */
    private fun migrateResourceTemplates(
        file: Path,
        text: String,
        isKts: Boolean,
        loaderVersion: String?,
        exec: RuleExecution,
        changes: MutableList<Change>,
    ): String {
        val script = Script(text)
        val edits = mutableMapOf<IntRange, String>()
        val rule = FabricToNeo2612RuleIds.BUILD_GRADLE_SCRIPT
        val declarations = if (isKts) emptyList() else script.statements(LOADER_ALIAS).toList()
        val declaration = declarations.singleOrNull()
        val alias = declaration?.groupValues?.get(1)
        val aliasSyntaxSafe = !text.contains("/*") && !text.contains("'".repeat(3)) &&
            !text.contains("\"\"\"") && !text.contains("$/")
        for ((resource, _) in script.blocks(RESOURCE_BLOCK)) {
            val templates = script.blocks(FABRIC_TEMPLATE, resource.last).toList()
            if (templates.size > 1) {
                exec.match(rule, file, 1).refuse(
                    RefusalCategory.AMBIGUOUS_TARGET, "Multiple Fabric resource templates in one processResources block.",
                )
                return text
            }
            for (include in script.statements(FABRIC_INCLUDE, resource.last)) {
                edits[include.range] = include.value.replace("fabric.mod.json", "META-INF/neoforge.mods.toml")
            }
            val (header, end) = templates.singleOrNull() ?: continue
            edits[header] = text.substring(header).replace("fabric.mod.json", "META-INF/neoforge.mods.toml")
            val body = text.substring(header.last + 1, end)
            val expansion = (if (isKts) KOTLIN_EXPANSION else GROOVY_EXPANSION).matchEntire(body) ?: continue
            val entries = expansion.groupValues[2].split(',')
            val parsed = entries.mapNotNull { EXPANSION_ENTRY.matchEntire(it) }
            if (parsed.size != entries.size) continue
            val keys = parsed.map { it.groupValues[2] }
            if (keys.distinct().size != keys.size) continue
            val removed = mutableSetOf<String>()
            val kept = mutableListOf<String>()
            for ((i, entry) in parsed.withIndex()) {
                val key = keys[i]
                val value = entry.groupValues[3]
                if (key in REMOVED_FABRIC_PROPS && isPropertyRead(value, key)) {
                    removed.add(key)
                } else if (key == "loader_version" && declaration != null && value == alias &&
                    aliasSyntaxSafe && !loaderVersion.isNullOrBlank() && declaration.range.last < resource.first &&
                    Regex("""\b${Regex.escape(value)}\b""").findAll(text).count() == 2 &&
                    LOADER_EXPANSION.matches(body) && text.substring(resource.last + 1, header.first).none { it == '{' || it == '}' }
                ) {
                    edits[declaration.range] = ""
                    removed.add(key)
                } else {
                    kept.add(entries[i])
                }
            }
            if (removed.isEmpty()) continue
            edits[header.last + 1 until end] = if (kept.isEmpty()) "" else
                expansion.groupValues[1] + kept.joinToString(",") + expansion.groupValues[3]
            for (input in script.statements(FABRIC_INPUT, resource.last)) {
                val key = input.groupValues[2]
                val args = input.value.substringAfter("inputs.property").trim()
                if (args.count { it == '(' } == args.count { it == ')' } &&
                    key in removed && isPropertyRead(input.groupValues[3], key)
                ) edits[input.range] = ""
            }
        }
        if (declarations.any { it.range !in edits }) {
            exec.match(rule, file, 1).refuse(
                RefusalCategory.AMBIGUOUS_TARGET,
                "Cannot prove that '${declarations.first().groupValues[1]}' is used only by the Fabric loader_version metadata expansion.",
            )
            return text
        }
        if (edits.isEmpty()) return text
        val updated = StringBuilder(text)
        for ((range, replacement) in edits.entries.sortedByDescending { it.key.first }) {
            updated.replace(range.first, range.last + 1, replacement)
        }
        exec.match(rule, file, 1).accept()
        changes.add(Change(file, 1, "Migrate the Fabric resource template and retire its proven inputs",
            "fabric.mod.json", "META-INF/neoforge.mods.toml", Confidence.HIGH, rule))
        return updated.toString()
    }

    private fun isPropertyRead(value: String, key: String): Boolean =
        value == "project.$key" || PROPERTY_LOOKUP.matchEntire(value)?.groupValues?.get(2) == key

    private fun migrateFabricModJson(
        fmj: Path,
        meta: FabricToNeo2612ProjectLayout.FabricModMetadata,
        info: FabricToNeo2612ProjectLayout.ProjectInfo,
        convertedAtRelPath: String?,
        write: Boolean,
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
                    if (info.buildGradleText?.contains("expand") == true) "\${version}" else "\${file.jarVersion}"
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
        if (write) {
            Files.createDirectories(tomlPath.parent)
            tomlPath.writeText(sb.toString())
            Files.deleteIfExists(fmj)
        }
    }

    private fun isAllowedFabricDepend(depId: String): Boolean =
        depId in setOf("fabricloader", "fabric-api", "fabric", "minecraft", "java") ||
            depId.startsWith("fabric-")

    private fun isFabricCoreDepLine(trimmed: String): Boolean {
        if (trimmed.startsWith("//")) return false
        return trimmed.contains("com.mojang:minecraft:") ||
            trimmed.contains("net.fabricmc:fabric-loader:") ||
            trimmed.contains("net.fabricmc.fabric-api:fabric-api:") ||
            trimmed.contains("fabricApi.module(") ||
            Regex("""^mappings\s*[\("']""").containsMatchIn(trimmed)
    }

    private fun isUnportedFabricModDepLine(trimmed: String): Boolean {
        if (trimmed.startsWith("//") || trimmed.startsWith("compileOnly") || trimmed.startsWith("modCompileOnly")) return false
        val isDepConfig = Regex("""^(?:implementation|api|modImplementation|modApi|include|runtimeOnly|modRuntimeOnly)\b""").containsMatchIn(trimmed)
        if (!isDepConfig) return false
        if (FABRIC_ONLY_MOD_COORDS.any { trimmed.contains(it) }) return true
        // Only inspect the artifact segment of a direct Maven declaration. A group,
        // version or trailing comment containing the loader name proves nothing.
        val artifact = DIRECT_COORDINATE.find(trimmed)?.groupValues?.get(1) ?: return false
        return FABRIC_VARIANT.containsMatchIn(artifact)
    }

    companion object {
        const val TARGET_MC_VERSION = "26.1.2"
        const val TARGET_NEOFORGE_VERSION = "26.1.2.126"
        const val TARGET_GRADLE_VERSION = "9.2.1"
        const val TARGET_GRADLE_SHA256 = "72f44c9f8ebcb1af43838f45ee5c4aa9c5444898b3468ab3f4af7b6076c5bc3f"
        const val TARGET_MODDEV_PLUGIN = "net.neoforged.moddev"
        const val TARGET_MODDEV_VERSION = "2.0.148"
        const val TARGET_JAVA = 25

        private val REMOVED_FABRIC_PROPS = setOf(
            "yarn_mappings",
            "loom_version",
            "loader_version",
            "fabric_version",
            "fabric_api_version",
        )

        private val REMOVED_PROP_ALT = REMOVED_FABRIC_PROPS.joinToString("|") { Regex.escape(it) }
        private val PLUGIN_MANAGEMENT = Regex("""\bpluginManagement\s*\{""")
        private val REPOSITORIES = Regex("""\brepositories\s*\{""")
        private val RESOLUTION_STRATEGY = Regex("""\bresolutionStrategy\s*\{""")
        private val EACH_PLUGIN = Regex("""\beachPlugin\s*\{""")
        private const val LOOM_PLUGIN = """(?:net\.fabricmc\.fabric-loom(?:-remap)?|fabric-loom)"""
        private val LOOM_ID = Regex("""['"]$LOOM_PLUGIN['"]""")
        private val LOOM_MAPPING = Regex(
            """\s*if\s*\(\s*requested\.id\.id\s*==\s*(['"])$LOOM_PLUGIN\1\s*\)\s*\{\s*""" +
                """useModule\s*\(\s*"net\.fabricmc:fabric-loom:(?:\${'$'}\{loom_version}|\${'$'}loom_version|[\w.+-]+)"\s*\)\s*;?\s*}\s*"""
        )

        private val LOADER_ALIAS = Regex(
            """(?m)^def[ \t]+([A-Za-z_]\w*)[ \t]*=[ \t]*project\.loader_version\.toString\(\)[ \t]*\r?\n"""
        )
        private val RESOURCE_BLOCK = Regex("""\b(?:tasks\.)?processResources\s*\{""")
        private val FABRIC_INCLUDE = Regex("""(?m)\binclude\s*\(\s*(['"])fabric\.mod\.json\1\s*\)[ \t]*(?=\r?$)""")
        private val FABRIC_TEMPLATE = Regex("""\bfilesMatching\s*\(\s*(['"])fabric\.mod\.json\1\s*\)\s*\{""")
        private val LOADER_EXPANSION = Regex(
            """\s*expand\s+"version"\s*:\s*\w+(?:,\s*"minecraft_version"\s*:\s*\w+)?,""" +
                """\s*"loader_version"\s*:\s*\w+[ \t]*\r?\n\s*"""
        )
        private val GROOVY_EXPANSION = Regex("""(?s)(\s*expand[ \t]+)(.+?)(\s*)""")
        private val KOTLIN_EXPANSION = Regex("""(?s)(\s*expand\s*\(\s*mapOf\s*\(\s*)(.+?)(\s*\)\s*\)\s*)""")
        private const val PROPERTY_VALUE = """(?:project\.(?:property|findProperty)\s*\(\s*['"]\w+['"]\s*\)|(?:project\.)?\w+)"""
        private val PROPERTY_LOOKUP = Regex("""project\.(?:property|findProperty)\s*\(\s*(['"])(\w+)\1\s*\)""")
        private val EXPANSION_ENTRY = Regex("""\s*(['"])([\w.-]+)\1\s*(?::|to)\s*($PROPERTY_VALUE)\s*""")
        private val FABRIC_INPUT = Regex(
            """(?m)\binputs\.property[ \t]*(?:\([ \t]*)?(['"])($REMOVED_PROP_ALT)\1[ \t]*,[ \t]*($PROPERTY_VALUE)[ \t]*\)?[ \t]*(?=\r?$)"""
        )

        private val LEGACY_CONFIGURATION = Regex("""\bmod(?:Implementation|Api|CompileOnly|RuntimeOnly)\b""")
        private val DIRECT_COORDINATE = Regex("""^\w+\s*\(?\s*['"][^:'"\s]+:([^:'"\s]+):""")
        private val FABRIC_VARIANT = Regex("""-fabric(?:$|-(?:\d|mc\d|\$\{?(?:project\.)?(?:minecraft_version|mc_version)\b))""")
        private val FABRIC_ONLY_MOD_COORDS = listOf(
            "com.terraformersmc:modmenu:",
            "me.shedaniel.cloth:cloth-config-fabric:",
            "io.wispforest:owo-lib:",
            "org.ladysnake.cardinal-components-api:",
            "dev.emi:trinkets:",
            "net.fabricmc:fabric-language-kotlin:",
        )

        /** Removes a top-level named Groovy/Kotlin block (e.g. `loom { ... }`) using balanced brace matching. */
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
                if (depth != 0) break // Unbalanced braces: leave untouched rather than corrupting
            }
            return current
        }
    }
}
