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
 * AT declaration preservation, and Gradle 2.14 wrapper pinning.
 *
 * Refuses Kotlin DSL (`build.gradle.kts` / `settings.gradle.kts`), `fg.deobf(...)`,
 * unmapped 3rd-party dependencies, and unmapped 3rd-party Maven repositories fail-closed
 * with zero pre-refusal disk mutations.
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
        RULE_GRADLE_UNMAPPED_DEP,
        RULE_GRADLE_UNMAPPED_REPO,
    )

    companion object {
        const val RULE_GRADLE_SDK = "forge1122-189.gradle.forgegradle21"
        const val RULE_GRADLE_PROPERTIES = "forge1122-189.gradle.properties"
        const val RULE_GRADLE_WRAPPER = "forge1122-189.gradle.wrapper"
        const val RULE_GRADLE_KTS_REFUSAL = "forge1122-189.gradle.kts-unsupported"
        const val RULE_GRADLE_UNMAPPED_DEP = "forge1122-189.gradle.unmapped-dependency"
        const val RULE_GRADLE_UNMAPPED_REPO = "forge1122-189.gradle.unmapped-repository"

        const val TARGET_FORGE_VERSION = "1.8.9-11.15.1.2318-1.8.9"
        const val TARGET_FORGE_BUILD = "11.15.1.2318-1.8.9"
        const val TARGET_FORGE_GRADLE = "2.1-20211118.174922-42"
        const val TARGET_MAPPINGS = "stable_22"
        const val FORGE_MAVEN = "https://maven.minecraftforge.net"
        const val GRADLE_214_URL = "https\\://services.gradle.org/distributions/gradle-2.14-bin.zip"
        const val GRADLE_214_SHA256 = "993b4f33b652c689e9721917d8e021cab6bbd3eae81b39ab2fd46fdb19a928d5"

        private val ALLOWED_MAVEN_HOSTS = setOf(
            "maven.minecraftforge.net",
            "files.minecraftforge.net",
            "repo.maven.apache.org",
            "repo1.maven.org",
            "plugins.gradle.org",
            "libraries.minecraft.net",
            "oss.sonatype.org",
        )
    }

    override fun analyze(projectDir: Path) = run(projectDir, apply = false)
    override fun apply(projectDir: Path) = run(projectDir, apply = true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val pendingWrites = linkedMapOf<Path, String>()

        for (ktsName in listOf("build.gradle.kts", "settings.gradle.kts")) {
            val ktsFile = project.resolve(ktsName)
            if (Files.isRegularFile(ktsFile)) {
                refusals += Forge1122BackportNameResolution.refusal(
                    RULE_GRADLE_KTS_REFUSAL,
                    Path.of(ktsName),
                    1,
                    RefusalCategory.UNSUPPORTED_LOADER_API,
                    "Kotlin DSL '$ktsName' is not supported by ForgeGradle 2.1 on Gradle 2.14",
                )
            }
        }
        if (refusals.isNotEmpty()) {
            return PassResult(name, emptyList(), refusals = refusals, registeredRuleIds = registeredRuleIds)
        }

        val buildRel = Path.of("build.gradle")
        val buildFile = project.resolve(buildRel)
        if (Files.isRegularFile(buildFile)) {
            val before = Forge1122BackportJavaLayout.readUtf8(buildFile)
            inspectUnsupportedDependenciesAndRepos(before, buildRel, refusals)
            if (refusals.isEmpty()) {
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
                    pendingWrites[buildFile] = after
                }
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
                pendingWrites[propFile] = after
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
                pendingWrites[wrapperProps] = after
            }
        }

        // Strict atomic discipline: NEVER mutate disk when any refusal was recorded.
        if (apply && refusals.isEmpty()) {
            for ((path, content) in pendingWrites) {
                Files.writeString(path, content, UTF_8)
            }
        }

        return PassResult(
            name,
            if (refusals.isEmpty()) changes else emptyList(),
            refusals = refusals,
            registeredRuleIds = registeredRuleIds,
        )
    }

    private fun inspectUnsupportedDependenciesAndRepos(
        source: String,
        buildRel: Path,
        refusals: MutableList<RuleRefusal>,
    ) {
        val uncommented = SourceMask.mask(source, literals = false)

        // 1. Refuse fg.deobf(...) explicitly (never silently unwrap 1.12.2 coordinates onto 1.8.9)
        for (match in Regex("""\bfg\.deobf\s*\([^)]*\)""").findAll(uncommented)) {
            val line = source.take(match.range.first).count { it == '\n' } + 1
            refusals += Forge1122BackportNameResolution.refusal(
                RULE_GRADLE_UNMAPPED_DEP,
                buildRel,
                line,
                RefusalCategory.UNSUPPORTED_LOADER_API,
                "ForgeGradle 3 dependency '${match.value.trim()}' has no verified Forge 1.8.9 target artifact",
            )
        }

        // 2. Inspect top-level `dependencies { ... }` block (skip `buildscript { ... }`!)
        val buildscriptSpan = findBlockSpan(uncommented, Regex("""(?m)^[ \t]*buildscript[ \t]*\{"""))
        val depBlockRe = Regex("""(?m)^[ \t]*dependencies[ \t]*\{""")
        for (depMatch in depBlockRe.findAll(uncommented)) {
            if (buildscriptSpan != null && depMatch.range.first in buildscriptSpan) continue
            val span = findBlockSpanFromOpen(uncommented, depMatch.range.last) ?: continue
            val blockText = uncommented.substring(depMatch.range.last + 1, span.last)
            val blockStartLine = source.take(depMatch.range.last + 1).count { it == '\n' } + 1
            val depStmtRe = Regex(
                """(?m)^[ \t]*(compile|implementation|api|compileOnly|runtimeOnly|runtime|provided|deobfCompile|deobfProvided|shadow|embed)\b(.*)$"""
            )
            for (stmt in depStmtRe.findAll(blockText)) {
                val cfg = stmt.groupValues[1]
                val rhs = stmt.groupValues[2].trim()
                if (rhs.isEmpty()) continue
                // Local fileTree / files libs are allowed only if no external Maven coordinate is requested
                val hasMavenCoord = Regex("""['"][^'":\s]+:[^'":\s]+(?::[^'"]*)?['"]""").containsMatchIn(rhs) ||
                    (Regex("""\bgroup\s*:""").containsMatchIn(rhs) && Regex("""\bname\s*:""").containsMatchIn(rhs))
                if (hasMavenCoord) {
                    val line = blockStartLine + blockText.take(stmt.range.first).count { it == '\n' }
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_GRADLE_UNMAPPED_DEP,
                        buildRel,
                        line,
                        RefusalCategory.UNSUPPORTED_LOADER_API,
                        "Unmapped 3rd-party dependency '$cfg $rhs' has no verified Forge 1.8.9 coordinate",
                    )
                }
            }
        }

        // 3. Inspect top-level `repositories { ... }` for unmapped 3rd-party Maven hosts
        val repoBlockRe = Regex("""(?m)^[ \t]*repositories[ \t]*\{""")
        for (repoMatch in repoBlockRe.findAll(uncommented)) {
            if (buildscriptSpan != null && repoMatch.range.first in buildscriptSpan) continue
            val span = findBlockSpanFromOpen(uncommented, repoMatch.range.last) ?: continue
            val blockText = uncommented.substring(repoMatch.range.last + 1, span.last)
            val blockStartLine = source.take(repoMatch.range.last + 1).count { it == '\n' } + 1
            val urlRe = Regex("""url\s*=?\s*['"](https?://([^/'":\s]+)[^'"]*)['"]""")
            for (um in urlRe.findAll(blockText)) {
                val fullUrl = um.groupValues[1]
                val host = um.groupValues[2].lowercase()
                if (host !in ALLOWED_MAVEN_HOSTS) {
                    val line = blockStartLine + blockText.take(um.range.first).count { it == '\n' }
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_GRADLE_UNMAPPED_REPO,
                        buildRel,
                        line,
                        RefusalCategory.UNSUPPORTED_LOADER_API,
                        "Unmapped 3rd-party Maven repository '$fullUrl' is not verified for offline Forge 1.8.9 builds",
                    )
                }
            }
        }
    }

    private fun findBlockSpan(text: String, headerRe: Regex): IntRange? {
        val m = headerRe.find(text) ?: return null
        return findBlockSpanFromOpen(text, m.range.last)
    }

    private fun findBlockSpanFromOpen(text: String, openBraceIdx: Int): IntRange? {
        var depth = 1
        var idx = openBraceIdx + 1
        while (idx < text.length && depth > 0) {
            when (text[idx]) {
                '{' -> depth++
                '}' -> depth--
            }
            idx++
        }
        return if (depth == 0) openBraceIdx until idx else null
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
        text = text.replace(
            Regex("""url\s*=?\s*(['"])https?://(?:files|maven)\.minecraftforge\.net(?:/maven)?/?\1"""),
            "url = '$FORGE_MAVEN'",
        )

        // 2. Replace FG3 plugin `apply plugin: 'net.minecraftforge.gradle'` with FG 2.1 plugin
        text = text.replace(
            Regex("""apply\s+plugin\s*:\s*(['"])net\.minecraftforge\.gradle\1"""),
            "apply plugin: 'net.minecraftforge.gradle.forge'",
        )
        val pluginsBlockRe = Regex("""(?m)^[ \t]*plugins\s*\{[^}]*net\.minecraftforge\.gradle[^}]*\}[ \t]*\r?\n?""")
        if (pluginsBlockRe.containsMatchIn(text)) {
            text = pluginsBlockRe.replace(text, "apply plugin: 'net.minecraftforge.gradle.forge'$nl")
        }

        // 3. Rewrite `minecraft { ... }` block cleanly for FG 2.1 while preserving AT/replace directives
        text = rewriteMinecraftBlock(text, nl)

        // 4. Strip ONLY the Forge 1.12.2 SDK dependency line (never guess or unwrap 3rd-party deps)
        text = text.replace(
            Regex("""(?m)^[ \t]*minecraft\s*\(?[ \t]*['"]net\.minecraftforge:forge:[^'"]+['"][ \t]*\)?[ \t]*\r?\n?"""),
            "",
        )

        // 5. Remove Gradle 5+/FG3-only DSL statements that Gradle 2.14 cannot parse
        text = text.replace(
            Regex("""(?m)^[ \t]*java\.toolchain\.languageVersion\s*=[^\r\n]*\r?\n?"""),
            "",
        )
        text = text.replace(Regex("""\barchiveClassifier\.set\s*\(([^)]+)\)"""), "classifier = $1")
        text = text.replace(Regex("""\barchiveBaseName\.set\s*\(([^)]+)\)"""), "baseName = $1")
        text = text.replace(Regex("""\barchiveClassifier\s*="""), "classifier =")
        text = text.replace(Regex("""\barchiveBaseName\s*="""), "baseName =")

        // Scoped archivesBaseName suffix rewrite ONLY (never global blind 1.12.2 -> 1.8.9 replacement)
        text = Regex("""(?m)^([ \t]*archivesBaseName[ \t]*=[ \t]*['"][^'"]+)-1\.12(?:\.2)?(['"][ \t]*)$""")
            .replace(text) { m -> "${m.groupValues[1]}-1.8.9${m.groupValues[2]}" }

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
        if ("options.encoding" !in SourceMask.mask(text, literals = false)) {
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
        val span = findBlockSpanFromOpen(masked, mcMatch.range.last) ?: return source
        val body = source.substring(mcMatch.range.last + 1, span.last)

        // Preserve `replace`, `replaceIn`, `makeObfSourceJar`, AND `at` / `accessTransformer` declarations!
        val preserved = mutableListOf<String>()
        for (rawLine in body.lines()) {
            val trimmed = rawLine.trim()
            if (trimmed.startsWith("replace ") || trimmed.startsWith("replace(") ||
                trimmed.startsWith("replaceIn ") || trimmed.startsWith("replaceIn(") ||
                trimmed.startsWith("makeObfSourceJar") ||
                trimmed.startsWith("at ") || trimmed.startsWith("at(") || trimmed.startsWith("at=") || trimmed.startsWith("at =") ||
                trimmed.startsWith("accessTransformer ") || trimmed.startsWith("accessTransformer(") ||
                trimmed.startsWith("accessTransformer=") || trimmed.startsWith("accessTransformer =")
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
        return source.substring(0, mcMatch.range.first) + replacement + source.substring(span.last + 1)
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
