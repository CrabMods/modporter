package com.modporter.rules.forge1165to1122

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.Locale
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Rewrites Forge 1.16.5 Gradle projects (FG4/FG5/FG6, Gradle 6.8.3+) to Forge 1.12.2-14.23.5.2860
 * (ForgeGradle 3.0.197, Gradle 4.9, MCP stable_39-1.12, Java 8).
 *
 * Fail-closed contracts:
 * - Refuses Kotlin DSL (`build.gradle.kts` / `settings.gradle.kts`) with zero file mutations.
 * - Refuses projects where `group`, `version`, or `modId` cannot be proven (never guesses defaults).
 * - Refuses unmapped third-party dependencies, repositories, or Mixin plugins instead of dropping them.
 */
internal class Forge1165To1122GradleBuildPass(
    private val staging: Forge1165To1122StagedWorkspace? = null,
) : Pass {
    override val name = "Backport Forge 1.16.5 Gradle build to Forge 1.12.2"
    override val order = 10
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(RULE_BUILD, RULE_WRAPPER, RULE_PROPERTIES, RULE_SETTINGS)

    companion object {
        const val RULE_BUILD = "forge1165-1122.gradle-build"
        const val RULE_WRAPPER = "forge1165-1122.gradle-wrapper"
        const val RULE_PROPERTIES = "forge1165-1122.gradle-properties"
        const val RULE_SETTINGS = "forge1165-1122.settings-gradle"

        const val TARGET_MC_VERSION = "1.12.2"
        const val TARGET_FORGE_VERSION = "14.23.5.2860"
        const val TARGET_FG_VERSION = "3.0.197"
        const val TARGET_MAPPINGS_CHANNEL = "stable"
        const val TARGET_MAPPINGS_VERSION = "39-1.12"
        const val TARGET_GRADLE_URL = "https\\://services.gradle.org/distributions/gradle-4.9-bin.zip"
        const val TARGET_GRADLE_SHA256 = "e66e69dce8173dd2004b39ba93586a184628bc6c28461bc771d6835f7f9b0d28"

        private val allowedRepoUrls = setOf(
            "https://maven.minecraftforge.net",
            "https://files.minecraftforge.net/maven",
            "https://repo.maven.apache.org/maven2",
            "https://repo1.maven.org/maven2",
            "https://plugins.gradle.org/m2",
            "https://libraries.minecraft.net",
        )

        // Exact boilerplate access transformer lines emitted exclusively by forward route forge-1.12.2-to-forge-1.16.5
        // for its ModporterLegacy* 1.16.5 compatibility shims.
        private val knownForwardBridgeAtSignatures = setOf(
            "public-f net.minecraft.world.biome.Biome",
            "public net.minecraft.world.biome.Biome <init>(Lnet/minecraft/world/biome/Biome\$Climate;Lnet/minecraft/world/biome/Biome\$Category;FFLnet/minecraft/world/biome/BiomeAmbience;Lnet/minecraft/world/biome/BiomeGenerationSettings;Lnet/minecraft/world/biome/MobSpawnInfo;)V",
            "public net.minecraft.entity.Entity field_70146_Z",
            "public-f net.minecraft.client.renderer.texture.AtlasTexture field_94252_e",
            "public net.minecraft.world.server.ChunkManager func_223491_f()Ljava/lang/Iterable;",
            "public net.minecraft.client.renderer.model.ModelRenderer\$ModelBox field_78254_i",
            "public net.minecraft.client.renderer.model.ModelRenderer\$TexturedQuad",
            "public net.minecraft.client.renderer.model.ModelRenderer\$PositionTextureVertex",
            "public net.minecraft.client.renderer.BufferBuilder field_179001_a",
            "public net.minecraft.client.renderer.BufferBuilder field_179006_k",
            "public net.minecraft.client.renderer.BufferBuilder field_178997_d",
            "public net.minecraft.client.renderer.BufferBuilder field_227821_i_",
            "public net.minecraft.client.renderer.BufferBuilder field_227822_j_",
            "public net.minecraft.client.renderer.BufferBuilder field_227823_k_",
            "public net.minecraft.client.renderer.BufferBuilder field_227824_l_",
            "public net.minecraft.client.renderer.BufferBuilder field_227825_m_",
            "public-f net.minecraft.item.Item ister",
            "public net.minecraft.client.gui.screen.Screen field_230706_i_",
        )
    }

    private fun isDeadForwardBridgeAt(project: Path, atFile: Path): Boolean {
        val rawLines = atFile.readText(UTF_8).lineSequence()
            .map { it.substringBefore('#').trim() }
            .filter { it.isNotEmpty() }
            .toList()
        if (rawLines.isEmpty() || !rawLines.all { it in knownForwardBridgeAtSignatures }) return false
        val javaRoot = project.resolve("src/main/java")
        if (!javaRoot.isDirectory(NOFOLLOW_LINKS)) return false
        val javaFiles = Files.walk(javaRoot).use { s ->
            s.filter { it.isRegularFile(NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".java") }.toList()
        }
        val shims = javaFiles.filter { isGeneratedForwardBridgeShim(it) }
        if (shims.isEmpty()) return false
        val shimNames = shims.map { it.fileName.toString().removeSuffix(".java") }
        val nonShimSources = javaFiles.filter { it !in shims }.map { stripNativeRestorableShimRefs(it.readText(UTF_8)) }
        return shimNames.none { name ->
            val re = Regex("""\b${Regex.escape(name)}\b""")
            nonShimSources.any { re.containsMatchIn(it) }
        }
    }

    override fun analyze(projectDir: Path): PassResult = run(projectDir, apply = false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, apply = true)

    private fun run(project: Path, apply: Boolean): PassResult {
        staging?.reset()
        if (!project.isDirectory(NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()

        val buildKts = project.resolve("build.gradle.kts")
        val settingsKts = project.resolve("settings.gradle.kts")
        if (buildKts.isRegularFile(NOFOLLOW_LINKS) || settingsKts.isRegularFile(NOFOLLOW_LINKS)) {
            val which = if (buildKts.isRegularFile(NOFOLLOW_LINKS)) "build.gradle.kts" else "settings.gradle.kts"
            errors += "$which: Kotlin DSL Gradle projects are unsupported by Forge 1.16.5 -> 1.12.2 backport; refusing partial rewrite"
            staging?.markFailed()
            return PassResult(name, emptyList(), errors)
        }

        val buildFile = project.resolve("build.gradle")
        if (!buildFile.isRegularFile(NOFOLLOW_LINKS)) return PassResult(name, emptyList())

        val settingsFile = project.resolve("settings.gradle")
        val propsFile = project.resolve("gradle.properties")
        val wrapperProps = project.resolve("gradle/wrapper/gradle-wrapper.properties")

        try {
            val bgBefore = buildFile.readText(UTF_8)
            val bgClean = stripGroovyComments(bgBefore)
            val props = readForge1165GradleProperties(project)

            if ("org.spongepowered.mixin" in bgClean || Regex("""\bmixin\s*\{""").containsMatchIn(bgClean)) {
                throw IllegalArgumentException("MixinGradle build configuration has no verified automatic Forge 1.12.2 backport")
            }
            val atFile = project.resolve("src/main/resources/META-INF/accesstransformer.cfg")
            var deleteDeadAt = false
            if (atFile.isRegularFile(NOFOLLOW_LINKS)) {
                if (isDeadForwardBridgeAt(project, atFile)) {
                    val atBefore = atFile.readText(UTF_8)
                    deleteDeadAt = true
                    changes += Change(
                        atFile,
                        1,
                        "Remove unreferenced forward-route ModporterLegacy access transformer",
                        atBefore,
                        "",
                        Confidence.HIGH,
                        RULE_BUILD,
                    )
                } else {
                    throw IllegalArgumentException("Forge 1.16.5 META-INF/accesstransformer.cfg requires manual SRG verification for Forge 1.12.2")
                }
            }

            // Validate settings.gradle pluginManagement repositories if present
            if (settingsFile.isRegularFile(NOFOLLOW_LINKS)) {
                val settingsClean = stripGroovyComments(settingsFile.readText(UTF_8))
                validateRepositories(settingsClean, props, "settings.gradle")
            }

            // Validate build.gradle repositories & dependencies (fail closed on unmapped third-party entries)
            val preserveMavenLocal = validateRepositories(bgClean, props, "build.gradle")
            val preservedTestDeps = validateDependencies(bgClean, props)

            // Strictly prove group, version, modId, archivesBaseName (NEVER guess defaults)
            val groupVal = proveProjectGroup(bgClean, props)
            val versionVal = proveProjectVersion(bgClean, props)
            val modId = proveModId(project, bgClean, props)
            val archivesName = proveArchivesName(bgClean, props, modId)

            val localWrites = mutableListOf<Pair<Path, String>>()

            // 1. gradle-wrapper.properties -> Gradle 4.9
            val desiredWrapper = renderWrapperProperties()
            val wrapperBefore = if (wrapperProps.isRegularFile(NOFOLLOW_LINKS)) wrapperProps.readText(UTF_8) else ""
            if (wrapperBefore != desiredWrapper) {
                localWrites += wrapperProps to desiredWrapper
                changes += Change(
                    wrapperProps,
                    1,
                    "Pin Gradle wrapper distribution to Gradle 4.9 for ForgeGradle 3.0.197",
                    wrapperBefore,
                    desiredWrapper,
                    Confidence.HIGH,
                    RULE_WRAPPER,
                )
            }

            // 2. gradle.properties (only update existing properties file if present)
            if (propsFile.isRegularFile(NOFOLLOW_LINKS)) {
                val propsBefore = propsFile.readText(UTF_8)
                val propsAfter = rewriteGradleProperties(propsBefore)
                if (propsAfter != propsBefore) {
                    localWrites += propsFile to propsAfter
                    changes += Change(
                        propsFile,
                        1,
                        "Update gradle.properties Minecraft/Forge version pins for Forge 1.12.2",
                        propsBefore,
                        propsAfter,
                        Confidence.HIGH,
                        RULE_PROPERTIES,
                    )
                }
            }

            // 3. settings.gradle (strip Gradle 6+ pluginManagement ForgeGradle blocks incompatible with Gradle 4.9)
            if (settingsFile.isRegularFile(NOFOLLOW_LINKS)) {
                val settingsBefore = settingsFile.readText(UTF_8)
                val settingsAfter = "rootProject.name = '$archivesName'\n"
                if (settingsBefore != settingsAfter) {
                    localWrites += settingsFile to settingsAfter
                    changes += Change(
                        settingsFile,
                        1,
                        "Normalize settings.gradle for Gradle 4.9 / Forge 1.12.2",
                        settingsBefore,
                        settingsAfter,
                        Confidence.HIGH,
                        RULE_SETTINGS,
                    )
                }
            }

            // 4. build.gradle -> FG 3.0.197 + Forge 1.12.2-14.23.5.2860 + Java 8
            val bgAfter = renderBuildGradle(
                groupVal = groupVal,
                versionVal = versionVal,
                archivesName = archivesName,
                modId = modId,
                preserveMavenLocal = preserveMavenLocal,
                testDeps = preservedTestDeps,
            )
            if (bgAfter != bgBefore) {
                localWrites += buildFile to bgAfter
                changes += Change(
                    buildFile,
                    1,
                    "Rewrite build.gradle for Forge 1.12.2-14.23.5.2860 (ForgeGradle 3.0.197, Java 8)",
                    bgBefore,
                    bgAfter,
                    Confidence.HIGH,
                    RULE_BUILD,
                )
            }

            if (apply) {
                if (staging != null) {
                    if (deleteDeadAt) staging.stageDelete(atFile)
                    for ((dst, content) in localWrites) staging.stageWrite(dst, content)
                } else {
                    if (deleteDeadAt) Files.deleteIfExists(atFile)
                    for ((dst, content) in localWrites) {
                        dst.parent?.let { Files.createDirectories(it) }
                        Files.writeString(dst, content, UTF_8)
                    }
                }
            }
        } catch (e: IllegalArgumentException) {
            errors += "build.gradle: ${e.message}"
        }

        if (errors.isNotEmpty()) {
            staging?.markFailed()
            return PassResult(name, emptyList(), errors)
        }
        return PassResult(name, changes, errors)
    }

    private fun validateRepositories(cleanText: String, props: Map<String, String>, fileLabel: String): Boolean {
        var hasMavenLocal = false
        val depRepoScope = removeNamedBlocks(cleanText, "publishing")
        for (block in extractNamedBlocks(depRepoScope, "repositories")) {
            if ("mavenLocal()" in block) hasMavenLocal = true
            // Inspect maven { ... } declarations
            for (mavenBody in extractNamedBlocks(block, "maven")) {
                val urlMatch = Regex("""url\s*(?:=|\s)\s*(?:uri\s*\(\s*)?['"]([^'"]+)['"]""").find(mavenBody)
                    ?: throw IllegalArgumentException(
                        "Unrecognized maven repository block in $fileLabel without static URL"
                    )
                val rawUrl = expandPlaceholders(urlMatch.groupValues[1], props).trim().trimEnd('/')
                if (rawUrl.lowercase(Locale.ROOT) !in allowedRepoUrls) {
                    throw IllegalArgumentException(
                        "Unmapped third-party repository in $fileLabel: '$rawUrl'"
                    )
                }
            }
            if (Regex("""\b(?:flatDir|ivy)\s*\{""").containsMatchIn(block)) {
                throw IllegalArgumentException("Unsupported flatDir/ivy repository in $fileLabel")
            }
        }
        return hasMavenLocal
    }

    private fun validateDependencies(cleanText: String, props: Map<String, String>): List<String> {
        val testDeps = mutableListOf<String>()
        // Strip buildscript { ... } before scanning project dependencies { ... }
        val withoutBuildscript = removeNamedBlocks(cleanText, "buildscript")
        val depRegex = Regex(
            """^\s*(minecraft|implementation|compileOnly|runtimeOnly|api|compile|testImplementation|testCompile|annotationProcessor|fg\.deobf)\s*(?:\(\s*)?(['"])([^'"]+)\2""",
            RegexOption.MULTILINE,
        )
        val fgDeobfRegex = Regex(
            """^\s*(implementation|compileOnly|runtimeOnly|api|compile)\s+fg\.deobf\s*\(\s*(['"])([^'"]+)\2\s*\)""",
            RegexOption.MULTILINE,
        )
        for (block in extractNamedBlocks(withoutBuildscript, "dependencies")) {
            for (m in fgDeobfRegex.findAll(block)) {
                val coord = expandPlaceholders(m.groupValues[3], props)
                throw IllegalArgumentException(
                    "Unmapped third-party dependency in build.gradle: ${m.value.trim()} ($coord)"
                )
            }
            for (rawLine in block.lines()) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("//")) continue
                val m = depRegex.find(line)
                if (m != null) {
                    val cfg = m.groupValues[1]
                    val coord = expandPlaceholders(m.groupValues[3], props)
                    if (cfg == "minecraft") {
                        require(coord.startsWith("net.minecraftforge:forge:1.16.")) {
                            "Unexpected minecraft dependency coordinate in build.gradle: '$coord'"
                        }
                        continue
                    }
                    if (cfg in setOf("testImplementation", "testCompile") &&
                        (coord.startsWith("junit:junit:") || coord.startsWith("org.junit."))
                    ) {
                        testDeps += "    testCompile '$coord'"
                        continue
                    }
                    throw IllegalArgumentException(
                        "Unmapped third-party dependency in build.gradle (no verified Forge 1.12.2 mapping): $line"
                    )
                }
                if (Regex("""\b(?:files|fileTree|project)\s*\(""").containsMatchIn(line)) {
                    throw IllegalArgumentException(
                        "Unsupported local/project dependency in build.gradle: $line"
                    )
                }
            }
        }
        return testDeps
    }

    private fun renderWrapperProperties(): String =
        "distributionBase=GRADLE_USER_HOME\n" +
            "distributionPath=wrapper/dists\n" +
            "distributionUrl=$TARGET_GRADLE_URL\n" +
            "distributionSha256Sum=$TARGET_GRADLE_SHA256\n" +
            "zipStoreBase=GRADLE_USER_HOME\n" +
            "zipStorePath=wrapper/dists\n"

    private fun rewriteGradleProperties(before: String): String {
        val nl = if ("\r\n" in before) "\r\n" else "\n"
        val out = mutableListOf<String>()
        for (line in before.split(Regex("\r?\n"))) {
            val trimmed = line.trim()
            when {
                Regex("""^minecraft_version\s*=""").containsMatchIn(trimmed) -> out += "minecraft_version=$TARGET_MC_VERSION"
                Regex("""^forge_version\s*=""").containsMatchIn(trimmed) -> out += "forge_version=$TARGET_FORGE_VERSION"
                Regex("""^org\.gradle\.configuration-cache\s*=""").containsMatchIn(trimmed) -> Unit
                Regex("""^org\.gradle\.java\.home\s*=""").containsMatchIn(trimmed) -> Unit
                else -> out += line
            }
        }
        return out.joinToString(nl)
    }

    private fun renderBuildGradle(
        groupVal: String,
        versionVal: String,
        archivesName: String,
        modId: String,
        preserveMavenLocal: Boolean,
        testDeps: List<String>,
    ): String {
        val mavenLocalLine = if (preserveMavenLocal) "\n    mavenLocal()" else ""
        val extraTestLines = if (testDeps.isNotEmpty()) "\n" + testDeps.joinToString("\n") else ""
        return """buildscript {
    repositories {
        maven { url = 'https://maven.minecraftforge.net/' }
        mavenCentral()
    }
    dependencies {
        classpath 'net.minecraftforge.gradle:ForgeGradle:$TARGET_FG_VERSION'
    }
}

apply plugin: 'net.minecraftforge.gradle'

version = '$versionVal'
group = '$groupVal'
archivesBaseName = '$archivesName'

sourceCompatibility = targetCompatibility = compileJava.sourceCompatibility = compileJava.targetCompatibility = '1.8'

tasks.withType(JavaCompile) {
    options.encoding = 'UTF-8'
}

repositories {
    mavenCentral()$mavenLocalLine
}

minecraft {
    mappings channel: '$TARGET_MAPPINGS_CHANNEL', version: '$TARGET_MAPPINGS_VERSION'
    runs {
        client {
            workingDirectory project.file('run')
            mods {
                $modId {
                    source sourceSets.main
                }
            }
        }
        server {
            workingDirectory project.file('run')
            mods {
                $modId {
                    source sourceSets.main
                }
            }
        }
    }
}

dependencies {
    minecraft 'net.minecraftforge:forge:$TARGET_MC_VERSION-$TARGET_FORGE_VERSION'$extraTestLines
}

jar {
    manifest {
        attributes([
            'Specification-Title': '$modId',
            'Specification-Version': '1',
            'Implementation-Title': project.name,
            'Implementation-Version': project.version
        ])
    }
}

jar.finalizedBy('reobfJar')
"""
    }
}

