package com.modporter.rules.forge1165tofabric1165

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslDocument
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.routes.MigrationContext

internal data class BuildPlan(val id: String, val version: String, val files: Map<String, String>)

/** Deliberately small, whole-file Groovy grammar. Never discard the tail of an unknown block. */
internal object ForgeGradlePass {
    const val FABRIC = "0.42.0+1.16"
    const val LOADER = "0.16.10"

    private fun parse(text: String): GradleDslDocument {
        val script = GradleDslParser.parse(text, GradleDslDialect.GROOVY).requireBalanced()
        require(script.tokens.none { it.isTrivia || it.kind in setOf(GradleDslTokenKind.UNKNOWN,
            GradleDslTokenKind.SEMICOLON, GradleDslTokenKind.ARROW) }) { "Unsupported Gradle syntax or comment" }
        // Adjacent closures on one Groovy line can form a command chain.
        fun separated(statements: List<GradleDslStatement>) = statements.zipWithNext().all { (a, b) ->
            '\n' in text.substring(a.endOffset, b.startOffset)
        }
        require(separated(script.topLevelStatements) && script.allBlocks.all { separated(it.statements) }) {
            "Expected separate Gradle statements"
        }
        return script
    }

    private fun GradleDslStatement.block(name: String): List<GradleDslStatement> {
        require(tokens.map { it.text } == listOf(name)) { "Expected a direct $name block" }
        return requireNotNull(trailingBlock) { "Missing $name block" }.statements
    }

    private fun GradleDslStatement.line(): List<String> {
        require(trailingBlock == null) { "Unexpected nested Gradle block" }
        return tokens.map { it.text }
    }

    private fun projectName(text: String): String {
        val name = parse(text).topLevelStatements.single().line()
        require(name.size == 5 && name.take(4) == listOf("rootProject", ".", "name", "=") &&
            name.last().matches(Regex("'[A-Za-z0-9_-][A-Za-z0-9_.-]*'"))) { "Expected a literal root project name" }
        return name.last().removeSurrounding("'")
    }

    private fun sourcePlugin(text: String): String? {
        val statements = parse(text).topLevelStatements
        require(statements.size in 7..8) { "Unexpected ForgeGradle statements" }
        val script = statements.first().block("buildscript")
        require(script.size == 2)
        val repos = script.first().block("repositories")
        require(repos.size == 2 && repos.last().line() == listOf("mavenCentral", "(", ")"))
        val url = repos.first().block("maven").single().line()
        require(url.size == 3 && url.take(2) == listOf("url", "=") &&
            url.last() in setOf("'https://maven.minecraftforge.net/'", "'https://maven.minecraftforge.net'"))
        val cp = script.last().block("dependencies").single().line()
        require(cp.size == 2 && cp.first() == "classpath" &&
            cp.last().matches(Regex("""'net\.minecraftforge\.gradle:ForgeGradle:4\.1\.(?:\+|\d+)'""")))
        val plugin = listOf("apply", "plugin", ":")
        val java = if (statements.size == 8) {
            val apply = statements[1].line()
            require(apply.size == 4 && apply.take(3) == plugin && apply.last() in setOf("'java'", "'java-library'"))
            apply.last().removeSurrounding("'")
        } else null
        val body = statements.takeLast(6)
        require(body[0].line() == plugin + "'net.minecraftforge.gradle'")
        for ((i, key) in listOf("version" to "mod_version", "group" to "mod_group_id").withIndex()) {
            val lhs = listOf(key.first, "=")
            require(body[i + 1].line() in listOf(lhs + key.second, lhs + listOf("project", ".", key.second)))
        }
        val level = body[3].line()
        require(level.take(4) == listOf("sourceCompatibility", "=", "targetCompatibility", "=") &&
            level.drop(4) in listOf(listOf("'1.8'"), listOf("JavaVersion", ".", "VERSION_1_8")))
        require(body[4].block("minecraft").single().line() ==
            listOf("mappings", "channel", ":", "'snapshot'", ",", "version", ":", "'20210309-1.16.5'"))
        val mc = body[5].block("dependencies").single().line()
        require(mc.size == 2 && mc.first() == "minecraft" && mc.last() in setOf(
            "\"net.minecraftforge:forge:\${minecraft_version}-\${forge_version}\"",
            "'net.minecraftforge:forge:1.16.5-36.2.42'"))
        return java
    }

    private fun properties(text: String): MutableMap<String, String> {
        val result = linkedMapOf<String, String>()
        text.lineSequence().filterNot { it.isBlank() }.forEach { line ->
            val pair = requireNotNull(Regex("""([a-zA-Z0-9_.]+)=([^\r\n]+)""").matchEntire(line)) {
                "Expected simple key=value properties"
            }
            val (key, value) = pair.destructured
            require(result.put(key, value) == null && !value.endsWith('\\') && value == value.trim()) {
                "Ambiguous property $key"
            }
        }
        return result
    }

