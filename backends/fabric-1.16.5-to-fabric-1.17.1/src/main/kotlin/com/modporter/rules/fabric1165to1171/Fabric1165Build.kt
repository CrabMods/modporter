package com.modporter.rules.fabric1165to1171

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslTextEdit
import com.modporter.core.pipeline.GradleDslToken
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.core.pipeline.GradleStringQuoteStyle

/** Only complete, reviewed Groovy statements in their owning block can be edited. */
internal class Fabric1165Build(private val plan: Fabric1165Plan) {
    private val seen = mutableSetOf<String>()
    private val inputs = Fabric1165Properties(plan)
    private lateinit var properties: Map<String, String>
    private val coordinates = mapOf(
        "minecraft" to ("com.mojang:minecraft:" to "minecraft_version"),
        "mappings" to ("net.fabricmc:yarn:" to "yarn_mappings"),
        "loader" to ("net.fabricmc:fabric-loader:" to "loader_version"),
        "api" to ("net.fabricmc.fabric-api:fabric-api:" to "fabric_version"),
    )

    fun plan() {
        for (file in plan.files) {
            require(!file.startsWith("buildSrc/") && !file.endsWith(".versions.toml") &&
                (!file.endsWith(".gradle.kts") && (!file.endsWith(".gradle") ||
                    file in setOf("build.gradle", "settings.gradle"))) &&
                (!file.endsWith("/gradle.properties")) &&
                (!file.endsWith(".java") || file.startsWith("src/main/java/")) &&
                !file.endsWith(".kt") && !file.endsWith(".scala") && !file.endsWith(".groovy") &&
                !(file.startsWith("src/") && (file.endsWith(".jar") || file.endsWith(".class")))) {
                "Unsupported build layout, source set or version catalog: $file"
            }
        }
        script("settings.gradle", true)
        properties = inputs.dependencies()
        script("build.gradle", false)
        for (required in listOf("plugins", "loom", "dependencies", "minecraft", "loader", "mappings")) {
            require(required in seen) { "Missing $required declaration" }
        }
        val compat = listOf("sourceCompatibility", "targetCompatibility").count { it in seen }
        require(compat == 2 || (compat == 0 && "release" in seen)) { "Missing or partial Java 8 release contract" }
        require(("api" in seen) == ("fabric_version" in properties)) { "Unbound Fabric API version" }
        inputs.wrapper()
    }

    private fun once(key: String) {
        require(seen.add(key)) { "Repeated or conflicting $key" }
    }

    private fun script(file: String, settings: Boolean) {
        val text = plan.read(file)
        val dialect = GradleDslDialect.fromFileName(file)
        require(dialect == GradleDslDialect.GROOVY)
        val document = GradleDslParser.parse(text, dialect).requireBalanced()
        for (token in document.tokens) {
            when (token.kind) {
                GradleDslTokenKind.BLOCK_COMMENT, GradleDslTokenKind.ARROW,
                GradleDslTokenKind.UNKNOWN -> error("Unsupported Groovy syntax")
                GradleDslTokenKind.STRING -> require(
                    token.quoteStyle in setOf(GradleStringQuoteStyle.SINGLE, GradleStringQuoteStyle.DOUBLE) &&
                        token.text.none { it in "\\\r\n" }
                ) { "Complex Gradle string" }
                else -> Unit
            }
        }
        val allowed = if (settings) setOf("pluginManagement", "pluginManagement/repositories",
            "pluginManagement/repositories/maven") else setOf("plugins", "dependencies", "java",
            "repositories", "repositories/maven", "tasks.withType(JavaCompile).configureEach",
            "tasks.withType(JavaCompile)")
        val edits = mutableListOf<GradleDslTextEdit>()
        fun visit(statements: List<GradleDslStatement>, scope: String) {
            for (statement in statements) {
                val block = statement.trailingBlock
                if (block != null) {
                    val name = block.qualifiedHeader
                    val path = if (scope.isEmpty()) name else "$scope/$name"
                    require('/' !in name && path in allowed && block.closureParameters.isEmpty() &&
                        text.substring(block.headerStartOffset, block.openBraceOffset).trim() == name) {
                        "Unreviewed Gradle block"
                    }
                    once(path)
                    visit(block.statements, path)
                } else {
                    require(statement.rawText.none { it in "\r\n" }) { "Unsupported statement continuation" }
                    line(scope, statement, settings)?.let { edits += it }
                }
            }
        }
        visit(document.topLevelStatements, "")
        if (settings) {
            require("fabricRepository" in seen && edits.isEmpty()) { "Missing Fabric Loom plugin repository" }
            return
        }
        val output = GradleDslParser.applyEdits(text, edits)
        val target = GradleDslParser.parse(output, dialect).requireBalanced()
        // A replacement must retain statement boundaries, owners and every unedited token.
        fun projection(statement: GradleDslStatement, applyEdits: Boolean): Pair<List<String>, String> {
            val body = statement.trailingBlock?.qualifiedHeader ?: if (applyEdits) {
                val edit = edits.singleOrNull { it.startOffset >= statement.startOffset && it.endOffset <= statement.endOffset }
                if (edit == null) statement.rawText else statement.rawText.replaceRange(
                    edit.startOffset - statement.startOffset, edit.endOffset - statement.startOffset, edit.replacement)
            } else statement.rawText
            return statement.ownerChain to body
        }
        require(document.allStatements.map { projection(it, true) } == target.allStatements.map { projection(it, false) })
        plan.edit(file, output, "Retarget Fabric Loom and Java 8 compilation to Java 16")
    }