internal fun readForge1165GradleProperties(project: Path): Map<String, String> {
    val file = project.resolve("gradle.properties")
    if (!file.isRegularFile(NOFOLLOW_LINKS)) return emptyMap()
    val map = linkedMapOf<String, String>()
    val re = Regex("""^[ \t]*([A-Za-z_][A-Za-z_0-9.-]*)[ \t]*=[ \t]*(.*?)[ \t]*$""")
    file.readText(UTF_8).lineSequence().forEach { line ->
        if (line.trimStart().startsWith('#')) return@forEach
        re.matchEntire(line)?.let { map[it.groupValues[1]] = it.groupValues[2] }
    }
    return map
}

internal fun stripGroovyComments(src: String): String {
    val out = StringBuilder(src.length)
    var i = 0
    var inSingle = false
    var inDouble = false
    while (i < src.length) {
        val c = src[i]
        val next = src.getOrNull(i + 1)
        if (!inSingle && !inDouble && c == '/' && next == '/') {
            while (i < src.length && src[i] != '\n') i++
            continue
        }
        if (!inSingle && !inDouble && c == '/' && next == '*') {
            i += 2
            while (i + 1 < src.length && !(src[i] == '*' && src[i + 1] == '/')) i++
            i = (i + 2).coerceAtMost(src.length)
            continue
        }
        if (c == '\'' && !inDouble && src.getOrNull(i - 1) != '\\') inSingle = !inSingle
        if (c == '"' && !inSingle && src.getOrNull(i - 1) != '\\') inDouble = !inDouble
        out.append(c)
        i++
    }
    return out.toString()
}

