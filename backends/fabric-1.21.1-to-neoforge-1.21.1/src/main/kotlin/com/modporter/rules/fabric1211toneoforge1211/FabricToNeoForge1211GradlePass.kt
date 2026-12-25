package com.modporter.rules.fabric1211toneoforge1211

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Migrates Fabric 1.21.1 Gradle/Loom build files and metadata to NeoForge 1.21.1:
 * - gradle-wrapper.properties -> Gradle 8.14.4
 * - build.gradle -> ModDevGradle 2.0.140 / NeoForge 21.1.230 / Java 21
 * - settings.gradle -> NeoForged Maven repository
 * - fabric.mod.json -> META-INF/neoforge.mods.toml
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
        "f2n.1211.gradle.refusal-kotlin-dsl",
    )

    companion object {
        const val TARGET_GRADLE_VERSION = "8.14.4"
        const val TARGET_MODDEV_VERSION = "2.0.140"
        const val TARGET_NEOFORGE_VERSION = "21.1.230"
        const val TARGET_JAVA = 21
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
        val refusals = mutableListOf<RuleRefusal>()
        val notes = mutableListOf<ReportNote>()
        val accepted = mutableListOf<String>()

        if (info.hasBuildGradleKts && info.buildGradleText == null) {
            refusals.add(
                RuleRefusal(
                    "f2n.1211.gradle.refusal-kotlin-dsl",
                    root.resolve("build.gradle.kts"),
                    1,
                    "Kotlin DSL build.gradle.kts is not yet automatically rewritten for Fabric->NeoForge 1.21.1; explicit refusal."
                )
            )
            return PassResult(name, changes, refusals = refusals, notes = notes, registeredRuleIds = registeredRuleIds)
        }

        val modId = info.metadata?.id ?: info.properties["mod_id"] ?: "modid"
        val modVersion = info.metadata?.version ?: info.properties["mod_version"] ?: "1.0.0"
        val mavenGroup = info.properties["maven_group"] ?: "com.example.$modId"
        val archivesName = info.properties["archives_base_name"] ?: modId

        // 1. gradle-wrapper.properties -> Gradle 8.14.4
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
            // Remove old Fabric Gradle SHA-256 so wrapper doesn't fail on mismatch
            val cleaned = updated.lineSequence()
                .filterNot { it.trimStart().startsWith("distributionSha256Sum=") }
                .joinToString("\n") + "\n"
            if (cleaned != orig) {
                changes.add(Change(wrapperProps, 1, "Upgrade Gradle wrapper to $TARGET_GRADLE_VERSION for ModDevGradle $TARGET_MODDEV_VERSION", "gradle-wrapper.properties (Fabric)", "gradle-$TARGET_GRADLE_VERSION-bin.zip", Confidence.HIGH, "f2n.1211.gradle.wrapper"))
                accepted.add("f2n.1211.gradle.wrapper")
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
            accepted.add("f2n.1211.gradle.settings")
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
            accepted.add("f2n.1211.gradle.properties")
            if (write) propsFile.writeText(propsContent, UTF_8)
        }

        // 4. build.gradle -> ModDevGradle 2.0.140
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
            accepted.add("f2n.1211.gradle.build-script")
            if (write) buildFile.writeText(buildContent, UTF_8)
        }

        // 5. Generate META-INF/neoforge.mods.toml from fabric.mod.json
        val meta = info.metadata
        if (meta != null) {
            val tomlPath = info.primaryResourceRoot.resolve("META-INF/neoforge.mods.toml")
            val tomlContent = buildNeoForgeModsToml(meta, info.mixinDeclarations)
            changes.add(Change(tomlPath, 1, "Generate META-INF/neoforge.mods.toml from fabric.mod.json", "fabric.mod.json", "META-INF/neoforge.mods.toml", Confidence.HIGH, "f2n.1211.meta.neoforge-mods-toml"))
            accepted.add("f2n.1211.meta.neoforge-mods-toml")
            if (write) {
                Files.createDirectories(tomlPath.parent)
                tomlPath.writeText(tomlContent, UTF_8)
                // Remove fabric.mod.json only after generating neoforge.mods.toml so target is a pure NeoForge mod
                info.fabricModJson?.let { Files.deleteIfExists(it) }
            }
        }

        return PassResult(
            passName = name,
            changes = changes,
            refusals = refusals,
            notes = notes,
            acceptedMatches = accepted,
            registeredRuleIds = registeredRuleIds,
        )
    }

    private fun tomlEscape(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\r", "").replace("\n", "\\n")

    private fun buildNeoForgeModsToml(
        meta: FabricToNeoForge1211ProjectLayout.FabricMetadata,
        mixins: List<FabricToNeoForge1211ProjectLayout.MixinDeclaration>,
    ): String = buildString {
        appendLine("modLoader=\"javafml\"")
        appendLine("loaderVersion=\"[4,)\"")
        appendLine("license=\"${tomlEscape(meta.license)}\"")
        if (!meta.issues.isNullOrBlank()) {
            appendLine("issueTrackerURL=\"${tomlEscape(meta.issues)}\"")
        }
        appendLine()
        appendLine("[[mods]]")
        appendLine("modId=\"${tomlEscape(meta.id)}\"")
        appendLine("version=\"${tomlEscape(meta.version)}\"")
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
        appendLine("[[dependencies.${meta.id}]]")
        appendLine("modId=\"neoforge\"")
        appendLine("type=\"required\"")
        appendLine("versionRange=\"[21.1,)\"")
        appendLine("ordering=\"NONE\"")
        appendLine("side=\"BOTH\"")
        appendLine()
        appendLine("[[dependencies.${meta.id}]]")
        appendLine("modId=\"minecraft\"")
        appendLine("type=\"required\"")
        appendLine("versionRange=\"[1.21.1,1.22)\"")
        appendLine("ordering=\"NONE\"")
        appendLine("side=\"BOTH\"")
    }
}
