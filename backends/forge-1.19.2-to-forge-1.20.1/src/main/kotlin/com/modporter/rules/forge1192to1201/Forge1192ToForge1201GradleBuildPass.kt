package com.modporter.rules.forge1192to1201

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
 * Retargets Forge 1.19.2 Gradle builds, properties, wrapper, mods.toml, Mixin configs,
 * and AccessTransformers to Forge 1.20.1 (47.4.0, official Mojang mappings, Java 17).
 */
internal class Forge1192ToForge1201GradleBuildPass(
    private val sdkContext: Forge1192SdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.19.2 -> 1.20.1 Gradle, FML & AT build migration"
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
        const val TARGET_MC_VERSION = "1.20.1"
        const val TARGET_FORGE_VERSION = "47.4.0"
        const val TARGET_GRADLE_DIST = "https\\://services.gradle.org/distributions/gradle-8.8-bin.zip"
        const val TARGET_GRADLE_SHA = "a4b4158601f8636cdeeab09bd76afb640030bb5b144aafe261a5e8af027dc612"
        private const val WRAPPER_PAYLOAD_RESOURCE = "/modporter/legacy-resolver/gradle/wrapper/gradle-wrapper.payload"

        const val RULE_GRADLE = "forge1192-1201.gradle-build"
        const val RULE_PROPERTIES = "forge1192-1201.gradle-properties"
        const val RULE_WRAPPER = "forge1192-1201.gradle-wrapper"
        const val RULE_MODS_TOML = "forge1192-1201.mods-toml"
        const val RULE_MIXIN_CONFIG = "forge1192-1201.mixin-config"
        const val RULE_ACCESS_TRANSFORMER = "forge1192-1201.access-transformer"

        internal fun remapJvmDescriptor(
            desc: String,
            mappings: Forge1192ToForge1201Mappings,
            targetIndex: Forge1192SdkIndex?,
        ): String = Regex("""L([^;]+);""").replace(desc) { m ->
            val fqn = m.groupValues[1].replace('/', '.')
            val mapped = mappings.mapClassName(fqn, targetIndex).replace('.', '/')
            "L$mapped;"
        }
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        if (sdkContext.sdkPair == null) {
            return PassResult(
                name,
                emptyList(),
                errors = listOf("Forge 1.19.2 -> 1.20.1 requires --sdk-lock with named 1.19.2 and 1.20.1 SDK jars"),
                registeredRuleIds = registeredRuleIds,
            )
        }
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()

        if (Files.isRegularFile(project.resolve("build.gradle.kts"))) {
            return PassResult(name, emptyList(), errors = listOf("Kotlin DSL build.gradle.kts is not yet supported on ForgeGradle 6"))
        }

        val forgeRoot = Forge1192JavaLayout.forgeModuleRoot(project)
        val isMultiModule = forgeRoot != project
        val commonRoots = if (isMultiModule) Forge1192JavaLayout.commonModuleRoots(project) else emptyList()
        val prunedPlatforms = if (isMultiModule) Forge1192JavaLayout.nonForgePlatformSubprojects(project) else emptyList()
        val commonShadowProjects = linkedSetOf<String>()

        val resourceRoots = Forge1192JavaLayout.resourceRoots(project)
        val mixinConfigs = discoverMixinConfigs(resourceRoots)
        val hasMixinConfig = mixinConfigs.isNotEmpty()
        val hasMainModsToml = resourceRoots.any { Files.isRegularFile(it.resolve("META-INF/mods.toml")) }
        val usesCheckerQual = Forge1192JavaLayout.javaFiles(project).any { "org.checkerframework." in Forge1192JavaLayout.readUtf8(it) }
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
            for (sp in Forge1192JavaLayout.settingsSubprojects(project)) {
                val dir = Forge1192JavaLayout.subprojectDir(project, sp)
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
                        "1.19.2 common build", "1.20.1 / Gradle 8 / Java 17", Confidence.HIGH, RULE_GRADLE)
                    if (apply) Files.writeString(subBuild, subAfter, UTF_8)
                }
            }
            val rootBuildRel = Path.of("build.gradle")
            val rootBuildFile = project.resolve(rootBuildRel)
            if (Files.isRegularFile(rootBuildFile)) {
                val rootBefore = Files.readString(rootBuildFile, UTF_8)
                val rootAfter = rewriteMultiModuleRootBuildGradle(rootBefore, prunedPlatforms)
                if (rootAfter != rootBefore) {
                    changes += Change(rootBuildRel, 1, "Upgrade multi-module root build.gradle for Gradle 8 and Forge 1.20.1",
                        "1.19.2 root build", "1.20.1 / Gradle 8", Confidence.HIGH, RULE_GRADLE)
                    if (apply) Files.writeString(rootBuildFile, rootAfter, UTF_8)
                }
            }
        }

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
                    changes += Change(depAtRel, 1, "Extract AccessTransformer entries from staged 1.20.1 dependency JARs",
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
                changes += Change(buildRel, 1, "Upgrade ForgeGradle build to Forge 1.20.1-$TARGET_FORGE_VERSION / official mappings",
                    "1.19.2", "1.20.1-$TARGET_FORGE_VERSION", Confidence.HIGH, RULE_GRADLE)
                if (apply) Files.writeString(buildFile, after, UTF_8)
            }
        }

        val settingsRel = Path.of("settings.gradle")
        val settingsFile = project.resolve(settingsRel)
        val settingsKtsFile = project.resolve("settings.gradle.kts")
        if (Files.isRegularFile(settingsFile)) {
            val before = Files.readString(settingsFile, UTF_8)
            val after = rewriteSettingsGradle(before, prunedPlatforms)
            if (after != before) {
                changes += Change(settingsRel, 1, "Update settings.gradle pluginManagement for ForgeGradle 6",
                    "settings.gradle", "ForgeGradle 6 repositories", Confidence.HIGH, RULE_GRADLE)
                if (apply) Files.writeString(settingsFile, after, UTF_8)
            }
        } else if (!Files.isRegularFile(settingsKtsFile)) {
            val generated = rewriteSettingsGradle("")
            changes += Change(settingsRel, 1, "Create minimal settings.gradle with ForgeGradle 6 pluginManagement repositories",
                "(missing)", "settings.gradle", Confidence.HIGH, RULE_GRADLE)
            if (apply) Files.writeString(settingsFile, generated, UTF_8)
        }

        val propDirs = listOf(project, forgeRoot).distinct()
        for (dir in propDirs) {
            for (propsName in listOf("gradle.properties", "build.properties")) {
                val propsFile = dir.resolve(propsName)
                if (Files.isRegularFile(propsFile)) {
                    val propsRel = project.relativize(propsFile)
                    val before = Files.readString(propsFile, UTF_8)
                    val buildText = dir.resolve("build.gradle").takeIf { Files.isRegularFile(it) }
                        ?.let { Files.readString(it, UTF_8) } ?: ""
                    val after = rewriteProperties(before, buildText)
                    if (after != before) {
                        changes += Change(propsRel, 1, "Update $propsName Minecraft/Forge/mapping properties to 1.20.1",
                            "1.19.2", "1.20.1", Confidence.HIGH, RULE_PROPERTIES)
                        if (apply) Files.writeString(propsFile, after, UTF_8)
                    }
                }
            }
        }

        for (dir in propDirs) {
            ensureGradleWrapper(project, dir, apply, changes)
        }

        for (root in resourceRoots) {
            val modsToml = root.resolve("META-INF/mods.toml")
            if (Files.isRegularFile(modsToml)) {
                val before = Files.readString(modsToml, UTF_8)
                val after = rewriteModsToml(before)
                if (after != before) {
                    changes += Change(project.relativize(modsToml), 1, "Update META-INF/mods.toml loader/minecraft/forge ranges for 1.20.1",
                        "1.19.2", "1.20.1", Confidence.HIGH, RULE_MODS_TOML)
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
                            changes += Change(project.relativize(mixinFile), 1, "Update Mixin configuration for Forge 1.20.1 / Java 17",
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
                changes += Change(project.relativize(atPath), 1, "Retarget AccessTransformer class and SRG entries to Forge 1.20.1",
                    "1.19.2 AT", "1.20.1 AT", Confidence.HIGH, RULE_ACCESS_TRANSFORMER)
                if (apply) Files.writeString(atPath, after, UTF_8)
            }
        }

        return PassResult(name, changes, errors, registeredRuleIds = registeredRuleIds)
    }

    private fun ensureGradleWrapper(
        project: Path,
        dir: Path,
        apply: Boolean,
        changes: MutableList<Change>,
    ) {
        val wrapperFile = dir.resolve("gradle/wrapper/gradle-wrapper.properties")
        val defaultProps = """
            distributionBase=GRADLE_USER_HOME
            distributionPath=wrapper/dists
            distributionUrl=$TARGET_GRADLE_DIST
            networkTimeout=10000
            zipStoreBase=GRADLE_USER_HOME
            zipStorePath=wrapper/dists
            distributionSha256Sum=$TARGET_GRADLE_SHA
        """.trimIndent() + "\n"
        if (Files.isRegularFile(wrapperFile)) {
            val wrapperRel = project.relativize(wrapperFile)
            val before = Files.readString(wrapperFile, UTF_8)
            val after = rewriteWrapperProperties(before)
            if (after != before) {
                changes += Change(wrapperRel, 1, "Upgrade Gradle wrapper to 8.8 for ForgeGradle 6",
                    "wrapper", "gradle-8.8-bin.zip", Confidence.HIGH, RULE_WRAPPER)
                if (apply) Files.writeString(wrapperFile, after, UTF_8)
            }
        } else {
            changes += Change(project.relativize(wrapperFile), 1, "Create missing Gradle 8.8 wrapper properties",
                "", "gradle-8.8-bin.zip", Confidence.HIGH, RULE_WRAPPER)
            if (apply) {
                Files.createDirectories(wrapperFile.parent)
                Files.writeString(wrapperFile, defaultProps, UTF_8)
            }
        }

        val wrapperJar = dir.resolve("gradle/wrapper/gradle-wrapper.jar")
        if (!Files.isRegularFile(wrapperJar)) {
            changes += Change(project.relativize(wrapperJar), 1, "Restore missing gradle-wrapper.jar for Gradle 8.8",
                "", "gradle-wrapper.jar", Confidence.HIGH, RULE_WRAPPER)
            if (apply) {
                Files.createDirectories(wrapperJar.parent)
                val stream = javaClass.getResourceAsStream(WRAPPER_PAYLOAD_RESOURCE)
                    ?: Path.of("gradle/wrapper/gradle-wrapper.jar").takeIf { Files.isRegularFile(it) }?.let { Files.newInputStream(it) }
                    ?: error("Missing embedded Gradle wrapper resource $WRAPPER_PAYLOAD_RESOURCE")
                stream.use { Files.copy(it, wrapperJar, StandardCopyOption.REPLACE_EXISTING) }
            }
        }

        val gradlewBat = dir.resolve("gradlew.bat")
        if (!Files.isRegularFile(gradlewBat)) {
            changes += Change(project.relativize(gradlewBat), 1, "Restore missing gradlew.bat", "", "gradlew.bat", Confidence.HIGH, RULE_WRAPPER)
            if (apply) {
                Files.writeString(gradlewBat, DEFAULT_GRADLEW_BAT, UTF_8)
            }
        }
        val gradlewSh = dir.resolve("gradlew")
        if (!Files.isRegularFile(gradlewSh)) {
            changes += Change(project.relativize(gradlewSh), 1, "Restore missing gradlew", "", "gradlew", Confidence.HIGH, RULE_WRAPPER)
            if (apply) {
                Files.writeString(gradlewSh, DEFAULT_GRADLEW_SH, UTF_8)
                gradlewSh.toFile().setExecutable(true)
            }
        }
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
        val isApOnly: Boolean = false,
        val compileOnlyOnly: Boolean = false,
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

    internal data class MixinConfigSpec(val fileName: String, val refmap: String?)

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
        for (javaFile in Forge1192JavaLayout.javaFiles(scanRoot)) {
            val content = Forge1192JavaLayout.readUtf8(javaFile)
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
        for (candidate in candidates) {
            val coord = candidate.entry.coordinate.lowercase()
            val module = candidate.entry.sourceModule.lowercase()
            val artifact = module.substringAfter(':')
            val stemArtifact = artifact.removeSuffix("-forge").removeSuffix("-1.19.2").removeSuffix("-1.20.1")
            val compactStem = stemArtifact.replace("-", "").replace("_", "")
            val gradleMatch = module in lowerText || coord in lowerText ||
                boundedTokenInText(lowerText, artifact) ||
                (compactStem.length >= 6 && boundedTokenInText(lowerCompact, compactStem))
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
                val jarName = candidate.artifact.fileName.toString()
                val isApOnly = isAnnotationProcessorOnlyJar(candidate.artifact)
                val targetDir = if (isApOnly) forgeRoot.resolve("libs-ap") else libsDir
                val targetJar = targetDir.resolve(jarName)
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
                staged.add(StagedLib(jarName, artifact, blankCoord, tokens, candidate.artifact, module, module.substringBefore(':', ""), isApOnly))
                if (apply) {
                    Files.createDirectories(targetDir)
                    Files.copy(candidate.artifact, targetJar, StandardCopyOption.REPLACE_EXISTING)
                }
                // Extract pure non-mod nested jarjar libraries (e.g. bundled math libs) as compileOnly in libs-ap/
                if (!isApOnly) {
                    runCatching {
                        java.util.zip.ZipFile(candidate.artifact.toFile()).use { zf ->
                            for (entry in zf.entries()) {
                                if (!entry.name.startsWith("META-INF/jarjar/") || !entry.name.endsWith(".jar")) continue
                                val nestedName = entry.name.substringAfterLast('/')
                                if (nestedName.isBlank()) continue
                                val nestedDir = forgeRoot.resolve("libs-ap")
                                val nestedTmp = Files.createTempFile("mp-jarjar-", ".jar")
                                try {
                                    zf.getInputStream(entry).use { inp -> Files.copy(inp, nestedTmp, StandardCopyOption.REPLACE_EXISTING) }
                                    val isModOrAp = java.util.zip.ZipFile(nestedTmp.toFile()).use { nzf ->
                                        nzf.getEntry("META-INF/mods.toml") != null ||
                                            nzf.getEntry("META-INF/services/javax.annotation.processing.Processor") != null
                                    }
                                    if (!isModOrAp) {
                                        if (apply) {
                                            Files.createDirectories(nestedDir)
                                            Files.copy(nestedTmp, nestedDir.resolve(nestedName), StandardCopyOption.REPLACE_EXISTING)
                                        }
                                        val nStem = nestedName.removeSuffix(".jar")
                                        staged.add(StagedLib(nestedName, nStem, "compileonly:$nStem", emptySet(), null, "", "", isApOnly = true, compileOnlyOnly = true))
                                    }
                                } finally {
                                    Files.deleteIfExists(nestedTmp)
                                }
                            }
                        }
                    }
                }
            }
        }
        // Transitively stage mandatory META-INF/mods.toml dependencies from verified catalog entries
        // as implementation fg.deobf(...) so ForgeGradle resolves and remaps them into official mappings.
        val candidatesByModId = linkedMapOf<String, com.modporter.dependencies.PinnedPortCandidate>()
        for (candidate in candidates) {
            if (isAnnotationProcessorOnlyJar(candidate.artifact)) continue
            val (declaredIds, _) = readModsTomlIdentity(candidate.artifact)
            for (id in declaredIds) {
                candidatesByModId.putIfAbsent(id, candidate)
            }
        }
        val stagedPaths = staged.mapNotNull { it.artifactPath?.toAbsolutePath()?.normalize() }.toMutableSet()
        val stagedModIds = mutableSetOf<String>()
        val bfsQueue = java.util.ArrayDeque<Path>()
        for (lib in staged) {
            val path = lib.artifactPath ?: continue
            if (lib.isApOnly) continue
            val (declaredIds, _) = readModsTomlIdentity(path)
            stagedModIds += declaredIds
            bfsQueue.addLast(path)
        }
        while (bfsQueue.isNotEmpty()) {
            val currentJar = bfsQueue.removeFirst()
            val (_, mandatoryDeps) = readModsTomlIdentity(currentJar)
            for (depModId in mandatoryDeps) {
                if (depModId == "forge" || depModId == "minecraft" || depModId in stagedModIds) continue
                val depCand = candidatesByModId[depModId] ?: continue
                val depNorm = depCand.artifact.toAbsolutePath().normalize()
                if (!stagedPaths.add(depNorm)) continue
                val (depDeclaredIds, _) = readModsTomlIdentity(depCand.artifact)
                stagedModIds += depDeclaredIds
                val jarName = depCand.artifact.fileName.toString()
                val stem = jarName.removeSuffix(".jar")
                val lastDash = stem.lastIndexOf('-')
                val blankCoord = if (lastDash > 0) {
                    "blank:${stem.substring(0, lastDash)}:${stem.substring(lastDash + 1)}"
                } else {
                    "blank:$stem:1.0.0"
                }
                staged.add(
                    StagedLib(
                        fileName = jarName,
                        moduleKey = "",
                        blankCoord = blankCoord,
                        matchTokens = emptySet(),
                        artifactPath = depCand.artifact,
                        sourceModule = "",
                        sourceGroup = "",
                        isApOnly = false,
                        compileOnlyOnly = false,
                    ),
                )
                if (apply) {
                    Files.createDirectories(libsDir)
                    Files.copy(depCand.artifact, libsDir.resolve(jarName), StandardCopyOption.REPLACE_EXISTING)
                }
                bfsQueue.addLast(depCand.artifact)
            }
        }
        return staged
    }

    private fun readModsTomlIdentity(jarPath: Path): Pair<Set<String>, Set<String>> {
        val declared = linkedSetOf<String>()
        val mandatoryDeps = linkedSetOf<String>()
        runCatching {
            ZipFile(jarPath.toFile()).use { zf ->
                val tomlText = zf.getEntry("META-INF/mods.toml")?.let { e ->
                    zf.getInputStream(e).bufferedReader(UTF_8).readText()
                } ?: return@use
                var section = ""
                var currentDepModId: String? = null
                var currentDepMandatory = false
                fun flushDep() {
                    val id = currentDepModId
                    if (section == "dep" && !id.isNullOrBlank() && currentDepMandatory) {
                        mandatoryDeps += id.lowercase()
                    }
                    currentDepModId = null
                    currentDepMandatory = false
                }
                val modIdRegex = Regex("""^modId\s*=\s*["']([^"']+)["']""")
                val mandatoryRegex = Regex("""^mandatory\s*=\s*(true|false)\b""", RegexOption.IGNORE_CASE)
                for (rawLine in tomlText.lines()) {
                    val trimmed = rawLine.substringBefore('#').trim()
                    if (trimmed.isEmpty()) continue
                    if (trimmed.startsWith("[")) {
                        flushDep()
                        section = when {
                            trimmed == "[[mods]]" -> "mods"
                            trimmed.startsWith("[[dependencies.") -> "dep"
                            else -> ""
                        }
                        continue
                    }
                    when (section) {
                        "mods" -> modIdRegex.find(trimmed)?.let { declared += it.groupValues[1].lowercase() }
                        "dep" -> {
                            modIdRegex.find(trimmed)?.let { currentDepModId = it.groupValues[1] }
                            mandatoryRegex.find(trimmed)?.let {
                                currentDepMandatory = it.groupValues[1].equals("true", ignoreCase = true)
                            }
                        }
                    }
                }
                flushDep()
            }
        }
        mandatoryDeps.removeAll(declared)
        return declared to mandatoryDeps
    }

    private fun isAnnotationProcessorOnlyJar(jarPath: Path): Boolean = runCatching {
        ZipFile(jarPath.toFile()).use { zf ->
            zf.getEntry("META-INF/services/javax.annotation.processing.Processor") != null &&
                zf.getEntry("META-INF/mods.toml") == null
        }
    }.getOrDefault(false)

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
    ): String {
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        var text = source

        text = text.replace(Regex("""(\bminecraftVersion\s*=\s*['"])1\.19(?:\.[0-9]+)?(['"])"""), "${'$'}1$TARGET_MC_VERSION${'$'}2")
        text = text.replace(Regex("""(\bforgeVersion\s*=\s*['"])4[3-6]\.\d+\.\d+(['"])"""), "${'$'}1$TARGET_FORGE_VERSION${'$'}2")
        text = text.replace(Regex("""(\bmappingsChannel\s*=\s*['"])(?:official|parchment)(['"])"""), "${'$'}1official${'$'}2")
        text = text.replace(Regex("""(\bmappingsVersion\s*=\s*['"])[^'"]*1\.19[^'"]*(['"])"""), "${'$'}1$TARGET_MC_VERSION${'$'}2")

        text = text.replace(
            Regex("""classpath(?:\s*\(\s*|\s+)(?:group\s*:\s*['"]net\.minecraftforge\.gradle['"]\s*,\s*name\s*:\s*['"]ForgeGradle['"]\s*,\s*version\s*:\s*['"][^'"]+['"](?:\s*,\s*changing\s*:\s*(?:true|false))?|['"]net\.minecraftforge\.gradle:ForgeGradle:[^'"]+['"](?:\s*,\s*changing\s*:\s*(?:true|false))?)[ \t]*\)?(?:[ \t]*\{\s*exclude\s+group\s*:\s*['"]org\.apache\.logging\.log4j['"]\s*\})?"""),
            "classpath 'net.minecraftforge.gradle:ForgeGradle:6.0.54'"
        )
        text = text.replace(
            Regex("""(?m)^[ \t]*classpath\s+['"]org\.apache\.logging\.log4j:log4j-(?:api|core):2\.1[1-5]\.[^'"]+['"][^\r\n]*\r?\n?"""),
            ""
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
            Regex("""id\s+['"]org\.spongepowered\.mixin['"]\s+version\s+['"][^'"]+['"]"""),
            "id 'org.spongepowered.mixin' version '0.7.38'"
        )
        // Rewrite legacy or dead Maven URLs and normalize Forge maven trailing slash for offline cache parity
        text = text.replace(
            Regex("""url(?:\s*=\s*|\s+)['"]https?://(?:files\.minecraftforge\.net/maven|maven\.minecraftforge\.net)/?['"]"""),
            "url = 'https://maven.minecraftforge.net/'"
        )
        text = text.replace(
            Regex("""url(?:\s*=\s*|\s+)['"]https?://dvs1\.progwml6\.com/files/maven/?['"]"""),
            "url = 'https://maven.blamejared.com/'"
        )
        if ("buildscript" in text) {
            val bsMatch = Regex("""(?m)^buildscript\s*\{""").find(text)
            if (bsMatch != null) {
                val openIdx = bsMatch.range.last
                var depth = 1
                var i = openIdx + 1
                while (i < text.length && depth > 0) {
                    when (text[i]) {
                        '{' -> depth++
                        '}' -> depth--
                    }
                    i++
                }
                val bsBody = text.substring(openIdx + 1, (i - 1).coerceAtLeast(openIdx + 1))
                val bsRepos = mutableListOf<String>()
                val hasBsRepos = Regex("""\brepositories\s*\{""").containsMatchIn(bsBody)
                if (!hasBsRepos) {
                    bsRepos += "        maven { url = 'https://maven.minecraftforge.net/' }"
                    if ("mixingradle" in bsBody) bsRepos += "        maven { url = 'https://repo.spongepowered.org/repository/maven-public/' }"
                    bsRepos += "        gradlePluginPortal()"
                    bsRepos += "        mavenCentral()"
                    val repoBlock = "${nl}    repositories {${nl}${bsRepos.joinToString(nl)}${nl}    }"
                    text = text.substring(0, openIdx + 1) + repoBlock + text.substring(openIdx + 1)
                } else {
                    if ("gradlePluginPortal()" !in bsBody) bsRepos += "        gradlePluginPortal()"
                    if ("mixingradle" in bsBody && "repo.spongepowered.org" !in bsBody) {
                        bsRepos += "        maven { url = 'https://repo.spongepowered.org/repository/maven-public/' }"
                    }
                    if ("mavenCentral()" !in bsBody) bsRepos += "        mavenCentral()"
                    if (bsRepos.isNotEmpty()) {
                        val repoMatch = Regex("""\brepositories\s*\{""").find(bsBody)
                        if (repoMatch != null) {
                            val ins = openIdx + 1 + repoMatch.range.last + 1
                            text = text.substring(0, ins) + nl + bsRepos.joinToString(nl) + text.substring(ins)
                        }
                    }
                }
            }
        }
        text = text.replace(
            Regex("""(?m)^(?![ \t]*//)([^\r\n]*?\burl(?:\s*=\s*|\s*\(\s*|\s+)['"]http://[^'"]+['"][ \t]*\)?)(?![^\r\n]*allowInsecureProtocol)"""),
            "${'$'}1; allowInsecureProtocol = true"
        )
        text = text.replace(
            Regex("""(?m)^[ \t]*apply\s+from\s*:\s*['"]https?://[^'"\r\n]*(?:classremapper|remapper)\.gradle['"][^\r\n]*\r?\n?"""),
            ""
        )
        text = text.replace(Regex("""(?m)^[ \t]*jcenter\(\)[ \t]*\r?\n?"""), "")
        // Ensure top-level repositories blocks put Forge maven before mavenCentral() to match warmed offline cache priority.
        run {
            val topRepoHeader = Regex("""(?m)^repositories\s*\{""")
            val insertions = mutableListOf<Int>()
            for (m in topRepoHeader.findAll(text)) {
                val openIdx = m.range.last
                var depth = 1
                var i = openIdx + 1
                while (i < text.length && depth > 0) {
                    when (text[i]) {
                        '{' -> depth++
                        '}' -> depth--
                    }
                    i++
                }
                val blockBody = text.substring(openIdx + 1, (i - 1).coerceAtLeast(openIdx + 1))
                val mcIdx = blockBody.indexOf("mavenCentral()")
                val forgeIdx = blockBody.indexOf("maven.minecraftforge.net")
                if (mcIdx >= 0 && (forgeIdx < 0 || forgeIdx > mcIdx)) {
                    insertions += openIdx + 1
                }
            }
            if (insertions.isNotEmpty()) {
                val sb = StringBuilder(text)
                for (pos in insertions.asReversed()) {
                    sb.insert(pos, "${nl}    maven { url = 'https://maven.minecraftforge.net/' }")
                }
                text = sb.toString()
            }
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
        text = text.replace(Regex("""(?m)^[ \t]*apply\s+plugin\s*:\s*['"](?:com\.matthewprenger\.cursegradle|net\.darkhax\.curseforgegradle|com\.modrinth\.minotaur|org\.parchmentmc\.librarian\.forgegradle|maven)['"][^\r\n]*\r?\n?"""), "")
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
            Regex("""(['"])net\.minecraftforge:forge:1\.19(?:\.[0-9]+)?-[^'"]+\1"""),
            "'net.minecraftforge:forge:$TARGET_MC_VERSION-$TARGET_FORGE_VERSION'"
        )

        text = text.replace(
            Regex("""(?m)^([ \t]*)classifier(?:\s*=\s*|\s+)(['"][^'"]*['"])[ \t]*(?=\r?$)"""),
            "${'$'}1archiveClassifier.set(${'$'}2)"
        )
        text = text.replace(Regex("""(?m)^([ \t]*)archivesBaseName\s*=\s*([^\r\n]+)$"""), "${'$'}1base.archivesName = ${'$'}2")

        // Comment out accessTransformer = file(...) only when the referenced file does not exist on disk
        if (projectRoot != null) {
            text = Regex("""(?m)^([ \t]*)(accessTransformer\s*=\s*file\s*\(\s*['"]([^'"]+)['"]\s*\))""").replace(text) { m ->
                val indent = m.groupValues[1]
                val stmt = m.groupValues[2]
                val relTarget = m.groupValues[3]
                val resolved = projectRoot.resolve(relTarget).normalize()
                if (Files.isRegularFile(resolved)) {
                    "$indent$stmt"
                } else {
                    "$indent// Missing accessTransformer file omitted by ModPorter: $stmt"
                }
            }
            if (!Files.isDirectory(projectRoot.resolve(".git"))) {
                text = text.replace(
                    Regex("""'git [^'\r\n]*'\.execute\(\)(?:\.in)?(?:\.text)?(?:\.trim\(\))?"""),
                    "'0000000'"
                )
            }
        }

        // Guard SignJar tasks so offline/unsigned builds without keystore properties do not fail
        if ("SignJar" in text && "onlyIf" !in text.substringAfter("SignJar")) {
            text = Regex("""(?m)^([ \t]*(?:task[ \t]+\w+\s*\(\s*type\s*:\s*[^)]*SignJar[^)]*\)|tasks\.register\([^)]*SignJar[^)]*\))\s*\{)""")
                .replace(text) { m ->
                    "${m.groupValues[1]}${nl}    onlyIf { project.hasProperty('keyStore') }"
                }
        }

        if ("JavaLanguageVersion.of(" !in text) {
            text = text.replace(
                Regex("""(?m)^([ \t]*minecraft\s*\{)"""),
                "java.toolchain.languageVersion = JavaLanguageVersion.of(17)${nl}${nl}${'$'}1"
            )
        }
        if (!Regex("""finalizedBy\s*\(?\s*['"]reobfJar['"]\s*\)?""").containsMatchIn(SourceMask.mask(text)) &&
            ("jar" in text || "net.minecraftforge.gradle" in text)
        ) {
            text += "${nl}jar.finalizedBy('reobfJar')${nl}"
        }

        val (referencedLower, maskedJavaIdents, maskedJavaCompactIdents, mandatoryModIdsLower) = if (projectRoot != null) {
            val refBuf = StringBuilder()
            val maskedBuf = StringBuilder()
            val mandatoryIds = linkedSetOf<String>()
            val depHeaderRegex = Regex("""(?m)^\s*\[\[dependencies\.[^\]]+\]\]""")
            val modIdRegex = Regex("""(?m)^\s*modId\s*=\s*['"]([^'"]+)['"]""")
            val mandatoryTrueRegex = Regex("""(?m)^\s*mandatory\s*=\s*true\b""")
            for (jf in Forge1192JavaLayout.javaFiles(projectRoot)) {
                val raw = Forge1192JavaLayout.readUtf8(jf)
                refBuf.append(raw.lowercase()).append('\n')
                maskedBuf.append(SourceMask.mask(raw).lowercase()).append('\n')
            }
            for (rr in Forge1192JavaLayout.resourceRoots(projectRoot)) {
                val mt = rr.resolve("META-INF/mods.toml")
                if (Files.isRegularFile(mt)) {
                    val toml = Files.readString(mt, UTF_8)
                    refBuf.append(toml.lowercase()).append('\n')
                    val headers = depHeaderRegex.findAll(toml).toList()
                    for (idx in headers.indices) {
                        val start = headers[idx].range.last + 1
                        val end = if (idx + 1 < headers.size) headers[idx + 1].range.first else toml.length
                        val section = toml.substring(start, end).substringBefore("\n[").substringBefore("\r\n[")
                        if (mandatoryTrueRegex.containsMatchIn(section)) {
                            modIdRegex.find(section)?.groupValues?.get(1)?.lowercase()?.let { mandatoryIds += it }
                        }
                    }
                }
            }
            val maskedStr = maskedBuf.toString()
            val maskedIdents = Regex("""[a-z0-9_]+""").findAll(maskedStr).map { it.value }.toSet()
            val maskedCompactIdents = maskedIdents.map { it.replace("_", "") }.toSet()
            DepReferenceIndex(refBuf.toString(), maskedIdents, maskedCompactIdents, mandatoryIds)
        } else DepReferenceIndex("", emptySet(), emptySet(), emptySet())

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
                val curseSlug = Regex("""curse\.maven:([a-z0-9_-]+)-\d+:\d+""").find(trimmedLower)
                    ?.groupValues?.get(1)?.replace("-", "")?.replace("_", "")
                val matched = if (depConfigMatch != null) {
                    stagedLibs.firstOrNull { lib ->
                        lib.sourceModule.isNotEmpty() && lib.sourceModule in trimmedLower
                    } ?: stagedLibs.firstOrNull { lib ->
                        curseSlug != null && lib.matchTokens.any { tok -> tok == curseSlug }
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
                    val dirName = if (matched.isApOnly) "libs-ap" else "libs"
                    val fileRef = "files('$dirName/${matched.fileName}')"
                    val hasNestedAp = "annotationprocessor(" in trimmedLower
                    val hasNestedJarJar = "jarjar(" in trimmedLower
                    val hasFgDeobf = "fg.deobf" in trimmedLower
                    if (hasNestedAp) {
                        outLines += "${indent}$depConfig $fileRef"
                        outLines += "${indent}annotationProcessor $fileRef"
                        insertedLibEntries[matched.blankCoord] = outLines.lastIndex to depConfig
                    } else if (hasNestedJarJar) {
                        outLines += "${indent}$depConfig $fileRef"
                        insertedLibEntries[matched.blankCoord] = outLines.lastIndex to depConfig
                    } else if (isBundleConfig) {
                        val renderedDep = if (hasFgDeobf) "fg.deobf('${matched.blankCoord}')" else fileRef
                        outLines += "${indent}$depConfig $renderedDep"
                        insertedLibEntries[matched.blankCoord] = outLines.lastIndex to depConfig
                    } else if (matched.isApOnly || !hasFgDeobf) {
                        outLines += "${indent}$depConfig $fileRef"
                        insertedLibEntries[matched.blankCoord] = outLines.lastIndex to depConfig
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
                            outLines += "${indent}// replaced by staged 1.20.1 lib: $trimmed"
                        }
                    }
                } else if (!hasTestSources && depConfigMatch != null && depConfig in setOf("testImplementation", "testCompileOnly", "testRuntimeOnly")) {
                    val indent = line.takeWhile { it == ' ' || it == '\t' }
                    val braceDelta = line.count { it == '{' } - line.count { it == '}' }
                    if (braceDelta > 0) commentDepth = braceDelta
                    outLines += "${indent}// unused test dependency omitted (no src/test): $trimmed"
                } else if (depConfigMatch != null && "fg.deobf(" in trimmedLower && (referencedLower.isNotEmpty() || maskedJavaIdents.isNotEmpty())) {
                    val coordMatch = Regex("""['"]([A-Za-z0-9._-]+:[A-Za-z0-9._\$\{\}-]+:[^'"]+)['"]""").find(trimmed)
                    val depCoord = coordMatch?.groupValues?.get(1)?.lowercase()
                    val depGroup = depCoord?.substringBefore(':')
                    val isHostedUnreferenced = depGroup in setOf("curse.maven", "maven.modrinth") &&
                        depCoord != null &&
                        maskedJavaIdents.isNotEmpty() &&
                        isUnreferencedHostedDep(depGroup!!, depCoord, maskedJavaIdents, maskedJavaCompactIdents, mandatoryModIdsLower)
                    val isUnreferencedDevMod = referencedLower.isNotEmpty() &&
                        ("1.19" in trimmedLower || depConfig == "runtimeOnly" || "\${" in trimmedLower) &&
                        depGroup != null &&
                        ('.' in depGroup || depConfig == "runtimeOnly") &&
                        depGroup !in setOf("blank", "net.minecraftforge", "net.minecraft", "curse.maven", "maven.modrinth") &&
                        depGroup !in mandatoryModIdsLower &&
                        depGroup !in maskedJavaIdents &&
                        depGroup !in referencedLower
                    if (isHostedUnreferenced || isUnreferencedDevMod) {
                        val indent = line.takeWhile { it == ' ' || it == '\t' }
                        outLines += "${indent}// unreferenced 1.19.x dev dependency omitted: $trimmed"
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
                    val extraDeps = missingCoords.flatMap { lib ->
                        when {
                            lib.compileOnlyOnly -> listOf("    compileOnly files('libs-ap/${lib.fileName}')")
                            lib.isApOnly -> listOf(
                                "    compileOnly files('libs-ap/${lib.fileName}')",
                                "    annotationProcessor files('libs-ap/${lib.fileName}')",
                            )
                            else -> listOf("    implementation fg.deobf('${lib.blankCoord}')")
                        }
                    }.joinToString(nl)
                    text += "${nl}dependencies {${nl}$extraDeps${nl}}${nl}"
                } else if (stagedLibs.any { it.moduleKey == "staged" } && !Regex("""fileTree\s*\([^)]*['"]libs['"]""").containsMatchIn(SourceMask.mask(text))) {
                    text += "${nl}dependencies { implementation fileTree(dir: 'libs', include: ['*.jar']) }${nl}"
                }
            }
        }

        if (hasMixinConfig && "org.spongepowered:mixin" !in text) {
            text += "${nl}dependencies { annotationProcessor 'org.spongepowered:mixin:0.8.5:processor' }${nl}"
        }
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
        text = text.replace(Regex("""(\bversion\s*=\s*["'])1\.19(?:\.[0-9]+)?(-[^"'\r\n]+["'])"""), "${'$'}1$TARGET_MC_VERSION${'$'}2")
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
        var text = source
            .replace(
                Regex("""url\s*=?\s*['"]https?://files\.minecraftforge\.net/maven/?['"]"""),
                "url = 'https://maven.minecraftforge.net/'"
            )
            .replace(
                Regex("""https?://repo\.spongepowered\.org/maven/?"""),
                "https://repo.spongepowered.org/repository/maven-public/"
            )
            .replace(
                Regex("""org\.spongepowered:mixingradle:[^'"]+"""),
                "org.spongepowered:mixingradle:0.7.38"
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

    internal fun rewriteProperties(source: String, buildText: String = ""): String {
        var text = source
        text = text.replace(Regex("""(?mi)^([ \t]*(?:mod[._])?version[ \t]*=[ \t]*)[vV](\d\S*[ \t]*)(?=\r?$)"""), "${'$'}1${'$'}2")
        text = text.replace(Regex("""(?mi)^([ \t]*[A-Za-z0-9_.]*(?:mc|minecraft)[._]?version[ \t]*=[ \t]*|[ \t]*version[._](?:mc|minecraft)[ \t]*=[ \t]*)1\.19(?:\.[0-9]+)?[ \t]*(?=\r?$)"""), "${'$'}1$TARGET_MC_VERSION")
        text = text.replace(Regex("""(?mi)^([ \t]*[A-Za-z0-9_.]*(?:forge[._]?(?:mc|minecraft)|(?:mc|minecraft)[._]?forge)[A-Za-z0-9_.]*[ \t]*=[ \t]*)1\.19(?:\.[0-9]+)?-4[3-6]\.\d+\.\d+[ \t]*(?=\r?$)"""), "${'$'}1$TARGET_MC_VERSION-$TARGET_FORGE_VERSION")
        text = text.replace(Regex("""(?mi)^([ \t]*[A-Za-z0-9_.]*(?:mc|minecraft)[._]?(?:version[._]?)?range[ \t]*=[ \t]*)\[1\.19[^\]\)\r\n]*[\)\]][ \t]*(?=\r?$)"""), "${'$'}1[$TARGET_MC_VERSION,1.21)")
        text = text.replace(Regex("""(?mi)^([ \t]*[A-Za-z0-9_.]*forge[._]?version[ \t]*=[ \t]*|[ \t]*version[._]forge[ \t]*=[ \t]*)4[3-6]\.\d+\.\d+[ \t]*(?=\r?$)"""), "${'$'}1$TARGET_FORGE_VERSION")
        text = text.replace(Regex("""(?mi)^([ \t]*[A-Za-z0-9_.]*forge[._]?(?:version[._]?)?range[ \t]*=[ \t]*)\[\s*4[3-6][^\]\)\r\n]*[\)\]][ \t]*(?=\r?$)"""), "${'$'}1[$TARGET_FORGE_VERSION,)")
        text = text.replace(Regex("""(?mi)^([ \t]*[A-Za-z0-9_.]*loader[._]?version[ \t]*=[ \t]*)4[3-6][ \t]*(?=\r?$)""")) { "${it.groupValues[1]}47" }
        text = text.replace(Regex("""(?mi)^([ \t]*[A-Za-z0-9_.]*loader[._]?(?:version[._]?)?range[ \t]*=[ \t]*)\[\s*(?:[1-3]?\d|4[0-6])\s*,[^\]\)\r\n]*[\)\]][ \t]*(?=\r?$)"""), "${'$'}1[47,)")
        text = text.replace(Regex("""(?mi)^([ \t]*[A-Za-z0-9_.]*mappings?[._]?channel[ \t]*=[ \t]*)(?:official|parchment)[ \t]*(?=\r?$)"""), "${'$'}1official")
        text = text.replace(Regex("""(?mi)^([ \t]*[A-Za-z0-9_.]*(?:mappings?[._]?version|mcp_mappings)[ \t]*=[ \t]*)(?:\d{4}\.\d{2}\.\d{2}-1\.19(?:\.\d)?|1\.19(?:\.\d)?)[ \t]*(?=\r?$)"""), "${'$'}1$TARGET_MC_VERSION")
        if ("mezz.jei" in buildText) {
            text = text.replace(Regex("""(?m)^([ \t]*jei_version[ \t]*=[ \t]*)11\.81\.0\.1103[ \t]*(?=\r?$)""")) { "${it.groupValues[1]}15.2.0.22" }
        }
        if ("vazkii.botania" in buildText) {
            text = text.replace(Regex("""(?m)^([ \t]*botania[ \t]*=[ \t]*)1\.19\.2-440\.2-FORGE[ \t]*(?=\r?$)""")) { "${it.groupValues[1]}1.20.1-441-FORGE-SNAPSHOT" }
        }
        text = text.replace(Regex("""[ \t]*-DsocksProxy(?:Host|Port)=\S+"""), "")
        text = text.replace(Regex("""(?mi)^[ \t]*org\.gradle\.java\.home[ \t]*=.*?(?=\r?$)"""), "# org.gradle.java.home removed for JDK 17 target")
        return text
    }

    private fun rewriteWrapperProperties(source: String): String {
        var text = source.replace(Regex("""(?m)^distributionUrl=.*$"""), "distributionUrl=$TARGET_GRADLE_DIST")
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
                            .removePrefix("1.20.1-")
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
        text = text.replace(Regex("""(?m)^(\s*loaderVersion\s*=\s*["'])\[\s*(?:[1-3]?\d|4[0-6])\s*,[^\]]*\)(["'])"""), "${'$'}1[47,)${'$'}2")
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
            if (trimmed.startsWith("modId") && currentDepModId != null && currentDepModId !in catalogDepVersions) {
                val normalized = currentDepModId!!.replace(Regex("""\d+$"""), "")
                if (normalized != currentDepModId && normalized in catalogDepVersions) {
                    updated = line.replace(Regex("""(["'])${Regex.escape(currentDepModId!!)}\1"""), "\"$normalized\"")
                    currentDepModId = normalized
                }
            }
            if (currentDepModId == "forge" && trimmed.startsWith("versionRange")) {
                updated = line.replace(Regex("""(["'])\[[^"'\r\n]+[)\]]\1"""), "\"[47,)\"")
            } else if (currentDepModId == "minecraft" && trimmed.startsWith("versionRange")) {
                updated = line.replace(Regex("""(["'])\[1\.19[^"'\r\n]*\1"""), "\"[1.20.1,1.21)\"")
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
            if (parts.size == 2) return@joinToString "$modifier $newClass$comment"
            val member = parts[2]
            val commentHint = Regex("""#\s*([A-Za-z_][A-Za-z0-9_]*)\b""").find(comment)?.groupValues?.get(1)
            val rewrittenMember = rewriteAtMember(newClass, member, mappings, targetIndex, commentHint)
            val rest = if (parts.size > 3) " " + parts.drop(3).joinToString(" ") else ""
            "$modifier $newClass $rewrittenMember$rest$comment"
        }
    }

    private fun rewriteAtMember(
        newClass: String,
        member: String,
        mappings: Forge1192ToForge1201Mappings,
        targetIndex: Forge1192SdkIndex,
        commentHint: String? = null,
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
        if (Regex("""^m_\d+_$""").matches(oldName)) {
            val targetSrg = mappings.resolveSrg1201Method(newClass, oldName, newDesc, commentHint, targetIndex) ?: oldName
            return "$targetSrg$newDesc"
        }
        val arity = Forge1192SdkIndex.descriptorArity(newDesc)
        val candidates = mappings.mapMethod(newClass, oldName, arity, targetIndex)
        val exact = candidates.firstOrNull { it.desc == newDesc } ?: candidates.singleOrNull()
        if (exact != null && exact.srgName.isNotEmpty()) return "${exact.srgName}${exact.desc}"
        val srg = mappings.srgMethod(newClass, oldName, newDesc, targetIndex)
        return if (srg != null) "$srg$newDesc" else "$oldName$newDesc"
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

    private data class DepReferenceIndex(
        val referencedLower: String,
        val maskedJavaIdents: Set<String>,
        val maskedJavaCompactIdents: Set<String>,
        val mandatoryModIdsLower: Set<String>,
    )

    private fun isUnreferencedHostedDep(
        depGroup: String,
        depCoord: String,
        maskedJavaIdents: Set<String>,
        maskedJavaCompactIdents: Set<String>,
        mandatoryModIdsLower: Set<String>,
    ): Boolean {
        val artifactPart = depCoord.substringAfter(':').substringBefore(':')
        val slug = if (depGroup == "curse.maven") {
            artifactPart.replace(Regex("""-(?:\d+|\$\{[^}]+\})$"""), "")
        } else {
            artifactPart
        }
        val baseSlug = slug
            .replace(Regex("""-(?:forge|fabric|neoforge|quilt|common|api|lib|mc\d[\d.]*|\d[\d.+-]*)+$"""), "")
            .ifBlank { slug }
        val genericTokens = setOf(
            "forge", "fabric", "neoforge", "quilt", "common",
            "client", "server", "mod", "api", "lib", "core", "minecraft",
        )
        val compactSlug = baseSlug.replace("-", "").replace("_", "")
        val snakeSlug = baseSlug.replace("-", "_")
        val tokens = linkedSetOf<String>()
        if (compactSlug.length >= 3 && compactSlug !in genericTokens) {
            tokens += compactSlug
        }
        if (snakeSlug.length >= 3 && snakeSlug !in genericTokens) {
            tokens += snakeSlug
        }
        if (tokens.isEmpty()) return false
        return tokens.none { tok ->
            tok in maskedJavaIdents ||
                tok in maskedJavaCompactIdents ||
                tok in mandatoryModIdsLower ||
                baseSlug in mandatoryModIdsLower ||
                mandatoryModIdsLower.any { m -> m.replace("-", "").replace("_", "") == tok }
        }
    }
}

private const val DEFAULT_GRADLEW_BAT = """@rem
@rem Copyright 2015 the original author or authors.
@rem

@if "%DEBUG%"=="" @echo off
@rem Set local scope for the variables with windows NT shell
if "%OS%"=="Windows_NT" setlocal

set DIRNAME=%~dp0
if "%DIRNAME%"=="" set DIRNAME=.
@rem This is normally unused
set APP_BASE_NAME=%~n0
set APP_HOME=%DIRNAME%

@rem Resolve any "." and ".." in APP_HOME to make it shorter.
for %%i in ("%APP_HOME%") do set APP_HOME=%%~fi

@rem Add default JVM options here. You can also use JAVA_OPTS and GRADLE_OPTS to pass JVM options to this script.
set DEFAULT_JVM_OPTS="-Xmx64m" "-Xms64m"

@rem Find java.exe
if defined JAVA_HOME goto findJavaFromJavaHome

set JAVA_EXE=java.exe
%JAVA_EXE% -version >NUL 2>&1
if %ERRORLEVEL% equ 0 goto execute

echo. 1>&2
echo ERROR: JAVA_HOME is not set and no 'java' command could be found in your PATH. 1>&2
goto fail

:findJavaFromJavaHome
set JAVA_HOME=%JAVA_HOME:"=%
set JAVA_EXE=%JAVA_HOME%/bin/java.exe

if exist "%JAVA_EXE%" goto execute

echo. 1>&2
echo ERROR: JAVA_HOME is set to an invalid directory: %JAVA_HOME% 1>&2
goto fail

:execute
@rem Setup the command line
set CLASSPATH=%APP_HOME%\gradle\wrapper\gradle-wrapper.jar

@rem Execute Gradle
"%JAVA_EXE%" %DEFAULT_JVM_OPTS% %JAVA_OPTS% %GRADLE_OPTS% "-Dorg.gradle.appname=%APP_BASE_NAME%" -classpath "%CLASSPATH%" org.gradle.wrapper.GradleWrapperMain %*

:end
@rem End local scope for the variables with windows NT shell
if %ERRORLEVEL% equ 0 goto mainEnd

:fail
rem Set variable GRADLE_EXIT_CODE if you want the script to exit with an error code
if not "%GRADLE_EXIT_CODE%"=="" exit /b %GRADLE_EXIT_CODE%
exit /b 1

:mainEnd
if "%OS%"=="Windows_NT" endlocal

:omega
"""

private const val DEFAULT_GRADLEW_SH = """#!/bin/sh
APP_HOME=${'$'}(cd "${'$'}(dirname "${'$'}0")" && pwd -P)
CLASSPATH="${'$'}APP_HOME/gradle/wrapper/gradle-wrapper.jar"
exec "${'$'}{JAVA_HOME:+${'$'}JAVA_HOME/bin/}java" -classpath "${'$'}CLASSPATH" org.gradle.wrapper.GradleWrapperMain "${'$'}@"
"""
