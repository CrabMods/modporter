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
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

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
    )

    companion object {
        const val TARGET_GRADLE_VERSION = "8.14.4"
        const val TARGET_MODDEV_VERSION = "2.0.140"
        const val TARGET_NEOFORGE_VERSION = "21.1.230"
        const val TARGET_JAVA = 21

        private val prettyJson = Json { prettyPrint = true }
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

        if (info.hasBuildGradleKts && info.buildGradleText == null) {
            exec.match("f2n.1211.gradle.refusal-kotlin-dsl", root.resolve("build.gradle.kts"), 1)
                .refuse("NON_LOSSLESS_FEATURE: Kotlin DSL build.gradle.kts is not automatically rewritten for Fabric->NeoForge 1.21.1.")
            return exec.recordIn(PassResult(name, changes, notes = notes, registeredRuleIds = registeredRuleIds))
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
        if (rawModId == null || modVersion == null || mavenGroup == null || modLicense == null) {
            return exec.recordIn(PassResult(name, changes, notes = notes, registeredRuleIds = registeredRuleIds))
        }

        val modId = FabricToNeoForge1211ProjectLayout.normalizeNeoForgeModId(rawModId)
        val archivesName = info.properties["archives_base_name"]?.takeIf { it.isNotBlank() } ?: modId

        // 1. gradle-wrapper.properties -> Gradle 8.14.4 + normalize gradlew CRLF -> LF
        val gradlewScript = root.resolve("gradlew")
        if (gradlewScript.isRegularFile()) {
            val rawScript = gradlewScript.readText(UTF_8)
            if (rawScript.contains('\r')) {
                val lfScript = rawScript.replace("\r\n", "\n").replace("\r", "\n")
                changes.add(Change(gradlewScript, 1, "Normalize gradlew shell script line endings (CRLF -> LF)", "gradlew (CRLF)", "gradlew (LF)", Confidence.HIGH, "f2n.1211.gradle.wrapper"))
                exec.match("f2n.1211.gradle.wrapper", gradlewScript, 1).accept()
                if (write) {
                    gradlewScript.writeText(lfScript, UTF_8)
                    gradlewScript.toFile().setExecutable(true, false)
                }
            }
        }
        val wrapperProps = root.resolve("gradle/wrapper/gradle-wrapper.properties")
        if (wrapperProps.isRegularFile()) {
            val orig = wrapperProps.readText(UTF_8)
            val distRegex = Regex("""(?m)^(distributionUrl\s*=\s*).*$""")
            val updated = if (distRegex.containsMatchIn(orig)) {
                distRegex.replace(orig) { m ->
                    "${m.groupValues[1]}https\\://services.gradle.org/distributions/gradle-$TARGET_GRADLE_VERSION-bin.zip"
                }
            } else {
                orig
            }
            val cleaned = updated.lineSequence()
                .filterNot { it.trimStart().startsWith("distributionSha256Sum=") }
                .joinToString("\n") + "\n"
            if (cleaned != orig) {
                changes.add(Change(wrapperProps, 1, "Upgrade Gradle wrapper to $TARGET_GRADLE_VERSION for ModDevGradle $TARGET_MODDEV_VERSION", "gradle-wrapper.properties (Fabric)", "gradle-$TARGET_GRADLE_VERSION-bin.zip", Confidence.HIGH, "f2n.1211.gradle.wrapper"))
                exec.match("f2n.1211.gradle.wrapper", wrapperProps, 1).accept()
                if (write) wrapperProps.writeText(cleaned, UTF_8)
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
        if (settingsFile.isRegularFile() && settingsFile.readText(UTF_8) != settingsContent) {
            changes.add(Change(settingsFile, 1, "Rewrite settings.gradle for NeoForged ModDevGradle", "settings.gradle (Fabric)", "settings.gradle (NeoForge)", Confidence.HIGH, "f2n.1211.gradle.settings"))
            exec.match("f2n.1211.gradle.settings", settingsFile, 1).accept()
            if (write) settingsFile.writeText(settingsContent, UTF_8)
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
        if (propsFile.isRegularFile() && propsFile.readText(UTF_8) != propsContent) {
            changes.add(Change(propsFile, 1, "Rewrite gradle.properties for NeoForge $TARGET_NEOFORGE_VERSION", "gradle.properties (Fabric)", "gradle.properties (NeoForge)", Confidence.HIGH, "f2n.1211.gradle.properties"))
            exec.match("f2n.1211.gradle.properties", propsFile, 1).accept()
            if (write) propsFile.writeText(propsContent, UTF_8)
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
            if (write) buildFile.writeText(buildContent, UTF_8)
        }

        // 5. Normalize Mixin configs (strip refmap, enforce JAVA_21, map client/server environment arrays)
        for (mx in info.mixinDeclarations) {
            val cfgPath = mx.configPath ?: continue
            val origJson = cfgPath.readText(UTF_8)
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
            if (mx.environment == "client" && mx.commonMixins.isNotEmpty()) {
                val mergedClient = (mx.clientMixins + mx.commonMixins).distinct().map { JsonPrimitive(it) }
                updatedMap["client"] = JsonArray(mergedClient)
                updatedMap.remove("mixins")
                changed = true
            } else if (mx.environment == "server" && mx.commonMixins.isNotEmpty()) {
                val mergedServer = (mx.serverMixins + mx.commonMixins).distinct().map { JsonPrimitive(it) }
                updatedMap["server"] = JsonArray(mergedServer)
                updatedMap.remove("mixins")
                changed = true
            }

            if (changed) {
                val rendered = prettyJson.encodeToString(JsonObject(updatedMap)) + "\n"
                changes.add(Change(cfgPath, 1, "Normalize Mixin config '${mx.configName}' for NeoForge 1.21.1 (no refmap, JAVA_21, dist arrays)", mx.configName, "normalized ${mx.configName}", Confidence.HIGH, "f2n.1211.meta.mixin-config-normalize"))
                exec.match("f2n.1211.meta.mixin-config-normalize", cfgPath, 1).accept()
                if (write) cfgPath.writeText(rendered, UTF_8)
            }
        }

        // 6. Generate META-INF/neoforge.mods.toml from fabric.mod.json
        val meta = info.metadata
        if (meta != null) {
            val tomlPath = info.primaryResourceRoot.resolve("META-INF/neoforge.mods.toml")
            val tomlContent = buildNeoForgeModsToml(meta, modVersion, modLicense, info.mixinDeclarations)
            changes.add(Change(tomlPath, 1, "Generate META-INF/neoforge.mods.toml from fabric.mod.json", "fabric.mod.json", "META-INF/neoforge.mods.toml", Confidence.HIGH, "f2n.1211.meta.neoforge-mods-toml"))
            exec.match("f2n.1211.meta.neoforge-mods-toml", tomlPath, 1).accept()
            if (write) {
                Files.createDirectories(tomlPath.parent)
                tomlPath.writeText(tomlContent, UTF_8)
                info.fabricModJson?.let { Files.deleteIfExists(it) }
            }
        }

        return exec.recordIn(
            PassResult(
                passName = name,
                changes = changes,
                notes = notes,
                registeredRuleIds = registeredRuleIds,
            )
        )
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

    private fun buildNeoForgeModsToml(
        meta: FabricToNeoForge1211ProjectLayout.FabricMetadata,
        resolvedVersion: String,
        resolvedLicense: String,
        mixins: List<FabricToNeoForge1211ProjectLayout.MixinDeclaration>,
    ): String = buildString {
        val hasCodeEntrypoint = meta.mainEntrypoints.isNotEmpty() ||
            meta.clientEntrypoints.isNotEmpty() ||
            meta.serverEntrypoints.isNotEmpty() ||
            !meta.otherEntrypoints["modmenu"].isNullOrEmpty()
        appendLine("modLoader=\"${if (hasCodeEntrypoint) "javafml" else "lowcodefml"}\"")
        appendLine("loaderVersion=\"${if (hasCodeEntrypoint) "[4,)" else "[1,)"}\"")
        appendLine("license=\"${tomlEscape(resolvedLicense)}\"")
        if (!meta.issues.isNullOrBlank()) {
            appendLine("issueTrackerURL=\"${tomlEscape(meta.issues)}\"")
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
        if (!meta.homepage.isNullOrBlank()) {
            appendLine("displayURL=\"${tomlEscape(meta.homepage)}\"")
        }
        appendLine()
        for (mx in mixins) {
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