internal fun expandPlaceholders(raw: String, props: Map<String, String>): String {
    val re = Regex("""\$\{(?:(?:project|rootProject)\.)?([A-Za-z0-9_.-]+)\}""")
    var current = raw
    repeat(4) {
        val next = re.replace(current) { m -> props[m.groupValues[1]] ?: m.value }
        if (next == current) return current
        current = next
    }
    return current
}

internal fun hasUnresolvedPlaceholder(s: String): Boolean = "\${" in s

internal fun proveProjectGroup(bgClean: String, props: Map<String, String>): String {
    val assign = Regex("""(?m)^\s*group\s*=\s*(.+?)\s*$""").find(bgClean)
    if (assign != null) {
        val resolved = resolveGroovyScalar(assign.groupValues[1], props)
        if (resolved != null && resolved.isNotBlank() && !hasUnresolvedPlaceholder(resolved)) return resolved
    }
    val fromProp = props["mod_group_id"] ?: props["group"] ?: props["maven_group"]
    if (fromProp != null) {
        val expanded = expandPlaceholders(fromProp, props).trim()
        if (expanded.isNotBlank() && !hasUnresolvedPlaceholder(expanded)) return expanded
    }
    throw IllegalArgumentException("Cannot prove project group from build.gradle or gradle.properties (refusing guessed default)")
}

