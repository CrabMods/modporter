package com.modporter.rules.forge1122to189

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.platforms.SourceMask
import com.modporter.rules.forge1122to189.Forge1122BackportNameResolution.RefusalCategory
import java.io.StringReader
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import kotlin.streams.toList

/**
 * Retargets Forge 1.12.2 Groovy builds (ForgeGradle 3.x or 2.3) to ForgeGradle 2.1
 * (`2.1-20211118.174922-42`) + Forge `1.8.9-11.15.1.2318-1.8.9` + `stable_22` mappings.
 * Guarantees `jar.finalizedBy('reobfJar')`, UTF-8 `JavaCompile`, Java 1.8 compatibility,
 * and Gradle 2.14 wrapper pinning.
 */
internal class Forge1122ToForge189GradleBuildPass(
    private val sdkContext: Forge1122BackportSdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.12.2 -> 1.8.9 Gradle build migration"
    override val order = 10
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(
        RULE_GRADLE_SDK,
        RULE_GRADLE_PROPERTIES,
        RULE_GRADLE_WRAPPER,
        RULE_GRADLE_KTS_REFUSAL,
    )

    companion object {
        const val RULE_GRADLE_SDK = "forge1122-189.gradle.forgegradle21"
        const val RULE_GRADLE_PROPERTIES = "forge1122-189.gradle.properties"
        const val RULE_GRADLE_WRAPPER = "forge1122-189.gradle.wrapper"
        const val RULE_GRADLE_KTS_REFUSAL = "forge1122-189.gradle.kts-unsupported"

        const val TARGET_FORGE_VERSION = "1.8.9-11.15.1.2318-1.8.9"
        const val TARGET_FORGE_BUILD = "11.15.1.2318-1.8.9"
        const val TARGET_FORGE_GRADLE = "2.1-20211118.174922-42"
        const val TARGET_MAPPINGS = "stable_22"
        const val FORGE_MAVEN = "https://maven.minecraftforge.net"
        const val GRADLE_214_URL = "https\\://services.gradle.org/distributions/gradle-2.14-bin.zip"
        const val GRADLE_214_SHA256 = "993b4f33b652c689e9721917d8e021cab6bbd3eae81b39ab2fd46fdb19a928d5"
    }

    override fun analyze(projectDir: Path) = run(projectDir, apply = false)
    override fun apply(projectDir: Path) = run(projectDir, apply = true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val ktsFile = project.resolve("build.gradle.kts")
        if (Files.isRegularFile(ktsFile)) {
            refusals += Forge1122BackportNameResolution.refusal(
                RULE_GRADLE_KTS_REFUSAL,
                Path.of("build.gradle.kts"),
                1,
                RefusalCategory.UNSUPPORTED_LOADER_API,
                "Kotlin DSL build.gradle.kts is not supported by ForgeGradle 2.1 on Gradle 2.14",
            )
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }

        val buildRel = Path.of("build.gradle")
        val buildFile = project.resolve(buildRel)
        if (Files.isRegularFile(buildFile)) {
            val before = Forge1122BackportJavaLayout.readUtf8(buildFile)
            val after = rewriteBuildGradle(before)
            if (after != before) {
                changes += Change(
                    buildRel, 1,
                    "Retarget Forge 1.12.2 build.gradle to ForgeGradle $TARGET_FORGE_GRADLE / Forge $TARGET_FORGE_VERSION ($TARGET_MAPPINGS)",
                    "Forge 1.12.2",
                    "ForgeGradle:$TARGET_FORGE_GRADLE / $TARGET_FORGE_VERSION",
                    Confidence.HIGH,
                    RULE_GRADLE_SDK,
                )
                if (apply) Files.writeString(buildFile, after, UTF_8)
            }
        }

        val propFiles = Files.list(project).use { stream ->
            stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".properties") }
                .sorted()
                .toList()
        }
        for (propFile in propFiles) {
            val before = Forge1122BackportJavaLayout.readUtf8(propFile)
            val after = rewriteProperties(before)
            if (after != before) {
                changes += Change(
                    project.relativize(propFile), 1,
                    "Update Minecraft/Forge/mapping properties to 1.8.9",
                    "1.12.2", "1.8.9", Confidence.HIGH, RULE_GRADLE_PROPERTIES,
                )
                if (apply) Files.writeString(propFile, after, UTF_8)
            }
        }

        val wrapperProps = project.resolve("gradle/wrapper/gradle-wrapper.properties")
        if (Files.isRegularFile(wrapperProps)) {
            val before = Forge1122BackportJavaLayout.readUtf8(wrapperProps)
            val after = rewriteWrapperProperties(before)
            if (after != before) {
                changes += Change(
                    Path.of("gradle/wrapper/gradle-wrapper.properties"), 1,
                    "Pin Gradle wrapper to 2.14 for ForgeGradle 2.1",
                    "gradle-wrapper.properties", "gradle-2.14-bin.zip", Confidence.HIGH, RULE_GRADLE_WRAPPER,
                )
                if (apply) Files.writeString(wrapperProps, after, UTF_8)
            }
        }

        return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
    }

    internal fun rewriteBuildGradle(source: String): String {
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        var text = source

        // 1. Update ForgeGradle classpath (supports both FG3 and FG2.3 formats)
        text = text.replace(
            Regex("""classpath\s+(['"])net\.minecraftforge\.gradle:ForgeGradle:[^'"]+\1"""),
            "classpath 'net.minecraftforge.gradle:ForgeGradle:$TARGET_FORGE_GRADLE'",
        )
        text = text.replace(
            Regex("""classpath\s+group\s*:\s*['"]net\.minecraftforge\.gradle['"]\s*,\s*name\s*:\s*['"]ForgeGradle['"]\s*,\s*version\s*:\s*['"][^'"]+['"](?:\s*,\s*changing\s*:\s*(?:true|false))?"""),
            "classpath 'net.minecraftforge.gradle:ForgeGradle:$TARGET_FORGE_GRADLE'",
        )
        // Update legacy Forge maven URL
        text = text.replace(
            Regex("""url\s*=?\s*(['"])https?://(?:files|maven)\.minecraftforge\.net(?:/maven)?/?\1"""),
            "url = '$FORGE_MAVEN'",
        )
        // Gradle 2.14 does not understand `maven { url = '...' }` in some older groovy forms?
        // Actually Gradle 2.14 supports both `url = '...'` and `url '...'`; normalize safely.

        // 2. Replace FG3 plugin `apply plugin: 'net.minecraftforge.gradle'` with FG 2.1 plugin
        text = text.replace(
            Regex("""apply\s+plugin\s*:\s*(['"])net\.minecraftforge\.gradle\1"""),
            "apply plugin: 'net.minecraftforge.gradle.forge'",
        )
        // Remove Gradle 5+ `plugins { id 'net.minecraftforge.gradle' ... }` if present and inject apply plugin
        val pluginsBlockRe = Regex("""(?m)^[ \t]*plugins\s*\{[^}]*net\.minecraftforge\.gradle[^}]*\}[ \t]*\r?\n?""")
        if (pluginsBlockRe.containsMatchIn(text)) {
            text = pluginsBlockRe.replace(text, "apply plugin: 'net.minecraftforge.gradle.forge'$nl")
        }

        // 3. Rewrite `minecraft { ... }` block cleanly for FG 2.1
        text = rewriteMinecraftBlock(text, nl)

        // 4. Strip FG3 `minecraft 'net.minecraftforge:forge:...'` dependency lines and adapt Gradle 4+/FG3 dependency configs
        text = text.replace(
            Regex("""(?m)^[ \t]*minecraft\s*\(?[ \t]*['"]net\.minecraftforge:forge:[^'"]+['"][ \t]*\)?[ \t]*\r?\n?"""),
            "",
        )
        text = text.replace(Regex("""\bfg\.deobf\s*\(([^)]+)\)"""), "$1")
        text = text.replace(Regex("""(?m)^([ \t]*)implementation\b"""), "$1compile")
        text = text.replace(Regex("""(?m)^([ \t]*)runtimeOnly\b"""), "$1runtime")
        text = text.replace(Regex("""(?m)^([ \t]*)testImplementation\b"""), "$1testCompile")
        text = text.replace(Regex("""(?m)^([ \t]*)api\s+(['"])"""), "$1compile $2")

        // 5. Remove FG3-only `tasks.withType(JavaCompile)` incompatible APIs or `java.toolchain`
        text = text.replace(
            Regex("""(?m)^[ \t]*java\.toolchain\.languageVersion\s*=[^\r\n]*\r?\n?"""),
            "",
        )
        // Strip Gradle 5+ `archiveClassifier` / `archiveBaseName` to Gradle 2.14 `classifier` / `baseName`
        text = text.replace(Regex("""\barchiveClassifier\.set\s*\(([^)]+)\)"""), "classifier = $1")
        text = text.replace(Regex("""\barchiveBaseName\.set\s*\(([^)]+)\)"""), "baseName = $1")
        text = text.replace(Regex("""\barchiveClassifier\s*="""), "classifier =")
        text = text.replace(Regex("""\barchiveBaseName\s*="""), "baseName =")

        // Replace literal 1.12.2 / 14.23.* references in version/archives strings
        text = text.replace("1.12.2", "1.8.9")
        text = text.replace(Regex("""14\.23\.\d+\.\d+"""), TARGET_FORGE_BUILD)

        // 6. Ensure Java 1.8 compatibility
        text = text.replace(
            Regex("""((?:sourceCompatibility|targetCompatibility)(?:\s*=\s*(?:sourceCompatibility|targetCompatibility))*\s*=\s*)(?:['"]?1\.[67]['"]?|JavaVersion\.VERSION_1_[67])"""),
            "$1'1.8'",
        )
        if ("sourceCompatibility" !in SourceMask.mask(text)) {
            text = text.replace(
                "apply plugin: 'net.minecraftforge.gradle.forge'",
                "apply plugin: 'net.minecraftforge.gradle.forge'${nl}sourceCompatibility = targetCompatibility = '1.8'",
            )
        }

        // 7. Always ensure UTF-8 JavaCompile encoding
        if ("options.encoding" !in SourceMask.mask(text)) {
            text = text.trimEnd() + "${nl}${nl}tasks.withType(JavaCompile) { options.encoding = 'UTF-8' }${nl}"
        }

        // 8. Always ensure `jar.finalizedBy('reobfJar')`
        if (!Regex("""finalizedBy\s*\(\s*['"]reobfJar['"]\s*\)""").containsMatchIn(SourceMask.mask(text, literals = false))) {
            text = text.trimEnd() + "${nl}jar.finalizedBy('reobfJar')${nl}"
        }

        return text
    }

    private fun rewriteMinecraftBlock(source: String, nl: String): String {
        val masked = SourceMask.mask(source)
        val mcMatch = Regex("""(?m)^[ \t]*minecraft[ \t]*\{""").find(masked)
            ?: return source
        var depth = 1
        var idx = mcMatch.range.last + 1
        while (idx < masked.length && depth > 0) {
            when (masked[idx]) {
                '{' -> depth++
                '}' -> depth--
            }
            idx++
        }
        if (depth != 0) return source
        val body = source.substring(mcMatch.range.last + 1, idx - 1)

        // Preserve any `replace` / `replaceIn` / `accessTransformer` lines cleanly
        val preserved = mutableListOf<String>()
        for (rawLine in body.lines()) {
            val trimmed = rawLine.trim()
            if (trimmed.startsWith("replace ") || trimmed.startsWith("replace(") ||
                trimmed.startsWith("replaceIn ") || trimmed.startsWith("replaceIn(") ||
                trimmed.startsWith("makeObfSourceJar")
            ) {
                preserved += "    $trimmed"
            }
        }
        val lines = mutableListOf(
            "minecraft {",
            "    version = '$TARGET_FORGE_VERSION'",
            "    mappings = '$TARGET_MAPPINGS'",
            "    runDir = 'run'",
        )
        lines.addAll(preserved)
        lines.add("}")
        val replacement = lines.joinToString(nl)
        return source.substring(0, mcMatch.range.first) + replacement + source.substring(idx)
    }

    internal fun rewriteProperties(source: String): String {
        var text = source
        text = Regex("""(?m)^([ \t]*(?:minecraft_version|minecraftVersion|mc_version|mcVersion)[ \t]*[=:][ \t]*)1\.12(?:\.2)?([ \t]*)$""")
            .replace(text) { m -> "${m.groupValues[1]}1.8.9${m.groupValues[2]}" }
        text = Regex("""(?m)^([ \t]*(?:forge_version|forgeVersion)[ \t]*[=:][ \t]*)(?:1\.12\.2-)?14\.23\.\d+\.\d+([ \t]*)$""")
            .replace(text) { m -> "${m.groupValues[1]}$TARGET_FORGE_BUILD${m.groupValues[2]}" }
        text = Regex("""(?m)^([ \t]*(?:mappings_version|mapping_version|mappings|mcp_mappings)[ \t]*[=:][ \t]*)(?:snapshot|stable)_[^\r\n]+$""")
            .replace(text) { m -> "${m.groupValues[1]}$TARGET_MAPPINGS" }
        return text
    }

    internal fun rewriteWrapperProperties(source: String): String {
        val props = Properties().apply { load(StringReader(source)) }
        val url = props.getProperty("distributionUrl").orEmpty()
        if ("gradle-2.14-bin.zip" in url && props.getProperty("distributionSha256Sum") == GRADLE_214_SHA256) {
            return source
        }
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        var text = source
        val urlRe = Regex("""(?m)^[ \t]*distributionUrl[ \t]*[=:][^\r\n]*""")
        val shaRe = Regex("""(?m)^[ \t]*distributionSha256Sum[ \t]*[=:][^\r\n]*""")
        text = if (urlRe.containsMatchIn(text)) {
            urlRe.replace(text, "distributionUrl=$GRADLE_214_URL")
        } else {
            text.trimEnd() + "${nl}distributionUrl=$GRADLE_214_URL$nl"
        }
        text = if (shaRe.containsMatchIn(text)) {
            shaRe.replace(text, "distributionSha256Sum=$GRADLE_214_SHA256")
        } else {
            text.trimEnd() + "${nl}distributionSha256Sum=$GRADLE_214_SHA256$nl"
        }
        return text
    }
}
