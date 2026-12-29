package com.modporter.rules.forge1165to1122

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslToken
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

/**
 * Rewrites classified Forge 1.16.5 Gradle projects (FG4/FG5) to Forge 1.12.2-14.23.5.2860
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
            "public-f net.minecraft.item.Item field_77701_a",
            "public net.minecraft.client.gui.screen.Screen field_230706_i_",
        )
    }

    private fun isDeadForwardBridgeAt(atFile: Path): Boolean {
        val rawLines = requireNotNull(workspace.readInput(atFile)).lineSequence()
            .map { it.substringBefore('#').trim() }
            .filter { it.isNotEmpty() }
            .toList()
        if (rawLines.isEmpty() || !rawLines.all { it in knownForwardBridgeAtSignatures }) return false
        val javaRoot = workspace.resolve("src/main/java")
        if (!javaRoot.isDirectory(NOFOLLOW_LINKS)) return false
        val javaFiles = Files.walk(javaRoot).use { s ->
            s.filter { workspace.checked(it).isRegularFile(NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".java") }.toList()
        }
        val shims = javaFiles.filter { verifiedForwardShim(javaRoot, it, requireNotNull(workspace.readInput(it))) != null }
        if (shims.isEmpty()) return false
        val shimNames = shims.map { it.fileName.toString().removeSuffix(".java") }
        val nonShimSources = javaFiles.filter { it !in shims }.map { stripNativeRestorableShimRefs(requireNotNull(workspace.readInput(it))) }
        return shimNames.none { name ->
            val re = Regex("""\b${Regex.escape(name)}\b""")
            nonShimSources.any { re.containsMatchIn(it) }
        }
    }

    override fun analyze(projectDir: Path): PassResult = run(projectDir, apply = false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, apply = true)

    private val workspace = staging ?: Forge1165To1122StagedWorkspace()

    private fun run(project: Path, apply: Boolean): PassResult = try {
        workspace.bind(project, reset = true)
        inspect(project, apply)
    } catch (error: IllegalArgumentException) {
        workspace.markFailed()
        PassResult(name, emptyList(), listOf("$name: ${error.message}"))
    }

    private fun inspect(project: Path, apply: Boolean): PassResult {
        if (!project.isDirectory(NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()

        val buildKts = workspace.resolve("build.gradle.kts")
        val settingsKts = workspace.resolve("settings.gradle.kts")
        if (workspace.existsInOverlay(buildKts) || workspace.existsInOverlay(settingsKts)) {
            val which = if (buildKts.isRegularFile(NOFOLLOW_LINKS)) "build.gradle.kts" else "settings.gradle.kts"
            errors += "$which: Kotlin DSL Gradle projects are unsupported by Forge 1.16.5 -> 1.12.2 backport; refusing partial rewrite"
            workspace.markFailed()
            return PassResult(name, emptyList(), errors)
        }

        val buildFile = workspace.resolve("build.gradle")
        if (workspace.readInput(buildFile) == null) {
            require(workspace.readInput(workspace.resolve("settings.gradle")) == null) {
                "Cannot classify settings.gradle without a root build.gradle"
            }
            return PassResult(name, emptyList())
        }

        val settingsFile = workspace.resolve("settings.gradle")
        val propsFile = workspace.resolve("gradle.properties")
        val wrapperProps = workspace.resolve("gradle/wrapper/gradle-wrapper.properties")

        try {
            val bgBefore = requireNotNull(workspace.readInput(buildFile))
            val props = workspace.properties()
            val model = ForgeBuildModel(bgBefore, props)
            val atFile = workspace.resolve("src/main/resources/META-INF/accesstransformer.cfg")
            var deleteDeadAt = false
            if (workspace.existsInOverlay(atFile)) {
                if (isDeadForwardBridgeAt(atFile)) {
                    val atBefore = requireNotNull(workspace.readInput(atFile))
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

            val settingsBefore = workspace.readInput(settingsFile)
            val projectName = settingsBefore?.let { model.settings(it) }
            val groupVal = model.required("group")
            val versionVal = model.required("version")
            val archivesName = model.required("archivesBaseName")
            val source = model.validate()
            val toml = workspace.readInput(workspace.resolve("src/main/resources/META-INF/mods.toml"))
            val modId = Forge1165To1122MetadataPass.parseModsToml(workspace, requireNotNull(toml) {
                "Cannot prove mod_id without META-INF/mods.toml"
            }, source).modId
            require(listOfNotNull(props["mod_id"], props["modid"]).all { it == modId }) { "Conflicting mod IDs" }
            validatePackagedRecipes(project)

            val localWrites = mutableListOf<Pair<Path, String>>()

            // 1. gradle-wrapper.properties -> Gradle 4.9
            val desiredWrapper = renderWrapperProperties()
            val wrapperBefore = workspace.readInput(wrapperProps)?.also(::validateWrapper) ?: ""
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
                val propsBefore = requireNotNull(workspace.readInput(propsFile))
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
            if (settingsBefore != null && projectName != null) {
                val settingsAfter = "rootProject.name = '$projectName'\n"
                verifyRenderedScript(settingsAfter)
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
                projectRepositories = model.projectRepositories,
                buildRepositories = model.buildRepositories,
                testDeps = model.testDependencies,
            )
            verifyRenderedScript(bgAfter)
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
                if (deleteDeadAt) workspace.stageDelete(atFile)
                for ((dst, content) in localWrites) workspace.stageWrite(dst, content)
                if (staging == null) workspace.commitIfClean()
            }
        } catch (e: IllegalArgumentException) {
            errors += "build.gradle: ${e.message}"
        }

        if (errors.isNotEmpty()) {
            workspace.markFailed()
            return PassResult(name, emptyList(), errors)
        }
        return PassResult(name, if (apply && staging != null) workspace.defer(changes) else changes, errors)
    }

    // The target build packages relocated recipes verbatim. A flattened dye needs
    // a legacy item AND a metadata value, so relocation alone would ship a broken JAR.
    private fun validatePackagedRecipes(project: Path) {
        val root = workspace.resolve("src/main/resources/data")
        if (!root.isDirectory(NOFOLLOW_LINKS)) return
        val flattenedDyes = setOf(
            "ink_sac", "red_dye", "green_dye", "cocoa_beans", "lapis_lazuli", "purple_dye", "cyan_dye",
            "light_gray_dye", "gray_dye", "pink_dye", "lime_dye", "yellow_dye", "light_blue_dye",
            "magenta_dye", "orange_dye", "bone_meal", "white_dye", "black_dye", "brown_dye", "blue_dye",
        )
        fun checkItem(value: JsonElement, file: Path) {
            when (value) {
                is JsonArray -> value.forEach { checkItem(it, file) }
                is JsonObject -> {
                    val item = (value["item"] as? JsonPrimitive)?.content
                    require(item == null || item.removePrefix("minecraft:") !in flattenedDyes) {
                        "Cannot package flattened recipe item '$item' without a verified Forge 1.12.2 metadata rewrite in " +
                            project.relativize(file)
                    }
                    value.values.forEach { checkItem(it, file) }
                }
                else -> Unit
            }
        }
        Files.walk(root).use { paths ->
            paths.filter {
                workspace.checked(it).isRegularFile(NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".json") &&
                    root.relativize(it).let { rel -> rel.nameCount >= 3 && rel.getName(1).toString() == "recipes" }
            }.sorted().forEach { file ->
                val recipe = Json.parseToJsonElement(requireNotNull(workspace.readInput(file))) as? JsonObject ?: return@forEach
                for (key in listOf("key", "ingredients", "result")) recipe[key]?.let { checkItem(it, file) }
            }
        }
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

    private fun verifyRenderedScript(script: String) {
        val document = GradleDslParser.parse(script, GradleDslDialect.GROOVY)
        require(document.diagnostics.isEmpty() && document.topLevelStatements.isNotEmpty()) {
            "Invalid generated Gradle script: ${document.diagnostics}"
        }
    }

    private fun renderBuildGradle(
        groupVal: String,
        versionVal: String,
        archivesName: String,
        modId: String,
        projectRepositories: List<String>,
        buildRepositories: List<String>,
        testDeps: List<String>,
    ): String {
        val extraTestLines = if (testDeps.isNotEmpty()) "\n" + testDeps.joinToString("\n") else ""
        return """buildscript {
    repositories {
        ${buildRepositories.joinToString("\n        ")}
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
    ${projectRepositories.joinToString("\n    ")}
}

minecraft {
    mappings channel: '$TARGET_MAPPINGS_CHANNEL', version: '$TARGET_MAPPINGS_VERSION'
    runs {
        client {
            workingDirectory project.file('run')
            mods {
                '$modId' {
                    source sourceSets.main
                }
            }
        }
        server {
            workingDirectory project.file('run')
            mods {
                '$modId' {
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


private fun propertyEntries(text: String): Map<String, String> = buildMap {
    for (line in text.lineSequence().map { it.trim() }) {
        if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) continue
        val key = line.substringBefore('=').trim()
        require('=' in line && key.matches(Regex("[A-Za-z_][A-Za-z0-9_.-]*")) && !line.endsWith('\\')) {
            "Unsupported Gradle property: $key"
        }
        require(put(key, line.substringAfter('=').trim()) == null) { "Duplicate Gradle property: $key" }
    }
}

internal fun Forge1165To1122StagedWorkspace.properties(): Map<String, String> =
    readInput(resolve("gradle.properties"))?.let(::propertyEntries).orEmpty()

private fun validateWrapper(text: String) {
    val entries = propertyEntries(text)
    val standard = mapOf("distributionBase" to "GRADLE_USER_HOME", "distributionPath" to "wrapper/dists",
        "zipStoreBase" to "GRADLE_USER_HOME", "zipStorePath" to "wrapper/dists")
    require(entries.all { (key, value) ->
        when (key) {
            "distributionUrl" -> value.replace("\\:", ":").matches(
                Regex("""https://services\.gradle\.org/distributions/gradle-[678]\.\d+(?:\.\d+)?-(?:bin|all)\.zip"""))
            "distributionSha256Sum" -> value.matches(Regex("[a-fA-F0-9]{64}"))
            else -> standard[key] == value
        }
    } && "distributionUrl" in entries) { "Unrecognized or customized Gradle wrapper configuration" }
}

internal class SourceForgeCoordinate private constructor(val game: String, val forge: String) {
    companion object {
        fun parse(coordinate: String): SourceForgeCoordinate {
            require(coordinate == "net.minecraftforge:forge:1.16.5-36.2.42") {
                "Unmapped third-party dependency or unsupported Forge source profile: $coordinate"
            }
            val versions = coordinate.substringAfterLast(':')
            return SourceForgeCoordinate(versions.substringBefore('-'), versions.substringAfter('-'))
        }
    }
}

/** Only consume complete statements under their actual DSL owners. Unknown behavior blocks regeneration. */
internal class ForgeBuildModel(text: String, private val props: Map<String, String>) {
    private val root = statements(text)
    private val forgeRepository = "maven { url = 'https://maven.minecraftforge.net/' }"
    private val pluginBuildRepositories = listOf(forgeRepository, "mavenCentral()")
    private var hasPluginManagement = false
    val projectRepositories = mutableListOf<String>()
    val buildRepositories = mutableListOf<String>()
    val testDependencies = mutableListOf<String>()
    private var minecraft: SourceForgeCoordinate? = null
    private var plugin = 0
    private var classpath = 0
    private var applied = 0
    private val safeName = Regex("[A-Za-z0-9_][A-Za-z0-9_.+-]*")

