package com.modporter.rules.forge1165tofabric1165

import com.modporter.routes.MigrationContext

internal data class BuildPlan(val id: String, val version: String, val files: Map<String, String>)

/** Deliberately small, whole-file Groovy grammar. Never discard the tail of an unknown block. */
internal object ForgeGradlePass {
    const val FABRIC = "0.42.0+1.16"
    const val LOADER = "0.16.10"

    private val settings = Regex("""\s*rootProject\.name\s*=\s*'([A-Za-z0-9_-][A-Za-z0-9_.-]*)'\s*""")
    private val build = Regex(
        """\s*buildscript\s*\{\s*repositories\s*\{
            \s*maven\s*\{\s*url\s*=\s*'https://maven\.minecraftforge\.net/?'\s*}\s*\n\s*mavenCentral\(\)\s*}
            \s*\n\s*dependencies\s*\{\s*classpath\s+'net\.minecraftforge\.gradle:ForgeGradle:4\.1\.(?:\+|\d+)'\s*}\s*}
            \s*\n\s*(?:apply\s+plugin\s*:\s*'(java|java-library)'\s*\n\s*)?apply\s+plugin\s*:\s*'net\.minecraftforge\.gradle'
            \s*\n\s*version\s*=\s*(?:project\.)?mod_version
            \s*\n\s*group\s*=\s*(?:project\.)?mod_group_id
            \s*\n\s*sourceCompatibility\s*=\s*targetCompatibility\s*=\s*(?:'1\.8'|JavaVersion\.VERSION_1_8)
            \s*\n\s*minecraft\s*\{\s*mappings\s+channel\s*:\s*'snapshot'\s*,\s*version\s*:\s*'20210309-1\.16\.5'\s*}
            \s*\n\s*dependencies\s*\{\s*minecraft\s+(?:"net\.minecraftforge:forge:\$\{minecraft_version}-\$\{forge_version}"|'net\.minecraftforge:forge:1\.16\.5-36\.2\.42')\s*}\s*"""
            .trimIndent().replace(Regex("""\n\s*"""), "")
    )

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
        val project = requireNotNull(settings.matchEntire(input.getValue("settings.gradle"))) {
            "Expected a single Forge project with a literal root project name"
        }.groupValues[1]
        val match = requireNotNull(build.matchEntire(input.getValue("build.gradle"))) {
            "Unproven ForgeGradle DSL, plugin, dependency, MixinGradle or access transformer"
        }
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
            "validateDistributionUrl" to "true")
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
        val javaPlugin = match.groupValues[1].let { if (it.isEmpty()) "" else "    id '$it'\n" }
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
        fun lines(map: Map<String, String>) = map.entries.joinToString("\n", postfix = "\n") { "${it.key}=${it.value}" }
        return BuildPlan(id, version, mapOf("build.gradle" to "$buildText\n", "settings.gradle" to "$settingsText\n",
            "gradle.properties" to lines(props), WRAPPER to lines(wrapper)))
    }
}
