package com.modporter.rules.fabric1165toforge1165

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslToken
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.core.pipeline.ReportNote
import com.modporter.routes.MigrationContext

internal data class LoomBuild(
    val properties: Map<String, String>,
    val api: Boolean,
    val expandVersion: Boolean,
) {
    companion object {
        private const val WRAPPER = "gradle/wrapper/gradle-wrapper.properties"
        // Match the pinned target SDK recipe in the Forge 1.12.2 -> 1.16.5 component.
        // The shared 1.16.5 source profile describes an older, native FG4 build.
        private const val TARGET_GRADLE = "8.4"
        private const val TARGET_FORGE_GRADLE = "6.0.54"
        private const val TARGET_DIST = "gradle-$TARGET_GRADLE-all.zip"
        private const val TARGET_SHA = "f2b9ed0faf8472cbe469255ae6c86eddb77076c75191741b4a462f33128dd419"

        fun toolchainNote(context: MigrationContext) = ReportNote("Build toolchain",
            "Generated project: Gradle $TARGET_GRADLE / ForgeGradle $TARGET_FORGE_GRADLE. " +
                "Shared native profile: Gradle ${context.target.gradleVersion} / ForgeGradle ${context.target.buildPluginVersion}.")

        private fun word(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_'
        private fun name(value: String) = value.isNotEmpty() && value.all { word(it) || it in ".-" }
        private fun identity(value: String) = value.isNotEmpty() && word(value.first()) &&
            value.all { word(it) || it in ".+-" }

        private fun heapSize(value: String) = value.startsWith("-Xmx") && value.length >= 6 &&
            value[4] in '1'..'9' && value.substring(5, value.lastIndex).all { it in '0'..'9' } &&
            value.last() in "mMgG"

        private fun properties(text: String): Map<String, String> {
            val result = linkedMapOf<String, String>()
            for (line in text.lines()) {
                if (line.isBlank() || line.trimStart().startsWith("#") || line.trimStart().startsWith("!")) continue
                val key = line.substringBefore('=')
                val value = line.substringAfter('=', "")
                require(name(key) && value.isNotEmpty() && value.trim() == value &&
                    !value.endsWith('\\') && result.put(key, value) == null) {
                    "Malformed, continued or duplicate Gradle property $key"
                }
            }
            return result
        }

        // The recipe replaces whole scripts. Refuse comments we cannot preserve and closure
        // parameters (even a bare arrow), which are not part of the direct statement lists.
        private fun statements(text: String): List<GradleDslStatement> {
            val document = GradleDslParser.parse(text, GradleDslDialect.GROOVY).requireBalanced()
            require(document.tokens.none {
                it.isTrivia || it.kind == GradleDslTokenKind.ARROW || it.kind == GradleDslTokenKind.SEMICOLON
            }) { "Unsupported comments, closure parameters or separators in Gradle script" }
            // The parser ends a statement at a closing brace even without a Groovy separator.
            require(document.tokens.zipWithNext().none { (left, right) ->
                left.kind == GradleDslTokenKind.RBRACE && right.kind != GradleDslTokenKind.RBRACE &&
                    right.kind != GradleDslTokenKind.NEWLINE
            }) { "Missing statement separator after Gradle block" }
            return document.topLevelStatements
        }

        private fun GradleDslStatement.body(header: String): List<GradleDslStatement> {
            val block = requireNotNull(trailingBlock) { "Expected $header block" }
            require(block.qualifiedHeader == header) { "Unexpected Gradle block, expected $header" }
            return block.statements
        }

        private fun List<GradleDslStatement>.only() =
            requireNotNull(singleOrNull()) { "Expected exactly one statement in Gradle block" }

        private fun GradleDslStatement.leaf(): List<String> {
            require(trailingBlock == null) { "Unexpected Gradle closure" }
            return tokens.map { it.text }
        }

        // Groovy command arguments such as id 'plugin' version 'pin' need actual separators.
        private fun GradleDslStatement.command(): List<String> {
            require(callTarget != null && tokens.zipWithNext().all { (a, b) -> a.endOffset < b.startOffset }) {
                "Expected a direct Gradle command with separated arguments"
            }
            return leaf()
        }

        private fun GradleDslToken.literal(): String {
            val value = requireNotNull(unquotedLiteralOrNull()) { "Expected a literal Gradle string" }
            require(text == "'$value'" || text == "\"$value\"") { "Unsupported quoting or escape" }
            return value
        }

        private fun GradleDslStatement.stringAssignment(target: String): String {
            require(trailingBlock == null && assignmentTarget == target &&
                tokens.indexOfFirst { it.kind == GradleDslTokenKind.ASSIGN } == tokens.size - 2) {
                "Expected a single literal assignment to $target"
            }
            return tokens.last().literal()
        }

        private fun settingsAssignment(text: String, forge: Boolean): GradleDslStatement {
            val top = statements(text)
            require(top.size == 2 || (!forge && top.size == 1)) { "Unproven settings or multi-project build" }
            if (top.size == 2) {
                val repos = top.first().body("pluginManagement").only().body("repositories")
                val portal = listOf("gradlePluginPortal", "(", ")")
                if (forge) {
                    require(repos.size == 2 && repos.first().leaf() == portal &&
                        repos.last().body("maven").only().stringAssignment("url") == "https://maven.minecraftforge.net/") {
                        "Unverified Forge plugin repositories"
                    }
                } else {
                    require(repos.size in 2..3 && repos.last().leaf() == portal &&
                        (repos.size == 2 || repos[1].leaf() == listOf("mavenCentral", "(", ")"))) {
                        "Unverified Loom plugin repositories"
                    }
                    val maven = repos.first().body("maven")
                    require(maven.size in 1..2 && (maven.size == 1 || maven.first().stringAssignment("name") == "Fabric") &&
                        maven.last().stringAssignment("url") in setOf("https://maven.fabricmc.net", "https://maven.fabricmc.net/")) {
                        "Unverified Fabric Maven repository"
                    }
                }
            }
            return top.last()
        }

        private fun settings(text: String): String {
            val assignment = settingsAssignment(text, forge = false)
            val root = assignment.stringAssignment("rootProject.name")
            require(name(root)) { "Invalid root project name" }
            val rendered = """
                pluginManagement {
                    repositories {
                        gradlePluginPortal()
                        maven { url = 'https://maven.minecraftforge.net/' }
                    }
                }
            """.trimIndent() + "\n" + assignment.rawText + "\n"
            verifyForgeSettings(rendered, root)
            return rendered
        }

        internal fun verifyForgeSettings(text: String, root: String) {
            val assignment = settingsAssignment(text, forge = true)
            require(assignment.stringAssignment("rootProject.name") == root) { "Rendered settings changed the project name" }
        }

        private fun buildSections(text: String, archive: Boolean): Pair<List<GradleDslStatement>, List<GradleDslStatement>> {
            val top = statements(text)
            val start = if (archive) 4 else 3
            require(top.size >= start &&
                top[1].leaf() == listOf("version", "=", "project", ".", "mod_version") &&
                top[2].leaf() == listOf("group", "=", "project", ".", "maven_group")) {
                "Unverified Gradle project version or group"
            }
            if (archive) {
                require(top[3].body("base").only().leaf() == listOf("archivesName", "=", "project", ".", "archives_base_name")) {
                    "Unverified archive name"
                }
            }
            return top.first().body("plugins") to top.drop(start)
        }

        private fun loomBuild(text: String, context: MigrationContext, props: Map<String, String>): Boolean {
            val (plugins, body) = buildSections(text, "archives_base_name" in props)
            val plugin = plugins.only()
            val version = requireNotNull(context.source.buildPluginVersion)
            val pin = "loom_version" in props
            require(!pin || props.getValue("loom_version") == version) { "Unverified Loom property" }
            val id = plugin.command()
            require(id.size == 4 && id[0] == "id" && plugin.tokens[1].literal() == requireNotNull(context.source.buildPlugin) &&
                id[2] == "version" && (if (pin) id[3] == "\"\${loom_version}\"" else plugin.tokens[3].literal() == version)) {
                "Expected exactly one pinned Fabric Loom plugin"
            }
            require(body.size in 3..4 &&
                body[0].leaf() == listOf("sourceCompatibility", "=", "JavaVersion", ".", "VERSION_1_8") &&
                body[1].leaf() == listOf("targetCompatibility", "=", "JavaVersion", ".", "VERSION_1_8")) {
                "Expected Java 8 compatibility and only reviewed Loom statements"
            }
            fun coordinate(configuration: String, module: String, key: String, suffix: String = "") =
                configuration to "\"$module:\${project.$key}$suffix\""
            val expected = listOfNotNull(
                coordinate("minecraft", "com.mojang:minecraft", "minecraft_version"),
                coordinate("mappings", "net.fabricmc:yarn", "yarn_mappings", ":v2"),
                coordinate("modImplementation", "net.fabricmc:fabric-loader", "loader_version"),
                if ("fabric_version" in props) coordinate("modImplementation", "net.fabricmc.fabric-api:fabric-api", "fabric_version") else null,
            )
            val dependencies = body[2].body("dependencies").map { statement ->
                val call = statement.command()
                require(call.size == 2) { "Expected a direct dependency declaration" }
                call[0] to call[1]
            }
            require(dependencies.size == expected.size && dependencies.toSet() == expected.toSet()) {
                "Unproven dependencies, mappings or Fabric API module"
            }
            if (body.size == 3) return false
            val expand = body.last().body("processResources").only().body("filesMatching('fabric.mod.json')").only()
            require(expand.leaf() == listOf("expand", "(", "version", ":", "project", ".", "version", ")")) {
                "Unverified resource expansion"
            }
            return true
        }

        internal fun verifyForgeBuild(text: String, archive: Boolean) {
            val (plugins, body) = buildSections(text, archive)
            require(plugins.map { it.command() } == listOf(
                listOf("id", "'java'"), listOf("id", "'net.minecraftforge.gradle'", "version", "'$TARGET_FORGE_GRADLE'")
            )) { "Unverified ForgeGradle plugins" }
            require(body.size == 4 && body[0].leaf() == listOf(
                "java", ".", "toolchain", ".", "languageVersion", "=", "JavaLanguageVersion", ".", "of", "(", "8", ")"
            )) { "Unverified Forge toolchain or extra statements" }
            require(body[1].body("minecraft").only().leaf() == listOf(
                "mappings", "channel", ":", "'snapshot'", ",", "version", ":", "'20210309-1.16.5'"
            )) { "Unverified Forge mappings" }
            require(body[2].body("dependencies").only().command() == listOf(
                "minecraft", "\"net.minecraftforge:forge:\${project.minecraft_version}-\${project.forge_version}\""
            )) { "Unverified Forge dependency" }
            require(body[3].body("tasks.named('jar')").only().command() == listOf("finalizedBy", "'reobfJar'")) {
                "Unverified Forge jar task"
            }
        }

        fun plan(plan: ProjectPlan, context: MigrationContext): LoomBuild {
            val source = context.source
            val target = context.target
            require(source.javaRelease == 8 && source.mappingMode == "yarn" && target.javaRelease == 8 &&
                target.loaderVersion == "36.2.42" && target.mappingMode == "mcp-srg" &&
                target.buildPlugin == "net.minecraftforge.gradle" && target.resourcePackFormat == 6) {
                "Unexpected platform profile for the 1.16.5 recipe"
            }
            val propsText = plan.read("gradle.properties", "properties")
            val props = properties(propsText)
            val loomKeys = setOf("loader_version", "fabric_version", "yarn_mappings", "loom_version")
            val allowed = loomKeys + setOf("minecraft_version", "mod_version", "maven_group", "archives_base_name", "mod_id")
            for ((key, value) in props) {
                require((key in allowed && identity(value)) ||
                    (key == "org.gradle.jvmargs" && heapSize(value)) ||
                    (key == "org.gradle.parallel" && value in setOf("true", "false"))) {
                    "Unsupported or ambiguous property $key"
                }
            }
            require(props["minecraft_version"] == "1.16.5" &&
                props["loader_version"] == source.loaderVersion && "mod_version" in props && "maven_group" in props) {
                "Explicit Minecraft 1.16.5, profile loader, mod_version and maven_group required"
            }
            require(props["yarn_mappings"] == "1.16.5+build.10") { "Expected Yarn 1.16.5+build.10" }
            val api = "fabric_version" in props
            require(!api || props["fabric_version"] == "0.42.0+1.16") { "Unsupported Fabric API version" }
            val archive = "archives_base_name" in props
            val expand = loomBuild(plan.read("build.gradle", "gradle"), context, props)
            val archiveLine = if (archive) "base { archivesName = project.archives_base_name }" else ""
            val forge = """
                plugins {
                    id 'java'
                    id '${target.buildPlugin}' version '$TARGET_FORGE_GRADLE'
                }

                version = project.mod_version
                group = project.maven_group
                $archiveLine
                java.toolchain.languageVersion = JavaLanguageVersion.of(${target.javaRelease})
                minecraft {
                    mappings channel: 'snapshot', version: '20210309-1.16.5'
                }
                dependencies {
                    minecraft "net.minecraftforge:forge:${'$'}{project.minecraft_version}-${'$'}{project.forge_version}"
                }
                tasks.named('jar') { finalizedBy 'reobfJar' }
            """.trimIndent() + "\n"
            verifyForgeBuild(forge, archive)
            val forgeSettings = settings(plan.read("settings.gradle", "gradle"))
            plan.replace("build.gradle", forge, "gradle", "Fabric Loom", "ForgeGradle with MCP snapshot 20210309-1.16.5")
            val targetProps = propsText.lines().filter { it.substringBefore('=').trim() !in loomKeys }
                .joinToString("\n").trimEnd() + "\nforge_version=${requireNotNull(target.loaderVersion)}\n"
            plan.replace("gradle.properties", targetProps, "properties", "Fabric properties", "Forge ${target.loaderVersion}")
            plan.replace("settings.gradle", forgeSettings, "gradle",
                "Loom plugin resolution", "Forge Maven")
            val wrapper = plan.read(WRAPPER, "wrapper")
            val dist = properties(wrapper)
            val url = "https\\://services.gradle.org/distributions/gradle-${source.gradleVersion}-bin.zip"
            val expectedWrapper = mapOf(
                "distributionBase" to "GRADLE_USER_HOME", "distributionPath" to "wrapper/dists",
                "distributionUrl" to url, "distributionSha256Sum" to requireNotNull(source.gradleDistributionSha256),
                "zipStoreBase" to "GRADLE_USER_HOME", "zipStorePath" to "wrapper/dists",
            )
            require(dist == expectedWrapper) { "Unverified wrapper distribution, checksum or storage" }
            val updated = wrapper.lines().map {
                when (it.substringBefore('=').trim()) {
                    "distributionUrl" -> "distributionUrl=https\\://services.gradle.org/distributions/$TARGET_DIST"
                    "distributionSha256Sum" -> "distributionSha256Sum=$TARGET_SHA"
                    else -> it
                }
            }.joinToString("\n")
            plan.replace(WRAPPER, updated, "wrapper", url, "$TARGET_DIST with SHA-256")
            return LoomBuild(props, api, expand)
        }
    }
}
