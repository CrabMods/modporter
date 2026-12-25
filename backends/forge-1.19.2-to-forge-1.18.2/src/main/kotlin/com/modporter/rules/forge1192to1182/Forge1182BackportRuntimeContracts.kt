package com.modporter.rules.forge1192to1182

import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path

/** Enforces Forge 1.18.2 build, metadata, and datapack structural contracts after migration. */
internal class Forge1182BackportRuntimeContracts(
    @Suppress("unused") private val sdkContext: Forge1192BackportSdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.18.2 runtime metadata & build contracts"
    override val order = 41
    override val registeredRuleIds = setOf(
        RULE_GRADLE_TARGET,
        RULE_MODS_TOML_CONTRACT,
        RULE_PACK_FORMAT_CONTRACT,
    )

    companion object {
        const val RULE_GRADLE_TARGET = "forge1182-backport.contract.gradle-target"
        const val RULE_MODS_TOML_CONTRACT = "forge1182-backport.contract.mods-toml"
        const val RULE_PACK_FORMAT_CONTRACT = "forge1182-backport.contract.pack-format"
    }

    override fun analyze(projectDir: Path) = check(projectDir)
    override fun apply(projectDir: Path) = check(projectDir)
    override fun finishProject(projectDir: Path) = Unit

    private fun check(project: Path): PassResult {
        val errors = mutableListOf<String>()
        val accepted = mutableListOf<String>()

        val modRoot = Forge1192BackportJavaLayout.forgeModuleRoot(project)
        val buildGradle = modRoot.resolve("build.gradle")
        val combinedPropsText = listOf(project.resolve("gradle.properties"), modRoot.resolve("gradle.properties"))
            .distinct()
            .filter { Files.isRegularFile(it) }
            .joinToString("\n") { Files.readString(it, UTF_8) }
        if (Files.isRegularFile(buildGradle)) {
            val text = Files.readString(buildGradle, UTF_8)
            val has1182 = "1.18.2-" in text || "'1.18.2'" in text || "\"1.18.2\"" in text || "1.18.2" in combinedPropsText
            val hasFloatingFg = Regex("""net\.minecraftforge\.gradle['"]\s+version\s+['"]\[6\.0,6\.2\)""").containsMatchIn(text)
            if (has1182 && !hasFloatingFg) {
                accepted += RULE_GRADLE_TARGET
            } else {
                if (!has1182) errors += "${modRoot.relativize(buildGradle)}: missing Forge 1.18.2 coordinate after Gradle migration"
                if (hasFloatingFg) errors += "${modRoot.relativize(buildGradle)}: expected pinned ForgeGradle 6.0.54 instead of [6.0,6.2)"
            }
        }

        val modsToml = Forge1192BackportJavaLayout.resourceRoots(project)
            .map { it.resolve("META-INF/mods.toml") }
            .firstOrNull { Files.isRegularFile(it) }
        if (modsToml != null) {
            val toml = Files.readString(modsToml, UTF_8)
            val loaderMatch = Regex("""(?m)^[ \t]*loaderVersion[ \t]*=[ \t]*["']([^"'\r\n]+)["']""").find(toml)
            val loaderVal = loaderMatch?.groupValues?.get(1)?.trim()
            val okLoader = loaderVal != null && acceptsForge1182LoaderRange(loaderVal, combinedPropsText)
            if (okLoader) {
                accepted += RULE_MODS_TOML_CONTRACT
            } else {
                errors += "${project.relativize(modsToml)}: expected Forge 1.18.2 FML loaderVersion [40,) (found ${loaderVal ?: "missing"})"
            }
        }

        val packMcmeta = Forge1192BackportJavaLayout.resourceRoots(project)
            .map { it.resolve("pack.mcmeta") }
            .firstOrNull { Files.isRegularFile(it) }
        if (packMcmeta != null) {
            val raw = Files.readString(packMcmeta, UTF_8)
            val parsed = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            if (parsed == null && "\${" in raw) {
                val badPackFmt = Regex(""""pack_format"\s*:\s*(\d+)""").find(raw)?.groupValues?.get(1)?.toIntOrNull()?.let { it != 8 } == true
                val badDataFmt = Regex(""""forge:data_pack_format"\s*:\s*(\d+)""").find(raw)?.groupValues?.get(1)?.toIntOrNull()?.let { it != 9 } == true
                if (!badPackFmt && !badDataFmt) {
                    accepted += RULE_PACK_FORMAT_CONTRACT
                } else {
                    errors += "${project.relativize(packMcmeta)}: templated pack.mcmeta still contains incompatible Forge 1.19.2 format keys"
                }
            } else {
                val packObj = parsed?.get("pack") as? JsonObject
                val resFmt = (packObj?.get("pack_format") as? JsonPrimitive)?.content?.toIntOrNull()
                val dataFmt = (packObj?.get("forge:data_pack_format") as? JsonPrimitive)?.content?.toIntOrNull()
                if (resFmt == 8 && dataFmt == 9) {
                    accepted += RULE_PACK_FORMAT_CONTRACT
                } else {
                    errors += "${project.relativize(packMcmeta)}: expected pack_format=8 and forge:data_pack_format=9 for Forge 1.18.2 (found $resFmt / $dataFmt)"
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

    private fun acceptsForge1182LoaderRange(rawRange: String, combinedPropsText: String): Boolean {
        val resolved = Regex("""\$\{([A-Za-z0-9_.-]+)\}""").replace(rawRange) { m ->
            val key = m.groupValues[1]
            val propLine = Regex("""(?m)^[ \t]*${Regex.escape(key)}[ \t]*=[ \t]*(.*)$""").find(combinedPropsText)
            propLine?.groupValues?.get(1)?.trim() ?: m.value
        }.trim()
        if (resolved == "*") return true
        if ("\${" in resolved) return true
        val rangeMatch = Regex("""^([\[(])\s*(\d*)(?:\.\d+)*\s*,\s*(\d*)(?:\.\d+)*\s*([\])])$""").matchEntire(resolved)
        if (rangeMatch != null) {
            val (openBr, minStr, maxStr, closeBr) = rangeMatch.destructured
            val minOk = minStr.isEmpty() || (minStr.toIntOrNull()?.let { if (openBr == "[") it <= 40 else it < 40 } == true)
            val maxOk = maxStr.isEmpty() || (maxStr.toIntOrNull()?.let { if (closeBr == "]") it >= 40 else it > 40 } == true)
            return minOk && maxOk
        }
        val exactMajor = Regex("""^(\d+)(?:\.\d+)*$""").matchEntire(resolved)?.groupValues?.get(1)?.toIntOrNull()
        return exactMajor == 40
    }
}
