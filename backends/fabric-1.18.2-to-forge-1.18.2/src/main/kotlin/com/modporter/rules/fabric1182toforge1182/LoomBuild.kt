package com.modporter.rules.fabric1182toforge1182

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslStatementKind
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.platforms.PlatformProfile
import com.modporter.routes.MigrationContext

// Consume direct children in order. A matching name elsewhere in the tree cannot
// satisfy a requirement, and leaving any statement unconsumed vetoes the script.
private class GradleScope(private val script: String, private val statements: List<GradleDslStatement>) {
    private var index = 0
    val nextName get() = statements.getOrNull(index)?.headName

    fun <T> consume(read: GradleScope.() -> T): T {
        val result = read()
        require(index == statements.size) { "Unexpected Gradle statement" }
        return result
    }

    private fun next() = requireNotNull(statements.getOrNull(index++)) { "Missing Gradle statement" }

    fun block(vararg headers: String, read: GradleScope.() -> Unit) {
        val block = requireNotNull(next().trailingBlock) { "Expected Gradle block" }
        require(block.qualifiedHeader in headers) { "Unexpected Gradle block header" }
        GradleScope(script, block.statements).consume(read)
    }

    fun assignment(target: String): String {
        val statement = next()
        require(statement.tokens.count { it.kind == GradleDslTokenKind.ASSIGN } == 1 &&
            statement.assignmentTarget == target && statement.trailingBlock == null) {
            "Expected assignment to $target"
        }
        return requireNotNull(statement.assignmentValueSpan) { "Missing assignment value" }.slice(script)
    }

    fun call(): GradleDslStatement = next().also {
        require(it.statementKind == GradleDslStatementKind.CALL) { "Expected a direct Gradle call" }
    }

    fun expectCall(text: String) {
        require(call().rawText == text) { "Unexpected Gradle call or arguments" }
    }

    fun pluginPin(plugin: String): String {
        val tokens = call().tokens
        require(tokens.size == 4 && tokens[0].text == "id" && tokens[1].text.quotes(plugin) &&
            tokens[2].text == "version" && tokens[3].kind == GradleDslTokenKind.STRING &&
            tokens.zipWithNext().all { (a, b) -> a.endOffset < b.startOffset }) {
            "Expected a single pinned plugin declaration"
        }
        return tokens[3].text
    }

    fun projectBindings(archive: Boolean, javaRelease: Int) {
        require(assignment("version") == "project.mod_version" && assignment("group") == "project.maven_group") {
            "Unproven project version or group"
        }
        if (archive) block("base") {
            require(assignment("archivesName") == "project.archives_base_name") { "Unproven archive name binding" }
        }
        require(assignment("java.toolchain.languageVersion") == "JavaLanguageVersion.of($javaRelease)") {
            "Unproven Java toolchain"
        }
    }
}

private fun <T> groovy(text: String, read: GradleScope.() -> T): T {
    require(text.all { it == '\n' || it == '\r' || it == '\t' || it in ' '..'~' } && '\\' !in text) {
        "Unsupported Gradle escape or control character"
    }
    val document = GradleDslParser.parse(text, GradleDslDialect.GROOVY).requireBalanced()
    // These tokens can disappear during statement splitting or parameter extraction.
    require(document.tokens.none { it.isTrivia || it.kind == GradleDslTokenKind.SEMICOLON ||
        it.kind == GradleDslTokenKind.ARROW || it.kind == GradleDslTokenKind.UNKNOWN }) { "Unsupported comment, separator or closure parameters" }
    for (scope in listOf(document.topLevelStatements) + document.allBlocks.map { it.statements }) {
        for ((left, right) in scope.zipWithNext()) {
            require('\n' in text.substring(left.endOffset, right.startOffset)) { "Missing Gradle statement boundary" }
        }
    }
    return GradleScope(text, document.topLevelStatements).consume(read)
}

private fun String.quotes(value: String) = this == "'$value'" || this == "\"$value\""

