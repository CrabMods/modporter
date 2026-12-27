package com.modporter.rules.forge1201tofabric1201

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.routes.MigrationContext

internal data class BuildPlan(val id: String, val version: String, val files: Map<String, String>)

/** Deliberately small, whole-file Groovy grammar. Never discard the tail of an unknown block. */
internal object ForgeGradlePass {
    const val FABRIC = "0.92.6+1.20.1"
    const val LOADER = "0.16.10"

    private fun script(text: String): List<GradleDslStatement> {
        val doc = GradleDslParser.parse(text, GradleDslDialect.GROOVY).requireBalanced()
        require(doc.tokens.none { it.isTrivia || it.kind in setOf(GradleDslTokenKind.SEMICOLON,
            GradleDslTokenKind.ARROW, GradleDslTokenKind.UNKNOWN) }) { "Unsupported Gradle syntax or comment" }
        return doc.topLevelStatements
    }

    private fun GradleDslStatement.block(name: String): List<GradleDslStatement> {
        val block = requireNotNull(trailingBlock) { "Expected $name block" }
        require(block.qualifiedHeader == name && block.ownerChain == ownerChain + name &&
            block.closureParameters.isEmpty()) { "Unexpected Gradle block header" }
        return block.statements
    }

    private fun GradleDslStatement.words(): List<String> {
        require(trailingBlock == null) { "Unexpected nested Gradle block" }
        return tokens.map { it.text }
    }

    private fun settings(text: String, fabric: Boolean): String {
        val top = script(text)
        require(top.size == 2)
        val repos = top.first().block("pluginManagement").single().block("repositories")
        val central = listOf("mavenCentral", "(", ")")
        val portal = listOf("gradlePluginPortal", "(", ")")
        if (fabric) {
            require(repos.size == 3 && repos[1].words() == portal && repos[2].words() == central)
            require(repos[0].block("maven").single().words() == listOf("url", "=", "'https://maven.fabricmc.net/'"))
        } else {
            require(repos.size in 2..3 && (repos.size == 2 || repos.first().words() == central))
            require(repos[repos.size - 2].words() == portal)
            val url = repos.last().block("maven").single().words()
            require(url.size == 3 && url.take(2) == listOf("url", "=") &&
                url.last() in setOf("'https://maven.minecraftforge.net/'", "'https://maven.minecraftforge.net'"))
        }
        val assignment = top.last().words()
        require(assignment.size == 5 && assignment.take(4) == listOf("rootProject", ".", "name", "=") &&
            assignment.last().matches(Regex("'[A-Za-z0-9_-][A-Za-z0-9_.-]*'")))
        return assignment.last().drop(1).dropLast(1)
    }

    private fun build(text: String, fabric: Boolean): Boolean {
        val top = script(text)
        require(top.size == 6) { "Unexpected top-level Gradle statements" }
        val plugins = top.first().block("plugins").map { it.words() }
        require(plugins.size in 1..2)
        val library = plugins.first() == listOf("id", "'java-library'")
        require(plugins.size == 1 || library || (!fabric && plugins.first() == listOf("id", "'java'")))
        val plugin = plugins.last()
        if (fabric) {
            require(plugin == listOf("id", "'fabric-loom'", "version", "'1.8.13'"))
        } else {
            require(plugin.size == 4 && plugin.take(3) == listOf("id", "'net.minecraftforge.gradle'", "version") &&
                (plugin.last() == "'[6.0,6.2)'" || plugin.last().matches(Regex("""'6\.0\.\d+'"""))))
        }
        val assignments = top.subList(1, 3).map { it.words() }
        for ((key, property) in mapOf("version" to "mod_version", "group" to "mod_group_id")) {
            require(assignments.count { it == listOf(key, "=", "project", ".", property) ||
                (!fabric && it == listOf(key, "=", property)) } == 1) { "Missing or ambiguous $key" }
        }
        require(top[3].words() == listOf("java", ".", "toolchain", ".", "languageVersion", "=",
            "JavaLanguageVersion", ".", "of", "(", "17", ")"))
        val deps = top[5].block("dependencies").map { it.words() }
        if (fabric) {
            require(top[4].block("repositories").single().words() == listOf("mavenCentral", "(", ")"))
            require(deps == listOf(
                listOf("minecraft", "\"com.mojang:minecraft:\${project.minecraft_version}\""),
                listOf("mappings", "\"net.fabricmc:yarn:\${project.yarn_mappings}:v2\""),
                listOf("modImplementation", "\"net.fabricmc:fabric-loader:\${project.loader_version}\""),
                listOf("modImplementation", "\"net.fabricmc.fabric-api:fabric-api:\${project.fabric_version}\"")
            ))
        } else {
            val mapping = top[4].block("minecraft").single().words()
            require(mapping.dropLast(1) == listOf("mappings", "channel", ":", "'official'", ",", "version", ":") &&
                mapping.last() in setOf("minecraft_version", "'1.20.1'"))
            val forge = deps.single()
            require(forge.size == 2 && forge[0] == "minecraft" && forge[1] in setOf(
                "\"net.minecraftforge:forge:\${minecraft_version}-\${forge_version}\"", "\"net.minecraftforge:forge:1.20.1-47.4.0\""))
        }
        return library
    }