    private fun statements(source: String): List<GradleDslStatement> {
        val doc = GradleDslParser.parse(source, GradleDslDialect.GROOVY)
        require(doc.diagnostics.isEmpty()) { "Malformed Gradle script: ${doc.diagnostics}" }
        return doc.topLevelStatements
    }

    private fun GradleDslStatement.block(name: String): List<GradleDslStatement> {
        val body = requireNotNull(trailingBlock) { "Expected $name block" }
        require(tokens.singleOrNull()?.text == name && body.closureParameters.isEmpty()) { "Unclassified $name header" }
        return body.statements
    }

    private fun GradleDslToken.literal() = unquotedLiteralOrNull(GradleDslDialect.GROOVY)

    private fun scalar(tokens: List<GradleDslToken>): String {
        val words = tokens.map { it.text }
        val only = tokens.singleOrNull()
        val value = when {
            only != null -> only.literal()
            words.size == 6 && words.take(4) == listOf("project", ".", "property", "(") && words.last() == ")" ->
                tokens[4].literal()?.takeIf { it in setOf("forge_version", "mod_version", "mod_group", "mod_id") }
                    ?.let { props[it] }
            else -> null
        }
        return requireNotNull(value) { "Unproven Gradle scalar: $words" }
    }

    private fun assignment(stmt: GradleDslStatement): String {
        require(stmt.trailingBlock == null && stmt.assignmentTarget != null)
        val value = scalar(stmt.tokens.dropWhile { it.text != "=" }.drop(1))
        require(safeName.matches(value)) { "Unsafe Gradle declaration: ${stmt.assignmentTarget}" }
        return value
    }

