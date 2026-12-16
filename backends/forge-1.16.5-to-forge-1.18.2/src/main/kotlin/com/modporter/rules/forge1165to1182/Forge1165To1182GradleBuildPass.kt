package com.modporter.rules.forge1165to1182

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.platforms.SourceMask
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.jar.Manifest
import java.util.zip.ZipFile

/**
 * Retargets Forge 1.16.5 Gradle builds, properties, wrapper, mods.toml, Mixin configs,
 * and AccessTransformers to Forge 1.18.2 (40.3.0, official Mojang mappings, Java 17).
 */
internal class Forge1165To1182GradleBuildPass(
    private val sdkContext: Forge1165SdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.16.5 -> 1.18.2 Gradle, FML & AT build migration"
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
        const val TARGET_MC_VERSION = "1.18.2"
        const val TARGET_FORGE_VERSION = "40.3.0"
        const val TARGET_GRADLE_DIST = "https\\://services.gradle.org/distributions/gradle-8.8-bin.zip"
        const val TARGET_GRADLE_SHA = "a4b4158601f8636cdeeab09bd76afb640030bb5b144aafe261a5e8af027dc612"
        const val RULE_GRADLE = "forge1165-1182.gradle-build"
        const val RULE_PROPERTIES = "forge1165-1182.gradle-properties"
        const val RULE_WRAPPER = "forge1165-1182.gradle-wrapper"
        const val RULE_MODS_TOML = "forge1165-1182.mods-toml"
        const val RULE_MIXIN_CONFIG = "forge1165-1182.mixin-config"
        const val RULE_ACCESS_TRANSFORMER = "forge1165-1182.access-transformer"
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        if (sdkContext.sdkPair == null) {
            return PassResult(
                name,
                emptyList(),
                errors = listOf("Forge 1.16.5 -> 1.18.2 requires --sdk-lock with named 1.16.5 and 1.18.2 SDK jars"),
                registeredRuleIds = registeredRuleIds,
            )
        }
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()

        if (Files.isRegularFile(project.resolve("build.gradle.kts"))) {
            return PassResult(name, emptyList(), errors = listOf("Kotlin DSL build.gradle.kts is not yet supported on ForgeGradle 6"))
        }

        // Capture source mapping mode before rewriting build.gradle / gradle.properties to official 1.18.2
        sdkContext.recordSourceMappingMode(project, sdkContext.detectSourceMappingMode(project))

        val forgeRoot = Forge1165JavaLayout.forgeModuleRoot(project)
        val isMultiModule = forgeRoot != project
        val commonRoots = if (isMultiModule) Forge1165JavaLayout.commonModuleRoots(project) else emptyList()
        val prunedPlatforms = if (isMultiModule) Forge1165JavaLayout.nonForgePlatformSubprojects(project) else emptyList()
        val commonShadowProjects = linkedSetOf<String>()

        val resourceRoots = Forge1165JavaLayout.resourceRoots(project)
        val mixinConfigs = discoverMixinConfigs(resourceRoots)
        val hasMixinConfig = mixinConfigs.isNotEmpty()
        val hasMainModsToml = resourceRoots.any { Files.isRegularFile(it.resolve("META-INF/mods.toml")) }
        val usesCheckerQual = Forge1165JavaLayout.javaFiles(project).any { "org.checkerframework." in Forge1165JavaLayout.readUtf8(it) }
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
        val atPaths = discoverAccessTransformers(project, resourceRoots)

        // 0. In multi-module builds, upgrade common subproject build.gradle files and root build.gradle first
        if (isMultiModule) {
            val allSubprojects = Forge1165JavaLayout.settingsSubprojects(project)
            for (sp in allSubprojects) {
                val dir = Forge1165JavaLayout.subprojectDir(project, sp)
                if (dir == forgeRoot || dir !in commonRoots) continue
                val subBuild = dir.resolve("build.gradle")
                if (!Files.isRegularFile(subBuild)) continue
                val subBefore = Files.readString(subBuild, UTF_8)
                if ("com.github.johnrengelman.shadow" in subBefore || "shadowJar" in subBefore) {
                    commonShadowProjects += sp
                }
                val subAfter = rewriteCommonSubprojectBuildGradle(subBefore)
                if (subAfter != subBefore) {
                    changes += Change(project.relativize(subBuild), 1, "Upgrade common subproject build.gradle for Gradle 8 / Java 17",
                        "1.16.5 common build", "1.18.2 / Gradle 8 / Java 17", Confidence.HIGH, RULE_GRADLE)
                    if (apply) Files.writeString(subBuild, subAfter, UTF_8)
                }
            }
            val rootBuildRel = Path.of("build.gradle")
            val rootBuildFile = project.resolve(rootBuildRel)
            if (Files.isRegularFile(rootBuildFile)) {
                val rootBefore = Files.readString(rootBuildFile, UTF_8)
                val rootAfter = rewriteMultiModuleRootBuildGradle(rootBefore, prunedPlatforms)
                if (rootAfter != rootBefore) {
                    changes += Change(rootBuildRel, 1, "Upgrade multi-module root build.gradle for Gradle 8 and Forge 1.18.2",
                        "1.16.5 root build", "1.18.2 / Gradle 8", Confidence.HIGH, RULE_GRADLE)
                    if (apply) Files.writeString(rootBuildFile, rootAfter, UTF_8)
                }
            }
        }

        // 1. Upgrade Forge module build.gradle
        val buildRel = project.relativize(forgeRoot.resolve("build.gradle"))
        val buildFile = project.resolve(buildRel)
        if (Files.isRegularFile(buildFile)) {
            val before = Files.readString(buildFile, UTF_8)
            val stagedLibs = stageCandidateLibs(project, forgeRoot, apply, before)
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
                    changes += Change(depAtRel, 1, "Extract AccessTransformer entries from staged 1.18.2 dependency JARs",
                        "", "${depAtLines.size} AT entry(s)", Confidence.HIGH, RULE_ACCESS_TRANSFORMER)
                    if (apply) {
                        Files.createDirectories(depAtFile.parent)
                        Files.writeString(depAtFile, depAtBody, UTF_8)
                    }
                }
            }
            val after = rewriteBuildGradle(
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
            )
            if (after != before) {
                changes += Change(buildRel, 1, "Upgrade ForgeGradle build to Forge 1.18.2-40.3.0 / official mappings / Java 17",
                    "1.16.5", "1.18.2-$TARGET_FORGE_VERSION", Confidence.HIGH, RULE_GRADLE)
                if (apply) Files.writeString(buildFile, after, UTF_8)
            }
        }

        // 2. Upgrade settings.gradle
        val settingsRel = Path.of("settings.gradle")
        val settingsFile = project.resolve(settingsRel)
        if (Files.isRegularFile(settingsFile)) {
            val before = Files.readString(settingsFile, UTF_8)
            val after = rewriteSettingsGradle(before, prunedPlatforms)
            if (after != before) {
                changes += Change(settingsRel, 1, "Update settings.gradle pluginManagement for ForgeGradle 6",
                    "settings.gradle", "ForgeGradle 6 repositories", Confidence.HIGH, RULE_GRADLE)
                if (apply) Files.writeString(settingsFile, after, UTF_8)
            }
        }

        // 3. Upgrade gradle.properties / build.properties (root and forge module)
        val propDirs = listOf(project, forgeRoot).distinct()
        for (dir in propDirs) {
            for (propsName in listOf("gradle.properties", "build.properties")) {
                val propsFile = dir.resolve(propsName)
                if (Files.isRegularFile(propsFile)) {
                    val propsRel = project.relativize(propsFile)
                    val before = Files.readString(propsFile, UTF_8)
                    val after = rewriteProperties(before)
                    if (after != before) {
                        changes += Change(propsRel, 1, "Update $propsName Minecraft/Forge/mapping properties to 1.18.2",
                            "1.16.5", "1.18.2", Confidence.HIGH, RULE_PROPERTIES)
                        if (apply) Files.writeString(propsFile, after, UTF_8)
                    }
                }
            }
        }

        // 4. Upgrade gradle-wrapper.properties to Gradle 8.8 (root and forge module)
        for (dir in propDirs) {
            val wrapperFile = dir.resolve("gradle/wrapper/gradle-wrapper.properties")
            if (Files.isRegularFile(wrapperFile)) {
                val wrapperRel = project.relativize(wrapperFile)
                val before = Files.readString(wrapperFile, UTF_8)
                val after = rewriteWrapperProperties(before)
                if (after != before) {
                    changes += Change(wrapperRel, 1, "Upgrade Gradle wrapper to 8.8 for Java 17 + ForgeGradle 6",
                        "wrapper", "gradle-8.8-bin.zip", Confidence.HIGH, RULE_WRAPPER)
                    if (apply) Files.writeString(wrapperFile, after, UTF_8)
                }
            }
        }

        // 5. Upgrade META-INF/mods.toml, mixin configs, and access transformers
        for (root in resourceRoots) {
            val modsToml = root.resolve("META-INF/mods.toml")
            if (Files.isRegularFile(modsToml)) {
                val before = Files.readString(modsToml, UTF_8)
                val after = rewriteModsToml(before)
                if (after != before) {
                    changes += Change(project.relativize(modsToml), 1, "Update META-INF/mods.toml loader/minecraft/forge version ranges for 1.18.2",
                        "1.16.5", "1.18.2", Confidence.HIGH, RULE_MODS_TOML)
                    if (apply) Files.writeString(modsToml, after, UTF_8)
                }
            }

            Files.walk(root).use { stream ->
                stream.filter { Files.isRegularFile(it) && (it.fileName.toString().endsWith(".mixins.json") || it.fileName.toString().startsWith("mixins.") && it.fileName.toString().endsWith(".json")) }
                    .sorted()
                    .forEach { mixinFile ->
                        val before = Files.readString(mixinFile, UTF_8)
                        val after = rewriteMixinConfig(before)
                        if (after != before) {
                            changes += Change(project.relativize(mixinFile), 1, "Update Mixin configuration compatibilityLevel to JAVA_17",
                                "JAVA_8", "JAVA_17", Confidence.HIGH, RULE_MIXIN_CONFIG)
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
                changes += Change(project.relativize(atPath), 1, "Retarget AccessTransformer class and SRG member entries to Forge 1.18.2",
                    "1.16.5 AT", "1.18.2 Mojmap/SRG AT", Confidence.HIGH, RULE_ACCESS_TRANSFORMER)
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

    internal data class MixinConfigSpec(
        val fileName: String,
        val refmap: String?,
    )

    private fun discoverMixinConfigs(resourceRoots: List<Path>): List<MixinConfigSpec> {
        val found = mutableListOf<MixinConfigSpec>()
        for (root in resourceRoots) {
            Files.list(root).use { stream ->
                stream.filter { p ->
                    val name = p.fileName.toString()
                    Files.isRegularFile(p) && (name.endsWith(".mixins.json") || (name.startsWith("mixins.") && name.endsWith(".json")))
                }.sorted().forEach { p ->
                    val refmap = runCatching {
                        val cleaned = Files.readString(p, UTF_8).replace(Regex(""",(\s*[\]}])"""), "$1")
                        val obj = Json.parseToJsonElement(cleaned) as? JsonObject
                        (obj?.get("refmap") as? JsonPrimitive)?.takeIf { it.isString }?.content
                    }.getOrNull()
                    found += MixinConfigSpec(p.fileName.toString(), refmap)
                }
            }
        }
        return found
    }

    private fun normalizeVersionedPackage(pkg: String): String =
        pkg.trimEnd('.').split('.').joinToString(".") { seg ->
            seg.replace(Regex("""\d+[a-z]?$"""), "")
        }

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
                if (slashIdx > 0) {
                    pkgs += name.substring(0, slashIdx).replace('/', '.')
                }
            }
        }
        pkgs
    }.getOrDefault(emptySet())

    private fun stageCandidateLibs(scanRoot: Path, forgeRoot: Path, apply: Boolean, buildText: String): List<StagedLib> {
        val staged = mutableListOf<StagedLib>()
        val candidates = sdkContext.verifiedCandidates
        if (candidates.isEmpty()) return staged
        val libsDir = forgeRoot.resolve("libs")
        val depLineRegex = Regex("""^\s*(?:(?:compile|runtime|implementation|api|compileOnly|runtimeOnly|shade|shadow|embed|jarJar|modImplementation|modCompileOnly|modRuntimeOnly)\b|def\s+[A-Za-z0-9_]+\s*=)""")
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
        for (javaFile in Forge1165JavaLayout.javaFiles(scanRoot)) {
            val content = Forge1165JavaLayout.readUtf8(javaFile)
            val pkg = pkgRegex.find(content)?.groupValues?.get(1)
            if (!pkg.isNullOrBlank()) {
                sourcePackages += pkg
                sourceClassFqns += "$pkg.${javaFile.fileName.toString().removeSuffix(".java")}"
            }
            javaBodyTexts += importOrPkgLine.replace(content, "")
            for (m in importRegex.findAll(content)) {
                javaImports += m.groupValues[1]
            }
        }
        val externalImports = javaImports.filter { imp ->
            imp !in sourceClassFqns && imp.substringBeforeLast('.', "") !in sourcePackages
        }
        for (candidate in candidates) {
            val coord = candidate.entry.coordinate.lowercase()
            val module = candidate.entry.sourceModule.lowercase()
            val artifact = module.substringAfter(':')
            val stemArtifact = artifact.removeSuffix("-forge").removeSuffix("-1.16.5").removeSuffix("-1.18.2")
            val compactStem = stemArtifact.replace("-", "").replace("_", "")
            val gradleMatch = module in lowerText || coord in lowerText ||
                boundedTokenInText(lowerText, artifact) ||
                (compactStem.length >= 6 && boundedTokenInText(lowerCompact, compactStem))
            val prefixMatch = if (gradleMatch) {
                false
            } else {
                val hasSplitPkg = sourcePackages.isNotEmpty() && jarExportedPackages(candidate.artifact).any { it in sourcePackages }
                if (hasSplitPkg) {
                    false
                } else {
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
                if (compactStem.length >= 5) tokens += compactStem
                for (pref in candidate.entry.packagePrefixes) {
                    val lastSeg = pref.trimEnd('.').substringAfterLast('.').lowercase().replace("-", "").replace("_", "")
                    if (lastSeg.length >= 5) tokens += lastSeg
                }
                staged.add(StagedLib(jarName, artifact, blankCoord, tokens, candidate.artifact, module, module.substringBefore(':', "")))
                if (apply) {
                    Files.createDirectories(libsDir)
                    Files.copy(candidate.artifact, targetJar, StandardCopyOption.REPLACE_EXISTING)
                }
            }
        }
        return staged
    }

    internal fun rewriteBuildGradle(
        source: String,
        hasMixinConfig: Boolean,
        atPaths: List<Path>,
        hasStagedLibs: Boolean,
    ): String = rewriteBuildGradle(source, hasMixinConfig, atPaths, if (hasStagedLibs) listOf(StagedLib("staged.jar", "staged", "blank:staged:1.0")) else emptyList())

    internal fun rewriteBuildGradle(
        source: String,
        hasMixinConfig: Boolean,
        atPaths: List<Path>,
        stagedLibs: List<StagedLib>,
        mixinConfigs: List<MixinConfigSpec> = emptyList(),
        hasMainModsToml: Boolean = true,
        usesCheckerQual: Boolean = false,
        projectRoot: Path? = null,
        hasDependencyAt: Boolean = false,
        hasKotlinSources: Boolean = true,
        hasTestSources: Boolean = true,
        shadowSubprojects: List<String> = emptyList(),
    ): String {
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        var text = source

        // 0. Update ext {} 1.16.5 properties and replace remote convention script `apply from: "https://..."`
        text = text.replace(Regex("""(\bminecraftVersion\s*=\s*['"])1\.16\.[0-9]+(['"])"""), "${'$'}1$TARGET_MC_VERSION${'$'}2")
        text = text.replace(Regex("""(\bforgeVersion\s*=\s*['"])3[0-9]\.\d+\.\d+(['"])"""), "${'$'}1$TARGET_FORGE_VERSION${'$'}2")
        text = text.replace(Regex("""(\bmappingsChannel\s*=\s*['"])(?:snapshot|stable|parchment)(?:_nodoc)?(['"])"""), "${'$'}1official${'$'}2")
        text = text.replace(Regex("""(\bmappingsVersion\s*=\s*['"])[^'"]*1\.16\.[^'"]*(['"])"""), "${'$'}1$TARGET_MC_VERSION${'$'}2")

        val remoteApplyRegex = Regex("""(?m)^[ \t]*apply\s+from\s*:\s*['"]https?://[^'"]+['"][ \t]*$""")
        if (remoteApplyRegex.containsMatchIn(text) && !Regex("""(?m)^[ \t]*minecraft\s*\{""").containsMatchIn(SourceMask.mask(text))) {
            val atRelPath = atPaths.firstOrNull()?.let { p ->
                projectRoot?.relativize(p)?.toString()?.replace('\\', '/') ?: "src/main/resources/META-INF/accesstransformer.cfg"
            }
            val block = buildString {
                append("apply plugin: 'net.minecraftforge.gradle'").append(nl)
                if (hasMixinConfig) append("apply plugin: 'org.spongepowered.mixin'").append(nl)
                append("java.toolchain.languageVersion = JavaLanguageVersion.of(17)").append(nl).append(nl)
                append("minecraft {").append(nl)
                append("    mappings channel: 'official', version: '$TARGET_MC_VERSION'").append(nl)
                if (atRelPath != null) {
                    append("    accessTransformer = file('$atRelPath')").append(nl)
                }
                append("}").append(nl).append(nl)
                if (mixinConfigs.isNotEmpty()) {
                    append("mixin {").append(nl)
                    for (mc in mixinConfigs) {
                        if (!mc.refmap.isNullOrBlank()) {
                            append("    add sourceSets.main, '${mc.refmap}'").append(nl)
                        }
                        append("    config '${mc.fileName}'").append(nl)
                    }
                    append("}").append(nl).append(nl)
                }
                append("dependencies {").append(nl)
                append("    minecraft 'net.minecraftforge:forge:$TARGET_MC_VERSION-$TARGET_FORGE_VERSION'").append(nl)
                if (hasMixinConfig) {
                    append("    annotationProcessor 'org.spongepowered:mixin:0.8.5:processor'").append(nl)
                }
                if (usesCheckerQual) {
                    append("    compileOnly 'org.checkerframework:checker-qual:3.12.0'").append(nl)
                }
                append("}").append(nl).append(nl)
                append("jar {").append(nl)
                append("    manifest {").append(nl)
                append("        attributes([").append(nl)
                append("            'Specification-Title': project.name,").append(nl)
                append("            'Specification-Version': '1',").append(nl)
                append("            'Implementation-Title': project.name,").append(nl)
                append("            'Implementation-Version': \"${'$'}{project.version}\",").append(nl)
                if (mixinConfigs.isNotEmpty()) {
                    append("            'MixinConfigs': '${mixinConfigs.joinToString(",") { it.fileName }}',").append(nl)
                }
                if (!hasMainModsToml) {
                    append("            'FMLModType': 'GAMELIBRARY',").append(nl)
                }
                append("        ])").append(nl)
                append("    }").append(nl)
                append("}")
            }
            text = text.replaceFirst(remoteApplyRegex, Regex.escapeReplacement(block))
        }

        // 1. ForgeGradle, MixinGradle & Shadow plugin versions
        text = text.replace(
            Regex("""classpath\s+(?:group\s*:\s*['"]net\.minecraftforge\.gradle['"]\s*,\s*name\s*:\s*['"]ForgeGradle['"]\s*,\s*version\s*:\s*['"][^'"]+['"](?:\s*,\s*changing\s*:\s*(?:true|false))?|['"]net\.minecraftforge\.gradle:ForgeGradle:[^'"]+['"](?:\s*,\s*changing\s*:\s*(?:true|false))?)"""),
            "classpath 'net.minecraftforge.gradle:ForgeGradle:6.0.54'"
        )
        text = text.replace(
            Regex("""id\s+['"]net\.minecraftforge\.gradle['"]\s+version\s+['"][^'"]+['"]"""),
            "id 'net.minecraftforge.gradle' version '6.0.54'"
        )
        text = text.replace(
            Regex("""classpath\s+(?:group\s*:\s*['"]org\.spongepowered['"]\s*,\s*name\s*:\s*['"]mixingradle['"]\s*,\s*version\s*:\s*['"][^'"]+['"](?:\s*,\s*changing\s*:\s*(?:true|false))?|['"]org\.spongepowered:mixingradle:[^'"]+['"](?:\s*,\s*changing\s*:\s*(?:true|false))?)"""),
            "classpath 'org.spongepowered:mixingradle:0.7.38'"
        )
        text = text.replace(
            Regex("""classpath\s+['"]com\.github\.jengelman\.gradle\.plugins:shadow:[456]\.[^'"]+['"]"""),
            "classpath 'gradle.plugin.com.github.johnrengelman:shadow:7.1.2'"
        )
        val shadowPluginRegex = Regex("""(?m)^[ \t]*id\s*\(?[ \t]*['"]com\.github\.johnrengelman\.shadow['"][ \t]*\)?[ \t]+version[ \t]+['"][456]\.[^'"]+['"][^\r\n]*\r?\n?""")
        if (shadowPluginRegex.containsMatchIn(text)) {
            text = text.replace(shadowPluginRegex, "")
            text = text.replace(Regex("""(?m)^[ \t]*plugins\s*\{\s*\}[ \t]*\r?\n?"""), "")
            val hasBuildscript = Regex("""(?m)^[ \t]*buildscript\s*\{""").containsMatchIn(SourceMask.mask(text))
            if (hasBuildscript) {
                if ("gradle.plugin.com.github.johnrengelman:shadow" !in text) {
                    val bsDeps = Regex("""(?s)(buildscript\s*\{.*?dependencies\s*\{)""")
                    if (bsDeps.containsMatchIn(text)) {
                        text = text.replaceFirst(bsDeps, "${'$'}1${nl}        classpath 'gradle.plugin.com.github.johnrengelman:shadow:7.1.2'")
                    }
                }
                val bsRepos = Regex("""(?s)buildscript\s*\{.*?repositories\s*\{(.*?)\}""").find(text)
                if (bsRepos != null && "gradlePluginPortal" !in bsRepos.groupValues[1] && "plugins.gradle.org" !in bsRepos.groupValues[1]) {
                    text = text.replaceFirst(Regex("""(?s)(buildscript\s*\{.*?repositories\s*\{)"""), "${'$'}1${nl}        gradlePluginPortal()${nl}")
                }
            } else {
                text = "buildscript {${nl}    repositories { gradlePluginPortal() }${nl}    dependencies { classpath 'gradle.plugin.com.github.johnrengelman:shadow:7.1.2' }${nl}}${nl}${nl}$text"
            }
            if (!Regex("""apply\s+plugin\s*:\s*['"]com\.github\.johnrengelman\.shadow['"]""").containsMatchIn(text)) {
                val applyFg = Regex("""(?m)^([ \t]*apply\s+plugin\s*:\s*['"]net\.minecraftforge\.gradle['"][^\r\n]*)""")
                text = if (applyFg.containsMatchIn(text)) {
                    text.replaceFirst(applyFg, "${'$'}1${nl}apply plugin: 'com.github.johnrengelman.shadow'")
                } else {
                    "apply plugin: 'com.github.johnrengelman.shadow'${nl}$text"
                }
            }
        }
        text = text.replace(
            Regex("""url\s*=?\s*['"]https?://files\.minecraftforge\.net/maven/?['"]"""),
            "url = 'https://maven.minecraftforge.net/'"
        )
        text = text.replace(
            Regex("""(?m)^(?![ \t]*//)([^\r\n]*?\burl(?:\s*=\s*|\s*\(\s*|\s+)['"]http://[^'"]+['"][ \t]*\)?)(?![^\r\n]*allowInsecureProtocol)"""),
            "${'$'}1; allowInsecureProtocol = true"
        )
        text = text.replace(Regex("""(?m)^[ \t]*jcenter\(\)[ \t]*\r?\n?"""), "")
        if ("mavenCentral()" !in text) {
            text = text.replace(Regex("""(?m)^([ \t]*repositories\s*\{)"""), "${'$'}1${nl}    mavenCentral()")
        }

        // 1b. Strip unused Kotlin plugin/sourceSet/stdlib declarations when the project has no .kt sources
        if (!hasKotlinSources) {
            text = text.replace(Regex("""(?m)^[ \t]*id\s*\(?[ \t]*['"]org\.jetbrains\.kotlin\.[^'"]+['"][^\r\n]*\r?\n?"""), "")
            text = text.replace(Regex("""(?m)^[ \t]*apply\s+plugin\s*:\s*['"](?:kotlin|org\.jetbrains\.kotlin\.[^'"]+)['"][^\r\n]*\r?\n?"""), "")
            text = text.replace(Regex("""(?m)^[ \t]*plugins\s*\{\s*\}[ \t]*\r?\n?"""), "")
            text = text.replace(Regex("""(?m)^[ \t]*[A-Za-z0-9_.]+\.kotlin\.srcDirs[^\r\n]*\r?\n?"""), "")
            text = text.replace(Regex("""(?m)^[ \t]*sourceSets\s*\{\s*\}[ \t]*\r?\n?"""), "")
            text = text.replace(Regex("""(?m)^[ \t]*(?:implementation|compileOnly|runtimeOnly|api|compile|runtime)[ \t]*\(?[ \t]*['"]org\.jetbrains\.kotlin:kotlin-[^'"\r\n]+['"][^\r\n]*\r?\n?"""), "")
        }

        // 1b-2. Strip Lombok Gradle plugins & dependencies (Lombok annotations are expanded directly in AST)
        text = text.replace(Regex("""(?m)^[ \t]*classpath\s+[^'\r\n]*['"]io\.freefair\.gradle:lombok-plugin:[^'"]+['"][^\r\n]*\r?\n?"""), "")
        text = text.replace(Regex("""(?m)^[ \t]*apply\s+plugin\s*:\s*['"]io\.freefair\.lombok['"][^\r\n]*\r?\n?"""), "")
        text = text.replace(Regex("""(?m)^[ \t]*id\s*\(?[ \t]*['"]io\.freefair\.lombok['"][^\r\n]*\r?\n?"""), "")
        text = text.replace(Regex("""(?m)^[ \t]*(?:compileOnly|annotationProcessor|implementation|testCompileOnly|testAnnotationProcessor)\s*\(?[ \t]*['"]org\.projectlombok:lombok(?::[^'"]+)?['"][^\r\n]*\r?\n?"""), "")
        text = stripTopLevelBlock(text, "lombok")

        // 1b-3. Strip remote mod-publishing Gradle plugins (CurseGradle, Minotaur/Modrinth, Parchment Librarian) & removed Gradle 7+ legacy maven plugin
        text = text.replace(Regex("""(?m)^[ \t]*classpath\s+[^\r\n]*['"][^'"]*(?:com\.matthewprenger:CurseGradle|net\.darkhax\.curseforgegradle|com\.modrinth\.minotaur|org\.parchmentmc:librarian)[^'"]*['"][^\r\n]*\r?\n?"""), "")
        text = text.replace(Regex("""(?m)^[ \t]*apply\s+plugin\s*:\s*['"](?:com\.matthewprenger\.cursegradle|net\.darkhax\.curseforgegradle|com\.modrinth\.minotaur|org\.parchmentmc\.librarian\.forgegradle|maven)['"][^\r\n]*\r?\n?"""), "")
        text = text.replace(Regex("""(?m)^[ \t]*id\s*\(?[ \t]*['"](?:com\.matthewprenger\.cursegradle|net\.darkhax\.curseforgegradle|com\.modrinth\.minotaur|org\.parchmentmc\.librarian\.forgegradle|maven)['"][ \t]*\)?(?:\s+version\s+['"][^'"]+['"])?[^\r\n]*\r?\n?"""), "")
        text = text.replace(Regex("""(?m)^[ \t]*plugins\s*\{\s*\}[ \t]*\r?\n?"""), "")
        text = stripTopLevelBlock(text, "curseforge")
        text = stripTopLevelBlock(text, "modrinth")
        text = stripTopLevelBlock(text, "uploadArchives")

        // 1c. Normalize legacy Mixin processor & JetBrains annotations versions and patched FG4 run config helpers
        text = text.replace(
            Regex("""(['"])org\.spongepowered:mixin:[^:'"]+:processor\1"""),
            "'org.spongepowered:mixin:0.8.5:processor'"
        )
        text = text.replace(
            Regex("""(['"])org\.jetbrains:annotations:1[0-9]\.\d+(?:\.\d+)?\1"""),
            "'org.jetbrains:annotations:23.0.0'"
        )
        text = text.replace(Regex("""(?m)^[ \t]*resource\s+sourceSets\.[^\r\n]*\r?\n?"""), "")

        // 1d. Guard optional `secretProps` ext references so missing secret.properties does not abort Gradle config
        text = text.replace(Regex("""\$\{secretProps((?:\.[A-Za-z0-9_]+)+)\}""")) { m ->
            "\${project.findProperty('secretProps')${m.groupValues[1].replace(".", "?.")}}"
        }
        text = text.replace(Regex("""(?<!['"])\bsecretProps((?:\.[A-Za-z0-9_]+)+)""")) { m ->
            "project.findProperty('secretProps')${m.groupValues[1].replace(".", "?.")}"
        }
        text = text.replace(Regex("""(?<!['"])\bsecretProps(\s*(?:!=|==)\s*null)\b""")) { m ->
            "project.findProperty('secretProps')${m.groupValues[1]}"
        }

        // 2. Java 17 compatibility & toolchain
        text = text.replace(
            Regex("""JavaLanguageVersion\.of\s*\(\s*(?:8|1\.8|11|16)\s*\)"""),
            "JavaLanguageVersion.of(17)"
        )
        text = text.replace(
            Regex("""((?:sourceCompatibility|targetCompatibility)(?:\s*=\s*(?:sourceCompatibility|targetCompatibility))*\s*=\s*)(?:['"]?(?:1\.8|8|11|16)['"]?|JavaVersion\.VERSION_1_(?:8|11|16))"""),
            "${'$'}1JavaVersion.VERSION_17"
        )

        // 3. Mappings & Forge dependency
        text = text.replace(
            Regex("""(?m)(\{[ \t]*)mappings\s+channel\s*:\s*(?:['"](?:official|snapshot|snapshot_nodoc|stable|stable_nodoc|parchment)['"]|[A-Za-z_][A-Za-z0-9_.]*)\s*,\s*version\s*:\s*[^\r\n]+?(?=[ \t]*\}[ \t]*\r?$)"""),
            "${'$'}1mappings channel: 'official', version: '$TARGET_MC_VERSION'"
        )
        text = text.replace(
            Regex("""(?m)^([ \t]*)mappings\s+channel\s*:\s*(?:['"](?:official|snapshot|snapshot_nodoc|stable|stable_nodoc|parchment)['"]|[A-Za-z_][A-Za-z0-9_.]*)\s*,\s*version\s*:\s*[^\r\n]+?(?=\r?$)"""),
            "${'$'}1mappings channel: 'official', version: '$TARGET_MC_VERSION'"
        )
        text = text.replace(
            Regex("""(?m)^([ \t]*minecraft[ \t]+)['"]net\.minecraftforge:forge:[^'"\r\n]*['"](?:\s*\+\s*[^\r\n]+)?[ \t]*(?=\r?$)"""),
            "${'$'}1'net.minecraftforge:forge:$TARGET_MC_VERSION-$TARGET_FORGE_VERSION'"
        )
        text = text.replace(
            Regex("""(['"])net\.minecraftforge:forge:1\.16\.[0-9]+-[^'"]+\1"""),
            "'net.minecraftforge:forge:$TARGET_MC_VERSION-$TARGET_FORGE_VERSION'"
        )

        // 4. Rewrite legacy `compile` / `runtime` configurations and Gradle 8 archive properties
        text = text.replace(Regex("""(?m)^([ \t]*)compile\b([ \t]*\(|[ \t]+)"""), "${'$'}1implementation${'$'}2")
        text = text.replace(Regex("""(?m)^([ \t]*)runtime\b([ \t]*\(|[ \t]+)"""), "${'$'}1runtimeOnly${'$'}2")
        text = text.replace(Regex("""(?m)^([ \t]*)testCompile\b([ \t]*\(|[ \t]+)"""), "${'$'}1testImplementation${'$'}2")
        text = text.replace(Regex("""(?m)^([ \t]*)testRuntime\b([ \t]*\(|[ \t]+)"""), "${'$'}1testRuntimeOnly${'$'}2")
        text = text.replace(
            Regex("""(?m)^([ \t]*)classifier(?:\s*=\s*|\s+)(['"][^'"]*['"])[ \t]*(?=\r?$)"""),
            "${'$'}1archiveClassifier.set(${'$'}2)"
        )
        text = text.replace(
            Regex("""(?m)^([ \t]*)destinationDir\s*=\s*project\.distsDir[ \t]*(?=\r?$)"""),
            "${'$'}1destinationDirectory.set(layout.buildDirectory.dir(\"distributions\"))"
        )
        text = text.replace(
            Regex("""(?m)^([ \t]*)destinationDir\s*=\s*([^\r\n]+?)[ \t]*(?=\r?$)"""),
            "${'$'}1destinationDirectory.set(${'$'}2)"
        )
        text = text.replace(
            Regex("""(?m)^([ \t]*)archiveName\s*=\s*([^\r\n]+?)[ \t]*(?=\r?$)"""),
            "${'$'}1archiveFileName.set(${'$'}2)"
        )
        text = text.replace(Regex("""\.sourceSets\.main\.output\.files\b"""), ".sourceSets.main.output")
        text = text.replace(Regex("""(?m)^([ \t]*)archivesBaseName\s*=\s*([^\r\n]+)$"""), "${'$'}1base.archivesName = ${'$'}2")
        if ("JavaLanguageVersion.of(" !in text) {
            text = text.replace(
                Regex("""(?m)^([ \t]*minecraft\s*\{)"""),
                "java.toolchain.languageVersion = JavaLanguageVersion.of(17)${nl}${nl}${'$'}1"
            )
        }
        text = text.replace(
            Regex("""(?m)^([ \t]*version\s*=\s*['"])[vV](\d[^'"]*['"])"""),
            "${'$'}1${'$'}2"
        )
        text = normalizeConfigTimeCopyTasks(text, nl)
        if ("reobfJar" !in text && ("jar" in text || "net.minecraftforge.gradle" in text)) {
            text += "${nl}jar.finalizedBy('reobfJar')${nl}"
        }

        // 5. Wire staged local libs/ via fg.deobf("blank:...") and neutralize replaced 1.16 dependency lines
        val referencedLower = if (projectRoot != null) {
            buildString {
                for (jf in Forge1165JavaLayout.javaFiles(projectRoot)) {
                    append(Forge1165JavaLayout.readUtf8(jf).lowercase()).append('\n')
                }
                for (rr in Forge1165JavaLayout.resourceRoots(projectRoot)) {
                    val mt = rr.resolve("META-INF/mods.toml")
                    if (Files.isRegularFile(mt)) append(Files.readString(mt, UTF_8).lowercase()).append('\n')
                }
            }
        } else {
            ""
        }
        if (stagedLibs.isNotEmpty() || referencedLower.isNotEmpty()) {
            val insertedLibEntries = LinkedHashMap<String, Pair<Int, String>>()
            val outLines = mutableListOf<String>()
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
                val depConfigMatch = Regex("""^(implementation|compileOnly|runtimeOnly|api|shade|shadow|embed|jarJar|testCompileOnly|testImplementation|testRuntimeOnly|[A-Za-z_][A-Za-z0-9_]*Dependencies)\b""").find(trimmed)
                val depConfig = depConfigMatch?.groupValues?.get(1) ?: "implementation"
                val isBundleConfig = depConfig in setOf("shade", "shadow", "embed", "jarJar")
                val trimmedLower = trimmed.lowercase()
                val compactLine = trimmedLower.replace("-", "").replace("_", "")
                val lineWords = if (depConfigMatch != null) {
                    Regex("""[a-z0-9]{7,}""").findAll(compactLine).map { it.value }.toList()
                } else emptyList()
                val matched = if (depConfigMatch != null) {
                    stagedLibs.firstOrNull { lib ->
                        lib.sourceModule.isNotEmpty() && lib.sourceModule in trimmedLower
                    } ?: stagedLibs.firstOrNull { lib ->
                        lib.sourceGroup.isNotEmpty() &&
                            "${lib.sourceGroup}:" in trimmedLower &&
                            lib.matchTokens.any { tok -> tok.length >= 5 && tok in compactLine }
                    } ?: stagedLibs.firstOrNull { lib ->
                        lib.moduleKey != "staged" && (
                            boundedTokenInText(trimmedLower, lib.moduleKey) ||
                                lib.matchTokens.any { tok ->
                                    (tok.length >= 5 && boundedTokenInText(compactLine, tok)) ||
                                        (tok.length >= 7 && lineWords.any { w -> editDistanceAtMostOne(w, tok) })
                                }
                            )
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
                            outLines += "${indent}// replaced by staged 1.18.2 lib: $trimmed"
                        }
                    }
                } else if (!hasTestSources && depConfigMatch != null && depConfig in setOf("testImplementation", "testCompileOnly", "testRuntimeOnly")) {
                    val indent = line.takeWhile { it == ' ' || it == '\t' }
                    val braceDelta = line.count { it == '{' } - line.count { it == '}' }
                    if (braceDelta > 0) commentDepth = braceDelta
                    outLines += "${indent}// unused test dependency omitted (no src/test): $trimmed"
                } else if (depConfigMatch != null && referencedLower.isNotEmpty() && "fg.deobf(" in trimmedLower && ("1.16" in trimmedLower || depConfig == "runtimeOnly" || "\${" in trimmedLower)) {
                    val coordMatch = Regex("""['"]([A-Za-z0-9._-]+:[A-Za-z0-9._\$\{\}-]+:[^'"]+)['"]""").find(trimmed)
                    val depCoord = coordMatch?.groupValues?.get(1)?.lowercase()
                    val depGroup = depCoord?.substringBefore(':')
                    val isUnreferencedDevMod = depGroup != null &&
                        '.' in depGroup &&
                        depGroup !in setOf("blank", "net.minecraftforge", "net.minecraft", "curse.maven") &&
                        depGroup !in referencedLower
                    if (isUnreferencedDevMod) {
                        val indent = line.takeWhile { it == ' ' || it == '\t' }
                        outLines += "${indent}// unreferenced 1.16.x dev dependency omitted: $trimmed"
                    } else {
                        outLines += line
                    }
                } else {
                    outLines += line
                }
            }
            text = outLines.joinToString(nl)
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
                val missingCoords = stagedLibs.filter { it.blankCoord !in insertedLibEntries && it.moduleKey != "staged" }
                if (missingCoords.isNotEmpty()) {
                    val extraDeps = missingCoords.joinToString(nl) { "    implementation fg.deobf('${it.blankCoord}')" }
                    text += "${nl}dependencies {${nl}$extraDeps${nl}}${nl}"
                } else if (stagedLibs.any { it.moduleKey == "staged" } && !Regex("""fileTree\s*\([^)]*['"]libs['"]""").containsMatchIn(SourceMask.mask(text))) {
                    text += "${nl}dependencies { implementation fileTree(dir: 'libs', include: ['*.jar']) }${nl}"
                }
            }
        }

        // 6. Mixin annotation processor if mixins exist and not declared
        if (hasMixinConfig && "org.spongepowered:mixin" !in text) {
            text += "${nl}dependencies { annotationProcessor 'org.spongepowered:mixin:0.8.5:processor' }${nl}"
        }

        // 7. Ensure AT line is uncommented / present if AT exists
        if (atPaths.isNotEmpty() && !Regex("""(?m)^[ \t]*accessTransformer\s*=""").containsMatchIn(SourceMask.mask(text))) {
            text = text.replace(
                Regex("""(?m)^([ \t]*mappings\s+channel:.*)$"""),
                "${'$'}1${nl}    accessTransformer = file('src/main/resources/META-INF/accesstransformer.cfg')"
            )
        }

        if ("options.encoding" !in text) {
            text += "${nl}tasks.withType(JavaCompile).configureEach { options.encoding = 'UTF-8' }${nl}"
        }
        val maskedNow = SourceMask.mask(text)
        if ("processResources" in maskedNow && "duplicatesStrategy" !in maskedNow) {
            text += "${nl}tasks.withType(org.gradle.language.jvm.tasks.ProcessResources).configureEach { duplicatesStrategy = DuplicatesStrategy.INCLUDE }${nl}"
        }
        if ("javadoc" in maskedNow && "Xdoclint:none" !in text) {
            text += "${nl}tasks.withType(Javadoc).configureEach { options.addStringOption('Xdoclint:none', '-quiet'); failOnError = false }${nl}"
        }
        if ("jar" in maskedNow && "from" in maskedNow && "DuplicatesStrategy.EXCLUDE" !in text && "withType(Jar)" !in text) {
            text += "${nl}tasks.withType(Jar).configureEach { duplicatesStrategy = DuplicatesStrategy.EXCLUDE }${nl}"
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
        if (hasDependencyAt && "dependency-accesstransformer.cfg" !in text) {
            text += "${nl}minecraft {${nl}    accessTransformers.from(file('gradle/dependency-accesstransformer.cfg'))${nl}}${nl}"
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

    private fun normalizeConfigTimeCopyTasks(source: String, nl: String): String {
        var text = source
        val headerRegex = Regex("""(?m)^[ \t]*task[ \t]+([A-Za-z_][A-Za-z0-9_]*)[ \t]*\{""")
        val adaptedTasks = mutableListOf<String>()
        var searchFrom = 0
        while (searchFrom < text.length) {
            val masked = SourceMask.mask(text)
            var foundStart = -1
            var openBrace = -1
            var closeBrace = -1
            var taskName = ""
            var depth = 0
            var idx = 0
            for (m in headerRegex.findAll(masked)) {
                if (m.range.first < searchFrom) continue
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
                if (blockDepth == 0 && pos > startIdx) {
                    foundStart = startIdx
                    openBrace = m.range.last
                    closeBrace = pos - 1
                    taskName = m.groupValues[1]
                    break
                }
            }
            if (foundStart < 0) break
            val header = text.substring(foundStart, openBrace + 1)
            val body = text.substring(openBrace + 1, closeBrace)
            val bodyMasked = SourceMask.mask(body)
            val isConfigCopy = Regex("""\bcopy\s*\{""").containsMatchIn(bodyMasked) &&
                "processResources.destinationDir" in body &&
                !Regex("""\bdo(?:Last|First)\b""").containsMatchIn(bodyMasked)
            if (!isConfigCopy) {
                searchFrom = closeBrace + 1
                continue
            }
            val cleanedBody = body
                .replace(Regex("""(?m)^[ \t]*outputs\.upToDateWhen\s*\{\s*false\s*\}[ \t]*\r?\n?"""), "")
                .trim('\r', '\n')
            val indent = text.substring(foundStart, openBrace).takeWhile { it == ' ' || it == '\t' }
            val replacement = buildString {
                append(header).append(nl)
                append(indent).append("    outputs.upToDateWhen { false }").append(nl)
                append(indent).append("    mustRunAfter processResources").append(nl)
                append(indent).append("    doLast {").append(nl)
                if (cleanedBody.isNotEmpty()) {
                    for (line in cleanedBody.lines()) {
                        append(if (line.isBlank()) "" else "    $line").append(nl)
                    }
                }
                append(indent).append("    }").append(nl)
                append(indent).append("}")
            }
            text = text.substring(0, foundStart) + replacement + text.substring(closeBrace + 1)
            adaptedTasks += taskName
            searchFrom = foundStart + replacement.length
        }
        for (tn in adaptedTasks.distinct()) {
            if (!Regex("""\b(?:classes|jar)\.dependsOn\s*[( ]?\s*['"]?${Regex.escape(tn)}['"]?""").containsMatchIn(text)) {
                text += "${nl}classes.dependsOn '$tn'${nl}"
            }
        }
        return text
    }

    private fun editDistanceAtMostOne(a: String, b: String): Boolean {
        if (a == b) return true
        if (kotlin.math.abs(a.length - b.length) > 1) return false
        var i = 0
        var j = 0
        var edits = 0
        while (i < a.length && j < b.length) {
            if (a[i] == b[j]) {
                i++; j++
            } else {
                if (++edits > 1) return false
                if (a.length > b.length) i++
                else if (b.length > a.length) j++
                else { i++; j++ }
            }
        }
        return edits + (a.length - i) + (b.length - j) <= 1
    }

    internal fun rewriteMultiModuleRootBuildGradle(source: String, prunedPlatforms: List<String> = emptyList()): String {
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        var text = source
        text = text.replace(Regex("""(?m)^[ \t]*apply\s+plugin\s*:\s*['"]maven['"][^\r\n]*\r?\n?"""), "")
        text = text.replace(Regex("""(\bversion\s*=\s*["'])1\.16\.[0-9]+(-[^"'\r\n]+["'])"""), "${'$'}1$TARGET_MC_VERSION${'$'}2")
        text = text.replace(Regex("""(\bext\.shadowVersion\s*=\s*['"])[^'"]+(['"])"""), "${'$'}17.1.2${'$'}2")
        text = text.replace(Regex("""(?m)^([ \t]*defaultTasks\b[^\r\n]*)$""")) { m ->
            val kept = Regex("""(['"])([^'"]+)\1""").findAll(m.groupValues[1])
                .map { it.groupValues[2] }
                .filter { it !in setOf("install", "createReleaseJar") }
                .toList()
            if (kept.isEmpty()) "// ${m.groupValues[1].trimStart()}"
            else "${m.groupValues[1].takeWhile { it == ' ' || it == '\t' }}defaultTasks ${kept.joinToString(", ") { "'$it'" }}"
        }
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
        var text = source
        text = text.replace(Regex("""(?m)^[ \t]*jcenter\(\)[ \t]*\r?\n?"""), "")
        text = text.replace(
            Regex("""classpath\s+['"]com\.github\.jengelman\.gradle\.plugins:shadow:[456]\.[^'"]+['"]"""),
            "classpath 'gradle.plugin.com.github.johnrengelman:shadow:7.1.2'"
        )
        val hasCompileDeps = Regex("""(?m)^[ \t]*compile\b([ \t]*\(|[ \t]+)""").containsMatchIn(SourceMask.mask(text))
        if (hasCompileDeps) {
            text = text.replace(Regex("""(?m)^([ \t]*)id\s+['"]java['"][ \t]*(?=\r?$)"""), "${'$'}1id 'java-library'")
            text = text.replace(Regex("""(?m)^([ \t]*)apply\s+plugin\s*:\s*['"]java['"][ \t]*(?=\r?$)"""), "${'$'}1apply plugin: 'java-library'")
            text = text.replace(Regex("""(?m)^([ \t]*)compile\b([ \t]*\(|[ \t]+)"""), "${'$'}1api${'$'}2")
        }
        val commonShadowRegex = Regex("""(?m)^[ \t]*id\s*\(?[ \t]*['"]com\.github\.johnrengelman\.shadow['"][ \t]*\)?(?:[ \t]+version[ \t]+['"][^'"]+['"])?[^\r\n]*\r?\n?""")
        if (commonShadowRegex.containsMatchIn(text)) {
            text = text.replace(commonShadowRegex, "")
            text = text.replace(Regex("""(?m)^[ \t]*plugins\s*\{\s*\}[ \t]*\r?\n?"""), "")
            val bsBlock = "buildscript {${nl}    repositories { gradlePluginPortal(); mavenCentral() }${nl}    dependencies { classpath 'gradle.plugin.com.github.johnrengelman:shadow:7.1.2' }${nl}}"
            val hasPlugins = Regex("""(?m)^[ \t]*plugins\s*\{""").containsMatchIn(SourceMask.mask(text))
            if ("gradle.plugin.com.github.johnrengelman:shadow" !in text) {
                text = if (hasPlugins) {
                    text.replaceFirst(Regex("""(?m)^([ \t]*plugins\s*\{)"""), "$bsBlock${nl}${nl}${'$'}1")
                } else {
                    "$bsBlock${nl}${nl}$text"
                }
            }
            if (!Regex("""apply\s+plugin\s*:\s*['"]com\.github\.johnrengelman\.shadow['"]""").containsMatchIn(text)) {
                val pluginsBlock = Regex("""(?s)(plugins\s*\{[^}]*\})""")
                text = if (pluginsBlock.containsMatchIn(text)) {
                    text.replaceFirst(pluginsBlock, "${'$'}1${nl}apply plugin: 'com.github.johnrengelman.shadow'")
                } else {
                    text.replaceFirst(bsBlock, "$bsBlock${nl}apply plugin: 'com.github.johnrengelman.shadow'")
                }
            }
        }
        text = text.replace(Regex("""(?m)^([ \t]*)runtime\b([ \t]*\(|[ \t]+)"""), "${'$'}1runtimeOnly${'$'}2")
        text = text.replace(Regex("""(?m)^([ \t]*)testCompile\b([ \t]*\(|[ \t]+)"""), "${'$'}1testImplementation${'$'}2")
        text = text.replace(Regex("""(?m)^([ \t]*)classifier(?:\s*=\s*|\s+)(['"][^'"]*['"])[ \t]*(?=\r?$)"""), "${'$'}1archiveClassifier.set(${'$'}2)")
        text = text.replace(Regex("""(?m)^([ \t]*)destinationDir\s*=\s*project\.distsDir[ \t]*(?=\r?$)"""), "${'$'}1destinationDirectory.set(layout.buildDirectory.dir(\"distributions\"))")
        text = text.replace(Regex("""(?m)^([ \t]*)destinationDir\s*=\s*([^\r\n]+?)[ \t]*(?=\r?$)"""), "${'$'}1destinationDirectory.set(${'$'}2)")
        text = text.replace(Regex("""(?m)^([ \t]*)archiveName\s*=\s*([^\r\n]+?)[ \t]*(?=\r?$)"""), "${'$'}1archiveFileName.set(${'$'}2)")
        if ("sourceCompatibility" !in text && "JavaLanguageVersion" !in text) {
            text += "${nl}java {${nl}    sourceCompatibility = JavaVersion.VERSION_17${nl}    targetCompatibility = JavaVersion.VERSION_17${nl}}${nl}"
        }
        if ("options.encoding" !in text) {
            text += "${nl}tasks.withType(JavaCompile).configureEach { options.encoding = 'UTF-8' }${nl}"
        }
        if (("shadowJar" in text || "jar" in text) && "duplicatesStrategy" !in text) {
            text += "${nl}tasks.withType(Jar).configureEach { duplicatesStrategy = DuplicatesStrategy.EXCLUDE }${nl}"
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

    private fun rewriteProperties(source: String): String {
        var text = source
        text = text.replace(Regex("""(?mi)^([ \t]*(?:mod[._])?version[ \t]*=[ \t]*)[vV](\d\S*[ \t]*)(?=\r?$)"""), "${'$'}1${'$'}2")
        text = text.replace(Regex("""(?mi)^([ \t]*[A-Za-z0-9_.]*(?:mc|minecraft)[._]?version[ \t]*=[ \t]*|[ \t]*version[._](?:mc|minecraft)[ \t]*=[ \t]*)1\.16\.[0-9]+[ \t]*(?=\r?$)"""), "${'$'}1$TARGET_MC_VERSION")
        text = text.replace(Regex("""(?mi)^([ \t]*[A-Za-z0-9_.]*(?:mc|minecraft)[._]?(?:version[._]?)?range[ \t]*=[ \t]*)\[1\.16[^\]\)\r\n]*[\)\]][ \t]*(?=\r?$)"""), "${'$'}1[$TARGET_MC_VERSION,1.19)")
        text = text.replace(Regex("""(?mi)^([ \t]*[A-Za-z0-9_.]*forge[._]?version[ \t]*=[ \t]*|[ \t]*version[._]forge[ \t]*=[ \t]*)3[0-9]\.\d+\.\d+[ \t]*(?=\r?$)"""), "${'$'}1$TARGET_FORGE_VERSION")
        text = text.replace(Regex("""(?mi)^([ \t]*[A-Za-z0-9_.]*forge[._]?(?:version[._]?)?range[ \t]*=[ \t]*)\[\s*3[0-9][^\]\)\r\n]*[\)\]][ \t]*(?=\r?$)"""), "${'$'}1[$TARGET_FORGE_VERSION,)")
        text = text.replace(Regex("""(?mi)^([ \t]*[A-Za-z0-9_.]*loader[._]?version[ \t]*=[ \t]*)3[0-9][ \t]*(?=\r?$)""")) { "${it.groupValues[1]}40" }
        text = text.replace(Regex("""(?mi)^([ \t]*[A-Za-z0-9_.]*loader[._]?(?:version[._]?)?range[ \t]*=[ \t]*)\[\s*3[0-9][^\]\)\r\n]*[\)\]][ \t]*(?=\r?$)"""), "${'$'}1[40,)")
        text = text.replace(Regex("""(?mi)^([ \t]*[A-Za-z0-9_.]*mappings?[._]?channel[ \t]*=[ \t]*)(?:snapshot|stable|parchment)(?:_nodoc)?[ \t]*(?=\r?$)"""), "${'$'}1official")
        text = text.replace(Regex("""(?mi)^([ \t]*[A-Za-z0-9_.]*mappings?[._]?version[ \t]*=[ \t]*)(?:20\d{6}-1\.16\.\d|\d+\.\d+-1\.16\.\d|1\.16\.\d)[ \t]*(?=\r?$)"""), "${'$'}1$TARGET_MC_VERSION")
        text = text.replace(Regex("""[ \t]*-DsocksProxy(?:Host|Port)=\S+"""), "")
        text = text.replace(Regex("""(?mi)^[ \t]*org\.gradle\.java\.home[ \t]*=.*?(?=\r?$)"""), "# org.gradle.java.home removed for JDK 17 target")
        return text
    }

    private fun rewriteWrapperProperties(source: String): String {
        var text = source.replace(
            Regex("""(?m)^distributionUrl=.*$"""),
            "distributionUrl=$TARGET_GRADLE_DIST"
        )
        text = if (Regex("""(?m)^distributionSha256Sum=""").containsMatchIn(text)) {
            text.replace(Regex("""(?m)^distributionSha256Sum=.*$"""), "distributionSha256Sum=$TARGET_GRADLE_SHA")
        } else {
            text.trimEnd() + "\ndistributionSha256Sum=$TARGET_GRADLE_SHA\n"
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
                            .removePrefix("1.18.2-")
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
                                val resolvedVer = if (rawVer == null || rawVer.contains("\${")) {
                                    manifestVersion ?: coordVer
                                } else {
                                    rawVer
                                }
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
        text = text.replace(
            Regex("""(?m)^(\s*version\s*=\s*["'])[vV](\d[^"'\r\n]*["'])"""),
            "${'$'}1${'$'}2"
        )
        text = text.replace(
            Regex("""(?m)^(\s*loaderVersion\s*=\s*["'])\[\s*3[0-9]\s*,[^\]]*\)(["'])"""),
            "${'$'}1[40,)${'$'}2"
        )
        // Update forge, minecraft, and catalog-resolved dependency versionRanges
        val lines = text.lines()
        val out = ArrayList<String>(lines.size)
        var currentDepModId: String? = null
        for (line in lines) {
            val trimmed = line.substringBefore('#').trim()
            if (trimmed.startsWith("[[")) {
                currentDepModId = null
            } else {
                Regex("""^modId\s*=\s*["']([^"']+)["']""").find(trimmed)?.let {
                    currentDepModId = it.groupValues[1]
                }
            }
            var updated = line
            if (currentDepModId == "forge" && trimmed.startsWith("versionRange")) {
                updated = line.replace(Regex("""(["'])\[[^"'\r\n]+[)\]]\1"""), "\"[40.3.0,)\"")
            } else if (currentDepModId == "minecraft" && trimmed.startsWith("versionRange")) {
                updated = line.replace(Regex("""(["'])\[1\.16[^"'\r\n]*\1"""), "\"[1.18.2,1.19)\"")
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

    private fun rewriteMixinConfig(source: String): String {
        val cleaned = source.replace(Regex(""",(\s*[\]}])"""), "$1")
        val parsed = runCatching { Json.parseToJsonElement(cleaned) as? JsonObject }.getOrNull()
        var text = source.replace(Regex("""("compatibilityLevel"\s*:\s*")JAVA_(?:8|1_8|11|16)(")"""), "${'$'}1JAVA_17${'$'}2")
        text = text.replace(Regex("""("minVersion"\s*:\s*")0\.[78]\.[0-4](")"""), "${'$'}10.8.5${'$'}2")
        if (parsed != null && "compatibilityLevel" !in parsed) {
            text = text.replaceFirst("{", "{\n  \"compatibilityLevel\": \"JAVA_17\",")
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
            if (parts.size == 2) {
                return@joinToString "$modifier $newClass$comment"
            }
            val member = parts[2]
            val rewrittenMember = rewriteAtMember(newClass, member, mappings, targetIndex)
            val rest = if (parts.size > 3) " " + parts.drop(3).joinToString(" ") else ""
            "$modifier $newClass $rewrittenMember$rest$comment"
        }
    }

    private fun rewriteAtMember(
        newClass: String,
        member: String,
        mappings: Forge1165To1182Mappings,
        targetIndex: Forge1165SdkIndex,
    ): String {
        if (member == "*" || member == "*()") return member
        val paren = member.indexOf('(')
        if (paren < 0) {
            // Field entry (could be field_XXXX_x or MCP name or already Mojmap/1.18 SRG)
            if (Regex("""^f_\d+_$""").matches(member)) return member
            val mapped = mappings.mapField(newClass, member, targetIndex)
            if (mapped != null && mapped.srgName.isNotEmpty()) return mapped.srgName
            val srg = mappings.srgField(newClass, member, targetIndex)
            return srg ?: member
        }
        val oldName = member.substring(0, paren)
        val oldDesc = member.substring(paren)
        val newDesc = remapJvmDescriptor(oldDesc, mappings, targetIndex)
        if (oldName == "<init>") return "<init>$newDesc"
        if (Regex("""^m_\d+_$""").matches(oldName)) return "$oldName$newDesc"
        val arity = Forge1165SdkIndex.descriptorArity(newDesc)
        val candidates = mappings.mapMethod(newClass, oldName, arity, targetIndex)
        val exact = candidates.firstOrNull { it.desc == newDesc } ?: candidates.singleOrNull()
        if (exact != null && exact.srgName.isNotEmpty()) return "${exact.srgName}${exact.desc}"
        val srg = mappings.srgMethod(newClass, oldName, newDesc, targetIndex)
        return if (srg != null) "$srg$newDesc" else "$oldName$newDesc"
    }

    internal fun remapJvmDescriptor(
        desc: String,
        mappings: Forge1165To1182Mappings,
        targetIndex: Forge1165SdkIndex?,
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
                c == '/' && next == '/' -> {
                    i += 2
                    while (i < n && source[i] != '\n') i++
                }
                c == '/' && next == '*' -> {
                    i += 2
                    while (i < n) {
                        if (source[i] == '*' && i + 1 < n && source[i + 1] == '/') {
                            i += 2
                            break
                        }
                        if (source[i] == '\n') out.append('\n')
                        i++
                    }
                }
                c == '\'' || c == '"' -> {
                    val triple = i + 2 < n && source[i + 1] == c && source[i + 2] == c
                    val delimLen = if (triple) 3 else 1
                    repeat(delimLen) { out.append(source[i++]) }
                    while (i < n) {
                        if (triple) {
                            if (i + 2 < n && source[i] == c && source[i + 1] == c && source[i + 2] == c) {
                                repeat(3) { out.append(source[i++]) }
                                break
                            }
                            if (source[i] == '\\' && i + 1 < n) {
                                out.append(source[i++])
                            }
                            out.append(source[i++])
                        } else {
                            val ch = source[i]
                            if (ch == '\\' && i + 1 < n) {
                                out.append(source[i++])
                                out.append(source[i++])
                            } else {
                                out.append(source[i++])
                                if (ch == c || ch == '\n') break
                            }
                        }
                    }
                }
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString()
    }
}
