package com.modporter.rules.fabric1182to1171

import java.nio.file.Path

/** Small positive grammar for the conventional, single-project Loom build. Unknown statements reject. */
internal class GradleBuildPass(private val plan: BackportPlan) {
    private val root = plan.root
    private val properties = root.resolve("gradle.properties")
    private val values = linkedMapOf<String, Token>()
    private val propEdits = mutableListOf<Edit>()
    private val edits = mutableListOf<Edit>()
    private val seen = mutableSetOf<String>()
    private val used = mutableSetOf<String>()
    private val sdk = plan.sdk
    private val coordinates = listOf(
        Coordinate("minecraft", "com.mojang:minecraft:", "minecraft_version", "1.18.2", "1.17.1"),
        Coordinate("mappings", "net.fabricmc:yarn:", "yarn_mappings", sdk.source.yarn, sdk.target.yarn, ":v2"),
        Coordinate("modImplementation", "net.fabricmc:fabric-loader:", "loader_version", sdk.source.loader, sdk.target.loader),
        Coordinate("modImplementation", "net.fabricmc.fabric-api:fabric-api:", "fabric_version",
            sdk.source.api?.version, sdk.target.api?.version)
    )

    private data class Coordinate(
        val configuration: String, val prefix: String, val key: String,
        val from: String?, val to: String?, val suffix: String = ""
    )

    private data class Token(val text: String, val start: Int) {
        fun literal(): String {
            require(text.length >= 2 && text[0] in "\"'" && text.last() == text[0]) { "Expected a quoted literal" }
            return text.substring(1, text.lastIndex)
        }
    }

    fun planBuild() {
        for (path in listOf("gradle/libs.versions.toml", "buildSrc", "gradle/verification-metadata.xml",
            "gradle.lockfile", "gradle/dependency-locks")) {
            require(!plan.exists(root.resolve(path))) { "Unsupported build input $path" }
        }
        fun script(name: String): Path? {
            val scripts = listOf("$name.gradle", "$name.gradle.kts").map { root.resolve(it) }.filter(plan::exists)
            require(scripts.size <= 1) { "Ambiguous $name script" }
            return scripts.singleOrNull()
        }
        val build = requireNotNull(script("build")) { "Missing Loom build" }
        script("settings")?.let { parse(it, true) }
        if (plan.exists(properties)) {
            val text = plan.read(properties)
            for (match in Regex("""(?m)^[^\r\n]+""").findAll(text)) {
                val line = match.value
                if (line.trimStart().let { it.isEmpty() || it.startsWith("#") || it.startsWith("!") }) continue
                val prop = Regex("""[ \t]*([\w.-]+)[ \t]*=[ \t]*([^\\\r\n]*)""").matchEntire(line)
                    ?: error("Unsupported escaped or continued property")
                val key = prop.groupValues[1]
                val value = prop.groups[2]!!
                require(key !in values && !key.startsWith("systemProp.") && !key.startsWith("org.gradle.java.")) {
                    "Conflicting or unsupported property $key"
                }
                values[key] = Token(value.value, match.range.first + value.range.first)
            }
        }
        parse(build, false)
        require(seen.containsAll(listOf("loom", "minecraft_version", "yarn_mappings", "loader_version"))) {
            "Missing a unique Loom, Minecraft, Yarn or Loader declaration"
        }
        require(("sourceCompatibility" in seen) == ("targetCompatibility" in seen)) { "Incomplete Java compatibility pair" }
        require("release" in seen || "sourceCompatibility" in seen || "toolchain" in seen) { "No Java 17 declaration" }
        val platform = coordinates.map { it.key } + listOf("loom_version", "java_version", "fabric_api_version", "fabric_loader_version")
        require(values.keys.none { it in platform && it !in used }) { "Orphaned platform property" }
        plan.stage(build, edits)
        if (propEdits.isNotEmpty()) plan.stage(properties, propEdits)
        wrapper()
    }

