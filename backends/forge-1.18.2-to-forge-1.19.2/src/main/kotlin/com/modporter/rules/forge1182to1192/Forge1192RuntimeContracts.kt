package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path

/**
 * Enforces Forge 1.19.2 build, metadata, and datapack structural contracts after migration.
 */
internal class Forge1192RuntimeContracts(
    private val sdkContext: Forge1182SdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.19.2 runtime metadata & build contracts"
    override val order = 41
    override val registeredRuleIds = setOf(
        RULE_GRADLE_TARGET,
        RULE_MODS_TOML_CONTRACT,
        RULE_PACK_FORMAT_CONTRACT,
    )

    companion object {
        const val RULE_GRADLE_TARGET = "forge1192.contract.gradle-target"
        const val RULE_MODS_TOML_CONTRACT = "forge1192.contract.mods-toml"
        const val RULE_PACK_FORMAT_CONTRACT = "forge1192.contract.pack-format"
    }

    override fun analyze(projectDir: Path) = check(projectDir)
    override fun apply(projectDir: Path) = check(projectDir)
    override fun finishProject(projectDir: Path) = Unit

    private fun check(project: Path): PassResult {
        val errors = mutableListOf<String>()
        val accepted = mutableListOf<String>()

        val modRoot = Forge1182JavaLayout.forgeModuleRoot(project)
        val buildGradle = modRoot.resolve("build.gradle")
        if (Files.isRegularFile(buildGradle)) {
            val text = Files.readString(buildGradle, UTF_8)
            val combined = buildString {
                append(text)
                val visited = LinkedHashSet<Path>()
                val queue = ArrayDeque<String>()
                queue += text
                val applyFromRegex = Regex("""(?m)^[ \t]*apply\s+from\s*:\s*['"]([^'"]+)['"]""")
                while (queue.isNotEmpty()) {
                    val cur = queue.removeFirst()
                    for (m in applyFromRegex.findAll(cur)) {
                        val rel = m.groupValues[1].trim()
                        if (rel.startsWith("http://", ignoreCase = true) || rel.startsWith("https://", ignoreCase = true) || "$" in rel) continue
                        val resolved = modRoot.resolve(rel).normalize()
                        if (resolved.startsWith(modRoot) && Files.isRegularFile(resolved) && visited.add(resolved)) {
                            val body = Forge1182JavaLayout.readUtf8(resolved)
                            append('\n').append(body)
                            queue += body
                        }
                    }
                }
            }
            val has1192 = "1.19.2-" in combined || "'1.19.2'" in combined || "\"1.19.2\"" in combined
            if (has1192) {
                accepted += RULE_GRADLE_TARGET
            } else {
                errors += "${modRoot.relativize(buildGradle)}: missing Forge 1.19.2 coordinate after Gradle migration"
            }
        }

        val modsToml = Forge1182JavaLayout.resourceRoots(project)
            .map { it.resolve("META-INF/mods.toml") }
            .firstOrNull { Files.isRegularFile(it) }
        if (modsToml != null) {
            val toml = Forge1182JavaLayout.readUtf8(modsToml)
            val loaderValue = Regex("""(?m)^\s*loaderVersion\s*=\s*["']([^"']+)["']""").find(toml)?.groupValues?.get(1)
            val resolvedLoader = if (loaderValue != null && loaderValue.startsWith("\${") && loaderValue.endsWith("}")) {
                val propKey = loaderValue.removePrefix("\${").removeSuffix("}").trim()
                val propsMap = linkedMapOf<String, String>()
                for (dir in listOf(modRoot, project).distinct()) {
                    for (name in listOf("gradle.properties", "build.properties")) {
                        val pf = dir.resolve(name)
                        if (!Files.isRegularFile(pf)) continue
                        for (line in Forge1182JavaLayout.readUtf8(pf).lineSequence()) {
                            val trimmed = line.trim()
                            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) continue
                            val sep = trimmed.indexOfFirst { it == '=' || it == ':' }
                            if (sep > 0) propsMap[trimmed.substring(0, sep).trim()] = trimmed.substring(sep + 1).trim()
                        }
                    }
                }
                propsMap[propKey]
            } else {
                loaderValue
            }
            val okLoader = resolvedLoader != null && Regex("""^\[(?:4[3-9]|[5-9]\d),""").containsMatchIn(resolvedLoader)
            if (okLoader) {
                accepted += RULE_MODS_TOML_CONTRACT
            } else {
                errors += "${project.relativize(modsToml)}: expected Forge 1.19.2 FML loaderVersion [43,) (resolved=$resolvedLoader)"
            }
        }

        val packMcmeta = Forge1182JavaLayout.resourceRoots(project)
            .map { it.resolve("pack.mcmeta") }
            .firstOrNull { Files.isRegularFile(it) }
        if (packMcmeta != null) {
            val parsed = runCatching {
                Json.parseToJsonElement(Files.readString(packMcmeta, UTF_8)) as? JsonObject
            }.getOrNull()
            val packObj = parsed?.get("pack") as? JsonObject
            val fmt = (packObj?.get("pack_format") as? JsonPrimitive)?.content?.toIntOrNull()
            if (fmt != null && fmt >= 9) {
                accepted += RULE_PACK_FORMAT_CONTRACT
            } else {
                errors += "${project.relativize(packMcmeta)}: expected pack_format >= 9 for Forge 1.19.2 (found $fmt)"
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