internal fun proveProjectVersion(bgClean: String, props: Map<String, String>): String {
    val assign = Regex("""(?m)^\s*version\s*=\s*(.+?)\s*$""").find(bgClean)
    if (assign != null) {
        val resolved = resolveGroovyScalar(assign.groupValues[1], props)
        if (resolved != null && resolved.isNotBlank() && !hasUnresolvedPlaceholder(resolved)) return resolved
    }
    val fromProp = props["mod_version"] ?: props["version"]
    if (fromProp != null) {
        val expanded = expandPlaceholders(fromProp, props).trim()
        if (expanded.isNotBlank() && !hasUnresolvedPlaceholder(expanded)) return expanded
    }
    throw IllegalArgumentException("Cannot prove project version from build.gradle or gradle.properties (refusing guessed default)")
}

internal fun proveModId(project: Path, bgClean: String, props: Map<String, String>): String {
    val fromProp = props["mod_id"] ?: props["modid"]
    if (fromProp != null) {
        val expanded = expandPlaceholders(fromProp, props).trim()
        if (expanded.isNotBlank() && !hasUnresolvedPlaceholder(expanded)) return expanded
    }
    val toml = project.resolve("src/main/resources/META-INF/mods.toml")
    if (toml.isRegularFile(NOFOLLOW_LINKS)) {
        val m = Regex("""(?m)^\s*modId\s*=\s*['"]([a-z0-9_-]+)['"]""").find(toml.readText(UTF_8))
        if (m != null) return m.groupValues[1]
    }
    val archivesMatch = Regex("""(?m)^\s*archivesBaseName\s*=\s*['"]([A-Za-z0-9_-]+)['"]""").find(bgClean)
    if (archivesMatch != null) return archivesMatch.groupValues[1].lowercase(Locale.ROOT)
    throw IllegalArgumentException("Cannot prove mod_id from gradle.properties, META-INF/mods.toml, or build.gradle")
}

