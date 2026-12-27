package com.modporter.rules.forge1182to1165

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.platforms.SourceMask
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarFile

/**
 * Retargets Forge 1.18.2 Gradle builds (ForgeGradle 5/6, Java 17, official/parchment mappings)
 * to Forge 1.16.5 (36.2.42, Gradle 8.8, ForgeGradle [6.0,6.2), Java 8 toolchain, MCP snapshot 20210309-1.16.5).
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
        const val TARGET_GRADLE_DIST = "https\\://services.gradle.org/distributions/gradle-8.8-bin.zip"
        const val TARGET_GRADLE_SHA256 = "a4b4158601f8636cdeeab09bd76afb640030bb5b144aafe261a5e8af027dc612"
        const val RULE_GRADLE = "forge1182-1165.build.gradle-build"
        const val RULE_PROPERTIES = "forge1182-1165.build.gradle-properties"
        const val RULE_WRAPPER = "forge1182-1165.build.gradle-wrapper"
        const val RULE_MODS_TOML = "forge1182-1165.build.mods-toml"
        const val RULE_MIXIN_CONFIG = "forge1182-1165.build.mixin-config"
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        sdkContext.resetRunState()
        if (sdkContext.sdkPair == null) {
            sdkContext.recordRefusal()
            return PassResult(
                name,
                emptyList(),
                errors = listOf("Forge 1.18.2 -> 1.16.5 requires --sdk-lock with named 1.18.2 and 1.16.5 SDK jars"),
                registeredRuleIds = registeredRuleIds,
            )
        }
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val pendingWrites = LinkedHashMap<Path, String>()

        if (Files.isRegularFile(project.resolve("build.gradle.kts"))) {
            sdkContext.recordRefusal()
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
                pendingWrites[buildFile] = after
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
                pendingWrites[settingsFile] = after
            }
        }

        for (dir in listOf(project, forgeRoot).distinct()) {
            val gradleSubdir = dir.resolve("gradle")
            if (Files.isDirectory(gradleSubdir)) {
                Files.list(gradleSubdir).use { stream ->
                    stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".gradle") }
                        .sorted()
                        .forEach { helperScript ->
                            val before = Files.readString(helperScript, UTF_8)
                            val after = rewriteGradle8ArchiveProps(before)
                            if (after != before) {
                                changes += Change(
                                    project.relativize(helperScript),
                                    1,
                                    "Update Gradle 8 archive task properties in ${helperScript.fileName}",
                                    "classifier",
                                    "archiveClassifier",
                                    Confidence.HIGH,
                                    RULE_GRADLE,
                                )
                                pendingWrites[helperScript] = after
                            }
                        }
                }
            }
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
                        pendingWrites[propsFile] = after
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
                        "Pin Gradle wrapper to 8.8 for ForgeGradle 6 + Java 8 toolchain",
                        "gradle-wrapper",
                        "gradle-8.8-bin.zip",
                        Confidence.HIGH,
                        RULE_WRAPPER,
                    )
                    pendingWrites[wrapperFile] = after
                }
            }
        }

        val roots = Forge1182BackportJavaLayout.resourceRoots(project)
        val declared = if (Files.isRegularFile(buildFile)) declaredMixinConfigs(Files.readString(buildFile)) else emptyList()
        for (resource in declared.distinct()) {
            val valid = resource.split('/').none { it.isEmpty() || it == "." || it == ".." }
            if (!valid || declared.count { it == resource } != 1 ||
                roots.count { Files.isRegularFile(it.resolve(resource), java.nio.file.LinkOption.NOFOLLOW_LINKS) } != 1
            ) {
                errors += "[AMBIGUOUS_TARGET] missing or ambiguous Mixin configuration '$resource'"
            }
        }
        val mixinVersions by lazy {
            val pair = sdkContext.sdkPair
            mixinVersion(listOf(pair.source) + pair.sourceClasspath) to mixinVersion(listOf(pair.target) + pair.targetClasspath)
        }
        for (root in roots) {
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
                    pendingWrites[modsToml] = after
                }
            }
            Files.walk(root).use { stream ->
                stream.filter {
                    Files.isRegularFile(it) && (
                        root.relativize(it).joinToString("/") in declared ||
                            it.fileName.toString().endsWith(".mixins.json") ||
                            (it.fileName.toString().startsWith("mixins.") && it.fileName.toString().endsWith(".json"))
                        )
                }.sorted().forEach { mixinFile ->
                    val before = Files.readString(mixinFile, UTF_8)
                    val resource = root.relativize(mixinFile).joinToString("/")
                    val after = if (resource in declared) {
                        val rel = project.relativize(mixinFile)
                        try {
                            rewriteDeclaredMixinConfig(before, mixinVersions)
                        } catch (e: IllegalArgumentException) {
                            errors += "$rel: [NON_LOSSLESS_FEATURE] ${e.message}"
                            return@forEach
                        }
                    } else {
                        rewriteMixinConfig(before)
                    }
                    if (after != before) {
                        changes += Change(
                            project.relativize(mixinFile),
                            1,
                            "Backport Mixin configuration for Java 8 and the Forge 1.16.5 Mixin runtime",
                            "Source Mixin metadata",
                            "Target Mixin metadata",
                            Confidence.HIGH,
                            RULE_MIXIN_CONFIG,
                        )
                        pendingWrites[mixinFile] = after
                    }
                }
            }
        }

        sdkContext.commitOrStage(pendingWrites, apply, errors.isNotEmpty())
        return PassResult(name, changes, errors, registeredRuleIds = registeredRuleIds)
    }

    internal fun rewriteBuildGradle(source: String): String {
        var text = source
        val nl = if ("\r\n" in source) "\r\n" else "\n"

        // Normalize ForgeGradle plugin/classpath to ForgeGradle [6.0,6.2) / 6.0.54 (supports 1.16.5 + JDK 8 toolchain on Gradle 8.8)
        text = text.replace(
            Regex("""(name\s*:\s*['"]ForgeGradle['"],\s*version\s*:\s*['"])[^'"]+(['"])"""),
        ) { "${it.groupValues[1]}6.0.54${it.groupValues[2]}" }
        text = text.replace(
            Regex("""(['"]net\.minecraftforge\.gradle:ForgeGradle:)[^'"]+(['"])"""),
        ) { "${it.groupValues[1]}6.0.54${it.groupValues[2]}" }
        text = text.replace(
            Regex("""(id\s+['"]net\.minecraftforge\.gradle['"]\s+version\s+['"])[^'"]+(['"])"""),
        ) { "${it.groupValues[1]}[6.0,6.2)${it.groupValues[2]}" }

        // Remove Parchment librarian plugin (incompatible with 1.16.5 MCP snapshot mappings)
        text = text.replace(Regex("""(?m)^[ \t]*id\s+['"]org\.parchmentmc\.librarian\.forgegradle['"][^\r\n]*\r?\n?"""), "")
        text = text.replace(Regex("""(?m)^[ \t]*apply\s+plugin\s*:\s*['"]org\.parchmentmc\.librarian\.forgegradle['"][^\r\n]*\r?\n?"""), "")
        text = text.replace(Regex("""(?m)^[ \t]*classpath\s+['"]org\.parchmentmc:librarian:[^'"]+['"][^\r\n]*\r?\n?"""), "")
        text = text.replace(Regex("""(?m)^[ \t]*classpath\s+group\s*:\s*['"]org\.parchmentmc['"][^\r\n]*librarian[^\r\n]*\r?\n?"""), "")

        // Java 17 -> Java 8 toolchain / compatibility (remove --release flag which JDK 8 javac does not support)
        text = text.replace(Regex("""JavaLanguageVersion\.of\(\s*1[1-9]\s*\)"""), "JavaLanguageVersion.of(8)")
        text = text.replace(Regex("""JavaVersion\.VERSION_1[1-9]"""), "JavaVersion.VERSION_1_8")
        text = text.replace(Regex("""(sourceCompatibility\s*=\s*)['"]?1[1-9]['"]?"""), "\$1'1.8'")
        text = text.replace(Regex("""(targetCompatibility\s*=\s*)['"]?1[1-9]['"]?"""), "\$1'1.8'")
        text = text.replace(Regex("""(?m)^[ \t]*options\.release\s*(?:=\s*|\.\s*set\s*\()\s*\d+\s*\)?[ \t]*\r?\n?"""), "")
        if ("JavaLanguageVersion" !in text && "sourceCompatibility" !in text && "targetCompatibility" !in text) {
            text = text.trimEnd() + nl + nl + "java.toolchain.languageVersion = JavaLanguageVersion.of(8)" + nl
        }

        // Mappings official/parchment 1.18.2 -> snapshot 20210309-1.16.5 (preserve GString "${...}" & trailing .toString(), plus positional `mappings 'channel', ver`)
        text = text.replace(
            Regex("""mappings\s+channel\s*:\s*[^,\r\n]+\s*,\s*version\s*:\s*(?:(?:"[^"\r\n]*"|'[^'\r\n]*'|[^\r\n{}"'\s])+(?:[ \t]+(?![}\r\n]))?)+"""),
            "mappings channel: 'snapshot', version: '$TARGET_MCP_SNAPSHOT'",
        )
        text = text.replace(
            Regex("""(?m)^([ \t]*)mappings[ \t]+['"][^'"]+['"][ \t]*,[ \t]*[^\r\n]+$"""),
            "\$1mappings channel: 'snapshot', version: '$TARGET_MCP_SNAPSHOT'",
        )

        // Forge coordinate 1.18.2-* -> 1.16.5-36.2.42
        text = text.replace(
            Regex("""net\.minecraftforge:forge:1\.18(?:\.\d+)?-[0-9.]+"""),
            "net.minecraftforge:forge:$TARGET_MC_VERSION-$TARGET_FORGE_VERSION",
        )

        text = rewriteGradle8ArchiveProps(text)
        text = text.replace(Regex("""addGameVersion\s+['"]Java 1[1-9]['"]"""), "addGameVersion 'Java 8'")

        // Gradle 8 cannot have two reobfuscation tasks consume the same file.
        // Only a declared, unclassified Shadow distribution owns the primary name.
        // A convention leaves an explicitly configured ordinary archive untouched.
        val appliesShadow = Regex("""(?m)^[ \t]*(?:apply\s+plugin\s*:\s*|id\s+)['"]com\.github\.johnrengelman\.shadow['"]""")
        val shadowOutput = Regex("""(?m)^[ \t]*shadowJar\s*\{[^{}]*?^\s*archiveClassifier\s*=\s*(['"])\1[ \t]*\r?$[^{}]*?}""")
        val shadowDistribution = Regex("""(?m)^[ \t]*artifacts\s*\{\s*archives\s+shadowJar\s*}""")
        val shadowReobf = Regex("""(?m)^[ \t]*reobf\s*\{\s*shadowJar\s*\{\s*}\s*}""")
        val regularReobf = Regex("""(?m)^[ \t]*jar\.finalizedBy\(\s*['"]reobfJar['"]\s*\)""")
        if (appliesShadow.containsMatchIn(text) && shadowOutput.containsMatchIn(text) && shadowDistribution.containsMatchIn(text) &&
            Regex("""(?m)^[ \t]*build\.dependsOn\s+shadowJar\s*$""").containsMatchIn(text) &&
            shadowReobf.containsMatchIn(text) && regularReobf.containsMatchIn(text) &&
            Regex("""\barchiveClassifier\b""").findAll(text).count() == 1 &&
            !Regex("""\b(?:archiveFileName|archiveName|archiveAppendix|archiveBaseName|destinationDirectory|destinationDir)\b""").containsMatchIn(text)
        ) {
            text = text.trimEnd() + nl + nl + "tasks.named('jar', Jar).configure { archiveClassifier.convention('dev') }" + nl
        }

        // ForgeGradle 6 SignJar package move (common.task.SignJar -> common.tasks.SignJar) & Gradle 8 archivePath removal
        text = text.replace("net.minecraftforge.gradle.common.task.SignJar", "net.minecraftforge.gradle.common.tasks.SignJar")
        text = text.replace(Regex("""\b([A-Za-z_]\w*)\.archivePath\b"""), "\$1.archiveFile.get().asFile")

        // MixinGradle 0.7.38 on Gradle 8 requires an explicit Mixin annotationProcessor to emit refmaps
        val hasMixinPlugin = Regex("""(?m)^\s*(?:id\s*\(?\s*['"]org\.spongepowered\.mixin['"]|apply\s+plugin\s*:\s*['"]org\.spongepowered\.mixin['"])""").containsMatchIn(text)
        val hasMixinRefmap = Regex("""\bmixin\s*\{[\s\S]{0,400}?\badd\s+sourceSets\.""").containsMatchIn(text) ||
            Regex("""\bext\.refMap\s*=""").containsMatchIn(text)
        val hasMixinAp = Regex("""annotationProcessor[^\r\n]*org\.spongepowered:mixin:""").containsMatchIn(text)
        if (hasMixinPlugin && hasMixinRefmap && !hasMixinAp) {
            val mcDepLineRe = Regex("""(?m)^([ \t]*minecraft\s+['"]net\.minecraftforge:forge:[^'"]+['"][^\r\n]*)$""")
            if (mcDepLineRe.containsMatchIn(text)) {
                text = text.replaceFirst(
                    mcDepLineRe,
                    "\$1${nl}    annotationProcessor 'org.spongepowered:mixin:0.8.5:processor'",
                )
            } else {
                text = text.trimEnd() + nl + nl + "dependencies { annotationProcessor 'org.spongepowered:mixin:0.8.5:processor' }" + nl
            }
        }

        // Forward ports can remove CurseGradle while retaining its top-level doLast hook.
        // Register the action for existing and late tasks. A missing upload task remains unavailable.
        val hasCurseGradlePlugin = Regex("""(?mi)^\s*(?:id\s*\(?\s*['"][^'"]*cursegradle[^'"]*['"]|apply\s+plugin\s*:\s*['"][^'"]*cursegradle[^'"]*['"])""").containsMatchIn(text)
        val uploadHook = Regex("""(?m)^tasks\.getByName\(\s*(['"])curseforge\1\s*\)\.doLast[ \t]*\{""")
        if (!hasCurseGradlePlugin && uploadHook.containsMatchIn(text) && "modporterCurseforgeDoLast" !in text) {
            text = text.replace(uploadHook, "modporterCurseforgeDoLast {")
            text = text.trimEnd() + nl + nl + listOf(
                "def modporterCurseforgeDoLast(Closure action) {",
                "    tasks.matching { it.name == 'curseforge' }.configureEach { task -> task.doLast(action) }",
                "    gradle.projectsEvaluated {",
                "        if (!tasks.names.contains('curseforge')) logger.lifecycle('CurseForge upload unavailable: no curseforge task registered')",
                "    }",
                "}",
            ).joinToString(nl) + nl
        }

        // Gradle 8 strict task validation: if a Copy task writes into resources/main via processResources finalizedBy,
        // declare explicit dependsOn for all Jar tasks so Gradle 8 does not reject implicit output consumption.
        val resCopyTask = Regex("""tasks\.register\s*\(\s*["']([A-Za-z_]\w*)["']\s*,\s*Copy\s*\)\s*\{[\s\S]{0,600}?resources/main""").find(text)
        if (resCopyTask != null) {
            val taskName = resCopyTask.groupValues[1]
            val hasFinalizer = Regex("""finalizedBy\s*\(\s*["']?${Regex.escape(taskName)}["']?\s*\)""").containsMatchIn(text)
            val hasExplicitDep = Regex("""dependsOn\s*\(\s*["']?${Regex.escape(taskName)}["']?\s*\)""").containsMatchIn(text)
            if (hasFinalizer && !hasExplicitDep) {
                text = text.trimEnd() + nl + nl + "tasks.withType(Jar).configureEach { dependsOn('$taskName') }" + nl
            }
        }
        return text
    }

    internal fun rewriteGradle8ArchiveProps(source: String): String {
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        val hadTrailingNl = source.endsWith("\n")
        val lines = source.split(Regex("""\r?\n""")).let { if (hadTrailingNl && it.lastOrNull() == "") it.dropLast(1) else it }
        val classifierRe = Regex("""^([ \t]*)classifier(?:[ \t]*=[ \t]*|[ \t]+|[ \t]*\([ \t]*)(['"][^'"]*['"]|[A-Za-z_][A-Za-z0-9_.]*)[ \t]*\)?""")
        val appendixRe = Regex("""^([ \t]*)appendix(?:[ \t]*=[ \t]*|[ \t]+|[ \t]*\([ \t]*)(['"][^'"]*['"]|[A-Za-z_][A-Za-z0-9_.]*)[ \t]*\)?""")
        val baseNameRe = Regex("""^([ \t]*)baseName(?:[ \t]*=[ \t]*|[ \t]+|[ \t]*\([ \t]*)(['"][^'"]*['"]|[A-Za-z_][A-Za-z0-9_.]*)[ \t]*\)?""")
        // Only `artifact(x) { ... }` (parenthesized Groovy call) configures a MavenArtifact where `classifier` is valid;
        // `artifact sourcesJar { ... }` (unparenthesized) configures the `Jar` task itself, which requires `archiveClassifier` in Gradle 8.
        val skipBlockStartRe = Regex("""\bartifact\s*\([^)]*\)\s*\{""")

        var braceDepth = 0
        val skipStartDepths = ArrayDeque<Int>()
        val out = ArrayList<String>(lines.size)

        for (rawLine in lines) {
            val depthBefore = braceDepth
            val opensSkipBlock = skipBlockStartRe.containsMatchIn(rawLine)
            if (opensSkipBlock) {
                skipStartDepths.addLast(depthBefore)
            }

            var line = rawLine
            if (skipStartDepths.isEmpty()) {
                // Gradle 8 Jar/AbstractArchiveTask property renames (MavenArtifact#classifier inside publishing/artifact blocks is preserved)
                line = classifierRe.replace(line) { "${it.groupValues[1]}archiveClassifier = ${it.groupValues[2]}" }
                line = appendixRe.replace(line) { "${it.groupValues[1]}archiveAppendix = ${it.groupValues[2]}" }
                line = baseNameRe.replace(line) { "${it.groupValues[1]}archiveBaseName = ${it.groupValues[2]}" }
            }
            out += line

            // Track brace balance outside string literals and line comments
            var inSingle = false
            var inDouble = false
            var i = 0
            while (i < rawLine.length) {
                val c = rawLine[i]
                if (!inSingle && !inDouble && c == '/' && i + 1 < rawLine.length && rawLine[i + 1] == '/') break
                if (c == '\\' && (inSingle || inDouble)) {
                    i += 2
                    continue
                }
                when {
                    c == '\'' && !inDouble -> inSingle = !inSingle
                    c == '"' && !inSingle -> inDouble = !inDouble
                    !inSingle && !inDouble && c == '{' -> braceDepth++
                    !inSingle && !inDouble && c == '}' -> {
                        if (braceDepth > 0) braceDepth--
                        while (skipStartDepths.isNotEmpty() && braceDepth <= skipStartDepths.last()) {
                            skipStartDepths.removeLast()
                        }
                    }
                }
                i++
            }
            if (opensSkipBlock && braceDepth <= depthBefore && skipStartDepths.isNotEmpty() && skipStartDepths.last() == depthBefore) {
                skipStartDepths.removeLast()
            }
        }
        return out.joinToString(nl) + if (hadTrailingNl) nl else ""
    }

    internal fun rewriteSettingsGradle(source: String): String {
        var text = source.replace(Regex("""id\s+['"]org\.gradle\.toolchains\.foojay-resolver-convention['"][^\r\n]*\r?\n?"""), "")
        if ("pluginManagement" !in text && "maven.minecraftforge.net" !in text) {
            val nl = if ("\r\n" in source) "\r\n" else "\n"
            text = listOf(
                "pluginManagement {",
                "    repositories {",
                "        gradlePluginPortal()",
                "        maven { url = 'https://maven.minecraftforge.net/' }",
                "    }",
                "}",
                "",
                text.trimStart(),
            ).joinToString(nl)
        }
        return text
    }

    internal fun rewriteProperties(source: String): String {
        var text = source
        text = text.replace(Regex("""(?mi)^((?:mod_)?minecraft_version\s*=\s*).*$""")) { "${it.groupValues[1]}$TARGET_MC_VERSION" }
        text = text.replace(Regex("""(?m)^((?:mc|minecraft)[Vv]ersion\s*=\s*).*$""")) { "${it.groupValues[1]}$TARGET_MC_VERSION" }
        text = text.replace(Regex("""(?mi)^(mc_version\s*=\s*).*$""")) { "${it.groupValues[1]}$TARGET_MC_VERSION" }
        text = text.replace(Regex("""(?mi)^(mc_version_range\s*=\s*).*$""")) { "${it.groupValues[1]}[1.16.5,1.17)" }
        text = text.replace(Regex("""(?mi)^(forge_version\s*=\s*)(.*)$""")) { m ->
            val oldVal = m.groupValues[2].trim()
            if (oldVal.startsWith("[")) m.value
            else if (oldVal.startsWith("net.minecraftforge:forge:")) "${m.groupValues[1]}net.minecraftforge:forge:$TARGET_MC_VERSION-$TARGET_FORGE_VERSION"
            else if (Regex("""^1\.1\d(?:\.\d+)?-""").containsMatchIn(oldVal)) "${m.groupValues[1]}$TARGET_MC_VERSION-$TARGET_FORGE_VERSION"
            else "${m.groupValues[1]}$TARGET_FORGE_VERSION"
        }
        text = text.replace(Regex("""(?m)^(forge[Vv]ersion\s*=\s*)(.*)$""")) { m ->
            val oldVal = m.groupValues[2].trim()
            if (oldVal.startsWith("[")) m.value
            else if (oldVal.startsWith("net.minecraftforge:forge:")) "${m.groupValues[1]}net.minecraftforge:forge:$TARGET_MC_VERSION-$TARGET_FORGE_VERSION"
            else if (Regex("""^1\.1\d(?:\.\d+)?-""").containsMatchIn(oldVal)) "${m.groupValues[1]}$TARGET_MC_VERSION-$TARGET_FORGE_VERSION"
            else "${m.groupValues[1]}$TARGET_FORGE_VERSION"
        }
        text = text.replace(Regex("""(?mi)^(mappings?_channel\s*=\s*).*$""")) { "${it.groupValues[1]}snapshot" }
        text = text.replace(Regex("""(?mi)^(mappings?_version\s*=\s*).*$""")) { "${it.groupValues[1]}$TARGET_MCP_SNAPSHOT" }
        text = text.replace(Regex("""(?m)^(mappings?[Cc]hannel\s*=\s*).*$""")) { "${it.groupValues[1]}snapshot" }
        text = text.replace(Regex("""(?m)^(mappings?[Vv]ersion\s*=\s*).*$""")) { "${it.groupValues[1]}$TARGET_MCP_SNAPSHOT" }
        text = text.replace(Regex("""(?mi)^((?:mod_)?minecraft_version_range\s*=\s*).*$""")) { "${it.groupValues[1]}[1.16.5,1.17)" }
        text = text.replace(Regex("""(?mi)^((?:mod_)?forge_version(?:_range)?\s*=\s*\[).*$""")) { "${it.groupValues[1]}36,)" }
        text = text.replace(Regex("""(?mi)^(forge_version_range\s*=\s*).*$""")) { "${it.groupValues[1]}[36,)" }
        text = text.replace(Regex("""(?mi)^((?:mod_)?loader_version(?:_range)?\s*=\s*).*$""")) { "${it.groupValues[1]}[36,)" }
        text = text.replace(Regex("""(?mi)^(java_version\s*=\s*).*$""")) { "${it.groupValues[1]}8" }
        text = text.replace(Regex("""(?m)^(javaVersion\s*=\s*).*$""")) { "${it.groupValues[1]}8" }
        return text
    }

    internal fun rewriteWrapperProperties(source: String): String {
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        var text = source.replace(
            Regex("""(?m)^distributionUrl=.*$"""),
            "distributionUrl=$TARGET_GRADLE_DIST",
        )
        text = if (Regex("""(?m)^distributionSha256Sum=.*$""").containsMatchIn(text)) {
            text.replace(
                Regex("""(?m)^distributionSha256Sum=.*$"""),
                "distributionSha256Sum=$TARGET_GRADLE_SHA256",
            )
        } else {
            text.trimEnd() + nl + "distributionSha256Sum=$TARGET_GRADLE_SHA256" + nl
        }
        return text
    }

    internal fun rewriteModsToml(source: String): String {
        var text = source
        text = text.replace(
            Regex("""(?m)^(\s*loaderVersion\s*=\s*["'])\[40,[^"']*[\)\]](["'])"""),
        ) { "${it.groupValues[1]}[36,)${it.groupValues[2]}" }
        text = text.replace(
            Regex("""(?m)^(\s*loaderVersion\s*=\s*["'])\[\d+,[^"']*[\)\]](["'])"""),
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

    // Only literal MixinGradle declarations establish ownership of nonstandard resource names.
    private fun declaredMixinConfigs(build: String): List<String> {
        val code = SourceMask.mask(build)
        val text = SourceMask.mask(build, literals = false)
        val blocks = Regex("""(?m)^[ \t]*mixin\s*\{([^{}]*)}""")
        val config = Regex("""(?m)^[ \t]*(config)\s+(['"])([\w./-]+\.json)\2[ \t]*;?[ \t]*$""")
        return blocks.findAll(code).flatMap { block ->
            val body = requireNotNull(block.groups[1]).range
            config.findAll(text.substring(body)).filter {
                code.startsWith("config", body.first + requireNotNull(it.groups[1]).range.first)
            }.map { it.groupValues[3] }
        }.toList()
    }

    private fun mixinVersion(jars: List<Path>): String? = jars.mapNotNull { path ->
        JarFile(path.toFile(), false).use { jar ->
            if (jar.getEntry("org/spongepowered/asm/mixin/MixinEnvironment.class") == null) return@use null
            jar.manifest?.mainAttributes?.getValue("Implementation-Version")?.substringBefore('+').orEmpty()
        }
    }.singleOrNull()

    private fun rewriteDeclaredMixinConfig(source: String, versions: Pair<String?, String?>): String {
        val obj = Json.parseToJsonElement(source) as? JsonObject
            ?: throw IllegalArgumentException("Expected a Mixin configuration object")
        // Never collapse conflicting keys, including escaped spellings, when serializing the object.
        val keys = Regex(""""((?:[^"\\]|\\.)*)"\s*:""").findAll(source).map { it.groupValues[1] }.toList()
        require(keys.none { '\\' in it } && keys.distinct().size == keys.size) { "Ambiguous Mixin configuration keys" }
        require("parent" !in obj && "plugin" !in obj) { "Cannot verify inherited or plugin-defined Mixin requirements" }
        fun string(key: String): String? {
            val value = obj[key] ?: return null
            require(value is JsonPrimitive && value.isString) { "Invalid Mixin $key" }
            return value.content
        }
        val name = Regex("""[A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)*""")
        require(string("package")?.matches(name) == true) { "Missing or invalid Mixin package" }
        val lists = listOfNotNull(obj["mixins"], obj["client"], obj["server"])
        require(lists.all { list ->
            list is JsonArray && list.all { it is JsonPrimitive && it.isString && name.matches(it.content) }
        } && lists.any { it is JsonArray && it.isNotEmpty() }) { "Invalid or missing Mixin classes" }
        val level = string("compatibilityLevel")
        val minimum = string("minVersion")
        require(level == null || level == "JAVA_8" || level.matches(Regex("""JAVA_1[1-7]"""))) {
            "Unsupported Mixin compatibilityLevel $level"
        }
        require(minimum == null || minimum.matches(Regex("""0\.[78](?:\.[0-5])?"""))) {
            "Unsupported Mixin minVersion $minimum"
        }
        require(versions == ("0.8.5" to "0.8.4")) { "Cannot verify paired Mixin runtime versions" }
        val updated = obj.toMutableMap()
        if (level != null && level != "JAVA_8") updated["compatibilityLevel"] = JsonPrimitive("JAVA_8")
        // A missing floor is constrained to the actual locked runtime, never an assumed earlier API.
        if (minimum == null || minimum == versions.first) updated["minVersion"] = JsonPrimitive(versions.second)
        if (JsonObject(updated) == obj) return source
        val text = rewriteMixinConfig(source)
        val result = if (minimum == null) {
            text.replaceFirst("{", """{"minVersion": "${versions.second}",""")
        } else text
        require(Json.parseToJsonElement(result) == JsonObject(updated)) { "Ambiguous Mixin metadata rewrite" }
        return result
    }

    internal fun rewriteMixinConfig(source: String): String {
        var text = source.replace(
            Regex("""("compatibilityLevel"\s*:\s*")JAVA_1[1-9](")"""),
        ) { "${it.groupValues[1]}JAVA_8${it.groupValues[2]}" }
        // Forge 1.16.5 (36.2.42) ships Mixin 0.8.4; 1.18.2 configs declaring minVersion 0.8.5 fail to load on 1.16.5.
        text = text.replace(
            Regex("""("minVersion"\s*:\s*")0\.8\.5(")"""),
        ) { "${it.groupValues[1]}0.8.4${it.groupValues[2]}" }
        return text
    }
}