    private fun literal(token: GradleDslToken): String =
        requireNotNull(token.unquotedLiteralOrNull(GradleDslDialect.GROOVY)) { "Expected a literal string" }

    private fun name(value: String) = value.isNotEmpty() &&
        value.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "_.-" }

    private fun line(scope: String, statement: GradleDslStatement, settings: Boolean): GradleDslTextEdit? {
        val tokens = statement.tokens
        val words = tokens.map { it.text }
        val code = statement.rawText
        val key = statement.assignmentTarget
        fun separatedArguments() = tokens.zipWithNext().all { (left, right) -> left.endOffset < right.startOffset }
        if (scope.endsWith("repositories") && code in setOf("gradlePluginPortal()", "mavenCentral()")) return null
        if (scope.endsWith("repositories/maven")) {
            if (key == "name" && words.size == 3 && name(literal(tokens.last()))) return null
            val url = if (settings) "https://maven.fabricmc.net" else "https://libraries.minecraft.net"
            require((words.dropLast(1) == listOf("url", "=") ||
                (words.dropLast(1) == listOf("url") && separatedArguments())) &&
                literal(tokens.last()) in setOf(url, "$url/"))
            once(if (settings) "fabricRepository" else "mojangRepository")
            return null
        }
        if (settings) {
            require(scope.isEmpty() && key == "rootProject.name" && words.size == 5 && name(literal(tokens.last())))
            once("rootProject.name")
            return null
        }
        if (scope == "plugins") {
            require(words.first() == "id" && words.size in setOf(2, 4) && separatedArguments()) {
                "Unsupported plugin declaration"
            }
            val plugin = literal(tokens[1])
            if (plugin == "fabric-loom") {
                require(words.size == 4 && words[2] == "version")
                val version = tokens.last()
                val parts = literal(version).split('.')
                require(parts.size in 2..3 && parts.all { part -> part.isNotEmpty() && part.all { it in '0'..'9' } })
                once("loom")
                return GradleDslTextEdit(version.startOffset + 1, version.endOffset - 1, "1.8.13")
            }
            require(words.size == 2 && plugin in setOf("java", "maven-publish"))
            once("plugin.$plugin")
            return null
        }
        if (scope == "dependencies") {
            require(tokens.size == 2 && separatedArguments() && tokens[1].quoteStyle == GradleStringQuoteStyle.DOUBLE &&
                tokens[1].interpolations.size == 1) { "Expected a single bound dependency" }
            val coord = tokens[1].text.drop(1).dropLast(1)
            val (role, pair) = coordinates.entries.single { coord.startsWith(it.value.first) }
            val (prefix, property) = pair
            val suffix = if (role == "mappings") ":v2" else ""
            require(words.first() == (if (role in setOf("loader", "api")) "modImplementation" else role) &&
                property in properties && listOf("", "project.").any { owner ->
                    coord == prefix + "$" + "{$owner$property}" + suffix
                }) { "Unbound dependency" }
            once(role)
            return null
        }
        if (scope.isEmpty() || scope == "java") {
            if (key != null && key in setOf("sourceCompatibility", "targetCompatibility")) {
                val value = requireNotNull(statement.assignmentValueSpan)
                val old = code.substring(value.startOffset - statement.startOffset, value.endOffset - statement.startOffset)
                require(old in setOf("JavaVersion.VERSION_1_8", "1.8", "8", "'1.8'", "\"1.8\""))
                once(key)
                return GradleDslTextEdit(value.startOffset, value.endOffset, "JavaVersion.VERSION_16")
            }
            val keys = mapOf("group" to "maven_group", "archivesBaseName" to "archives_base_name", "version" to "mod_version")
            if (scope.isEmpty() && key != null && key in keys) {
                val prop = keys.getValue(key)
                require(prop in properties && words == listOf(key, "=", "project", ".", prop))
                once(key)
                return null
            }
        }
        if (scope.startsWith("tasks.withType(JavaCompile)")) {
            if (key != null && key in setOf("options.encoding", "it.options.encoding")) {
                require(words[words.lastIndex - 1] == "=" && literal(tokens.last()) == "UTF-8")
                require(words.dropLast(2).joinToString("") == key)
                once("encoding")
                return null
            }
            val release = when {
                key != null && key in setOf("options.release", "it.options.release") &&
                    words.takeLast(2) == listOf("=", "8") && words.dropLast(2).joinToString("") == key -> tokens.last()
                code in setOf("options.release.set(8)", "it.options.release.set(8)") -> tokens.single { it.text == "8" }
                else -> error("Unsupported JavaCompile statement")
            }
            once("release")
            return GradleDslTextEdit(release.startOffset, release.endOffset, "16")
        }
        error("Unsupported Gradle statement")
    }
}
