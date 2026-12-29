package com.modporter.rules.fabric1201toforge1201

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslTokenKind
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
        // Consume every statement in its parsed scope. No text outside that scope can supply proof.
        private class Scope(private val statements: List<GradleDslStatement>) {
            private var index = 0
            private fun next(): GradleDslStatement =
                requireNotNull(statements.getOrNull(index++)) { "Missing Gradle statement" }

            fun starts(name: String) = statements.getOrNull(index)?.tokens?.firstOrNull()?.text == name

            fun versionExpansion() {
                if (starts("inputs")) {
                    val property = leaf()
                    require(property.size == 8 && property.take(3) == listOf("inputs", ".", "property") &&
                        literal(property[3]) == "version" && property.drop(4) == listOf(",", "project", ".", "version")) {
                        "Unverified processResources input"
                    }
                }
                val arg = descriptorLiteral()
                block("filesMatching", "(", arg, ")") {
                    val tokens = leaf()
                    val binding = if (tokens.getOrNull(1) == "(") {
                        require(tokens.last() == ")") { "Incomplete resource expansion" }
                        tokens.drop(2).dropLast(1)
                    } else tokens.drop(1)
                    require(tokens.firstOrNull() == "expand" && binding.size == 5 &&
                        binding.first() in setOf("version", "'version'", "\"version\"") &&
                        binding.drop(1) == listOf(":", "project", ".", "version")) {
                        "Unsupported resource expansion"
                    }
                }
            }

            fun descriptorLiteral(): String {
                val arg = statements.getOrNull(index)?.tokens?.getOrNull(2)?.text
                require(arg == "'fabric.mod.json'" || arg == "\"fabric.mod.json\"") { "Unverified expansion target" }
                return requireNotNull(arg)
            }

            fun leaf(): List<String> {
                val statement = next()
                require(statement.trailingBlock == null) { "Unexpected Gradle closure" }
                return statement.tokens.map { it.text }
            }

            fun expect(vararg tokens: String) {
                require(leaf() == tokens.toList()) { "Unproven Gradle statement for ${tokens.first()}" }
            }

            fun block(vararg header: String, check: Scope.() -> Unit) {
                val statement = next()
                val block = requireNotNull(statement.trailingBlock) { "Missing Gradle block" }
                require(statement.tokens.map { it.text } == header.toList() && block.closureParameters.isEmpty()) {
                    "Unproven Gradle block for ${header.first()}"
                }
                Scope(block.statements).apply(check).finish()
            }

            fun finish() = require(index == statements.size) { "Unexpected Gradle declaration" }
        }

        private fun script(text: String, check: Scope.() -> Unit) {
            val doc = GradleDslParser.parse(text, GradleDslDialect.GROOVY)
            require(doc.diagnostics.isEmpty() && doc.tokens.none {
                it.isTrivia || it.text.any { ch -> ch == '\u0000' || ch == '\u2028' || ch == '\u2029' } ||
                    it.kind in setOf(GradleDslTokenKind.SEMICOLON, GradleDslTokenKind.ARROW, GradleDslTokenKind.UNKNOWN)
            }) { "Unverified Groovy syntax, comment or closure" }
            Scope(doc.topLevelStatements).apply(check).finish()
        }

        private fun literal(token: String): String {
            require(token.length >= 2 && token.first() in "'\"" && token.last() == token.first()) { "Expected literal" }
            return token.drop(1).dropLast(1)
        }

        private fun Scope.identity(archive: Boolean) {
            expect("version", "=", "project", ".", "mod_version")
            expect("group", "=", "project", ".", "maven_group")
            if (archive) block("base") { expect("archivesName", "=", "project", ".", "archives_base_name") }
        }

        private fun properties(text: String): Map<String, String> {
            val result = linkedMapOf<String, String>()
            for (line in text.lines()) {
                if (line.isBlank() || line.trimStart().startsWith("#") || line.trimStart().startsWith("!")) continue
                val key = line.substringBefore('=').trim()
                val value = line.substringAfter('=', "").trim()
                require(key.matches(Regex("[a-zA-Z0-9_.-]+")) && value.isNotEmpty() &&
                    !value.endsWith('\\') && result.put(key, value) == null) {
                    "Malformed, continued or duplicate Gradle property $key"
                }
            }
            return result
        }

        private fun settings(text: String): String {
            var name = ""
            script(text) {
                if (starts("pluginManagement")) block("pluginManagement") {
                    block("repositories") {
                        block("maven") {
                            if (starts("name")) {
                                val label = leaf()
                                require(label.size == 3 && label.take(2) == listOf("name", "=") && literal(label.last()) == "Fabric")
                            }
                            val url = leaf()
                            require(url.size == 3 && url.take(2) == listOf("url", "=") &&
                                literal(url.last()).removeSuffix("/") == "https://maven.fabricmc.net") { "Unverified Maven repository" }
                        }
                        if (starts("mavenCentral")) expect("mavenCentral", "(", ")")
                        expect("gradlePluginPortal", "(", ")")
                    }
                }
                val root = leaf()
                require(root.size == 5 && root.take(4) == listOf("rootProject", ".", "name", "=") &&
                    literal(root.last()).matches(Regex("[A-Za-z0-9_.-]+"))) { "Unproven root project name" }
                name = root.last()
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
            script(rendered) {
                block("pluginManagement") {
                    block("repositories") {
                        expect("gradlePluginPortal", "(", ")")
                        block("maven") { expect("url", "=", "'https://maven.minecraftforge.net/'") }
                    }
                }
                expect("rootProject", ".", "name", "=", name)
            }
            return rendered
        }

        internal fun verifyForge(text: String, context: MigrationContext, archive: Boolean, mixin: String? = null) {
            val target = context.target
            script(text) {
                block("plugins") {
                    expect("id", "'java'")
                    expect("id", "'${target.buildPlugin}'", "version", "'${target.buildPluginVersion}'")
                }
                identity(archive)
                expect("java", ".", "toolchain", ".", "languageVersion", "=", "JavaLanguageVersion", ".", "of",
                    "(", target.javaRelease.toString(), ")")
                block("minecraft") {
                    expect("mappings", "channel", ":", "'official'", ",", "version", ":", "project", ".", "minecraft_version")
                }
                block("dependencies") {
                    expect("minecraft", "\"net.minecraftforge:forge:\${project.minecraft_version}-\${project.forge_version}\"")
                }
                if (mixin != null) block("jar") {
                    block("manifest") { expect("attributes", "(", "'MixinConfigs'", ":", "'$mixin'", ")") }
                }
                block("tasks", ".", "named", "(", "'jar'", ")") { expect("finalizedBy", "'reobfJar'") }
            }
        }

        fun plan(plan: ProjectPlan, context: MigrationContext): LoomBuild {
            val source = context.source
            val target = context.target
            val propsText = plan.read("gradle.properties", "properties")
            val props = properties(propsText)
            val apiKeys = setOf("fabric_version", "fabric_api_version")
            val idKeys = setOf("mod_id", "modid")
            val loomKeys = apiKeys + setOf("loader_version", "yarn_mappings", "loom_version")
            val allowed = loomKeys + idKeys + setOf("minecraft_version", "mod_version", "maven_group", "archives_base_name")
            fun declaredKey(keys: Set<String>): String? {
                val present = keys.intersect(props.keys)
                require(present.size <= 1) { "Competing Gradle properties: $present" }
                return present.singleOrNull()
            }
            val apiKey = declaredKey(apiKeys)
            val idKey = declaredKey(idKeys)
            for ((key, value) in props) {
                require((key in allowed && identity.matches(value)) ||
                    (key == "org.gradle.jvmargs" && '\\' !in value) ||
                    (key == "org.gradle.configuration-cache" && value == "false") ||
                    (key == "org.gradle.parallel" && value in setOf("true", "false"))) {
                    "Unsupported or ambiguous property $key"
                }
            }
            require(props["minecraft_version"] == "1.20.1" &&
                props["loader_version"] == source.loaderVersion && "mod_version" in props && "maven_group" in props) {
                "Explicit Minecraft 1.20.1, profile loader, mod_version and maven_group required"
            }
            val text = plan.read("build.gradle", "gradle")
            val archive = "archives_base_name" in props
            val yarn = "yarn_mappings" in props
            val api = apiKey != null
            if (yarn) require(props.getValue("yarn_mappings") == "1.20.1+build.10") { "Unreviewed Yarn mapping build" }
            if (apiKey != null) require(props.getValue(apiKey) == "0.92.2+1.20.1") { "Unreviewed Fabric API version" }
            val dependencies = mutableListOf(
                listOf("minecraft", "\"com.mojang:minecraft:\${project.minecraft_version}\""),
                if (yarn) listOf("mappings", "\"net.fabricmc:yarn:\${project.yarn_mappings}:v2\"")
                else listOf("mappings", "loom", ".", "officialMojangMappings", "(", ")"),
                listOf("modImplementation", "\"net.fabricmc:fabric-loader:\${project.loader_version}\""),
            )
            if (apiKey != null) dependencies.add(listOf("modImplementation",
                "\"net.fabricmc.fabric-api:fabric-api:\${project.$apiKey}\""))
            var expand = false
            script(text) {
                block("plugins") {
                    val plugin = leaf()
                    require(plugin.size == 4 && plugin[0] == "id" && literal(plugin[1]) == source.buildPlugin &&
                        plugin[2] == "version" && (if ("loom_version" in props)
                            props["loom_version"] == source.buildPluginVersion && plugin[3] == "\"\${loom_version}\""
                        else literal(plugin[3]) == source.buildPluginVersion)) { "Expected pinned Fabric Loom plugin" }
                }
                identity(archive)
                if (starts("repositories")) block("repositories") { /* No additional repositories. */ }
                block("dependencies") {
                    repeat(dependencies.size) {
                        require(dependencies.remove(leaf())) { "Unproven dependency, mappings or Fabric API module" }
                    }
                }
                if (starts("processResources")) block("processResources") {
                    versionExpansion()
                    expand = true
                }
            }
            val archiveLine = if (archive) "base { archivesName = project.archives_base_name }" else ""
            val manifest = plan.mixin?.let { "jar { manifest { attributes('MixinConfigs': '$it') } }" }.orEmpty()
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
                $manifest
                tasks.named('jar') { finalizedBy 'reobfJar' }
            """.trimIndent() + "\n"
            verifyForge(forge, context, archive, plan.mixin)
            plan.replace("build.gradle", forge, "gradle", "Fabric Loom", "ForgeGradle with official mappings")
            val targetProps = propsText.lines().filter { it.substringBefore('=').trim() !in loomKeys }
                .joinToString("\n").trimEnd() + "\nforge_version=${requireNotNull(target.loaderVersion)}\n"
            plan.replace("gradle.properties", targetProps, "properties", "Fabric properties", "Forge ${target.loaderVersion}")
            plan.replace("settings.gradle", settings(plan.read("settings.gradle", "gradle")), "gradle",
                "Loom plugin resolution", "Forge Maven")
            val wrapper = plan.read(WRAPPER, "wrapper")
            val dist = properties(wrapper)
            val url = "https\\://services.gradle.org/distributions/gradle-${source.gradleVersion}-bin.zip"
            require(dist["distributionUrl"] == url && dist.keys.all { it in setOf("distributionUrl", "distributionBase",
                "distributionPath", "distributionSha256Sum", "networkTimeout", "validateDistributionUrl", "zipStoreBase",
                "zipStorePath") } && ("distributionSha256Sum" !in dist ||
                dist["distributionSha256Sum"] == source.gradleDistributionSha256)) { "Unverified wrapper distribution" }
            val updated = wrapper.lines().filter { it.substringBefore('=').trim() !in setOf("distributionUrl", "distributionSha256Sum") }
                .joinToString("\n").trimEnd() + "\ndistributionUrl=https\\://services.gradle.org/distributions/" +
                "gradle-${target.gradleVersion}-bin.zip\ndistributionSha256Sum=${requireNotNull(target.gradleDistributionSha256)}\n"
            plan.replace(WRAPPER, updated, "wrapper", url, "Gradle ${target.gradleVersion} with SHA-256")
            // Normalize only the verified metadata view. Preserve the author's identity property on disk.
            val metadataProperties = props.mapKeys { (key, _) ->
                when (key) {
                    apiKey -> "fabric_version"
                    idKey -> "mod_id"
                    else -> key
                }
            }
            return LoomBuild(metadataProperties, yarn, api, expand)
        }
    }
}
