package com.modporter.rules.neoforge262tofabric262

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

internal const val NEO_VERSION = "26.2.0.95"
internal const val LOADER = "0.19.5"
internal const val API = "0.161.0+26.2"
private const val LOOM = "1.17.21"
private const val WRAPPER = "gradle/wrapper/gradle-wrapper.properties"
private const val PROPS = "gradle.properties"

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
            require('=' in line && key.matches(Regex("[a-zA-Z0-9_.-]+")) && value.isNotEmpty() &&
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
        val kotlin = suffix.endsWith("kts")
        val settings = "settings$suffix"
        plan.at(Rule.BUILD, settings)
        val settingsDsl = Dsl(plan.read(settings), kotlin)
        val projectName = settingsDsl.settings()
        plan.stage(settings, """
            pluginManagement {
                repositories {
                    maven { url = uri("https://maven.fabricmc.net/") }
                    gradlePluginPortal()
                    mavenCentral()
                }
            }
            rootProject.name = "$projectName"
        """.trimIndent() + "\n", Rule.BUILD, "Resolve the unobfuscated Loom plugin from Fabric Maven")

        val path = "build$suffix"
        plan.at(Rule.BUILD, path)
        val build = Dsl(plan.read(path), kotlin)
        val declarations = build.module(mod, values)
        plan.stage(path, """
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
        """.trimIndent() + "\n", Rule.BUILD, "Replace the verified MDG module with unobfuscated Loom")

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

private class Dsl(text: String, private val kotlin: Boolean) {
    private val tokens = mutableListOf<String>()
    private var index = 0
    lateinit var javaPlugin: String
        private set

    init {
        // No interpolation, slashy strings, line continuations, nested comments or opaque blocks.
        val token = Regex("""\s+|//[^\r\n]*|/\*(?:(?!/\*|\*/)[\s\S])*\*/|"[^"\r\n\\$]*"|'[^'\r\n\\$]*'|[A-Za-z_0-9]+|[.{}()=;]""")
        var offset = 0
        while (offset < text.length) {
            val raw = requireNotNull(token.matchAt(text, offset)) { "Unsupported Gradle syntax at offset $offset" }.value
            offset += raw.length
            if (!raw.isBlank() && !raw.startsWith('/')) {
                require(!kotlin || !raw.startsWith('\'')) { "Groovy string in Kotlin DSL" }
                tokens.add(raw)
            }
        }
    }

    private fun eat(token: String): Boolean {
        if (tokens.getOrNull(index) != token) return false
        index++
        return true
    }

    private fun expect(vararg sequence: String) {
        for (token in sequence) require(eat(token)) { "Expected $token at Gradle token $index, saw ${tokens.getOrNull(index)}" }
    }

    private fun literal(): String {
        val value = tokens.getOrNull(index++)
        require(value != null && (value.startsWith('"') || value.startsWith('\''))) { "Expected literal at token $index" }
        return value.drop(1).dropLast(1)
    }

    private fun done() {
        eat(";")
        require(index == tokens.size) { "Unsupported trailing Gradle tokens at $index" }
    }

    fun settings(): String {
        if (eat("pluginManagement")) {
            expect("{", "repositories", "{")
            val seen = mutableSetOf<String>()
            while (!eat("}")) {
                val name = tokens[index++]
                require(seen.add(name)) { "Repeated repository $name" }
                when (name) {
                    "gradlePluginPortal", "mavenCentral" -> expect("(", ")")
                    "maven" -> {
                        expect("{")
                        if (eat("name")) {
                            expect("=")
                            require(literal() == "NeoForged")
                            eat(";")
                        }
                        expect("url", "=")
                        val uri = eat("uri")
                        if (uri) expect("(")
                        require(literal().removeSuffix("/") == "https://maven.neoforged.net/releases")
                        if (uri) expect(")")
                        eat(";")
                        expect("}")
                    }
                    else -> error("Unsupported repository policy $name")
                }
                eat(";")
            }
            expect("}")
            eat(";")
        }
        expect("rootProject", ".", "name", "=")
        val name = literal()
        require(name.matches(Regex("[A-Za-z0-9_.-]+"))) { "Dynamic project name" }
        done()
        return name
    }

    fun module(mod: ModInfo, props: Map<String, String>): String {
        expect("plugins", "{")
        val plugins = mutableSetOf<String>()
        while (!eat("}")) {
            val plugin = if (kotlin && eat("java")) "java" else {
                expect("id")
                val parens = eat("(")
                require(parens || !kotlin)
                val id = literal()
                if (parens) expect(")")
                id
            }
            require(plugins.add(plugin)) { "Duplicate plugin $plugin" }
            when (plugin) {
                "java", "java-library" -> javaPlugin = plugin
                "net.neoforged.moddev" -> {
                    expect("version")
                    require(literal() == "2.0.151") { "Unpinned ModDevGradle version" }
                }
                else -> error("Unsupported plugin $plugin")
            }
            eat(";")
        }
        require("net.neoforged.moddev" in plugins && plugins.size == 2) { "Expected MDG and one explicit Java plugin" }
        val seen = mutableSetOf<String>()
        val declarations = mutableListOf<String>()
        eat(";")
        while (index < tokens.size) {
            val name = tokens[index++]
            require(seen.add(name)) { "Repeated Gradle declaration $name" }
            when (name) {
                "group", "version" -> {
                    expect("=")
                    val key = if (name == "group") "mod_group_id" else "mod_version"
                    val value = if (!kotlin && eat("project")) {
                        expect(".", key)
                        props.getValue(key)
                    } else literal()
                    require(value.matches(Regex("[A-Za-z0-9_.+-]+")) && (name != "version" || value == mod.version)) {
                        "Dynamic or conflicting $name"
                    }
                    declarations.add("$name = \"$value\"")
                }
                "java" -> {
                    expect(".", "toolchain", ".", "languageVersion")
                    val setter = eat(".")
                    if (setter) expect("set", "(") else expect("=")
                    expect("JavaLanguageVersion", ".", "of", "(", "25", ")")
                    if (setter) expect(")")
                }
                "neoForge" -> {
                    expect("{", "version", "=")
                    if (!kotlin && eat("project")) expect(".", "neo_version")
                    else require(literal() == NEO_VERSION) { "Unexpected NeoForge version" }
                    eat(";")
                    if (!kotlin && eat("mods")) {
                        expect("{", mod.id, "{", "sourceSet", "(", "sourceSets", ".", "main", ")")
                        eat(";")
                        expect("}", "}")
                    }
                    expect("}")
                }
                else -> error("Unsupported top-level Gradle declaration $name")
            }
            eat(";")
        }
        require("neoForge" in seen) { "Missing neoForge configuration" }
        return declarations.joinToString("\n            ")
    }
}
