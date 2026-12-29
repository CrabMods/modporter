package com.modporter.rules.forge1192tofabric1192

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslStatementKind
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.routes.MigrationContext

internal data class BuildPlan(val id: String, val version: String, val files: Map<String, String>)

/** Exact policy over the shared Groovy parser. Every statement in every admitted scope must be owned. */
internal object ForgeGradlePass {
    const val FABRIC = "0.77.0+1.19.2"
    const val LOADER = "0.16.10"

    private fun script(text: String): List<GradleDslStatement> {
        require(text.all { it == '\n' || it == '\r' || it == '\t' || it in ' '..'~' } && '\\' !in text) {
            "Unsupported Gradle escape or control character"
        }
        val doc = GradleDslParser.parse(text, GradleDslDialect.GROOVY).requireBalanced()
        require(doc.tokens.none { it.isTrivia || it.kind in setOf(GradleDslTokenKind.UNKNOWN,
            GradleDslTokenKind.SEMICOLON, GradleDslTokenKind.ARROW) }) { "Unsupported Gradle tokens or comments" }
        // A closing brace ends a parser statement even if a Groovy command continues on that line.
        for (scope in listOf(doc.topLevelStatements) + doc.allBlocks.map { it.statements }) {
            for ((left, right) in scope.zipWithNext()) {
                require(text.substring(left.endOffset, right.startOffset).any { it == '\n' || it == '\r' }) {
                    "Expected separate Groovy statements"
                }
            }
        }
        return doc.topLevelStatements
    }

    private fun GradleDslStatement.block(name: String): List<GradleDslStatement> {
        require(statementKind == GradleDslStatementKind.BLOCK && tokens.single().text == name) {
            "Expected unconditional $name block"
        }
        return requireNotNull(trailingBlock).statements
    }

    private fun GradleDslStatement.words(): List<String> {
        require(trailingBlock == null) { "Unexpected nested Gradle block" }
        // The lexer also recognizes adjacent command tokens. Keep the command separators mandatory.
        for ((left, right) in tokens.zipWithNext()) {
            if (left.kind in setOf(GradleDslTokenKind.STRING, GradleDslTokenKind.IDENTIFIER) &&
                right.kind in setOf(GradleDslTokenKind.STRING, GradleDslTokenKind.IDENTIFIER)) {
                require(right.startOffset > left.endOffset) { "Missing Groovy command separator" }
            }
        }
        return tokens.map { it.text }
    }

    private fun readSettings(text: String, fabric: Boolean): String {
        val top = script(text)
        require(top.size == 2 && top[1].assignmentTarget == "rootProject.name")
        val name = top[1].words()
        require(name.dropLast(1) == listOf("rootProject", ".", "name", "=") && name.last().matches(Regex("'[A-Za-z0-9_-][A-Za-z0-9_.-]*'"))) {
            "Expected a literal project name"
        }
        val repos = top[0].block("pluginManagement").single().block("repositories")
        val central = listOf("mavenCentral", "(", ")")
        val portal = listOf("gradlePluginPortal", "(", ")")
        if (fabric) {
            require(repos.size == 3 && repos[1].words() == portal && repos[2].words() == central)
        } else {
            require(repos.size in 2..3 && (repos.size == 2 || repos.first().words() == central) &&
                repos[repos.size - 2].words() == portal)
        }
        val maven = if (fabric) repos.first() else repos.last()
        val url = maven.block("maven").single().words()
        val host = if (fabric) "maven.fabricmc.net" else "maven.minecraftforge.net"
        require(url.size == 3 && url.take(2) == listOf("url", "=") &&
            url.last() in setOf("'https://$host/'", "'https://$host'")) { "Unproven plugin repository" }
        return name.last().removeSurrounding("'")
    }