internal fun proveArchivesName(bgClean: String, props: Map<String, String>, modId: String): String {
    val assign = Regex("""(?m)^\s*archivesBaseName\s*=\s*(.+?)\s*$""").find(bgClean)
    if (assign != null) {
        val resolved = resolveGroovyScalar(assign.groupValues[1], props)
        if (resolved != null && resolved.isNotBlank() && !hasUnresolvedPlaceholder(resolved)) return resolved
    }
    return modId
}

internal fun resolveGroovyScalar(expr: String, props: Map<String, String>): String? {
    val t = expr.trim().removeSuffix(";")
    val quoted = Regex("""^(['"])(.*)\1$""").matchEntire(t)
    if (quoted != null) return expandPlaceholders(quoted.groupValues[2], props)
    val propRef = Regex("""^(?:(?:project|rootProject)\.)?([A-Za-z_][A-Za-z0-9_]*)$""").matchEntire(t)
    if (propRef != null) return props[propRef.groupValues[1]]?.let { expandPlaceholders(it, props) }
    val findProp = Regex("""^(?:project|rootProject)\.property\(\s*['"]([A-Za-z0-9_.-]+)['"]\s*\)$""").matchEntire(t)
    if (findProp != null) return props[findProp.groupValues[1]]?.let { expandPlaceholders(it, props) }
    return null
}