    fun required(key: String): String = assignment(requireNotNull(root.singleOrNull { it.assignmentTarget == key }) {
        "Cannot prove unique root $key declaration"
    })

    fun settings(text: String): String {
        val entries = statements(text)
        val name = requireNotNull(entries.singleOrNull { it.assignmentTarget == "rootProject.name" }) {
            "Expected exactly one rootProject.name in settings.gradle"
        }
        for (stmt in entries) {
            if (stmt === name) continue
            require(stmt.tokens.singleOrNull()?.text == "pluginManagement") {
                "Unsupported settings.gradle statement: ${stmt.rawText}"
            }
            val repos = requireNotNull(stmt.block("pluginManagement").singleOrNull()) { "Expected only repositories in pluginManagement" }
            // Only remove settings repositories when their exact lookup order survives
            // the plugins DSL -> ForgeGradle 3 buildscript conversion.
            require(stmt === entries.first() && repositories(repos, "settings") == pluginBuildRepositories) {
                "Unsupported pluginManagement repository order or contents"
            }
            hasPluginManagement = true
        }
        require(entries.size <= 2) { "Duplicate pluginManagement" }
        require(name.tokens.dropWhile { it.text != "=" }.drop(1).singleOrNull()?.literal() != null) {
            "Settings project name requires a literal"
        }
        return assignment(name)
    }

