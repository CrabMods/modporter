package com.modporter.rules.fabric1192toforge1192

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslToken
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.core.pipeline.GradleStringQuoteStyle
import com.modporter.platforms.PlatformProfile
import com.modporter.routes.MigrationContext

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
                    line.all { it == '\t' || it in ' '..'~' } &&
                    (key == "distributionUrl" || '\\' !in value) && result.put(key, value) == null) {
                    "Malformed, continued or duplicate Gradle property $key"
                }
            }
            return result
        }

        // Both inputs and generated scripts are Groovy. Comments, statement
        // separators and closure parameters must never disappear during parsing.
        private fun script(text: String): List<GradleDslStatement> {
            require(text.all { it == '\n' || it == '\r' || it == '\t' || it in ' '..'~' } && '\\' !in text) {
                "Unsupported Gradle escape or control character"
            }
            val document = GradleDslParser.parse(text, GradleDslDialect.GROOVY).requireBalanced()
            require(document.tokens.none { it.isTrivia || it.kind == GradleDslTokenKind.SEMICOLON ||
                it.kind == GradleDslTokenKind.ARROW || it.kind == GradleDslTokenKind.UNKNOWN }) {
                "Unsupported Gradle syntax"
            }
            for (scope in listOf(document.topLevelStatements) + document.allBlocks.map { it.statements }) {
                for ((left, right) in scope.zipWithNext()) {
                    require('\n' in text.substring(left.endOffset, right.startOffset)) { "Missing Gradle statement boundary" }
                }
            }
            return document.topLevelStatements
        }

        private fun GradleDslStatement.body(vararg headers: String): List<GradleDslStatement> {
            val block = requireNotNull(trailingBlock) { "Expected Gradle block" }
            require(block.qualifiedHeader in headers && block.closureParameters.isEmpty()) {
                "Unexpected Gradle block header"
            }
            return block.statements
        }

        private fun List<GradleDslStatement>.only() =
            requireNotNull(singleOrNull()) { "Expected one Gradle statement in this scope" }

        private fun GradleDslToken.literal(): String {
            require((quoteStyle == GradleStringQuoteStyle.SINGLE || quoteStyle == GradleStringQuoteStyle.DOUBLE) &&
                '\\' !in text) { "Expected a plain quoted literal" }
            return requireNotNull(unquotedLiteralOrNull()) { "Unexpected Gradle interpolation" }
        }

        private fun GradleDslStatement.literalAssignment(key: String): String {
            val value = requireNotNull(tokens.lastOrNull())
            require(tokens.count { it.kind == GradleDslTokenKind.ASSIGN } == 1 &&
                assignmentTarget == key && trailingBlock == null && assignmentValueSpan == value.span) {
                "Expected a literal assignment to $key"
            }
            return value.literal()
        }

        private fun repositories(statements: List<GradleDslStatement>): List<GradleDslStatement> {
            require(statements.size == 2) { "Unproven settings or multi-project build" }
            return statements.first().body("pluginManagement").only().body("repositories")
        }

        private fun settings(text: String): String {
            val source = script(text)
            val repos = repositories(source)
            require(repos.size in 2..3 && repos.last().rawText == "gradlePluginPortal()" &&
                (repos.size == 2 || repos[1].rawText == "mavenCentral()")) { "Unexpected plugin repositories" }
            val maven = repos.first().body("maven")
            require(maven.size in 1..2 && (maven.size == 1 || maven.first().literalAssignment("name") == "Fabric") &&
                maven.last().literalAssignment("url") in setOf("https://maven.fabricmc.net", "https://maven.fabricmc.net/")) {
                "Expected explicit Fabric plugin repository"
            }
            val name = source.last().literalAssignment("rootProject.name")
            require(name.isNotEmpty() && name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "_.-" }) {
                "Unsupported root project name"
            }
            val rendered = """
                pluginManagement {
                    repositories {
                        gradlePluginPortal()
                        maven { url = 'https://maven.minecraftforge.net/' }
                    }
                }
                ${source.last().rawText}
            """.trimIndent() + "\n"
            verifyForgeSettings(rendered, name)
            return rendered
        }

        internal fun verifyForgeSettings(text: String, name: String) {
            val output = script(text)
            val forge = repositories(output)
            require(forge.size == 2 && forge.first().rawText == "gradlePluginPortal()" &&
                forge.last().body("maven").only().literalAssignment("url") == "https://maven.minecraftforge.net/" &&
                output.last().literalAssignment("rootProject.name") == name) { "Invalid rendered Forge settings" }
        }

        private fun GradleDslStatement.binding(key: String, expression: String, text: String) {
            require(tokens.count { it.kind == GradleDslTokenKind.ASSIGN } == 1 &&
                assignmentTarget == key && assignmentTargetSpan?.slice(text) == key &&
                trailingBlock == null && assignmentValueSpan?.slice(text) == expression) {
                "Unproven Gradle binding for $key"
            }
        }

        private fun buildBody(
            text: String, profile: PlatformProfile, archive: Boolean, forge: Boolean, loomProperty: Boolean = false,
        ): List<GradleDslStatement> {
            val statements = script(text)
            val prefix = if (archive) 5 else 4
            require(statements.size > prefix && statements.zipWithNext().all { (left, right) ->
                '\n' in text.substring(left.endOffset, right.startOffset)
            }) { "Unsupported or ambiguous Gradle build" }
            val plugins = statements.first().body("plugins")
            if (forge) require(plugins.size == 2 && plugins.first().rawText == "id 'java'")
            else require(plugins.size == 1) { "Expected exactly one pinned Fabric Loom plugin" }
            val plugin = plugins.last()
            val tokens = plugin.tokens
            require(plugin.trailingBlock == null && tokens.size == 4 &&
                tokens.zipWithNext().all { (left, right) -> left.endOffset < right.startOffset } &&
                tokens[0].text == "id" && tokens[1].literal() == requireNotNull(profile.buildPlugin) &&
                tokens[2].text == "version" &&
                (if (loomProperty) tokens[3].text == "\"\${loom_version}\""
                 else tokens[3].literal() == requireNotNull(profile.buildPluginVersion))) { "Unverified Gradle plugin" }
            statements[1].binding("version", "project.mod_version", text)
            statements[2].binding("group", "project.maven_group", text)
            if (archive) statements[3].body("base").only().binding("archivesName", "project.archives_base_name", text)
            statements[prefix - 1].binding("java.toolchain.languageVersion", "JavaLanguageVersion.of(${profile.javaRelease})", text)
            return statements.drop(prefix)
        }

        private fun expansion(statement: GradleDslStatement) {
            val expand = statement.body("processResources").only()
                .body("filesMatching('fabric.mod.json')", "filesMatching(\"fabric.mod.json\")").only()
            val args = listOf("version", ":", "project", ".", "version")
            val tokens = expand.tokens.map { it.text }
            require(expand.trailingBlock == null && (tokens == listOf("expand") + args ||
                tokens == listOf("expand", "(") + args + ")")) { "Unsupported resource expansion" }
        }

        internal fun verifyForgeBuild(text: String, target: PlatformProfile, archive: Boolean) {
            val body = buildBody(text, target, archive, forge = true)
            require(body.size == 3 && body[0].body("minecraft").only().rawText ==
                "mappings channel: 'official', version: project.minecraft_version" &&
                body[1].body("dependencies").only().rawText ==
                "minecraft \"net.minecraftforge:forge:\${project.minecraft_version}-\${project.forge_version}\"" &&
                body[2].body("tasks.named('jar')").only().rawText == "finalizedBy 'reobfJar'") {
                "Invalid rendered Forge build"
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
                    (key == "org.gradle.jvmargs" && value.matches(Regex("""-Xmx[1-9][0-9]*[mMgG]"""))) ||
                    (key == "org.gradle.parallel" && value in setOf("true", "false"))) {
                    "Unsupported or ambiguous property $key"
                }
            }
            require(props["minecraft_version"] == "1.19.2" &&
                props["loader_version"] == source.loaderVersion && "mod_version" in props && "maven_group" in props) {
                "Explicit Minecraft 1.19.2, profile loader, mod_version and maven_group required"
            }
            val text = plan.read("build.gradle", "gradle")
            val loomProperty = "loom_version" in props
            if (loomProperty) {
                require(props["loom_version"] == source.buildPluginVersion) { "Unverified Loom property" }
            }
            val archive = "archives_base_name" in props
            val body = buildBody(text, source, archive, forge = false, loomProperty = loomProperty)
            require(body.size in 1..2) { "Unexpected Loom build statements" }
            val dependencies = body.first().body("dependencies").map { it.rawText }
            val expandVersion = body.size == 2
            if (expandVersion) expansion(body.last())
            val yarn = "yarn_mappings" in props
            val api = "fabric_version" in props
            if (yarn) require(props.getValue("yarn_mappings") == "1.19.2+build.28") {
                "Unsupported Yarn version"
            }
            if (api) require(props.getValue("fabric_version") == "0.77.0+1.19.2") {
                "Expected Fabric API 0.77.0 for 1.19.2"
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
            require(dependencies.sorted() == expected.sorted()) { "Unproven dependencies, mappings or Fabric API module" }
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
                        "distributionUrl", "distributionSha256Sum" -> true
                        "distributionBase", "zipStoreBase" -> value == "GRADLE_USER_HOME"
                        "distributionPath", "zipStorePath" -> value == "wrapper/dists"
                        "validateDistributionUrl" -> value == "true"
                        "networkTimeout" -> (value.toIntOrNull() ?: 0) > 0
                        else -> false
                    }
                }) { "Unverified wrapper distribution" }
            val updated = wrapper.lines().filter { it.substringBefore('=').trim() !in setOf("distributionUrl", "distributionSha256Sum") }
                .joinToString("\n").trimEnd() + "\ndistributionUrl=https\\://services.gradle.org/distributions/" +
                "gradle-${target.gradleVersion}-bin.zip\ndistributionSha256Sum=${requireNotNull(target.gradleDistributionSha256)}\n"
            plan.replace(WRAPPER, updated, "wrapper", url, "Gradle ${target.gradleVersion} with SHA-256")
            return LoomBuild(props, yarn, api, expandVersion)
        }
    }
}