    internal fun verifyRendered(settingsText: String, buildText: String, project: String, library: Boolean) {
        require(settings(settingsText, true) == project && build(buildText, true) == library) {
            "Rendered Loom scripts disagree with the source plan"
        }
    }

    private fun properties(text: String): MutableMap<String, String> {
        val result = linkedMapOf<String, String>()
        text.lineSequence().filterNot { it.isBlank() || it.startsWith("#") }.forEach { line ->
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
        require(target.mappingMode == "yarn" && target.buildPlugin == "fabric-loom" &&
            target.buildPluginVersion == "1.8.13" && target.loaderVersion == LOADER &&
            target.gradleVersion == "8.10.2" && target.javaRelease == 17)
        val project = settings(input.getValue("settings.gradle"), false)
        val library = build(input.getValue("build.gradle"), false)
        val props = properties(input.getValue("gradle.properties"))
        val id = props.getValue("mod_id")
        val version = props.getValue("mod_version")
        require(id.matches(Regex("[a-z][a-z0-9_]{1,63}")) && id !in setOf("minecraft", "forge", "fabricloader") &&
            version.matches(Regex("""\d+\.\d+\.\d+(?:-[A-Za-z0-9.]+)?""")) &&
            props.getValue("mod_group_id").matches(Regex("""[a-zA-Z_]\w*(?:\.[a-zA-Z_]\w*)+""")) &&
            props["minecraft_version"] == "1.20.1" && props.remove("forge_version") == "47.4.0" &&
            props.keys.all { it in setOf("mod_id", "mod_version", "mod_group_id", "minecraft_version", "org.gradle.jvmargs") } &&
            props["org.gradle.jvmargs"]?.matches(Regex("-Xmx[1-9][0-9]*[GgMm]")) != false) {
            "Unsupported or inconsistent Forge 1.20.1 properties"
        }
        props["yarn_mappings"] = "1.20.1+build.10"
        props["loader_version"] = LOADER
        props["fabric_version"] = FABRIC

        val wrapper = properties(input.getValue(WRAPPER))
        val url = "https\\://services.gradle.org/distributions/gradle-8.8-bin.zip"
        val fixed = mapOf("distributionBase" to "GRADLE_USER_HOME", "distributionPath" to "wrapper/dists",
            "zipStoreBase" to "GRADLE_USER_HOME", "zipStorePath" to "wrapper/dists",
            "validateDistributionUrl" to "true", "distributionSha256Sum" to context.source.gradleDistributionSha256)
        require(wrapper.getValue("distributionUrl") in setOf(url, url.replace("\\:", ":")) &&
            wrapper.all { (key, value) -> when (key) {
                "distributionUrl" -> true
                "networkTimeout" -> value.toIntOrNull()?.let { it > 0 } == true
                else -> fixed[key] == value
            } }) { "Unproven source wrapper" }
        wrapper["distributionUrl"] = url.replace("8.8-bin", "${target.gradleVersion}-bin")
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
        val javaPlugin = if (library) "    id 'java-library'\n" else ""
        val buildText = """
            plugins {
                id 'fabric-loom' version '${target.buildPluginVersion}'
            }
            version = project.mod_version
            group = project.mod_group_id
            java.toolchain.languageVersion = JavaLanguageVersion.of(17)

            repositories { mavenCentral() }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
                modImplementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                modImplementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
            }
        """.trimIndent().replace("plugins {\n", "plugins {\n$javaPlugin")
        verifyRendered(settingsText, buildText, project, library)
        fun lines(map: Map<String, String>) = map.entries.joinToString("\n", postfix = "\n") { "${it.key}=${it.value}" }
        return BuildPlan(id, version, mapOf("build.gradle" to "$buildText\n", "settings.gradle" to "$settingsText\n",
            "gradle.properties" to lines(props), WRAPPER to lines(wrapper)))
    }
}
