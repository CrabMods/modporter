package com.modporter.rules.forge1182tofabric1182

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.routes.MigrationContext

internal data class BuildPlan(val id: String, val version: String, val files: Map<String, String>)

/** Deliberately small, whole-file Groovy grammar. Never discard the tail of an unknown block. */
internal object ForgeGradlePass {
    const val FABRIC = "0.77.0+1.18.2"
    const val LOADER = "0.16.10"

    private fun script(text: String): List<GradleDslStatement> {
        require(text.all { it == '\n' || it == '\r' || it == '\t' || it in ' '..'~' } && '\\' !in text) {
            "Unsupported Gradle escape or control character"
        }
        val doc = GradleDslParser.parse(text, GradleDslDialect.GROOVY).requireBalanced()
        require(doc.tokens.none { it.isTrivia || it.kind in setOf(GradleDslTokenKind.SEMICOLON,
            GradleDslTokenKind.ARROW, GradleDslTokenKind.UNKNOWN) }) { "Unsupported Gradle token or comment" }
        doc.tokens.zipWithNext().forEach { (left, right) ->
            if ((left.kind == GradleDslTokenKind.IDENTIFIER && right.kind == GradleDslTokenKind.STRING) ||
                (left.kind == GradleDslTokenKind.STRING && right.kind == GradleDslTokenKind.IDENTIFIER)) {
                require(left.endOffset < right.startOffset) { "Missing Gradle command separator" }
            }
        }
        // A closing brace alone must not split two adjacent expressions into separate statements.
        for (scope in listOf(doc.topLevelStatements) + doc.allBlocks.map { it.statements }) {
            scope.zipWithNext().forEach { (a, b) ->
                require('\n' in text.substring(a.endOffset, b.startOffset)) { "Missing Gradle statement boundary" }
            }
        }
        return doc.topLevelStatements
    }

    private fun GradleDslStatement.block(name: String): List<GradleDslStatement> {
        require(tokens.map { it.text } == listOf(name)) { "Expected direct $name block" }
        return requireNotNull(trailingBlock) { "Missing $name body" }.statements
    }

    private fun GradleDslStatement.words(): List<String> {
        require(trailingBlock == null) { "Unexpected nested Gradle logic" }
        return tokens.map { it.text }
    }

    private fun settings(text: String, target: Boolean): String {
        val top = script(text)
        require(top.size == 2)
        val repos = top[0].block("pluginManagement").single().block("repositories")
        val central = listOf("mavenCentral", "(", ")")
        val portal = listOf("gradlePluginPortal", "(", ")")
        if (target) {
            require(repos.size == 3 && repos[0].block("maven").single().words() ==
                listOf("url", "=", "'https://maven.fabricmc.net/'") &&
                repos[1].words() == portal && repos[2].words() == central)
        } else {
            require(repos.size in 2..3 && (repos.size == 2 || repos[0].words() == central) &&
                repos[repos.size - 2].words() == portal)
            val url = repos.last().block("maven").single().words()
            require(url in listOf(listOf("url", "=", "'https://maven.minecraftforge.net/'"),
                listOf("url", "=", "'https://maven.minecraftforge.net'")))
        }
        val name = top[1].words()
        require(name.dropLast(1) == listOf("rootProject", ".", "name", "=") &&
            name.last().matches(Regex("'[A-Za-z0-9_-][A-Za-z0-9_.-]*'"))) { "Unproven project name" }
        return name.last().removeSurrounding("'")
    }

