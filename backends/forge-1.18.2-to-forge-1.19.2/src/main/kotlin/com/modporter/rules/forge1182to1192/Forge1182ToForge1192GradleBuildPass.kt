package com.modporter.rules.forge1182to1192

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
import java.nio.file.StandardCopyOption
import java.util.jar.Manifest
import java.util.zip.ZipFile

/**
 * Retargets Forge 1.18.2 Gradle builds, properties, wrapper, mods.toml, Mixin configs,
 * and AccessTransformers to Forge 1.19.2 (43.5.0, official Mojang mappings, Java 17).
 */
internal class Forge1182ToForge1192GradleBuildPass(
    private val sdkContext: Forge1182SdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.18.2 -> 1.19.2 Gradle, FML & AT build migration"
    override val order = 10
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(
        RULE_GRADLE,
        RULE_PROPERTIES,
        RULE_WRAPPER,
        RULE_MODS_TOML,
        RULE_MIXIN_CONFIG,
        RULE_ACCESS_TRANSFORMER,
    )

    companion object {
        const val TARGET_MC_VERSION = "1.19.2"
        const val TARGET_FORGE_VERSION = "43.5.0"
        const val TARGET_GRADLE_DIST = "https\\://services.gradle.org/distributions/gradle-8.8-bin.zip"
        const val TARGET_GRADLE_SHA = "a4b4158601f8636cdeeab09bd76afb640030bb5b144aafe261a5e8af027dc612"
        const val RULE_GRADLE = "forge1182-1192.gradle-build"
        const val RULE_PROPERTIES = "forge1182-1192.gradle-properties"
        const val RULE_WRAPPER = "forge1182-1192.gradle-wrapper"
        const val RULE_MODS_TOML = "forge1182-1192.mods-toml"
        const val RULE_MIXIN_CONFIG = "forge1182-1192.mixin-config"
        const val RULE_ACCESS_TRANSFORMER = "forge1182-1192.access-transformer"
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        if (sdkContext.sdkPair == null) {
            return PassResult(
                name,
                emptyList(),
                errors = listOf("Forge 1.18.2 -> 1.19.2 requires --sdk-lock with named 1.18.2 and 1.19.2 SDK jars"),
                registeredRuleIds = registeredRuleIds,
            )
        }
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()

        val forgeRoot = Forge1182JavaLayout.forgeModuleRoot(project)
        val isMultiModule = forgeRoot != project
        val hasKtsBuildOnly = Files.isRegularFile(forgeRoot.resolve("build.gradle.kts")) &&
            !Files.isRegularFile(forgeRoot.resolve("build.gradle"))
        if (hasKtsBuildOnly && isMultiModule) {
            return PassResult(
                name,
                emptyList(),
                errors = listOf("Multi-module Kotlin DSL build.gradle.kts is not yet supported on ForgeGradle 6"),
                registeredRuleIds = registeredRuleIds,
            )
        }
        val commonRoots = if (isMultiModule) Forge1182JavaLayout.commonModuleRoots(project) else emptyList()
        val prunedPlatforms = if (isMultiModule) Forge1182JavaLayout.nonForgePlatformSubprojects(project) else emptyList()
        val commonShadowProjects = linkedSetOf<String>()

        val resourceRoots = Forge1182JavaLayout.resourceRoots(project)
        val mixinConfigs = discoverMixinConfigs(resourceRoots)
        val hasMixinConfig = mixinConfigs.isNotEmpty()
        val hasMainModsToml = resourceRoots.any { Files.isRegularFile(it.resolve("META-INF/mods.toml")) }
        val usesCheckerQual = Forge1182JavaLayout.javaFiles(project).any { "org.checkerframework." in Forge1182JavaLayout.readUtf8(it) }
        val hasKotlinSources = forgeRoot.resolve("src").takeIf { Files.isDirectory(it) }?.let { srcDir ->
            Files.walk(srcDir).use { stream ->
                stream.anyMatch { Files.isRegularFile(it) && it.fileName.toString().endsWith(".kt") }
            }
        } ?: false
        val hasTestSources = forgeRoot.resolve("src/test").takeIf { Files.isDirectory(it) }?.let { testDir ->
            Files.walk(testDir).use { stream ->
                stream.anyMatch { Files.isRegularFile(it) && (it.fileName.toString().endsWith(".java") || it.fileName.toString().endsWith(".kt")) }
            }
        } ?: false
        val atPaths = discoverAccessTransformers(forgeRoot, resourceRoots)

        if (isMultiModule) {
            for (sp in Forge1182JavaLayout.settingsSubprojects(project)) {
                val dir = Forge1182JavaLayout.subprojectDir(project, sp)
                if (dir == forgeRoot || dir !in commonRoots) continue
                val subBuild = dir.resolve("build.gradle")
                if (!Files.isRegularFile(subBuild)) continue
                val subBefore = Forge1182JavaLayout.readUtf8(subBuild)
                if ("com.github.johnrengelman.shadow" in subBefore || "shadowJar" in subBefore) {
                    commonShadowProjects += sp
                }
                val subAfter = rewriteCommonSubprojectBuildGradle(subBefore)
                if (subAfter != subBefore) {
                    changes += Change(project.relativize(subBuild), 1, "Upgrade common subproject build.gradle for Gradle 8 / Java 17",
                        "1.18.2 common build", "1.19.2 / Gradle 8 / Java 17", Confidence.HIGH, RULE_GRADLE)
                    if (apply) Files.writeString(subBuild, subAfter, UTF_8)
                }
            }
            val rootBuildRel = Path.of("build.gradle")
            val rootBuildFile = project.resolve(rootBuildRel)
            if (Files.isRegularFile(rootBuildFile)) {
                val rootBefore = Forge1182JavaLayout.readUtf8(rootBuildFile)
                val rootAfter = rewriteMultiModuleRootBuildGradle(rootBefore, prunedPlatforms)
                if (rootAfter != rootBefore) {
                    changes += Change(rootBuildRel, 1, "Upgrade multi-module root build.gradle for Gradle 8 and Forge 1.19.2",
                        "1.18.2 root build", "1.19.2 / Gradle 8", Confidence.HIGH, RULE_GRADLE)
                    if (apply) Files.writeString(rootBuildFile, rootAfter, UTF_8)
                }
            }
        }

        val depPropUpdates = collectModsTomlDepPropertyUpdates(resourceRoots)

        if (hasKtsBuildOnly) {
            val ktsFile = forgeRoot.resolve("build.gradle.kts")
            val ktsSource = Forge1182JavaLayout.readUtf8(ktsFile)
            val rawProps = LinkedHashMap<String, String>()
            for (dir in listOf(project, forgeRoot).distinct()) {
                for (propsName in listOf("gradle.properties", "build.properties")) {
                    val propsFile = dir.resolve(propsName)
                    if (!Files.isRegularFile(propsFile)) continue
                    val rewrittenProps = rewriteProperties(Files.readString(propsFile, UTF_8), depPropUpdates)
                    parsePropertiesInto(rewrittenProps, rawProps)
                }
            }
            val effectiveProps = rawProps

            val buildConfigSpec = parseKotlinBuildConfig(ktsSource, effectiveProps)
            if (buildConfigSpec != null) {
                val pkgPath = buildConfigSpec.packageName.replace('.', '/')
                val bcRel = project.relativize(forgeRoot.resolve("src/main/java/$pkgPath/BuildConfig.java"))
                val bcFile = project.resolve(bcRel)
                val bcSource = renderBuildConfigJava(buildConfigSpec)
                val bcBefore = if (Files.isRegularFile(bcFile)) Files.readString(bcFile, UTF_8) else ""
                if (bcSource != bcBefore) {
                    changes += Change(bcRel, 1, "Generate BuildConfig.java from Kotlin DSL buildConfig plugin block",
                        "com.github.gmazzo.buildconfig", bcRel.toString().replace('\\', '/'), Confidence.HIGH, RULE_GRADLE)
                    if (apply) {
                        Files.createDirectories(bcFile.parent)
                        Files.writeString(bcFile, bcSource, UTF_8)
                    }
                }
            }

            val stagedLibs = stageCandidateLibs(project, forgeRoot, apply, ktsSource)
            val libsDirJars = forgeRoot.resolve("libs").takeIf { Files.isDirectory(it) }?.let { dir ->
                Files.list(dir).use { s -> s.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".jar") }.sorted().toList() }
            }.orEmpty()
            val depAtLines = extractDependencyAtLines((stagedLibs.mapNotNull { it.artifactPath } + libsDirJars).distinct())
            val hasDependencyAt = depAtLines.isNotEmpty()
            if (hasDependencyAt) {
                val depAtRel = project.relativize(forgeRoot.resolve("gradle/dependency-accesstransformer.cfg"))
                val depAtFile = project.resolve(depAtRel)
                val depAtBody = depAtLines.joinToString("\n") + "\n"
                val beforeDepAt = if (Files.isRegularFile(depAtFile)) Files.readString(depAtFile, UTF_8) else ""
                if (depAtBody != beforeDepAt) {
                    changes += Change(depAtRel, 1, "Extract AccessTransformer entries from staged 1.19.2 dependency JARs",
                        "", "${depAtLines.size} AT entry(s)", Confidence.HIGH, RULE_ACCESS_TRANSFORMER)
                    if (apply) {
                        Files.createDirectories(depAtFile.parent)
                        Files.writeString(depAtFile, depAtBody, UTF_8)
                    }
                }
            }

            val generatedGroovy = generateGroovyBuildFromKotlinDsl(
                ktsSource = ktsSource,
                effectiveProps = effectiveProps,
                forgeRoot = forgeRoot,
                stagedLibs = stagedLibs,
                mixinConfigs = mixinConfigs,
                atPaths = atPaths,
                hasDependencyAt = hasDependencyAt,
            )
            val groovyBuildRel = project.relativize(forgeRoot.resolve("build.gradle"))
            changes += Change(groovyBuildRel, 1, "Migrate Kotlin DSL build.gradle.kts to ForgeGradle 6 build.gradle for Forge 1.19.2",
                "build.gradle.kts", "1.19.2-$TARGET_FORGE_VERSION", Confidence.HIGH, RULE_GRADLE)
            if (apply) {
                Files.writeString(project.resolve(groovyBuildRel), generatedGroovy, UTF_8)
                Files.deleteIfExists(ktsFile)
            }

            val settingsKts = project.resolve("settings.gradle.kts")
            val settingsGroovy = project.resolve("settings.gradle")
            if (Files.isRegularFile(settingsKts) && !Files.isRegularFile(settingsGroovy)) {
                val settingsKtsSrc = Forge1182JavaLayout.readUtf8(settingsKts)
                val rootName = resolveKotlinSettingsRootName(settingsKtsSrc, effectiveProps)
                val settingsContent = buildString {
                    appendLine("pluginManagement {")
                    appendLine("    repositories {")
                    appendLine("        gradlePluginPortal()")
                    appendLine("        maven { url = 'https://maven.minecraftforge.net/' }")
                    appendLine("        maven { url = 'https://repo.spongepowered.org/repository/maven-public/' }")
                    appendLine("    }")
                    appendLine("}")
                    if (!rootName.isNullOrBlank()) {
                        appendLine()
                        appendLine("rootProject.name = '${escapeGroovySingleQuote(rootName)}'")
                    }
                }
                changes += Change(Path.of("settings.gradle"), 1, "Migrate settings.gradle.kts to ForgeGradle 6 settings.gradle",
                    "settings.gradle.kts", "ForgeGradle 6 repositories", Confidence.HIGH, RULE_GRADLE)
                if (apply) {
                    Files.writeString(settingsGroovy, settingsContent, UTF_8)
                    Files.deleteIfExists(settingsKts)
                }
            }
        }

        val buildRel = project.relativize(forgeRoot.resolve("build.gradle"))
        val buildFile = project.resolve(buildRel)
        if (!hasKtsBuildOnly && Files.isRegularFile(buildFile)) {
            val before = Forge1182JavaLayout.readUtf8(buildFile)
            val allLocalScripts = collectAppliedLocalScripts(forgeRoot, before)
            val publishingScriptNames = LinkedHashSet<String>()
            val localScripts = allLocalScripts.filter { scriptFile ->
                val body = Forge1182JavaLayout.readUtf8(scriptFile)
                if (isPublishingOnlyScript(body)) {
                    publishingScriptNames += forgeRoot.relativize(scriptFile).toString().replace('\\', '/')
                    publishingScriptNames += scriptFile.fileName.toString()
                    false
                } else {
                    true
                }
            }
            val definedGradleProps = LinkedHashSet<String>()
            for (propsFile in listOf(project.resolve("gradle.properties"), forgeRoot.resolve("gradle.properties")).distinct()) {
                if (!Files.isRegularFile(propsFile)) continue
                for (rawLine in Forge1182JavaLayout.readUtf8(propsFile).lineSequence()) {
                    val trimmed = rawLine.trim()
                    if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) continue
                    val sep = trimmed.indexOfFirst { it == '=' || it == ':' }
                    if (sep > 0) definedGradleProps += trimmed.substring(0, sep).trim()
                }
            }
            val hasPropGuardRegex = Regex("""(?m)^\s*if\s*\(\s*(?:project\.)?hasProperty\s*\(\s*["']([^"']+)["']\s*\)\s*\)""")
            val activeLocalScriptTexts = localScripts.mapNotNull { scriptFile ->
                val text = Forge1182JavaLayout.readUtf8(scriptFile)
                val guard = hasPropGuardRegex.find(stripGradleComments(text))
                if (guard != null) {
                    val beforeGuard = stripGradleComments(text).substring(0, guard.range.first)
                    val propName = guard.groupValues[1]
                    if (propName !in definedGradleProps && "dependencies" !in beforeGuard) {
                        return@mapNotNull null
                    }
                }
                text
            }
            val combinedDepText = (listOf(before) + activeLocalScriptTexts).joinToString("\n")
            val stagedLibs = stageCandidateLibs(project, forgeRoot, apply, combinedDepText)
            val referencedLower = buildString {
                for (jf in Forge1182JavaLayout.javaFiles(forgeRoot)) {
                    append(stripGradleComments(Forge1182JavaLayout.readUtf8(jf)).lowercase()).append('\n')
                }
                for (rr in Forge1182JavaLayout.resourceRoots(forgeRoot)) {
                    val mt = rr.resolve("META-INF/mods.toml")
                    if (Files.isRegularFile(mt)) append(Forge1182JavaLayout.readUtf8(mt).lowercase()).append('\n')
                }
            }
            val libsDirJars = forgeRoot.resolve("libs").takeIf { Files.isDirectory(it) }?.let { dir ->
                Files.list(dir).use { s -> s.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".jar") }.sorted().toList() }
            }.orEmpty()
            val depAtLines = extractDependencyAtLines((stagedLibs.mapNotNull { it.artifactPath } + libsDirJars).distinct())
            val hasDependencyAt = depAtLines.isNotEmpty()
            if (hasDependencyAt) {
                val depAtRel = project.relativize(forgeRoot.resolve("gradle/dependency-accesstransformer.cfg"))
                val depAtFile = project.resolve(depAtRel)
                val depAtBody = depAtLines.joinToString("\n") + "\n"
                val beforeDepAt = if (Files.isRegularFile(depAtFile)) Files.readString(depAtFile, UTF_8) else ""
                if (depAtBody != beforeDepAt) {
                    changes += Change(depAtRel, 1, "Extract AccessTransformer entries from staged 1.19.2 dependency JARs",
                        "", "${depAtLines.size} AT entry(s)", Confidence.HIGH, RULE_ACCESS_TRANSFORMER)
                    if (apply) {
                        Files.createDirectories(depAtFile.parent)
                        Files.writeString(depAtFile, depAtBody, UTF_8)
                    }
                }
            }
            val localInsertedCoords = LinkedHashSet<String>()
            for (scriptFile in localScripts) {
                val scriptRel = project.relativize(scriptFile)
                val scriptBefore = Forge1182JavaLayout.readUtf8(scriptFile)
                val (scriptInserted, scriptAfter) = rewriteAppliedLocalScriptWithCoords(
                    source = scriptBefore,
                    stagedLibs = stagedLibs,
                    referencedLower = referencedLower,
                    hasTestSources = hasTestSources,
                )
                localInsertedCoords += scriptInserted
                if (scriptAfter != scriptBefore) {
                    changes += Change(scriptRel, 1, "Upgrade applied Gradle script for Forge 1.19.2 / Gradle 8",
                        "1.18.2 script", "1.19.2-$TARGET_FORGE_VERSION", Confidence.HIGH, RULE_GRADLE)
                    if (apply) Files.writeString(scriptFile, scriptAfter, UTF_8)
                }
            }
            var after = rewriteBuildGradle(
                source = before,
                hasMixinConfig = hasMixinConfig,
                atPaths = atPaths,
                stagedLibs = stagedLibs,
                mixinConfigs = mixinConfigs,
                hasMainModsToml = hasMainModsToml,
                usesCheckerQual = usesCheckerQual,
                projectRoot = forgeRoot,
                hasDependencyAt = hasDependencyAt,
                hasKotlinSources = hasKotlinSources,
                hasTestSources = hasTestSources,
                shadowSubprojects = commonShadowProjects.toList(),
                alreadyInsertedCoords = localInsertedCoords,
            )
            if (publishingScriptNames.isNotEmpty()) {
                after = stripAppliedScriptLines(after, publishingScriptNames)
            }
            if (after != before) {
                changes += Change(buildRel, 1, "Upgrade ForgeGradle build to Forge 1.19.2-43.5.0 / official mappings",
                    "1.18.2", "1.19.2-$TARGET_FORGE_VERSION", Confidence.HIGH, RULE_GRADLE)
                if (apply) Files.writeString(buildFile, after, UTF_8)
            }
        }

        val settingsRel = Path.of("settings.gradle")
        val settingsFile = project.resolve(settingsRel)
        if (!hasKtsBuildOnly && Files.isRegularFile(settingsFile)) {
            val before = Files.readString(settingsFile, UTF_8)
            val after = rewriteSettingsGradle(before, prunedPlatforms)
            if (after != before) {
                changes += Change(settingsRel, 1, "Update settings.gradle pluginManagement for ForgeGradle 6",
                    "settings.gradle", "ForgeGradle 6 repositories", Confidence.HIGH, RULE_GRADLE)
                if (apply) Files.writeString(settingsFile, after, UTF_8)
            }
        }

        val propDirs = listOf(project, forgeRoot).distinct()
        for (dir in propDirs) {
            for (propsName in listOf("gradle.properties", "build.properties")) {
                val propsFile = dir.resolve(propsName)
                if (Files.isRegularFile(propsFile)) {
                    val propsRel = project.relativize(propsFile)
                    val before = Files.readString(propsFile, UTF_8)
                    val after = rewriteProperties(before, depPropUpdates)
                    if (after != before) {
                        changes += Change(propsRel, 1, "Update $propsName Minecraft/Forge/mapping properties to 1.19.2",
                            "1.18.2", "1.19.2", Confidence.HIGH, RULE_PROPERTIES)
                        if (apply) Files.writeString(propsFile, after, UTF_8)
                    }
                }
            }
        }

        for (dir in propDirs) {
            val wrapperFile = dir.resolve("gradle/wrapper/gradle-wrapper.properties")
            if (Files.isRegularFile(wrapperFile)) {
                val wrapperRel = project.relativize(wrapperFile)
                val before = Files.readString(wrapperFile, UTF_8)
                val after = rewriteWrapperProperties(before)
                if (after != before) {
                    changes += Change(wrapperRel, 1, "Upgrade Gradle wrapper to 8.8 for ForgeGradle 6",
                        "wrapper", "gradle-8.8-bin.zip", Confidence.HIGH, RULE_WRAPPER)
                    if (apply) Files.writeString(wrapperFile, after, UTF_8)
                }
            }
        }

        for (root in resourceRoots) {
            val modsToml = root.resolve("META-INF/mods.toml")
            if (Files.isRegularFile(modsToml)) {
                val before = Forge1182JavaLayout.readUtf8(modsToml)
                val after = rewriteModsToml(before)
                if (after != before) {
                    changes += Change(project.relativize(modsToml), 1, "Update META-INF/mods.toml loader/minecraft/forge ranges for 1.19.2",
                        "1.18.2", "1.19.2", Confidence.HIGH, RULE_MODS_TOML)
                    if (apply) Files.writeString(modsToml, after, UTF_8)
                }
            }

            Files.walk(root).use { stream ->
                stream.filter { Files.isRegularFile(it) && isMixinConfigFileName(it.fileName.toString()) }
                    .sorted()
                    .forEach { mixinFile ->
                        val before = Forge1182JavaLayout.readUtf8(mixinFile)
                        val after = rewriteMixinConfig(before, defaultRefmapFor(mixinFile.fileName.toString()))
                        if (after != before) {
                            changes += Change(project.relativize(mixinFile), 1, "Update Mixin configuration for Forge 1.19.2 / Java 17",
                                "mixin config", "JAVA_17 / 0.8.5", Confidence.HIGH, RULE_MIXIN_CONFIG)
                            if (apply) Files.writeString(mixinFile, after, UTF_8)
                        }
                    }
            }
        }

        for (atPath in atPaths) {
            if (!Files.isRegularFile(atPath)) continue
            val before = Files.readString(atPath, UTF_8)
            val after = rewriteAccessTransformer(before)
            if (after != before) {
                changes += Change(project.relativize(atPath), 1, "Retarget AccessTransformer class and SRG entries to Forge 1.19.2",
                    "1.18.2 AT", "1.19.2 AT", Confidence.HIGH, RULE_ACCESS_TRANSFORMER)
                if (apply) Files.writeString(atPath, after, UTF_8)
            }
        }

        return PassResult(name, changes, errors, registeredRuleIds = registeredRuleIds)
    }

    private fun discoverAccessTransformers(project: Path, resourceRoots: List<Path>): List<Path> {
        val found = linkedSetOf<Path>()
        for (root in resourceRoots) {
            val metaInf = root.resolve("META-INF")
            if (Files.isDirectory(metaInf)) {
                Files.list(metaInf).use { stream ->
                    stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".cfg") && "accesstransformer" in it.fileName.toString().lowercase() }
                        .sorted()
                        .forEach { found.add(it) }
                }
            }
        }
        val buildFile = project.resolve("build.gradle")
        if (Files.isRegularFile(buildFile)) {
            val text = Files.readString(buildFile, UTF_8)
            val m = Regex("""accessTransformer\s*=\s*file\s*\(\s*['"]([^'"]+)['"]\s*\)""").find(text)
            if (m != null) {
                val p = project.resolve(m.groupValues[1]).normalize()
                if (Files.isRegularFile(p)) found.add(p)
            }
        }
        return found.toList()
    }

    internal data class StagedLib(
        val fileName: String,
        val moduleKey: String,
        val blankCoord: String,
        val matchTokens: Set<String> = emptySet(),
        val artifactPath: Path? = null,
        val sourceModule: String = "",
        val sourceGroup: String = "",
    )

    private fun boundedTokenInText(text: String, token: String): Boolean {
        if (token.isEmpty()) return false
        return Regex("""(?<![a-z0-9])${Regex.escape(token)}(?![a-z0-9])""").containsMatchIn(text)
    }

    private fun segmentBoundedTokenInText(text: String, token: String): Boolean {
        if (token.isEmpty()) return false
        return Regex("""(?<![a-z0-9._-])${Regex.escape(token)}(?![a-z0-9._-])""").containsMatchIn(text)
    }

    internal fun extractDependencyAtLines(jars: List<Path>): List<String> {
        val deduped = linkedMapOf<String, String>()
        for (jar in jars) {
            if (!Files.isRegularFile(jar)) continue
            runCatching {
                ZipFile(jar.toFile()).use { zf ->
                    val entry = zf.getEntry("META-INF/accesstransformer.cfg") ?: return@use
                    val text = zf.getInputStream(entry).bufferedReader(UTF_8).readText()
                    for (raw in text.lineSequence()) {
                        val trimmed = raw.trim()
                        if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
                        val parts = trimmed.substringBefore('#').trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }
                        if (parts.size < 2) continue
                        val modifier = parts[0]
                        val targetKey = parts.drop(1).joinToString(" ")
                        val prev = deduped[targetKey]
                        if (prev == null || (modifier.endsWith("-f") && !prev.substringBefore(' ').endsWith("-f"))) {
                            deduped[targetKey] = trimmed
                        }
                    }
                }
            }
        }
        return deduped.values.sorted()
    }

    internal data class MixinConfigSpec(val fileName: String, val refmap: String?, val hasMixins: Boolean = true)

    private fun isMixinConfigFileName(name: String): Boolean =
        name.endsWith(".mixins.json") ||
            name.endsWith(".mixin.json") ||
            (name.startsWith("mixins.") && name.endsWith(".json")) ||
            (name.startsWith("mixin.") && name.endsWith(".json"))

    private fun mixinConfigHasEntries(obj: JsonObject): Boolean =
        listOf("mixins", "client", "server").any { key -> (obj[key] as? JsonArray)?.isNotEmpty() == true }

    private fun discoverMixinConfigs(resourceRoots: List<Path>): List<MixinConfigSpec> {
        val found = mutableListOf<MixinConfigSpec>()
        for (root in resourceRoots) {
            Files.list(root).use { stream ->
                stream.filter { p ->
                    Files.isRegularFile(p) && isMixinConfigFileName(p.fileName.toString())
                }.sorted().forEach { p ->
                    val parsed = runCatching {
                        val cleaned = Files.readString(p, UTF_8).replace(Regex(""",(\s*[\]}])"""), "$1")
                        Json.parseToJsonElement(cleaned) as? JsonObject
                    }.getOrNull()
                    val refmap = (parsed?.get("refmap") as? JsonPrimitive)?.takeIf { it.isString }?.content
                    val hasMixins = parsed?.let { mixinConfigHasEntries(it) } ?: true
                    found += MixinConfigSpec(p.fileName.toString(), refmap, hasMixins)
                }
            }
        }
        return found
    }

    private fun normalizeVersionedPackage(pkg: String): String =
        pkg.trimEnd('.').split('.').joinToString(".") { seg -> seg.replace(Regex("""\d+[a-z]?$"""), "") }

    private fun jarExportedPackages(jarPath: Path): Set<String> = runCatching {
        val pkgs = LinkedHashSet<String>()
        ZipFile(jarPath.toFile()).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory) continue
                val name = entry.name
                if (!name.endsWith(".class") || name.startsWith("META-INF/")) continue
                val slashIdx = name.lastIndexOf('/')
                if (slashIdx > 0) pkgs += name.substring(0, slashIdx).replace('/', '.')
            }
        }
        pkgs
    }.getOrDefault(emptySet())

    private fun stageCandidateLibs(scanRoot: Path, forgeRoot: Path, apply: Boolean, buildText: String): List<StagedLib> {
        val staged = mutableListOf<StagedLib>()
        val candidates = sdkContext.verifiedCandidates
        if (candidates.isEmpty()) return staged
        val libsDir = forgeRoot.resolve("libs")
        val depLineRegex = Regex("""^\s*(?:(?:compile|runtime|implementation|api|compileOnly|runtimeOnly|shade|shadow|embed|jarJar|modImplementation|modCompileOnly|modCompileOnlyApi|modRuntimeOnly|modLocalRuntime|modApi|[A-Za-z_][A-Za-z0-9_]*(?:Implementation|CompileOnly|RuntimeOnly|Api))\b|def\s+[A-Za-z0-9_]+\s*=)""")
        val depText = stripGradleComments(buildText)
            .lineSequence()
            .filter { l -> depLineRegex.containsMatchIn(l) || "fg.deobf(" in l }
            .joinToString("\n")
        val lowerText = depText.lowercase()
        val lowerCompact = lowerText.replace("-", "").replace("_", "")
        val javaImports = LinkedHashSet<String>()
        val javaBodyTexts = mutableListOf<String>()
        val sourcePackages = LinkedHashSet<String>()
        val sourceClassFqns = LinkedHashSet<String>()
        val pkgRegex = Regex("""(?m)^\s*package\s+([A-Za-z0-9_.]+)\s*;""")
        val importRegex = Regex("""(?m)^\s*import\s+(?:static\s+)?([A-Za-z0-9_.]+)""")
        val importOrPkgLine = Regex("""(?m)^\s*(?:package|import)\b[^\r\n]*\r?\n?""")
        for (javaFile in Forge1182JavaLayout.javaFiles(scanRoot)) {
            val content = Forge1182JavaLayout.readUtf8(javaFile)
            val pkg = pkgRegex.find(content)?.groupValues?.get(1)
            if (!pkg.isNullOrBlank()) {
                sourcePackages += pkg
                sourceClassFqns += "$pkg.${javaFile.fileName.toString().removeSuffix(".java")}"
            }
            javaBodyTexts += importOrPkgLine.replace(content, "")
            for (m in importRegex.findAll(content)) javaImports += m.groupValues[1]
        }
        val externalImports = javaImports.filter { imp ->
            imp !in sourceClassFqns && imp.substringBeforeLast('.', "") !in sourcePackages
        }
        val curseMavenSlugs = Regex("""curse\.maven:([a-z0-9._-]+)-\d+:""")
            .findAll(lowerText)
            .map { it.groupValues[1] }
            .toSet()
        val curseMavenCompactSlugs = curseMavenSlugs.map { it.replace("-", "").replace("_", "") }.toSet()
        val mavenArtifacts = Regex("""['"]([a-z0-9._-]+):([a-z0-9._\$\{\}-]+)(?::[^'"]*)?['"]""")
            .findAll(lowerText)
            .filter { it.groupValues[1] != "curse.maven" }
            .map { it.groupValues[2] }
            .toSet()
        val mavenCompactArtifacts = mavenArtifacts.map { it.replace("-", "").replace("_", "") }.toSet()
        val stagedCandidates = linkedSetOf<com.modporter.dependencies.PinnedPortCandidate>()
        for (candidate in candidates) {
            val coord = candidate.entry.coordinate.lowercase()
            val module = candidate.entry.sourceModule.lowercase()
            val artifact = module.substringAfter(':')
            val stemArtifact = artifact.removeSuffix("-forge").removeSuffix("-1.18.2").removeSuffix("-1.19.2")
            val compactStem = stemArtifact.replace("-", "").replace("_", "")
            val sourceGroup = module.substringBefore(':', "")
            val gradleMatch = module in lowerText || coord in lowerText ||
                (sourceGroup.isNotEmpty() && "$sourceGroup:" in lowerText && compactStem.length >= 3 && compactStem in lowerCompact) ||
                (compactStem.length >= 6 && (
                    artifact in curseMavenSlugs || stemArtifact in curseMavenSlugs || compactStem in curseMavenCompactSlugs ||
                        artifact in mavenArtifacts || stemArtifact in mavenArtifacts || compactStem in mavenCompactArtifacts
                    ))
            val prefixMatch = if (gradleMatch) {
                false
            } else {
                val hasSplitPkg = sourcePackages.isNotEmpty() && jarExportedPackages(candidate.artifact).any { it in sourcePackages }
                if (hasSplitPkg) false else {
                    candidate.entry.packagePrefixes.any { pref ->
                        val cleanPref = pref.trimEnd('.')
                        val normPref = normalizeVersionedPackage(cleanPref)
                        val fqnRegex = Regex("""\b${Regex.escape(cleanPref)}\.[A-Za-z0-9_.]+""")
                        externalImports.any { imp ->
                            imp.startsWith("$cleanPref.") || imp == cleanPref ||
                                (normPref.length >= 6 && normalizeVersionedPackage(imp).startsWith("$normPref."))
                        } || javaBodyTexts.any { body ->
                            fqnRegex.findAll(body).any { m ->
                                val matchStr = m.value
                                matchStr !in sourceClassFqns && matchStr.substringBeforeLast('.', "") !in sourcePackages
                            }
                        }
                    }
                }
            }
            if (gradleMatch || prefixMatch) {
                stagedCandidates += candidate
            }
        }
        if (stagedCandidates.isNotEmpty()) {
            val modIdToCandidate = linkedMapOf<String, com.modporter.dependencies.PinnedPortCandidate>()
            for (cand in candidates) {
                for (mid in readJarModIds(cand.artifact)) {
                    modIdToCandidate.putIfAbsent(mid, cand)
                }
            }
            val queue = ArrayDeque(stagedCandidates)
            while (queue.isNotEmpty()) {
                val cur = queue.removeFirst()
                for (depModId in readJarMandatoryDepModIds(cur.artifact)) {
                    val depCand = modIdToCandidate[depModId] ?: continue
                    if (stagedCandidates.add(depCand)) {
                        queue += depCand
                    }
                }
            }
        }
        for (candidate in stagedCandidates) {
            val module = candidate.entry.sourceModule.lowercase()
            val artifact = module.substringAfter(':')
            val stemArtifact = artifact.removeSuffix("-forge").removeSuffix("-1.18.2").removeSuffix("-1.19.2")
            val compactStem = stemArtifact.replace("-", "").replace("_", "")
            val jarName = candidate.artifact.fileName.toString()
            val targetJar = libsDir.resolve(jarName)
            val stem = jarName.removeSuffix(".jar")
            val lastDash = stem.lastIndexOf('-')
            val blankCoord = if (lastDash > 0) {
                "blank:${stem.substring(0, lastDash)}:${stem.substring(lastDash + 1)}"
            } else {
                "blank:$stem:1.0.0"
            }
            val tokens = linkedSetOf<String>()
            tokens += artifact.replace("-", "").replace("_", "")
            if (compactStem.length >= 3) tokens += compactStem
            for (pref in candidate.entry.packagePrefixes) {
                val lastSeg = pref.trimEnd('.').substringAfterLast('.').lowercase().replace("-", "").replace("_", "")
                if (lastSeg.length >= 3) tokens += lastSeg
            }
            staged.add(StagedLib(jarName, artifact, blankCoord, tokens, candidate.artifact, module, module.substringBefore(':', "")))
            if (apply) {
                Files.createDirectories(libsDir)
                Files.copy(candidate.artifact, targetJar, StandardCopyOption.REPLACE_EXISTING)
            }
        }
        return staged
    }

    private fun readJarModIds(jarPath: Path): List<String> = runCatching {
        val out = mutableListOf<String>()
        ZipFile(jarPath.toFile()).use { zf ->
            val entry = zf.getEntry("META-INF/mods.toml") ?: return@use
            val toml = zf.getInputStream(entry).bufferedReader(UTF_8).readText()
            var inMods = false
            for (rawLine in toml.lines()) {
                val t = rawLine.substringBefore('#').trim()
                if (t.startsWith("[[")) {
                    inMods = t == "[[mods]]"
                } else if (inMods) {
                    Regex("""^modId\s*=\s*["']([^"']+)["']""").find(t)?.let {
                        val id = it.groupValues[1].trim().lowercase()
                        if (id.isNotEmpty() && id != "forge" && id != "minecraft") out += id
                    }
                }
            }
        }
        out
    }.getOrDefault(emptyList())

    private fun readJarMandatoryDepModIds(jarPath: Path): List<String> = runCatching {
        val out = mutableListOf<String>()
        ZipFile(jarPath.toFile()).use { zf ->
            val entry = zf.getEntry("META-INF/mods.toml") ?: return@use
            val toml = zf.getInputStream(entry).bufferedReader(UTF_8).readText()
            var curModId: String? = null
            var curMandatory = false
            var inDep = false
            fun flush() {
                if (inDep && curMandatory && curModId != null && curModId !in setOf("forge", "minecraft")) {
                    out += curModId!!
                }
            }
            for (rawLine in toml.lines()) {
                val t = rawLine.substringBefore('#').trim()
                if (t.startsWith("[[")) {
                    flush()
                    inDep = t.startsWith("[[dependencies.")
                    curModId = null
                    curMandatory = false
                } else if (inDep) {
                    Regex("""^modId\s*=\s*["']([^"']+)["']""").find(t)?.let { curModId = it.groupValues[1].trim().lowercase() }
                    Regex("""^mandatory\s*=\s*(true|false)""").find(t)?.let { curMandatory = it.groupValues[1] == "true" }
                }
            }
            flush()
        }
        out
    }.getOrDefault(emptyList())

    private fun collectAppliedLocalScripts(forgeRoot: Path, rootSource: String): List<Path> {
        val applyFromRegex = Regex("""(?m)^[ \t]*apply\s+from\s*:\s*['"]([^'"]+)['"]""")
        val visited = LinkedHashSet<Path>()
        val queue = ArrayDeque<String>()
        queue += rootSource
        while (queue.isNotEmpty()) {
            val content = queue.removeFirst()
            for (m in applyFromRegex.findAll(content)) {
                val target = m.groupValues[1].trim()
                if (target.startsWith("http://", ignoreCase = true) || target.startsWith("https://", ignoreCase = true)) continue
                if ("$" in target) continue
                val resolved = forgeRoot.resolve(target).normalize()
                if (!resolved.startsWith(forgeRoot) || !Files.isRegularFile(resolved)) continue
                if (visited.add(resolved)) {
                    queue += Forge1182JavaLayout.readUtf8(resolved)
                }
            }
        }
        return visited.toList()
    }

    private fun isPublishingOnlyScript(source: String): Boolean {
        val masked = SourceMask.mask(source)
        val hasMinecraftBlock = Regex("""(?m)^[ \t]*minecraft\s*\{""").containsMatchIn(masked)
        if (hasMinecraftBlock) return false
        val hasDependenciesBlock = Regex("""(?m)^[ \t]*dependencies\s*\{""").containsMatchIn(masked)
        if ("CurseGradle" in source ||
            "CurseGradlePlugin" in source ||
            "curseforgegradle" in source ||
            "com.modrinth.minotaur" in source ||
            Regex("""(?m)^[ \t]*(?:curseforge|modrinth)\s*\{""").containsMatchIn(masked)
        ) {
            return true
        }
        return !hasDependenciesBlock &&
            ("getExecOutput(['git'" in source || "['git', 'log'" in source || "['git', 'remote'" in source)
    }

    private fun stripAppliedScriptLines(source: String, scriptNames: Set<String>): String =
        source.replace(Regex("""(?m)^[ \t]*apply\s+from\s*:\s*['"]([^'"]+)['"][^\r\n]*\r?\n?""")) { m ->
            val target = m.groupValues[1].trim().replace('\\', '/')
            if (target in scriptNames || target.substringAfterLast('/') in scriptNames) "" else m.value
        }

    internal fun rewriteAppliedLocalScript(
        source: String,
        stagedLibs: List<StagedLib> = emptyList(),
        referencedLower: String = "",
        hasTestSources: Boolean = true,
    ): String = rewriteAppliedLocalScriptWithCoords(source, stagedLibs, referencedLower, hasTestSources).second

    private fun rewriteAppliedLocalScriptWithCoords(
        source: String,
        stagedLibs: List<StagedLib> = emptyList(),
        referencedLower: String = "",
        hasTestSources: Boolean = true,
    ): Pair<Set<String>, String> {
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        var text = rewriteCommonGradleSyntax(source, nl, hasKotlinSources = true)
        return if (stagedLibs.isNotEmpty() || referencedLower.isNotEmpty()) {
            val (inserted, rewritten) = rewriteDependencyLines(text, nl, stagedLibs, referencedLower, hasTestSources)
            inserted.keys to rewritten
        } else {
            emptySet<String>() to text
        }
    }

    private fun rewriteCommonGradleSyntax(source: String, nl: String, hasKotlinSources: Boolean): String {
        var text = source
        text = text.replace(Regex("""(?m)^[ \t]*apply\s+from\s*:\s*['"]https?://[^'"]+['"][^\r\n]*\r?\n?"""), "")
        text = text.replace(Regex("""(\bminecraftVersion\s*=\s*['"])1\.18(?:\.[0-9]+)?(['"])"""), "${'$'}1$TARGET_MC_VERSION${'$'}2")
        text = text.replace(Regex("""(\bforgeVersion\s*=\s*['"])(?:39|40)\.\d+\.\d+(['"])"""), "${'$'}1$TARGET_FORGE_VERSION${'$'}2")
        text = text.replace(Regex("""(\bmappingsChannel\s*=\s*['"])(?:official|parchment)(['"])"""), "${'$'}1official${'$'}2")
        text = text.replace(Regex("""(\bmappingsVersion\s*=\s*['"])[^'"]*1\.18[^'"]*(['"])"""), "${'$'}1$TARGET_MC_VERSION${'$'}2")

        text = text.replace(
            Regex("""classpath\s+(?:group\s*:\s*['"]net\.minecraftforge\.gradle['"]\s*,\s*name\s*:\s*['"]ForgeGradle['"]\s*,\s*version\s*:\s*(?:['"][^'"]+['"]|[A-Za-z0-9_.]+)(?:\s*,\s*changing\s*:\s*(?:true|false))?|['"]net\.minecraftforge\.gradle:ForgeGradle:[^'"]+['"](?:\s*,\s*changing\s*:\s*(?:true|false))?)"""),
            "classpath 'net.minecraftforge.gradle:ForgeGradle:6.0.54'"
        )
        text = text.replace(
            Regex("""id\s+['"]net\.minecraftforge\.gradle['"]\s+version\s+['"][^'"]+['"]"""),
            "id 'net.minecraftforge.gradle' version '6.0.54'"
        )
        text = text.replace(
            Regex("""id\s*\(?\s*['"]com\.github\.johnrengelman\.shadow['"]\s*\)?\s+version\s+['"][^'"]+['"]"""),
            "id 'com.github.johnrengelman.shadow' version '8.1.1'"
        )
        text = text.replace(
            Regex("""id\s*\(?\s*['"]org\.spongepowered\.mixin['"]\s*\)?\s+version\s+['"][^'"]+['"]"""),
            "id 'org.spongepowered.mixin' version '0.7.38'"
        )
        text = text.replace(
            Regex("""(['"])org\.eclipse\.jgit:org\.eclipse\.jgit:6\.1\.\+\1"""),
            "'org.eclipse.jgit:org.eclipse.jgit:6.1.0.202203080745-r'"
        )
        text = text.replace(
            Regex("""classpath\s+(?:group\s*:\s*['"]org\.spongepowered['"]\s*,\s*name\s*:\s*['"]mixingradle['"]\s*,\s*version\s*:\s*(?:['"][^'"]+['"]|[A-Za-z0-9_.]+)(?:\s*,\s*changing\s*:\s*(?:true|false))?|['"]org\.spongepowered:mixingradle:[^'"]+['"](?:\s*,\s*changing\s*:\s*(?:true|false))?)"""),
            "classpath 'org.spongepowered:mixingradle:0.7.38'"
        )
        text = text.replace(
            Regex("""url\s*=?\s*['"]https?://files\.minecraftforge\.net/maven/?['"]"""),
            "url = 'https://maven.minecraftforge.net/'"
        )
        text = text.replace(
            Regex("""(?m)^(?![ \t]*//)([^\r\n]*?\burl(?:\s*=\s*|\s*\(\s*|\s+)['"]http://[^'"]+['"][ \t]*\)?)(?![^\r\n]*allowInsecureProtocol)"""),
            "${'$'}1; allowInsecureProtocol = true"
        )
        text = text.replace(Regex("""(?m)^[ \t]*jcenter\(\)[ \t]*\r?\n?"""), "")
        text = text.replace(
            Regex("""(?m)^([ \t]*(?:username|password|token)\s*=\s*)(?:project\.)?property\s*\(\s*(['"][^'"]+['"])\s*\)"""),
            "${'$'}1(findProperty(${'$'}2) ?: '')",
        )
        if ("mavenCentral()" !in text) {
            text = text.replace(Regex("""(?m)^([ \t]*repositories\s*\{)"""), "${'$'}1${nl}    mavenCentral()")
        }

        if (!hasKotlinSources) {
            text = text.replace(Regex("""(?m)^[ \t]*id\s*\(?[ \t]*['"]org\.jetbrains\.kotlin\.[^'"]+['"][^\r\n]*\r?\n?"""), "")
            text = text.replace(Regex("""(?m)^[ \t]*apply\s+plugin\s*:\s*['"](?:kotlin|org\.jetbrains\.kotlin\.[^'"]+)['"][^\r\n]*\r?\n?"""), "")
            text = text.replace(Regex("""(?m)^[ \t]*plugins\s*\{\s*\}[ \t]*\r?\n?"""), "")
            text = text.replace(Regex("""(?m)^[ \t]*[A-Za-z0-9_.]+\.kotlin\.srcDirs[^\r\n]*\r?\n?"""), "")
            text = text.replace(Regex("""(?m)^[ \t]*(?:implementation|compileOnly|runtimeOnly|api)[ \t]*\(?[ \t]*['"]org\.jetbrains\.kotlin:kotlin-[^'"\r\n]+['"][^\r\n]*\r?\n?"""), "")
        }

        // Strip remote mod-publishing plugins & Parchment Librarian (requires online metadata when offline)
        text = text.replace(Regex("""(?m)^[ \t]*classpath\s+[^\r\n]*['"][^'"]*(?:com\.matthewprenger:CurseGradle|net\.darkhax\.curseforgegradle|com\.modrinth\.minotaur|org\.parchmentmc:librarian)[^'"]*['"][^\r\n]*\r?\n?"""), "")
        text = text.replace(Regex("""(?m)^[ \t]*classpath\s+[^\r\n]*\bgroup\s*:\s*['"](?:gradle\.plugin\.com\.matthewprenger|net\.darkhax\.curseforgegradle|com\.modrinth\.minotaur|org\.parchmentmc)['"][^\r\n]*\r?\n?"""), "")
        text = text.replace(Regex("""(?m)^[ \t]*apply\s+plugin\s*:\s*['"](?:com\.matthewprenger\.cursegradle|net\.darkhax\.curseforgegradle|com\.modrinth\.minotaur|org\.parchmentmc\.librarian\.forgegradle|maven)['"][^\r\n]*\r?\n?"""), "")
        text = text.replace(Regex("""(?m)^[ \t]*apply\s+plugin\s*:\s*(?:org\.parchmentmc\.librarian\.forgegradle\.LibrarianForgeGradlePlugin|com\.matthewprenger\.cursegradle\.CurseGradlePlugin)[^\r\n]*\r?\n?"""), "")
        text = text.replace(Regex("""(?m)^[ \t]*id\s*\(?[ \t]*['"](?:com\.matthewprenger\.cursegradle|net\.darkhax\.curseforgegradle|com\.modrinth\.minotaur|org\.parchmentmc\.librarian\.forgegradle|maven)['"][ \t]*\)?(?:\s+version\s+['"][^'"]+['"])?[^\r\n]*\r?\n?"""), "")
        text = text.replace(Regex("""(?m)^[ \t]*plugins\s*\{\s*\}[ \t]*\r?\n?"""), "")
        text = stripTopLevelBlock(text, "curseforge")
        text = stripTopLevelBlock(text, "modrinth")
        text = stripTopLevelBlock(text, "uploadArchives")

        text = text.replace(
            Regex("""(['"])org\.spongepowered:mixin:[^:'"]+:processor\1"""),
            "'org.spongepowered:mixin:0.8.5:processor'"
        )
        text = text.replace(
            Regex("""(?m)(\{[ \t]*)mappings\s+channel\s*:\s*(?:['"](?:official|parchment)['"]|[A-Za-z_][A-Za-z0-9_.]*)\s*,\s*version\s*:\s*[^\r\n]+?(?=[ \t]*\}[ \t]*\r?$)"""),
            "${'$'}1mappings channel: 'official', version: '$TARGET_MC_VERSION'"
        )
        text = text.replace(
            Regex("""(?m)^([ \t]*)mappings\s+channel\s*:\s*(?:['"](?:official|parchment)['"]|[A-Za-z_][A-Za-z0-9_.]*)\s*,\s*version\s*:\s*[^\r\n]+?(?=\r?$)"""),
            "${'$'}1mappings channel: 'official', version: '$TARGET_MC_VERSION'"
        )
        text = text.replace(
            Regex("""(?m)^([ \t]*minecraft[ \t]+)['"]net\.minecraftforge:forge:[^'"\r\n]*['"](?:\s*\+\s*[^\r\n]+)?[ \t]*(?=\r?$)"""),
            "${'$'}1'net.minecraftforge:forge:$TARGET_MC_VERSION-$TARGET_FORGE_VERSION'"
        )
        text = text.replace(
            Regex("""(['"])net\.minecraftforge:forge:1\.18(?:\.[0-9]+)?-[^'"]+\1"""),
            "'net.minecraftforge:forge:$TARGET_MC_VERSION-$TARGET_FORGE_VERSION'"
        )

        text = text.replace(
            Regex("""(?m)^([ \t]*)classifier(?:\s*=\s*|\s+)(['"][^'"]*['"])[ \t]*(?=\r?$)"""),
            "${'$'}1archiveClassifier.set(${'$'}2)"
        )
        text = text.replace(Regex("""\bsetClassifier\("""), "archiveClassifier.set(")
        text = text.replace(Regex("""(?m)^([ \t]*)archivesBaseName\s*=\s*([^\r\n]+)$"""), "${'$'}1base.archivesName = ${'$'}2")
        return text
    }

    private fun rewriteDependencyLines(
        text: String,
        nl: String,
        stagedLibs: List<StagedLib>,
        referencedLower: String,
        hasTestSources: Boolean,
    ): Pair<Map<String, Pair<Int, String>>, String> {
        val compactReferencedLower = referencedLower.replace("-", "").replace("_", "")
        val insertedLibEntries = LinkedHashMap<String, Pair<Int, String>>()
        val localDepVars = mutableMapOf<String, String>()
        val localDefRegex = Regex("""^\s*def\s+([A-Za-z_][A-Za-z0-9_]*)\s*=\s*['"]([^'"]+)['"]""")
        val bareArgRegex = Regex("""\b(?:fg\.deobf\s*\(\s*([A-Za-z_][A-Za-z0-9_]*)\s*\)|(?:implementation|compileOnly|runtimeOnly|api|shade|shadow|embed|jarJar)\s+([A-Za-z_][A-Za-z0-9_]*)\s*$)""")
        val outLines = mutableListOf<String>()
        val companionApCoords = setOf("org.reflections:reflections", "com.google.code.gson:gson", "com.google.guava:guava")
        val apLines = text.lines().map { it.trim() }.filter { it.startsWith("annotationProcessor") && "org.spongepowered:mixin" !in it.lowercase() }
        val staleApLines = apLines.filter { line ->
            val low = line.lowercase()
            "1.18" in low || stagedLibs.any { lib ->
                (lib.sourceModule.isNotEmpty() && lib.sourceModule in low) ||
                    (lib.sourceGroup.isNotEmpty() && "${lib.sourceGroup}:" in low)
            }
        }
        val hasOtherNonCompanionAp = apLines.any { line ->
            line !in staleApLines && companionApCoords.none { it in line.lowercase() }
        }
        val pruneStale118Ap = staleApLines.isNotEmpty() && !hasOtherNonCompanionAp
        var commentDepth = 0
        for (line in text.lines()) {
            val trimmed = line.trim()
            if (commentDepth > 0) {
                val indent = line.takeWhile { it == ' ' || it == '\t' }
                outLines += "${indent}// $trimmed"
                commentDepth += line.count { it == '{' } - line.count { it == '}' }
                if (commentDepth < 0) commentDepth = 0
                continue
            }
            if (pruneStale118Ap && trimmed.startsWith("annotationProcessor") && "org.spongepowered:mixin" !in trimmed.lowercase()) {
                val indent = line.takeWhile { it == ' ' || it == '\t' }
                outLines += "${indent}// 1.18.2 annotationProcessor omitted: $trimmed"
                continue
            }
            localDefRegex.find(trimmed)?.let { dm ->
                val vName = dm.groupValues[1]
                val vVal = dm.groupValues[2]
                if (':' in vVal) localDepVars[vName] = vVal
            }
            val depConfigMatch = Regex("""^(implementation|compileOnly|runtimeOnly|api|shade|shadow|embed|jarJar|testCompileOnly|testImplementation|testRuntimeOnly|[A-Za-z_][A-Za-z0-9_]*(?:Implementation|CompileOnly|RuntimeOnly|Api|Dependencies))\b""").find(trimmed)
            val depConfig = depConfigMatch?.groupValues?.get(1) ?: "implementation"
            val isBundleConfig = depConfig in setOf("shade", "shadow", "embed", "jarJar")
            val expandedTrimmed = if (depConfigMatch != null) {
                bareArgRegex.find(trimmed)?.let { bm ->
                    val vName = bm.groupValues[1].ifEmpty { bm.groupValues[2] }
                    localDepVars[vName]?.let { vVal -> trimmed.replace(Regex("""\b${Regex.escape(vName)}\b"""), Regex.escapeReplacement("'$vVal'")) }
                } ?: trimmed
            } else trimmed
            val trimmedLower = expandedTrimmed.lowercase()
            val compactLine = trimmedLower.replace("-", "").replace("_", "")
            val lineWords = if (depConfigMatch != null) {
                Regex("""[a-z0-9]{7,}""").findAll(compactLine).map { it.value }.toList()
            } else emptyList()
            val isCurseMaven = "curse.maven:" in trimmedLower
            val matched = if (depConfigMatch != null) {
                stagedLibs.firstOrNull { lib ->
                    lib.sourceModule.isNotEmpty() && lib.sourceModule in trimmedLower
                } ?: stagedLibs.firstOrNull { lib ->
                    if (lib.sourceGroup.isEmpty()) return@firstOrNull false
                    val groupPrefix = "${lib.sourceGroup}:"
                    val groupIdx = trimmedLower.indexOf(groupPrefix)
                    if (groupIdx < 0) return@firstOrNull false
                    val afterGroup = trimmedLower.substring(groupIdx + groupPrefix.length).replace("-", "").replace("_", "")
                    lib.matchTokens.any { tok -> tok.length >= 3 && tok in afterGroup }
                } ?: if (isCurseMaven) {
                    val cm = Regex("""curse\.maven:([a-z0-9._-]+)-\d+:""").find(trimmedLower)
                    val slug = cm?.groupValues?.get(1)?.replace("-", "")?.replace("_", "").orEmpty()
                    if (slug.length >= 3 && (slug.length >= 6 || slug in compactReferencedLower)) {
                        stagedLibs.firstOrNull { lib ->
                            slug in lib.matchTokens ||
                                (slug.length >= 7 && lib.matchTokens.any { tok -> tok.length >= 7 && editDistanceAtMostOne(slug, tok) })
                        }
                    } else null
                } else {
                    stagedLibs.firstOrNull { lib ->
                        lib.moduleKey != "staged" && (
                            (lib.moduleKey.length >= 6 && segmentBoundedTokenInText(trimmedLower, lib.moduleKey)) ||
                                lib.matchTokens.any { tok ->
                                    (tok.length >= 6 && segmentBoundedTokenInText(compactLine, tok)) ||
                                        (tok.length >= 7 && lineWords.any { w -> editDistanceAtMostOne(w, tok) })
                                }
                            )
                    }
                }
            } else null
            if (matched != null) {
                val indent = line.takeWhile { it == ' ' || it == '\t' }
                val braceDelta = line.count { it == '{' } - line.count { it == '}' }
                if (braceDelta > 0) commentDepth = braceDelta
                if (isBundleConfig) {
                    val renderedDep = if ("fg.deobf" in trimmedLower) "fg.deobf('${matched.blankCoord}')" else "'${matched.blankCoord}'"
                    outLines += "${indent}$depConfig $renderedDep"
                } else {
                    val prev = insertedLibEntries[matched.blankCoord]
                    if (prev == null) {
                        val lineText = if (braceDelta > 0) {
                            "${indent}$depConfig fg.deobf('${matched.blankCoord}') // replaced ${trimmed.substringBefore('{').trim()}"
                        } else {
                            "${indent}$depConfig fg.deobf('${matched.blankCoord}')"
                        }
                        outLines += lineText
                        insertedLibEntries[matched.blankCoord] = outLines.lastIndex to depConfig
                    } else {
                        val (prevIdx, prevConfig) = prev
                        if (prevConfig != depConfig &&
                            prevConfig in setOf("compileOnly", "runtimeOnly") &&
                            depConfig in setOf("compileOnly", "runtimeOnly", "implementation", "api")
                        ) {
                            outLines[prevIdx] = outLines[prevIdx].replaceFirst(Regex("""^([ \t]*)${Regex.escape(prevConfig)}\b"""), "${'$'}1implementation")
                            insertedLibEntries[matched.blankCoord] = prevIdx to "implementation"
                        }
                        outLines += "${indent}// replaced by staged 1.19.2 lib: $trimmed"
                    }
                }
            } else if (!hasTestSources && depConfigMatch != null && depConfig in setOf("testImplementation", "testCompileOnly", "testRuntimeOnly")) {
                val indent = line.takeWhile { it == ' ' || it == '\t' }
                val braceDelta = line.count { it == '{' } - line.count { it == '}' }
                if (braceDelta > 0) commentDepth = braceDelta
                outLines += "${indent}// unused test dependency omitted (no src/test): $trimmed"
            } else if (depConfigMatch != null && referencedLower.isNotEmpty() && "fg.deobf(" in trimmedLower &&
                ("1.18" in trimmedLower || depConfig == "runtimeOnly" || "\${" in trimmedLower || "curse.maven:" in trimmedLower)
            ) {
                val coordMatch = Regex("""['"]([A-Za-z0-9._-]+:[A-Za-z0-9._\$\{\}-]+:[^'"]+)['"]""").find(expandedTrimmed)
                val depCoord = coordMatch?.groupValues?.get(1)?.lowercase()
                val depGroup = depCoord?.substringBefore(':')
                val isUnreferencedCurseMod = if (depGroup == "curse.maven") {
                    val artifact = depCoord.substringAfter(':').substringBefore(':')
                    val slug = artifact.replace(Regex("""-\d+$"""), "").replace("-", "").replace("_", "")
                    slug.length >= 3 && slug !in compactReferencedLower
                } else false
                val isUnreferencedDevMod = isUnreferencedCurseMod || (
                    depGroup != null &&
                        '.' in depGroup &&
                        depGroup !in setOf("blank", "net.minecraftforge", "net.minecraft", "curse.maven") &&
                        depGroup !in referencedLower
                    )
                if (isUnreferencedDevMod) {
                    val indent = line.takeWhile { it == ' ' || it == '\t' }
                    outLines += "${indent}// unreferenced dev dependency omitted: $trimmed"
                } else {
                    outLines += line
                }
            } else {
                outLines += line
            }
        }
        return insertedLibEntries to outLines.joinToString(nl)
    }

    internal fun rewriteBuildGradle(
        source: String,
        hasMixinConfig: Boolean,
        atPaths: List<Path>,
        stagedLibs: List<StagedLib> = emptyList(),
        @Suppress("UNUSED_PARAMETER") mixinConfigs: List<MixinConfigSpec> = emptyList(),
        @Suppress("UNUSED_PARAMETER") hasMainModsToml: Boolean = true,
        @Suppress("UNUSED_PARAMETER") usesCheckerQual: Boolean = false,
        projectRoot: Path? = null,
        hasDependencyAt: Boolean = false,
        hasKotlinSources: Boolean = true,
        hasTestSources: Boolean = true,
        shadowSubprojects: List<String> = emptyList(),
        alreadyInsertedCoords: Set<String> = emptySet(),
    ): String {
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        var text = rewriteCommonGradleSyntax(source, nl, hasKotlinSources)
        if ("JavaLanguageVersion.of(" !in text) {
            text = text.replace(
                Regex("""(?m)^([ \t]*minecraft\s*\{)"""),
                "java.toolchain.languageVersion = JavaLanguageVersion.of(17)${nl}${nl}${'$'}1"
            )
        }
        if ("reobfJar" !in text && ("jar" in text || "net.minecraftforge.gradle" in text)) {
            text += "${nl}jar.finalizedBy('reobfJar')${nl}"
        }

        val referencedLower = if (projectRoot != null) {
            buildString {
                for (jf in Forge1182JavaLayout.javaFiles(projectRoot)) {
                    append(stripGradleComments(Forge1182JavaLayout.readUtf8(jf)).lowercase()).append('\n')
                }
                for (rr in Forge1182JavaLayout.resourceRoots(projectRoot)) {
                    val mt = rr.resolve("META-INF/mods.toml")
                    if (Files.isRegularFile(mt)) append(Forge1182JavaLayout.readUtf8(mt).lowercase()).append('\n')
                }
            }
        } else ""

        if (stagedLibs.isNotEmpty() || referencedLower.isNotEmpty()) {
            val (insertedLibEntries, rewritten) = rewriteDependencyLines(text, nl, stagedLibs, referencedLower, hasTestSources)
            text = rewritten
            if (stagedLibs.isNotEmpty()) {
                val topLevelRepos = Regex("""(?m)^repositories\s*\{""")
                val hasTopLevelFlatDir = Regex("""(?ms)\bflatDir\s*\{[^}]*['"]libs['"]""").containsMatchIn(SourceMask.mask(text))
                if (!hasTopLevelFlatDir) {
                    if (topLevelRepos.containsMatchIn(text)) {
                        text = text.replaceFirst(topLevelRepos, "repositories {${nl}    flatDir { dir 'libs' }")
                    } else {
                        text += "${nl}repositories { flatDir { dir 'libs' } }${nl}"
                    }
                }
                val missingCoords = stagedLibs.filter {
                    it.blankCoord !in insertedLibEntries && it.blankCoord !in alreadyInsertedCoords && it.moduleKey != "staged"
                }
                if (missingCoords.isNotEmpty()) {
                    val extraDeps = missingCoords.joinToString(nl) { "    implementation fg.deobf('${it.blankCoord}')" }
                    text += "${nl}dependencies {${nl}$extraDeps${nl}}${nl}"
                } else if (stagedLibs.any { it.moduleKey == "staged" } && !Regex("""fileTree\s*\([^)]*['"]libs['"]""").containsMatchIn(SourceMask.mask(text))) {
                    text += "${nl}dependencies { implementation fileTree(dir: 'libs', include: ['*.jar']) }${nl}"
                }
            }
        }

        val hasMixinPlugin = Regex("""\borg\.spongepowered\.mixin\b|\bmixingradle\b""").containsMatchIn(stripGradleComments(text))
        if (hasMixinConfig && hasMixinPlugin && "org.spongepowered:mixin" !in text) {
            text += "${nl}dependencies { annotationProcessor 'org.spongepowered:mixin:0.8.5:processor' }${nl}"
        }
        if (atPaths.isNotEmpty() && !Regex("""(?m)^[ \t]*accessTransformer\s*=""").containsMatchIn(SourceMask.mask(text))) {
            text = text.replace(
                Regex("""(?m)^([ \t]*mappings\s+channel:.*)$"""),
                "${'$'}1${nl}    accessTransformer = file('src/main/resources/META-INF/accesstransformer.cfg')"
            )
        }
        if (projectRoot != null) {
            text = text.replace(Regex("""(?m)^([ \t]*)(accessTransformer\s*=\s*file\s*\(\s*['"]([^'"]+)['"]\s*\))[^\r\n]*$""")) { m ->
                val indent = m.groupValues[1]
                val rawStmt = m.groupValues[0].trim()
                val rel = m.groupValues[3].trim()
                if ("$" in rel) m.value else {
                    val resolved = projectRoot.resolve(rel).normalize()
                    if (Files.isRegularFile(resolved)) m.value
                    else "${indent}// missing accessTransformer omitted: $rawStmt"
                }
            }
        }
        if ("options.encoding" !in text) {
            text += "${nl}tasks.withType(JavaCompile).configureEach { options.encoding = 'UTF-8' }${nl}"
        }
        val maskedNow = SourceMask.mask(text)
        if ("processResources" in maskedNow && "duplicatesStrategy" !in maskedNow) {
            text += "${nl}tasks.withType(org.gradle.language.jvm.tasks.ProcessResources).configureEach { duplicatesStrategy = DuplicatesStrategy.INCLUDE }${nl}"
        }
        if (hasDependencyAt && "dependency-accesstransformer.cfg" !in text) {
            text += "${nl}minecraft {${nl}    accessTransformers.from(file('gradle/dependency-accesstransformer.cfg'))${nl}}${nl}"
        }
        for (sp in shadowSubprojects) {
            if (sp in text && "tasks.named('shadowJar')" !in text) {
                text += "${nl}tasks.named('jar') {${nl}" +
                    "    dependsOn(project('$sp').tasks.named('shadowJar'))${nl}" +
                    "    from({ zipTree(project('$sp').tasks.named('shadowJar').get().archiveFile.get().asFile) }) {${nl}" +
                    "        exclude 'META-INF/MANIFEST.MF', 'META-INF/*.SF', 'META-INF/*.DSA', 'META-INF/*.RSA'${nl}" +
                    "    }${nl}" +
                    "}${nl}"
            }
        }
        return text
    }

    private fun stripTopLevelBlock(source: String, blockName: String): String {
        var text = source
        val headerRegex = Regex("""(?m)^[ \t]*${Regex.escape(blockName)}\s*\{""")
        while (true) {
            val masked = SourceMask.mask(text)
            var depth = 0
            var idx = 0
            var removed = false
            for (m in headerRegex.findAll(masked)) {
                val startIdx = m.range.first
                while (idx < startIdx) {
                    when (masked[idx]) {
                        '{' -> depth++
                        '}' -> if (depth > 0) depth--
                    }
                    idx++
                }
                if (depth != 0) continue
                var blockDepth = 0
                var pos = m.range.last
                while (pos < masked.length) {
                    when (masked[pos]) {
                        '{' -> blockDepth++
                        '}' -> {
                            blockDepth--
                            if (blockDepth == 0) {
                                pos++
                                break
                            }
                        }
                    }
                    pos++
                }
                if (blockDepth != 0 || pos <= startIdx) continue
                while (pos < text.length && (text[pos] == ' ' || text[pos] == '\t')) pos++
                if (pos < text.length && text[pos] == '\r') pos++
                if (pos < text.length && text[pos] == '\n') pos++
                text = text.substring(0, startIdx) + text.substring(pos)
                removed = true
                break
            }
            if (!removed) break
        }
        return text
    }

    private fun editDistanceAtMostOne(a: String, b: String): Boolean {
        if (a == b) return true
        if (kotlin.math.abs(a.length - b.length) > 1) return false
        var i = 0; var j = 0; var edits = 0
        while (i < a.length && j < b.length) {
            if (a[i] == b[j]) { i++; j++ } else {
                if (++edits > 1) return false
                if (a.length > b.length) i++ else if (b.length > a.length) j++ else { i++; j++ }
            }
        }
        return edits + (a.length - i) + (b.length - j) <= 1
    }

    internal fun rewriteMultiModuleRootBuildGradle(source: String, prunedPlatforms: List<String> = emptyList()): String {
        var text = source
        text = text.replace(Regex("""(?m)^[ \t]*apply\s+plugin\s*:\s*['"]maven['"][^\r\n]*\r?\n?"""), "")
        text = text.replace(Regex("""(\bversion\s*=\s*["'])1\.18(?:\.[0-9]+)?(-[^"'\r\n]+["'])"""), "${'$'}1$TARGET_MC_VERSION${'$'}2")
        if (prunedPlatforms.isNotEmpty()) {
            val prunedPatterns = prunedPlatforms.flatMap { sp ->
                val bare = sp.trimStart(':')
                listOf("':$bare:", "'$bare:", "\":$bare:", "\"$bare:")
            }
            text = text.replace(Regex("""(?m)^([ \t]*dependsOn\b[^\r\n]*)$""")) { m ->
                val rawLine = m.groupValues[1]
                val items = Regex("""(['"])([^'"]+)\1""").findAll(rawLine)
                    .map { it.groupValues[2] }
                    .filterNot { item -> prunedPlatforms.any { sp -> item == "$sp:build" || item.startsWith("$sp:") || item.startsWith("${sp.trimStart(':')}:") } }
                    .toList()
                val indent = rawLine.takeWhile { it == ' ' || it == '\t' }
                if (prunedPatterns.none { it in rawLine }) rawLine
                else if (items.isEmpty()) "${indent}// ${rawLine.trimStart()}"
                else "${indent}dependsOn ${items.joinToString(", ") { "'$it'" }}"
            }
        }
        return text
    }

    internal fun rewriteCommonSubprojectBuildGradle(source: String): String {
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        var text = source.replace(Regex("""(?m)^[ \t]*jcenter\(\)[ \t]*\r?\n?"""), "")
        if ("sourceCompatibility" !in text && "JavaLanguageVersion" !in text) {
            text += "${nl}java {${nl}    sourceCompatibility = JavaVersion.VERSION_17${nl}    targetCompatibility = JavaVersion.VERSION_17${nl}}${nl}"
        }
        if ("options.encoding" !in text) {
            text += "${nl}tasks.withType(JavaCompile).configureEach { options.encoding = 'UTF-8' }${nl}"
        }
        return text
    }

    internal fun rewriteSettingsGradle(source: String, prunedPlatforms: List<String> = emptyList()): String {
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        var text = source.replace(
            Regex("""url\s*=?\s*['"]https?://files\.minecraftforge\.net/maven/?['"]"""),
            "url = 'https://maven.minecraftforge.net/'"
        )
        if (prunedPlatforms.isNotEmpty()) {
            val prunedBare = prunedPlatforms.map { it.trimStart(':') }.toSet()
            val out = mutableListOf<String>()
            for (line in text.lines()) {
                val trimmed = line.trim()
                if (trimmed.startsWith("include ") || trimmed.startsWith("include(")) {
                    val quotedItems = Regex("""(['"])([^'"]+)\1""").findAll(trimmed).map { it.groupValues[0] to it.groupValues[2].trimStart(':') }.toList()
                    val hasPruned = quotedItems.any { it.second in prunedBare }
                    if (hasPruned) {
                        val remaining = quotedItems.filter { it.second !in prunedBare }.map { it.first }
                        if (remaining.isNotEmpty()) {
                            val indent = line.takeWhile { it == ' ' || it == '\t' }
                            out += "${indent}include ${remaining.joinToString(", ")}"
                        }
                        continue
                    }
                } else if (trimmed.startsWith("findProject(") && prunedBare.any { "':$it'" in trimmed || "\":$it\"" in trimmed || "'$it'" in trimmed }) {
                    val indent = line.takeWhile { it == ' ' || it == '\t' }
                    out += "${indent}// $trimmed"
                    continue
                }
                out += line
            }
            text = out.joinToString(nl)
        }
        if ("pluginManagement" !in text) {
            text = """
                |pluginManagement {
                |    repositories {
                |        gradlePluginPortal()
                |        maven { url = 'https://maven.minecraftforge.net/' }
                |        maven { url = 'https://repo.spongepowered.org/repository/maven-public/' }
                |    }
                |}
            """.trimMargin().replace("\n", nl) + nl + nl + text
        } else if ("maven.minecraftforge.net" !in text) {
            text = text.replace(
                Regex("""(?m)^([ \t]*repositories\s*\{)"""),
                "${'$'}1${nl}        maven { url = 'https://maven.minecraftforge.net/' }"
            )
        }
        return text
    }

    private fun defaultRefmapFor(fileName: String): String {
        val base = fileName
            .removeSuffix(".mixins.json")
            .removeSuffix(".mixin.json")
            .removePrefix("mixins.")
            .removePrefix("mixin.")
            .removeSuffix(".json")
            .ifEmpty { "mod" }
        return "$base.refmap.json"
    }

    private data class KotlinBuildConfigSpec(val packageName: String, val fields: List<Triple<String, String, String>>)

    private fun parsePropertiesInto(text: String, out: MutableMap<String, String>) {
        for (rawLine in text.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) continue
            val sep = trimmed.indexOfFirst { it == '=' || it == ':' }
            if (sep > 0) out[trimmed.substring(0, sep).trim()] = trimmed.substring(sep + 1).trim()
        }
    }

    private fun interpolateKotlinTemplate(raw: String, props: Map<String, String>): String {
        val unescaped = raw.replace("\\\"", "\"").replace("\\$", "$")
        return unescaped
            .replace(Regex("""\$\{([A-Za-z_][A-Za-z0-9_.]*)\}""")) { m -> props[m.groupValues[1]] ?: m.value }
            .replace(Regex("""\$([A-Za-z_][A-Za-z0-9_]*)""")) { m -> props[m.groupValues[1]] ?: m.value }
    }

    private fun parseKotlinBuildConfig(ktsSource: String, props: Map<String, String>): KotlinBuildConfigSpec? {
        val blockStart = Regex("""(?m)^\s*buildConfig\s*\{""").find(ktsSource) ?: return null
        var depth = 0
        var end = blockStart.range.last
        for (i in blockStart.range.last until ktsSource.length) {
            when (ktsSource[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) { end = i; break }
                }
            }
        }
        if (depth != 0) return null
        val body = ktsSource.substring(blockStart.range.last + 1, end)
        val pkgRaw = Regex("""packageName\s*\(\s*"((?:\\.|[^"\\])*)"\s*\)""").find(body)?.groupValues?.get(1) ?: return null
        val pkgName = interpolateKotlinTemplate(pkgRaw, props).trim()
        if (pkgName.isEmpty()) return null
        val fields = mutableListOf<Triple<String, String, String>>()
        val fieldRegex = Regex("""buildConfigField\s*\(\s*"((?:\\.|[^"\\])*)"\s*,\s*"((?:\\.|[^"\\])*)"\s*,\s*"((?:\\.|[^"\\])*)"\s*\)""")
        for (m in fieldRegex.findAll(body)) {
            val type = interpolateKotlinTemplate(m.groupValues[1], props).trim()
            val name = interpolateKotlinTemplate(m.groupValues[2], props).trim()
            val value = interpolateKotlinTemplate(m.groupValues[3], props).trim()
            if (type.isNotEmpty() && name.isNotEmpty()) fields += Triple(type, name, value)
        }
        return if (fields.isEmpty()) null else KotlinBuildConfigSpec(pkgName, fields)
    }

    private fun renderBuildConfigJava(spec: KotlinBuildConfigSpec): String = buildString {
        appendLine("package ${spec.packageName};")
        appendLine()
        appendLine("public final class BuildConfig {")
        appendLine("    private BuildConfig() {}")
        for ((type, name, value) in spec.fields) {
            appendLine("    public static final $type $name = $value;")
        }
        appendLine("}")
    }

    private fun escapeGroovySingleQuote(value: String): String =
        value.replace("\\", "\\\\").replace("'", "\\'")

    private fun resolveKotlinSettingsRootName(settingsKts: String, props: Map<String, String>): String? {
        val localVals = LinkedHashMap<String, String>(props)
        val extraGetRegex = Regex("""(?m)^\s*val\s+([A-Za-z_][A-Za-z0-9_]*)\s*=\s*extra\.get\("([^"]+)"\)\.toString\(\)(?:\.replace\("([^"]*)"\s*,\s*"([^"]*)"\))?""")
        for (m in extraGetRegex.findAll(settingsKts)) {
            val varName = m.groupValues[1]
            val propName = m.groupValues[2]
            val baseVal = props[propName] ?: continue
            localVals[varName] = if (m.groupValues[3].isNotEmpty() || ".replace(" in m.value) {
                baseVal.replace(m.groupValues[3], m.groupValues[4])
            } else baseVal
        }
        val rootAssign = Regex("""(?m)^\s*rootProject\.name\s*=\s*"((?:\\.|[^"\\])*)"""").find(settingsKts) ?: return null
        return interpolateKotlinTemplate(rootAssign.groupValues[1], localVals).trim().takeIf { it.isNotEmpty() }
    }

    private fun generateGroovyBuildFromKotlinDsl(
        ktsSource: String,
        effectiveProps: Map<String, String>,
        forgeRoot: Path,
        stagedLibs: List<StagedLib>,
        mixinConfigs: List<MixinConfigSpec>,
        atPaths: List<Path>,
        hasDependencyAt: Boolean,
    ): String {
        val hasMixin = mixinConfigs.isNotEmpty()
        val versionRaw = Regex("""(?m)^\s*version\s*=\s*"((?:\\.|[^"\\])*)"""").find(ktsSource)?.groupValues?.get(1)
        val groupRaw = Regex("""(?m)^\s*group\s*=\s*"((?:\\.|[^"\\])*)"""").find(ktsSource)?.groupValues?.get(1)
        val archivesRaw = Regex("""(?m)^\s*archivesName\.set\s*\(\s*(?:"((?:\\.|[^"\\])*)"|([A-Za-z_][A-Za-z0-9_]*))\s*\)""").find(ktsSource)
        val versionVal = versionRaw?.let { interpolateKotlinTemplate(it, effectiveProps) }
            ?: effectiveProps["modVersion"] ?: effectiveProps["mod_version"] ?: "1.0.0"
        val groupVal = groupRaw?.let { interpolateKotlinTemplate(it, effectiveProps) }
            ?: effectiveProps["modGroup"] ?: effectiveProps["mod_group"] ?: effectiveProps["modBase"] ?: "com.example"
        val archivesVal = when {
            archivesRaw == null -> effectiveProps["modId"] ?: effectiveProps["mod_id"] ?: forgeRoot.fileName.toString()
            archivesRaw.groupValues[1].isNotEmpty() -> interpolateKotlinTemplate(archivesRaw.groupValues[1], effectiveProps)
            else -> effectiveProps[archivesRaw.groupValues[2]] ?: archivesRaw.groupValues[2]
        }
        val specTitle = effectiveProps["modName"] ?: effectiveProps["mod_name"] ?: archivesVal
        val specVendor = effectiveProps["modAuthor"] ?: effectiveProps["mod_author"] ?: "unknown"
        val implVersion = effectiveProps["modVersion"] ?: effectiveProps["mod_version"] ?: versionVal
        val safeIdentKey = Regex("""^[A-Za-z_][A-Za-z0-9_]*$""")
        val resourceProps = effectiveProps.filterKeys { safeIdentKey.matches(it) }
        return buildString {
            appendLine("buildscript {")
            appendLine("    repositories {")
            appendLine("        maven { url = 'https://maven.minecraftforge.net/' }")
            appendLine("        maven { url = 'https://repo.spongepowered.org/repository/maven-public/' }")
            appendLine("        mavenCentral()")
            appendLine("    }")
            appendLine("    dependencies {")
            appendLine("        classpath 'net.minecraftforge.gradle:ForgeGradle:6.0.54'")
            if (hasMixin) appendLine("        classpath 'org.spongepowered:mixingradle:0.7.38'")
            appendLine("    }")
            appendLine("}")
            appendLine()
            appendLine("apply plugin: 'java'")
            appendLine("apply plugin: 'eclipse'")
            appendLine("apply plugin: 'net.minecraftforge.gradle'")
            if (hasMixin) appendLine("apply plugin: 'org.spongepowered.mixin'")
            appendLine()
            appendLine("version = '${escapeGroovySingleQuote(versionVal)}'")
            appendLine("group = '${escapeGroovySingleQuote(groupVal)}'")
            appendLine("base.archivesName = '${escapeGroovySingleQuote(archivesVal)}'")
            appendLine("java.toolchain.languageVersion = JavaLanguageVersion.of(17)")
            appendLine()
            if (Files.isDirectory(forgeRoot.resolve("src/generated/resources"))) {
                appendLine("sourceSets.main.resources { srcDir 'src/generated/resources' }")
                appendLine()
            }
            appendLine("minecraft {")
            appendLine("    mappings channel: 'official', version: '$TARGET_MC_VERSION'")
            if (atPaths.isNotEmpty()) {
                val atRel = forgeRoot.relativize(atPaths.first()).toString().replace('\\', '/')
                appendLine("    accessTransformer = file('${escapeGroovySingleQuote(atRel)}')")
            }
            if (hasDependencyAt) {
                appendLine("    accessTransformers.from(file('gradle/dependency-accesstransformer.cfg'))")
            }
            appendLine("}")
            appendLine()
            if (hasMixin) {
                appendLine("mixin {")
                for (spec in mixinConfigs) {
                    if (spec.hasMixins) {
                        val refmap = spec.refmap ?: defaultRefmapFor(spec.fileName)
                        appendLine("    add sourceSets.main, '${escapeGroovySingleQuote(refmap)}'")
                    }
                    appendLine("    config '${escapeGroovySingleQuote(spec.fileName)}'")
                }
                appendLine("}")
                appendLine()
            }
            appendLine("repositories {")
            appendLine("    flatDir { dir 'libs' }")
            appendLine("    mavenCentral()")
            appendLine("}")
            appendLine()
            appendLine("dependencies {")
            appendLine("    minecraft 'net.minecraftforge:forge:$TARGET_MC_VERSION-$TARGET_FORGE_VERSION'")
            for (lib in stagedLibs) {
                appendLine("    implementation fg.deobf('${escapeGroovySingleQuote(lib.blankCoord)}')")
            }
            if (hasMixin) appendLine("    annotationProcessor 'org.spongepowered:mixin:0.8.5:processor'")
            appendLine("}")
            appendLine()
            if (resourceProps.isNotEmpty()) {
                appendLine("processResources {")
                appendLine("    duplicatesStrategy = DuplicatesStrategy.INCLUDE")
                appendLine("    def replaceProperties = [")
                for ((k, v) in resourceProps) {
                    appendLine("        $k: '${escapeGroovySingleQuote(v)}',")
                }
                appendLine("    ]")
                appendLine("    inputs.properties(replaceProperties)")
                appendLine("    filesMatching(['META-INF/mods.toml', 'pack.mcmeta']) {")
                appendLine("        expand(replaceProperties)")
                appendLine("    }")
                appendLine("}")
                appendLine()
            }
            appendLine("tasks.withType(JavaCompile).configureEach {")
            appendLine("    options.encoding = 'UTF-8'")
            appendLine("    options.release = 17")
            appendLine("}")
            appendLine()
            appendLine("jar {")
            appendLine("    manifest {")
            appendLine("        attributes(")
            appendLine("            'Specification-Title': '${escapeGroovySingleQuote(specTitle)}',")
            appendLine("            'Specification-Vendor': '${escapeGroovySingleQuote(specVendor)}',")
            appendLine("            'Specification-Version': '1',")
            appendLine("            'Implementation-Title': project.name,")
            appendLine("            'Implementation-Version': '${escapeGroovySingleQuote(implVersion)}',")
            if (hasMixin) {
                val joined = mixinConfigs.joinToString(",") { it.fileName }
                appendLine("            'MixinConfigs': '${escapeGroovySingleQuote(joined)}',")
            }
            appendLine("        )")
            appendLine("    }")
            appendLine("    finalizedBy('reobfJar')")
            appendLine("}")
        }
    }

    private fun collectModsTomlDepPropertyUpdates(resourceRoots: List<Path>): Map<String, String> {
        val updates = linkedMapOf<String, String>()
        val placeholderRegex = Regex("""^\$\{([A-Za-z_][A-Za-z0-9_.]*)\}$""")
        for (root in resourceRoots) {
            val modsToml = root.resolve("META-INF/mods.toml")
            if (!Files.isRegularFile(modsToml)) continue
            val text = Forge1182JavaLayout.readUtf8(modsToml)
            var currentDepModId: String? = null
            var inDep = false
            for (rawLine in text.lines()) {
                val trimmed = rawLine.substringBefore('#').trim()
                if (trimmed.startsWith("[[")) {
                    inDep = trimmed.startsWith("[[dependencies.")
                    currentDepModId = null
                } else if (trimmed.startsWith("loaderVersion")) {
                    val rawVal = Regex("""^loaderVersion\s*=\s*["']([^"']+)["']""").find(trimmed)?.groupValues?.get(1)
                    val propKey = rawVal?.let { placeholderRegex.matchEntire(it)?.groupValues?.get(1) }
                    if (propKey != null) updates.putIfAbsent(propKey, "[43,)")
                } else if (inDep) {
                    Regex("""^modId\s*=\s*["']([^"']+)["']""").find(trimmed)?.let { currentDepModId = it.groupValues[1].trim() }
                    if (currentDepModId != null && trimmed.startsWith("versionRange")) {
                        val rawVal = Regex("""^versionRange\s*=\s*["']([^"']+)["']""").find(trimmed)?.groupValues?.get(1)
                        val propKey = rawVal?.let { placeholderRegex.matchEntire(it)?.groupValues?.get(1) } ?: continue
                        val targetRange = when (currentDepModId) {
                            "forge" -> if (updates[propKey] == "[43,)") "[43,)" else "[$TARGET_FORGE_VERSION,)"
                            "minecraft" -> "[$TARGET_MC_VERSION,1.20)"
                            else -> catalogDepVersions[currentDepModId]?.let { ver ->
                                val major = ver.substringBefore('.').takeIf { it.all(Char::isDigit) }
                                if (major != null) "[$major.0,)" else "[$ver,)"
                            }
                        }
                        if (targetRange != null) updates[propKey] = targetRange
                    }
                }
            }
        }
        return updates
    }

    private fun rewriteProperties(source: String, depPropUpdates: Map<String, String> = emptyMap()): String {
        val hadParchmentChannel = Regex("""(?mi)^[ \t]*[A-Za-z0-9_.]*mappings?[._]?channel[ \t]*=[ \t]*parchment[ \t]*$""").containsMatchIn(source)
        var text = source
        text = text.replace(Regex("""(?mi)^([ \t]*(?:mod[._])?version[ \t]*=[ \t]*)[vV](\d\S*[ \t]*)(?=\r?$)"""), "${'$'}1${'$'}2")
        text = text.replace(Regex("""(?mi)^([ \t]*[A-Za-z0-9_.]*(?:mc|minecraft)[._]?version[ \t]*=[ \t]*|[ \t]*version[._](?:mc|minecraft)[ \t]*=[ \t]*)1\.18(?:\.[0-9]+)?[ \t]*(?=\r?$)"""), "${'$'}1$TARGET_MC_VERSION")
        text = text.replace(Regex("""(?mi)^([ \t]*[A-Za-z0-9_.]*(?:mc|minecraft)[._]?(?:version[._]?)?range[ \t]*=[ \t]*)\[1\.18[^\]\)\r\n]*[\)\]][ \t]*(?=\r?$)"""), "${'$'}1[$TARGET_MC_VERSION,1.20)")
        text = text.replace(Regex("""(?mi)^([ \t]*[A-Za-z0-9_.]*forge[._]?version[ \t]*=[ \t]*|[ \t]*version[._]forge[ \t]*=[ \t]*)(?:39|40)\.\d+\.\d+[ \t]*(?=\r?$)"""), "${'$'}1$TARGET_FORGE_VERSION")
        text = text.replace(Regex("""(?mi)^([ \t]*[A-Za-z0-9_.]*forge[._]?(?:version[._]?)?range[ \t]*=[ \t]*)\[\s*(?:39|40)[^\]\)\r\n]*[\)\]][ \t]*(?=\r?$)"""), "${'$'}1[$TARGET_FORGE_VERSION,)")
        text = text.replace(Regex("""(?mi)^([ \t]*[A-Za-z0-9_.]*loader[._]?version[ \t]*=[ \t]*)(?:39|40)[ \t]*(?=\r?$)""")) { "${it.groupValues[1]}43" }
        text = text.replace(Regex("""(?mi)^([ \t]*[A-Za-z0-9_.]*loader[._]?(?:version[._]?)?range[ \t]*=[ \t]*)\[\s*(?:39|40)[^\]\)\r\n]*[\)\]][ \t]*(?=\r?$)"""), "${'$'}1[43,)")
        text = text.replace(Regex("""(?mi)^([ \t]*[A-Za-z0-9_.]*mappings?[._]?(?:version|channel)?[ \t]*=[ \t]*)(?:official|parchment)[ \t]*(?=\r?$)"""), "${'$'}1official")
        text = text.replace(Regex("""(?mi)^([ \t]*[A-Za-z0-9_.]*(?:mappings?[._]?version|mcp[._]?mappings)[ \t]*=[ \t]*)(?:\d{4}\.\d{2}\.\d{2}-1\.18(?:\.\d)?|1\.18(?:\.\d)?)[ \t]*(?=\r?$)"""), "${'$'}1$TARGET_MC_VERSION")
        if (hadParchmentChannel) {
            text = text.replace(Regex("""(?mi)^([ \t]*[A-Za-z0-9_.]*mappings?[._]?version[ \t]*=[ \t]*)\d{4}\.\d{2}\.\d{2}[ \t]*(?=\r?$)"""), "${'$'}1$TARGET_MC_VERSION")
        }
        for ((k, newRange) in depPropUpdates) {
            text = text.replace(Regex("""(?m)^([ \t]*${Regex.escape(k)}[ \t]*=[ \t]*)\[[^\]\)\r\n]*[\)\]][ \t]*(?=\r?$)""")) {
                "${it.groupValues[1]}$newRange"
            }
        }
        text = text.replace(Regex("""(?mi)^([ \t]*forge_gradle_version[ \t]*=[ \t]*)5\.[0-9.+*]+[ \t]*(?=\r?$)"""), "${'$'}16.0.54")
        text = text.replace(Regex("""[ \t]*-DsocksProxy(?:Host|Port)=\S+"""), "")
        text = text.replace(Regex("""(?mi)^[ \t]*org\.gradle\.java\.home[ \t]*=.*?(?=\r?$)"""), "# org.gradle.java.home removed for JDK 17 target")
        return text
    }

    private fun rewriteWrapperProperties(source: String): String {
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        var text = source.replace(Regex("""(?m)^distributionUrl[ \t]*=[ \t]*[^\r\n]*""")) { "distributionUrl=$TARGET_GRADLE_DIST" }
        text = if (Regex("""(?m)^distributionSha256Sum[ \t]*=""").containsMatchIn(text)) {
            text.replace(Regex("""(?m)^distributionSha256Sum[ \t]*=[ \t]*[^\r\n]*""")) { "distributionSha256Sum=$TARGET_GRADLE_SHA" }
        } else {
            text.trimEnd() + "${nl}distributionSha256Sum=$TARGET_GRADLE_SHA$nl"
        }
        return text
    }

    private val catalogDepVersions: Map<String, String> by lazy {
        buildMap {
            for (cand in sdkContext.verifiedCandidates) {
                val file = cand.artifact.toFile()
                if (!file.isFile) continue
                runCatching {
                    ZipFile(file).use { zip ->
                        val manifestVersion = zip.getEntry("META-INF/MANIFEST.MF")?.let { e ->
                            zip.getInputStream(e).use { Manifest(it).mainAttributes.getValue("Implementation-Version") }
                        }?.trim()?.takeIf { it.isNotEmpty() }
                        val coordVer = cand.entry.coordinate.substringAfterLast(':')
                            .removePrefix("1.19.2-")
                            .removePrefix("forge-")
                            .removePrefix("Forge-")
                            .trim()
                        val tomlText = zip.getEntry("META-INF/mods.toml")?.let { e ->
                            zip.getInputStream(e).bufferedReader(UTF_8).readText()
                        } ?: return@use
                        var currentModId: String? = null
                        for (rawLine in tomlText.lines()) {
                            val trimmed = rawLine.substringBefore('#').trim()
                            if (trimmed.startsWith("[[")) {
                                currentModId = if (trimmed == "[[mods]]") "" else null
                            } else if (currentModId == "") {
                                Regex("""^modId\s*=\s*["']([^"']+)["']""").find(trimmed)?.let {
                                    currentModId = it.groupValues[1]
                                }
                            } else if (!currentModId.isNullOrEmpty() && trimmed.startsWith("version")) {
                                val rawVer = Regex("""^version\s*=\s*["']([^"']+)["']""").find(trimmed)?.groupValues?.get(1)
                                val resolvedVer = if (rawVer == null || rawVer.contains("\${")) manifestVersion ?: coordVer else rawVer
                                if (resolvedVer.isNotEmpty() && resolvedVer.any(Char::isDigit)) {
                                    put(currentModId!!, resolvedVer)
                                    put(currentModId!!.replace('-', '_'), resolvedVer)
                                    put(currentModId!!.replace('_', '-'), resolvedVer)
                                }
                                break
                            }
                        }
                        if (!currentModId.isNullOrEmpty() && !containsKey(currentModId!!)) {
                            val fallback = manifestVersion ?: coordVer
                            if (fallback.isNotEmpty() && fallback.any(Char::isDigit)) {
                                put(currentModId!!, fallback)
                                put(currentModId!!.replace('-', '_'), fallback)
                                put(currentModId!!.replace('_', '-'), fallback)
                            }
                        }
                    }
                }
            }
        }
    }

    internal fun rewriteModsToml(source: String): String {
        var text = source
        text = text.replace(Regex("""(?m)^(\s*version\s*=\s*["'])[vV](\d[^"'\r\n]*["'])"""), "${'$'}1${'$'}2")
        text = text.replace(Regex("""(?m)^(\s*loaderVersion\s*=\s*["'])\[\s*(?:\d|[1-3]\d|4[0-2])\s*,[^\]]*\)(["'])"""), "${'$'}1[43,)${'$'}2")
        val lines = text.lines()
        val out = ArrayList<String>(lines.size)
        var currentDepModId: String? = null
        for (line in lines) {
            val trimmed = line.substringBefore('#').trim()
            if (trimmed.startsWith("[[")) {
                currentDepModId = null
            } else {
                Regex("""^modId\s*=\s*["']([^"']+)["']""").find(trimmed)?.let { currentDepModId = it.groupValues[1] }
            }
            var updated = line
            if (currentDepModId == "forge" && trimmed.startsWith("versionRange")) {
                updated = line.replace(Regex("""(["'])\[[^"'\r\n]+[)\]]\1"""), "\"[43,)\"")
            } else if (currentDepModId == "minecraft" && trimmed.startsWith("versionRange")) {
                updated = line.replace(Regex("""(["'])\[1\.18[^"'\r\n]*\1"""), "\"[1.19.2,1.20)\"")
            } else if (currentDepModId != null && trimmed.startsWith("versionRange")) {
                val catalogVer = catalogDepVersions[currentDepModId]
                if (catalogVer != null) {
                    val major = catalogVer.substringBefore('.').takeIf { it.all(Char::isDigit) }
                    val range = if (major != null) "[$major.0,)" else "[$catalogVer,)"
                    updated = line.replace(Regex("""(["'])\[[^"'\r\n]+[)\]]\1"""), "\"$range\"")
                }
            }
            out += updated
        }
        return out.joinToString(if ("\r\n" in source) "\r\n" else "\n")
    }

    private fun rewriteMixinConfig(source: String, defaultRefmap: String? = null): String {
        val cleaned = source.replace(Regex(""",(\s*[\]}])"""), "$1")
        val parsed = runCatching { Json.parseToJsonElement(cleaned) as? JsonObject }.getOrNull()
        var text = source.replace(Regex("""("compatibilityLevel"\s*:\s*")JAVA_(?:8|1_8|11|16)(")"""), "${'$'}1JAVA_17${'$'}2")
        text = text.replace(Regex("""("minVersion"\s*:\s*")0\.[78]\.[0-4](")"""), "${'$'}10.8.5${'$'}2")
        if (parsed != null && "compatibilityLevel" !in parsed) {
            text = text.replaceFirst("{", "{\n  \"compatibilityLevel\": \"JAVA_17\",")
        }
        if (parsed != null && "minVersion" !in parsed) {
            text = text.replaceFirst("{", "{\n  \"minVersion\": \"0.8.5\",")
        }
        if (parsed != null) {
            if (mixinConfigHasEntries(parsed)) {
                if ("refmap" !in parsed && !defaultRefmap.isNullOrBlank()) {
                    text = text.replaceFirst("{", "{\n  \"refmap\": \"$defaultRefmap\",")
                }
            } else if ("refmap" in parsed) {
                val trailingComma = Regex("""[ \t]*"refmap"\s*:\s*"(?:\\.|[^"\\])*"\s*,\r?\n?""")
                val leadingComma = Regex(""",\s*"refmap"\s*:\s*"(?:\\.|[^"\\])*"(?=\s*[,}])""")
                val sole = Regex("""[ \t]*"refmap"\s*:\s*"(?:\\.|[^"\\])*"\r?\n?""")
                text = when {
                    trailingComma.containsMatchIn(text) -> trailingComma.replaceFirst(text, "")
                    leadingComma.containsMatchIn(text) -> leadingComma.replaceFirst(text, "")
                    else -> sole.replaceFirst(text, "")
                }
                val reparsed = text.replace(Regex(""",(\s*[\]}])"""), "$1")
                check(Json.parseToJsonElement(reparsed) is JsonObject) { "Mixin config rewrite produced invalid JSON" }
            }
        }
        return text
    }

    internal fun rewriteAccessTransformer(source: String): String {
        val mappings = sdkContext.mappings
        val targetIndex = sdkContext.targetIndex ?: return source
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        return source.lines().joinToString(nl) { raw ->
            val commentIdx = raw.indexOf('#')
            val code = (if (commentIdx >= 0) raw.substring(0, commentIdx) else raw).trim()
            val comment = if (commentIdx >= 0) " " + raw.substring(commentIdx).trim() else ""
            if (code.isEmpty()) return@joinToString raw
            val parts = code.split(Regex("""\s+"""))
            if (parts.size < 2) return@joinToString raw
            val modifier = parts[0]
            val oldClass = parts[1]
            val newClass = mappings.mapClassName(oldClass, targetIndex)
            if (parts.size == 2) return@joinToString "$modifier $newClass$comment"
            val member = parts[2]
            val rewrittenMember = rewriteAtMember(newClass, member, mappings, targetIndex)
            val rest = if (parts.size > 3) " " + parts.drop(3).joinToString(" ") else ""
            "$modifier $newClass $rewrittenMember$rest$comment"
        }
    }

    private fun rewriteAtMember(
        newClass: String,
        member: String,
        mappings: Forge1182ToForge1192Mappings,
        targetIndex: Forge1182SdkIndex,
    ): String {
        if (member == "*" || member == "*()") return member
        val paren = member.indexOf('(')
        if (paren < 0) {
            if (Regex("""^f_\d+_$""").matches(member)) return member
            val mapped = mappings.mapField(newClass, member, targetIndex)
            if (mapped != null && mapped.srgName.isNotEmpty()) return mapped.srgName
            return mappings.srgField(newClass, member, targetIndex) ?: member
        }
        val oldName = member.substring(0, paren)
        val oldDesc = member.substring(paren)
        val newDesc = remapJvmDescriptor(oldDesc, mappings, targetIndex)
        if (oldName == "<init>") return "<init>$newDesc"
        if (Regex("""^m_\d+_$""").matches(oldName)) return "$oldName$newDesc"
        val arity = Forge1182SdkIndex.descriptorArity(newDesc)
        val candidates = mappings.mapMethod(newClass, oldName, arity, targetIndex)
        val exact = candidates.firstOrNull { it.desc == newDesc } ?: candidates.singleOrNull()
        if (exact != null && exact.srgName.isNotEmpty()) return "${exact.srgName}${exact.desc}"
        val srg = mappings.srgMethod(newClass, oldName, newDesc, targetIndex)
        return if (srg != null) "$srg$newDesc" else "$oldName$newDesc"
    }

    internal fun remapJvmDescriptor(
        desc: String,
        mappings: Forge1182ToForge1192Mappings,
        targetIndex: Forge1182SdkIndex?,
    ): String = Regex("""L([^;]+);""").replace(desc) { m ->
        val fqn = m.groupValues[1].replace('/', '.')
        val mapped = mappings.mapClassName(fqn, targetIndex).replace('.', '/')
        "L$mapped;"
    }

    private fun stripGradleComments(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        val n = source.length
        while (i < n) {
            val c = source[i]
            val next = if (i + 1 < n) source[i + 1] else '\u0000'
            when {
                c == '/' && next == '/' -> { i += 2; while (i < n && source[i] != '\n') i++ }
                c == '/' && next == '*' -> {
                    i += 2
                    while (i < n) {
                        if (source[i] == '*' && i + 1 < n && source[i + 1] == '/') { i += 2; break }
                        if (source[i] == '\n') out.append('\n')
                        i++
                    }
                }
                c == '\'' || c == '"' -> {
                    val triple = i + 2 < n && source[i + 1] == c && source[i + 2] == c
                    repeat(if (triple) 3 else 1) { out.append(source[i++]) }
                    while (i < n) {
                        if (triple) {
                            if (i + 2 < n && source[i] == c && source[i + 1] == c && source[i + 2] == c) {
                                repeat(3) { out.append(source[i++]) }; break
                            }
                            if (source[i] == '\\' && i + 1 < n) out.append(source[i++])
                            out.append(source[i++])
                        } else {
                            val ch = source[i]
                            if (ch == '\\' && i + 1 < n) { out.append(source[i++]); out.append(source[i++]) }
                            else { out.append(source[i++]); if (ch == c || ch == '\n') break }
                        }
                    }
                }
                else -> { out.append(c); i++ }
            }
        }
        return out.toString()
    }
}
