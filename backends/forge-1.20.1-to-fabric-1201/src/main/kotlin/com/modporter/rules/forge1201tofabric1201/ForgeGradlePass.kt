package com.modporter.rules.forge1201tofabric1201

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.routes.MigrationContext

internal data class BuildPlan(val id: String, val version: String, val files: Map<String, String>, val mixin: String? = null)

/** Deliberately small, whole-file Groovy grammar. Never discard the tail of an unknown block. */
internal object ForgeGradlePass {
    const val FABRIC = "0.92.6+1.20.1"
    const val LOADER = "0.16.10"

    private const val SETTINGS = "settings.gradle"
    private const val BUILD = "build.gradle"
    private const val PROPERTIES = "gradle.properties"
    private val PROPERTY_LINE = Regex("""([a-zA-Z0-9_.]+)=([^\r\n]+)""")
    private val PROJECT_NAME_LITERAL = Regex("'[A-Za-z0-9_-][A-Za-z0-9_.-]*'")
    private val FORGE_GRADLE_PATCH = Regex("""'6\.0\.\d+'""")
    private val MOD_ID_PATTERN = Regex("[a-z][a-z0-9_]{1,63}")
    private val MOD_VERSION_PATTERN = Regex("""\d+\.\d+\.\d+(?:-[A-Za-z0-9.]+)?""")
    private val MOD_GROUP_PATTERN = Regex("""[a-zA-Z_]\w*(?:\.[a-zA-Z_]\w*)+""")
    private val JVM_ARGS_PATTERN = Regex("-Xmx[1-9][0-9]*[GgMm]")
    private val RESERVED_MOD_IDS = setOf("minecraft", "forge", "fabricloader")
    private val ALLOWED_PROPERTIES = setOf("mod_id", "mod_version", "mod_group_id", "minecraft_version", "org.gradle.jvmargs")

    private fun fail(file: String, line: Int, reason: String): Nothing =
        throw RouteRefusal(GRADLE, file, line.coerceAtLeast(1), reason)

    private fun lineAt(text: String, offset: Int): Int {
        val limit = offset.coerceIn(0, text.length)
        var line = 1
        for (i in 0 until limit) if (text[i] == '\n') line++
        return line
    }

    private fun GradleDslStatement.line(text: String): Int = lineAt(text, startOffset)

    private fun script(file: String, text: String): List<GradleDslStatement> {
        val doc = GradleDslParser.parse(text, GradleDslDialect.GROOVY)
        doc.diagnostics.firstOrNull()?.let { diag ->
            fail(file, lineAt(text, diag.offset),
                "Malformed Gradle DSL syntax (${diag.kind.name.lowercase().replace('_', ' ')})")
        }
        doc.tokens.firstOrNull {
            it.isTrivia || it.text.any { ch -> ch == '\u0000' || ch == '\u2028' || ch == '\u2029' } ||
                it.kind in setOf(
                GradleDslTokenKind.SEMICOLON,
                GradleDslTokenKind.ARROW,
                GradleDslTokenKind.UNKNOWN
            )
        }?.let { bad ->
            val reason = when {
                bad.isTrivia -> "Unsupported Gradle comment"
                bad.kind == GradleDslTokenKind.ARROW -> "Unsupported Gradle closure parameter or arrow syntax"
                bad.kind == GradleDslTokenKind.SEMICOLON -> "Unsupported semicolon-separated Gradle statement"
                else -> "Unsupported Gradle token syntax"
            }
            fail(file, lineAt(text, bad.startOffset), reason)
        }
        return doc.topLevelStatements
    }

    private fun GradleDslStatement.block(file: String, text: String, name: String): List<GradleDslStatement> {
        val block = trailingBlock ?: fail(file, line(text), "Expected $name block")
        if (block.qualifiedHeader != name || block.ownerChain != ownerChain + name) {
            fail(file, lineAt(text, block.headerStartOffset), "Expected $name block header")
        }
        if (block.closureParameters.isNotEmpty()) {
            fail(file, lineAt(text, block.openBraceOffset), "Unsupported closure parameters in $name block")
        }
        return block.statements
    }

    private fun singleStatement(
        file: String,
        text: String,
        stmts: List<GradleDslStatement>,
        container: String,
        ownerLine: Int
    ): GradleDslStatement = when (stmts.size) {
        0 -> fail(file, ownerLine, "Expected a single statement in $container block, found none")
        1 -> stmts[0]
        else -> fail(file, stmts[1].line(text), "Expected a single statement in $container block, found ${stmts.size}")
    }

