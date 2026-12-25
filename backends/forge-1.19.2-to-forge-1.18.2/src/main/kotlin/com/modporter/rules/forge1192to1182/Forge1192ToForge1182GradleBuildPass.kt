package com.modporter.rules.forge1192to1182

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Retargets Forge 1.19.2 Gradle builds, properties, wrapper, mods.toml, Mixin configs, and
 * AccessTransformers to Forge 1.18.2 (40.3.0, official Mojang mappings, Java 17, pinned
 * ForgeGradle 6.0.54, Gradle 8.8).
 */
internal class Forge1192ToForge1182GradleBuildPass(
    private val sdkContext: Forge1192BackportSdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.19.2 -> 1.18.2 Gradle, FML & AT build migration"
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
        const val TARGET_FORGE_GRADLE_VERSION = "6.0.54"
        const val TARGET_MIXIN_GRADLE_VERSION = "0.7.38"
        const val TARGET_GRADLE_DIST = "https\\://services.gradle.org/distributions/gradle-8.8-bin.zip"
        const val TARGET_GRADLE_SHA = "a4b4158601f8636cdeeab09bd76afb640030bb5b144aafe261a5e8af027dc612"
        private const val WRAPPER_PAYLOAD_RESOURCE = "/modporter/legacy-resolver/gradle/wrapper/gradle-wrapper.payload"

        const val RULE_GRADLE = "forge1192-1182.gradle-build"
        const val RULE_PROPERTIES = "forge1192-1182.gradle-properties"
        const val RULE_WRAPPER = "forge1192-1182.gradle-wrapper"
        const val RULE_MODS_TOML = "forge1192-1182.mods-toml"
        const val RULE_MIXIN_CONFIG = "forge1192-1182.mixin-config"
        const val RULE_ACCESS_TRANSFORMER = "forge1192-1182.access-transformer"

        internal fun remapJvmDescriptor(
            desc: String,
            mappings: Forge1192BackportMappings,
            targetIndex: Forge1192BackportSdkIndex?,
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
                errors = listOf("Forge 1.19.2 -> 1.18.2 requires --sdk-lock with named 1.19.2 and 1.18.2 SDK jars"),
                registeredRuleIds = registeredRuleIds,
            )
        }
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()

        if (Files.isRegularFile(project.resolve("build.gradle.kts")) &&
            !Files.isRegularFile(project.resolve("build.gradle"))
        ) {
            return PassResult(
                name,
                emptyList(),
                errors = listOf("Kotlin DSL build.gradle.kts is not yet supported on Forge 1.18.2 backport"),
                registeredRuleIds = registeredRuleIds,
            )
        }

        val forgeRoot = Forge1192BackportJavaLayout.forgeModuleRoot(project)
        val isMultiModule = forgeRoot != project
        val commonRoots = if (isMultiModule) Forge1192BackportJavaLayout.commonModuleRoots(project) else emptyList()
        val prunedPlatforms = if (isMultiModule) Forge1192BackportJavaLayout.nonForgePlatformSubprojects(project) else emptyList()
        val resourceRoots = Forge1192BackportJavaLayout.resourceRoots(project)
        val atPaths = discoverAccessTransformers(forgeRoot, resourceRoots)

        if (isMultiModule) {
            for (sp in Forge1192BackportJavaLayout.settingsSubprojects(project)) {
                val dir = Forge1192BackportJavaLayout.subprojectDir(project, sp)
                if (dir == forgeRoot || dir !in commonRoots) continue
                val subBuild = dir.resolve("build.gradle")
                if (!Files.isRegularFile(subBuild)) continue
                val subBefore = Files.readString(subBuild, UTF_8)
                val subAfter = rewritePropertiesAndCoords(subBefore)
                if (subAfter != subBefore) {
                    changes += Change(
                        project.relativize(subBuild), 1,
                        "Retarget common subproject build.gradle to Forge $TARGET_MC_VERSION",
                        "1.19.2", TARGET_MC_VERSION, Confidence.HIGH, RULE_GRADLE,
                    )
                    if (apply) Files.writeString(subBuild, subAfter, UTF_8)
                }
            }
            val rootBuildFile = project.resolve("build.gradle")
            if (Files.isRegularFile(rootBuildFile)) {
                val rootBefore = Files.readString(rootBuildFile, UTF_8)
                val rootAfter = rewriteBuildGradle(rootBefore)
                if (rootAfter != rootBefore) {
                    changes += Change(
                        Path.of("build.gradle"), 1,
                        "Retarget multi-module root build.gradle to Forge $TARGET_MC_VERSION / ForgeGradle $TARGET_FORGE_GRADLE_VERSION",
                        "1.19.2", TARGET_MC_VERSION, Confidence.HIGH, RULE_GRADLE,
                    )
                    if (apply) Files.writeString(rootBuildFile, rootAfter, UTF_8)
                }
            }
        }

        val buildFile = forgeRoot.resolve("build.gradle")
        if (Files.isRegularFile(buildFile)) {
            val buildRel = project.relativize(buildFile)
            val before = Files.readString(buildFile, UTF_8)
            val after = rewriteBuildGradle(before)
            if (after != before) {
                changes += Change(
                    buildRel, 1,
                    "Retarget ForgeGradle build to Forge $TARGET_MC_VERSION-$TARGET_FORGE_VERSION / ForgeGradle $TARGET_FORGE_GRADLE_VERSION / official mappings",
                    "1.19.2", "$TARGET_MC_VERSION-$TARGET_FORGE_VERSION", Confidence.HIGH, RULE_GRADLE,
                )
                if (apply) Files.writeString(buildFile, after, UTF_8)
            }
        }

        val settingsFile = project.resolve("settings.gradle")
        val settingsKtsFile = project.resolve("settings.gradle.kts")
        if (Files.isRegularFile(settingsFile)) {
            val before = Files.readString(settingsFile, UTF_8)
            val after = rewriteSettingsGradle(before, prunedPlatforms)
            if (after != before) {
                changes += Change(
                    Path.of("settings.gradle"), 1,
                    "Normalize settings.gradle pluginManagement for ForgeGradle $TARGET_FORGE_GRADLE_VERSION",
                    "settings.gradle", "ForgeGradle $TARGET_FORGE_GRADLE_VERSION", Confidence.HIGH, RULE_GRADLE,
                )
                if (apply) Files.writeString(settingsFile, after, UTF_8)
            }
        } else if (!Files.isRegularFile(settingsKtsFile)) {
            val generated = rewriteSettingsGradle("", prunedPlatforms)
            changes += Change(
                Path.of("settings.gradle"), 1,
                "Create minimal settings.gradle with ForgeGradle $TARGET_FORGE_GRADLE_VERSION pluginManagement repositories",
                "(missing)", "settings.gradle", Confidence.HIGH, RULE_GRADLE,
            )
            if (apply) Files.writeString(settingsFile, generated, UTF_8)
        }

        val propDirs = listOf(project, forgeRoot).distinct()
        for (dir in propDirs) {
            for (propsName in listOf("gradle.properties", "build.properties")) {
                val propsFile = dir.resolve(propsName)
                if (!Files.isRegularFile(propsFile)) continue
                val before = Files.readString(propsFile, UTF_8)
                val after = rewriteProperties(before)
                if (after != before) {
                    changes += Change(
                        project.relativize(propsFile), 1,
                        "Retarget $propsName Minecraft/Forge/mapping properties to $TARGET_MC_VERSION-$TARGET_FORGE_VERSION",
                        "1.19.2", TARGET_MC_VERSION, Confidence.HIGH, RULE_PROPERTIES,
                    )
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
                    changes += Change(
                        project.relativize(modsToml), 1,
                        "Retarget META-INF/mods.toml loader/minecraft/forge ranges for Forge $TARGET_MC_VERSION",
                        "1.19.2", TARGET_MC_VERSION, Confidence.HIGH, RULE_MODS_TOML,
                    )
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
                        changes += Change(
                            project.relativize(mixinFile), 1,
                            "Update Mixin configuration for Forge $TARGET_MC_VERSION / Java 17",
                            "mixin config", "JAVA_17 / 0.8.5", Confidence.HIGH, RULE_MIXIN_CONFIG,
                        )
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
                changes += Change(
                    project.relativize(atPath), 1,
                    "Retarget AccessTransformer class descriptors to Forge $TARGET_MC_VERSION",
                    "1.19.2 AT", "1.18.2 AT", Confidence.HIGH, RULE_ACCESS_TRANSFORMER,
                )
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

    private fun rewritePropertiesAndCoords(source: String): String {
        var text = source
        text = text.replace(Regex("""(\bminecraftVersion\s*=\s*['"])1\.19(?:\.[0-9]+)?(['"])"""), "${'$'}1$TARGET_MC_VERSION${'$'}2")
        text = text.replace(Regex("""(\bforgeVersion\s*=\s*['"])4[1-3]\.\d+\.\d+(['"])"""), "${'$'}1$TARGET_FORGE_VERSION${'$'}2")
        text = text.replace(Regex("""(\bversion\s*=\s*['"])1\.19(?:\.[0-9]+)?(-[^'"]+['"])"""), "${'$'}1$TARGET_MC_VERSION${'$'}2")
        text = text.replace(Regex("""(\bversion\s*=\s*['"][^'"]+-)1\.19(?:\.[0-9]+)?(['"])"""), "${'$'}1$TARGET_MC_VERSION${'$'}2")
        text = text.replace(Regex("""(\bmappingsChannel\s*=\s*['"])(?:official|parchment)(['"])"""), "${'$'}1official${'$'}2")
        text = text.replace(Regex("""(\bmappingsVersion\s*=\s*['"])[^'"]*1\.19[^'"]*(['"])"""), "${'$'}1$TARGET_MC_VERSION${'$'}2")
        text = text.replace(
            Regex("""(['"])net\.minecraftforge:forge:1\.19(?:\.[0-9]+)?-[0-9A-Za-z._-]+\1"""),
            "'net.minecraftforge:forge:$TARGET_MC_VERSION-$TARGET_FORGE_VERSION'",
        )
        return text
    }

    internal fun rewriteBuildGradle(source: String): String {
        var text = rewritePropertiesAndCoords(source)
        text = text.replace(
            Regex("""classpath(?:\s*\(\s*|\s+)(?:group\s*:\s*['"]net\.minecraftforge\.gradle['"]\s*,\s*name\s*:\s*['"]ForgeGradle['"]\s*,\s*version\s*:\s*['"][^'"]+['"](?:\s*,\s*changing\s*:\s*(?:true|false))?|['"]net\.minecraftforge\.gradle:ForgeGradle:[^'"]+['"](?:\s*,\s*changing\s*:\s*(?:true|false))?)[ \t]*\)?"""),
            "classpath 'net.minecraftforge.gradle:ForgeGradle:$TARGET_FORGE_GRADLE_VERSION'",
        )
        text = text.replace(
            Regex("""id\s*\(?\s*['"]net\.minecraftforge\.gradle['"]\s*\)?\s+version\s+['"][^'"]+['"]"""),
            "id 'net.minecraftforge.gradle' version '$TARGET_FORGE_GRADLE_VERSION'",
        )
        text = text.replace(
            Regex("""classpath(?:\s*\(\s*|\s+)(?:group\s*:\s*['"]org\.spongepowered['"]\s*,\s*name\s*:\s*['"]mixingradle['"]\s*,\s*version\s*:\s*['"][^'"]+['"](?:\s*,\s*changing\s*:\s*(?:true|false))?|['"]org\.spongepowered:mixingradle:[^'"]+['"](?:\s*,\s*changing\s*:\s*(?:true|false))?)[ \t]*\)?"""),
            "classpath 'org.spongepowered:mixingradle:$TARGET_MIXIN_GRADLE_VERSION'",
        )
        text = text.replace(
            Regex("""id\s*\(?\s*['"]org\.spongepowered\.mixin['"]\s*\)?\s+version\s+['"][^'"]+['"]"""),
            "id 'org.spongepowered.mixin' version '$TARGET_MIXIN_GRADLE_VERSION'",
        )
        val hasRemoteApplyScript = Regex("""(?m)^[ \t]*apply\s+from\s*:\s*['"]https?://""").containsMatchIn(text)
        text = text.replace(Regex("""(?m)^[ \t]*id\s*\(?\s*['"]org\.parchmentmc\.librarian\.forgegradle['"]\s*\)?(?:\s+version\s+['"][^'"]+['"])?[^\r\n]*\r?\n?"""), "")
        text = text.replace(Regex("""(?m)^[ \t]*apply\s+plugin\s*:\s*['"](?:org\.parchmentmc\.librarian\.forgegradle|maven)['"][^\r\n]*\r?\n?"""), "")
        text = text.replace(Regex("""(?m)^[ \t]*classpath\s+['"]org\.parchmentmc:librarian:[^'"]+['"][^\r\n]*\r?\n?"""), "")
        text = text.replace(Regex("""(?m)^[ \t]*classpath\s+[^\r\n]*\bgroup\s*:\s*['"]org\.parchmentmc['"][^\r\n]*\r?\n?"""), "")
        if (!hasRemoteApplyScript) {
            text = text.replace(Regex("""(?m)^[ \t]*id\s*\(?\s*['"](?:com\.matthewprenger\.cursegradle|net\.darkhax\.curseforgegradle|com\.modrinth\.minotaur)['"]\s*\)?(?:\s+version\s+['"][^'"]+['"])?[^\r\n]*\r?\n?"""), "")
            text = text.replace(Regex("""(?m)^[ \t]*apply\s+plugin\s*:\s*['"](?:com\.matthewprenger\.cursegradle|net\.darkhax\.curseforgegradle|com\.modrinth\.minotaur)['"][^\r\n]*\r?\n?"""), "")
            text = text.replace(Regex("""(?m)^[ \t]*apply\s+from\s*:\s*['"][^'"\r\n]*(?:curseforge|modrinth)\.gradle['"][^\r\n]*\r?\n?"""), "")
            text = text.replace(Regex("""(?m)^[ \t]*classpath\s+['"](?:gradle\.plugin\.com\.matthewprenger|net\.darkhax\.curseforgegradle|com\.modrinth\.minotaur):[^'"]+['"][^\r\n]*\r?\n?"""), "")
            text = text.replace(Regex("""(?m)^[ \t]*classpath\s+[^\r\n]*\bgroup\s*:\s*['"](?:gradle\.plugin\.com\.matthewprenger|net\.darkhax\.curseforgegradle|com\.modrinth\.minotaur)['"][^\r\n]*\r?\n?"""), "")
            text = stripTopLevelBlock(text, "modrinth")
            text = stripTopLevelBlock(text, "curseforge")
            text = text.replace(Regex("""(?m)^[ \t]*tasks\.(?:curseforge|modrinth)\b[^\r\n]*\r?\n?"""), "")
        }
        text = text.replace(Regex("""(?m)^[ \t]*jcenter\(\)[ \t]*\r?\n?"""), "")
        text = stripTopLevelBlock(text, "uploadArchives")
        text = text.replace(
            Regex("""(?m)^([ \t]*)classifier(?:\s*=\s*|\s+)(['"][^'"\r\n]*['"])[ \t]*(?=\r?$)"""),
            "${'$'}1archiveClassifier.set(${'$'}2)",
        )
        text = text.replace(Regex("""\bsetClassifier\("""), "archiveClassifier.set(")
        text = text.replace(Regex("""(?m)^([ \t]*)archiveName\s*=\s*([^\r\n]+)$""")) { m ->
            val indent = m.groupValues[1]
            val rhs = m.groupValues[2]
                .replace("\${baseName}", "\${archiveBaseName.get()}")
                .replace("\${extension}", "\${archiveExtension.get()}")
                .replace("\${version}", "\${archiveVersion.get()}")
            "${indent}archiveFileName = $rhs"
        }
        text = text.replace(
            Regex("""(?m)^([ \t]*)from\s+(configurations\.[A-Za-z_][A-Za-z0-9_]*\.collect\s*\{[^\r\n]+\})[ \t]*$"""),
            "${'$'}1from({ ${'$'}2 })",
        )
        text = text.replace(Regex("""(?m)^([ \t]*)archivesBaseName\s*=\s*([^\r\n]+)$"""), "${'$'}1base.archivesName = ${'$'}2")
        text = text.replace(
            Regex("""url(?:\s*=\s*|\s+)['"]https?://(?:files\.minecraftforge\.net/maven|maven\.minecraftforge\.net)/?['"]"""),
            "url = 'https://maven.minecraftforge.net/'",
        )
        text = text.replace(
            Regex("""\bmappings\s+channel\s*:\s*['"](?:official|parchment|sugarcane)['"]\s*,\s*version\s*:\s*(?:['"][^'"]*['"]|[A-Za-z_][A-Za-z0-9_.]*)"""),
            "mappings channel: 'official', version: '$TARGET_MC_VERSION'",
        )
        text = text.replace(
            Regex("""\bmappings\s+channel\s*:\s*[A-Za-z_][A-Za-z0-9_.]*\s*,\s*version\s*:\s*[A-Za-z_][A-Za-z0-9_.]*"""),
            "mappings channel: 'official', version: '$TARGET_MC_VERSION'",
        )
        if (Regex("""(?m)^[ \t]*id\s+['"]net\.minecraftforge\.gradle['"]\s+version\s+""").containsMatchIn(text)) {
            text = text.replace(
                Regex("""(?m)^[ \t]*classpath\s+['"]net\.minecraftforge\.gradle:ForgeGradle:[^'"]+['"][ \t]*\r?\n?"""),
                "",
            )
        }
        text = adaptConfigTimeResourceCopyTasks(text)
        return text
    }

    private fun adaptConfigTimeResourceCopyTasks(source: String): String {
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        var text = source
        val headerRegex = Regex("""(?m)^[ \t]*task\s+([A-Za-z_][A-Za-z0-9_]*)\s*\{""")
        val adaptedTasks = mutableListOf<String>()
        var searchFrom = 0
        while (searchFrom < text.length) {
            val m = headerRegex.find(text, searchFrom) ?: break
            val startIdx = m.range.first
            val openBrace = m.range.last
            var depth = 0
            var pos = openBrace
            var inSingle = false
            var inDouble = false
            var inLineComment = false
            var inBlockComment = false
            while (pos < text.length) {
                val c = text[pos]
                val next = text.getOrNull(pos + 1)
                when {
                    inLineComment -> if (c == '\n') inLineComment = false
                    inBlockComment -> if (c == '*' && next == '/') { inBlockComment = false; pos++ }
                    inSingle -> if (c == '\\') pos++ else if (c == '\'') inSingle = false
                    inDouble -> if (c == '\\') pos++ else if (c == '"') inDouble = false
                    c == '/' && next == '/' -> { inLineComment = true; pos++ }
                    c == '/' && next == '*' -> { inBlockComment = true; pos++ }
                    c == '\'' -> inSingle = true
                    c == '"' -> inDouble = true
                    c == '{' -> depth++
                    c == '}' -> {
                        depth--
                        if (depth == 0) {
                            pos++
                            break
                        }
                    }
                }
                pos++
            }
            if (depth != 0) break
            val closeBrace = pos - 1
            val taskName = m.groupValues[1]
            val body = text.substring(openBrace + 1, closeBrace)
            val isConfigCopy = Regex("""\bcopy\s*\{""").containsMatchIn(body) &&
                "processResources.destinationDir" in body &&
                !Regex("""\bdo(?:Last|First)\b""").containsMatchIn(body)
            if (!isConfigCopy) {
                searchFrom = closeBrace + 1
                continue
            }
            val cleanedBody = body
                .replace(Regex("""(?m)^[ \t]*outputs\.upToDateWhen\s*\{\s*false\s*\}[ \t]*\r?\n?"""), "")
                .trim('\r', '\n')
            val indent = text.substring(startIdx, openBrace).takeWhile { it == ' ' || it == '\t' }
            val header = text.substring(startIdx, openBrace + 1)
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
            text = text.substring(0, startIdx) + replacement + text.substring(closeBrace + 1)
            adaptedTasks += taskName
            searchFrom = startIdx + replacement.length
        }
        for (tn in adaptedTasks.distinct()) {
            if (!Regex("""\b(?:classes|jar)\.dependsOn\s*[( ]?\s*['"]?${Regex.escape(tn)}['"]?""").containsMatchIn(text)) {
                text += "${nl}classes.dependsOn '$tn'${nl}"
            }
        }
        return text
    }

    private fun stripTopLevelBlock(source: String, blockName: String): String {
        var text = source
        val headerRegex = Regex("""(?m)^[ \t]*${Regex.escape(blockName)}[ \t]*\{""")
        while (true) {
            val m = headerRegex.find(text) ?: break
            val startIdx = m.range.first
            var depth = 0
            var pos = m.range.last
            var inSingle = false
            var inDouble = false
            var inLineComment = false
            var inBlockComment = false
            while (pos < text.length) {
                val c = text[pos]
                val next = text.getOrNull(pos + 1)
                when {
                    inLineComment -> if (c == '\n') inLineComment = false
                    inBlockComment -> if (c == '*' && next == '/') { inBlockComment = false; pos++ }
                    inSingle -> if (c == '\\') pos++ else if (c == '\'') inSingle = false
                    inDouble -> if (c == '\\') pos++ else if (c == '"') inDouble = false
                    c == '/' && next == '/' -> { inLineComment = true; pos++ }
                    c == '/' && next == '*' -> { inBlockComment = true; pos++ }
                    c == '\'' -> inSingle = true
                    c == '"' -> inDouble = true
                    c == '{' -> depth++
                    c == '}' -> {
                        depth--
                        if (depth == 0) {
                            pos++
                            break
                        }
                    }
                }
                pos++
            }
            if (depth != 0) break
            while (pos < text.length && (text[pos] == ' ' || text[pos] == '\t' || text[pos] == '\r' || text[pos] == '\n')) {
                val wasNl = text[pos] == '\n'
                pos++
                if (wasNl) break
            }
            text = text.substring(0, startIdx) + text.substring(pos)
        }
        return text
    }

    private fun rewriteSettingsGradle(source: String, prunedPlatforms: List<String>): String {
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        var text = source.replace(
            Regex("""url(?:\s*=\s*|\s+)['"]https?://maven\.minecraftforge\.net/?['"]"""),
            "url = 'https://maven.minecraftforge.net/'",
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

    internal fun rewriteProperties(source: String): String {
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        val out = source.lineSequence().mapNotNull { line ->
            val m = Regex("""^([ \t]*)([A-Za-z0-9_.-]+)([ \t]*=[ \t]*)(.*)$""").matchEntire(line)
            if (m == null) return@mapNotNull line
            val (indent, key, eq, rawVal) = m.destructured
            val lower = key.lowercase()
            val trimmedVal = rawVal.trim()
            if (lower == "org.gradle.java.home" && "jdk-21" in trimmedVal.lowercase()) {
                return@mapNotNull null
            }
            val newVal = when {
                lower in setOf("minecraft_version", "mc_version", "minecraftversion", "mcversion", "minecraft_base_version") -> TARGET_MC_VERSION
                lower in setOf("minecraft_version_range", "mc_version_range", "minecraft_range", "mc_range") -> "[1.18.2,1.19)"
                lower in setOf("forge_version", "forgeversion") && Regex("""^1\.19(?:\.\d+)?-4[1-3]\.""").containsMatchIn(trimmedVal) ->
                    "$TARGET_MC_VERSION-$TARGET_FORGE_VERSION"
                lower in setOf("forge_version", "forgeversion") -> TARGET_FORGE_VERSION
                lower in setOf("forge_version_range", "loader_version_range", "forge_range", "loader_range", "forge_dependency", "forge_loader_range") -> "[40,)"
                lower == "fml" && Regex("""^4[1-3](?:\.|$)""").containsMatchIn(trimmedVal) -> "40"
                lower in setOf("forgegradle_version", "forge_gradle_version") -> TARGET_FORGE_GRADLE_VERSION
                lower in setOf("mixingradle_version", "mixin_gradle_version") -> TARGET_MIXIN_GRADLE_VERSION
                lower in setOf("mapping_channel", "mappings_channel", "mcp_channel") &&
                    trimmedVal in setOf("official", "parchment", "sugarcane") -> "official"
                lower in setOf("mapping_version", "mappings_version", "mcp_mappings", "mcp_mappings_version") && "1.19" in trimmedVal -> TARGET_MC_VERSION
                lower == "mod_version" && trimmedVal.startsWith("1.19.2-") -> "$TARGET_MC_VERSION-${trimmedVal.removePrefix("1.19.2-")}"
                lower == "mod_version" && trimmedVal.endsWith("-1.19.2") -> "${trimmedVal.removeSuffix("-1.19.2")}-$TARGET_MC_VERSION"
                trimmedVal == "1.19.2" && ("version" in lower || "mc" in lower) -> TARGET_MC_VERSION
                Regex("""^1\.19(?:\.\d+)?-4[1-3]\.""").containsMatchIn(trimmedVal) && "forge" in lower -> "$TARGET_MC_VERSION-$TARGET_FORGE_VERSION"
                Regex("""^4[1-3]\.""").containsMatchIn(trimmedVal) && "forge" in lower -> TARGET_FORGE_VERSION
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
                "distributionUrl=$TARGET_GRADLE_DIST",
            )
            after = if (Regex("""(?m)^distributionSha256Sum=""").containsMatchIn(after)) {
                after.replace(Regex("""(?m)^distributionSha256Sum=.*$"""), "distributionSha256Sum=$TARGET_GRADLE_SHA")
            } else {
                after.trimEnd() + "\ndistributionSha256Sum=$TARGET_GRADLE_SHA\n"
            }
            if (after != before) {
                changes += Change(
                    project.relativize(wrapperFile), 1,
                    "Pin Gradle wrapper to 8.8 with verified SHA-256",
                    "wrapper", "gradle-8.8-bin.zip", Confidence.HIGH, RULE_WRAPPER,
                )
                if (apply) Files.writeString(wrapperFile, after, UTF_8)
            }
        } else {
            changes += Change(
                project.relativize(wrapperFile), 1,
                "Create Gradle 8.8 wrapper properties", "", "gradle-8.8-bin.zip", Confidence.HIGH, RULE_WRAPPER,
            )
            if (apply) {
                Files.createDirectories(wrapperFile.parent)
                Files.writeString(wrapperFile, defaultProps, UTF_8)
            }
        }
        val wrapperJar = dir.resolve("gradle/wrapper/gradle-wrapper.jar")
        if (!Files.isRegularFile(wrapperJar)) {
            changes += Change(
                project.relativize(wrapperJar), 1,
                "Restore missing gradle-wrapper.jar", "", "gradle-wrapper.jar", Confidence.HIGH, RULE_WRAPPER,
            )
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
            Regex("""(?m)^([ \t]*loaderVersion[ \t]*=[ \t]*["'])\[4[1-3][^"'\r\n]*(["'])"""),
            "${'$'}1[40,)${'$'}2",
        )
        text = text.replace(
            Regex("""(?m)^([ \t]*versionRange[ \t]*=[ \t]*["'])\[1\.19(?:\.[0-9]+)?(?:\s*,\s*[^"'\r\n]*|\])(["'])"""),
            "${'$'}1[1.18.2,1.19)${'$'}2",
        )
        text = text.replace(
            Regex("""(?m)^([ \t]*versionRange[ \t]*=[ \t]*["'])\[4[1-3][^"'\r\n]*(["'])"""),
            "${'$'}1[40,)${'$'}2",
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
                    member
                } else {
                    val mName = member.substring(0, parenIdx)
                    val mDesc = remapJvmDescriptor(member.substring(parenIdx), mappings, targetIndex)
                    "$mName$mDesc"
                }
                val rebuilt = "$mod $mappedClass $remappedMember$commentPart"
                if (rebuilt == rawLine.trimEnd()) rawLine else rebuilt
            }
        }.joinToString(nl)
    }
}
