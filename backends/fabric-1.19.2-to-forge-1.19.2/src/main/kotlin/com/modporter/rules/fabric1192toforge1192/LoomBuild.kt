package com.modporter.rules.fabric1192toforge1192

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
        private val rootName = Regex("""rootProject\s*\.\s*name\s*=\s*(['"])([A-Za-z0-9_.-]+)\1""")
        private val pluginManagement = Regex(
            """pluginManagement\s*\{\s*repositories\s*\{\s*maven\s*\{\s*""" +
                """(?:name\s*=\s*(?:'Fabric'|"Fabric")\s+)?url\s*=\s*(['"])https://maven\.fabricmc\.net/?\1\s*}\s*""" +
                """(?:mavenCentral\(\)\s*)?gradlePluginPortal\(\)\s*}\s*}"""
        )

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

        private fun settings(text: String): String {
            val script = text.trim()
            val repositories = requireNotNull(pluginManagement.matchAt(script, 0)) {
                "Expected explicit Fabric plugin repositories"
            }
            val remaining = script.removePrefix(repositories.value).trim()
            require(rootName.matches(remaining)) { "Unproven settings, repositories, catalog or multi-project build" }
            return """
                pluginManagement {
                    repositories {
                        gradlePluginPortal()
                        maven { url = 'https://maven.minecraftforge.net/' }
                    }
                }
                $remaining
            """.trimIndent() + "\n"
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
            val text = plan.read("build.gradle", "gradle").replace("\r\n", "\n")
            val version = Regex.escape(requireNotNull(source.buildPluginVersion))
            val plugin = Regex.escape(requireNotNull(source.buildPlugin))
            // Consume the entire script, including both boundaries of each closure.
            // A quoted example, a second block or any extra Groovy code cannot satisfy this grammar.
            val loom = if ("loom_version" in props) {
                require(props["loom_version"] == source.buildPluginVersion) { "Unverified Loom property" }
                Regex.escape("\"${'$'}{loom_version}\"")
            } else """(['"])$version\2"""
            val header = Regex("""plugins\s*\{\s*id\s+(['"])$plugin\1\s+version\s+$loom\s*}[ \t]*\n\s*""")
            val rest = text.trim().let { it.removePrefix(header.matchAt(it, 0)?.value
                ?: throw IllegalArgumentException("Expected exactly one pinned Fabric Loom plugin")) }
            val script = Regex(
                """version\s*=\s*project\.mod_version[ \t]*\n\s*group\s*=\s*project\.maven_group[ \t]*\n\s*""" +
                    """(base\s*\{\s*archivesName\s*=\s*project\.archives_base_name\s*}[ \t]*\n\s*)?""" +
                    """java\.toolchain\.languageVersion\s*=\s*JavaLanguageVersion\.of\(17\)[ \t]*\n\s*""" +
                    """dependencies\s*\{\s*([^{}]*(?:\$\{[a-zA-Z_.]+}[^{}]*)*)}""" +
                    """([ \t]*\n\s*processResources\s*\{\s*filesMatching\((?:'fabric\.mod\.json'|"fabric\.mod\.json")\)\s*\{\s*""" +
                    """expand\s*(?:\(\s*version\s*:\s*project\.version\s*\)|\s+version\s*:\s*project\.version)\s*}\s*})?"""
            ).matchEntire(rest) ?: throw IllegalArgumentException("Unsupported or ambiguous Loom build DSL")
            val archive = script.groupValues[1].isNotEmpty()
            require(archive == ("archives_base_name" in props)) { "Unproven archive name binding" }
            val dependencies = script.groupValues[2].lines().map { it.trim() }.filter { it.isNotEmpty() }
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
            return LoomBuild(props, yarn, api, script.groupValues[3].isNotEmpty())
        }
    }
}
