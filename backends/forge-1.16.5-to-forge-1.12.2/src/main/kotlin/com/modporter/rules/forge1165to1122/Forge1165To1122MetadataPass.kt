package com.modporter.rules.forge1165to1122

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.Locale
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

internal data class Forge1165ModInfo(
    val modId: String,
    val displayName: String,
    val version: String,
    val description: String,
    val authors: List<String>,
    val credits: String,
    val url: String,
    val license: String,
)

/**
 * Translates Forge 1.16.5 `META-INF/mods.toml` to Forge 1.12.2 `mcmod.info`.
 * Fails closed on multi-mod descriptors, unsupported dependencies, or unresolved placeholders.
 */
internal class Forge1165To1122MetadataPass(
    private val staging: Forge1165To1122StagedWorkspace? = null,
) : Pass {
    override val name = "Backport Forge 1.16.5 mods.toml to Forge 1.12.2 mcmod.info"
    override val order = 15
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(RULE_MCMOD_INFO)

    companion object {
        const val RULE_MCMOD_INFO = "forge1165-1122.mcmod-info"
        private val prettyJson = Json { prettyPrint = true }

        internal fun parseModsToml(project: Path, text: String): Forge1165ModInfo {
            val props = readForge1165GradleProperties(project)
            val buildFile = project.resolve("build.gradle")
            val buildClean = if (buildFile.isRegularFile(NOFOLLOW_LINKS)) {
                stripGroovyComments(buildFile.readText(UTF_8))
            } else {
                ""
            }
            val provenVersion = runCatching { proveProjectVersion(buildClean, props) }.getOrNull()

            var license = ""
            var modBlocks = 0
            var inMods = false
            var inDep = false
            var depModId: String? = null
            var depMandatory: Boolean? = null
            val fields = linkedMapOf<String, String>()
            val unsupportedDeps = mutableListOf<String>()

            val lines = text.split(Regex("\r?\n"))
            var idx = 0
            while (idx < lines.size) {
                val rawLine = lines[idx]
                val trimmed = rawLine.trim()
                if (trimmed.isEmpty() || trimmed.startsWith('#')) {
                    idx++
                    continue
                }
                if (trimmed.startsWith("[[mixins]]")) {
                    throw IllegalArgumentException("Unsupported [[mixins]] entry in META-INF/mods.toml")
                }
                if (Regex("""^\[\[mods\]\]\s*(?:#.*)?$""").matches(trimmed)) {
                    if (inDep && depModId != null && depMandatory == true && depModId !in setOf("forge", "minecraft")) {
                        unsupportedDeps += depModId
                    }
                    modBlocks++
                    if (modBlocks > 1) {
                        throw IllegalArgumentException("Multiple [[mods]] entries in META-INF/mods.toml are unsupported")
                    }
                    inMods = true
                    inDep = false
                    depModId = null
                    depMandatory = null
                    idx++
                    continue
                }
                if (Regex("""^\[\[dependencies\.[^\]]+\]\]\s*(?:#.*)?$""").matches(trimmed)) {
                    if (inDep && depModId != null && depMandatory == true && depModId !in setOf("forge", "minecraft")) {
                        unsupportedDeps += depModId
                    }
                    inMods = false
                    inDep = true
                    depModId = null
                    depMandatory = null
                    idx++
                    continue
                }
                if (trimmed.startsWith("[")) {
                    if (inDep && depModId != null && depMandatory == true && depModId !in setOf("forge", "minecraft")) {
                        unsupportedDeps += depModId
                    }
                    inMods = false
                    inDep = false
                    depModId = null
                    depMandatory = null
                    idx++
                    continue
                }

                // Multi-line triple-quoted string support ('''...''' or """..."""), allowing trailing comments
                val kvMulti = Regex("""^([A-Za-z_][A-Za-z0-9_]*)\s*=\s*('''|\"\"\")(.*)$""").matchEntire(trimmed)
                if (kvMulti != null) {
                    val key = kvMulti.groupValues[1]
                    val delim = kvMulti.groupValues[2]
                    val rest = kvMulti.groupValues[3]
                    val buf = StringBuilder()
                    val inlineEnd = rest.indexOf(delim)
                    if (inlineEnd >= 0) {
                        buf.append(rest.substring(0, inlineEnd))
                    } else {
                        if (rest.isNotEmpty()) buf.append(rest).append('\n')
                        idx++
                        var closed = false
                        while (idx < lines.size) {
                            val l = lines[idx]
                            val endPos = l.indexOf(delim)
                            if (endPos >= 0) {
                                buf.append(l.substring(0, endPos))
                                closed = true
                                break
                            }
                            buf.append(l).append('\n')
                            idx++
                        }
                        require(closed) { "Unterminated multi-line TOML string for '$key'" }
                    }
                    if (inMods) fields[key] = buf.toString().trim()
                    idx++
                    continue
                }

                val kv = Regex("""^([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.+?)\s*(?:#.*)?$""").matchEntire(trimmed)
                if (kv != null) {
                    val key = kv.groupValues[1]
                    val rawVal = kv.groupValues[2].trim()
                    val unquoted = if ((rawVal.startsWith("\"") && rawVal.endsWith("\"")) ||
                        (rawVal.startsWith("'") && rawVal.endsWith("'"))
                    ) {
                        rawVal.substring(1, rawVal.length - 1)
                    } else {
                        rawVal
                    }
                    when {
                        !inMods && !inDep && key == "license" -> license = unquoted
                        inMods -> fields[key] = unquoted
                        inDep && key == "modId" -> depModId = unquoted.lowercase(Locale.ROOT)
                        inDep && key == "mandatory" -> depMandatory = unquoted.equals("true", ignoreCase = true)
                    }
                }
                idx++
            }
            if (inDep && depModId != null && depMandatory == true && depModId !in setOf("forge", "minecraft")) {
                unsupportedDeps += depModId
            }
            require(modBlocks == 1) { "META-INF/mods.toml must declare exactly one [[mods]] block" }
            require(unsupportedDeps.isEmpty()) {
                "META-INF/mods.toml declares required third-party mod dependencies with no verified Forge 1.12.2 mapping: ${unsupportedDeps.joinToString(", ")}"
            }

            fun resolve(raw: String?): String {
                if (raw == null) return ""
                var current = raw
                if (provenVersion != null) {
                    current = current
                        .replace("\${file.jarVersion}", provenVersion)
                        .replace("\${version}", provenVersion)
                }
                return expandPlaceholders(current, props)
            }

            val modId = resolve(fields["modId"]).trim()
            require(modId.isNotEmpty() && !hasUnresolvedPlaceholder(modId)) {
                "Cannot prove modId in META-INF/mods.toml (got '${fields["modId"].orEmpty()}')"
            }
            val version = resolve(fields["version"]).trim()
            require(version.isNotEmpty() && !hasUnresolvedPlaceholder(version)) {
                "Cannot prove mod version in META-INF/mods.toml (got '${fields["version"].orEmpty()}')"
            }
            val displayName = resolve(fields["displayName"]).trim().ifEmpty { modId }
            val description = resolve(fields["description"]).trim()
            val authorsRaw = resolve(fields["authors"]).trim()
            val authors = authorsRaw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            val credits = resolve(fields["credits"]).trim()
            val url = resolve(fields["displayURL"]).trim()
            return Forge1165ModInfo(
                modId = modId,
                displayName = displayName,
                version = version,
                description = description,
                authors = authors,
                credits = credits,
                url = url,
                license = resolve(license).trim(),
            )
        }

        internal fun renderMcmodInfo(info: Forge1165ModInfo): String {
            val obj = buildJsonObject {
                put("modid", info.modId)
                put("name", info.displayName)
                put("description", info.description)
                put("version", info.version)
                put("mcversion", "1.12.2")
                put("url", info.url)
                put("authorList", JsonArray(info.authors.map { JsonPrimitive(it) }))
                put("credits", info.credits)
            }
            return prettyJson.encodeToString(JsonArray.serializer(), JsonArray(listOf(obj))) + "\n"
        }
    }

    override fun analyze(projectDir: Path): PassResult = run(projectDir, apply = false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, apply = true)

    private fun run(project: Path, apply: Boolean): PassResult {
        if (!project.isDirectory(NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val modsToml = project.resolve("src/main/resources/META-INF/mods.toml")
        if (!modsToml.isRegularFile(NOFOLLOW_LINKS)) return PassResult(name, emptyList())

        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        try {
            val before = modsToml.readText(UTF_8)
            val info = parseModsToml(project, before)
            val mcmodInfo = project.resolve("src/main/resources/mcmod.info")
            if (Files.exists(mcmodInfo, NOFOLLOW_LINKS)) {
                val existingModId = runCatching {
                    val arr = Json.parseToJsonElement(mcmodInfo.readText(UTF_8))
                    val first = (arr as? JsonArray)?.singleOrNull() as? kotlinx.serialization.json.JsonObject
                    (first?.get("modid") as? JsonPrimitive)?.content
                }.getOrNull()
                require(existingModId == info.modId) {
                    "Target src/main/resources/mcmod.info already exists with conflicting modid '${existingModId ?: "<unparseable>"}'; refusing overwrite"
                }
            }
            val after = renderMcmodInfo(info)
            if (apply) {
                if (staging != null) {
                    staging.stageWrite(mcmodInfo, after)
                    staging.stageDelete(modsToml)
                } else {
                    Files.createDirectories(mcmodInfo.parent)
                    Files.writeString(mcmodInfo, after, UTF_8)
                    Files.delete(modsToml)
                }
            }
            changes += Change(
                mcmodInfo,
                1,
                "Translate META-INF/mods.toml -> mcmod.info for Forge 1.12.2",
                before,
                after,
                Confidence.HIGH,
                RULE_MCMOD_INFO,
            )
        } catch (e: IllegalArgumentException) {
            errors += "src/main/resources/META-INF/mods.toml: ${e.message}"
        }
        if (errors.isNotEmpty()) {
            staging?.markFailed()
            return PassResult(name, emptyList(), errors)
        }
        return PassResult(name, changes, errors)
    }
}
