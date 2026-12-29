package com.modporter.rules.fabric1171to1182

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslTextEdit
import com.modporter.core.pipeline.GradleDslToken
import com.modporter.core.pipeline.GradleDslTokenKind
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** A closed subset of single-project Groovy Loom. Unknown statements cannot be proved inert. */
internal object Fabric1171Gradle {
    private const val LOOM = "1.8.13"
    private const val DIST = "https\\://services.gradle.org/distributions/gradle-8.10.2-bin.zip"
    private const val SHA = "31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26"

    private class Properties(private val text: String, wrapper: Boolean = false) {
        private val values = linkedMapOf<String, MatchGroup>()
        private val edits = mutableListOf<GradleDslTextEdit>()

        init {
            var offset = 0
            while (offset < text.length) {
                val end = text.indexOfAny(charArrayOf('\r', '\n'), offset).let { if (it < 0) text.length else it }
                val line = text.substring(offset, end).trimStart(' ', '\t')
                offset = end + 1
                if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) continue
                val key = line.substringBefore('=').trimEnd(' ', '\t')
                require('=' in line && key.isNotEmpty() && key.all { asciiName(it) || it == '.' }) {
                    "Unsupported property syntax"
                }
                val value = line.substringAfter('=').trimStart(' ', '\t')
                require(('\\' !in value || (wrapper && key == "distributionUrl")) &&
                    value == value.trim()) { "Ambiguous property $key" }
                require(values.put(key, MatchGroup(value, end - value.length until end)) == null) {
                    "Duplicate property $key"
                }
            }
        }

