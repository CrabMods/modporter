package com.modporter.rules.forge1201to1192

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.zip.ZipFile

/**
 * Retargets Forge 1.20.1 (including NeoGradle 1.20.1 Forge coordinates) Gradle builds, properties,
 * wrapper, mods.toml, Mixin configs, and AccessTransformers to Forge 1.19.2 (43.5.0, official
 * Mojang mappings, Java 17, pinned ForgeGradle 6.0.54, Gradle 8.8).
 */
internal class Forge1201ToForge1192GradleBuildPass(
    private val sdkContext: Forge1201BackportSdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.20.1 -> 1.19.2 Gradle, FML & AT build migration"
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
        const val TARGET_FORGE_GRADLE_VERSION = "6.0.54"
        const val TARGET_MIXIN_GRADLE_VERSION = "0.7.38"
        const val TARGET_GRADLE_DIST = "https\\://services.gradle.org/distributions/gradle-8.8-bin.zip"
        const val TARGET_GRADLE_SHA = "a4b4158601f8636cdeeab09bd76afb640030bb5b144aafe261a5e8af027dc612"
        private const val WRAPPER_PAYLOAD_RESOURCE = "/modporter/legacy-resolver/gradle/wrapper/gradle-wrapper.payload"

        const val RULE_GRADLE = "forge1201-1192.gradle-build"
        const val RULE_PROPERTIES = "forge1201-1192.gradle-properties"
        const val RULE_WRAPPER = "forge1201-1192.gradle-wrapper"
        const val RULE_MODS_TOML = "forge1201-1192.mods-toml"
        const val RULE_MIXIN_CONFIG = "forge1201-1192.mixin-config"
        const val RULE_ACCESS_TRANSFORMER = "forge1201-1192.access-transformer"

        internal fun remapJvmDescriptor(
            desc: String,
            mappings: Forge1201BackportMappings,
            targetIndex: Forge1201BackportSdkIndex?,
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
                errors = listOf("Forge 1.20.1 -> 1.19.2 requires --sdk-lock with named 1.20.1 and 1.19.2 SDK jars"),
                registeredRuleIds = registeredRuleIds,
            )
        }
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()

        if (Files.isRegularFile(project.resolve("build.gradle.kts"))) {
            return PassResult(
                name,
                emptyList(),
                errors = listOf("Kotlin DSL build.gradle.kts is not yet supported on Forge 1.19.2 backport"),
                registeredRuleIds = registeredRuleIds,
            )
        }

        val forgeRoot = Forge1201BackportJavaLayout.forgeModuleRoot(project)
        val isMultiModule = forgeRoot != project
        val commonRoots = if (isMultiModule) Forge1201BackportJavaLayout.commonModuleRoots(project) else emptyList()
        val prunedPlatforms = if (isMultiModule) Forge1201BackportJavaLayout.nonForgePlatformSubprojects(project) else emptyList()

        val resourceRoots = Forge1201BackportJavaLayout.resourceRoots(project)
        val atPaths = discoverAccessTransformers(forgeRoot, resourceRoots)

        if (isMultiModule) {
            for (sp in Forge1201BackportJavaLayout.settingsSubprojects(project)) {
                val dir = Forge1201BackportJavaLayout.subprojectDir(project, sp)
                if (dir == forgeRoot || dir !in commonRoots) continue
                val subBuild = dir.resolve("build.gradle")
                if (!Files.isRegularFile(subBuild)) continue
                val subBefore = Files.readString(subBuild, UTF_8)
                val subAfter = rewritePropertiesAndCoords(subBefore)
                if (subAfter != subBefore) {
                    changes += Change(project.relativize(subBuild), 1,
                        "Retarget common subproject build.gradle to Forge 1.19.2",
                        "1.20.1", "1.19.2", Confidence.HIGH, RULE_GRADLE)
                    if (apply) Files.writeString(subBuild, subAfter, UTF_8)
                }
            }
            val rootBuildFile = project.resolve("build.gradle")
            if (Files.isRegularFile(rootBuildFile)) {
                val rootBefore = Files.readString(rootBuildFile, UTF_8)
                val rootAfter = rewriteBuildGradle(rootBefore, emptyList(), false)
                if (rootAfter != rootBefore) {
                    changes += Change(Path.of("build.gradle"), 1,
                        "Retarget multi-module root build.gradle to Forge 1.19.2 / ForgeGradle $TARGET_FORGE_GRADLE_VERSION",
                        "1.20.1", "1.19.2", Confidence.HIGH, RULE_GRADLE)
                    if (apply) Files.writeString(rootBuildFile, rootAfter, UTF_8)
                }
            }
        }

        val buildFile = forgeRoot.resolve("build.gradle")
        if (Files.isRegularFile(buildFile)) {
            val buildRel = project.relativize(buildFile)
            val before = Files.readString(buildFile, UTF_8)
            val stagedLibs = stageCandidateLibs(forgeRoot, apply, before)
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
            val after = rewriteBuildGradle(before, stagedLibs, hasDependencyAt)
            if (after != before) {
                changes += Change(buildRel, 1,
                    "Retarget ForgeGradle build to Forge $TARGET_MC_VERSION-$TARGET_FORGE_VERSION / ForgeGradle $TARGET_FORGE_GRADLE_VERSION / official mappings",
                    "1.20.1", "$TARGET_MC_VERSION-$TARGET_FORGE_VERSION", Confidence.HIGH, RULE_GRADLE)
                if (apply) Files.writeString(buildFile, after, UTF_8)
            }
        }

        val settingsFile = project.resolve("settings.gradle")
        val settingsKtsFile = project.resolve("settings.gradle.kts")
        if (Files.isRegularFile(settingsFile)) {
            val before = Files.readString(settingsFile, UTF_8)
            val after = rewriteSettingsGradle(before, prunedPlatforms)
            if (after != before) {
                changes += Change(Path.of("settings.gradle"), 1,
                    "Normalize settings.gradle pluginManagement for ForgeGradle $TARGET_FORGE_GRADLE_VERSION",
                    "settings.gradle", "ForgeGradle $TARGET_FORGE_GRADLE_VERSION", Confidence.HIGH, RULE_GRADLE)
                if (apply) Files.writeString(settingsFile, after, UTF_8)
            }
        } else if (!Files.isRegularFile(settingsKtsFile)) {
            val generated = rewriteSettingsGradle("", prunedPlatforms)
            changes += Change(Path.of("settings.gradle"), 1,
                "Create minimal settings.gradle with ForgeGradle $TARGET_FORGE_GRADLE_VERSION pluginManagement repositories",
                "(missing)", "settings.gradle", Confidence.HIGH, RULE_GRADLE)
            if (apply) Files.writeString(settingsFile, generated, UTF_8)
        }

        val propDirs = listOf(project, forgeRoot).distinct()
        val mainBuildText = if (Files.isRegularFile(buildFile)) Files.readString(buildFile, UTF_8) else ""
        for (dir in propDirs) {
            for (propsName in listOf("gradle.properties", "build.properties")) {
                val propsFile = dir.resolve(propsName)
                if (!Files.isRegularFile(propsFile)) continue
                val before = Files.readString(propsFile, UTF_8)
                val after = rewriteProperties(before, mainBuildText)
                if (after != before) {
                    changes += Change(project.relativize(propsFile), 1,
                        "Retarget $propsName Minecraft/Forge/mapping properties to $TARGET_MC_VERSION-$TARGET_FORGE_VERSION",
                        "1.20.1", TARGET_MC_VERSION, Confidence.HIGH, RULE_PROPERTIES)
                    if (apply) Files.writeString(propsFile, after, UTF_8)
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
                    changes += Change(project.relativize(modsToml), 1,
                        "Retarget META-INF/mods.toml loader/minecraft/forge ranges for Forge 1.19.2",
                        "1.20.1", "1.19.2", Confidence.HIGH, RULE_MODS_TOML)
                    if (apply) Files.writeString(modsToml, after, UTF_8)
                }
            }
            Files.walk(root).use { stream ->
                stream.filter {
                    Files.isRegularFile(it) && (it.fileName.toString().endsWith(".mixins.json") ||
                        (it.fileName.toString().startsWith("mixins.") && it.fileName.toString().endsWith(".json")))
                }.sorted().forEach { mixinFile ->
                    val before = Files.readString(mixinFile, UTF_8)
                    val after = rewriteMixinConfig(before)
                    if (after != before) {
                        changes += Change(project.relativize(mixinFile), 1,
                            "Update Mixin configuration for Forge 1.19.2 / Java 17",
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
                changes += Change(project.relativize(atPath), 1,
                    "Retarget AccessTransformer class and SRG entries to Forge 1.19.2",
                    "1.20.1 AT", "1.19.2 AT", Confidence.HIGH, RULE_ACCESS_TRANSFORMER)
                if (apply) Files.writeString(atPath, after, UTF_8)
            }
        }

        return PassResult(name, changes, errors, registeredRuleIds = registeredRuleIds)
    }

    internal data class StagedLib(
        val fileName: String,
        val moduleKey: String,
        val artifactPath: Path? = null,
        val sourceModule: String = "",
        val isApOnly: Boolean = false,
    )

    private fun boundedTokenInText(text: String, token: String): Boolean {
        if (token.isEmpty()) return false
        return Regex("""(?<![a-z0-9])${Regex.escape(token)}(?![a-z0-9])""").containsMatchIn(text)
    }

    private fun stageCandidateLibs(forgeRoot: Path, apply: Boolean, buildText: String): List<StagedLib> {
        val candidates = sdkContext.verifiedCandidates
        if (candidates.isEmpty()) return emptyList()
        val libsDir = forgeRoot.resolve("libs")
        val lowerText = buildText.lowercase()
        val lowerCompact = lowerText.replace("-", "").replace("_", "")
        val staged = mutableListOf<StagedLib>()
        val stagedPaths = mutableSetOf<Path>()

        for (candidate in candidates) {
            val coord = candidate.entry.coordinate.lowercase()
            val module = candidate.entry.sourceModule.lowercase()
            val artifact = module.substringAfter(':')
            val stemArtifact = artifact.removeSuffix("-forge").removeSuffix("-1.20.1").removeSuffix("-1.19.2")
            val compactStem = stemArtifact.replace("-", "").replace("_", "")
            val matched = module in lowerText || coord in lowerText ||
                boundedTokenInText(lowerText, artifact) ||
                (compactStem.length >= 6 && boundedTokenInText(lowerCompact, compactStem))
            if (!matched) continue
            val norm = candidate.artifact.toAbsolutePath().normalize()
            if (!stagedPaths.add(norm)) continue
            val jarName = candidate.artifact.fileName.toString()
            val isAp = isAnnotationProcessorOnlyJar(candidate.artifact)
            val targetDir = if (isAp) forgeRoot.resolve("libs-ap") else libsDir
            staged += StagedLib(jarName, artifact, candidate.artifact, module, isAp)
            if (apply) {
                Files.createDirectories(targetDir)
                Files.copy(candidate.artifact, targetDir.resolve(jarName), StandardCopyOption.REPLACE_EXISTING)
            }
        }
        return staged
    }

    private fun isAnnotationProcessorOnlyJar(jarPath: Path): Boolean = runCatching {
        ZipFile(jarPath.toFile()).use { zf ->
            zf.getEntry("META-INF/services/javax.annotation.processing.Processor") != null &&
                zf.getEntry("META-INF/mods.toml") == null
        }
    }.getOrDefault(false)

    private fun discoverAccessTransformers(project: Path, resourceRoots: List<Path>): List<Path> {
        val found = linkedSetOf<Path>()
        for (root in resourceRoots) {
            val metaInf = root.resolve("META-INF")
            if (Files.isDirectory(metaInf)) {
                Files.list(metaInf).use { stream ->
                    stream.filter {
                        Files.isRegularFile(it) && it.fileName.toString().endsWith(".cfg") &&
                            "accesstransformer" in it.fileName.toString().lowercase()
                    }.sorted().forEach { found.add(it) }
                }
            }
        }
        val buildFile = project.resolve("build.gradle")
        if (Files.isRegularFile(buildFile)) {
            val m = Regex("""accessTransformer\s*=\s*file\s*\(\s*['"]([^'"]+)['"]\s*\)""").find(Files.readString(buildFile, UTF_8))
            if (m != null) {
                val p = project.resolve(m.groupValues[1]).normalize()
                if (Files.isRegularFile(p)) found.add(p)
            }
        }
        return found.toList()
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

    private fun rewritePropertiesAndCoords(source: String): String {
        var text = source
        text = text.replace(Regex("""(\bminecraftVersion\s*=\s*['"])1\.20(?:\.[0-9]+)?(['"])"""), "${'$'}1$TARGET_MC_VERSION${'$'}2")
        text = text.replace(Regex("""(\bforgeVersion\s*=\s*['"])4[78]\.\d+\.\d+(['"])"""), "${'$'}1$TARGET_FORGE_VERSION${'$'}2")
        text = text.replace(Regex("""(\bversion\s*=\s*['"])1\.20(?:\.[0-9]+)?(-[^'"]+['"])"""), "${'$'}1$TARGET_MC_VERSION${'$'}2")
        text = text.replace(Regex("""(\bversion\s*=\s*['"][^'"]+-)1\.20(?:\.[0-9]+)?(['"])"""), "${'$'}1$TARGET_MC_VERSION${'$'}2")
        text = text.replace(Regex("""(\bmappingsChannel\s*=\s*['"])(?:official|parchment)(['"])"""), "${'$'}1official${'$'}2")
        text = text.replace(Regex("""(\bmappingsVersion\s*=\s*['"])[^'"]*1\.20[^'"]*(['"])"""), "${'$'}1$TARGET_MC_VERSION${'$'}2")
        text = text.replace(
            Regex("""(['"])net\.(?:minecraftforge|neoforged):forge:1\.20(?:\.[0-9]+)?-[0-9A-Za-z._-]+\1"""),
            "'net.minecraftforge:forge:$TARGET_MC_VERSION-$TARGET_FORGE_VERSION'"
        )
        return text
    }

    private fun findMatchingBrace(text: String, openIdx: Int): Int {
        var depth = 0
        var i = openIdx
        while (i < text.length) {
            val ch = text[i]
            if (ch == '\'' || ch == '"') {
                val quote = ch
                i++
                while (i < text.length) {
                    if (text[i] == '\\') { i += 2; continue }
                    if (text[i] == quote) break
                    i++
                }
            } else if (ch == '/' && i + 1 < text.length && text[i + 1] == '/') {
                val nlIdx = text.indexOf('\n', i + 2)
                if (nlIdx < 0) return -1
                i = nlIdx
            } else if (ch == '/' && i + 1 < text.length && text[i + 1] == '*') {
                val endIdx = text.indexOf("*/", i + 2)
                if (endIdx < 0) return -1
                i = endIdx + 1
            } else if (ch == '{') {
                depth++
            } else if (ch == '}') {
                depth--
                if (depth == 0) return i
            }
            i++
        }
        return -1
    }

    internal fun lowerLegacyForgeBlock(source: String, nl: String = "\n"): String {
        val header = Regex("""(?m)^[ \t]*legacyForge\s*\{""").find(source) ?: return source
        val openIdx = header.range.last
        val closeIdx = findMatchingBrace(source, openIdx)
        if (closeIdx < 0) return source
        val body = source.substring(openIdx + 1, closeIdx)
        val hasClient = Regex("""\bclient\s*\{""").containsMatchIn(body)
        val hasServer = Regex("""\bserver\s*\{""").containsMatchIn(body)
        val hasData = Regex("""\bdata\s*\{""").containsMatchIn(body)
        val runsLines = buildList {
            add("    runs {")
            add("        configureEach {")
            add("            workingDirectory project.file('run')")
            add("            property 'forge.logging.markers', 'REGISTRIES'")
            add("            property 'forge.logging.console.level', 'debug'")
            add("            mods {")
            add("                \"${'$'}{project.name}\" {")
            add("                    source sourceSets.main")
            add("                }")
            add("            }")
            add("        }")
            if (hasClient || (!hasServer && !hasData)) add("        client {}")
            if (hasServer || (!hasClient && !hasData)) add("        server {}")
            if (hasData) add("        data {}")
            add("    }")
        }
        val replacement = (listOf(
            "minecraft {",
            "    mappings channel: 'official', version: '$TARGET_MC_VERSION'",
        ) + runsLines + listOf("}")).joinToString(nl)
        return source.substring(0, header.range.first) + replacement + source.substring(closeIdx + 1)
    }

    internal fun rewriteBuildGradle(
        source: String,
        stagedLibs: List<StagedLib>,
        hasDependencyAt: Boolean,
    ): String {
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        var text = rewritePropertiesAndCoords(source)

        // Lower NeoForged ModDev legacyForge { ... } block to ForgeGradle 6.0.54 minecraft { ... }
        text = lowerLegacyForgeBlock(text, nl)
        // Lower ModDev modCompileOnly/modRuntimeOnly/modImplementation/modApi -> fg.deobf(...)
        text = text.replace(
            Regex("""(?m)^([ \t]*)mod(CompileOnly|RuntimeOnly|Implementation|Api)[ \t]*(?=[("'])(?!fg\.deobf\()([^\r\n]+)$""")
        ) { m ->
            val indent = m.groupValues[1]
            val cfg = m.groupValues[2].replaceFirstChar { it.lowercase() }
            val dep = m.groupValues[3].trim()
            "$indent$cfg fg.deobf($dep)"
        }
        // Consumer-guarded 1.19.2 dependency coordinate pins
        text = text.replace(
            Regex("""top\.theillusivec4\.curios:curios-forge:(?:1\.20(?:\.[0-9]+)?-[0-9A-Za-z._+-]+|[0-9A-Za-z._-]+\+1\.20(?:\.[0-9]+)?)"""),
            "top.theillusivec4.curios:curios-forge:1.19.2-5.1.6.4"
        )
        text = text.replace(
            Regex("""vazkii\.patchouli:Patchouli:1\.20(?:\.[0-9]+)?-[0-9A-Za-z._+-]+"""),
            "vazkii.patchouli:Patchouli:1.19.2-77"
        )
        text = text.replace(
            Regex("""com\.github\.glitchfiend:TerraBlender-forge:1\.20(?:\.[0-9]+)?-[0-9A-Za-z._+-]+"""),
            "com.github.glitchfiend:TerraBlender-forge:1.19.2-2.0.1.129"
        )
        text = text.replace(
            Regex("""vectorwing:FarmersDelight:1\.20(?:\.[0-9]+)?-[0-9A-Za-z._+-]+"""),
            "vectorwing:FarmersDelight:1.19.2-1.2.4"
        )
        text = text.replace(
            Regex("""maven\.modrinth:farmers-delight:1\.20(?:\.[0-9]+)?-[0-9A-Za-z._+-]+"""),
            "maven.modrinth:farmers-delight:1.19.2-1.2.4"
        )
        if ("legacyForge" in source && "net.minecraftforge:forge:" !in text) {
            val depBlock = Regex("""(?m)^dependencies\s*\{""").find(text)
            if (depBlock != null) {
                val ins = depBlock.range.last + 1
                text = text.substring(0, ins) + "${nl}    minecraft 'net.minecraftforge:forge:$TARGET_MC_VERSION-$TARGET_FORGE_VERSION'" + text.substring(ins)
            }
        }
        // Pin ForgeGradle plugin strictly to 6.0.54 (never floating [6.0,6.2) or [6.0.13, 6.2))
        text = text.replace(
            Regex("""classpath(?:\s*\(\s*|\s+)(?:group\s*:\s*['"]net\.minecraftforge\.gradle['"]\s*,\s*name\s*:\s*['"]ForgeGradle['"]\s*,\s*version\s*:\s*['"][^'"]+['"](?:\s*,\s*changing\s*:\s*(?:true|false))?|['"]net\.minecraftforge\.gradle:ForgeGradle:[^'"]+['"](?:\s*,\s*changing\s*:\s*(?:true|false))?)[ \t]*\)?"""),
            "classpath 'net.minecraftforge.gradle:ForgeGradle:$TARGET_FORGE_GRADLE_VERSION'"
        )
        text = text.replace(
            Regex("""id\s*\(?\s*['"]net\.(?:minecraftforge|neoforged)\.gradle['"]\s*\)?\s+version\s+['"][^'"]+['"]"""),
            "id 'net.minecraftforge.gradle' version '$TARGET_FORGE_GRADLE_VERSION'"
        )
        text = text.replace(
            Regex("""id\s*\(?\s*['"]net\.neoforged\.moddev\.legacyforge['"]\s*\)?\s+version\s+['"][^'"]+['"]"""),
            "id 'net.minecraftforge.gradle' version '$TARGET_FORGE_GRADLE_VERSION'"
        )
        text = text.replace(
            Regex("""classpath(?:\s*\(\s*|\s+)(?:group\s*:\s*['"]org\.spongepowered['"]\s*,\s*name\s*:\s*['"]mixingradle['"]\s*,\s*version\s*:\s*['"][^'"]+['"](?:\s*,\s*changing\s*:\s*(?:true|false))?|['"]org\.spongepowered:mixingradle:[^'"]+['"](?:\s*,\s*changing\s*:\s*(?:true|false))?)[ \t]*\)?"""),
            "classpath 'org.spongepowered:mixingradle:$TARGET_MIXIN_GRADLE_VERSION'"
        )
        text = text.replace(
            Regex("""id\s*\(?\s*['"]org\.spongepowered\.mixin['"]\s*\)?\s+version\s+['"][^'"]+['"]"""),
            "id 'org.spongepowered.mixin' version '$TARGET_MIXIN_GRADLE_VERSION'"
        )
        // Strip Parchment Librarian / ModdingX mapping plugins (we target official Mojang mappings on 1.19.2)
        text = text.replace(Regex("""(?m)^[ \t]*id\s*\(?\s*['"]org\.parchmentmc\.librarian\.forgegradle['"]\s*\)?\s+version\s+['"][^'"]+['"][ \t]*\r?\n?"""), "")
        text = text.replace(Regex("""(?m)^[ \t]*apply\s+plugin\s*:\s*['"]org\.parchmentmc\.librarian\.forgegradle['"][ \t]*\r?\n?"""), "")
        text = text.replace(Regex("""(?m)^[ \t]*classpath\s+['"]org\.parchmentmc:librarian:[^'"]+['"][ \t]*\r?\n?"""), "")
        text = text.replace(Regex("""(?m)^[ \t]*id\s*\(?\s*['"]org\.moddingx\.modgradle\.mapping['"]\s*\)?\s+version\s+['"][^'"]+['"][ \t]*\r?\n?"""), "")
        text = text.replace(
            Regex("""url(?:\s*=\s*|\s+)['"]https?://(?:files\.minecraftforge\.net/maven|maven\.minecraftforge\.net)/?['"]"""),
            "url = 'https://maven.minecraftforge.net/'"
        )
        text = text.replace(
            Regex("""\bmappings\s+channel\s*:\s*['"](?:official|parchment|sugarcane)['"]\s*,\s*version\s*:\s*(?:['"][^'"]*['"]|[A-Za-z_][A-Za-z0-9_.]*)"""),
            "mappings channel: 'official', version: '$TARGET_MC_VERSION'"
        )
        text = text.replace(
            Regex("""\bmappings\s+channel\s*:\s*[A-Za-z_][A-Za-z0-9_.]*\s*,\s*version\s*:\s*[A-Za-z_][A-Za-z0-9_.]*"""),
            "mappings channel: 'official', version: '$TARGET_MC_VERSION'"
        )
        // Remove redundant buildscript ForgeGradle classpath if plugins{} already declares ForgeGradle
        if (Regex("""(?m)^[ \t]*id\s+['"]net\.minecraftforge\.gradle['"]\s+version\s+""").containsMatchIn(text)) {
            text = text.replace(
                Regex("""(?m)^[ \t]*classpath\s+['"]net\.minecraftforge\.gradle:ForgeGradle:[^'"]+['"][ \t]*\r?\n?"""),
                ""
            )
        }

        if (hasDependencyAt && "dependency-accesstransformer.cfg" !in text) {
            val atProp = Regex("""(?m)^([ \t]*accessTransformer\s*=\s*file\s*\(\s*['"][^'"]+['"]\s*\))""")
            val atMatch = atProp.find(text)
            if (atMatch != null) {
                text = text.replaceRange(
                    atMatch.range,
                    "    accessTransformers = [file('src/main/resources/META-INF/accesstransformer.cfg'), file('gradle/dependency-accesstransformer.cfg')]"
                )
            } else {
                val mcBlock = Regex("""(?m)^[ \t]*minecraft\s*\{""").find(text)
                if (mcBlock != null) {
                    val ins = mcBlock.range.last + 1
                    text = text.substring(0, ins) + "${nl}    accessTransformer = file('gradle/dependency-accesstransformer.cfg')" + text.substring(ins)
                }
            }
        }

        if (stagedLibs.isNotEmpty() && "libs-staged" !in text) {
            val depLines = stagedLibs.map { lib ->
                if (lib.isApOnly) "    compileOnly files('libs-ap/${lib.fileName}')"
                else "    implementation fg.deobf(files('libs/${lib.fileName}'))"
            }.joinToString(nl)
            val marker = "${nl}// modporter:libs-staged${nl}${depLines}${nl}"
            val depBlock = Regex("""(?m)^dependencies\s*\{""").find(text)
            if (depBlock != null) {
                val ins = depBlock.range.last + 1
                text = text.substring(0, ins) + marker + text.substring(ins)
            }
        }

        return text
    }

    private fun rewriteSettingsGradle(source: String, prunedPlatforms: List<String>): String {
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        var text = source
        text = text.replace(
            Regex("""url(?:\s*=\s*|\s+)['"]https?://maven\.minecraftforge\.net/?['"]"""),
            "url = 'https://maven.minecraftforge.net/'"
        )
        if ("pluginManagement" !in text) {
            val block = listOf(
                "pluginManagement {",
                "    repositories {",
                "        gradlePluginPortal()",
                "        maven {",
                "            name = 'MinecraftForge'",
                "            url = 'https://maven.minecraftforge.net/'",
                "        }",
                "    }",
                "}",
            ).joinToString(nl) + nl + nl
            text = block + text
        }
        for (platform in prunedPlatforms) {
            val clean = platform.trimStart(':')
            text = text.replace(Regex("""(?m)^[ \t]*include\s*\(?\s*['"]:?${Regex.escape(clean)}['"]\s*\)?[ \t]*\r?\n?"""), "")
        }
        return text
    }

    internal fun rewriteProperties(source: String, buildText: String = ""): String {
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        val hasJei = "mezz.jei:jei-" in buildText
        val hasBotania = "vazkii.botania" in buildText && "Botania" in buildText
        val hasCurios = "top.theillusivec4.curios" in buildText || "curios-forge" in buildText
        val hasPatchouli = "vazkii.patchouli" in buildText || "Patchouli" in buildText
        val hasTerraBlender = "TerraBlender-forge" in buildText || "glitchfiend" in buildText
        val out = source.lineSequence().mapNotNull { line ->
            val m = Regex("""^([ \t]*)([A-Za-z0-9_.-]+)([ \t]*=[ \t]*)(.*)$""").matchEntire(line)
            if (m == null) return@mapNotNull line
            val (indent, key, eq, rawVal) = m.destructured
            val lower = key.lowercase()
            val trimmedVal = rawVal.trim()
            // Strip hardcoded JDK 21 home so Forge 1.19.2 builds use JDK 17 from JAVA_HOME
            if (lower == "org.gradle.java.home" && "jdk-21" in trimmedVal.lowercase()) {
                return@mapNotNull null
            }
            val newVal = when {
                lower in setOf("minecraft_version", "mc_version", "minecraftversion", "mcversion") -> TARGET_MC_VERSION
                lower in setOf("minecraft_version_range", "mc_version_range") -> "[1.19.2,1.20)"
                lower in setOf("forge_version", "forgeversion", "neoforge_version") -> TARGET_FORGE_VERSION
                lower in setOf("forge_version_range", "loader_version_range", "neoforge_version_range") -> "[43,)"
                lower in setOf("mapping_channel", "mappings_channel", "mcp_channel") && trimmedVal in setOf("official", "parchment", "sugarcane") -> "official"
                lower in setOf("mapping_version", "mappings_version", "mcp_mappings") && "1.20" in trimmedVal -> TARGET_MC_VERSION
                lower == "jei_version" && hasJei && trimmedVal.startsWith("15.") -> "11.81.0.1103"
                lower == "botania" && hasBotania && trimmedVal.startsWith("1.20.1-") -> "1.19.2-440.2-FORGE"
                lower == "curios_version" && hasCurios && ("+1.20" in trimmedVal || trimmedVal.startsWith("1.20")) -> "1.19.2-5.1.6.4"
                lower == "curios_version" && hasCurios && trimmedVal.startsWith("5.") -> "5.1.6.4"
                lower == "patchouli_version" && hasPatchouli && trimmedVal.startsWith("1.20") -> "1.19.2-77"
                lower == "terrablender_version" && hasTerraBlender && trimmedVal.startsWith("3.") -> "2.0.1.129"
                lower == "mod_version" && trimmedVal.startsWith("1.20.1-") -> "$TARGET_MC_VERSION-${trimmedVal.removePrefix("1.20.1-")}"
                lower == "mod_version" && trimmedVal.endsWith("-1.20.1") -> "${trimmedVal.removeSuffix("-1.20.1")}-$TARGET_MC_VERSION"
                lower == "mod_loader" || lower == "loader" -> rawVal
                trimmedVal == "1.20.1" && ("version" in lower || "mc" in lower) -> TARGET_MC_VERSION
                trimmedVal.startsWith("47.") && "forge" in lower -> TARGET_FORGE_VERSION
                else -> rawVal
            }
            if (newVal == rawVal) line else "$indent$key$eq$newVal"
        }.joinToString(nl)
        return if (source.endsWith("\n") && !out.endsWith("\n")) out + nl else out
    }

    private fun ensureGradleWrapper(project: Path, dir: Path, apply: Boolean, changes: MutableList<Change>) {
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
            val before = Files.readString(wrapperFile, UTF_8)
            var after = before.replace(
                Regex("""(?m)^distributionUrl=.*$"""),
                "distributionUrl=$TARGET_GRADLE_DIST"
            )
            after = if (Regex("""(?m)^distributionSha256Sum=""").containsMatchIn(after)) {
                after.replace(Regex("""(?m)^distributionSha256Sum=.*$"""), "distributionSha256Sum=$TARGET_GRADLE_SHA")
            } else {
                after.trimEnd() + "\ndistributionSha256Sum=$TARGET_GRADLE_SHA\n"
            }
            if (after != before) {
                changes += Change(project.relativize(wrapperFile), 1,
                    "Pin Gradle wrapper to 8.8 with verified SHA-256",
                    "wrapper", "gradle-8.8-bin.zip", Confidence.HIGH, RULE_WRAPPER)
                if (apply) Files.writeString(wrapperFile, after, UTF_8)
            }
        } else {
            changes += Change(project.relativize(wrapperFile), 1,
                "Create Gradle 8.8 wrapper properties", "", "gradle-8.8-bin.zip", Confidence.HIGH, RULE_WRAPPER)
            if (apply) {
                Files.createDirectories(wrapperFile.parent)
                Files.writeString(wrapperFile, defaultProps, UTF_8)
            }
        }
        val wrapperJar = dir.resolve("gradle/wrapper/gradle-wrapper.jar")
        if (!Files.isRegularFile(wrapperJar)) {
            changes += Change(project.relativize(wrapperJar), 1,
                "Restore missing gradle-wrapper.jar", "", "gradle-wrapper.jar", Confidence.HIGH, RULE_WRAPPER)
            if (apply) {
                Files.createDirectories(wrapperJar.parent)
                val stream = javaClass.getResourceAsStream(WRAPPER_PAYLOAD_RESOURCE)
                    ?: Path.of("gradle/wrapper/gradle-wrapper.jar").takeIf { Files.isRegularFile(it) }?.let { Files.newInputStream(it) }
                    ?: error("Missing embedded Gradle wrapper resource $WRAPPER_PAYLOAD_RESOURCE")
                stream.use { Files.copy(it, wrapperJar, StandardCopyOption.REPLACE_EXISTING) }
            }
        }
    }

    internal fun rewriteModsToml(source: String): String {
        var text = source
        text = text.replace(
            Regex("""(?m)^([ \t]*loaderVersion[ \t]*=[ \t]*["'])\[4[5-9],[^"']*(["'])"""),
            "${'$'}1[43,)${'$'}2"
        )
        text = text.replace(
            Regex("""(?m)^([ \t]*versionRange[ \t]*=[ \t]*["'])\[1\.20(?:\.[0-9]+)?,[^"']*(["'])"""),
            "${'$'}1[1.19.2,1.20)${'$'}2"
        )
        text = text.replace(
            Regex("""(?m)^([ \t]*versionRange[ \t]*=[ \t]*["'])\[4[5-9][^"']*(["'])"""),
            "${'$'}1[43,)${'$'}2"
        )
        return text
    }

    private fun rewriteMixinConfig(source: String): String {
        var text = source
        text = text.replace(Regex(""""compatibilityLevel"\s*:\s*"JAVA_(?:8|11|16|17|21)""""), """"compatibilityLevel": "JAVA_17"""")
        text = text.replace(Regex(""""minVersion"\s*:\s*"0\.8\.[0-4]""""), """"minVersion": "0.8.5"""")
        return text
    }

    internal fun rewriteAccessTransformer(source: String): String {
        val mappings = sdkContext.mappings
        val targetIndex = sdkContext.targetIndex
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        return source.lineSequence().map { rawLine ->
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@map rawLine
            val commentPart = if ("#" in rawLine) " #" + rawLine.substringAfter('#').trimStart() else ""
            val body = rawLine.substringBefore('#').trim()
            val parts = body.split(Regex("""\s+""")).filter { it.isNotEmpty() }
            if (parts.size < 2) return@map rawLine
            val mod = parts[0]
            val origClass = parts[1]
            val mappedClass = mappings.mapClassName(origClass, targetIndex)
            if (parts.size == 2) {
                if (mappedClass == origClass) rawLine else "$mod $mappedClass$commentPart"
            } else {
                val member = parts[2]
                val parenIdx = member.indexOf('(')
                val remappedMember = if (parenIdx < 0) {
                    val fieldMatch = if (member.startsWith("f_")) {
                        val hint = commentPart.removePrefix(" #").trim().takeIf { it.isNotEmpty() && ' ' !in it }
                        if (hint != null) mappings.srgField(mappedClass, hint, targetIndex) ?: member else member
                    } else {
                        mappings.srgField(mappedClass, member, targetIndex) ?: member
                    }
                    fieldMatch
                } else {
                    val mName = member.substring(0, parenIdx)
                    val mDesc = remapJvmDescriptor(member.substring(parenIdx), mappings, targetIndex)
                    val remappedName = if (mName.startsWith("m_")) {
                        val hint = commentPart.removePrefix(" #").trim().takeIf { it.isNotEmpty() && ' ' !in it }
                        mappings.resolveSrg1192Method(mappedClass, mName, mDesc, hint, targetIndex) ?: mName
                    } else {
                        mName
                    }
                    "$remappedName$mDesc"
                }
                val rebuilt = "$mod $mappedClass $remappedMember$commentPart"
                if (rebuilt == rawLine.trimEnd()) rawLine else rebuilt
            }
        }.joinToString(nl)
    }
}