    private fun GradleDslStatement.words(file: String, text: String): List<String> {
        trailingBlock?.let { fail(file, lineAt(text, it.headerStartOffset), "Unexpected nested Gradle block") }
        return tokens.map { it.text }
    }

    private fun GradleDslStatement.plainWordsOrNull(): List<String>? =
        if (trailingBlock != null) null else tokens.map { it.text }

    private fun settings(text: String, fabric: Boolean): String {
        val top = script(SETTINGS, text)
        if (top.isEmpty()) {
            fail(SETTINGS, 1, "Expected pluginManagement block and rootProject.name assignment")
        }
        val pmStmt = top[0]
        val pmBody = pmStmt.block(SETTINGS, text, "pluginManagement")
        val reposStmt = singleStatement(SETTINGS, text, pmBody, "pluginManagement", pmStmt.line(text))
        val repos = reposStmt.block(SETTINGS, text, "repositories")
        val central = listOf("mavenCentral", "(", ")")
        val portal = listOf("gradlePluginPortal", "(", ")")
        if (fabric) {
            if (repos.size != 3) {
                val line = if (repos.size > 3) repos[3].line(text) else reposStmt.line(text)
                fail(SETTINGS, line, "Expected 3 repositories in Fabric pluginManagement.repositories, found ${repos.size}")
            }
            val mavenStmt = repos[0]
            val urlStmt = singleStatement(
                SETTINGS, text, mavenStmt.block(SETTINGS, text, "maven"),
                "pluginManagement.repositories.maven", mavenStmt.line(text)
            )
            if (urlStmt.words(SETTINGS, text) != listOf("url", "=", "'https://maven.fabricmc.net/'")) {
                fail(SETTINGS, urlStmt.line(text), "Expected Fabric Maven URL in pluginManagement.repositories.maven")
            }
            if (repos[1].words(SETTINGS, text) != portal) {
                fail(SETTINGS, repos[1].line(text), "Expected gradlePluginPortal() in pluginManagement.repositories")
            }
            if (repos[2].words(SETTINGS, text) != central) {
                fail(SETTINGS, repos[2].line(text), "Expected mavenCentral() in pluginManagement.repositories")
            }
        } else {
            if (repos.size !in 2..3) {
                val line = if (repos.size > 3) repos[3].line(text) else reposStmt.line(text)
                fail(SETTINGS, line, "Expected 2 or 3 repositories in pluginManagement.repositories, found ${repos.size}")
            }
            if (repos.size == 3) {
                val firstWords = repos[0].plainWordsOrNull()
                if (firstWords != central) {
                    if (firstWords == portal) {
                        fail(SETTINGS, repos[2].line(text), "Unsupported additional repository in pluginManagement.repositories")
                    }
                    fail(SETTINGS, repos[0].line(text), "Unsupported repository in pluginManagement.repositories")
                }
            }
            val portalStmt = repos[repos.size - 2]
            if (portalStmt.words(SETTINGS, text) != portal) {
                fail(SETTINGS, portalStmt.line(text), "Expected gradlePluginPortal() in pluginManagement.repositories")
            }
            val mavenStmt = repos.last()
            val urlStmt = singleStatement(
                SETTINGS, text, mavenStmt.block(SETTINGS, text, "maven"),
                "pluginManagement.repositories.maven", mavenStmt.line(text)
            )
            val url = urlStmt.words(SETTINGS, text)
            if (url.size != 3 || url.take(2) != listOf("url", "=") ||
                url.last() !in setOf("'https://maven.minecraftforge.net/'", "'https://maven.minecraftforge.net'")) {
                fail(SETTINGS, urlStmt.line(text), "Unsupported Maven repository URL in pluginManagement.repositories.maven")
            }
        }
        if (top.size < 2) {
            fail(SETTINGS, top.last().line(text), "Missing rootProject.name assignment")
        }
        if (top.size > 2) {
            val second = top[1].plainWordsOrNull()
            val isRootName = second != null && second.size == 5 && second.take(4) == listOf("rootProject", ".", "name", "=")
            val offending = if (isRootName) top[2] else top[1]
            fail(SETTINGS, offending.line(text),
                "Unsupported top-level statement in settings.gradle (expected 2 statements, found ${top.size})")
        }
        val nameStmt = top[1]
        if (nameStmt.trailingBlock != null) {
            fail(SETTINGS, nameStmt.line(text), "Expected rootProject.name assignment, found block statement")
        }
        val assignment = nameStmt.words(SETTINGS, text)
        if (assignment.size != 5 || assignment.take(4) != listOf("rootProject", ".", "name", "=")) {
            fail(SETTINGS, nameStmt.line(text), "Expected rootProject.name string assignment")
        }
        if (!assignment.last().matches(PROJECT_NAME_LITERAL)) {
            fail(SETTINGS, nameStmt.line(text), "Unsupported rootProject.name literal format")
        }
        return assignment.last().drop(1).dropLast(1)
    }

