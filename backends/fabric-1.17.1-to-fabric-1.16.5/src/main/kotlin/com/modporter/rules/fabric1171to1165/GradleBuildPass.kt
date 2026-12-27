package com.modporter.rules.fabric1171to1165

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslTextEdit
import com.modporter.core.pipeline.GradleDslToken
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.core.pipeline.GradleStringQuoteStyle

/** Deliberately closed Groovy grammar. Every executable statement has an owner. */
internal object GradleBuildPass {
    private const val LOOM = "1.8.13"
    private const val SHA = "31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26"
    private val groovy = GradleDslDialect.GROOVY

    private fun numericVersion(value: String) = '.' in value && value.split('.').all { part ->
        part.isNotEmpty() && part.all { it in '0'..'9' }
    }

    private fun GradleDslToken.literal() = requireNotNull(unquotedLiteralOrNull(groovy))

    private fun GradleDslToken.content(): String {
        require(kind == GradleDslTokenKind.STRING)
        return text.substring(1, text.lastIndex)
    }

    private fun GradleDslToken.replaceContent(value: String) =
        GradleDslTextEdit(startOffset + 1, endOffset - 1, value)

    private data class Coordinate(val config: String, val prefix: String, val property: String,
                                  val from: String, val to: String, val suffix: String = "")