    fun plan(input: Map<String, String>, context: MigrationContext): BuildPlan {
        val target = context.target
        require(context.source.javaRelease == 8 && context.source.mappingMode == "mcp-srg" &&
            context.source.loaderVersion == "36.2.42" && context.source.gradleVersion == "6.8.3" &&
            context.source.buildPlugin == "net.minecraftforge.gradle" && context.source.buildPluginVersion == "4.1.+")
        require(target.mappingMode == "yarn" && target.buildPlugin == "fabric-loom" &&
            target.buildPluginVersion == "1.8.13" && target.loaderVersion == LOADER &&
            target.gradleVersion == "8.10.2" && target.javaRelease == 8)
        val project = projectName(input.getValue("settings.gradle"))
        val plugin = sourcePlugin(input.getValue("build.gradle"))
        val props = properties(input.getValue("gradle.properties"))
        val id = props.getValue("mod_id")
        val version = props.getValue("mod_version")
        require(id.matches(Regex("[a-z][a-z0-9_]{1,63}")) && id !in setOf("minecraft", "forge", "fabric", "fabricloader", "java") &&
            version.matches(Regex("""\d+\.\d+\.\d+(?:-[A-Za-z0-9.]+)?""")) &&
            props.getValue("mod_group_id").matches(Regex("""[a-zA-Z_]\w*(?:\.[a-zA-Z_]\w*)+""")) &&
            props["minecraft_version"] == "1.16.5" && props.remove("forge_version") == "36.2.42" &&
            props.keys.all { it in setOf("mod_id", "mod_version", "mod_group_id", "minecraft_version", "org.gradle.jvmargs") } &&
            props["org.gradle.jvmargs"]?.matches(Regex("-Xmx[1-9][0-9]*[GgMm]")) != false) {
            "Unsupported or inconsistent Forge 1.16.5 properties"
        }
        props["yarn_mappings"] = "1.16.5+build.10"
        props["loader_version"] = LOADER
        props["fabric_version"] = FABRIC

        val wrapper = properties(input.getValue(WRAPPER))
        val url = "https\\://services.gradle.org/distributions/gradle-6.8.3-bin.zip"
        val fixed = mapOf("distributionBase" to "GRADLE_USER_HOME", "distributionPath" to "wrapper/dists",
            "zipStoreBase" to "GRADLE_USER_HOME", "zipStorePath" to "wrapper/dists",
            "validateDistributionUrl" to "true",
            "distributionSha256Sum" to "7faa7198769f872826c8ef4f1450f839ec27f0b4d5d1e51bade63667cbccd205")
        require(wrapper.getValue("distributionUrl") in setOf(url, url.replace("\\:", ":")) &&
            wrapper.all { (key, value) -> when (key) {
                "distributionUrl" -> true
                "networkTimeout" -> value.toIntOrNull()?.let { it > 0 } == true
                else -> fixed[key] == value
            } }) { "Unproven source wrapper" }
        wrapper["distributionUrl"] = url.replace("6.8.3-bin", "${target.gradleVersion}-bin")
        wrapper["distributionSha256Sum"] = requireNotNull(target.gradleDistributionSha256)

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
        val javaPlugin = plugin?.let { "    id '$it'\n" }.orEmpty()
        val buildText = """
            plugins {
                id 'fabric-loom' version '${target.buildPluginVersion}'
            }
            version = project.mod_version
            group = project.mod_group_id
            java {
                sourceCompatibility = JavaVersion.VERSION_1_8
                targetCompatibility = JavaVersion.VERSION_1_8
            }
            tasks.withType(JavaCompile).configureEach { options.release = 8 }

            repositories { mavenCentral() }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
                modImplementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                modImplementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
            }
        """.trimIndent().replace("plugins {\n", "plugins {\n$javaPlugin")
        val rendered = parse(buildText)
        require(rendered.statementsIn("plugins").size == if (plugin == null) 1 else 2)
        require(rendered.statementsIn("dependencies").map { it.line().first() } ==
            listOf("minecraft", "mappings", "modImplementation", "modImplementation"))
        require(parse(settingsText).statementsIn("pluginManagement", "repositories").size == 3)
        fun lines(map: Map<String, String>) = map.entries.joinToString("\n", postfix = "\n") { "${it.key}=${it.value}" }
        return BuildPlan(id, version, mapOf("build.gradle" to "$buildText\n", "settings.gradle" to "$settingsText\n",
            "gradle.properties" to lines(props), WRAPPER to lines(wrapper)))
    }
}
