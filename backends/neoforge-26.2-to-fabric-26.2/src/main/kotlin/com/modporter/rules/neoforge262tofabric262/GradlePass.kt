package com.modporter.rules.neoforge262tofabric262

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslToken
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.core.pipeline.GradleStringQuoteStyle
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

internal const val NEO_VERSION = "26.2.0.95"
internal const val LOADER = "0.19.5"
internal const val API = "0.161.0+26.2"
private const val LOOM = "1.17.21"
private const val WRAPPER = "gradle/wrapper/gradle-wrapper.properties"
private const val PROPS = "gradle.properties"

private fun validName(value: String, extra: String = "") = value.isNotEmpty() && value.all {
    it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "_.-" || it in extra
}

/** A closed grammar for a single MDG module. Every token must have an owner. */
internal class GradlePass(private val plan: Plan) {
    private lateinit var values: Map<String, String>

    fun properties(): Map<String, String> {
        plan.at(Rule.PROPERTIES, PROPS)
        values = assignments(plan.read(PROPS))
        val known = setOf("minecraft_version", "minecraft_version_range", "neo_version", "neo_version_range",
            "loader_version_range", "mod_id", "mod_name", "mod_version", "mod_group_id", "mod_license",
            "mod_authors", "mod_description", "org.gradle.jvmargs", "org.gradle.daemon", "org.gradle.parallel",
            "org.gradle.caching", "org.gradle.configuration-cache")
        require(values.keys.all { it in known }) { "Unknown or conflicting Gradle properties: ${values.keys - known}" }
        require(values["minecraft_version"] == "26.2" && values["neo_version"] == NEO_VERSION &&
            values["minecraft_version_range"] in listOf(null, "[26.2]") &&
            values["neo_version_range"] in listOf(null, "[$NEO_VERSION,)", "[$NEO_VERSION]") &&
            values["loader_version_range"] in listOf(null, "[1,)")) { "Unproven Minecraft, NeoForge or FML version" }
        val retired = setOf("neo_version", "neo_version_range", "loader_version_range", "minecraft_version_range")
        val retained = plan.read(PROPS).lines().filterNot { it.substringBefore('=').trim() in retired }
        plan.stage(PROPS, retained.joinToString("\n").trimEnd() +
            "\nloader_version=$LOADER\nfabric_version=$API\nloom_version=$LOOM\n",
            Rule.PROPERTIES, "Retarget pinned loader, API and Loom properties")
        return values
    }

    private fun assignments(text: String): Map<String, String> = buildMap {
        for (line in text.lines()) {
            if (line.isBlank() || line.trimStart().startsWith('#') || line.trimStart().startsWith('!')) continue
            val key = line.substringBefore('=').trim()
            val value = line.substringAfter('=').trim()
            require('=' in line && validName(key) && value.isNotEmpty() &&
                ('\\' !in line || key == "distributionUrl" && value.count { it == '\\' } == 1 &&
                    value.startsWith("https\\://")) && put(key, value) == null) {
                "Ambiguous, escaped or duplicate property $key"
            }
        }
    }

    fun retarget(mod: ModInfo) {
        fun exists(name: String) = Files.exists(plan.root.resolve(name), NOFOLLOW_LINKS)
        plan.at(Rule.BUILD, "build.gradle")
        val suffix = listOf(".gradle", ".gradle.kts").singleOrNull { exists("build$it") }
        require(suffix != null && listOf(".gradle", ".gradle.kts").filter { exists("settings$it") } == listOf(suffix)) {
            "Expected one matching build/settings DSL pair"
        }
        val settings = "settings$suffix"
        plan.at(Rule.BUILD, settings)
        val settingsDsl = Dsl(plan.read(settings), settings)
        val projectName = settingsDsl.settings()
        plan.stage(settings, settingsDsl.output("""
            pluginManagement {
                repositories {
                    maven { url = uri("https://maven.fabricmc.net/") }
                    gradlePluginPortal()
                    mavenCentral()
                }
            }
            rootProject.name = "$projectName"
        """.trimIndent()), Rule.BUILD, "Resolve the unobfuscated Loom plugin from Fabric Maven")

        val path = "build$suffix"
        plan.at(Rule.BUILD, path)
        val build = Dsl(plan.read(path), path)
        val declarations = build.module(mod, values)
        plan.stage(path, build.output("""
            plugins {
                id("${build.javaPlugin}")
                id("net.fabricmc.fabric-loom") version "$LOOM"
            }
            $declarations
            java.toolchain.languageVersion.set(JavaLanguageVersion.of(25))
            dependencies {
                minecraft("com.mojang:minecraft:26.2")
                implementation("net.fabricmc:fabric-loader:$LOADER")
                implementation("net.fabricmc.fabric-api:fabric-api:$API")
            }
        """.trimIndent()), Rule.BUILD, "Replace the verified MDG module with unobfuscated Loom")

        plan.at(Rule.WRAPPER, WRAPPER)
        val wrapper = assignments(plan.read(WRAPPER))
        val url = wrapper.getValue("distributionUrl").replace("\\:", ":")
        require(url == "https://services.gradle.org/distributions/gradle-9.2.1-bin.zip" &&
            wrapper["distributionSha256Sum"] in listOf(null, "72f44c9f8ebcb1af43838f45ee5c4aa9c5444898b3468ab3f4af7b6076c5bc3f")) {
            "Unknown source wrapper distribution or checksum"
        }
        val lines = plan.read(WRAPPER).lines().filterNot {
            it.substringBefore('=').trim() in setOf("distributionUrl", "distributionSha256Sum")
        }
        plan.stage(WRAPPER, lines.joinToString("\n").trimEnd() +
            "\ndistributionUrl=https\\://services.gradle.org/distributions/gradle-9.5.0-bin.zip\n" +
            "distributionSha256Sum=553c78f50dafcd54d65b9a444649057857469edf836431389695608536d6b746\n",
            Rule.WRAPPER, "Pin Gradle 9.5.0 and its distribution checksum")
    }
}

