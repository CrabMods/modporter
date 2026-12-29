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
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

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

        internal fun parseModsToml(
            workspace: Forge1165To1122StagedWorkspace,
            text: String,
            source: SourceForgeCoordinate = ForgeBuildModel(
                requireNotNull(workspace.readInput(workspace.resolve("build.gradle"))) { "Missing Forge build coordinate" },
                workspace.properties(),
            ).validate(),
        ): Forge1165ModInfo {
            val props = workspace.properties()
            val header = linkedMapOf<String, String>()
            val fields = linkedMapOf<String, String>()
            val dependencies = mutableListOf<Pair<String, MutableMap<String, String>>>()
            var section: MutableMap<String, String> = header
            val dependencyKeys = setOf("modId", "mandatory", "versionRange", "ordering", "side")
            val modKeys = setOf("modId", "version", "displayName", "authors", "description", "credits", "displayURL")
            val lines = text.lines().iterator()
            while (lines.hasNext()) {
                val line = lines.next().trim()
                if (line.isEmpty() || line.startsWith('#')) continue
                if (line.startsWith('[')) {
                    val table = line.substringBefore('#').trim()
                    if (table == "[[mods]]") {
                        require(section === header) { "Duplicate [[mods]] table" }
                        section = fields
                    } else {
                        val owner = requireNotNull(Regex("""\[\[dependencies\.([a-z][a-z0-9_-]*)]]""").matchEntire(table)) {
                            "Unsupported TOML section: $table"
                        }.groupValues[1]
                        require(section !== header) { "Dependency before [[mods]]" }
                        section = linkedMapOf()
                        dependencies.add(owner to section)
                    }
                    continue
                }
                val key = line.substringBefore('=').trim()
                val allowed = when {
                    section === header -> setOf("modLoader", "loaderVersion", "license")
                    section === fields -> modKeys
                    else -> dependencyKeys
                }
                require('=' in line && key in allowed && key !in section) { "Unknown or duplicate TOML key: $key" }
                val raw = line.substringAfter('=').trimStart()
                if (key == "mandatory") {
                    val flag = raw.substringBefore('#').trim()
                    require(flag == "true" || flag == "false") { "mandatory must be an unquoted TOML boolean" }
                    section[key] = flag
                    continue
                }
                val quote = raw.firstOrNull()
                require(quote == '"' || quote == '\'') { "Expected quoted TOML string for $key" }
                val triple = raw.startsWith(quote.toString().repeat(3))
                require(!triple || key == "description") { "Unsupported multiline $key" }
                val delim = quote.toString().repeat(if (triple) 3 else 1)
                var rest = raw.drop(delim.length)
                val value = StringBuilder()
                while (true) {
                    val end = rest.indexOf(delim)
                    if (end >= 0) {
                        val tail = rest.substring(end + delim.length).trimStart()
                        require(tail.isEmpty() || tail.startsWith('#')) { "Trailing TOML syntax for $key" }
                        value.append(rest.substring(0, end))
                        break
                    }
                    require(triple && lines.hasNext()) { "Unterminated TOML string for $key" }
                    value.append(rest).append('\n')
                    rest = lines.next()
                }
                require(quote != '"' || '\\' !in value) { "Unsupported TOML escape in $key" }
                require(value.none { it.code < 32 && it != '\n' && it != '\t' }) { "Control character in $key" }
                section[key] = value.toString()
            }
            val major = source.forge.substringBefore('.')
            require(header["modLoader"] == "javafml" && header["loaderVersion"] == "[$major,)") {
                "Unreviewed Forge loader declaration"
            }
            val license = requireNotNull(header["license"]) { "Missing license" }
            val provenVersion by lazy {
                val build = requireNotNull(workspace.readInput(workspace.resolve("build.gradle"))) { "Missing build version" }
                ForgeBuildModel(build, props).required("version")
            }
            fun resolve(raw: String?): String {
                if (raw == null) return ""
                val expanded = if ("\${file.jarVersion}" in raw || "\${version}" in raw) {
                    raw.replace("\${file.jarVersion}", provenVersion).replace("\${version}", provenVersion)
                } else raw
                return expandPlaceholders(expanded, props).also {
                    require(!hasUnresolvedPlaceholder(it)) { "Unresolved metadata placeholder: $it" }
                }
            }
            val modId = resolve(fields["modId"])
            require(modId.matches(Regex("[a-z][a-z0-9_-]{1,63}"))) { "Cannot prove modId: $modId" }
            val seen = mutableSetOf<String>()
            for ((owner, dep) in dependencies) {
                require(owner == modId && dep.keys == dependencyKeys) { "Invalid dependency owner or missing fields: $owner" }
                val id = dep.getValue("modId")
                require(seen.add(id)) { "Duplicate or conflicting dependency: $id" }
                require(dep["mandatory"] == "true" && dep["ordering"] == "NONE" && dep["side"] == "BOTH") {
                    "Unsupported optional, ordered or sided dependency: $id"
                }
                val ranges = when (id) {
                    "forge" -> setOf("[$major,)", "[${source.forge},)", "[${source.forge}]")
                    "minecraft" -> setOf("[${source.game},1.17)", "[${source.game}]")
                    else -> throw IllegalArgumentException("Unmapped third-party dependency: $id")
                }
                require(dep["versionRange"] in ranges) { "Unreviewed dependency range: $id" }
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
                license = resolve(license).trim().also { require(it.isNotEmpty()) { "Empty license" } },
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
                put("license", info.license)
            }
            return prettyJson.encodeToString(JsonArray.serializer(), JsonArray(listOf(obj))) + "\n"
        }
    }

    override fun analyze(projectDir: Path): PassResult = run(projectDir, apply = false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, apply = true)

    private val workspace = staging ?: Forge1165To1122StagedWorkspace()

    private fun run(project: Path, apply: Boolean): PassResult = try {
        workspace.bind(project, reset = staging == null)
        inspect(project, apply)
    } catch (error: IllegalArgumentException) {
        workspace.markFailed()
        PassResult(name, emptyList(), listOf("$name: ${error.message}"))
    }

    private fun inspect(project: Path, apply: Boolean): PassResult {
        if (!project.isDirectory(NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val modsToml = workspace.resolve("src/main/resources/META-INF/mods.toml")
        if (!modsToml.isRegularFile(NOFOLLOW_LINKS)) return PassResult(name, emptyList())

        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        try {
            val before = requireNotNull(workspace.readInput(modsToml))
            val info = parseModsToml(workspace, before)
            val mcmodInfo = workspace.resolve("src/main/resources/mcmod.info")
            val after = renderMcmodInfo(info)
            val existing = workspace.readInput(mcmodInfo)
            require(existing == null || existing == after) {
                "Target mcmod.info has a conflicting modid or authored content, refusing overwrite"
            }
            if (apply) {
                if (existing == null) workspace.stageWrite(mcmodInfo, after)
                workspace.stageDelete(modsToml)
                if (staging == null) workspace.commitIfClean()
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
            workspace.markFailed()
            return PassResult(name, emptyList(), errors)
        }
        return PassResult(name, if (apply && staging != null) workspace.defer(changes) else changes, errors)
    }
}