internal fun extractNamedBlocks(src: String, name: String): List<String> {
    val results = mutableListOf<String>()
    val re = Regex("""(?<![A-Za-z0-9_.])${Regex.escape(name)}\s*\{""")
    var pos = 0
    while (pos < src.length) {
        val m = re.find(src, pos) ?: break
        val openBrace = m.range.last
        var depth = 1
        var i = openBrace + 1
        while (i < src.length && depth > 0) {
            when (src[i]) {
                '{' -> depth++
                '}' -> depth--
            }
            i++
        }
        if (depth == 0) {
            results += src.substring(openBrace + 1, i - 1)
            pos = i
        } else {
            break
        }
    }
    return results
}

internal fun removeNamedBlocks(src: String, name: String): String {
    val out = StringBuilder()
    val re = Regex("""(?<![A-Za-z0-9_.])${Regex.escape(name)}\s*\{""")
    var pos = 0
    while (pos < src.length) {
        val m = re.find(src, pos)
        if (m == null) {
            out.append(src.substring(pos))
            break
        }
        out.append(src.substring(pos, m.range.first))
        var depth = 1
        var i = m.range.last + 1
        while (i < src.length && depth > 0) {
            when (src[i]) {
                '{' -> depth++
                '}' -> depth--
            }
            i++
        }
        pos = i
    }
    return out.toString()
}
