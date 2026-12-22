package com.modporter.rules.forge1192to1201

import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path

/**
 * Enforces Forge 1.20.1 build, metadata, and datapack structural contracts after migration.
 */
internal class Forge1201RuntimeContracts(
    @Suppress("unused") private val sdkContext: Forge1192SdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.20.1 runtime metadata & build contracts"
    override val order = 41
    override val registeredRuleIds = setOf(
        RULE_GRADLE_TARGET,
        RULE_MODS_TOML_CONTRACT,
        RULE_PACK_FORMAT_CONTRACT,
    )

    companion object {
        const val RULE_GRADLE_TARGET = "forge1201.contract.gradle-target"
        const val RULE_MODS_TOML_CONTRACT = "forge1201.contract.mods-toml"
        const val RULE_PACK_FORMAT_CONTRACT = "forge1201.contract.pack-format"
    }

    override fun analyze(projectDir: Path) = check(projectDir)
    override fun apply(projectDir: Path) = check(projectDir)
    override fun finishProject(projectDir: Path) = Unit

    private fun check(project: Path): PassResult {
        val errors = mutableListOf<String>()
        val accepted = mutableListOf<String>()

        val modRoot = Forge1192JavaLayout.forgeModuleRoot(project)
        val buildGradle = modRoot.resolve("build.gradle")
        if (Files.isRegularFile(buildGradle)) {
            val text = Files.readString(buildGradle, UTF_8)
            val has1201 = "1.20.1-" in text || "'1.20.1'" in text || "\"1.20.1\"" in text ||
                run {
                    val props = modRoot.resolve("gradle.properties")
                    Files.isRegularFile(props) && "1.20.1" in Files.readString(props, UTF_8)
                }
            if (has1201) {
                accepted += RULE_GRADLE_TARGET
            } else {
                errors += "${modRoot.relativize(buildGradle)}: missing Forge 1.20.1 coordinate after Gradle migration"
            }
        }

        val modsToml = Forge1192JavaLayout.resourceRoots(project)
            .map { it.resolve("META-INF/mods.toml") }
            .firstOrNull { Files.isRegularFile(it) }
        if (modsToml != null) {
            val toml = Files.readString(modsToml, UTF_8)
            val okLoader = Regex("""loaderVersion\s*=\s*["'](?:\[(?:4[7-9]|[5-9]\d),|\$\{loader_version_range\})""").containsMatchIn(toml)
            if (okLoader) {
                accepted += RULE_MODS_TOML_CONTRACT
            } else {
                errors += "${project.relativize(modsToml)}: expected Forge 1.20.1 FML loaderVersion [47,)"
            }
        }

        val packMcmeta = Forge1192JavaLayout.resourceRoots(project)
            .map { it.resolve("pack.mcmeta") }
            .firstOrNull { Files.isRegularFile(it) }
        if (packMcmeta != null) {
            val parsed = runCatching {
                Json.parseToJsonElement(Files.readString(packMcmeta, UTF_8)) as? JsonObject
            }.getOrNull()
            val packObj = parsed?.get("pack") as? JsonObject
            val fmt = (packObj?.get("pack_format") as? JsonPrimitive)?.content?.toIntOrNull()
            if (fmt != null && fmt >= 15) {
                accepted += RULE_PACK_FORMAT_CONTRACT
            } else {
                errors += "${project.relativize(packMcmeta)}: expected pack_format >= 15 for Forge 1.20.1 (found $fmt)"
            }
        }

        return PassResult(
            passName = name,
            changes = emptyList(),
            errors = errors,
            acceptedMatches = accepted,
            registeredRuleIds = registeredRuleIds,
        )
    }
}
