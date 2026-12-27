package com.modporter.rules.fabric1211toneoforge1211

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Path
import kotlin.io.path.isRegularFile

/**
 * Migrates Fabric 1.21.1 Gradle/Loom build files, Mixin configs, and metadata to NeoForge 1.21.1:
 * - gradle-wrapper.properties -> Gradle 8.14.4
 * - build.gradle -> ModDevGradle 2.0.140 / NeoForge 21.1.230 / Java 21 (including split client source sets)
 * - settings.gradle -> NeoForged Maven repository
 * - fabric.mod.json -> META-INF/neoforge.mods.toml
 * - *.mixins.json -> strip Fabric refmap, normalize JAVA_21, map client/server environment arrays
 */
internal class FabricToNeoForge1211GradlePass(
    private val sdk: FabricToNeoForge1211SdkContext,
) : Pass {
    override val name = "Fabric 1.21.1 -> NeoForge 1.21.1 Gradle & Metadata"
    override val order = 30
    override val migratesBuildRoot = true

    override val registeredRuleIds = setOf(
        "f2n.1211.gradle.wrapper",
        "f2n.1211.gradle.build-script",
        "f2n.1211.gradle.settings",
        "f2n.1211.gradle.properties",
        "f2n.1211.meta.neoforge-mods-toml",
        "f2n.1211.meta.mixin-config-normalize",
        "f2n.1211.gradle.refusal-kotlin-dsl",
        "f2n.1211.gradle.refusal-missing-metadata",
        "f2n.1211.gradle.refusal-unsupported-metadata",
        "f2n.1211.gradle.refusal-unsupported-dependency",
    )

    companion object {
        const val TARGET_GRADLE_VERSION = "8.14.4"
        const val TARGET_GRADLE_SHA256 = "f1771298a70f6db5a29daf62378c4e18a17fc33c9ba6b14362e0cdf40610380d"
        const val TARGET_MODDEV_VERSION = "2.0.140"
        const val TARGET_NEOFORGE_VERSION = "21.1.230"
        const val TARGET_BUNDLED_MIXINEXTRAS_VERSION = "0.5.3"
        const val TARGET_JAVA = 21

        private val prettyJson = Json { prettyPrint = true }

        private val ALLOWED_FABRIC_DEPENDS = setOf(
            "fabricloader",
            "fabric-loader",
            "fabric",
            "fabric-api",
            "fabric-api-base",
            "minecraft",
            "java",
        )
        private val FABRIC_API_SUBMODULE_ID = Regex("""^fabric-[a-z0-9-]+-v\d+$""")
        private val ALLOWED_OTHER_ENTRYPOINTS = setOf("modmenu", "fabric-datagen")
        private val CHECKED_DEP_CONFIGS = setOf(
            "implementation",
            "api",
            "compileOnly",
            "runtimeOnly",
            "modImplementation",
            "modApi",
            "modCompileOnly",
            "modRuntimeOnly",
            "modLocalRuntime",
            "include",
        )
        private val ALLOWED_GRADLE_COORDS = listOf(
            "com.mojang:minecraft:",
            "net.fabricmc:yarn:",
            "net.fabricmc:fabric-loader:",
            "net.fabricmc.fabric-api:",
            "com.terraformersmc:modmenu:",
            "maven.modrinth:modmenu:",
        )
    }

    override fun isApplicable(projectDir: Path): Boolean =
        FabricToNeoForge1211ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.21.1" &&
            context.target.platform == "neoforge@1.21.1" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = FabricToNeoForge1211ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val notes = mutableListOf<ReportNote>()
        val exec = RuleExecution()

        fun finish(): PassResult {
            val result = exec.recordIn(
                PassResult(
                    passName = name,
                    changes = changes,
                    notes = notes,
                    registeredRuleIds = registeredRuleIds,
                )
            )
            if (result.refusals.isNotEmpty()) {
                sdk.recordRefusal()
            }
            sdk.flushOrDiscard(write = write, clearModFlag = true)
            return result
        }

        if (info.hasBuildGradleKts && info.buildGradleText == null) {
            exec.match("f2n.1211.gradle.refusal-kotlin-dsl", root.resolve("build.gradle.kts"), 1)
                .refuse("NON_LOSSLESS_FEATURE: Kotlin DSL build.gradle.kts is not automatically rewritten for Fabric->NeoForge 1.21.1.")
            return finish()
        }

        val rawModId = info.metadata?.id?.takeIf { it.isNotBlank() && !it.contains("\${") }
            ?: info.properties["mod_id"]?.takeIf { it.isNotBlank() && !it.contains("\${") }
        val modVersion = info.metadata?.version?.takeIf { it.isNotBlank() && !it.contains("\${") }
            ?: info.properties["mod_version"]?.takeIf { it.isNotBlank() && !it.contains("\${") }
            ?: extractBuildGradleStringProperty(info.buildGradleText, "version", info.properties)
        val mavenGroup = info.properties["maven_group"]?.takeIf { it.isNotBlank() && !it.contains("\${") }
            ?: info.properties["mod_group_id"]?.takeIf { it.isNotBlank() && !it.contains("\${") }
            ?: info.properties["mod_group"]?.takeIf { it.isNotBlank() && !it.contains("\${") }
            ?: info.properties["group"]?.takeIf { it.isNotBlank() && !it.contains("\${") }
            ?: extractBuildGradleStringProperty(info.buildGradleText, "group", info.properties)
        val modLicense = info.metadata?.license?.takeIf { it.isNotBlank() && !it.contains("\${") }
            ?: info.properties["mod_license"]?.takeIf { it.isNotBlank() && !it.contains("\${") }

        val metaAnchor = info.fabricModJson ?: root.resolve("gradle.properties")
        if (rawModId == null) {
            exec.match("f2n.1211.gradle.refusal-missing-metadata", metaAnchor, 1)
                .refuse("NON_LOSSLESS_FEATURE: Missing required mod id in fabric.mod.json and gradle.properties (mod_id).")
        }
        if (modVersion == null) {
            exec.match("f2n.1211.gradle.refusal-missing-metadata", metaAnchor, 1)
                .refuse("NON_LOSSLESS_FEATURE: Missing or unresolved mod version in fabric.mod.json, gradle.properties, and build.gradle.")
        }
        if (mavenGroup == null) {
            exec.match("f2n.1211.gradle.refusal-missing-metadata", root.resolve("gradle.properties"), 1)
                .refuse("NON_LOSSLESS_FEATURE: Missing explicit Maven group (maven_group / mod_group_id / build.gradle group).")
        }
        if (modLicense == null) {
            exec.match("f2n.1211.gradle.refusal-missing-metadata", metaAnchor, 1)
                .refuse("NON_LOSSLESS_FEATURE: Missing or unresolved mod license in fabric.mod.json and gradle.properties (mod_license).")
        }

        // Fail-closed metadata & dependency validation (never silently drop custom entrypoints, JiJ, adapters, or 3rd-party deps!)
        var hasUnsupportedMetaOrDep = false
        val metaForCheck = info.metadata
        if (metaForCheck != null) {
            if (metaForCheck.languageAdapters.isNotEmpty()) {
                exec.match("f2n.1211.gradle.refusal-unsupported-metadata", metaAnchor, 1)
                    .refuse("UNSUPPORTED_LOADER_API: fabric.mod.json declares custom languageAdapters ${metaForCheck.languageAdapters.keys.sorted()}, which have no automated NeoForge loader equivalent.")
                hasUnsupportedMetaOrDep = true
            }
            if (metaForCheck.nonDefaultEntrypointAdapters.isNotEmpty()) {
                exec.match("f2n.1211.gradle.refusal-unsupported-metadata", metaAnchor, 1)
                    .refuse("UNSUPPORTED_LOADER_API: fabric.mod.json entrypoints declare custom language adapters ${metaForCheck.nonDefaultEntrypointAdapters.distinct().sorted()}.")
                hasUnsupportedMetaOrDep = true
            }
            if (metaForCheck.jars.isNotEmpty()) {
                exec.match("f2n.1211.gradle.refusal-unsupported-metadata", metaAnchor, 1)
                    .refuse("NON_LOSSLESS_FEATURE: fabric.mod.json declares nested Jar-in-Jar entries ${metaForCheck.jars}, which cannot be silently stripped.")
                hasUnsupportedMetaOrDep = true
            }
            if (metaForCheck.hasLoomInjectedInterfaces) {
                exec.match("f2n.1211.gradle.refusal-unsupported-metadata", metaAnchor, 1)
                    .refuse("NON_LOSSLESS_FEATURE: fabric.mod.json declares custom loom:injected_interfaces, which requires Fabric Loom compile-time interface injection not supported by ModDevGradle.")
                hasUnsupportedMetaOrDep = true
            }
            val allEntrypoints = metaForCheck.mainEntrypoints +
                metaForCheck.clientEntrypoints +
                metaForCheck.serverEntrypoints +
                metaForCheck.otherEntrypoints.values.flatten()
            for (ep in allEntrypoints) {
                if (ep.contains("\${")) {
                    exec.match("f2n.1211.gradle.refusal-missing-metadata", metaAnchor, 1)
                        .refuse("NON_LOSSLESS_FEATURE: fabric.mod.json declares unresolved placeholder entrypoint '$ep' that is not defined in gradle.properties.")
                    hasUnsupportedMetaOrDep = true
                }
                if (ep.contains("::")) {
                    exec.match("f2n.1211.gradle.refusal-unsupported-metadata", metaAnchor, 1)
                        .refuse("NON_LOSSLESS_FEATURE: fabric.mod.json declares method-reference entrypoint '$ep', which cannot be synthesized into a NeoForge @Mod class.")
                    hasUnsupportedMetaOrDep = true
                }
            }
            for (mxName in metaForCheck.rawMixins) {
                if (mxName.contains("\${")) {
                    exec.match("f2n.1211.gradle.refusal-missing-metadata", metaAnchor, 1)
                        .refuse("NON_LOSSLESS_FEATURE: fabric.mod.json declares unresolved placeholder mixin config '$mxName' that is not defined in gradle.properties.")
                    hasUnsupportedMetaOrDep = true
                }
            }
            if (metaForCheck.accessWidener?.contains("\${") == true) {
                exec.match("f2n.1211.gradle.refusal-missing-metadata", metaAnchor, 1)
                    .refuse("NON_LOSSLESS_FEATURE: fabric.mod.json declares unresolved placeholder accessWidener '${metaForCheck.accessWidener}' that is not defined in gradle.properties.")
                hasUnsupportedMetaOrDep = true
            }
            for ((epKey, epVals) in metaForCheck.otherEntrypoints) {
                if (epVals.isNotEmpty() && epKey !in ALLOWED_OTHER_ENTRYPOINTS) {
                    exec.match("f2n.1211.gradle.refusal-unsupported-metadata", metaAnchor, 1)
                        .refuse("UNSUPPORTED_LOADER_API: fabric.mod.json declares unsupported custom entrypoint '$epKey' ($epVals), which cannot be silently dropped.")
                    hasUnsupportedMetaOrDep = true
                }
            }
            for (depId in metaForCheck.depends.keys) {
                val allowed = depId in ALLOWED_FABRIC_DEPENDS || FABRIC_API_SUBMODULE_ID.matches(depId)
                if (!allowed) {
                    exec.match("f2n.1211.gradle.refusal-unsupported-dependency", metaAnchor, 1)
                        .refuse("UNSUPPORTED_LOADER_API: fabric.mod.json requires unmapped dependency '$depId', which cannot be silently stripped.")
                    hasUnsupportedMetaOrDep = true
                }
            }
        }
        val buildGradleForCheck = info.buildGradleText
        if (buildGradleForCheck != null) {
            val buildFileAnchor = root.resolve("build.gradle")
            for (unmappedDep in findUnmappedGradleDependencies(buildGradleForCheck)) {
                exec.match("f2n.1211.gradle.refusal-unsupported-dependency", buildFileAnchor, 1)
                    .refuse("UNSUPPORTED_LOADER_API: build.gradle declares unmapped dependency '$unmappedDep', which cannot be silently stripped.")
                hasUnsupportedMetaOrDep = true
            }
        }
        for (mx in info.mixinDeclarations) {
            val cfgPath = mx.configPath ?: continue
            val parsed = runCatching { Json.parseToJsonElement(sdk.readProjectText(cfgPath)).jsonObject }.getOrNull() ?: continue
            val meObj = parsed["mixinextras"] as? JsonObject ?: continue
            val minVer = meObj["minVersion"]?.jsonPrimitive?.content?.trim() ?: continue
            if (isVersionGreaterThan(minVer, TARGET_BUNDLED_MIXINEXTRAS_VERSION)) {
                exec.match("f2n.1211.gradle.refusal-unsupported-metadata", cfgPath, 1)
                    .refuse("MISSING_TARGET_SDK: Mixin config '${mx.configName}' requires MixinExtras >= $minVer, but target NeoForge $TARGET_NEOFORGE_VERSION bundles MixinExtras $TARGET_BUNDLED_MIXINEXTRAS_VERSION.")
                hasUnsupportedMetaOrDep = true
            }
        }

        if (rawModId == null || modVersion == null || mavenGroup == null || modLicense == null || hasUnsupportedMetaOrDep) {
            return finish()
        }

        val modId = FabricToNeoForge1211ProjectLayout.normalizeNeoForgeModId(rawModId)
        val archivesName = info.properties["archives_base_name"]?.takeIf { it.isNotBlank() } ?: modId

        // 1. gradle-wrapper.properties -> Gradle 8.14.4 (pinned SHA-256) + normalize gradlew CRLF -> LF
        val gradlewScript = root.resolve("gradlew")
        if (gradlewScript.isRegularFile()) {
            val rawScript = sdk.readProjectText(gradlewScript)
            if (rawScript.contains('\r')) {
                val lfScript = rawScript.replace("\r\n", "\n").replace("\r", "\n")
                changes.add(Change(gradlewScript, 1, "Normalize gradlew shell script line endings (CRLF -> LF)", "gradlew (CRLF)", "gradlew (LF)", Confidence.HIGH, "f2n.1211.gradle.wrapper"))
                exec.match("f2n.1211.gradle.wrapper", gradlewScript, 1).accept()
                sdk.stageWrite(gradlewScript, lfScript, executable = true)
            }
        }
        val wrapperProps = root.resolve("gradle/wrapper/gradle-wrapper.properties")
        if (wrapperProps.isRegularFile()) {
            val orig = sdk.readProjectText(wrapperProps)
            val distRegex = Regex("""(?m)^(distributionUrl\s*=\s*).*$""")
            val updated = if (distRegex.containsMatchIn(orig)) {
                distRegex.replace(orig) { m ->
                    "${m.groupValues[1]}https\\://services.gradle.org/distributions/gradle-$TARGET_GRADLE_VERSION-bin.zip"
                }
            } else {
                orig
            }
            val shaRegex = Regex("""(?m)^(distributionSha256Sum\s*=\s*).*$""")
            val pinned = if (shaRegex.containsMatchIn(updated)) {
                shaRegex.replace(updated) { m -> "${m.groupValues[1]}$TARGET_GRADLE_SHA256" }
                    .trimEnd('\r', '\n') + "\n"
            } else {
                updated.trimEnd('\r', '\n') + "\ndistributionSha256Sum=$TARGET_GRADLE_SHA256\n"
            }
            if (pinned != orig) {
                changes.add(Change(wrapperProps, 1, "Upgrade Gradle wrapper to $TARGET_GRADLE_VERSION (pinned SHA-256) for ModDevGradle $TARGET_MODDEV_VERSION", "gradle-wrapper.properties (Fabric)", "gradle-$TARGET_GRADLE_VERSION-bin.zip", Confidence.HIGH, "f2n.1211.gradle.wrapper"))
                exec.match("f2n.1211.gradle.wrapper", wrapperProps, 1).accept()
                sdk.stageWrite(wrapperProps, pinned)
            }
        }

        // 2. settings.gradle -> NeoForged pluginManagement
        val settingsFile = root.resolve("settings.gradle")
        val settingsContent = """
            pluginManagement {
                repositories {
                    mavenLocal()
                    gradlePluginPortal()
                    maven {
                        name = 'NeoForged'
                        url = 'https://maven.neoforged.net/releases'
                    }
                    mavenCentral()
                }
            }
            rootProject.name = '$archivesName'
        """.trimIndent() + "\n"
        if (settingsFile.isRegularFile() && sdk.readProjectText(settingsFile) != settingsContent) {
            changes.add(Change(settingsFile, 1, "Rewrite settings.gradle for NeoForged ModDevGradle", "settings.gradle (Fabric)", "settings.gradle (NeoForge)", Confidence.HIGH, "f2n.1211.gradle.settings"))
            exec.match("f2n.1211.gradle.settings", settingsFile, 1).accept()
            sdk.stageWrite(settingsFile, settingsContent)
        }

        // 3. gradle.properties -> NeoForge 21.1.230
        val propsFile = root.resolve("gradle.properties")
        val propsContent = buildString {
            appendLine("org.gradle.jvmargs=-Xmx2G")
            appendLine("org.gradle.daemon=false")
            appendLine("minecraft_version=1.21.1")
            appendLine("neo_version=$TARGET_NEOFORGE_VERSION")
            appendLine("mod_id=$modId")
            appendLine("mod_version=$modVersion")
            appendLine("mod_group_id=$mavenGroup")
            appendLine("archives_base_name=$archivesName")
        }
        if (propsFile.isRegularFile() && sdk.readProjectText(propsFile) != propsContent) {
            changes.add(Change(propsFile, 1, "Rewrite gradle.properties for NeoForge $TARGET_NEOFORGE_VERSION", "gradle.properties (Fabric)", "gradle.properties (NeoForge)", Confidence.HIGH, "f2n.1211.gradle.properties"))
            exec.match("f2n.1211.gradle.properties", propsFile, 1).accept()
            sdk.stageWrite(propsFile, propsContent)
        }

        // 4. build.gradle -> ModDevGradle 2.0.140 (preserving extra / split-client sourceDirs)
        val extraJavaDirs = info.javaRoots
            .map { info.relativeUnix(it) }
            .filter { it != "src/main/java" }
        val extraResDirs = info.resourceRoots
            .map { info.relativeUnix(it) }
            .filter { it != "src/main/resources" }
        val sourceSetsBlock = if (extraJavaDirs.isNotEmpty() || extraResDirs.isNotEmpty()) {
            buildString {
                appendLine()
                appendLine("sourceSets {")
                appendLine("    main {")
                if (extraJavaDirs.isNotEmpty()) {
                    appendLine("        java.srcDirs += [${extraJavaDirs.joinToString(", ") { "'$it'" }}]")
                }
                if (extraResDirs.isNotEmpty()) {
                    appendLine("        resources.srcDirs += [${extraResDirs.joinToString(", ") { "'$it'" }}]")
                }
                appendLine("    }")
                appendLine("}")
            }
        } else {
            ""
        }

        val buildFile = root.resolve("build.gradle")
        val buildContent = """
            plugins {
                id 'java-library'
                id 'net.neoforged.moddev' version '$TARGET_MODDEV_VERSION'
            }

            version = project.mod_version
            group = project.mod_group_id

            base {
                archivesName = project.archives_base_name
            }

            java.toolchain.languageVersion = JavaLanguageVersion.of($TARGET_JAVA)
            $sourceSetsBlock
            neoForge {
                version = project.neo_version
                validateAccessTransformers = true

                runs {
                    server {
                        server()
                        programArgument '--nogui'
                    }
                    client {
                        client()
                    }
                    gameTestServer {
                        type = 'gameTestServer'
                    }
                }

                mods {
                    "${'$'}{project.mod_id}" {
                        sourceSet(sourceSets.main)
                    }
                }
            }

            repositories {
                mavenCentral()
            }

            tasks.withType(JavaCompile).configureEach {
                options.encoding = 'UTF-8'
                options.release = $TARGET_JAVA
            }
        """.trimIndent() + "\n"
        if (buildFile.isRegularFile()) {
            changes.add(Change(buildFile, 1, "Rewrite build.gradle from Fabric Loom to NeoForged ModDevGradle $TARGET_MODDEV_VERSION", "build.gradle (Loom)", "build.gradle (ModDevGradle)", Confidence.HIGH, "f2n.1211.gradle.build-script"))
            exec.match("f2n.1211.gradle.build-script", buildFile, 1).accept()
            sdk.stageWrite(buildFile, buildContent)
        }

        // 5. Normalize Mixin configs (strip refmap, enforce JAVA_21, map client/server environment arrays)
        for (mx in info.mixinDeclarations) {
            val cfgPath = mx.configPath ?: continue
            val origJson = sdk.readProjectText(cfgPath)
            val parsed = runCatching { Json.parseToJsonElement(origJson).jsonObject }.getOrNull() ?: continue
            val updatedMap = parsed.toMutableMap()
            var changed = false

            if (updatedMap.remove("refmap") != null) {
                changed = true
            }
            if (updatedMap["compatibilityLevel"]?.toString()?.trim('"') != "JAVA_21") {
                updatedMap["compatibilityLevel"] = JsonPrimitive("JAVA_21")
                changed = true
            }
            val effectiveEnv = when {
                mx.environment != "*" -> mx.environment
                info.metadata?.environment == "client" -> "client"
                info.metadata?.environment == "server" -> "server"
                else -> "*"
            }
            if (effectiveEnv == "client" && mx.commonMixins.isNotEmpty()) {
                val mergedClient = (mx.clientMixins + mx.commonMixins).distinct().map { JsonPrimitive(it) }
                updatedMap["client"] = JsonArray(mergedClient)
                updatedMap.remove("mixins")
                changed = true
            } else if (effectiveEnv == "server" && mx.commonMixins.isNotEmpty()) {
                val mergedServer = (mx.serverMixins + mx.commonMixins).distinct().map { JsonPrimitive(it) }
                updatedMap["server"] = JsonArray(mergedServer)
                updatedMap.remove("mixins")
                changed = true
            }

            if (changed) {
                val rendered = prettyJson.encodeToString(JsonObject(updatedMap)) + "\n"
                changes.add(Change(cfgPath, 1, "Normalize Mixin config '${mx.configName}' for NeoForge 1.21.1 (no refmap, JAVA_21, dist arrays)", mx.configName, "normalized ${mx.configName}", Confidence.HIGH, "f2n.1211.meta.mixin-config-normalize"))
                exec.match("f2n.1211.meta.mixin-config-normalize", cfgPath, 1).accept()
                sdk.stageWrite(cfgPath, rendered)
            }
        }

        // 6. Generate META-INF/neoforge.mods.toml from fabric.mod.json (staged; flushed atomically at end!)
        val meta = info.metadata
        if (meta != null) {
            val hasSynthesizedOrPresentMod = sdk.hasSynthesizedModAnnotation(root) ||
                info.allJavaFiles.any { jf ->
                    Regex("""@(?:net\.neoforged\.fml\.common\.)?Mod\s*\(""").containsMatchIn(sdk.readProjectText(jf))
                }
            val tomlPath = info.primaryResourceRoot.resolve("META-INF/neoforge.mods.toml")
            val tomlContent = buildNeoForgeModsToml(meta, modVersion, modLicense, info.mixinDeclarations, hasSynthesizedOrPresentMod)
            changes.add(Change(tomlPath, 1, "Generate META-INF/neoforge.mods.toml from fabric.mod.json", "fabric.mod.json", "META-INF/neoforge.mods.toml", Confidence.HIGH, "f2n.1211.meta.neoforge-mods-toml"))
            exec.match("f2n.1211.meta.neoforge-mods-toml", tomlPath, 1).accept()
            sdk.stageWrite(tomlPath, tomlContent)
            info.fabricModJson?.let { sdk.stageDelete(it) }
        }

        return finish()
    }

    private fun stripGroovyComments(text: String): String {
        val sb = StringBuilder(text.length)
        var i = 0
        var inSingle = false
        var inDouble = false
        while (i < text.length) {
            val c = text[i]
            val next = text.getOrNull(i + 1)
            when {
                inSingle -> {
                    sb.append(c)
                    if (c == '\\' && next != null) { sb.append(next); i += 2; continue }
                    if (c == '\'') inSingle = false
                    i++
                }
                inDouble -> {
                    sb.append(c)
                    if (c == '\\' && next != null) { sb.append(next); i += 2; continue }
                    if (c == '"') inDouble = false
                    i++
                }
                c == '/' && next == '/' -> {
                    while (i < text.length && text[i] != '\n') i++
                }
                c == '/' && next == '*' -> {
                    i += 2
                    while (i + 1 < text.length && !(text[i] == '*' && text[i + 1] == '/')) i++
                    if (i + 1 < text.length) i += 2
                }
                c == '\'' -> { inSingle = true; sb.append(c); i++ }
                c == '"' -> { inDouble = true; sb.append(c); i++ }
                else -> { sb.append(c); i++ }
            }
        }
        return sb.toString()
    }

    private fun extractBraceBlocks(text: String, keyword: String): List<String> {
        val blocks = mutableListOf<String>()
        val headerRegex = Regex("""\b$keyword\s*\{""")
        var searchStart = 0
        while (searchStart < text.length) {
            val match = headerRegex.find(text, searchStart) ?: break
            val openIdx = match.range.last
            var depth = 0
            var i = openIdx
            var inSingle = false
            var inDouble = false
            var closeIdx = -1
            while (i < text.length) {
                val c = text[i]
                val next = text.getOrNull(i + 1)
                when {
                    inSingle -> {
                        if (c == '\\' && next != null) { i += 2; continue }
                        if (c == '\'') inSingle = false
                    }
                    inDouble -> {
                        if (c == '\\' && next != null) { i += 2; continue }
                        if (c == '"') inDouble = false
                    }
                    c == '\'' -> inSingle = true
                    c == '"' -> inDouble = true
                    c == '{' -> depth++
                    c == '}' -> {
                        depth--
                        if (depth == 0) {
                            closeIdx = i
                            break
                        }
                    }
                }
                i++
            }
            if (closeIdx > openIdx) {
                blocks.add(text.substring(openIdx + 1, closeIdx))
                searchStart = closeIdx + 1
            } else {
                break
            }
        }
        return blocks
    }

    private fun findUnmappedGradleDependencies(buildText: String): List<String> {
        val cleaned = stripGroovyComments(buildText)
        val depBlocks = extractBraceBlocks(cleaned, "dependencies")
        if (depBlocks.isEmpty()) return emptyList()
        val unmapped = mutableListOf<String>()
        val stmtRegex = Regex("""^([A-Za-z_][A-Za-z0-9_]*)\s*(?:\(|\s+)(.+)$""")
        val quotedRegex = Regex("""['"]([^'"]+)['"]""")
        for (block in depBlocks) {
            // Strip nested closure bodies inside dependencies { ... } (e.g., exclude blocks) before line scanning
            val flatLines = mutableListOf<String>()
            var nestedDepth = 0
            for (rawLine in block.lineSequence()) {
                val trimmed = rawLine.trim()
                if (nestedDepth == 0 && trimmed.isNotEmpty()) {
                    flatLines.add(trimmed)
                }
                var inS = false
                var inD = false
                var j = 0
                while (j < trimmed.length) {
                    val ch = trimmed[j]
                    when {
                        inS -> { if (ch == '\\') j++; else if (ch == '\'') inS = false }
                        inD -> { if (ch == '\\') j++; else if (ch == '"') inD = false }
                        ch == '\'' -> inS = true
                        ch == '"' -> inD = true
                        ch == '{' -> nestedDepth++
                        ch == '}' && nestedDepth > 0 -> nestedDepth--
                    }
                    j++
                }
            }
            for (line in flatLines) {
                val m = stmtRegex.find(line) ?: continue
                val cfg = m.groupValues[1]
                if (cfg !in CHECKED_DEP_CONFIGS) continue
                val rawArg = m.groupValues[2].trim()
                // Ignore any inline trailing closure `{ exclude ... }` when extracting the coordinate string
                val argExpr = stripUnquotedTrailingClosure(rawArg)
                if (cfg == "include") {
                    unmapped.add(line)
                    continue
                }
                if (argExpr.startsWith("fabricApi.module")) continue
                val quotes = quotedRegex.findAll(argExpr).map { it.groupValues[1].trim() }.toList()
                val allAllowed = quotes.isNotEmpty() && quotes.all { coord ->
                    ALLOWED_GRADLE_COORDS.any { prefix -> coord.startsWith(prefix) }
                }
                if (!allAllowed) {
                    unmapped.add(line)
                }
            }
        }
        return unmapped
    }

    private fun stripUnquotedTrailingClosure(expr: String): String {
        var inS = false
        var inD = false
        var i = 0
        while (i < expr.length) {
            val ch = expr[i]
            when {
                inS -> { if (ch == '\\') i++; else if (ch == '\'') inS = false }
                inD -> { if (ch == '\\') i++; else if (ch == '"') inD = false }
                ch == '\'' -> inS = true
                ch == '"' -> inD = true
                ch == '{' -> return expr.substring(0, i).trim()
            }
            i++
        }
        return expr
    }

    private fun extractBuildGradleStringProperty(
        buildText: String?,
        propName: String,
        props: Map<String, String>,
    ): String? {
        if (buildText == null) return null
        val match = Regex("""(?m)^\s*(?:project\.)?$propName\s*=\s*['"]([^'"]+)['"]""").find(buildText)
            ?: return null
        val resolved = FabricToNeoForge1211ProjectLayout.resolvePropertyTemplate(match.groupValues[1], props).trim()
        return resolved.takeIf { it.isNotEmpty() && !it.contains("\${") }
    }

    private fun tomlEscape(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\r", "").replace("\n", "\\n")

    private fun isVersionGreaterThan(required: String, maxSupported: String): Boolean {
        val reqCore = required.trim().substringBefore('-').substringBefore('+')
        val maxCore = maxSupported.trim().substringBefore('-').substringBefore('+')
        val reqParts = reqCore.split('.').map { it.toIntOrNull() ?: return true }
        val maxParts = maxCore.split('.').map { it.toIntOrNull() ?: return true }
        val len = maxOf(reqParts.size, maxParts.size)
        for (i in 0 until len) {
            val r = reqParts.getOrElse(i) { 0 }
            val m = maxParts.getOrElse(i) { 0 }
            if (r != m) return r > m
        }
        return false
    }

    private fun isValidHttpUrl(raw: String?): Boolean {
        val trimmed = raw?.trim() ?: return false
        if (trimmed.isEmpty() || trimmed.contains("\${")) return false
        return runCatching {
            val uri = java.net.URI(trimmed)
            val scheme = uri.scheme?.lowercase()
            (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
        }.getOrDefault(false)
    }

    private fun buildNeoForgeModsToml(
        meta: FabricToNeoForge1211ProjectLayout.FabricMetadata,
        resolvedVersion: String,
        resolvedLicense: String,
        mixins: List<FabricToNeoForge1211ProjectLayout.MixinDeclaration>,
        hasSynthesizedOrPresentMod: Boolean,
    ): String = buildString {
        val hasCodeEntrypoint = hasSynthesizedOrPresentMod ||
            meta.mainEntrypoints.isNotEmpty() ||
            meta.clientEntrypoints.isNotEmpty() ||
            meta.serverEntrypoints.isNotEmpty() ||
            !meta.otherEntrypoints["modmenu"].isNullOrEmpty()
        appendLine("modLoader=\"${if (hasCodeEntrypoint) "javafml" else "lowcodefml"}\"")
        appendLine("loaderVersion=\"${if (hasCodeEntrypoint) "[4,)" else "[1,)"}\"")
        appendLine("license=\"${tomlEscape(resolvedLicense)}\"")
        if (isValidHttpUrl(meta.issues)) {
            appendLine("issueTrackerURL=\"${tomlEscape(meta.issues!!.trim())}\"")
        }
        appendLine()
        appendLine("[[mods]]")
        appendLine("modId=\"${tomlEscape(meta.neoForgeId)}\"")
        appendLine("version=\"${tomlEscape(resolvedVersion)}\"")
        appendLine("displayName=\"${tomlEscape(meta.name)}\"")
        if (meta.authors.isNotEmpty()) {
            appendLine("authors=\"${tomlEscape(meta.authors.joinToString(", "))}\"")
        }
        if (meta.description.isNotBlank()) {
            appendLine("description='''${meta.description.replace("'''", "")}'''")
        }
        if (isValidHttpUrl(meta.homepage)) {
            appendLine("displayURL=\"${tomlEscape(meta.homepage!!.trim())}\"")
        }
        appendLine()
        for (mx in mixins) {
            // Fabric Loader never loads a client-only mixin config for a server-only mod (or vice versa);
            // omitting unreachable opposite-environment configs avoids NeoForge MixinInitialisationError on absent template files.
            val unreachableOppositeEnv = (mx.environment == "client" && meta.environment == "server") ||
                (mx.environment == "server" && meta.environment == "client")
            if (unreachableOppositeEnv) continue
            appendLine("[[mixins]]")
            appendLine("config=\"${tomlEscape(mx.configName)}\"")
            appendLine()
        }
        appendLine("[[dependencies.${meta.neoForgeId}]]")
        appendLine("modId=\"neoforge\"")
        appendLine("type=\"required\"")
        appendLine("versionRange=\"[21.1,)\"")
        appendLine("ordering=\"NONE\"")
        appendLine("side=\"BOTH\"")
        appendLine()
        appendLine("[[dependencies.${meta.neoForgeId}]]")
        appendLine("modId=\"minecraft\"")
        appendLine("type=\"required\"")
        appendLine("versionRange=\"[1.21.1,1.22)\"")
        appendLine("ordering=\"NONE\"")
        appendLine("side=\"BOTH\"")
    }
}
