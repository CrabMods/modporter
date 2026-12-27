package com.modporter.rules.fabric1171to1165

/** Deliberately closed Groovy grammar. Every executable statement has an owner. */
internal object GradleBuildPass {
    private const val LOOM = "1.8.13"
    private const val SHA = "31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26"
    private val literalVersion = Regex("""[0-9]+(?:\.[0-9]+)+(?:-SNAPSHOT)?""")
    private val fabricRepo = Regex("""url\s*=?\s*(['"])https://maven\.fabricmc\.net/?\1""")
    private val javaLevel = Regex("""(?:java\.)?(sourceCompatibility|targetCompatibility)\s*=\s*(JavaVersion\.VERSION_16|16|'16'|"16")""")
    private val release = Regex("""(?:it\.)?options\.release(?:\s*=\s*16|\.set\(16\))""")
    private val plugin = Regex("""id\s+(['"])fabric-loom\1\s+version\s+(['"])([^'"]+)\2""")
    private val dependency = Regex("""(minecraft|mappings|modImplementation)\s+(['"])([^'"]+)\2""")
    private val assignment = Regex("""([A-Za-z_][\w.]*)\s*=\s*(\S+)""")

    private data class Coordinate(val config: String, val prefix: String, val property: String,
                                  val from: String, val to: String, val suffix: String = "")