    fun plan(plan: DeferredPlan, sdk: YarnBindings) {
        plan.at("gradle", "settings.gradle")
        val settings = mutableSetOf<String>()
        script(plan.read(), setOf("pluginManagement", "pluginManagement/repositories", "pluginManagement/repositories/maven")) { scope, stmt ->
            val tokens = stmt.tokens
            when (scope) {
                "" -> {
                    require(stmt.assignmentTarget == "rootProject.name" && tokens.size == 5 && settings.add("name"))
                    val name = tokens.last().literal()
                    require(name.isNotEmpty() && name.all { it.isLetterOrDigit() || it in "_.-" })
                }
                "pluginManagement/repositories" -> require(stmt.rawText in setOf("mavenCentral()", "gradlePluginPortal()"))
                "pluginManagement/repositories/maven" -> {
                    val key = tokens.dropLast(1).map { it.text }
                    val value = tokens.last().literal()
                    when (key) {
                        listOf("url"), listOf("url", "=") ->
                            require(value.removeSuffix("/") == "https://maven.fabricmc.net" && settings.add("fabric"))
                        listOf("name", "=") -> require(value == "Fabric")
                        else -> error("Unsupported Maven repository directive")
                    }
                }
                else -> error("Unsupported settings directive")
            }
            null
        }
        require("fabric" in settings) { "Expected the Fabric plugin repository" }

        plan.at("properties", "gradle.properties")
        val props = plan.read()
        val values = mutableMapOf<String, String>()
        properties(props) { key, value ->
            require(key in setOf("minecraft_version", "yarn_mappings", "loader_version", "fabric_version",
                "loom_version", "maven_group", "archives_base_name", "mod_version", "org.gradle.jvmargs",
                "org.gradle.parallel", "org.gradle.caching", "org.gradle.daemon")) { "Unreviewed Gradle property $key" }
            values[key] = value
            value
        }
        val updates = mutableMapOf<String, String>()
        val seen = mutableSetOf<String>()
        val coordinates = mutableListOf(
            Coordinate("minecraft", "com.mojang:minecraft:", "minecraft_version", "1.17.1", "1.16.5"),
            Coordinate("mappings", "net.fabricmc:yarn:", "yarn_mappings", sdk.source.yarn, sdk.target.yarn, ":v2"),
            Coordinate("modImplementation", "net.fabricmc:fabric-loader:", "loader_version", sdk.source.loader, sdk.target.loader)
        )
        if (sdk.source.api != null && sdk.target.api != null) {
            coordinates += Coordinate("modImplementation", "net.fabricmc.fabric-api:fabric-api:", "fabric_version",
                sdk.source.api, sdk.target.api)
        }
        plan.at("gradle", "build.gradle")
        val compile = "tasks.withType(JavaCompile).configureEach"
        val build = script(plan.read(), setOf("plugins", "repositories", "dependencies", "java", compile,
            "tasks.withType(JavaCompile)", "processResources", "processResources/filesMatching('fabric.mod.json')")) { scope, stmt ->
            fun once(key: String) = require(seen.add(key)) { "Duplicate $key" }
            val s = stmt.rawText
            val tokens = stmt.tokens
            when (scope) {
                "plugins" -> {
                    require(stmt.callTarget == "id" && tokens.size in setOf(2, 4))
                    val id = tokens[1].literal()
                    if (id == "maven-publish") {
                        require(tokens.size == 2)
                        once(id)
                        null
                    } else {
                        require(id == "fabric-loom" && tokens.size == 4 && tokens[2].text == "version")
                        once("loom")
                        val version = tokens.last()
                        if (version.content() in setOf("\${loom_version}", "\${project.loom_version}")) {
                            require(version.quoteStyle == GradleStringQuoteStyle.DOUBLE &&
                                numericVersion(values.getValue("loom_version").removeSuffix("-SNAPSHOT")))
                            updates["loom_version"] = LOOM
                            null
                        } else {
                            require(numericVersion(version.literal().removeSuffix("-SNAPSHOT"))) { "Unresolved Loom version" }
                            version.replaceContent(LOOM)
                        }
                    }
                }
                "dependencies" -> {
                    require(tokens.size == 2)
                    val argument = tokens.last()
                    val raw = argument.content()
                    val c = requireNotNull(coordinates.singleOrNull {
                        stmt.callTarget == it.config && raw.startsWith(it.prefix) && raw.endsWith(it.suffix)
                    }) { "Missing paired dependency or unsupported configuration" }
                    once(c.property)
                    val v = raw.removePrefix(c.prefix).removeSuffix(c.suffix)
                    if (v == c.from) {
                        argument.replaceContent(c.prefix + c.to + c.suffix)
                    } else {
                        require(argument.quoteStyle == GradleStringQuoteStyle.DOUBLE &&
                            v in setOf("\${project.${c.property}}", "\${${c.property}}") &&
                            values[c.property] == c.from) { "Unbound or mismatched ${c.property}" }
                        updates[c.property] = c.to
                        null
                    }
                }
                "", "java" -> {
                    val key = stmt.assignmentTarget.orEmpty().removePrefix("java.")
                    if (key == "sourceCompatibility" || key == "targetCompatibility") {
                        once(key)
                        val span = requireNotNull(stmt.assignmentValueSpan)
                        val value = s.substring(span.startOffset - stmt.startOffset, span.endOffset - stmt.startOffset)
                        require(value in setOf("JavaVersion.VERSION_16", "16", "'16'", "\"16\""))
                        GradleDslTextEdit(span.startOffset, span.endOffset, "JavaVersion.VERSION_1_8")
                    } else {
                        val property = mapOf("version" to "mod_version", "group" to "maven_group",
                            "archivesBaseName" to "archives_base_name").entries.singleOrNull {
                            s == "${it.key} = project.${it.value}"
                        }
                        require(scope.isEmpty() && property != null && property.value in values) { "Unsupported Gradle statement" }
                        once(property.key)
                        null
                    }
                }
                compile, "tasks.withType(JavaCompile)" -> {
                    val setting = tokens.map { it.text }.let {
                        if (it.take(2) == listOf("it", ".")) it.drop(2) else it
                    }
                    when (setting) {
                        listOf("options", ".", "release", "=", "16"),
                        listOf("options", ".", "release", ".", "set", "(", "16", ")") -> {
                            once("release")
                            val level = tokens.single { it.text == "16" }
                            GradleDslTextEdit(level.startOffset, level.endOffset, "8")
                        }
                        listOf("options", ".", "encoding", "=", "'UTF-8'"),
                        listOf("options", ".", "encoding", "=", "\"UTF-8\"") -> null
                        else -> error("Unreviewed JavaCompile setting")
                    }
                }
                "repositories" -> { require(s == "mavenCentral()"); null }
                "processResources" -> { require(s == "inputs.property 'version', project.version"); null }
                "processResources/filesMatching('fabric.mod.json')" -> {
                    require(s == "expand 'version': project.version")
                    null
                }
                else -> error("Unreviewed scope")
            }
        }
        require(seen.containsAll(listOf("loom", "minecraft_version", "yarn_mappings", "loader_version")))
        require(("sourceCompatibility" in seen) == ("targetCompatibility" in seen) &&
            ("release" in seen || "sourceCompatibility" in seen)) { "Missing explicit Java 16 compilation level" }
        for (key in listOf("minecraft_version", "yarn_mappings", "loader_version", "fabric_version", "loom_version")) {
            require(key !in values || key in updates) { "Unused or competing version property $key" }
        }
        require(("fabric_version" in seen) == (sdk.source.api != null) &&
            (sdk.source.api != null) == (sdk.target.api != null)) { "Fabric API differs between build and SDK pair" }
        plan.stage(build, "Retarget Loom, named dependencies and Java 8 compilation")
        plan.at("properties", "gradle.properties")
        plan.stage(properties(props) { key, old -> updates[key] ?: old }, "Retarget bound project properties")

        plan.at("wrapper", "gradle/wrapper/gradle-wrapper.properties")
        val hasWrapper = plan.exists()
        plan.at("wrapper", "gradle/wrapper/gradle-wrapper.jar")
        require(plan.exists() == hasWrapper) { "Incomplete Gradle wrapper" }
        plan.at("wrapper", "gradle/wrapper/gradle-wrapper.properties")
        if (hasWrapper) {
            val keys = mutableSetOf<String>()
            val result = properties(plan.read(), wrapper = true) { key, value ->
                keys += key
                when (key) {
                    "distributionUrl" -> {
                        val url = value.replaceFirst("https\\://", "https://")
                        val prefix = "https://services.gradle.org/distributions/gradle-"
                        require(url.startsWith(prefix) && url.endsWith("-bin.zip") &&
                            numericVersion(url.removePrefix(prefix).removeSuffix("-bin.zip")))
                        "https\\://services.gradle.org/distributions/gradle-8.10.2-bin.zip"
                    }
                    "distributionSha256Sum" -> SHA.also {
                        require(value.length == 64 && value.all { it in 'a'..'f' || it in '0'..'9' })
                    }
                    "distributionBase", "zipStoreBase" -> value.also { require(it == "GRADLE_USER_HOME") }
                    "distributionPath", "zipStorePath" -> value.also { require(it == "wrapper/dists") }
                    "networkTimeout" -> value.also { require(it.toInt() > 0) }
                    "validateDistributionUrl" -> value.also { require(it == "true") }
                    else -> error("Unknown Gradle wrapper property $key")
                }
            }
            require("distributionUrl" in keys)
            plan.stage(if ("distributionSha256Sum" in keys) result else
                result.trimEnd() + "\ndistributionSha256Sum=$SHA\n", "Pin Gradle 8.10.2 and distribution digest")
        }
    }