    private fun build(text: String, fabric: Boolean, mixin: String? = null): Boolean {
        val statements = script(BUILD, text)
        val top = if (mixin == null) statements else {
            val jar = statements.last().block(BUILD, text, "jar")
            val manifest = jar.single().block(BUILD, text, "manifest")
            if (manifest.single().words(BUILD, text) != listOf("attributes", "(", "'MixinConfigs'", ":", "'$mixin'", ")"))
                fail(BUILD, 1, "Unproven Mixin manifest")
            statements.dropLast(1)
        }
        if (top.size != 6) {
            when {
                top.isEmpty() -> fail(BUILD, 1, "Expected 6 top-level statements in build.gradle, found 0")
                top.size > 6 -> fail(BUILD, top[6].line(text),
                    "Unsupported top-level statement in build.gradle (expected 6 statements, found ${top.size})")
                else -> fail(BUILD, top.last().line(text),
                    "Incomplete build.gradle (expected 6 top-level statements, found ${top.size})")
            }
        }
        val pluginStmts = top[0].block(BUILD, text, "plugins")
        if (pluginStmts.size !in 1..2) {
            val line = if (pluginStmts.size > 2) pluginStmts[2].line(text) else top[0].line(text)
            fail(BUILD, line, "Expected 1 or 2 plugin declarations in plugins block, found ${pluginStmts.size}")
        }
        val plugins = pluginStmts.map { it.words(BUILD, text) }
        val library = plugins.first() == listOf("id", "'java-library'")
        if (plugins.size == 2 && !library && (fabric || plugins.first() != listOf("id", "'java'"))) {
            fail(BUILD, pluginStmts.first().line(text), "Unsupported auxiliary plugin in plugins block")
        }
        val plugin = plugins.last()
        val pluginLine = pluginStmts.last().line(text)
        if (fabric) {
            if (plugin != listOf("id", "'fabric-loom'", "version", "'1.8.13'")) {
                fail(BUILD, pluginLine, "Expected fabric-loom 1.8.13 plugin declaration")
            }
        } else {
            if (plugin.size != 4 || plugin.take(3) != listOf("id", "'net.minecraftforge.gradle'", "version") ||
                (plugin.last() != "'[6.0,6.2)'" && !plugin.last().matches(FORGE_GRADLE_PATCH))) {
                fail(BUILD, pluginLine, "Expected supported ForgeGradle 6.0 plugin declaration")
            }
        }
        val assignStmts = top.subList(1, 3)
        val assignments = assignStmts.map { it.words(BUILD, text) }
        val validMap = mapOf("version" to "mod_version", "group" to "mod_group_id")
        fun matchesKey(words: List<String>, key: String, prop: String) =
            words == listOf(key, "=", "project", ".", prop) || (!fabric && words == listOf(key, "=", prop))
        for ((key, property) in validMap) {
            val matching = assignments.indices.filter { matchesKey(assignments[it], key, property) }
            if (matching.size != 1) {
                val idx = when {
                    matching.size > 1 -> matching[1]
                    else -> assignments.indices.firstOrNull { i ->
                        validMap.none { (k, p) -> matchesKey(assignments[i], k, p) }
                    } ?: 0
                }
                fail(BUILD, assignStmts[idx].line(text), "Missing or ambiguous $key assignment in build.gradle")
            }
        }
        if (top[3].words(BUILD, text) != listOf(
                "java", ".", "toolchain", ".", "languageVersion", "=",
                "JavaLanguageVersion", ".", "of", "(", "17", ")"
            )) {
            fail(BUILD, top[3].line(text), "Expected Java 17 toolchain languageVersion assignment")
        }
        val depStmts = top[5].block(BUILD, text, "dependencies")
        val deps = depStmts.map { it.words(BUILD, text) }
        if (fabric) {
            val repoStmt = singleStatement(
                BUILD, text, top[4].block(BUILD, text, "repositories"),
                "repositories", top[4].line(text)
            )
            if (repoStmt.words(BUILD, text) != listOf("mavenCentral", "(", ")")) {
                fail(BUILD, repoStmt.line(text), "Expected mavenCentral() in repositories block")
            }
            val expected = listOf(
                listOf("minecraft", "\"com.mojang:minecraft:\${project.minecraft_version}\""),
                listOf("mappings", "\"net.fabricmc:yarn:\${project.yarn_mappings}:v2\""),
                listOf("modImplementation", "\"net.fabricmc:fabric-loader:\${project.loader_version}\""),
                listOf("modImplementation", "\"net.fabricmc.fabric-api:fabric-api:\${project.fabric_version}\"")
            )
            if (deps.size != expected.size) {
                val line = if (deps.size > expected.size) depStmts[expected.size].line(text) else top[5].line(text)
                fail(BUILD, line, "Expected 4 Fabric dependencies, found ${deps.size}")
            }
            for (i in expected.indices) {
                if (deps[i] != expected[i]) {
                    fail(BUILD, depStmts[i].line(text), "Unexpected Fabric dependency declaration")
                }
            }
        } else {
            val mapStmt = singleStatement(
                BUILD, text, top[4].block(BUILD, text, "minecraft"),
                "minecraft", top[4].line(text)
            )
            val mapping = mapStmt.words(BUILD, text)
            if (mapping.dropLast(1) != listOf("mappings", "channel", ":", "'official'", ",", "version", ":") ||
                mapping.last() !in setOf("minecraft_version", "'1.20.1'")) {
                fail(BUILD, mapStmt.line(text), "Expected official 1.20.1 mappings in minecraft block")
            }
            val forgeStmt = singleStatement(BUILD, text, depStmts, "dependencies", top[5].line(text))
            val forge = forgeStmt.words(BUILD, text)
            if (forge.size != 2 || forge[0] != "minecraft" || forge[1] !in setOf(
                    "\"net.minecraftforge:forge:\${minecraft_version}-\${forge_version}\"",
                    "\"net.minecraftforge:forge:1.20.1-47.4.0\""
                )) {
                fail(BUILD, forgeStmt.line(text), "Expected supported Forge 1.20.1-47.4.0 minecraft dependency")
            }
        }
        return library
    }