/** Route policy operates only on directly owned statements from the shared parser. */
private class Dsl(text: String, private val path: String) {
    private val dialect = GradleDslDialect.fromFileName(path)
    private val kotlin = dialect == GradleDslDialect.KOTLIN
    private val document = GradleDslParser.parse(text, dialect).requireBalanced()
    lateinit var javaPlugin: String
        private set

    init {
        // Never turn a template, escape, slashy string or closure parameter
        // into a different literal by printing it into another DSL context.
        for (token in document.tokens) {
            if (token.isTrivia) {
                require(token.kind != GradleDslTokenKind.BLOCK_COMMENT || "/*" !in token.text.drop(2))
                continue
            }
            when (token.kind) {
                GradleDslTokenKind.STRING -> literal(token)
                GradleDslTokenKind.IDENTIFIER, GradleDslTokenKind.NUMBER ->
                    require(validName(token.text) && '.' !in token.text && '-' !in token.text)
                GradleDslTokenKind.LBRACE, GradleDslTokenKind.RBRACE, GradleDslTokenKind.LPAREN,
                GradleDslTokenKind.RPAREN, GradleDslTokenKind.ASSIGN, GradleDslTokenKind.DOT,
                GradleDslTokenKind.NEWLINE -> Unit
                GradleDslTokenKind.SEMICOLON -> require(document.allStatements.none { statement ->
                    statement.tokens.any { it.endOffset <= token.startOffset } &&
                        statement.tokens.any { it.startOffset >= token.endOffset }
                })
                else -> error("Unsupported Gradle expression")
            }
        }
    }

    private fun literal(token: GradleDslToken): String {
        require(token.quoteStyle == GradleStringQuoteStyle.DOUBLE ||
            !kotlin && token.quoteStyle == GradleStringQuoteStyle.SINGLE)
        require(!token.hasInterpolation && token.text.none { it == '\\' || it == '$' || it == '\n' || it == '\r' })
        return requireNotNull(token.unquotedLiteralOrNull(dialect))
    }

    private fun GradleDslStatement.words() = tokens.map { it.text }

    private fun GradleDslStatement.block(name: String): List<GradleDslStatement> {
        val body = requireNotNull(trailingBlock)
        require(words() == listOf(name) && body.ownerChain == ownerChain + name && body.closureParameters.isEmpty())
        return body.statements
    }

    private fun GradleDslStatement.value(name: String): List<GradleDslToken> {
        require(assignmentTarget == name && trailingBlock == null &&
            tokens.takeWhile { it.kind != GradleDslTokenKind.ASSIGN }.joinToString("") { it.text } == name &&
            tokens.count { it.kind == GradleDslTokenKind.ASSIGN } == 1)
        val span = requireNotNull(assignmentValueSpan)
        return tokens.filter { it.startOffset >= span.startOffset && it.endOffset <= span.endOffset }
    }

    fun settings(): String {
        val top = document.topLevelStatements
        require(top.size in 1..2)
        if (top.size == 2) {
            val repos = top.first().block("pluginManagement").single().block("repositories")
            val seen = mutableSetOf<String>()
            for (repo in repos) {
                val name = repo.tokens.first().text
                require(seen.add(name))
                when (name) {
                    "gradlePluginPortal", "mavenCentral" -> require(repo.trailingBlock == null &&
                        repo.words() == listOf(name, "(", ")"))
                    "maven" -> {
                        val body = repo.block(name)
                        require(body.size in 1..2)
                        if (body.size == 2) require(literal(body.first().value("name").single()) == "NeoForged")
                        val url = body.last().value("url")
                        val token = if (url.size == 1 && !kotlin) url.single() else {
                            require(url.size == 4 && url[0].text == "uri" && url[1].text == "(" && url[3].text == ")")
                            url[2]
                        }
                        require(literal(token).removeSuffix("/") == "https://maven.neoforged.net/releases")
                    }
                    else -> error("Unsupported repository policy")
                }
            }
        }
        return literal(top.last().value("rootProject.name").single()).also { require(validName(it)) }
    }

