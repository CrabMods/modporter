package com.modporter.rules.neoforge1211toforge1201

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.routes.MigrationContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Converts NeoForge 1.21.1 ModDevGradle/NeoGradle Groovy build scripts to ForgeGradle `[6.0,6.2)`
 * targeting Forge `1.20.1-47.4.0`, official Mojang mappings, Java 17, and Gradle 8.8.
 *
 * Fail-closed contracts:
 * - Refuses Kotlin DSL (`build.gradle.kts` / `settings.gradle.kts`) without mutating any file.
 * - Refuses when project `group`, `version`, or `mod_id` cannot be proven (zero guessed defaults).
 * - Refuses any unmapped third-party dependency or repository outside `reverse-deps.json` and
 *   standard loader repositories (zero silent drops).
 */
internal class Neo1211ToForge1201BuildPass(
    private val context: MigrationContext
) : Pass {
    override val name = "Backport NeoForge 1.21.1 build bootstrap to Forge 1.20.1"
    override val order = 1
    override val migratesBuildRoot = true

    private val gradle88Sha = "a4b4158601f8636cdeeab09bd76afb640030bb5b144aafe261a5e8af027dc612"

    private data class ReverseDepEntry(val config: String, val coord: String, val deobf: Boolean)
    private data class ReverseDepMapping(val sourcePrefix: String, val mavenUrl: String, val forgeDeps: List<ReverseDepEntry>)
    private data class ResolvedDeps(
        val repos: List<String>,
        val normalizedRepoUrls: Set<String>,
        val deps: List<String>
    )

    private val reverseDepsResource = "/rules/neoforge1211toforge1201/reverse-deps.json"
    private val reverseDeps: List<ReverseDepMapping> by lazy { loadReverseDeps() }

    private fun loadReverseDeps(): List<ReverseDepMapping> {
        val stream = javaClass.getResourceAsStream(reverseDepsResource) ?: return emptyList()
        val root = Json.parseToJsonElement(stream.use { it.readBytes().toString(Charsets.UTF_8) }).jsonObject
        return root.getValue("dependencies").jsonArray.map { el ->
            val o = el.jsonObject
            ReverseDepMapping(
                sourcePrefix = o.getValue("sourcePrefix").jsonPrimitive.content,
                mavenUrl = o.getValue("mavenUrl").jsonPrimitive.content,
                forgeDeps = o.getValue("forgeDeps").jsonArray.map { d ->
                    val do_ = d.jsonObject
                    ReverseDepEntry(
                        config = do_.getValue("config").jsonPrimitive.content,
                        coord = do_.getValue("coord").jsonPrimitive.content,
                        deobf = do_["deobf"]?.jsonPrimitive?.boolean ?: false
                    )
                }
            )
        }
    }

    override fun analyze(projectDir: Path): PassResult = process(projectDir, apply = false)
    override fun apply(projectDir: Path): PassResult = process(projectDir, apply = true)

    private fun process(project: Path, apply: Boolean): PassResult {
        val buildGradleKts = project.resolve("build.gradle.kts")
        val settingsGradleKts = project.resolve("settings.gradle.kts")
        if (Files.exists(buildGradleKts, NOFOLLOW_LINKS) || Files.exists(settingsGradleKts, NOFOLLOW_LINKS)) {
            return PassResult(
                name,
                emptyList(),
                errors = listOf(
                    "Kotlin DSL Gradle scripts (build.gradle.kts / settings.gradle.kts) are unsupported by NeoForge 1.21.1 -> Forge 1.20.1 build backport; refusing partial rewrite"
                )
            )
        }

        val propsFile = project.resolve("gradle.properties")
        val buildGradle = project.resolve("build.gradle")
        val settingsGradle = project.resolve("settings.gradle")
        if (!buildGradle.isRegularFile(NOFOLLOW_LINKS) && !propsFile.isRegularFile(NOFOLLOW_LINKS)) {
            return PassResult(name, emptyList())
        }

        val edits = linkedMapOf<Path, Pair<String, String>>()
        val errors = mutableListOf<String>()

        fun queueEdit(file: Path, after: String) {
            val before = file.readText()
            if (before != after) edits[file] = before to after
        }

        try {
            val props = readGradleProperties(project)
            val targetProps = LinkedHashMap(props).apply {
                if (containsKey("minecraft_version")) put("minecraft_version", "1.20.1")
                if (containsKey("minecraftVersion")) put("minecraftVersion", "1.20.1")
                if (containsKey("mc_version")) put("mc_version", "1.20.1")
                put("forge_version", "47.4.0")
            }

            if (propsFile.isRegularFile(NOFOLLOW_LINKS)) {
                val before = propsFile.readText()
                val nl = if ("\r\n" in before) "\r\n" else "\n"
                var next = before
                val mcRegex = Regex("""(?m)^([ \t]*(?:minecraft_version|minecraftVersion|mc_version)[ \t]*=[ \t]*)([^\r\n]*)(?=\r?$)""")
                val mcMatches = mcRegex.findAll(next).toList()
                require(mcMatches.size == 1 && mcMatches.single().groupValues[2].trim() == "1.21.1") {
                    "Expected one unambiguous minecraft_version=1.21.1 pin in gradle.properties"
                }
                next = mcRegex.replace(next) { "${it.groupValues[1]}1.20.1" }

                val neoRegex = Regex("""(?m)^([ \t]*(?:neo_forge_version|neoforge_version|neo_version|neoForgeVersion)[ \t]*=[ \t]*)([^\r\n]*)(?=\r?$)""")
                if (neoRegex.containsMatchIn(next)) {
                    next = neoRegex.replace(next) { "forge_version=47.4.0" }
                } else if (!Regex("""(?m)^[ \t]*forge_version[ \t]*=""").containsMatchIn(next)) {
                    next = next.trimEnd('\r', '\n') + nl + "forge_version=47.4.0" + nl
                }
                val mcRange = Regex("""(?m)^([ \t]*minecraft_version_range[ \t]*=[ \t]*)\[1\.21\.1[^\r\n]*$""")
                if (mcRange.containsMatchIn(next)) {
                    next = mcRange.replace(next) { "${it.groupValues[1]}[1.20.1,1.21)" }
                }
                val neoRange = Regex("""(?m)^([ \t]*neo_version_range[ \t]*=[ \t]*)[^\r\n]*$""")
                if (neoRange.containsMatchIn(next)) {
                    next = neoRange.replace(next) { "forge_version_range=[47,)" }
                }
                // ForgeGradle 6 is incompatible with Gradle configuration cache.
                val cfgCache = Regex("""(?m)^([ \t]*org\.gradle\.configuration-cache[ \t]*=[ \t]*)true([ \t]*)(?=\r?$)""")
                if (cfgCache.containsMatchIn(next)) {
                    next = cfgCache.replace(next) { "${it.groupValues[1]}false${it.groupValues[2]}" }
                }
                queueEdit(propsFile, next)
            }

            val mixinConfigs = discoverMixinConfigs(project)
            if (buildGradle.isRegularFile(NOFOLLOW_LINKS)) {
                val bgBefore = buildGradle.readText()
                val bgClean = stripGroovyComments(bgBefore)
                val moddevOrNeo = Regex("""id[ \t]*\(?['"]net\.neoforged\.(?:moddev|gradle\.userdev)['"]\)?""")
                require(moddevOrNeo.containsMatchIn(bgClean)) {
                    "Expected ModDevGradle or NeoGradle plugin declaration in build.gradle"
                }

                // Refuse buildscript blocks with unverified repositories/dependencies rather than silently erasing them.
                val buildscriptBlocks = extractTopLevelBlocks(bgClean, "buildscript")
                require(buildscriptBlocks.isEmpty()) {
                    "Custom buildscript { ... } block in build.gradle is unsupported; refusing silent rewrite"
                }

                val simpleDefs = extractSimpleStringDefs(bgClean)
                val resolveProps = LinkedHashMap<String, String>(simpleDefs).apply { putAll(props) }
                val resolveTargetProps = LinkedHashMap<String, String>(simpleDefs).apply { putAll(targetProps) }

                val groupVal = proveProjectGroup(bgClean, resolveProps)
                val (modVersion, versionUsesModVersionProp) = proveProjectVersion(bgClean, resolveProps, resolveTargetProps)
                val modId = proveModId(project, bgClean, resolveProps)
                val archivesName = proveArchivesName(bgClean, resolveProps, modId)

                val resolvedDeps = parseAndMapDependencies(bgClean, resolveProps, mixinConfigs)
                val preserveBuildMavenLocal = validateRepositories(bgClean, resolvedDeps.normalizedRepoUrls, resolveProps)

                val hasProcessResourcesExpand = Regex(
                    """filesMatching\s*\([^)]*['"]META-INF/neoforge\.mods\.toml['"][^)]*\)"""
                ).containsMatchIn(bgClean)
                val hasGenerateModMetadata = "generateModMetadata" in bgClean && "src/main/templates" in bgClean
                val extraBlocks = extractPreservedCustomBlocks(bgBefore)
                val preservedSection = if (extraBlocks.isNotEmpty()) "\n\n" + extraBlocks.joinToString("\n\n") + "\n" else ""
                val resourceExpandBlock = if (hasProcessResourcesExpand || hasGenerateModMetadata) {
                    """
tasks.named('processResources', ProcessResources) {
    var replaceProperties = [
        minecraft_version      : project.minecraft_version,
        minecraft_version_range: project.findProperty('minecraft_version_range') ?: '[1.20.1,1.21)',
        forge_version          : project.forge_version,
        forge_version_range    : project.findProperty('forge_version_range') ?: '[47,)',
        loader_version_range   : '[47,)',
        mod_id                 : '$modId',
        mod_name               : project.findProperty('mod_name') ?: '$modId',
        mod_license            : project.findProperty('mod_license') ?: 'All Rights Reserved',
        mod_version            : project.version,
        mod_authors            : project.findProperty('mod_authors') ?: '',
        mod_description        : project.findProperty('mod_description') ?: '',
    ]
    inputs.properties replaceProperties
    ${if (hasGenerateModMetadata) "from('src/main/templates')" else ""}
    filesMatching(['META-INF/mods.toml', 'pack.mcmeta']) {
        expand replaceProperties
    }
}
"""
                } else ""

                val mixinPluginLine = if (mixinConfigs.isNotEmpty()) "\n    id 'org.spongepowered.mixin' version '0.7.+'" else ""
                val mixinArgLines = mixinConfigs.joinToString("\n") { "            arg '-mixin.config=$it'" }
                val mixinBlock = if (mixinConfigs.isNotEmpty()) {
                    """

mixin {
    add sourceSets.main, '${modId}.refmap.json'
${mixinConfigs.joinToString("\n") { "    config '$it'" }}
}
"""
                } else ""
                val mixinDepLine = if (mixinConfigs.isNotEmpty()) {
                    "\n    annotationProcessor 'org.spongepowered:mixin:0.8.5:processor'"
                } else ""
                val mixinManifestBlock = if (mixinConfigs.isNotEmpty()) {
                    """
    manifest {
        attributes(['MixinConfigs': '${mixinConfigs.joinToString(",")}'])
    }
"""
                } else ""
                val clientMixinArgs = if (mixinConfigs.isNotEmpty()) "\n$mixinArgLines" else ""
                val atLine = if (project.resolve("src/main/resources/META-INF/accesstransformer.cfg").isRegularFile(NOFOLLOW_LINKS)) {
                    "\n    accessTransformer = file('src/main/resources/META-INF/accesstransformer.cfg')"
                } else ""
                val mavenLocalLine = if (preserveBuildMavenLocal) "\n    mavenLocal()" else ""
                val extraRepoLines = if (resolvedDeps.repos.isEmpty()) "" else "\n" + resolvedDeps.repos.joinToString("\n") {
                    """    maven {
        url = '$it'
    }"""
                }
                val extraDepLines = if (resolvedDeps.deps.isEmpty()) "" else "\n" + resolvedDeps.deps.joinToString("\n") { "    $it" }
                val versionLine = if (versionUsesModVersionProp) {
                    "version = project.mod_version"
                } else {
                    "version = '$modVersion'"
                }
                val forgeBuildGradle = """
plugins {
    id 'java-library'
    id 'net.minecraftforge.gradle' version '[6.0,6.2)'$mixinPluginLine
}

$versionLine
group = '$groupVal'

base {
    archivesName = '$archivesName'
}

java.toolchain.languageVersion = JavaLanguageVersion.of(17)

minecraft {
    mappings channel: 'official', version: '1.20.1'
    copyIdeResources = true$atLine

    runs {
        configureEach {
            workingDirectory project.file('run')
            property 'forge.logging.markers', 'REGISTRIES'
            property 'forge.logging.console.level', 'info'
            mods {
                "$modId" {
                    source sourceSets.main
                }
            }
        }
        client {
            workingDirectory project.file('run-client')$clientMixinArgs
        }
        server {
            args '--nogui'$clientMixinArgs
        }
    }
}
$mixinBlock
sourceSets.main.resources { srcDir 'src/generated/resources' }

repositories {$mavenLocalLine
    mavenCentral()
    maven {
        name = 'MinecraftForge'
        url = 'https://maven.minecraftforge.net/'
    }$extraRepoLines
}

dependencies {
    minecraft "net.minecraftforge:forge:1.20.1-${'$'}{project.forge_version}"$mixinDepLine$extraDepLines
}

tasks.withType(JavaCompile).configureEach {
    options.encoding = 'UTF-8'
}
$resourceExpandBlock
jar {$mixinManifestBlock
    finalizedBy('reobfJar')
}$preservedSection""".trimStart()
                queueEdit(buildGradle, forgeBuildGradle)
            }

            if (settingsGradle.isRegularFile(NOFOLLOW_LINKS)) {
                val sgBefore = settingsGradle.readText()
                val sgClean = stripGroovyComments(sgBefore)
                val preserveSettingsMavenLocal = validateSettingsPluginRepositories(sgClean, props)
                val needsForge = "maven.minecraftforge.net" !in sgClean
                val needsSponge = mixinConfigs.isNotEmpty() && "repo.spongepowered.org" !in sgClean
                if (needsForge || needsSponge) {
                    val rootName = Regex("""(?m)^[ \t]*rootProject\.name[ \t]*=[ \t]*['"]([^'"]+)['"]""")
                        .find(sgClean)?.groupValues?.get(1)
                        ?: project.fileName.toString()
                    val settingsLocalLine = if (preserveSettingsMavenLocal) "\n        mavenLocal()" else ""
                    val spongeRepo = if (mixinConfigs.isNotEmpty()) {
                        """
        maven {
            name = 'SpongePowered'
            url = 'https://repo.spongepowered.org/repository/maven-public/'
        }"""
                    } else ""
                    val sgNext = """
pluginManagement {
    repositories {$settingsLocalLine
        gradlePluginPortal()
        maven {
            name = 'MinecraftForge'
            url = 'https://maven.minecraftforge.net/'
        }$spongeRepo
    }
}

rootProject.name = '$rootName'
""".trimStart()
                    queueEdit(settingsGradle, sgNext)
                }
            }

            val wrapperProps = project.resolve("gradle/wrapper/gradle-wrapper.properties")
            if (wrapperProps.isRegularFile(NOFOLLOW_LINKS)) {
                val before = wrapperProps.readText()
                val nl = if ("\r\n" in before) "\r\n" else "\n"
                val urlRe = Regex("""(?m)^(distributionUrl[ \t]*=[ \t]*https\\?:/{2}services\.gradle\.org/distributions/gradle-)[^\r\n]+(-bin\.zip[ \t]*)(?=\r?$)""")
                if (urlRe.containsMatchIn(before)) {
                    var next = urlRe.replace(before) { "${it.groupValues[1]}8.8${it.groupValues[2]}" }
                    val sumRe = Regex("""(?m)^([ \t]*distributionSha256Sum[ \t]*=[ \t]*)([0-9a-f]{64})([ \t]*)(?=\r?$)""")
                    next = if (sumRe.containsMatchIn(next)) {
                        sumRe.replace(next) { "${it.groupValues[1]}$gradle88Sha${it.groupValues[3]}" }
                    } else {
                        next.trimEnd('\r', '\n') + nl + "distributionSha256Sum=$gradle88Sha" + nl
                    }
                    queueEdit(wrapperProps, next)
                }
            }
        } catch (err: IllegalArgumentException) {
            errors += err.message ?: "Failed to convert NeoForge 1.21.1 build bootstrap to Forge 1.20.1"
        }

        if (apply && errors.isEmpty()) {
            edits.forEach { (file, pair) -> file.writeText(pair.second) }
        }
        return PassResult(
            name,
            if (errors.isEmpty()) {
                edits.map { (file, pair) ->
                    Change(file, 1, name, pair.first, pair.second, Confidence.HIGH, "backport-forge1201-build-pins")
                }
            } else {
                emptyList()
            },
            errors = errors
        )
    }

    private fun proveProjectGroup(bgClean: String, props: Map<String, String>): String {
        val rhs = findTopLevelAssignment(bgClean, "group")
        if (rhs != null) {
            return resolveBuildValue(rhs, props, "group")
        }
        val fromProps = listOf("mod_group_id", "maven_group", "group")
            .firstNotNullOfOrNull { key -> props[key]?.trim()?.takeIf { it.isNotEmpty() } }
            ?: throw IllegalArgumentException(
                "Cannot prove project group from build.gradle or gradle.properties (mod_group_id/maven_group/group); refusing guessed default"
            )
        val expanded = expandBuildPlaceholders(fromProps, props)
        require(!hasUnresolvedPlaceholder(expanded)) {
            "Unresolved placeholder in gradle.properties project group: $fromProps"
        }
        return expanded
    }

    private fun proveProjectVersion(
        bgClean: String,
        sourceProps: Map<String, String>,
        targetProps: Map<String, String>
    ): Pair<String, Boolean> {
        val rhs = findTopLevelAssignment(bgClean, "version")
        if (rhs != null) {
            val trimmed = rhs.trim()
            if (trimmed == "mod_version" || trimmed == "project.mod_version" || trimmed == "rootProject.mod_version") {
                val propVal = sourceProps["mod_version"]?.trim()?.takeIf { it.isNotEmpty() }
                    ?: throw IllegalArgumentException("build.gradle version references '$trimmed', which is absent from gradle.properties")
                val expanded = expandBuildPlaceholders(propVal, targetProps)
                require(!hasUnresolvedPlaceholder(expanded)) {
                    "Unresolved placeholder in gradle.properties mod_version: $propVal"
                }
                return expanded to true
            }
            val resolved = resolveBuildValue(trimmed, targetProps, "version")
            return resolved to false
        }
        val modVer = sourceProps["mod_version"]?.trim()?.takeIf { it.isNotEmpty() }
        if (modVer != null) {
            val expanded = expandBuildPlaceholders(modVer, targetProps)
            require(!hasUnresolvedPlaceholder(expanded)) {
                "Unresolved placeholder in gradle.properties mod_version: $modVer"
            }
            return expanded to true
        }
        val ver = sourceProps["version"]?.trim()?.takeIf { it.isNotEmpty() }
        if (ver != null) {
            val expanded = expandBuildPlaceholders(ver, targetProps)
            require(!hasUnresolvedPlaceholder(expanded)) {
                "Unresolved placeholder in gradle.properties version: $ver"
            }
            return expanded to false
        }
        throw IllegalArgumentException(
            "Cannot prove project version from build.gradle or gradle.properties (mod_version/version); refusing guessed default"
        )
    }

    private fun proveModId(project: Path, bgClean: String, props: Map<String, String>): String {
        Regex("""(?m)^[ \t]*mods[ \t]*\{[ \t]*\r?\n[ \t]*([a-z][a-z0-9_]*)[ \t]*\{""").find(bgClean)?.let {
            return it.groupValues[1]
        }
        val fromProps = listOf("mod_id", "modid")
            .firstNotNullOfOrNull { key -> props[key]?.trim()?.takeIf { it.isNotEmpty() } }
        if (fromProps != null) {
            val expanded = expandBuildPlaceholders(fromProps, props)
            require(!hasUnresolvedPlaceholder(expanded)) {
                "Unresolved placeholder in gradle.properties mod_id: $fromProps"
            }
            return expanded
        }
        for (rel in listOf("src/main/resources/META-INF/neoforge.mods.toml", "src/main/templates/META-INF/neoforge.mods.toml")) {
            val f = project.resolve(rel)
            if (!f.isRegularFile(NOFOLLOW_LINKS)) continue
            var inMods = false
            for (line in f.readText().lineSequence()) {
                val t = line.trim()
                when {
                    t == "[[mods]]" -> inMods = true
                    t.startsWith("[") -> inMods = false
                    inMods -> {
                        Regex("""^modId[ \t]*=[ \t]*["']([^"']+)["']""").find(t)?.let {
                            val expanded = expandBuildPlaceholders(it.groupValues[1], props)
                            if (expanded.isNotBlank() && !hasUnresolvedPlaceholder(expanded)) return expanded
                        }
                    }
                }
            }
        }
        throw IllegalArgumentException("Cannot prove mod_id from build.gradle, gradle.properties, or neoforge.mods.toml")
    }

    private fun proveArchivesName(bgClean: String, props: Map<String, String>, modId: String): String {
        val baseBlocks = extractTopLevelBlocks(bgClean, "base")
        for (body in baseBlocks) {
            val m = Regex("""(?m)^[ \t]*archivesName[ \t]*=[ \t]*([^\r\n;]+)""").find(body)
            if (m != null) {
                return resolveBuildValue(m.groupValues[1].trim(), props, "archivesName")
            }
        }
        val topBase = findTopLevelAssignment(bgClean, "archivesBaseName")
            ?: findTopLevelAssignment(bgClean, "archivesName")
        if (topBase != null) {
            return resolveBuildValue(topBase, props, "archivesBaseName")
        }
        val fromProp = props["archives_base_name"]?.trim()?.takeIf { it.isNotEmpty() }
        if (fromProp != null) {
            val expanded = expandBuildPlaceholders(fromProp, props)
            require(!hasUnresolvedPlaceholder(expanded)) {
                "Unresolved placeholder in gradle.properties archives_base_name: $fromProp"
            }
            return expanded
        }
        return modId
    }

    private fun resolveBuildValue(rawRhs: String, props: Map<String, String>, fieldName: String): String {
        val rhs = rawRhs.trim().removeSuffix(";").trim()
        val quoted = Regex("""^(['"])(.*)\1$""").matchEntire(rhs)
        if (quoted != null) {
            val inner = quoted.groupValues[2]
            val expanded = expandBuildPlaceholders(inner, props)
            require(expanded.isNotBlank() && !hasUnresolvedPlaceholder(expanded)) {
                "Unresolved placeholder in build.gradle $fieldName: $rhs"
            }
            return expanded
        }
        val propCall = Regex("""^(?:(?:project|rootProject)\.)?(?:findProperty|property)[ \t]*\([ \t]*['"]([A-Za-z_][A-Za-z0-9_.-]*)['"][ \t]*\)$""")
            .matchEntire(rhs)
        if (propCall != null) {
            val key = propCall.groupValues[1]
            val value = props[key]?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw IllegalArgumentException("build.gradle $fieldName references missing gradle.properties key '$key'")
            val expanded = expandBuildPlaceholders(value, props)
            require(!hasUnresolvedPlaceholder(expanded)) {
                "Unresolved placeholder in gradle.properties key '$key' for $fieldName: $value"
            }
            return expanded
        }
        val propIdent = Regex("""^(?:(?:project|rootProject)\.)?([A-Za-z_][A-Za-z0-9_]*)$""").matchEntire(rhs)
        if (propIdent != null) {
            val key = propIdent.groupValues[1]
            val value = props[key]?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw IllegalArgumentException("build.gradle $fieldName references missing property '$key'")
            val expanded = expandBuildPlaceholders(value, props)
            require(!hasUnresolvedPlaceholder(expanded)) {
                "Unresolved placeholder in property '$key' for $fieldName: $value"
            }
            return expanded
        }
        throw IllegalArgumentException("Cannot prove dynamic build.gradle $fieldName expression: $rhs")
    }

    private fun parseAndMapDependencies(
        bgClean: String,
        resolveProps: Map<String, String>,
        mixinConfigs: List<String>
    ): ResolvedDeps {
        val depBlocks = extractTopLevelBlocks(bgClean, "dependencies")
        if (depBlocks.isEmpty()) return ResolvedDeps(emptyList(), emptySet(), emptyList())

        val repos = linkedSetOf<String>()
        val normalizedRepoUrls = linkedSetOf<String>()
        val deps = linkedSetOf<String>()
        val simpleCoordRe = Regex("""^([A-Za-z_][A-Za-z0-9_]*)[ \t]*(?:\([ \t]*|[ \t]+)(['"])([^'"]+)\2[ \t]*\)?$""")

        for (block in depBlocks) {
            for (rawStmt in splitBlockStatements(block)) {
                val stmt = rawStmt.trim()
                if (stmt.isEmpty()) continue
                val m = simpleCoordRe.matchEntire(stmt)
                    ?: throw IllegalArgumentException(
                        "Unmapped or complex dependency declaration in build.gradle (not in reverse-deps.json): $stmt"
                    )
                val config = m.groupValues[1]
                val rawCoord = m.groupValues[3]
                val coord = expandBuildPlaceholders(rawCoord, resolveProps)
                require(!hasUnresolvedPlaceholder(coord)) {
                    "Dependency declaration in build.gradle contains unresolved placeholder: $stmt"
                }
                if (coord.startsWith("net.neoforged:neoforge:") && config in setOf("implementation", "minecraft", "compileOnly")) {
                    continue
                }
                if (coord.startsWith("org.spongepowered:mixin:") && config == "annotationProcessor" && mixinConfigs.isNotEmpty()) {
                    continue
                }
                val mapping = reverseDeps.firstOrNull { coord.startsWith(it.sourcePrefix) }
                    ?: throw IllegalArgumentException(
                        "Unmapped third-party dependency in build.gradle (no verified Forge 1.20.1 mapping in reverse-deps.json): $stmt"
                    )
                repos += mapping.mavenUrl
                normalizedRepoUrls += normalizedRepoAliases(mapping.mavenUrl)
                for (fd in mapping.forgeDeps) {
                    val expr = if (fd.deobf) "fg.deobf(\"${fd.coord}\")" else "\"${fd.coord}\""
                    deps += "${fd.config} $expr"
                }
            }
        }
        return ResolvedDeps(repos.toList(), normalizedRepoUrls, deps.toList())
    }

    private fun validateRepositories(
        bgClean: String,
        allowedDepRepoUrls: Set<String>,
        resolveProps: Map<String, String>
    ): Boolean {
        val repoBlocks = extractTopLevelBlocks(bgClean, "repositories")
        var preserveMavenLocal = false
        for (block in repoBlocks) {
            for (rawStmt in splitBlockStatements(block)) {
                val stmt = rawStmt.trim()
                if (stmt.isEmpty()) continue
                when {
                    Regex("""^mavenCentral[ \t]*\(\s*\)$""").matches(stmt) -> Unit
                    Regex("""^mavenLocal[ \t]*\(\s*\)$""").matches(stmt) -> preserveMavenLocal = true
                    stmt.startsWith("maven") && "{" in stmt -> {
                        val url = extractSingleMavenUrl(stmt, resolveProps)
                            ?: throw IllegalArgumentException("Unmapped maven repository without resolvable URL in build.gradle: $stmt")
                        val norm = normalizeRepoUrl(url)
                        require(norm in STANDARD_BUILD_REPOS || norm in allowedDepRepoUrls) {
                            "Unmapped third-party repository in build.gradle (not matched by reverse-deps.json): $stmt"
                        }
                    }
                    stmt.startsWith("exclusiveContent") && "{" in stmt -> {
                        val url = extractSingleMavenUrl(stmt, resolveProps)
                            ?: throw IllegalArgumentException("Unmapped exclusiveContent repository without resolvable URL in build.gradle: $stmt")
                        val norm = normalizeRepoUrl(url)
                        require(norm in STANDARD_BUILD_REPOS || norm in allowedDepRepoUrls) {
                            "Unmapped third-party exclusiveContent repository in build.gradle (not matched by reverse-deps.json): $stmt"
                        }
                    }
                    else -> throw IllegalArgumentException("Unmapped third-party repository in build.gradle: $stmt")
                }
            }
        }
        return preserveMavenLocal
    }

    private fun validateSettingsPluginRepositories(sgClean: String, props: Map<String, String>): Boolean {
        var preserveMavenLocal = false
        for (pmBlock in extractTopLevelBlocks(sgClean, "pluginManagement")) {
            for (repoBlock in extractTopLevelBlocks(pmBlock, "repositories")) {
                for (rawStmt in splitBlockStatements(repoBlock)) {
                    val stmt = rawStmt.trim()
                    if (stmt.isEmpty()) continue
                    when {
                        Regex("""^gradlePluginPortal[ \t]*\(\s*\)$""").matches(stmt) -> Unit
                        Regex("""^mavenCentral[ \t]*\(\s*\)$""").matches(stmt) -> Unit
                        Regex("""^mavenLocal[ \t]*\(\s*\)$""").matches(stmt) -> preserveMavenLocal = true
                        stmt.startsWith("maven") && "{" in stmt -> {
                            val url = extractSingleMavenUrl(stmt, props)
                                ?: throw IllegalArgumentException("Unmapped plugin repository without resolvable URL in settings.gradle: $stmt")
                            val norm = normalizeRepoUrl(url)
                            require(norm in STANDARD_PLUGIN_REPOS) {
                                "Unmapped third-party plugin repository in settings.gradle: $stmt"
                            }
                        }
                        else -> throw IllegalArgumentException("Unmapped third-party plugin repository in settings.gradle: $stmt")
                    }
                }
            }
        }
        return preserveMavenLocal
    }

    private fun extractSingleMavenUrl(stmt: String, props: Map<String, String>): String? {
        val urlRe = Regex("""\burl[ \t]*(?:=[ \t]*|[ \t]+)(?:uri[ \t]*\([ \t]*)?(['"])([^'"]+)\1""")
        val matches = urlRe.findAll(stmt).map { it.groupValues[2] }.toList()
        if (matches.size != 1) return null
        val expanded = expandBuildPlaceholders(matches.single(), props)
        if (expanded.isBlank() || hasUnresolvedPlaceholder(expanded)) return null
        return expanded
    }

    private fun normalizeRepoUrl(url: String): String =
        url.trim().trimEnd('/').lowercase()

    private fun normalizedRepoAliases(url: String): Set<String> {
        val norm = normalizeRepoUrl(url)
        val out = linkedSetOf(norm)
        if (norm == "https://www.cursemaven.com") out += "https://cursemaven.com"
        if (norm == "https://cursemaven.com") out += "https://www.cursemaven.com"
        return out
    }

    private fun expandBuildPlaceholders(raw: String, props: Map<String, String>): String {
        var current = raw
        val braced = Regex("""\$\{(?:(?:project|rootProject)\.)?([A-Za-z0-9_.-]+)\}""")
        val bare = Regex("""\$([A-Za-z_][A-Za-z0-9_]*)""")
        repeat(3) {
            var next = braced.replace(current) { m -> props[m.groupValues[1]] ?: m.value }
            next = bare.replace(next) { m -> props[m.groupValues[1]] ?: m.value }
            if (next == current) return current
            current = next
        }
        return current
    }

    private fun hasUnresolvedPlaceholder(value: String): Boolean =
        "${"$"}{" in value || Regex("""\$[A-Za-z_]""").containsMatchIn(value)

    private fun stripGroovyComments(script: String): String {
        val sb = StringBuilder(script.length)
        var i = 0
        var inSingle = false
        var inDouble = false
        var inTripleSingle = false
        var inTripleDouble = false
        while (i < script.length) {
            val c = script[i]
            val next = script.getOrNull(i + 1)
            val next2 = script.getOrNull(i + 2)
            when {
                inTripleSingle -> {
                    sb.append(c)
                    if (c == '\'' && next == '\'' && next2 == '\'') {
                        sb.append("''")
                        i += 3
                        inTripleSingle = false
                        continue
                    }
                }
                inTripleDouble -> {
                    sb.append(c)
                    if (c == '"' && next == '"' && next2 == '"') {
                        sb.append("\"\"")
                        i += 3
                        inTripleDouble = false
                        continue
                    }
                }
                inSingle -> {
                    sb.append(c)
                    if (c == '\\' && next != null) {
                        sb.append(next)
                        i += 2
                        continue
                    }
                    if (c == '\'') inSingle = false
                }
                inDouble -> {
                    sb.append(c)
                    if (c == '\\' && next != null) {
                        sb.append(next)
                        i += 2
                        continue
                    }
                    if (c == '"') inDouble = false
                }
                c == '/' && next == '/' -> {
                    i += 2
                    while (i < script.length && script[i] != '\n' && script[i] != '\r') i++
                    continue
                }
                c == '/' && next == '*' -> {
                    i += 2
                    while (i < script.length) {
                        if (script[i] == '*' && script.getOrNull(i + 1) == '/') {
                            i += 2
                            break
                        }
                        if (script[i] == '\n' || script[i] == '\r') sb.append(script[i])
                        i++
                    }
                    continue
                }
                c == '\'' && next == '\'' && next2 == '\'' -> {
                    inTripleSingle = true
                    sb.append("'''")
                    i += 3
                    continue
                }
                c == '"' && next == '"' && next2 == '"' -> {
                    inTripleDouble = true
                    sb.append("\"\"\"")
                    i += 3
                    continue
                }
                c == '\'' -> {
                    inSingle = true
                    sb.append(c)
                }
                c == '"' -> {
                    inDouble = true
                    sb.append(c)
                }
                else -> sb.append(c)
            }
            i++
        }
        return sb.toString()
    }

    private fun findTopLevelAssignment(scriptClean: String, propName: String): String? {
        val assignRe = Regex("""^[ \t]*(?:project\.)?${Regex.escape(propName)}[ \t]*=[ \t]*(.+)$""")
        var brace = 0
        var paren = 0
        var bracket = 0
        var inSingle = false
        var inDouble = false
        var lineStart = 0
        var i = 0
        while (i <= scriptClean.length) {
            val atEnd = i == scriptClean.length
            val c = if (atEnd) '\n' else scriptClean[i]
            val prev = if (i > 0) scriptClean[i - 1] else '\u0000'
            if (atEnd || c == '\n') {
                if (brace == 0 && paren == 0 && bracket == 0 && !inSingle && !inDouble) {
                    val line = scriptClean.substring(lineStart, i).trimEnd('\r')
                    val m = assignRe.matchEntire(line)
                    if (m != null) return m.groupValues[1].trim()
                }
                lineStart = i + 1
            } else {
                when {
                    c == '\'' && !inDouble && prev != '\\' -> inSingle = !inSingle
                    c == '"' && !inSingle && prev != '\\' -> inDouble = !inDouble
                    !inSingle && !inDouble && c == '{' -> brace++
                    !inSingle && !inDouble && c == '}' -> brace--
                    !inSingle && !inDouble && c == '(' -> paren++
                    !inSingle && !inDouble && c == ')' -> paren--
                    !inSingle && !inDouble && c == '[' -> bracket++
                    !inSingle && !inDouble && c == ']' -> bracket--
                }
            }
            i++
        }
        return null
    }

    private fun extractTopLevelBlocks(scriptClean: String, blockName: String): List<String> {
        val blocks = mutableListOf<String>()
        var depth = 0
        var inSingle = false
        var inDouble = false
        var i = 0
        while (i < scriptClean.length) {
            val c = scriptClean[i]
            val prev = if (i > 0) scriptClean[i - 1] else '\u0000'
            when {
                c == '\'' && !inDouble && prev != '\\' -> inSingle = !inSingle
                c == '"' && !inSingle && prev != '\\' -> inDouble = !inDouble
                !inSingle && !inDouble && depth == 0 && scriptClean.startsWith(blockName, i) -> {
                    val beforeOk = i == 0 || (!scriptClean[i - 1].isLetterOrDigit() && scriptClean[i - 1] != '_' && scriptClean[i - 1] != '.')
                    var j = i + blockName.length
                    val afterIdentOk = j >= scriptClean.length || (!scriptClean[j].isLetterOrDigit() && scriptClean[j] != '_')
                    if (beforeOk && afterIdentOk) {
                        while (j < scriptClean.length && scriptClean[j] in " \t\r\n") j++
                        if (j < scriptClean.length && scriptClean[j] == '{') {
                            val openIdx = j
                            var innerDepth = 0
                            var sIn = false
                            var dIn = false
                            var k = openIdx
                            var closeIdx = -1
                            while (k < scriptClean.length) {
                                val ch = scriptClean[k]
                                val pr = if (k > 0) scriptClean[k - 1] else '\u0000'
                                when {
                                    ch == '\'' && !dIn && pr != '\\' -> sIn = !sIn
                                    ch == '"' && !sIn && pr != '\\' -> dIn = !dIn
                                    !sIn && !dIn && ch == '{' -> innerDepth++
                                    !sIn && !dIn && ch == '}' -> {
                                        innerDepth--
                                        if (innerDepth == 0) {
                                            closeIdx = k
                                            break
                                        }
                                    }
                                }
                                k++
                            }
                            if (closeIdx > openIdx) {
                                blocks += scriptClean.substring(openIdx + 1, closeIdx)
                                i = closeIdx + 1
                                continue
                            }
                        }
                    }
                }
                !inSingle && !inDouble && c == '{' -> depth++
                !inSingle && !inDouble && c == '}' -> depth--
            }
            i++
        }
        return blocks
    }

    private fun splitBlockStatements(body: String): List<String> {
        val stmts = mutableListOf<String>()
        var brace = 0
        var paren = 0
        var bracket = 0
        var inSingle = false
        var inDouble = false
        var start = 0
        for (i in body.indices) {
            val c = body[i]
            val prev = if (i > 0) body[i - 1] else '\u0000'
            when {
                c == '\'' && !inDouble && prev != '\\' -> inSingle = !inSingle
                c == '"' && !inSingle && prev != '\\' -> inDouble = !inDouble
                !inSingle && !inDouble && c == '{' -> brace++
                !inSingle && !inDouble && c == '}' -> brace--
                !inSingle && !inDouble && c == '(' -> paren++
                !inSingle && !inDouble && c == ')' -> paren--
                !inSingle && !inDouble && c == '[' -> bracket++
                !inSingle && !inDouble && c == ']' -> bracket--
                !inSingle && !inDouble && brace == 0 && paren == 0 && bracket == 0 && (c == '\n' || c == ';') -> {
                    val piece = body.substring(start, i).trim()
                    if (piece.isNotEmpty()) stmts += piece
                    start = i + 1
                }
            }
        }
        val tail = body.substring(start).trim()
        if (tail.isNotEmpty()) stmts += tail
        return stmts
    }

    private fun extractSimpleStringDefs(scriptClean: String): Map<String, String> {
        val map = linkedMapOf<String, String>()
        val defRe = Regex("""(?m)^[ \t]*def[ \t]+([A-Za-z_][A-Za-z0-9_]*)[ \t]*=[ \t]*(['"])([^'"]*)\2[ \t]*;?[ \t]*$""")
        for (m in defRe.findAll(scriptClean)) {
            map[m.groupValues[1]] = m.groupValues[3]
        }
        return map
    }

    /**
     * Generically preserves user-defined top-level `sourceSets { ... }`, `tasks.register(...) { ... }`,
     * and `tasks.named('check') { ... }` blocks verbatim (skipping NeoForge `generateModMetadata`
     * and `neoforge.mods.toml` blocks), with zero mod- or class-specific assumptions.
     */
    private fun discoverMixinConfigs(project: Path): List<String> {
        val configs = linkedSetOf<String>()
        for (rel in listOf("src/main/resources/META-INF/neoforge.mods.toml", "src/main/templates/META-INF/neoforge.mods.toml")) {
            val f = project.resolve(rel)
            if (!f.isRegularFile(NOFOLLOW_LINKS)) continue
            val text = f.readText()
            var inMixins = false
            for (line in text.lineSequence()) {
                val t = line.trim()
                when {
                    Regex("""^\[\[mixins]]""").containsMatchIn(t) -> inMixins = true
                    t.startsWith("[") -> inMixins = false
                    inMixins -> {
                        Regex("""^config[ \t]*=[ \t]*["']([^"']+)["']""").find(t)?.let {
                            val expanded = expandGradlePlaceholders(it.groupValues[1], readGradleProperties(project))
                            if ("${"$"}{" !in expanded) configs += expanded
                        }
                    }
                }
            }
        }
        return configs.toList()
    }

    private fun extractPreservedCustomBlocks(script: String): List<String> {
        val defBlocks = extractTopLevelDefs(script)
        val headerRe = Regex("""(?m)^(?:sourceSets[ \t]*\{|tasks\.register\([^\r\n{]+\)[ \t]*\{|tasks\.named\(['"]check['"]\)[ \t]*\{)""")
        val blocks = mutableListOf<String>()
        var cursor = 0
        while (cursor < script.length) {
            val match = headerRe.find(script, cursor) ?: break
            val openBrace = script.indexOf('{', match.range.first)
            if (openBrace < 0) break
            var depth = 0
            var closeIdx = -1
            var inSingle = false
            var inDouble = false
            var i = openBrace
            while (i < script.length) {
                val c = script[i]
                val prev = if (i > 0) script[i - 1] else '\u0000'
                when {
                    c == '\'' && !inDouble && prev != '\\' -> inSingle = !inSingle
                    c == '"' && !inSingle && prev != '\\' -> inDouble = !inDouble
                    !inSingle && !inDouble && c == '{' -> depth++
                    !inSingle && !inDouble && c == '}' -> {
                        depth--
                        if (depth == 0) {
                            closeIdx = i
                            break
                        }
                    }
                }
                i++
            }
            if (closeIdx < 0) break
            val block = script.substring(match.range.first, closeIdx + 1)
            val skip = "generateModMetadata" in block || "src/main/templates" in block || "neoforge.mods.toml" in block
            if (!skip) blocks.add(block)
            cursor = closeIdx + 1
        }
        return if (blocks.isEmpty()) emptyList() else defBlocks + blocks
    }

    private fun extractTopLevelDefs(script: String): List<String> {
        val defRe = Regex("""(?m)^def[ \t]+[A-Za-z_][A-Za-z0-9_]*[ \t]*=""")
        val defs = mutableListOf<String>()
        var cursor = 0
        while (cursor < script.length) {
            val m = defRe.find(script, cursor) ?: break
            var i = m.range.last + 1
            var bracket = 0
            var brace = 0
            var paren = 0
            var inSingle = false
            var inDouble = false
            while (i < script.length) {
                val c = script[i]
                val prev = if (i > 0) script[i - 1] else '\u0000'
                when {
                    c == '\'' && !inDouble && prev != '\\' -> inSingle = !inSingle
                    c == '"' && !inSingle && prev != '\\' -> inDouble = !inDouble
                    !inSingle && !inDouble && c == '[' -> bracket++
                    !inSingle && !inDouble && c == ']' -> bracket--
                    !inSingle && !inDouble && c == '{' -> brace++
                    !inSingle && !inDouble && c == '}' -> brace--
                    !inSingle && !inDouble && c == '(' -> paren++
                    !inSingle && !inDouble && c == ')' -> paren--
                    !inSingle && !inDouble && (c == '\n' || c == '\r') && bracket <= 0 && brace <= 0 && paren <= 0 -> break
                }
                i++
            }
            val snippet = script.substring(m.range.first, i).trimEnd()
            if ("neoforge.mods.toml" !in snippet && "generateModMetadata" !in snippet) {
                defs.add(snippet)
            }
            cursor = i + 1
        }
        return defs
    }

    companion object {
        private val STANDARD_BUILD_REPOS = setOf(
            "https://maven.neoforged.net/releases",
            "https://maven.neoforged.net",
            "https://maven.minecraftforge.net",
            "https://libraries.minecraft.net",
            "https://repo.spongepowered.org/repository/maven-public",
            "https://repo1.maven.org/maven2"
        )
        private val STANDARD_PLUGIN_REPOS = setOf(
            "https://maven.neoforged.net/releases",
            "https://maven.neoforged.net",
            "https://maven.minecraftforge.net",
            "https://repo.spongepowered.org/repository/maven-public",
            "https://repo1.maven.org/maven2"
        )
    }
}