    private fun wrapper() {
        val file = root.resolve("gradle/wrapper/gradle-wrapper.properties")
        if (!plan.exists(file)) {
            require(listOf("gradlew", "gradlew.bat", "gradle/wrapper/gradle-wrapper.jar").none { plan.exists(root.resolve(it)) }) {
                "Incomplete wrapper"
            }
            return
        }
        val text = plan.read(file)
        val changes = mutableListOf<Edit>()
        val keys = mutableSetOf<String>()
        for (match in Regex("""(?m)^[^\r\n]+""").findAll(text)) {
            val line = match.value
            if (line.isBlank() || line.startsWith("#") || line.startsWith("!")) continue
            val key = line.substringBefore('=')
            val value = line.substringAfter('=')
            require('=' in line && keys.add(key) && !line.endsWith('\\')) { "Ambiguous Gradle wrapper" }
            val replacement = when (key) {
                "distributionUrl" -> {
                    require(Regex("""https\\?://services\.gradle\.org/distributions/gradle-[0-9.]+-bin\.zip""").matches(value)) {
                        "Unverified wrapper distribution"
                    }
                    "https\\://services.gradle.org/distributions/gradle-8.10.2-bin.zip"
                }
                "distributionSha256Sum" -> {
                    require(Regex("[0-9a-f]{64}").matches(value)) { "Invalid wrapper checksum" }
                    GRADLE_SHA
                }
                "distributionBase", "distributionPath", "zipStoreBase", "zipStorePath", "networkTimeout",
                "validateDistributionUrl" -> continue
                else -> error("Unsupported wrapper property $key")
            }
            changes += Edit(match.range.first + key.length + 1, value, replacement)
        }
        require("distributionUrl" in keys) { "No Gradle wrapper URL" }
        if ("distributionSha256Sum" !in keys) {
            val nl = if ("\r\n" in text) "\r\n" else "\n"
            changes += Edit(text.length, "", (if (text.endsWith('\n')) "" else nl) + "distributionSha256Sum=$GRADLE_SHA$nl")
        }
        plan.stage(file, changes)
    }

    private fun once(key: String) {
        require(seen.add(key)) { "Duplicate $key" }
    }

    private fun version(token: Token, key: String, before: String, after: String, offset: Int, value: String) {
        once(key)
        val ref = listOf("\${project.$key}", "\${$key}", "\$$key", "\$project.$key")
        if (value in ref && token.text.startsWith('"')) {
            val property = requireNotNull(values[key]) { "Missing property $key" }
            require(property.text == before) { "Expected $key=$before" }
            used += key
            propEdits += Edit(property.start, before, after)
        } else {
            require(value == before) { "Unbound or unexpected $key version $value" }
            edits += Edit(token.start + offset, value, after)
        }
    }

    private fun dependency(stmt: List<Token>) {
        val args = when {
            stmt.size == 2 -> stmt[1]
            stmt.size == 4 && stmt[1].text == "(" && stmt[3].text == ")" -> stmt[2]
            else -> error("Unsupported dependency DSL")
        }
        val literal = args.literal()
        val match = coordinates.singleOrNull {
            it.configuration == stmt[0].text && literal.startsWith(it.prefix) && literal.endsWith(it.suffix)
        } ?: error("Dependency has no source and target binding: $literal")
        val value = literal.removePrefix(match.prefix).removeSuffix(match.suffix)
        version(args, match.key, requireNotNull(match.from) { "Source dependency absent" },
            requireNotNull(match.to) { "Target dependency absent" }, 1 + match.prefix.length, value)
        if (match.key == "fabric_version") plan.apiDependency = true
    }

    private fun plugin(stmt: List<Token>) {
        val tokens = stmt.map { it.text }
        require(tokens.first() == "id") { "Unsupported plugin declaration" }
        var index = 1
        fun argument(): Token {
            if (tokens.getOrNull(index) != "(") return stmt[index++]
            val token = stmt[++index]
            require(tokens[++index] == ")")
            index++
            return token
        }
        val id = argument().literal()
        if (id in setOf("java", "java-library", "maven-publish")) {
            once("plugin:$id")
            require(index == tokens.size)
            return
        }
        require(id == "fabric-loom") { "Unsupported plugin $id" }
        once("loom")
        if (tokens.getOrNull(index) == ".") index++
        require(tokens.getOrNull(index++) == "version") { "Missing Loom version" }
        val token = argument()
        require(index == tokens.size) { "Dynamic Loom application" }
        val literal = token.literal()
        val old = if (literal.startsWith('$')) values["loom_version"]?.text else literal
        require(old != null && Regex("""[0-9]+\.[0-9]+(?:\.[0-9]+)?(?:-SNAPSHOT)?""").matches(old)) {
            "Unverified Loom version"
        }
        version(token, "loom_version", old, "1.8.13", 1, literal)
    }

    private fun java(stmt: List<Token>, scope: String): Boolean {
        val tokens = stmt.map { it.text }
        val shape = tokens.joinToString("")
        val key = when {
            scope in setOf("", "java") && shape.matches(Regex("""(sourceCompatibility|targetCompatibility)=(JavaVersion\.VERSION_)?17""")) -> tokens.first()
            scope == "compile" && shape.matches(Regex("""(it\.)?options\.release(=17|\.set\(17\))""")) -> "release"
            scope == "compile" && shape.matches(Regex("""(it\.)?options\.encoding=['"]UTF-8['"]""")) -> return true
            scope == "java" && shape == "withSourcesJar()" -> return true
            scope in setOf("java", "java.toolchain") &&
                shape == (if (scope == "java") "toolchain." else "") + "languageVersion.set(JavaLanguageVersion.of(17))" -> "toolchain"
            else -> return false
        }
        once(key)
        val value = stmt.single { it.text == "17" || it.text == "VERSION_17" }
        edits += Edit(value.start + value.text.length - 2, "17", "16")
        return true
    }

