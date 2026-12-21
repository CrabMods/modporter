package com.modporter.rules.forge1122to1165

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.dependencies.PinnedPortCandidate
import com.modporter.platforms.PlatformCoordinate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Rewrites Forge 1.12.2 Gradle build scripts, wrapper properties, local dependency bindings, and
 * existing access transformers for Forge 1.16.5-36.2.42 (`snapshot_20210309-1.16.5`, Java 8 toolchain).
 */
internal class Forge1122To1165GradleBuildPass(
    private val sdkContext: Forge1122SdkContext? = null,
) : ProjectScopedPass {
    override val name = "Forge 1.12.2 to 1.16.5 Gradle build"
    override val order = 10
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(RULE_BUILD, RULE_WRAPPER, RULE_AT, RULE_PORT_CANDIDATE)

    companion object {
        const val RULE_BUILD = "forge1122-1165.gradle-build"
        const val RULE_WRAPPER = "forge1122-1165.gradle-wrapper"
        const val RULE_AT = "forge1122-1165.access-transformer"
        const val RULE_PORT_CANDIDATE = "forge1122-1165.port-candidate-dep"
        private val targetCoordinate = PlatformCoordinate("forge", "1.16.5")

        internal fun candidateOwnedByProject(
            candidate: PinnedPortCandidate,
            metadata: Forge1122ModMetadata,
        ): Boolean {
            val artifact = candidate.entry.sourceModule.substringAfter(':')
            val coordArtifact = candidate.entry.coordinate.split(':').getOrNull(1).orEmpty()
            if (artifact.equals(metadata.modId, ignoreCase = true) ||
                (coordArtifact.isNotEmpty() && coordArtifact.equals(metadata.modId, ignoreCase = true))
            ) {
                return true
            }
            return candidate.entry.packagePrefixes.any { pref ->
                val p = pref.trimEnd('.').lowercase()
                p.isNotEmpty() && metadata.projectClassFqns.any { it.lowercase().startsWith("$p.") }
            }
        }

        internal fun selectMatchingPortCandidates(
            candidates: List<PinnedPortCandidate>,
            metadata: Forge1122ModMetadata,
            buildText: String,
        ): List<PinnedPortCandidate> = candidates.filter { candidate ->
            if (candidateOwnedByProject(candidate, metadata)) return@filter false
            val artifact = candidate.entry.sourceModule.substringAfter(':')
            val coordArtifact = candidate.entry.coordinate.split(':').getOrNull(1).orEmpty()
            val lowerBuild = buildText.lowercase()
            metadata.dependencies.any {
                it.modId.equals(artifact, ignoreCase = true) ||
                    (coordArtifact.isNotEmpty() && it.modId.equals(coordArtifact, ignoreCase = true))
            } ||
                artifact.lowercase() in lowerBuild ||
                (coordArtifact.isNotEmpty() && coordArtifact.lowercase() in lowerBuild) ||
                metadata.externalDependencies.any { ext -> candidateMatchesExternal(candidate, ext.notation) } ||
                candidate.entry.packagePrefixes.any { pref ->
                    val p = pref.trimEnd('.').lowercase()
                    p.isNotEmpty() && metadata.importedFqns.any { imp -> imp == p || imp.startsWith("$p.") }
                }
        }

        private fun candidateMatchesExternal(candidate: PinnedPortCandidate, notation: String): Boolean {
            val ga = notation.substringBeforeLast(':')
            val art = ga.substringAfter(':')
            if (candidate.entry.sourceModule.equals(ga, ignoreCase = true) ||
                candidate.entry.coordinate.substringBeforeLast(':').equals(ga, ignoreCase = true) ||
                candidate.entry.sourceModule.substringAfter(':').equals(art, ignoreCase = true)
            ) return true
            if (ga.startsWith("curse.maven:", ignoreCase = true)) {
                val curseSlug = art.replace(Regex("""-\d+$"""), "").lowercase()
                if (curseSlug.isNotEmpty()) {
                    val candArts = listOfNotNull(
                        candidate.entry.sourceModule.substringAfter(':').lowercase().takeIf { it.isNotEmpty() },
                        candidate.entry.coordinate.split(':').getOrNull(1)?.lowercase()?.takeIf { it.isNotEmpty() },
                    )
                    if (candArts.any { it == curseSlug || it.startsWith("$curseSlug-") || it.startsWith("${curseSlug}_") }) {
                        return true
                    }
                }
            }
            return false
        }

        private fun candidateMatchesLocalProject(candidate: PinnedPortCandidate, notation: String): Boolean {
            val projName = notation.trim().removePrefix(":").substringAfterLast(':')
            if (projName.isEmpty()) return false
            val candNames = listOfNotNull(
                candidate.entry.sourceModule.substringAfter(':').takeIf { it.isNotEmpty() },
                candidate.entry.coordinate.split(':').getOrNull(1)?.takeIf { it.isNotEmpty() },
            )
            return candNames.any { it.equals(projName, ignoreCase = true) }
        }
    }

    override fun isApplicable(projectDir: Path): Boolean {
        val modDir = com.modporter.core.pipeline.GradleModLayout.modModule(projectDir)
        return listOf("build.gradle", "build.gradle.kts").any {
            projectDir.resolve(it).isRegularFile() || modDir.resolve(it).isRegularFile()
        }
    }

    override fun analyze(projectDir: Path): PassResult = run(projectDir, apply = false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, apply = true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(projectDir: Path, apply: Boolean): PassResult {
        val buildRoot = projectDir.toAbsolutePath().normalize()
        val modDir = com.modporter.core.pipeline.GradleModLayout.modModule(buildRoot)
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()

        val metadata = Forge1122ProjectMetadata.inspect(modDir, buildRoot)
        sdkContext?.recordLegacyCoreModIds(modDir, metadata.legacyCoreModIds)
        val atFiles = findAccessTransformers(modDir)
        val targetAt = modDir.resolve("src/main/resources/META-INF/accesstransformer.cfg")
        val javaSrcs = Forge1122ProjectMetadata.javaFiles(modDir)
        val usesItemSetCreativeTab = javaSrcs.any {
            val t = it.readText()
            ".setCreativeTab(" in t || "::setCreativeTab" in t
        }
        val usesContainerListeners = javaSrcs.any { val text = it.readText(); "listeners" in text && ("extends Container" in text || "IContainerListener" in text || "ICrafting" in text) }
        val usesTextureHistory = javaSrcs.any { val text = it.readText(); "blurLast" in text || "mipmapLast" in text }
        val usesIster = javaSrcs.any { "setTileEntityItemStackRenderer" in it.readText() }
        val usesModelChicken = javaSrcs.any { val text = Forge1122ProjectMetadata.readJavaTextNormalized(it).first; "ModelChicken" in text || "ChickenModel" in text }
        val usesBiome = javaSrcs.any { val text = Forge1122ProjectMetadata.readJavaTextNormalized(it).first; "extends Biome" in text || "BiomeProperties" in text }
        val usesFlameParticle = javaSrcs.any { val text = Forge1122ProjectMetadata.readJavaTextNormalized(it).first; "ParticleFlame" in text || "FlameParticle" in text }
        val usesQuadrupedModel = javaSrcs.any {
            val text = Forge1122ProjectMetadata.readJavaTextNormalized(it).first
            "ModelQuadruped" in text || "QuadrupedModel" in text ||
                "ModelSheep1" in text || "ModelSheep2" in text || "SheepModel" in text || "SheepWoolModel" in text ||
                "ModelCow" in text || "CowModel" in text || "ModelPig" in text || "PigModel" in text ||
                "ModelPolarBear" in text || "PolarBearModel" in text
        }
        val usesScreenButtons = javaSrcs.any { val text = Forge1122ProjectMetadata.readJavaTextNormalized(it).first; "buttonList" in text } &&
            javaSrcs.any { val text = Forge1122ProjectMetadata.readJavaTextNormalized(it).first; "buttons" in text }
        val hasAt = atFiles.isNotEmpty() || targetAt.isRegularFile() || usesItemSetCreativeTab || usesContainerListeners || usesTextureHistory || usesIster || usesModelChicken || usesBiome || usesFlameParticle || usesQuadrupedModel || usesScreenButtons

        for (atFile in atFiles) {
            val original = atFile.readText()
            val converted = convertAccessTransformer(original)
            if (atFile != targetAt || converted != original) {
                changes += Change(targetAt, 1, "Convert 1.12.2 access transformer to META-INF/accesstransformer.cfg", original, converted, Confidence.HIGH, RULE_AT)
                if (apply) {
                    Files.createDirectories(targetAt.parent)
                    Files.writeString(targetAt, converted, UTF_8)
                    if (atFile != targetAt) Files.deleteIfExists(atFile)
                }
            }
        }

        val wrapperProps = buildRoot.resolve("gradle/wrapper/gradle-wrapper.properties")
        val desiredWrapper = renderWrapperProperties()
        if (!wrapperProps.isRegularFile() || wrapperProps.readText() != desiredWrapper) {
            val before = if (wrapperProps.isRegularFile()) wrapperProps.readText() else ""
            changes += Change(wrapperProps, 1, "Update Gradle wrapper distribution to 8.4 for ForgeGradle 6", before, desiredWrapper, Confidence.HIGH, RULE_WRAPPER)
            if (apply) {
                Files.createDirectories(wrapperProps.parent)
                Files.writeString(wrapperProps, desiredWrapper, UTF_8)
            }
        }

        val buildFile = modDir.resolve("build.gradle")
        val beforeBuild = if (buildFile.isRegularFile()) buildFile.readText() else ""
        val candidates = sdkContext?.portCandidates?.verifyFor(targetCoordinate).orEmpty()
        val matchedCandidates = selectMatchingPortCandidates(candidates, metadata, beforeBuild)
        val candidateModules = matchedCandidates.flatMap { c ->
            listOfNotNull(
                c.entry.sourceModule.substringAfter(':').lowercase(),
                c.entry.coordinate.split(':').getOrNull(1)?.lowercase(),
            )
        }.toSet()

        val declaredMixin = if (Regex("""(?m)^\s*(?:compile|implementation)\s*\(?\s*['"]org\.spongepowered:mixin:['"]\s*\+\s*project\.mixinVersion\b""").containsMatchIn(beforeBuild)) {
            val props = buildRoot.resolve("gradle.properties")
            if (props.isRegularFile()) Regex("""(?m)^mixinVersion\s*=\s*([0-9]+(?:\.[0-9]+){1,2})[ \t]*\r?$""")
                .findAll(props.readText()).singleOrNull()?.groupValues?.get(1) else null
        } else null
        val mixinConfigs = discoverMixinConfigs(modDir, changes, apply, declaredMixin)

        val settingsFile = buildRoot.resolve("settings.gradle")
        val desiredSettings = renderSettingsGradle()
        val beforeSettings = if (settingsFile.isRegularFile()) settingsFile.readText() else ""
        val (filteredSettings, keptSubDirs) = pruneMissingSubprojects(beforeSettings, buildRoot, candidateModules)
        val updatedSettings = when {
            filteredSettings.isBlank() -> desiredSettings
            "maven.minecraftforge.net" !in filteredSettings -> "$desiredSettings\n$filteredSettings"
            else -> filteredSettings
        }
        if (updatedSettings != beforeSettings) {
            changes += Change(settingsFile, 1, "Update settings.gradle pluginManagement and active subprojects", beforeSettings, updatedSettings, Confidence.HIGH, RULE_BUILD)
            if (apply) {
                Files.writeString(settingsFile, updatedSettings, UTF_8)
            }
        }
        for (subDir in keptSubDirs) {
            if (subDir != modDir) {
                upgradeSubprojectBuildGradle(subDir, changes, apply)
            }
        }

        for (candidate in matchedCandidates) {
            changes += Change(buildFile, 1, "Bind ported prerequisite dependency ${candidate.entry.coordinate}", "", candidate.entry.coordinate, Confidence.HIGH, RULE_PORT_CANDIDATE)
        }

        val afterBuild = renderBuildGradle(metadata, modDir, hasAt, matchedCandidates, mixinConfigs)
        if (afterBuild != beforeBuild) {
            changes += Change(buildFile, 1, "Upgrade build.gradle to ForgeGradle 6 (1.16.5-36.2.42, snapshot_20210309-1.16.5, Java 8)", beforeBuild, afterBuild, Confidence.HIGH, RULE_BUILD)
            if (apply) {
                Files.writeString(buildFile, afterBuild, UTF_8)
            }
        }

        if (metadata.sourceReplacements.isNotEmpty()) {
            for (file in Forge1122ProjectMetadata.javaFiles(modDir)) {
                val beforeJava = Forge1122ProjectMetadata.readJavaTextNormalized(file).first
                var afterJava = beforeJava
                for ((token, value) in metadata.sourceReplacements) {
                    if (token in afterJava) afterJava = afterJava.replace(token, value)
                }
                if (afterJava != beforeJava) {
                    changes += Change(file, 1, "Substitute ForgeGradle source replacement tokens", beforeJava, afterJava, Confidence.HIGH, RULE_BUILD)
                    if (apply) Files.writeString(file, afterJava, UTF_8)
                }
            }
        }

        return PassResult(name, changes, errors)
    }

    private fun findAccessTransformers(modDir: Path): List<Path> {
        val resDir = modDir.resolve("src/main/resources")
        if (!resDir.isDirectory()) return emptyList()
        val found = mutableListOf<Path>()
        Files.walk(resDir).use { stream ->
            stream.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) }
                .filter { p ->
                    val n = p.fileName.toString().lowercase()
                    n == "accesstransformer.cfg" || n.endsWith("_at.cfg")
                }
                .sorted()
                .forEach(found::add)
        }
        return found
    }

    internal fun convertAccessTransformer(raw: String): String {
        val out = mutableListOf<String>()
        for (line in raw.lines()) {
            val hashIdx = line.indexOf('#')
            val comment = if (hashIdx >= 0) line.substring(hashIdx) else ""
            val body = (if (hashIdx >= 0) line.substring(0, hashIdx) else line).trim()
            if (body.isEmpty()) {
                out += line
                continue
            }
            val tokens = body.split(Regex("\\s+")).toMutableList()
            if (tokens.size >= 2) {
                val rawCls = tokens[1].replace('/', '.')
                tokens[1] = if ('$' in rawCls) {
                    val outer = rawCls.substringBefore('$')
                    val inner = rawCls.substringAfter('$')
                    val fullMapped = Forge1122TypeAndMemberMap.fqnRenames["$outer.${inner.replace('$', '.')}"]
                    if (fullMapped != null) {
                        val lastPkgDot = fullMapped.indexOfFirst { it.isUpperCase() }.let { idx ->
                            if (idx > 1) fullMapped.lastIndexOf('.', idx - 1) else -1
                        }
                        if (lastPkgDot > 0) {
                            fullMapped.substring(0, lastPkgDot + 1) + fullMapped.substring(lastPkgDot + 1).replace('.', '$')
                        } else {
                            fullMapped
                        }
                    } else {
                        "${Forge1122TypeAndMemberMap.renameFqn(outer)}\$$inner"
                    }
                } else {
                    Forge1122TypeAndMemberMap.renameFqn(rawCls)
                }
                if (tokens.size >= 3) {
                    tokens[2] = convertAtMember(tokens[2])
                }
            }
            out += tokens.joinToString(" ") + if (comment.isNotEmpty()) " $comment" else ""
        }
        return out.joinToString("\n") + "\n"
    }

    private fun convertAtMember(member: String): String {
        val paren = member.indexOf('(')
        if (paren < 0) return member
        val methodName = member.substring(0, paren)
        val desc = member.substring(paren)
        val updatedDesc = Regex("""L([^;]+);""").replace(desc) { m ->
            val updatedFqn = Forge1122TypeAndMemberMap.renameFqn(m.groupValues[1].replace('/', '.'))
            "L${updatedFqn.replace('.', '/')};"
        }
        return "$methodName$updatedDesc"
    }

    private fun renderSettingsGradle(): String = """
        |pluginManagement {
        |    repositories {
        |        gradlePluginPortal()
        |        maven { url = 'https://maven.minecraftforge.net/' }
        |    }
        |}
        |""".trimMargin()

    private fun renderWrapperProperties(): String = """
        |distributionBase=GRADLE_USER_HOME
        |distributionPath=wrapper/dists
        |distributionUrl=https\://services.gradle.org/distributions/gradle-8.4-all.zip
        |zipStoreBase=GRADLE_USER_HOME
        |zipStorePath=wrapper/dists
        |""".trimMargin()

    private fun renderBuildGradle(
        metadata: Forge1122ModMetadata,
        modDir: Path,
        hasAt: Boolean,
        candidates: List<PinnedPortCandidate>,
        mixinConfigs: List<String> = emptyList(),
    ): String {
        val hasApi = modDir.resolve("src/api/java").isDirectory()
        val libsDir = modDir.resolve("libs")
        val localJars = if (libsDir.isDirectory()) {
            Files.list(libsDir).use { s ->
                s.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".jar") }
                    .map { it.fileName.toString() }
                    .sorted()
                    .toList()
            }
        } else emptyList()

        val javaFilesList = Forge1122ProjectMetadata.javaFiles(modDir)
        val combinedTexts = lazy { javaFilesList.map { Forge1122ProjectMetadata.readJavaTextNormalized(it).first } }
        val usesVecmath = combinedTexts.value.any { txt ->
            "import javax.vecmath." in txt ||
                "TRSRTransformation" in txt ||
                "ICustomModelLoader" in txt ||
                "ModelLoaderRegistry" in txt ||
                "net.minecraftforge.client.model.ModelLoader" in txt ||
                "IModel" in txt ||
                "IBakedModel" in txt ||
                "ItemOverrideList" in txt ||
                "SimpleModelFontRenderer" in txt ||
                "PerspectiveMapWrapper" in txt ||
                "ModelStateComposition" in txt ||
                "UnpackedBakedQuad" in txt ||
                "FastTESR" in txt ||
                "ItemLayerModel" in txt ||
                "IStateMapper" in txt ||
                "StateMapperBase" in txt ||
                "StateMap" in txt ||
                "ItemMeshDefinition" in txt ||
                "OBJLoader" in txt ||
                "LightUtil" in txt ||
                "TextureAtlasSprite" in txt ||
                "DynamicTexture" in txt ||
                "MinecraftForgeClient" in txt ||
                "ForgeHooksClient" in txt ||
                "net.minecraftforge.common.model.animation." in txt ||
                "net.minecraftforge.common.animation." in txt ||
                "setCustomModelResourceLocation(" in txt ||
                "setCustomStateMapper(" in txt ||
                "bindTileEntitySpecialRenderer(" in txt
        }
        val usesTrove = combinedTexts.value.any { "import gnu.trove." in it }
        val rawExternalDeps = metadata.externalDependencies.filter { ext ->
            candidates.none { c -> candidateMatchesExternal(c, ext.notation) }
        } + buildList {
            if (usesVecmath && metadata.externalDependencies.none { it.notation.startsWith("javax.vecmath:") }) {
                add(ExternalDependencySpec("shade", "javax.vecmath:vecmath:1.5.2"))
            }
            if (usesTrove && metadata.externalDependencies.none { it.notation.startsWith("net.sf.trove4j:") }) {
                add(ExternalDependencySpec("shade", "net.sf.trove4j:trove4j:3.0.3"))
            }
        }
        val shadedNotations = rawExternalDeps.filter { it.configuration == "shade" }.map { it.notation }.toSet()
        val externalDeps = rawExternalDeps.filter { it.configuration == "shade" || it.notation !in shadedNotations }
        val localProjectDeps = metadata.localProjectDependencies
            .filter { lp -> candidates.none { c -> candidateMatchesLocalProject(c, lp.notation) } }
            .groupBy { it.notation }
            .values
            .map { group ->
                group.firstOrNull { it.configuration == "shade" }
                    ?: group.firstOrNull { it.configuration == "implementation" }
                    ?: group.first()
            }
        val relocations = metadata.packageRelocations
        val relocatedCandidates = if (relocations.isEmpty()) emptyList() else candidates.filter { c ->
            relocations.any { (fromPkg, _) ->
                val cleanFrom = fromPkg.trimEnd('.')
                c.entry.packagePrefixes.any { pref ->
                    val cleanPref = pref.trimEnd('.')
                    cleanPref == cleanFrom || cleanPref.startsWith("$cleanFrom.")
                }
            }
        }
        val runtimeCandidates = candidates.filterNot { it in relocatedCandidates }
        val hasShadeDeps = externalDeps.any { it.configuration == "shade" } || localProjectDeps.any { it.configuration == "shade" }
        val nonShadeExternalDeps = externalDeps.filter { it.configuration != "shade" }

        return buildString {
            appendLine("plugins {")
            appendLine("    id 'eclipse'")
            appendLine("    id 'idea'")
            appendLine("    id 'net.minecraftforge.gradle' version '[6.0,6.2)'")
            appendLine("}")
            appendLine()
            appendLine("version = '${escapeGroovy(metadata.version)}'")
            appendLine("group = '${escapeGroovy(metadata.group)}'")
            appendLine()
            appendLine("base {")
            appendLine("    archivesName = '${escapeGroovy(metadata.archivesBaseName)}'")
            appendLine("}")
            appendLine()
            appendLine("java.toolchain.languageVersion = JavaLanguageVersion.of(8)")
            appendLine()
            val hasLegacyApiJars = nonShadeExternalDeps.isNotEmpty() || localJars.isNotEmpty()
            if (hasShadeDeps || hasLegacyApiJars || relocatedCandidates.isNotEmpty()) {
                appendLine("configurations {")
                if (hasShadeDeps) {
                    appendLine("    shade")
                    appendLine("    implementation.extendsFrom shade")
                }
                if (hasLegacyApiJars) {
                    appendLine("    modporterExternalApi")
                }
                if (relocatedCandidates.isNotEmpty()) {
                    appendLine("    modporterRelocateShade")
                    appendLine("    compileOnly.extendsFrom modporterRelocateShade")
                }
                appendLine("}")
                appendLine()
            }
            if (hasApi) {
                appendLine("sourceSets {")
                appendLine("    main {")
                appendLine("        java {")
                appendLine("            srcDir 'src/api/java'")
                appendLine("        }")
                if (modDir.resolve("src/api/resources").isDirectory()) {
                    appendLine("        resources {")
                    appendLine("            srcDir 'src/api/resources'")
                    appendLine("        }")
                }
                appendLine("    }")
                appendLine("}")
                appendLine()
            }
            appendLine("minecraft {")
            appendLine("    mappings channel: 'snapshot', version: '20210309-1.16.5'")
            appendLine("    if (file('src/main/resources/META-INF/accesstransformer.cfg').exists()) {")
            appendLine("        accessTransformer = file('src/main/resources/META-INF/accesstransformer.cfg')")
            appendLine("    }")
            appendLine("    runs {")
            appendLine("        client {")
            appendLine("            workingDirectory project.file('run')")
            appendLine("            property 'forge.logging.markers', 'REGISTRIES'")
            appendLine("            property 'forge.logging.console.level', 'info'")
            for (cfg in mixinConfigs) {
                appendLine("            arg \"-mixin.config=${escapeGroovy(cfg)}\"")
            }
            appendLine("            mods {")
            appendLine("                \"${metadata.modId}\" {")
            appendLine("                    source sourceSets.main")
            appendLine("                }")
            appendLine("            }")
            appendLine("        }")
            appendLine("        server {")
            appendLine("            workingDirectory project.file('run')")
            appendLine("            property 'forge.logging.markers', 'REGISTRIES'")
            appendLine("            property 'forge.logging.console.level', 'info'")
            for (cfg in mixinConfigs) {
                appendLine("            arg \"-mixin.config=${escapeGroovy(cfg)}\"")
            }
            appendLine("            mods {")
            appendLine("                \"${metadata.modId}\" {")
            appendLine("                    source sourceSets.main")
            appendLine("                }")
            appendLine("            }")
            appendLine("        }")
            appendLine("    }")
            appendLine("}")
            appendLine()
            appendLine("repositories {")
            for ((repo, repoCandidates) in candidates.groupBy { it.repository }) {
                val coords = repoCandidates.mapNotNull { c ->
                    val parts = c.entry.coordinate.split(':')
                    if (parts.size >= 3) Triple(parts[0], parts[1], parts[2]) else null
                }.distinct()
                if (coords.isNotEmpty()) {
                    appendLine("    exclusiveContent {")
                    appendLine("        forRepository {")
                    appendLine("            maven {")
                    appendLine("                url = uri('${repo.toUri()}')")
                    appendLine("                metadataSources { mavenPom(); artifact() }")
                    appendLine("            }")
                    appendLine("        }")
                    appendLine("        filter {")
                    for ((g, a, v) in coords) {
                        appendLine("            includeVersion '${escapeGroovy(g)}', '${escapeGroovy(a)}', '${escapeGroovy(v)}'")
                    }
                    appendLine("        }")
                    appendLine("    }")
                }
            }
            appendLine("    mavenCentral()")
            val repoUrls = (metadata.externalMavenUrls + candidates.flatMap { it.entry.mavenRepositories }).distinct()
            for (url in repoUrls) {
                appendLine("    maven {")
                appendLine("        url = uri('${escapeGroovy(url)}')")
                if (url.startsWith("http://", ignoreCase = true)) {
                    appendLine("        allowInsecureProtocol = true")
                }
                appendLine("        metadataSources { mavenPom(); artifact() }")
                appendLine("    }")
            }
            for (ivy in metadata.ivyRepositories) {
                appendLine("    ivy {")
                appendLine("        url = uri('${escapeGroovy(ivy.url)}')")
                appendLine("        patternLayout {")
                appendLine("            artifact '${escapeGroovy(ivy.artifactPattern)}'")
                appendLine("        }")
                appendLine("        metadataSources { artifact() }")
                appendLine("    }")
            }
            for (repo in candidates.map { it.repository }.distinct()) {
                appendLine("    maven {")
                appendLine("        url = uri('${repo.toUri()}')")
                appendLine("        metadataSources { mavenPom(); artifact() }")
                appendLine("    }")
            }
            appendLine("}")
            appendLine()
            appendLine("dependencies {")
            appendLine("    minecraft 'net.minecraftforge:forge:1.16.5-36.2.42'")
            for (lp in localProjectDeps) {
                appendLine("    ${lp.configuration} project('${escapeGroovy(lp.notation)}')")
            }
            for (dep in externalDeps) {
                val cfg = if (dep.configuration != "shade") "modporterExternalApi" else dep.configuration
                appendLine("    $cfg '${escapeGroovy(dep.notation)}'")
            }
            if (hasLegacyApiJars) {
                appendLine("    implementation fileTree(dir: \"\$buildDir/modporter-remapped-api\", include: ['*.jar'])")
            }
            for (candidate in runtimeCandidates) {
                appendLine("    implementation fg.deobf('${escapeGroovy(candidate.entry.coordinate)}')")
            }
            for (candidate in relocatedCandidates) {
                appendLine("    modporterRelocateShade fg.deobf('${escapeGroovy(candidate.entry.coordinate)}')")
            }
            for (jarName in localJars) {
                appendLine("    modporterExternalApi files('libs/${escapeGroovy(jarName)}')")
            }
            appendLine("}")
            appendLine()
            if (hasLegacyApiJars) {
                append(renderLegacyApiRemapTask())
                appendLine()
            }
            appendLine("jar {")
            if (hasShadeDeps) {
                appendLine("    from({ configurations.shade.collect { it.isDirectory() ? it : zipTree(it) } }) {")
                appendLine("        exclude 'META-INF', 'META-INF/**'")
                appendLine("    }")
            }
            appendLine("    manifest {")
            appendLine("        attributes([")
            appendLine("            'Specification-Title': '${escapeGroovy(metadata.modId)}',")
            appendLine("            'Specification-Version': '1',")
            appendLine("            'Implementation-Title': project.name,")
            if (mixinConfigs.isNotEmpty()) {
                appendLine("            'MixinConfigs': '${escapeGroovy(mixinConfigs.joinToString(","))}',")
            }
            appendLine("            'Implementation-Version': project.jar.archiveVersion")
            appendLine("        ])")
            appendLine("    }")
            if (relocations.isNotEmpty()) {
                append(renderJarRelocationDoLast(relocations, hasShadeRelocateCfg = relocatedCandidates.isNotEmpty()))
            }
            appendLine("    finalizedBy 'reobfJar'")
            appendLine("}")
            appendLine()
            appendLine("tasks.withType(JavaCompile).configureEach {")
            appendLine("    options.encoding = 'UTF-8'")
            appendLine("    options.incremental = false")
            appendLine("    options.compilerArgs += ['-Xmaxerrs', '500']")
            appendLine("}")
        }
    }

    private fun pruneMissingSubprojects(
        settings: String,
        buildRoot: Path,
        candidateModules: Set<String>,
    ): Pair<String, List<Path>> {
        if (settings.isBlank()) return "" to emptyList()
        val projectDirRegex = Regex("""^\s*project\s*\(\s*['"]([^'"]+)['"]\s*\)\.projectDir\s*=\s*(?:new\s+File\s*\(|file\s*\()\s*(?:settingsDir\s*,\s*)?['"]([^'"]+)['"]\s*\)""")
        val customDirs = linkedMapOf<String, String>()
        for (line in settings.lines()) {
            val pm = projectDirRegex.find(line) ?: continue
            val pName = pm.groupValues[1].trim().let { if (it.startsWith(":")) it else ":$it" }
            val dirRel = pm.groupValues[2].trim().removePrefix("./").removePrefix(".\\").replace('\\', '/')
            if (dirRel.isNotEmpty()) customDirs[pName] = dirRel
        }
        val includeLineRegex = Regex("""^\s*include\b(.*)$""")
        val quotedRegex = Regex("""['"]([^'"]+)['"]""")
        val keptProjects = linkedSetOf<String>()
        val keptSubDirs = linkedSetOf<Path>()
        val out = mutableListOf<String>()
        for (line in settings.lines()) {
            val pm = projectDirRegex.find(line)
            if (pm != null) {
                val pName = pm.groupValues[1].trim().let { if (it.startsWith(":")) it else ":$it" }
                if (pName in keptProjects) out += line
                continue
            }
            val m = includeLineRegex.matchEntire(line)
            if (m == null) {
                out += line
                continue
            }
            val names = quotedRegex.findAll(m.groupValues[1]).map { it.groupValues[1] }.toList()
            if (names.isEmpty()) {
                out += line
                continue
            }
            val kept = names.filter { raw ->
                val normProj = raw.trim().let { if (it.startsWith(":")) it else ":$it" }
                val relPath = customDirs[normProj] ?: raw.trim().trimStart(':').replace(':', '/')
                val leaf = relPath.substringAfterLast('/').lowercase()
                val projLeaf = normProj.substringAfterLast(':').lowercase()
                if (leaf in candidateModules || projLeaf in candidateModules) return@filter false
                val subDir = buildRoot.resolve(relPath)
                val valid = subDir.resolve("build.gradle").isRegularFile() || subDir.resolve("build.gradle.kts").isRegularFile()
                if (valid) {
                    keptProjects.add(normProj)
                    keptSubDirs.add(subDir)
                }
                valid
            }
            if (kept.isNotEmpty()) {
                out += kept.joinToString(", ", prefix = "include ") { "'$it'" }
            }
        }
        return out.joinToString("\n").trimEnd() to keptSubDirs.toList()
    }

    private fun upgradeSubprojectBuildGradle(
        subDir: Path,
        changes: MutableList<Change>,
        apply: Boolean,
    ) {
        val gradleFile = subDir.resolve("build.gradle")
        if (!gradleFile.isRegularFile()) return
        val before = gradleFile.readText()
        var after = before
        if (Regex("""(?m)^\s*compile(\s|\()""").containsMatchIn(after)) {
            after = after
                .replace(Regex("""(?m)^(\s*apply\s+plugin\s*:\s*['"])java(['"])"""), "$1java-library$2")
                .replace(Regex("""(?m)^(\s*)compile(\s|\()"""), "$1api$2")
        }
        after = after
            .replace(Regex("""(?m)^(\s*)testCompile(\s|\()"""), "$1testImplementation$2")
            .replace(Regex("""(?m)^(\s*)testRuntime(\s|\()"""), "$1testRuntimeOnly$2")
            .replace(Regex("""(?m)^\s*classifier\s*="""), "    archiveClassifier =")
            .replace(Regex("""(?m)^\s*jcenter\s*\(\s*\)\s*\r?\n?"""), "")
        if ("JavaLanguageVersion" !in after && "sourceCompatibility" !in after) {
            after = "$after\njava {\n    toolchain {\n        languageVersion = JavaLanguageVersion.of(8)\n    }\n}\n"
        }
        if ("javadoc" in after && "Xdoclint:none" !in after) {
            after = "$after\ntasks.withType(Javadoc).configureEach {\n    options.addStringOption('Xdoclint:none', '-quiet')\n    failOnError = false\n}\n"
        }
        if (after != before) {
            changes += Change(gradleFile, 1, "Upgrade subproject build.gradle for Gradle 8.4 and Java 8 toolchain", before, after, Confidence.HIGH, RULE_BUILD)
            if (apply) {
                Files.writeString(gradleFile, after, UTF_8)
            }
        }
    }

    internal fun toJvmInternalName(fqn: String): String {
        val parts = fqn.split('.')
        val firstClassIdx = parts.indexOfFirst { it.isNotEmpty() && it[0].isUpperCase() }
        if (firstClassIdx < 0 || firstClassIdx == parts.lastIndex) return fqn.replace('.', '/')
        val pkgAndOuter = parts.subList(0, firstClassIdx + 1).joinToString("/")
        val nested = parts.subList(firstClassIdx + 1, parts.size).joinToString("$")
        return "$pkgAndOuter\$$nested"
    }

    private fun renderLegacyApiRemapTask(): String {
        val internalPairs = Forge1122TypeAndMemberMap.fqnRenames.entries
            .map { (k, v) -> toJvmInternalName(k) to toJvmInternalName(v) }
            .filter { (k, v) -> k != v }
            .plus("net/minecraft/world/chunk/storage/ExtendedBlockStorage" to "net/minecraft/world/chunk/ChunkSection")
            .sortedByDescending { it.first.length }
        return buildString {
            appendLine("tasks.register('remapLegacyApiJars') {")
            appendLine("    def outDir = file(\"\$buildDir/modporter-remapped-api\")")
            appendLine("    inputs.files(configurations.modporterExternalApi)")
            appendLine("    outputs.dir(outDir)")
            appendLine("    doLast {")
            appendLine("        outDir.mkdirs()")
            appendLine("        def renames = new LinkedHashMap<String, String>()")
            for ((k, v) in internalPairs) {
                appendLine("        renames.put('${escapeGroovy(k)}', '${escapeGroovy(v)}')")
            }
            appendLine("        def remapUtf8 = { String s ->")
            appendLine("            String r = renames.get(s)")
            appendLine("            if (r != null) return r")
            appendLine("            String cur = s")
            appendLine("            if (cur.contains('net/minecraft/') || cur.contains('net/minecraftforge/')) {")
            appendLine("                for (Map.Entry<String, String> e : renames.entrySet()) {")
            appendLine("                    String src = e.getKey(); String dst = e.getValue()")
            appendLine("                    if (cur.contains('L' + src + ';')) cur = cur.replace('L' + src + ';', 'L' + dst + ';')")
            appendLine("                    if (cur.contains('L' + src + '<')) cur = cur.replace('L' + src + '<', 'L' + dst + '<')")
            appendLine("                    if (cur.contains('L' + src + '.')) cur = cur.replace('L' + src + '.', 'L' + dst + '.')")
            appendLine("                    if (cur.contains(src + '\$')) cur = cur.replace(src + '\$', dst + '\$')")
            appendLine("                }")
            appendLine("            }")
            appendLine("            return cur")
            appendLine("        }")
            appendLine("        def remapClassBytes = { byte[] raw ->")
            appendLine("            def dis = new java.io.DataInputStream(new java.io.ByteArrayInputStream(raw))")
            appendLine("            int magic = dis.readInt()")
            appendLine("            if (magic != (int) 0xCAFEBABE) return raw")
            appendLine("            int minor = dis.readUnsignedShort(); int major = dis.readUnsignedShort()")
            appendLine("            int cpCount = dis.readUnsignedShort()")
            appendLine("            def baos = new java.io.ByteArrayOutputStream(raw.length + 256)")
            appendLine("            def dos = new java.io.DataOutputStream(baos)")
            appendLine("            dos.writeInt(magic); dos.writeShort(minor); dos.writeShort(major); dos.writeShort(cpCount)")
            appendLine("            int i = 1")
            appendLine("            while (i < cpCount) {")
            appendLine("                int tag = dis.readUnsignedByte()")
            appendLine("                dos.writeByte(tag)")
            appendLine("                switch (tag) {")
            appendLine("                    case 1: dos.writeUTF(remapUtf8(dis.readUTF())); break")
            appendLine("                    case 3: case 4: dos.writeInt(dis.readInt()); break")
            appendLine("                    case 5: case 6: dos.writeLong(dis.readLong()); i++; break")
            appendLine("                    case 7: case 8: case 16: case 19: case 20: dos.writeShort(dis.readUnsignedShort()); break")
            appendLine("                    case 9: case 10: case 11: case 12: case 17: case 18: dos.writeInt(dis.readInt()); break")
            appendLine("                    case 15: dos.writeByte(dis.readUnsignedByte()); dos.writeShort(dis.readUnsignedShort()); break")
            appendLine("                    default: return raw")
            appendLine("                }")
            appendLine("                i++")
            appendLine("            }")
            appendLine("            byte[] buf = new byte[8192]; int n")
            appendLine("            while ((n = dis.read(buf)) >= 0) dos.write(buf, 0, n)")
            appendLine("            return baos.toByteArray()")
            appendLine("        }")
            appendLine("        configurations.modporterExternalApi.files.each { File jar ->")
            appendLine("            File dst = new File(outDir, jar.name)")
            appendLine("            def zf = new java.util.zip.ZipFile(jar)")
            appendLine("            def zos = new java.util.zip.ZipOutputStream(new java.io.FileOutputStream(dst))")
            appendLine("            def seen = new HashSet<String>()")
            appendLine("            try {")
            appendLine("                def en = zf.entries()")
            appendLine("                byte[] ebuf = new byte[8192]")
            appendLine("                while (en.hasMoreElements()) {")
            appendLine("                    def entry = en.nextElement()")
            appendLine("                    if (!seen.add(entry.name)) continue")
            appendLine("                    zos.putNextEntry(new java.util.zip.ZipEntry(entry.name))")
            appendLine("                    if (!entry.isDirectory()) {")
            appendLine("                        def ebaos = new java.io.ByteArrayOutputStream()")
            appendLine("                        def eis = zf.getInputStream(entry)")
            appendLine("                        try {")
            appendLine("                            int r")
            appendLine("                            while ((r = eis.read(ebuf)) >= 0) ebaos.write(ebuf, 0, r)")
            appendLine("                        } finally { eis.close() }")
            appendLine("                        byte[] data = ebaos.toByteArray()")
            appendLine("                        if (entry.name.endsWith('.class')) data = remapClassBytes(data)")
            appendLine("                        zos.write(data)")
            appendLine("                    }")
            appendLine("                    zos.closeEntry()")
            appendLine("                }")
            appendLine("            } finally { zf.close(); zos.close() }")
            appendLine("        }")
            appendLine("    }")
            appendLine("}")
            appendLine("tasks.named('compileJava').configure { dependsOn 'remapLegacyApiJars' }")
        }
    }

    private fun discoverMixinConfigs(
        modDir: Path,
        changes: MutableList<Change>,
        apply: Boolean,
        declaredMixin: String?,
    ): List<String> {
        val resDir = modDir.resolve("src/main/resources")
        if (!resDir.isDirectory()) return emptyList()
        val configs = mutableListOf<String>()
        val json = Json { ignoreUnknownKeys = true; isLenient = true }
        val jsonFiles = Files.list(resDir).use { stream ->
            stream.filter { Files.isRegularFile(it) && it.fileName.toString().lowercase().endsWith(".json") }
                .sorted()
                .toList()
        }
        for (file in jsonFiles) {
            val obj = runCatching { json.parseToJsonElement(file.readText()) as? JsonObject }.getOrNull() ?: continue
            val hasPackage = obj["package"] != null
            val hasMixins = obj["mixins"] != null || obj["client"] != null || obj["server"] != null
            if (!hasPackage || !hasMixins) continue
            val cfgName = file.fileName.toString()
            configs += cfgName
            if ("minVersion" !in obj && declaredMixin != null) {
                val after = JsonObject(obj + ("minVersion" to kotlinx.serialization.json.JsonPrimitive(declaredMixin))).toString() + "\n"
                changes += Change(file, 1, "Bind the source Mixin dependency version to its manifest", file.readText(), after, Confidence.HIGH, RULE_BUILD)
                if (apply) Files.writeString(file, after, UTF_8)
            }
            val refmap = obj["refmap"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            if (refmap != null) {
                val refmapPath = resDir.resolve(refmap)
                if (!refmapPath.isRegularFile()) {
                    val emptyRefmap = """{"mappings":{},"data":{"searge":{}}}""" + "\n"
                    changes += Change(refmapPath, 1, "Generate empty Mixin refmap for Forge 1.16.5 compilation", "", emptyRefmap, Confidence.HIGH, RULE_BUILD)
                    if (apply) {
                        Files.createDirectories(refmapPath.parent)
                        Files.writeString(refmapPath, emptyRefmap, UTF_8)
                    }
                }
            }
        }
        return configs
    }

    private fun renderJarRelocationDoLast(
        relocations: List<Pair<String, String>>,
        hasShadeRelocateCfg: Boolean,
    ): String = buildString {
        appendLine("    doLast {")
        appendLine("        def relocPairs = [")
        relocations.forEachIndexed { idx, (srcPkg, dstPkg) ->
            val comma = if (idx + 1 < relocations.size) "," else ""
            appendLine("            ['${escapeGroovy(srcPkg)}', '${escapeGroovy(dstPkg)}', '__MP_SENT_${idx}_S__', '__MP_SENT_${idx}_D__']$comma")
        }
        appendLine("        ]")
        appendLine("        def remapStr = { String s ->")
        appendLine("            String cur = s")
        appendLine("            for (def pair : relocPairs) {")
        appendLine("                String srcDot = pair[0]; String dstDot = pair[1]")
        appendLine("                String srcSlash = srcDot.replace('.', '/'); String dstSlash = dstDot.replace('.', '/')")
        appendLine("                String sentS = pair[2]; String sentD = pair[3]")
        appendLine("                if (cur == srcSlash) { cur = dstSlash; continue }")
        appendLine("                if (cur == srcDot) { cur = dstDot; continue }")
        appendLine("                if (cur.contains(srcSlash + '/')) {")
        appendLine("                    if (cur.contains(dstSlash + '/')) cur = cur.replace(dstSlash + '/', sentS)")
        appendLine("                    cur = cur.replace(srcSlash + '/', dstSlash + '/')")
        appendLine("                    if (cur.contains(sentS)) cur = cur.replace(sentS, dstSlash + '/')")
        appendLine("                }")
        appendLine("                if (cur.contains(srcDot + '.')) {")
        appendLine("                    if (cur.contains(dstDot + '.')) cur = cur.replace(dstDot + '.', sentD)")
        appendLine("                    cur = cur.replace(srcDot + '.', dstDot + '.')")
        appendLine("                    if (cur.contains(sentD)) cur = cur.replace(sentD, dstDot + '.')")
        appendLine("                }")
        appendLine("            }")
        appendLine("            return cur")
        appendLine("        }")
        appendLine("        def remapEntryPath = { String p ->")
        appendLine("            String cur = p")
        appendLine("            for (def pair : relocPairs) {")
        appendLine("                String srcPrefix = pair[0].replace('.', '/') + '/'")
        appendLine("                String dstPrefix = pair[1].replace('.', '/') + '/'")
        appendLine("                if (cur.startsWith(srcPrefix) && !cur.startsWith(dstPrefix)) {")
        appendLine("                    cur = dstPrefix + cur.substring(srcPrefix.length())")
        appendLine("                }")
        appendLine("            }")
        appendLine("            return cur")
        appendLine("        }")
        appendLine("        def remapRelocBytes = { byte[] raw ->")
        appendLine("            def dis = new java.io.DataInputStream(new java.io.ByteArrayInputStream(raw))")
        appendLine("            int magic = dis.readInt()")
        appendLine("            if (magic != (int) 0xCAFEBABE) return raw")
        appendLine("            int minor = dis.readUnsignedShort(); int major = dis.readUnsignedShort()")
        appendLine("            int cpCount = dis.readUnsignedShort()")
        appendLine("            def baos = new java.io.ByteArrayOutputStream(raw.length + 256)")
        appendLine("            def dos = new java.io.DataOutputStream(baos)")
        appendLine("            dos.writeInt(magic); dos.writeShort(minor); dos.writeShort(major); dos.writeShort(cpCount)")
        appendLine("            int i = 1")
        appendLine("            while (i < cpCount) {")
        appendLine("                int tag = dis.readUnsignedByte()")
        appendLine("                dos.writeByte(tag)")
        appendLine("                switch (tag) {")
        appendLine("                    case 1: dos.writeUTF(remapStr(dis.readUTF())); break")
        appendLine("                    case 3: case 4: dos.writeInt(dis.readInt()); break")
        appendLine("                    case 5: case 6: dos.writeLong(dis.readLong()); i++; break")
        appendLine("                    case 7: case 8: case 16: case 19: case 20: dos.writeShort(dis.readUnsignedShort()); break")
        appendLine("                    case 9: case 10: case 11: case 12: case 17: case 18: dos.writeInt(dis.readInt()); break")
        appendLine("                    case 15: dos.writeByte(dis.readUnsignedByte()); dos.writeShort(dis.readUnsignedShort()); break")
        appendLine("                    default: return raw")
        appendLine("                }")
        appendLine("                i++")
        appendLine("            }")
        appendLine("            byte[] buf = new byte[8192]; int n")
        appendLine("            while ((n = dis.read(buf)) >= 0) dos.write(buf, 0, n)")
        appendLine("            return baos.toByteArray()")
        appendLine("        }")
        appendLine("        def providedEntries = new HashSet<String>()")
        if (hasShadeRelocateCfg) {
            appendLine("        def shadedSet = configurations.modporterRelocateShade.files")
            appendLine("        configurations.compileClasspath.files.each { File depJar ->")
            appendLine("            if (depJar.isFile() && !shadedSet.contains(depJar) && depJar.name.endsWith('.jar')) {")
            appendLine("                def dzf = new java.util.zip.ZipFile(depJar)")
            appendLine("                try {")
            appendLine("                    def den = dzf.entries()")
            appendLine("                    while (den.hasMoreElements()) {")
            appendLine("                        def de = den.nextElement()")
            appendLine("                        if (!de.isDirectory()) providedEntries.add(de.name)")
            appendLine("                    }")
            appendLine("                } finally { dzf.close() }")
            appendLine("            }")
            appendLine("        }")
        }
        appendLine("        File jarFile = archiveFile.get().asFile")
        appendLine("        File tmpJar = new File(jarFile.parentFile, jarFile.name + '.reloc.tmp')")
        appendLine("        def written = new HashSet<String>()")
        appendLine("        def zosStream = new java.util.zip.ZipOutputStream(new java.io.FileOutputStream(tmpJar))")
        appendLine("        try {")
        appendLine("            def copyWithZos = { File srcJar, boolean isShaded ->")
        appendLine("                def zf = new java.util.zip.ZipFile(srcJar)")
        appendLine("                try {")
        appendLine("                    def en = zf.entries()")
        appendLine("                    byte[] ebuf = new byte[8192]")
        appendLine("                    while (en.hasMoreElements()) {")
        appendLine("                        def e = en.nextElement()")
        appendLine("                        String orig = e.name")
        appendLine("                        if (e.isDirectory()) continue")
        appendLine("                        if (isShaded && (orig == 'META-INF' || orig.startsWith('META-INF/') || orig == 'pack.mcmeta' || orig.endsWith('/ModporterLibraryBootstrap.class') || orig.contains('/ModporterLibraryBootstrap$'))) continue")
        appendLine("                        String outName = remapEntryPath(orig)")
        appendLine("                        if (isShaded && providedEntries.contains(outName)) continue")
        appendLine("                        if (!written.add(outName)) continue")
        appendLine("                        def ebaos = new java.io.ByteArrayOutputStream()")
        appendLine("                        def eis = zf.getInputStream(e)")
        appendLine("                        try {")
        appendLine("                            int r; while ((r = eis.read(ebuf)) >= 0) ebaos.write(ebuf, 0, r)")
        appendLine("                        } finally { eis.close() }")
        appendLine("                        byte[] data = ebaos.toByteArray()")
        appendLine("                        if (orig.endsWith('.class')) data = remapRelocBytes(data)")
        appendLine("                        zosStream.putNextEntry(new java.util.zip.ZipEntry(outName))")
        appendLine("                        zosStream.write(data)")
        appendLine("                        zosStream.closeEntry()")
        appendLine("                    }")
        appendLine("                } finally { zf.close() }")
        appendLine("            }")
        appendLine("            copyWithZos(jarFile, false)")
        if (hasShadeRelocateCfg) {
            appendLine("            configurations.modporterRelocateShade.files.each { File dep -> if (dep.isFile() && dep.name.endsWith('.jar')) copyWithZos(dep, true) }")
        }
        appendLine("        } finally { zosStream.close() }")
        appendLine("        jarFile.delete()")
        appendLine("        tmpJar.renameTo(jarFile)")
        appendLine("    }")
    }

    private fun escapeGroovy(s: String): String = s.replace("\\", "\\\\").replace("'", "\\'")
}
