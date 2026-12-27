package com.modporter.rules.fabric1165toforge1165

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
        private const val TARGET_DIST = "gradle-8.4-all.zip"
        private const val TARGET_SHA = "f2b9ed0faf8472cbe469255ae6c86eddb77076c75191741b4a462f33128dd419"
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
                val key = line.substringBefore('=')
                val value = line.substringAfter('=', "")
                require(key.matches(Regex("[a-zA-Z0-9_.-]+")) && value.isNotEmpty() && value.trim() == value &&
                    !value.endsWith('\\') && result.put(key, value) == null) {
                    "Malformed, continued or duplicate Gradle property $key"
                }
            }
            return result
        }

        private fun settings(text: String): String {
            val remaining = text.trim().removePrefix(pluginManagement.matchAt(text.trim(), 0)?.value.orEmpty()).trim()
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
                require((key in allowed && identity.matches(value)) ||
                    (key == "org.gradle.jvmargs" && value.matches(Regex("-Xmx[1-9][0-9]*[mMgG]"))) ||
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
            val text = plan.read("build.gradle", "gradle")
            val version = Regex.escape(requireNotNull(source.buildPluginVersion))
            val plugin = Regex.escape(requireNotNull(source.buildPlugin))
            // Consume the entire script, including both boundaries of each closure.
            // A quoted example, a second block or any extra Groovy code cannot satisfy this grammar.
            val loom = if ("loom_version" in props) {
                require(props["loom_version"] == source.buildPluginVersion) { "Unverified Loom property" }
                Regex.escape("\"${'$'}{loom_version}\"")
            } else """(['"])$version\2"""
            val header = Regex("""plugins\s*\{\s*id\s+(['"])$plugin\1\s+version\s+$loom\s*}\s*""")
            val rest = text.trim().let { it.removePrefix(header.matchAt(it, 0)?.value
                ?: throw IllegalArgumentException("Expected exactly one pinned Fabric Loom plugin")) }
            // Statement boundaries matter in Groovy. Do not search for isolated
            // coordinates in arbitrary blocks, commented scripts or string contents.
            val lines = rest.lines().map { it.trim() }.filter { it.isNotEmpty() }.iterator()
            fun consume(expected: String) {
                require(lines.hasNext() && lines.next() == expected) { "Expected '$expected' in Loom build" }
            }
            consume("version = project.mod_version")
            consume("group = project.maven_group")
            val archive = "archives_base_name" in props
            if (archive) consume("base { archivesName = project.archives_base_name }")
            consume("sourceCompatibility = JavaVersion.VERSION_1_8")
            consume("targetCompatibility = JavaVersion.VERSION_1_8")
            consume("dependencies {")
            val dependencies = mutableListOf<String>()
            var closed = false
            while (lines.hasNext()) {
                val line = lines.next()
                if (line == "}") {
                    closed = true
                    break
                }
                dependencies.add(line)
            }
            require(closed) { "Unclosed dependency block" }
            val expand = lines.hasNext()
            if (expand) {
                consume("processResources {")
                consume("filesMatching('fabric.mod.json') {")
                consume("expand(version: project.version)")
                consume("}")
                consume("}")
            }
            require(!lines.hasNext()) { "Unsupported trailing Groovy statements" }
            fun coordinate(configuration: String, module: String, key: String, suffix: String = "") =
                "$configuration \"$module:\${project.$key}$suffix\""
            val expected = listOfNotNull(
                coordinate("minecraft", "com.mojang:minecraft", "minecraft_version"),
                coordinate("mappings", "net.fabricmc:yarn", "yarn_mappings", ":v2"),
                coordinate("modImplementation", "net.fabricmc:fabric-loader", "loader_version"),
                if (api) coordinate("modImplementation", "net.fabricmc.fabric-api:fabric-api", "fabric_version") else null,
            )
            require(dependencies.sorted() == expected.sorted()) { "Unproven dependencies, mappings or Fabric API module" }
            val archiveLine = if (archive) "base { archivesName = project.archives_base_name }" else ""
            val forge = """
                plugins {
                    id 'java'
                    id '${target.buildPlugin}' version '6.0.54'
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
            plan.replace("build.gradle", forge, "gradle", "Fabric Loom", "ForgeGradle with MCP snapshot 20210309-1.16.5")
            val targetProps = propsText.lines().filter { it.substringBefore('=').trim() !in loomKeys }
                .joinToString("\n").trimEnd() + "\nforge_version=${requireNotNull(target.loaderVersion)}\n"
            plan.replace("gradle.properties", targetProps, "properties", "Fabric properties", "Forge ${target.loaderVersion}")
            plan.replace("settings.gradle", settings(plan.read("settings.gradle", "gradle")), "gradle",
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