    private fun statement(scope: String, stmt: List<Token>, settings: Boolean) {
        val shape = stmt.joinToString("") { it.text }
        when {
            scope == "plugins" -> plugin(stmt)
            scope == "dependencies" -> dependency(stmt)
            scope.endsWith("repositories") && shape in setOf("mavenCentral()", "gradlePluginPortal()") -> Unit
            scope.endsWith("repositories.maven") && stmt.size == 3 && stmt[1].text == "=" -> {
                val value = stmt[2].literal()
                require((stmt[0].text == "name" && value.matches(Regex("[A-Za-z0-9_.-]+"))) ||
                    (stmt[0].text == "url" && value.trimEnd('/') in setOf("https://maven.fabricmc.net", "https://libraries.minecraft.net")))
            }
            scope == "" && settings && stmt.size == 5 && shape.startsWith("rootProject.name=") -> {
                once("rootProject.name")
                require(stmt.last().literal().matches(Regex("[A-Za-z0-9_.-]+")))
            }
            !settings && java(stmt, scope) -> Unit
            !settings && scope.isEmpty() && shape in setOf("version=project.mod_version", "group=project.maven_group",
                "archivesBaseName=project.archives_base_name") -> {
                once(stmt.first().text)
                require(!values[stmt.last().text]?.text.isNullOrBlank()) { "Unbound project property $shape" }
            }
            else -> error("Unsupported or ambiguous statement in ${scope.ifEmpty { "root" }}: $shape")
        }
    }

    private fun block(scope: String, stmt: List<Token>, settings: Boolean): String {
        val header = stmt.joinToString("") { it.text }
        val key = if (scope.isEmpty()) header else "$scope.$header"
        if (key.endsWith("repositories.maven") && scope.endsWith("repositories")) return key
        if (settings) {
            require(key in setOf("pluginManagement", "pluginManagement.repositories")) { "Unsupported settings block $key" }
        } else {
            if (key in setOf("tasks.withType(JavaCompile).configureEach", "tasks.withType<JavaCompile>().configureEach",
                    "tasks.withType(JavaCompile)", "tasks.withType<JavaCompile>()")) {
                once("compile")
                return "compile"
            }
            require(key in setOf("plugins", "dependencies", "java", "java.toolchain", "repositories")) {
                "Unsupported or nested build block $key"
            }
        }
        once("block:$key")
        return key
    }

    private fun parse(file: Path, settings: Boolean) {
        val text = plan.read(file)
        val scopes = mutableListOf("")
        val stmt = mutableListOf<Token>()
        var at = 0
        fun flush() {
            if (stmt.isNotEmpty()) statement(scopes.last(), stmt, settings)
            stmt.clear()
        }
        while (at < text.length) {
            val match = TOKEN.matchAt(text, at) ?: error("Unsupported DSL token at offset $at")
            val value = match.value
            when {
                value == "{" -> {
                    require(stmt.isNotEmpty())
                    scopes += block(scopes.last(), stmt, settings)
                    stmt.clear()
                }
                value == "}" -> {
                    flush()
                    require(scopes.size > 1)
                    scopes.removeAt(scopes.lastIndex)
                }
                value == ";" || value == "\n" || value == "\r" -> flush()
                value.startsWith("/*") -> require('\n' !in value && '\r' !in value && "/*" !in value.drop(2)) {
                    "Ambiguous block comment"
                }
                value.startsWith("//") || value.isBlank() -> Unit
                else -> {
                    if (stmt.isEmpty()) plan.line = text.take(at).count { it == '\n' } + 1
                    val previous = stmt.lastOrNull()?.text
                    if (previous != null && Character.isJavaIdentifierPart(previous.last()) &&
                        Character.isJavaIdentifierPart(value.first())) {
                        error("Split or ambiguous Gradle identifier")
                    }
                    stmt += Token(value, at)
                }
            }
            at = match.range.last + 1
        }
        flush()
        require(scopes.size == 1) { "Unclosed Gradle block" }
    }

    companion object {
        private const val GRADLE_SHA = "31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26"
        private val TOKEN = Regex("""[ \t]+|//[^\r\n]*|/\*(?s:.*?)\*/|"[^"\\\r\n]*"|'[^'\\\r\n]*'|[A-Za-z_0-9]+|[{}().=;<>\n\r]""")
    }
}