    private fun repositories(stmt: GradleDslStatement, owner: String): List<String> =
        stmt.block("repositories").map { repo ->
            val words = repo.tokens.map { it.text }
            val valid = when {
                repo.trailingBlock == null && words == listOf("mavenCentral", "(", ")") -> true
                repo.trailingBlock == null && words == listOf("mavenLocal", "(", ")") -> owner == "project"
                words == listOf("maven") && repo.trailingBlock != null -> {
                    val url = repo.block("maven").singleOrNull()
                    url != null && url.trailingBlock == null &&
                        url.tokens.dropLast(1).map { it.text } in listOf(listOf("url"), listOf("url", "=")) &&
                        url.tokens.last().literal()?.trimEnd('/') == "https://maven.minecraftforge.net"
                }
                else -> false
            }
            require(valid) { "Unmapped third-party repository: ${repo.rawText}" }
            when (words.first()) {
                "maven" -> forgeRepository
                else -> "${words.first()}()"
            }
        }

    private fun dependency(stmt: GradleDslStatement) {
        val failure = "Unmapped third-party dependency: ${stmt.rawText}"
        val config = stmt.tokens.first().text
        require(stmt.trailingBlock == null && config in setOf("minecraft", "testImplementation", "testCompile")) { failure }
        val args = stmt.tokens.drop(1)
        val expr = if (args.firstOrNull()?.text == "(" && args.lastOrNull()?.text == ")") args.drop(1).dropLast(1) else args
        val coord = if (expr.size > 2 && expr[1].text == "+") {
            requireNotNull(expr.first().literal()) { failure } + scalar(expr.drop(2))
        } else requireNotNull(expr.singleOrNull()?.literal()) { failure }
        when (config) {
            "minecraft" -> {
                require(minecraft == null) { "Unmapped third-party dependency or duplicate Minecraft coordinate: $coord" }
                minecraft = SourceForgeCoordinate.parse(coord)
            }
            else -> {
                require(coord.matches(Regex("""junit:junit:4\.\d+(?:\.\d+)?"""))) { failure }
                testDependencies += "    testCompile '$coord'"
            }
        }
    }