internal data class LoomBuild(
    val properties: Map<String, String>,
    val yarn: Boolean,
    val api: Boolean,
    val expandVersion: Boolean,
) {
    companion object {
        private const val WRAPPER = "gradle/wrapper/gradle-wrapper.properties"
        private val identity = Regex("[A-Za-z0-9_][A-Za-z0-9_.+-]*")

        private fun properties(text: String): Map<String, String> {
            val result = linkedMapOf<String, String>()
            for (line in text.lines()) {
                if (line.isBlank() || line.trimStart().startsWith("#") || line.trimStart().startsWith("!")) continue
                val key = line.substringBefore('=').trim()
                val value = line.substringAfter('=', "").trimStart()
                require(key.matches(Regex("[a-zA-Z0-9_.-]+")) && value.isNotEmpty() &&
                    !value.endsWith('\\') && result.put(key, value) == null) {
                    "Malformed, continued or duplicate Gradle property"
                }
            }
            return result
        }

        private fun settings(text: String): String {
            val name = groovy(text) {
                if (nextName == "pluginManagement") block("pluginManagement") {
                    block("repositories") {
                        block("maven") {
                            if (nextName == "name") require(assignment("name").quotes("Fabric")) {
                                "Unexpected Fabric repository name"
                            }
                            val url = assignment("url")
                            require(url.quotes("https://maven.fabricmc.net/") || url.quotes("https://maven.fabricmc.net")) {
                                "Unproven Fabric repository URL"
                            }
                        }
                        if (nextName == "mavenCentral") expectCall("mavenCentral()")
                        expectCall("gradlePluginPortal()")
                    }
                }
                val literal = assignment("rootProject.name")
                val value = literal.drop(1).dropLast(1)
                require(literal.quotes(value) && value.isNotEmpty() && value.all {
                    it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "_.-"
                }) { "Expected a literal root project name" }
                literal
            }
            val rendered = """
                pluginManagement {
                    repositories {
                        gradlePluginPortal()
                        maven { url = 'https://maven.minecraftforge.net/' }
                    }
                }
                rootProject.name = $name
            """.trimIndent() + "\n"
            verifyForgeSettings(rendered, name)
            return rendered
        }

        fun verifyForgeSettings(text: String, rootLiteral: String) {
            groovy(text) {
                block("pluginManagement") {
                    block("repositories") {
                        expectCall("gradlePluginPortal()")
                        block("maven") {
                            require(assignment("url") == "'https://maven.minecraftforge.net/'") {
                                "Incorrect Forge repository URL"
                            }
                        }
                    }
                }
                require(assignment("rootProject.name") == rootLiteral) { "Changed root project name" }
            }
        }

        private fun readLoom(text: String, source: PlatformProfile, props: Map<String, String>): LoomBuild {
            val plugin = requireNotNull(source.buildPlugin)
            val version = requireNotNull(source.buildPluginVersion)
            val yarn = "yarn_mappings" in props
            val api = "fabric_version" in props
            if (yarn) require(props.getValue("yarn_mappings") == "1.18.2+build.4") {
                "Unsupported Yarn version"
            }
            if (api) require(props.getValue("fabric_version") == "0.77.0+1.18.2") {
                "Expected Fabric API for 1.18.2"
            }
            fun coordinate(configuration: String, module: String, key: String, suffix: String = "") =
                "$configuration \"$module:\${project.$key}$suffix\""
            val expected = listOfNotNull(
                coordinate("minecraft", "com.mojang:minecraft", "minecraft_version"),
                if (yarn) coordinate("mappings", "net.fabricmc:yarn", "yarn_mappings", ":v2")
                else "mappings loom.officialMojangMappings()",
                coordinate("modImplementation", "net.fabricmc:fabric-loader", "loader_version"),
                if (api) coordinate("modImplementation", "net.fabricmc.fabric-api:fabric-api", "fabric_version") else null,
            )
            val expand = groovy(text) {
                block("plugins") {
                    val pin = pluginPin(plugin)
                    if ("loom_version" in props) {
                        require(props["loom_version"] == version && pin == "\"\${loom_version}\"") {
                            "Unverified Loom property"
                        }
                    } else require(pin.quotes(version)) { "Unverified Loom version" }
                }
                projectBindings("archives_base_name" in props, source.javaRelease)
                block("dependencies") {
                    val actual = List(expected.size) { call().rawText }
                    require(actual.sorted() == expected.sorted()) { "Unproven dependencies, mappings or Fabric API module" }
                }
                val resources = nextName == "processResources"
                if (resources) block("processResources") {
                    block("filesMatching('fabric.mod.json')", "filesMatching(\"fabric.mod.json\")") {
                        val args = call().tokens.map { it.text }
                        val binding = listOf("version", ":", "project", ".", "version")
                        require(args == listOf("expand") + binding || args == listOf("expand", "(") + binding + ")") {
                            "Unproven descriptor version expansion"
                        }
                    }
                }
                resources
            }
            return LoomBuild(props, yarn, api, expand)
        }

        fun verifyForgeBuild(text: String, target: PlatformProfile, archive: Boolean) {
            groovy(text) {
                block("plugins") {
                    expectCall("id 'java'")
                    val pin = pluginPin(requireNotNull(target.buildPlugin))
                    require(pin == "'${requireNotNull(target.buildPluginVersion)}'") { "Incorrect ForgeGradle version" }
                }
                projectBindings(archive, target.javaRelease)
                block("minecraft") {
                    expectCall("mappings channel: 'official', version: project.minecraft_version")
                }
                block("dependencies") {
                    expectCall("minecraft \"net.minecraftforge:forge:\${project.minecraft_version}-\${project.forge_version}\"")
                }
                block("tasks.named('jar')") { expectCall("finalizedBy 'reobfJar'") }
            }
        }

        fun plan(plan: ProjectPlan, context: MigrationContext): LoomBuild {
            val source = context.source
            val target = context.target
            val propsText = plan.read("gradle.properties", "properties")
            val props = properties(propsText)
            val loomKeys = setOf("loader_version", "fabric_version", "yarn_mappings", "loom_version")
            val allowed = loomKeys + setOf("minecraft_version", "mod_version", "maven_group", "archives_base_name", "mod_id")
            for ((key, value) in props) {
                require((key in allowed && identity.matches(value)) ||
                    (key == "org.gradle.jvmargs" && value.matches(Regex("""-Xm[xs]\d+[mMgG](?: +-Xm[xs]\d+[mMgG])*"""))) ||
                    (key == "org.gradle.parallel" && value in setOf("true", "false"))) {
                    "Unsupported or ambiguous property $key"
                }
            }
            require(source.javaRelease == 17 && target.javaRelease == 17 && props["minecraft_version"] == "1.18.2" &&
                props["loader_version"] == source.loaderVersion && "mod_version" in props && "maven_group" in props) {
                "Explicit Minecraft 1.18.2, profile loader, mod_version and maven_group required"
            }
            val build = readLoom(plan.read("build.gradle", "gradle"), source, props)
            val archive = "archives_base_name" in props
            val archiveLine = if (archive) "base { archivesName = project.archives_base_name }" else ""
            val forge = """
                plugins {
                    id 'java'
                    id '${target.buildPlugin}' version '${target.buildPluginVersion}'
                }

                version = project.mod_version
                group = project.maven_group
                $archiveLine
                java.toolchain.languageVersion = JavaLanguageVersion.of(${target.javaRelease})
                minecraft {
                    mappings channel: 'official', version: project.minecraft_version
                }
                dependencies {
                    minecraft "net.minecraftforge:forge:${'$'}{project.minecraft_version}-${'$'}{project.forge_version}"
                }
                tasks.named('jar') { finalizedBy 'reobfJar' }
            """.trimIndent() + "\n"
            verifyForgeBuild(forge, target, archive)
            plan.replace("build.gradle", forge, "gradle", "Fabric Loom", "ForgeGradle with official mappings")
            val targetProps = propsText.lines().filter { it.substringBefore('=').trim() !in loomKeys }
                .joinToString("\n").trimEnd() + "\nforge_version=${requireNotNull(target.loaderVersion)}\n"
            plan.replace("gradle.properties", targetProps, "properties", "Fabric properties", "Forge ${target.loaderVersion}")
            plan.replace("settings.gradle", settings(plan.read("settings.gradle", "gradle")), "gradle",
                "Loom plugin resolution", "Forge Maven")
            val wrapper = plan.read(WRAPPER, "wrapper")
            val dist = properties(wrapper)
            val url = "https\\://services.gradle.org/distributions/gradle-${source.gradleVersion}-bin.zip"
            require(dist["distributionUrl"] == url && dist["distributionSha256Sum"] == source.gradleDistributionSha256 &&
                dist.all { (key, value) ->
                    when (key) {
                        "distributionBase", "zipStoreBase" -> value == "GRADLE_USER_HOME"
                        "distributionPath", "zipStorePath" -> value == "wrapper/dists"
                        "distributionUrl" -> value == url
                        "distributionSha256Sum" -> value == source.gradleDistributionSha256
                        "networkTimeout" -> value.toIntOrNull()?.let { it > 0 } == true
                        "validateDistributionUrl" -> value == "true"
                        else -> false
                    }
                }) { "Unverified wrapper distribution or wrapper property" }
            val updated = wrapper.lines().filter { it.substringBefore('=').trim() !in setOf("distributionUrl", "distributionSha256Sum") }
                .joinToString("\n").trimEnd() + "\ndistributionUrl=https\\://services.gradle.org/distributions/" +
                "gradle-${target.gradleVersion}-bin.zip\ndistributionSha256Sum=${requireNotNull(target.gradleDistributionSha256)}\n"
            plan.replace(WRAPPER, updated, "wrapper", url, "Gradle ${target.gradleVersion} with SHA-256")
            return build
        }
    }
}
