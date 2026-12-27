package com.modporter.rules.fabric1171to1182

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslTextEdit
import com.modporter.core.pipeline.GradleDslToken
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
            for (line in Regex("""[^\r\n]+""").findAll(text)) {
                val trimmed = line.value.trimStart()
                if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) continue
                val match = requireNotNull(Regex("""[ \t]*([A-Za-z0-9_.-]+)[ \t]*=[ \t]*(.*)""")
                    .matchEntire(line.value)) { "Unsupported property syntax" }
                val key = match.groupValues[1]
                val value = match.groups[2]!!
                require((!value.value.contains('\\') || (wrapper && key == "distributionUrl")) &&
                    value.value == value.value.trim()) { "Ambiguous property $key" }
                val start = line.range.first + value.range.first
                require(values.put(key, MatchGroup(value.value, start until start + value.value.length)) == null) {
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

    private fun statements(plan: EditPlan, path: Path) =
        GradleDslParser.parse(plan.read(path), GradleDslDialect.GROOVY).requireBalanced().topLevelStatements

    private fun GradleDslStatement.body(): List<GradleDslStatement> {
        val block = requireNotNull(trailingBlock) { "Expected block: $rawText" }
        require(block.closureParameters.isEmpty()) { "Unsupported closure parameters" }
        return block.statements
    }

    private fun GradleDslStatement.leaf(): String {
        require(trailingBlock == null) { "Unsupported nested block: $rawText" }
        return rawText
    }

    private fun repositories(statements: List<GradleDslStatement>) {
        for (s in statements) {
            if (s.trailingBlock?.qualifiedHeader == "maven") {
                val lines = s.body().map { it.leaf() }
                require(lines.count { it.trimStart().startsWith("url") } == 1 && lines.all {
                    it.matches(Regex("""name\s*=\s*(['"])[A-Za-z0-9 -]+\1""")) ||
                    it.matches(Regex("""url\s*=\s*(['"])https://(?:maven\.fabricmc\.net|libraries\.minecraft\.net)/?\1"""))
                }) { "Unsupported repository definition" }
            } else require(s.leaf() in setOf("mavenCentral()", "gradlePluginPortal()")) {
                "Unsupported repository expression"
            }
        }
    }

    private fun settings(plan: EditPlan) {
        val settings = plan.root.resolve("settings.gradle")
        if (!Files.exists(settings, NOFOLLOW_LINKS)) return
        val seen = mutableSetOf<String>()
        for (s in statements(plan, settings)) {
            if (s.trailingBlock?.qualifiedHeader == "pluginManagement") {
                require(seen.add("plugins")) { "Conflicting plugin management" }
                val repos = s.body().single()
                require(repos.trailingBlock?.qualifiedHeader == "repositories") { "Unsupported plugin resolution" }
                repositories(repos.body())
            } else require(seen.add("name") && s.leaf().matches(
                Regex("""rootProject\.name\s*=\s*(['"])[A-Za-z0-9_.-]+\1"""))) {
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
        require(props["distributionUrl"]?.matches(
            Regex("""https\\?://services\.gradle\.org/distributions/gradle-[78]\.\d+(?:\.\d+)?-(?:bin|all)\.zip""")
        ) == true) { "Unsupported wrapper distribution" }
        props.set("distributionUrl", DIST)
        val original = props["distributionSha256Sum"]
        if (original != null) {
            require(original.matches(Regex("[a-f0-9]{64}"))) { "Invalid Gradle distribution checksum" }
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
                val line = s.leaf()
                if (line.matches(Regex("""id\s+(['"])maven-publish\1"""))) {
                    once("maven-publish")
                    continue
                }
                require(line.matches(Regex("""id\s+(['"])fabric-loom\1\s+version\s+(['"])\d+\.\d+(?:\.\d+)?(?:-SNAPSHOT)?\2""")) ||
                    line.matches(Regex("""id\((['"])fabric-loom\1\)\s+version\s+(['"])\d+\.\d+(?:\.\d+)?(?:-SNAPSHOT)?\2"""))) {
                    "Unsupported or ambiguous plugin: $line"
                }
                once("fabric-loom")
                val version = s.tokens.last()
                val quote = version.text.first()
                write(version, "$quote$LOOM$quote")
            }
        }

        fun dependencies(items: List<GradleDslStatement>) {
            for (s in items) {
                val tokens = s.tokens
                val line = s.leaf()
                val token = when {
                    tokens.size == 2 -> tokens[1]
                    tokens.size == 4 && tokens[1].text == "(" && tokens[3].text == ")" -> tokens[2]
                    else -> error("Unverified dependency expression: $line")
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
            val line = s.leaf()
            when {
                scope == "compile" && line.matches(Regex("""(?:it\.)?options\.encoding\s*=\s*(['"])UTF-8\1""")) ->
                    once("encoding")
                scope == "compile" && line.matches(Regex("""(?:it\.)?options\.release(?:\s*=\s*16|\.set\(16\))""")) -> {
                    once("release")
                    write(s.tokens.single { it.text == "16" }, "17")
                }
                scope != "compile" && line.matches(Regex("""(?:source|target)Compatibility\s*=\s*(?:JavaVersion\.VERSION_16|16)""")) -> {
                    once(s.tokens.first().text)
                    val value = s.tokens.last()
                    write(value, if (value.text == "16") "17" else "VERSION_17")
                }
                scope == "java" && line.matches(Regex("""toolchain\.languageVersion\s*=\s*JavaLanguageVersion\.of\(16\)""")) -> {
                    once("toolchain")
                    write(s.tokens.single { it.text == "16" }, "17")
                }
                else -> error("Unsupported $scope statement: $line")
            }
        }

        val top = statements(plan, build)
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
                        require(s.leaf().matches(Regex("""$key\s*=\s*project\.$prop""")) && props[prop] != null) {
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
        plan.replace(build, GradleDslParser.applyEdits(plan.read(build), edits))
    }
}