    private fun properties(text: String, wrapper: Boolean = false, transform: (String, String) -> String): String {
        val seen = mutableSetOf<String>()
        return text.split('\n').joinToString("\n") { line ->
            val s = line.trim()
            if (s.isEmpty() || s.startsWith("#") || s.startsWith("!")) return@joinToString line
            require('=' in s) { "Unsupported property syntax" }
            val key = s.substringBefore('=').trimEnd()
            val value = s.substringAfter('=').trimStart()
            require(key.isNotEmpty() && value.isNotEmpty() && value.none { it.isWhitespace() })
            require(seen.add(key) && ('\\' !in value || wrapper && key == "distributionUrl")) {
                "Duplicate or escaped property $key"
            }
            val start = line.indexOf(s) + s.length - value.length
            line.replaceRange(start, start + value.length, transform(key, value))
        }
    }

    private fun script(
        text: String, allowed: Set<String>, statement: (String, GradleDslStatement) -> GradleDslTextEdit?
    ): String {
        require('\r' !in text.replace("\r\n", "")) { "Ambiguous Gradle line ending" }
        fun scoped(source: String): List<Pair<String, GradleDslStatement>> {
            val doc = GradleDslParser.parse(source, groovy).requireBalanced()
            for (token in doc.tokens) {
                require(token.kind !in setOf(GradleDslTokenKind.ARROW, GradleDslTokenKind.UNKNOWN,
                    GradleDslTokenKind.BLOCK_COMMENT)) { "Unsupported Groovy syntax" }
                if (token.kind == GradleDslTokenKind.STRING) {
                    require(token.quoteStyle in setOf(GradleStringQuoteStyle.SINGLE, GradleStringQuoteStyle.DOUBLE) &&
                        token.text.none { it in "\\\r\n" }) { "Escaped or multiline Gradle literal" }
                }
            }
            val seen = mutableSetOf<String>()
            val leaves = mutableListOf<Pair<String, GradleDslStatement>>()
            fun visit(scope: String, statements: List<GradleDslStatement>) {
                for (stmt in statements) {
                    val block = stmt.trailingBlock
                    if (block == null) {
                        leaves.add(scope to stmt)
                    } else {
                        val header = block.qualifiedHeader
                        val path = if (scope.isEmpty()) header else "$scope/$header"
                        require('/' !in header && block.closureParameters.isEmpty() && path in allowed && seen.add(path)) {
                            "Unsupported or duplicate Gradle block"
                        }
                        visit(path, block.statements)
                    }
                }
            }
            visit("", doc.topLevelStatements)
            return leaves
        }

        val before = scoped(text)
        val edits = before.mapNotNull { (scope, stmt) -> statement(scope, stmt) }
        val result = GradleDslParser.applyEdits(text, edits)
        val after = scoped(result)
        require(before.size == after.size && before.zip(after).all { (a, b) ->
            a.first == b.first && a.second.statementKind == b.second.statementKind &&
                a.second.assignmentTarget == b.second.assignmentTarget && a.second.callTarget == b.second.callTarget
        }) { "Edited Gradle statements changed scope or binding" }
        return result
    }
}