    private fun readBuild(text: String, fabric: Boolean): Boolean {
        val top = script(text)
        require(top.size == 6) { "Unexpected top-level Gradle statements" }
        val plugins = top[0].block("plugins").map { it.words() }
        require(plugins.size in 1..2)
        val library = plugins.size == 2 && plugins.first() == listOf("id", "'java-library'")
        require(plugins.size == 1 || library || (!fabric && plugins.first() == listOf("id", "'java'")))
        val plugin = plugins.last()
        require(plugin.size == 4 && plugin[0] == "id" && plugin[2] == "version")
        if (fabric) {
            require(plugin[1] == "'fabric-loom'" && plugin[3] == "'1.8.13'")
        } else {
            require(plugin[1] == "'net.minecraftforge.gradle'" &&
                plugin[3].matches(Regex("""'(?:\[6\.0,6\.2\)|6\.0\.\d+)'"""))) { "Unproven ForgeGradle version" }
        }
        val assignments = top.subList(1, 3)
        require(assignments.map { it.assignmentTarget }.toSet() == setOf("version", "group"))
        for (stmt in assignments) {
            val key = requireNotNull(stmt.assignmentTarget)
            val prop = if (key == "version") "mod_version" else "mod_group_id"
            val words = stmt.words()
            require(words == listOf(key, "=", "project", ".", prop) ||
                (!fabric && words == listOf(key, "=", prop))) { "Unproven project property" }
        }
        require(top[3].words() == listOf("java", ".", "toolchain", ".", "languageVersion", "=",
            "JavaLanguageVersion", ".", "of", "(", "17", ")")) { "Expected Java 17" }
        val deps = top[5].block("dependencies").map { it.words() }
        if (fabric) {
            require(top[4].block("repositories").single().words() == listOf("mavenCentral", "(", ")"))
            require(deps == listOf(
                listOf("minecraft", "\"com.mojang:minecraft:\${project.minecraft_version}\""),
                listOf("mappings", "\"net.fabricmc:yarn:\${project.yarn_mappings}:v2\""),
                listOf("modImplementation", "\"net.fabricmc:fabric-loader:\${project.loader_version}\""),
                listOf("modImplementation", "\"net.fabricmc.fabric-api:fabric-api:\${project.fabric_version}\"")
            )) { "Unexpected Loom dependencies" }
        } else {
            val mappings = top[4].block("minecraft").single().words()
            require(mappings.size == 8 && mappings.take(7) ==
                listOf("mappings", "channel", ":", "'official'", ",", "version", ":") &&
                mappings.last() in setOf("minecraft_version", "'1.19.2'")) { "Expected official 1.19.2 mappings" }
            val forge = deps.single()
            require(forge.size == 2 && forge.first() == "minecraft" && forge.last() in setOf(
                "\"net.minecraftforge:forge:\${minecraft_version}-\${forge_version}\"",
                "\"net.minecraftforge:forge:1.19.2-43.5.0\"")) { "Unproven Forge dependency" }
        }
        return library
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

    fun plan(input: Map<String, String>, context: MigrationContext, checking: (String) -> Unit): BuildPlan {
        val source = context.source
        require(source.mappingMode == "mojang-mapped" && source.buildPlugin == "net.minecraftforge.gradle" &&
            source.buildPluginVersion == "[6.0,6.2)" && source.loaderVersion == "43.5.0" &&
            source.gradleVersion == "8.8" && source.javaRelease == 17) { "Unknown Forge 1.19.2 profile" }
        val target = context.target
        require(target.mappingMode == "yarn" && target.buildPlugin == "fabric-loom" &&
            target.buildPluginVersion == "1.8.13" && target.loaderVersion == LOADER &&
            target.gradleVersion == "8.10.2" && target.javaRelease == 17)
        checking("settings.gradle")
        val project = readSettings(input.getValue("settings.gradle"), fabric = false)
        checking("build.gradle")
        val library = readBuild(input.getValue("build.gradle"), fabric = false)
        checking("gradle.properties")
        val props = properties(input.getValue("gradle.properties"))
        val id = props.getValue("mod_id")
        val version = props.getValue("mod_version")
        require(id.matches(Regex("[a-z][a-z0-9_]{1,63}")) && id !in setOf("minecraft", "forge", "java", "fabricloader", "fabric") &&
            version.matches(Regex("""\d+\.\d+\.\d+(?:-[A-Za-z0-9.]+)?""")) &&
            props.getValue("mod_group_id").matches(Regex("""[a-zA-Z_]\w*(?:\.[a-zA-Z_]\w*)+""")) &&
            props["minecraft_version"] == "1.19.2" && props.remove("forge_version") == "43.5.0" &&
            props.keys.all { it in setOf("mod_id", "mod_version", "mod_group_id", "minecraft_version", "org.gradle.jvmargs") } &&
            props["org.gradle.jvmargs"]?.matches(Regex("-Xmx[1-9][0-9]*[GgMm]")) != false) {
            "Unsupported or inconsistent Forge 1.19.2 properties"
        }
        props["yarn_mappings"] = "1.19.2+build.28"
        props["loader_version"] = LOADER
        props["fabric_version"] = FABRIC

        checking(WRAPPER)
        val wrapper = properties(input.getValue(WRAPPER))
        val url = "https\\://services.gradle.org/distributions/gradle-8.8-bin.zip"
        val fixed = mapOf("distributionBase" to "GRADLE_USER_HOME", "distributionPath" to "wrapper/dists",
            "zipStoreBase" to "GRADLE_USER_HOME", "zipStorePath" to "wrapper/dists",
            "validateDistributionUrl" to "true", "distributionSha256Sum" to context.source.gradleDistributionSha256)
        require(wrapper.keys.containsAll(setOf("distributionBase", "distributionPath", "zipStoreBase", "zipStorePath")) &&
            wrapper.getValue("distributionUrl") in setOf(url, url.replace("\\:", ":")) &&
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
        checking("settings.gradle")
        require(readSettings(settingsText, fabric = true) == project)
        checking("build.gradle")
        require(readBuild(buildText, fabric = true) == library)
        fun lines(map: Map<String, String>) = map.entries.joinToString("\n", postfix = "\n") { "${it.key}=${it.value}" }
        return BuildPlan(id, version, mapOf("build.gradle" to "$buildText\n", "settings.gradle" to "$settingsText\n",
            "gradle.properties" to lines(props), WRAPPER to lines(wrapper)))
    }
}