        operator fun get(key: String) = values[key]?.value
        fun set(key: String, replacement: String) {
            val old = requireNotNull(values[key]) { "Missing $key" }
            edits += GradleDslTextEdit(old.range.first, old.range.last + 1, replacement)
        }
        fun render() = GradleDslParser.applyEdits(text, edits)
    }

    private fun asciiName(c: Char) = c in '0'..'9' || c in 'A'..'Z' || c in 'a'..'z' || c in "_-"

    private fun numericVersion(value: String): Boolean {
        val parts = value.split('.')
        return parts.size in 2..3 && parts.all { part -> part.isNotEmpty() && part.all { it in '0'..'9' } }
    }

    private fun script(text: String) = GradleDslParser.parse(text, GradleDslDialect.GROOVY).requireBalanced().also { document ->
        // Explicit zero-parameter closures have no implicit 'it', even with an empty parameter list.
        require(document.tokens.none { it.kind == GradleDslTokenKind.ARROW }) { "Unsupported closure parameters" }
    }

    private fun GradleDslStatement.body(): List<GradleDslStatement> {
        val block = requireNotNull(trailingBlock) { "Expected block" }
        require(block.closureParameters.isEmpty()) { "Unsupported closure parameters" }
        return block.statements
    }

    private fun GradleDslStatement.leaf(): List<GradleDslToken> {
        require(trailingBlock == null) { "Unsupported nested block" }
        return tokens
    }

    private fun GradleDslToken.literal(): String {
        require(text.length >= 2 && text.first() in "'\"" && '\\' !in text)
        val value = requireNotNull(unquotedLiteralOrNull(GradleDslDialect.GROOVY))
        require(text.length == value.length + 2)
        return value
    }

    private fun GradleDslStatement.assignedString(): String {
        val parts = leaf()
        require(assignmentTarget != null && assignmentValueSpan == parts.last().span)
        return parts.last().literal()
    }

    private fun repositories(statements: List<GradleDslStatement>) {
        for (s in statements) {
            if (s.trailingBlock?.qualifiedHeader == "maven") {
                val entries = s.body()
                require(entries.count { it.assignmentTarget == "url" } == 1 && entries.all { entry ->
                    val value = entry.assignedString()
                    when (entry.assignmentTarget) {
                        "name" -> value.isNotEmpty() && value.all { (asciiName(it) && it != '_') || it == ' ' }
                        "url" -> value.removeSuffix("/") in setOf("https://maven.fabricmc.net", "https://libraries.minecraft.net")
                        else -> false
                    }
                }) { "Unsupported repository definition" }
            } else {
                val words = s.leaf().map { it.text }
                require(words.size == 3 && words.first() in setOf("mavenCentral", "gradlePluginPortal") &&
                    words.drop(1) == listOf("(", ")")) { "Unsupported repository expression" }
            }
        }
    }

    private fun settings(plan: EditPlan) {
        val settings = plan.root.resolve("settings.gradle")
        if (!Files.exists(settings, NOFOLLOW_LINKS)) return
        val seen = mutableSetOf<String>()
        for (s in script(plan.read(settings)).topLevelStatements) {
            if (s.trailingBlock?.qualifiedHeader == "pluginManagement") {
                require(seen.add("plugins")) { "Conflicting plugin management" }
                val repos = s.body().single()
                require(repos.trailingBlock?.qualifiedHeader == "repositories") { "Unsupported plugin resolution" }
                repositories(repos.body())
            } else require(seen.add("name") && s.assignmentTarget == "rootProject.name" &&
                s.assignedString().let { name -> name.isNotEmpty() && name.all { asciiName(it) || it == '.' } }) {
                "Unsupported settings, version catalog or composite build"
            }
        }
    }

    private fun wrapper(plan: EditPlan) {
        val file = plan.root.resolve("gradle/wrapper/gradle-wrapper.properties")
        if (!Files.exists(file, NOFOLLOW_LINKS)) {
            require(!Files.exists(file.parent, NOFOLLOW_LINKS)) { "Incomplete Gradle wrapper" }
            return
        }
        val props = Properties(plan.read(file), wrapper = true)
        val url = requireNotNull(props["distributionUrl"]).replaceFirst("https\\://", "https://")
        val prefix = "https://services.gradle.org/distributions/gradle-"
        val suffix = listOf("-bin.zip", "-all.zip").single { url.endsWith(it) }
        val version = url.removePrefix(prefix).removeSuffix(suffix)
        require(url == prefix + version + suffix && numericVersion(version) &&
            version.substringBefore('.') in setOf("7", "8")) { "Unsupported wrapper distribution" }
        props.set("distributionUrl", DIST)
        val original = props["distributionSha256Sum"]
        if (original != null) {
            require(original.length == 64 && original.all { it in "0123456789abcdef" }) { "Invalid Gradle distribution checksum" }
            props.set("distributionSha256Sum", SHA)
        }
        val updated = props.render()
        val newline = if ("\r\n" in updated) "\r\n" else "\n"
        plan.replace(file, if (original != null) updated else
            updated.removeSuffix(newline) + newline + "distributionSha256Sum=$SHA$newline")
    }

    fun plan(plan: EditPlan) {
        val root = plan.root
        for (path in listOf("build.gradle.kts", "settings.gradle.kts", "buildSrc", "gradle/libs.versions.toml")) {
            require(!Files.exists(root.resolve(path), NOFOLLOW_LINKS)) { "Unsupported build input: $path" }
        }
        settings(plan)
        wrapper(plan)
        val propsFile = root.resolve("gradle.properties")
        val props = Properties(plan.read(propsFile))
        val build = root.resolve("build.gradle")
        val sdk = plan.sdk
        val edits = mutableListOf<GradleDslTextEdit>()
        val seen = mutableSetOf<String>()
        fun once(key: String) = require(seen.add(key)) { "Conflicting $key declarations" }
        fun write(token: GradleDslToken, value: String) {
            edits += GradleDslTextEdit(token.startOffset, token.endOffset, value)
        }

        fun plugins(items: List<GradleDslStatement>) {
            for (s in items) {
                val tokens = s.leaf()
                require(tokens.first().text == "id")
                if (tokens.size == 2 && tokens[1].literal() == "maven-publish") {
                    once("maven-publish")
                    continue
                }
                val id = when {
                    tokens.size == 4 -> tokens[1]
                    tokens.size == 6 && tokens[1].text == "(" && tokens[3].text == ")" -> tokens[2]
                    else -> error("Unsupported plugin expression")
                }
                val version = tokens.last()
                require(id.literal() == "fabric-loom" && tokens[tokens.lastIndex - 1].text == "version" &&
                    numericVersion(version.literal().removeSuffix("-SNAPSHOT"))) { "Unsupported or ambiguous plugin" }
                once("fabric-loom")
                val quote = version.text.first()
                write(version, "$quote$LOOM$quote")
            }
        }

        fun dependencies(items: List<GradleDslStatement>) {
            for (s in items) {
                val tokens = s.leaf()
                val token = when {
                    tokens.size == 2 -> tokens[1]
                    tokens.size == 4 && tokens[1].text == "(" && tokens[3].text == ")" -> tokens[2]
                    else -> error("Unverified dependency expression")
                }
                require(token.text.first() in "'\"" && token.text.last() == token.text.first())
                val coord = token.text.drop(1).dropLast(1)
                fun bind(configuration: String, prefix: String, key: String, source: String, target: String,
                         suffix: String = "") {
                    once(key)
                    require(tokens.first().text == configuration) { "Unexpected configuration for $key" }
                    val expressions = setOf("\${project.$key}", "\${$key}", "\$$key", "\$project.$key")
                    val value = coord.removePrefix(prefix).removeSuffix(suffix)
                    require(coord == prefix + value + suffix)
                    if (value in expressions && token.text.startsWith('"')) {
                        require(props[key] == source) { "Missing or mismatched source $key" }
                        props.set(key, target)
                    } else {
                        require(value == source && props[key] == null) { "Unbound or conflicting $key" }
                        val quote = token.text.first()
                        write(token, "$quote$prefix$target$suffix$quote")
                    }
                }
                when {
                    coord.startsWith("com.mojang:minecraft:") ->
                        bind("minecraft", "com.mojang:minecraft:", "minecraft_version", "1.17.1", "1.18.2")
                    coord.startsWith("net.fabricmc:yarn:") ->
                        bind("mappings", "net.fabricmc:yarn:", "yarn_mappings", sdk.sourceYarn, sdk.targetYarn, ":v2")
                    coord.startsWith("net.fabricmc:fabric-loader:") ->
                        bind("modImplementation", "net.fabricmc:fabric-loader:", "loader_version",
                            sdk.sourceLoader, sdk.targetLoader)
                    coord.startsWith("net.fabricmc.fabric-api:fabric-api:") ->
                        bind("modImplementation", "net.fabricmc.fabric-api:fabric-api:", "fabric_version",
                            requireNotNull(sdk.sourceApi) { "Missing source Fabric API" },
                            requireNotNull(sdk.targetApi) { "Missing target Fabric API" })
                    else -> error("Unsupported dependency: $coord")
                }
            }
        }

        fun java(s: GradleDslStatement, scope: String) {
            val words = s.leaf().map { it.text }
            val simple = if (words.take(2) == listOf("it", ".")) words.drop(2) else words
            when {
                scope == "compile" && s.assignmentTarget in setOf("options.encoding", "it.options.encoding") &&
                    s.assignedString() == "UTF-8" -> once("encoding")
                scope == "compile" && (simple == listOf("options", ".", "release", "=", "16") ||
                    simple == listOf("options", ".", "release", ".", "set", "(", "16", ")")) -> {
                    once("release")
                    write(s.tokens.single { it.text == "16" }, "17")
                }
                scope != "compile" && words.first() in setOf("sourceCompatibility", "targetCompatibility") &&
                    (words.drop(1) == listOf("=", "JavaVersion", ".", "VERSION_16") ||
                        words.drop(1) == listOf("=", "16")) -> {
                    once(words.first())
                    val value = s.tokens.last()
                    write(value, if (value.text == "16") "17" else "VERSION_17")
                }
                scope == "java" && words == listOf("toolchain", ".", "languageVersion", "=",
                    "JavaLanguageVersion", ".", "of", "(", "16", ")") -> {
                    once("toolchain")
                    write(s.tokens.single { it.text == "16" }, "17")
                }
                else -> error("Unsupported Java configuration")
            }
        }

        val input = script(plan.read(build))
        val top = input.topLevelStatements
        require(top.firstOrNull()?.trailingBlock?.qualifiedHeader == "plugins") { "Missing leading plugins block" }
        for (s in top) {
            when (val header = s.trailingBlock?.qualifiedHeader) {
                "plugins" -> { once("plugins"); plugins(s.body()) }
                "repositories" -> { once("repositories"); repositories(s.body()) }
                "dependencies" -> { once("dependencies"); dependencies(s.body()) }
                "java" -> { once("java"); s.body().forEach { java(it, "java") } }
                "tasks.withType(JavaCompile).configureEach", "tasks.withType(JavaCompile)" -> {
                    once("compile")
                    s.body().forEach { java(it, "compile") }
                }
                null -> {
                    val assignment = mapOf("group" to "maven_group", "version" to "mod_version",
                        "archivesBaseName" to "archives_base_name")
                    val key = s.tokens.first().text
                    val prop = assignment[key]
                    if (prop == null) java(s, "project")
                    else {
                        once(key)
                        require(s.leaf().map { it.text } == listOf(key, "=", "project", ".", prop) &&
                            props[prop] != null) {
                            "Ambiguous $key assignment"
                        }
                    }
                }
                else -> error("Unsupported Gradle block: $header")
            }
        }
        require(seen.containsAll(listOf("fabric-loom", "minecraft_version", "yarn_mappings", "loader_version"))) {
            "Incomplete Fabric Loom coordinates"
        }
        require(("sourceCompatibility" in seen) == ("targetCompatibility" in seen) &&
            seen.any { it in setOf("sourceCompatibility", "release", "toolchain") }) { "Unproved Java 16 target" }
        require(props["fabric_version"] == null || "fabric_version" in seen) { "Unbound Fabric API property" }
        plan.declaresApi = "fabric_version" in seen
        plan.replace(propsFile, props.render())
        val updated = GradleDslParser.applyEdits(input.source, edits)
        val output = script(updated)
        val bySpan = edits.associateBy { it.startOffset to it.endOffset }
        require(input.allStatements.size == output.allStatements.size &&
            input.allStatements.zip(output.allStatements).all { (before, after) ->
                before.ownerChain == after.ownerChain && before.statementKind == after.statementKind &&
                    before.tokens.map { bySpan[it.startOffset to it.endOffset]?.replacement ?: it.text } ==
                    after.tokens.map { it.text }
            }) { "Gradle edit changed a statement or scope" }
        plan.replace(build, updated)
    }
}