    private fun build(text: String, loom: String? = null): Boolean {
        val top = script(text)
        require(top.size == 6)
        val plugins = top[0].block("plugins").map { it.words() }
        require(plugins.size in 1..2)
        val java = if (plugins.size == 2) plugins.first() else null
        require(java == null || java == listOf("id", "'java-library'") ||
            (loom == null && java == listOf("id", "'java'")))
        val plugin = plugins.last()
        if (loom == null) {
            require(plugin.dropLast(1) == listOf("id", "'net.minecraftforge.gradle'", "version") &&
                plugin.last().matches(Regex("""'(?:\[6\.0,6\.2\)|6\.0\.\d+)'""")))
        } else {
            require(plugin == listOf("id", "'fabric-loom'", "version", "'$loom'"))
        }
        val assignments = top.slice(1..2)
        require(assignments.map { it.assignmentTarget }.toSet() == setOf("version", "group"))
        for (stmt in assignments) {
            val key = requireNotNull(stmt.assignmentTarget)
            val value = if (key == "version") "mod_version" else "mod_group_id"
            require(stmt.words() == listOf(key, "=", "project", ".", value) ||
                (loom == null && stmt.words() == listOf(key, "=", value)))
        }
        require(top[3].words() == listOf("java", ".", "toolchain", ".", "languageVersion", "=",
            "JavaLanguageVersion", ".", "of", "(", "17", ")"))
        val deps = top[5].block("dependencies").map { it.words() }
        if (loom == null) {
            val mappings = top[4].block("minecraft").single().words()
            require(mappings.dropLast(1) == listOf("mappings", "channel", ":", "'official'", ",", "version", ":") &&
                mappings.last() in setOf("minecraft_version", "'1.18.2'"))
            require(deps.single() in listOf(
                listOf("minecraft", "\"net.minecraftforge:forge:\${minecraft_version}-\${forge_version}\""),
                listOf("minecraft", "\"net.minecraftforge:forge:1.18.2-40.3.0\"")))
        } else {
            require(top[4].block("repositories").single().words() == listOf("mavenCentral", "(", ")"))
            require(deps == listOf(
                listOf("minecraft", "\"com.mojang:minecraft:\${project.minecraft_version}\""),
                listOf("mappings", "\"net.fabricmc:yarn:\${project.yarn_mappings}:v2\""),
                listOf("modImplementation", "\"net.fabricmc:fabric-loader:\${project.loader_version}\""),
                listOf("modImplementation", "\"net.fabricmc.fabric-api:fabric-api:\${project.fabric_version}\"")))
        }
        return java == listOf("id", "'java-library'")
    }

    private fun properties(text: String): MutableMap<String, String> {
        val result = linkedMapOf<String, String>()
        text.lineSequence().filterNot { it.matches(Regex("[ \t]*")) || it.startsWith("#") }.forEach { line ->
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

    fun plan(input: Map<String, String>, context: MigrationContext, inspecting: (String) -> Unit): BuildPlan {
        require(context.source.mappingMode == "mojang-mapped" && context.source.loaderVersion == "40.3.0" &&
            context.source.javaRelease == 17 && context.source.gradleVersion == "8.8" &&
            context.source.buildPlugin == "net.minecraftforge.gradle") { "Mismatched Forge profile" }
        val target = context.target
        require(target.mappingMode == "yarn" && target.buildPlugin == "fabric-loom" &&
            target.buildPluginVersion == "1.8.13" && target.loaderVersion == LOADER &&
            target.gradleVersion == "8.10.2" && target.javaRelease == 17)
        inspecting("settings.gradle")
        val project = settings(input.getValue("settings.gradle"), target = false)
        inspecting("build.gradle")
        val library = build(input.getValue("build.gradle"))
        inspecting("gradle.properties")
        val props = properties(input.getValue("gradle.properties"))
        val id = props.getValue("mod_id")
        val version = props.getValue("mod_version")
        require(id.matches(Regex("[a-z][a-z0-9_]{1,63}")) && id !in setOf("minecraft", "forge", "fabricloader", "fabric", "java") &&
            version.matches(Regex("""\d+\.\d+\.\d+(?:-[A-Za-z0-9.]+)?""")) &&
            props.getValue("mod_group_id").matches(Regex("""[a-zA-Z_]\w*(?:\.[a-zA-Z_]\w*)+""")) &&
            props["minecraft_version"] == "1.18.2" && props.remove("forge_version") == "40.3.0" &&
            props.keys.all { it in setOf("mod_id", "mod_version", "mod_group_id", "minecraft_version", "org.gradle.jvmargs") } &&
            props["org.gradle.jvmargs"]?.matches(Regex("-Xmx[1-9][0-9]*[GgMm]")) != false) {
            "Unsupported or inconsistent Forge 1.18.2 properties"
        }
        props["yarn_mappings"] = "1.18.2+build.4"
        props["loader_version"] = LOADER
        props["fabric_version"] = FABRIC

        inspecting(WRAPPER)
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
        fun lines(key: String, values: Map<String, String>): String = buildString {
            val remaining = values.toMutableMap()
            for (line in input.getValue(key).lines()) {
                if (line.startsWith("#")) appendLine(line)
                else {
                    val name = line.substringBefore('=')
                    remaining.remove(name)?.let { appendLine("$name=$it") }
                }
            }
            remaining.forEach { (name, value) -> appendLine("$name=$value") }
        }
        inspecting("settings.gradle")
        require(settings(settingsText, target = true) == project)
        inspecting("build.gradle")
        require(build(buildText, target.buildPluginVersion) == library)
        return BuildPlan(id, version, mapOf("build.gradle" to "$buildText\n", "settings.gradle" to "$settingsText\n",
            "gradle.properties" to lines("gradle.properties", props), WRAPPER to lines(WRAPPER, wrapper)))
    }
}
