package com.modporter.rules.forge1182to1165

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslDocument
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslSpan
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslStatementKind
import com.modporter.core.pipeline.GradleDslTextEdit
import com.modporter.core.pipeline.GradleDslToken
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarFile

/**
 * Retargets Forge 1.18.2 Gradle builds (ForgeGradle 5/6, Java 17, official/parchment mappings)
 * to Forge 1.16.5 (36.2.42, Gradle 8.8, ForgeGradle [6.0,6.2), Java 8 toolchain, MCP snapshot 20210309-1.16.5).
 */
internal class Forge1182ToForge1165GradleBuildPass(
    private val sdkContext: Forge1182BackportSdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.18.2 -> 1.16.5 Gradle, FML & Mixin build backport"
    override val order = 10
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(
        RULE_GRADLE,
        RULE_PROPERTIES,
        RULE_WRAPPER,
        RULE_MODS_TOML,
        RULE_MIXIN_CONFIG,
    )

    companion object {
        const val TARGET_MC_VERSION = "1.16.5"
        const val TARGET_FORGE_VERSION = "36.2.42"
        const val TARGET_MCP_SNAPSHOT = "20210309-1.16.5"
        const val TARGET_GRADLE_DIST = "https\\://services.gradle.org/distributions/gradle-8.8-bin.zip"
        const val TARGET_GRADLE_SHA256 = "a4b4158601f8636cdeeab09bd76afb640030bb5b144aafe261a5e8af027dc612"
        const val RULE_GRADLE = "forge1182-1165.build.gradle-build"
        const val RULE_PROPERTIES = "forge1182-1165.build.gradle-properties"
        const val RULE_WRAPPER = "forge1182-1165.build.gradle-wrapper"
        const val RULE_MODS_TOML = "forge1182-1165.build.mods-toml"
        const val RULE_MIXIN_CONFIG = "forge1182-1165.build.mixin-config"

        private val ARCHIVE_PROP_MAP = mapOf(
            "classifier" to "archiveClassifier",
            "appendix" to "archiveAppendix",
            "baseName" to "archiveBaseName",
        )
        private val ARCHIVE_CONFLICT_IDENTIFIERS = setOf(
            "archiveFileName",
            "archiveName",
            "archiveAppendix",
            "archiveBaseName",
            "destinationDirectory",
            "destinationDir",
        )
        private val JAVA_TOOLCHAIN_IDENTIFIERS = setOf(
            "JavaLanguageVersion",
            "sourceCompatibility",
            "targetCompatibility",
        )
        private val FORGE_GRADLE_COORD_RE = Regex("""net\.minecraftforge\.gradle:ForgeGradle:[^'"]+""")
        private val FORGE_COORD_RE = Regex("""net\.minecraftforge:forge:1\.18(?:\.\d+)?-[0-9.]+""")
        private val JAVA_11_19_RE = Regex("""^1[1-9]$""")
        private val JAVA_VERSION_11_19_RE = Regex("""^JavaVersion\.VERSION_1[1-9]$""")
        private val GAME_VERSION_JAVA_RE = Regex("""^Java 1[1-9]$""")
        private val ARTIFACT_PAREN_HEADER_RE = Regex("""^artifact\s*\(""")
        private val MIXIN_CONFIG_NAME_RE = Regex("""^[\w./-]+\.json$""")
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        sdkContext.resetRunState()
        sdkContext.bind(project)
        val paths = ProjectPaths(project)
        if (sdkContext.sdkPair == null) {
            sdkContext.recordRefusal()
            return PassResult(
                name,
                emptyList(),
                errors = listOf("Forge 1.18.2 -> 1.16.5 requires --sdk-lock with named 1.18.2 and 1.16.5 SDK jars"),
                registeredRuleIds = registeredRuleIds,
            )
        }
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val pendingWrites = LinkedHashMap<Path, String>()

        if (Files.isRegularFile(paths.check(project.resolve("build.gradle.kts")))) {
            sdkContext.recordRefusal()
            return PassResult(
                name,
                emptyList(),
                errors = listOf("Kotlin DSL build.gradle.kts is not supported on ForgeGradle 4.1 / Forge 1.16.5"),
                registeredRuleIds = registeredRuleIds,
            )
        }

        val forgeRoot = Forge1182BackportJavaLayout.forgeModuleRoot(project)
        val buildFile = paths.check(forgeRoot.resolve("build.gradle"))
        if (Files.isRegularFile(buildFile)) {
            val before = sdkContext.readText(buildFile)
            val after = try {
                rewriteBuildGradle(before)
            } catch (e: IllegalArgumentException) {
                errors += "${project.relativize(buildFile)}: [NON_LOSSLESS_FEATURE] ${e.message}"
                before
            }
            if (after != before) {
                changes += Change(
                    project.relativize(buildFile),
                    1,
                    "Backport ForgeGradle build to Forge 1.16.5-$TARGET_FORGE_VERSION / MCP $TARGET_MCP_SNAPSHOT / Java 8",
                    "1.18.2",
                    "1.16.5-$TARGET_FORGE_VERSION",
                    Confidence.HIGH,
                    RULE_GRADLE,
                )
                pendingWrites[buildFile] = after
            }
        }

        val settingsFile = paths.check(project.resolve("settings.gradle"))
        if (Files.isRegularFile(settingsFile)) {
            val before = sdkContext.readText(settingsFile)
            val after = try {
                rewriteSettingsGradle(before)
            } catch (e: IllegalArgumentException) {
                errors += "${project.relativize(settingsFile)}: [NON_LOSSLESS_FEATURE] ${e.message}"
                before
            }
            if (after != before) {
                changes += Change(
                    project.relativize(settingsFile),
                    1,
                    "Update settings.gradle for Gradle 6.8.3 / ForgeGradle 4.1",
                    "ForgeGradle 6",
                    "ForgeGradle 4.1",
                    Confidence.HIGH,
                    RULE_GRADLE,
                )
                pendingWrites[settingsFile] = after
            }
        }

        for (dir in listOf(project, forgeRoot).distinct()) {
            val gradleSubdir = paths.check(dir.resolve("gradle"))
            if (Files.isDirectory(gradleSubdir)) {
                Files.list(gradleSubdir).use { stream ->
                    stream.filter { Files.isRegularFile(paths.check(it)) && it.fileName.toString().endsWith(".gradle") }
                        .sorted()
                        .forEach { helperScript ->
                            val before = sdkContext.readText(helperScript)
                            val after = try {
                                rewriteGradle8ArchiveProps(before)
                            } catch (e: IllegalArgumentException) {
                                errors += "${project.relativize(helperScript)}: [NON_LOSSLESS_FEATURE] ${e.message}"
                                before
                            }
                            if (after != before) {
                                changes += Change(
                                    project.relativize(helperScript),
                                    1,
                                    "Update Gradle 8 archive task properties in ${helperScript.fileName}",
                                    "classifier",
                                    "archiveClassifier",
                                    Confidence.HIGH,
                                    RULE_GRADLE,
                                )
                                pendingWrites[helperScript] = after
                            }
                        }
                }
            }
            for (propsName in listOf("gradle.properties", "build.properties")) {
                val propsFile = paths.check(dir.resolve(propsName))
                if (Files.isRegularFile(propsFile)) {
                    val before = sdkContext.readText(propsFile)
                    val after = rewriteProperties(before)
                    if (after != before) {
                        changes += Change(
                            project.relativize(propsFile),
                            1,
                            "Update $propsName Minecraft/Forge/mapping properties to 1.16.5",
                            "1.18.2",
                            "1.16.5",
                            Confidence.HIGH,
                            RULE_PROPERTIES,
                        )
                        pendingWrites[propsFile] = after
                    }
                }
            }
            val wrapperFile = paths.check(dir.resolve("gradle/wrapper/gradle-wrapper.properties"))
            if (Files.isRegularFile(wrapperFile)) {
                val before = sdkContext.readText(wrapperFile)
                val after = rewriteWrapperProperties(before)
                if (after != before) {
                    changes += Change(
                        project.relativize(wrapperFile),
                        1,
                        "Pin Gradle wrapper to 8.8 for ForgeGradle 6 + Java 8 toolchain",
                        "gradle-wrapper",
                        "gradle-8.8-bin.zip",
                        Confidence.HIGH,
                        RULE_WRAPPER,
                    )
                    pendingWrites[wrapperFile] = after
                }
            }
        }

        val roots = Forge1182BackportJavaLayout.resourceRoots(project)
        val declared = if (Files.isRegularFile(buildFile)) {
            try {
                declaredMixinConfigs(sdkContext.readText(buildFile))
            } catch (e: IllegalArgumentException) {
                errors += "${project.relativize(buildFile)}: [NON_LOSSLESS_FEATURE] ${e.message}"
                emptyList()
            }
        } else {
            emptyList()
        }
        for (resource in declared.distinct()) {
            val valid = resource.split('/').none { it.isEmpty() || it == "." || it == ".." }
            if (!valid || declared.count { it == resource } != 1 ||
                roots.count { Files.isRegularFile(paths.check(it.resolve(resource)), java.nio.file.LinkOption.NOFOLLOW_LINKS) } != 1
            ) {
                errors += "[AMBIGUOUS_TARGET] missing or ambiguous Mixin configuration '$resource'"
            }
        }
        val mixinVersions by lazy {
            val pair = sdkContext.sdkPair
            mixinVersion(listOf(pair.source) + pair.sourceClasspath) to mixinVersion(listOf(pair.target) + pair.targetClasspath)
        }
        for (root in roots) {
            val modsToml = paths.check(root.resolve("META-INF/mods.toml"))
            if (Files.isRegularFile(modsToml)) {
                val before = sdkContext.readText(modsToml)
                val after = rewriteModsToml(before)
                if (after != before) {
                    changes += Change(
                        project.relativize(modsToml),
                        1,
                        "Update META-INF/mods.toml loader/minecraft/forge version ranges for 1.16.5",
                        "1.18.2",
                        "1.16.5",
                        Confidence.HIGH,
                        RULE_MODS_TOML,
                    )
                    pendingWrites[modsToml] = after
                }
            }
            Files.walk(root).use { stream ->
                stream.filter {
                    Files.isRegularFile(paths.check(it)) && (
                        root.relativize(it).joinToString("/") in declared ||
                            it.fileName.toString().endsWith(".mixins.json") ||
                            (it.fileName.toString().startsWith("mixins.") && it.fileName.toString().endsWith(".json"))
                        )
                }.sorted().forEach { mixinFile ->
                    val before = sdkContext.readText(mixinFile)
                    val resource = root.relativize(mixinFile).joinToString("/")
                    val after = if (resource in declared) {
                        val rel = project.relativize(mixinFile)
                        try {
                            rewriteDeclaredMixinConfig(before, mixinVersions)
                        } catch (e: IllegalArgumentException) {
                            errors += "$rel: [NON_LOSSLESS_FEATURE] ${e.message}"
                            return@forEach
                        }
                    } else {
                        rewriteMixinConfig(before)
                    }
                    if (after != before) {
                        changes += Change(
                            project.relativize(mixinFile),
                            1,
                            "Backport Mixin configuration for Java 8 and the Forge 1.16.5 Mixin runtime",
                            "Source Mixin metadata",
                            "Target Mixin metadata",
                            Confidence.HIGH,
                            RULE_MIXIN_CONFIG,
                        )
                        pendingWrites[mixinFile] = after
                    }
                }
            }
        }

        val published = sdkContext.commitOrStage(pendingWrites, changes, apply, errors.isNotEmpty())
        return PassResult(name, published, errors, registeredRuleIds = registeredRuleIds)
    }

    internal fun rewriteBuildGradle(source: String): String {
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        val doc1 = GradleDslParser.parse(source, GradleDslDialect.GROOVY).requireBalanced()
        val edits = mutableListOf<GradleDslTextEdit>()
        val coveredSpans = mutableListOf<GradleDslSpan>()

        fun overlapsCovered(start: Int, end: Int): Boolean =
            coveredSpans.any { start < it.endOffset && end > it.startOffset }

        fun addEdit(start: Int, end: Int, replacement: String) {
            if (overlapsCovered(start, end)) return
            coveredSpans += GradleDslSpan(start, end)
            edits += GradleDslTextEdit(start, end, replacement)
        }

        // 1. Statement-level removals and whole-statement replacements (Parchment, options.release, mappings)
        for (stmt in doc1.allStatements) {
            if (isParchmentStatement(stmt)) {
                val span = fullLineSpan(source, stmt.startOffset, stmt.endOffset)
                addEdit(span.startOffset, span.endOffset, "")
                continue
            }
            if (isOptionsReleaseStatement(stmt)) {
                val span = fullLineSpan(source, stmt.startOffset, stmt.endOffset)
                addEdit(span.startOffset, span.endOffset, "")
                continue
            }
            if (isMappingsStatement(stmt)) {
                addEdit(stmt.startOffset, stmt.endOffset, "mappings channel: 'snapshot', version: '$TARGET_MCP_SNAPSHOT'")
                continue
            }
        }

        // 2. Targeted AST edits inside retained statements
        for (stmt in doc1.allStatements) {
            if (overlapsCovered(stmt.startOffset, stmt.endOffset)) continue

            // ForgeGradle plugin id 'net.minecraftforge.gradle' version '...' -> '[6.0,6.2)'
            if (stmt.ownerChain == listOf("plugins") && stmt.callTarget == "id" && firstStringArgLiteral(stmt) == "net.minecraftforge.gradle") {
                val versionSpan = stmt.clauseValueSpan("version")
                if (versionSpan != null) {
                    val raw = versionSpan.slice(source)
                    val quote = raw.firstOrNull()?.takeIf { it == '\'' || it == '"' } ?: '\''
                    addEdit(versionSpan.startOffset, versionSpan.endOffset, "${quote}[6.0,6.2)$quote")
                }
            }

            // ForgeGradle map-notation classpath: name: 'ForgeGradle', version: '...' -> '6.0.54'
            if (stmt.callTarget == "classpath") {
                val nameEntry = stmt.mapEntries.firstOrNull { it.key == "name" }
                val versionEntry = stmt.mapEntries.firstOrNull { it.key == "version" }
                if (nameEntry?.valueLiteralOrNull == "ForgeGradle" && versionEntry != null) {
                    val quote = versionEntry.valueRawText.firstOrNull()?.takeIf { it == '\'' || it == '"' } ?: '\''
                    addEdit(versionEntry.valueSpan.startOffset, versionEntry.valueSpan.endOffset, "${quote}6.0.54$quote")
                }
            }

            // sourceCompatibility / targetCompatibility = 11..19 or '11'..'19' -> '1.8'
            if (stmt.statementKind == GradleDslStatementKind.ASSIGNMENT &&
                stmt.assignmentTarget in setOf("sourceCompatibility", "targetCompatibility")
            ) {
                val valSpan = stmt.assignmentValueSpan
                if (valSpan != null) {
                    val valTokens = stmt.tokens.filter { it.startOffset >= valSpan.startOffset && it.endOffset <= valSpan.endOffset }
                    if (valTokens.size == 1) {
                        val tok = valTokens[0]
                        val rawVal = when (tok.kind) {
                            GradleDslTokenKind.NUMBER -> tok.text
                            GradleDslTokenKind.STRING -> tok.unquotedLiteralOrNull(GradleDslDialect.GROOVY)
                            else -> null
                        }
                        if (rawVal != null && JAVA_11_19_RE.matches(rawVal)) {
                            addEdit(valSpan.startOffset, valSpan.endOffset, "'1.8'")
                        }
                    }
                }
            }

            // addGameVersion 'Java 17' -> addGameVersion 'Java 8'
            if (stmt.statementKind == GradleDslStatementKind.CALL && stmt.callTarget == "addGameVersion") {
                val argsSpan = stmt.callArgumentsSpan
                if (argsSpan != null) {
                    val argTokens = stmt.tokens.filter { it.startOffset >= argsSpan.startOffset && it.endOffset <= argsSpan.endOffset }
                    if (argTokens.size == 1 && argTokens[0].kind == GradleDslTokenKind.STRING) {
                        val lit = argTokens[0].unquotedLiteralOrNull(GradleDslDialect.GROOVY)
                        if (lit != null && GAME_VERSION_JAVA_RE.matches(lit)) {
                            addEdit(argTokens[0].startOffset, argTokens[0].endOffset, "'Java 8'")
                        }
                    }
                }
            }
        }

        // 3. Qualified name rewrites (JavaVersion.VERSION_1x, ForgeGradle SignJar move, .archivePath)
        for (qn in doc1.allQualifiedNames) {
            if (overlapsCovered(qn.startOffset, qn.endOffset)) continue
            when {
                JAVA_VERSION_11_19_RE.matches(qn.name) ->
                    addEdit(qn.startOffset, qn.endOffset, "JavaVersion.VERSION_1_8")
                qn.name == "net.minecraftforge.gradle.common.task.SignJar" ->
                    addEdit(qn.startOffset, qn.endOffset, "net.minecraftforge.gradle.common.tasks.SignJar")
                qn.name.endsWith(".archivePath") -> {
                    val suffixStart = qn.endOffset - ".archivePath".length
                    addEdit(suffixStart, qn.endOffset, ".archiveFile.get().asFile")
                }
            }
        }

        // 4. Token-level rewrites (JavaLanguageVersion.of(11..19), ForgeGradle & Forge coordinates in string literals)
        val codeTokens = doc1.tokens.filterNot { it.isTrivia }
        for (i in codeTokens.indices) {
            val tok = codeTokens[i]
            if (overlapsCovered(tok.startOffset, tok.endOffset)) continue

            // JavaLanguageVersion.of(11..19) -> JavaLanguageVersion.of(8)
            if (tok.kind == GradleDslTokenKind.IDENTIFIER && tok.text == "JavaLanguageVersion" &&
                i + 5 < codeTokens.size &&
                codeTokens[i + 1].kind == GradleDslTokenKind.DOT &&
                codeTokens[i + 2].kind == GradleDslTokenKind.IDENTIFIER && codeTokens[i + 2].text == "of" &&
                codeTokens[i + 3].kind == GradleDslTokenKind.LPAREN &&
                codeTokens[i + 4].kind == GradleDslTokenKind.NUMBER && JAVA_11_19_RE.matches(codeTokens[i + 4].text) &&
                codeTokens[i + 5].kind == GradleDslTokenKind.RPAREN
            ) {
                val numTok = codeTokens[i + 4]
                addEdit(numTok.startOffset, numTok.endOffset, "8")
                continue
            }

            if (tok.kind == GradleDslTokenKind.STRING) {
                val fgMatch = FORGE_GRADLE_COORD_RE.find(tok.text)
                if (fgMatch != null) {
                    val start = tok.startOffset + fgMatch.range.first
                    val end = tok.startOffset + fgMatch.range.last + 1
                    addEdit(start, end, "net.minecraftforge.gradle:ForgeGradle:6.0.54")
                    continue
                }
                val forgeMatch = FORGE_COORD_RE.find(tok.text)
                if (forgeMatch != null) {
                    val start = tok.startOffset + forgeMatch.range.first
                    val end = tok.startOffset + forgeMatch.range.last + 1
                    addEdit(start, end, "net.minecraftforge:forge:$TARGET_MC_VERSION-$TARGET_FORGE_VERSION")
                }
            }
        }

        var text = GradleDslParser.applyEdits(source, edits)

        // 5. Gradle 8 archive task property renames via shared GradleDslParser
        text = rewriteGradle8ArchiveProps(text)

        // 6. Structural inspections & additions on the updated AST
        val doc2 = GradleDslParser.parse(text, GradleDslDialect.GROOVY).requireBalanced()
        val hasJavaToolchain = doc2.tokens.any {
            !it.isTrivia && it.kind == GradleDslTokenKind.IDENTIFIER && it.text in JAVA_TOOLCHAIN_IDENTIFIERS
        }
        val structuralEdits = mutableListOf<GradleDslTextEdit>()
        val additions = mutableListOf<String>()

        if (!hasJavaToolchain) {
            additions += "java.toolchain.languageVersion = JavaLanguageVersion.of(8)"
        }

        // Gradle 8 cannot have two reobfuscation tasks consume the same file.
        // Only a declared, unclassified Shadow distribution owns the primary name.
        // A convention leaves an explicitly configured ordinary archive untouched.
        if (needsShadowOrdinaryArchiveConvention(doc2, text)) {
            additions += "tasks.named('jar', Jar).configure { archiveClassifier.convention('dev') }"
        }

        // MixinGradle 0.7.38 on Gradle 8 requires an explicit Mixin annotationProcessor to emit refmaps
        val hasMixinPlugin = hasAppliedPlugin(doc2) { it == "org.spongepowered.mixin" }
        val hasMixinRefmap = doc2.calls(ownerChain = listOf("mixin"), target = "add").any { stmt ->
            stmt.qualifiedNames.any { it.name.startsWith("sourceSets.") }
        } || doc2.assignments(target = "ext.refMap").isNotEmpty()
        val hasMixinAp = doc2.calls(target = "annotationProcessor").any { stmt ->
            stmt.tokens.any { it.kind == GradleDslTokenKind.STRING && "org.spongepowered:mixin:" in it.text }
        }
        if (hasMixinPlugin && hasMixinRefmap && !hasMixinAp) {
            val mcDep = doc2.calls(ownerChain = listOf("dependencies"), target = "minecraft").firstOrNull { stmt ->
                stmt.tokens.any { it.kind == GradleDslTokenKind.STRING && "net.minecraftforge:forge:" in it.text }
            }
            if (mcDep != null) {
                val lineEnd = findLineEndOffset(text, mcDep.endOffset)
                structuralEdits += GradleDslTextEdit(
                    lineEnd,
                    lineEnd,
                    "${nl}    annotationProcessor 'org.spongepowered:mixin:0.8.5:processor'",
                )
            } else {
                additions += "dependencies { annotationProcessor 'org.spongepowered:mixin:0.8.5:processor' }"
            }
        }

        // Forward ports can remove CurseGradle while retaining its top-level doLast hook.
        // Register the action for existing and late tasks. A missing upload task remains unavailable.
        val hasCurseGradlePlugin = hasAppliedPlugin(doc2) { "cursegradle" in it.lowercase() }
        val hasCurseHelper = doc2.tokens.any {
            !it.isTrivia && it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "modporterCurseforgeDoLast"
        }
        if (!hasCurseGradlePlugin && !hasCurseHelper) {
            val uploadHooks = doc2.topLevelStatements.filter { isCurseforgeDoLastHook(it) }
            if (uploadHooks.isNotEmpty()) {
                for (hook in uploadHooks) {
                    val block = requireNotNull(hook.trailingBlock)
                    structuralEdits += GradleDslTextEdit(hook.startOffset, block.openBraceOffset, "modporterCurseforgeDoLast ")
                }
                additions += listOf(
                    "def modporterCurseforgeDoLast(Closure action) {",
                    "    tasks.matching { it.name == 'curseforge' }.configureEach { task -> task.doLast(action) }",
                    "    gradle.projectsEvaluated {",
                    "        if (!tasks.names.contains('curseforge')) logger.lifecycle('CurseForge upload unavailable: no curseforge task registered')",
                    "    }",
                    "}",
                ).joinToString(nl)
            }
        }

        // Gradle 8 strict task validation: if a Copy task writes into resources/main via processResources finalizedBy,
        // declare explicit dependsOn for all Jar tasks so Gradle 8 does not reject implicit output consumption.
        val copyTaskName = findResourcesMainCopyTaskName(doc2)
        if (copyTaskName != null &&
            hasTaskHookReferencing(doc2, "finalizedBy", copyTaskName) &&
            !hasTaskHookReferencing(doc2, "dependsOn", copyTaskName)
        ) {
            additions += "tasks.withType(Jar).configureEach { dependsOn('$copyTaskName') }"
        }

        if (structuralEdits.isNotEmpty()) {
            text = GradleDslParser.applyEdits(text, structuralEdits)
        }
        for (addition in additions) {
            text = text.trimEnd() + nl + nl + addition + nl
        }
        return text
    }

    internal fun rewriteGradle8ArchiveProps(source: String): String {
        val doc = GradleDslParser.parse(source, GradleDslDialect.GROOVY).requireBalanced()
        // Preserve `ext { ... }` properties and `artifact(x) { ... }` (MavenArtifact#classifier);
        // unparenthesized `artifact sourcesJar { ... }` configures the Jar task itself and requires `archiveClassifier` in Gradle 8.
        val skipSpans = doc.allBlocks
            .filter { block ->
                block.name == "ext" ||
                    (block.name == "artifact" && ARTIFACT_PAREN_HEADER_RE.containsMatchIn(block.qualifiedHeader))
            }
            .map { it.bodySpan }

        fun isInsideSkipSpan(offset: Int): Boolean =
            skipSpans.any { offset >= it.startOffset && offset < it.endOffset }

        val edits = mutableListOf<GradleDslTextEdit>()
        for (stmt in doc.allStatements) {
            if (isInsideSkipSpan(stmt.startOffset)) continue
            when (stmt.statementKind) {
                GradleDslStatementKind.ASSIGNMENT -> {
                    val replacement = ARCHIVE_PROP_MAP[stmt.assignmentTarget] ?: continue
                    val targetSpan = stmt.assignmentTargetSpan ?: continue
                    val valueSpan = stmt.assignmentValueSpan ?: continue
                    val valTokens = stmt.tokens.filter { it.startOffset >= valueSpan.startOffset && it.endOffset <= valueSpan.endOffset }
                    if (isSimpleArchiveValue(valTokens)) {
                        edits += GradleDslTextEdit(targetSpan.startOffset, targetSpan.endOffset, replacement)
                    }
                }
                GradleDslStatementKind.CALL -> {
                    val replacement = ARCHIVE_PROP_MAP[stmt.callTarget] ?: continue
                    val argsSpan = stmt.callArgumentsSpan ?: continue
                    val argTokens = stmt.tokens.filter { it.startOffset >= argsSpan.startOffset && it.endOffset <= argsSpan.endOffset }
                    if (isSimpleArchiveValue(argTokens)) {
                        edits += GradleDslTextEdit(stmt.startOffset, stmt.endOffset, "$replacement = ${argsSpan.slice(source)}")
                    }
                }
                else -> Unit
            }
        }
        return GradleDslParser.applyEdits(source, edits)
    }

    internal fun rewriteSettingsGradle(source: String): String {
        val doc = GradleDslParser.parse(source, GradleDslDialect.GROOVY).requireBalanced()
        val edits = doc.allStatements
            .filter { it.callTarget == "id" && firstStringArgLiteral(it) == "org.gradle.toolchains.foojay-resolver-convention" }
            .map { stmt ->
                val span = fullLineSpan(source, stmt.startOffset, stmt.endOffset)
                GradleDslTextEdit(span.startOffset, span.endOffset, "")
            }
        var text = GradleDslParser.applyEdits(source, edits)
        val hasPluginManagement = doc.blocks("pluginManagement").isNotEmpty()
        val hasForgeMaven = doc.tokens.any {
            !it.isTrivia && it.kind == GradleDslTokenKind.STRING && "maven.minecraftforge.net" in it.text
        }
        if (!hasPluginManagement && !hasForgeMaven) {
            val nl = if ("\r\n" in source) "\r\n" else "\n"
            text = listOf(
                "pluginManagement {",
                "    repositories {",
                "        gradlePluginPortal()",
                "        maven { url = 'https://maven.minecraftforge.net/' }",
                "    }",
                "}",
                "",
                text.trimStart(),
            ).joinToString(nl)
        }
        return text
    }

    internal fun rewriteProperties(source: String): String {
        var text = source
        text = text.replace(Regex("""(?mi)^((?:mod_)?minecraft_version\s*=\s*).*$""")) { "${it.groupValues[1]}$TARGET_MC_VERSION" }
        text = text.replace(Regex("""(?m)^((?:mc|minecraft)[Vv]ersion\s*=\s*).*$""")) { "${it.groupValues[1]}$TARGET_MC_VERSION" }
        text = text.replace(Regex("""(?mi)^(mc_version\s*=\s*).*$""")) { "${it.groupValues[1]}$TARGET_MC_VERSION" }
        text = text.replace(Regex("""(?mi)^(mc_version_range\s*=\s*).*$""")) { "${it.groupValues[1]}[1.16.5,1.17)" }
        text = text.replace(Regex("""(?mi)^(forge_version\s*=\s*)(.*)$""")) { m ->
            val oldVal = m.groupValues[2].trim()
            if (oldVal.startsWith("[")) m.value
            else if (oldVal.startsWith("net.minecraftforge:forge:")) "${m.groupValues[1]}net.minecraftforge:forge:$TARGET_MC_VERSION-$TARGET_FORGE_VERSION"
            else if (Regex("""^1\.1\d(?:\.\d+)?-""").containsMatchIn(oldVal)) "${m.groupValues[1]}$TARGET_MC_VERSION-$TARGET_FORGE_VERSION"
            else "${m.groupValues[1]}$TARGET_FORGE_VERSION"
        }
        text = text.replace(Regex("""(?m)^(forge[Vv]ersion\s*=\s*)(.*)$""")) { m ->
            val oldVal = m.groupValues[2].trim()
            if (oldVal.startsWith("[")) m.value
            else if (oldVal.startsWith("net.minecraftforge:forge:")) "${m.groupValues[1]}net.minecraftforge:forge:$TARGET_MC_VERSION-$TARGET_FORGE_VERSION"
            else if (Regex("""^1\.1\d(?:\.\d+)?-""").containsMatchIn(oldVal)) "${m.groupValues[1]}$TARGET_MC_VERSION-$TARGET_FORGE_VERSION"
            else "${m.groupValues[1]}$TARGET_FORGE_VERSION"
        }
        text = text.replace(Regex("""(?mi)^(mappings?_channel\s*=\s*).*$""")) { "${it.groupValues[1]}snapshot" }
        text = text.replace(Regex("""(?mi)^(mappings?_version\s*=\s*).*$""")) { "${it.groupValues[1]}$TARGET_MCP_SNAPSHOT" }
        text = text.replace(Regex("""(?m)^(mappings?[Cc]hannel\s*=\s*).*$""")) { "${it.groupValues[1]}snapshot" }
        text = text.replace(Regex("""(?m)^(mappings?[Vv]ersion\s*=\s*).*$""")) { "${it.groupValues[1]}$TARGET_MCP_SNAPSHOT" }
        text = text.replace(Regex("""(?mi)^((?:mod_)?minecraft_version_range\s*=\s*).*$""")) { "${it.groupValues[1]}[1.16.5,1.17)" }
        text = text.replace(Regex("""(?mi)^((?:mod_)?forge_version(?:_range)?\s*=\s*\[).*$""")) { "${it.groupValues[1]}36,)" }
        text = text.replace(Regex("""(?mi)^(forge_version_range\s*=\s*).*$""")) { "${it.groupValues[1]}[36,)" }
        text = text.replace(Regex("""(?mi)^((?:mod_)?loader_version(?:_range)?\s*=\s*).*$""")) { "${it.groupValues[1]}[36,)" }
        text = text.replace(Regex("""(?mi)^(java_version\s*=\s*).*$""")) { "${it.groupValues[1]}8" }
        text = text.replace(Regex("""(?m)^(javaVersion\s*=\s*).*$""")) { "${it.groupValues[1]}8" }
        return text
    }

    internal fun rewriteWrapperProperties(source: String): String {
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        var text = source.replace(
            Regex("""(?m)^distributionUrl=.*$"""),
            "distributionUrl=$TARGET_GRADLE_DIST",
        )
        text = if (Regex("""(?m)^distributionSha256Sum=.*$""").containsMatchIn(text)) {
            text.replace(
                Regex("""(?m)^distributionSha256Sum=.*$"""),
                "distributionSha256Sum=$TARGET_GRADLE_SHA256",
            )
        } else {
            text.trimEnd() + nl + "distributionSha256Sum=$TARGET_GRADLE_SHA256" + nl
        }
        return text
    }

    internal fun rewriteModsToml(source: String): String {
        var text = source
        text = text.replace(
            Regex("""(?m)^(\s*loaderVersion\s*=\s*["'])\[40,[^"']*[\)\]](["'])"""),
        ) { "${it.groupValues[1]}[36,)${it.groupValues[2]}" }
        text = text.replace(
            Regex("""(?m)^(\s*loaderVersion\s*=\s*["'])\[\d+,[^"']*[\)\]](["'])"""),
        ) { "${it.groupValues[1]}[36,)${it.groupValues[2]}" }
        // Update dependency blocks carefully by modId
        val lines = text.lines().toMutableList()
        var currentDepModId: String? = null
        val modIdRe = Regex("""^\s*modId\s*=\s*["']([^"']+)["']""")
        val rangeRe = Regex("""^(\s*versionRange\s*=\s*["'])[^"']+(["'])""")
        for (i in lines.indices) {
            val line = lines[i]
            val trimmed = line.trim()
            if (trimmed.startsWith("[[dependencies.")) {
                currentDepModId = null
                continue
            }
            if (trimmed.startsWith("[[")) {
                currentDepModId = null
                continue
            }
            modIdRe.find(line)?.let {
                currentDepModId = it.groupValues[1]
            }
            if (rangeRe.containsMatchIn(line)) {
                when (currentDepModId) {
                    "forge" -> lines[i] = rangeRe.replace(line) { "${it.groupValues[1]}[36,)${it.groupValues[2]}" }
                    "minecraft" -> lines[i] = rangeRe.replace(line) { "${it.groupValues[1]}[1.16.5,1.17)${it.groupValues[2]}" }
                }
            }
        }
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        text = lines.joinToString(nl)
        if (source.endsWith("\n") && !text.endsWith("\n")) text += nl
        return text
    }

    // Only literal MixinGradle declarations establish ownership of nonstandard resource names.
    internal fun declaredMixinConfigs(build: String): List<String> {
        val doc = GradleDslParser.parse(build, GradleDslDialect.GROOVY).requireBalanced()
        return doc.calls(ownerChain = listOf("mixin"), target = "config").mapNotNull { stmt ->
            val argsSpan = stmt.callArgumentsSpan ?: return@mapNotNull null
            val argTokens = stmt.tokens.filter { it.startOffset >= argsSpan.startOffset && it.endOffset <= argsSpan.endOffset }
            if (argTokens.size != 1 || argTokens[0].kind != GradleDslTokenKind.STRING) return@mapNotNull null
            val literal = argTokens[0].unquotedLiteralOrNull(GradleDslDialect.GROOVY) ?: return@mapNotNull null
            literal.takeIf { MIXIN_CONFIG_NAME_RE.matches(it) }
        }
    }

    private fun isParchmentStatement(stmt: GradleDslStatement): Boolean {
        if (stmt.ownerChain == listOf("plugins") && stmt.callTarget == "id" &&
            firstStringArgLiteral(stmt) == "org.parchmentmc.librarian.forgegradle"
        ) {
            return true
        }
        if (stmt.callTarget == "apply" &&
            stmt.mapEntries.any { it.key == "plugin" && it.valueLiteralOrNull == "org.parchmentmc.librarian.forgegradle" }
        ) {
            return true
        }
        if (stmt.callTarget == "classpath") {
            val hasCoord = stmt.tokens.any {
                it.kind == GradleDslTokenKind.STRING &&
                    it.unquotedLiteralOrNull(GradleDslDialect.GROOVY)?.startsWith("org.parchmentmc:librarian:") == true
            }
            val hasMapCoord = stmt.mapEntries.any { it.key == "group" && it.valueLiteralOrNull == "org.parchmentmc" } &&
                stmt.mapEntries.any { it.key == "name" && it.valueLiteralOrNull == "librarian" }
            if (hasCoord || hasMapCoord) return true
        }
        return false
    }

    private fun isOptionsReleaseStatement(stmt: GradleDslStatement): Boolean {
        if (stmt.statementKind == GradleDslStatementKind.ASSIGNMENT && stmt.assignmentTarget == "options.release") {
            val valSpan = stmt.assignmentValueSpan ?: return false
            val valTokens = stmt.tokens.filter { it.startOffset >= valSpan.startOffset && it.endOffset <= valSpan.endOffset }
            return valTokens.size == 1 && valTokens[0].kind == GradleDslTokenKind.NUMBER
        }
        if (stmt.statementKind == GradleDslStatementKind.CALL && stmt.callTarget == "options.release.set") {
            val argsSpan = stmt.callArgumentsSpan ?: return false
            val argTokens = stmt.tokens.filter { it.startOffset >= argsSpan.startOffset && it.endOffset <= argsSpan.endOffset }
            return argTokens.size == 1 && argTokens[0].kind == GradleDslTokenKind.NUMBER
        }
        return false
    }

    private fun isMappingsStatement(stmt: GradleDslStatement): Boolean {
        if (stmt.statementKind != GradleDslStatementKind.CALL || stmt.callTarget != "mappings") return false
        if (stmt.mapEntries.any { it.key == "channel" } && stmt.mapEntries.any { it.key == "version" }) return true
        val argsSpan = stmt.callArgumentsSpan ?: return false
        val argTokens = stmt.tokens.filter { it.startOffset >= argsSpan.startOffset && it.endOffset <= argsSpan.endOffset }
        return argTokens.size >= 3 && argTokens[0].kind == GradleDslTokenKind.STRING && argTokens[1].kind == GradleDslTokenKind.COMMA
    }

    private fun isSimpleArchiveValue(tokens: List<GradleDslToken>): Boolean {
        if (tokens.isEmpty()) return false
        if (tokens.size == 1 && tokens[0].kind == GradleDslTokenKind.STRING) return true
        if (tokens[0].kind != GradleDslTokenKind.IDENTIFIER) return false
        var expectDot = true
        for (i in 1 until tokens.size) {
            val kind = tokens[i].kind
            if (expectDot && kind != GradleDslTokenKind.DOT) return false
            if (!expectDot && kind != GradleDslTokenKind.IDENTIFIER) return false
            expectDot = !expectDot
        }
        return expectDot
    }

    private fun firstStringArgLiteral(stmt: GradleDslStatement): String? {
        val argsSpan = stmt.callArgumentsSpan ?: return null
        val firstString = stmt.tokens.firstOrNull {
            it.kind == GradleDslTokenKind.STRING && it.startOffset >= argsSpan.startOffset && it.endOffset <= argsSpan.endOffset
        } ?: return null
        return firstString.unquotedLiteralOrNull(GradleDslDialect.GROOVY)
    }

    private fun hasAppliedPlugin(doc: GradleDslDocument, predicate: (String) -> Boolean): Boolean {
        val viaPluginsBlock = doc.calls(ownerChain = listOf("plugins"), target = "id").any { stmt ->
            val pluginId = firstStringArgLiteral(stmt) ?: return@any false
            predicate(pluginId) && !stmt.hasClause(doc.source, "apply", "false")
        }
        if (viaPluginsBlock) return true
        return doc.calls(target = "apply").any { stmt ->
            stmt.mapEntries.any { entry ->
                entry.key == "plugin" && entry.valueLiteralOrNull?.let(predicate) == true
            }
        }
    }

    private fun needsShadowOrdinaryArchiveConvention(doc: GradleDslDocument, text: String): Boolean {
        if (!hasAppliedPlugin(doc) { it == "com.github.johnrengelman.shadow" }) return false
        val hasEmptyShadowClassifier = doc.assignments(ownerChain = listOf("shadowJar"), target = "archiveClassifier").any { stmt ->
            val valSpan = stmt.assignmentValueSpan ?: return@any false
            val valTokens = stmt.tokens.filter { it.startOffset >= valSpan.startOffset && it.endOffset <= valSpan.endOffset }
            valTokens.size == 1 && valTokens[0].kind == GradleDslTokenKind.STRING &&
                valTokens[0].unquotedLiteralOrNull(GradleDslDialect.GROOVY) == ""
        }
        if (!hasEmptyShadowClassifier) return false
        val hasShadowDistribution = doc.calls(ownerChain = listOf("artifacts"), target = "archives").any { stmt ->
            stmt.callArgumentsSpan?.slice(text)?.trim() == "shadowJar"
        }
        if (!hasShadowDistribution) return false
        val hasBuildDependsShadow = doc.calls(ownerChain = emptyList(), target = "build.dependsOn").any { stmt ->
            stmt.callArgumentsSpan?.slice(text)?.trim() == "shadowJar"
        }
        if (!hasBuildDependsShadow) return false
        if (doc.blocks("reobf", "shadowJar").isEmpty()) return false
        val hasRegularReobf = doc.calls(ownerChain = emptyList(), target = "jar.finalizedBy").any { stmt ->
            firstStringArgLiteral(stmt) == "reobfJar"
        }
        if (!hasRegularReobf) return false
        val archiveClassifierCount = doc.tokens.count {
            !it.isTrivia && it.kind == GradleDslTokenKind.IDENTIFIER && it.text == "archiveClassifier"
        }
        if (archiveClassifierCount != 1) return false
        return doc.tokens.none {
            !it.isTrivia && it.kind == GradleDslTokenKind.IDENTIFIER && it.text in ARCHIVE_CONFLICT_IDENTIFIERS
        }
    }

    private fun isCurseforgeDoLastHook(stmt: GradleDslStatement): Boolean {
        if (stmt.trailingBlock == null) return false
        val toks = stmt.tokens
        if (toks.size != 8) return false
        return toks[0].kind == GradleDslTokenKind.IDENTIFIER && toks[0].text == "tasks" &&
            toks[1].kind == GradleDslTokenKind.DOT &&
            toks[2].kind == GradleDslTokenKind.IDENTIFIER && toks[2].text == "getByName" &&
            toks[3].kind == GradleDslTokenKind.LPAREN &&
            toks[4].kind == GradleDslTokenKind.STRING && toks[4].unquotedLiteralOrNull(GradleDslDialect.GROOVY) == "curseforge" &&
            toks[5].kind == GradleDslTokenKind.RPAREN &&
            toks[6].kind == GradleDslTokenKind.DOT &&
            toks[7].kind == GradleDslTokenKind.IDENTIFIER && toks[7].text == "doLast"
    }

    private fun findResourcesMainCopyTaskName(doc: GradleDslDocument): String? {
        for (stmt in doc.allStatements) {
            val block = stmt.trailingBlock ?: continue
            val toks = stmt.tokens
            for (i in toks.indices) {
                if (i + 7 < toks.size &&
                    toks[i].kind == GradleDslTokenKind.IDENTIFIER && toks[i].text == "tasks" &&
                    toks[i + 1].kind == GradleDslTokenKind.DOT &&
                    toks[i + 2].kind == GradleDslTokenKind.IDENTIFIER && toks[i + 2].text == "register" &&
                    toks[i + 3].kind == GradleDslTokenKind.LPAREN &&
                    toks[i + 4].kind == GradleDslTokenKind.STRING &&
                    toks[i + 5].kind == GradleDslTokenKind.COMMA &&
                    toks[i + 6].kind == GradleDslTokenKind.IDENTIFIER && toks[i + 6].text == "Copy" &&
                    toks[i + 7].kind == GradleDslTokenKind.RPAREN
                ) {
                    val taskName = toks[i + 4].unquotedLiteralOrNull(GradleDslDialect.GROOVY) ?: continue
                    val writesResourcesMain = doc.tokens.any { tok ->
                        !tok.isTrivia &&
                            tok.kind == GradleDslTokenKind.STRING &&
                            tok.startOffset >= block.bodyStartOffset &&
                            tok.endOffset <= block.bodyEndOffset &&
                            "resources/main" in tok.text
                    }
                    if (writesResourcesMain) return taskName
                }
            }
        }
        return null
    }

    private fun hasTaskHookReferencing(doc: GradleDslDocument, hookName: String, taskName: String): Boolean =
        doc.calls(target = hookName).any { stmt ->
            val argsSpan = stmt.callArgumentsSpan ?: return@any false
            stmt.tokens.any { tok ->
                tok.startOffset >= argsSpan.startOffset && tok.endOffset <= argsSpan.endOffset && (
                    (tok.kind == GradleDslTokenKind.IDENTIFIER && tok.text == taskName) ||
                        (tok.kind == GradleDslTokenKind.STRING && tok.unquotedLiteralOrNull(GradleDslDialect.GROOVY) == taskName)
                    )
            }
        }

    private fun fullLineSpan(source: String, startOffset: Int, endOffset: Int): GradleDslSpan {
        var s = startOffset
        while (s > 0 && (source[s - 1] == ' ' || source[s - 1] == '\t')) s--
        var e = endOffset
        while (e < source.length && (source[e] == ' ' || source[e] == '\t')) e++
        if (e < source.length && source[e] == '\r') e++
        if (e < source.length && source[e] == '\n') e++
        return GradleDslSpan(s, e)
    }

    private fun findLineEndOffset(source: String, offset: Int): Int {
        var i = offset
        while (i < source.length && source[i] != '\n' && source[i] != '\r') i++
        return i
    }

    private fun mixinVersion(jars: List<Path>): String? = jars.mapNotNull { path ->
        JarFile(path.toFile(), false).use { jar ->
            if (jar.getEntry("org/spongepowered/asm/mixin/MixinEnvironment.class") == null) return@use null
            jar.manifest?.mainAttributes?.getValue("Implementation-Version")?.substringBefore('+').orEmpty()
        }
    }.singleOrNull()

    private fun rewriteDeclaredMixinConfig(source: String, versions: Pair<String?, String?>): String {
        val obj = Json.parseToJsonElement(source) as? JsonObject
            ?: throw IllegalArgumentException("Expected a Mixin configuration object")
        // Never collapse conflicting keys, including escaped spellings, when serializing the object.
        val keys = Regex(""""((?:[^"\\]|\\.)*)"\s*:""").findAll(source).map { it.groupValues[1] }.toList()
        require(keys.none { '\\' in it } && keys.distinct().size == keys.size) { "Ambiguous Mixin configuration keys" }
        require("parent" !in obj && "plugin" !in obj) { "Cannot verify inherited or plugin-defined Mixin requirements" }
        fun string(key: String): String? {
            val value = obj[key] ?: return null
            require(value is JsonPrimitive && value.isString) { "Invalid Mixin $key" }
            return value.content
        }
        val name = Regex("""[A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)*""")
        require(string("package")?.matches(name) == true) { "Missing or invalid Mixin package" }
        val lists = listOfNotNull(obj["mixins"], obj["client"], obj["server"])
        require(lists.all { list ->
            list is JsonArray && list.all { it is JsonPrimitive && it.isString && name.matches(it.content) }
        } && lists.any { it is JsonArray && it.isNotEmpty() }) { "Invalid or missing Mixin classes" }
        val level = string("compatibilityLevel")
        val minimum = string("minVersion")
        require(level == null || level == "JAVA_8" || level.matches(Regex("""JAVA_1[1-7]"""))) {
            "Unsupported Mixin compatibilityLevel $level"
        }
        require(minimum == null || minimum.matches(Regex("""0\.[78](?:\.[0-5])?"""))) {
            "Unsupported Mixin minVersion $minimum"
        }
        require(versions == ("0.8.5" to "0.8.4")) { "Cannot verify paired Mixin runtime versions" }
        val updated = obj.toMutableMap()
        if (level != null && level != "JAVA_8") updated["compatibilityLevel"] = JsonPrimitive("JAVA_8")
        // A missing floor is constrained to the actual locked runtime, never an assumed earlier API.
        if (minimum == null || minimum == versions.first) updated["minVersion"] = JsonPrimitive(versions.second)
        if (JsonObject(updated) == obj) return source
        val text = rewriteMixinConfig(source)
        val result = if (minimum == null) {
            text.replaceFirst("{", """{"minVersion": "${versions.second}",""")
        } else text
        require(Json.parseToJsonElement(result) == JsonObject(updated)) { "Ambiguous Mixin metadata rewrite" }
        return result
    }

    internal fun rewriteMixinConfig(source: String): String {
        var text = source.replace(
            Regex("""("compatibilityLevel"\s*:\s*")JAVA_1[1-9](")"""),
        ) { "${it.groupValues[1]}JAVA_8${it.groupValues[2]}" }
        // Forge 1.16.5 (36.2.42) ships Mixin 0.8.4; 1.18.2 configs declaring minVersion 0.8.5 fail to load on 1.16.5.
        text = text.replace(
            Regex("""("minVersion"\s*:\s*")0\.8\.5(")"""),
        ) { "${it.groupValues[1]}0.8.4${it.groupValues[2]}" }
        return text
    }
}
