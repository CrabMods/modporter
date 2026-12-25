package com.modporter.rules.neoforge1211tofabric1211

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Converts a NeoForge 1.21.1 ModDevGradle build (`net.neoforged.moddev`, Gradle 8.x, Java 21)
 * to a Fabric 1.21.1 Loom remap build (`net.fabricmc.fabric-loom-remap:1.18.2`, Gradle 9.7.0,
 * Yarn 1.21.1+build.3, Fabric Loader 0.18.4, Fabric API 0.116.7+1.21.1, Java 21).
 */
internal class NeoForgeToFabricGradleBuildPass(
    private val sdk: NeoForgeToFabricSdkContext,
) : Pass {
    override val name = "NeoForge 1.21.1 -> Fabric 1.21.1 Gradle Build"
    override val order = 10
    override val migratesBuildRoot = true

    override val registeredRuleIds = setOf(
        "neo2fabric.gradle.wrapper",
        "neo2fabric.gradle.settings",
        "neo2fabric.gradle.properties",
        "neo2fabric.gradle.build-script",
        "neo2fabric.gradle.unsupported-build",
    )

    companion object {
        const val TARGET_GRADLE_VERSION = "9.7.0"
        const val TARGET_GRADLE_SHA256 = "84fbba45c7f4c64abc77460e1c00f541e9f960e3c7ed2538f1ede19eacd873ae"
        const val TARGET_LOOM_PLUGIN = "net.fabricmc.fabric-loom-remap"
        const val TARGET_LOOM_VERSION = "1.18.2"
        const val DEFAULT_YARN = "1.21.1+build.3"
        const val DEFAULT_LOADER = "0.18.4"
        const val DEFAULT_FABRIC_API = "0.116.7+1.21.1"
    }

    override fun isApplicable(projectDir: Path): Boolean =
        NeoForgeToFabricProjectLayout.isNeoForgeProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "neoforge@1.21.1" &&
            context.target.platform == "fabric@1.21.1" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = NeoForgeToFabricProjectLayout.inspect(root)
        sdk.markMigratedProject(root)
        sdk.cacheSourceMetadata(root, info.properties, info.parsedToml)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val notes = mutableListOf<ReportNote>()
        val accepted = mutableListOf<String>()

        if (info.isKotlinDsl) {
            notes.add(ReportNote("Build", "Detected build.gradle.kts; emitting Fabric Loom Groovy build.gradle alongside manual review note for custom Kotlin DSL tasks."))
        }
        val buildText = info.buildGradleText.orEmpty()
        if (buildText.contains("net.neoforged.gradle.userdev") && !buildText.contains("net.neoforged.moddev")) {
            notes.add(ReportNote("Build", "Converted NeoGradle userdev project layout to Fabric Loom remap $TARGET_LOOM_VERSION."))
        }
        if (info.coremodsJson != null) {
            refusals.add(
                RuleRefusal(
                    "neo2fabric.gradle.unsupported-build",
                    info.coremodsJson,
                    1,
                    "NeoForge coremods (META-INF/coremods.json) have no lossless Fabric equivalent; migrate to Mixin explicitly."
                )
            )
            return PassResult(
            passName = name,
            changes = changes,
            notes = notes,
            refusals = refusals,
            acceptedMatches = accepted,
            registeredRuleIds = registeredRuleIds,
        )
        }

        val modId = info.primaryModId ?: root.fileName.toString().lowercase().replace(Regex("[^a-z0-9_]"), "_")
        val modVersion = info.parsedToml?.mods?.firstOrNull()?.version
            ?: info.properties["mod_version"]
            ?: info.properties["version"]
            ?: "1.0.0"
        val usesJavaxAnnotations = info.allJavaFiles.any { jf ->
            runCatching { jf.readText().contains("javax.annotation.") }.getOrDefault(false)
        }
        val usesLombok = info.allJavaFiles.any { jf ->
            runCatching { jf.readText().contains("import lombok.") }.getOrDefault(false)
        }
        val extraCompileDeps = buildString {
            if (usesJavaxAnnotations) append("\n    compileOnly \"com.google.code.findbugs:jsr305:3.0.2\"")
            if (usesLombok) {
                append("\n    compileOnly \"org.projectlombok:lombok:1.18.42\"")
                append("\n    annotationProcessor \"org.projectlombok:lombok:1.18.42\"")
            }
        }
        val modGroup = info.properties["mod_group_id"]
            ?: info.properties["maven_group"]
            ?: info.properties["group"]
            ?: "com.example.$modId"
        val archivesName = info.properties["archives_base_name"] ?: modId
        val targetYarn = sdk.targetYarnVersion ?: DEFAULT_YARN
        val targetLoader = sdk.targetModsById["fabricloader"]?.version ?: DEFAULT_LOADER
        val targetFabricApi = sdk.targetModsById["fabric-api"]?.version ?: DEFAULT_FABRIC_API

        // 1. gradle-wrapper.properties
        val wrapperProps = root.resolve("gradle/wrapper/gradle-wrapper.properties")
        if (wrapperProps.isRegularFile()) {
            val orig = wrapperProps.readText()
            var updated = orig
            val distRx = Regex("""(?m)^(distributionUrl\s*=\s*).*$""")
            updated = if (distRx.containsMatchIn(updated)) {
                distRx.replace(updated) { m ->
                    "${m.groupValues[1]}https\\://services.gradle.org/distributions/gradle-$TARGET_GRADLE_VERSION-bin.zip"
                }
            } else {
                updated.trimEnd() + "\ndistributionUrl=https\\://services.gradle.org/distributions/gradle-$TARGET_GRADLE_VERSION-bin.zip\n"
            }
            val shaRx = Regex("""(?m)^(distributionSha256Sum\s*=\s*).*$""")
            updated = if (shaRx.containsMatchIn(updated)) {
                shaRx.replace(updated) { m -> "${m.groupValues[1]}$TARGET_GRADLE_SHA256" }
            } else {
                updated.trimEnd() + "\ndistributionSha256Sum=$TARGET_GRADLE_SHA256\n"
            }
            if (updated != orig) {
                changes.add(
                    Change(
                        wrapperProps,
                        1,
                        "Upgrade Gradle wrapper to $TARGET_GRADLE_VERSION with pinned SHA-256",
                        "gradle-wrapper.properties (NeoForge 1.21.1)",
                        "gradle-$TARGET_GRADLE_VERSION-bin.zip ($TARGET_GRADLE_SHA256)",
                        Confidence.HIGH,
                        "neo2fabric.gradle.wrapper",
                    )
                )
                accepted.add("neo2fabric.gradle.wrapper")
                if (write) wrapperProps.writeText(updated)
            }
        }

        // 2. settings.gradle
        val settingsFile = root.resolve("settings.gradle")
        val newSettings = """pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
        maven {
            name = 'Fabric'
            url = 'https://maven.fabricmc.net/'
            content {
                includeGroupByRegex 'net\\.fabricmc.*'
                includeGroup 'fabric-loom'
                includeGroup 'io.github.llamalad7'
                includeGroup 'org.spongepowered'
                includeGroup 'org.cadixdev'
                includeGroup 'net.minecrell'
            }
        }
    }
}
rootProject.name = '$archivesName'
"""
        changes.add(
            Change(
                settingsFile,
                1,
                "Configure Fabric pluginManagement repository in settings.gradle",
                "settings.gradle (NeoForge)",
                "settings.gradle (Fabric Loom)",
                Confidence.HIGH,
                "neo2fabric.gradle.settings",
            )
        )
        accepted.add("neo2fabric.gradle.settings")
        if (write) {
            settingsFile.writeText(newSettings)
            java.nio.file.Files.deleteIfExists(root.resolve("settings.gradle.kts"))
        }

        // 3. gradle.properties
        val propsFile = root.resolve("gradle.properties")
        val newProps = buildString {
            appendLine("org.gradle.jvmargs=-Xmx2G")
            appendLine("minecraft_version=1.21.1")
            appendLine("yarn_mappings=$targetYarn")
            appendLine("loader_version=$targetLoader")
            appendLine("fabric_version=$targetFabricApi")
            appendLine("maven_group=$modGroup")
            appendLine("archives_base_name=$archivesName")
            appendLine("mod_version=$modVersion")
        }
        changes.add(
            Change(
                propsFile,
                1,
                "Write Fabric 1.21.1 properties (Yarn, Loader, Fabric API) from pinned SDK lock",
                "gradle.properties (NeoForge)",
                "gradle.properties (Fabric 1.21.1)",
                Confidence.HIGH,
                "neo2fabric.gradle.properties",
            )
        )
        accepted.add("neo2fabric.gradle.properties")
        if (write) propsFile.writeText(newProps)

        // 4. build.gradle
        val hasMixins = info.mixinConfigs.isNotEmpty()
        val hasAw = info.accessTransformers.isNotEmpty()
        val hasGameTests = info.allJavaFiles.any { jf ->
            runCatching { jf.readText().contains("@GameTestHolder") }.getOrDefault(false)
        }
        val loomBlock = buildString {
            if (hasAw || hasMixins || hasGameTests) {
                appendLine()
                appendLine("loom {")
                if (hasAw) {
                    appendLine("    accessWidenerPath = file(\"src/main/resources/$modId.accesswidener\")")
                }
                if (hasMixins) {
                    appendLine("    mixin {")
                    appendLine("        useLegacyMixinAp.set(true)")
                    appendLine("        defaultRefmapName.set(\"$modId-refmap.json\")")
                    appendLine("    }")
                }
                if (hasGameTests) {
                    appendLine("    runs {")
                    appendLine("        gametest {")
                    appendLine("            server()")
                    appendLine("            name \"Game Test\"")
                    appendLine("            vmArg \"-Dfabric-api.gametest\"")
                    appendLine("            vmArg \"-Dfabric-api.gametest.report-file=\${project.layout.buildDirectory.file('gametest-report.xml').get().asFile.absolutePath}\"")
                    appendLine("            runDir \"build/gametest-run\"")
                    appendLine("        }")
                    appendLine("    }")
                }
                appendLine("}")
            }
        }
        val extraGenRes = if (root.resolve("src/generated/resources").toFile().isDirectory) {
            "\nsourceSets.main.resources.srcDirs += 'src/generated/resources'\n" +
                "processResources {\n    exclude '.cache/**'\n    duplicatesStrategy = DuplicatesStrategy.EXCLUDE\n}\n"
        } else ""

        val newBuild = """plugins {
    id '$TARGET_LOOM_PLUGIN' version '$TARGET_LOOM_VERSION'
}

repositories {
    mavenCentral()
    maven { name = 'Mojang'; url = 'https://libraries.minecraft.net/' }
    withType(org.gradle.api.artifacts.repositories.MavenArtifactRepository).configureEach { repo ->
        if (repo.url?.host == 'maven.fabricmc.net') {
            repo.content {
                includeGroupByRegex 'net\\.fabricmc.*'
                includeGroup 'fabric-loom'
                includeGroup 'io.github.llamalad7'
                includeGroup 'org.spongepowered'
                includeGroup 'org.cadixdev'
                includeGroup 'net.minecrell'
            }
        }
    }
}

java.sourceCompatibility = JavaVersion.VERSION_21
java.targetCompatibility = JavaVersion.VERSION_21
group = project.maven_group
base { archivesName = project.archives_base_name }
version = project.mod_version$extraGenRes$loomBlock
dependencies {
    minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
    mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
    modImplementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
    modImplementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"$extraCompileDeps
}

tasks.withType(JavaCompile).configureEach {
    it.options.encoding = "UTF-8"
    it.options.release = 21
}
"""
        val outBuild = root.resolve("build.gradle")
        changes.add(
            Change(
                outBuild,
                1,
                "Convert NeoForge build script to Fabric Loom remap $TARGET_LOOM_VERSION (Java 21)",
                info.buildGradle?.fileName?.toString() ?: "build.gradle",
                "build.gradle ($TARGET_LOOM_PLUGIN:$TARGET_LOOM_VERSION)",
                Confidence.HIGH,
                "neo2fabric.gradle.build-script",
            )
        )
        accepted.add("neo2fabric.gradle.build-script")
        if (write) {
            outBuild.writeText(newBuild)
            java.nio.file.Files.deleteIfExists(root.resolve("build.gradle.kts"))
        }

        return PassResult(
            passName = name,
            changes = changes,
            notes = notes,
            refusals = refusals,
            acceptedMatches = accepted,
            registeredRuleIds = registeredRuleIds,
        )
    }
}
