package com.modporter.rules.forge1201to1192

import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path

/** Enforces Forge 1.19.2 build, metadata, and datapack structural contracts after migration. */
internal class Forge1192BackportRuntimeContracts(
    @Suppress("unused") private val sdkContext: Forge1201BackportSdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.19.2 runtime metadata & build contracts"
    override val order = 41
    override val registeredRuleIds = setOf(
        RULE_GRADLE_TARGET,
        RULE_MODS_TOML_CONTRACT,
        RULE_PACK_FORMAT_CONTRACT,
    )

    companion object {
        const val RULE_GRADLE_TARGET = "forge1192-backport.contract.gradle-target"
        const val RULE_MODS_TOML_CONTRACT = "forge1192-backport.contract.mods-toml"
        const val RULE_PACK_FORMAT_CONTRACT = "forge1192-backport.contract.pack-format"
    }

    override fun analyze(projectDir: Path) = check(projectDir)
    override fun apply(projectDir: Path) = check(projectDir)
    override fun finishProject(projectDir: Path) = Unit

    private fun check(project: Path): PassResult {
        val errors = mutableListOf<String>()
        val accepted = mutableListOf<String>()

        val modRoot = Forge1201BackportJavaLayout.forgeModuleRoot(project)
        val buildGradle = modRoot.resolve("build.gradle")
        if (Files.isRegularFile(buildGradle)) {
            val text = Files.readString(buildGradle, UTF_8)
            val props = modRoot.resolve("gradle.properties")
            val propsText = if (Files.isRegularFile(props)) Files.readString(props, UTF_8) else ""
            val has1192 = "1.19.2-" in text || "'1.19.2'" in text || "\"1.19.2\"" in text || "1.19.2" in propsText
            val hasFloatingFg = Regex("""net\.minecraftforge\.gradle['"]\s+version\s+['"]\[6\.0,6\.2\)""").containsMatchIn(text)
            if (has1192 && !hasFloatingFg) {
                accepted += RULE_GRADLE_TARGET
            } else {
                if (!has1192) errors += "${modRoot.relativize(buildGradle)}: missing Forge 1.19.2 coordinate after Gradle migration"
                if (hasFloatingFg) errors += "${modRoot.relativize(buildGradle)}: expected pinned ForgeGradle 6.0.54 instead of [6.0,6.2)"
            }
        }

        val modsToml = Forge1201BackportJavaLayout.resourceRoots(project)
            .map { it.resolve("META-INF/mods.toml") }
            .firstOrNull { Files.isRegularFile(it) }
        if (modsToml != null) {
            val toml = Files.readString(modsToml, UTF_8)
            val okLoader = Regex("""loaderVersion\s*=\s*["'](?:\[43,|\[\s*4,|\$\{loader_version_range\})""").containsMatchIn(toml)
            if (okLoader) {
                accepted += RULE_MODS_TOML_CONTRACT
            } else {
                errors += "${project.relativize(modsToml)}: expected Forge 1.19.2 FML loaderVersion [43,)"
            }
        }

        val packMcmeta = Forge1201BackportJavaLayout.resourceRoots(project)
            .map { it.resolve("pack.mcmeta") }
            .firstOrNull { Files.isRegularFile(it) }
        if (packMcmeta != null) {
            val raw = Files.readString(packMcmeta, UTF_8)
            val parsed = runCatching {
                Json.parseToJsonElement(raw) as? JsonObject
            }.getOrNull()
            if (parsed == null && "\${" in raw) {
                // Gradle processResources template with unquoted ${...} placeholders
                val hasServerFmt = "\"forge:server_data_pack_format\"" in raw
                val badPackFmt = Regex(""""pack_format"\s*:\s*(\d+)""").find(raw)?.groupValues?.get(1)?.toIntOrNull()?.let { it != 9 } == true
                val badDataFmt = Regex(""""forge:data_pack_format"\s*:\s*(\d+)""").find(raw)?.groupValues?.get(1)?.toIntOrNull()?.let { it != 10 } == true
                if (!hasServerFmt && !badPackFmt && !badDataFmt) {
                    accepted += RULE_PACK_FORMAT_CONTRACT
                } else {
                    errors += "${project.relativize(packMcmeta)}: templated pack.mcmeta still contains incompatible Forge 1.20.1 format keys"
                }
            } else {
                val packObj = parsed?.get("pack") as? JsonObject
                val resFmt = (packObj?.get("pack_format") as? JsonPrimitive)?.content?.toIntOrNull()
                val dataFmt = (packObj?.get("forge:data_pack_format") as? JsonPrimitive)?.content?.toIntOrNull()
                if (resFmt == 9 && dataFmt == 10) {
                    accepted += RULE_PACK_FORMAT_CONTRACT
                } else {
                    errors += "${project.relativize(packMcmeta)}: expected pack_format=9 and forge:data_pack_format=10 for Forge 1.19.2 (found $resFmt / $dataFmt)"
                }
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
