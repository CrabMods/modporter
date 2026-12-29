package com.modporter.rules.neoforge1211tofabric1211

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatementKind
import com.modporter.core.pipeline.GradleDslToken
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Converts a NeoForge 1.21.1 ModDevGradle build (`net.neoforged.moddev`, Gradle 8.x, Java 21)
 * to a Fabric 1.21.1 Loom remap build (`net.fabricmc.fabric-loom-remap:1.18.2`, Gradle 9.7.0,
 * Yarn 1.21.1+build.3, Fabric Loader 0.18.4, Fabric API 0.116.7+1.21.1, Java 21).
 */
internal class NeoForgeToFabricGradleBuildPass(
    private val sdk: NeoForgeToFabricSdkContext,
) : Pass {
    override val name = "NeoForge 1.21.1 -> Fabric 1.21.1 Gradle Build"
    override val order = 10
    override val migratesBuildRoot = true

    override val registeredRuleIds = setOf(
        "neo2fabric.gradle.wrapper",
        "neo2fabric.gradle.settings",
        "neo2fabric.gradle.properties",
        "neo2fabric.gradle.build-script",
        "neo2fabric.gradle.unsupported-build",
        "neo2fabric.gradle.refuse-missing-metadata",
        "neo2fabric.gradle.refuse-missing-target-sdk",
    )

    companion object {
        const val TARGET_GRADLE_VERSION = "9.7.0"
        const val TARGET_GRADLE_SHA256 = "84fbba45c7f4c64abc77460e1c00f541e9f960e3c7ed2538f1ede19eacd873ae"
        const val TARGET_LOOM_PLUGIN = "net.fabricmc.fabric-loom-remap"
        const val TARGET_LOOM_VERSION = "1.18.2"
    }

    override fun isApplicable(projectDir: Path): Boolean =
        NeoForgeToFabricProjectLayout.isNeoForgeProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "neoforge@1.21.1" &&
            context.target.platform == "fabric@1.21.1" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = NeoForgeToFabricProjectLayout.inspect(root)
        sdk.markMigratedProject(root)
        sdk.cacheSourceMetadata(root, info.properties, info.parsedToml, hadModsTomlFile = info.modsToml != null)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val notes = mutableListOf<ReportNote>()
        val accepted = mutableListOf<String>()

        val settingsKts = root.resolve("settings.gradle.kts")
        if (info.isKotlinDsl || settingsKts.isRegularFile()) {
            val ktsFile = if (info.isKotlinDsl) (info.buildGradle ?: root.resolve("build.gradle.kts")) else settingsKts
            refusals.add(
                RuleRefusal(
                    "neo2fabric.gradle.unsupported-build",
                    ktsFile,
                    1,
                    "[UNSUPPORTED_LOADER_API] Kotlin DSL Gradle build script '${ktsFile.fileName}' has no lossless Groovy Fabric Loom conversion; migrate build scripts explicitly."
                )
            )
            return sdk.finishPass(root, write, this, changes, notes, refusals, accepted, isFinalPass = false)
        }
        val buildText = info.buildGradleText.orEmpty()
        val settingsFile = root.resolve("settings.gradle")
        val settings = try {
            OriginalFile.capture(root, settingsFile).also { sdk.rememberOriginal(root, it) }
        } catch (failure: Exception) {
            refusals.add(RuleRefusal("neo2fabric.gradle.unsupported-build", settingsFile, 1,
                "Cannot verify Gradle settings ownership (${failure.javaClass.simpleName})."))
            return sdk.finishPass(root, write, this, changes, notes, refusals, accepted, isFinalPass = false)
        }
        val hostLookup = when {
            NeoForgeToFabricProjectLayout.usesHostEnvironment(buildText) -> info.buildGradle
            NeoForgeToFabricProjectLayout.usesHostEnvironment(settings.bytes?.decodeToString().orEmpty()) -> settingsFile
            else -> null
        }
        if (hostLookup != null) {
            refusals.add(RuleRefusal("neo2fabric.gradle.unsupported-build", hostLookup, 1,
                "Host environment lookups cannot supply reproducible Gradle metadata."))
            return sdk.finishPass(root, write, this, changes, notes, refusals, accepted, isFinalPass = false)
        }
        val unmaskedBuildCode = if (buildText.isNotBlank()) {
            GradleDslParser.maskCode(buildText, GradleDslDialect.GROOVY, maskStrings = false)
        } else ""
        if (unmaskedBuildCode.contains("net.neoforged.gradle.userdev") &&
            !unmaskedBuildCode.contains("net.neoforged.moddev")
        ) {
            notes.add(ReportNote("Build", "Converted NeoGradle userdev project layout to Fabric Loom remap $TARGET_LOOM_VERSION."))
        }
        if (info.coremodsJson != null) {
            refusals.add(
                RuleRefusal(
                    "neo2fabric.gradle.unsupported-build",
                    info.coremodsJson,
                    1,
                    "NeoForge coremods (META-INF/coremods.json) have no lossless Fabric equivalent; migrate to Mixin explicitly."
                )
            )
            return sdk.finishPass(root, write, this, changes, notes, refusals, accepted, isFinalPass = false)
        }

        val modId = info.primaryModId
        if (info.modsToml != null && (info.parsedToml == null || info.parsedToml.mods.isEmpty())) {
            refusals.add(
                RuleRefusal(
                    "neo2fabric.gradle.refuse-missing-metadata",
                    info.modsToml,
                    1,
                    "[MALFORMED_SOURCE_METADATA] Present META-INF/neoforge.mods.toml contains no valid [[mods]] modId entry; refusing to fall back to gradle.properties."
                )
            )
        } else if (modId.isNullOrBlank()) {
            refusals.add(
                RuleRefusal(
                    "neo2fabric.gradle.refuse-missing-metadata",
                    info.modsToml ?: info.buildGradle ?: root,
                    1,
                    "[MISSING_SOURCE_METADATA] Missing explicit mod_id in neoforge.mods.toml and gradle.properties; refusing to guess a default mod id."
                )
            )
        }
        val rawModVersion = info.parsedToml?.mods?.firstOrNull()?.version?.takeIf { it.isNotBlank() && !it.contains("\${") }
            ?: info.properties["mod_version"]?.takeIf { it.isNotBlank() && !it.contains("\${") }
            ?: info.properties["version"]?.takeIf { it.isNotBlank() && !it.contains("\${") }
            ?: info.explicitBuildVersion
        val modVersion = rawModVersion?.let(NeoForgeToFabricProjectLayout::normalizeFabricSemver)
        if (modVersion.isNullOrBlank()) {
            refusals.add(
                RuleRefusal(
                    "neo2fabric.gradle.refuse-missing-metadata",
                    info.modsToml ?: info.buildGradle ?: root,
                    1,
                    "[MISSING_SOURCE_METADATA] Missing explicit mod version in neoforge.mods.toml, gradle.properties, and build.gradle; refusing to guess a default version."
                )
            )
        }
        val usesJavaxAnnotations = info.allJavaFiles.any { jf ->
            runCatching { jf.readText().contains("javax.annotation.") }.getOrDefault(false)
        }
        val usesLombok = info.allJavaFiles.any { jf ->
            runCatching { jf.readText().contains("import lombok.") }.getOrDefault(false)
        }
        val extraMavenUrls = extractExtraMavenUrls(buildText)
        val extraJavaDeps = extractExtraJavaDeps(buildText, info.properties)
        val extraCompileDeps = buildString {
            if (usesJavaxAnnotations) append("\n    compileOnly \"com.google.code.findbugs:jsr305:305\"")
            if (usesLombok) {
                append("\n    compileOnly \"org.projectlombok:lombok:1.18.42\"")
                append("\n    annotationProcessor \"org.projectlombok:lombok:1.18.42\"")
            }
            for ((cfg, coord) in extraJavaDeps) {
                append("\n    $cfg \"$coord\"")
            }
        }.replace("jsr305:305", "jsr305:3.0.2")
        val extraRepoLines = buildString {
            for (url in extraMavenUrls) {
                append("\n    maven { url = '$url' }")
            }
        }
        val modGroup = info.properties["mod_group_id"]?.takeIf { it.isNotBlank() && !it.contains("\${") }
            ?: info.properties["maven_group"]?.takeIf { it.isNotBlank() && !it.contains("\${") }
            ?: info.properties["mod_group"]?.takeIf { it.isNotBlank() && !it.contains("\${") }
            ?: info.properties["modGroup"]?.takeIf { it.isNotBlank() && !it.contains("\${") }
            ?: info.properties["group"]?.takeIf { it.isNotBlank() && !it.contains("\${") }
            ?: info.explicitBuildGroup
        if (modGroup.isNullOrBlank()) {
            refusals.add(
                RuleRefusal(
                    "neo2fabric.gradle.refuse-missing-metadata",
                    info.buildGradle ?: root.resolve("gradle.properties"),
                    1,
                    "[MISSING_SOURCE_METADATA] Missing explicit Maven group (mod_group_id/maven_group/group) in gradle.properties and build.gradle; refusing to guess a default group."
                )
            )
        }
        val targetYarn = sdk.targetYarnVersion?.takeIf { it.isNotBlank() }
        val targetLoader = sdk.targetModsById["fabricloader"]?.version?.takeIf { it.isNotBlank() }
        val targetFabricApi = sdk.targetModsById["fabric-api"]?.version?.takeIf { it.isNotBlank() }
        val missingTargetSdk = buildList {
            if (targetYarn == null) add("yarn mappings JAR")
            if (targetLoader == null) add("fabricloader version")
            if (targetFabricApi == null) add("fabric-api version")
        }
        if (missingTargetSdk.isNotEmpty()) {
            refusals.add(
                RuleRefusal(
                    "neo2fabric.gradle.refuse-missing-target-sdk",
                    info.buildGradle ?: root,
                    1,
                    "[MISSING_TARGET_SDK] Target Fabric 1.21.1 SDK lock is missing required metadata (${missingTargetSdk.joinToString(", ")}); refusing to guess target versions."
                )
            )
        }
        val transformers = try {
            info.modsToml?.let { sdk.rememberOriginal(root, OriginalFile.capture(root, it)) }
            info.accessTransformers(info.parsedToml).onEach { sdk.rememberOriginal(root, it) }
        } catch (ex: Exception) {
            refusals.add(RuleRefusal("neo2fabric.gradle.unsupported-build", info.modsToml ?: root, 1,
                "Cannot establish access transformer ownership (${ex.javaClass.simpleName})."))
            emptyList()
        }
        val wrapperProps = root.resolve("gradle/wrapper/gradle-wrapper.properties")
        // Only a provably absent path may be created. Never follow a link or
        // treat an inaccessible file or a conflicting directory as absent.
        val conflict = listOf(wrapperProps.parent.parent, wrapperProps.parent, wrapperProps).firstOrNull { path ->
            !Files.notExists(path, NOFOLLOW_LINKS) &&
                !(if (path == wrapperProps) Files.isRegularFile(path, NOFOLLOW_LINKS) else Files.isDirectory(path, NOFOLLOW_LINKS))
        }
        if (conflict != null) {
            refusals.add(
                RuleRefusal(
                    "neo2fabric.gradle.unsupported-build", conflict, 1,
                    "Cannot safely stage target Gradle wrapper metadata at ${root.relativize(conflict)}."
                )
            )
        }
        if (refusals.isNotEmpty() || modId.isNullOrBlank() || modVersion.isNullOrBlank() || modGroup.isNullOrBlank() ||
            targetYarn == null || targetLoader == null || targetFabricApi == null
        ) {
            return sdk.finishPass(root, write, this, changes, notes, refusals, accepted, isFinalPass = false)
        }
        val archivesName = info.properties["archives_base_name"]?.takeIf { it.isNotBlank() && !it.contains("\${") } ?: modId

        // 1. gradle-wrapper.properties
        if (Files.notExists(wrapperProps, NOFOLLOW_LINKS)) {
            // This is the target Loom toolchain pin, independent of which
            // Gradle distribution (if any) the source project checked in.
            val targetWrapper = """
                distributionBase=GRADLE_USER_HOME
                distributionPath=wrapper/dists
                distributionUrl=https\://services.gradle.org/distributions/gradle-$TARGET_GRADLE_VERSION-bin.zip
                distributionSha256Sum=$TARGET_GRADLE_SHA256
                validateDistributionUrl=true
                zipStoreBase=GRADLE_USER_HOME
                zipStorePath=wrapper/dists
            """.trimIndent() + "\n"
            changes.add(
                Change(
                    wrapperProps, 1, "Generate pinned Fabric Loom wrapper properties",
                    "(absent)", "gradle-$TARGET_GRADLE_VERSION-bin.zip ($TARGET_GRADLE_SHA256)",
                    Confidence.HIGH, "neo2fabric.gradle.wrapper",
                )
            )
            accepted.add("neo2fabric.gradle.wrapper")
            sdk.stageWrite(root, wrapperProps, targetWrapper)
        } else {
            val input = OriginalFile.capture(root, wrapperProps)
            sdk.rememberOriginal(root, input)
            val orig = checkNotNull(input.bytes).decodeToString(throwOnInvalidSequence = true)
            var updated = orig
            val distRx = Regex("""(?m)^(distributionUrl\s*=\s*).*$""")
            updated = if (distRx.containsMatchIn(updated)) {
                distRx.replace(updated) { m ->
                    "${m.groupValues[1]}https\\://services.gradle.org/distributions/gradle-$TARGET_GRADLE_VERSION-bin.zip"
                }
            } else {
                updated.trimEnd() + "\ndistributionUrl=https\\://services.gradle.org/distributions/gradle-$TARGET_GRADLE_VERSION-bin.zip\n"
            }
            val shaRx = Regex("""(?m)^(distributionSha256Sum\s*=\s*).*$""")
            updated = if (shaRx.containsMatchIn(updated)) {
                shaRx.replace(updated) { m -> "${m.groupValues[1]}$TARGET_GRADLE_SHA256" }
            } else {
                updated.trimEnd() + "\ndistributionSha256Sum=$TARGET_GRADLE_SHA256\n"
            }
            if (updated != orig) {
                changes.add(
                    Change(
                        wrapperProps,
                        1,
                        "Upgrade Gradle wrapper to $TARGET_GRADLE_VERSION with pinned SHA-256",
                        "gradle-wrapper.properties (NeoForge 1.21.1)",
                        "gradle-$TARGET_GRADLE_VERSION-bin.zip ($TARGET_GRADLE_SHA256)",
                        Confidence.HIGH,
                        "neo2fabric.gradle.wrapper",
                    )
                )
                accepted.add("neo2fabric.gradle.wrapper")
                sdk.stageWrite(root, wrapperProps, updated)
            }
        }

        // 2. settings.gradle
        val newSettings = """pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
        maven {
            name = 'Fabric'
            url = 'https://maven.fabricmc.net/'
            content {
                includeGroupByRegex 'net\\.fabricmc.*'
                includeGroup 'fabric-loom'
                includeGroup 'io.github.llamalad7'
                includeGroup 'org.spongepowered'
                includeGroup 'org.cadixdev'
                includeGroup 'net.minecrell'
            }
        }
    }
}
rootProject.name = '$archivesName'
"""
        changes.add(
            Change(
                settingsFile,
                1,
                "Configure Fabric pluginManagement repository in settings.gradle",
                "settings.gradle (NeoForge)",
                "settings.gradle (Fabric Loom)",
                Confidence.HIGH,
                "neo2fabric.gradle.settings",
            )
        )
        accepted.add("neo2fabric.gradle.settings")
        sdk.stageWrite(root, settingsFile, newSettings)

        // 3. gradle.properties
        val propsFile = root.resolve("gradle.properties")
        val newProps = buildString {
            appendLine("org.gradle.jvmargs=-Xmx2G")
            appendLine("minecraft_version=1.21.1")
            appendLine("yarn_mappings=$targetYarn")
            appendLine("loader_version=$targetLoader")
            appendLine("fabric_version=$targetFabricApi")
            appendLine("maven_group=$modGroup")
            appendLine("archives_base_name=$archivesName")
            appendLine("mod_version=$modVersion")
        }
        changes.add(
            Change(
                propsFile,
                1,
                "Write Fabric 1.21.1 properties (Yarn, Loader, Fabric API) from pinned SDK lock",
                "gradle.properties (NeoForge)",
                "gradle.properties (Fabric 1.21.1)",
                Confidence.HIGH,
                "neo2fabric.gradle.properties",
            )
        )
        accepted.add("neo2fabric.gradle.properties")
        sdk.stageWrite(root, propsFile, newProps)

        // 4. build.gradle
        val hasMixins = info.mixinConfigs.isNotEmpty()
        val hasAw = transformers.any { at ->
            checkNotNull(at.bytes).decodeToString(throwOnInvalidSequence = true).lineSequence()
                .any { it.substringBefore('#').isNotBlank() }
        }
        val hasGameTests = info.allJavaFiles.any { jf ->
            runCatching { jf.readText().contains("@GameTestHolder") }.getOrDefault(false)
        }
        val loomBlock = buildString {
            if (hasAw || hasMixins || hasGameTests) {
                appendLine()
                appendLine("loom {")
                if (hasAw) {
                    appendLine("    accessWidenerPath = file(\"src/main/resources/$modId.accesswidener\")")
                }
                if (hasMixins) {
                    appendLine("    mixin {")
                    appendLine("        useLegacyMixinAp.set(true)")
                    appendLine("        defaultRefmapName.set(\"$modId-refmap.json\")")
                    appendLine("    }")
                }
                if (hasGameTests) {
                    appendLine("    runs {")
                    appendLine("        gametest {")
                    appendLine("            server()")
                    appendLine("            name \"Game Test\"")
                    appendLine("            vmArg \"-Dfabric-api.gametest\"")
                    appendLine("            vmArg \"-Dfabric-api.gametest.report-file=\${project.layout.buildDirectory.file('gametest-report.xml').get().asFile.absolutePath}\"")
                    appendLine("            runDir \"build/gametest-run\"")
                    appendLine("        }")
                    appendLine("    }")
                }
                appendLine("}")
            }
        }
        val extraGenRes = if (root.resolve("src/generated/resources").toFile().isDirectory) {
            "\nsourceSets.main.resources.srcDirs += 'src/generated/resources'\n" +
                "processResources {\n    exclude '.cache/**'\n    duplicatesStrategy = DuplicatesStrategy.EXCLUDE\n}\n"
        } else ""

        val newBuild = """plugins {
    id '$TARGET_LOOM_PLUGIN' version '$TARGET_LOOM_VERSION'
}

repositories {
    mavenCentral()
    maven { name = 'Mojang'; url = 'https://libraries.minecraft.net/' }$extraRepoLines
    withType(org.gradle.api.artifacts.repositories.MavenArtifactRepository).configureEach { repo ->
        if (repo.url?.host == 'maven.fabricmc.net') {
            repo.content {
                includeGroupByRegex 'net\\.fabricmc.*'
                includeGroup 'fabric-loom'
                includeGroup 'io.github.llamalad7'
                includeGroup 'org.spongepowered'
                includeGroup 'org.cadixdev'
                includeGroup 'net.minecrell'
            }
        }
    }
}

java.sourceCompatibility = JavaVersion.VERSION_21
java.targetCompatibility = JavaVersion.VERSION_21
group = project.maven_group
base { archivesName = project.archives_base_name }
version = project.mod_version$extraGenRes$loomBlock
dependencies {
    minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
    mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
    modImplementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
    modImplementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"$extraCompileDeps
}

tasks.withType(JavaCompile).configureEach {
    it.options.encoding = "UTF-8"
    it.options.release = 21
}
"""
        val outBuild = root.resolve("build.gradle")
        changes.add(
            Change(
                outBuild,
                1,
                "Convert NeoForge build script to Fabric Loom remap $TARGET_LOOM_VERSION (Java 21)",
                info.buildGradle?.fileName?.toString() ?: "build.gradle",
                "build.gradle ($TARGET_LOOM_PLUGIN:$TARGET_LOOM_VERSION)",
                Confidence.HIGH,
                "neo2fabric.gradle.build-script",
            )
        )
        accepted.add("neo2fabric.gradle.build-script")
        sdk.stageWrite(root, outBuild, newBuild)
        return sdk.finishPass(root, write, this, changes, notes, refusals, accepted, isFinalPass = false)
    }

    private fun extractUrlFromTokens(tokens: List<GradleDslToken>): String? {
        if (tokens.size == 1 && tokens[0].kind == GradleDslTokenKind.STRING && !tokens[0].hasInterpolation) {
            return tokens[0].unquotedLiteralOrNull(GradleDslDialect.GROOVY)?.trim()
        }
        if (tokens.size == 4 &&
            tokens[0].kind == GradleDslTokenKind.IDENTIFIER &&
            tokens[0].text == "uri" &&
            tokens[1].kind == GradleDslTokenKind.LPAREN &&
            tokens[2].kind == GradleDslTokenKind.STRING &&
            !tokens[2].hasInterpolation &&
            tokens[3].kind == GradleDslTokenKind.RPAREN
        ) {
            return tokens[2].unquotedLiteralOrNull(GradleDslDialect.GROOVY)?.trim()
        }
        return null
    }

    private fun extractExtraMavenUrls(buildText: String): List<String> {
        if (buildText.isBlank()) return emptyList()
        val doc = GradleDslParser.parse(buildText, GradleDslDialect.GROOVY)
        val urls = linkedSetOf<String>()
        val skipHosts = listOf(
            "maven.neoforged.net",
            "maven.fabricmc.net",
            "libraries.minecraft.net",
            "repo1.maven.org",
            "repo.maven.apache.org",
        )
        fun recordUrl(candidate: String?) {
            val u = candidate?.trim()?.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: return
            if (skipHosts.none { u.contains(it, ignoreCase = true) }) {
                urls.add(u)
            }
        }
        for (repoBlock in doc.blocks("repositories")) {
            for (stmt in repoBlock.statements) {
                if ((stmt.statementKind == GradleDslStatementKind.CALL ||
                        stmt.statementKind == GradleDslStatementKind.CALL_WITH_BLOCK) &&
                    stmt.callTarget == "maven"
                ) {
                    stmt.mapEntries.firstOrNull { it.key == "url" }?.valueLiteralOrNull?.let(::recordUrl)
                }
            }
            for (mavenBlock in repoBlock.childBlocks) {
                if (mavenBlock.name != "maven") continue
                for (stmt in mavenBlock.statements) {
                    val valueTokens = when {
                        stmt.statementKind == GradleDslStatementKind.ASSIGNMENT && stmt.assignmentTarget == "url" ->
                            stmt.assignmentValueSpan?.let { span ->
                                stmt.tokens.filter { it.startOffset >= span.startOffset && it.endOffset <= span.endOffset }
                            }
                        (stmt.statementKind == GradleDslStatementKind.CALL ||
                            stmt.statementKind == GradleDslStatementKind.CALL_WITH_BLOCK) &&
                            (stmt.callTarget == "url" || stmt.callTarget == "setUrl") ->
                            stmt.callArgumentsSpan?.let { span ->
                                stmt.tokens.filter { it.startOffset >= span.startOffset && it.endOffset <= span.endOffset }
                            }
                        else -> null
                    } ?: continue
                    recordUrl(extractUrlFromTokens(valueTokens))
                }
            }
        }
        return urls.toList()
    }

    private fun extractExtraJavaDeps(buildText: String, props: Map<String, String>): List<Pair<String, String>> {
        if (buildText.isBlank()) return emptyList()
        val doc = GradleDslParser.parse(buildText, GradleDslDialect.GROOVY)
        val out = linkedSetOf<Pair<String, String>>()
        val allowedConfigs = setOf("compileOnly", "implementation", "api", "annotationProcessor")
        val skipPrefixes = listOf(
            "net.neoforged:",
            "net.minecraftforge:",
            "com.mojang:",
            "org.projectlombok:",
            "com.google.code.findbugs:",
        )
        for (depsBlock in doc.blocks("dependencies")) {
            for (stmt in depsBlock.statements) {
                if (stmt.statementKind != GradleDslStatementKind.CALL &&
                    stmt.statementKind != GradleDslStatementKind.CALL_WITH_BLOCK
                ) continue
                val cfg = stmt.callTarget?.takeIf { it in allowedConfigs } ?: continue
                val argSpan = stmt.callArgumentsSpan ?: continue
                val argTokens = stmt.tokens.filter { it.startOffset >= argSpan.startOffset && it.endOffset <= argSpan.endOffset }
                if (argTokens.size != 1 || argTokens[0].kind != GradleDslTokenKind.STRING) continue
                val coord = NeoForgeToFabricProjectLayout.resolveGradleStringToken(argTokens[0], props)?.trim() ?: continue
                if (coord.contains('$')) continue
                val parts = coord.split(':')
                if (parts.size < 3 || parts[0].isBlank() || parts[1].isBlank() || parts[2].isBlank()) continue
                if (skipPrefixes.any { coord.startsWith(it, ignoreCase = true) }) continue
                out.add(cfg to coord)
            }
        }
        return out.toList()
    }
}