    fun plan(plan: DeferredPlan, sdk: YarnBindings) {
        plan.at("gradle", "settings.gradle")
        val settings = mutableSetOf<String>()
        script(plan.read(), setOf("pluginManagement", "pluginManagement/repositories", "pluginManagement/repositories/maven")) { scope, s ->
            when (scope) {
                "" -> require(Regex("""rootProject\.name\s*=\s*(['"])[\w.-]+\1""").matches(s) && settings.add("name"))
                "pluginManagement/repositories" -> require(s in setOf("mavenCentral()", "gradlePluginPortal()"))
                "pluginManagement/repositories/maven" -> when {
                    fabricRepo.matches(s) -> require(settings.add("fabric"))
                    else -> require(Regex("""name\s*=\s*(['"])Fabric\1""").matches(s))
                }
                else -> error("Unsupported settings directive: $s")
            }
            s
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
            "tasks.withType(JavaCompile)", "processResources", "processResources/filesMatching('fabric.mod.json')")) { scope, s ->
            fun once(key: String) = require(seen.add(key)) { "Duplicate $key" }
            when (scope) {
                "plugins" -> {
                    if (s == "id 'maven-publish'" || s == "id \"maven-publish\"") {
                        once("maven-publish")
                        s
                    } else {
                        val match = requireNotNull(plugin.matchEntire(s)) { "Unsupported plugin or version expression: $s" }
                        once("loom")
                        val version = match.groups[3]!!
                        if (version.value in setOf("${'$'}{loom_version}", "${'$'}{project.loom_version}")) {
                            require(match.groupValues[2] == "\"" && literalVersion.matches(values.getValue("loom_version")))
                            updates["loom_version"] = LOOM
                            s
                        } else {
                            require(literalVersion.matches(version.value)) { "Unresolved Loom version" }
                            s.replaceRange(version.range, LOOM)
                        }
                    }
                }
                "dependencies" -> {
                    val match = requireNotNull(dependency.matchEntire(s)) { "Unsupported dependency declaration: $s" }
                    val raw = match.groups[3]!!
                    val c = requireNotNull(coordinates.singleOrNull {
                        match.groupValues[1] == it.config && raw.value.startsWith(it.prefix) && raw.value.endsWith(it.suffix)
                    }) { "Missing paired dependency or unsupported configuration: $s" }
                    once(c.property)
                    val v = raw.value.removePrefix(c.prefix).removeSuffix(c.suffix)
                    if (v == c.from) {
                        s.replaceRange(raw.range, c.prefix + c.to + c.suffix)
                    } else {
                        require(match.groupValues[2] == "\"" &&
                            v in setOf("${'$'}{project.${c.property}}", "${'$'}{${c.property}}") &&
                            values[c.property] == c.from) { "Unbound or mismatched ${c.property}" }
                        updates[c.property] = c.to
                        s
                    }
                }
                "", "java" -> {
                    val match = javaLevel.matchEntire(s)
                    if (match != null) {
                        once(match.groupValues[1])
                        val level = match.groups[2]!!
                        s.replaceRange(level.range, "JavaVersion.VERSION_1_8")
                    } else {
                        val key = mapOf("version" to "mod_version", "group" to "maven_group",
                            "archivesBaseName" to "archives_base_name").entries.singleOrNull {
                            s == "${it.key} = project.${it.value}"
                        }
                        require(scope.isEmpty() && key != null && key.value in values) { "Unsupported Gradle statement: $s" }
                        once(key.key)
                        s
                    }
                }
                compile, "tasks.withType(JavaCompile)" -> when {
                    release.matches(s) -> {
                        once("release")
                        s.replace("16", "8")
                    }
                    Regex("""(?:it\.)?options\.encoding\s*=\s*(['"])UTF-8\1""").matches(s) -> s
                    else -> error("Unreviewed JavaCompile setting: $s")
                }
                "repositories" -> s.also { require(it == "mavenCentral()") }
                "processResources" -> s.also { require(it == "inputs.property 'version', project.version") }
                "processResources/filesMatching('fabric.mod.json')" -> s.also {
                    require(it == "expand 'version': project.version")
                }
                else -> error("Unreviewed scope $scope")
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
                        require(Regex("""https\\?://services\.gradle\.org/distributions/gradle-[0-9.]+-bin\.zip""").matches(value))
                        "https\\://services.gradle.org/distributions/gradle-8.10.2-bin.zip"
                    }
                    "distributionSha256Sum" -> SHA.also { require(value.matches(Regex("[a-f0-9]{64}"))) }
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
            val match = requireNotNull(assignment.matchEntire(s)) { "Unsupported property syntax" }
            val key = match.groupValues[1]
            val value = match.groupValues[2]
            require(seen.add(key) && ('\\' !in value || wrapper && key == "distributionUrl")) {
                "Duplicate or escaped property $key"
            }
            val start = line.indexOf(s) + match.groups[2]!!.range.first
            line.replaceRange(start, start + value.length, transform(key, value))
        }
    }

    // Only braces outside quoted literals and line comments delimit scopes.
    private fun script(text: String, allowed: Set<String>, statement: (String, String) -> String): String {
        require('\r' !in text.replace("\r\n", "")) { "Ambiguous Gradle line ending" }
        val scopes = mutableListOf<String>()
        val blocks = mutableSetOf<String>()
        val result = StringBuilder()
        var start = 0
        var i = 0
        fun flush(open: Boolean) {
            val raw = text.substring(start, i)
            val s = raw.trim()
            if (open) {
                scopes += s
                val path = scopes.joinToString("/")
                require(path in allowed && blocks.add(path)) { "Unsupported or duplicate Gradle block $path" }
                result.append(raw)
            } else if (s.isEmpty()) result.append(raw)
            else result.append(raw.replaceRange(raw.indexOf(s), raw.indexOf(s) + s.length, statement(scopes.joinToString("/"), s)))
        }
        while (i < text.length) {
            val c = text[i]
            when {
                c == '\'' || c == '"' -> {
                    i++
                    while (i < text.length && text[i] != c) {
                        require(text[i] !in "\\\r\n") { "Escaped or multiline Gradle literal" }
                        i++
                    }
                    require(i < text.length) { "Unterminated Gradle literal" }
                }
                text.startsWith("//", i) -> {
                    flush(false)
                    val end = text.indexOf('\n', i).let { if (it < 0) text.length else it }
                    result.append(text, i, end)
                    i = end
                    start = i
                    continue
                }
                c in "{};\n" -> {
                    flush(c == '{')
                    if (c == '}') {
                        require(scopes.isNotEmpty()) { "Unexpected closing brace" }
                        scopes.removeAt(scopes.lastIndex)
                    }
                    result.append(c)
                    start = i + 1
                }
                c == '/' || c == '\\' || c == '`' -> error("Unsupported Gradle expression")
            }
            i++
        }
        flush(false)
        require(scopes.isEmpty()) { "Unclosed Gradle block" }
        return result.toString()
    }
}