    private fun buildscript(stmt: GradleDslStatement) {
        for (child in stmt.block("buildscript")) {
            if (child.tokens.singleOrNull()?.text == "repositories") {
                buildRepositories += repositories(child, "buildscript")
                continue
            }
            for (entry in child.block("dependencies")) {
                val tokens = entry.tokens
                val words = tokens.map { it.text }
                val valid = (words.size == 2 && words.first() == "classpath" &&
                    tokens[1].literal() == "net.minecraftforge.gradle:ForgeGradle:4.1.+") ||
                    (words.size == 16 && words == listOf("classpath", "group", ":", words[3], ",", "name", ":",
                        words[7], ",", "version", ":", words[11], ",", "changing", ":", "true") &&
                        tokens[3].literal() == "net.minecraftforge.gradle" && tokens[7].literal() == "ForgeGradle" &&
                        tokens[11].literal() == "4.1.+")
                require(entry.trailingBlock == null && valid && ++classpath == 1) { "Unsupported buildscript dependency" }
            }
        }
    }

    fun validate(): SourceForgeCoordinate {
        val blocks = mutableSetOf<String>()
        for (stmt in root) {
            val tokens = stmt.tokens
            val words = tokens.map { it.text }
            if (stmt.assignmentTarget in setOf("group", "version", "archivesBaseName")) {
                assignment(stmt)
                continue
            }
            if (stmt.trailingBlock == null) {
                require(words.size == 4 && words.take(3) == listOf("apply", "plugin", ":") &&
                    tokens[3].literal() == "net.minecraftforge.gradle" && ++applied == 1) {
                    "Unclassified build.gradle statement: ${stmt.rawText}"
                }
                continue
            }
            val name = words.singleOrNull()
            require(name != null && blocks.add(name)) { "Duplicate or unsupported block: $words" }
            when (name) {
                "buildscript" -> buildscript(stmt)
                "repositories" -> projectRepositories += repositories(stmt, "project")
                "dependencies" -> stmt.block(name).forEach(::dependency)
                "plugins" -> {
                    val id = requireNotNull(stmt.block(name).singleOrNull())
                    require(id.trailingBlock == null && id.tokens.size == 4 && id.tokens[0].text == "id" &&
                        id.tokens[1].literal() == "net.minecraftforge.gradle" && id.tokens[2].text == "version" &&
                        id.tokens[3].literal() in setOf("5.1.+", "4.1.+")) { "Unsupported Gradle plugin" }
                    plugin++
                }
                "minecraft" -> {
                    val mapping = requireNotNull(stmt.block(name).singleOrNull())
                    val m = mapping.tokens
                    require(mapping.trailingBlock == null && m.size == 8 &&
                        m.map { it.text } == listOf("mappings", "channel", ":", m[3].text, ",", "version", ":", m[7].text) &&
                        m[3].literal() == "snapshot" && m[7].literal() == "20210309-1.16.5") { "Unsupported minecraft configuration" }
                }
                else -> throw IllegalArgumentException("Unclassified executable block: $name")
            }
        }
        require(plugin + applied == 1 && classpath == applied && (applied == 0 || buildRepositories.isNotEmpty())) { "Unproven Forge plugin or Minecraft dependency" }
        require(!hasPluginManagement || plugin == 1) { "pluginManagement requires the Forge plugins DSL" }
        if (plugin == 1) {
            // Explicit plugins DSL -> ForgeGradle 3 buildscript conversion.
            require("buildscript" !in blocks) { "Conflicting Gradle plugin owners" }
            buildRepositories += pluginBuildRepositories
        }
        return requireNotNull(minecraft) { "Missing Minecraft dependency" }
    }
}