    internal fun verifyRendered(settingsText: String, buildText: String, project: String, library: Boolean) {
        if (settings(settingsText, true) != project || build(buildText, true) != library) {
            fail(BUILD, 1, "Rendered Loom scripts disagree with the source plan")
        }
    }

    private fun properties(file: String, text: String): Pair<MutableMap<String, String>, Map<String, Int>> {
        val result = linkedMapOf<String, String>()
        val lines = linkedMapOf<String, Int>()
        text.lineSequence().forEachIndexed { index, raw ->
            val lineNo = index + 1
            if (raw.isBlank() || raw.startsWith("#")) return@forEachIndexed
            val pair = PROPERTY_LINE.matchEntire(raw)
                ?: fail(file, lineNo, "Expected simple key=value property")
            val (key, value) = pair.destructured
            if (key in result) {
                fail(file, lineNo, "Duplicate property $key")
            }
            if (value.endsWith('\\') || value != value.trim()) {
                fail(file, lineNo, "Ambiguous property value for $key")
            }
            result[key] = value
            lines[key] = lineNo
        }
        return result to lines
    }

    fun plan(input: Map<String, String>, context: MigrationContext): BuildPlan {
        val target = context.target
        if (target.mappingMode != "yarn" || target.buildPlugin != "fabric-loom" ||
            target.buildPluginVersion != "1.8.13" || target.loaderVersion != LOADER ||
            target.gradleVersion != "8.10.2" || target.javaRelease != 17) {
            fail(BUILD, 1, "Unsupported Fabric 1.20.1 target profile")
        }
        val settingsSource = input[SETTINGS] ?: fail(SETTINGS, 1, "Missing settings.gradle")
        val buildSource = input[BUILD] ?: fail(BUILD, 1, "Missing build.gradle")
        val propsSource = input[PROPERTIES] ?: fail(PROPERTIES, 1, "Missing gradle.properties")
        val wrapperSource = input[WRAPPER] ?: fail(WRAPPER, 1, "Missing gradle-wrapper.properties")

        val project = settings(settingsSource, false)
        val mixin = input.keys.singleOrNull { it.endsWith(".mixins.json") }?.substringAfterLast('/')
        val library = build(buildSource, false, mixin)
        val (props, propLines) = properties(PROPERTIES, propsSource)
        val id = props["mod_id"] ?: fail(PROPERTIES, 1, "Missing required property mod_id")
        val version = props["mod_version"] ?: fail(PROPERTIES, 1, "Missing required property mod_version")
        val group = props["mod_group_id"] ?: fail(PROPERTIES, 1, "Missing required property mod_group_id")
        val mc = props["minecraft_version"] ?: fail(PROPERTIES, 1, "Missing required property minecraft_version")
        val forge = props.remove("forge_version") ?: fail(PROPERTIES, 1, "Missing required property forge_version")
        if (!id.matches(MOD_ID_PATTERN) || id in RESERVED_MOD_IDS) {
            fail(PROPERTIES, propLines.getValue("mod_id"), "Unsupported mod_id property value")
        }
        if (!version.matches(MOD_VERSION_PATTERN)) {
            fail(PROPERTIES, propLines.getValue("mod_version"), "Unsupported mod_version property value")
        }
        if (!group.matches(MOD_GROUP_PATTERN)) {
            fail(PROPERTIES, propLines.getValue("mod_group_id"), "Unsupported mod_group_id property value")
        }
        if (mc != "1.20.1") {
            fail(PROPERTIES, propLines.getValue("minecraft_version"), "Expected minecraft_version=1.20.1")
        }
        if (forge != "47.4.0") {
            fail(PROPERTIES, propLines.getValue("forge_version"), "Expected forge_version=47.4.0")
        }
        props.keys.firstOrNull { it !in ALLOWED_PROPERTIES }?.let { extra ->
            fail(PROPERTIES, propLines.getValue(extra), "Unsupported property $extra in gradle.properties")
        }
        props["org.gradle.jvmargs"]?.let { jvmArgs ->
            if (!jvmArgs.matches(JVM_ARGS_PATTERN)) {
                fail(PROPERTIES, propLines.getValue("org.gradle.jvmargs"), "Unsupported org.gradle.jvmargs property value")
            }
        }
        props["yarn_mappings"] = "1.20.1+build.10"
        props["loader_version"] = LOADER
        props["fabric_version"] = FABRIC

        val (wrapper, wrapperLines) = properties(WRAPPER, wrapperSource)
        val url = "https\\://services.gradle.org/distributions/gradle-8.8-bin.zip"
        val fixed = mapOf(
            "distributionBase" to "GRADLE_USER_HOME",
            "distributionPath" to "wrapper/dists",
            "zipStoreBase" to "GRADLE_USER_HOME",
            "zipStorePath" to "wrapper/dists",
            "validateDistributionUrl" to "true",
            "distributionSha256Sum" to context.source.gradleDistributionSha256
        )
        val distUrl = wrapper["distributionUrl"] ?: fail(WRAPPER, 1, "Missing required property distributionUrl")
        if (distUrl !in setOf(url, url.replace("\\:", ":"))) {
            fail(WRAPPER, wrapperLines.getValue("distributionUrl"),
                "Expected Gradle 8.8 distributionUrl in gradle-wrapper.properties")
        }
        for ((key, value) in wrapper) {
            when (key) {
                "distributionUrl" -> Unit
                "networkTimeout" -> if (value.toIntOrNull()?.let { it > 0 } != true) {
                    fail(WRAPPER, wrapperLines.getValue(key), "Invalid networkTimeout property in gradle-wrapper.properties")
                }
                else -> if (fixed[key] != value) {
                    val reason = if (key in fixed) {
                        "Unexpected value for $key in gradle-wrapper.properties"
                    } else {
                        "Unsupported property $key in gradle-wrapper.properties"
                    }
                    fail(WRAPPER, wrapperLines.getValue(key), reason)
                }
            }
        }
        wrapper["distributionUrl"] = url.replace("8.8-bin", "${target.gradleVersion}-bin")
        wrapper["distributionSha256Sum"] = target.gradleDistributionSha256
            ?: fail(WRAPPER, 1, "Missing target Gradle distribution SHA-256")

        val settingsText = """
            pluginManagement {
                repositories {
                    maven { url = 'https://maven.fabricmc.net/' }
                    gradlePluginPortal()
                    mavenCentral()
                }
            }
            rootProject.name = '$project'
        """.trimIndent()
        val javaPlugin = if (library) "    id 'java-library'\n" else ""
        val buildText = """
            plugins {
                id 'fabric-loom' version '${target.buildPluginVersion}'
            }
            version = project.mod_version
            group = project.mod_group_id
            java.toolchain.languageVersion = JavaLanguageVersion.of(17)

            repositories { mavenCentral() }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
                modImplementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                modImplementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
            }
        """.trimIndent().replace("plugins {\n", "plugins {\n$javaPlugin")
        verifyRendered(settingsText, buildText, project, library)
        fun lines(map: Map<String, String>) = map.entries.joinToString("\n", postfix = "\n") { "${it.key}=${it.value}" }
        return BuildPlan(
            id, version, mapOf(
                BUILD to "$buildText\n",
                SETTINGS to "$settingsText\n",
                PROPERTIES to lines(props),
                WRAPPER to lines(wrapper)
            ), mixin
        )
    }
}
