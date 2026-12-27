package com.modporter.rules.forge1192tofabric1192

import com.modporter.routes.MigrationContext

internal data class BuildPlan(val id: String, val version: String, val files: Map<String, String>)

/** Deliberately small, whole-file Groovy grammar. Never discard the tail of an unknown block. */
internal object ForgeGradlePass {
    const val FABRIC = "0.77.0+1.19.2"
    const val LOADER = "0.16.10"

    private val settings = Regex(
        """\s*pluginManagement\s*\{\s*repositories\s*\{\s*(?:mavenCentral\(\)\h*\R\s*)?
            gradlePluginPortal\(\)\h*\R\s*maven\s*\{\s*url\s*=\s*'https://maven\.minecraftforge\.net/?'\s*}\s*}\s*}
            \h*\R\s*rootProject\.name\s*=\s*'([A-Za-z0-9_-][A-Za-z0-9_.-]*)'\s*""".trimIndent().replace(Regex("""\n\s*"""), "")
    )

    private val build = Regex(
        """\s*plugins\s*\{\s*(?:id\s+'(java|java-library)'\h*\R\s*)?
            id\s+'net\.minecraftforge\.gradle'\s+version\s+'(?:\[6\.0,6\.2\)|6\.0\.\d+)'\s*}
            \h*\R\s*((?:version\s*=\s*(?:project\.)?mod_version\h*\R\s*|group\s*=\s*(?:project\.)?mod_group_id\h*\R\s*){2})
            java\.toolchain\.languageVersion\s*=\s*JavaLanguageVersion\.of\(17\)
            \h*\R\s*minecraft\s*\{\s*mappings\s+channel\s*:\s*'official'\s*,\s*version\s*:\s*(?:minecraft_version|'1\.19\.2')\s*}
            \h*\R\s*dependencies\s*\{\s*minecraft\s+"net\.minecraftforge:forge:(?:\$\{minecraft_version}-\$\{forge_version}|1\.19\.2-43\.5\.0)"\s*}\s*"""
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
        val project = requireNotNull(settings.matchEntire(input.getValue("settings.gradle"))) {
            "Expected a single Forge project with explicit Forge plugin management"
        }.groupValues[1]
        checking("build.gradle")
        val match = requireNotNull(build.matchEntire(input.getValue("build.gradle"))) {
            "Unproven ForgeGradle DSL, plugin, dependency, MixinGradle or access transformer"
        }
        require("mod_version" in match.groupValues[2] && "mod_group_id" in match.groupValues[2]) {
            "Expected unique group and version assignments"
        }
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
        val javaPlugin = if (match.groupValues[1] == "java-library") "    id 'java-library'\n" else ""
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
        fun lines(map: Map<String, String>) = map.entries.joinToString("\n", postfix = "\n") { "${it.key}=${it.value}" }
        return BuildPlan(id, version, mapOf("build.gradle" to "$buildText\n", "settings.gradle" to "$settingsText\n",
            "gradle.properties" to lines(props), WRAPPER to lines(wrapper)))
    }
}
