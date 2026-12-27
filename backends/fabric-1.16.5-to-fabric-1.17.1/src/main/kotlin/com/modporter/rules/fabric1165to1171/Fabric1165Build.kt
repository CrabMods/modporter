package com.modporter.rules.fabric1165to1171

/** Small, closed Groovy grammar. Only complete statements in their owning block can be edited. */
internal class Fabric1165Build(private val plan: Fabric1165Plan) {
    private val old = plan.sdk.old
    private val new = plan.sdk.new
    private val seen = mutableSetOf<String>()
    private val properties = linkedMapOf<String, String>()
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
        val props = "gradle.properties"
        val edited = propertyFile(props) { key, value ->
            require(properties.put(key, value) == null)
            when (key) {
                "minecraft_version" -> checked(key, value, "1.16.5", "1.17.1")
                "yarn_mappings" -> checked(key, value, old.yarn, new.yarn)
                "loader_version" -> checked(key, value, old.loader, new.loader)
                "fabric_version" -> checked(key, value, requireNotNull(old.api), requireNotNull(new.api))
                "org.gradle.jvmargs" -> {
                    require(value.matches(Regex("""-Xmx\d+[GgMm](?: -Dfile.encoding=UTF-8)?""")))
                    value
                }
                "org.gradle.parallel", "org.gradle.caching" -> {
                    require(value in setOf("true", "false"))
                    value
                }
                "archives_base_name", "mod_version", "maven_group" -> {
                    require(value.matches(Regex("""[\w.+-]+""")))
                    value
                }
                else -> error("Unreviewed Gradle property $key")
            }
        }
        plan.edit(props, edited, "Retarget locked Minecraft, Yarn and Fabric dependencies")
        script("build.gradle", false)
        for (required in listOf("plugins", "loom", "dependencies", "minecraft", "loader", "mappings")) {
            require(required in seen) { "Missing $required declaration" }
        }
        val compat = listOf("sourceCompatibility", "targetCompatibility").count { it in seen }
        require(compat == 2 || (compat == 0 && "release" in seen)) { "Missing or partial Java 8 release contract" }
        require(("api" in seen) == ("fabric_version" in properties)) { "Unbound Fabric API version" }
        wrapper()
    }

    private fun checked(key: String, actual: String, source: String, target: String): String {
        require(actual == source) { "$key disagrees with the locked source ($source)" }
        return target
    }

    private fun wrapper() {
        val file = "gradle/wrapper/gradle-wrapper.properties"
        if (file !in plan.files) {
            require("gradle/wrapper/gradle-wrapper.jar" !in plan.files) { "Incomplete Gradle wrapper" }
            return
        }
        val hash = "31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26"
        val text = propertyFile(file) { key, value ->
            when (key) {
                "distributionUrl" -> {
                    once(key)
                    require(value.matches(Regex("""https\\?://services\.gradle\.org/distributions/gradle-\d+(?:\.\d+){1,2}-(?:bin|all)\.zip""")))
                    "https\\://services.gradle.org/distributions/gradle-8.10.2-bin.zip"
                }
                "distributionSha256Sum" -> {
                    once(key)
                    require(value.matches(Regex("[a-fA-F0-9]{64}")))
                    hash
                }
                "distributionBase", "zipStoreBase" -> checked(key, value, "GRADLE_USER_HOME", value)
                "distributionPath", "zipStorePath" -> checked(key, value, "wrapper/dists", value)
                "networkTimeout" -> { require(value.toInt() > 0); value }
                "validateDistributionUrl" -> checked(key, value, "true", value)
                else -> error("Unknown wrapper property $key")
            }
        }
        require("distributionUrl" in seen) { "Missing Gradle distribution" }
        val suffix = if ("distributionSha256Sum" in seen) "" else "\ndistributionSha256Sum=$hash\n"
        plan.edit(file, text + suffix, "Pin the Loom-compatible Gradle 8.10.2 distribution")
    }

    private fun propertyFile(file: String, transform: (String, String) -> String): String {
        val keys = mutableSetOf<String>()
        return Regex("""[^\r\n]+""").replace(plan.read(file)) { row ->
            val trimmed = row.value.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) return@replace row.value
            val match = requireNotNull(Regex("""(\s*([\w.]+)\s*=\s*)(\S(?:.*\S)?)(\s*)""").matchEntire(row.value)) {
                "Expected a literal key=value in $file"
            }
            val (prefix, key, value, suffix) = match.destructured
            require(keys.add(key) && !value.endsWith("\\")) { "Repeated or continued $key in $file" }
            prefix + transform(key, value) + suffix
        }
    }

    private fun once(key: String) {
        require(seen.add(key)) { "Repeated or conflicting $key" }
    }

    private fun script(file: String, settings: Boolean) {
        val text = plan.read(file)
        val output = StringBuilder()
        val blocks = mutableListOf<String>()
        var start = 0
        var i = 0
        fun statement(end: Int, opens: Boolean = false) {
            val raw = text.substring(start, end)
            val code = raw.trim()
            val scope = blocks.joinToString("/")
            if (opens) {
                require(code.isNotEmpty()) { "Missing block header" }
                val path = (blocks + code).joinToString("/")
                val allowed = if (settings) setOf("pluginManagement", "pluginManagement/repositories",
                    "pluginManagement/repositories/maven") else setOf("plugins", "dependencies", "java",
                    "repositories", "repositories/maven", "tasks.withType(JavaCompile).configureEach",
                    "tasks.withType(JavaCompile)")
                require(path in allowed) { "Unreviewed Gradle block $path" }
                once(path)
                blocks += code
                output.append(raw)
            } else if (code.isEmpty()) output.append(raw)
            else {
                val replacement = line(scope, code, settings)
                output.append(raw.replaceRange(raw.indexOf(code), raw.indexOf(code) + code.length, replacement))
            }
        }
        while (i < text.length) {
            when (val c = text[i]) {
                '\'', '"' -> {
                    val end = text.indexOf(c, i + 1)
                    require(end > i && text.substring(i + 1, end).none { it in "\\\r\n" }) { "Complex Gradle string" }
                    i = end
                }
                '/' -> {
                    require(text.startsWith("//", i)) { "Unreviewed Gradle comment or expression" }
                    statement(i)
                    start = i
                    while (i < text.length && text[i] !in "\r\n") i++
                    output.append(text.substring(start, i))
                    start = i
                    continue
                }
                '{', '}', '\r', '\n', ';' -> {
                    statement(i, c == '{')
                    if (c == '}') blocks.removeLast()
                    output.append(c)
                    start = i + 1
                }
            }
            i++
        }
        statement(i)
        require(blocks.isEmpty()) { "Unclosed Gradle block in $file" }
        if (settings) require("fabricRepository" in seen) { "Missing Fabric Loom plugin repository" }
        else plan.edit(file, output.toString(), "Retarget Fabric Loom and Java 8 compilation to Java 16")
    }

    private fun line(scope: String, code: String, settings: Boolean): String {
        if (scope.endsWith("repositories") && code in setOf("gradlePluginPortal()", "mavenCentral()")) return code
        if (scope.endsWith("repositories/maven")) {
            if (code.matches(Regex("""name\s*=\s*(['"])[\w.-]+\1"""))) return code
            val url = if (settings) "https://maven.fabricmc.net" else "https://libraries.minecraft.net"
            require(code.matches(Regex("""url\s*(?:=\s*|\s+)(['"])""" + Regex.escape(url) + """/?\1""")))
            once(if (settings) "fabricRepository" else "mojangRepository")
            return code
        }
        if (settings) {
            require(scope.isEmpty() && code.matches(Regex("""rootProject\.name\s*=\s*(['"])[\w.-]+\1""")))
            once("rootProject.name")
            return code
        }
        if (scope == "plugins") {
            val loom = Regex("""id\s+(['"])fabric-loom\1\s+version\s+(['"])(\d+\.\d+(?:\.\d+)?)\2""").matchEntire(code)
            if (loom != null) {
                once("loom")
                return code.replaceRange(loom.groups[3]!!.range, "1.8.13")
            }
            val plugin = requireNotNull(Regex("""id\s+(['"])(java|maven-publish)\1""").matchEntire(code)) {
                "Unsupported or dynamic plugin: $code"
            }
            once("plugin." + plugin.groupValues[2])
            return code
        }
        if (scope == "dependencies") {
            val match = requireNotNull(Regex("""(minecraft|mappings|modImplementation)\s+"([^"]+)"""").matchEntire(code)) {
                "Expected a single bound dependency"
            }
            val (kind, coord) = match.destructured
            val (key, pair) = coordinates.entries.single { coord.startsWith(it.value.first) }
            val (prefix, property) = pair
            val suffix = if (key == "mappings") ":v2" else ""
            require(kind == (if (key in setOf("loader", "api")) "modImplementation" else key) &&
                property in properties && listOf("", "project.").any { owner ->
                    coord == prefix + "$" + "{$owner$property}" + suffix
                }) { "Unbound dependency $coord" }
            once(key)
            return code
        }
        if (scope.isEmpty() || scope == "java") {
            val compat = Regex("""(sourceCompatibility|targetCompatibility)\s*=\s*(JavaVersion\.VERSION_1_8|1\.8|8|(['"])1\.8\3)""").matchEntire(code)
            if (compat != null) {
                once(compat.groupValues[1])
                return code.replaceRange(compat.groups[2]!!.range, "JavaVersion.VERSION_16")
            }
            val keys = mapOf("group" to "maven_group", "archivesBaseName" to "archives_base_name", "version" to "mod_version")
            for ((key, prop) in keys) if (scope.isEmpty() && code.matches(Regex("""$key\s*=\s*project\.$prop"""))) {
                require(prop in properties)
                once(key)
                return code
            }
        }
        if (scope.startsWith("tasks.withType(JavaCompile)")) {
            if (code.matches(Regex("""(?:it\.)?options\.encoding\s*=\s*(['"])UTF-8\1"""))) {
                once("encoding")
                return code
            }
            val release = Regex("""(?:it\.)?options\.release(?:\s*=\s*8|\.set\(8\))""")
            if (code.matches(release)) {
                once("release")
                return code.replace("8", "16")
            }
        }
        error("Unsupported Gradle statement in $scope: $code")
    }
}
