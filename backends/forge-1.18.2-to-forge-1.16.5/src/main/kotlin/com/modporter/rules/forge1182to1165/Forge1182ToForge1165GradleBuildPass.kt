package com.modporter.rules.forge1182to1165

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path

/**
 * Retargets Forge 1.18.2 Gradle builds (Gradle 8.8, ForgeGradle 6, Java 17, official mappings)
 * to Forge 1.16.5 (36.2.42, Gradle 6.8.3, ForgeGradle 4.1.+, Java 8, MCP snapshot 20210309-1.16.5).
 */
internal class Forge1182ToForge1165GradleBuildPass(
    private val sdkContext: Forge1182BackportSdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.18.2 -> 1.16.5 Gradle, FML & Mixin build backport"
    override val order = 10
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(
        RULE_GRADLE,
        RULE_PROPERTIES,
        RULE_WRAPPER,
        RULE_MODS_TOML,
        RULE_MIXIN_CONFIG,
    )

    companion object {
        const val TARGET_MC_VERSION = "1.16.5"
        const val TARGET_FORGE_VERSION = "36.2.42"
        const val TARGET_MCP_SNAPSHOT = "20210309-1.16.5"
        const val TARGET_GRADLE_DIST = "https\\://services.gradle.org/distributions/gradle-6.8.3-bin.zip"
        const val RULE_GRADLE = "forge1182-1165.gradle-build"
        const val RULE_PROPERTIES = "forge1182-1165.gradle-properties"
        const val RULE_WRAPPER = "forge1182-1165.gradle-wrapper"
        const val RULE_MODS_TOML = "forge1182-1165.mods-toml"
        const val RULE_MIXIN_CONFIG = "forge1182-1165.mixin-config"
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        if (sdkContext.sdkPair == null) {
            return PassResult(
                name,
                emptyList(),
                errors = listOf("Forge 1.18.2 -> 1.16.5 requires --sdk-lock with named 1.18.2 and 1.16.5 SDK jars"),
                registeredRuleIds = registeredRuleIds,
            )
        }
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()

        if (Files.isRegularFile(project.resolve("build.gradle.kts"))) {
            return PassResult(
                name,
                emptyList(),
                errors = listOf("Kotlin DSL build.gradle.kts is not supported on ForgeGradle 4.1 / Forge 1.16.5"),
                registeredRuleIds = registeredRuleIds,
            )
        }

        val forgeRoot = Forge1182BackportJavaLayout.forgeModuleRoot(project)
        val buildFile = forgeRoot.resolve("build.gradle")
        if (Files.isRegularFile(buildFile)) {
            val before = Files.readString(buildFile, UTF_8)
            val after = rewriteBuildGradle(before)
            if (after != before) {
                changes += Change(
                    project.relativize(buildFile),
                    1,
                    "Backport ForgeGradle build to Forge 1.16.5-$TARGET_FORGE_VERSION / MCP $TARGET_MCP_SNAPSHOT / Java 8",
                    "1.18.2",
                    "1.16.5-$TARGET_FORGE_VERSION",
                    Confidence.HIGH,
                    RULE_GRADLE,
                )
                if (apply) Files.writeString(buildFile, after, UTF_8)
            }
        }

        val settingsFile = project.resolve("settings.gradle")
        if (Files.isRegularFile(settingsFile)) {
            val before = Files.readString(settingsFile, UTF_8)
            val after = rewriteSettingsGradle(before)
            if (after != before) {
                changes += Change(
                    project.relativize(settingsFile),
                    1,
                    "Update settings.gradle for Gradle 6.8.3 / ForgeGradle 4.1",
                    "ForgeGradle 6",
                    "ForgeGradle 4.1",
                    Confidence.HIGH,
                    RULE_GRADLE,
                )
                if (apply) Files.writeString(settingsFile, after, UTF_8)
            }
        }

        for (dir in listOf(project, forgeRoot).distinct()) {
            for (propsName in listOf("gradle.properties", "build.properties")) {
                val propsFile = dir.resolve(propsName)
                if (Files.isRegularFile(propsFile)) {
                    val before = Files.readString(propsFile, UTF_8)
                    val after = rewriteProperties(before)
                    if (after != before) {
                        changes += Change(
                            project.relativize(propsFile),
                            1,
                            "Update $propsName Minecraft/Forge/mapping properties to 1.16.5",
                            "1.18.2",
                            "1.16.5",
                            Confidence.HIGH,
                            RULE_PROPERTIES,
                        )
                        if (apply) Files.writeString(propsFile, after, UTF_8)
                    }
                }
            }
            val wrapperFile = dir.resolve("gradle/wrapper/gradle-wrapper.properties")
            if (Files.isRegularFile(wrapperFile)) {
                val before = Files.readString(wrapperFile, UTF_8)
                val after = rewriteWrapperProperties(before)
                if (after != before) {
                    changes += Change(
                        project.relativize(wrapperFile),
                        1,
                        "Backport Gradle wrapper to 6.8.3 for Java 8 + ForgeGradle 4.1",
                        "gradle-8.8",
                        "gradle-6.8.3-bin.zip",
                        Confidence.HIGH,
                        RULE_WRAPPER,
                    )
                    if (apply) Files.writeString(wrapperFile, after, UTF_8)
                }
            }
        }

        for (root in Forge1182BackportJavaLayout.resourceRoots(project)) {
            val modsToml = root.resolve("META-INF/mods.toml")
            if (Files.isRegularFile(modsToml)) {
                val before = Files.readString(modsToml, UTF_8)
                val after = rewriteModsToml(before)
                if (after != before) {
                    changes += Change(
                        project.relativize(modsToml),
                        1,
                        "Update META-INF/mods.toml loader/minecraft/forge version ranges for 1.16.5",
                        "1.18.2",
                        "1.16.5",
                        Confidence.HIGH,
                        RULE_MODS_TOML,
                    )
                    if (apply) Files.writeString(modsToml, after, UTF_8)
                }
            }
            Files.walk(root).use { stream ->
                stream.filter {
                    Files.isRegularFile(it) && (
                        it.fileName.toString().endsWith(".mixins.json") ||
                            (it.fileName.toString().startsWith("mixins.") && it.fileName.toString().endsWith(".json"))
                        )
                }.sorted().forEach { mixinFile ->
                    val before = Files.readString(mixinFile, UTF_8)
                    val after = rewriteMixinConfig(before)
                    if (after != before) {
                        changes += Change(
                            project.relativize(mixinFile),
                            1,
                            "Update Mixin configuration compatibilityLevel to JAVA_8",
                            "JAVA_17",
                            "JAVA_8",
                            Confidence.HIGH,
                            RULE_MIXIN_CONFIG,
                        )
                        if (apply) Files.writeString(mixinFile, after, UTF_8)
                    }
                }
            }
        }

        return PassResult(name, changes, errors, registeredRuleIds = registeredRuleIds)
    }

    internal fun rewriteBuildGradle(source: String): String {
        var text = source
        val nl = if ("\r\n" in source) "\r\n" else "\n"

        // Replace plugins DSL ForgeGradle 6 block with buildscript + apply plugin for ForgeGradle 4.1.+
        val fgPluginRegex = Regex("""(?s)plugins\s*\{\s*id\s+['"]net\.minecraftforge\.gradle['"]\s+version\s+['"][^'"]+['"]\s*}""")
        if (fgPluginRegex.containsMatchIn(text)) {
            val replacement = listOf(
                "buildscript {",
                "    repositories {",
                "        maven { url = 'https://maven.minecraftforge.net' }",
                "        mavenCentral()",
                "    }",
                "    dependencies {",
                "        classpath group: 'net.minecraftforge.gradle', name: 'ForgeGradle', version: '4.1.+', changing: true",
                "    }",
                "}",
                "apply plugin: 'net.minecraftforge.gradle'",
            ).joinToString(nl)
            text = fgPluginRegex.replace(text, replacement)
        } else {
            text = text.replace(
                Regex("""(name\s*:\s*['"]ForgeGradle['"],\s*version\s*:\s*['"])[^'"]+(['"])"""),
            ) { "${it.groupValues[1]}4.1.+${it.groupValues[2]}" }
            text = text.replace(
                Regex("""(['"]net\.minecraftforge\.gradle:ForgeGradle:)[^'"]+(['"])"""),
            ) { "${it.groupValues[1]}4.1.+${it.groupValues[2]}" }
            text = text.replace(
                Regex("""(id\s+['"]net\.minecraftforge\.gradle['"]\s+version\s+['"])[^'"]+(['"])"""),
            ) { "${it.groupValues[1]}4.1.+${it.groupValues[2]}" }
        }

        // Java 17 -> Java 8 toolchain / compatibility
        text = text.replace(Regex("""JavaLanguageVersion\.of\(\s*1[1-9]\s*\)"""), "JavaLanguageVersion.of(8)")
        text = text.replace(Regex("""JavaVersion\.VERSION_1[1-9]"""), "JavaVersion.VERSION_1_8")
        text = text.replace(Regex("""(sourceCompatibility\s*=\s*)['"]?1[1-9]['"]?"""), "\$1'1.8'")
        text = text.replace(Regex("""(targetCompatibility\s*=\s*)['"]?1[1-9]['"]?"""), "\$1'1.8'")
        if ("sourceCompatibility" !in text && "targetCompatibility" !in text) {
            text = text.trimEnd() + nl + nl + "sourceCompatibility = targetCompatibility = compileJava.sourceCompatibility = compileJava.targetCompatibility = '1.8'" + nl
        }

        // Mappings official 1.18.2 -> snapshot 20210309-1.16.5
        text = text.replace(
            Regex("""mappings\s+channel\s*:\s*['"][^'"]+['"]\s*,\s*version\s*:\s*['"][^'"]+['"]"""),
            "mappings channel: 'snapshot', version: '$TARGET_MCP_SNAPSHOT'",
        )

        // Forge coordinate 1.18.2-* -> 1.16.5-36.2.42
        text = text.replace(
            Regex("""net\.minecraftforge:forge:1\.18(?:\.\d+)?-[0-9.]+"""),
            "net.minecraftforge:forge:$TARGET_MC_VERSION-$TARGET_FORGE_VERSION",
        )

        // Remove FG6-only copyIdeResources property if present
        text = text.replace(Regex("""(?m)^[ \t]*copyIdeResources\s*=\s*(?:true|false)[ \t]*\r?\n"""), "")
        return text
    }

    internal fun rewriteSettingsGradle(source: String): String {
        return source.replace(Regex("""id\s+['"]org\.gradle\.toolchains\.foojay-resolver-convention['"][^\r\n]*\r?\n?"""), "")
    }

    internal fun rewriteProperties(source: String): String {
        var text = source
        text = text.replace(Regex("""(?m)^(minecraft_version\s*=\s*).*$""")) { "${it.groupValues[1]}$TARGET_MC_VERSION" }
        text = text.replace(Regex("""(?m)^(mc_version\s*=\s*).*$""")) { "${it.groupValues[1]}$TARGET_MC_VERSION" }
        text = text.replace(Regex("""(?m)^(forge_version\s*=\s*).*$""")) { "${it.groupValues[1]}$TARGET_FORGE_VERSION" }
        text = text.replace(Regex("""(?m)^(mapping_channel\s*=\s*).*$""")) { "${it.groupValues[1]}snapshot" }
        text = text.replace(Regex("""(?m)^(mapping_version\s*=\s*).*$""")) { "${it.groupValues[1]}$TARGET_MCP_SNAPSHOT" }
        text = text.replace(Regex("""(?m)^(minecraft_version_range\s*=\s*).*$""")) { "${it.groupValues[1]}[1.16.5,1.17)" }
        text = text.replace(Regex("""(?m)^(forge_version_range\s*=\s*).*$""")) { "${it.groupValues[1]}[36,)" }
        text = text.replace(Regex("""(?m)^(loader_version_range\s*=\s*).*$""")) { "${it.groupValues[1]}[36,)" }
        text = text.replace(Regex("""(?m)^(java_version\s*=\s*).*$""")) { "${it.groupValues[1]}8" }
        return text
    }

    internal fun rewriteWrapperProperties(source: String): String {
        var text = source.replace(
            Regex("""(?m)^distributionUrl=.*$"""),
            "distributionUrl=$TARGET_GRADLE_DIST",
        )
        // Drop the 8.8 SHA-256 checksum line so Gradle wrapper does not mismatch 6.8.3
        text = text.replace(Regex("""(?m)^distributionSha256Sum=.*\r?\n?"""), "")
        return text
    }

    internal fun rewriteModsToml(source: String): String {
        var text = source
        text = text.replace(
            Regex("""(?m)^(\s*loaderVersion\s*=\s*["'])\[40,[^"']*\)(["'])"""),
        ) { "${it.groupValues[1]}[36,)${it.groupValues[2]}" }
        text = text.replace(
            Regex("""(?m)^(\s*loaderVersion\s*=\s*["'])\[\d+,[^"']*\)(["'])"""),
        ) { "${it.groupValues[1]}[36,)${it.groupValues[2]}" }
        // Update dependency blocks carefully by modId
        val lines = text.lines().toMutableList()
        var currentDepModId: String? = null
        val modIdRe = Regex("""^\s*modId\s*=\s*["']([^"']+)["']""")
        val rangeRe = Regex("""^(\s*versionRange\s*=\s*["'])[^"']+(["'])""")
        for (i in lines.indices) {
            val line = lines[i]
            val trimmed = line.trim()
            if (trimmed.startsWith("[[dependencies.")) {
                currentDepModId = null
                continue
            }
            if (trimmed.startsWith("[[")) {
                currentDepModId = null
                continue
            }
            modIdRe.find(line)?.let {
                currentDepModId = it.groupValues[1]
            }
            if (rangeRe.containsMatchIn(line)) {
                when (currentDepModId) {
                    "forge" -> lines[i] = rangeRe.replace(line) { "${it.groupValues[1]}[36,)${it.groupValues[2]}" }
                    "minecraft" -> lines[i] = rangeRe.replace(line) { "${it.groupValues[1]}[1.16.5,1.17)${it.groupValues[2]}" }
                }
            }
        }
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        text = lines.joinToString(nl)
        if (source.endsWith("\n") && !text.endsWith("\n")) text += nl
        return text
    }

    internal fun rewriteMixinConfig(source: String): String {
        return source.replace(
            Regex("""("compatibilityLevel"\s*:\s*")JAVA_1[1-9](")"""),
        ) { "${it.groupValues[1]}JAVA_8${it.groupValues[2]}" }
    }
}