    private fun plugins(statements: List<GradleDslStatement>) {
        val seen = mutableSetOf<String>()
        for (stmt in statements) {
            require(stmt.trailingBlock == null)
            val tokens = stmt.tokens
            val plugin: String
            val rest: List<GradleDslToken>
            when {
                kotlin && stmt.words() == listOf("java") -> {
                    plugin = "java"
                    rest = emptyList()
                }
                tokens.first().text == "id" && tokens[1].text == "(" -> {
                    require(tokens[3].text == ")")
                    plugin = literal(tokens[2])
                    rest = tokens.drop(4)
                }
                !kotlin && tokens.first().text == "id" -> {
                    plugin = literal(tokens[1])
                    rest = tokens.drop(2)
                }
                else -> error("Unsupported plugin declaration")
            }
            require(seen.add(plugin))
            when (plugin) {
                "java", "java-library" -> {
                    require(rest.isEmpty())
                    javaPlugin = plugin
                }
                "net.neoforged.moddev" -> require(rest.size == 2 && rest[0].text == "version" &&
                    literal(rest[1]) == "2.0.151")
                else -> error("Unsupported plugin")
            }
        }
        require("net.neoforged.moddev" in seen && seen.size == 2)
    }

    private fun neoForge(stmt: GradleDslStatement, mod: ModInfo) {
        val body = stmt.block("neoForge")
        require(body.size == 1 || !kotlin && body.size == 2)
        val version = body.first().value("version")
        require(!kotlin && version.map { it.text } == listOf("project", ".", "neo_version") ||
            version.size == 1 && literal(version.single()) == NEO_VERSION)
        if (body.size == 2) {
            val sourceSet = body.last().block("mods").single().block(mod.id).single()
            require(sourceSet.trailingBlock == null &&
                sourceSet.words() == listOf("sourceSet", "(", "sourceSets", ".", "main", ")"))
        }
    }

    fun module(mod: ModInfo, props: Map<String, String>): String {
        val top = document.topLevelStatements
        plugins(top.first().block("plugins"))
        val seen = mutableSetOf<String>()
        val declarations = mutableListOf<String>()
        for (stmt in top.drop(1)) {
            val name = stmt.tokens.first().text
            require(seen.add(name))
            when (name) {
                "group", "version" -> {
                    val key = if (name == "group") "mod_group_id" else "mod_version"
                    val rhs = stmt.value(name)
                    val value = if (!kotlin && rhs.map { it.text } == listOf("project", ".", key)) {
                        props.getValue(key)
                    } else literal(rhs.single())
                    require(validName(value, "+") && (name != "version" || value == mod.version))
                    declarations.add("$name = \"$value\"")
                }
                "java" -> {
                    val target = listOf("java", ".", "toolchain", ".", "languageVersion")
                    val release = listOf("JavaLanguageVersion", ".", "of", "(", "25", ")")
                    require(stmt.trailingBlock == null && (stmt.words() == target + "=" + release ||
                        stmt.words() == target + listOf(".", "set", "(") + release + ")"))
                }
                "neoForge" -> neoForge(stmt, mod)
                else -> error("Unsupported top-level Gradle declaration")
            }
        }
        require("neoForge" in seen && "version" in seen) { "Missing module version or ModDevGradle owner" }
        return declarations.joinToString("\n            ")
    }

    fun output(body: String): String {
        // The closed conversion replaces the whole script. Retain the original
        // comment tokens in order, with line breaks separating them from code.
        val comments = document.tokens.filter { it.isTrivia }.map { it.span.slice(document.source) }
        val result = comments.joinToString("") { it + "\n" } + body + "\n"
        val checked = GradleDslParser.parse(result, dialect).requireBalanced()
        require(checked.tokens.filter { it.isTrivia }.map { it.text } == comments)
        if (path.startsWith("settings.")) {
            require(checked.blocks("pluginManagement", "repositories", "maven").size == 1 &&
                checked.assignments(emptyList(), "rootProject.name").size == 1)
        } else {
            require(checked.blocks("plugins").single().statements.size == 2 &&
                checked.blocks("dependencies").single().statements.map { it.callTarget } ==
                    listOf("minecraft", "implementation", "implementation"))
        }
        return result
    }
}
